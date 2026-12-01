package dev.doomscrolling.web;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * One browser window with a screencast. Everything the owner asks for is remembered, so the page can be rebuilt
 * after a restart or crash of the browser. Methods may be called from any thread and never block on the browser.
 */
public final class WebPage {

	public enum Format { JPEG, PNG }

	public record Options(String name, int width, int height, double deviceScaleFactor, Format format, int quality,
			String initScript, String url) {
	}

	static final int MAX_MESSAGE_CHARS = 2 * 1024 * 1024;
	private static final String BLANK = "about:blank";
	private static final String HTML_ORIGIN = "https://page.doomscroll.invalid/";
	private static final String BINDING = "__dsSend";
	// Sent by every document that got its init script, so one that missed it is noticed. Never reaches listeners.
	private static final String INIT_MARK = "ds:init";
	/** Bridges announce a switch to another video with messages that start like this. */
	private static final String SWIPE_MARK = "ds:swipe:";
	private static final long SWIPE_FRAME_NANOS = 45_000_000L;
	private static final String INIT_PREFIX = "try{window.top===window&&window." + BINDING + "('" + INIT_MARK + "')}catch(e){}\n";
	// Freezing a page stops its tasks but not its media, so whatever plays is paused and later resumed. This may run
	// more than once in a row, and it ends the attempts of an earlier wake.
	private static final String PAUSE_MEDIA = """
			(() => {
				const before = Array.isArray(window.__dsPlaying) ? window.__dsPlaying : [];
				const playing = [...document.querySelectorAll('video,audio')].filter(m => !m.paused);
				const all = [...new Set([...before, ...playing])];
				Object.defineProperty(window, '__dsPlaying', { value: all, configurable: true, writable: true });
				playing.forEach(m => m.pause());
			})()""";
	// Sites still handle the hidden state when they wake up and may pause once more, so this tries a few times.
	private static final String RESUME_MEDIA = """
			(() => {
				const stopped = window.__dsPlaying;
				delete window.__dsPlaying;
				let waiting = Array.isArray(stopped) ? stopped : [];
				for (const delay of [0, 120, 400, 900]) {
					setTimeout(() => {
						if (document.hidden || window.__dsPlaying) {
							return;
						}
						waiting = waiting.filter(m => m.isConnected && m.paused);
						waiting.forEach(m => Promise.resolve(m.play()).catch(() => {}));
					}, delay);
				}
			})()""";
	private static final int MAX_PENDING_MESSAGES = 512;
	private static final long MAX_PENDING_CHARS = 16L * 1024 * 1024;
	private static final int MAX_QUEUED_EVALS = 128;
	private static final long MAX_QUEUED_EVAL_CHARS = 4L * 1024 * 1024;
	private static final long QUEUED_EVAL_TTL_NANOS = 30_000_000_000L;
	private static final long WATCHDOG_NANOS = 3_000_000_000L;
	private static final long EVAL_TIMEOUT_MS = 10_000L;
	private static final long LOAD_TIMEOUT_MS = 60_000L;
	private static final int PROBE_TICKS = 5;
	private static final int MAX_PROBE_MISSES = 2;
	private static final int FAILURES_UNTIL_HOME = 3;
	private static final int MAX_QUICK_FAILURES = 6;
	private static final long FAILURE_WINDOW_NANOS = 60_000_000_000L;
	private static final long SLOW_RETRY_MS = 30_000L;
	private static final int MAX_INIT_RELOADS = 2;

	private record QueuedEval(String js, long time) {
	}

	private final WebEngine engine;
	private final String name;
	private final Format format;
	private final int quality;
	private final FrameSource frames = new FrameSource();
	private final FrameStream stream;
	private final List<Consumer<String>> messageListeners = new CopyOnWriteArrayList<>();
	private final List<Consumer<String>> navigationListeners = new CopyOnWriteArrayList<>();
	private final AtomicInteger pendingMessages = new AtomicInteger();
	private final AtomicLong pendingChars = new AtomicLong();

	// Desired state, guarded by this.
	private int width;
	private int height;
	private double scale;
	private String initScript;
	private String html;
	private boolean active = true;
	private boolean closed;
	/** The address the owner asked for last, as opposed to where the site went from there. */
	private String home;

	// Browser state, guarded by this.
	private CdpConnection connection;
	private String targetId;
	private String sessionId;
	private int generation;
	private boolean attaching;
	private boolean setUp;
	private boolean frozen;
	private boolean casting;
	private int castSerial;
	private long firstFrameDelay;
	private boolean visibleSizeSupported = true;
	private boolean navigationDeferred;
	private boolean loadPending;
	private long loadStarted;
	private boolean errorPage;
	private boolean freezeAfterLoad;
	private String mainFrame;
	private boolean ready;
	private int htmlSerial;
	private String scriptId;
	private String installedScript;
	private boolean scriptBusy;
	private boolean loadAfterScript;
	private boolean initSeen;
	private int initReloads;
	private final Set<Long> foreignContexts = new HashSet<>();
	private CompletableFuture<Void> awake = CompletableFuture.completedFuture(null);
	private CompletableFuture<Void> loaded = CompletableFuture.completedFuture(null);
	private int probeTicks;
	private boolean probing;
	private int probeMisses;
	private int mouseButtons;
	private int failures;
	private boolean givenUp;
	private long lastFailure;
	private int networkRetries;
	private int navigationSerial;
	private int retrySerial;
	private final ArrayDeque<QueuedEval> evalQueue = new ArrayDeque<>();
	private long queuedEvalChars;
	private long lastEvalLog;

