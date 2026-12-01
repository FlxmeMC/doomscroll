package dev.doomscrolling.web;

import com.google.gson.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Runs an installed Chromium family browser headless and drives it over the DevTools protocol. All lifecycle work
 * happens on one control thread; public methods return immediately except close, which is bounded.
 */
public final class WebEngine implements AutoCloseable {

	public enum Status { STOPPED, STARTING, NO_BROWSER, INSTALLING, READY, SIGN_IN, FAILED }

	static final Logger LOGGER = LoggerFactory.getLogger("doomscrolling-web");
	private static final long START_TIMEOUT_MS = 30_000L;
	private static final long PROFILE_TIMEOUT_MS = 8_000L;
	private static final int MAX_CRASHES = 5;
	private static final int MAX_LAUNCH_FAILURES = 3;
	/** Leaves room for the game. */
	private static final int UPDATE_BYTES_PER_SECOND = 1024 * 1024;
	private static final int PROBE_TICKS = 5;
	private static final long PROBE_TIMEOUT_MS = 10_000L;
	private static final int MAX_PROBE_MISSES = 2;
	private static final long UNOWNED_WINDOW_MS = 1_000L;
	private static final String SIGN_IN_TEXT = "Sign in with the browser window, then close it";
	private static final long CRASH_WINDOW_NANOS = 120_000_000_000L;
	private static final long CLOSE_BUDGET_MS = 2_200L;
	private static final String BUSY = "Already running in another Minecraft";

	private final WebEngineOptions options;
	private final BrowserInstaller installer;
	private final ScheduledThreadPoolExecutor control = DaemonThreads.executor("web-control");
	private final ScheduledThreadPoolExecutor timer = DaemonThreads.executor("web-timer");
	private final ScheduledThreadPoolExecutor callbacks = DaemonThreads.executor("web-events");
	private final AckScheduler acks = new AckScheduler();
	private final List<WebPage> pages = new CopyOnWriteArrayList<>();
	private final List<Consumer<Status>> statusListeners = new CopyOnWriteArrayList<>();
	private final ArrayDeque<Long> crashes = new ArrayDeque<>();
	/** Browsers that never got going since the last explicit start. Control thread only, like the counter. */
	private final Set<Path> unusable = new HashSet<>();
	private int launchFailures;

	private final Object stateLock = new Object();
	private volatile Status status = Status.STOPPED;
	private volatile String detail = "";
	private volatile String browserPath;
	private volatile float installProgress;
	private int ticks;
	private volatile boolean probing;
	private volatile int probeMisses;
	private volatile boolean updateChecked;
	private volatile boolean closed;
	private volatile boolean finishRequested;

	private volatile ProfileGuard guard;
	private volatile Path profile;
	private volatile BrowserProcess process;
	private volatile BrowserProcess signInProcess;
	private volatile ProcessHandle signInMain;
	private volatile CdpConnection connection;

	public WebEngine(WebEngineOptions options) {
		this.options = options;
		this.browserPath = options.browserPathOverride();
		this.profile = options.dataDir().resolve("profile");
		this.installer = new BrowserInstaller(options.dataDir());
		timer.scheduleWithFixedDelay(this::tick, 1000, 1000, TimeUnit.MILLISECONDS);
	}

	public Status status() {
		return status;
	}

	public String statusDetail() {
		return detail;
	}

	public float installProgress() {
		return installProgress;
	}

	public void start() {
		synchronized (stateLock) {
			if (closed || status != Status.STOPPED && status != Status.FAILED && status != Status.NO_BROWSER) {
				return;
			}
			setStatus(Status.STARTING, "Starting the browser");
		}
		control.execute(() -> {
			forgetFailures();
			guarded(this::startHeadless);
		});
	}

	/** Replaces the configured browser for the next start. Empty means find one. */
	public void setBrowserPath(String path) {
		browserPath = path == null ? "" : path.trim();
	}

