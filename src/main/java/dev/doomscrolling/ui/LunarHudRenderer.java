package dev.doomscrolling.ui;

import com.mojang.blaze3d.platform.InputConstants;
import dev.doomscrolling.DoomscrollingClient;
import dev.doomscrolling.browser.BridgeMessages;
import dev.doomscrolling.browser.ShortsBrowserController;
import dev.doomscrolling.browser.ShortsBrowserController.Gate;
import dev.doomscrolling.browser.ShortsState;
import dev.doomscrolling.config.DoomscrollingConfig;
import dev.doomscrolling.config.DoomscrollingConfig.FeedPlatform;
import dev.doomscrolling.platform.McPlatform;
import dev.doomscrolling.platform.UiCanvas;
import dev.doomscrolling.web.FrameSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;

import java.util.List;

public final class LunarHudRenderer {

	private static final int OVERLAY_BTN_SIZE = 16;
	private static final int OVERLAY_BTN_GAP = 3;
	private static final int VOLUME_PILL_EXTRA_W = 58;
	private static final int RESIZE_EDGE_HIT = 7;
	private static final int LINE_H = 10;
	private static final double SCROLL_STEP = 0.9;
	private static final long SCROLL_PAUSE_MS = 280L;

	private enum ResizeEdge {
		NONE, LEFT, RIGHT, TOP, BOTTOM, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT
	}

	private enum OverlayButton {
		LIKE, COMMENTS, PREV, PLAY, NEXT, VOLUME, CAPTIONS, SETTINGS
	}

	private enum MiniButton {
		NONE, PREV, PLAY, NEXT, VOLUME, LIKE, COMMENTS, CAPTIONS
	}

	private static final List<OverlayButton> HUD_BUTTONS = List.of(OverlayButton.values());
	private static final List<OverlayButton> EDITOR_BUTTONS = List.of(
			OverlayButton.LIKE, OverlayButton.COMMENTS, OverlayButton.PREV, OverlayButton.PLAY, OverlayButton.NEXT,
			OverlayButton.VOLUME, OverlayButton.CAPTIONS
	);

	private final ShortsBrowserController controller;
	private final CommentsPanel commentsPanel;
	private final PrivateMode privateMode;

	private boolean draggingHud = false;
	private boolean scrubbing = false;
	private boolean draggingVolume = false;
	private boolean volumePillOpen = false;
	private ResizeEdge activeResizeEdge = ResizeEdge.NONE;

	private int dragOffsetX = 0;
	private int dragOffsetY = 0;
	private int resizeStartMouseX = 0;
	private int resizeStartMouseY = 0;
	private int resizeStartWidth = DoomscrollingConfig.DEFAULT_HUD_WIDTH;
	private int resizeAnchorRight = 0;
	private int resizeAnchorBottom = 0;
	private int resizeStartLeft = 0;
	private int resizeStartTop = 0;
	private HudBounds lastBounds = null;

	private double scrollAccumulator = 0.0;
	private long lastScrollStepMs = 0L;
	private UiCanvas.CursorKind cursor = UiCanvas.CursorKind.DEFAULT;
	private CommentsLayout.Rect gateButton = null;
	private int cardButtonCount = HUD_BUTTONS.size();
	private float scrubRatio = -1.0f;

	private final SwipeAnimation swipe = new SwipeAnimation();
	private final LunarDraw.Marquee titleMarquee = new LunarDraw.Marquee();
	private final LunarDraw.Marquee channelMarquee = new LunarDraw.Marquee();
	private String rawTitle;
	private String shownTitle = "";
	private String rawChannel;
	private String shownChannel = "";
	private int timeSec = -1;
	private int durationSec = -1;
	private String timeText = "0:00";
	private String durationText = "0:00";
	private String combinedText = "0:00 / 0:00";
	private String wrappedSource;
	private int wrappedWidth;
	private List<String> wrapped = List.of();
	private String toastSource;
	private int toastWidth;
	private List<String> toastLines = List.of();
	private int installPercent = -1;
	private String installText = "";

	public LunarHudRenderer(ShortsBrowserController controller) {
		this.controller = controller;
		this.commentsPanel = new CommentsPanel(controller);
		this.privateMode = new PrivateMode(controller);
		controller.setLifecycleListeners(this::tick, privateMode::shutdown);
	}

	private void tick() {
		privateMode.tick();
		// The screen a drag started in can be replaced without being closed (kicked, died).
		Screen current = McPlatform.get().currentScreen(Minecraft.getInstance());
		if (isDraggingOrResizing() && !(current instanceof ChatScreen) && !McPlatform.get().isOverlayScreen(current)) {
			resetInteraction();
		}
	}

	public PrivateMode privateMode() {
		return privateMode;
	}

	public boolean isDraggingOrResizing() {
		return draggingHud || scrubbing || draggingVolume || activeResizeEdge != ResizeEdge.NONE || commentsPanel.isDragging();
	}

	public void resetInteraction() {
		if (draggingHud || activeResizeEdge != ResizeEdge.NONE) {
			controller.saveSoon();
		}
		draggingHud = false;
		scrubbing = false;
		draggingVolume = false;
		volumePillOpen = false;
		activeResizeEdge = ResizeEdge.NONE;
		scrollAccumulator = 0.0;
		commentsPanel.reset();
	}

	// ------------------------------------------------------------------ rendering

	public void renderHud(UiCanvas canvas) {
		Minecraft mc = Minecraft.getInstance();
		Screen current = McPlatform.get().currentScreen(mc);
		if (current == null && cursor != UiCanvas.CursorKind.DEFAULT) {
			requestCursor(canvas, UiCanvas.CursorKind.DEFAULT);
		}
		if (McPlatform.get().isOverlayScreen(current)) {
			return;
		}
		if (!controller.config().hudVisible) {
			privateMode.hide();
			return;
		}
		if (current instanceof ChatScreen) {
			return;
		}
		if (current != null && privateMode.enabled()) {
			// The overlay window is above everything the game draws, it would cover the screen's slots and buttons.
			privateMode.hide();
			return;
		}
		renderCard(canvas, mc.font, canvas.guiWidth(), canvas.guiHeight(), -1, -1, false, false, false);
	}

	/** Draws the HUD to the game or, in private mode, to the overlay window. */
	public void renderCard(
			UiCanvas game,
			Font font,
			int screenWidth,
			int screenHeight,
			int mouseX,
			int mouseY,
			boolean interactive,
			boolean forceShowControls,
			boolean editorMode
	) {
		UiCanvas target = privateMode.begin(game);
		if (target != null) {
			drawCard(target, game, font, screenWidth, screenHeight, mouseX, mouseY, interactive, forceShowControls, editorMode);
			privateMode.end();
		} else if (interactive) {
			keepCursor(game);
		}
	}

	/** Cursors are asked for in every frame, also in those the private overlay skips. */
	void keepCursor(UiCanvas game) {
		if (cursor != UiCanvas.CursorKind.DEFAULT && !privateMode.blocked()) {
			game.requestCursor(cursor);
		}
	}