	/** Where the document is. */
	private volatile String url;
	/** The address of a navigation until its document is here; meanwhile the old document may still change its own. */
	private volatile String requested;
	private volatile boolean loading;

	WebPage(WebEngine engine, Options o) {
		this.engine = engine;
		this.name = o.name() == null || o.name().isBlank() ? "page" : o.name();
		this.width = clampSize(o.width());
		this.height = clampSize(o.height());
		this.scale = clampScale(o.deviceScaleFactor());
		this.format = o.format() == null ? Format.JPEG : o.format();
		this.quality = Math.max(1, Math.min(100, o.quality() <= 0 ? 85 : o.quality()));
		this.initScript = o.initScript() == null ? "" : o.initScript();
		this.url = allowedUrl(o.url()) ? o.url() : BLANK;
		this.home = url;
		this.stream = new FrameStream(name, engine.acks(), frames, this::refreshScreencast);
	}

	public void setInitScript(String js) {
		synchronized (this) {
			String next = js == null ? "" : js;
			if (next.equals(initScript)) {
				return;
			}
			initScript = next;
			if (attached()) {
				syncInitScript();
			}
		}
	}

	/** Replaces the document with the given markup. The page gets its own origin and sends no referrer. */
	public void setHtml(String markup) {
		synchronized (this) {
			html = markup == null ? "" : markup;
			url = BLANK;
			requested = null;
			home = BLANK;
			reviveIfGivenUp();
			startLoad();
		}
	}

	public void navigate(String target) {
		if (!allowedUrl(target)) {
			WebEngine.LOGGER.warn("[{}] refused to open {}", name, target);
			return;
		}
		synchronized (this) {
			html = null;
			requested = target;
			home = target;
			networkRetries = 0;
			initReloads = 0;
			reviveIfGivenUp();
			startLoad();
		}
	}

	public void reload() {
		synchronized (this) {
			reviveIfGivenUp();
			if (!attached() || frozen || navigationDeferred || loadPending || requested != null || html != null) {
				startLoad();
			} else {
				reloadDocument();
			}
		}
	}

	public String url() {
		String next = requested;
		return next != null ? next : url;
	}

	public boolean loading() {
		return loading;
	}

	public void eval(String js) {
		CdpConnection c;
		String s;
		synchronized (this) {
			if (closed || js == null) {
				return;
			}
			if (!attached() || !ready) {
				queueEval(js);
				return;
			}
			c = connection;
			s = sessionId;
		}
		evaluate(c, s, js);
	}

	/**
	 * Completes with the value as text (JSON for objects), or null for undefined and null. Never completes on the
	 * socket thread.
	 */
	public CompletableFuture<String> evalString(String js) {
		CompletableFuture<String> result = new CompletableFuture<>();
		int attempt;
		CompletableFuture<Void> gate;
		synchronized (this) {
			attempt = generation;
			gate = CompletableFuture.allOf(awake, loaded);
		}
		// Chrome only answers once the page is awake and a document on its way has arrived.
		gate.whenComplete((done, error) -> query(js, attempt, true, result));
		return result;
	}

	private void query(String js, int attempt, boolean mayRetry, CompletableFuture<String> result) {
		CdpConnection c;
		String s;
		synchronized (this) {
			c = attached() && generation == attempt ? connection : null;
			s = sessionId;
		}
		if (c == null) {
			result.completeExceptionally(new IllegalStateException("Page is not attached"));
			return;
		}
		JsonObject params = new JsonObject();
		params.addProperty("expression", js);
		params.addProperty("returnByValue", true);
		params.addProperty("awaitPromise", true);
		c.send(s, "Runtime.evaluate", params, EVAL_TIMEOUT_MS).whenComplete((response, error) -> {
			if (mayRetry && error != null && documentReplaced(error)) {
				query(js, attempt, false, result);
				return;
			}
			engine.dispatch(() -> {
				if (error != null) {
					result.completeExceptionally(error);
				} else if (response.has("exceptionDetails")) {
					result.completeExceptionally(new IllegalStateException(describe(response)));
				} else {
					JsonElement value = CdpMessages.object(response, "result").get("value");
					result.complete(value == null || value.isJsonNull() ? null
							: value.isJsonPrimitive() ? value.getAsString() : value.toString());
				}
			});
		});
	}

	private static boolean documentReplaced(Throwable error) {
		String text = String.valueOf(error.getMessage());
		return text.contains("context was destroyed") || text.contains("Cannot find context")
				|| text.contains("navigated or closed");
	}

	/** Listeners run on the engine's callback thread. */
	public void onMessage(Consumer<String> listener) {
		messageListeners.add(listener);
	}

	/** Listeners run on the engine's callback thread. */
	public void onNavigated(Consumer<String> listener) {
		navigationListeners.add(listener);
	}

