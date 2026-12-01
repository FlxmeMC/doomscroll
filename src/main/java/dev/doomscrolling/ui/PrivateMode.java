package dev.doomscrolling.ui;

import dev.doomscrolling.browser.ShortsBrowserController;
import dev.doomscrolling.overlay.PixelSource;
import dev.doomscrolling.overlay.PrivateOverlay;
import dev.doomscrolling.overlay.RecordingCanvas;
import dev.doomscrolling.platform.McPlatform;
import dev.doomscrolling.platform.UiCanvas;
import dev.doomscrolling.web.FrameSource;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Decides where a frame goes: to the game, or (hide from capture) into the private overlay window.
 * When the overlay cannot be used nothing is drawn at all; it never falls back to the visible game, and only the
 * editor tells why.
 */
public final class PrivateMode {

	private static final Logger LOGGER = LoggerFactory.getLogger("doomscrolling");
	private static final long MIN_FRAME_NANOS = 14_000_000L;
	private static final long STALE_AFTER_MS = 300L;

	private static volatile Boolean supported;
	private static boolean checkStarted;

	private final ShortsBrowserController controller;
	private final PixelSource pixels = new PixelSource() {
		@Override
		public int[] argb(Object id) {
			return id instanceof FrameSource ? null : McPlatform.get().texturePixels(id);
		}

		@Override
		public int width(Object id) {
			return id instanceof FrameSource f ? f.width() : McPlatform.get().textureWidth(id);
		}

		@Override
		public int height(Object id) {
			return id instanceof FrameSource f ? f.height() : McPlatform.get().textureHeight(id);
		}

		@Override
		public FrameSource frames(Object id) {
			return id instanceof FrameSource f ? f : McPlatform.get().textureFrames(id);
		}
	};

	private PrivateOverlay overlay;
	private RecordingCanvas recording;
	private String failure;
	private long lastFrameNanos;
	private boolean shown;
	private long idleMs;
	private long lastTickMs;

	public PrivateMode(ShortsBrowserController controller) {
		this.controller = controller;
	}

	/** Starts finding out whether this PC supports it, so the answer is there when it is needed. */
	public static void prepare() {
		checking();
	}

	/** False as well while it is still being found out. */
	public static boolean isSupported() {
		return !checking() && supported;
	}

	/** Loading the native access takes a moment, so it happens once on its own thread. True until it is done. */
	public static boolean checking() {
		if (supported != null) {
			return false;
		}
		synchronized (PrivateMode.class) {
			if (!checkStarted) {
				checkStarted = true;
				Thread thread = new Thread(PrivateMode::check, "doomscrolling-overlay-check");
				thread.setDaemon(true);
				thread.start();
			}
		}
		return supported == null;
	}

	private static void check() {
		boolean result = false;
		try {
			result = PrivateOverlay.isSupported();
		} catch (Throwable t) {
			LOGGER.warn("Hide from capture is not available", t);
		}
		supported = result;
	}

	public boolean enabled() {
		return controller.config().hideFromCapture;
	}

	/** The user wants to stay hidden but the overlay does not work: draw nothing and take no clicks. */
	public boolean blocked() {
		return enabled() && failure != null;
	}

	/** Why the overlay does not work, or null. */
	public String failure() {
		return failure;
	}

	/** Gives the overlay another chance after the user asked for it. */
	public void retry() {
		failure = null;
		closeOverlay();
	}

	/** The canvas this frame should be drawn to, or null when nothing may be drawn now. */
	public UiCanvas begin(UiCanvas game) {
		if (!enabled()) {
			if (overlay != null || failure != null) {
				retry();
			}
			return game;
		}
		if (failure != null || checking()) {
			return null;
		}
		if (!isSupported()) {
			fail("It needs Windows 10 version 2004 or newer", null);
			return null;
		}
		long now = System.nanoTime();
		if (now - lastFrameNanos < MIN_FRAME_NANOS) {
			return null;
		}
		try {
			if (overlay == null) {
				overlay = new PrivateOverlay();
			}
			String reason = overlay.failure();
			if (reason != null) {
				fail(reason, null);
				return null;
			}
			lastFrameNanos = now;
			double scale = Minecraft.getInstance().getWindow().getGuiScale();
			recording = new RecordingCanvas(game.guiWidth(), game.guiHeight(), scale, pixels);
			return recording;
		} catch (Throwable t) {
			fail("The overlay window could not be created", t);
			return null;
		}
	}

	public void end() {
		RecordingCanvas done = recording;
		recording = null;
		if (done == null || overlay == null) {
			return;
		}
		try {
			overlay.submit(done.finish());
			shown = true;
			idleMs = 0L;
		} catch (Throwable t) {
			fail("The overlay window stopped working", t);
		}
	}

	/** Hides the overlay once frames stop coming (HUD off, F1, world closed). Lag alone does not hide it. */
	void tick() {
		long now = LunarDraw.nowMs();
		long step = Math.min(60L, Math.max(0L, now - lastTickMs));
		lastTickMs = now;
		if (!enabled()) {
			if (overlay != null || failure != null) {
				retry();
			}
			return;
		}
		if (!shown) {
			return;
		}
		idleMs += step;
		if (idleMs >= STALE_AFTER_MS) {
			hide();
		}
	}

	void hide() {
		if (!shown || overlay == null) {
			return;
		}
		shown = false;
		try {
			overlay.hide();
		} catch (Throwable t) {
			fail("The overlay window stopped working", t);
		}
	}

	private void fail(String reason, Throwable cause) {
		if (failure == null) {
			failure = reason == null || reason.isBlank() ? "Unknown problem" : reason;
			LOGGER.warn("[Doomscroll] Hide from capture does not work, the HUD stays hidden: {}", failure, cause);
		}
		closeOverlay();
	}

	private void closeOverlay() {
		PrivateOverlay old = overlay;
		overlay = null;
		recording = null;
		shown = false;
		if (old != null) {
			try {
				old.close();
			} catch (Throwable t) {
				LOGGER.warn("[Doomscroll] Could not close the overlay window", t);
			}
		}
	}

	void shutdown() {
		closeOverlay();
	}
}
