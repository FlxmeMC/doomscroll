package dev.doomscrolling.overlay;

import com.sun.jna.Pointer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

/**
 * Click-through window above the game that screen capture does not see. Everything native happens on its own
 * thread. Any native failure hides the window for good and shows up in {@link #failure()}.
 */
public final class PrivateOverlay implements AutoCloseable {

	private static final Logger LOGGER = LoggerFactory.getLogger("doomscrolling/overlay");
	private static final int WDA_EXCLUDEFROMCAPTURE = 0x11;
	private static final long STALE_NANOS = 500_000_000L;
	private static final long MIN_FRAME_NANOS = 13_000_000L;
	private static final long MIN_TICK_NANOS = 3_000_000L;
	private static final long TICK_NANOS = 8_000_000L;
	private static final long WAITING_NANOS = 40_000_000L;
	private static final long RELEASE_NANOS = 3_000_000_000L;
	private static final long RAISE_NANOS = 500_000_000L;

	private static volatile Boolean supported;

	private final int affinity;
	private final Supplier<GameWindow> gameWindow;
	private final Object threadLock = new Object();
	private volatile DrawList latest;
	private volatile long lastSubmit;
	private volatile String failure;
	private volatile boolean closed;
	private volatile boolean shown;
	private volatile long presents;
	private volatile long rasterNanos;
	private volatile long presentNanos;
	private volatile long handle;
	private volatile Thread thread;

	public PrivateOverlay() {
		this(WDA_EXCLUDEFROMCAPTURE, () -> new GameWindow(Win32.KERNEL.GetCurrentProcessId()));
	}

	/** Tests pass affinity 0 to see the same window in a capture. */
	PrivateOverlay(int affinity, Supplier<GameWindow> gameWindow) {
		this.affinity = affinity;
		this.gameWindow = gameWindow;
	}

	public static boolean isSupported() {
		Boolean known = supported;
		if (known == null) {
			known = detect();
			supported = known;
		}
		return known;
	}

