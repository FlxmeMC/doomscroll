package dev.doomscrolling.ui;

import com.mojang.blaze3d.platform.InputConstants;
import dev.doomscrolling.browser.ShortsBrowserController;
import dev.doomscrolling.config.DoomscrollingConfig;
import dev.doomscrolling.config.DoomscrollingConfig.FeedPlatform;
import dev.doomscrolling.platform.McPlatform;
import dev.doomscrolling.platform.UiCanvas;
import dev.doomscrolling.ui.CommentsLayout.EditorPanel;
import dev.doomscrolling.ui.CommentsLayout.Rect;
import dev.doomscrolling.web.WebEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.Screen;

import java.util.ArrayList;
import java.util.List;

/** The editor: move and resize the HUD and change every setting. */
public final class OverlayScreenLogic {

	private static final int ROWS = 8;
	private static final long CONFIRM_MS = 6_000L;
	private static final String DEFAULT_HINT = "Drag to move, edges to resize";

	private record Control(Rect area, Runnable action, String label, String hint, boolean active, boolean enabled) {
	}

	private final Screen parent;
	private final ShortsBrowserController controller;
	private final LunarHudRenderer hudRenderer;

	private Minecraft minecraft;
	private Font font;
	private int width;
	private int height;

	private EditorPanel panel;
	private final List<Control> controls = new ArrayList<>();
	private WebEngine.Status shownStatus;
	private ShortsBrowserController.Gate shownGate;
	private boolean shownSignedIn;
	private boolean shownBlocked;
	private boolean shownChecking;
	private int shownPercent;
	private long confirmUntilMs = 0L;

	private Rect notice;
	private final List<Control> noticeControls = new ArrayList<>();
	private List<String> noticeLines = List.of();

	public OverlayScreenLogic(Screen parent, ShortsBrowserController controller, LunarHudRenderer hudRenderer) {
		this.parent = parent;
		this.controller = controller;
		this.hudRenderer = hudRenderer;
	}

	public void init(Minecraft minecraft, Font font, int width, int height) {
		this.minecraft = minecraft;
		this.font = font;
		this.width = width;
		this.height = height;
		hudRenderer.resetInteraction();
		rebuild();
	}

