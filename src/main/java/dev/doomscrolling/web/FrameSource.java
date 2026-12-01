package dev.doomscrolling.web;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Double buffered RGBA frames. The newest frame wins, buffers are reused while the size is stable. */
public final class FrameSource {

	static final int MAX_SIDE = 8192;
	/** Pages that never report the switch must not keep an old picture for longer. */
	private static final long MAX_WAIT_NANOS = 1_500_000_000L;
	/** A page that reported the switch and draws nothing afterwards is already showing the new video. */
	private static final long STILL_PAGE_NANOS = 350_000_000L;

	@FunctionalInterface
	public interface FrameSink {
		void accept(ByteBuffer rgba, int w, int h, long sequence);
	}

	/** Writes exactly w * h * 4 bytes of RGBA starting at position 0. */
	@FunctionalInterface
	interface Fill {
		void fill(ByteBuffer target);
	}

	private final Object writeLock = new Object();
	private final Object frontLock = new Object();
	private ByteBuffer front;
	private ByteBuffer back;
	/** The buffer the transition shows as well, so it must not be written to. */
	private ByteBuffer held;
	private ByteBuffer spare;
	private double nextTimeMs;
	private double frameTimeMs;
	private Transition transition;
	private FrameSource outgoing;
	private volatile int width;
	private volatile int height;
	private volatile long sequence;

	public FrameSource() {
	}

	/**
	 * The page is about to switch to another video. Until the browser has drawn that one, frames may still show the
	 * old video, which stays available as its own source.
	 */
	public static final class Transition {
		private final int direction;
		private final long startedNanos = System.nanoTime();
		private final FrameSource outgoing;
		private volatile double switchedMs = Double.MAX_VALUE;
		private volatile long switchedNanos;
		private volatile boolean arrived;

		private Transition(int direction, FrameSource outgoing) {
			this.direction = direction;
			this.outgoing = outgoing;
		}

		/** Above zero: to the next video. */
		public int direction() {
			return direction;
		}

		public long startedNanos() {
			return startedNanos;
		}

		/** The last picture of the old video. */
		public FrameSource outgoing() {
			return outgoing;
		}

		/** True once the newest frame shows the new video. */
		public boolean arrived() {
			if (arrived) {
				return true;
			}
			long now = System.nanoTime();
			return switchedNanos != 0L && now - switchedNanos > STILL_PAGE_NANOS || now - startedNanos > MAX_WAIT_NANOS;
		}
	}

	/** The latest transition, or null. */
	public Transition transition() {
		synchronized (frontLock) {
			return transition;
		}
	}

	/** Keeps the current picture as the old video of a new transition. No pixels are copied. */
	void hold(int direction) {
		synchronized (frontLock) {
			if (front == null) {
				return;
			}
			if (outgoing == null) {
				outgoing = new FrameSource();
			}
			boolean stillOld = transition != null && !transition.arrived();
			if (!stillOld && held != front) {
				if (held != null) {
					spare = held;
				}
				held = front;
				outgoing.show(front, width, height);
			}
			transition = new Transition(direction, outgoing);
		}
	}

	/** Frames the browser drew after that time show the new video. */
	void switched(double timeMs) {
		synchronized (frontLock) {
			if (transition != null && transition.switchedMs == Double.MAX_VALUE) {
				transition.switchedMs = timeMs;
				transition.switchedNanos = System.nanoTime();
				checkArrived();
			}
		}
	}

	private void checkArrived() {
		if (transition != null && frameTimeMs > transition.switchedMs) {
			transition.arrived = true;
		}
	}

	private void show(ByteBuffer buffer, int w, int h) {
		synchronized (frontLock) {
			front = buffer;
			width = w;
			height = h;
			sequence++;
		}
	}

	/** When the browser drew the frame that is published next, in milliseconds since 1970. */
	void nextFrameTime(double timeMs) {
		synchronized (writeLock) {
			nextTimeMs = timeMs;
		}
	}

	public long sequence() {
		return sequence;
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	public boolean copyLatest(FrameSink sink) {
		synchronized (frontLock) {
			if (front == null) {
				return false;
			}
			front.clear();
			sink.accept(front, width, height, sequence);
			return true;
		}
	}

	/** Publishes a frame from any RGBA buffer; used for static content and tests. */
	public void publish(ByteBuffer rgba, int w, int h) {
		ByteBuffer source = rgba.duplicate();
		source.limit(source.position() + Math.multiplyExact(Math.multiplyExact(w, h), 4));
		publish(w, h, target -> target.put(source));
	}

	void publish(int w, int h, Fill fill) {
		if (w <= 0 || h <= 0 || w > MAX_SIDE || h > MAX_SIDE) {
			throw new IllegalArgumentException("Bad frame size " + w + "x" + h);
		}
		synchronized (writeLock) {
			int bytes = w * h * 4;
			if (back == null || back.capacity() != bytes) {
				back = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
			}
			back.clear();
			fill.fill(back);
			synchronized (frontLock) {
				ByteBuffer previous = front;
				front = back;
				if (previous != null && previous == held) {
					back = spare;
					spare = null;
				} else {
					back = previous;
				}
				frameTimeMs = nextTimeMs;
				checkArrived();
				width = w;
				height = h;
				sequence++;
			}
		}
	}
}
