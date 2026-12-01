package dev.doomscrolling;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.doomscrolling.browser.BridgeMessages;
import dev.doomscrolling.browser.ShortsState;
import dev.doomscrolling.browser.ShortsState.FeedMonitor;
import dev.doomscrolling.config.DoomscrollingConfig;
import dev.doomscrolling.config.DoomscrollingConfig.AccentTheme;
import dev.doomscrolling.config.DoomscrollingConfig.FeedPlatform;
import dev.doomscrolling.config.DoomscrollingConfig.LayoutMode;
import dev.doomscrolling.config.DoomscrollingConfig.QualityPreset;
import dev.doomscrolling.config.ToggleGuard;
import dev.doomscrolling.ui.CommentsLayout;
import dev.doomscrolling.ui.CommentsLayout.EditorPanel;
import dev.doomscrolling.ui.CommentsLayout.PageSize;
import dev.doomscrolling.ui.CommentsLayout.Panel;
import dev.doomscrolling.ui.CommentsLayout.Rect;
import dev.doomscrolling.ui.CommentsLayout.Side;
import dev.doomscrolling.ui.HudBounds;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.function.ToIntFunction;

import static org.junit.jupiter.api.Assertions.*;

final class DoomscrollingTests {

	private static final int[][] SCREENS = {{320, 240}, {427, 240}, {480, 270}, {640, 360}, {854, 480}, {960, 540}, {1920, 1080}, {320, 600}};

	private static ShortsState state(double t, double d, long at, boolean paused) {
		return new ShortsState(
				"abc123", "Cool Short", "@creator", "", t, d, at, 1.0f,
				paused, false, false, true, true, false, false, true, false, "", "",
				"https://www.youtube.com/shorts/abc123"
		);
	}

	// ------------------------------------------------------------------ state

	@Test
	void shortsStateInterpolatesSmoothlyWhilePlayingAndFreezesWhenPaused() {
		long t0 = 10_000_000_000L;
		ShortsState playing = state(5.0, 20.0, t0, false);
		assertEquals(7.5, playing.interpolatedTimeSec(t0 + 2_500_000_000L), 0.001);
		assertEquals(0.375f, playing.interpolatedProgress(t0 + 2_500_000_000L), 0.001f);
		assertEquals(20.0, playing.interpolatedTimeSec(t0 + 90_000_000_000L), 0.001);
		assertEquals(1.0f, playing.interpolatedProgress(t0 + 90_000_000_000L), 0.001f);

		ShortsState paused = state(5.0, 20.0, t0, true);
		assertEquals(5.0, paused.interpolatedTimeSec(t0 + 5_000_000_000L), 0.001);
	}

	@Test
	void pausingKeepsTheClockWhereItWas() {
		long t0 = 10_000_000_000L;
		ShortsState playing = state(5.0, 20.0, t0, false);
		ShortsState paused = playing.withPaused(true, t0 + 2_000_000_000L);
		assertEquals(7.0, paused.interpolatedTimeSec(t0 + 60_000_000_000L), 0.001);
		ShortsState resumed = paused.withPaused(false, t0 + 60_000_000_000L);
		assertEquals(8.0, resumed.interpolatedTimeSec(t0 + 61_000_000_000L), 0.001);
		assertEquals(20.0, playing.withTime(99.0, t0).currentTimeSec(), 0.001);
		assertTrue(playing.withLiked(true).liked());
	}

	@Test
	void formatsTimestampsCleanly() {
		assertEquals("0:00", ShortsState.formatTimestamp(0));
		assertEquals("0:07", ShortsState.formatTimestamp(7.9));
		assertEquals("1:05", ShortsState.formatTimestamp(65.2));
		assertEquals("0:00", ShortsState.formatTimestamp(-4.0));
		assertEquals("0:00", ShortsState.formatTimestamp(Double.NaN));
	}

	@Test
	void recognisesFeedAndSignInUrlsOfAllPlatforms() {
		assertTrue(ShortsState.isShortsUrl("https://www.youtube.com/shorts/abc"));
		assertTrue(ShortsState.isShortsUrl("https://m.youtube.com/shorts"));
		assertFalse(ShortsState.isShortsUrl("https://www.youtube.com/watch?v=abc"));
		assertFalse(ShortsState.isShortsUrl("https://evil.example/?https://www.youtube.com/shorts"));
		assertTrue(ShortsState.isReelsUrl("https://www.instagram.com/reels/"));
		assertTrue(ShortsState.isReelsUrl("https://www.instagram.com/reels/C8abcXYZ123/"));
		assertTrue(ShortsState.isReelsUrl("https://www.instagram.com/reel/C8abcXYZ123/"));
		assertFalse(ShortsState.isReelsUrl("https://www.instagram.com/reels/audio/123456789/"));
		assertFalse(ShortsState.isReelsUrl("https://www.instagram.com/accounts/login/?next=%2Freels%2F"));
		assertTrue(ShortsState.isTikTokFeedUrl("https://www.tiktok.com/foryou"));
		assertTrue(ShortsState.isTikTokFeedUrl("https://www.tiktok.com/foryou?lang=de"));
		assertTrue(ShortsState.isTikTokFeedUrl("https://www.tiktok.com/"));
		assertTrue(ShortsState.isTikTokFeedUrl("https://www.tiktok.com/@user/video/7234567890"));
		assertFalse(ShortsState.isTikTokFeedUrl("https://www.tiktok.com/login"));
		assertFalse(ShortsState.isFeedUrl("https://www.tiktok.com.evil.example/foryou"));

		assertTrue(ShortsState.isSignInUrl(DoomscrollingConfig.GOOGLE_SIGNIN_URL));
		assertTrue(ShortsState.isSignInUrl(DoomscrollingConfig.INSTAGRAM_SIGNIN_URL));
		assertTrue(ShortsState.isSignInUrl("https://www.instagram.com/two_factor/login/"));
		assertTrue(ShortsState.isSignInUrl("https://www.tiktok.com/login"));
		assertFalse(ShortsState.isSignInUrl(null));
		for (FeedPlatform platform : FeedPlatform.values()) {
			assertTrue(ShortsState.isFeedUrl(platform.feedUrl()), platform.name());
			ShortsState initial = ShortsState.initialFor(platform);
			assertEquals(platform.feedUrl(), initial.currentUrl());
			assertEquals(platform.displayName(), initial.displayTitle());
			assertTrue(initial.onShortsPage());
		}
		assertEquals(FeedPlatform.YOUTUBE_SHORTS.feedUrl(), ShortsState.initialFor(null).currentUrl());
	}

