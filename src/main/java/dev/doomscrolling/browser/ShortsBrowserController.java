package dev.doomscrolling.browser;

import dev.doomscrolling.config.DoomscrollingConfig;
import dev.doomscrolling.config.DoomscrollingConfig.FeedPlatform;
import dev.doomscrolling.config.ToggleGuard;
import dev.doomscrolling.platform.McPlatform;
import dev.doomscrolling.platform.VideoTexture;
import dev.doomscrolling.ui.ActionFeedbackOverlay;
import dev.doomscrolling.ui.ActionFeedbackOverlay.FeedbackType;
import dev.doomscrolling.ui.KeyHints;
import dev.doomscrolling.ui.LunarDraw;
import dev.doomscrolling.ui.PrivateMode;
import dev.doomscrolling.web.FrameSource;
import dev.doomscrolling.web.WebEngine;
import dev.doomscrolling.web.WebPage;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Owns the feed page and everything the HUD needs to know about it. Public methods run on the render
 * thread; page and engine callbacks arrive on engine threads and only touch volatile or atomic state.
 */
public final class ShortsBrowserController {

	private static final Logger LOGGER = LoggerFactory.getLogger("doomscrolling");
	private static final long TOAST_DURATION_MS = 1800L;
	private static final long LONG_TOAST_DURATION_MS = 4000L;
	private static final long UNFOCUSED_GRACE_MS = 1000L;
	private static final long NO_PAGE_TIMEOUT_MS = 25_000L;
	private static final long SILENT_PAGE_MS = 7_000L;
	private static final long DEAD_PAGE_MS = 10_000L;
	private static final int MAX_SILENT_RELOADS = 2;
	private static final long TICK_GAP_MS = 2_000L;
	private static final long OFF_SITE_MS = 4_000L;
	private static final long RESYNC_MS = 4_000L;
	private static final long OPTIMISTIC_MS = 450L;
	private static final long STEP_INTERVAL_MS = 220L;
	private static final long TOGGLE_INTERVAL_MS = 160L;
	private static final long CONFIG_PUSH_MS = 60L;
	private static final long SAVE_DELAY_MS = 700L;
	private static final long SEEK_INTERVAL_MS = 90L;
	/** Sites may pause once more while waking up, so playing is asked for again after these delays. */
	private static final long[] WAKE_RETRY_MS = {300L, 900L, 1_800L};

	/** What the card shows instead of the video. */
	public enum Gate {
		NONE, STARTING, NO_BROWSER, INSTALLING, FAILED, SIGN_IN, LOGIN, LOAD_FAILED
	}

	private enum Power {
		ACTIVE, SLOW, ASLEEP
	}

	private final DoomscrollingConfig config;
	private final WebEngine engine;
	private final CommentsController comments;
	private final AtomicReference<ShortsState> state;
	private final ActionFeedbackOverlay feedbackOverlay = new ActionFeedbackOverlay();
	private final ShortsState.FeedMonitor monitor = new ShortsState.FeedMonitor();
	private final ToggleGuard toggles = new ToggleGuard();
	private final UserPause userPause = new UserPause();

	private volatile WebPage feedPage;
	private VideoTexture feedTexture;
	private VideoTexture outgoingTexture;
	private Runnable tickListener = () -> { };
	private Runnable shutdownListener = () -> { };

	private volatile FeedPlatform activePlatform;
	private WebEngine.Status handledStatus = WebEngine.Status.STOPPED;
	private volatile Power power = Power.ACTIVE;
	private long unfocusedSinceMs = 0L;
	private int appliedFps = -1;
	private int appliedW = 0;
	private int appliedH = 0;
	private long lastTickMs = 0L;
	private long wokeAtMs = 0L;
	private int wakeRetries = WAKE_RETRY_MS.length;
	private boolean closed = false;

	private volatile boolean heldLiked = false;
	private volatile long likedHoldUntilMs = 0L;
	private volatile long timeHoldUntilMs = 0L;

