package dev.doomscrolling.browser;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class UserPauseTests {

	private final UserPause pause = new UserPause();

	@Test
	void aPageThatForgotThePauseIsPausedAgain() {
		pause.set(true, 1_000L, 450L);
		assertTrue(pause.holds(1_449L));
		assertFalse(pause.shouldPause(false, 1_200L), "the report may be older than the pause");
		assertTrue(pause.shouldPause(false, 5_000L));
		assertFalse(pause.shouldPause(false, 5_200L), "one request at a time");
		assertTrue(pause.shouldPause(false, 5_500L), "the page may forget it again with its first video");
		assertTrue(pause.paused());
	}

	@Test
	void aPageMayPlayUnlessTheUserPausedIt() {
		assertFalse(pause.shouldPause(false, 1_000L));
		pause.set(true, 1_000L, 450L);
		pause.set(false, 2_000L, 450L);
		assertFalse(pause.shouldPause(false, 9_000L));
		pause.set(true, 10_000L, 450L);
		pause.clear();
		assertFalse(pause.holds(10_100L));
		assertFalse(pause.shouldPause(false, 10_100L));
	}

	@Test
	void nothingPlaysWhileAsleep() {
		assertTrue(pause.shouldPause(true, 0L));
		pause.set(false, 1_000L, 450L);
		assertTrue(pause.shouldPause(true, 1_100L));
		assertFalse(pause.paused(), "sleep is not a pause of the user");
	}
}
