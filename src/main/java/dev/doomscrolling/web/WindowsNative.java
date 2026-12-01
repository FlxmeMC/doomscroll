package dev.doomscrolling.web;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Advapi32Util;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.platform.win32.WinReg;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import com.sun.jna.win32.W32APIOptions;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Windows calls through JNA. Every entry point is safe to call without JNA: the bindings live in a nested class that
 * only loads after the availability check.
 */
final class WindowsNative {

	private static final boolean AVAILABLE = detect();
	private static final int WM_CLOSE = 0x10;

	private WindowsNative() {
	}

	static boolean available() {
		return AVAILABLE;
	}

	private static boolean detect() {
		if (Os.current() != Os.WINDOWS) {
			return false;
		}
		try {
			return Impl.KERNEL != null;
		} catch (Throwable e) {
			WebEngine.LOGGER.warn("JNA is not available, browser clean up is less strict", e);
			return false;
		}
	}

	/** Default value of an App Paths entry, or null. */
	static String appPath(String executable) {
		if (!AVAILABLE) {
			return null;
		}
		String key = "SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\App Paths\\" + executable;
		for (WinReg.HKEY root : new WinReg.HKEY[]{WinReg.HKEY_CURRENT_USER, WinReg.HKEY_LOCAL_MACHINE}) {
			try {
				if (Advapi32Util.registryValueExists(root, key, "")) {
					return Advapi32Util.registryGetStringValue(root, key, "");
				}
			} catch (Throwable ignored) {
			}
		}
		return null;
	}

	/** Full command line of a process of the same user, or null. */
	static String commandLine(long pid) {
		return AVAILABLE ? Impl.commandLine(pid) : null;
	}

	/** True when the process has at least one visible top level window. */
	static boolean hasVisibleWindow(long pid) {
		return AVAILABLE && !Impl.visibleWindows(pid).isEmpty();
	}

	/** Does what the close button does, for every visible window of the process. */
	static void closeWindows(long pid) {
		if (AVAILABLE) {
			for (WinDef.HWND window : Impl.visibleWindows(pid)) {
				User32.INSTANCE.PostMessage(window, WM_CLOSE, null, null);
			}
		}
	}

	/** A process group that can be terminated as a whole. */
	static final class Job implements AutoCloseable {

		private final boolean assigned;
		private WinNT.HANDLE handle;

		private Job(WinNT.HANDLE handle, boolean assigned) {
			this.handle = handle;
			this.assigned = assigned;
		}

		/** The started process and everything it starts belong to the group. */
		boolean assigned() {
			return assigned;
		}

		/** Number of live processes in the group. */
		synchronized int activeProcesses() {
			return handle == null ? 0 : Impl.activeProcesses(handle);
		}

		synchronized void terminate() {
			if (handle != null) {
				Impl.KERNEL.TerminateJobObject(handle, 1);
			}
		}

		@Override
		public synchronized void close() {
			if (handle != null) {
				Kernel32.INSTANCE.CloseHandle(handle);
				handle = null;
			}
		}
	}

	record Launched(ProcessHandle process, Job job) {
	}

	/**
	 * Starts a process inside a new job before its first instruction runs, so no child can escape. With killOnClose
	 * the system ends the whole tree as soon as this JVM is gone, no matter how it ended.
	 */
	static Launched launch(String commandLine, Path workingDirectory, boolean killOnClose) throws IOException {
		return Impl.launch(commandLine, workingDirectory, killOnClose);
	}

	private interface KernelExtra extends StdCallLibrary {
		WinNT.HANDLE CreateJobObjectW(Pointer attributes, Pointer name);

		boolean SetInformationJobObject(WinNT.HANDLE job, int infoClass, Pointer info, int length);

		boolean QueryInformationJobObject(WinNT.HANDLE job, int infoClass, Pointer info, int length, IntByReference returned);

		boolean AssignProcessToJobObject(WinNT.HANDLE job, WinNT.HANDLE process);

		boolean TerminateJobObject(WinNT.HANDLE job, int exitCode);

		int ResumeThread(WinNT.HANDLE thread);
	}

	private interface NtDll extends StdCallLibrary {
		int NtQueryInformationProcess(WinNT.HANDLE process, int infoClass, Pointer info, int length, IntByReference returned);
	}

	private static final class Impl {

		private static final KernelExtra KERNEL = Native.load("kernel32", KernelExtra.class, W32APIOptions.DEFAULT_OPTIONS);
		private static final NtDll NT = Native.load("ntdll", NtDll.class, W32APIOptions.DEFAULT_OPTIONS);

