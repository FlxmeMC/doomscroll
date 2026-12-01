package dev.doomscrolling.platform;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformTests {

	/** Ticks at which the key fires while held from tick 0, with a click for every key repeat. */
	private static List<Integer> hold(KeyPress key, int ticks, int firstRepeat) {
		List<Integer> fired = new ArrayList<>();
		for (int i = 0; i < ticks; i++) {
			if (key.fires(i == 0 || i >= firstRepeat, true)) {
				fired.add(i);
			}
		}
		return fired;
	}

	@Test
	void heldKeyFiresOnce() {
		KeyPress key = new KeyPress(false);
		assertEquals(List.of(0), hold(key, 100, 5));
		assertFalse(key.fires(true, false), "repeats still queued on release");
		assertFalse(key.fires(false, false));
		assertTrue(key.fires(true, true));
	}

	@Test
	void everyTapFires() {
		KeyPress key = new KeyPress(false);
		for (int i = 0; i < 3; i++) {
			assertTrue(key.fires(true, false), "pressed and released within one tick");
		}
		assertFalse(key.fires(false, false));
	}

	@Test
	void repeatingKeyKeepsItsOwnPace() {
		KeyPress key = new KeyPress(true);
		assertEquals(List.of(0, 6, 9, 12), hold(key, 14, 5));
		assertFalse(key.fires(true, false), "no extra step on release");
		assertEquals(List.of(0, 6), hold(key, 8, 100));
	}

	@Test
	void keyHeldWhileAScreenClosesNeedsARelease() {
		for (boolean repeats : new boolean[] {false, true}) {
			KeyPress key = new KeyPress(repeats);
			key.block();
			for (int i = 0; i < 30; i++) {
				assertFalse(key.fires(i > 5, true));
			}
			assertFalse(key.fires(false, false));
			assertTrue(key.fires(true, true));
		}
		KeyPress untouched = new KeyPress(true);
		for (int i = 0; i < 30; i++) {
			assertFalse(untouched.fires(false, true), "held without a press");
		}
	}

	@Test
	void guardContainsFailuresAndPausesABrokenHook() {
		int[] calls = new int[2];
		HookGuard guard = new HookGuard("test", () -> {
			calls[1]++;
			throw new IllegalStateException("recovery");
		});
		for (int i = 0; i < 50; i++) {
			assertFalse(guard.run(() -> {
				calls[0]++;
				throw new NoSuchMethodError("changed in a hotfix");
			}));
		}
		assertEquals(HookGuard.MAX_FAILURES, calls[0]);
		assertEquals(HookGuard.MAX_FAILURES, calls[1]);
	}

	@Test
	void guardKeepsGoingAfterSingleFailures() {
		HookGuard guard = new HookGuard("test");
		for (int i = 0; i < 20; i++) {
			assertTrue(guard.call(() -> {
				throw new IllegalArgumentException();
			}, true));
			assertTrue(guard.run(() -> { }));
		}
		assertThrows(OutOfMemoryError.class, () -> guard.run(() -> {
			throw new OutOfMemoryError("not ours to hide");
		}));
	}
}
