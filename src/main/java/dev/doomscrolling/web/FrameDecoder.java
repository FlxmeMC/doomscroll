package dev.doomscrolling.web;

import java.io.IOException;

/** Decodes one compressed image into a FrameSource. Instances are used by a single thread. */
interface FrameDecoder {

	void decode(byte[] data, int length, FrameSource target) throws IOException;

	static FrameDecoder create() {
		if (!Boolean.getBoolean("doomscrolling.forceImageIo")) {
			try {
				return new StbFrameDecoder();
			} catch (Throwable e) {
				WebEngine.LOGGER.debug("STB is not available, decoding with ImageIO", e);
			}
		}
		return new ImageIoFrameDecoder();
	}
}
