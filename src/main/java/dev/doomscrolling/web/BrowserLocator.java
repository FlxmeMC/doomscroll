package dev.doomscrolling.web;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/** Finds an installed Chromium family browser. */
final class BrowserLocator {

	/** In order of preference. */
	enum Kind {
		CHROME("Google Chrome", "chrome.exe",
				new String[]{"Google/Chrome/Application/chrome.exe"},
				"Google Chrome", new String[]{"google-chrome-stable", "google-chrome"}),
		EDGE("Microsoft Edge", "msedge.exe",
				new String[]{"Microsoft/Edge/Application/msedge.exe"},
				"Microsoft Edge", new String[]{"microsoft-edge-stable", "microsoft-edge"}),
		DOWNLOADED("Chrome for Testing", null, new String[0], null, new String[0]),
		BRAVE("Brave", "brave.exe",
				new String[]{"BraveSoftware/Brave-Browser/Application/brave.exe"},
				"Brave Browser", new String[]{"brave-browser-stable", "brave-browser", "brave"}),
		VIVALDI("Vivaldi", "vivaldi.exe",
				new String[]{"Vivaldi/Application/vivaldi.exe"},
				"Vivaldi", new String[]{"vivaldi-stable", "vivaldi"}),
		CHROMIUM("Chromium", "chromium.exe",
				new String[]{"Chromium/Application/chrome.exe"},
				"Chromium", new String[]{"chromium", "chromium-browser"}),
		THORIUM("Thorium", "thorium.exe",
				new String[]{"Thorium/Application/thorium.exe"},
				"Thorium", new String[]{"thorium-browser", "thorium"}),
		OPERA("Opera", "opera.exe",
				new String[]{"Programs/Opera/opera.exe", "Programs/Opera GX/opera.exe", "Opera/opera.exe", "Opera GX/opera.exe"},
				"Opera", new String[]{"opera-stable", "opera"}),
		CUSTOM("Custom browser", null, new String[0], null, new String[0]);

		final String label;
		final String appPathsKey;
		final String[] windowsPaths;
		final String macApp;
		final String[] unixNames;

		Kind(String label, String appPathsKey, String[] windowsPaths, String macApp, String[] unixNames) {
			this.label = label;
			this.appPathsKey = appPathsKey;
			this.windowsPaths = windowsPaths;
			this.macApp = macApp;
			this.unixNames = unixNames;
		}
	}

	record Browser(Kind kind, Path path) {
	}

	private final Os os;
	private final Map<String, String> env;
	private final Path home;
	private final Function<String, String> appPaths;
	private final Predicate<Path> executable;
	private final Path downloaded;

	BrowserLocator(Os os, Map<String, String> env, Path home, Function<String, String> appPaths,
			Predicate<Path> executable, Path downloaded) {
		this.os = os;
		this.env = env;
		this.home = home;
		this.appPaths = appPaths;
		this.executable = executable;
		this.downloaded = downloaded;
	}

	/** The downloaded browser may be null. */
	static BrowserLocator system(Path downloaded) {
		Os os = Os.current();
		return new BrowserLocator(os, System.getenv(), Path.of(System.getProperty("user.home", ".")),
				key -> os == Os.WINDOWS ? WindowsNative.appPath(key) : null,
				path -> Files.isRegularFile(path) && (os == Os.WINDOWS || Files.isExecutable(path)), downloaded);
	}

	/** Resolves a user supplied path: an executable, a macOS app bundle or a folder that contains a known browser. */
	Browser resolveOverride(String override) {
		Path path = path(stripQuotes(override));
		if (path == null) {
			return null;
		}
		if (executable.test(path)) {
			return new Browser(Kind.CUSTOM, path);
		}
		List<Path> inner = new ArrayList<>();
		String name = path.getFileName() == null ? "" : path.getFileName().toString();
		if (name.toLowerCase(Locale.ROOT).endsWith(".app")) {
			inner.add(macBinary(path, name.substring(0, name.length() - 4)));
		}
		for (Kind kind : Kind.values()) {
			for (String windows : kind.windowsPaths) {
				inner.add(path.resolve(windows.substring(windows.lastIndexOf('/') + 1)));
			}
			for (String unix : kind.unixNames) {
				inner.add(path.resolve(unix));
			}
		}
		for (Path candidate : inner) {
			if (executable.test(candidate)) {
				return new Browser(Kind.CUSTOM, candidate);
			}
		}
		return null;
	}