	@Test
	void displayTextsFallBackPerPlatform() {
		ShortsState blank = new ShortsState(
				"", "", "", "", 0, 0, 0L, 1.0f,
				true, false, false, false, false, false, false, false, true, "", "",
				"https://www.instagram.com/accounts/login/?next=%2Freels%2F"
		);
		assertEquals("Instagram Sign-In", blank.displayTitle());
		assertEquals("Local account session", blank.displayChannel());
		assertEquals("TikTok Sign-In", blank.withUrl("https://www.tiktok.com/login", false).displayTitle());
		assertEquals("Google Sign-In", blank.withUrl("https://accounts.google.com/x", false).displayTitle());
		assertEquals("Loading TikTok...", blank.withUrl("https://www.tiktok.com/foryou", true).displayTitle());
		assertEquals("Guest", blank.withUrl("https://www.tiktok.com/foryou", true).displayChannel());
	}

	// ------------------------------------------------------------------ feed load

	@Test
	void aGateCountsEvenWhenTheVideoBehindItIsLoaded() {
		FeedMonitor m = new FeedMonitor();
		m.begin(1_000);
		m.documentArrived(1_500);
		m.onState(false, true, 2_000);
		assertTrue(m.loaded());
		assertFalse(m.gated(9_000));
		m.onState(true, true, 9_000);
		assertFalse(m.gated(9_500), "walls that go away by themselves are not shown");
		m.onState(true, true, 9_600);
		assertTrue(m.gated(10_000));
		m.onState(false, true, 10_200);
		assertFalse(m.gated(20_000));

		m.onState(true, false, 30_000);
		m.begin(31_000);
		assertFalse(m.gated(40_000), "a new load forgets the wall");
	}

	@Test
	void messagesOfTheOldDocumentDoNotCountForANewLoad() {
		FeedMonitor m = new FeedMonitor();
		m.begin(1_000);
		m.documentArrived(1_400);
		m.onState(false, true, 2_000);
		assertTrue(m.acceptsMessages() && m.loaded());

		m.begin(5_000);
		assertFalse(m.acceptsMessages());
		assertFalse(m.loaded());
		assertEquals(3_000, m.silentMs(8_000));
		m.documentArrived(9_000);
		assertTrue(m.acceptsMessages());
		assertFalse(m.loaded());
		assertEquals(0, m.silentMs(9_000), "the watchdog starts with the document");
		m.expireLoading(60_000);
		assertFalse(m.loaded(), "a page that never reported anything is not shown");

		int serial = m.serial();
		m.documentArrived(9_500);
		assertEquals(serial, m.serial(), "later navigations inside the feed change nothing");

		m.onState(false, false, 10_000);
		m.expireLoading(12_000);
		assertFalse(m.loaded());
		m.expireLoading(22_000);
		assertTrue(m.loaded());
		assertEquals(22_000, m.loadedAtMs());
	}

	@Test
	void theDocumentMayArriveBeforeTheEngineIsSeenReady() {
		FeedMonitor m = new FeedMonitor();
		m.expectDocument();
		assertFalse(m.acceptsMessages());
		m.documentArrived(1_000);
		m.restart(1_200);
		assertTrue(m.acceptsMessages());
	}

	@Test
	void silenceIsMeasuredAtAnyTimeAndExcusedWhileAsleep() {
		FeedMonitor m = new FeedMonitor();
		m.begin(0);
		m.documentArrived(100);
		m.onState(false, true, 1_000);
		assertEquals(29_000, m.silentMs(30_000));
		m.excuseSilence(30_000);
		assertEquals(500, m.silentMs(30_500));
		assertTrue(m.loaded());
	}

	// ------------------------------------------------------------------ toggles

	@Test
	void togglesDoNotBlockEachOther() {
		ToggleGuard guard = new ToggleGuard();
		assertTrue(guard.allow("mute", 1_000));
		assertTrue(guard.allow("comments", 1_010));
		assertFalse(guard.allow("mute", 1_020), "double event");
		assertFalse(guard.allow("mute", 1_150));
		assertTrue(guard.allow("mute", 1_160), "a rejected press does not swallow the next one");
	}

