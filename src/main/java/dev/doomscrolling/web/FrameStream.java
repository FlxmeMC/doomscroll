package dev.doomscrolling.web;

import java.util.ArrayDeque;

/**
 * Takes screencast frames from the socket, decodes the newest one on its own thread and paces the acknowledgements.
 */
final class FrameStream {

	static final long IDLE_NANOS = 150_000_000L;
	private static final long RUSH_NANOS = 500_000_000L;
	private static final long AFTER_ACK_NANOS = 120_000_000L;
	private static final long MAX_CHECK_NANOS = 400_000_000L;
	/** That many frames in a row, or unacknowledged ones, and the browser may have skipped a capture. */
	private static final int BURST_THAT_MAY_DROP = 3;
	private static final int OUTSTANDING_THAT_MAY_DROP = 2;

	private final class Ack {
		private final Runnable send;
		private long due;
		private boolean scheduled;
		private boolean done;

		private Ack(Runnable send, long due) {
			this.send = send;
			this.due = due;
		}

		private void fire() {
			synchronized (FrameStream.this) {
				if (done) {
					return;
				}
				done = true;
				outstanding.remove(this);
				lastAck = System.nanoTime();
			}
			send.run();
		}
	}

	private final String name;
	private final AckScheduler scheduler;
	private final FrameSource target;
	private final Runnable onStale;

	private final FramePacer pacer = new FramePacer(30);
	private final ArrayDeque<Ack> outstanding = new ArrayDeque<>();
	private byte[] pendingFrame = new byte[0];
	private int pendingLength;
	private double pendingTimeMs;
	private Ack pendingAck;
	private Thread decoder;
	private boolean closed;
	private long lastFrame = System.nanoTime();
	private long lastAck = lastFrame;
	private int burst;
	private boolean mayHaveDropped;
	private boolean idleCheckScheduled;
	private long rushUntil = lastFrame;

	/** onStale runs without locks when the picture may be behind and needs a fresh screencast start. */
	FrameStream(String name, AckScheduler scheduler, FrameSource target, Runnable onStale) {
		this.name = name;
		this.scheduler = scheduler;
		this.target = target;
		this.onStale = onStale;
	}

	synchronized void setFrameRate(int fps) {
		long before = pacer.periodNanos();
		pacer.setFrameRate(fps);
		if (pacer.periodNanos() < before) {
			// Acks that wait for slots of the slower rate would stall the stream.
			long now = System.nanoTime();
			for (Ack ack : outstanding) {
				ack.due = now;
				if (ack.scheduled) {
					scheduler.schedule(now, ack::fire);
				}
			}
		}
	}

	/** Takes every frame the browser has for a moment, because the next one shows something new. */
	void rush() {
		Ack[] waiting;
		synchronized (this) {
			rushUntil = System.nanoTime() + RUSH_NANOS;
			waiting = outstanding.stream().filter(ack -> ack != pendingAck).toArray(Ack[]::new);
		}
		for (Ack ack : waiting) {
			ack.fire();
		}
	}

	/** The screencast was (re)started, so the browser forgot about frames sent before. */
	synchronized void started(boolean resetPacer) {
		if (resetPacer) {
			pacer.reset();
		}
		for (Ack ack : outstanding) {
			ack.done = true;
		}
		outstanding.clear();
		burst = 0;
		mayHaveDropped = false;
		lastFrame = System.nanoTime();
	}

	/** Frames around a start or a new document get lost now and then, so the next pause is used to check. */
	synchronized void suspect() {
		mayHaveDropped = true;
		scheduleIdleCheck();
	}

	/** Time of the last frame or start. */
	synchronized long lastFrame() {
		return lastFrame;
	}

	/** Copies the payload; runs on the socket thread. */
	synchronized void accept(byte[] buffer, int offset, int length, double timeMs, Runnable ack) {
		if (closed) {
			return;
		}
		long now = System.nanoTime();
		burst = now - lastFrame < IDLE_NANOS ? burst + 1 : 1;
		mayHaveDropped |= burst >= BURST_THAT_MAY_DROP || outstanding.size() >= OUTSTANDING_THAT_MAY_DROP;
		lastFrame = now;
		if (pendingAck != null) {
			schedule(pendingAck);
		}
		if (pendingFrame.length < length) {
			pendingFrame = new byte[length + length / 2];
		}
		System.arraycopy(buffer, offset, pendingFrame, 0, length);
		pendingLength = length;
		pendingTimeMs = timeMs;
		pendingAck = new Ack(ack, rushUntil - now > 0 ? now : pacer.ackTime(now));
		outstanding.add(pendingAck);
		if (decoder == null) {
			decoder = DaemonThreads.start("web-decode-" + name, this::decodeLoop);
		}
		notifyAll();
		scheduleIdleCheck();
	}

	synchronized void close() {
		closed = true;
		outstanding.clear();
		notifyAll();
	}

	private void scheduleIdleCheck() {
		if (!idleCheckScheduled && !closed) {
			idleCheckScheduled = true;
			scheduler.schedule(System.nanoTime() + IDLE_NANOS, this::idleCheck);
		}
	}

	private void schedule(Ack ack) {
		ack.scheduled = true;
		scheduler.schedule(ack.due, ack::fire);
	}

	/**
	 * The browser silently skips captures while its window of unacknowledged frames is full, so the final frame of
	 * a burst can be missing. One screencast restart after the burst brings the picture up to date. The stream only
	 * counts as idle once every ack is out; before that the pacing itself holds frames back.
	 */
	private void idleCheck() {
		synchronized (this) {
			long now = System.nanoTime();
			long due = Math.max(lastFrame + IDLE_NANOS, lastAck + AFTER_ACK_NANOS);
			for (Ack ack : outstanding) {
				due = Math.max(due, Math.max(now, ack.due) + AFTER_ACK_NANOS);
			}
			if (!closed && now - due < 0) {
				// The frame rate, and with it the acks, may change meanwhile.
				scheduler.schedule(Math.min(due, now + MAX_CHECK_NANOS), this::idleCheck);
				return;
			}
			idleCheckScheduled = false;
			if (closed || !mayHaveDropped) {
				return;
			}
			mayHaveDropped = false;
		}
		onStale.run();
	}

	private void decodeLoop() {
		FrameDecoder codec = FrameDecoder.create();
		byte[] encoded = new byte[0];
		byte[] image = new byte[0];
		boolean logged = false;
		while (true) {
			int length;
			double timeMs;
			Ack ack;
			synchronized (this) {
				while (pendingAck == null && !closed) {
					try {
						wait();
					} catch (InterruptedException e) {
						return;
					}
				}
				if (closed) {
					return;
				}
				byte[] swap = pendingFrame;
				pendingFrame = encoded;
				encoded = swap;
				length = pendingLength;
				timeMs = pendingTimeMs;
				ack = pendingAck;
				pendingAck = null;
			}
			try {
				int max = Base64Bytes.maxDecodedLength(length);
				if (image.length < max) {
					image = new byte[max + max / 2];
				}
				int decoded = Base64Bytes.decode(encoded, 0, length, image);
				if (decoded > 0) {
					target.nextFrameTime(timeMs);
					codec.decode(image, decoded, target);
				}
			} catch (Throwable e) {
				if (!logged) {
					logged = true;
					WebEngine.LOGGER.warn("[{}] could not decode a frame", name, e);
				}
			}
			synchronized (this) {
				schedule(ack);
			}
		}
	}
}