	/** Draws into an already chosen canvas; game is only used for cursor changes. */
	void drawCard(
			UiCanvas g,
			UiCanvas game,
			Font font,
			int screenWidth,
			int screenHeight,
			int mouseX,
			int mouseY,
			boolean interactive,
			boolean forceShowControls,
			boolean editorMode
	) {
		DoomscrollingConfig config = controller.config();
		ShortsState state = controller.state();
		HudBounds b = HudBounds.compute(config, screenWidth, screenHeight);
		this.lastBounds = b;

		boolean frameIds = g != game;
		Gate gate = controller.gate();
		long nowNanos = System.nanoTime();
		float progress = gate == Gate.NONE ? state.interpolatedProgress(nowNanos) : 0.0f;
		updateTimeTexts(gate == Gate.NONE ? state.interpolatedTimeSec(nowNanos) : 0.0, gate == Gate.NONE ? state.durationSec() : 0.0);
		int accent = config.accentTheme.argb();
		int bg = config.backgroundArgb();
		boolean panelShown = commentsPanel.isVisible();
		boolean overPanel = panelShown && !draggingHud && commentsPanel.contains(mouseX, mouseY);
		boolean hovered = interactive && b.contains(mouseX, mouseY) && !overPanel;
		boolean showOverlay = interactive && (hovered || forceShowControls || isDraggingOrResizing());
		int cardMouseX = overPanel || commentsPanel.isDragging() ? -1000 : mouseX;
		int cardMouseY = overPanel || commentsPanel.isDragging() ? -1000 : mouseY;

		if (!showOverlay) {
			volumePillOpen = false;
		}
		gateButton = null;

		if (config.layoutMode == DoomscrollingConfig.LayoutMode.COMPACT_AUDIO) {
			renderCompactMiniCard(g, font, b, state, config, gate, progress, accent, bg, cardMouseX, cardMouseY, showOverlay, editorMode, frameIds);
		} else {
			renderShortsOverlayCard(g, font, b, state, config, gate, progress, accent, bg, cardMouseX, cardMouseY, showOverlay, editorMode, frameIds);
		}

		if (editorMode) {
			renderEditorHandles(g, font, b, cardMouseX, cardMouseY, accent);
		}
		if (panelShown) {
			commentsPanel.render(g, font, b, screenWidth, screenHeight, mouseX, mouseY,
					interactive && !draggingHud && activeResizeEdge == ResizeEdge.NONE, frameIds, accent, bg);
		}
		if (interactive) {
			updateCursor(game, b, mouseX, mouseY, editorMode, overPanel, panelShown);
		}
	}

	private void updateTimeTexts(double current, double duration) {
		int sec = (int) Math.max(0.0, current);
		int dur = (int) Math.max(0.0, duration);
		if (sec == timeSec && dur == durationSec) {
			return;
		}
		timeSec = sec;
		durationSec = dur;
		timeText = ShortsState.formatTimestamp(sec);
		durationText = ShortsState.formatTimestamp(dur);
		combinedText = timeText + " / " + durationText;
	}

	private void updateCursor(UiCanvas game, HudBounds b, int mouseX, int mouseY, boolean editorMode, boolean overPanel, boolean panelShown) {
		UiCanvas.CursorKind kind = UiCanvas.CursorKind.DEFAULT;
		if (panelShown && commentsPanel.wantsResizeCursor(mouseX, mouseY)) {
			kind = UiCanvas.CursorKind.EW;
		} else if (editorMode && !overPanel) {
			ResizeEdge edge = activeResizeEdge != ResizeEdge.NONE ? activeResizeEdge : detectResizeEdge(b, mouseX, mouseY);
			kind = switch (edge) {
				case LEFT, RIGHT -> UiCanvas.CursorKind.EW;
				case TOP, BOTTOM -> UiCanvas.CursorKind.NS;
				case TOP_LEFT, BOTTOM_RIGHT -> UiCanvas.CursorKind.NWSE;
				case TOP_RIGHT, BOTTOM_LEFT -> UiCanvas.CursorKind.NESW;
				case NONE -> draggingHud ? UiCanvas.CursorKind.MOVE : UiCanvas.CursorKind.DEFAULT;
			};
		}
		if (editorMode || kind != UiCanvas.CursorKind.DEFAULT || cursor != UiCanvas.CursorKind.DEFAULT) {
			requestCursor(game, kind);
		}
	}

	private void requestCursor(UiCanvas game, UiCanvas.CursorKind kind) {
		cursor = kind;
		game.requestCursor(kind);
	}

	private void renderShortsOverlayCard(
			UiCanvas g,
			Font font,
			HudBounds b,
			ShortsState state,
			DoomscrollingConfig config,
			Gate gate,
			float progress,
			int accent,
			int bg,
			int mouseX,
			int mouseY,
			boolean showOverlay,
			boolean editorMode,
			boolean frameIds
	) {
		boolean activeBorder = draggingHud || activeResizeEdge != ResizeEdge.NONE;
		LunarDraw.drawGlassCard(g, b.x(), b.y(), b.width(), b.height(), bg, activeBorder ? accent : 0);

		renderVideoSurface(g, font, b, gate, accent, frameIds, false);
		if (gate != Gate.NONE) {
			renderGate(g, font, b, gate, accent, mouseX, mouseY, showOverlay, editorMode);
		}

		controller.feedback().render(
				g,
				b.videoX() + b.videoWidth() / 2,
				b.videoY() + b.videoHeight() / 2,
				Math.round(b.videoWidth() * 0.34f),
				accent
		);

		if (showOverlay) {
			renderVideoOverlayControls(g, font, b, state, config, gate, accent, mouseX, mouseY, editorMode);
		}
		renderToastOverlay(g, font, b.videoX(), b.videoY() + (showOverlay ? 20 : 6), b.videoWidth(), accent);

		int barH = showOverlay ? 4 : b.footerHeight();
		int barY = b.y() + b.height() - barH - 1;
		if (gate == Gate.NONE && (state.loading() || state.buffering())) {
			LunarDraw.drawIndeterminateBar(g, b.footerX(), barY, b.footerWidth(), barH, accent);
		} else {
			LunarDraw.drawProgressBar(g, b.footerX(), barY, b.footerWidth(), barH, progress, accent, showOverlay && gate == Gate.NONE);
		}
	}

