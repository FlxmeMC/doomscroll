package dev.doomscrolling.overlay;

import dev.doomscrolling.platform.UiCanvas;
import dev.doomscrolling.web.FrameSource;
import net.minecraft.client.gui.Font;

import java.util.LinkedHashMap;
import java.util.Map;

/** Records canvas calls for the private overlay instead of drawing them into the game. Render thread only. */
public final class RecordingCanvas implements UiCanvas {

	private static final int MAX_LAYOUTS = 256;
	private static final Map<String, TextLayout> LAYOUTS = new LinkedHashMap<>(64, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<String, TextLayout> eldest) {
			return size() > MAX_LAYOUTS;
		}
	};
	private static Font layoutFont;

	private final int guiW;
	private final int guiH;
	private final double scale;
	private final PixelSource pixels;
	private final DrawList.Builder builder;

	public RecordingCanvas(int guiW, int guiH, double guiScale, PixelSource pixels) {
		this.guiW = guiW;
		this.guiH = guiH;
		this.scale = guiScale > 0.0 ? guiScale : 1.0;
		this.pixels = pixels;
		this.builder = new DrawList.Builder(px(guiW), px(guiH));
	}

	public DrawList finish() {
		return builder.build();
	}

	@Override
	public int guiWidth() {
		return guiW;
	}

	@Override
	public int guiHeight() {
		return guiH;
	}

	@Override
	public void fill(int x1, int y1, int x2, int y2, int argb) {
		builder.fill(px(x1), px(y1), px(x2), px(y2), argb);
	}

	@Override
	public void drawText(Font font, String text, int x, int y, int argb, boolean shadow) {
		if (font == null || text == null || text.isEmpty()) {
			return;
		}
		TextLayout layout = layout(font, text);
		float s = (float) scale;
		if (shadow) {
			int dark = argb & 0xFF000000 | (argb >>> 2 & 0x3F3F3F);
			builder.text((x + 1) * s, (y + 1) * s, s, dark, layout.codePoints(), layout.pens(), layout.advances());
		}
		builder.text(x * s, y * s, s, argb, layout.codePoints(), layout.pens(), layout.advances());
	}

	@Override
	public void enableScissor(int x1, int y1, int x2, int y2) {
		builder.pushScissor(px(x1), px(y1), px(x2), px(y2));
	}

	@Override
	public void disableScissor() {
		builder.popScissor();
	}

	@Override
	public void blitTexture(Object textureId, int x, int y, int w, int h) {
		blit(textureId, (float) (x * scale), (float) (y * scale), (float) (w * scale), (float) (h * scale), -1);
	}

	@Override
	public void blitTextureAt(Object textureId, int x, float y, int w, int h) {
		blit(textureId, (float) (x * scale), (float) (y * scale), (float) (w * scale), (float) (h * scale), -1);
	}

	@Override
	public void blitCenteredScaled(Object textureId, float cx, float cy, float size, int argbTint) {
		if (size > 1.0f) {
			float s = (float) (size * scale);
			blit(textureId, (float) (cx * scale) - s / 2.0f, (float) (cy * scale) - s / 2.0f, s, s, argbTint);
		}
	}

	@Override
	public void requestCursor(CursorKind kind) {
	}

	private void blit(Object id, float x, float y, float w, float h, int tint) {
		if (id == null || pixels == null) {
			return;
		}
		FrameSource frames = pixels.frames(id);
		if (frames != null) {
			builder.video(x, y, w, h, frames);
		} else {
			builder.image(x, y, w, h, pixels.argb(id), pixels.width(id), pixels.height(id), tint);
		}
	}

	private int px(int gui) {
		return (int) Math.round(gui * scale);
	}

	/** Resource packs can change widths at any time, so the total is checked against the font on every use. */
	private static TextLayout layout(Font font, String text) {
		if (layoutFont != font) {
			layoutFont = font;
			LAYOUTS.clear();
		}
		int total = font.width(text);
		TextLayout layout = LAYOUTS.get(text);
		if (layout == null || layout.width() != total) {
			layout = TextLayout.of(text, total, font::width);
			LAYOUTS.put(text, layout);
		}
		return layout;
	}
}
