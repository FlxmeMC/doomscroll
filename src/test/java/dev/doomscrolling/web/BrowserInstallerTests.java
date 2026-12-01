package dev.doomscrolling.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

final class BrowserInstallerTests {

	private static final String INDEX = """
			{"channels":{"Stable":{"version":"158.0.1.2","downloads":{"chrome":[
			{"platform":"linux64","url":"https://storage.googleapis.com/chrome-for-testing-public/158.0.1.2/linux64/chrome-linux64.zip"},
			{"platform":"win64","url":"%s"}]}}}}""";
	private static final String GOOD = "https://storage.googleapis.com/chrome-for-testing-public/158.0.1.2/win64/chrome-win64.zip";

	@TempDir
	Path dir;

	private Path zip(String... names) throws IOException {
		Path zip = dir.resolve("a.zip");
		try (OutputStream out = Files.newOutputStream(zip); ZipOutputStream stream = new ZipOutputStream(out)) {
			for (String name : names) {
				stream.putNextEntry(new ZipEntry(name));
				if (!name.endsWith("/")) {
					stream.write(("content of " + name).getBytes(StandardCharsets.UTF_8));
				}
				stream.closeEntry();
			}
		}
		return zip;
	}

	@Test
	void readsTheIndex() throws IOException {
		BrowserInstaller.Release release = BrowserInstaller.parseIndex(INDEX.formatted(GOOD), "win64");
		assertEquals("158.0.1.2", release.version());
		assertEquals(URI.create(GOOD), release.url());
		assertThrows(IOException.class, () -> BrowserInstaller.parseIndex(INDEX.formatted(GOOD), "mac-arm64"));
	}

	@Test
	void refusesForeignOrUnsafeAddresses() {
		for (String url : new String[]{
				"http://storage.googleapis.com/chrome-for-testing-public/a.zip",
				"https://evil.example/chrome-for-testing-public/a.zip",
				"https://storage.googleapis.com.evil.example/chrome-for-testing-public/a.zip",
				"https://user@storage.googleapis.com/chrome-for-testing-public/a.zip",
				"https://storage.googleapis.com:8443/chrome-for-testing-public/a.zip",
				"https://storage.googleapis.com/other-bucket/a.zip",
				"https://storage.googleapis.com/chrome-for-testing-public/a.exe",
				"file:///chrome-for-testing-public/a.zip"}) {
			assertThrows(IOException.class, () -> BrowserInstaller.parseIndex(INDEX.formatted(url), "win64"), url);
		}
	}

	@Test
	void refusesMalformedIndexes() {
		for (String json : new String[]{"", "[]", "{}", "{\"channels\":{}}", "not json",
				INDEX.formatted(GOOD).replace("\"158.0.1.2\"", "\"../../x\""), INDEX.formatted("::bad url")}) {
			assertThrows(IOException.class, () -> BrowserInstaller.parseIndex(json, "win64"), json);
		}
	}

	@Test
	void extractsRegularArchives() throws Exception {
		Path target = dir.resolve("out");
		double[] progress = new double[1];
		new BrowserInstaller(dir, Os.WINDOWS, false).extract(zip("chrome-win64/", "chrome-win64/chrome.exe", "chrome-win64/locales/de.pak"),
				target, value -> progress[0] = value, () -> false);
		assertEquals("content of chrome-win64/chrome.exe", Files.readString(target.resolve("chrome-win64/chrome.exe")));
		assertTrue(Files.isRegularFile(target.resolve("chrome-win64/locales/de.pak")));
		assertEquals(1.0, progress[0], 0.001);
	}

	@Test
	void refusesArchivesThatEscapeAndWritesNothing() throws Exception {
		for (String evil : new String[]{"../evil.txt", "a/../../evil.txt", "/evil.txt", "C:/evil.txt", "a\\..\\..\\evil.txt", "a/./b", "x:stream"}) {
			Path target = dir.resolve("t");
			Path zip = zip("good.txt", evil);
			assertThrows(IOException.class, () -> new BrowserInstaller(dir, Os.WINDOWS, false).extract(zip, target, value -> {
			}, () -> false), evil);
			assertFalse(Files.exists(target.resolve("good.txt")), evil);
			assertFalse(Files.exists(dir.resolve("evil.txt")), evil);
		}
	}

	@Test
	void cancelsExtraction() throws Exception {
		Path zip = zip("a.txt");
		assertThrows(InterruptedException.class, () -> new BrowserInstaller(dir, Os.WINDOWS, false)
				.extract(zip, dir.resolve("out"), value -> {
				}, () -> true));
	}

	@Test
	void onlyCompleteInstallationsCount() throws Exception {
		BrowserInstaller installer = new BrowserInstaller(dir, Os.WINDOWS, false);
		assertNull(installer.installed());
		Path old = dir.resolve("browser/9.0.0.1/chrome-win64/chrome.exe");
		Path fresh = dir.resolve("browser/10.0.0.1/chrome-win64/chrome.exe");
		Path partial = dir.resolve("browser/11.0.0.1/chrome-win64/chrome.exe");
		for (Path exe : new Path[]{old, fresh, partial}) {
			Files.createDirectories(exe.getParent());
			Files.writeString(exe, "x");
		}
		assertNull(installer.installed());
		Files.writeString(dir.resolve("browser/9.0.0.1/.complete"), "");
		Files.writeString(dir.resolve("browser/10.0.0.1/.complete"), "");
		assertEquals(fresh, installer.installed());
	}