	public void installBrowser() {
		synchronized (stateLock) {
			if (closed || status != Status.STOPPED && status != Status.FAILED && status != Status.NO_BROWSER) {
				return;
			}
			installProgress = 0f;
			setStatus(Status.INSTALLING, "Downloading Chrome for Testing");
		}
		control.execute(() -> guarded(() -> {
			if (!lockData()) {
				fail(BUSY);
				return;
			}
			try {
				installer.install(value -> installProgress = (float) value, () -> closed, 0, true);
			} catch (IOException e) {
				LOGGER.error("Browser download failed", e);
				setStatus(Status.FAILED, "Browser download failed: " + e.getMessage());
				return;
			}
			setStatus(Status.STARTING, "Starting the browser");
			forgetFailures();
			startHeadless();
		}));
	}

	private void forgetFailures() {
		crashes.clear();
		launchFailures = 0;
		unusable.clear();
	}

	public WebPage createPage(WebPage.Options o) {
		WebPage page = new WebPage(this, o);
		pages.add(page);
		CdpConnection current = connection;
		if (current != null && status == Status.READY) {
			page.attach(current);
		}
		return page;
	}

	public boolean openSignInWindow(String url) {
		if (!WebPage.allowedUrl(url) || url.equals("about:blank")) {
			return false;
		}
		synchronized (stateLock) {
			if (closed || status != Status.READY && status != Status.FAILED || guard == null) {
				return false;
			}
			finishRequested = false;
			setStatus(Status.SIGN_IN, SIGN_IN_TEXT);
		}
		control.execute(() -> guarded(() -> runSignIn(url)));
		return true;
	}

	public void finishSignIn() {
		finishRequested = true;
	}

	/** Listeners run on the engine's callback thread. */
	public void addStatusListener(Consumer<Status> l) {
		statusListeners.add(l);
	}

