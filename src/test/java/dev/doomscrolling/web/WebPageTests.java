package dev.doomscrolling.web;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** Drives a page against a scripted browser. */
final class WebPageTests {

	private static final String SITE = "https://a.example/";

	private record Command(int id, String method, JsonObject params) {
	}

	private static final class FakeBrowser implements AutoCloseable {

		final ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
		final List<Command> commands = new CopyOnWriteArrayList<>();
		final Set<String> held = ConcurrentHashMap.newKeySet();
		final Map<String, String> replies = new ConcurrentHashMap<>();
		private final List<Command> waiting = new ArrayList<>();
		private OutputStream out;
		private int scripts;
		private int targets;

		FakeBrowser() throws IOException {
			DaemonThreads.start("test-browser", this::run);
		}

		private void run() {
			try (Socket socket = server.accept()) {
				InputStream in = socket.getInputStream();
				out = socket.getOutputStream();
				StringBuilder header = new StringBuilder();
				while (header.indexOf("\r\n\r\n") < 0) {
					header.append((char) in.read());
				}
				out.write(WebEngineTests.utf8("HTTP/1.1 101 Switching Protocols\r\n\r\n"));
				while (true) {
					JsonObject message = JsonParser.parseString(WebEngineTests.readMasked(in)).getAsJsonObject();
					Command command = new Command(message.get("id").getAsInt(), CdpMessages.string(message, "method"),
							CdpMessages.object(message, "params"));
					synchronized (this) {
						commands.add(command);
						if (held.contains(command.method)) {
							waiting.add(command);
						} else {
							answer(command);
						}
					}
				}
			} catch (IOException | RuntimeException ignored) {
			}
		}

		private void answer(Command command) throws IOException {
			String result = replies.getOrDefault(command.method, switch (command.method) {
				case "Target.createTarget" -> "{\"targetId\":\"T" + ++targets + "\"}";
				case "Target.attachToTarget" -> "{\"sessionId\":\"S" + targets + "\"}";
				case "Page.addScriptToEvaluateOnNewDocument" -> "{\"identifier\":\"" + ++scripts + "\"}";
				case "Page.navigate" -> "{\"frameId\":\"T" + targets + "\",\"loaderId\":\"L\"}";
				default -> "{}";
			});
			boolean error = result.startsWith("!");
			write("{\"id\":" + command.id + (error ? ",\"error\":{\"message\":\"" + result.substring(1) + "\"}}"
					: ",\"result\":" + result + "}"));
		}

		synchronized void release(String method) throws IOException {
			held.remove(method);
			for (Command command : List.copyOf(waiting)) {
				if (command.method.equals(method)) {
					waiting.remove(command);
					answer(command);
				}
			}
		}

		synchronized void event(String method, String params) throws IOException {
			write("{\"method\":\"" + method + "\",\"params\":" + params + ",\"sessionId\":\"S" + targets + "\"}");
		}

		void context(int id, String frame, boolean main) throws IOException {
			event("Runtime.executionContextCreated", "{\"context\":{\"id\":" + id + ",\"auxData\":{\"isDefault\":" + main
					+ ",\"frameId\":\"" + frame + "\"}}}");
		}

		void send(int context, String payload) throws IOException {
			event("Runtime.bindingCalled", "{\"name\":\"__dsSend\",\"payload\":\"" + payload
					+ "\",\"executionContextId\":" + context + "}");
		}

		void commit(String url) throws IOException {
			event("Page.frameNavigated", "{\"frame\":{\"id\":\"T" + targets + "\",\"url\":\"" + url + "\"}}");
		}

		void pushState(String url) throws IOException {
			event("Page.navigatedWithinDocument", "{\"frameId\":\"T" + targets + "\",\"url\":\"" + url + "\"}");
		}

		/** A complete regular load including the report of the init script. */
		void load(int context, String url) throws IOException {
			context(context, "T" + targets, true);
			send(context, "ds:init");
			commit(url);
			event("Page.domContentEventFired", "{}");
		}

		private void write(String text) throws IOException {
			WebEngineTests.write(out, 0x81, WebEngineTests.utf8(text));
		}

		long count(String method) {
			return commands.stream().filter(command -> command.method.equals(method)).count();
		}

		int index(String method, int occurrence) {
			int seen = 0;
			for (int i = 0; i < commands.size(); i++) {
				if (commands.get(i).method.equals(method) && seen++ == occurrence) {
					return i;
				}
			}
			return -1;
		}

		String last(String method, String key) {
			List<Command> matching = commands.stream().filter(command -> command.method.equals(method)).toList();
			return matching.isEmpty() ? "" : CdpMessages.string(matching.get(matching.size() - 1).params, key);
		}