	public void resize(int cssW, int cssH, double deviceScaleFactor) {
		synchronized (this) {
			int w = clampSize(cssW);
			int h = clampSize(cssH);
			double s = clampScale(deviceScaleFactor);
			if (w == width && h == height && s == scale) {
				return;
			}
			width = w;
			height = h;
			scale = s;
			if (attached()) {
				applyMetrics();
				if (casting) {
					restartScreencast(true);
				}
			}
		}
	}

	public void setFrameRate(int fps) {
		stream.setFrameRate(fps);
	}

	public void setActive(boolean value) {
		synchronized (this) {
			if (active == value || closed) {
				return;
			}
			active = value;
			if (value) {
				reviveIfGivenUp();
			}
			if (!attached()) {
				return;
			}
			if (value) {
				wakeLifecycle();
				startScreencast(true);
				if (navigationDeferred) {
					startLoad();
				}
			} else {
				if (loadPending && html == null) {
					// Otherwise the new document would commit, and play, while nobody sees it.
					abandonLoad();
				}
				sleep();
			}
		}
	}

	public FrameSource frames() {
		return frames;
	}

	public void mouseMove(double x, double y) {
		mouse("mouseMoved", x, y, -1, 0, 0);
	}

	public void mouseDown(double x, double y, int button) {
		mouse("mousePressed", x, y, button, 0, 0);
	}

	public void mouseUp(double x, double y, int button) {
		mouse("mouseReleased", x, y, button, 0, 0);
	}

	public void wheel(double x, double y, double dx, double dy) {
		mouse("mouseWheel", x, y, -1, dx, dy);
	}

	public void close() {
		synchronized (this) {
			if (closed) {
				return;
			}
			closed = true;
			if (connection != null && targetId != null) {
				closeTarget(connection, targetId);
			}
			clearBrowserState();
			evalQueue.clear();
			queuedEvalChars = 0;
		}
		stream.close();
		engine.removePage(this);
	}

	/** Called when the browser became ready; also retries after a failure. */
	void attach(CdpConnection c) {
		int attempt;
		synchronized (this) {
			if (closed || c.isClosed() || connection == c && (attaching || sessionId != null)) {
				return;
			}
			clearBrowserState();
			connection = c;
			attaching = true;
			attempt = ++generation;
		}
		JsonObject create = new JsonObject();
		create.addProperty("url", BLANK);
		create.addProperty("newWindow", true);
		create.addProperty("width", width);
		create.addProperty("height", height);
		c.send(null, "Target.createTarget", create).thenCompose(created -> {
			String target = CdpMessages.string(created, "targetId");
			synchronized (this) {
				if (generation != attempt || closed) {
					closeTarget(c, target);
					throw new IllegalStateException("superseded");
				}
				targetId = target;
				mainFrame = target;
			}
			JsonObject attach = new JsonObject();
			attach.addProperty("targetId", target);
			attach.addProperty("flatten", true);
			return c.send(null, "Target.attachToTarget", attach);
		}).whenComplete((attached, error) -> {
			if (error != null) {
				lost(attempt, error.getMessage());
			} else {
				onAttached(c, attempt, CdpMessages.string(attached, "sessionId"));
			}
		});
	}

	/** Forget the browser side without closing it; a later attach rebuilds everything. */
	void detach() {
		synchronized (this) {
			clearBrowserState();
		}
	}

	boolean ownsTarget(String id) {
		synchronized (this) {
			return id.equals(targetId);
		}
	}

	/** A window was asked for and is not known yet. */
	boolean creating() {
		synchronized (this) {
			return attaching && targetId == null;
		}
	}

	void onTargetCrashed() {
		int attempt;
		synchronized (this) {
			attempt = generation;
			if (failures >= FAILURES_UNTIL_HOME && html == null && System.nanoTime() - lastFailure < FAILURE_WINDOW_NANOS) {
				// Wherever the site went from there may be what crashes it.
				url = home;
				requested = null;
			}
		}
		lost(attempt, "the page crashed");
	}

	/** Called about once per second. */
	void watchdog(boolean discardConsole) {
		synchronized (this) {
			if (!attached()) {
				return;
			}
			// A page that should be live but shows no frames gets its screencast restarted.
			if (casting && System.nanoTime() - stream.lastFrame() > WATCHDOG_NANOS) {
				restartScreencast(false);
			}
			if (discardConsole) {
				post("Runtime.discardConsoleEntries", null);
			}
			// Pages do not answer while a document is on its way.
			boolean overdue = System.nanoTime() - loadStarted > LOAD_TIMEOUT_MS * 1_000_000L;
			if (loadPending && overdue) {
				keepDocument(navigationSerial);
			}
			if (active && !frozen && (overdue || !loading && !loadPending) && !probing && ++probeTicks % PROBE_TICKS == 0) {
				probe();
			}
		}
	}

	/** A renderer stuck in an endless loop never goes away by itself. */
	private void probe() {
		int attempt = generation;
		probing = true;
		JsonObject params = new JsonObject();
		params.addProperty("expression", "1");
		connection.send(sessionId, "Runtime.evaluate", params).whenComplete((response, error) -> {
			synchronized (this) {
				if (generation != attempt) {
					return;
				}
				probing = false;
				probeMisses = error instanceof TimeoutException ? probeMisses + 1 : 0;
				if (probeMisses < MAX_PROBE_MISSES) {
					return;
				}
			}
			lost(attempt, "the page does not respond");
		});
	}