	// ------------------------------------------------------------------ messages

	@Test
	void parsesStateMessages() {
		String raw = "{\"k\":\"state\",\"id\":\"xyz789\",\"title\":\"Insane\\n  Clutch\",\"channel\":\"@steve\",\"avatar\":\"https://a/b.jpg\","
				+ "\"t\":12.5,\"d\":30.0,\"r\":1,\"p\":false,\"m\":false,\"l\":true,\"s\":true,\"sh\":true,\"b\":false,\"vr\":true,\"bg\":false,"
				+ "\"likes\":\"1.2K\",\"commentsCount\":42,\"url\":\"https://www.tiktok.com/@steve/video/1\"}";
		BridgeMessages.State message = assertInstanceOf(BridgeMessages.State.class, BridgeMessages.parse(raw, 12345L));
		ShortsState s = message.state();
		assertEquals("xyz789", s.videoId());
		assertEquals("Insane Clutch", s.title());
		assertEquals("@steve", s.channel());
		assertEquals("https://a/b.jpg", s.avatar());
		assertEquals(12.5, s.currentTimeSec(), 0.001);
		assertEquals(30.0, s.durationSec(), 0.001);
		assertEquals(12345L, s.capturedAtNanos());
		assertFalse(s.paused());
		assertTrue(s.liked() && s.signedIn() && s.onShortsPage() && s.videoReady());
		assertFalse(s.botGateDetected());
		assertEquals("1.2K", s.likes());
		assertEquals("42", s.commentsCount());
	}

	@Test
	void stateMessagesWithWrongTypesNeverThrow() {
		String raw = "{\"k\":\"state\",\"id\":{},\"title\":[1],\"channel\":null,\"avatar\":\"javascript:alert(1)\",\"t\":\"abc\",\"d\":-5,"
				+ "\"r\":1e9,\"p\":\"nope\",\"url\":null,\"sh\":{}}";
		BridgeMessages.State message = assertInstanceOf(BridgeMessages.State.class, BridgeMessages.parse(raw, 1L));
		ShortsState s = message.state();
		assertEquals("", s.videoId());
		assertEquals("", s.title());
		assertEquals("", s.avatar());
		assertEquals(0.0, s.currentTimeSec());
		assertEquals(0.0, s.durationSec());
		assertEquals(1.0f, s.playbackRate());
		assertFalse(s.onShortsPage());
	}

	@Test
	void rejectsJunkAndOversizedMessages() {
		assertNull(BridgeMessages.parse(null, 1L));
		assertNull(BridgeMessages.parse("", 1L));
		assertNull(BridgeMessages.parse("unrelated", 1L));
		assertNull(BridgeMessages.parse("{broken", 1L));
		assertNull(BridgeMessages.parse("[1,2]", 1L));
		assertNull(BridgeMessages.parse("{\"k\":\"nope\"}", 1L));
		assertNull(BridgeMessages.parse("{\"k\":{\"a\":1}}", 1L));
		assertNull(BridgeMessages.parse("{\"k\":\"event\",\"name\":\"rm -rf\"}", 1L));
		assertNull(BridgeMessages.parse("{\"k\":\"ui\",\"a\":\"eval\"}", 1L));
		assertNull(BridgeMessages.parse("{\"k\":\"state\",\"title\":\"" + "x".repeat(BridgeMessages.MAX_STATE_CHARS) + "\"}", 1L));
		assertNull(BridgeMessages.parse("{\"k\":\"comments\",\"id\":\"" + "x".repeat(BridgeMessages.MAX_MESSAGE_CHARS) + "\"}", 1L));
		assertDoesNotThrow(() -> BridgeMessages.parse("{\"k\":\"comments\",\"items\":" + "[".repeat(200_000) + "]".repeat(200_000) + "}", 1L));

		assertEquals(new BridgeMessages.Event("signin_required"), BridgeMessages.parse("{\"k\":\"event\",\"name\":\"signin_required\"}", 1L));
		assertEquals(new BridgeMessages.Ui("replies", "c1"), BridgeMessages.parse("{\"k\":\"ui\",\"a\":\"replies\",\"id\":\"c1\"}", 1L));
		assertEquals(new BridgeMessages.Debug("hi"), BridgeMessages.parse("{\"k\":\"debug\",\"msg\":\"hi\"}", 1L));
	}