	private void renderVideoOverlayControls(
			UiCanvas g,
			Font font,
			HudBounds b,
			ShortsState state,
			DoomscrollingConfig config,
			Gate gate,
			int accent,
			int mouseX,
			int mouseY,
			boolean editorMode
	) {
		if (gate == Gate.NONE) {
			int tsW = font.width(combinedText) + 8;
			int topY = b.videoY() + 4;
			g.fill(b.videoX() + 4, topY, b.videoX() + 4 + tsW, topY + 12, LunarDraw.COLOR_OVERLAY_PILL);
			g.drawText(font, combinedText, b.videoX() + 8, topY + 2, LunarDraw.COLOR_TEXT_PRIMARY, false);
		}

		List<OverlayButton> buttons = overlayButtons(editorMode);
		int count = buttons.size();
		int size = buttonSize(b, count);
		int btnX = rightButtonX(b, size);

		for (int i = 0; i < count; i++) {
			OverlayButton kind = buttons.get(i);
			if (!buttonEnabled(kind, gate)) continue;
			int y = rightButtonY(b, count, size, i);
			int cx = btnX + size / 2;
			int cy = y + size / 2;
			boolean hov = inBox(mouseX, mouseY, btnX, y, size);
			switch (kind) {
				case LIKE -> {
					LunarDraw.drawOverlayIconButton(g, btnX, y, size, hov, state.liked(), accent);
					LunarDraw.drawHeartIcon(g, cx, cy, state.liked() ? 0xFFFFFFFF : LunarDraw.COLOR_TEXT_PRIMARY);
				}
				case COMMENTS -> {
					boolean open = controller.isCommentsOpen();
					LunarDraw.drawOverlayIconButton(g, btnX, y, size, hov, open, accent);
					LunarDraw.drawCommentIcon(g, cx, cy, open ? 0xFFFFFFFF : LunarDraw.COLOR_TEXT_PRIMARY);
				}
				case PREV -> {
					LunarDraw.drawOverlayIconButton(g, btnX, y, size, hov, false, accent);
					LunarDraw.drawUpChevron(g, cx, cy, LunarDraw.COLOR_TEXT_PRIMARY);
				}
				case PLAY -> {
					LunarDraw.drawOverlayIconButton(g, btnX, y, size, hov, false, accent);
					if (state.paused()) {
						LunarDraw.drawPlayIcon(g, cx, cy, LunarDraw.COLOR_TEXT_PRIMARY);
					} else {
						LunarDraw.drawPauseIcon(g, cx, cy, LunarDraw.COLOR_TEXT_PRIMARY);
					}
				}
				case NEXT -> {
					LunarDraw.drawOverlayIconButton(g, btnX, y, size, hov, false, accent);
					LunarDraw.drawDownChevron(g, cx, cy, LunarDraw.COLOR_TEXT_PRIMARY);
				}
				case VOLUME -> {
					int pillW = volumePillWidth(b, size);
					int pillX = btnX + size - pillW;
					boolean overVolPill = mouseX >= pillX && mouseX < btnX + size && mouseY >= y - 2 && mouseY < y + size + 2;
					if (hov || draggingVolume) {
						volumePillOpen = true;
					} else if (!overVolPill) {
						volumePillOpen = false;
					}
					if (volumePillOpen) {
						drawVolumePill(g, pillX, y, pillW, size, config.volume, config.muted);
					} else {
						LunarDraw.drawOverlayIconButton(g, btnX, y, size, hov, config.muted, accent);
						LunarDraw.drawSpeakerIcon(g, cx, cy, config.muted, LunarDraw.COLOR_TEXT_PRIMARY);
					}
				}
				case CAPTIONS -> {
					LunarDraw.drawOverlayIconButton(g, btnX, y, size, hov, config.subtitles, accent);
					LunarDraw.drawCaptionsIcon(g, cx, cy, config.subtitles, LunarDraw.COLOR_TEXT_PRIMARY);
				}
				case SETTINGS -> {
					LunarDraw.drawOverlayIconButton(g, btnX, y, size, hov, false, accent);
					LunarDraw.drawSettingsIcon(g, cx, cy, LunarDraw.COLOR_TEXT_PRIMARY);
				}
			}
		}
	}

	private static void drawVolumePill(UiCanvas g, int x, int y, int w, int h, float volume, boolean muted) {
		drawVolumePillBackground(g, x, y, w, h);
		drawVolumeSlider(g, x, y, w, h, volume, muted);
	}

	private static void drawVolumePillBackground(UiCanvas g, int x, int y, int w, int h) {
		int pillBg = 0xE8242424;
		g.fill(x + 1, y, x + w - 1, y + h, pillBg);
		g.fill(x, y + 1, x + 1, y + h - 1, pillBg);
		g.fill(x + w - 1, y + 1, x + w, y + h - 1, pillBg);
		g.fill(x + 2, y, x + w - 2, y + 1, 0x33FFFFFF);
	}

	private static void drawVolumeSlider(UiCanvas g, int x, int y, int w, int h, float volume, boolean muted) {
		LunarDraw.drawSpeakerIcon(g, x + w - h / 2, y + h / 2, muted, LunarDraw.COLOR_TEXT_PRIMARY);

		int trackLeft = x + 7;
		int trackW = Math.max(12, x + w - h - 3 - trackLeft);
		int trackY = y + h / 2 - 1;
		float level = muted ? 0.0f : Math.max(0.0f, Math.min(1.0f, volume));
		int fillW = Math.round(trackW * level);

		g.fill(trackLeft, trackY, trackLeft + trackW, trackY + 2, 0x55FFFFFF);
		if (fillW > 0) {
			g.fill(trackLeft, trackY, trackLeft + fillW, trackY + 2, 0xFFFFFFFF);
		}
		int knobCx = trackLeft + fillW;
		int knobCy = trackY + 1;
		g.fill(knobCx - 2, knobCy - 3, knobCx + 2, knobCy + 3, 0xFFFFFFFF);
		g.fill(knobCx - 3, knobCy - 2, knobCx + 3, knobCy + 2, 0xFFFFFFFF);
	}

	// Mini card geometry, shared by drawing and hit testing.
	private static int miniPlayX(HudBounds b) {
		return b.footerX() + b.footerWidth() - 23;
	}

	private static int miniPlayY(HudBounds b) {
		return b.footerY() + 11;
	}

	private static int miniRow2Y(HudBounds b) {
		return Math.min(b.footerY() + 28, miniBarY(b) - 8);
	}

	private static int miniBarY(HudBounds b) {
		return b.footerY() + b.footerHeight() - 17;
	}

	private static int miniVolumeX(HudBounds b) {
		return miniPlayX(b) - 46;
	}

	private static int miniPillW(HudBounds b) {
		return Math.min(68, b.footerWidth() - 4);
	}

	private static int miniTextW(HudBounds b) {
		return Math.max(24, b.footerWidth() - 64 - 4);
	}

	private MiniButton miniButtonAt(HudBounds b, double mx, double my) {
		int px = miniPlayX(b);
		int py = miniPlayY(b);
		int row2 = miniRow2Y(b);
		if (inRect(mx, my, px - 25, py - 8, 17, 16)) return MiniButton.PREV;
		if (inRect(mx, my, px - 8, py - 8, 17, 16)) return MiniButton.PLAY;
		if (inRect(mx, my, px + 9, py - 8, 16, 16)) return MiniButton.NEXT;
		if (inRect(mx, my, px - 42, row2 - 8, 17, 16)) return MiniButton.VOLUME;
		if (inRect(mx, my, px - 25, row2 - 8, 17, 16)) return MiniButton.LIKE;
		if (inRect(mx, my, px - 8, row2 - 8, 17, 16)) return MiniButton.COMMENTS;
		if (inRect(mx, my, px + 9, row2 - 8, 16, 16)) return MiniButton.CAPTIONS;
		return MiniButton.NONE;
	}

	private static int miniVolCx(HudBounds b) {
		return miniPlayX(b) - 34;
	}