	private void onAttached(CdpConnection c, int attempt, String session) {
		synchronized (this) {
			if (generation != attempt || closed) {
				return;
			}
			attaching = false;
			sessionId = session;
			c.register(session, new SessionHandler(attempt));
			// Chrome crashes the new page when anything else races with the switch to emulated focus.
			c.send(session, "Emulation.setFocusEmulationEnabled", flag(true))
					.whenComplete((response, error) -> setUp(attempt));
		}
	}

	/**
	 * Chrome hands the session state to the renderer of the next document only after it was confirmed, so a document
	 * that commits earlier would miss its scripts. Nothing is loaded until every step was answered.
	 */
	private void setUp(int attempt) {
		synchronized (this) {
			if (generation != attempt || closed) {
				return;
			}
			JsonObject binding = new JsonObject();
			binding.addProperty("name", BINDING);
			installedScript = initScript;
			CompletableFuture<JsonObject> script = addScript(installedScript);
			CompletableFuture.allOf(
					connection.send(sessionId, "Page.enable", null),
					// Bindings only appear in pages while the runtime domain is on.
					connection.send(sessionId, "Runtime.enable", null),
					connection.send(sessionId, "Runtime.addBinding", binding),
					applyMetrics(),
					script).whenComplete((done, error) -> {
				if (error != null) {
					lost(attempt, "set up failed: " + error.getMessage());
				} else {
					live(attempt, scriptIdOf(script.join()));
				}
			});
		}
	}

	private void live(int attempt, String script) {
		synchronized (this) {
			if (generation != attempt || closed) {
				return;
			}
			setUp = true;
			scriptId = script;
			syncInitScript();
			applyMetrics();
			if (active) {
				startScreencast(true);
				startLoad();
			} else if (html != null) {
				// Local markup is silent and cheap, load it now so it is ready when shown; freezing follows the load.
				startLoad();
			} else {
				navigationDeferred = true;
				sleep();
			}
		}
	}

	private void lost(int attempt, String reason) {
		long delay;
		CdpConnection c;
		synchronized (this) {
			if (generation != attempt || closed) {
				return;
			}
			c = connection;
			String target = targetId;
			clearBrowserState();
			if (c == null || c.isClosed() || !engine.isCurrent(c)) {
				return;
			}
			if (target != null) {
				closeTarget(c, target);
			}
			long now = System.nanoTime();
			failures = now - lastFailure > FAILURE_WINDOW_NANOS ? 1 : failures + 1;
			lastFailure = now;
			givenUp = failures > MAX_QUICK_FAILURES;
			delay = givenUp ? SLOW_RETRY_MS : Math.min(8000L, 250L << failures);
		}
		WebEngine.LOGGER.warn("[{}] page lost ({}), recreating in {} ms", name, reason, delay);
		engine.timer().schedule(() -> {
			if (engine.isCurrent(c)) {
				attach(c);
			}
		}, delay, TimeUnit.MILLISECONDS);
	}

	/** An explicit request does not wait for the slow retry of a page that kept failing. */
	private void reviveIfGivenUp() {
		CdpConnection c = engine.connection();
		if (givenUp && connection == null && c != null && !closed) {
			givenUp = false;
			failures = 0;
			attach(c);
		}
	}

	private void clearBrowserState() {
		if (connection != null && sessionId != null) {
			connection.unregister(sessionId);
		}
		generation++;
		connection = null;
		targetId = null;
		sessionId = null;
		attaching = false;
		setUp = false;
		casting = false;
		frozen = false;
		ready = false;
		loading = false;
		errorPage = false;
		freezeAfterLoad = false;
		mainFrame = null;
		navigationDeferred = false;
		scriptId = null;
		installedScript = null;
		scriptBusy = false;
		loadAfterScript = false;
		initSeen = false;
		foreignContexts.clear();
		awake = CompletableFuture.completedFuture(null);
		endLoad();
		probing = false;
		probeMisses = 0;
		mouseButtons = 0;
	}

	private boolean attached() {
		return setUp && sessionId != null && !closed;
	}

	private void startLoad() {
		loading = true;
		ready = false;
		if (!attached()) {
			return;
		}
		if (!active && html == null) {
			navigationDeferred = true;
			return;
		}
		if (scriptBusy) {
			loadAfterScript = true;
			return;
		}
		if (frozen) {
			wakeLifecycle();
		}
		int serial = beginLoad();
		String target = requested;
		JsonObject params = new JsonObject();
		if (html != null) {
			JsonObject pattern = new JsonObject();
			pattern.addProperty("urlPattern", HTML_ORIGIN + "*");
			JsonArray patterns = new JsonArray();
			patterns.add(pattern);
			JsonObject fetch = new JsonObject();
			fetch.add("patterns", patterns);
			post("Fetch.enable", fetch);
			params.addProperty("url", HTML_ORIGIN + ++htmlSerial);
		} else {
			if (htmlSerial > 0) {
				post("Fetch.disable", null);
			}
			params.addProperty("url", url());
		}
		connection.send(sessionId, "Page.navigate", params, LOAD_TIMEOUT_MS).whenComplete((response, error) -> {
			String failure = error != null ? String.valueOf(error.getMessage()) : CdpMessages.string(response, "errorText");
			if (!failure.isEmpty()) {
				navigationFailed(serial, failure);
				return;
			}
			arrived(target);
			if (CdpMessages.string(response, "loaderId").isEmpty()) {
				keepDocument(serial);
			}
		});
	}

