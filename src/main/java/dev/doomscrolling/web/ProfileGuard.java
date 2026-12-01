package dev.doomscrolling.web;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Guards the browser profile: one game at a time, and no left over browser of ours on it. */
final class ProfileGuard implements AutoCloseable {

	/** A browser process that was started on our profile. */
	record Owner(ProcessHandle process, List<String> arguments) {

		boolean headless() {
			return has("--headless");
		}

		boolean main() {
			return !has("--type=");
		}

		private boolean has(String prefix) {
			return arguments.stream().anyMatch(argument -> argument.startsWith(prefix));
		}
	}

	private static final List<String> BROWSER_NAMES = List.of("chrom", "edge", "brave", "vivaldi", "thorium", "opera");

	private volatile Path profile;
	private volatile Path known;
	private final FileChannel channel;
	private final FileLock lock;

	private ProfileGuard(Path profile, FileChannel channel, FileLock lock) {
		this.profile = profile;
		this.channel = channel;
		this.lock = lock;
	}

	/** Returns null when another game holds the profile. */
	static ProfileGuard acquire(Path dataDir, Path profile) throws IOException {
		Files.createDirectories(dataDir);
		Files.createDirectories(profile);
		FileChannel channel = FileChannel.open(dataDir.resolve("engine.lock"),
				StandardOpenOption.CREATE, StandardOpenOption.WRITE);
		FileLock lock = null;
		try {
			lock = channel.tryLock();
		} catch (OverlappingFileLockException ignored) {
		} finally {
			if (lock == null) {
				channel.close();
			}
		}
		return lock == null ? null : new ProfileGuard(profile, channel, lock);
	}

	/** The profile and browser that are used from now on; the browser may have an unusual name. */
	void use(Path profile, Path executable) {
		this.profile = profile;
		known = executable;
	}

	/** True while a browser process holds the profile. */
	boolean inUse() {
		return profileInUse(profile);
	}

	static boolean profileInUse(Path profile) {
		if (Os.current() == Os.WINDOWS) {
			Path lockFile = profile.resolve("lockfile");
			if (!Files.exists(lockFile)) {
				return false;
			}
			try (RandomAccessFile ignored = new RandomAccessFile(lockFile.toFile(), "rw")) {
				return false;
			} catch (IOException e) {
				return Files.exists(lockFile);
			}
		}
		Path link = profile.resolve("SingletonLock");
		if (!Files.exists(link, LinkOption.NOFOLLOW_LINKS)) {
			return false;
		}
		try {
			String target = Files.readSymbolicLink(link).toString();
			long pid = Long.parseLong(target.substring(target.lastIndexOf('-') + 1));
			return ProcessHandle.of(pid).filter(ProcessHandle::isAlive)
					.filter(handle -> handle.info().arguments().map(args -> usesProfile(List.of(args), profile)).orElse(true))
					.isPresent();
		} catch (IOException | RuntimeException e) {
			return false;
		}
	}

	boolean awaitFree(long timeoutMs) throws InterruptedException {
		long end = System.nanoTime() + timeoutMs * 1_000_000L;
		while (inUse()) {
			if (System.nanoTime() - end > 0) {
				return false;
			}
			Thread.sleep(50);
		}
		return true;
	}

	/** Ends browsers a previous game left behind on exactly this profile. A visible one is asked to close first. */
	void evictLeftovers() throws InterruptedException {
		if (!inUse()) {
			return;
		}
		List<Owner> owners = owners();
		for (Owner owner : owners) {
			if (owner.main() && !owner.headless()) {
				requestClose(owner.process());
			}
		}
		if (owners.stream().anyMatch(owner -> owner.main() && !owner.headless()) && awaitFree(4000)) {
			return;
		}
		owners = owners();
		WebEngine.LOGGER.info("Stopping a left over browser ({} processes)", owners.size());
		for (Owner owner : owners) {
			owner.process().destroyForcibly();
		}
		awaitFree(4000);
	}

