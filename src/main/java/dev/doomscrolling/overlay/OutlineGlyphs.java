package dev.doomscrolling.overlay;

import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.geom.AffineTransform;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.util.LinkedHashMap;
import java.util.Map;

/** System font glyphs for characters the bitmap font lacks, squeezed into the advance Minecraft measured. */
final class OutlineGlyphs {

	/** Coverage in physical pixels, offsets relative to the pen position and the text top. */
	record Glyph(byte[] mask, int w, int h, int dx, int dy) {
	}

	private record Key(int codePoint, int scale, int advance) {
	}

	private static final Glyph BLANK = new Glyph(new byte[0], 0, 0, 0, 0);
	private static final int MAX_CACHED = 1024;
	private static final int MAX_SIDE = 1024;
	private static final String[] FAMILIES = {Font.SANS_SERIF, "Segoe UI", "Segoe UI Symbol", "Segoe UI Emoji"};

	private final Map<Key, Glyph> cache = new LinkedHashMap<>(64, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<Key, Glyph> eldest) {
			return size() > MAX_CACHED;
		}
	};
	private Font[] fonts;

	Glyph glyph(int codePoint, float scale, float advance) {
		Key key = new Key(codePoint, Math.round(scale * 64.0f), Math.round(advance * 64.0f));
		Glyph glyph = cache.get(key);
		if (glyph == null) {
			try {
				glyph = render(codePoint, scale, advance);
			} catch (Throwable t) {
				glyph = box(scale, advance);
			}
			cache.put(key, glyph);
		}
		return glyph;
	}

	private Glyph render(int codePoint, float scale, float advance) {
		if (!(advance > 0.0f) || Character.isWhitespace(codePoint) || Character.isISOControl(codePoint)
				|| Character.getType(codePoint) == Character.FORMAT) {
			return BLANK;
		}
		Font font = fontFor(codePoint);
		if (font == null) {
			return box(scale, advance);
		}
		FontRenderContext context = new FontRenderContext(null, true, true);
		GlyphVector vector = font.deriveFont(8.0f * scale).createGlyphVector(context, Character.toChars(codePoint));
		Rectangle2D ink = vector.getVisualBounds();
		if (ink.isEmpty()) {
			return BLANK;
		}
		double room = Math.max(1.0, (advance - 0.5) * scale);
		double squeezeX = Math.min(1.0, room / ink.getWidth());
		double squeezeY = Math.min(1.0, (BitmapFont.MAX_BOTTOM - BitmapFont.MIN_TOP) * scale / ink.getHeight());
		double inkTop = Math.max(BitmapFont.MIN_TOP * scale, 7.0 * scale + ink.getY() * squeezeY);
		int dx = (int) Math.floor(Math.max(0.0, (room - ink.getWidth() * squeezeX) / 2.0));
		int dy = (int) Math.floor(inkTop);
		int w = (int) Math.ceil(ink.getWidth() * squeezeX) + 2;
		int h = (int) Math.ceil(ink.getHeight() * squeezeY) + 2;
		if (w > MAX_SIDE || h > MAX_SIDE) {
			return BLANK;
		}
		BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
		Graphics2D g = image.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		g.transform(new AffineTransform(squeezeX, 0, 0, squeezeY, -ink.getX() * squeezeX, inkTop - dy - ink.getY() * squeezeY));
		g.fill(vector.getOutline());
		g.dispose();
		byte[] mask = ((DataBufferByte) image.getRaster().getDataBuffer()).getData().clone();
		return new Glyph(mask, w, h, dx, dy);
	}

	private Font fontFor(int codePoint) {
		if (fonts == null) {
			fonts = new Font[FAMILIES.length];
			for (int i = 0; i < fonts.length; i++) {
				fonts[i] = new Font(FAMILIES[i], Font.PLAIN, 12);
			}
		}
		for (Font font : fonts) {
			if (font.canDisplay(codePoint)) {
				return font;
			}
		}
		return null;
	}

	/** The hollow rectangle Minecraft shows for a missing glyph. */
	private static Glyph box(float scale, float advance) {
		int line = Math.max(1, Math.round(scale));
		int w = Math.max(2 * line + 1, Math.round(Math.min(5.0f, Math.max(1.0f, advance - 1.0f)) * scale));
		int h = Math.max(2 * line + 1, Math.round(8.0f * scale));
		byte[] mask = new byte[w * h];
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				if (x < line || y < line || x >= w - line || y >= h - line) {
					mask[y * w + x] = (byte) 255;
				}
			}
		}
		return new Glyph(mask, w, h, 0, 0);
	}
}