		long evaluated(String text) {
			return commands.stream().filter(command -> command.method.equals("Runtime.evaluate")
					&& CdpMessages.string(command.params, "expression").contains(text)).count();
		}

		@Override
		public void close() throws IOException {
			server.close();
			if (out != null) {
				out.close();
			}
		}
	}

	@TempDir
	Path dir;
	private FakeBrowser browser;
	private WebEngine engine;
	private CdpConnection connection;
	private final List<String> messages = new CopyOnWriteArrayList<>();
	private final List<String> navigations = new CopyOnWriteArrayList<>();

	@BeforeEach
	void connect() throws Exception {
		browser = new FakeBrowser();
		engine = new WebEngine(new WebEngineOptions(dir, "", List.of()));
		connection = CdpConnection.connect(browser.server.getLocalPort(), "/x", new CdpConnection.Listener() {
			@Override
			public void onEvent(String method, JsonObject params) {
			}

			@Override
			public void onClosed(String reason) {
			}
		});
		Field field = WebEngine.class.getDeclaredField("connection");
		field.setAccessible(true);
		field.set(engine, connection);
	}

	@AfterEach
	void disconnect() throws IOException {
		engine.close();
		connection.close();
		browser.close();
	}

	private WebPage page(String script) {
		WebPage page = engine.createPage(new WebPage.Options("test", 360, 640, 1, WebPage.Format.JPEG, 85, script, SITE));
		page.onMessage(messages::add);
		page.onNavigated(navigations::add);
		return page;
	}

	private WebPage livePage(String script) throws Exception {
		WebPage page = page(script);
		page.attach(connection);
		await(() -> browser.count("Page.navigate") == 1);
		return page;
	}

	private static void await(BooleanSupplier condition) throws InterruptedException {
		long end = System.nanoTime() + 8_000_000_000L;
		while (!condition.getAsBoolean()) {
			assertTrue(System.nanoTime() - end < 0, "timed out");
			Thread.sleep(5);
		}
	}

	private static void settle() throws InterruptedException {
		Thread.sleep(250);
	}

	@Test
	void nothingIsLoadedBeforeEveryStepOfTheSetUpWasConfirmed() throws Exception {
		List<String> steps = List.of("Page.enable", "Runtime.enable", "Runtime.addBinding",
				"Page.addScriptToEvaluateOnNewDocument", "Emulation.setFocusEmulationEnabled");
		browser.held.addAll(steps);
		WebPage page = page("window.__x=1");
		page.attach(connection);
		for (String step : List.of("Emulation.setFocusEmulationEnabled", "Page.enable", "Runtime.enable", "Runtime.addBinding",
				"Page.addScriptToEvaluateOnNewDocument")) {
			await(() -> browser.count(step) == 1);
			settle();
			assertEquals(0, browser.count("Page.navigate"), step);
			assertThrows(ExecutionException.class, () -> page.evalString("1").get(5, TimeUnit.SECONDS));
			browser.release(step);
		}
		await(() -> browser.count("Page.navigate") == 1);
		assertEquals(SITE, browser.last("Page.navigate", "url"));
		assertTrue(browser.last("Page.addScriptToEvaluateOnNewDocument", "source").endsWith("window.__x=1"));
	}

	@Test
	void whatChangesDuringTheSetUpIsApplied() throws Exception {
		browser.held.add("Page.addScriptToEvaluateOnNewDocument");
		WebPage page = page("old");
		page.attach(connection);
		await(() -> browser.count("Page.addScriptToEvaluateOnNewDocument") == 1);
		page.setInitScript("new");
		page.resize(200, 300, 1);
		page.navigate("https://b.example/");
		browser.release("Page.addScriptToEvaluateOnNewDocument");
		await(() -> browser.count("Page.navigate") == 1);
		assertEquals("https://b.example/", browser.last("Page.navigate", "url"));
		assertTrue(browser.last("Page.addScriptToEvaluateOnNewDocument", "source").endsWith("new"));
		assertEquals("200", browser.last("Emulation.setDeviceMetricsOverride", "width"));
		settle();
		assertEquals(1, browser.count("Page.navigate"));
	}

	@Test
	void aFailedSetUpIsRepeated() throws Exception {
		browser.replies.put("Runtime.addBinding", "!no");
		WebPage page = page("x");
		page.attach(connection);
		await(() -> browser.count("Target.closeTarget") == 1);
		assertEquals("T1", browser.last("Target.closeTarget", "targetId"));
		browser.replies.remove("Runtime.addBinding");
		await(() -> browser.count("Page.navigate") == 1);
		assertEquals(2, browser.count("Target.createTarget"));
	}

