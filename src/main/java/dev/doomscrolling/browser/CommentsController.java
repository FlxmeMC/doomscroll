package dev.doomscrolling.browser;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.doomscrolling.platform.McPlatform;
import dev.doomscrolling.platform.VideoTexture;
import dev.doomscrolling.ui.LunarDraw;
import dev.doomscrolling.web.FrameSource;
import dev.doomscrolling.web.WebEngine;
import dev.doomscrolling.web.WebPage;
import net.minecraft.client.Minecraft;

/**
 * The comments panel content: a second page that only renders what the feed page bridge reports.
 * Created when comments are first opened and switched off while they are closed.
 */
public final class CommentsController {

	private static final int FRAME_RATE = 30;
	private static final long RESIZE_SETTLE_MS = 120L;
	private static final long NO_ANSWER_MS = 20_000L;
	private static final long HEARTBEAT_MS = 2_000L;
	private static final double WHEEL_STEP_CSS = 100.0;

	private final ShortsBrowserController owner;
	private final WebEngine engine;

	private volatile WebPage page;
	private VideoTexture texture;
	private volatile boolean open;
	private boolean awake;
	private boolean mayShow;
	private long openedAtMs;
	private long sequenceAtOpen;

	private int cssW;
	private int cssH;
	private double scale;
	private int wantedW;
	private int wantedH;
	private double wantedScale;
	private long wantedSinceMs;

	private final Object stateLock = new Object();
	private String stateJson = "";
	private String stateVideoId = "";
	private long stateChangedMs;
	private boolean stateAnswered;
	/** The last order of this platform, so its buttons stay while the next video loads. */
	private String sort = "";
	private JsonArray sorts = new JsonArray();

	private String sentStateJson = "";
	private String sentVideoJson = "";
	private String sentThemeJson = "";
	private long checkedAtMs;
	private volatile int sentRevision;
	private volatile boolean resend;
	private ShortsState lastVideo;
	private boolean mouseDown;
	private double mouseX;
	private double mouseY;

	CommentsController(ShortsBrowserController owner, WebEngine engine) {
		this.owner = owner;
		this.engine = engine;
	}

	public boolean isOpen() {
		return open;
	}

	/** Render thread. */
	void setOpen(boolean nowOpen, String videoId) {
		if (nowOpen == open) return;
		if (!nowOpen) {
			releaseMouse();
		}
		open = nowOpen;
		mayShow = false;
		if (nowOpen) {
			openedAtMs = LunarDraw.nowMs();
			sequenceAtOpen = page != null ? page.frames().sequence() : 0L;
			setLoading(videoId);
			if (page != null) {
				pushAll(true);
				setAwake(true);
			}
		} else {
			setAwake(false);
		}
	}

	/** Render thread, every client tick. mayShow is false while the feed itself sleeps. */
	void tick(ShortsState state, boolean nowMayShow) {
		long now = LunarDraw.nowMs();
		if (!open) return;
		boolean wakingUp = nowMayShow && !mayShow;
		mayShow = nowMayShow;
		setAwake(nowMayShow);
		if (!nowMayShow) return;

		String videoId = state.videoId();
		boolean timedOut;
		synchronized (stateLock) {
			if (!stateAnswered && (wakingUp || videoId.isEmpty())) {
				// Nothing could answer yet.
				stateChangedMs = now;
			}
			if (!videoId.isEmpty() && !stateVideoId.isEmpty() && !videoId.equals(stateVideoId) && now - stateChangedMs > 250L) {
				setLoadingLocked(videoId, now);
			} else if (!videoId.isEmpty() && stateVideoId.isEmpty()) {
				stateVideoId = videoId;
			}
			timedOut = !stateAnswered && now - stateChangedMs > NO_ANSWER_MS;
			if (timedOut) {
				stateAnswered = true;
				stateJson = emptyState(stateVideoId, false, "Couldn't load comments");
			}
		}
		lastVideo = state;
		boolean force = resend;
		resend = false;
		pushAll(force);
		if (now - checkedAtMs > HEARTBEAT_MS) {
			checkedAtMs = now;
			checkDelivered();
		}
	}