	private void rebuild() {
		DoomscrollingConfig cfg = controller.config();
		shownStatus = controller.engine().status();
		shownGate = controller.gate();
		shownSignedIn = controller.state().signedIn();
		shownBlocked = hudRenderer.privateMode().blocked();
		shownChecking = PrivateMode.checking();
		shownPercent = percent();
		controls.clear();
		panel = EditorPanel.compute(width, height, ROWS, cfg.posX >= 0.45f);

		controls.add(new Control(panel.closeButton(), this::onClose, "x", null, false, true));
		int row = 0;
		FeedPlatform[] platforms = FeedPlatform.values();
		for (int i = 0; i < platforms.length; i++) {
			FeedPlatform platform = platforms[i];
			add(panel.cell(row, i, platforms.length), platform.shortName(), "Watch " + platform.displayName(),
					cfg.activePlatform() == platform, () -> {
						confirmUntilMs = 0L;
						controller.setPlatform(platform);
					});
		}

		row++;
		addAccountRow(row);

		row++;
		add(panel.cell(row, 0, 2), "Auto: " + onOff(cfg.autoScroll), "Next video when one ends", cfg.autoScroll, () -> {
			cfg.autoScroll = !cfg.autoScroll;
			controller.applySettingsChanged();
		});
		add(panel.cell(row, 1, 2), "Delay: " + cfg.autoScrollDelayMs + "ms", "Pause before the next video", false, () -> {
			cfg.autoScrollDelayMs = cfg.nextAutoScrollDelayMs();
			controller.applySettingsChanged();
		});

		row++;
		add(panel.cell(row, 0, 2), "View: " + cfg.layoutModeDisplayName(), "Full video or mini player", false, () -> {
			cfg.layoutMode = cfg.layoutMode.next();
			controller.applySettingsChanged();
		});
		add(panel.cell(row, 1, 2), cfg.accentTheme.displayName(), "Accent color", true, () -> {
			cfg.accentTheme = cfg.accentTheme.next();
			controller.applySettingsChanged();
		});

		row++;
		add(panel.cell(row, 0, 2), "Res: " + cfg.qualityPreset.displayName(), "Video resolution", false, () -> {
			cfg.qualityPreset = cfg.qualityPreset.next();
			controller.applySettingsChanged();
		});
		add(panel.cell(row, 1, 2), "FPS: " + cfg.browserFps, "Video frame rate", false, () -> {
			cfg.browserFps = cfg.nextFpsCap();
			controller.applySettingsChanged();
		});

		row++;
		add(panel.cell(row, 0, 2), "Sleep: " + onOff(cfg.pauseWhenHidden), "Pause while hidden or tabbed out", cfg.pauseWhenHidden, () -> {
			cfg.pauseWhenHidden = !cfg.pauseWhenHidden;
			controller.applySettingsChanged();
		});
		add(panel.cell(row, 1, 2), "HUD: " + onOff(cfg.hudVisible), "Show the video in game", cfg.hudVisible, controller::toggleHudVisible);

		row++;
		boolean supported = PrivateMode.isSupported();
		if (supported || cfg.hideFromCapture) {
			add(panel.cell(row, 0, 1), "Hide from capture: " + onOff(cfg.hideFromCapture), "Only you see it, recordings do not",
					cfg.hideFromCapture, controller::toggleHideFromCapture);
		} else {
			controls.add(new Control(panel.cell(row, 0, 1), () -> { },
					shownChecking ? "Hide from capture..." : "Hide from capture: Windows only",
					shownChecking ? null : "Needs Windows 10 2004 or newer", false, false));
		}

		row++;
		add(panel.cell(row, 0, 2), "Refresh", "Load the feed again", false, controller::openShortsFeed);
		add(panel.cell(row, 1, 2), "Reset Layout", "Default size and position", false, () -> {
			cfg.resetPosition();
			controller.applySettingsChanged();
		});

		if (shownBlocked) {
			buildNotice();
		}
	}

	private void addAccountRow(int row) {
		FeedPlatform platform = controller.config().activePlatform();
		Rect cell = panel.cell(row, 0, 1);
		switch (shownStatus) {
			case NO_BROWSER -> {
				if (controller.config().browserPath.isEmpty()) {
					add(panel.cell(row, 0, 2), "Download one", "Chrome for Testing, about 170 MB", true, controller::findBrowser);
					add(panel.cell(row, 1, 2), "Look again", controller.engine().statusDetail(), false, controller::startBrowser);
				} else {
					add(cell, "Look for the browser again", "Fix browserPath in the config", true, controller::findBrowser);
				}
			}
			case INSTALLING -> controls.add(new Control(cell, () -> { }, "Downloading: " + shownPercent + "%", null, false, false));
			case FAILED -> add(cell, "Start the browser again", controller.engine().statusDetail(), true,
					controller::startBrowser);
			case SIGN_IN -> add(cell, "Done signing in", "Closes the sign-in window", true,
					() -> controller.engine().finishSignIn());
			case STARTING, STOPPED -> controls.add(new Control(cell, () -> { }, "Starting the browser...", null, false, false));
			case READY -> {
				boolean confirming = LunarDraw.nowMs() < confirmUntilMs;
				if (confirming) {
					add(cell, "Window is NOT hidden. Open?", "The sign-in window shows in recordings", true, this::openAccount);
				} else {
					boolean gated = shownGate == ShortsBrowserController.Gate.LOGIN;
					String label = !shownSignedIn ? LunarHudRenderer.signInLabel(platform)
							: gated ? "Verify with " + platform.shortName() : platform.shortName() + " account";
					add(cell, label, "Opens a normal browser window", !shownSignedIn || gated, this::openAccount);
				}
			}
		}
	}

