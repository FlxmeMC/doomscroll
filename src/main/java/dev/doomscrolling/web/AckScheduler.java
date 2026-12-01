package dev.doomscrolling.web;

import java.util.PriorityQueue;

/** Runs short tasks at precise times on one daemon thread. */
final class AckScheduler implements AutoCloseable {

	private record Entry(long due, long order, Runnable task) implements Comparable<Entry> {
		@Override
		public int compareTo(Entry other) {
			long diff = due - other.due;
			return diff != 0 ? Long.signum(diff) : Long.signum(order - other.order);
		}
	}

	private final PriorityQueue<Entry> queue = new PriorityQueue<>();
	private final Thread thread;
	private long orders;
	private boolean closed;

	AckScheduler() {
		thread = DaemonThreads.start("web-pacer", this::run);
	}

	void schedule(long dueNanos, Runnable task) {
		synchronized (queue) {
			if (closed) {
				return;
			}
			Entry entry = new Entry(dueNanos, orders++, task);
			queue.add(entry);
			if (queue.peek() == entry) {
				queue.notify();
			}
		}
	}

	@Override
	public void close() {
		synchronized (queue) {
			closed = true;
			queue.clear();
			queue.notify();
		}
		thread.interrupt();
	}

	private void run() {
		while (true) {
			Runnable task;
			synchronized (queue) {
				if (closed) {
					return;
				}
				Entry head = queue.peek();
				try {
					if (head == null) {
						queue.wait();
						continue;
					}
					long wait = head.due - System.nanoTime();
					if (wait > 0) {
						// HotSpot only uses the 1 ms timer on Windows when the timeout is no multiple of 10.
						long millis = Math.max(1, wait / 1_000_000L);
						queue.wait(millis % 10 == 0 ? millis - 1 : millis);
						continue;
					}
				} catch (InterruptedException e) {
					return;
				}
				task = queue.poll().task;
			}
			try {
				task.run();
			} catch (Throwable e) {
				WebEngine.LOGGER.debug("Pacer task failed", e);
			}
		}
	}
}