	@Test
	void scriptsAreReplacedWithoutAGapAndLoadsWait() throws Exception {
		WebPage page = livePage("one");
		browser.held.add("Page.addScriptToEvaluateOnNewDocument");
		page.setInitScript("two");
		page.setInitScript("three");
		page.navigate("https://b.example/");
		settle();
		assertEquals(0, browser.count("Page.removeScriptToEvaluateOnNewDocument"));
		assertEquals(2, browser.count("Page.addScriptToEvaluateOnNewDocument"));
		assertEquals(1, browser.count("Page.navigate"));
		browser.release("Page.addScriptToEvaluateOnNewDocument");
		await(() -> browser.count("Page.navigate") == 2);
		assertEquals(3, browser.count("Page.addScriptToEvaluateOnNewDocument"));
		assertTrue(browser.last("Page.addScriptToEvaluateOnNewDocument", "source").endsWith("three"));
		assertEquals("2", browser.last("Page.removeScriptToEvaluateOnNewDocument", "identifier"));
		assertTrue(browser.index("Page.addScriptToEvaluateOnNewDocument", 1) < browser.index("Page.removeScriptToEvaluateOnNewDocument", 0));
		// A refused replacement keeps the old script.
		browser.replies.put("Page.addScriptToEvaluateOnNewDocument", "!no");
		page.setInitScript("four");
		settle();
		assertEquals(2, browser.count("Page.removeScriptToEvaluateOnNewDocument"));
	}

	@Test
	void aDocumentWithoutItsScriptIsLoadedAgain() throws Exception {
		WebPage page = livePage("x");
		page.eval("early()");
		for (int i = 1; i <= 2; i++) {
			browser.context(i, "T1", true);
			browser.commit(SITE);
			browser.event("Page.domContentEventFired", "{}");
			int expected = i;
			await(() -> browser.count("Page.reload") == expected);
		}
		assertEquals(0, browser.evaluated("early()"));
		browser.load(3, SITE);
		await(() -> browser.evaluated("early()") == 1);
		assertEquals(2, browser.count("Page.reload"));
		assertEquals(List.of(), messages);
	}

	@Test
	void onlyThePageItselfMaySendMessages() throws Exception {
		livePage("x");
		browser.load(1, SITE);
		browser.context(2, "CHILD", true);
		browser.context(3, "T1", false);
		browser.send(2, "frame");
		browser.send(3, "isolated");
		browser.send(1, "page");
		await(() -> messages.contains("page"));
		assertEquals(List.of("page"), messages);
		// The ids of a gone context may come back for the page.
		browser.event("Runtime.executionContextsCleared", "{}");
		browser.load(2, SITE + "next");
		browser.send(2, "again");
		await(() -> messages.contains("again"));
		assertEquals(List.of("page", "again"), messages);
	}

	@Test
	void aFloodOfMessagesIsBounded() throws Exception {
		WebPage page = livePage("x");
		browser.load(1, SITE);
		CountDownLatch blocked = new CountDownLatch(1);
		CountDownLatch go = new CountDownLatch(1);
		page.onMessage(message -> {
			blocked.countDown();
			try {
				go.await();
			} catch (InterruptedException ignored) {
			}
		});
		String large = "z".repeat(WebPage.MAX_MESSAGE_CHARS);
		for (int i = 0; i < 20; i++) {
			browser.send(1, large);
		}
		browser.send(1, large + "z");
		assertTrue(blocked.await(10, TimeUnit.SECONDS));
		connection.send(null, "Test.sync", null).get(10, TimeUnit.SECONDS);
		go.countDown();
		settle();
		assertTrue(messages.size() >= 7 && messages.size() <= 9, "delivered " + messages.size());
		browser.send(1, "after");
		await(() -> messages.contains("after"));
	}

	@Test
	void evalsWaitForTheDocumentThatWasAskedFor() throws Exception {
		WebPage page = livePage("x");
		browser.load(1, SITE);
		page.eval("one()");
		await(() -> browser.evaluated("one()") == 1);
		page.navigate("https://b.example/");
		page.eval("two()");
		browser.event("Page.domContentEventFired", "{}");
		settle();
		assertEquals(0, browser.evaluated("two()"));
		browser.load(2, "https://b.example/");
		await(() -> browser.evaluated("two()") == 1);
		// A load that brings no new document keeps the old one usable.
		browser.replies.put("Page.navigate", "{\"frameId\":\"T1\"}");
		page.navigate("https://b.example/#x");
		page.eval("three()");
		await(() -> browser.evaluated("three()") == 1);
		browser.replies.put("Page.navigate", "{\"frameId\":\"T1\",\"errorText\":\"net::ERR_ABORTED\"}");
		page.navigate("https://b.example/file");
		page.eval("four()");
		await(() -> browser.evaluated("four()") == 1);
	}

