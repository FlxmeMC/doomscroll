package dev.doomscrolling.config;

import java.util.HashMap;
import java.util.Map;

/** Keeps double events of one toggle from flipping it back at once, without affecting any other toggle. */
public final class ToggleGuard {

	private static final long INTERVAL_MS = 160L;

	private final Map<String, Long> lastAllowedMs = new HashMap<>();

	public boolean allow(String toggle, long nowMs) {
		Long last = lastAllowedMs.get(toggle);
		if (last != null && nowMs - last < INTERVAL_MS) {
			return false;
		}
		lastAllowedMs.put(toggle, nowMs);
		return true;
	}
}
