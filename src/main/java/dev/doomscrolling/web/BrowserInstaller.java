package dev.doomscrolling.web;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Downloads Chrome for Testing from Google into our own data directory. The first download only runs after an explicit
 * user action; what the user asked for is then kept up to date.
 */
final class BrowserInstaller {

	static final URI INDEX = URI.create(
			"https://googlechromelabs.github.io/chrome-for-testing/last-known-good-versions-with-downloads.json");
	private static final Set<String> HOSTS = Set.of("googlechromelabs.github.io", "storage.googleapis.com");
	private static final String ZIP_PREFIX = "/chrome-for-testing-public/";
	private static final Pattern VERSION = Pattern.compile("\\d{1,5}(\\.\\d{1,6}){3}");
	private static final int MAX_INDEX = 4 * 1024 * 1024;
	private static final long MAX_ZIP = 600L * 1024 * 1024;
	private static final long MAX_UNPACKED = 2L * 1024 * 1024 * 1024;
	private static final int MAX_ENTRIES = 20_000;
	private static final int MAX_REDIRECTS = 4;
	private static final String MARKER = ".complete";
	/** Takes the place of the marker in a version that does not run here while an older one does. */
	private static final String REJECTED = ".rejected";
	private static final String CHECKED = ".checked";
	private static final long UPDATE_DAYS = 14;
	private static final long STALL_MS = 30_000L;

	record Release(String version, String platform, URI url) {
	}

	private final Path root;
	private final Os os;
	private final boolean arm64;

	BrowserInstaller(Path dataDir) {
		this(dataDir, Os.current(), Os.arm64());
	}

	BrowserInstaller(Path dataDir, Os os, boolean arm64) {
		this.root = dataDir.resolve("browser");
		this.os = os;
		this.arm64 = arm64;
	}

	Path installed() {
		return installed(Set.of());
	}

	/** The executable of the newest complete installation that is not to be skipped, or null. */
	Path installed(Set<Path> skip) {
		if (!Files.isDirectory(root)) {
			return null;
		}
		Path best = null;
		String bestVersion = "";
		try (DirectoryStream<Path> versions = Files.newDirectoryStream(root)) {
			for (Path version : versions) {
				String name = version.getFileName().toString();
				Path executable = executableIn(version);
				if (VERSION.matcher(name).matches() && Files.isRegularFile(version.resolve(MARKER))
						&& Files.isRegularFile(executable) && !skip.contains(executable)
						&& (best == null || compareVersions(name, bestVersion) > 0)) {
					best = executable;
					bestVersion = name;
				}
			}
		} catch (IOException e) {
			return null;
		}
		return best;
	}

	/** True when the installation was not compared with the newest version for a while. */
	boolean updateDue() {
		Path executable = installed();
		if (executable == null) {
			return false;
		}
		try {
			Path checked = root.resolve(CHECKED);
			Path newest = Files.exists(checked) ? checked : versionOf(executable).resolve(MARKER);
			return Files.getLastModifiedTime(newest).toMillis()
					< System.currentTimeMillis() - TimeUnit.DAYS.toMillis(UPDATE_DAYS);
		} catch (IOException e) {
			return true;
		}
	}

	/** True when the version has to be downloaded. One that does not run here is only fetched again on request. */
	boolean missing(Path version, boolean replace) {
		return replace || !Files.isRegularFile(version.resolve(REJECTED))
				&& !(Files.isRegularFile(version.resolve(MARKER)) && Files.isRegularFile(executableIn(version)));
	}