	/** The browser is done with a navigation: its document is here or about to commit. */
	private void arrived(String target) {
		synchronized (this) {
			if (target == null || requested != target) {
				return;
			}
			if (loadPending) {
				url = target;
			}
			requested = null;
		}
	}

	private void reloadDocument() {
		loading = true;
		ready = false;
		if (scriptBusy) {
			loadAfterScript = true;
			return;
		}
		beginLoad();
		post("Page.reload", null);
	}

	private int beginLoad() {
		navigationDeferred = false;
		loadAfterScript = false;
		loadPending = true;
		loadStarted = System.nanoTime();
		if (loaded.isDone()) {
			loaded = new CompletableFuture<>();
		}
		return ++navigationSerial;
	}

	private void endLoad() {
		loadPending = false;
		loaded.complete(null);
	}

	/** Stops a load in flight; it starts over when the page is shown again. */
	private void abandonLoad() {
		endLoad();
		navigationSerial++;
		navigationDeferred = true;
		post("Page.stopLoading", null);
	}

	/** The load ended without a new document. */
	private void keepDocument(int serial) {
		synchronized (this) {
			if (serial == navigationSerial && attached() && loadPending) {
				endLoad();
				loading = false;
				if (!errorPage) {
					markReady();
				}
			}
		}
	}

	private void navigationFailed(int serial, String reason) {
		synchronized (this) {
			if (serial != navigationSerial || !attached() || retrySerial == serial) {
				return;
			}
			if (reason.contains("ERR_ABORTED")) {
				arrived(requested);
				keepDocument(serial);
				return;
			}
			loading = false;
			endLoad();
			if (html != null) {
				return;
			}
			retrySerial = serial;
			long delay = Math.min(30L, 2L << Math.min(4, networkRetries++));
			WebEngine.LOGGER.warn("[{}] could not load {}: {}", name, url(), reason);
			engine.timer().schedule(() -> {
				synchronized (this) {
					if (serial == navigationSerial) {
						startLoad();
					}
				}
			}, delay, TimeUnit.SECONDS);
		}
	}

	private void wakeLifecycle() {
		JsonObject state = new JsonObject();
		state.addProperty("state", "active");
		awake = CompletableFuture.allOf(
				connection.send(sessionId, "Page.setWebLifecycleState", state),
				connection.send(sessionId, "Emulation.setFocusEmulationEnabled", flag(true)));
		evaluate(connection, sessionId, RESUME_MEDIA);
		frozen = false;
		probeMisses = 0;
	}

	private void sleep() {
		if (casting) {
			post("Page.stopScreencast", null);
			casting = false;
		}
		if (!frozen) {
			evaluate(connection, sessionId, PAUSE_MEDIA);
			// Emulated focus keeps a page visible, and a visible page never freezes.
			post("Emulation.setFocusEmulationEnabled", flag(false));
			JsonObject state = new JsonObject();
			state.addProperty("state", "frozen");
			post("Page.setWebLifecycleState", state);
			frozen = true;
		}
	}

	/** Freezing belongs to a document, so one that arrives while the page sleeps has to be frozen itself. */
	private void sleepAgain() {
		JsonObject state = new JsonObject();
		state.addProperty("state", "active");
		post("Page.setWebLifecycleState", state);
		frozen = false;
		sleep();
	}

	private void startScreencast(boolean resetPacer) {
		stream.started(resetPacer);
		if (resetPacer) {
			stream.suspect();
		}
		firstFrameDelay = 500;
		castSerial++;
		castNow();
	}

	private void castNow() {
		checkFirstFrame(stream.lastFrame(), castSerial);
		JsonObject params = new JsonObject();
		params.addProperty("format", format.name().toLowerCase(Locale.ROOT));
		if (format == Format.JPEG) {
			params.addProperty("quality", quality);
		}
		params.addProperty("maxWidth", pixelWidth());
		params.addProperty("maxHeight", pixelHeight());
		params.addProperty("everyNthFrame", 1);
		post("Page.startScreencast", params);
		casting = true;
	}

	/** A page without any change on screen sometimes ignores the first start. */
	private void checkFirstFrame(long started, int serial) {
		engine.acks().schedule(System.nanoTime() + firstFrameDelay * 1_000_000L, () -> {
			if (stream.lastFrame() - started > 0) {
				return;
			}
			synchronized (this) {
				if (attached() && casting && castSerial == serial) {
					firstFrameDelay = Math.min(8000L, firstFrameDelay * 2);
					post("Page.stopScreencast", null);
					castNow();
				}
			}
		});
	}

	private int pixelWidth() {
		return (int) Math.round(width * outputScale());
	}

	private int pixelHeight() {
		return (int) Math.round(height * outputScale());
	}

	private double outputScale() {
		return visibleSizeSupported ? scale : 1.0;
	}

	private void restartScreencast(boolean resetPacer) {
		post("Page.stopScreencast", null);
		startScreencast(resetPacer);
	}