	/** Any thread. */
	void onBridgeComments(BridgeMessages.Comments message) {
		if (!open || !message.open()) return;
		synchronized (stateLock) {
			stateJson = message.json();
			stateVideoId = message.videoId();
			stateChangedMs = LunarDraw.nowMs();
			stateAnswered = !message.loading() || message.itemCount() > 0;
			if (stateAnswered || !message.sorts().isEmpty()) {
				sort = message.sort();
				sorts = message.sorts();
			}
		}
		pushState(false);
	}

	/** The feed changed platform or reloaded: whatever is shown is stale. */
	void reset() {
		synchronized (stateLock) {
			sort = "";
			sorts = new JsonArray();
		}
		setLoading("");
		pushState(false);
	}

	/** The engine came back: page content has to be handed over again. */
	void onEngineReady() {
		if (open && page != null) {
			pushAll(true);
		}
	}

	private void setLoading(String videoId) {
		synchronized (stateLock) {
			setLoadingLocked(videoId, LunarDraw.nowMs());
		}
	}

	private void setLoadingLocked(String videoId, long now) {
		stateVideoId = videoId == null ? "" : videoId;
		stateJson = emptyState(stateVideoId, true, "");
		stateChangedMs = now;
		stateAnswered = false;
	}

	private String emptyState(String videoId, boolean loading, String error) {
		JsonObject obj = new JsonObject();
		obj.addProperty("k", "comments");
		obj.addProperty("id", videoId);
		obj.addProperty("open", true);
		obj.addProperty("loading", loading);
		obj.addProperty("signIn", false);
		obj.addProperty("disabled", false);
		obj.addProperty("error", error);
		obj.addProperty("total", "");
		obj.addProperty("sort", sort);
		obj.add("sorts", sorts);
		obj.addProperty("hasMore", false);
		obj.add("items", new JsonArray());
		return obj.toString();
	}

	private void pushAll(boolean force) {
		pushTheme(force);
		pushVideo(force);
		pushState(force);
	}

	private void pushTheme(boolean force) {
		WebPage target = page;
		if (target == null) return;
		JsonObject obj = new JsonObject();
		obj.addProperty("accent", String.format("#%06x", owner.config().accentTheme.argb() & 0xFFFFFF));
		obj.addProperty("platform", owner.config().activePlatform().id());
		String json = obj.toString();
		if (force || !json.equals(sentThemeJson)) {
			sentThemeJson = json;
			target.eval(BridgeScripts.commentsCall("setTheme", json, 0));
		}
	}

	private void pushVideo(boolean force) {
		WebPage target = page;
		ShortsState video = lastVideo;
		if (target == null || video == null) return;
		JsonObject obj = new JsonObject();
		obj.addProperty("title", video.title());
		obj.addProperty("channel", video.channel());
		obj.addProperty("avatar", video.avatar());
		String json = obj.toString();
		if (force || !json.equals(sentVideoJson)) {
			sentVideoJson = json;
			target.eval(BridgeScripts.commentsCall("setVideo", json, 0));
		}
	}

	private void pushState(boolean force) {
		WebPage target = page;
		if (target == null || !open) return;
		synchronized (stateLock) {
			if (stateJson.isEmpty() || (!force && stateJson.equals(sentStateJson))) return;
			sentStateJson = stateJson;
			int revision = sentRevision + 1;
			sentRevision = revision;
			target.eval(BridgeScripts.commentsCall("setState", stateJson, revision));
		}
	}

	/** A page that was rebuilt (crash, engine restart) has lost its content: hand it over again. */
	private void checkDelivered() {
		WebPage target = page;
		int expected = sentRevision;
		if (target == null || expected == 0 || engine.status() != WebEngine.Status.READY) return;
		target.evalString(BridgeScripts.commentsRevision()).whenComplete((value, error) -> {
			if (error == null && value != null && expected == sentRevision && !value.equals(Integer.toString(expected))) {
				resend = true;
			}
		});
	}

	private void setAwake(boolean nowAwake) {
		if (page == null || nowAwake == awake) return;
		if (!nowAwake) {
			releaseMouse();
		}
		awake = nowAwake;
		page.setActive(nowAwake);
	}

