package dev.doomscrolling.ui;

import dev.doomscrolling.platform.UiCanvas;
import net.minecraft.client.gui.Font;

public final class LunarDraw {

	public static final int COLOR_YT_BLACK = 0xE80F0F0F;
	public static final int COLOR_SURFACE_ELEVATED = 0xE0212121;
	public static final int COLOR_SURFACE_HOVER = 0xF0323232;
	public static final int COLOR_OVERLAY_PILL = 0xB80F0F0F;
	public static final int COLOR_OVERLAY_PILL_HOVER = 0xE6272727;
	public static final int COLOR_BORDER_SUBTLE = 0x22FFFFFF;
	public static final int COLOR_BORDER_DARK = 0x77000000;
	public static final int COLOR_TRACK = 0x66484848;
	public static final int COLOR_TEXT_PRIMARY = 0xFFF1F1F1;
	public static final int COLOR_TEXT_SECONDARY = 0xFFAAAAAA;
	public static final int COLOR_TEXT_MUTED = 0xFF717171;
	public static final int COLOR_YT_RED = 0xFFFF0033;

	private LunarDraw() {
	}

	public static long nowMs() {
		return System.nanoTime() / 1_000_000L;
	}

	public static void drawGlassCard(UiCanvas g, int x, int y, int w, int h, int bgArgb) {
		drawGlassCard(g, x, y, w, h, bgArgb, 0);
	}

	/** highlightArgb 0 draws the normal border. */
	public static void drawGlassCard(UiCanvas g, int x, int y, int w, int h, int bgArgb, int highlightArgb) {
		boolean highlight = highlightArgb != 0;
		g.fill(x + 2, y + h, x + w + 2, y + h + 2, 0x3D000000);
		g.fill(x + w, y + 2, x + w + 2, y + h, 0x3D000000);
		g.fill(x, y, x + w, y + h, bgArgb);
		g.fill(x, y, x + w, y + 1, highlight ? highlightArgb : COLOR_BORDER_SUBTLE);
		g.fill(x, y + h - 1, x + w, y + h, highlight ? highlightArgb : COLOR_BORDER_DARK);
		g.fill(x, y + 1, x + 1, y + h - 1, highlight ? highlightArgb : 0x18FFFFFF);
		g.fill(x + w - 1, y + 1, x + w, y + h - 1, highlight ? highlightArgb : 0x18FFFFFF);
	}

	public static void drawProgressBar(
			UiCanvas g,
			int x,
			int y,
			int w,
			int h,
			float progress,
			int accentArgb,
			boolean showKnob
	) {
		g.fill(x, y, x + w, y + h, COLOR_TRACK);
		float clamped = Math.max(0.0f, Math.min(1.0f, progress));
		int fillW = Math.round(w * clamped);
		if (fillW > 0) {
			g.fill(x, y, x + fillW, y + h, accentArgb);
		}
		if (showKnob) {
			int kx = Math.max(x, Math.min(x + w - 4, x + fillW - 2));
			g.fill(kx, y - 1, kx + 4, y + h + 1, 0xFFFFFFFF);
		}
	}

	public static void drawIndeterminateBar(UiCanvas g, int x, int y, int w, int h, int accentArgb) {
		g.fill(x, y, x + w, y + h, COLOR_TRACK);
		int segW = Math.max(18, w / 3);
		int travel = w + segW;
		int offset = (int) ((nowMs() / 5L) % travel) - segW;
		int start = Math.max(x, x + offset);
		int end = Math.min(x + w, x + offset + segW);
		if (end > start) {
			g.fill(start, y, end, y + h, accentArgb);
		}
	}

	/** Scrolls text that does not fit, starting from the left whenever the text changes. */
	public static final class Marquee {

		private static final long HOLD_MS = 1600L;
		private static final long FORWARD_MS_PER_PX = 28L;
		private static final long BACK_MS_PER_PX = 9L;

		private String text = "";
		private int textWidth;
		private long startedAtMs;

		public void draw(UiCanvas g, Font font, String newText, int x, int y, int maxWidth, int color) {
			if (newText == null || newText.isEmpty() || maxWidth <= 4) {
				return;
			}
			if (!newText.equals(text)) {
				text = newText;
				textWidth = font.width(newText);
				startedAtMs = nowMs();
			}
			if (textWidth <= maxWidth) {
				g.drawText(font, text, x, y, color, false);
				return;
			}
			g.enableScissor(x, y - 1, x + maxWidth, y + font.lineHeight + 1);
			g.drawText(font, text, x - offset(textWidth - maxWidth + 6), y, color, false);
			g.disableScissor();
		}

