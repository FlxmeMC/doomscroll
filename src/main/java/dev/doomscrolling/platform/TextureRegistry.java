package dev.doomscrolling.platform;

import dev.doomscrolling.web.FrameSource;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class TextureRegistry {

	private record Entry(int width, int height, int[] pixels, FrameSource frames) {
	}

	private static final Map<Object, Entry> ENTRIES = new ConcurrentHashMap<>();

	private TextureRegistry() {
	}

	static void putPixels(Object id, int width, int height, int[] argb) {
		ENTRIES.put(id, new Entry(width, height, argb, null));
	}

	static void putFrames(Object id, int width, int height, FrameSource frames) {
		ENTRIES.put(id, new Entry(width, height, null, frames));
	}

	static void remove(Object id) {
		ENTRIES.remove(id);
	}

	static int[] pixels(Object id) {
		Entry entry = find(id);
		return entry != null ? entry.pixels : null;
	}

	static int width(Object id) {
		Entry entry = find(id);
		return entry != null ? entry.width : 0;
	}

	static int height(Object id) {
		Entry entry = find(id);
		return entry != null ? entry.height : 0;
	}

	static FrameSource frames(Object id) {
		Entry entry = find(id);
		return entry != null ? entry.frames : null;
	}

	private static Entry find(Object id) {
		return id != null ? ENTRIES.get(id) : null;
	}
}