	/** Render thread, every frame the panel is drawn. Creates the page on first use and settles resizes. */
	public void layout(int newCssW, int newCssH, double newScale) {
		if (!open) return;
		long now = LunarDraw.nowMs();
		if (page == null) {
			if (engine.status() != WebEngine.Status.READY) return;
			cssW = wantedW = newCssW;
			cssH = wantedH = newCssH;
			scale = wantedScale = newScale;
			page = engine.createPage(new WebPage.Options(
					"comments", cssW, cssH, scale, WebPage.Format.PNG, 90, "", "about:blank"));
			page.onMessage(this::onPageMessage);
			page.setFrameRate(FRAME_RATE);
			page.setHtml(BridgeScripts.commentsHtml());
			awake = true;
			pushAll(true);
			return;
		}
		if (newCssW != wantedW || newCssH != wantedH || Math.abs(newScale - wantedScale) > 0.001) {
			wantedW = newCssW;
			wantedH = newCssH;
			wantedScale = newScale;
			wantedSinceMs = now;
		}
		boolean differs = wantedW != cssW || wantedH != cssH || Math.abs(wantedScale - scale) > 0.001;
		if (differs && now - wantedSinceMs >= RESIZE_SETTLE_MS) {
			cssW = wantedW;
			cssH = wantedH;
			scale = wantedScale;
			page.resize(cssW, cssH, scale);
		}
	}

	private void onPageMessage(String raw) {
		if (!open || !(BridgeMessages.parse(raw, 0L) instanceof BridgeMessages.Ui ui)) return;
		Minecraft.getInstance().execute(() -> handleUi(ui));
	}

	private void handleUi(BridgeMessages.Ui ui) {
		if (!open) return;
		switch (ui.action()) {
			case "close" -> owner.setCommentsOpen(false);
			case "loadMore" -> owner.callBridge("loadMoreComments");
			case "replies" -> owner.callBridge("loadReplies", ui.id());
			case "sort" -> owner.callBridge("setCommentsSort", ui.id());
			case "retry" -> {
				synchronized (stateLock) {
					stateChangedMs = LunarDraw.nowMs();
					stateAnswered = false;
				}
				owner.callBridge("retryComments");
			}
			case "signIn" -> owner.requestAccountWindow();
			default -> {
			}
		}
	}

	/** True once there is a frame that belongs to this opening. */
	public boolean frameReady() {
		if (page == null || engine.status() != WebEngine.Status.READY) return false;
		long seq = page.frames().sequence();
		if (seq == 0L) return false;
		return seq > sequenceAtOpen || LunarDraw.nowMs() - openedAtMs > 600L;
	}

	public FrameSource frames() {
		return page != null ? page.frames() : null;
	}

	/** Render thread. Uploads the newest frame and returns the texture id, or null. */
	public Object uploadTexture() {
		if (page == null) return null;
		if (texture == null) {
			texture = McPlatform.get().createVideoTexture("comments");
		}
		texture.update(page.frames());
		return texture.ready() ? texture.id() : null;
	}

	/** Coordinates are fractions (0..1) of the panel content. */
	public void mouseMove(double fx, double fy) {
		if (page != null && open) page.mouseMove(fx * cssW, fy * cssH);
	}

	public void mousePress(double fx, double fy, int button) {
		if (page == null || !open) return;
		mouseDown = true;
		mouseX = fx * cssW;
		mouseY = fy * cssH;
		page.mouseDown(fx * cssW, fy * cssH, button);
	}

	public void mouseRelease(double fx, double fy, int button) {
		if (page == null || !mouseDown) return;
		mouseDown = false;
		page.mouseUp(fx * cssW, fy * cssH, button);
	}

	/** A button held while the page goes away would stay pressed in it. */
	private void releaseMouse() {
		if (page != null && mouseDown) {
			mouseDown = false;
			page.mouseUp(mouseX, mouseY, 0);
		}
	}

	public void wheel(double fx, double fy, double scrollY) {
		if (page != null && open) page.wheel(fx * cssW, fy * cssH, 0.0, -scrollY * WHEEL_STEP_CSS);
	}

	/** Keybind scrolling, direction above zero scrolls down. */
	void scrollPage(int direction) {
		if (page != null && open) {
			page.eval(BridgeScripts.commentsScroll(Math.signum(direction) * Math.max(120.0, cssH * 0.7)));
		}
	}

	void close() {
		open = false;
		WebPage toClose = page;
		page = null;
		if (toClose != null) {
			toClose.close();
		}
	}
}