		private int offset(int overflow) {
			long forward = overflow * FORWARD_MS_PER_PX;
			long back = overflow * BACK_MS_PER_PX;
			long phase = (nowMs() - startedAtMs) % (2 * HOLD_MS + forward + back);
			if (phase < HOLD_MS) {
				return 0;
			}
			phase -= HOLD_MS;
			if (phase < forward) {
				return (int) (phase / FORWARD_MS_PER_PX);
			}
			phase -= forward;
			if (phase < HOLD_MS) {
				return overflow;
			}
			return Math.max(0, overflow - (int) ((phase - HOLD_MS) / BACK_MS_PER_PX));
		}
	}

	public static void drawOverlayIconButton(UiCanvas g, int x, int y, int size, boolean hovered, boolean active, int accentArgb) {
		int bg = active ? withAlpha(accentArgb, 0xCC) : (hovered ? COLOR_OVERLAY_PILL_HOVER : COLOR_OVERLAY_PILL);
		g.fill(x + 1, y, x + size - 1, y + size, bg);
		g.fill(x, y + 1, x + size, y + size - 1, bg);
		if (hovered) {
			g.fill(x + 1, y, x + size - 1, y + 1, 0x55FFFFFF);
		}
	}

	public static void drawPrevIcon(UiCanvas g, int cx, int cy, int color) {
		g.fill(cx - 4, cy - 3, cx - 3, cy + 4, color);
		g.fill(cx - 2, cy, cx - 1, cy + 1, color);
		g.fill(cx - 1, cy - 1, cx, cy + 2, color);
		g.fill(cx, cy - 2, cx + 1, cy + 3, color);
		g.fill(cx + 1, cy - 3, cx + 2, cy + 4, color);
	}

	public static void drawNextIcon(UiCanvas g, int cx, int cy, int color) {
		g.fill(cx - 2, cy - 3, cx - 1, cy + 4, color);
		g.fill(cx - 1, cy - 2, cx, cy + 3, color);
		g.fill(cx, cy - 1, cx + 1, cy + 2, color);
		g.fill(cx + 1, cy, cx + 2, cy + 1, color);
		g.fill(cx + 3, cy - 3, cx + 4, cy + 4, color);
	}

	public static void drawUpChevron(UiCanvas g, int cx, int cy, int color) {
		g.fill(cx, cy - 2, cx + 1, cy - 1, color);
		g.fill(cx - 1, cy - 1, cx + 2, cy, color);
		g.fill(cx - 2, cy, cx - 1, cy + 1, color);
		g.fill(cx + 2, cy, cx + 3, cy + 1, color);
		g.fill(cx - 3, cy + 1, cx - 2, cy + 2, color);
		g.fill(cx + 3, cy + 1, cx + 4, cy + 2, color);
	}

	public static void drawDownChevron(UiCanvas g, int cx, int cy, int color) {
		g.fill(cx - 3, cy - 2, cx - 2, cy - 1, color);
		g.fill(cx + 3, cy - 2, cx + 4, cy - 1, color);
		g.fill(cx - 2, cy - 1, cx - 1, cy, color);
		g.fill(cx + 2, cy - 1, cx + 3, cy, color);
		g.fill(cx - 1, cy, cx + 2, cy + 1, color);
		g.fill(cx, cy + 1, cx + 1, cy + 2, color);
	}

	public static void drawPauseIcon(UiCanvas g, int cx, int cy, int color) {
		g.fill(cx - 3, cy - 3, cx - 1, cy + 4, color);
		g.fill(cx + 1, cy - 3, cx + 3, cy + 4, color);
	}

	public static void drawPlayIcon(UiCanvas g, int cx, int cy, int color) {
		g.fill(cx - 2, cy - 3, cx - 1, cy + 4, color);
		g.fill(cx - 1, cy - 2, cx, cy + 3, color);
		g.fill(cx, cy - 1, cx + 1, cy + 2, color);
		g.fill(cx + 1, cy, cx + 3, cy + 1, color);
	}

	public static void drawHeartIcon(UiCanvas g, int cx, int cy, int color) {
		g.fill(cx - 3, cy - 2, cx - 1, cy + 1, color);
		g.fill(cx + 1, cy - 2, cx + 3, cy + 1, color);
		g.fill(cx - 2, cy - 3, cx - 1, cy + 2, color);
		g.fill(cx + 1, cy - 3, cx + 2, cy + 2, color);
		g.fill(cx - 1, cy - 1, cx + 1, cy + 3, color);
		g.fill(cx, cy + 3, cx + 1, cy + 4, color);
	}

	public static void drawSpeakerIcon(UiCanvas g, int cx, int cy, boolean muted, int color) {
		g.fill(cx - 4, cy - 1, cx - 2, cy + 2, color);
		g.fill(cx - 2, cy - 2, cx - 1, cy + 3, color);
		g.fill(cx - 1, cy - 3, cx, cy + 4, color);
		if (muted) {
			g.fill(cx + 1, cy - 2, cx + 2, cy - 1, COLOR_YT_RED);
			g.fill(cx + 2, cy - 1, cx + 3, cy, COLOR_YT_RED);
			g.fill(cx + 3, cy - 2, cx + 4, cy - 1, COLOR_YT_RED);
			g.fill(cx + 2, cy, cx + 3, cy + 1, COLOR_YT_RED);
			g.fill(cx + 1, cy + 1, cx + 2, cy + 2, COLOR_YT_RED);
			g.fill(cx + 3, cy + 1, cx + 4, cy + 2, COLOR_YT_RED);
		} else {
			g.fill(cx + 1, cy - 1, cx + 2, cy + 2, color);
			g.fill(cx + 3, cy - 2, cx + 4, cy + 3, color);
		}
	}

