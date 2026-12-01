package dev.doomscrolling.platform;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.BooleanSupplier;

/** Keeps errors of one hook away from the game. A hook that keeps failing is skipped for a while. */
final class HookGuard {

	static final int MAX_FAILURES = 5;

	private static final Logger LOGGER = LoggerFactory.getLogger("doomscrolling");
	private static final long PAUSE_NANOS = 5_000_000_000L;
	private static final long LOG_INTERVAL_NANOS = 30_000_000_000L;

	private final String name;
	private final Runnable recovery;
	private int failures;
	private long lastFailure;
	private boolean logged;
	private long lastLog;

	/** recovery runs after every failure. */
	HookGuard(String name, Runnable recovery) {
		this.name = name;
		this.recovery = recovery;
	}

	HookGuard(String name) {
		this(name, () -> { });
	}

	/** False when the hook failed or was skipped. */
	boolean run(Runnable hook) {
		return call(() -> {
			hook.run();
			return true;
		}, false);
	}

	boolean call(BooleanSupplier hook, boolean fallback) {
		if (failures >= MAX_FAILURES && System.nanoTime() - lastFailure < PAUSE_NANOS) {
			return fallback;
		}
		try {
			boolean result = hook.getAsBoolean();
			failures = 0;
			return result;
		} catch (Exception | LinkageError | AssertionError | StackOverflowError e) {
			failed(e);
			return fallback;
		}
	}

	private void failed(Throwable problem) {
		failures++;
		lastFailure = System.nanoTime();
		try {
			recovery.run();
		} catch (Exception | LinkageError | AssertionError | StackOverflowError e) {
			problem.addSuppressed(e);
		}
		if (!logged || lastFailure - lastLog > LOG_INTERVAL_NANOS) {
			logged = true;
			lastLog = lastFailure;
			LOGGER.error("[Doomscroll] The {} hook failed", name, problem);
		}
	}
}