	/**
	 * Versions in use stay; see keep. A speed limit of 0 means none. With replace the newest version is downloaded
	 * even when it is there, because it may be damaged.
	 */
	synchronized void install(DoubleConsumer progress, BooleanSupplier cancelled, int bytesPerSecond, boolean replace)
			throws IOException, InterruptedException {
		Files.createDirectories(root);
		deleteTemporary();
		progress.accept(0.0);
		HttpClient client = HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(20))
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		try {
			Release release = parseIndex(fetchIndex(client, cancelled), platform(os, arm64));
			Path target = root.resolve(release.version());
			if (!missing(target, replace)) {
				touch(root.resolve(CHECKED));
				progress.accept(1.0);
				return;
			}
			Path zip = root.resolve(".tmp-" + release.version() + ".zip");
			Path unpacked = root.resolve(".tmp-" + release.version());
			try {
				download(client, release.url(), zip, value -> progress.accept(value * 0.85), cancelled, bytesPerSecond);
				extract(zip, unpacked, value -> progress.accept(0.85 + value * 0.14), cancelled);
				if (!Files.isRegularFile(executableIn(unpacked))) {
					throw new IOException("The download does not contain a browser");
				}
				Files.deleteIfExists(target.resolve(MARKER));
				deleteTree(target);
				Files.writeString(unpacked.resolve(MARKER), release.version());
				move(unpacked, target);
				touch(root.resolve(CHECKED));
				progress.accept(1.0);
			} finally {
				Files.deleteIfExists(zip);
				deleteTree(unpacked);
			}
		} finally {
			// Unlike close this does not wait for transfers that hang.
			client.shutdownNow();
		}
	}

	/** True for an executable that was downloaded. */
	boolean owns(Path executable) {
		return executable.startsWith(root);
	}

	/**
	 * Called when a version runs, by the holder of the data directory: older versions go, and newer ones that failed
	 * before it are not tried again.
	 */
	void keep(Path executable, Set<Path> failed) {
		String keep = versionOf(executable).getFileName().toString();
		for (Path path : failed) {
			if (owns(path) && compareVersions(versionOf(path).getFileName().toString(), keep) > 0) {
				try {
					Files.move(versionOf(path).resolve(MARKER), versionOf(path).resolve(REJECTED));
				} catch (IOException e) {
					WebEngine.LOGGER.debug("Unusable browser version will be tried again", e);
				}
			}
		}
		try (DirectoryStream<Path> entries = Files.newDirectoryStream(root)) {
			for (Path entry : entries) {
				String name = entry.getFileName().toString();
				if (VERSION.matcher(name).matches() && compareVersions(name, keep) < 0) {
					// Renamed first, so one that is still in use stays whole and a partial delete never looks installed.
					Path doomed = root.resolve(".tmp-old-" + name);
					Files.move(entry, doomed, StandardCopyOption.ATOMIC_MOVE);
					deleteTree(doomed);
				}
			}
		} catch (IOException e) {
			WebEngine.LOGGER.debug("Old browser version stays on disk", e);
		}
	}

	private Path versionOf(Path executable) {
		return root.resolve(root.relativize(executable).getName(0));
	}

	private static void touch(Path file) throws IOException {
		Files.writeString(file, "");
		Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis()));
	}

	private Path executableIn(Path version) {
		return switch (os) {
			case WINDOWS -> version.resolve("chrome-" + platform(os, arm64)).resolve("chrome.exe");
			case LINUX -> version.resolve("chrome-" + platform(os, arm64)).resolve("chrome");
			case MAC -> version.resolve("chrome-" + platform(os, arm64)).resolve("Google Chrome for Testing.app")
					.resolve("Contents").resolve("MacOS").resolve("Google Chrome for Testing");
		};
	}

	static String platform(Os os, boolean arm64) {
		return switch (os) {
			case WINDOWS -> "win64";
			case MAC -> arm64 ? "mac-arm64" : "mac-x64";
			case LINUX -> arm64 ? "linux-arm64" : "linux64";
		};
	}

	static Release parseIndex(String json, String platform) throws IOException {
		try {
			JsonObject stable = JsonParser.parseString(json).getAsJsonObject()
					.getAsJsonObject("channels").getAsJsonObject("Stable");
			String version = stable.get("version").getAsString();
			if (!VERSION.matcher(version).matches()) {
				throw new IOException("Unexpected browser version");
			}
			for (JsonElement element : stable.getAsJsonObject("downloads").getAsJsonArray("chrome")) {
				JsonObject download = element.getAsJsonObject();
				if (platform.equals(download.get("platform").getAsString())) {
					URI url = URI.create(download.get("url").getAsString());
					checkUrl(url);
					if (!url.getPath().startsWith(ZIP_PREFIX) || !url.getPath().endsWith(".zip")) {
						throw new IOException("Unexpected download address");
					}
					return new Release(version, platform, url);
				}
			}
		} catch (RuntimeException e) {
			throw new IOException("The browser index is not readable", e);
		}
		throw new IOException("No browser download for " + platform);
	}

	static void checkUrl(URI url) throws IOException {
		if (!"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null || url.getUserInfo() != null
				|| url.getPort() != -1 && url.getPort() != 443
				|| !HOSTS.contains(url.getHost().toLowerCase(Locale.ROOT))) {
			throw new IOException("Refused download address " + url);
		}
	}

	private static String fetchIndex(HttpClient client, BooleanSupplier cancelled) throws IOException, InterruptedException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (InputStream in = open(client, INDEX).body()) {
			copy(in, out, MAX_INDEX, value -> {
			}, cancelled, 0, STALL_MS);
		}
		return out.toString(StandardCharsets.UTF_8);
	}

	private static HttpResponse<InputStream> open(HttpClient client, URI url) throws IOException, InterruptedException {
		URI next = url;
		for (int i = 0; i <= MAX_REDIRECTS; i++) {
			checkUrl(next);
			HttpResponse<InputStream> response = client.send(
					HttpRequest.newBuilder(next).timeout(Duration.ofSeconds(60)).GET().build(),
					HttpResponse.BodyHandlers.ofInputStream());
			int status = response.statusCode();
			if (status == 200) {
				return response;
			}
			response.body().close();
			String location = response.headers().firstValue("Location").orElse(null);
			if (status < 300 || status >= 400 || location == null) {
				throw new IOException("The download server answered with " + status);
			}
			try {
				next = next.resolve(location);
			} catch (IllegalArgumentException e) {
				throw new IOException("Bad redirect", e);
			}
		}
		throw new IOException("Too many redirects");
	}

	private static void download(HttpClient client, URI url, Path target, DoubleConsumer progress,
			BooleanSupplier cancelled, int bytesPerSecond) throws IOException, InterruptedException {
		HttpResponse<InputStream> response = open(client, url);
		long expected = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
		if (expected > MAX_ZIP) {
			response.body().close();
			throw new IOException("The download is too large");
		}
		long total;
		try (InputStream in = response.body(); OutputStream out = Files.newOutputStream(target)) {
			total = copy(in, out, MAX_ZIP, done -> {
				if (expected > 0) {
					progress.accept(Math.min(1.0, done / expected));
				}
			}, cancelled, bytesPerSecond, STALL_MS);
		}
		if (expected >= 0 && total != expected) {
			throw new IOException("The download was cut off");
		}
	}

	/** A read on a dead connection can block forever, so a watcher closes the stream when nothing arrives. */
	static long copy(InputStream in, OutputStream out, long limit, DoubleConsumer done, BooleanSupplier cancelled,
			int bytesPerSecond, long stallMs) throws IOException, InterruptedException {
		AtomicLong progress = new AtomicLong(System.nanoTime());
		Thread watcher = DaemonThreads.start("web-download-watch", () -> {
			try {
				while (!cancelled.getAsBoolean() && System.nanoTime() - progress.get() < stallMs * 1_000_000L) {
					Thread.sleep(Math.min(500L, stallMs));
				}
				progress.set(0L);
				in.close();
			} catch (InterruptedException | IOException ignored) {
			}
		});
		long total = 0;
		try {
			byte[] buffer = new byte[128 * 1024];
			for (int n; (n = in.read(buffer)) >= 0; ) {
				if (cancelled.getAsBoolean()) {
					throw new InterruptedException("cancelled");
				}
				total += n;
				if (total > limit) {
					throw new IOException("The download is too large");
				}
				out.write(buffer, 0, n);
				done.accept(total);
				if (bytesPerSecond > 0) {
					Thread.sleep(n * 1000L / bytesPerSecond);
				}
				progress.set(System.nanoTime());
			}
			return total;
		} catch (IOException e) {
			if (cancelled.getAsBoolean()) {
				throw new InterruptedException("cancelled");
			}
			throw progress.get() == 0L ? new IOException("The connection stalled", e) : e;
		} finally {
			watcher.interrupt();
		}
	}

	/** Validates every entry first, so a hostile archive never writes a single byte. */
	void extract(Path zip, Path target, DoubleConsumer progress, BooleanSupplier cancelled)
			throws IOException, InterruptedException {
		long declared = validate(zip, target);
		deleteTree(target);
		Files.createDirectories(target);
		if (os == Os.MAC) {
			// Only the system tools restore the symbolic links inside an app bundle.
			if (!run("/usr/bin/ditto", "-x", "-k", zip.toString(), target.toString())
					&& !run("/usr/bin/unzip", "-q", "-o", zip.toString(), "-d", target.toString())) {
				throw new IOException("The browser could not be unpacked");
			}
			return;
		}
		long written = 0;
		byte[] buffer = new byte[128 * 1024];
		try (ZipFile file = new ZipFile(zip.toFile())) {
			for (Enumeration<? extends ZipEntry> entries = file.entries(); entries.hasMoreElements(); ) {
				ZipEntry entry = entries.nextElement();
				Path path = resolveEntry(target, entry.getName());
				if (entry.isDirectory()) {
					Files.createDirectories(path);
					continue;
				}
				Files.createDirectories(path.getParent());
				try (InputStream in = file.getInputStream(entry); OutputStream out = Files.newOutputStream(path)) {
					for (int n; (n = in.read(buffer)) >= 0; ) {
						if (cancelled.getAsBoolean()) {
							throw new InterruptedException("cancelled");
						}
						written += n;
						if (written > MAX_UNPACKED) {
							throw new IOException("The archive is too large");
						}
						out.write(buffer, 0, n);
					}
				}
				if (os == Os.LINUX && needsExecuteBit(path.getFileName().toString())
						&& !path.toFile().setExecutable(true, false)) {
					throw new IOException("The browser could not be made executable");
				}
				progress.accept(Math.min(1.0, written / (double) Math.max(1, declared)));
			}
		}
	}

	private static long validate(Path zip, Path target) throws IOException {
		long declared = 0;
		int count = 0;
		try (ZipFile file = new ZipFile(zip.toFile())) {
			for (Enumeration<? extends ZipEntry> entries = file.entries(); entries.hasMoreElements(); ) {
				ZipEntry entry = entries.nextElement();
				resolveEntry(target, entry.getName());
				declared += Math.max(0, entry.getSize());
				if (++count > MAX_ENTRIES || declared > MAX_UNPACKED) {
					throw new IOException("The archive is too large");
				}
			}
		} catch (IllegalArgumentException e) {
			throw new IOException("The archive is damaged", e);
		}
		return declared;
	}

	static Path resolveEntry(Path target, String name) throws IOException {
		if (name.isEmpty() || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0 || name.indexOf('\0') >= 0
				|| name.startsWith("/")) {
			throw new IOException("Refused archive entry " + name);
		}
		for (String part : name.split("/")) {
			if (part.equals("..") || part.equals(".")) {
				throw new IOException("Refused archive entry " + name);
			}
		}
		try {
			Path base = target.toAbsolutePath().normalize();
			Path path = base.resolve(name).normalize();
			if (!path.startsWith(base) || path.equals(base)) {
				throw new IOException("Refused archive entry " + name);
			}
			return path;
		} catch (InvalidPathException e) {
			throw new IOException("Refused archive entry " + name, e);
		}
	}

	static boolean needsExecuteBit(String fileName) {
		return fileName.indexOf('.') < 0 || fileName.endsWith(".sh") || fileName.endsWith(".so");
	}

	static int compareVersions(String a, String b) {
		String[] left = a.split("\\.");
		String[] right = b.split("\\.");
		for (int i = 0; i < Math.max(left.length, right.length); i++) {
			int l = i < left.length && !left[i].isEmpty() ? Integer.parseInt(left[i]) : 0;
			int r = i < right.length && !right[i].isEmpty() ? Integer.parseInt(right[i]) : 0;
			if (l != r) {
				return Integer.compare(l, r);
			}
		}
		return 0;
	}

	private static boolean run(String... command) throws IOException, InterruptedException {
		Process process = new ProcessBuilder(command)
				.redirectOutput(ProcessBuilder.Redirect.DISCARD)
				.redirectError(ProcessBuilder.Redirect.DISCARD)
				.start();
		try {
			return process.waitFor(5, TimeUnit.MINUTES) && process.exitValue() == 0;
		} finally {
			process.destroyForcibly();
		}
	}

	private static void move(Path from, Path to) throws IOException, InterruptedException {
		for (int attempt = 0; ; attempt++) {
			try {
				Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
				return;
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(from, to);
				return;
			} catch (IOException e) {
				// Virus scanners briefly hold new executables open.
				if (attempt >= 20) {
					throw e;
				}
				Thread.sleep(500);
			}
		}
	}

	private void deleteTemporary() throws IOException {
		try (DirectoryStream<Path> entries = Files.newDirectoryStream(root, ".tmp-*")) {
			for (Path entry : entries) {
				deleteTree(entry);
			}
		}
	}

	private static void deleteTree(Path tree) throws IOException {
		if (!Files.exists(tree)) {
			return;
		}
		Files.walkFileTree(tree, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
				Files.delete(file);
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult postVisitDirectory(Path directory, IOException error) throws IOException {
				Files.delete(directory);
				return FileVisitResult.CONTINUE;
			}
		});
	}
}
