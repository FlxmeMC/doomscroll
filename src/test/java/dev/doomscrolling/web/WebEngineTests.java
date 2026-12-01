package dev.doomscrolling.web;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class WebEngineTests {

	private static final long MS = 1_000_000L;

	@TempDir
	Path dir;

	// Message parsing

	static byte[] utf8(String s) {
		return s.getBytes(StandardCharsets.UTF_8);
	}

	@Test
	void parsesScreencastFramesInPlace() {
		byte[] image = {1, 2, 3, 4, 5};
		String data = Base64.getEncoder().encodeToString(image);
		byte[] message = utf8("{\"method\":\"Page.screencastFrame\",\"params\":{\"data\":\"" + data
				+ "\",\"metadata\":{\"offsetTop\":0},\"sessionId\":7},\"sessionId\":\"ABC\"}");
		byte[] oversized = Arrays.copyOf(message, message.length + 100);
		CdpMessages.Frame frame = CdpMessages.parseFrame(oversized, message.length);
		assertEquals("ABC", frame.sessionId());
		assertEquals(7L, frame.ackId());
		byte[] out = new byte[Base64Bytes.maxDecodedLength(frame.dataLength())];
		int n = Base64Bytes.decode(oversized, frame.dataOffset(), frame.dataLength(), out);
		assertArrayEquals(image, Arrays.copyOf(out, n));
	}

	@Test
	void toleratesFramesWithOtherFieldOrder() {
		byte[] message = utf8("{\"method\":\"Page.screencastFrame\",\"params\":{\"sessionId\":9,\"data\":\"AAAA\"},\"sessionId\":\"S\"}");
		assertEquals(9L, CdpMessages.parseFrame(message, message.length).ackId());
	}

	@Test
	void rejectsMalformedMessages() {
		for (String text : new String[]{"", "{", "[]", "null", "{\"method\":\"Page.screencastFrame\"",
				"{\"method\":\"Page.screencastFrame\",\"params\":{\"data\":\"AAAA",
				"{\"method\":\"Page.screencastFrame\",\"params\":{\"data\":\"AAAA\"},\"sessionId\":\"S\"}",
				"{\"method\":\"Page.other\",\"params\":{\"data\":\"AAAA\",\"sessionId\":1}}"}) {
			byte[] bytes = utf8(text);
			assertNull(CdpMessages.parseFrame(bytes, bytes.length), text);
		}
		assertNull(CdpMessages.parse(utf8("[1]"), 3));
		byte[] deep = utf8("{\"a\":" + "[".repeat(200_000));
		assertNull(CdpMessages.parse(deep, deep.length));
		assertEquals("", CdpMessages.string(new JsonObject(), "x"));
		assertEquals(0, CdpMessages.object(null, "x").size());
	}

	@Test
	void decodesBase64LikeTheJdk() {
		Random random = new Random(5);
		for (int length = 0; length < 200; length++) {
			byte[] data = new byte[length];
			random.nextBytes(data);
			byte[] encoded = Base64.getEncoder().encode(data);
			byte[] out = new byte[Base64Bytes.maxDecodedLength(encoded.length)];
			assertArrayEquals(data, Arrays.copyOf(out, Base64Bytes.decode(encoded, 0, encoded.length, out)));
		}
		byte[] out = new byte[64];
		assertEquals(-1, Base64Bytes.decode(utf8("AA*A"), 0, 4, out));
		assertEquals(-1, Base64Bytes.decode(utf8("AAAAA"), 0, 5, out));
	}

	@Test
	void parsesTheDevToolsEndpoint() {
		assertEquals(new BrowserProcess.Endpoint(51234, "/devtools/browser/ab-12"),
				BrowserProcess.parseEndpoint("51234\n/devtools/browser/ab-12"));
		for (String bad : new String[]{"", "51234", "51234\n", "0\n/devtools/browser/a", "70000\n/devtools/browser/a",
				"x\n/devtools/browser/a", "1\n/other", "1\n/devtools/browser/a b"}) {
			assertNull(BrowserProcess.parseEndpoint(bad), bad);
		}
	}

	// Pacing

	/** Simulates a browser with a window of three unacknowledged frames and returns the frames seen per second. */
	private static double simulate(int limit, double sourceFps, int seconds, int jitterMs) {
		FramePacer pacer = new FramePacer(limit);
		Random random = new Random(1);
		List<Long> acks = new ArrayList<>();
		long step = (long) (1_000_000_000L / sourceFps);
		int seen = 0;
		long base = 5_000_000_000_000L;
		for (long t = 0; t < seconds * 1_000_000_000L; t += step) {
			long now = base + t + (jitterMs == 0 ? 0 : random.nextInt(jitterMs) * MS);
			acks.removeIf(due -> due <= now);
			if (acks.size() < 3) {
				acks.add(pacer.ackTime(now));
				seen++;
			}
		}
		return seen / (double) seconds;
	}

	@Test
	void pacingLimitsFastSources() {
		for (int limit : new int[]{10, 15, 24, 30, 45, 60}) {
			assertEquals(limit, simulate(limit, 120, 20, 0), limit * 0.03, "limit " + limit);
			assertEquals(limit, simulate(limit, 120, 20, 6), limit * 0.03, "limit with jitter " + limit);
		}
	}

	@Test
	void pacingKeepsEveryFrameOfSourcesWithinTheLimit() {
		for (int fps : new int[]{24, 30, 60}) {
			assertEquals(fps, simulate(fps, fps, 60, 0), 0.05);
			assertEquals(fps, simulate(fps, fps, 60, 5), 0.05);
			assertEquals(25, simulate(60, 25, 20, 5), 0.1);
		}
	}

	@Test
	void pacingAcksRightAwayAfterAStall() {
		FramePacer pacer = new FramePacer(30);
		long now = 100;
		pacer.ackTime(now);
		long later = now + 10_000_000_000L;
		assertEquals(later, pacer.ackTime(later));
		assertEquals(later, pacer.ackTime(later));
		assertEquals(later, pacer.ackTime(later));
		assertTrue(pacer.ackTime(later) > later);
		pacer.setFrameRate(0);
		assertEquals(1_000_000_000L, pacer.periodNanos());
		pacer.setFrameRate(100_000);
		assertEquals(1_000_000_000L / FramePacer.MAX_FPS, pacer.periodNanos());
	}

	/**
	 * A browser with a window of three unacknowledged frames that plays 30 fps video into a FrameStream. The longest
	 * time between two frames, in milliseconds, ends up in stall.
	 */
	private static int play(FrameStream stream, int ms, AtomicInteger inFlight, AtomicInteger stall) throws InterruptedException {
		byte[] image = utf8("AAAA");
		int sent = 0;
		long last = System.nanoTime();
		long end = last + ms * MS;
		while (System.nanoTime() - end < 0) {
			long now = System.nanoTime();
			int gap = (int) ((now - last) / MS);
			stall.accumulateAndGet(gap, Math::max);
			last = now;
			if (inFlight.get() < 3) {
				inFlight.incrementAndGet();
				sent++;
				stream.accept(image, 0, image.length, 0.0, inFlight::decrementAndGet);
			}
			Thread.sleep(33);
		}
		return sent;
	}

	@Test
	void lowFrameRatesAreKeptWithoutRestarts() throws InterruptedException {
		for (int fps : new int[]{1, 2, 5}) {
			int rounds = 0;
			while (!keepsLowFrameRate(fps)) {
				assumeTrue(++rounds < 5, "this machine is too busy to measure");
			}
		}
	}

	/** Returns false when this thread was held up, because a late frame rightly counts as the end of a burst. */
	private static boolean keepsLowFrameRate(int fps) throws InterruptedException {
		AtomicInteger stall = new AtomicInteger();
		AckScheduler scheduler = new AckScheduler();
		AtomicInteger restarts = new AtomicInteger();
		FrameStream stream = new FrameStream("test", scheduler, new FrameSource(), restarts::incrementAndGet);
		try {
			stream.setFrameRate(fps);
			AtomicInteger inFlight = new AtomicInteger();
			play(stream, 600, inFlight, stall);
			int frames = play(stream, 4000, inFlight, stall);
			int restartsWhilePlaying = restarts.get();
			// Going faster must not wait for the slots of the slow rate.
			stream.setFrameRate(30);
			int faster = play(stream, 1000, inFlight, stall);
			// The end of a burst is checked once, and only once.
			Thread.sleep(1200);
			if (stall.get() > 100) {
				return false;
			}
			assertEquals(fps * 4, frames, 1.5 + fps * 0.4, "frames at " + fps);
			assertEquals(0, restartsWhilePlaying, "restarts at " + fps);
			assertTrue(faster > 15);
			assertEquals(1, restarts.get());
			return true;
		} finally {
			stream.close();
			scheduler.close();
		}
	}

	@Test
	void schedulerRunsTasksInOrder() throws InterruptedException {
		AckScheduler scheduler = new AckScheduler();
		List<Integer> order = new ArrayList<>();
		CountDownLatch done = new CountDownLatch(3);
		long now = System.nanoTime();
		for (int i : new int[]{3, 1, 2}) {
			scheduler.schedule(now + i * 20 * MS, () -> {
				order.add(i);
				done.countDown();
			});
		}
		scheduler.schedule(now, () -> {
			throw new AssertionError("must not stop the thread");
		});
		assertTrue(done.await(2, TimeUnit.SECONDS));
		assertEquals(List.of(1, 2, 3), order);
		scheduler.close();
	}

	// Frames

	private static ByteBuffer solid(int w, int h, int value) {
		ByteBuffer buffer = ByteBuffer.allocateDirect(w * h * 4);
		while (buffer.hasRemaining()) {
			buffer.put((byte) value);
		}
		return buffer.flip();
	}

	@Test
	void frameSourceKeepsTheNewestFrameAndReusesBuffers() {
		FrameSource source = new FrameSource();
		assertEquals(0, source.sequence());
		assertFalse(source.copyLatest((rgba, w, h, sequence) -> fail("no frame yet")));
		Set<Integer> buffers = new HashSet<>();
		for (int i = 1; i <= 20; i++) {
			source.publish(solid(8, 4, i), 8, 4);
			int expected = i;
			assertTrue(source.copyLatest((rgba, w, h, sequence) -> {
				assertTrue(rgba.isDirect());
				assertEquals(0, rgba.position());
				assertEquals(8 * 4 * 4, rgba.remaining());
				assertEquals(expected, rgba.get(17));
				assertEquals(expected, sequence);
				rgba.position(5);
				buffers.add(System.identityHashCode(rgba));
			}));
		}
		assertEquals(2, buffers.size());
		source.publish(solid(3, 3, 9), 3, 3);
		assertEquals(3, source.width());
		assertEquals(21, source.sequence());
		assertThrows(IllegalArgumentException.class, () -> source.publish(0, 5, target -> {
		}));
		assertThrows(IllegalArgumentException.class, () -> source.publish(FrameSource.MAX_SIDE + 1, 5, target -> {
		}));
	}

	@Test
	void frameSourceIsConsistentUnderConcurrency() throws Exception {
		FrameSource source = new FrameSource();
		Thread writer = new Thread(() -> {
			for (int i = 0; i < 2000; i++) {
				int size = 8 + i % 3;
				source.publish(solid(size, size, i % 100), size, size);
			}
		});
		writer.start();
		while (writer.isAlive()) {
			source.copyLatest((rgba, w, h, sequence) -> {
				assertEquals(w * h * 4, rgba.remaining());
				byte first = rgba.get(0);
				for (int i = 1; i < rgba.limit(); i++) {
					assertEquals(first, rgba.get(i));
				}
			});
		}
		writer.join();
		assertEquals(2000, source.sequence());
	}

	@Test
	void decodesJpegAndPng() throws Exception {
		BufferedImage image = new BufferedImage(32, 16, BufferedImage.TYPE_INT_RGB);
		for (int y = 0; y < 16; y++) {
			for (int x = 0; x < 32; x++) {
				image.setRGB(x, y, 0x2060c0);
			}
		}
		for (String format : new String[]{"jpg", "png"}) {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			assertTrue(ImageIO.write(image, format, out));
			FrameDecoder decoder = new ImageIoFrameDecoder();
			FrameSource source = new FrameSource();
			byte[] padded = Arrays.copyOf(out.toByteArray(), out.size() + 50);
			for (int i = 0; i < 3; i++) {
				decoder.decode(padded, out.size(), source);
			}
			assertEquals(3, source.sequence());
			source.copyLatest((rgba, w, h, sequence) -> {
				assertEquals(32, w);
				assertEquals(16, h);
				int p = (5 * w + 20) * 4;
				assertEquals(0x20, rgba.get(p) & 0xff, 3);
				assertEquals(0x60, rgba.get(p + 1) & 0xff, 3);
				assertEquals(0xc0, rgba.get(p + 2) & 0xff, 3);
				assertEquals(0xff, rgba.get(p + 3) & 0xff);
			});
			assertThrows(IOException.class, () -> decoder.decode(new byte[]{1, 2, 3}, 3, source));
		}
	}

	// Processes

	@Test
	void quotesWindowsArguments() {
		assertEquals("a.exe --x=1", BrowserProcess.quoteWindows(List.of("a.exe", "--x=1")));
		assertEquals("\"C:\\Program Files\\a.exe\" \"--dir=C:\\my dir\\\\\"",
				BrowserProcess.quoteWindows(List.of("C:\\Program Files\\a.exe", "--dir=C:\\my dir\\")));
		assertEquals("\"a\\\"b\" \"\" c:\\d\\", BrowserProcess.quoteWindows(List.of("a\"b", "", "c:\\d\\")));
		assertEquals("\"a\\\\\\\" b\"", BrowserProcess.quoteWindows(List.of("a\\\" b")));
	}

	@Test
	void browserArgumentsFollowTheRules() {
		for (Os os : Os.values()) {
			List<String> headless = BrowserProcess.headlessArgs(os, Path.of("p"), List.of("--mute-audio"));
			assertTrue(headless.contains("--headless=new"));
			assertTrue(headless.contains("--mute-audio"));
			assertEquals(1, headless.stream().filter(a -> a.startsWith("--disable-features=")).count());
			String joined = String.join(" ", headless).toLowerCase();
			assertFalse(joined.contains("automation"));
			assertFalse(joined.contains("user-agent"));
			assertFalse(joined.contains("no-sandbox"));
			List<String> visible = BrowserProcess.visibleArgs(os, Path.of("p"), "https://a.example/");
			assertTrue(visible.stream().noneMatch(a -> a.contains("debugging") || a.contains("headless") || a.contains("automation")));
			assertEquals("https://a.example/", visible.get(visible.size() - 1));
		}
	}

	@Test
	void splitsCommandLinesLikeWindows() {
		for (List<String> command : List.of(
				List.of("C:\\Program Files\\a.exe", "--x=1", "--dir=C:\\my dir\\", "a\"b", "", "c:\\d\\", "a\\\" b", "a\\\\b", "t\tx"),
				List.of("a"), List.of("\\\\server\\share\\a b\\\\"))) {
			assertEquals(command, ProfileGuard.splitWindows(BrowserProcess.quoteWindows(command)));
		}
		assertEquals(List.of("a", "b c"), ProfileGuard.splitWindows("  a   \"b c\"  "));
		assertEquals(List.of(), ProfileGuard.splitWindows("   "));
		assertEquals(List.of("a b", "c"), ProfileGuard.splitWindows("a\" b\" c"));
		assertEquals(List.of("a b"), ProfileGuard.splitWindows("\"a b"));
	}

	@Test
	void onlyBrowsersOnExactlyOurProfileAreRecognized() {
		Path profile = dir.resolve("my profile");
		String flag = "--user-data-dir=" + profile;
		assertTrue(ProfileGuard.usesProfile(List.of("chrome", flag, "--x"), profile));
		assertFalse(ProfileGuard.usesProfile(List.of("chrome", flag + "2"), profile));
		assertFalse(ProfileGuard.usesProfile(List.of("chrome", "--user-data-dir=" + profile.resolve("sub")), profile));
		assertFalse(ProfileGuard.usesProfile(List.of("chrome"), profile));
		// Someone else talking about the flag.
		assertFalse(ProfileGuard.usesProfile(List.of("powershell", "-Command", "chrome.exe " + flag), profile));
		assertFalse(ProfileGuard.usesProfile(List.of("bash", "-c", "google-chrome " + flag + " --headless"), profile));
		for (String browser : List.of("C:\\x\\chrome.exe", "/opt/google/chrome/chrome", "C:\\x\\msedge.exe", "/usr/bin/chromium",
				"/Applications/Google Chrome.app/Contents/MacOS/Google Chrome", "D:/x/Brave.exe", "/usr/bin/vivaldi-bin")) {
			assertTrue(ProfileGuard.isBrowser(browser, null), browser);
		}
		for (String other : List.of("", "C:\\Windows\\System32\\cmd.exe", "C:\\chrome tools\\powershell.exe", "/bin/sh", "/usr/bin/strace")) {
			assertFalse(ProfileGuard.isBrowser(other, null), other);
		}
		assertTrue(ProfileGuard.isBrowser("/x/arc", Path.of("/x/arc")));
	}

	@Test
	void nothingIsConcludedFromTheIdOfADeadProcess() throws Exception {
		Process process = new ProcessBuilder(Os.current() == Os.WINDOWS ? List.of("cmd", "/c", "exit") : List.of("true")).start();
		process.waitFor();
		assertEquals(List.of(), BrowserProcess.descendants(process.toHandle()));
		assertEquals(List.of(), BrowserProcess.descendants(null));
	}

	@Test
	void endingOneTreeLeavesOthersAlone() throws Exception {
		if (!WindowsNative.available()) {
			return;
		}
		WindowsNative.Launched other = WindowsNative.launch("cmd /c ping -n 30 127.0.0.1", null, true);
		WindowsNative.Launched tree = WindowsNative.launch("cmd /c ping -n 30 127.0.0.1", null, true);
		try {
			assertTrue(tree.job().assigned());
			for (int i = 0; i < 100 && BrowserProcess.descendants(tree.process()).isEmpty(); i++) {
				Thread.sleep(50);
			}
			List<ProcessHandle> children = BrowserProcess.descendants(tree.process());
			assertFalse(children.isEmpty());
			tree.job().terminate();
			for (ProcessHandle child : children) {
				child.onExit().get(5, TimeUnit.SECONDS);
			}
			tree.process().onExit().get(5, TimeUnit.SECONDS);
			assertEquals(List.of(), BrowserProcess.descendants(tree.process()));
			assertTrue(other.process().isAlive());
		} finally {
			tree.job().close();
			other.job().close();
		}
		other.process().onExit().get(5, TimeUnit.SECONDS);
	}

	@Test
	void profileLockIsExclusive() throws IOException {
		Path profile = dir.resolve("profile");
		ProfileGuard first = ProfileGuard.acquire(dir, profile);
		assertNotNull(first);
		assertNull(ProfileGuard.acquire(dir, profile));
		assertFalse(first.inUse());
		first.close();
		ProfileGuard second = ProfileGuard.acquire(dir, profile);
		assertNotNull(second);
		second.close();
	}

	@Test
	void secondEngineOnTheSameDataFails() throws Exception {
		Path browser = dir.resolve("not-a-browser.exe");
		Files.writeString(browser, "x");
		assertTrue(browser.toFile().setExecutable(true));
		ProfileGuard held = ProfileGuard.acquire(dir, dir.resolve("profile"));
		try (WebEngine engine = new WebEngine(new WebEngineOptions(dir, browser.toString(), List.of()))) {
			assertEquals(WebEngine.Status.STOPPED, engine.status());
			CompletableFuture<WebEngine.Status> failed = new CompletableFuture<>();
			engine.addStatusListener(status -> {
				if (status == WebEngine.Status.FAILED) {
					failed.complete(status);
				}
			});
			engine.start();
			failed.get(10, TimeUnit.SECONDS);
			assertEquals("Already running in another Minecraft", engine.statusDetail());
			assertFalse(engine.openSignInWindow("https://a.example/"));
		} finally {
			held.close();
		}
	}

	/** A downloaded browser that the system refuses to run. */
	private Path brokenDownload(String version) throws IOException {
		Path root = dir.resolve("browser").resolve(version);
		Path folder = root.resolve("chrome-" + BrowserInstaller.platform(Os.current(), Os.arm64()));
		Path executable = switch (Os.current()) {
			case WINDOWS -> folder.resolve("chrome.exe");
			case LINUX -> folder.resolve("chrome");
			case MAC -> folder.resolve("Google Chrome for Testing.app/Contents/MacOS/Google Chrome for Testing");
		};
		Files.createDirectories(executable.getParent());
		Files.writeString(executable, "not a browser ".repeat(100));
		assertTrue(executable.toFile().setExecutable(true));
		Files.writeString(root.resolve(".complete"), version);
		return executable;
	}

	@Test
	void anUpdateThatDoesNotRunFallsBackToTheVersionBefore() throws Exception {
		Path old = brokenDownload("9.0.0.1");
		Path update = brokenDownload("10.0.0.1");
		// The override does not exist, so nothing but the downloads is ever started.
		try (WebEngine engine = new WebEngine(new WebEngineOptions(dir, dir.resolve("nope").toString(), List.of()))) {
			Field field = WebEngine.class.getDeclaredField("unusable");
			field.setAccessible(true);
			Set<?> unusable = (Set<?>) field.get(engine);
			CompletableFuture<WebEngine.Status> failed = new CompletableFuture<>();
			engine.addStatusListener(status -> {
				if (status == WebEngine.Status.FAILED) {
					failed.complete(status);
				}
			});
			long start = System.nanoTime();
			engine.start();
			while (!unusable.contains(update)) {
				assertTrue(System.nanoTime() - start < 15_000 * MS, "the update was never given up");
				Thread.sleep(2);
			}
			// One refused start is no reason to give a browser up.
			assertTrue(System.nanoTime() - start > 1_000 * MS);
			assertFalse(unusable.contains(old));
			assertFalse(failed.isDone());
			failed.get(15, TimeUnit.SECONDS);
			assertTrue(Files.exists(old) && Files.exists(update));
			assertTrue(unusable.isEmpty());
			assertFalse(Files.exists(dir.resolve("profile-downloaded")));
		}
	}

	@Test
	void missingBrowserIsReported() throws Exception {
		try (WebEngine engine = new WebEngine(new WebEngineOptions(dir, dir.resolve("nope").toString(), null))) {
			CompletableFuture<WebEngine.Status> reported = new CompletableFuture<>();
			engine.addStatusListener(status -> {
				if (status == WebEngine.Status.NO_BROWSER) {
					reported.complete(status);
				}
			});
			engine.start();
			reported.get(10, TimeUnit.SECONDS);
			assertTrue(engine.statusDetail().endsWith("nope"), engine.statusDetail());
			engine.setBrowserPath(" " + dir.resolve("corrected"));
			engine.start();
			for (int i = 0; i < 500 && (engine.status() != WebEngine.Status.NO_BROWSER
					|| !engine.statusDetail().endsWith("corrected")); i++) {
				Thread.sleep(10);
			}
			assertEquals(WebEngine.Status.NO_BROWSER, engine.status());
			assertTrue(engine.statusDetail().endsWith("corrected"), engine.statusDetail());
			WebPage page = engine.createPage(new WebPage.Options(null, 1, 100_000, Double.NaN, null, 0, null, "javascript:alert(1)"));
			assertEquals("about:blank", page.url());
			page.navigate("file:///etc/passwd");
			assertEquals("about:blank", page.url());
			page.navigate("https://a.example/");
			assertEquals("https://a.example/", page.url());
			page.eval("1");
			page.mouseMove(1, 1);
			page.resize(10, 10, 1);
			page.setActive(false);
			assertThrows(ExecutionException.class, () -> page.evalString("1").get());
			long before = System.nanoTime();
			engine.close();
			assertTrue(System.nanoTime() - before < 3_000 * MS);
			assertEquals(WebEngine.Status.STOPPED, engine.status());
			page.close();
		}
	}

	// Socket

	@Test
	void talksToAWebSocketServer() throws Exception {
		try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
			CompletableFuture<String> received = new CompletableFuture<>();
			DaemonThreads.start("test-server", () -> serve(server, received));
			List<String> events = new ArrayList<>();
			CountDownLatch closed = new CountDownLatch(1);
			CountDownLatch framed = new CountDownLatch(1);
			CdpConnection connection = CdpConnection.connect(server.getLocalPort(), "/devtools/browser/x", new CdpConnection.Listener() {
				@Override
				public void onEvent(String method, JsonObject params) {
					events.add(method);
				}

				@Override
				public void onClosed(String reason) {
					closed.countDown();
				}
			});
			connection.register("S", new CdpConnection.Session() {
				@Override
				public void onEvent(String method, JsonObject params) {
				}

				@Override
				public void onFrame(byte[] buffer, int offset, int length, long ackId, double timeMs) {
					if (length == 400_000 && ackId == 4) {
						framed.countDown();
					}
				}

				@Override
				public void onDetached() {
				}
			});
			JsonObject params = new JsonObject();
			params.addProperty("text", "z".repeat(100_000));
			JsonObject result = connection.send(null, "Test.echo", params).get(5, TimeUnit.SECONDS);
			assertEquals("pong", CdpMessages.string(result, "value"));
			String request = received.get(5, TimeUnit.SECONDS);
			assertTrue(request.contains("\"method\":\"Test.echo\"") && request.length() > 100_000);
			ExecutionException refused = assertThrows(ExecutionException.class,
					() -> connection.send(null, "Test.fail", null).get(5, TimeUnit.SECONDS));
			assertTrue(refused.getMessage().contains("nope"));
			assertTrue(framed.await(5, TimeUnit.SECONDS));
			assertTrue(events.contains("Test.event"));
			CompletableFuture<JsonObject> never = connection.send(null, "Test.never", null, 1);
			Thread.sleep(20);
			connection.expireRequests();
			assertTrue(never.isCompletedExceptionally());
			CompletableFuture<JsonObject> cut = connection.send(null, "Test.close", null);
			assertTrue(closed.await(5, TimeUnit.SECONDS));
			assertThrows(ExecutionException.class, () -> cut.get(5, TimeUnit.SECONDS));
			assertTrue(connection.send(null, "Test.late", null).isCompletedExceptionally());
		}
	}

	private static final class Recorder implements CdpConnection.Listener, CdpConnection.Session {
		final List<String> events = Collections.synchronizedList(new ArrayList<>());
		final CompletableFuture<String> closed = new CompletableFuture<>();
		final CompletableFuture<Thread> detached = new CompletableFuture<>();

		@Override
		public void onEvent(String method, JsonObject params) {
			events.add(method);
		}

		@Override
		public void onClosed(String reason) {
			closed.complete(reason);
		}

		@Override
		public void onFrame(byte[] buffer, int offset, int length, long ackId, double timeMs) {
			events.add("frame " + length);
		}

		@Override
		public void onDetached() {
			detached.complete(Thread.currentThread());
		}
	}

	/** Writes a message of the given total size without building it. */
	private static void writeHuge(OutputStream out, String start, long size) throws IOException {
		out.write(0x81);
		out.write(127);
		out.write(ByteBuffer.allocate(8).putLong(size).array());
		out.write(utf8(start));
		byte[] chunk = new byte[256 * 1024];
		Arrays.fill(chunk, (byte) 'x');
		for (long left = size - start.length(); left > 0; left -= chunk.length) {
			out.write(chunk, 0, (int) Math.min(chunk.length, left));
		}
	}

	private static void acceptUpgrade(InputStream in, OutputStream out) throws IOException {
		StringBuilder header = new StringBuilder();
		while (header.indexOf("\r\n\r\n") < 0) {
			header.append((char) in.read());
		}
		out.write(utf8("HTTP/1.1 101 Switching Protocols\r\n\r\n"));
		out.flush();
	}

	@Test
	void hugeMessagesNeverCostTheConnection() throws Exception {
		try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
			DaemonThreads.start("test-server", () -> {
				try (Socket socket = server.accept()) {
					InputStream in = socket.getInputStream();
					OutputStream out = new BufferedOutputStream(socket.getOutputStream(), 1 << 16);
					acceptUpgrade(in, out);
					readMasked(in);
					writeHuge(out, "{\"method\":\"Runtime.consoleAPICalled\",\"params\":{\"a\":\"", 90L * 1024 * 1024);
					writeHuge(out, "{\"method\":\"Runtime.bindingCalled\",\"params\":{\"payload\":\"", CdpConnection.MAX_MESSAGE - 10);
					writeHuge(out, "{\"id\":1,\"result\":{\"value\":\"", 70L * 1024 * 1024);
					write(out, 0x81, utf8("{\"method\":\"Runtime.exceptionThrown\",\"params\":{}}"));
					write(out, 0x81, utf8("{\"method\":\"Test.after\",\"params\":{}}"));
					readMasked(in);
					write(out, 0x81, utf8("{\"id\":2,\"result\":{}}"));
					in.read();
				} catch (IOException ignored) {
				}
			});
			Recorder recorder = new Recorder();
			CdpConnection connection = CdpConnection.connect(server.getLocalPort(), "/x", recorder);
			ExecutionException tooLarge = assertThrows(ExecutionException.class,
					() -> connection.send(null, "Test.huge", null).get(30, TimeUnit.SECONDS));
			assertTrue(tooLarge.getMessage().contains("too large"));
			connection.send(null, "Test.next", null).get(10, TimeUnit.SECONDS);
			assertEquals(List.of("Test.after"), recorder.events);
			assertFalse(connection.isClosed());
			connection.close();
		}
	}

	@Test
	void aBrowserThatStopsReadingCountsAsLost() throws Exception {
		try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
			CompletableFuture<Socket> accepted = new CompletableFuture<>();
			DaemonThreads.start("test-server", () -> {
				try {
					Socket socket = server.accept();
					acceptUpgrade(socket.getInputStream(), socket.getOutputStream());
					accepted.complete(socket);
				} catch (IOException e) {
					accepted.completeExceptionally(e);
				}
			});
			Recorder recorder = new Recorder();
			CdpConnection connection = CdpConnection.connect(server.getLocalPort(), "/x", recorder);
			connection.register("S", recorder);
			JsonObject params = new JsonObject();
			params.addProperty("text", "z".repeat(4000));
			CompletableFuture<Boolean> completedElsewhere = new CompletableFuture<>();
			Thread caller = Thread.currentThread();
			connection.send(null, "Test.first", null)
					.whenComplete((r, e) -> completedElsewhere.complete(Thread.currentThread() != caller));
			for (int i = 0; i < 20_000 && !connection.isClosed(); i++) {
				connection.post("S", "Test.flood", params);
			}
			assertTrue(connection.isClosed());
			assertTrue(recorder.closed.get(5, TimeUnit.SECONDS).contains("does not read"));
			assertTrue(completedElsewhere.get(5, TimeUnit.SECONDS));
			assertNotSame(caller, recorder.detached.get(5, TimeUnit.SECONDS));
			// A late request fails on its own.
			assertTrue(connection.send(null, "Test.late", null).isCompletedExceptionally());
			accepted.get().close();
		}
	}

	@Test
	void readsReplyIds() {
		byte[] reply = utf8("{\"id\":123,\"result\":{}}");
		assertEquals(123, CdpMessages.replyId(reply, reply.length));
		for (String other : new String[]{"", "{\"id\":", "{\"id\":x", "{\"id\":99999999999,", "{\"method\":\"a\"}"}) {
			assertEquals(-1, CdpMessages.replyId(utf8(other), utf8(other).length), other);
		}
	}

	private static void serve(ServerSocket server, CompletableFuture<String> received) {
		try (Socket socket = server.accept()) {
			InputStream in = socket.getInputStream();
			OutputStream out = socket.getOutputStream();
			StringBuilder header = new StringBuilder();
			while (header.indexOf("\r\n\r\n") < 0) {
				header.append((char) in.read());
			}
			out.write(utf8("HTTP/1.1 101 Switching Protocols\r\n\r\n"));
			while (true) {
				String request = readMasked(in);
				if (request.contains("Test.echo")) {
					received.complete(request);
					// An event split into two fragments with a ping in between.
					byte[] event = utf8("{\"method\":\"Test.event\",\"params\":{}}");
					write(out, 0x01, Arrays.copyOf(event, 5));
					write(out, 0x89, new byte[]{1, 2});
					write(out, 0x80, Arrays.copyOfRange(event, 5, event.length));
					write(out, 0x81, utf8("{\"method\":\"Page.screencastFrame\",\"params\":{\"data\":\"" + "A".repeat(400_000)
							+ "\",\"sessionId\":4},\"sessionId\":\"S\"}"));
					write(out, 0x81, utf8("{\"id\":1,\"result\":{\"value\":\"pong\"}}"));
				} else if (request.contains("Test.fail")) {
					write(out, 0x81, utf8("{\"id\":2,\"error\":{\"message\":\"nope\"}}"));
				} else if (request.contains("Test.close")) {
					return;
				}
			}
		} catch (IOException e) {
			received.completeExceptionally(e);
		}
	}

	static void write(OutputStream out, int opcode, byte[] payload) throws IOException {
		out.write(opcode);
		if (payload.length < 126) {
			out.write(payload.length);
		} else if (payload.length < 65536) {
			out.write(126);
			out.write(payload.length >> 8);
			out.write(payload.length);
		} else {
			out.write(127);
			out.write(ByteBuffer.allocate(8).putLong(payload.length).array());
		}
		out.write(payload);
		out.flush();
	}

	static String readMasked(InputStream in) throws IOException {
		int opcode = in.read() & 0xf;
		int length = in.read() & 0x7f;
		if (length == 126) {
			length = in.read() << 8 | in.read();
		} else if (length == 127) {
			length = (int) ByteBuffer.wrap(in.readNBytes(8)).getLong();
		}
		byte[] mask = in.readNBytes(4);
		byte[] payload = in.readNBytes(length);
		for (int i = 0; i < payload.length; i++) {
			payload[i] ^= mask[i & 3];
		}
		if (opcode == 0xA) {
			assertArrayEquals(new byte[]{1, 2}, payload);
			return readMasked(in);
		}
		return new String(payload, StandardCharsets.UTF_8);
	}
}