	private volatile String toastMessage = "";
	private volatile long toastExpiresAtMs = 0L;
	private volatile String pageUrl = "";
	private volatile boolean documentChanged = false;
	private volatile boolean signInHappened = false;
	private int silentReloads = 0;
	private volatile long offSiteSinceMs = 0L;

	private long lastStepMs = 0L;
	private long lastPlayToggleMs = 0L;
	private long lastLikeMs = 0L;
	private long lastResyncMs = 0L;
	private long lastConfigPushMs = 0L;
	private boolean configPushPending = false;
	private boolean initScriptDirty = false;
	private long saveDueMs = 0L;
	private long lastSeekMs = 0L;
	private float pendingSeek = -1.0f;

	private final Object logLock = new Object();
	private long lastBridgeLogMs = 0L;
	private int bridgeLogBurst = 0;

	public ShortsBrowserController(DoomscrollingConfig config, WebEngine engine) {
		this.config = config;
		this.engine = engine;
		this.activePlatform = config.activePlatform();
		this.state = new AtomicReference<>(ShortsState.initialFor(activePlatform));
		this.comments = new CommentsController(this, engine);
		engine.addStatusListener(this::onEngineStatus);
	}

	public DoomscrollingConfig config() {
		return config;
	}

	public WebEngine engine() {
		return engine;
	}

	public CommentsController comments() {
		return comments;
	}

	public ShortsState state() {
		return state.get();
	}

	public ActionFeedbackOverlay feedback() {
		return feedbackOverlay;
	}

	public boolean isCommentsOpen() {
		return comments.isOpen();
	}

	public void setLifecycleListeners(Runnable onTick, Runnable onShutdown) {
		this.tickListener = onTick;
		this.shutdownListener = onShutdown;
	}

	// ------------------------------------------------------------------ frames

	public FrameSource feedFrames() {
		return feedPage != null ? feedPage.frames() : null;
	}

	public boolean hasFeedFrame() {
		return feedPage != null && feedPage.frames().sequence() > 0L;
	}

	/** Uploads the newest frame and returns the texture id, or null while there is none. */
	public Object uploadFeedTexture() {
		if (feedPage == null) return null;
		if (feedTexture == null) {
			feedTexture = McPlatform.get().createVideoTexture("feed");
		}
		feedTexture.update(feedPage.frames());
		return feedTexture.ready() ? feedTexture.id() : null;
	}

	/** The last picture of the video that is sliding out, or null. */
	public Object uploadOutgoingTexture(FrameSource outgoing) {
		if (outgoingTexture == null) {
			outgoingTexture = McPlatform.get().createVideoTexture("outgoing");
		}
		outgoingTexture.update(outgoing);
		return outgoingTexture.ready() ? outgoingTexture.id() : null;
	}

	public boolean isFirstShortLoaded() {
		return monitor.loaded();
	}

	public float loadingOverlayAlpha() {
		if (!monitor.loaded()) {
			return 1.0f;
		}
		long elapsed = LunarDraw.nowMs() - monitor.loadedAtMs();
		if (elapsed >= 280L) {
			return 0.0f;
		}
		float t = Math.max(0.0f, elapsed / 280.0f);
		return 1.0f - t * t;
	}

	/** Forgets everything about the video that was playing. A pause by the user outlives a browser restart. */
	private void resetPlayback() {
		state.set(ShortsState.initialFor(activePlatform));
		offSiteSinceMs = 0L;
		silentReloads = 0;
		likedHoldUntilMs = 0L;
		timeHoldUntilMs = 0L;
		pendingSeek = -1.0f;
	}

	private void loadFeed() {
		monitor.begin(LunarDraw.nowMs());
		resetPlayback();
		userPause.clear();
		comments.reset();
		lastResyncMs = LunarDraw.nowMs() - RESYNC_MS + 1500L;
		flushInitScript();
		String url = config.effectiveStartUrl();
		pageUrl = url;
		feedPage.navigate(url);
	}

