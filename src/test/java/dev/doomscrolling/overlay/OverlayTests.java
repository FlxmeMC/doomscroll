package dev.doomscrolling.overlay;

import com.sun.jna.Pointer;
import dev.doomscrolling.web.FrameSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class OverlayTests {

	private final SoftwareRasterizer rasterizer = new SoftwareRasterizer(1, BitmapFont.load(null));

	@AfterEach
	void close() {
		rasterizer.close();
	}

	private int[] render(DrawList list) {
		int[] out = new int[list.width() * list.height()];
		rasterizer.render(list, 0, 0, out, list.width(), list.height(), list.width());
		return out;
	}

	private static FrameSource solid(int w, int h, int r, int g, int b) {
		FrameSource source = new FrameSource();
		publish(source, w, h, (x, y) -> new int[] {r, g, b});
		return source;
	}

	private interface Shader {
		int[] rgb(int x, int y);
	}

	private static void publish(FrameSource source, int w, int h, Shader shader) {
		ByteBuffer buffer = ByteBuffer.allocateDirect(w * h * 4);
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int[] rgb = shader.rgb(x, y);
				buffer.put((byte) rgb[0]).put((byte) rgb[1]).put((byte) rgb[2]).put((byte) 255);
			}
		}
		source.publish(buffer.flip(), w, h);
	}

	@Test
	void boundsAreTheUnionOfClippedOps() {
		DrawList.Builder b = new DrawList.Builder(100, 80);
		b.fill(-20, 10, 30, 20, -1);
		b.pushScissor(50, 40, 60, 50);
		b.fill(0, 0, 100, 80, -1);
		b.pushScissor(0, 0, 55, 80);
		b.fill(0, 0, 100, 80, -1);
		b.popScissor();
		b.popScissor();
		b.popScissor();
		b.fill(0, 0, 50, 50, 0x00FFFFFF);
		b.fill(200, 0, 300, 10, -1);
		DrawList list = b.build();
		assertEquals(3, list.ops().size());
		assertEquals(new DrawList.Fill(50, 40, 55, 50, -1), list.ops().get(2));
		assertEquals(0, list.boundsX());
		assertEquals(10, list.boundsY());
		assertEquals(60, list.boundsWidth());
		assertEquals(40, list.boundsHeight());
		assertTrue(DrawList.EMPTY.isEmpty());
		assertTrue(new DrawList.Builder(10, 10).build().isEmpty());
	}

	@Test
	void fillAcceptsSwappedCornersAndEmptyScissors() {
		DrawList.Builder b = new DrawList.Builder(10, 10);
		b.fill(8, 8, 2, 2, -1);
		b.pushScissor(5, 5, 5, 9);
		b.fill(0, 0, 10, 10, -1);
		b.popScissor();
		assertEquals(new DrawList.Fill(2, 2, 8, 8, -1), b.build().ops().getFirst());
		assertEquals(1, b.build().ops().size());
	}

	@Test
	void listsCompareByContent() {
		FrameSource source = solid(2, 2, 1, 2, 3);
		int[] pixels = {1, 2, 3, 4};
		assertTrue(sample(source, pixels, "abc").sameAs(sample(source, pixels, "abc")));
		assertFalse(sample(source, pixels, "abc").sameAs(sample(source, pixels, "abd")));
		assertFalse(sample(source, pixels, "abc").sameAs(sample(solid(2, 2, 1, 2, 3), pixels, "abc")));
		assertFalse(sample(source, pixels, "abc").sameAs(null));
	}

	private static DrawList sample(FrameSource source, int[] pixels, String text) {
		DrawList.Builder b = new DrawList.Builder(64, 64);
		b.fill(0, 0, 64, 64, 0x80102030);
		b.video(4, 4, 20, 20, source);
		b.image(30, 30, 8, 8, pixels, 2, 2, -1);
		TextLayout layout = TextLayout.of(text, text.length() * 6, s -> 6);
		b.text(2, 40, 2, -1, layout.codePoints(), layout.pens(), layout.advances());
		return b.build();
	}

	@Test
	void fillsBlendPremultiplied() {
		DrawList.Builder b = new DrawList.Builder(3, 1);
		b.fill(0, 0, 2, 1, 0xFF204060);
		b.fill(1, 0, 3, 1, 0x80FF0000);
		int[] out = render(b.build());
		assertEquals(0xFF204060, out[0]);
		assertEquals(0xFF902030, out[1], Integer.toHexString(out[1]));
		assertEquals(0x80800000, out[2]);
	}

	@Test
	void premultipliedNeverExceedsAlpha() {
		Random random = new Random(7);
		for (int i = 0; i < 200_000; i++) {
			int argb = random.nextInt();
			int p = SoftwareRasterizer.scale(SoftwareRasterizer.premultiply(argb), random.nextInt(256));
			int a = p >>> 24;
			assertTrue((p >>> 16 & 0xFF) <= a && (p >>> 8 & 0xFF) <= a && (p & 0xFF) <= a);
			int s = random.nextInt(256);
			for (int shift = 0; shift < 32; shift += 8) {
				int expected = Math.round((argb >>> shift & 0xFF) * s / 255.0f);
				assertEquals(expected, SoftwareRasterizer.scale(argb, s) >>> shift & 0xFF);
			}
		}
	}

	@Test
	void videoSwapsChannelsAndFillsItsRect() {
		DrawList.Builder b = new DrawList.Builder(20, 20);
		b.video(5, 5, 10, 10, solid(4, 8, 0x11, 0x22, 0x33));
		int[] out = render(b.build());
		assertEquals(0, out[4 * 20 + 5]);
		assertEquals(0, out[5 * 20 + 4]);
		assertEquals(0xFF112233, out[5 * 20 + 5]);
		assertEquals(0xFF112233, out[14 * 20 + 14]);
		assertEquals(0, out[15 * 20 + 14]);
	}

	@Test
	void videoUpscaleIsBilinear() {
		FrameSource source = new FrameSource();
		publish(source, 2, 1, (x, y) -> x == 0 ? new int[] {0, 0, 0} : new int[] {255, 255, 255});
		DrawList.Builder b = new DrawList.Builder(8, 2);
		b.video(0, 0, 8, 2, source);
		int[] out = render(b.build());
		assertEquals(0xFF000000, out[0]);
		assertEquals(0xFFFFFFFF, out[7]);
		for (int x = 1; x < 8; x++) {
			assertTrue((out[x] & 0xFF) >= (out[x - 1] & 0xFF));
		}
		assertEquals(0x9F, out[4] & 0xFF, 1);
		assertEquals(out[4], out[8 + 4]);
	}

	@Test
	void videoIdentityIsExact() {
		Random random = new Random(3);
		FrameSource source = new FrameSource();
		int[][] expected = new int[16 * 16][];
		for (int i = 0; i < expected.length; i++) {
			expected[i] = new int[] {random.nextInt(256), random.nextInt(256), random.nextInt(256)};
		}
		publish(source, 16, 16, (x, y) -> expected[y * 16 + x]);
		DrawList.Builder b = new DrawList.Builder(16, 16);
		b.video(0, 0, 16, 16, source);
		int[] out = render(b.build());
		for (int i = 0; i < out.length; i++) {
			assertEquals(0xFF000000 | expected[i][0] << 16 | expected[i][1] << 8 | expected[i][2], out[i]);
		}
	}

	@Test
	void strongDownscaleAveragesInsteadOfAliasing() {
		FrameSource source = new FrameSource();
		publish(source, 64, 64, (x, y) -> (x + y & 1) == 0 ? new int[] {0, 0, 0} : new int[] {255, 255, 255});
		DrawList.Builder b = new DrawList.Builder(16, 16);
		b.video(0, 0, 16, 16, source);
		for (int p : render(b.build())) {
			assertEquals(128, p & 0xFF, 1);
		}
	}

	@Test
	void newFramesAreDetectedAndResizesFollowed() {
		FrameSource source = new FrameSource();
		DrawList.Builder b = new DrawList.Builder(8, 8);
		b.video(0, 0, 8, 8, source);
		DrawList list = b.build();
		assertFalse(rasterizer.hasNewFrames(list));
		assertEquals(0, render(list)[0]);
		publish(source, 4, 4, (x, y) -> new int[] {10, 20, 30});
		assertTrue(rasterizer.hasNewFrames(list));
		assertEquals(0xFF0A141E, render(list)[0]);
		assertFalse(rasterizer.hasNewFrames(list));
		publish(source, 32, 16, (x, y) -> new int[] {30, 20, 10});
		assertTrue(rasterizer.hasNewFrames(list));
		assertEquals(0xFF1E140A, render(list)[63]);
	}

	@Test
	void oneSourceCanBeDrawnTwice() {
		FrameSource source = solid(64, 64, 9, 8, 7);
		DrawList.Builder b = new DrawList.Builder(80, 64);
		b.video(0, 0, 8, 8, source);
		b.video(16, 0, 64, 64, source);
		int[] out = render(b.build());
		assertEquals(0xFF090807, out[0]);
		assertEquals(0xFF090807, out[63 * 80 + 79]);
	}

	@Test
	void imageTintsAndKeepsTransparency() {
		int[] pixels = new int[32 * 32];
		Arrays.fill(pixels, 0x00FFFFFF);
		for (int y = 8; y < 24; y++) {
			Arrays.fill(pixels, y * 32 + 8, y * 32 + 24, 0xFFFFFFFF);
		}
		DrawList.Builder b = new DrawList.Builder(32, 32);
		b.image(0, 0, 32, 32, pixels, 32, 32, 0x80FF0033);
		int[] out = render(b.build());
		assertEquals(0, out[0]);
		assertEquals(0x8080001A, out[16 * 32 + 16]);
		DrawList.Builder small = new DrawList.Builder(8, 8);
		small.image(0, 0, 8, 8, pixels, 32, 32, 0xFFFFFFFF);
		out = render(small.build());
		assertEquals(0xFFFFFFFF, out[4 * 8 + 4]);
		assertEquals(0, out[0]);
	}

	@Test
	void badInputIsDropped() {
		DrawList.Builder b = new DrawList.Builder(8, 8);
		b.image(0, 0, 8, 8, new int[3], 2, 2, -1);
		b.image(0, 0, 8, 8, null, 2, 2, -1);
		b.image(Float.NaN, 0, 8, 8, new int[4], 2, 2, -1);
		b.video(0, 0, 0, 8, solid(2, 2, 0, 0, 0));
		b.video(0, 0, Float.POSITIVE_INFINITY, 8, solid(2, 2, 0, 0, 0));
		b.video(0, 0, 8, 8, null);
		b.text(0, 0, 0, -1, new int[] {65}, new float[] {0}, new float[] {6});
		assertTrue(b.build().isEmpty());
	}

	@Test
	void originAndStrideCutOutTheSameContent() {
		FrameSource source = new FrameSource();
		publish(source, 40, 60, (x, y) -> new int[] {x * 6, y * 4, x ^ y});
		int[] icon = new int[64];
		Arrays.fill(icon, 0xC0FFFFFF);
		DrawList.Builder b = new DrawList.Builder(200, 160);
		b.fill(12, 9, 150, 120, 0xE80F0F0F);
		b.video(20.5f, 14.25f, 101.5f, 88.75f, source);
		b.image(60.25f, 50.75f, 33.5f, 33.5f, icon, 8, 8, 0xAAFF8800);
		TextLayout layout = TextLayout.of("Hi 你!", 25, s -> 5);
		b.text(30, 100, 2, 0xFFF1F1F1, layout.codePoints(), layout.pens(), layout.advances());
		DrawList list = b.build();
		int[] whole = render(list);
		int w = list.boundsWidth();
		int h = list.boundsHeight();
		int stride = w + 13;
		int[] part = new int[stride * h];
		rasterizer.render(list, list.boundsX(), list.boundsY(), part, w, h, stride);
		for (int y = 0; y < h; y++) {
			int from = (y + list.boundsY()) * 200 + list.boundsX();
			assertArrayEquals(Arrays.copyOfRange(whole, from, from + w),
					Arrays.copyOfRange(part, y * stride, y * stride + w), "row " + y);
		}
	}

	@Test
	void parallelMatchesSingleThread() {
		FrameSource source = new FrameSource();
		publish(source, 90, 160, (x, y) -> new int[] {x, y, x * y});
		DrawList.Builder b = new DrawList.Builder(500, 700);
		b.fill(0, 0, 500, 700, 0x80112233);
		b.video(10, 10, 480, 680, source);
		b.fill(100, 100, 300, 600, 0x40FFFFFF);
		DrawList list = b.build();
		int[] single = render(list);
		int[] multi = new int[500 * 700];
		try (SoftwareRasterizer parallel = new SoftwareRasterizer(4, BitmapFont.load(null))) {
			for (int i = 0; i < 20; i++) {
				parallel.render(list, 0, 0, multi, 500, 700, 500);
				assertArrayEquals(single, multi);
			}
		}
	}

	@Test
	void layoutFollowsTheMeasuredWidth() {
		TextLayout exact = TextLayout.of("a§cb", 12, s -> 6);
		assertArrayEquals(new int[] {'a', 'b'}, exact.codePoints());
		assertArrayEquals(new float[] {0, 6}, exact.pens());
		TextLayout half = TextLayout.of("你好", 17, s -> 9);
		assertEquals(17.0f, half.pens()[1] + half.advances()[1], 1.0e-4f);
		assertArrayEquals(new int[] {0x1F600}, TextLayout.of("😀", 8, s -> 8).codePoints());
		assertArrayEquals(new int[] {0xFFFD, 'x'}, TextLayout.of("\uD83Dx", 8, s -> 4).codePoints());
		assertEquals(0, TextLayout.of("§", 0, s -> 6).codePoints().length);
	}

	@Test
	void textWithoutMinecraftFontStillDrawsInsideItsBounds() {
		TextLayout layout = TextLayout.of("Shorts 你😀￿", 60, s -> 6);
		DrawList.Builder b = new DrawList.Builder(200, 60);
		b.text(10, 20, 2, 0xFF00FF00, layout.codePoints(), layout.pens(), layout.advances());
		DrawList list = b.build();
		int[] out = render(list);
		int lit = 0;
		for (int y = 0; y < 60; y++) {
			for (int x = 0; x < 200; x++) {
				int p = out[y * 200 + x];
				if (p != 0) {
					lit++;
					assertEquals(0, p & 0xFF00FF);
					assertTrue(x >= list.boundsX() && x < list.boundsX() + list.boundsWidth());
					assertTrue(y >= list.boundsY() && y < list.boundsY() + list.boundsHeight());
				}
			}
		}
		assertTrue(lit > 100, "lit " + lit);
	}

	@Test
	void threadParksWhenSubmitsStopWithoutHide() throws Exception {
		assumeTrue(PrivateOverlay.isSupported());
		Set<Thread> before = Thread.getAllStackTraces().keySet();
		DrawList.Builder b = new DrawList.Builder(8, 8);
		b.fill(0, 0, 8, 8, -1);
		try (PrivateOverlay overlay = new PrivateOverlay(0x11, () -> new GameWindow(0) {
			@Override
			boolean update(Pointer own) {
				return false;
			}
		})) {
			overlay.submit(b.build());
			Thread thread = Thread.getAllStackTraces().keySet().stream()
					.filter(t -> !before.contains(t) && t.getName().equals("doomscrolling-overlay")).findFirst().orElseThrow();
			long deadline = System.nanoTime() + 10_000_000_000L;
			while (thread.getState() != Thread.State.WAITING && System.nanoTime() < deadline) {
				Thread.sleep(50L);
			}
			for (int i = 0; i < 20; i++) {
				assertEquals(Thread.State.WAITING, thread.getState());
				Thread.sleep(5L);
			}
			assertNull(overlay.failure());
			assertEquals(0L, overlay.handle());
		}
	}

	@Test
	void closingAnUnusedOverlayIsHarmless() {
		PrivateOverlay overlay = new PrivateOverlay();
		overlay.hide();
		overlay.close();
		overlay.submit(DrawList.EMPTY);
		assertNull(overlay.failure());
		assertFalse(overlay.isShown());
	}
}