	@Test
	void queuedEvalsAreBounded() throws Exception {
		WebPage page = page("x");
		for (int i = 0; i < 20; i++) {
			page.eval("/*" + "y".repeat(1_000_000) + "*/f" + i + "()");
		}
		page.attach(connection);
		await(() -> browser.count("Page.navigate") == 1);
		browser.load(1, SITE);
		await(() -> browser.evaluated("f19()") == 1);
		assertEquals(0, browser.evaluated("f15()"));
		assertEquals(1, browser.evaluated("f16()"));
	}

	@Test
	void aRetryThatComesDueWhileAsleepHappensOnWake() throws Exception {
		browser.replies.put("Page.navigate", "{\"frameId\":\"T1\",\"errorText\":\"net::ERR_INTERNET_DISCONNECTED\"}");
		WebPage page = livePage("x");
		settle();
		page.setActive(false);
		Thread.sleep(2300);
		assertEquals(1, browser.count("Page.navigate"));
		browser.replies.remove("Page.navigate");
		page.setActive(true);
		await(() -> browser.count("Page.navigate") == 2);
		settle();
		assertEquals(2, browser.count("Page.navigate"));
	}

	@Test
	void theOldDocumentDoesNotChangeWhatIsLoaded() throws Exception {
		String next = "https://b.example/";
		WebPage page = livePage("x");
		browser.load(1, SITE);
		await(() -> navigations.size() == 1);
		browser.pushState(SITE + "1");
		await(() -> page.url().equals(SITE + "1"));
		browser.held.add("Page.navigate");
		page.navigate(next);
		browser.pushState(SITE + "2");
		await(() -> navigations.contains(SITE + "2"));
		assertEquals(next, page.url());
		// Asleep and awake again meanwhile.
		page.setActive(false);
		page.setActive(true);
		await(() -> browser.count("Page.navigate") == 3);
		assertEquals(next, browser.last("Page.navigate", "url"));
		// The browser was still busy with a document of the old site.
		browser.load(2, SITE + "3");
		await(() -> navigations.contains(SITE + "3"));
		assertEquals(next, page.url());
		browser.replies.put("Page.navigate", "{\"frameId\":\"T1\",\"errorText\":\"net::ERR_CONNECTION_TIMED_OUT\"}");
		browser.release("Page.navigate");
		settle();
		// The document that is still there is not what a reload asks for.
		page.reload();
		await(() -> browser.count("Page.navigate") == 4);
		assertEquals(0, browser.count("Page.reload"));
		settle();
		browser.pushState(SITE + "4");
		await(() -> navigations.contains(SITE + "4"));
		browser.replies.remove("Page.navigate");
		await(() -> browser.count("Page.navigate") == 5);
		assertEquals(next, browser.last("Page.navigate", "url"));
		browser.load(3, next + "start");
		await(() -> page.url().equals(next + "start"));
		browser.pushState(next + "1");
		await(() -> page.url().equals(next + "1"));
		page.onTargetCrashed();
		await(() -> browser.count("Page.navigate") == 6);
		assertEquals(next + "1", browser.last("Page.navigate", "url"));
	}

	@Test
	void aCancelledNavigationLeavesTheAddressToTheDocument() throws Exception {
		WebPage page = livePage("x");
		browser.load(1, SITE);
		await(() -> navigations.size() == 1);
		browser.replies.put("Page.navigate", "{\"frameId\":\"T1\",\"errorText\":\"net::ERR_ABORTED\"}");
		page.navigate("https://b.example/file");
		await(() -> browser.count("Page.navigate") == 2 && !page.loading());
		browser.pushState(SITE + "1");
		await(() -> page.url().equals(SITE + "1"));
	}

	@Test
	void errorDocumentsOfReloadsAreRetried() throws Exception {
		WebPage page = livePage("x");
		browser.load(1, SITE);
		await(() -> navigations.size() == 1);
		page.eval("ready()");
		await(() -> browser.evaluated("ready()") == 1);
		page.reload();
		await(() -> browser.count("Page.reload") == 1);
		browser.event("Page.frameNavigated",
				"{\"frame\":{\"id\":\"T1\",\"url\":\"chrome-error://chromewebdata/\",\"unreachableUrl\":\"" + SITE + "\"}}");
		browser.event("Page.domContentEventFired", "{}");
		page.eval("later()");
		await(() -> browser.count("Page.navigate") == 2);
		assertEquals(0, browser.evaluated("later()"));
		assertEquals(1, navigations.size());
		browser.load(2, SITE);
		await(() -> browser.evaluated("later()") == 1);
		assertEquals(2, navigations.size());
	}

