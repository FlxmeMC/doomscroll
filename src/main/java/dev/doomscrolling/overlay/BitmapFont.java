package dev.doomscrolling.overlay;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Minecraft's default bitmap glyphs, read from the client jar. Empty when the files are not there. */
final class BitmapFont {

	/** Vertical extent any glyph may cover, in font units relative to the text position. */
	static final int MIN_TOP = -4;
	static final int MAX_BOTTOM = 11;

	/** mask holds one byte per texel, unit is the size of a texel in font units. */
	record Glyph(byte[] mask, int w, int h, float unit, float top, float advance) {
	}

	private static final Logger LOGGER = LoggerFactory.getLogger("doomscrolling/overlay");
	private static final String ROOT = "assets/minecraft/";
	private static final int ASCENT = 7;

	private final Map<Integer, Glyph> glyphs = new HashMap<>();

	static BitmapFont load() {
		BitmapFont font = load(BitmapFont.class.getClassLoader());
		return font.isEmpty() ? load(Thread.currentThread().getContextClassLoader()) : font;
	}

	static BitmapFont load(ClassLoader loader) {
		BitmapFont font = new BitmapFont();
		if (loader == null) {
			return font;
		}
		try {
			JsonObject root = json(loader, ROOT + "font/include/default.json");
			if (root != null) {
				for (JsonElement element : root.getAsJsonArray("providers")) {
					font.addProvider(loader, element.getAsJsonObject());
				}
			}
		} catch (Throwable t) {
			LOGGER.warn("Could not read the default font definition", t);
		}
		if (!font.glyphs.containsKey((int) 'A')) {
			try {
				font.addAscii(loader);
			} catch (Throwable t) {
				LOGGER.warn("Could not read the ascii font texture", t);
			}
		}
		if (!font.isEmpty()) {
			font.glyphs.put((int) ' ', new Glyph(new byte[0], 0, 0, 1.0f, 0.0f, 4.0f));
			font.glyphs.put(0x200C, new Glyph(new byte[0], 0, 0, 1.0f, 0.0f, 0.0f));
		}
		return font;
	}

	boolean isEmpty() {
		return glyphs.isEmpty();
	}

	Glyph glyph(int codePoint) {
		return glyphs.get(codePoint);
	}

	private void addProvider(ClassLoader loader, JsonObject provider) throws IOException {
		if (!"bitmap".equals(provider.get("type").getAsString())) {
			return;
		}
		String file = provider.get("file").getAsString();
		BufferedImage image = image(loader, ROOT + "textures/" + file.substring(file.indexOf(':') + 1));
		if (image == null) {
			return;
		}
		JsonArray chars = provider.getAsJsonArray("chars");
		String[] rows = new String[chars.size()];
		for (int i = 0; i < rows.length; i++) {
			rows[i] = chars.get(i).getAsString();
		}
		int height = provider.has("height") ? provider.get("height").getAsInt() : 8;
		addSheet(image, rows, height, provider.get("ascent").getAsInt());
	}

	private void addAscii(ClassLoader loader) throws IOException {
		BufferedImage image = image(loader, ROOT + "textures/font/ascii.png");
		if (image == null) {
			return;
		}
		String[] rows = new String[16];
		for (int row = 0; row < 16; row++) {
			StringBuilder line = new StringBuilder();
			for (int col = 0; col < 16; col++) {
				int c = row * 16 + col;
				line.append(c > 32 && c < 127 ? (char) c : (char) 0);
			}
			rows[row] = line.toString();
		}
		addSheet(image, rows, 8, ASCENT);
	}

	private void addSheet(BufferedImage image, String[] rows, int height, int ascent) {
		int columns = rows.length == 0 ? 0 : rows[0].codePointCount(0, rows[0].length());
		if (columns == 0) {
			return;
		}
		int cellW = image.getWidth() / columns;
		int cellH = image.getHeight() / rows.length;
		if (cellW <= 0 || cellH <= 0) {
			return;
		}
		float unit = height / (float) cellH;
		for (int row = 0; row < rows.length; row++) {
			int[] line = rows[row].codePoints().toArray();
			for (int col = 0; col < Math.min(columns, line.length); col++) {
				if (line[col] == 0 || glyphs.containsKey(line[col])) {
					continue;
				}
				byte[] mask = new byte[cellW * cellH];
				int used = 0;
				for (int y = 0; y < cellH; y++) {
					for (int x = 0; x < cellW; x++) {
						int alpha = image.getRGB(col * cellW + x, row * cellH + y) >>> 24;
						mask[y * cellW + x] = (byte) alpha;
						if (alpha != 0) {
							used = Math.max(used, x + 1);
						}
					}
				}
				float advance = (int) (0.5f + used * unit) + 1;
				glyphs.put(line[col], new Glyph(mask, cellW, cellH, unit, ASCENT - ascent, advance));
			}
		}
	}

	private static JsonObject json(ClassLoader loader, String path) throws IOException {
		try (InputStream in = loader.getResourceAsStream(path)) {
			return in == null ? null
					: JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
		}
	}

	private static BufferedImage image(ClassLoader loader, String path) throws IOException {
		try (InputStream in = loader.getResourceAsStream(path)) {
			return in == null ? null : ImageIO.read(in);
		}
	}
}