	private void refreshScreencast() {
		synchronized (this) {
			if (attached() && casting) {
				restartScreencast(false);
			}
		}
	}

	/** The future never fails; a size that could not be applied is no reason to give the page up. */
	private CompletableFuture<?> applyMetrics() {
		JsonObject params = new JsonObject();
		params.addProperty("width", width);
		params.addProperty("height", height);
		params.addProperty("deviceScaleFactor", scale);
		params.addProperty("mobile", false);
		if (!visibleSizeSupported) {
			return connection.send(sessionId, "Emulation.setDeviceMetricsOverride", params).handle((response, error) -> null);
		}
		// The device scale factor alone never reaches the screencast: the view keeps its CSS size in pixels. So the
		// view gets the size in device pixels and the page is drawn into it at the same scale.
		params.addProperty("scale", scale);
		params.addProperty("dontSetVisibleSize", true);
		post("Emulation.setDeviceMetricsOverride", params);
		JsonObject size = new JsonObject();
		size.addProperty("width", pixelWidth());
		size.addProperty("height", pixelHeight());
		return connection.send(sessionId, "Emulation.setVisibleSize", size).handle((response, error) -> {
			if (error != null && String.valueOf(error.getMessage()).contains("wasn't found")) {
				synchronized (this) {
					visibleSizeSupported = false;
					if (attached()) {
						applyMetrics();
					}
				}
			}
			return null;
		});
	}

	/** One replacement at a time, the new script is in place before the old one goes, and loads wait for it. */
	private void syncInitScript() {
		if (scriptBusy || initScript.equals(installedScript)) {
			return;
		}
		scriptBusy = true;
		int attempt = generation;
		String source = initScript;
		addScript(source).whenComplete((response, error) -> {
			synchronized (this) {
				if (generation != attempt || closed) {
					return;
				}
				scriptBusy = false;
				if (error != null) {
					WebEngine.LOGGER.warn("[{}] could not replace the page script: {}", name, error.getMessage());
				} else {
					removeScript(scriptId);
					scriptId = scriptIdOf(response);
					installedScript = source;
					syncInitScript();
				}
				if (!scriptBusy && loadAfterScript) {
					startLoad();
				}
			}
		});
	}

	private CompletableFuture<JsonObject> addScript(String source) {
		if (source.isEmpty()) {
			return CompletableFuture.completedFuture(new JsonObject());
		}
		JsonObject add = new JsonObject();
		add.addProperty("source", INIT_PREFIX + source);
		return connection.send(sessionId, "Page.addScriptToEvaluateOnNewDocument", add);
	}

	private void removeScript(String id) {
		if (id != null) {
			JsonObject remove = new JsonObject();
			remove.addProperty("identifier", id);
			post("Page.removeScriptToEvaluateOnNewDocument", remove);
		}
	}

	private static String scriptIdOf(JsonObject response) {
		String id = CdpMessages.string(response, "identifier");
		return id.isEmpty() ? null : id;
	}

	private static JsonObject flag(boolean enabled) {
		JsonObject params = new JsonObject();
		params.addProperty("enabled", enabled);
		return params;
	}

	private void post(String method, JsonObject params) {
		connection.post(sessionId, method, params);
	}

	static void closeTarget(CdpConnection c, String target) {
		JsonObject params = new JsonObject();
		params.addProperty("targetId", target);
		c.post(null, "Target.closeTarget", params);
	}

	private void mouse(String type, double x, double y, int button, double dx, double dy) {
		synchronized (this) {
			if (!attached() || frozen || !Double.isFinite(x) || !Double.isFinite(y)
					|| !Double.isFinite(dx) || !Double.isFinite(dy)) {
				return;
			}
			int bit = button == 1 ? 2 : button == 2 ? 4 : 1;
			if (type.equals("mousePressed")) {
				mouseButtons |= bit;
			} else if (type.equals("mouseReleased")) {
				mouseButtons &= ~bit;
			}
			JsonObject params = new JsonObject();
			params.addProperty("type", type);
			params.addProperty("x", x * outputScale());
			params.addProperty("y", y * outputScale());
			params.addProperty("buttons", mouseButtons);
			if (button >= 0) {
				params.addProperty("button", button == 1 ? "right" : button == 2 ? "middle" : "left");
				params.addProperty("clickCount", 1);
			} else if (type.equals("mouseMoved") && mouseButtons != 0) {
				params.addProperty("button", (mouseButtons & 1) != 0 ? "left" : (mouseButtons & 2) != 0 ? "right" : "middle");
			} else if (type.equals("mouseWheel")) {
				params.addProperty("deltaX", dx);
				params.addProperty("deltaY", dy);
			}
			post("Input.dispatchMouseEvent", params);
		}
	}

	private void evaluate(CdpConnection c, String s, String js) {
		JsonObject params = new JsonObject();
		// The trailing expression keeps results from being retained as remote objects.
		params.addProperty("expression", js + "\n;void 0");
		params.addProperty("objectGroup", "ds");
		c.send(s, "Runtime.evaluate", params).whenComplete((response, error) -> {
			if (error == null && response.has("exceptionDetails")) {
				logEvalFailure(describe(response));
				JsonObject release = new JsonObject();
				release.addProperty("objectGroup", "ds");
				c.post(s, "Runtime.releaseObjectGroup", release);
			}
		});
	}