	@Test
	void ordersVersionsAndMarksPrograms() {
		assertTrue(BrowserInstaller.compareVersions("100.0.0.0", "99.9.9.9") > 0);
		assertEquals(0, BrowserInstaller.compareVersions("1.2.3.4", "1.2.3.4"));
		assertTrue(BrowserInstaller.needsExecuteBit("chrome"));
		assertTrue(BrowserInstaller.needsExecuteBit("chrome_crashpad_handler"));
		assertFalse(BrowserInstaller.needsExecuteBit("resources.pak"));
	}

	private Path install(String version) throws IOException {
		Path exe = dir.resolve("browser/" + version + "/chrome-win64/chrome.exe");
		Files.createDirectories(exe.getParent());
		Files.writeString(exe, "x");
		Files.writeString(dir.resolve("browser/" + version + "/.complete"), version);
		return exe;
	}

	@Test
	void onlyOlderVersionsAreRemoved() throws Exception {
		BrowserInstaller installer = new BrowserInstaller(dir, Os.WINDOWS, false);
		Path old = install("9.0.0.1");
		Path current = install("10.0.0.1");
		Path partial = dir.resolve("browser/11.0.0.1/chrome-win64/chrome.exe");
		Files.createDirectories(partial.getParent());
		Files.writeString(partial, "x");
		installer.keep(current, Set.of());
		assertFalse(Files.exists(old));
		assertTrue(Files.exists(current));
		assertTrue(Files.exists(partial));
		assertEquals(current, installer.installed());
		try (Stream<Path> left = Files.list(dir.resolve("browser"))) {
			assertEquals(2, left.count());
		}
	}

	@Test
	void updatesThatDoNotRunAreReplacedOnRequestOnly() throws Exception {
		BrowserInstaller installer = new BrowserInstaller(dir, Os.WINDOWS, false);
		Path oldest = install("8.0.0.1");
		Path old = install("9.0.0.1");
		Path update = install("10.0.0.1");
		Path fresh = install("11.0.0.1");
		Path version = dir.resolve("browser/10.0.0.1");
		assertEquals(update, installer.installed(Set.of(fresh)));
		assertEquals(old, installer.installed(Set.of(fresh, update)));
		assertTrue(installer.owns(update));
		assertFalse(installer.owns(dir.resolve("chrome.exe")));
		// A newer version that was not tried yet stays a candidate.
		installer.keep(old, Set.of(update, dir.resolve("chrome.exe")));
		assertFalse(Files.exists(oldest));
		assertEquals(fresh, installer.installed());
		assertEquals(old, installer.installed(Set.of(fresh)));
		assertFalse(installer.missing(version, false));
		assertTrue(installer.missing(version, true));
		assertFalse(installer.missing(dir.resolve("browser/11.0.0.1"), false));
		assertTrue(installer.missing(dir.resolve("browser/12.0.0.1"), false));
		installer.keep(fresh, Set.of());
		assertFalse(Files.exists(version));
	}

	@Test
	void updatesAreDueAfterAWhile() throws Exception {
		BrowserInstaller installer = new BrowserInstaller(dir, Os.WINDOWS, false);
		assertFalse(installer.updateDue());
		install("10.0.0.1");
		assertFalse(installer.updateDue());
		Path marker = dir.resolve("browser/10.0.0.1/.complete");
		Files.setLastModifiedTime(marker, FileTime.fromMillis(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(15)));
		assertTrue(installer.updateDue());
		Files.writeString(dir.resolve("browser/.checked"), "");
		assertFalse(installer.updateDue());
	}

	@Test
	void stalledTransfersEnd() throws Exception {
		try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
			DaemonThreads.start("test-server", () -> {
				try (Socket socket = server.accept()) {
					socket.getInputStream().read(new byte[4096]);
					socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 1000000\r\n\r\nabc".getBytes(StandardCharsets.US_ASCII));
					socket.getInputStream().read();
				} catch (IOException ignored) {
				}
			});
			HttpClient client = HttpClient.newHttpClient();
			InputStream body = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getLocalPort() + "/")).build(),
					HttpResponse.BodyHandlers.ofInputStream()).body();
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			long start = System.nanoTime();
			IOException stalled = assertThrows(IOException.class,
					() -> BrowserInstaller.copy(body, out, 1000, value -> {
					}, () -> false, 0, 400));
			assertEquals("The connection stalled", stalled.getMessage());
			assertTrue(System.nanoTime() - start < 5_000_000_000L);
			assertEquals(3, out.size());
			client.shutdownNow();
		}
	}

	@Test
	void transfersAreLimited() {
		byte[] data = new byte[5000];
		assertThrows(IOException.class, () -> BrowserInstaller.copy(new ByteArrayInputStream(data), new ByteArrayOutputStream(), 4999,
				value -> {
				}, () -> false, 0, 5000));
		assertThrows(InterruptedException.class, () -> BrowserInstaller.copy(new ByteArrayInputStream(data), new ByteArrayOutputStream(),
				9999, value -> {
				}, () -> true, 0, 5000));
	}
}
