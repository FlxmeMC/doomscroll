package dev.doomscrolling.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class BrowserLocatorTests {

	private static final Path HOME = Path.of("/home/u");

	private static BrowserLocator locator(Os os, Map<String, String> env, Map<String, String> registry, Set<Path> files, Path downloaded) {
		return new BrowserLocator(os, env, HOME, registry::get, files::contains, downloaded);
	}

	@Test
	void prefersChromeThenEdgeThenTheRest() {
		Map<String, String> env = Map.of("ProgramFiles", "/pf", "LOCALAPPDATA", "/local");
		Path chrome = Path.of("/pf/Google/Chrome/Application/chrome.exe");
		Path edge = Path.of("/pf/Microsoft/Edge/Application/msedge.exe");
		Path brave = Path.of("/local/BraveSoftware/Brave-Browser/Application/brave.exe");
		Path downloaded = Path.of("/data/browser/chrome.exe");
		assertEquals(chrome, locator(Os.WINDOWS, env, Map.of(), Set.of(chrome, edge, brave, downloaded), downloaded).find().path());
		assertEquals(edge, locator(Os.WINDOWS, env, Map.of(), Set.of(edge, brave, downloaded), downloaded).find().path());
		assertEquals(downloaded, locator(Os.WINDOWS, env, Map.of(), Set.of(brave, downloaded), downloaded).find().path());
		assertEquals(brave, locator(Os.WINDOWS, env, Map.of(), Set.of(brave), null).find().path());
		assertNull(locator(Os.WINDOWS, env, Map.of(), Set.of(), downloaded).find());
	}

	@Test
	void passesOverBrowsersThatDoNotWork() {
		Path chrome = Path.of("/pf/Google/Chrome/Application/chrome.exe");
		Path edge = Path.of("/pf/Microsoft/Edge/Application/msedge.exe");
		BrowserLocator locator = locator(Os.WINDOWS, Map.of("ProgramFiles", "/pf"), Map.of(), Set.of(chrome, edge), null);
		assertEquals(edge, locator.find(Set.of(chrome)).path());
		assertNull(locator.find(Set.of(chrome, edge)));
	}

	@Test
	void findsEveryWindowsBrowserAndIgnoresTheCaseOfVariables() {
		Map<String, String> env = Map.of("PROGRAMFILES", "/pf", "ProgramFiles(x86)", "/x86", "LocalAppData", "/local");
		for (String file : List.of(
				"/x86/Microsoft/Edge/Application/msedge.exe",
				"/local/Google/Chrome/Application/chrome.exe",
				"/local/Vivaldi/Application/vivaldi.exe",
				"/local/Chromium/Application/chrome.exe",
				"/local/Thorium/Application/thorium.exe",
				"/local/Programs/Opera/opera.exe",
				"/local/Programs/Opera GX/opera.exe",
				"/pf/BraveSoftware/Brave-Browser/Application/brave.exe")) {
			assertEquals(Path.of(file), locator(Os.WINDOWS, env, Map.of(), Set.of(Path.of(file)), null).find().path());
		}
	}

	@Test
	void registryEntriesMustBeAbsoluteAndMayBeQuoted() {
		Path custom = Path.of(Os.current() == Os.WINDOWS ? "D:\\Apps\\chrome.exe" : "/apps/chrome.exe");
		Map<String, String> registry = Map.of("chrome.exe", "\"" + custom + "\"", "msedge.exe", "relative.exe", "brave.exe", "a\0b");
		BrowserLocator locator = locator(Os.WINDOWS, Map.of(), registry, Set.of(custom, Path.of("relative.exe")), null);
		assertEquals(List.of(custom), locator.candidates().stream().map(BrowserLocator.Browser::path).toList());
		assertEquals(BrowserLocator.Kind.CHROME, locator.find().kind());
	}

	@Test
	void macLooksIntoBothApplicationFolders() {
		Path mine = HOME.resolve("Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge");
		assertEquals(mine, locator(Os.MAC, Map.of(), Map.of(), Set.of(mine), null).find().path());
		Path chrome = Path.of("/Applications/Google Chrome.app/Contents/MacOS/Google Chrome");
		assertEquals(chrome, locator(Os.MAC, Map.of(), Map.of(), Set.of(mine, chrome), null).find().path());
	}

	@Test
	void linuxSearchesThePath() {
		if (Os.current() == Os.WINDOWS) {
			return;
		}
		Path chromium = Path.of("/custom/bin/chromium");
		assertEquals(chromium, locator(Os.LINUX, Map.of("PATH", "relative:/custom/bin::"), Map.of(), Set.of(chromium), null).find().path());
		Path chrome = Path.of("/usr/bin/google-chrome");
		assertEquals(chrome, locator(Os.LINUX, Map.of("PATH", "/custom/bin"), Map.of(), Set.of(chromium, chrome), null).find().path());
	}

	@Test
	void overrideAcceptsExecutablesFoldersAndAppBundles() {
		Path exe = Path.of("/x/my browser/thing.exe");
		Path inFolder = Path.of("/x/Portable/vivaldi.exe");
		Path inBundle = Path.of("/Applications/Arc.app/Contents/MacOS/Arc");
		BrowserLocator locator = locator(Os.MAC, Map.of(), Map.of(), Set.of(exe, inFolder, inBundle), null);
		assertEquals(exe, locator.resolveOverride(" \"" + exe + "\" ").path());
		assertEquals(inFolder, locator.resolveOverride("/x/Portable").path());
		assertEquals(inBundle, locator.resolveOverride("/Applications/Arc.app").path());
		assertNull(locator.resolveOverride("/nothing/here"));
		assertNull(locator.resolveOverride("bad\0path"));
		assertNull(locator.resolveOverride("  "));
	}

	@Test
	void detectsOperatingSystems() {
		assertEquals(Os.WINDOWS, Os.detect("Windows 11"));
		assertEquals(Os.MAC, Os.detect("Mac OS X"));
		assertEquals(Os.MAC, Os.detect("Darwin"));
		assertEquals(Os.LINUX, Os.detect("Linux"));
	}
}