	public Gate gate() {
		return switch (engine.status()) {
			case STOPPED, STARTING -> Gate.STARTING;
			case NO_BROWSER -> Gate.NO_BROWSER;
			case INSTALLING -> Gate.INSTALLING;
			case FAILED -> Gate.FAILED;
			case SIGN_IN -> Gate.SIGN_IN;
			case READY -> pageGate();
		};
	}

	private Gate pageGate() {
		long now = LunarDraw.nowMs();
		if (monitor.gated(now)) {
			return Gate.LOGIN;
		}
		if (offSiteSinceMs > 0L && now - offSiteSinceMs >= OFF_SITE_MS) {
			return Gate.LOGIN;
		}
		if (feedPage != null && power != Power.ASLEEP && monitor.silentMs(now) >= NO_PAGE_TIMEOUT_MS) {
			return Gate.LOAD_FAILED;
		}
		return Gate.NONE;
	}

	/** The user clicked the prompt the card shows for the current gate. Returns true when the editor should open. */
	public boolean activateGate() {
		switch (gate()) {
			case NO_BROWSER -> findBrowser();
			case FAILED -> startBrowser();
			case SIGN_IN -> engine.finishSignIn();
			case LOAD_FAILED -> openShortsFeed();
			case LOGIN -> {
				return true;
			}
			default -> {
			}
		}
		return false;
	}

	/** A configured browser that is missing would stay missing after a download, so it is only looked for again. */
	public void findBrowser() {
		if (config.browserPath.isEmpty()) {
			engine.installBrowser();
		} else {
			startBrowser();
		}
	}

	/** Looks for a browser again, also at a path that was corrected meanwhile. */
	public void startBrowser() {
		engine.setBrowserPath(config.refreshBrowserPath());
		engine.start();
	}

	// ------------------------------------------------------------------ toasts

	public String activeToast() {
		String message = toastMessage;
		return message.isEmpty() || LunarDraw.nowMs() > toastExpiresAtMs ? null : message;
	}

	public void showToast(String message) {
		showToast(message, TOAST_DURATION_MS);
	}

	private void showToast(String message, long durationMs) {
		this.toastExpiresAtMs = LunarDraw.nowMs() + durationMs;
		this.toastMessage = message == null ? "" : message;
	}

	// ------------------------------------------------------------------ tick and power

	public void tick(Minecraft minecraft, boolean overlayOpen) {
		boolean inWorld = minecraft.level != null;
		boolean wanted = overlayOpen || (inWorld && config.hudVisible);
		boolean focused = minecraft.isWindowActive();
		long now = LunarDraw.nowMs();
		if (now - lastTickMs > TICK_GAP_MS) {
			monitor.excuseSilence(now);
		}
		lastTickMs = now;

		if (!closed && feedPage == null && wanted && focused) {
			createFeedPage();
		}
		if (feedPage != null) {
			handleStatusChange();
			updatePower(inWorld, wanted, focused);
			if (documentChanged) {
				documentChanged = false;
				pushConfig();
				feedPage.setFrameRate(appliedFps);
			}
			resumeAfterWake(now);
			if (power == Power.ACTIVE) {
				applyResolution();
				maintainPage();
			}
			comments.tick(state.get(), power == Power.ACTIVE && wanted);
		}
		flushPending(false);
		tickListener.run();
	}

	private void createFeedPage() {
		engine.start();
		monitor.begin(LunarDraw.nowMs());
		resetPlayback();
		userPause.clear();
		appliedW = config.qualityPreset.width();
		appliedH = config.qualityPreset.height();
		String url = config.effectiveStartUrl();
		pageUrl = url;
		state.set(ShortsState.initialFor(activePlatform).withUrl(url, true));
		initScriptDirty = false;
		feedPage = engine.createPage(new WebPage.Options(
				"feed", appliedW, appliedH, 1.0, WebPage.Format.JPEG, 85, BridgeScripts.initScript(config), url));
		feedPage.onMessage(this::onFeedMessage);
		feedPage.onNavigated(this::onFeedNavigated);
		appliedFps = -1;
		applyFps(config.browserFps);
	}