	private void renderCompactMiniCard(
			UiCanvas g,
			Font font,
			HudBounds b,
			ShortsState state,
			DoomscrollingConfig config,
			Gate gate,
			float progress,
			int accent,
			int bg,
			int mouseX,
			int mouseY,
			boolean showOverlay,
			boolean editorMode,
			boolean frameIds
	) {
		boolean activeBorder = draggingHud || activeResizeEdge != ResizeEdge.NONE;
		LunarDraw.drawGlassCard(g, b.x(), b.y(), b.width(), b.height(), bg, activeBorder ? accent : 0);
		renderVideoSurface(g, font, b, gate, accent, frameIds, true);

		int fx = b.footerX();
		int fy = b.footerY();
		int fw = b.footerWidth();

		if (gate != Gate.NONE) {
			renderMiniGate(g, font, b, gate, accent, mouseX, mouseY, editorMode);
		} else {
			updateMiniTexts(state, config);
			int textMaxW = miniTextW(b);
			titleMarquee.draw(g, font, shownTitle, fx, fy + 2, textMaxW, LunarDraw.COLOR_TEXT_PRIMARY);
			channelMarquee.draw(g, font, shownChannel, fx, fy + 15, textMaxW, LunarDraw.COLOR_TEXT_SECONDARY);
			renderMiniControls(g, b, state, config, accent, mouseX, mouseY, showOverlay);
		}

		int barY = miniBarY(b);
		if (gate == Gate.NONE && (state.loading() || state.buffering())) {
			LunarDraw.drawIndeterminateBar(g, fx, barY, fw, 3, accent);
		} else {
			LunarDraw.drawProgressBar(g, fx, barY, fw, 3, progress, accent, showOverlay && gate == Gate.NONE);
		}

		int timeY = barY + 6;
		int durW = font.width(durationText);
		String toast = controller.activeToast();
		if (toast != null) {
			g.drawText(font, LunarDraw.fit(font, toast, fw - durW - 6), fx, timeY, accent, false);
		} else {
			g.drawText(font, timeText, fx, timeY, LunarDraw.COLOR_TEXT_SECONDARY, false);
		}
		g.drawText(font, durationText, fx + fw - durW, timeY, LunarDraw.COLOR_TEXT_SECONDARY, false);

		controller.feedback().render(
				g,
				b.videoX() + b.videoWidth() / 2,
				b.videoY() + b.videoHeight() / 2,
				Math.min(30, Math.round(b.videoWidth() * 0.78f)),
				accent
		);
	}

	private void updateMiniTexts(ShortsState state, DoomscrollingConfig config) {
		String title = state.displayTitle();
		if (!title.equals(rawTitle)) {
			rawTitle = title;
			shownTitle = BridgeMessages.sanitizeForMinecraftFont(title);
		}
		String channel = state.displayChannel();
		if (!channel.equals(rawChannel)) {
			rawChannel = channel;
			shownChannel = BridgeMessages.sanitizeForMinecraftFont(channel);
		}
		if (shownTitle.isEmpty()) shownTitle = config.activePlatform().displayName();
		if (shownChannel.isEmpty()) shownChannel = config.activePlatform().shortName();
	}

	private void renderMiniControls(
			UiCanvas g,
			HudBounds b,
			ShortsState state,
			DoomscrollingConfig config,
			int accent,
			int mouseX,
			int mouseY,
			boolean showOverlay
	) {
		int px = miniPlayX(b);
		int py = miniPlayY(b);
		MiniButton hov = showOverlay ? miniButtonAt(b, mouseX, mouseY) : MiniButton.NONE;
		int normal = LunarDraw.COLOR_TEXT_PRIMARY;
		if (state.paused()) {
			LunarDraw.drawPlayIcon(g, px, py, hov == MiniButton.PLAY ? accent : normal);
		} else {
			LunarDraw.drawPauseIcon(g, px, py, hov == MiniButton.PLAY ? accent : normal);
		}
		LunarDraw.drawPrevIcon(g, px - 17, py, hov == MiniButton.PREV ? accent : normal);
		LunarDraw.drawNextIcon(g, px + 17, py, hov == MiniButton.NEXT ? accent : normal);

		int row2 = miniRow2Y(b);
		boolean open = controller.isCommentsOpen();
		if (!showOverlay) {
			if (open) {
				LunarDraw.drawCommentIcon(g, px, row2, accent);
			}
			volumePillOpen = false;
			return;
		}

		int volX = miniVolumeX(b);
		int pillW = miniPillW(b);
		int pillX = volX + 20 - pillW;
		boolean overPill = mouseX >= pillX && mouseX < volX + 20 && mouseY >= row2 - 10 && mouseY < row2 + 10;
		if (hov == MiniButton.VOLUME || draggingVolume) {
			volumePillOpen = true;
		} else if (!overPill) {
			volumePillOpen = false;
		}
		int dim = LunarDraw.COLOR_TEXT_SECONDARY;
		LunarDraw.drawHeartIcon(g, px - 17, row2, state.liked() ? accent : hov == MiniButton.LIKE ? accent : dim);
		LunarDraw.drawCommentIcon(g, px, row2, open || hov == MiniButton.COMMENTS ? accent : dim);
		LunarDraw.drawCaptionsIcon(g, px + 17, row2, config.subtitles, hov == MiniButton.CAPTIONS ? accent : dim);
		if (volumePillOpen) {
			// No background here, it would cover the channel name.
			drawVolumeSlider(g, pillX, row2 - 8, pillW, 16, config.volume, config.muted);
		} else {
			LunarDraw.drawSpeakerIcon(g, miniVolCx(b), row2, config.muted, dim);
		}
	}

	private void renderEditorHandles(UiCanvas g, Font font, HudBounds b, int mouseX, int mouseY, int accent) {
		ResizeEdge hoverEdge = activeResizeEdge != ResizeEdge.NONE ? activeResizeEdge : detectResizeEdge(b, mouseX, mouseY);
		int edgeIdle = 0x55FFFFFF;
		int cornerLen = 8;

		g.outline(b.x() - 1, b.y() - 1, b.width() + 2, b.height() + 2,
				(hoverEdge != ResizeEdge.NONE || draggingHud) ? accent : 0x38FFFFFF);

		drawCornerHandle(g, b.x() - 1, b.y() - 1, cornerLen, true, true,
				(hoverEdge == ResizeEdge.TOP_LEFT || hoverEdge == ResizeEdge.LEFT || hoverEdge == ResizeEdge.TOP) ? accent : edgeIdle);
		drawCornerHandle(g, b.x() + b.width() + 1, b.y() - 1, cornerLen, false, true,
				(hoverEdge == ResizeEdge.TOP_RIGHT || hoverEdge == ResizeEdge.RIGHT || hoverEdge == ResizeEdge.TOP) ? accent : edgeIdle);
		drawCornerHandle(g, b.x() - 1, b.y() + b.height() + 1, cornerLen, true, false,
				(hoverEdge == ResizeEdge.BOTTOM_LEFT || hoverEdge == ResizeEdge.LEFT || hoverEdge == ResizeEdge.BOTTOM) ? accent : edgeIdle);
		drawCornerHandle(g, b.x() + b.width() + 1, b.y() + b.height() + 1, cornerLen, false, false,
				(hoverEdge == ResizeEdge.BOTTOM_RIGHT || hoverEdge == ResizeEdge.RIGHT || hoverEdge == ResizeEdge.BOTTOM) ? accent : edgeIdle);

		if (activeResizeEdge != ResizeEdge.NONE) {
			String badge = b.width() + "x" + b.height();
			int bw = font.width(badge) + 8;
			int bx = b.x() + (b.width() - bw) / 2;
			int by = b.y() > 18 ? (b.y() - 15) : (b.y() + b.height() + 4);
			g.fill(bx, by, bx + bw, by + 12, 0xE80F0F0F);
			g.outline(bx, by, bw, 12, accent);
			g.drawCenteredText(font, badge, bx + bw / 2, by + 2, LunarDraw.COLOR_TEXT_PRIMARY);
		}
	}

