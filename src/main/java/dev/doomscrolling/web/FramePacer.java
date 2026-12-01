package dev.doomscrolling.web;

/**
 * Decides when a screencast frame may be acknowledged. The browser keeps a small window of unacknowledged frames
 * and skips captures while the window is full, so releasing acks at the target rate limits the real frame rate
 * without queueing (every received frame is as fresh as it can be).
 */
final class FramePacer {

	static final int MIN_FPS = 1;
	static final int MAX_FPS = 240;
	/** Acks that may be released early after a stall, so a source running at exactly the limit never falls behind. */
	private static final int BURST = 2;

	private long periodNanos;
	private long next;
	private boolean started;

	FramePacer(int fps) {
		setFrameRate(fps);
	}

	void setFrameRate(int fps) {
		periodNanos = 1_000_000_000L / Math.max(MIN_FPS, Math.min(MAX_FPS, fps));
		started = false;
	}

	long periodNanos() {
		return periodNanos;
	}

	void reset() {
		started = false;
	}

	/** Returns the time at which the frame that arrived at {@code now} may be acknowledged. */
	long ackTime(long now) {
		long earliest = now - BURST * periodNanos;
		long slot = !started || next - earliest < 0 ? earliest : next;
		started = true;
		next = slot + periodNanos;
		return slot - now > 0 ? slot : now;
	}
}