	@Test
	void commentsAreRebuiltFromKnownKeysOnly() {
		String raw = "{\"k\":\"comments\",\"id\":\"abc\",\"open\":true,\"loading\":false,\"total\":\"1.2K\",\"evil\":\"x\",\"hasMore\":true,"
				+ "\"sort\":\"top\",\"sorts\":[{\"id\":\"top\",\"label\":\"Top\"},5,null],\"items\":["
				+ "{\"id\":\"1\",\"author\":\"steve\",\"handle\":\"@steve\",\"avatar\":\"http://insecure/x\",\"text\":\"line\\nbreak \uD83D\uDE00\",\"likes\":12,"
				+ "\"time\":\"2d\",\"pinned\":true,\"replyCount\":2,\"__proto__\":{\"a\":1},\"replies\":[{\"id\":\"r\",\"author\":\"a\",\"text\":\"hey\",\"replies\":[{\"text\":\"deep\"}]}]},"
				+ "{\"id\":\"2\",\"text\":\"  \"},\"str\",null]}";
		BridgeMessages.Comments c = assertInstanceOf(BridgeMessages.Comments.class, BridgeMessages.parse(raw, 1L));
		assertEquals("abc", c.videoId());
		assertTrue(c.open());
		assertFalse(c.loading());
		assertEquals(1, c.itemCount());
		JsonObject out = JsonParser.parseString(c.json()).getAsJsonObject();
		assertFalse(out.has("evil"));
		assertEquals(1, out.getAsJsonArray("sorts").size());
		assertEquals("top", c.sort());
		assertEquals(out.get("sorts"), c.sorts());
		assertEquals("", out.get("error").getAsString());
		JsonObject item = out.getAsJsonArray("items").get(0).getAsJsonObject();
		assertEquals("line\nbreak \uD83D\uDE00", item.get("text").getAsString());
		assertEquals("", item.get("avatar").getAsString());
		assertEquals(12, item.get("likes").getAsInt());
		assertTrue(item.get("pinned").getAsBoolean());
		assertFalse(item.has("__proto__"));
		JsonArray replies = item.getAsJsonArray("replies");
		assertEquals(1, replies.size());
		assertFalse(replies.get(0).getAsJsonObject().has("replies"));
	}

	@Test
	void commentListsAreCapped() {
		StringBuilder raw = new StringBuilder("{\"k\":\"comments\",\"id\":\"v\",\"open\":true,\"items\":[");
		for (int i = 0; i < 600; i++) {
			if (i > 0) raw.append(',');
			raw.append("{\"id\":\"").append(i).append("\",\"author\":\"a\",\"text\":\"").append("\uD83D\uDE00".repeat(i == 0 ? 3000 : 3)).append("\"}");
		}
		raw.append("]}");
		BridgeMessages.Comments c = assertInstanceOf(BridgeMessages.Comments.class, BridgeMessages.parse(raw.toString(), 1L));
		assertEquals(BridgeMessages.MAX_COMMENTS, c.itemCount());
		String text = JsonParser.parseString(c.json()).getAsJsonObject().getAsJsonArray("items").get(0).getAsJsonObject().get("text").getAsString();
		assertTrue(text.length() <= BridgeMessages.MAX_COMMENT_TEXT);
		assertFalse(Character.isHighSurrogate(text.charAt(text.length() - 1)), "never cuts an emoji in half");
	}

	@Test
	void sanitizesTextForTheMinecraftFont() {
		assertEquals("Insane clutch #shorts", BridgeMessages.sanitizeForMinecraftFont("Insane clutch \uD83E\uDD20\uD83D\uDE2D\uD83D\uDE4F #shorts"));
		assertEquals("no codes", BridgeMessages.sanitizeForMinecraftFont("no \u00A7codes"));
		assertEquals("a b", BridgeMessages.sanitizeForMinecraftFont("a\n\tb\u200B"));
		assertEquals("", BridgeMessages.sanitizeForMinecraftFont(null));
	}

	// ------------------------------------------------------------------ config

	@Test
	void configRoundTripsAndSanitizesOutOfRangeValues(@TempDir Path tempDir) {
		Path file = tempDir.resolve("doomscrolling.json");
		DoomscrollingConfig cfg = DoomscrollingConfig.load(file);
		assertEquals(AccentTheme.YOUTUBE_RED, cfg.accentTheme);
		assertEquals(FeedPlatform.YOUTUBE_SHORTS, cfg.platform);
		assertEquals("Shorts", cfg.layoutModeDisplayName());
		assertFalse(cfg.hideFromCapture);
		assertEquals("", cfg.browserPath);
		assertEquals(DoomscrollingConfig.DEFAULT_COMMENTS_WIDTH, cfg.commentsWidth);

		cfg.platform = FeedPlatform.TIKTOK_FOR_YOU;
		cfg.hudWidth = 999;
		cfg.commentsWidth = 5;
		cfg.backgroundOpacity = 5.0f;
		cfg.browserFps = 12;
		cfg.volume = -3.0f;
		cfg.posX = 2.5f;
		cfg.posY = Float.NaN;
		cfg.autoScroll = false;
		cfg.hideFromCapture = true;
		cfg.browserPath = "  C:/x/chrome.exe ";
		cfg.accentTheme = AccentTheme.TIKTOK_CYAN;
		cfg.layoutMode = LayoutMode.COMPACT_AUDIO;
		cfg.qualityPreset = QualityPreset.HD;
		cfg.save();

		DoomscrollingConfig reloaded = DoomscrollingConfig.load(file);
		assertEquals(FeedPlatform.TIKTOK_FOR_YOU, reloaded.platform);
		assertEquals(DoomscrollingConfig.DEFAULT_TIKTOK_URL, reloaded.effectiveStartUrl());
		assertEquals("Mini", reloaded.layoutModeDisplayName());
		assertEquals(DoomscrollingConfig.MAX_HUD_WIDTH, reloaded.hudWidth);
		assertEquals(DoomscrollingConfig.MIN_COMMENTS_WIDTH, reloaded.commentsWidth);
		assertEquals(0.98f, reloaded.backgroundOpacity, 0.001f);
		assertEquals(24, reloaded.browserFps);
		assertEquals(0.0f, reloaded.volume, 0.001f);
		assertEquals(1.0f, reloaded.posX, 0.001f);
		assertEquals(0.0f, reloaded.posY, 0.001f);
		assertFalse(reloaded.autoScroll);
		assertTrue(reloaded.hideFromCapture);
		assertEquals("C:/x/chrome.exe", reloaded.browserPath);
		assertEquals(AccentTheme.TIKTOK_CYAN, reloaded.accentTheme);
		assertEquals(LayoutMode.COMPACT_AUDIO, reloaded.layoutMode);
		assertEquals(QualityPreset.HD, reloaded.qualityPreset);

		reloaded.layoutMode = LayoutMode.CARD;
		assertEquals("TikTok", reloaded.layoutModeDisplayName());
		assertEquals(FeedPlatform.YOUTUBE_SHORTS, reloaded.platform.next());
	}

