package dev.doomscrolling.overlay;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.win32.StdCallLibrary;

/** The few Win32 calls the overlay needs. No Java callbacks on purpose, so native code never calls back into the JVM. */
final class Win32 {

	interface User32 extends StdCallLibrary {
		short RegisterClassExW(Pointer wndClass);

		Pointer CreateWindowExW(int exStyle, WString className, WString title, int style, int x, int y, int w, int h,
				Pointer parent, Pointer menu, Pointer instance, Pointer param);

		boolean DestroyWindow(Pointer hwnd);

		boolean ShowWindow(Pointer hwnd, int command);

		boolean SetWindowPos(Pointer hwnd, Pointer after, int x, int y, int w, int h, int flags);

		boolean UpdateLayeredWindow(Pointer hwnd, Pointer dstDc, Pointer dst, Pointer size, Pointer srcDc, Pointer src,
				int colorKey, Pointer blend, int flags);

		boolean SetWindowDisplayAffinity(Pointer hwnd, int affinity);

		boolean GetWindowDisplayAffinity(Pointer hwnd, Pointer affinity);

		boolean PeekMessageW(Pointer message, Pointer hwnd, int min, int max, int remove);

		boolean TranslateMessage(Pointer message);

		Pointer DispatchMessageW(Pointer message);

		Pointer FindWindowExW(Pointer parent, Pointer after, WString className, WString title);

		int GetWindowThreadProcessId(Pointer hwnd, Pointer processId);

		int GetClassNameW(Pointer hwnd, Pointer buffer, int max);

		Pointer GetWindow(Pointer hwnd, int command);

		boolean IsWindow(Pointer hwnd);

		boolean IsWindowVisible(Pointer hwnd);

		boolean IsIconic(Pointer hwnd);

		Pointer GetForegroundWindow();

		boolean GetClientRect(Pointer hwnd, Pointer rect);

		boolean ClientToScreen(Pointer hwnd, Pointer point);

		Pointer SetThreadDpiAwarenessContext(Pointer context);
	}

	interface Gdi32 extends StdCallLibrary {
		Pointer CreateCompatibleDC(Pointer dc);

		boolean DeleteDC(Pointer dc);

		Pointer CreateDIBSection(Pointer dc, Pointer info, int usage, Pointer bits, Pointer section, int offset);

		Pointer SelectObject(Pointer dc, Pointer object);

		boolean DeleteObject(Pointer object);

		boolean GdiFlush();
	}

	interface Kernel32 extends StdCallLibrary {
		Pointer GetModuleHandleW(WString name);

		int GetCurrentProcessId();
	}

	interface Ntdll extends StdCallLibrary {
		int RtlGetVersion(Pointer info);
	}

	/** TOPMOST | TRANSPARENT | TOOLWINDOW | LAYERED | NOACTIVATE */
	static final int EX_STYLE = 0x8 | 0x20 | 0x80 | 0x80000 | 0x08000000;
	static final int WS_POPUP = 0x80000000;
	static final int SW_HIDE = 0;
	static final int SW_SHOWNOACTIVATE = 4;
	static final Pointer HWND_TOPMOST = new Pointer(-1L);
	static final int SWP_NOSIZE = 0x1;
	static final int SWP_NOMOVE = 0x2;
	static final int SWP_NOZORDER = 0x4;
	static final int SWP_NOACTIVATE = 0x10;
	static final int SWP_NOOWNERZORDER = 0x200;
	static final int SWP_NOSENDCHANGING = 0x400;
	static final int ULW_ALPHA = 2;
	static final int GW_HWNDPREV = 3;

	private static final int MIN_BUILD = 19041;
	private static final int ERROR_CLASS_ALREADY_EXISTS = 1410;

	static final User32 USER = Native.load("user32", User32.class);
	static final Gdi32 GDI = Native.load("gdi32", Gdi32.class);
	static final Kernel32 KERNEL = Native.load("kernel32", Kernel32.class);

	private static final WString CLASS_NAME = new WString("DoomscrollPanel");
	/** Only its address is stored in the native struct, so it has to stay reachable from here. */
	private static final Memory CLASS_NAME_BUFFER = new Memory(64);
	private static boolean registered;

	private Win32() {
	}

	/** Excluding a window from capture needs Windows 10 2004. */
	static boolean supported() {
		if (Native.POINTER_SIZE != 8) {
			return false;
		}
		Memory info = new Memory(284);
		info.clear();
		info.setInt(0, 284);
		if (Native.load("ntdll", Ntdll.class).RtlGetVersion(info) != 0) {
			return false;
		}
		int major = info.getInt(4);
		return major > 10 || major == 10 && info.getInt(12) >= MIN_BUILD;
	}

	/** The window procedure is DefWindowProcW itself, so the class can stay registered for the life of the process. */
	static synchronized Pointer createWindow() {
		Pointer instance = KERNEL.GetModuleHandleW(null);
		if (!registered) {
			CLASS_NAME_BUFFER.setWideString(0, CLASS_NAME.toString());
			Memory wc = new Memory(80);
			wc.clear();
			wc.setInt(0, 80);
			wc.setPointer(8, NativeLibrary.getInstance("user32").getFunction("DefWindowProcW"));
			wc.setPointer(24, instance);
			wc.setPointer(64, CLASS_NAME_BUFFER);
			if (USER.RegisterClassExW(wc) == 0 && Native.getLastError() != ERROR_CLASS_ALREADY_EXISTS) {
				throw new IllegalStateException("RegisterClassEx failed, error " + Native.getLastError());
			}
			registered = true;
		}
		Pointer hwnd = USER.CreateWindowExW(EX_STYLE, CLASS_NAME, new WString(""), WS_POPUP, 0, 0, 1, 1,
				null, null, instance, null);
		if (hwnd == null) {
			throw new IllegalStateException("CreateWindowEx failed, error " + Native.getLastError());
		}
		return hwnd;
	}
}