	private void openAccount() {
		long now = LunarDraw.nowMs();
		if (controller.config().hideFromCapture && now >= confirmUntilMs) {
			confirmUntilMs = now + CONFIRM_MS;
			return;
		}
		confirmUntilMs = 0L;
		controller.openAccountWindow();
	}

	private void add(Rect area, String label, String hint, boolean active, Runnable action) {
		controls.add(new Control(area, action, label, hint, active, true));
	}

	/** Shown in the game itself when the private overlay does not work: nothing else may be drawn there. */
	private void buildNotice() {
		noticeControls.clear();
		String reason = hudRenderer.privateMode().failure();
		int w = Math.min(width - 12, 250);
		noticeLines = CommentsLayout.wrap("Hide from capture does not work: " + (reason == null ? "" : reason)
				+ ". The HUD stays hidden until you decide.", w - 20, font::width);
		int h = 24 + Math.min(noticeLines.size(), 5) * 10 + 30;
		notice = new Rect((width - w) / 2, Math.max(4, (height - h) / 2), w, h);
		int by = notice.y() + h - 26;
		int bw = (w - 28) / 3;
		noticeControls.add(new Control(new Rect(notice.x() + 8, by, bw, 18), () -> hudRenderer.privateMode().retry(), "Try again", null, true, true));
		noticeControls.add(new Control(new Rect(notice.x() + 14 + bw, by, bw, 18), controller::toggleHideFromCapture, "Turn it off", null, false, true));
		noticeControls.add(new Control(new Rect(notice.x() + 20 + bw * 2, by, bw, 18), this::onClose, "Close", null, false, true));
	}

	private static String onOff(boolean on) {
		return on ? "ON" : "OFF";
	}

	private int percent() {
		return Math.round(Math.max(0.0f, Math.min(1.0f, controller.engine().installProgress())) * 100.0f);
	}

	public void tick() {
		boolean confirmExpired = confirmUntilMs > 0L && LunarDraw.nowMs() >= confirmUntilMs;
		if (confirmExpired) {
			confirmUntilMs = 0L;
		}
		if (confirmExpired
				|| controller.engine().status() != shownStatus
				|| controller.gate() != shownGate
				|| controller.state().signedIn() != shownSignedIn
				|| hudRenderer.privateMode().blocked() != shownBlocked
				|| PrivateMode.checking() != shownChecking
				|| (shownStatus == WebEngine.Status.INSTALLING && percent() != shownPercent)) {
			rebuild();
		}
	}

	public void onClose() {
		hudRenderer.resetInteraction();
		if (minecraft != null) {
			McPlatform.get().setScreen(minecraft, parent);
		}
	}

	public void renderBackground(UiCanvas g) {
		if (!hudRenderer.privateMode().enabled()) {
			g.fill(0, 0, width, height, 0x48080808);
		}
	}

	public void render(UiCanvas game, int mouseX, int mouseY) {
		PrivateMode privateMode = hudRenderer.privateMode();
		UiCanvas g = privateMode.begin(game);
		if (g == null) {
			if (privateMode.blocked() && shownBlocked) {
				renderNotice(game, mouseX, mouseY);
			}
			hudRenderer.keepCursor(game);
			return;
		}
		boolean overPanel = panel.contains(mouseX, mouseY) && !hudRenderer.isDraggingOrResizing();
		if (controller.config().hudVisible) {
			hudRenderer.drawCard(g, game, font, width, height,
					overPanel ? -1000 : mouseX, overPanel ? -1000 : mouseY, true, true, true);
		}
		renderPanel(g, mouseX, mouseY, overPanel);
		privateMode.end();
	}

