package dev.doomscrolling.overlay;

import com.sun.jna.Memory;
import com.sun.jna.Pointer;

import java.util.Set;

/** Finds and tracks the Minecraft window of this process. Overlay thread only. */
class GameWindow {

	private static final Set<String> GAME_CLASSES = Set.of("GLFW30", "SDL_app");
	private static final int MAX_WINDOWS = 8192;
	private static final long SEARCH_INTERVAL_NANOS = 1_000_000_000L;

	private final Memory buffer = new Memory(512);
	private final int pid;

	private Pointer hwnd;
	private long lastSearch;
	private boolean searched;
	private int x;
	private int y;
	private int width;
	private int height;

	GameWindow(int pid) {
		this.pid = pid;
	}

	Pointer handle() {
		return hwnd;
	}

	int x() {
		return x;
	}

	int y() {
		return y;
	}

	int width() {
		return width;
	}

	int height() {
		return height;
	}

	/** Refreshes the client rectangle. False while the overlay must not be visible. */
	boolean update(Pointer own) {
		Pointer foreground = foreground();
		if (foreground == null) {
			return false;
		}
		if (hwnd == null || !foreground.equals(hwnd)) {
			if (hwnd != null && !Win32.USER.IsWindow(hwnd)) {
				hwnd = null;
				searched = false;
			}
			if (pidOf(foreground) != pid) {
				return false;
			}
			search(own);
			if (!foreground.equals(hwnd)) {
				return false;
			}
		}
		if (Win32.USER.IsIconic(hwnd) || !Win32.USER.IsWindowVisible(hwnd)) {
			return false;
		}
		if (!Win32.USER.GetClientRect(hwnd, buffer)) {
			return false;
		}
		int w = buffer.getInt(8);
		int h = buffer.getInt(12);
		buffer.setLong(0, 0L);
		if (w <= 0 || h <= 0 || !Win32.USER.ClientToScreen(hwnd, buffer)) {
			return false;
		}
		x = buffer.getInt(0);
		y = buffer.getInt(4);
		width = w;
		height = h;
		return true;
	}

	Pointer foreground() {
		return Win32.USER.GetForegroundWindow();
	}

	private void search(Pointer own) {
		long now = System.nanoTime();
		if (searched && now - lastSearch < SEARCH_INTERVAL_NANOS) {
			return;
		}
		searched = true;
		lastSearch = now;
		Pointer best = null;
		boolean bestKnown = false;
		long bestArea = 0L;
		Pointer current = null;
		for (int i = 0; i < MAX_WINDOWS; i++) {
			current = Win32.USER.FindWindowExW(null, current, null, null);
			if (current == null) {
				break;
			}
			if (current.equals(own) || pidOf(current) != pid || !Win32.USER.IsWindowVisible(current)) {
				continue;
			}
			long area = 0L;
			if (Win32.USER.GetClientRect(current, buffer)) {
				area = (long) buffer.getInt(8) * buffer.getInt(12);
			}
			boolean known = GAME_CLASSES.contains(className(current));
			if (best == null || known && !bestKnown || known == bestKnown && area > bestArea) {
				best = current;
				bestKnown = known;
				bestArea = area;
			}
		}
		if (best != null) {
			hwnd = best;
		}
	}

	private String className(Pointer window) {
		int length = Win32.USER.GetClassNameW(window, buffer, 128);
		return length > 0 ? buffer.getWideString(0) : "";
	}

	private int pidOf(Pointer window) {
		buffer.setInt(0, 0);
		Win32.USER.GetWindowThreadProcessId(window, buffer);
		return buffer.getInt(0);
	}
}