	private static void drawCornerHandle(UiCanvas g, int cx, int cy, int len, boolean right, boolean down, int color) {
		int x1 = right ? cx : cx - len;
		int x2 = right ? cx + len : cx;
		int y1 = down ? cy : cy - 2;
		int y2 = down ? cy + 2 : cy;
		g.fill(x1, y1, x2, y2, color);

		int vx1 = right ? cx : cx - 2;
		int vx2 = right ? cx + 2 : cx;
		int vy1 = down ? cy + 2 : cy - len;
		int vy2 = down ? cy + len : cy - 2;
		g.fill(vx1, vy1, vx2, vy2, color);
	}

	private void renderVideoSurface(UiCanvas g, Font font, HudBounds b, Gate gate, int accent, boolean frameIds, boolean mini) {
		int x = b.videoX();
		int y = b.videoY();
		int w = b.videoWidth();
		int h = b.videoHeight();
		int cx = x + w / 2;
		int cy = y + h / 2;
		g.fill(x, y, x + w, y + h, 0xFF0F0F0F);

		if (gate != Gate.NONE) {
			if (mini) {
				float a = gate == Gate.STARTING || gate == Gate.INSTALLING ? 1.0f : 0.45f;
				controller.feedback().renderLoadingEmblem(g, cx, cy, Math.max(12.0f, w * 0.5f), accent, a);
			}
			return;
		}

		Object tex = null;
		long now = System.nanoTime();
		FrameSource frames = controller.feedFrames();
		swipe.update(frames != null ? frames.transition() : null, now);
		if (controller.hasFeedFrame()) {
			tex = frameIds ? controller.feedFrames() : controller.uploadFeedTexture();
		}
		boolean firstLoaded = controller.isFirstShortLoaded();
		if (tex != null && firstLoaded) {
			drawVideo(g, tex, x, y, w, h, now, frameIds);
		}

		float a = tex == null ? 1.0f : controller.loadingOverlayAlpha();
		if (a <= 0.01f) {
			return;
		}
		int bgAlpha = Math.max(0, Math.min(255, Math.round(a * 255.0f)));
		g.fill(x, y, x + w, y + h, (bgAlpha << 24) | 0x0F0F0F);
		boolean roomy = w >= 64;
		float emblemSize = Math.max(14.0f, Math.min(28.0f, w * 0.24f));
		controller.feedback().renderLoadingEmblem(g, cx, cy - (roomy ? 8.0f : 0.0f), emblemSize, accent, a);

		if (roomy && a > 0.2f) {
			int barW = Math.min(56, w - 24);
			if (barW > 14) {
				LunarDraw.drawIndeterminateBar(g, cx - barW / 2, cy + 12, barW, 2, LunarDraw.withAlpha(accent, bgAlpha));
			}
			int labelAlpha = Math.max(8, Math.min(255, Math.round(a * 170.0f)));
			g.drawCenteredText(font, loadingLabel(), cx, cy + 20, (labelAlpha << 24) | 0xAAAAAA);
		}
	}

	private void drawVideo(UiCanvas g, Object tex, int x, int y, int w, int h, long now, boolean frameIds) {
		if (!swipe.running()) {
			g.blitTexture(tex, x, y, w, h);
			return;
		}
		Object old = frameIds ? swipe.outgoing() : controller.uploadOutgoingTexture(swipe.outgoing());
		g.enableScissor(x, y, x + w, y + h);
		if (old != null) {
			g.blitTextureAt(old, x, y + swipe.outgoingOffset(now) * h, w, h);
		}
		if (swipe.incomingVisible()) {
			g.blitTextureAt(tex, x, y + swipe.incomingOffset(now) * h, w, h);
		}
		g.disableScissor();
	}

	private String loadingLabel() {
		return switch (controller.config().activePlatform()) {
			case YOUTUBE_SHORTS -> "Loading Shorts";
			case INSTAGRAM_REELS -> "Loading Reels";
			case TIKTOK_FOR_YOU -> "Loading TikTok";
		};
	}

	// ------------------------------------------------------------------ states without a video

	private String gateText(Gate gate) {
		String platform = controller.config().activePlatform().shortName();
		return switch (gate) {
			case STARTING -> "Starting the browser";
			case NO_BROWSER -> detailOr("No Chrome, Edge or Brave found");
			case INSTALLING -> "Downloading the browser";
			case FAILED -> detailOr("The browser could not start");
			case SIGN_IN -> "Finish signing in in the window, then close it";
			case LOGIN -> controller.state().signedIn() ? platform + " wants a quick check" : signInLabel(controller.config().activePlatform());
			case LOAD_FAILED -> platform + " did not load";
			case NONE -> "";
		};
	}

	private String detailOr(String fallback) {
		String detail = BridgeMessages.sanitizeForMinecraftFont(controller.engine().statusDetail());
		return detail.isEmpty() ? fallback : detail;
	}

	/** TikTok often only wants a birthday or a captcha from guests. */
	static String signInLabel(FeedPlatform platform) {
		return platform == FeedPlatform.TIKTOK_FOR_YOU ? "Sign in or verify with TikTok" : "Sign in to " + platform.shortName();
	}

	private static String loginHint(boolean editorMode) {
		return editorMode ? "Use the panel" : KeyHints.openEditor("continue");
	}

	/** Label of the button, or null when there is nothing to click. */
	private String gateAction(Gate gate) {
		return switch (gate) {
			case NO_BROWSER -> controller.config().browserPath.isEmpty() ? "Download it" : "Retry";
			case FAILED, LOAD_FAILED -> "Retry";
			case SIGN_IN -> "Done";
			default -> null;
		};
	}

