package dev.doomscrolling.ui;

import dev.doomscrolling.browser.CommentsController;
import dev.doomscrolling.browser.ShortsBrowserController;
import dev.doomscrolling.platform.UiCanvas;
import dev.doomscrolling.ui.CommentsLayout.PageSize;
import dev.doomscrolling.ui.CommentsLayout.Panel;
import dev.doomscrolling.ui.CommentsLayout.Rect;
import dev.doomscrolling.web.FrameSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;

/** The comments page shown beside the HUD card. Read-only: there is no way to post from here. */
final class CommentsPanel {

	private static final int HEADER_H = 18;
	private static final int CLOSE_SIZE = 14;

	private final ShortsBrowserController controller;
	private boolean pressed;
	private boolean resizing;
	private boolean hovering;
	private double lastMx = Double.NaN;
	private double lastMy = Double.NaN;
	private boolean placeholderShown = true;

	private Panel panel;
	private Rect content;
	private PageSize pageSize;
	private HudBounds panelCard;
	private int panelWidth;
	private int panelScreenW;
	private int panelScreenH;
	private double panelScale;

	CommentsPanel(ShortsBrowserController controller) {
		this.controller = controller;
	}

	boolean isVisible() {
		return controller.isCommentsOpen() && controller.config().hudVisible;
	}

	boolean isDragging() {
		return pressed || resizing;
	}

	private Panel place(HudBounds card, int screenWidth, int screenHeight) {
		int wanted = controller.config().commentsWidth;
		double guiScale = Minecraft.getInstance().getWindow().getGuiScale();
		if (panel == null || !card.equals(panelCard) || wanted != panelWidth || guiScale != panelScale
				|| screenWidth != panelScreenW || screenHeight != panelScreenH) {
			panel = CommentsLayout.place(card, wanted, screenWidth, screenHeight);
			content = panel.content();
			pageSize = CommentsLayout.pageSize(content.w(), content.h(), guiScale);
			panelCard = card;
			panelWidth = wanted;
			panelScreenW = screenWidth;
			panelScreenH = screenHeight;
			panelScale = guiScale;
		}
		return panel;
	}

	/** frameIds: the canvas takes FrameSource objects as texture ids (the private overlay). */
	void render(
			UiCanvas g,
			Font font,
			HudBounds card,
			int screenWidth,
			int screenHeight,
			double mouseX,
			double mouseY,
			boolean interactive,
			boolean frameIds,
			int accent,
			int bg
	) {
		Panel p = place(card, screenWidth, screenHeight);
		Rect r = p.rect();
		CommentsController comments = controller.comments();
		comments.layout(pageSize.cssW(), pageSize.cssH(), pageSize.scale());

		LunarDraw.drawGlassCard(g, r.x(), r.y(), r.w(), r.h(), bg | 0xF0000000, resizing ? accent : 0);

		Object tex = null;
		if (comments.frameReady()) {
			FrameSource frames = comments.frames();
			tex = frameIds ? frames : comments.uploadTexture();
		}
		placeholderShown = tex == null;
		if (tex != null) {
			g.blitTexture(tex, content.x(), content.y(), content.w(), content.h());
		} else {
			renderPlaceholder(g, font, r, mouseX, mouseY, accent);
		}

		if (interactive) {
			if (wantsResizeCursor(mouseX, mouseY)) {
				int ex = p.side() == CommentsLayout.Side.RIGHT ? r.x() + r.w() - 1 : r.x();
				int mid = r.y() + r.h() / 2;
				g.fill(ex, mid - 14, ex + 1, mid + 14, accent);
			}
			forwardMove(mouseX, mouseY);
		}
	}

	private void renderPlaceholder(UiCanvas g, Font font, Rect r, double mouseX, double mouseY, int accent) {
		g.drawText(font, "Comments", r.x() + 7, r.y() + 6, LunarDraw.COLOR_TEXT_PRIMARY, false);
		LunarDraw.drawCloseIcon(g, closeX(r) + CLOSE_SIZE / 2, closeY(r) + CLOSE_SIZE / 2,
				onClose(r, mouseX, mouseY) ? accent : LunarDraw.COLOR_TEXT_SECONDARY);
		g.fill(r.x() + 1, r.y() + HEADER_H, r.x() + r.w() - 1, r.y() + HEADER_H + 1, LunarDraw.COLOR_BORDER_SUBTLE);
		int cx = r.x() + r.w() / 2;
		int cy = r.y() + HEADER_H + (r.h() - HEADER_H) / 2;
		int barW = Math.min(56, r.w() - 20);
		LunarDraw.drawIndeterminateBar(g, cx - barW / 2, cy - 4, barW, 2, accent);
		g.drawCenteredText(font, LunarDraw.fit(font, "Loading comments", r.w() - 8), cx, cy + 4, LunarDraw.COLOR_TEXT_MUTED);
	}

