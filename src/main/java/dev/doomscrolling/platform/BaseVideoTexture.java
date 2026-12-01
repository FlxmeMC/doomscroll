package dev.doomscrolling.platform;

import dev.doomscrolling.DoomscrollingClient;
import dev.doomscrolling.web.FrameSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;

abstract class BaseVideoTexture implements VideoTexture {

	private static final Logger LOGGER = LoggerFactory.getLogger(DoomscrollingClient.MOD_ID);
	private static final int MAX_SIZE = 4096;
	private static final int MAX_FAILURES = 30;

	private final Object id;
	private final FrameSource.FrameSink sink = this::accept;

	private FrameSource pending;
	private FrameSource lastSource;
	private long lastSequence;
	private int width;
	private int height;
	private boolean ready;
	private boolean closed;
	private int failures;

	BaseVideoTexture(Object id) {
		this.id = id;
	}

	/** Uploads a whole frame. Called with the source locked, so it must not block. */
	protected abstract void upload(ByteBuffer rgba, int width, int height);

	protected abstract void beginUpdate();

	protected abstract void release();

	protected abstract boolean onRenderThread();

	@Override
	public final Object id() {
		return id;
	}

	@Override
	public final boolean ready() {
		return ready && !closed;
	}

	@Override
	public final void update(FrameSource source) {
		if (closed || source == null || failures >= MAX_FAILURES || !onRenderThread()) return;
		beginUpdate();
		long sequence = source.sequence();
		if (sequence <= 0L || (source == lastSource && sequence == lastSequence)) return;
		pending = source;
		try {
			source.copyLatest(sink);
		} finally {
			pending = null;
		}
	}

	private void accept(ByteBuffer rgba, int w, int h, long sequence) {
		FrameSource source = pending;
		if (source == lastSource && sequence == lastSequence) return;
		if (w <= 0 || h <= 0 || w > MAX_SIZE || h > MAX_SIZE || rgba.remaining() < w * h * 4) return;
		boolean describe = source != lastSource || w != width || h != height;
		lastSource = source;
		lastSequence = sequence;
		try {
			upload(rgba.duplicate(), w, h);
		} catch (RuntimeException | LinkageError e) {
			if (failures++ == 0) {
				LOGGER.warn("Could not upload a video frame ({}x{})", w, h, e);
			}
			return;
		}
		failures = 0;
		width = w;
		height = h;
		ready = true;
		if (describe) {
			TextureRegistry.putFrames(id, w, h, source);
		}
	}

	@Override
	public final void close() {
		if (closed) return;
		closed = true;
		ready = false;
		lastSource = null;
		TextureRegistry.remove(id);
		release();
	}
}
