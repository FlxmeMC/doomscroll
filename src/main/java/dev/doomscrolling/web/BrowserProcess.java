package dev.doomscrolling.web;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** A browser process tree started by this mod. */
final class BrowserProcess {

	record Endpoint(int port, String path) {
	}

	/**
	 * Runs the browser and ends it when stdin closes, which happens as soon as the game is gone. The first line of
	 * output is the pid of the browser.
	 */
	static final String UNIX_WATCHDOG = """
			exec 3<&0
			"$@" </dev/null >/dev/null 2>&1 3<&- &
			browser=$!
			echo "$browser"
			exec >/dev/null 2>&1
			(
				cat <&3 >/dev/null
				kill -TERM "$browser"
				sleep 2
				kill -KILL "$browser"
			) &
			watcher=$!
			exec 3<&-
			wait "$browser"
			code=$?
			kill -TERM "$watcher"
			exit "$code"
			""";

	private final ProcessHandle handle;
	private final Process watchdog;
	private final WindowsNative.Job job;

	private BrowserProcess(ProcessHandle handle, Process watchdog, WindowsNative.Job job) {
		this.handle = handle;
		this.watchdog = watchdog;
		this.job = job;
	}

	/** Headless with a DevTools port; the tree never outlives this JVM. */
	static BrowserProcess launchHeadless(Path executable, Path profile, List<String> extraArgs) throws IOException {
		Files.createDirectories(profile);
		Files.deleteIfExists(profile.resolve("DevToolsActivePort"));
		return launch(executable, headlessArgs(Os.current(), profile, extraArgs), true);
	}

	/** An ordinary browser window. It survives this JVM so that a game crash can not cost the user their session. */
	static BrowserProcess launchVisible(Path executable, Path profile, String url) throws IOException {
		return launch(executable, visibleArgs(Os.current(), profile, url), false);
	}

	static List<String> headlessArgs(Os os, Path profile, List<String> extraArgs) {
		List<String> args = new ArrayList<>(List.of(
				"--headless=new",
				"--remote-debugging-port=0",
				"--user-data-dir=" + profile,
				"--no-first-run",
				"--no-default-browser-check",
				"--no-service-autorun",
				"--do-not-de-elevate",
				"--disable-sync",
				"--disable-extensions",
				"--disable-default-apps",
				"--disable-component-update",
				"--disable-background-networking",
				"--disable-background-mode",
				"--disable-breakpad",
				"--disable-domain-reliability",
				"--disable-client-side-phishing-detection",
				"--disable-search-engine-choice-screen",
				"--disable-hang-monitor",
				"--no-pings",
				"--deny-permission-prompts",
				"--autoplay-policy=no-user-gesture-required",
				"--disable-background-timer-throttling",
				"--disable-renderer-backgrounding",
				"--disable-backgrounding-occluded-windows",
				"--hide-scrollbars",
				"--lang=en-US",
				"--disable-features=Translate,MediaRouter,DialMediaRouteProvider,OptimizationHints,InterestFeedContentSuggestions,"
						+ "AutofillServerCommunication,CalculateNativeWinOcclusion,HardwareMediaKeyHandling,GlobalMediaControls"));
		if (os == Os.LINUX) {
			args.add("--password-store=basic");
		}
		args.addAll(extraArgs);
		args.add("about:blank");
		return args;
	}

	static List<String> visibleArgs(Os os, Path profile, String url) {
		List<String> args = new ArrayList<>(List.of(
				"--user-data-dir=" + profile,
				"--no-first-run",
				"--no-default-browser-check",
				"--disable-background-mode",
				"--do-not-de-elevate"));
		if (os == Os.LINUX) {
			args.add("--password-store=basic");
		}
		args.add("--new-window");
		args.add(url);
		return args;
	}

	private static BrowserProcess launch(Path executable, List<String> args, boolean bound) throws IOException {
		List<String> command = new ArrayList<>();
		command.add(executable.toString());
		command.addAll(args);
		if (WindowsNative.available()) {
			WindowsNative.Launched launched = WindowsNative.launch(quoteWindows(command), executable.getParent(), bound);
			return new BrowserProcess(launched.process(), null, launched.job());
		}
		boolean wrapped = bound && Os.current() != Os.WINDOWS;
		if (wrapped) {
			command.addAll(0, List.of("/bin/sh", "-c", UNIX_WATCHDOG, "doomscroll-watchdog"));
		}
		ProcessBuilder builder = new ProcessBuilder(command)
				.directory(executable.getParent() == null ? null : executable.getParent().toFile())
				.redirectError(ProcessBuilder.Redirect.DISCARD);
		// Game launchers preload libraries that do not belong into a browser.
		builder.environment().remove("LD_PRELOAD");
		builder.environment().remove("LD_LIBRARY_PATH");
		if (!wrapped) {
			builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
			Process process = builder.start();
			process.getOutputStream().close();
			return new BrowserProcess(process.toHandle(), null, null);
		}
		Process watchdog = builder.start();
		try {
			BufferedReader reader = new BufferedReader(new InputStreamReader(watchdog.getInputStream(), StandardCharsets.UTF_8));
			String line = reader.readLine();
			long pid = Long.parseLong(line == null ? "" : line.trim());
			return new BrowserProcess(ProcessHandle.of(pid).orElse(null), watchdog, null);
		} catch (IOException | NumberFormatException e) {
			watchdog.destroyForcibly();
			throw new IOException("The browser could not be started", e);
		}
	}

