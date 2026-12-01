package dev.doomscrolling.platform;

import dev.doomscrolling.web.FrameSource;

public interface VideoTexture extends AutoCloseable {

	Object id();

	boolean ready();

	/** Render thread only. Uploads the newest frame when its sequence changed since the last call. */
	void update(FrameSource source);

	@Override
	void close();
}