	@Test
	void documentsThatArriveWhileAsleepAreFrozen() throws Exception {
		WebPage page = livePage("x");
		browser.load(1, SITE);
		await(() -> navigations.size() == 1);
		// A load in flight is stopped and starts over on wake.
		page.navigate("https://b.example/");
		page.setActive(false);
		await(() -> browser.count("Page.stopLoading") == 1 && browser.last("Page.setWebLifecycleState", "state").equals("frozen"));
		long freezes = browser.count("Page.setWebLifecycleState");
		// One that the site started itself still commits.
		browser.load(2, SITE + "redirected");
		await(() -> browser.count("Page.setWebLifecycleState") > freezes);
		settle();
		assertEquals("frozen", browser.last("Page.setWebLifecycleState", "state"));
		assertEquals("false", browser.last("Emulation.setFocusEmulationEnabled", "enabled"));
		assertTrue(browser.evaluated("m.pause()") >= 2);
		page.setActive(true);
		await(() -> browser.count("Page.navigate") == 3);
		assertEquals("active", browser.last("Page.setWebLifecycleState", "state"));
	}

	@Test
	void evalStringWaitsForThePageToWakeUp() throws Exception {
		WebPage page = livePage("x");
		browser.load(1, SITE);
		await(() -> navigations.size() == 1);
		page.setActive(false);
		browser.held.add("Page.setWebLifecycleState");
		page.setActive(true);
		var answer = page.evalString("1+1");
		settle();
		assertEquals(0, browser.evaluated("1+1"));
		browser.replies.put("Runtime.evaluate", "{\"result\":{\"value\":2}}");
		browser.release("Page.setWebLifecycleState");
		assertEquals("2", answer.get(5, TimeUnit.SECONDS));
		// The same goes for a document on its way.
		page.navigate("https://b.example/");
		var later = page.evalString("2+2");
		settle();
		assertEquals(0, browser.evaluated("2+2"));
		browser.load(2, "https://b.example/");
		assertEquals("2", later.get(5, TimeUnit.SECONDS));
		// A document that goes away meanwhile is asked again, once.
		browser.replies.put("Runtime.evaluate", "!Execution context was destroyed.");
		assertThrows(ExecutionException.class, () -> page.evalString("gone()").get(5, TimeUnit.SECONDS));
		assertEquals(2, browser.evaluated("gone()"));
	}

	@Test
	void aPageThatKeepsFailingComesBackOnRequest() throws Exception {
		WebPage page = page("x");
		Field failures = WebPage.class.getDeclaredField("failures");
		failures.setAccessible(true);
		Field last = WebPage.class.getDeclaredField("lastFailure");
		last.setAccessible(true);
		browser.replies.put("Target.createTarget", "!no");
		failures.setInt(page, 6);
		last.setLong(page, System.nanoTime());
		page.attach(connection);
		await(() -> browser.count("Target.createTarget") == 1);
		settle();
		browser.replies.remove("Target.createTarget");
		page.navigate("https://b.example/");
		await(() -> browser.count("Page.navigate") == 1);
		assertEquals("https://b.example/", browser.last("Page.navigate", "url"));
	}

	@Test
	void repeatedCrashesLeadBackToTheRequestedAddress() throws Exception {
		WebPage page = livePage("x");
		browser.load(1, SITE + "bad");
		await(() -> page.url().equals(SITE + "bad"));
		Field failures = WebPage.class.getDeclaredField("failures");
		failures.setAccessible(true);
		Field last = WebPage.class.getDeclaredField("lastFailure");
		last.setAccessible(true);
		page.onTargetCrashed();
		await(() -> browser.count("Page.navigate") == 2);
		assertEquals(SITE + "bad", browser.last("Page.navigate", "url"));
		failures.setInt(page, 3);
		last.setLong(page, System.nanoTime());
		page.onTargetCrashed();
		await(() -> browser.count("Page.navigate") == 3);
		assertEquals(SITE, browser.last("Page.navigate", "url"));
	}

	@Test
	void theFocusSwitchIsTheFirstThingANewWindowSees() throws Exception {
		livePage("x");
		int focus = browser.index("Emulation.setFocusEmulationEnabled", 0);
		for (String method : List.of("Page.enable", "Runtime.enable", "Emulation.setDeviceMetricsOverride", "Page.startScreencast")) {
			assertTrue(focus < browser.index(method, 0), method);
		}
	}
}