	@Test
	void configFromThePreviousReleaseKeepsEveryValue(@TempDir Path tempDir) throws Exception {
		Path file = tempDir.resolve("doomscrolling.json");
		Files.writeString(file, """
				{"hudVisible":false,"platform":"INSTAGRAM_REELS","layoutMode":"COMPACT_AUDIO","accentTheme":"LUNAR_GREEN",
				 "qualityPreset":"ULTRA","posX":0.25,"posY":0.75,"hudWidth":201,"backgroundOpacity":0.7,"browserFps":60,
				 "autoScroll":false,"autoScrollDelayMs":1000,"volume":0.31,"muted":true,"subtitles":true,"pauseWhenHidden":false,
				 "startUrl":"https://www.instagram.com/reels/Cxyz/","somethingNewer":{"a":[1,2]}}""");
		DoomscrollingConfig cfg = DoomscrollingConfig.load(file);
		assertFalse(cfg.hudVisible);
		assertEquals(FeedPlatform.INSTAGRAM_REELS, cfg.platform);
		assertEquals(LayoutMode.COMPACT_AUDIO, cfg.layoutMode);
		assertEquals(AccentTheme.LUNAR_GREEN, cfg.accentTheme);
		assertEquals(QualityPreset.ULTRA, cfg.qualityPreset);
		assertEquals(0.25f, cfg.posX);
		assertEquals(0.75f, cfg.posY);
		assertEquals(201, cfg.hudWidth);
		assertEquals(0.7f, cfg.backgroundOpacity);
		assertEquals(60, cfg.browserFps);
		assertFalse(cfg.autoScroll);
		assertEquals(1000, cfg.autoScrollDelayMs);
		assertEquals(0.31f, cfg.volume);
		assertTrue(cfg.muted && cfg.subtitles);
		assertFalse(cfg.pauseWhenHidden);
		assertEquals("https://www.instagram.com/reels/Cxyz/", cfg.effectiveStartUrl());
		assertFalse(cfg.hideFromCapture);

		JsonObject saved = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
		assertEquals("[1,2]", saved.getAsJsonObject("somethingNewer").get("a").toString());
		assertEquals("https://www.instagram.com/reels/Cxyz/", saved.get("startUrl").getAsString());
	}

	@Test
	void oneBadValueOnlyLosesItself(@TempDir Path tempDir) throws Exception {
		Path file = tempDir.resolve("doomscrolling.json");
		Files.writeString(file, "{\"hudWidth\":\"wide\",\"accentTheme\":\"FUTURE_COLOR\",\"volume\":0.2,\"platform\":\"TIKTOK_FOR_YOU\",\"browserPath\":null,\"muted\":true}");
		DoomscrollingConfig cfg = DoomscrollingConfig.load(file);
		assertEquals(DoomscrollingConfig.DEFAULT_HUD_WIDTH, cfg.hudWidth);
		assertEquals(AccentTheme.YOUTUBE_RED, cfg.accentTheme);
		assertEquals(0.2f, cfg.volume);
		assertEquals(FeedPlatform.TIKTOK_FOR_YOU, cfg.platform);
		assertEquals("", cfg.browserPath);
		assertTrue(cfg.muted);
	}

	@Test
	void unreadableConfigIsBackedUpBeforeDefaultsAreWritten(@TempDir Path tempDir) throws Exception {
		Path file = tempDir.resolve("doomscrolling.json");
		Files.writeString(file, "{\"volume\":0.2,");
		DoomscrollingConfig cfg = DoomscrollingConfig.load(file);
		assertEquals(0.65f, cfg.volume);
		assertEquals("{\"volume\":0.2,", Files.readString(tempDir.resolve("doomscrolling.json.broken")));
	}

