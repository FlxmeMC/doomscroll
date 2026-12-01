package dev.doomscrolling.web;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;

/** Parsing of DevTools messages, with a fast path that never turns image data into a String. */
final class CdpMessages {

	private static final byte[] FRAME_PREFIX = "{\"method\":\"Page.screencastFrame\"".getBytes(StandardCharsets.US_ASCII);
	private static final byte[] REPLY_PREFIX = "{\"id\":".getBytes(StandardCharsets.US_ASCII);
	private static final byte[] CONSOLE_PREFIX = "{\"method\":\"Runtime.consoleAPICalled\"".getBytes(StandardCharsets.US_ASCII);
	private static final byte[] EXCEPTION_PREFIX = "{\"method\":\"Runtime.exceptionThrown\"".getBytes(StandardCharsets.US_ASCII);
	private static final byte[] DATA_KEY = "\"data\":\"".getBytes(StandardCharsets.US_ASCII);

	private CdpMessages() {
	}

	/** A screencast frame whose base64 payload stays inside the message buffer. */
	record Frame(String sessionId, long ackId, double timeMs, int dataOffset, int dataLength) {
	}

	static boolean isFrame(byte[] buffer, int length) {
		return startsWith(buffer, length, 0, FRAME_PREFIX);
	}

	/** Returns null when the message is not a well formed frame. */
	static Frame parseFrame(byte[] buffer, int length) {
		if (!isFrame(buffer, length)) {
			return null;
		}
		int data = indexOf(buffer, length, FRAME_PREFIX.length, DATA_KEY);
		if (data < 0) {
			return null;
		}
		int start = data + DATA_KEY.length;
		int end = start;
		while (end < length && buffer[end] != '"') {
			end++;
		}
		if (end >= length) {
			return null;
		}
		String json = new String(buffer, 0, start, StandardCharsets.UTF_8)
				+ new String(buffer, end, length - end, StandardCharsets.UTF_8);
		try {
			JsonObject root = JsonParser.parseString(json).getAsJsonObject();
			JsonObject params = root.getAsJsonObject("params");
			long ackId = params.get("sessionId").getAsLong();
			JsonElement time = object(params, "metadata").get("timestamp");
			double timeMs = time != null ? time.getAsDouble() * 1000.0 : 0.0;
			return new Frame(string(root, "sessionId"), ackId, timeMs, start, end - start);
		} catch (RuntimeException e) {
			return null;
		}
	}

	/** Returns null when the text is not a JSON object. */
	static JsonObject parse(byte[] buffer, int length) {
		try {
			JsonElement element = JsonParser.parseString(new String(buffer, 0, length, StandardCharsets.UTF_8));
			return element.isJsonObject() ? element.getAsJsonObject() : null;
		} catch (RuntimeException | StackOverflowError e) {
			return null;
		}
	}

	/** The id of a reply that starts the usual way, or -1. Needs only the first bytes. */
	static int replyId(byte[] buffer, int length) {
		if (!startsWith(buffer, length, 0, REPLY_PREFIX)) {
			return -1;
		}
		long id = 0;
		int i = REPLY_PREFIX.length;
		for (; i < length && buffer[i] >= '0' && buffer[i] <= '9' && id <= Integer.MAX_VALUE; i++) {
			id = id * 10 + buffer[i] - '0';
		}
		return i == REPLY_PREFIX.length || id > Integer.MAX_VALUE ? -1 : (int) id;
	}

	/** Events nobody listens to, which pages can make large and frequent. */
	static boolean isNoise(byte[] buffer, int length) {
		return startsWith(buffer, length, 0, CONSOLE_PREFIX) || startsWith(buffer, length, 0, EXCEPTION_PREFIX);
	}

	/** -1 when there is no such number. */
	static long number(JsonObject object, String key) {
		JsonElement element = object == null ? null : object.get(key);
		try {
			return element != null && element.isJsonPrimitive() ? element.getAsLong() : -1L;
		} catch (NumberFormatException e) {
			return -1L;
		}
	}

	static String string(JsonObject object, String key) {
		JsonElement element = object == null ? null : object.get(key);
		return element != null && element.isJsonPrimitive() ? element.getAsString() : "";
	}

	static JsonObject object(JsonObject object, String key) {
		JsonElement element = object == null ? null : object.get(key);
		return element != null && element.isJsonObject() ? element.getAsJsonObject() : new JsonObject();
	}

	private static int indexOf(byte[] buffer, int length, int from, byte[] needle) {
		for (int i = from; i <= length - needle.length; i++) {
			if (startsWith(buffer, length, i, needle)) {
				return i;
			}
		}
		return -1;
	}

	private static boolean startsWith(byte[] buffer, int length, int at, byte[] needle) {
		if (length - at < needle.length) {
			return false;
		}
		for (int i = 0; i < needle.length; i++) {
			if (buffer[at + i] != needle[i]) {
				return false;
			}
		}
		return true;
	}
}