	private void renderPanel(UiCanvas g, int mouseX, int mouseY, boolean overPanel) {
		int accent = controller.config().accentTheme.argb();
		LunarDraw.drawGlassCard(g, panel.x(), panel.y(), panel.w(), panel.h(), 0xFA0F0F0F);
		g.drawText(font, "Doomscroll", panel.x() + 8, panel.y() + (panel.headerH() - font.lineHeight) / 2 + 1, LunarDraw.COLOR_TEXT_PRIMARY, false);

		String hint = DEFAULT_HINT;
		for (int i = 0; i < controls.size(); i++) {
			Control c = controls.get(i);
			boolean hovered = overPanel && c.area.contains(mouseX, mouseY);
			LunarDraw.drawLunarButton(g, font, c.area.x(), c.area.y(), c.area.w(), c.area.h(), c.label, hovered, c.active, c.enabled, accent);
			if (hovered && c.hint != null && !c.hint.isEmpty()) {
				hint = c.hint;
			}
		}
		if (panel.footerH() > 0) {
			g.drawCenteredText(font, LunarDraw.fit(font, hint, panel.w() - 12), panel.x() + panel.w() / 2,
					panel.footerTextY(font.lineHeight), LunarDraw.COLOR_TEXT_MUTED);
		}
	}

	private void renderNotice(UiCanvas g, int mouseX, int mouseY) {
		LunarDraw.drawGlassCard(g, notice.x(), notice.y(), notice.w(), notice.h(), 0xF4181818);
		g.drawText(font, "Doomscroll", notice.x() + 8, notice.y() + 8, LunarDraw.COLOR_TEXT_PRIMARY, false);
		int y = notice.y() + 22;
		for (int i = 0; i < Math.min(noticeLines.size(), 5); i++) {
			g.drawText(font, noticeLines.get(i), notice.x() + 8, y, LunarDraw.COLOR_TEXT_SECONDARY, false);
			y += 10;
		}
		for (int i = 0; i < noticeControls.size(); i++) {
			Control c = noticeControls.get(i);
			LunarDraw.drawLunarButton(g, font, c.area.x(), c.area.y(), c.area.w(), c.area.h(), c.label,
					c.area.contains(mouseX, mouseY), c.active, true, 0xFFD4D4D4);
		}
	}

	public boolean mouseClicked(double mx, double my, int button) {
		if (panel == null) {
			return false;
		}
		boolean blocked = hudRenderer.privateMode().blocked();
		if (blocked && !shownBlocked) {
			rebuild();
		}
		if (!blocked && !panel.contains(mx, my)) {
			return hudRenderer.handleMouseClick(mx, my, button, width, height, false, true);
		}
		if (button == InputConstants.MOUSE_BUTTON_LEFT) {
			for (Control c : List.copyOf(blocked ? noticeControls : controls)) {
				if (c.enabled && c.area.contains(mx, my)) {
					c.action.run();
					rebuild();
					break;
				}
			}
		}
		return true;
	}

	public boolean mouseReleased(double mx, double my, int button) {
		if (button != InputConstants.MOUSE_BUTTON_LEFT || !hudRenderer.handleMouseRelease()) {
			return false;
		}
		rebuild();
		return true;
	}

	public void mouseMoved(double mx, double my) {
		if (panel != null && !panel.contains(mx, my)) {
			hudRenderer.handleMouseMove(mx, my, width, height);
		}
	}

	public boolean mouseDragged(double mx, double my) {
		return hudRenderer.handleMouseDrag(mx, my, width, height);
	}

	public boolean mouseScrolled(double mx, double my, double scrollY) {
		if (panel != null && panel.contains(mx, my)) {
			return true;
		}
		return hudRenderer.handleMouseScroll(mx, my, scrollY, width, height);
	}

	public boolean keyPressed(int key, int scancode, int modifiers, Object rawEvent) {
		if (key == InputConstants.KEY_ESCAPE) {
			onClose();
			return true;
		}
		return false;
	}
}