	public static void drawSettingsIcon(UiCanvas g, int cx, int cy, int color) {
		g.fill(cx - 3, cy - 2, cx + 4, cy - 1, color);
		g.fill(cx - 1, cy - 3, cx + 1, cy, color);
		g.fill(cx - 3, cy + 1, cx + 4, cy + 2, color);
		g.fill(cx + 1, cy, cx + 3, cy + 3, color);
	}

	public static void drawCaptionsIcon(UiCanvas g, int cx, int cy, boolean active, int color) {
		g.fill(cx - 5, cy - 3, cx + 5, cy - 2, color);
		g.fill(cx - 5, cy + 3, cx + 5, cy + 4, color);
		g.fill(cx - 5, cy - 2, cx - 4, cy + 3, color);
		g.fill(cx + 4, cy - 2, cx + 5, cy + 3, color);
		g.fill(cx - 3, cy - 1, cx + 1, cy, color);
		g.fill(cx + 2, cy - 1, cx + 3, cy, color);
		g.fill(cx - 3, cy + 1, cx - 1, cy + 2, color);
		g.fill(cx, cy + 1, cx + 3, cy + 2, color);
		if (active) {
			g.fill(cx - 4, cy + 4, cx + 4, cy + 5, COLOR_YT_RED);
		}
	}

	public static void drawCommentIcon(UiCanvas g, int cx, int cy, int color) {
		// Rounded speech bubble outline with 2 subtle text lines and tail
		g.fill(cx - 4, cy - 3, cx + 4, cy - 2, color);
		g.fill(cx - 4, cy + 2, cx - 1, cy + 3, color);
		g.fill(cx + 1, cy + 2, cx + 4, cy + 3, color);
		g.fill(cx - 5, cy - 2, cx - 4, cy + 2, color);
		g.fill(cx + 4, cy - 2, cx + 5, cy + 2, color);
		// Tail
		g.fill(cx - 2, cy + 3, cx - 1, cy + 4, color);
		g.fill(cx - 1, cy + 3, cx, cy + 4, color);
		g.fill(cx, cy + 2, cx + 1, cy + 3, color);
		// Inner text lines
		g.fill(cx - 3, cy - 1, cx + 3, cy, color);
		g.fill(cx - 3, cy + 1, cx + 1, cy + 2, color);
	}

	public static void drawCloseIcon(UiCanvas g, int cx, int cy, int color) {
		for (int i = -3; i <= 3; i++) {
			g.fill(cx + i, cy + i, cx + i + 1, cy + i + 1, color);
			if (i != 0) {
				g.fill(cx + i, cy - i, cx + i + 1, cy - i + 1, color);
			}
		}
	}

	public static void drawLunarButton(
			UiCanvas g,
			Font font,
			int x,
			int y,
			int w,
			int h,
			String label,
			boolean hovered,
			boolean active,
			boolean enabled,
			int accentArgb
	) {
		hovered &= enabled;
		active &= enabled;
		int bg = active ? withAlpha(accentArgb, hovered ? 0x5A : 0x3D) : (hovered ? COLOR_SURFACE_HOVER : COLOR_SURFACE_ELEVATED);
		int border = active ? accentArgb : (hovered ? 0x55FFFFFF : COLOR_BORDER_SUBTLE);
		int textColor = active ? COLOR_TEXT_PRIMARY : (hovered ? COLOR_TEXT_PRIMARY : (enabled ? 0xFFD4D4D4 : COLOR_TEXT_MUTED));

		g.fill(x, y, x + w, y + h, bg);
		g.fill(x, y, x + w, y + 1, border);
		g.fill(x, y + h - 1, x + w, y + h, active ? accentArgb : COLOR_BORDER_DARK);
		g.fill(x, y, x + 1, y + h, border);
		g.fill(x + w - 1, y, x + w, y + h, border);

		int textY = y + (h - font.lineHeight) / 2 + 1;
		g.drawCenteredText(font, fit(font, label, w - 4), x + w / 2, textY, textColor);
	}

	/** The text itself when it fits, otherwise shortened with dots. */
	public static String fit(Font font, String text, int maxWidth) {
		return font.width(text) <= maxWidth ? text : CommentsLayout.ellipsize(text, maxWidth, font::width);
	}

	public static int withAlpha(int argb, int alpha) {
		return ((alpha & 0xFF) << 24) | (argb & 0x00FFFFFF);
	}
}
