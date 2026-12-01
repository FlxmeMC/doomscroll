package dev.doomscrolling.overlay;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;

import java.nio.ByteOrder;
import java.nio.IntBuffer;

/** The layered window and its bitmap. Every method runs on the overlay thread. */
final class OverlayWindow {

	private static final int BLOCK = 64;
	private static final int MAX_SIDE = 16384;
	private static final int MAX_FAILED_UPDATES = 120;
	private static final int MAX_WINDOWS_ABOVE = 2048;

	private final Memory point = new Memory(8);
	private final Memory size = new Memory(8);
	private final Memory source = new Memory(8);
	private final Memory blend = new Memory(4);
	private final Memory scratch = new Memory(64);
	private final int affinity;

	private Pointer hwnd;
	private Pointer dc;
	private Pointer bitmap;
	private Pointer previousBitmap;
	private IntBuffer bits;
	private int bitsW;
	private int bitsH;
	private boolean visible;
	private int x;
	private int y;
	private int failedUpdates;

	OverlayWindow(int affinity) {
		this.affinity = affinity;
		source.clear();
		blend.setInt(0, 0x01FF0000);
		hwnd = Win32.createWindow();
		if (!Win32.USER.SetWindowDisplayAffinity(hwnd, affinity)) {
			int error = Native.getLastError();
			destroy();
			throw new IllegalStateException("Windows refused to hide the overlay from capture, error " + error);
		}
	}

	boolean alive() {
		return hwnd != null && Win32.USER.IsWindow(hwnd);
	}

	boolean visible() {
		return visible;
	}

	Pointer handle() {
		return hwnd;
	}

	/** Must hold before the window is ever shown. */
	boolean hiddenFromCapture() {
		return Win32.USER.GetWindowDisplayAffinity(hwnd, scratch) && scratch.getInt(0) == affinity;
	}

	/** Grows or shrinks the bitmap in blocks, so animated bounds do not reallocate it. */
	void ensureSize(int w, int h) {
		if (w <= 0 || h <= 0 || w > MAX_SIDE || h > MAX_SIDE) {
			throw new IllegalArgumentException("Bad overlay size " + w + "x" + h);
		}
		boolean fits = bits != null && w <= bitsW && h <= bitsH && bitsW - w < BLOCK * 4 && bitsH - h < BLOCK * 4;
		if (fits) {
			return;
		}
		releaseBitmap();
		if (dc == null) {
			dc = Win32.GDI.CreateCompatibleDC(null);
			if (dc == null) {
				throw new IllegalStateException("CreateCompatibleDC failed");
			}
		}
		int newW = (w + BLOCK - 1) / BLOCK * BLOCK;
		int newH = (h + BLOCK - 1) / BLOCK * BLOCK;
		Memory info = new Memory(44);
		info.clear();
		info.setInt(0, 40);
		info.setInt(4, newW);
		info.setInt(8, -newH);
		info.setShort(12, (short) 1);
		info.setShort(14, (short) 32);
		Memory out = new Memory(8);
		out.clear();
		Pointer created = Win32.GDI.CreateDIBSection(dc, info, 0, out, null, 0);
		Pointer memory = out.getPointer(0);
		if (created == null || memory == null) {
			throw new IllegalStateException("CreateDIBSection failed, error " + Native.getLastError());
		}
		bitmap = created;
		previousBitmap = Win32.GDI.SelectObject(dc, created);
		bitsW = newW;
		bitsH = newH;
		bits = memory.getByteBuffer(0, (long) newW * newH * 4L).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
	}

	/** Pixels are premultiplied ARGB with the given stride. */
	void present(int screenX, int screenY, int w, int h, int[] pixels, int stride) {
		Win32.GDI.GdiFlush();
		for (int row = 0; row < h; row++) {
			bits.put(row * bitsW, pixels, row * stride, w);
		}
		point.setInt(0, screenX);
		point.setInt(4, screenY);
		size.setInt(0, w);
		size.setInt(4, h);
		if (Win32.USER.UpdateLayeredWindow(hwnd, null, point, size, dc, source, 0, blend, Win32.ULW_ALPHA)) {
			failedUpdates = 0;
			x = screenX;
			y = screenY;
		} else if (++failedUpdates >= MAX_FAILED_UPDATES) {
			throw new IllegalStateException("UpdateLayeredWindow failed, error " + Native.getLastError());
		}
	}

	void moveTo(int screenX, int screenY) {
		if (screenX != x || screenY != y) {
			Win32.USER.SetWindowPos(hwnd, null, screenX, screenY, 0, 0,
					Win32.SWP_NOSIZE | Win32.SWP_NOZORDER | Win32.SWP_NOACTIVATE | Win32.SWP_NOSENDCHANGING);
			x = screenX;
			y = screenY;
		}
	}

	void show() {
		if (!visible) {
			Win32.USER.ShowWindow(hwnd, Win32.SW_SHOWNOACTIVATE);
			visible = true;
		}
	}

	void hide() {
		if (visible) {
			Win32.USER.ShowWindow(hwnd, Win32.SW_HIDE);
			visible = false;
		}
	}

	boolean isAbove(Pointer other) {
		Pointer current = other;
		for (int i = 0; current != null && i < MAX_WINDOWS_ABOVE; i++) {
			current = Win32.USER.GetWindow(current, Win32.GW_HWNDPREV);
			if (hwnd.equals(current)) {
				return true;
			}
		}
		return false;
	}

	/** A fullscreen game window is topmost too, so the order has to be restored after focus changes. */
	void raise() {
		Win32.USER.SetWindowPos(hwnd, Win32.HWND_TOPMOST, 0, 0, 0, 0,
				Win32.SWP_NOSIZE | Win32.SWP_NOMOVE | Win32.SWP_NOACTIVATE | Win32.SWP_NOOWNERZORDER | Win32.SWP_NOSENDCHANGING);
	}

	void pump() {
		for (int i = 0; i < 64 && Win32.USER.PeekMessageW(scratch, null, 0, 0, 1); i++) {
			Win32.USER.TranslateMessage(scratch);
			Win32.USER.DispatchMessageW(scratch);
		}
	}

	void destroy() {
		visible = false;
		releaseBitmap();
		if (dc != null) {
			Win32.GDI.DeleteDC(dc);
			dc = null;
		}
		if (hwnd != null) {
			Win32.USER.DestroyWindow(hwnd);
			hwnd = null;
		}
	}

	private void releaseBitmap() {
		bits = null;
		if (bitmap != null) {
			Win32.GDI.GdiFlush();
			Win32.GDI.SelectObject(dc, previousBitmap);
			Win32.GDI.DeleteObject(bitmap);
			bitmap = null;
			previousBitmap = null;
		}
	}
}