	private void renderGate(
			UiCanvas g,
			Font font,
			HudBounds b,
			Gate gate,
			int accent,
			int mouseX,
			int mouseY,
			boolean showOverlay,
			boolean editorMode
	) {
		int x = b.videoX();
		int w = b.videoWidth();
		int cx = x + w / 2;
		int cy = b.videoY() + b.videoHeight() / 2;
		String text = gateText(gate);
		int right = rightButtonX(b, buttonSize(b, overlayButtons(editorMode).size())) - 2;
		boolean iconsBeside = showOverlay && gate == Gate.LOGIN;
		int areaW = iconsBeside ? right - x : w;
		int textCx = x + areaW / 2;
		int textW = Math.max(20, areaW - (iconsBeside ? 6 : 14));
		if (!text.equals(wrappedSource) || textW != wrappedWidth) {
			wrappedSource = text;
			wrappedWidth = textW;
			wrapped = CommentsLayout.wrap(text, textW, font::width);
		}
		int maxLines = Math.max(1, (b.videoHeight() - 70) / LINE_H);
		int lines = Math.min(wrapped.size(), Math.min(6, maxLines));
		int blockH = 30 + lines * LINE_H + 22;
		int y = cy - blockH / 2;

		controller.feedback().renderLoadingEmblem(g, cx, y + 12, Math.min(24.0f, w * 0.22f), accent,
				gate == Gate.STARTING || gate == Gate.INSTALLING ? 1.0f : 0.8f);
		y += 30;
		for (int i = 0; i < lines; i++) {
			String line = wrapped.get(i);
			if (i == lines - 1 && wrapped.size() > lines) {
				line = LunarDraw.fit(font, line + "...", textW);
			}
			g.drawCenteredText(font, line, textCx, y, LunarDraw.COLOR_TEXT_PRIMARY);
			y += LINE_H;
		}
		y += 5;

		if (gate == Gate.STARTING) {
			int barW = Math.min(56, w - 24);
			LunarDraw.drawIndeterminateBar(g, cx - barW / 2, y, barW, 2, accent);
		} else if (gate == Gate.INSTALLING) {
			int barW = Math.min(80, w - 20);
			LunarDraw.drawProgressBar(g, cx - barW / 2, y, barW, 3, controller.engine().installProgress(), accent, false);
			g.drawCenteredText(font, installText(), cx, y + 7, LunarDraw.COLOR_TEXT_MUTED);
		} else if (gate == Gate.LOGIN) {
			g.drawCenteredText(font, LunarDraw.fit(font, loginHint(editorMode), textW), textCx, y, LunarDraw.COLOR_TEXT_MUTED);
		} else {
			String action = gateAction(gate);
			if (action != null) {
				int bw = Math.min(font.width(action) + 22, right - x - 4);
				gateButton = new CommentsLayout.Rect(Math.min(cx - bw / 2, right - bw), y, bw, 17);
				LunarDraw.drawLunarButton(g, font, gateButton.x(), gateButton.y(), bw, 17, action,
						gateButton.contains(mouseX, mouseY), true, true, accent);
			}
		}
	}

	private String installText() {
		int percent = Math.round(Math.max(0.0f, Math.min(1.0f, controller.engine().installProgress())) * 100.0f);
		if (percent != installPercent) {
			installPercent = percent;
			installText = percent + "%";
		}
		return installText;
	}

	private void renderMiniGate(UiCanvas g, Font font, HudBounds b, Gate gate, int accent, int mouseX, int mouseY, boolean editorMode) {
		int fx = b.footerX();
		int fy = b.footerY();
		int fw = b.footerWidth();
		titleMarquee.draw(g, font, gateText(gate), fx, fy + 2, fw, LunarDraw.COLOR_TEXT_PRIMARY);
		if (gate == Gate.STARTING) {
			return;
		}
		if (gate == Gate.INSTALLING) {
			g.drawText(font, installText(), fx, fy + 15, accent, false);
		} else if (gate == Gate.LOGIN) {
			g.drawText(font, LunarDraw.fit(font, loginHint(editorMode), fw), fx, fy + 15, LunarDraw.COLOR_TEXT_SECONDARY, false);
		} else {
			String action = gateAction(gate);
			if (action != null) {
				int bw = Math.min(fw, font.width(action) + 16);
				gateButton = new CommentsLayout.Rect(fx, fy + 13, bw, 15);
				LunarDraw.drawLunarButton(g, font, fx, fy + 13, bw, 15, action, gateButton.contains(mouseX, mouseY), true, true, accent);
			}
		}
	}

	private void renderToastOverlay(UiCanvas g, Font font, int x, int y, int w, int accent) {
		String toast = controller.activeToast();
		if (toast == null) {
			return;
		}
		if (!toast.equals(toastSource) || w != toastWidth) {
			toastSource = toast;
			toastWidth = w;
			toastLines = CommentsLayout.wrap(toast, Math.max(20, w - 18), font::width);
		}
		int lines = Math.min(3, toastLines.size());
		int textW = 0;
		for (int i = 0; i < lines; i++) {
			textW = Math.max(textW, font.width(toastLines.get(i)));
		}
		int tw = Math.min(w - 8, textW + 10);
		int th = lines * LINE_H + 3;
		int tx = x + (w - tw) / 2;
		g.fill(tx, y, tx + tw, y + th, 0xE60F0F0F);
		g.fill(tx, y + th - 1, tx + tw, y + th, accent);
		for (int i = 0; i < lines; i++) {
			g.drawCenteredText(font, toastLines.get(i), x + w / 2, y + 2 + i * LINE_H, LunarDraw.COLOR_TEXT_PRIMARY);
		}
	}

	// ------------------------------------------------------------------ input

	public boolean handleMouseClick(
			double mx,
			double my,
			int button,
			int screenWidth,
			int screenHeight,
			boolean allowOpenSettings,
			boolean editorMode
	) {
		if (!controller.config().hudVisible || privateMode.blocked() || button != InputConstants.MOUSE_BUTTON_LEFT) {
			return false;
		}
		HudBounds b = HudBounds.compute(controller.config(), screenWidth, screenHeight);
		this.lastBounds = b;

		if (commentsPanel.isVisible() && commentsPanel.handleClick(mx, my, b, screenWidth, screenHeight)) {
			return true;
		}

		if (editorMode) {
			ResizeEdge edge = detectResizeEdge(b, mx, my);
			if (edge != ResizeEdge.NONE) {
				activeResizeEdge = edge;
				resizeStartMouseX = (int) mx;
				resizeStartMouseY = (int) my;
				resizeStartWidth = controller.config().hudWidth;
				resizeStartLeft = b.x();
				resizeStartTop = b.y();
				resizeAnchorRight = b.x() + b.width();
				resizeAnchorBottom = b.y() + b.height();
				return true;
			}
		}

		if (!b.contains(mx, my)) {
			volumePillOpen = false;
			return false;
		}

		Gate gate = controller.gate();
		if (controller.config().layoutMode == DoomscrollingConfig.LayoutMode.COMPACT_AUDIO) {
			clickMini(b, mx, my, gate, allowOpenSettings);
		} else {
			clickCard(b, mx, my, gate, allowOpenSettings, editorMode);
		}
		return true;
	}

	private boolean clickGateButton(double mx, double my, boolean allowOpenSettings) {
		if (gateButton == null || !gateButton.contains(mx, my)) {
			return false;
		}
		if (controller.activateGate() && allowOpenSettings) {
			openSettings();
		}
		return true;
	}

