package dev.doomscrolling.overlay;

import dev.doomscrolling.web.FrameSource;

/** Resolves the texture ids a canvas blits. Unknown ids give null or 0. */
public interface PixelSource {

	/** Row major ARGB, treated as immutable. */
	int[] argb(Object textureId);

	int width(Object id);

	int height(Object id);

	FrameSource frames(Object id);
}