	private void logEvalFailure(String text) {
		synchronized (this) {
			long now = System.nanoTime();
			if (lastEvalLog != 0 && now - lastEvalLog < 10_000_000_000L) {
				return;
			}
			lastEvalLog = now;
		}
		WebEngine.LOGGER.warn("[{}] script failed: {}", name, text);
	}

	private static String describe(JsonObject response) {
		JsonObject details = CdpMessages.object(response, "exceptionDetails");
		String text = CdpMessages.string(CdpMessages.object(details, "exception"), "description");
		if (text.isEmpty()) {
			text = CdpMessages.string(details, "text");
		}
		return text.length() > 500 ? text.substring(0, 500) : text;
	}

	private void markReady() {
		ready = true;
		long now = System.nanoTime();
		QueuedEval next;
		while ((next = evalQueue.poll()) != null) {
			if (html != null || now - next.time < QUEUED_EVAL_TTL_NANOS) {
				evaluate(connection, sessionId, next.js);
			}
		}
		queuedEvalChars = 0;
	}

	private void queueEval(String js) {
		long now = System.nanoTime();
		if (js.length() > MAX_QUEUED_EVAL_CHARS) {
			return;
		}
		QueuedEval oldest;
		while ((oldest = evalQueue.peek()) != null && (evalQueue.size() >= MAX_QUEUED_EVALS
				|| queuedEvalChars + js.length() > MAX_QUEUED_EVAL_CHARS
				|| html == null && now - oldest.time >= QUEUED_EVAL_TTL_NANOS)) {
			queuedEvalChars -= evalQueue.poll().js.length();
		}
		evalQueue.add(new QueuedEval(js, now));
		queuedEvalChars += js.length();
	}

	/** Pages are untrusted: neither one huge message nor a flood of them may fill the heap of the game. */
	private void deliver(String message) {
		int chars = message.length();
		if (chars > MAX_MESSAGE_CHARS || messageListeners.isEmpty() || pendingMessages.get() >= MAX_PENDING_MESSAGES
				|| pendingChars.get() + chars > MAX_PENDING_CHARS) {
			return;
		}
		pendingMessages.incrementAndGet();
		pendingChars.addAndGet(chars);
		engine.dispatch(() -> {
			pendingMessages.decrementAndGet();
			pendingChars.addAndGet(-chars);
			for (Consumer<String> listener : messageListeners) {
				listener.accept(message);
			}
		});
	}

	/** Returns false when the new document has no init script and is loaded again. */
	private boolean checkInitScript() {
		if (initSeen) {
			initReloads = 0;
			return true;
		}
		if (html != null || installedScript == null || installedScript.isEmpty() || !url.startsWith("http")
				|| initReloads >= MAX_INIT_RELOADS) {
			return true;
		}
		initReloads++;
		WebEngine.LOGGER.warn("[{}] the document missed its script, loading it again", name);
		reloadDocument();
		return false;
	}

	private void navigated(String next) {
		url = next;
		engine.dispatch(() -> {
			for (Consumer<String> listener : navigationListeners) {
				listener.accept(next);
			}
		});
	}

	private final class SessionHandler implements CdpConnection.Session {

		private final int attempt;

		private SessionHandler(int attempt) {
			this.attempt = attempt;
		}

		@Override
		public void onEvent(String method, JsonObject params) {
			synchronized (WebPage.this) {
				if (generation != attempt || closed) {
					return;
				}
				switch (method) {
					case "Runtime.executionContextCreated" -> contextCreated(CdpMessages.object(params, "context"));
					case "Runtime.executionContextDestroyed" ->
							foreignContexts.remove(CdpMessages.number(params, "executionContextId"));
					case "Runtime.executionContextsCleared" -> foreignContexts.clear();
					default -> {
						if (attached()) {
							onPageEvent(method, params);
						}
					}
				}
			}
		}

		private void onPageEvent(String method, JsonObject params) {
			switch (method) {
				case "Runtime.bindingCalled" -> bindingCalled(params);
				case "Page.frameNavigated" -> {
					JsonObject frame = CdpMessages.object(params, "frame");
					if (!frame.has("parentId")) {
						committed(frame);
					}
				}
				case "Page.navigatedWithinDocument" -> {
					String next = CdpMessages.string(params, "url");
					if (isMainFrame(params) && html == null && allowedUrl(next) && !next.startsWith(HTML_ORIGIN)) {
						navigated(next);
					}
				}
				case "Page.frameStartedLoading" -> {
					if (isMainFrame(params)) {
						loading = true;
						loadStarted = System.nanoTime();
					}
				}
				case "Page.frameStoppedLoading" -> {
					if (isMainFrame(params)) {
						loading = false;
						stream.suspect();
						if (!active && freezeAfterLoad) {
							freezeAfterLoad = false;
							sleepAgain();
						}
					}
				}
				case "Page.domContentEventFired" -> {
					stream.suspect();
					if (!loadPending && !errorPage && checkInitScript()) {
						markReady();
					}
				}
				case "Page.javascriptDialogOpening" -> {
					JsonObject answer = new JsonObject();
					answer.addProperty("accept", "beforeunload".equals(CdpMessages.string(params, "type")));
					post("Page.handleJavaScriptDialog", answer);
				}
				case "Fetch.requestPaused" -> fulfill(params);
				default -> {
				}
			}
		}