		private static final int CREATE_SUSPENDED = 0x4;
		/** Only matters for console programs, which would otherwise open a terminal. */
		private static final int CREATE_NO_WINDOW = 0x08000000;
		private static final int JOB_BASIC_ACCOUNTING = 1;
		private static final int JOB_EXTENDED_LIMITS = 9;
		private static final int JOB_KILL_ON_CLOSE = 0x2000;
		private static final int JOB_PRIORITY_CLASS = 0x20;
		/** Of PriorityClass in the 64 bit JOBOBJECT_BASIC_LIMIT_INFORMATION. */
		private static final int JOB_PRIORITY_OFFSET = 56;
		private static final int ABOVE_NORMAL_PRIORITY = 0x8000;
		private static final int PROCESS_COMMAND_LINE = 60;

		private static Launched launch(String commandLine, Path directory, boolean killOnClose) throws IOException {
			WinNT.HANDLE job = KERNEL.CreateJobObjectW(null, null);
			if (job == null) {
				throw new IOException("CreateJobObject failed: " + Native.getLastError());
			}
			boolean success = false;
			try {
				if (killOnClose) {
					Memory limits = new Memory(Native.POINTER_SIZE == 8 ? 144 : 112);
					limits.clear();
					// Slightly above normal, so a game that keeps the CPU busy does not make the video stutter.
					boolean prioritized = Native.POINTER_SIZE == 8;
					limits.setInt(16, JOB_KILL_ON_CLOSE | (prioritized ? JOB_PRIORITY_CLASS : 0));
					if (prioritized) {
						limits.setInt(JOB_PRIORITY_OFFSET, ABOVE_NORMAL_PRIORITY);
					}
					if (!KERNEL.SetInformationJobObject(job, JOB_EXTENDED_LIMITS, limits, (int) limits.size())) {
						throw new IOException("SetInformationJobObject failed: " + Native.getLastError());
					}
				}
				WinBase.STARTUPINFO startup = new WinBase.STARTUPINFO();
				WinBase.PROCESS_INFORMATION info = new WinBase.PROCESS_INFORMATION();
				if (!Kernel32.INSTANCE.CreateProcess(null, commandLine, null, null, false,
						new WinDef.DWORD(CREATE_SUSPENDED | CREATE_NO_WINDOW), null,
						directory == null ? null : directory.toString(), startup, info)) {
					throw new IOException("CreateProcess failed: " + Native.getLastError());
				}
				boolean assigned = KERNEL.AssignProcessToJobObject(job, info.hProcess);
				try {
					if (!assigned && killOnClose) {
						int error = Native.getLastError();
						Kernel32.INSTANCE.TerminateProcess(info.hProcess, 1);
						throw new IOException("AssignProcessToJobObject failed: " + error);
					}
					// Looked up while our handle is open, so the id can not have been reused yet.
					ProcessHandle process = ProcessHandle.of(info.dwProcessId.longValue()).orElse(null);
					KERNEL.ResumeThread(info.hThread);
					success = true;
					return new Launched(process, new Job(job, assigned));
				} finally {
					Kernel32.INSTANCE.CloseHandle(info.hThread);
					Kernel32.INSTANCE.CloseHandle(info.hProcess);
				}
			} finally {
				if (!success) {
					Kernel32.INSTANCE.CloseHandle(job);
				}
			}
		}

		private static int activeProcesses(WinNT.HANDLE job) {
			Memory info = new Memory(48);
			info.clear();
			return KERNEL.QueryInformationJobObject(job, JOB_BASIC_ACCOUNTING, info, (int) info.size(), null)
					? info.getInt(40) : 0;
		}

		private static String commandLine(long pid) {
			WinNT.HANDLE process = Kernel32.INSTANCE.OpenProcess(WinNT.PROCESS_QUERY_LIMITED_INFORMATION, false, (int) pid);
			if (process == null) {
				return null;
			}
			try {
				Memory buffer = new Memory(72 * 1024);
				if (NT.NtQueryInformationProcess(process, PROCESS_COMMAND_LINE, buffer, (int) buffer.size(), null) != 0) {
					return null;
				}
				int length = buffer.getShort(0) & 0xffff;
				Pointer text = buffer.getPointer(Native.POINTER_SIZE);
				return text == null ? null : new String(text.getCharArray(0, length / 2));
			} finally {
				Kernel32.INSTANCE.CloseHandle(process);
			}
		}

		private static List<WinDef.HWND> visibleWindows(long pid) {
			List<WinDef.HWND> found = new ArrayList<>();
			User32.INSTANCE.EnumWindows((window, data) -> {
				IntByReference owner = new IntByReference();
				User32.INSTANCE.GetWindowThreadProcessId(window, owner);
				if (owner.getValue() == (int) pid && User32.INSTANCE.IsWindowVisible(window)) {
					found.add(window);
				}
				return true;
			}, null);
			return found;
		}
	}
}