	private void handleStatusChange() {
		WebEngine.Status now = engine.status();
		if (now == handledStatus) return;
		WebEngine.Status before = handledStatus;
		handledStatus = now;
		if (now == WebEngine.Status.READY) {
			if (signInHappened) {
				signInHappened = false;
				loadFeed();
			} else {
				// Not a new load of ours: the engine already opened the last url, its document may be here.
				monitor.restart(LunarDraw.nowMs());
				resetPlayback();
				comments.reset();
			}
			feedPage.setActive(power != Power.ASLEEP);
			comments.onEngineReady();
			if (comments.isOpen()) {
				lastResyncMs = LunarDraw.nowMs() - RESYNC_MS + 1500L;
			}
		} else if (before == WebEngine.Status.READY) {
			monitor.restart(LunarDraw.nowMs());
			resetPlayback();
		}
	}

	private void updatePower(boolean inWorld, boolean wanted, boolean focused) {
		long now = LunarDraw.nowMs();
		Power target;
		if (!wanted) {
			unfocusedSinceMs = 0L;
			target = config.pauseWhenHidden || !inWorld ? Power.ASLEEP : Power.SLOW;
		} else if (focused) {
			unfocusedSinceMs = 0L;
			target = Power.ACTIVE;
		} else {
			if (unfocusedSinceMs == 0L) {
				unfocusedSinceMs = now;
			}
			target = config.pauseWhenHidden && now - unfocusedSinceMs >= UNFOCUSED_GRACE_MS ? Power.ASLEEP : Power.SLOW;
		}
		setPower(target);
	}

	private void setPower(Power target) {
		Power before = power;
		if (target == before || feedPage == null) return;
		power = target;
		if (target == Power.ASLEEP) {
			flushSeek(true);
			state.updateAndGet(s -> s.withPaused(true, System.nanoTime()));
			feedPage.eval(BridgeScripts.bridgeCall("setPaused", true));
			feedPage.setActive(false);
			return;
		}
		applyFps(target == Power.SLOW ? 1 : config.browserFps);
		if (before == Power.ASLEEP) {
			feedPage.setActive(true);
			wokeAtMs = LunarDraw.nowMs();
			wakeRetries = 0;
			monitor.excuseSilence(wokeAtMs);
			pushConfig();
			if (!userPause.paused()) {
				callBridge("setPaused", false);
			}
		}
	}

	private void resumeAfterWake(long now) {
		if (power == Power.ASLEEP || wakeRetries >= WAKE_RETRY_MS.length || now - wokeAtMs < WAKE_RETRY_MS[wakeRetries]) {
			return;
		}
		wakeRetries++;
		ShortsState current = state.get();
		if (!userPause.paused() && current.paused() && !current.botGateDetected()) {
			callBridge("setPaused", false);
		}
	}

	private void applyResolution() {
		int w = config.qualityPreset.width();
		int h = config.qualityPreset.height();
		if (w != appliedW || h != appliedH) {
			appliedW = w;
			appliedH = h;
			feedPage.resize(w, h, 1.0);
		}
	}

	private void applyFps(int fps) {
		int clamped = Math.max(1, Math.min(60, fps));
		if (feedPage != null && clamped != appliedFps) {
			appliedFps = clamped;
			feedPage.setFrameRate(clamped);
		}
	}

