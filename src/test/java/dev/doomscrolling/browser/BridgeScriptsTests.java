package dev.doomscrolling.browser;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.doomscrolling.config.DoomscrollingConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class BridgeScriptsTests {

	@Test
	void initScriptCarriesTheConfigBeforeTheSources() {
		DoomscrollingConfig config = new DoomscrollingConfig();
		config.volume = 0.65f;
		config.muted = true;
		config.subtitles = true;
		config.autoScrollDelayMs = 500;
		String script = BridgeScripts.initScript(config, BridgeScripts.joinSources(name -> "/*" + name + "*/"));
		int cfg = script.indexOf("window.__dsConfig=");
		assertTrue(cfg >= 0);
		int at = cfg;
		for (String name : BridgeScripts.FILES) {
			int next = script.indexOf("/*" + name + "*/");
			assertTrue(next > at, name + " comes in order");
			at = next;
		}
		JsonObject json = JsonParser.parseString(BridgeScripts.configJson(config)).getAsJsonObject();
		assertEquals(0.65, json.get("volume").getAsDouble(), 1e-9);
		assertTrue(json.get("muted").getAsBoolean());
		assertTrue(json.get("subtitles").getAsBoolean());
		assertTrue(json.get("showCaption").getAsBoolean());
		assertEquals(500, json.get("autoScrollDelayMs").getAsInt());
		config.layoutMode = DoomscrollingConfig.LayoutMode.COMPACT_AUDIO;
		assertTrue(BridgeScripts.configJson(config).contains("\"showCaption\":false"));
	}

	@Test
	void aBrokenOrMissingSourceDoesNotTakeTheOthersDown() {
		String joined = BridgeScripts.joinSources(name -> name.equals("youtube.js") ? null : "run();");
		assertFalse(joined.contains("youtube.js"));
		assertEquals(3, joined.split("try\\{\n", -1).length - 1);
	}

	@Test
	void bundledScriptsAndCommentsPageAreOnTheClasspath() {
		String script = BridgeScripts.initScript(new DoomscrollingConfig());
		assertTrue(script.contains("__dsCommon"));
		assertTrue(script.contains("__doomscrolling"));
		assertTrue(BridgeScripts.commentsHtml().contains("__dsComments"));
	}

	@Test
	void callsEncodeEveryArgumentSafely() {
		assertEquals("if(window.__doomscrolling)window.__doomscrolling.next();", BridgeScripts.bridgeCall("next"));
		assertEquals("if(window.__doomscrolling)window.__doomscrolling.setPaused(true);", BridgeScripts.bridgeCall("setPaused", true));
		assertEquals("if(window.__doomscrolling)window.__doomscrolling.seekRatio(0.25);", BridgeScripts.bridgeCall("seekRatio", 0.25));
		assertEquals("if(window.__doomscrolling)window.__doomscrolling.seekRatio(1);", BridgeScripts.bridgeCall("seekRatio", 1.0f));
		assertEquals("if(window.__doomscrolling)window.__doomscrolling.seekRatio(0);", BridgeScripts.bridgeCall("seekRatio", Double.NaN));

		String evil = "\");alert(1)//\n</script>\u2028\u2029\\\"'`${x}";
		String script = BridgeScripts.bridgeCall("loadReplies", evil);
		assertTrue(script.startsWith("if(window.__doomscrolling)window.__doomscrolling.loadReplies(\""));
		String literal = script.substring(script.indexOf('(', script.indexOf("loadReplies")) + 1, script.length() - 2);
		assertEquals(evil, JsonParser.parseString(literal).getAsString());
		assertFalse(script.contains("</script>"));
		assertFalse(script.contains("\n") || script.contains("\u2028") || script.contains("\u2029"));

		assertThrows(IllegalArgumentException.class, () -> BridgeScripts.bridgeCall("next();alert"));
		assertThrows(IllegalArgumentException.class, () -> BridgeScripts.commentsCall("a.b", "{}", 0));
	}

	@Test
	void quoteKeepsEmojiAndEscapesLoneSurrogates() {
		assertEquals("\"\uD83D\uDE00\"", BridgeScripts.quote("\uD83D\uDE00"));
		assertEquals("\"a\\ud83d\"", BridgeScripts.quote("a\uD83D"));
		assertEquals("\"\\ude00b\"", BridgeScripts.quote("\uDE00b"));
		assertEquals("\"\"", BridgeScripts.quote(null));
	}

	@Test
	void commentsPayloadIsPassedAsAStringAndParsedInThePage() {
		String json = "{\"__proto__\":{\"x\":1},\"items\":[{\"text\":\"</script>\"}]}";
		String script = BridgeScripts.commentsCall("setState", json, 7);
		assertTrue(script.contains("JSON.parse(j)"));
		assertTrue(script.contains("window.__dsRev=7"));
		assertFalse(script.contains("</script>"));
		assertFalse(script.contains("{\"__proto__\""), "never an object literal");
		assertFalse(BridgeScripts.commentsCall("setTheme", "{}", 0).contains("__dsRev"));
		assertEquals("if(window.__dsComments)window.__dsComments.scrollBy(-200);", BridgeScripts.commentsScroll(-200.0));
		assertTrue(BridgeScripts.commentsResync().contains("isCommentsOpen()"));
	}
}
