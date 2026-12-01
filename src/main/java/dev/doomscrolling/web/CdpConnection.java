package dev.doomscrolling.web;

import com.google.gson.JsonObject;

import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One browser websocket with flat sessions. A dedicated reader parses and routes, a dedicated writer serializes and
 * sends, so callers never touch the socket. Frame payloads are handed over straight from the receive buffer.
 */
final class CdpConnection implements AutoCloseable {

	static final long DEFAULT_TIMEOUT_MS = 15_000L;
	static final int MAX_MESSAGE = 64 * 1024 * 1024;
	/** Room for the largest page message, with every character escaped. */
	private static final int MAX_EVENT = WebPage.MAX_MESSAGE_CHARS * 6 + 64 * 1024;
	private static final int PREFIX = 64;
	private static final int KEEP_BUFFER = 4 * 1024 * 1024;
	private static final int MAX_QUEUED = 4096;

	interface Session {
		/** Runs on the reader thread, must be quick. */
		void onEvent(String method, JsonObject params);

		/** Runs on the reader thread; the bytes are only valid during the call. */
		void onFrame(byte[] buffer, int offset, int length, long ackId, double timeMs);

		void onDetached();
	}

	interface Listener {
		void onEvent(String method, JsonObject params);

		void onClosed(String reason);
	}

	static final class CdpException extends IOException {
		CdpException(String message) {
			super(message);
		}
	}

	private record Pending(String method, long deadline, CompletableFuture<JsonObject> future) {
	}

	private static final JsonObject STOP = new JsonObject();

	private final Socket socket;
	private final InputStream in;
	private final OutputStream out;
	private final Listener listener;
	private final AtomicInteger ids = new AtomicInteger();
	private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();
	private final Map<String, Session> sessions = new ConcurrentHashMap<>();
	private final LinkedBlockingQueue<JsonObject> outgoing = new LinkedBlockingQueue<>(MAX_QUEUED);
	private final AtomicBoolean closed = new AtomicBoolean();
	private final byte[] readBuffer = new byte[256 * 1024];
	private int readPos;
	private int readLimit;
	private byte[] message = new byte[256 * 1024];

	private CdpConnection(Socket socket, Listener listener) throws IOException {
		this.socket = socket;
		this.listener = listener;
		this.in = socket.getInputStream();
		this.out = new BufferedOutputStream(socket.getOutputStream(), 64 * 1024);
	}