	private void maintainPage() {
		long now = LunarDraw.nowMs();
		if (engine.status() != WebEngine.Status.READY) {
			monitor.excuseSilence(now);
			return;
		}
		applyFps(config.browserFps);
		monitor.expireLoading(now);
		long silent = monitor.silentMs(now);
		if (silent < SILENT_PAGE_MS) {
			silentReloads = 0;
		} else if (silentReloads < MAX_SILENT_RELOADS && silent > SILENT_PAGE_MS * (silentReloads + 1)) {
			silentReloads++;
			reloadIfSilent();
		}
		if (now - lastResyncMs > RESYNC_MS) {
			lastResyncMs = now;
			if (comments.isOpen()) {
				feedPage.eval(BridgeScripts.commentsResync());
			}
		}
	}

	/** A finished document that reports nothing has no working scripts; load it again. */
	private void reloadIfSilent() {
		WebPage page = feedPage;
		int serial = monitor.serial();
		page.evalString("document.readyState").whenComplete((readyState, error) -> {
			if (error == null && "complete".equals(readyState) && serial == monitor.serial()
					&& monitor.silentMs(LunarDraw.nowMs()) >= SILENT_PAGE_MS && activePlatform.ownsUrl(pageUrl)) {
				LOGGER.warn("[Doomscroll] The page does not report anything, loading it again");
				page.reload();
			}
		});
	}

	// ------------------------------------------------------------------ page callbacks (engine threads)

	private void onEngineStatus(WebEngine.Status status) {
		if (status == WebEngine.Status.SIGN_IN) {
			signInHappened = true;
		}
		if (status != WebEngine.Status.READY) {
			monitor.expectDocument();
		}
	}

	private void onFeedNavigated(String url) {
		String target = url == null ? "" : url;
		pageUrl = target;
		FeedPlatform active = activePlatform;
		FeedPlatform owner = FeedPlatform.ownerOf(target);
		if (owner == null || owner == active) {
			monitor.documentArrived(LunarDraw.nowMs());
		}
		documentChanged = true;
		if (active.ownsUrl(target) || target.isEmpty() || target.equals("about:blank")) {
			offSiteSinceMs = 0L;
		} else if (owner == null && offSiteSinceMs == 0L && target.startsWith("http")) {
			offSiteSinceMs = LunarDraw.nowMs();
		}
		if (active.ownsUrl(target)) {
			state.updateAndGet(s -> s.withUrl(target, s.loading()));
		}
	}

	private void onFeedMessage(String raw) {
		BridgeMessages.Message message = BridgeMessages.parse(raw, System.nanoTime());
		if (message instanceof BridgeMessages.Debug d) {
			logBridgeLine(d.text());
			return;
		}
		if (!monitor.acceptsMessages()) {
			return;
		}
		if (message instanceof BridgeMessages.State s) {
			acceptState(s.state());
		} else if (message instanceof BridgeMessages.Comments c) {
			if (activePlatform.ownsUrl(pageUrl)) {
				comments.onBridgeComments(c);
			}
		} else if (message instanceof BridgeMessages.Event e) {
			handleBridgeEvent(e.name());
		}
	}

	private void acceptState(ShortsState incoming) {
		FeedPlatform owner = FeedPlatform.ownerOf(incoming.currentUrl());
		// The browser's own error pages run the scripts too.
		if ((owner != null && owner != activePlatform) || !incoming.currentUrl().startsWith("http")
				|| !activePlatform.ownsUrl(pageUrl)) {
			return;
		}
		long now = LunarDraw.nowMs();

		boolean asleep = power == Power.ASLEEP;
		if (!incoming.paused() && userPause.shouldPause(asleep, now)) {
			callBridge("setPaused", true);
		}
		if (asleep) {
			incoming = incoming.withPaused(true, System.nanoTime());
		}

		ShortsState parsed = incoming;
		state.updateAndGet(previous -> {
			if (owner != null && owner != activePlatform) return previous;
			ShortsState next = parsed;
			boolean sameVideo = next.videoId().equals(previous.videoId());
			if (sameVideo && userPause.holds(now) && next.paused() != userPause.paused()) {
				next = next.withPaused(userPause.paused(), System.nanoTime());
			}
			if (sameVideo && now < likedHoldUntilMs && next.liked() != heldLiked) {
				next = next.withLiked(heldLiked);
			}
			if (sameVideo && now < timeHoldUntilMs) {
				next = next.withTime(previous.currentTimeSec(), previous.capturedAtNanos());
			}
			return next;
		});

		if (owner != null && owner != activePlatform) {
			return;
		}
		monitor.onState(incoming.botGateDetected(), incoming.videoReady(), now);
		if (incoming.videoReady() && !incoming.botGateDetected()) {
			offSiteSinceMs = 0L;
		}
	}