	/** Returns the preferred installed browser or null. */
	Browser find() {
		return find(Set.of());
	}

	/** Same, but passes over executables that are known not to work. */
	Browser find(Set<Path> skip) {
		for (Browser candidate : candidates()) {
			if (!skip.contains(candidate.path()) && executable.test(candidate.path())) {
				return candidate;
			}
		}
		return null;
	}

	List<Browser> candidates() {
		Set<Browser> result = new LinkedHashSet<>();
		for (Kind kind : Kind.values()) {
			if (kind == Kind.DOWNLOADED && downloaded != null) {
				result.add(new Browser(kind, downloaded));
			}
			switch (os) {
				case WINDOWS -> windowsCandidates(kind, result);
				case MAC -> macCandidates(kind, result);
				case LINUX -> linuxCandidates(kind, result);
			}
		}
		return List.copyOf(result);
	}

	private void windowsCandidates(Kind kind, Set<Browser> result) {
		List<Path> roots = new ArrayList<>();
		for (String key : new String[]{"ProgramFiles", "ProgramW6432", "ProgramFiles(x86)", "LOCALAPPDATA"}) {
			Path root = path(env(key));
			if (root != null) {
				roots.add(root);
			}
		}
		if (kind.appPathsKey != null) {
			Path registered = path(stripQuotes(appPaths.apply(kind.appPathsKey)));
			if (registered != null && registered.isAbsolute()) {
				result.add(new Browser(kind, registered));
			}
		}
		for (Path root : roots) {
			for (String relative : kind.windowsPaths) {
				result.add(new Browser(kind, root.resolve(relative)));
			}
		}
	}

	private void macCandidates(Kind kind, Set<Browser> result) {
		if (kind.macApp == null) {
			return;
		}
		for (Path root : new Path[]{Path.of("/Applications"), home.resolve("Applications")}) {
			result.add(new Browser(kind, macBinary(root.resolve(kind.macApp + ".app"), kind.macApp)));
			if (kind == Kind.OPERA) {
				result.add(new Browser(kind, macBinary(root.resolve("Opera GX.app"), "Opera")));
			}
		}
	}

	private void linuxCandidates(Kind kind, Set<Browser> result) {
		List<Path> dirs = new ArrayList<>();
		String pathVariable = env("PATH");
		if (pathVariable != null) {
			for (String entry : pathVariable.split(":")) {
				Path dir = path(entry);
				if (dir != null && dir.isAbsolute()) {
					dirs.add(dir);
				}
			}
		}
		for (String fallback : new String[]{"/usr/bin", "/usr/local/bin", "/opt/google/chrome", "/snap/bin"}) {
			dirs.add(Path.of(fallback));
		}
		for (String name : kind.unixNames) {
			for (Path dir : dirs) {
				result.add(new Browser(kind, dir.resolve(name)));
			}
		}
	}

	private String env(String key) {
		String value = env.get(key);
		if (value == null) {
			for (Map.Entry<String, String> entry : env.entrySet()) {
				if (entry.getKey().equalsIgnoreCase(key)) {
					return entry.getValue();
				}
			}
		}
		return value;
	}

	private static Path macBinary(Path app, String name) {
		return app.resolve("Contents").resolve("MacOS").resolve(name);
	}

	private static String stripQuotes(String value) {
		if (value == null) {
			return null;
		}
		String trimmed = value.trim();
		return trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")
				? trimmed.substring(1, trimmed.length() - 1) : trimmed;
	}

	private static Path path(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		try {
			return Path.of(value.trim());
		} catch (InvalidPathException e) {
			return null;
		}
	}

	/** Snap packages can not write to hidden folders in the home directory. */
	static boolean isSnap(Path executable) {
		if (executable.startsWith("/snap")) {
			return true;
		}
		try {
			return executable.toRealPath().endsWith("snap") || executable.toRealPath().startsWith("/snap");
		} catch (IOException e) {
			return false;
		}
	}
}