	static CdpConnection connect(int port, String path, Listener listener) throws IOException {
		Socket socket = new Socket();
		try {
			socket.setTcpNoDelay(true);
			socket.setReceiveBufferSize(1024 * 1024);
			socket.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port), 3000);
			socket.setSoTimeout(10_000);
			CdpConnection connection = new CdpConnection(socket, listener);
			connection.handshake(port, path);
			socket.setSoTimeout(0);
			DaemonThreads.start("web-cdp-read", connection::readLoop);
			DaemonThreads.start("web-cdp-write", connection::writeLoop);
			return connection;
		} catch (IOException | RuntimeException e) {
			socket.close();
			throw e;
		}
	}

	boolean isClosed() {
		return closed.get();
	}

	/** Sends a command. The future completes on the reader thread. */
	CompletableFuture<JsonObject> send(String sessionId, String method, JsonObject params) {
		return send(sessionId, method, params, DEFAULT_TIMEOUT_MS);
	}

	CompletableFuture<JsonObject> send(String sessionId, String method, JsonObject params, long timeoutMs) {
		CompletableFuture<JsonObject> future = new CompletableFuture<>();
		int id = ids.incrementAndGet();
		pending.put(id, new Pending(method, System.nanoTime() + timeoutMs * 1_000_000L, future));
		enqueue(id, sessionId, method, params);
		if (closed.get() && pending.remove(id) != null) {
			// Only the own request: the caller may hold a lock that the owners of the other ones wait for.
			future.completeExceptionally(new CdpException(method + ": connection closed"));
		}
		return future;
	}

	/** Fire and forget. */
	void post(String sessionId, String method, JsonObject params) {
		enqueue(ids.incrementAndGet(), sessionId, method, params);
	}

	void register(String sessionId, Session session) {
		sessions.put(sessionId, session);
	}

	void unregister(String sessionId) {
		sessions.remove(sessionId);
	}

	/** Called periodically by the engine. */
	void expireRequests() {
		long now = System.nanoTime();
		for (Iterator<Pending> it = pending.values().iterator(); it.hasNext(); ) {
			Pending p = it.next();
			if (now - p.deadline > 0) {
				it.remove();
				p.future.completeExceptionally(new TimeoutException(p.method + " timed out"));
			}
		}
	}

	@Override
	public void close() {
		shutdown("closed", false);
	}

	private void enqueue(int id, String sessionId, String method, JsonObject params) {
		if (closed.get()) {
			return;
		}
		JsonObject message = new JsonObject();
		message.addProperty("id", id);
		message.addProperty("method", method);
		if (params != null) {
			message.add("params", params);
		}
		if (sessionId != null) {
			message.addProperty("sessionId", sessionId);
		}
		if (!outgoing.offer(message)) {
			shutdown("the browser does not read", true);
		}
	}

	private void shutdown(String reason, boolean notify) {
		if (!closed.compareAndSet(false, true)) {
			return;
		}
		outgoing.clear();
		outgoing.offer(STOP);
		try {
			socket.close();
		} catch (IOException ignored) {
		}
		// Never on the calling thread, which may hold a lock.
		DaemonThreads.start("web-cdp-end", () -> {
			failPending(reason);
			for (Session session : sessions.values()) {
				session.onDetached();
			}
			sessions.clear();
			if (notify) {
				listener.onClosed(reason);
			}
		});
	}

	private void failPending(String reason) {
		for (Integer id : pending.keySet()) {
			Pending p = pending.remove(id);
			if (p != null) {
				p.future.completeExceptionally(new CdpException(p.method + ": " + reason));
			}
		}
	}

	private void handshake(int port, String path) throws IOException {
		byte[] key = new byte[16];
		ThreadLocalRandom.current().nextBytes(key);
		String request = "GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1:" + port
				+ "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: "
				+ Base64.getEncoder().encodeToString(key) + "\r\n\r\n";
		out.write(request.getBytes(StandardCharsets.US_ASCII));
		out.flush();
		StringBuilder header = new StringBuilder();
		while (header.indexOf("\r\n\r\n") < 0) {
			if (header.length() > 16 * 1024) {
				throw new IOException("Oversized handshake");
			}
			header.append((char) readByte());
		}
		if (!header.toString().startsWith("HTTP/1.1 101")) {
			throw new IOException("Unexpected handshake: " + header.substring(0, header.indexOf("\r\n")));
		}
	}

	private void writeLoop() {
		byte[] frameHeader = new byte[14];
		try {
			while (true) {
				JsonObject next = outgoing.take();
				if (next == STOP || closed.get()) {
					return;
				}
				writeFrame(frameHeader, 0x1, next.toString().getBytes(StandardCharsets.UTF_8));
				if (outgoing.isEmpty()) {
					synchronized (out) {
						out.flush();
					}
				}
			}
		} catch (IOException e) {
			shutdown("write failed: " + e.getMessage(), true);
		} catch (Throwable e) {
			WebEngine.LOGGER.error("DevTools writer failed", e);
			shutdown("write failed: " + e, true);
		}
	}

	private void writeFrame(byte[] header, int opcode, byte[] payload) throws IOException {
		int mask = ThreadLocalRandom.current().nextInt();
		int n = 0;
		header[n++] = (byte) (0x80 | opcode);
		if (payload.length < 126) {
			header[n++] = (byte) (0x80 | payload.length);
		} else if (payload.length < 65536) {
			header[n++] = (byte) (0x80 | 126);
			header[n++] = (byte) (payload.length >> 8);
			header[n++] = (byte) payload.length;
		} else {
			header[n++] = (byte) (0x80 | 127);
			for (int shift = 56; shift >= 0; shift -= 8) {
				header[n++] = (byte) ((long) payload.length >> shift);
			}
		}
		for (int shift = 24; shift >= 0; shift -= 8) {
			header[n++] = (byte) (mask >> shift);
		}
		for (int i = 0; i < payload.length; i++) {
			payload[i] ^= (byte) (mask >> (24 - (i & 3) * 8));
		}
		synchronized (out) {
			out.write(header, 0, n);
			out.write(payload);
		}
	}

	private void readLoop() {
		String reason = "connection lost";
		try {
			int length = 0;
			boolean oversized = false;
			while (true) {
				int b0 = readByte();
				int b1 = readByte();
				long size = b1 & 0x7f;
				if (size == 126) {
					size = readByte() << 8 | readByte();
				} else if (size == 127) {
					size = 0;
					for (int i = 0; i < 8; i++) {
						size = size << 8 | readByte();
					}
				}
				int opcode = b0 & 0xf;
				if ((b1 & 0x80) != 0 || size < 0 || opcode >= 0x8 && size > 125) {
					throw new IOException("Bad websocket frame");
				}
				if (opcode >= 0x8) {
					byte[] control = new byte[(int) size];
					readFully(control, 0, control.length);
					if (opcode == 0x8) {
						reason = "browser closed the connection";
						break;
					}
					if (opcode == 0x9) {
						writeFrame(new byte[14], 0xA, control);
						synchronized (out) {
							out.flush();
						}
					}
					continue;
				}
				if (opcode != 0) {
					length = 0;
					oversized = false;
				}
				// A page can cause messages of any size, that must not cost the connection or the heap.
				if (!oversized) {
					int keep = (int) Math.min(size, Math.max(0, PREFIX - length));
					readFully(message, length, keep);
					length += keep;
					size -= keep;
					oversized = size > MAX_MESSAGE - length || size > MAX_EVENT - length
							&& CdpMessages.replyId(message, length) < 0 && !CdpMessages.isFrame(message, length);
				}
				if (oversized) {
					skip(size);
				} else {
					ensureCapacity(length, (int) size);
					readFully(message, length, (int) size);
					length += (int) size;
				}
				if ((b0 & 0x80) != 0) {
					if (oversized) {
						discard(length);
					} else {
						dispatch(length);
					}
					length = 0;
					oversized = false;
					if (message.length > KEEP_BUFFER) {
						message = new byte[256 * 1024];
					}
				}
			}
		} catch (IOException e) {
			reason = e instanceof EOFException ? reason : String.valueOf(e.getMessage());
		} catch (Throwable e) {
			WebEngine.LOGGER.error("DevTools reader failed", e);
			reason = e.toString();
		} finally {
			shutdown(reason, true);
		}
	}

	/** The message was too large to keep; whoever waits for it should know. */
	private void discard(int length) {
		Pending p = pending.remove(CdpMessages.replyId(message, Math.min(length, PREFIX)));
		WebEngine.LOGGER.debug("Discarded an oversized DevTools message");
		if (p != null) {
			p.future.completeExceptionally(new CdpException(p.method + ": the reply is too large"));
		}
	}

	private void dispatch(int length) {
		CdpMessages.Frame frame = CdpMessages.parseFrame(message, length);
		if (frame != null) {
			Session session = sessions.get(frame.sessionId());
			if (session != null) {
				session.onFrame(message, frame.dataOffset(), frame.dataLength(), frame.ackId(), frame.timeMs());
			}
			return;
		}
		if (CdpMessages.isNoise(message, length)) {
			return;
		}
		JsonObject object = CdpMessages.parse(message, length);
		if (object == null) {
			return;
		}
		try {
			if (object.has("id")) {
				complete(object);
				return;
			}
			String method = CdpMessages.string(object, "method");
			JsonObject params = CdpMessages.object(object, "params");
			String sessionId = CdpMessages.string(object, "sessionId");
			if (!sessionId.isEmpty()) {
				Session session = sessions.get(sessionId);
				if (session != null) {
					session.onEvent(method, params);
				}
				return;
			}
			if (method.equals("Target.detachedFromTarget")) {
				Session session = sessions.remove(CdpMessages.string(params, "sessionId"));
				if (session != null) {
					session.onDetached();
				}
			}
			listener.onEvent(method, params);
		} catch (RuntimeException e) {
			WebEngine.LOGGER.debug("DevTools event handling failed", e);
		}
	}

	private void complete(JsonObject object) {
		Pending p = pending.remove(object.get("id").getAsInt());
		if (p == null) {
			return;
		}
		if (object.has("error")) {
			p.future.completeExceptionally(new CdpException(
					p.method + ": " + CdpMessages.string(CdpMessages.object(object, "error"), "message")));
		} else {
			p.future.complete(CdpMessages.object(object, "result"));
		}
	}

	private void ensureCapacity(int keep, int extra) {
		if (message.length - keep < extra) {
			byte[] grown = new byte[Math.max(keep + extra, (int) Math.min(MAX_MESSAGE, message.length * 2L))];
			System.arraycopy(message, 0, grown, 0, keep);
			message = grown;
		}
	}

	private int readByte() throws IOException {
		if (readPos == readLimit) {
			fill();
		}
		return readBuffer[readPos++] & 0xff;
	}

	private void readFully(byte[] target, int offset, int length) throws IOException {
		while (length > 0) {
			if (readPos == readLimit) {
				if (length >= readBuffer.length) {
					int n = in.read(target, offset, length);
					if (n < 0) {
						throw new EOFException();
					}
					offset += n;
					length -= n;
					continue;
				}
				fill();
			}
			int n = Math.min(length, readLimit - readPos);
			System.arraycopy(readBuffer, readPos, target, offset, n);
			readPos += n;
			offset += n;
			length -= n;
		}
	}

	private void skip(long length) throws IOException {
		while (length > 0) {
			if (readPos == readLimit) {
				fill();
			}
			int n = (int) Math.min(length, readLimit - readPos);
			readPos += n;
			length -= n;
		}
	}

	private void fill() throws IOException {
		int n = in.read(readBuffer, 0, readBuffer.length);
		if (n < 0) {
			throw new EOFException();
		}
		readPos = 0;
		readLimit = n;
	}
}
