package dev.doomscrolling.web;

import java.util.Locale;

enum Os {
	WINDOWS,
	MAC,
	LINUX;

	private static final Os CURRENT = detect(System.getProperty("os.name", ""));

	static Os current() {
		return CURRENT;
	}

	static Os detect(String osName) {
		String name = osName.toLowerCase(Locale.ROOT);
		if (name.startsWith("windows")) {
			return WINDOWS;
		}
		return name.contains("mac") || name.contains("darwin") ? MAC : LINUX;
	}

	static boolean arm64() {
		String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
		return arch.equals("aarch64") || arch.equals("arm64");
	}
}
