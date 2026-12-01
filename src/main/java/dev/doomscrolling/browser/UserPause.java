package dev.doomscrolling.browser;

/**
 * The pause the user asked for. The page forgets it with its document (crash, reload, engine restart) and with the
 * next video, so this is the one that counts. Written on the render thread, read on engine threads.
 */
final class UserPause {

	private static final long RESEND_MS = 500L;

	private volatile boolean paused;
	private volatile long holdUntilMs;
	private long lastResendMs = -RESEND_MS;

	void set(boolean nowPaused, long now, long holdMs) {
		holdUntilMs = now + holdMs;
		paused = nowPaused;
	}

	void clear() {
		paused = false;
		holdUntilMs = 0L;
	}

	boolean paused() {
		return paused;
	}

	/** The page has not caught up with the last change yet, what it reports may be older. */
	boolean holds(long now) {
		return now < holdUntilMs;
	}

	/** The page reports that it plays: true when it has to be paused (again). */
	synchronized boolean shouldPause(boolean asleep, long now) {
		if (!asleep && (!paused || holds(now)) || now - lastResendMs < RESEND_MS) {
			return false;
		}
		lastResendMs = now;
		return true;
	}
}