	private void clickMini(HudBounds b, double mx, double my, Gate gate, boolean allowOpenSettings) {
		if (clickGateButton(mx, my, allowOpenSettings)) {
			return;
		}
		if (gate == Gate.NONE) {
			int volX = miniVolumeX(b);
			int pillW = miniPillW(b);
			int pillX = volX + 20 - pillW;
			int row2 = miniRow2Y(b);
			if (volumePillOpen && mx >= pillX && mx < volX + 20 && my >= row2 - 10 && my < row2 + 10) {
				if (mx >= volX + 4) {
					controller.toggleMute();
				} else {
					draggingVolume = true;
					applyVolumeFromPill(mx, pillX, pillW, 16);
				}
				return;
			}
			MiniButton hit = miniButtonAt(b, mx, my);
			switch (hit) {
				case VOLUME -> controller.toggleMute();
				case PREV -> controller.previousShort();
				case PLAY -> controller.togglePlayPause();
				case NEXT -> controller.nextShort();
				case LIKE -> controller.toggleLike();
				case COMMENTS -> controller.toggleComments();
				case CAPTIONS -> controller.toggleSubtitles();
				case NONE -> {
				}
			}
			if (hit != MiniButton.NONE) {
				return;
			}
			int barY = miniBarY(b) - 3;
			if (mx >= b.footerX() && mx <= b.footerX() + b.footerWidth() && my >= barY && my <= barY + 9) {
				startScrub(b, mx);
				return;
			}
		} else if (gate == Gate.LOGIN && allowOpenSettings && mx >= b.footerX() && my < miniBarY(b)) {
			openSettings();
			return;
		}
		startMove(b, mx, my);
	}

	private void clickCard(HudBounds b, double mx, double my, Gate gate, boolean allowOpenSettings, boolean editorMode) {
		List<OverlayButton> buttons = overlayButtons(editorMode);
		int count = buttons.size();
		cardButtonCount = count;
		int size = buttonSize(b, count);
		int btnX = rightButtonX(b, size);
		int volY = rightButtonY(b, count, size, buttons.indexOf(OverlayButton.VOLUME));
		int pillW = volumePillWidth(b, size);
		int pillX = btnX + size - pillW;

		if (volumePillOpen && mx >= pillX && mx < btnX + size && my >= volY - 2 && my < volY + size + 2) {
			if (mx >= btnX) {
				controller.toggleMute();
			} else {
				draggingVolume = true;
				applyVolumeFromPill(mx, pillX, pillW, size);
			}
			return;
		}

		for (int i = 0; i < count; i++) {
			OverlayButton kind = buttons.get(i);
			if (!buttonEnabled(kind, gate) || !inBox(mx, my, btnX, rightButtonY(b, count, size, i), size)) continue;
			switch (kind) {
				case LIKE -> controller.toggleLike();
				case COMMENTS -> controller.toggleComments();
				case PREV -> controller.previousShort();
				case PLAY -> controller.togglePlayPause();
				case NEXT -> controller.nextShort();
				case VOLUME -> controller.toggleMute();
				case CAPTIONS -> controller.toggleSubtitles();
				case SETTINGS -> {
					if (allowOpenSettings) {
						openSettings();
					}
				}
			}
			return;
		}

		if (clickGateButton(mx, my, allowOpenSettings)) {
			return;
		}
		if (gate == Gate.NONE && my >= b.y() + b.height() - 10) {
			startScrub(b, mx);
			return;
		}
		if (editorMode || my <= b.videoY() + 18) {
			startMove(b, mx, my);
			return;
		}
		if (gate == Gate.LOGIN) {
			if (allowOpenSettings) {
				openSettings();
			}
		} else if (gate == Gate.NONE) {
			controller.togglePlayPause();
		}
	}

	private static void openSettings() {
		McPlatform.get().setScreen(Minecraft.getInstance(), DoomscrollingClient.createScreen(null));
	}

	private void startScrub(HudBounds b, double mx) {
		scrubbing = true;
		scrubRatio = -1.0f;
		scrubTo(b, mx);
	}

	/** Held still this is called with the same position in every frame. */
	private void scrubTo(HudBounds b, double mx) {
		float ratio = (float) Math.max(0.0, Math.min(1.0, (mx - b.footerX()) / Math.max(1.0, b.footerWidth())));
		if (ratio != scrubRatio) {
			scrubRatio = ratio;
			controller.seekToRatio(ratio);
		}
	}

	private void startMove(HudBounds b, double mx, double my) {
		draggingHud = true;
		dragOffsetX = (int) mx - b.x();
		dragOffsetY = (int) my - b.y();
	}

	/** Hover for the comments page; cheap and safe to call on every frame. */
	public void handleMouseMove(double mx, double my, int screenWidth, int screenHeight) {
		if (lastBounds != null && commentsPanel.isVisible() && !privateMode.blocked() && !draggingHud
				&& activeResizeEdge == ResizeEdge.NONE) {
			commentsPanel.handleMove(mx, my, lastBounds, screenWidth, screenHeight);
		}
	}

	public boolean handleMouseDrag(double mx, double my, int screenWidth, int screenHeight) {
		HudBounds b = lastBounds;
		if (b == null) {
			return false;
		}
		if (commentsPanel.handleDrag(mx, my, b, screenWidth, screenHeight)) {
			return true;
		}
		if (draggingVolume) {
			if (controller.config().layoutMode == DoomscrollingConfig.LayoutMode.COMPACT_AUDIO) {
				int pillW = miniPillW(b);
				applyVolumeFromPill(mx, miniVolumeX(b) + 20 - pillW, pillW, 16);
			} else {
				int size = buttonSize(b, cardButtonCount);
				int pillW = volumePillWidth(b, size);
				applyVolumeFromPill(mx, rightButtonX(b, size) + size - pillW, pillW, size);
			}
			return true;
		}
		if (activeResizeEdge != ResizeEdge.NONE) {
			applyResizeDrag((int) mx, (int) my, screenWidth, screenHeight);
			return true;
		}
		if (scrubbing) {
			scrubTo(b, mx);
			return true;
		}
		if (draggingHud) {
			DoomscrollingConfig cfg = controller.config();
			cfg.posX = HudBounds.normalizedX((int) mx - dragOffsetX, b.width(), screenWidth);
			cfg.posY = HudBounds.normalizedY((int) my - dragOffsetY, b.height(), screenHeight);
			return true;
		}
		return false;
	}

	public boolean handleMouseRelease() {
		if (commentsPanel.handleRelease()) {
			return true;
		}
		if (draggingVolume) {
			draggingVolume = false;
			return true;
		}
		if (activeResizeEdge != ResizeEdge.NONE) {
			activeResizeEdge = ResizeEdge.NONE;
			controller.saveSoon();
			return true;
		}
		if (scrubbing) {
			scrubbing = false;
			return true;
		}
		if (draggingHud) {
			draggingHud = false;
			controller.saveSoon();
			return true;
		}
		return false;
	}

	public boolean handleMouseScroll(double mx, double my, double scrollY, int screenWidth, int screenHeight) {
		if (!controller.config().hudVisible || privateMode.blocked()) {
			return false;
		}
		HudBounds b = HudBounds.compute(controller.config(), screenWidth, screenHeight);
		if (commentsPanel.isVisible() && commentsPanel.handleScroll(mx, my, scrollY, b, screenWidth, screenHeight)) {
			return true;
		}
		if (!b.contains(mx, my)) {
			return false;
		}
		if (volumePillOpen) {
			if (scrollY < 0.0 && controller.config().muted) {
				return true;
			}
			controller.setVolume(controller.config().volume + (float) Math.max(-0.05, Math.min(0.05, scrollY * 0.05)));
			return true;
		}
		stepByScroll(scrollY);
		return true;
	}

