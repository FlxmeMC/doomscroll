package dev.doomscrolling.overlay;

import dev.doomscrolling.web.FrameSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Immutable display list in physical pixels, relative to the top left corner of the game's client area. */
public final class DrawList {

	/** x1..y2 are the final pixel bounds of the op after clipping, never empty. */
	sealed interface Op permits Fill, Image, Video, Text {

		int x1();

		int y1();

		int x2();

		int y2();
	}

	record Fill(int x1, int y1, int x2, int y2, int argb) implements Op {
	}

	record Image(int x1, int y1, int x2, int y2, float x, float y, float w, float h,
			int[] pixels, int srcW, int srcH, int tint) implements Op {
	}

	record Video(int x1, int y1, int x2, int y2, float x, float y, float w, float h, FrameSource frames) implements Op {
	}

	/** Pen positions and advances are unscaled font units, x and y are physical. */
	record Text(int x1, int y1, int x2, int y2, float x, float y, float scale, int argb,
			int[] codePoints, float[] pens, float[] advances) implements Op {

		@Override
		public boolean equals(Object o) {
			return o instanceof Text t && x1 == t.x1 && y1 == t.y1 && x2 == t.x2 && y2 == t.y2
					&& x == t.x && y == t.y && scale == t.scale && argb == t.argb
					&& Arrays.equals(codePoints, t.codePoints) && Arrays.equals(pens, t.pens)
					&& Arrays.equals(advances, t.advances);
		}

		@Override
		public int hashCode() {
			return Arrays.hashCode(codePoints) * 31 + argb;
		}
	}

	public static final DrawList EMPTY = new DrawList(0, 0, List.of());

	private final int width;
	private final int height;
	private final List<Op> ops;
	private final int x1;
	private final int y1;
	private final int x2;
	private final int y2;

	private DrawList(int width, int height, List<Op> ops) {
		this.width = width;
		this.height = height;
		this.ops = ops;
		int left = Integer.MAX_VALUE;
		int top = Integer.MAX_VALUE;
		int right = Integer.MIN_VALUE;
		int bottom = Integer.MIN_VALUE;
		for (Op op : ops) {
			left = Math.min(left, op.x1());
			top = Math.min(top, op.y1());
			right = Math.max(right, op.x2());
			bottom = Math.max(bottom, op.y2());
		}
		boolean empty = ops.isEmpty();
		this.x1 = empty ? 0 : left;
		this.y1 = empty ? 0 : top;
		this.x2 = empty ? 0 : right;
		this.y2 = empty ? 0 : bottom;
	}

	public boolean isEmpty() {
		return ops.isEmpty();
	}

	/** Size of the recorded client area. */
	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	public int boundsX() {
		return x1;
	}

	public int boundsY() {
		return y1;
	}

	public int boundsWidth() {
		return x2 - x1;
	}

	public int boundsHeight() {
		return y2 - y1;
	}

	/** True when rendering the other list gives the same pixels, video content aside. */
	public boolean sameAs(DrawList other) {
		return other == this || other != null && width == other.width && height == other.height && ops.equals(other.ops);
	}

	List<Op> ops() {
		return ops;
	}

	/** Collects ops in physical pixels. Scissor rectangles nest like Minecraft's: each one is cut by its parent. */
	static final class Builder {

		private record Clip(int x1, int y1, int x2, int y2, Clip parent) {
		}

		private final int width;
		private final int height;
		private final List<Op> ops = new ArrayList<>(96);
		private Clip clip;

		Builder(int width, int height) {
			this.width = Math.max(0, width);
			this.height = Math.max(0, height);
			this.clip = new Clip(0, 0, this.width, this.height, null);
		}

		void pushScissor(int x1, int y1, int x2, int y2) {
			clip = new Clip(Math.max(clip.x1, x1), Math.max(clip.y1, y1), Math.min(clip.x2, x2), Math.min(clip.y2, y2), clip);
		}

		void popScissor() {
			if (clip.parent != null) {
				clip = clip.parent;
			}
		}

		void fill(int x1, int y1, int x2, int y2, int argb) {
			if (argb >>> 24 == 0) {
				return;
			}
			int l = Math.max(clip.x1, Math.min(x1, x2));
			int t = Math.max(clip.y1, Math.min(y1, y2));
			int r = Math.min(clip.x2, Math.max(x1, x2));
			int b = Math.min(clip.y2, Math.max(y1, y2));
			if (l < r && t < b) {
				ops.add(new Fill(l, t, r, b, argb));
			}
		}

		void image(float x, float y, float w, float h, int[] pixels, int srcW, int srcH, int tint) {
			if (pixels == null || srcW <= 0 || srcH <= 0 || pixels.length < (long) srcW * srcH || tint >>> 24 == 0
					|| !sane(x, y, w, h)) {
				return;
			}
			int l = Math.max(clip.x1, pixelEdge(x));
			int t = Math.max(clip.y1, pixelEdge(y));
			int r = Math.min(clip.x2, pixelEdge(x + w));
			int b = Math.min(clip.y2, pixelEdge(y + h));
			if (l < r && t < b) {
				ops.add(new Image(l, t, r, b, x, y, w, h, pixels, srcW, srcH, tint));
			}
		}

		void video(float x, float y, float w, float h, FrameSource frames) {
			if (frames == null || !sane(x, y, w, h)) {
				return;
			}
			int l = Math.max(clip.x1, pixelEdge(x));
			int t = Math.max(clip.y1, pixelEdge(y));
			int r = Math.min(clip.x2, pixelEdge(x + w));
			int b = Math.min(clip.y2, pixelEdge(y + h));
			if (l < r && t < b) {
				ops.add(new Video(l, t, r, b, x, y, w, h, frames));
			}
		}

		void text(float x, float y, float scale, int argb, int[] codePoints, float[] pens, float[] advances) {
			if (argb >>> 24 == 0 || codePoints.length == 0 || !(scale > 0.0f) || !sane(x, y, 1.0f, 1.0f)) {
				return;
			}
			float end = 0.0f;
			for (int i = 0; i < codePoints.length; i++) {
				end = Math.max(end, pens[i] + advances[i]);
			}
			int l = Math.max(clip.x1, (int) Math.floor(x));
			int t = Math.max(clip.y1, (int) Math.floor(y + BitmapFont.MIN_TOP * scale));
			int r = Math.min(clip.x2, (int) Math.ceil(x + (end + 1.0f) * scale));
			int b = Math.min(clip.y2, (int) Math.ceil(y + BitmapFont.MAX_BOTTOM * scale));
			if (l < r && t < b) {
				ops.add(new Text(l, t, r, b, x, y, scale, argb, codePoints, pens, advances));
			}
		}

		DrawList build() {
			return new DrawList(width, height, List.copyOf(ops));
		}

		/** First pixel whose center is at or right of the edge, the rule the GPU uses. */
		static int pixelEdge(float edge) {
			return (int) Math.ceil(edge - 0.5f);
		}

		private static boolean sane(float x, float y, float w, float h) {
			return Math.abs(x) < 1.0e6f && Math.abs(y) < 1.0e6f && w > 0.0f && h > 0.0f && w < 1.0e6f && h < 1.0e6f;
		}
	}
}
