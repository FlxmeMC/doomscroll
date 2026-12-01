package dev.doomscrolling.web;

import java.util.Arrays;

/** Allocation free base64 decoding from a slice of a byte array. */
final class Base64Bytes {

	private static final byte[] TABLE = new byte[256];

	static {
		Arrays.fill(TABLE, (byte) -1);
		String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
		for (int i = 0; i < alphabet.length(); i++) {
			TABLE[alphabet.charAt(i)] = (byte) i;
		}
	}

	private Base64Bytes() {
	}

	static int maxDecodedLength(int encodedLength) {
		return encodedLength / 4 * 3 + 3;
	}

	/** Decodes into target and returns the decoded length, or -1 on malformed input. */
	static int decode(byte[] src, int offset, int length, byte[] target) {
		int end = offset + length;
		while (end > offset && src[end - 1] == '=') {
			end--;
		}
		int out = 0;
		int i = offset;
		for (int fast = offset + (end - offset) / 4 * 4; i < fast; i += 4) {
			int v = TABLE[src[i] & 0xff] << 18 | TABLE[src[i + 1] & 0xff] << 12
					| TABLE[src[i + 2] & 0xff] << 6 | TABLE[src[i + 3] & 0xff];
			if (v < 0) {
				return -1;
			}
			target[out++] = (byte) (v >> 16);
			target[out++] = (byte) (v >> 8);
			target[out++] = (byte) v;
		}
		int rest = end - i;
		if (rest == 1) {
			return -1;
		}
		if (rest > 1) {
			int v = TABLE[src[i] & 0xff] << 18 | TABLE[src[i + 1] & 0xff] << 12
					| (rest == 3 ? TABLE[src[i + 2] & 0xff] << 6 : 0);
			if (v < 0) {
				return -1;
			}
			target[out++] = (byte) (v >> 16);
			if (rest == 3) {
				target[out++] = (byte) (v >> 8);
			}
		}
		return out;
	}
}