	@Override
	public void close() {
		synchronized (stateLock) {
			if (closed) {
				return;
			}
			closed = true;
		}
		long end = System.nanoTime() + CLOSE_BUDGET_MS * 1_000_000L;
		control.shutdownNow();
		CdpConnection c = connection;
		if (c != null) {
			c.post(null, "Browser.close", null);
		}
		try {
			ProcessHandle visible = signInMain;
			if (visible != null) {
				ProfileGuard.requestClose(visible);
				BrowserProcess.awaitExit(visible, remaining(end));
			}
			BrowserProcess running = process;
			if (running != null && c != null) {
				running.awaitExit(remaining(end));
			}
			// The control thread stops at its next wait; without this a launch in progress could be missed.
			control.awaitTermination(Math.max(200L, remaining(end)), TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		connection = null;
		if (c != null) {
			c.close();
		}
		BrowserProcess headless = process;
		if (headless != null) {
			headless.kill();
		}
		// A visible window that is still busy stays: ending it by force would cost the user the fresh session.
		BrowserProcess window = signInProcess;
		if (window != null) {
			window.release();
		}
		for (WebPage page : pages) {
			page.close();
		}
		pages.clear();
		ProfileGuard g = guard;
		if (g != null) {
			g.close();
			guard = null;
		}
		timer.shutdownNow();
		acks.close();
		synchronized (stateLock) {
			status = Status.STOPPED;
			detail = "";
		}
		for (Consumer<Status> listener : statusListeners) {
			callbacks.execute(() -> listener.accept(Status.STOPPED));
		}
		callbacks.shutdown();
	}

	ScheduledThreadPoolExecutor timer() {
		return timer;
	}

	AckScheduler acks() {
		return acks;
	}

	/** Null while no browser is connected. */
	CdpConnection connection() {
		return closed ? null : connection;
	}

	boolean isCurrent(CdpConnection c) {
		return !closed && connection == c;
	}

	void removePage(WebPage page) {
		pages.remove(page);
	}

	void dispatch(Runnable task) {
		callbacks.execute(() -> {
			try {
				task.run();
			} catch (Throwable e) {
				LOGGER.error("Page listener failed", e);
			}
		});
	}

	private interface Task {
		void run() throws IOException, InterruptedException;
	}

	private void guarded(Task task) {
		if (closed) {
			return;
		}
		try {
			task.run();
		} catch (InterruptedException e) {
			LOGGER.debug("Browser work interrupted");
		} catch (Throwable e) {
			if (closed) {
				LOGGER.debug("Browser work ended by close", e);
				return;
			}
			LOGGER.error("Browser engine failed", e);
			fail(message(e));
		}
	}

	private void startHeadless() throws IOException, InterruptedException {
		setStatus(Status.STARTING, "Starting the browser");
		BrowserLocator.Browser browser = findBrowser();
		if (browser == null) {
			String configured = browserPath;
			setStatus(Status.NO_BROWSER, configured.isEmpty()
					? "No Chrome, Edge or other Chromium browser was found" : "No browser at " + configured);
			return;
		}
		if (!lockData()) {
			fail(BUSY);
			return;
		}
		use(browser);
		guard.evictLeftovers();
		if (!guard.awaitFree(PROFILE_TIMEOUT_MS)) {
			fail("The browser profile is in use by another process");
			return;
		}
		LOGGER.info("Starting {} headless", browser.kind().label);
		BrowserProcess started;
		try {
			started = BrowserProcess.launchHeadless(browser.path(), profile, options.extraArgs());
		} catch (IOException e) {
			LOGGER.warn("Could not start {}", browser.kind().label, e);
			launchFailed(null, browser, message(e));
			return;
		}
		process = started;
		boolean success = false;
		try {
			BrowserProcess.Endpoint endpoint = started.awaitEndpoint(profile, START_TIMEOUT_MS, () -> closed);
			if (closed) {
				return;
			}
			if (endpoint == null) {
				launchFailed(started, browser, started.treeAlive() ? "did not answer in time" : "closed right after the start");
				return;
			}
			ConnectionListener listener = new ConnectionListener(started);
			CdpConnection c = CdpConnection.connect(endpoint.port(), endpoint.path(), listener);
			launchFailures = 0;
			probeMisses = 0;
			probing = false;
			connection = c;
			JsonObject discover = new JsonObject();
			discover.addProperty("discover", true);
			c.send(null, "Target.setDiscoverTargets", discover).thenRun(listener::discovered);
			JsonObject downloads = new JsonObject();
			downloads.addProperty("behavior", "deny");
			c.post(null, "Browser.setDownloadBehavior", downloads);
			success = true;
			if (c.isClosed()) {
				return;
			}
			if (setStatus(Status.READY, "")) {
				for (WebPage page : pages) {
					page.attach(c);
				}
			}
			if (browser.kind() == BrowserLocator.Kind.DOWNLOADED) {
				installer.keep(browser.path(), unusable);
				updateDownloaded();
			}
		} catch (IOException e) {
			success = true;
			launchFailed(started, browser, message(e));
		} finally {
			if (!success && process == started) {
				process = null;
				started.kill();
			}
		}
	}

	/** One game at a time works with the data directory. */
	private boolean lockData() throws IOException {
		if (guard == null) {
			guard = ProfileGuard.acquire(options.dataDir(), profile);
		}
		return guard != null;
	}

	private void use(BrowserLocator.Browser browser) throws IOException {
		// A browser that only stands in for a broken one must not touch, and possibly convert, its profile. Another
		// downloaded version is the same browser.
		boolean preferred = browser.kind() == BrowserLocator.Kind.DOWNLOADED
				? unusable.stream().allMatch(installer::owns) : unusable.isEmpty();
		String name = preferred ? "profile" : "profile-" + browser.kind().name().toLowerCase(Locale.ROOT);
		profile = BrowserLocator.isSnap(browser.path())
				? Path.of(System.getProperty("user.home", "."), "snap", browser.path().getFileName().toString(),
						"common", "doomscroll-" + name)
				: options.dataDir().resolve(name);
		Files.createDirectories(profile);
		guard.use(profile, browser.path());
	}

	private BrowserLocator.Browser findBrowser() {
		Path downloaded = installer.installed(unusable);
		BrowserLocator locator = BrowserLocator.system(downloaded);
		String override = browserPath;
		if (override.isEmpty()) {
			return locator.find(unusable);
		}
		BrowserLocator.Browser browser = locator.resolveOverride(override);
		if (browser == null && downloaded != null) {
			LOGGER.warn("No browser at {}, using the downloaded one", override);
			return new BrowserLocator.Browser(BrowserLocator.Kind.DOWNLOADED, downloaded);
		}
		return browser;
	}

	/** Chrome for Testing has no updater, and this one may hold signed in sessions. The next start uses the result. */
	private void updateDownloaded() {
		if (updateChecked || !installer.updateDue()) {
			return;
		}
		updateChecked = true;
		DaemonThreads.start("web-update", () -> {
			try {
				installer.install(value -> {
				}, () -> closed, UPDATE_BYTES_PER_SECOND, false);
			} catch (IOException e) {
				LOGGER.warn("The browser could not be updated: {}", message(e));
			} catch (InterruptedException e) {
				LOGGER.debug("Browser update cancelled");
			}
		});
	}

	/** Runs on the control thread when a browser never offered its DevTools; without a process it did not even start. */
	private void launchFailed(BrowserProcess lost, BrowserLocator.Browser browser, String reason) {
		if (closed || process != lost) {
			return;
		}
		if (lost != null) {
			dropHeadless(lost);
		}
		String text = browser.kind().label + ": " + reason;
		if (++launchFailures >= MAX_LAUNCH_FAILURES) {
			launchFailures = 0;
			if (!tryAnother(browser)) {
				if (browserPath.isEmpty() && installer.installed() != null) {
					// Offers the download again, which replaces what is there.
					LOGGER.warn("The browser can not be used: {}", text);
					setStatus(Status.NO_BROWSER, "The downloaded browser does not start");
				} else {
					fail("The browser can not be used: " + text);
				}
				return;
			}
			crashes.clear();
		}
		restart(text);
	}

	private boolean tryAnother(BrowserLocator.Browser broken) {
		if (browserPath.isEmpty() || broken.kind() == BrowserLocator.Kind.DOWNLOADED) {
			unusable.add(broken.path());
			if (findBrowser() != null) {
				LOGGER.warn("{} can not be used, trying another browser", broken.kind().label);
				return true;
			}
			unusable.clear();
		}
		return false;
	}

	/** Runs on the control thread after a headless browser went away without being asked to. */
	private void lostBrowser(BrowserProcess lost, String reason) {
		if (closed || lost == null || process != lost) {
			return;
		}
		dropHeadless(lost);
		restart(reason);
	}

	private void restart(String reason) {
		long now = System.nanoTime();
		crashes.add(now);
		while (!crashes.isEmpty() && now - crashes.peek() > CRASH_WINDOW_NANOS) {
			crashes.poll();
		}
		synchronized (stateLock) {
			if (status == Status.SIGN_IN) {
				// The visible window is about to take over.
				return;
			}
			if (crashes.size() < MAX_CRASHES) {
				setStatus(Status.STARTING, "Restarting the browser");
			}
		}
		if (crashes.size() >= MAX_CRASHES) {
			fail("The browser keeps stopping: " + reason);
			return;
		}
		long delay = Math.min(8000L, 250L << crashes.size());
		LOGGER.warn("Browser lost ({}), restarting in {} ms", reason, delay);
		control.schedule(() -> {
			if (status == Status.STARTING && process == null) {
				guarded(this::startHeadless);
			}
		}, delay, TimeUnit.MILLISECONDS);
	}

	private void dropHeadless(BrowserProcess old) {
		CdpConnection c = connection;
		connection = null;
		process = null;
		for (WebPage page : pages) {
			page.detach();
		}
		if (c != null) {
			c.close();
		}
		old.kill();
	}

	private void runSignIn(String url) throws IOException, InterruptedException {
		// A crash right before may have been reported after the request.
		setStatus(Status.SIGN_IN, SIGN_IN_TEXT);
		BrowserLocator.Browser browser = findBrowser();
		BrowserProcess headless = process;
		if (headless != null) {
			CdpConnection c = connection;
			connection = null;
			for (WebPage page : pages) {
				page.detach();
			}
			if (c != null) {
				// A regular close writes cookies to disk, so the visible window sees the same session.
				c.post(null, "Browser.close", null);
				headless.awaitExit(5000);
			}
			dropHeadless(headless);
		}
		if (browser != null) {
			use(browser);
		}
		if (browser == null || !guard.awaitFree(PROFILE_TIMEOUT_MS)) {
			fail("The sign-in window could not be opened: the browser profile is busy");
			return;
		}
		if (closed) {
			return;
		}
		BrowserProcess visible;
		try {
			visible = BrowserProcess.launchVisible(browser.path(), profile, url);
		} catch (IOException e) {
			LOGGER.error("Could not open the sign-in window", e);
			fail("The sign-in window could not be opened: " + e.getMessage());
			return;
		}
		signInMain = visible.handle();
		signInProcess = visible;
		if (closed && visible.handle() != null) {
			ProfileGuard.requestClose(visible.handle());
		}
		long started = System.nanoTime();
		boolean windowSeen = waitForSignIn(visible);
		if (closed) {
			return;
		}
		// Only Windows tells whether there was a window at all; elsewhere a quick user looks the same as a failure.
		boolean instant = WindowsNative.available() && System.nanoTime() - started < 1_500_000_000L
				&& !finishRequested && !windowSeen;
		signInProcess = null;
		signInMain = null;
		visible.release();
		if (!guard.awaitFree(PROFILE_TIMEOUT_MS)) {
			guard.evictLeftovers();
		}
		if (instant) {
			fail("The sign-in window could not be opened: the browser closed right away");
			return;
		}
		startHeadless();
	}

	/**
	 * Returns when the visible browser is gone, with true when a window was noticed. The browser may replace its own
	 * process, for an update or because the executable is only a launcher, so the profile decides and not the process
	 * that was started.
	 */
	private boolean waitForSignIn(BrowserProcess visible) throws InterruptedException {
		boolean windowSeen = false;
		long windowlessSince = 0;
		long closeAsked = 0;
		long firstAsk = 0;
		long mainGone = 0;
		long looked = 0;
		while (!closed) {
			long now = System.nanoTime();
			ProcessHandle main = signInMain;
			if (main == null || !main.isAlive()) {
				boolean used = guard.inUse();
				if ((used || visible.treeAlive() || mainGone != 0) && (looked == 0 || now - looked > 400_000_000L)) {
					looked = now;
					ProcessHandle next = guard.visibleMain();
					if (next != null) {
						signInMain = next;
						mainGone = 0;
						windowlessSince = 0;
						continue;
					}
				}
				mainGone = mainGone == 0 ? now : mainGone;
				long gone = now - mainGone;
				if (!used && (!visible.treeAlive() && gone > 500_000_000L || gone > 3_000_000_000L)
						|| finishRequested && gone > 20_000_000_000L) {
					// Helpers that outlive the browser are only in the way.
					visible.kill();
					return windowSeen;
				}
			} else {
				boolean abandoned = false;
				if (WindowsNative.available()) {
					if (WindowsNative.hasVisibleWindow(main.pid())) {
						windowSeen = true;
						windowlessSince = 0;
					} else if (windowSeen) {
						windowlessSince = windowlessSince == 0 ? now : windowlessSince;
						abandoned = now - windowlessSince > 4_000_000_000L;
					}
				}
				if ((finishRequested || abandoned) && (closeAsked == 0 || now - closeAsked > 2_000_000_000L)) {
					closeAsked = now;
					firstAsk = firstAsk == 0 ? now : firstAsk;
					ProfileGuard.requestClose(main);
				}
				if (abandoned && now - windowlessSince > 12_000_000_000L
						|| finishRequested && firstAsk != 0 && now - firstAsk > 20_000_000_000L) {
					LOGGER.warn("The sign-in browser does not close by itself, stopping it");
					main.destroyForcibly();
					visible.kill();
					return windowSeen;
				}
			}
			Thread.sleep(150);
		}
		return windowSeen;
	}

	private void fail(String reason) {
		BrowserProcess old = process;
		if (old != null) {
			dropHeadless(old);
		}
		if (setStatus(Status.FAILED, reason)) {
			LOGGER.warn("Browser engine failed: {}", reason);
		}
	}

	private boolean setStatus(Status next, String text) {
		synchronized (stateLock) {
			if (closed) {
				return false;
			}
			detail = text == null ? "" : text;
			if (status == next) {
				return true;
			}
			status = next;
		}
		for (Consumer<Status> listener : statusListeners) {
			dispatch(() -> listener.accept(next));
		}
		return true;
	}

	private void tick() {
		CdpConnection c = connection;
		if (c == null) {
			return;
		}
		try {
			c.expireRequests();
			boolean discardConsole = ++ticks % 60 == 0;
			for (WebPage page : pages) {
				page.watchdog(discardConsole);
			}
			if (ticks % PROBE_TICKS == 0 && !probing) {
				probe(c);
			}
		} catch (RuntimeException e) {
			LOGGER.error("Browser check failed", e);
		}
	}

	/** A browser that hangs keeps its socket open, so it has to be asked. */
	private void probe(CdpConnection c) {
		BrowserProcess asked = process;
		probing = true;
		c.send(null, "Browser.getVersion", null, PROBE_TIMEOUT_MS).whenComplete((response, error) -> {
			if (connection != c) {
				return;
			}
			probing = false;
			probeMisses = error instanceof TimeoutException ? probeMisses + 1 : 0;
			if (probeMisses >= MAX_PROBE_MISSES) {
				control.execute(() -> lostBrowser(asked, "the browser does not respond"));
			}
		});
	}

	private static long remaining(long endNanos) {
		return Math.max(0L, (endNanos - System.nanoTime()) / 1_000_000L);
	}

	private static String message(Throwable e) {
		return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
	}

	private final class ConnectionListener implements CdpConnection.Listener {

		private final BrowserProcess owner;
		private volatile boolean discovered;

		private ConnectionListener(BrowserProcess owner) {
			this.owner = owner;
		}

		/** Windows reported before this came with the browser. */
		private void discovered() {
			discovered = true;
		}

		@Override
		public void onEvent(String method, JsonObject params) {
			switch (method) {
				case "Target.targetCrashed" -> {
					String target = CdpMessages.string(params, "targetId");
					LOGGER.debug("Target crashed {}", params);
					for (WebPage page : pages) {
						if (page.ownsTarget(target)) {
							page.onTargetCrashed();
						}
					}
				}
				case "Target.targetCreated" -> windowOpened(CdpMessages.object(params, "targetInfo"));
				default -> {
				}
			}
		}

		@Override
		public void onClosed(String reason) {
			control.execute(() -> lostBrowser(owner, reason));
		}

		/** Windows opened by a page, or whose creation was given up, would run unseen forever. */
		private void windowOpened(JsonObject info) {
			CdpConnection c = connection;
			if (c == null || !CdpMessages.string(info, "type").equals("page")) {
				return;
			}
			String target = CdpMessages.string(info, "targetId");
			if (!CdpMessages.string(info, "openerId").isEmpty()) {
				WebPage.closeTarget(c, target);
			} else if (discovered) {
				closeUnowned(c, target);
			}
		}

		private void closeUnowned(CdpConnection c, String target) {
			timer.schedule(() -> {
				if (!isCurrent(c) || pages.stream().anyMatch(page -> page.ownsTarget(target))) {
					return;
				}
				if (pages.stream().anyMatch(WebPage::creating)) {
					closeUnowned(c, target);
				} else {
					WebPage.closeTarget(c, target);
				}
			}, UNOWNED_WINDOW_MS, TimeUnit.MILLISECONDS);
		}
	}
}