	List<Owner> owners() {
		List<Owner> result = new ArrayList<>();
		long self = ProcessHandle.current().pid();
		ProcessHandle.allProcesses().forEach(process -> {
			if (process.pid() == self) {
				return;
			}
			if (!isBrowser(process.info().command().orElse(""), known)) {
				return;
			}
			List<String> arguments = arguments(process);
			if (usesProfile(arguments, profile)) {
				result.add(new Owner(process, arguments));
			}
		});
		return result;
	}

	/** The regular (not headless) browser on our profile, or null. */
	ProcessHandle visibleMain() {
		return owners().stream().filter(owner -> owner.main() && !owner.headless()).map(Owner::process)
				.findFirst().orElse(null);
	}

	/** A shell or editor that merely mentions our profile is not a browser. */
	static boolean isBrowser(String command, Path known) {
		String name = command.substring(Math.max(command.lastIndexOf('/'), command.lastIndexOf('\\')) + 1);
		String lower = name.toLowerCase(Locale.ROOT);
		return known != null && name.equals(known.getFileName().toString())
				|| BROWSER_NAMES.stream().anyMatch(lower::contains);
	}

	private static List<String> arguments(ProcessHandle process) {
		if (Os.current() == Os.WINDOWS) {
			// Without JNA there is no reliable way to read it, so nothing is ever killed by accident.
			String line = WindowsNative.commandLine(process.pid());
			return line == null ? List.of() : splitWindows(line);
		}
		return process.info().arguments().map(List::of).orElse(List.of());
	}

	/** Only a process that received our exact profile as its user data directory counts. */
	static boolean usesProfile(List<String> arguments, Path profile) {
		String flag = "--user-data-dir=" + profile;
		return arguments.stream().anyMatch(Os.current() == Os.WINDOWS ? flag::equalsIgnoreCase : flag::equals);
	}

	/** Splits a command line the way CommandLineToArgvW does. */
	static List<String> splitWindows(String line) {
		List<String> result = new ArrayList<>();
		StringBuilder current = null;
		boolean quoted = false;
		for (int i = 0; i < line.length(); i++) {
			int slashes = 0;
			while (i < line.length() && line.charAt(i) == '\\') {
				slashes++;
				i++;
			}
			char c = i < line.length() ? line.charAt(i) : ' ';
			if (current == null && (slashes > 0 || c != ' ' && c != '\t')) {
				current = new StringBuilder();
			}
			if (c == '"') {
				current.append("\\".repeat(slashes / 2));
				if (slashes % 2 == 1) {
					current.append(c);
				} else {
					quoted = !quoted;
				}
				continue;
			}
			if (slashes > 0) {
				current.append("\\".repeat(slashes));
			}
			if (quoted && i < line.length() || c != ' ' && c != '\t') {
				current.append(c);
			} else if (current != null) {
				result.add(current.toString());
				current = null;
			}
		}
		if (current != null) {
			result.add(current.toString());
		}
		return result;
	}

	/** Asks a browser to close its windows the normal way. */
	static void requestClose(ProcessHandle process) {
		if (!process.isAlive()) {
			return;
		}
		if (WindowsNative.available()) {
			WindowsNative.closeWindows(process.pid());
		} else if (Os.current() == Os.WINDOWS) {
			try {
				String system = System.getenv("SystemRoot");
				String taskkill = system == null ? "taskkill" : system + "/System32/taskkill.exe";
				new ProcessBuilder(taskkill, "/PID", Long.toString(process.pid()))
						.redirectOutput(ProcessBuilder.Redirect.DISCARD)
						.redirectError(ProcessBuilder.Redirect.DISCARD)
						.start();
			} catch (IOException e) {
				WebEngine.LOGGER.warn("Could not ask the browser to close", e);
			}
		} else {
			process.destroy();
		}
	}

	@Override
	public void close() {
		try {
			lock.release();
		} catch (IOException ignored) {
		}
		try {
			channel.close();
		} catch (IOException ignored) {
		}
	}
}