	ProcessHandle handle() {
		return handle;
	}

	/** The process that was started is running. */
	boolean mainAlive() {
		return handle != null && handle.isAlive();
	}

	/** Any process of the tree is running. */
	boolean treeAlive() {
		return job != null && job.activeProcesses() > 0 || mainAlive() || watchdog != null && watchdog.isAlive();
	}

	boolean awaitExit(long timeoutMs) throws InterruptedException {
		return await(() -> !treeAlive(), timeoutMs);
	}

	static void awaitExit(ProcessHandle process, long timeoutMs) throws InterruptedException {
		await(() -> !process.isAlive(), timeoutMs);
	}

	/** Hard stop of the whole tree. */
	void kill() {
		if (job != null && job.assigned()) {
			job.terminate();
		} else {
			List<ProcessHandle> children = descendants(handle);
			if (mainAlive()) {
				handle.destroyForcibly();
			}
			children.forEach(ProcessHandle::destroyForcibly);
		}
		release();
	}

	/**
	 * Children of a running process. The system only records parent ids, so once the parent is gone its id can belong
	 * to anything and nothing may be concluded from it.
	 */
	static List<ProcessHandle> descendants(ProcessHandle parent) {
		if (parent == null || !parent.isAlive()) {
			return List.of();
		}
		List<ProcessHandle> children = parent.descendants().toList();
		return parent.isAlive() ? children : List.of();
	}

	/** Releases system handles. For a headless tree this also ends whatever is left of it. */
	void release() {
		if (job != null) {
			job.close();
		}
		if (watchdog != null) {
			try {
				watchdog.getOutputStream().close();
			} catch (IOException ignored) {
			}
		}
	}

	/** Waits for the DevTools endpoint; null when the browser went away or time is up. */
	Endpoint awaitEndpoint(Path profile, long timeoutMs, BooleanSupplier cancelled) throws InterruptedException {
		Path file = profile.resolve("DevToolsActivePort");
		Endpoint[] endpoint = new Endpoint[1];
		await(() -> {
			endpoint[0] = readEndpoint(file);
			return endpoint[0] != null || !treeAlive() || cancelled.getAsBoolean();
		}, timeoutMs);
		return endpoint[0];
	}

	static Endpoint readEndpoint(Path file) {
		try {
			if (!Files.isRegularFile(file) || Files.size(file) > 4096) {
				return null;
			}
			return parseEndpoint(Files.readString(file));
		} catch (IOException e) {
			return null;
		}
	}

	static Endpoint parseEndpoint(String text) {
		String[] lines = text.split("\\R");
		if (lines.length < 2 || !lines[1].matches("/devtools/browser/[\\w-]+")) {
			return null;
		}
		try {
			int port = Integer.parseInt(lines[0].trim());
			return port > 0 && port < 65536 ? new Endpoint(port, lines[1]) : null;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static boolean await(BooleanSupplier condition, long timeoutMs) throws InterruptedException {
		long end = System.nanoTime() + timeoutMs * 1_000_000L;
		while (!condition.getAsBoolean()) {
			if (System.nanoTime() - end > 0) {
				return false;
			}
			Thread.sleep(25);
		}
		return true;
	}

	/** Builds a command line that CommandLineToArgvW splits back into exactly these arguments. */
	static String quoteWindows(List<String> command) {
		StringBuilder result = new StringBuilder();
		for (String arg : command) {
			if (!result.isEmpty()) {
				result.append(' ');
			}
			if (!arg.isEmpty() && arg.chars().noneMatch(c -> c == ' ' || c == '\t' || c == '"')) {
				result.append(arg);
				continue;
			}
			result.append('"');
			int slashes = 0;
			for (char c : arg.toCharArray()) {
				if (c == '\\') {
					slashes++;
				} else if (c == '"') {
					result.append("\\".repeat(slashes * 2 + 1)).append('"');
					slashes = 0;
				} else {
					result.append("\\".repeat(slashes)).append(c);
					slashes = 0;
				}
			}
			result.append("\\".repeat(slashes * 2)).append('"');
		}
		return result.toString();
	}
}
