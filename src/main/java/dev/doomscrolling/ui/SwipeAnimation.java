package dev.doomscrolling.ui;

import dev.doomscrolling.web.FrameSource;

/** Slides from one video to the next. Render thread only. */
final class SwipeAnimation {

	static final long DURATION_NANOS = 190_000_000L;
	/** The new picture is usually there after 20 ms, on YouTube after 70; the slide does not wait longer than this. */
	static final long MAX_START_DELAY_NANOS = 90_000_000L;
	/** A switch that happened while nothing was drawn is not shown later. */
	private static final long TOO_OLD_NANOS = 400_000_000L;

	private FrameSource.Transition current;
	private boolean running;
	private boolean started;
	private long startNanos;

	/** Call once per drawn frame, before the newest picture is read. */
	void update(FrameSource.Transition latest, long now) {
		if (latest != current) {
			current = latest;
			started = false;
			running = latest != null && now - latest.startedNanos() < TOO_OLD_NANOS;
		}
		if (!running) {
			return;
		}
		if (!started && (current.arrived() || now - current.startedNanos() >= MAX_START_DELAY_NANOS)) {
			started = true;
			startNanos = now;
		}
		if (started && now - startNanos >= DURATION_NANOS && current.arrived()) {
			running = false;
		}
	}

	boolean running() {
		return running;
	}

	FrameSource outgoing() {
		return current.outgoing();
	}

	/** False while the newest picture still shows the old video. */
	boolean incomingVisible() {
		return current.arrived();
	}

	/** Where the new picture is, in card heights: from 1 (below) or -1 (above) to 0. */
	float incomingOffset(long now) {
		return current.direction() * (1.0f - progress(now));
	}

	float outgoingOffset(long now) {
		return -current.direction() * progress(now);
	}

	private float progress(long now) {
		return started ? ease(Math.min(1.0f, Math.max(0L, now - startNanos) / (float) DURATION_NANOS)) : 0.0f;
	}

	/** Fast start, soft stop. */
	static float ease(float t) {
		float inv = 1.0f - t;
		return 1.0f - inv * inv * inv;
	}
}