	private static boolean detect() {
		if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
			return false;
		}
		try {
			return Win32.supported();
		} catch (Throwable t) {
			LOGGER.warn("The private overlay is not available", t);
			return false;
		}
	}

	/** Call every frame while the HUD should be visible. The window disappears when calls stop. */
	public void submit(DrawList list) {
		if (closed || failure != null) {
			return;
		}
		if (list == null || list.isEmpty()) {
			hide();
			return;
		}
		lastSubmit = System.nanoTime();
		latest = list;
		Thread running = thread;
		if (running == null) {
			running = startThread();
		}
		LockSupport.unpark(running);
	}

	public void hide() {
		latest = null;
		LockSupport.unpark(thread);
	}

	/** Null when healthy. Once set the overlay stays hidden. */
	public String failure() {
		return failure;
	}

	/** True while the window is on screen. */
	public boolean isShown() {
		return shown;
	}

	long presents() {
		return presents;
	}

	long rasterNanos() {
		return rasterNanos;
	}

	long presentNanos() {
		return presentNanos;
	}

	long handle() {
		return handle;
	}

	@Override
	public void close() {
		Thread running;
		synchronized (threadLock) {
			closed = true;
			latest = null;
			running = thread;
		}
		if (running != null && running != Thread.currentThread()) {
			LockSupport.unpark(running);
			try {
				running.join(1000L);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
	}

	private Thread startThread() {
		synchronized (threadLock) {
			if (thread == null && !closed) {
				Thread created = new Thread(this::run, "doomscrolling-overlay");
				created.setDaemon(true);
				thread = created;
				created.start();
			}
			return thread;
		}
	}

	private void run() {
		Loop loop = null;
		Throwable problem = null;
		try {
			if (!isSupported()) {
				throw new IllegalStateException("Needs Windows 10 version 2004 or newer");
			}
			loop = new Loop();
			while (!closed) {
				loop.step();
			}
		} catch (Throwable t) {
			problem = t;
		} finally {
			latest = null;
			if (loop != null) {
				loop.release();
			}
			if (problem != null) {
				String message = problem.getMessage();
				failure = message != null && !message.isBlank() ? message : problem.getClass().getSimpleName();
				LOGGER.error("The private overlay stopped", problem);
			}
		}
	}

	private final class Loop {

		private final SoftwareRasterizer rasterizer = new SoftwareRasterizer();
		private final GameWindow game;
		private OverlayWindow window;
		private int[] pixels = new int[0];
		private DrawList drawn;
		private int drawnX;
		private int drawnY;
		private int drawnW;
		private int drawnH;
		private long lastTick;
		private long lastPresent;
		private long lastRaise;
		private long idleSince = System.nanoTime();

		private Loop() {
			Win32.USER.SetThreadDpiAwarenessContext(new Pointer(-4L));
			game = gameWindow.get();
		}

		private void step() {
			if (window != null) {
				window.pump();
				if (!window.alive()) {
					window.destroy();
					window = null;
					drawn = null;
					shown = false;
				}
			}
			long now = System.nanoTime();
			DrawList list = latest;
			if (list == null || now - lastSubmit > STALE_NANOS) {
				idle(now);
				return;
			}
			idleSince = now;
			long sinceTick = now - lastTick;
			if (sinceTick < MIN_TICK_NANOS) {
				LockSupport.parkNanos(MIN_TICK_NANOS - sinceTick);
				return;
			}
			lastTick = now;
			if (!game.update(window != null ? window.handle() : null)) {
				hideWindow();
				LockSupport.parkNanos(WAITING_NANOS);
				return;
			}
			if (window == null) {
				window = new OverlayWindow(affinity);
				handle = Pointer.nativeValue(window.handle());
				drawn = null;
			}
			draw(list, now);
			LockSupport.parkNanos(TICK_NANOS);
		}

		private void idle(long now) {
			hideWindow();
			if (now - idleSince > RELEASE_NANOS) {
				releaseWindow();
				rasterizer.trim();
				pixels = new int[0];
				// submit, hide and close all unpark, also when a stale list is still set.
				if (!closed) {
					LockSupport.park(PrivateOverlay.this);
				}
			} else if (!closed) {
				LockSupport.parkNanos(WAITING_NANOS);
			}
		}

		private void draw(DrawList list, long now) {
			int x1 = Math.max(0, list.boundsX());
			int y1 = Math.max(0, list.boundsY());
			int w = Math.min(game.width(), list.boundsX() + list.boundsWidth()) - x1;
			int h = Math.min(game.height(), list.boundsY() + list.boundsHeight()) - y1;
			if (w <= 0 || h <= 0) {
				hideWindow();
				return;
			}
			boolean dirty = drawn == null || x1 != drawnX || y1 != drawnY || w != drawnW || h != drawnH
					|| rasterizer.hasNewFrames(list) || !drawn.sameAs(list);
			if (dirty && (!window.visible() || now - lastPresent >= MIN_FRAME_NANOS)) {
				lastPresent = now;
				render(list, x1, y1, w, h);
			} else if (drawn != null) {
				window.moveTo(game.x() + drawnX, game.y() + drawnY);
			}
			if (!window.hiddenFromCapture()) {
				throw new IllegalStateException("Windows stopped hiding the overlay from capture");
			}
			if (now - lastRaise >= RAISE_NANOS || !window.visible()) {
				lastRaise = now;
				if (!window.isAbove(game.handle())) {
					window.raise();
				}
			}
			// hide() may have been called while rendering.
			if (latest == null) {
				hideWindow();
				return;
			}
			window.show();
			shown = true;
		}

		private void render(DrawList list, int x1, int y1, int w, int h) {
			if (pixels.length < w * h) {
				pixels = new int[w * h];
			}
			long start = System.nanoTime();
			rasterizer.render(list, x1, y1, pixels, w, h, w);
			long rastered = System.nanoTime();
			window.ensureSize(w, h);
			window.present(game.x() + x1, game.y() + y1, w, h, pixels, w);
			rasterNanos += rastered - start;
			presentNanos += System.nanoTime() - rastered;
			presents++;
			drawn = list;
			drawnX = x1;
			drawnY = y1;
			drawnW = w;
			drawnH = h;
		}

		private void hideWindow() {
			if (window != null && window.visible()) {
				window.hide();
				drawn = null;
			}
			shown = false;
		}

		private void releaseWindow() {
			if (window != null) {
				window.destroy();
				window = null;
				handle = 0L;
			}
			drawn = null;
			shown = false;
		}

		private void release() {
			try {
				releaseWindow();
			} catch (Throwable t) {
				LOGGER.warn("Could not release the private overlay", t);
			}
			rasterizer.close();
		}
	}
}
