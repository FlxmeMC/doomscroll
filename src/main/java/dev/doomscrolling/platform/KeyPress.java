package dev.doomscrolling.platform;

/**
 * Turns the clicks and the held state of one key into actions, once per client tick. The game also reports
 * a click for every key repeat of the operating system, so a held key only counts as pressed once.
 */
final class KeyPress {

	private static final int REPEAT_DELAY_TICKS = 6;
	private static final int REPEAT_INTERVAL_TICKS = 3;

	private final boolean repeats;
	private boolean held;
	private int heldTicks = -1;

	/** repeats: a held key keeps firing at a steady pace. */
	KeyPress(boolean repeats) {
		this.repeats = repeats;
	}

	/** True when the action should run now. clicked: there were clicks since the last call. */
	boolean fires(boolean clicked, boolean down) {
		boolean pressed = clicked && !held;
		held = down;
		if (pressed) {
			heldTicks = 0;
			return true;
		}
		if (!down || heldTicks < 0) {
			heldTicks = -1;
			return false;
		}
		heldTicks++;
		return repeats && heldTicks >= REPEAT_DELAY_TICKS && (heldTicks - REPEAT_DELAY_TICKS) % REPEAT_INTERVAL_TICKS == 0;
	}

	/** Ignores the key until it has been released. */
	void block() {
		held = true;
		heldTicks = -1;
	}
}