	@Test
	void brokenConfigStaysHiddenFromCaptureAndKeepsEarlierBackups(@TempDir Path tempDir) throws Exception {
		Path file = tempDir.resolve("doomscrolling.json");
		Files.writeString(file, "first {");
		assertFalse(DoomscrollingConfig.load(file).hideFromCapture);
		Files.writeString(file, "{\"volume\":0.2,\"hideFromCapture\" : true,");
		assertTrue(DoomscrollingConfig.load(file).hideFromCapture);
		assertEquals("first {", Files.readString(tempDir.resolve("doomscrolling.json.broken")));
		assertTrue(Files.readString(tempDir.resolve("doomscrolling.json.broken2")).contains("0.2"));
		assertTrue(DoomscrollingConfig.load(file).hideFromCapture, "and was written back");
		assertFalse(Files.exists(tempDir.resolve("doomscrolling.json.broken3")));
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void aConfigThatCannotBeReadIsNeverOverwritten(@TempDir Path tempDir) throws Exception {
		Path file = tempDir.resolve("doomscrolling.json");
		Files.writeString(file, "{\"volume\":0.2,\"hideFromCapture\":true}");
		DoomscrollingConfig cfg;
		try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
			channel.lock();
			cfg = DoomscrollingConfig.load(file);
			assertFalse(cfg.hudVisible, "nothing is shown that may have been hidden");
			cfg.muted = true;
			cfg.save();
		}
		assertEquals("{\"volume\":0.2,\"hideFromCapture\":true}", Files.readString(file));
		cfg.save();
		assertTrue(Files.readString(tempDir.resolve("doomscrolling.json.broken")).contains("0.2"));
		assertTrue(Files.readString(file).contains("\"muted\": true"));
	}

	@Test
	void configSavedWithAnotherEncodingIsStillRead(@TempDir Path tempDir) throws Exception {
		Path file = tempDir.resolve("doomscrolling.json");
		Files.write(file, "{\"browserPath\":\"C:/M\u00fcller/chrome.exe\",\"volume\":0.2}".getBytes(StandardCharsets.ISO_8859_1));
		DoomscrollingConfig cfg = DoomscrollingConfig.load(file);
		assertEquals("C:/M\u00fcller/chrome.exe", cfg.browserPath);
		assertEquals(0.2f, cfg.volume);
		assertFalse(Files.exists(tempDir.resolve("doomscrolling.json.broken")));
		Files.writeString(file, "\uFEFF{\"volume\":0.3}");
		assertEquals(0.3f, DoomscrollingConfig.load(file).volume);
	}

	@Test
	void aBrowserPathFixedWhileTheGameRunsIsNotOverwritten(@TempDir Path tempDir) throws Exception {
		Path file = tempDir.resolve("doomscrolling.json");
		Files.writeString(file, "{\"browserPath\":\"C:/old/chrome.exe\",\"volume\":0.2}");
		DoomscrollingConfig cfg = DoomscrollingConfig.load(file);
		Files.writeString(file, "{\"browserPath\":\"C:/new/chrome.exe\",\"volume\":0.9}");
		cfg.muted = true;
		cfg.save();
		cfg.save();
		DoomscrollingConfig reloaded = DoomscrollingConfig.load(file);
		assertEquals("C:/new/chrome.exe", reloaded.browserPath);
		assertEquals(0.2f, reloaded.volume, "everything else is changed in the game");
		assertTrue(reloaded.muted);

		Files.writeString(file, "{\"browserPath\":\"\"}");
		reloaded.save();
		assertEquals("", DoomscrollingConfig.load(file).browserPath);
		Files.writeString(file, "{\"browserPath\":\" C:/third/chrome.exe \"}");
		assertEquals("C:/third/chrome.exe", reloaded.refreshBrowserPath());
		assertEquals("C:/third/chrome.exe", reloaded.browserPath);
		Files.writeString(file, "{\"browserPath\":\"C:\\x\"}");
		assertEquals("C:/third/chrome.exe", reloaded.refreshBrowserPath());
	}

	@Test
	void anEditThatBreaksTheConfigWhileTheGameRunsIsBackedUp(@TempDir Path tempDir) throws Exception {
		Path file = tempDir.resolve("doomscrolling.json");
		Files.writeString(file, "{\"browserPath\":\"C:/old/chrome.exe\"}");
		DoomscrollingConfig cfg = DoomscrollingConfig.load(file);
		String edit = "{\"browserPath\":\"C:\\Program Files\\chrome.exe\"}";
		Files.writeString(file, edit);
		cfg.save();
		cfg.save();
		assertEquals(edit, Files.readString(tempDir.resolve("doomscrolling.json.broken")));
		assertFalse(Files.exists(tempDir.resolve("doomscrolling.json.broken2")));
		assertEquals("C:/old/chrome.exe", DoomscrollingConfig.load(file).browserPath);
	}

	@Test
	void startUrlIsAlwaysSomethingTheBrowserOpens() {
		DoomscrollingConfig cfg = new DoomscrollingConfig();
		cfg.startUrl = " www.youtube.com/shorts/mine ";
		assertEquals("https://www.youtube.com/shorts/mine", cfg.effectiveStartUrl());
		for (String bad : new String[] {null, "", "file://www.youtube.com/x", "javascript:alert(1)", "https://example.com/", "ftp://youtube.com/"}) {
			cfg.startUrl = bad;
			assertEquals(DoomscrollingConfig.DEFAULT_SHORTS_URL, cfg.effectiveStartUrl(), bad);
		}
		assertEquals(DoomscrollingConfig.DEFAULT_TIKTOK_URL, FeedPlatform.TIKTOK_FOR_YOU.signInUrl(), "guests may only need the birthday form");
	}

	@Test
	void legacyConfigWithoutPlatformInfersPlatformFromStartUrl(@TempDir Path tempDir) throws Exception {
		Path file = tempDir.resolve("legacy.json");
		Files.writeString(file, "{\"startUrl\":\"https://www.instagram.com/reels/\",\"hudWidth\":150}");
		DoomscrollingConfig loaded = DoomscrollingConfig.load(file);
		assertEquals(FeedPlatform.INSTAGRAM_REELS, loaded.platform);
		assertEquals(DoomscrollingConfig.DEFAULT_REELS_URL, loaded.effectiveStartUrl());
		assertEquals(150, loaded.hudWidth);
	}

