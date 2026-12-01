package dev.doomscrolling.overlay;

import dev.doomscrolling.web.FrameSource;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Renders a DrawList into premultiplied ARGB. One thread drives it, rows are split over a small pool. */
final class SoftwareRasterizer implements AutoCloseable {

	private static final int MAX_THREADS = 4;
	private static final int PARALLEL_MIN_PIXELS = 96 * 1024;

	private static final class VideoFrame {
		private int[] pixels = new int[0];
		private int w;
		private int h;
		private int[] scaled = new int[0];
		private int scaledW;
		private int scaledH;
		private int halvings = -1;
		private long sequence;
		private boolean used;
	}

	private final int threads;
	private final ThreadPoolExecutor pool;
	private final ThreadLocal<int[][]> rowBuffers = ThreadLocal.withInitial(() -> new int[][] {new int[0], new int[0]});
	private final Map<FrameSource, VideoFrame> videos = new HashMap<>();
	private final OutlineGlyphs outlines = new OutlineGlyphs();
	private BitmapFont font;

	SoftwareRasterizer() {
		this(Math.max(1, Math.min(MAX_THREADS, Runtime.getRuntime().availableProcessors() / 2)), null);
	}

	SoftwareRasterizer(int threads, BitmapFont font) {
		this.threads = threads;
		this.font = font;
		if (threads > 1) {
			AtomicInteger ids = new AtomicInteger();
			pool = new ThreadPoolExecutor(threads - 1, threads - 1, 5L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
				Thread t = new Thread(r, "doomscrolling-overlay-raster-" + ids.incrementAndGet());
				t.setDaemon(true);
				return t;
			});
			pool.allowCoreThreadTimeOut(true);
		} else {
			pool = null;
		}
	}

	/** True when a video of this list has a newer frame than the one last rendered. */
	boolean hasNewFrames(DrawList list) {
		for (DrawList.Op op : list.ops()) {
			if (op instanceof DrawList.Video video) {
				VideoFrame frame = videos.get(video.frames());
				if (video.frames().sequence() != (frame != null ? frame.sequence : 0L)) {
					return true;
				}
			}
		}
		return false;
	}

	/** Draws the part of the list at originX, originY into the top left w * h pixels of dst. */
	void render(DrawList list, int originX, int originY, int[] dst, int w, int h, int stride) {
		if (w <= 0 || h <= 0) {
			return;
		}
		if (stride < w || dst.length < (long) stride * (h - 1) + w) {
			throw new IllegalArgumentException("Target too small");
		}
		List<Object> prepared = prepare(list);
		int parts = pool != null && w * h >= PARALLEL_MIN_PIXELS ? Math.min(threads, h) : 1;
		if (parts == 1) {
			renderRows(list, prepared, originX, originY, dst, w, 0, h, stride);
			return;
		}
		List<Future<?>> futures = new ArrayList<>(parts - 1);
		for (int i = 1; i < parts; i++) {
			int from = (int) ((long) h * i / parts);
			int to = (int) ((long) h * (i + 1) / parts);
			futures.add(pool.submit(() -> renderRows(list, prepared, originX, originY, dst, w, from, to, stride)));
		}
		RuntimeException failure = null;
		try {
			renderRows(list, prepared, originX, originY, dst, w, 0, h / parts, stride);
		} catch (RuntimeException e) {
			failure = e;
		}
		for (Future<?> future : futures) {
			try {
				future.get();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				failure = new IllegalStateException("Interrupted");
			} catch (ExecutionException e) {
				failure = new IllegalStateException(e.getCause());
			}
		}
		if (failure != null) {
			throw failure;
		}
	}

	/** Drops cached frames, for when nothing will be drawn for a while. */
	void trim() {
		videos.clear();
	}

	@Override
	public void close() {
		videos.clear();
		if (pool != null) {
			pool.shutdownNow();
		}
	}

	private List<Object> prepare(DrawList list) {
		List<DrawList.Op> ops = list.ops();
		List<Object> prepared = new ArrayList<>(ops.size());
		for (VideoFrame frame : videos.values()) {
			frame.used = false;
		}
		for (DrawList.Op op : ops) {
			if (op instanceof DrawList.Video video) {
				prepared.add(frame(video));
			} else if (op instanceof DrawList.Text text) {
				prepared.add(glyphs(text));
			} else {
				prepared.add(null);
			}
		}
		videos.values().removeIf(frame -> !frame.used);
		return prepared;
	}

	private Object[] glyphs(DrawList.Text text) {
		if (font == null) {
			font = BitmapFont.load();
		}
		Object[] glyphs = new Object[text.codePoints().length];
		for (int i = 0; i < glyphs.length; i++) {
			BitmapFont.Glyph glyph = font.glyph(text.codePoints()[i]);
			glyphs[i] = glyph != null ? glyph : outlines.glyph(text.codePoints()[i], text.scale(), text.advances()[i]);
		}
		return glyphs;
	}

	private VideoFrame frame(DrawList.Video video) {
		VideoFrame frame = videos.computeIfAbsent(video.frames(), s -> new VideoFrame());
		boolean shared = frame.used;
		frame.used = true;
		if (!shared && video.frames().sequence() != frame.sequence) {
			video.frames().copyLatest((rgba, w, h, sequence) -> copy(frame, rgba, w, h, sequence));
		}
		if (frame.w > 0) {
			int halvings = 0;
			while (halvings < 4 && frame.w >> halvings >= 2.0f * video.w() && frame.h >> halvings >= 2.0f * video.h()) {
				halvings++;
			}
			if (frame.halvings < 0 || (shared ? halvings < frame.halvings : halvings != frame.halvings)) {
				shrink(frame, halvings);
			}
		}
		return frame;
	}

	private static void copy(VideoFrame frame, ByteBuffer rgba, int w, int h, long sequence) {
		int count = Math.multiplyExact(w, h);
		if (frame.pixels.length != count) {
			frame.pixels = new int[count];
		}
		rgba.order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(0, frame.pixels, 0, count);
		frame.w = w;
		frame.h = h;
		frame.sequence = sequence;
		frame.halvings = -1;
	}

	/** Averages pixel blocks so strong minification does not shimmer. */
	private static void shrink(VideoFrame frame, int halvings) {
		int w = Math.max(1, frame.w >> halvings);
		int h = Math.max(1, frame.h >> halvings);
		if (halvings == 0) {
			frame.scaled = frame.pixels;
		} else {
			if (frame.scaled.length != w * h || frame.scaled == frame.pixels) {
				frame.scaled = new int[w * h];
			}
			int size = 1 << halvings;
			int shift = halvings * 2;
			int half = 1 << shift - 1;
			for (int y = 0; y < h; y++) {
				for (int x = 0; x < w; x++) {
					int r = half;
					int g = half;
					int b = half;
					for (int sy = 0; sy < size; sy++) {
						int at = (y * size + sy) * frame.w + x * size;
						for (int sx = 0; sx < size; sx++) {
							int p = frame.pixels[at + sx];
							r += p & 0xFF;
							g += p >>> 8 & 0xFF;
							b += p >>> 16 & 0xFF;
						}
					}
					frame.scaled[y * w + x] = b >> shift << 16 | g >> shift << 8 | r >> shift;
				}
			}
		}
		frame.scaledW = w;
		frame.scaledH = h;
		frame.halvings = halvings;
	}

	private void renderRows(DrawList list, List<Object> prepared, int originX, int originY, int[] dst, int w,
			int from, int to, int stride) {
		for (int y = from; y < to; y++) {
			Arrays.fill(dst, y * stride, y * stride + w, 0);
		}
		List<DrawList.Op> ops = list.ops();
		for (int i = 0; i < ops.size(); i++) {
			DrawList.Op op = ops.get(i);
			int x1 = Math.max(0, op.x1() - originX);
			int x2 = Math.min(w, op.x2() - originX);
			int y1 = Math.max(from, op.y1() - originY);
			int y2 = Math.min(to, op.y2() - originY);
			if (x1 >= x2 || y1 >= y2) {
				continue;
			}
			switch (op) {
				case DrawList.Fill fill -> fill(fill, dst, stride, x1, y1, x2, y2);
				case DrawList.Image image -> image(image, originX, originY, dst, stride, x1, y1, x2, y2);
				case DrawList.Video video -> video(video, (VideoFrame) prepared.get(i), originX, originY, dst, stride, x1, y1, x2, y2);
				case DrawList.Text text -> text(text, (Object[]) prepared.get(i), originX, originY, dst, stride, x1, y1, x2, y2);
			}
		}
	}

	private static void fill(DrawList.Fill op, int[] dst, int stride, int x1, int y1, int x2, int y2) {
		int src = premultiply(op.argb());
		int inverse = 255 - (src >>> 24);
		for (int y = y1; y < y2; y++) {
			int at = y * stride;
			if (inverse == 0) {
				Arrays.fill(dst, at + x1, at + x2, src);
			} else {
				for (int x = at + x1; x < at + x2; x++) {
					dst[x] = src + scale(dst[x], inverse);
				}
			}
		}
	}

	private void video(DrawList.Video op, VideoFrame frame, int originX, int originY, int[] dst, int stride,
			int x1, int y1, int x2, int y2) {
		int srcW = frame.scaledW;
		int srcH = frame.scaledH;
		if (frame.w <= 0 || srcW <= 0 || srcH <= 0) {
			return;
		}
		int width = x2 - x1;
		int[] columns = new int[width];
		float stepX = srcW / op.w();
		for (int i = 0; i < width; i++) {
			columns[i] = fixed((x1 + i + originX + 0.5f - op.x()) * stepX - 0.5f, srcW);
		}
		int[][] rows = rowBuffers.get();
		for (int i = 0; i < 2; i++) {
			if (rows[i].length < width) {
				rows[i] = new int[width];
			}
		}
		int cachedTop = -1;
		int cachedBottom = -1;
		float stepY = srcH / op.h();
		for (int y = y1; y < y2; y++) {
			int pos = fixed((y + originY + 0.5f - op.y()) * stepY - 0.5f, srcH);
			int top = pos >> 8;
			int bottom = Math.min(top + 1, srcH - 1);
			if (top != cachedTop) {
				if (top == cachedBottom) {
					int[] swap = rows[0];
					rows[0] = rows[1];
					rows[1] = swap;
				} else {
					stretch(frame.scaled, top * srcW, srcW, columns, rows[0], width);
				}
				cachedTop = top;
				cachedBottom = -1;
			}
			if (bottom != cachedBottom) {
				stretch(frame.scaled, bottom * srcW, srcW, columns, rows[1], width);
				cachedBottom = bottom;
			}
			mix(rows[0], rows[1], pos & 0xFF, dst, y * stride + x1, width);
		}
	}

	/** Sample position as 24.8 fixed point, clamped to the texture. */
	private static int fixed(float pos, int size) {
		return Math.max(0, Math.min((size - 1) * 256, Math.round(pos * 256.0f)));
	}

	private static void stretch(int[] src, int rowStart, int srcW, int[] columns, int[] out, int width) {
		int last = srcW - 1;
		for (int i = 0; i < width; i++) {
			int pos = columns[i];
			int x = pos >> 8;
			int f = pos & 0xFF;
			int a = src[rowStart + x];
			int b = src[rowStart + Math.min(x + 1, last)];
			int rb = (a & 0xFF00FF) * (256 - f) + (b & 0xFF00FF) * f >>> 8 & 0xFF00FF;
			int g = (a & 0xFF00) * (256 - f) + (b & 0xFF00) * f >>> 8 & 0xFF00;
			out[i] = rb | g;
		}
	}

	/** Blends two rows and swaps the RGBA byte order of the frame to ARGB. */
	private static void mix(int[] top, int[] bottom, int f, int[] dst, int at, int width) {
		int inverse = 256 - f;
		for (int i = 0; i < width; i++) {
			int a = top[i];
			int b = bottom[i];
			int rb = (a & 0xFF00FF) * inverse + (b & 0xFF00FF) * f >>> 8 & 0xFF00FF;
			int g = (a & 0xFF00) * inverse + (b & 0xFF00) * f >>> 8 & 0xFF00;
			dst[at + i] = 0xFF000000 | rb << 16 | rb >>> 16 | g;
		}
	}

	private static void image(DrawList.Image op, int originX, int originY, int[] dst, int stride,
			int x1, int y1, int x2, int y2) {
		float stepX = op.srcW() / op.w();
		float stepY = op.srcH() / op.h();
		int subX = Math.max(1, Math.min(4, (int) Math.ceil(stepX / 2.0f)));
		int subY = Math.max(1, Math.min(4, (int) Math.ceil(stepY / 2.0f)));
		float tintA = (op.tint() >>> 24) / 255.0f;
		float tintR = (op.tint() >>> 16 & 0xFF) / 255.0f * tintA;
		float tintG = (op.tint() >>> 8 & 0xFF) / 255.0f * tintA;
		float tintB = (op.tint() & 0xFF) / 255.0f * tintA;
		float norm = 1.0f / (subX * subY);
		int[] px = op.pixels();
		for (int y = y1; y < y2; y++) {
			for (int x = x1; x < x2; x++) {
				float a = 0.0f;
				float r = 0.0f;
				float g = 0.0f;
				float b = 0.0f;
				for (int sy = 0; sy < subY; sy++) {
					float v = (y + originY + (sy + 0.5f) / subY - op.y()) * stepY - 0.5f;
					v = Math.max(0.0f, Math.min(op.srcH() - 1, v));
					int v0 = (int) v;
					int v1 = Math.min(v0 + 1, op.srcH() - 1);
					float fv = v - v0;
					for (int sx = 0; sx < subX; sx++) {
						float u = (x + originX + (sx + 0.5f) / subX - op.x()) * stepX - 0.5f;
						u = Math.max(0.0f, Math.min(op.srcW() - 1, u));
						int u0 = (int) u;
						int u1 = Math.min(u0 + 1, op.srcW() - 1);
						float fu = u - u0;
						for (int corner = 0; corner < 4; corner++) {
							float weight = ((corner & 1) == 0 ? 1.0f - fu : fu) * ((corner & 2) == 0 ? 1.0f - fv : fv);
							if (weight == 0.0f) {
								continue;
							}
							int p = px[((corner & 2) == 0 ? v0 : v1) * op.srcW() + ((corner & 1) == 0 ? u0 : u1)];
							float pa = (p >>> 24) * weight;
							a += pa;
							r += (p >>> 16 & 0xFF) * pa;
							g += (p >>> 8 & 0xFF) * pa;
							b += (p & 0xFF) * pa;
						}
					}
				}
				int ia = clamp(a * norm * tintA);
				if (ia == 0) {
					continue;
				}
				int src = ia << 24
						| Math.min(ia, clamp(r * norm * tintR / 255.0f)) << 16
						| Math.min(ia, clamp(g * norm * tintG / 255.0f)) << 8
						| Math.min(ia, clamp(b * norm * tintB / 255.0f));
				int at = y * stride + x;
				dst[at] = src + scale(dst[at], 255 - ia);
			}
		}
	}

	private static void text(DrawList.Text op, Object[] glyphs, int originX, int originY, int[] dst, int stride,
			int x1, int y1, int x2, int y2) {
		float scale = op.scale();
		int color = premultiply(op.argb());
		for (int i = 0; i < glyphs.length; i++) {
			float penX = op.x() + op.pens()[i] * scale - originX;
			if (penX >= x2) {
				continue;
			}
			if (glyphs[i] instanceof BitmapFont.Glyph glyph) {
				float texel = glyph.unit() * scale;
				float top = op.y() + glyph.top() * scale - originY;
				int left = Math.max(x1, DrawList.Builder.pixelEdge(penX));
				int right = Math.min(x2, DrawList.Builder.pixelEdge(penX + glyph.w() * texel));
				int upper = Math.max(y1, DrawList.Builder.pixelEdge(top));
				int lower = Math.min(y2, DrawList.Builder.pixelEdge(top + glyph.h() * texel));
				for (int y = upper; y < lower; y++) {
					int v = Math.min(glyph.h() - 1, (int) ((y + 0.5f - top) / texel)) * glyph.w();
					for (int x = left; x < right; x++) {
						int u = Math.min(glyph.w() - 1, (int) ((x + 0.5f - penX) / texel));
						blend(dst, y * stride + x, color, glyph.mask()[v + u] & 0xFF);
					}
				}
			} else if (glyphs[i] instanceof OutlineGlyphs.Glyph glyph) {
				int gx = Math.round(penX) + glyph.dx();
				int gy = Math.round(op.y()) - originY + glyph.dy();
				int left = Math.max(x1, gx);
				int right = Math.min(x2, gx + glyph.w());
				for (int y = Math.max(y1, gy); y < Math.min(y2, gy + glyph.h()); y++) {
					for (int x = left; x < right; x++) {
						blend(dst, y * stride + x, color, glyph.mask()[(y - gy) * glyph.w() + x - gx] & 0xFF);
					}
				}
			}
		}
	}

	private static void blend(int[] dst, int at, int premultiplied, int coverage) {
		if (coverage != 0) {
			int src = coverage == 255 ? premultiplied : scale(premultiplied, coverage);
			dst[at] = src + scale(dst[at], 255 - (src >>> 24));
		}
	}

	private static int clamp(float v) {
		return Math.max(0, Math.min(255, (int) (v + 0.5f)));
	}

	static int premultiply(int argb) {
		int a = argb >>> 24;
		return a == 255 ? argb : a << 24 | scale(argb & 0xFFFFFF, a);
	}

	/** Every channel times factor / 255, rounded. */
	static int scale(int argb, int factor) {
		int rb = (argb & 0xFF00FF) * factor + 0x800080;
		rb = rb + (rb >>> 8 & 0xFF00FF) >>> 8 & 0xFF00FF;
		int ag = (argb >>> 8 & 0xFF00FF) * factor + 0x800080;
		ag = ag + (ag >>> 8 & 0xFF00FF) & 0xFF00FF00;
		return rb | ag;
	}
}