	private static int closeX(Rect r) {
		return r.x() + r.w() - CLOSE_SIZE - 3;
	}

	private static int closeY(Rect r) {
		return r.y() + 2;
	}

	private static boolean onClose(Rect r, double mx, double my) {
		return mx >= closeX(r) && mx < closeX(r) + CLOSE_SIZE && my >= closeY(r) && my < closeY(r) + CLOSE_SIZE;
	}

	private void forwardMove(double mx, double my) {
		if (mx == lastMx && my == lastMy) return;
		lastMx = mx;
		lastMy = my;
		boolean inside = !resizing && (pressed || content.contains(mx, my));
		if (inside) {
			hovering = true;
			controller.comments().mouseMove(fx(mx), fy(my));
		} else {
			endHover();
		}
	}

	void handleMove(double mx, double my, HudBounds card, int screenWidth, int screenHeight) {
		place(card, screenWidth, screenHeight);
		forwardMove(mx, my);
	}

	private void endHover() {
		if (hovering) {
			hovering = false;
			controller.comments().mouseMove(-0.1, -0.1);
		}
	}

	/** Returns true when the click landed on the panel (it is consumed either way). */
	boolean handleClick(double mx, double my, HudBounds card, int screenWidth, int screenHeight) {
		Panel p = place(card, screenWidth, screenHeight);
		Rect r = p.rect();
		if (p.onOuterEdge(mx, my)) {
			resizing = true;
			return true;
		}
		if (!r.contains(mx, my)) {
			return false;
		}
		if (placeholderShown) {
			if (onClose(r, mx, my)) {
				controller.setCommentsOpen(false);
			}
			return true;
		}
		if (content.contains(mx, my)) {
			pressed = true;
			hovering = true;
			lastMx = mx;
			lastMy = my;
			controller.comments().mouseMove(fx(mx), fy(my));
			controller.comments().mousePress(fx(mx), fy(my), 0);
		}
		return true;
	}

	boolean handleDrag(double mx, double my, HudBounds card, int screenWidth, int screenHeight) {
		if (!isDragging()) {
			return false;
		}
		Panel p = place(card, screenWidth, screenHeight);
		if (resizing) {
			controller.config().commentsWidth = p.widthForEdge(mx);
		} else {
			forwardMove(mx, my);
		}
		return true;
	}

	boolean handleRelease() {
		if (resizing) {
			resizing = false;
			controller.saveSoon();
			return true;
		}
		if (pressed) {
			pressed = false;
			controller.comments().mouseRelease(fx(lastMx), fy(lastMy), 0);
			return true;
		}
		return false;
	}

	boolean handleScroll(double mx, double my, double scrollY, HudBounds card, int screenWidth, int screenHeight) {
		if (!place(card, screenWidth, screenHeight).rect().contains(mx, my)) {
			return false;
		}
		controller.comments().wheel(fx(mx), fy(my), scrollY);
		return true;
	}

	boolean wantsResizeCursor(double mx, double my) {
		return resizing || (!pressed && panel != null && panel.onOuterEdge(mx, my));
	}

	boolean contains(double mx, double my) {
		return panel != null && panel.rect().contains(mx, my);
	}

	void reset() {
		handleRelease();
		endHover();
		lastMx = Double.NaN;
		lastMy = Double.NaN;
	}

	private double fx(double mx) {
		return content == null ? 0.0 : clamp((mx - content.x()) / content.w());
	}

	private double fy(double my) {
		return content == null ? 0.0 : clamp((my - content.y()) / content.h());
	}

	private static double clamp(double v) {
		return Double.isNaN(v) ? 0.0 : Math.max(0.0, Math.min(0.9999, v));
	}
}
