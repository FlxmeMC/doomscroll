package dev.doomscrolling.web;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

/** Decodes with the stb_image that ships with the game. Reached by method handles so no lwjgl is needed to compile. */
final class StbFrameDecoder implements FrameDecoder {

	private static final MethodHandle LOAD;
	private static final MethodHandle FREE;
	private static final MethodHandle ADDRESS;
	private static final MethodHandle COPY;

	static {
		try {
			Class<?> stb = Class.forName("org.lwjgl.stb.STBImage");
			Class<?> memory = Class.forName("org.lwjgl.system.MemoryUtil");
			MethodHandles.Lookup lookup = MethodHandles.publicLookup();
			LOAD = lookup.findStatic(stb, "nstbi_load_from_memory", MethodType.methodType(
					long.class, long.class, int.class, long.class, long.class, long.class, int.class));
			FREE = lookup.findStatic(stb, "nstbi_image_free", MethodType.methodType(void.class, long.class));
			ADDRESS = lookup.findStatic(memory, "memAddress", MethodType.methodType(long.class, ByteBuffer.class));
			COPY = lookup.findStatic(memory, "memCopy", MethodType.methodType(void.class, long.class, long.class, long.class));
		} catch (ReflectiveOperationException e) {
			throw new ExceptionInInitializerError(e);
		}
	}

	private final ByteBuffer out = ByteBuffer.allocateDirect(12).order(ByteOrder.nativeOrder());
	private final IntBuffer outInts = out.asIntBuffer();
	private final long outAddress;
	private ByteBuffer input = ByteBuffer.allocateDirect(256 * 1024);
	private long inputAddress;
	private long pixels;
	private long bytes;
	private final FrameSource.Fill fill = this::copyPixels;

	StbFrameDecoder() throws Throwable {
		outAddress = (long) ADDRESS.invokeExact(out);
		inputAddress = (long) ADDRESS.invokeExact(input);
	}

	@Override
	public void decode(byte[] data, int length, FrameSource target) throws IOException {
		try {
			if (input.capacity() < length) {
				input = ByteBuffer.allocateDirect(length + length / 2);
				inputAddress = (long) ADDRESS.invokeExact(input);
			}
			input.clear();
			input.put(data, 0, length);
			pixels = (long) LOAD.invokeExact(inputAddress, length, outAddress, outAddress + 4L, outAddress + 8L, 4);
			if (pixels == 0L) {
				throw new IOException("Undecodable frame");
			}
			try {
				int w = outInts.get(0);
				int h = outInts.get(1);
				bytes = (long) w * h * 4L;
				target.publish(w, h, fill);
			} finally {
				FREE.invokeExact(pixels);
				pixels = 0L;
			}
		} catch (IOException | RuntimeException | Error e) {
			throw e;
		} catch (Throwable e) {
			throw new IOException(e);
		}
	}

	private void copyPixels(ByteBuffer target) {
		try {
			target.clear();
			COPY.invokeExact(pixels, (long) ADDRESS.invokeExact(target), bytes);
		} catch (Throwable e) {
			throw new IllegalStateException(e);
		}
	}
}