	private void handleBridgeEvent(String event) {
		switch (event) {
			case "signin_required" -> {
				likedHoldUntilMs = 0L;
				Minecraft.getInstance().execute(() -> showToast("Sign in to like. " + KeyHints.openEditor("sign in"), LONG_TOAST_DURATION_MS));
			}
			case "liked" -> triggerLikeFeedback(FeedbackType.LIKE);
			case "unliked" -> triggerLikeFeedback(FeedbackType.UNLIKE);
			default -> {
			}
		}
	}

	private void triggerLikeFeedback(FeedbackType type) {
		if (!feedbackOverlay.isShowing(type)) {
			feedbackOverlay.trigger(type);
		}
	}

	/** Rate-limited so a misbehaving page cannot flood the game log. */
	private void logBridgeLine(String text) {
		synchronized (logLock) {
			long now = LunarDraw.nowMs();
			if (now - lastBridgeLogMs > 10_000L) {
				bridgeLogBurst = 0;
			}
			lastBridgeLogMs = now;
			if (++bridgeLogBurst > 40) {
				return;
			}
		}
		LOGGER.info("[Doomscroll] Page: {}", text.replaceAll("[\\p{Cntrl}]", " "));
	}

	// ------------------------------------------------------------------ HUD and comments

	public void toggleHudVisible() {
		if (!allowToggle("hud")) return;
		config.hudVisible = !config.hudVisible;
		saveSoon();
		if (!config.hudVisible) {
			setCommentsOpen(false);
		}
	}

	public void toggleComments() {
		if (!allowToggle("comments")) return;
		setCommentsOpen(!comments.isOpen());
	}

	public void setCommentsOpen(boolean open) {
		if (open == comments.isOpen()) return;
		if (open && (!config.hudVisible || !readyForAction())) return;
		comments.setOpen(open, state.get().videoId());
		callBridge("setCommentsOpen", open);
		lastResyncMs = LunarDraw.nowMs();
	}

	/** Keybind scrolling of the comments panel: above zero scrolls down. */
	public void scrollComments(int direction) {
		comments.scrollPage(direction);
	}

	// ------------------------------------------------------------------ playback actions

	public void nextShort() {
		step("next");
	}

	public void previousShort() {
		step("prev");
	}

	private void step(String method) {
		long now = LunarDraw.nowMs();
		if (now - lastStepMs < STEP_INTERVAL_MS || !readyForAction()) return;
		lastStepMs = now;
		userPause.clear();
		pendingSeek = -1.0f;
		callBridge(method);
	}

	public void togglePlayPause() {
		long now = LunarDraw.nowMs();
		if (now - lastPlayToggleMs < TOGGLE_INTERVAL_MS || !readyForAction() || gate() != Gate.NONE) return;
		lastPlayToggleMs = now;
		boolean willPause = !state.get().paused();
		userPause.set(willPause, now, OPTIMISTIC_MS);
		state.updateAndGet(s -> s.withPaused(willPause, System.nanoTime()));
		callBridge("setPaused", willPause);
		feedbackOverlay.trigger(willPause ? FeedbackType.PAUSE : FeedbackType.PLAY);
	}