		/** Only the page itself may talk to the owner, not the frames embedded in it. */
		private void contextCreated(JsonObject context) {
			JsonObject data = CdpMessages.object(context, "auxData");
			if ("true".equals(CdpMessages.string(data, "isDefault")) && isMainFrame(data)) {
				initSeen = false;
			} else {
				foreignContexts.add(CdpMessages.number(context, "id"));
			}
		}

		private void bindingCalled(JsonObject params) {
			if (!BINDING.equals(CdpMessages.string(params, "name"))
					|| foreignContexts.contains(CdpMessages.number(params, "executionContextId"))) {
				return;
			}
			String payload = CdpMessages.string(params, "payload");
			if (payload.equals(INIT_MARK)) {
				initSeen = true;
			} else if (payload.startsWith(SWIPE_MARK)) {
				// Handled here on the socket thread, so no frame of the new video can overtake it.
				swipe(payload.substring(SWIPE_MARK.length()));
			} else {
				deliver(payload);
			}
		}

		/** "1" or "-1" when the page is about to show the next or previous video, "@time" once it does. */
		private void swipe(String value) {
			try {
				if (value.startsWith("@")) {
					frames.switched(Double.parseDouble(value.substring(1)));
					stream.rush();
					askForNewVideo(0);
				} else {
					frames.hold(Integer.parseInt(value) < 0 ? -1 : 1);
					stream.rush();
				}
			} catch (NumberFormatException e) {
				WebEngine.LOGGER.debug("[{}] bad swipe message", name);
			}
		}

		/** The browser may have skipped the frame that shows the new video, a new start sends it again. */
		private void askForNewVideo(int tries) {
			FrameSource.Transition transition = frames.transition();
			engine.acks().schedule(System.nanoTime() + SWIPE_FRAME_NANOS, () -> {
				if (transition != null && transition == frames.transition() && !transition.arrived()) {
					refreshScreencast();
					if (tries < 3) {
						askForNewVideo(tries + 1);
					}
				}
			});
		}

		private void committed(JsonObject frame) {
			String id = CdpMessages.string(frame, "id");
			if (!id.equals(mainFrame)) {
				mainFrame = id;
				foreignContexts.clear();
			}
			mouseButtons = 0;
			endLoad();
			errorPage = !CdpMessages.string(frame, "unreachableUrl").isEmpty();
			if (errorPage) {
				ready = false;
				navigationFailed(navigationSerial, "the site can not be reached");
				return;
			}
			networkRetries = 0;
			String next = CdpMessages.string(frame, "url") + CdpMessages.string(frame, "urlFragment");
			if (html == null && allowedUrl(next) && !next.startsWith(HTML_ORIGIN) && !next.equals(BLANK)) {
				navigated(next);
			}
			freezeAfterLoad = !active;
			if (!active && html == null) {
				sleepAgain();
			}
		}

		@Override
		public void onFrame(byte[] buffer, int offset, int length, long ackId, double timeMs) {
			CdpConnection c;
			String s;
			synchronized (WebPage.this) {
				if (generation != attempt || connection == null) {
					return;
				}
				c = connection;
				s = sessionId;
			}
			stream.accept(buffer, offset, length, timeMs, () -> {
				JsonObject ack = new JsonObject();
				ack.addProperty("sessionId", ackId);
				c.post(s, "Page.screencastFrameAck", ack);
			});
		}

		@Override
		public void onDetached() {
			lost(attempt, "detached");
		}

		private boolean isMainFrame(JsonObject params) {
			return CdpMessages.string(params, "frameId").equals(mainFrame);
		}

		private void fulfill(JsonObject params) {
			String requested = CdpMessages.string(CdpMessages.object(params, "request"), "url");
			JsonObject answer = new JsonObject();
			answer.addProperty("requestId", CdpMessages.string(params, "requestId"));
			boolean document = html != null && requested.equals(HTML_ORIGIN + htmlSerial);
			answer.addProperty("responseCode", document ? 200 : 404);
			JsonArray headers = new JsonArray();
			headers.add(header("Content-Type", document ? "text/html; charset=utf-8" : "text/plain"));
			headers.add(header("Referrer-Policy", "no-referrer"));
			headers.add(header("Cache-Control", "no-store"));
			answer.add("responseHeaders", headers);
			answer.addProperty("body", document
					? Base64.getEncoder().encodeToString(html.getBytes(StandardCharsets.UTF_8)) : "");
			post("Fetch.fulfillRequest", answer);
		}

		private JsonObject header(String key, String value) {
			JsonObject header = new JsonObject();
			header.addProperty("name", key);
			header.addProperty("value", value);
			return header;
		}
	}

	static boolean allowedUrl(String url) {
		if (url == null) {
			return false;
		}
		String lower = url.trim().toLowerCase(Locale.ROOT);
		return lower.startsWith("https://") || lower.startsWith("http://") || lower.equals(BLANK);
	}

	private static int clampSize(int value) {
		return Math.max(16, Math.min(4096, value));
	}

	private static double clampScale(double value) {
		return Double.isFinite(value) && value > 0 ? Math.max(0.25, Math.min(4.0, value)) : 1.0;
	}
}