	/** One wheel notch or one trackpad swipe moves one video, however many events it produces. */
	private void stepByScroll(double scrollY) {
		long now = LunarDraw.nowMs();
		if (now - lastScrollStepMs < SCROLL_PAUSE_MS) {
			scrollAccumulator = 0.0;
			return;
		}
		if (scrollAccumulator * scrollY < 0.0) {
			scrollAccumulator = 0.0;
		}
		scrollAccumulator += scrollY;
		if (Math.abs(scrollAccumulator) < SCROLL_STEP) {
			return;
		}
		boolean forward = scrollAccumulator < 0.0;
		scrollAccumulator = 0.0;
		lastScrollStepMs = now;
		if (forward) {
			controller.nextShort();
		} else {
			controller.previousShort();
		}
	}

	private void applyVolumeFromPill(double mx, int pillX, int pillW, int pillH) {
		int trackLeft = pillX + 7;
		int trackW = Math.max(12, pillX + pillW - pillH - 3 - trackLeft);
		controller.setVolume((float) Math.max(0.0, Math.min(1.0, (mx - trackLeft) / (double) trackW)));
	}

	private void applyResizeDrag(int mx, int my, int screenWidth, int screenHeight) {
		DoomscrollingConfig cfg = controller.config();
		int dx = mx - resizeStartMouseX;
		int dy = my - resizeStartMouseY;

		int deltaW = switch (activeResizeEdge) {
			case LEFT -> -dx;
			case RIGHT -> dx;
			case TOP -> Math.round(-dy * 9.0f / 16.0f);
			case BOTTOM -> Math.round(dy * 9.0f / 16.0f);
			case TOP_LEFT -> Math.round((-dx - dy * 9.0f / 16.0f) * 0.5f);
			case TOP_RIGHT -> Math.round((dx - dy * 9.0f / 16.0f) * 0.5f);
			case BOTTOM_LEFT -> Math.round((-dx + dy * 9.0f / 16.0f) * 0.5f);
			case BOTTOM_RIGHT -> Math.round((dx + dy * 9.0f / 16.0f) * 0.5f);
			case NONE -> 0;
		};

		cfg.hudWidth = Math.max(DoomscrollingConfig.MIN_HUD_WIDTH, Math.min(DoomscrollingConfig.MAX_HUD_WIDTH, resizeStartWidth + deltaW));
		HudBounds updated = HudBounds.compute(cfg, screenWidth, screenHeight);

		boolean anchorRight = activeResizeEdge == ResizeEdge.LEFT
				|| activeResizeEdge == ResizeEdge.TOP_LEFT
				|| activeResizeEdge == ResizeEdge.BOTTOM_LEFT;
		boolean anchorBottom = activeResizeEdge == ResizeEdge.TOP
				|| activeResizeEdge == ResizeEdge.TOP_LEFT
				|| activeResizeEdge == ResizeEdge.TOP_RIGHT;

		int newX = anchorRight ? (resizeAnchorRight - updated.width()) : resizeStartLeft;
		int newY = anchorBottom ? (resizeAnchorBottom - updated.height()) : resizeStartTop;
		cfg.posX = HudBounds.normalizedX(newX, updated.width(), screenWidth);
		cfg.posY = HudBounds.normalizedY(newY, updated.height(), screenHeight);
	}

	private static ResizeEdge detectResizeEdge(HudBounds b, double mx, double my) {
		int pad = 4;
		if (mx < b.x() - pad || mx > b.x() + b.width() + pad || my < b.y() - pad || my > b.y() + b.height() + pad) {
			return ResizeEdge.NONE;
		}
		boolean nearL = mx <= b.x() + RESIZE_EDGE_HIT - pad;
		boolean nearR = mx >= b.x() + b.width() - RESIZE_EDGE_HIT + pad;
		boolean nearT = my <= b.y() + RESIZE_EDGE_HIT - pad;
		boolean nearB = my >= b.y() + b.height() - RESIZE_EDGE_HIT + pad;
		boolean cornerL = mx <= b.x() + RESIZE_EDGE_HIT;
		boolean cornerR = mx >= b.x() + b.width() - RESIZE_EDGE_HIT;
		boolean cornerT = my <= b.y() + RESIZE_EDGE_HIT;
		boolean cornerB = my >= b.y() + b.height() - RESIZE_EDGE_HIT;

		if (cornerT && cornerL) return ResizeEdge.TOP_LEFT;
		if (cornerT && cornerR) return ResizeEdge.TOP_RIGHT;
		if (cornerB && cornerL) return ResizeEdge.BOTTOM_LEFT;
		if (cornerB && cornerR) return ResizeEdge.BOTTOM_RIGHT;
		if (nearL) return ResizeEdge.LEFT;
		if (nearR) return ResizeEdge.RIGHT;
		if (nearT) return ResizeEdge.TOP;
		if (nearB) return ResizeEdge.BOTTOM;
		return ResizeEdge.NONE;
	}

	private static boolean buttonEnabled(OverlayButton kind, Gate gate) {
		return gate == Gate.NONE || kind == OverlayButton.SETTINGS || kind == OverlayButton.VOLUME
				|| (gate == Gate.LOGIN && (kind == OverlayButton.PREV || kind == OverlayButton.NEXT || kind == OverlayButton.COMMENTS));
	}

	private static List<OverlayButton> overlayButtons(boolean editorMode) {
		return editorMode ? EDITOR_BUTTONS : HUD_BUTTONS;
	}

	private static int buttonRoom(HudBounds b) {
		return b.videoHeight() - 18 - 8;
	}

	private static int buttonSize(HudBounds b, int count) {
		return Math.max(8, Math.min(OVERLAY_BTN_SIZE, buttonRoom(b) / count));
	}

	private static int buttonGap(HudBounds b, int count, int size) {
		return Math.max(0, Math.min(OVERLAY_BTN_GAP, (buttonRoom(b) - count * size) / Math.max(1, count - 1)));
	}

	private static int rightButtonX(HudBounds b, int size) {
		return b.videoX() + b.videoWidth() - size - 4;
	}

	private static int rightButtonY(HudBounds b, int count, int size, int index) {
		int gap = buttonGap(b, count, size);
		int totalH = count * size + (count - 1) * gap;
		int startY = Math.max(b.videoY() + 18, b.videoY() + b.videoHeight() - 8 - totalH);
		return startY + index * (size + gap);
	}

	private static int volumePillWidth(HudBounds b, int size) {
		return Math.min(size + VOLUME_PILL_EXTRA_W, b.videoWidth() - 8);
	}

	private static boolean inBox(double mx, double my, int x, int y, int size) {
		return inRect(mx, my, x, y, size, size);
	}

	private static boolean inRect(double mx, double my, int x, int y, int w, int h) {
		return mx >= x && mx < x + w && my >= y && my < y + h;
	}
}