	public void toggleLike() {
		long now = LunarDraw.nowMs();
		if (now - lastLikeMs < 2 * TOGGLE_INTERVAL_MS || !readyForAction()) return;
		lastLikeMs = now;
		ShortsState current = state.get();
		if (current.signedIn()) {
			boolean willLike = !current.liked();
			heldLiked = willLike;
			likedHoldUntilMs = now + 2 * OPTIMISTIC_MS;
			state.updateAndGet(s -> s.withLiked(willLike));
			feedbackOverlay.trigger(willLike ? FeedbackType.LIKE : FeedbackType.UNLIKE);
		}
		callBridge("toggleLike");
	}

	public void toggleAutoScroll() {
		if (!allowToggle("autoscroll")) return;
		config.autoScroll = !config.autoScroll;
		settingChanged();
		feedbackOverlay.trigger(config.autoScroll ? FeedbackType.AUTOSCROLL_ON : FeedbackType.AUTOSCROLL_OFF);
	}

	public void toggleMute() {
		if (!allowToggle("mute")) return;
		config.muted = !config.muted;
		settingChanged();
		feedbackOverlay.trigger(config.muted ? FeedbackType.MUTE : FeedbackType.UNMUTE);
	}

	public void toggleSubtitles() {
		if (!allowToggle("subtitles")) return;
		config.subtitles = !config.subtitles;
		settingChanged();
		feedbackOverlay.trigger(config.subtitles ? FeedbackType.CAPTIONS_ON : FeedbackType.CAPTIONS_OFF);
	}

	public void toggleHideFromCapture() {
		if (!allowToggle("hide")) return;
		if (!config.hideFromCapture && !PrivateMode.isSupported()) {
			showToast(PrivateMode.checking() ? "Try again in a moment" : "Needs Windows 10 2004 or newer", LONG_TOAST_DURATION_MS);
			return;
		}
		config.hideFromCapture = !config.hideFromCapture;
		// Not delayed: losing this one in a crash would show the HUD in the next recording.
		config.save();
		showToast(config.hideFromCapture ? "Hidden from capture" : "Visible to capture");
	}

	public void setVolume(float volume) {
		float clamped = Math.max(0.0f, Math.min(1.0f, volume));
		boolean unmute = clamped > 0.01f && config.muted;
		if (clamped == config.volume && !unmute) return;
		config.volume = clamped;
		if (unmute) {
			config.muted = false;
		}
		settingChanged();
	}

	/** Cheap to call on every drag event: the page only gets a few seeks per second plus the last one. */
	public void seekToRatio(float ratio) {
		if (!readyForAction() || gate() != Gate.NONE) return;
		float clamped = Math.max(0.0f, Math.min(1.0f, ratio));
		pendingSeek = clamped;
		timeHoldUntilMs = LunarDraw.nowMs() + OPTIMISTIC_MS;
		state.updateAndGet(s -> s.durationSec() > 0.05 ? s.withTime(s.durationSec() * clamped, System.nanoTime()) : s);
		flushSeek(false);
	}

	private void flushSeek(boolean force) {
		long now = LunarDraw.nowMs();
		if (pendingSeek < 0.0f || (!force && now - lastSeekMs < SEEK_INTERVAL_MS)) return;
		lastSeekMs = now;
		callBridge("seekRatio", Math.round(pendingSeek * 10_000.0f) / 10_000.0);
		pendingSeek = -1.0f;
	}

	public void cycleLayoutMode() {
		if (!allowToggle("layout")) return;
		config.layoutMode = config.layoutMode.next();
		settingChanged();
	}

	// ------------------------------------------------------------------ platforms, account, navigation

	public void setPlatform(FeedPlatform platform) {
		if (platform == null || config.platform == platform) {
			return;
		}
		config.platform = platform;
		activePlatform = platform;
		saveSoon();
		showToast(platform.displayName());
		if (feedPage != null) {
			loadFeed();
		} else {
			resetPlayback();
		}
	}

