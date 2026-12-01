package dev.doomscrolling.web;

import javax.imageio.IIOException;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Iterator;

final class ImageIoFrameDecoder implements FrameDecoder {

	private BufferedImage reusable;
	private byte[] row = new byte[0];
	private int[] argb = new int[0];

	@Override
	public void decode(byte[] data, int length, FrameSource target) throws IOException {
		try (MemoryCacheImageInputStream stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(data, 0, length))) {
			Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
			if (!readers.hasNext()) {
				throw new IOException("Undecodable frame");
			}
			ImageReader reader = readers.next();
			try {
				reader.setInput(stream, true, true);
				int w = reader.getWidth(0);
				int h = reader.getHeight(0);
				if (w <= 0 || h <= 0 || w > FrameSource.MAX_SIDE || h > FrameSource.MAX_SIDE) {
					throw new IOException("Bad frame size " + w + "x" + h);
				}
				BufferedImage image = read(reader, w, h);
				reusable = image.getType() == BufferedImage.TYPE_3BYTE_BGR ? image : null;
				target.publish(w, h, buffer -> convert(image, w, h, buffer));
			} finally {
				reader.dispose();
			}
		}
	}

	private BufferedImage read(ImageReader reader, int w, int h) throws IOException {
		if (reusable != null && reusable.getWidth() == w && reusable.getHeight() == h) {
			ImageReadParam param = reader.getDefaultReadParam();
			param.setDestination(reusable);
			try {
				return reader.read(0, param);
			} catch (IllegalArgumentException | IIOException e) {
				reusable = null;
			}
		}
		return reader.read(0);
	}

	private void convert(BufferedImage image, int w, int h, ByteBuffer target) {
		if (row.length != w * 4) {
			row = new byte[w * 4];
			argb = new int[w];
		}
		byte[] bgr = image.getType() == BufferedImage.TYPE_3BYTE_BGR
				? ((DataBufferByte) image.getRaster().getDataBuffer()).getData() : null;
		for (int y = 0; y < h; y++) {
			if (bgr != null) {
				for (int x = 0, in = y * w * 3, out = 0; x < w; x++, in += 3, out += 4) {
					row[out] = bgr[in + 2];
					row[out + 1] = bgr[in + 1];
					row[out + 2] = bgr[in];
					row[out + 3] = (byte) 0xff;
				}
			} else {
				image.getRGB(0, y, w, 1, argb, 0, w);
				for (int x = 0, out = 0; x < w; x++, out += 4) {
					int c = argb[x];
					row[out] = (byte) (c >> 16);
					row[out + 1] = (byte) (c >> 8);
					row[out + 2] = (byte) c;
					row[out + 3] = (byte) 0xff;
				}
			}
			target.put(row);
		}
	}
}
