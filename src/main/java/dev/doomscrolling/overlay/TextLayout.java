package dev.doomscrolling.overlay;

import java.util.HashMap;
import java.util.Map;
import java.util.function.ToIntFunction;

/** Pen positions of every code point in font units, stretched so they add up to the measured total. */
record TextLayout(int[] codePoints, float[] pens, float[] advances, int width) {

	private static final int MAX_CODE_POINTS = 2048;

	static TextLayout of(String text, int totalWidth, ToIntFunction<String> measure) {
		int[] codePoints = stripFormatting(text);
		float[] pens = new float[codePoints.length];
		float[] advances = new float[codePoints.length];
		Map<Integer, Integer> measured = new HashMap<>();
		float sum = 0.0f;
		for (int i = 0; i < codePoints.length; i++) {
			advances[i] = measured.computeIfAbsent(codePoints[i], c -> Math.max(0, measure.applyAsInt(Character.toString(c))));
			sum += advances[i];
		}
		// Widths are rounded up, so half pixel glyphs overshoot when added up one by one.
		float fix = sum > 0.0f && totalWidth > 0 && codePoints.length < MAX_CODE_POINTS ? totalWidth / sum : 1.0f;
		float pen = 0.0f;
		for (int i = 0; i < codePoints.length; i++) {
			advances[i] *= fix;
			pens[i] = pen;
			pen += advances[i];
		}
		return new TextLayout(codePoints, pens, advances, totalWidth);
	}

	/** Minecraft swallows a section sign together with the character after it. */
	private static int[] stripFormatting(String text) {
		StringBuilder kept = new StringBuilder(text.length());
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '§') {
				i++;
			} else {
				kept.append(c);
			}
		}
		int[] all = kept.codePoints().limit(MAX_CODE_POINTS).toArray();
		for (int i = 0; i < all.length; i++) {
			if (all[i] >= Character.MIN_SURROGATE && all[i] <= Character.MAX_SURROGATE) {
				all[i] = 0xFFFD;
			}
		}
		return all;
	}
}