	public void cyclePlatform() {
		if (!allowToggle("platform")) return;
		setPlatform(config.activePlatform().next());
	}

	/** Opens the normal browser window for signing in or managing the account. */
	public void openAccountWindow() {
		FeedPlatform active = config.activePlatform();
		if (engine.status() == WebEngine.Status.STOPPED) {
			engine.start();
		}
		String url = state.get().signedIn() ? active.feedUrl() : active.signInUrl();
		if (engine.openSignInWindow(url)) {
			setCommentsOpen(false);
		} else {
			showToast("Couldn't open the sign-in window", LONG_TOAST_DURATION_MS);
		}
	}

	/** Same, but asked for from the HUD: in private mode the editor explains first that the window is visible. */
	public void requestAccountWindow() {
		if (config.hideFromCapture) {
			showToast(KeyHints.openEditor("sign in"), LONG_TOAST_DURATION_MS);
		} else {
			openAccountWindow();
		}
	}

	public void openShortsFeed() {
		if (feedPage == null) return;
		WebEngine.Status status = engine.status();
		if (status == WebEngine.Status.FAILED || status == WebEngine.Status.NO_BROWSER) {
			startBrowser();
		} else if (status == WebEngine.Status.READY && power != Power.ASLEEP
				&& monitor.silentMs(LunarDraw.nowMs()) >= DEAD_PAGE_MS) {
			// The engine gives up on a page that keeps crashing; only a new one comes back.
			feedPage.close();
			createFeedPage();
			comments.reset();
		} else {
			loadFeed();
		}
	}

	// ------------------------------------------------------------------ settings

	/** A setting the editor changed directly on the config object. */
	public void applySettingsChanged() {
		settingChanged();
	}

	private void settingChanged() {
		saveSoon();
		initScriptDirty = true;
		configPushPending = true;
		if (LunarDraw.nowMs() - lastConfigPushMs >= CONFIG_PUSH_MS) {
			pushConfig();
		}
	}

	private void pushConfig() {
		configPushPending = false;
		lastConfigPushMs = LunarDraw.nowMs();
		if (feedPage != null) {
			feedPage.eval(BridgeScripts.configure(config));
		}
	}

	/** Writes the config shortly after the last change instead of on every drag step. */
	public void saveSoon() {
		saveDueMs = LunarDraw.nowMs() + SAVE_DELAY_MS;
	}

	private void flushPending(boolean force) {
		long now = LunarDraw.nowMs();
		if (configPushPending && now - lastConfigPushMs >= CONFIG_PUSH_MS) {
			pushConfig();
		}
		flushSeek(force);
		if (saveDueMs > 0L && (force || now >= saveDueMs)) {
			saveDueMs = 0L;
			config.save();
			if (!force) {
				flushInitScript();
			}
		}
	}

	private void flushInitScript() {
		if (initScriptDirty && feedPage != null) {
			initScriptDirty = false;
			feedPage.setInitScript(BridgeScripts.initScript(config));
		}
	}

	public void shutdown() {
		closed = true;
		flushPending(true);
		comments.close();
		try {
			shutdownListener.run();
		} catch (Throwable t) {
			LOGGER.warn("Error closing the Doomscroll overlay", t);
		}
		WebPage toClose = feedPage;
		feedPage = null;
		if (toClose != null) {
			toClose.close();
		}
		try {
			engine.close();
		} catch (Throwable t) {
			LOGGER.warn("Error closing the Doomscroll browser", t);
		}
	}

	// ------------------------------------------------------------------ helpers

	private boolean allowToggle(String toggle) {
		return toggles.allow(toggle, LunarDraw.nowMs());
	}

	private boolean readyForAction() {
		return feedPage != null && power != Power.ASLEEP && engine.status() == WebEngine.Status.READY;
	}

	void callBridge(String method, Object... args) {
		WebPage page = feedPage;
		if (page != null) {
			page.eval(BridgeScripts.bridgeCall(method, args));
		}
	}
}