	@Test
	void customStartUrlSurvivesSwitchingPlatforms() {
		DoomscrollingConfig cfg = new DoomscrollingConfig();
		cfg.startUrl = "https://www.youtube.com/shorts/mine";
		assertEquals("https://www.youtube.com/shorts/mine", cfg.effectiveStartUrl());
		cfg.platform = FeedPlatform.TIKTOK_FOR_YOU;
		assertEquals(DoomscrollingConfig.DEFAULT_TIKTOK_URL, cfg.effectiveStartUrl());
		cfg.platform = FeedPlatform.YOUTUBE_SHORTS;
		assertEquals("https://www.youtube.com/shorts/mine", cfg.effectiveStartUrl());
		cfg.platform = null;
		assertEquals(FeedPlatform.YOUTUBE_SHORTS, cfg.activePlatform());
	}

	@Test
	void platformOwnershipUsesTheHostOnly() {
		assertEquals(FeedPlatform.TIKTOK_FOR_YOU, FeedPlatform.ownerOf("https://www.tiktok.com/foryou"));
		assertEquals(FeedPlatform.YOUTUBE_SHORTS, FeedPlatform.ownerOf("https://consent.youtube.com/m?continue=https://www.instagram.com"));
		assertNull(FeedPlatform.ownerOf("https://accounts.google.com/?continue=https://www.youtube.com/shorts"));
		assertNull(FeedPlatform.ownerOf("https://notyoutube.com/shorts"));
		assertNull(FeedPlatform.ownerOf("https://www.youtube.com@evil.example/"));
		assertNull(FeedPlatform.ownerOf(null));
	}

	// ------------------------------------------------------------------ layout

	@Test
	void hudBoundsStayInsideScreenForAllLayoutsAndResolutions() {
		for (LayoutMode mode : LayoutMode.values()) {
			DoomscrollingConfig cfg = new DoomscrollingConfig();
			cfg.layoutMode = mode;
			for (int hud : new int[] {100, 144, 280}) {
				cfg.hudWidth = hud;
				for (int[] s : SCREENS) {
					HudBounds b = HudBounds.compute(cfg, s[0], s[1]);
					String where = mode + " " + hud + " on " + s[0] + "x" + s[1];
					assertTrue(b.x() >= 0 && b.y() >= 0, where);
					assertTrue(b.x() + b.width() <= s[0], "right edge " + where);
					assertTrue(b.y() + b.height() <= s[1], "bottom edge " + where);
					assertTrue(b.videoWidth() > 0 && b.videoHeight() > 0, where);
				}
			}
		}
	}

	@Test
	void commentsPanelSitsBesideTheCardAndStaysOnScreen() {
		DoomscrollingConfig cfg = new DoomscrollingConfig();
		for (LayoutMode mode : LayoutMode.values()) {
			cfg.layoutMode = mode;
			for (int[] s : SCREENS) {
				for (float px : new float[] {0.0f, 0.5f, 1.0f}) {
					for (int wanted : new int[] {DoomscrollingConfig.MIN_COMMENTS_WIDTH, 180, DoomscrollingConfig.MAX_COMMENTS_WIDTH}) {
						cfg.posX = px;
						cfg.posY = px;
						HudBounds card = HudBounds.compute(cfg, s[0], s[1]);
						Panel p = CommentsLayout.place(card, wanted, s[0], s[1]);
						Rect r = p.rect();
						String where = mode + " " + s[0] + "x" + s[1] + " pos " + px + " width " + wanted;
						assertTrue(r.x() >= 0 && r.y() >= 0, "origin on screen for " + where);
						assertTrue(r.x() + r.w() <= s[0], "right edge fits for " + where);
						assertTrue(r.y() + r.h() <= s[1], "bottom edge fits for " + where);
						assertTrue(r.w() > 60 && r.h() >= Math.min(CommentsLayout.MIN_HEIGHT, s[1] - 12), "usable for " + where);
						boolean beside = r.x() >= card.x() + card.width() || r.x() + r.w() <= card.x();
						assertEquals(p.side() != Side.OVERLAY, beside, where);
						if (p.side() != Side.OVERLAY) {
							assertTrue(r.w() <= wanted, where);
							assertTrue(r.h() >= Math.min(card.height(), s[1] - 12), "as tall as the card for " + where);
						}
					}
				}
			}
		}
	}

	@Test
	void panelMatchesTheCardHeightAndUsesTheWantedWidthWhenThereIsRoom() {
		DoomscrollingConfig cfg = new DoomscrollingConfig();
		HudBounds card = HudBounds.compute(cfg, 854, 480);
		Panel p = CommentsLayout.place(card, 200, 854, 480);
		assertEquals(Side.LEFT, p.side(), "the default card sits at the right screen edge");
		assertEquals(card.height(), p.rect().h());
		assertEquals(card.y(), p.rect().y());
		assertEquals(200, p.rect().w());
		assertEquals(card.x() - CommentsLayout.GAP, p.rect().x() + p.rect().w());
	}

	@Test
	void draggingTheOuterEdgeNeverFlipsTheSide() {
		DoomscrollingConfig cfg = new DoomscrollingConfig();
		for (float px : new float[] {0.0f, 0.35f, 0.5f, 0.65f, 1.0f}) {
			cfg.posX = px;
			HudBounds card = HudBounds.compute(cfg, 480, 270);
			Panel start = CommentsLayout.place(card, 180, 480, 270);
			for (int wanted = DoomscrollingConfig.MIN_COMMENTS_WIDTH; wanted <= DoomscrollingConfig.MAX_COMMENTS_WIDTH; wanted += 5) {
				assertEquals(start.side(), CommentsLayout.place(card, wanted, 480, 270).side());
			}
		}
		cfg.posX = 1.0f;
		Panel left = CommentsLayout.place(HudBounds.compute(cfg, 854, 480), 180, 854, 480);
		double edge = left.rect().x();
		assertTrue(left.onOuterEdge(edge, left.rect().y() + 20));
		assertFalse(left.onOuterEdge(edge + 40, left.rect().y() + 20));
		assertEquals(200, left.widthForEdge(edge - 20));
		assertEquals(DoomscrollingConfig.MIN_COMMENTS_WIDTH, left.widthForEdge(edge + 1000));
		assertEquals(DoomscrollingConfig.MAX_COMMENTS_WIDTH, left.widthForEdge(edge - 1000));
	}

	@Test
	void commentsPageIsRenderedAtThePhysicalPanelSize() {
		for (int w : new int[] {118, 178, 250, 318}) {
			for (double gui : new double[] {1, 2, 3, 4, 5, 6}) {
				PageSize size = CommentsLayout.pageSize(w, 250, gui);
				String where = w + " at " + gui;
				assertEquals(w * gui, size.cssW() * size.scale(), 0.01, where);
				assertEquals(250 * gui, size.cssH() * size.scale(), size.scale() * 0.51, where);
				assertTrue(size.scale() >= 0.4 && size.scale() <= 6.0, where + " scale " + size.scale());
				assertTrue(size.cssW() >= 240 && size.cssW() <= 430, where + " css " + size.cssW());
			}
		}
		PageSize usual = CommentsLayout.pageSize(178, 260, 3);
		assertEquals(356, usual.cssW());
		assertEquals(1.5, usual.scale(), 0.001);
	}

	@Test
	void editorPanelFitsEveryScreenDownTo320x240() {
		for (int[] s : SCREENS) {
			for (boolean right : new boolean[] {true, false}) {
				EditorPanel p = EditorPanel.compute(s[0], s[1], 8, right);
				String where = s[0] + "x" + s[1];
				assertTrue(p.x() >= 0 && p.y() >= 0, where);
				assertTrue(p.x() + p.w() <= s[0], where);
				assertTrue(p.y() + p.h() <= s[1], where);
				assertTrue(p.footerH() > 0, "hint line fits on " + where);
				assertTrue(p.rowHeight() >= 12, "readable buttons on " + where);
				for (int row = 0; row < 8; row++) {
					for (int columns = 1; columns <= 3; columns++) {
						for (int c = 0; c < columns; c++) {
							Rect cell = p.cell(row, c, columns);
							assertTrue(cell.x() >= p.x() + 8 && cell.x() + cell.w() <= p.x() + p.w() - 8, where);
							assertTrue(cell.y() >= p.y() + p.headerH() && cell.y() + cell.h() <= p.y() + p.h() - p.footerH(), where);
							if (c > 0) {
								Rect before = p.cell(row, c - 1, columns);
								assertEquals(columns > 2 ? 2 : 4, cell.x() - (before.x() + before.w()), "even gaps on " + where);
							}
							assertTrue(cell.w() >= 54, "platform names fit on " + where);
						}
					}
				}
				Rect close = p.closeButton();
				assertTrue(close.y() >= p.y() && close.y() + close.h() <= p.rowY(0), where);
			}
		}
		EditorPanel tiny = EditorPanel.compute(240, 135, 8, true);
		assertTrue(tiny.y() + tiny.h() <= 135 && tiny.x() + tiny.w() <= 240);
	}

	@Test
	void textWrapsByWidthAndHardBreaksLongWords() {
		ToIntFunction<String> mono = text -> text.length() * 6;

		assertEquals(List.of("hello", "world"), CommentsLayout.wrap("hello world", 40, mono));
		assertEquals(List.of("hello world"), CommentsLayout.wrap("hello world", 66, mono));
		assertEquals(List.of("abcde", "fghij", "kl"), CommentsLayout.wrap("abcdefghijkl", 30, mono));
		assertEquals(List.of("one", "two"), CommentsLayout.wrap("one\ntwo", 200, mono));
		assertTrue(CommentsLayout.wrap("   ", 100, mono).isEmpty());
		assertTrue(CommentsLayout.wrap(null, 100, mono).isEmpty());
		assertEquals(List.of("a", "b"), CommentsLayout.wrap("ab", 1, mono), "ends even when nothing fits");
		for (String line : CommentsLayout.wrap("a very long comment that keeps going and going", 50, mono)) {
			assertTrue(mono.applyAsInt(line) <= 50, line);
		}
		assertEquals("abc", CommentsLayout.ellipsize("abc", 18, mono));
		assertEquals("ab...", CommentsLayout.ellipsize("abcdefgh", 30, mono));
	}
}
