package dev.doomscrolling.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class DoomscrollingConfig {

	private static final Logger LOGGER = LoggerFactory.getLogger("doomscrolling");
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	public static final String DEFAULT_SHORTS_URL = "https://www.youtube.com/shorts";
	public static final String GOOGLE_SIGNIN_URL =
			"https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2Fshorts";
	public static final String DEFAULT_REELS_URL = "https://www.instagram.com/reels/";
	public static final String INSTAGRAM_SIGNIN_URL =
			"https://www.instagram.com/accounts/login/?next=%2Freels%2F";
	public static final String DEFAULT_TIKTOK_URL = "https://www.tiktok.com/foryou";

	public static final int MIN_HUD_WIDTH = 100;
	public static final int MAX_HUD_WIDTH = 280;
	public static final int DEFAULT_HUD_WIDTH = 144;
	public static final int MIN_COMMENTS_WIDTH = 120;
	public static final int MAX_COMMENTS_WIDTH = 320;
	public static final int DEFAULT_COMMENTS_WIDTH = 180;

	private static final int MAX_BACKUPS = 5;
	private static final Pattern HIDE_FROM_CAPTURE_ON = Pattern.compile("\"hideFromCapture\"\\s*:\\s*true");

	public enum FeedPlatform {
		YOUTUBE_SHORTS(
				"YouTube",
				"YouTube Shorts",
				"Shorts",
				"youtube",
				"youtube.com",
				DEFAULT_SHORTS_URL,
				GOOGLE_SIGNIN_URL
		),
		INSTAGRAM_REELS(
				"Instagram",
				"Instagram Reels",
				"Reels",
				"instagram",
				"instagram.com",
				DEFAULT_REELS_URL,
				INSTAGRAM_SIGNIN_URL
		),
		TIKTOK_FOR_YOU(
				"TikTok",
				"TikTok",
				"TikTok",
				"tiktok",
				"tiktok.com",
				DEFAULT_TIKTOK_URL,
				// Guests may only need the birthday form or a check, which the login page does not show.
				DEFAULT_TIKTOK_URL
		);

		private final String shortName;
		private final String displayName;
		private final String feedLabel;
		private final String id;
		private final String domain;
		private final String feedUrl;
		private final String signInUrl;

		FeedPlatform(String shortName, String displayName, String feedLabel, String id, String domain, String feedUrl, String signInUrl) {
			this.shortName = shortName;
			this.displayName = displayName;
			this.feedLabel = feedLabel;
			this.id = id;
			this.domain = domain;
			this.feedUrl = feedUrl;
			this.signInUrl = signInUrl;
		}

		public String shortName() {
			return shortName;
		}

		public String displayName() {
			return displayName;
		}

		public String feedLabel() {
			return feedLabel;
		}

		/** Lower-case id used by the page scripts: youtube, instagram or tiktok. */
		public String id() {
			return id;
		}

		public String feedUrl() {
			return feedUrl;
		}

		public String signInUrl() {
			return signInUrl;
		}

		public FeedPlatform next() {
			FeedPlatform[] values = values();
			return values[(ordinal() + 1) % values.length];
		}

		/** True when the url is on this platform's own domain (including subdomains). */
		public boolean ownsUrl(String url) {
			String host = hostOf(url);
			return host.equals(domain) || host.endsWith("." + domain);
		}

		/** The platform whose domain the url is on, or null for any other site. */
		public static FeedPlatform ownerOf(String url) {
			for (FeedPlatform platform : values()) {
				if (platform.ownsUrl(url)) {
					return platform;
				}
			}
			return null;
		}

		public static FeedPlatform fromUrl(String url) {
			FeedPlatform owner = ownerOf(url);
			return owner != null ? owner : YOUTUBE_SHORTS;
		}

		public static String hostOf(String url) {
			if (url == null) {
				return "";
			}
			String rest = url.trim();
			int scheme = rest.indexOf("://");
			if (scheme >= 0) {
				rest = rest.substring(scheme + 3);
			}
			int end = rest.length();
			for (int i = 0; i < rest.length(); i++) {
				char c = rest.charAt(i);
				if (c == '/' || c == '?' || c == '#' || c == '\\') {
					end = i;
					break;
				}
			}
			rest = rest.substring(0, end);
			rest = rest.substring(rest.lastIndexOf('@') + 1);
			int port = rest.indexOf(':');
			if (port >= 0) {
				rest = rest.substring(0, port);
			}
			return rest.toLowerCase(Locale.ROOT);
		}
	}

	public enum LayoutMode {
		CARD("Shorts"),
		COMPACT_AUDIO("Mini");

		private final String displayName;

		LayoutMode(String displayName) {
			this.displayName = displayName;
		}

		public String displayName() {
			return displayName;
		}

		public LayoutMode next() {
			LayoutMode[] values = values();
			return values[(ordinal() + 1) % values.length];
		}
	}

	public enum QualityPreset {
		ECO("270p", 270, 480),
		BALANCED("360p", 360, 640),
		CRISP("450p", 450, 800),
		ULTRA("540p", 540, 960),
		HD("720p", 720, 1280);

		private final String displayName;
		private final int width;
		private final int height;

		QualityPreset(String displayName, int width, int height) {
			this.displayName = displayName;
			this.width = width;
			this.height = height;
		}

		public String displayName() {
			return displayName;
		}

		public int width() {
			return width;
		}

		public int height() {
			return height;
		}

		public QualityPreset next() {
			QualityPreset[] values = values();
			return values[(ordinal() + 1) % values.length];
		}
	}

	public enum AccentTheme {
		YOUTUBE_RED("YouTube Red", 0xFFFF0033),
		INSTAGRAM_PINK("Insta Pink", 0xFFE1306C),
		TIKTOK_CYAN("TikTok Cyan", 0xFF25F4EE),
		TIKTOK_RED("TikTok Red", 0xFFFE2C55),
		PURE_WHITE("Clean White", 0xFFF1F1F1),
		LUNAR_GREEN("Emerald", 0xFF1ED760),
		ARCTIC_CYAN("Cyan", 0xFF38BDF8);

		private final String displayName;
		private final int argb;

		AccentTheme(String displayName, int argb) {
			this.displayName = displayName;
			this.argb = argb;
		}

		public String displayName() {
			return displayName;
		}

		public int argb() {
			return argb;
		}

		public AccentTheme next() {
			AccentTheme[] values = values();
			return values[(ordinal() + 1) % values.length];
		}
	}

	public boolean hudVisible = true;
	public FeedPlatform platform = FeedPlatform.YOUTUBE_SHORTS;
	public LayoutMode layoutMode = LayoutMode.CARD;
	public AccentTheme accentTheme = AccentTheme.YOUTUBE_RED;
	public QualityPreset qualityPreset = QualityPreset.BALANCED;
	public float posX = 0.985f;
	public float posY = 0.04f;
	public int hudWidth = DEFAULT_HUD_WIDTH;
	public int commentsWidth = DEFAULT_COMMENTS_WIDTH;
	public float backgroundOpacity = 0.88f;
	public int browserFps = 30;
	public boolean autoScroll = true;
	public int autoScrollDelayMs = 250;
	public float volume = 0.65f;
	public boolean muted = false;
	public boolean subtitles = false;
	public boolean pauseWhenHidden = true;
	public boolean hideFromCapture = false;
	public String startUrl = DEFAULT_SHORTS_URL;
	/** Advanced: absolute path of the browser to use. Empty means find one automatically. */
	public String browserPath = "";

	private transient Path filePath;
	/** Keys this version does not know, kept so switching mod versions never loses settings. */
	private transient JsonObject unknownKeys = new JsonObject();
	/** The file on disk was not understood: it is only replaced once a copy of it exists. */
	private transient boolean backupNeeded;
	private transient String loadedBrowserPath = "";

	public static DoomscrollingConfig load(Path configPath) {
		DoomscrollingConfig config = null;
		boolean saveNow = true;
		if (Files.exists(configPath)) {
			String text = null;
			try {
				text = readText(configPath);
				JsonElement element = JsonParser.parseString(text);
				if (element.isJsonObject()) {
					config = fromJson(element.getAsJsonObject());
				}
			} catch (Exception e) {
				LOGGER.warn("Failed to read Doomscroll config at {}; using defaults.", configPath, e);
			}
			if (config == null) {
				config = new DoomscrollingConfig();
				config.backupNeeded = true;
				// Never show on a stream what the lost settings may have kept hidden.
				if (text == null) {
					config.hudVisible = false;
					saveNow = false;
				} else {
					config.hideFromCapture = HIDE_FROM_CAPTURE_ON.matcher(text).find();
				}
			}
		}
		if (config == null) {
			config = new DoomscrollingConfig();
		}
		config.filePath = configPath;
		config.sanitize();
		config.loadedBrowserPath = config.browserPath;
		if (saveNow) {
			config.save();
		}
		return config;
	}

	private static String readText(Path path) throws IOException {
		byte[] bytes;
		try {
			bytes = Files.readAllBytes(path);
		} catch (IOException first) {
			// Virus scanners and sync tools hold files for a moment.
			try {
				Thread.sleep(150L);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw first;
			}
			bytes = Files.readAllBytes(path);
		}
		String text;
		try {
			text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
		} catch (CharacterCodingException e) {
			text = new String(bytes, StandardCharsets.ISO_8859_1);
		}
		return text.startsWith("\uFEFF") ? text.substring(1) : text;
	}

	/** Reads what it can: one bad value falls back to its default without losing the rest. */
	private static DoomscrollingConfig fromJson(JsonObject source) {
		JsonObject known = GSON.toJsonTree(new DoomscrollingConfig()).getAsJsonObject();
		JsonObject merged = new JsonObject();
		JsonObject unknown = new JsonObject();
		for (Map.Entry<String, JsonElement> entry : source.entrySet()) {
			String key = entry.getKey();
			if (!known.has(key)) {
				unknown.add(key, entry.getValue());
				continue;
			}
			if (entry.getValue().isJsonNull()) {
				continue;
			}
			JsonObject single = new JsonObject();
			single.add(key, entry.getValue());
			try {
				// An enum constant this version does not know reads as null, which drops the key.
				JsonObject readBack = GSON.toJsonTree(GSON.fromJson(single, DoomscrollingConfig.class)).getAsJsonObject();
				if (readBack.has(key)) {
					merged.add(key, entry.getValue());
				}
			} catch (RuntimeException e) {
				LOGGER.warn("Ignoring invalid Doomscroll config value for '{}'", key);
			}
		}
		DoomscrollingConfig config = GSON.fromJson(merged, DoomscrollingConfig.class);
		config.unknownKeys = unknown;
		if (!merged.has("platform")) {
			config.platform = FeedPlatform.fromUrl(config.startUrl);
		}
		return config;
	}

	private static boolean backUp(Path configPath) {
		try {
			Path backup = null;
			for (int i = 1; i <= MAX_BACKUPS; i++) {
				backup = configPath.resolveSibling(configPath.getFileName() + ".broken" + (i == 1 ? "" : i));
				if (!Files.exists(backup)) {
					break;
				}
			}
			Files.copy(configPath, backup, StandardCopyOption.REPLACE_EXISTING);
			return true;
		} catch (IOException e) {
			LOGGER.warn("Could not back up the unreadable config {}, it stays as it is", configPath, e);
			return false;
		}
	}

	public void sanitize() {
		if (platform == null) {
			platform = FeedPlatform.fromUrl(startUrl);
		}
		if (layoutMode == null) layoutMode = LayoutMode.CARD;
		if (accentTheme == null) accentTheme = AccentTheme.YOUTUBE_RED;
		if (qualityPreset == null) qualityPreset = QualityPreset.BALANCED;
		posX = clampFloat(posX, 0.0f, 1.0f);
		posY = clampFloat(posY, 0.0f, 1.0f);
		hudWidth = clampInt(hudWidth, MIN_HUD_WIDTH, MAX_HUD_WIDTH);
		commentsWidth = clampInt(commentsWidth, MIN_COMMENTS_WIDTH, MAX_COMMENTS_WIDTH);
		backgroundOpacity = clampFloat(backgroundOpacity, 0.45f, 0.98f);
		browserFps = snapFps(browserFps);
		autoScrollDelayMs = clampInt(autoScrollDelayMs, 0, 3000);
		volume = clampFloat(volume, 0.0f, 1.0f);
		browserPath = browserPath == null ? "" : browserPath.trim();
		if (startUrl == null || startUrl.isBlank()) {
			startUrl = platform.feedUrl();
		}
	}

	/** Never null, even when the field was cleared by hand. */
	public FeedPlatform activePlatform() {
		FeedPlatform active = platform;
		return active != null ? active : FeedPlatform.YOUTUBE_SHORTS;
	}

	/** The saved start url when it belongs to the active platform, otherwise that platform's feed. */
	public String effectiveStartUrl() {
		FeedPlatform active = activePlatform();
		String url = startUrl == null ? "" : startUrl.trim();
		if (!url.contains("://")) {
			url = "https://" + url;
		}
		String lower = url.toLowerCase(Locale.ROOT);
		boolean web = lower.startsWith("https://") || lower.startsWith("http://");
		return web && active.ownsUrl(url) ? url : active.feedUrl();
	}

	public String layoutModeDisplayName() {
		if (layoutMode == LayoutMode.COMPACT_AUDIO) {
			return layoutMode.displayName();
		}
		return activePlatform().feedLabel();
	}

	public void save() {
		if (filePath == null) {
			return;
		}
		String savedBrowserPath = browserPathToSave();
		if (backupNeeded && Files.exists(filePath) && !backUp(filePath)) {
			return;
		}
		backupNeeded = false;
		sanitize();
		String json = toJson(savedBrowserPath);
		try {
			Path parent = filePath.getParent();
			if (parent != null) {
				Files.createDirectories(parent);
			}
			Path tempFile = filePath.resolveSibling(filePath.getFileName() + ".tmp");
			Files.writeString(tempFile, json, StandardCharsets.UTF_8);
			Files.move(tempFile, filePath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException atomicFailure) {
			try {
				Files.writeString(filePath, json, StandardCharsets.UTF_8);
			} catch (IOException e) {
				LOGGER.warn("Failed to save Doomscroll config to {}", filePath, e);
			}
		}
	}

	/** Takes over a browserPath that was edited in the file while the game runs. */
	public String refreshBrowserPath() {
		if (filePath != null) {
			browserPath = browserPathToSave();
			loadedBrowserPath = browserPath;
		}
		return browserPath;
	}

	/** Users fix this one by hand, also while the game runs; an edit that broke the file gets a backup. */
	private String browserPathToSave() {
		String current = browserPath == null ? "" : browserPath.trim();
		if (!current.equals(loadedBrowserPath) || !Files.exists(filePath)) {
			return current;
		}
		try {
			JsonElement onDisk = JsonParser.parseString(readText(filePath));
			JsonElement edited = onDisk.isJsonObject() ? onDisk.getAsJsonObject().get("browserPath") : null;
			if (edited != null && edited.isJsonPrimitive()) {
				return edited.getAsString().trim();
			}
		} catch (JsonParseException e) {
			backupNeeded = true;
		} catch (IOException e) {
			LOGGER.warn("Could not look for changes in {}", filePath, e);
		}
		return current;
	}

	private String toJson(String savedBrowserPath) {
		JsonObject out = GSON.toJsonTree(this).getAsJsonObject();
		out.addProperty("browserPath", savedBrowserPath);
		if (unknownKeys != null) {
			for (Map.Entry<String, JsonElement> entry : unknownKeys.entrySet()) {
				if (!out.has(entry.getKey())) {
					out.add(entry.getKey(), entry.getValue());
				}
			}
		}
		return GSON.toJson(out);
	}

	public void resetPosition() {
		posX = 0.985f;
		posY = 0.04f;
		hudWidth = DEFAULT_HUD_WIDTH;
		commentsWidth = DEFAULT_COMMENTS_WIDTH;
	}

	public int nextFpsCap() {
		return switch (browserFps) {
			case 24 -> 30;
			case 30 -> 60;
			default -> 24;
		};
	}

	public int nextAutoScrollDelayMs() {
		if (autoScrollDelayMs < 250) return 250;
		if (autoScrollDelayMs < 500) return 500;
		if (autoScrollDelayMs < 1000) return 1000;
		return 0;
	}

	public int backgroundArgb() {
		int alpha = clampInt(Math.round(backgroundOpacity * 255.0f), 115, 250);
		return (alpha << 24) | 0x0F0F0F;
	}

	private static int snapFps(int fps) {
		if (fps <= 26) return 24;
		if (fps <= 45) return 30;
		return 60;
	}

	private static int clampInt(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}

	private static float clampFloat(float value, float min, float max) {
		if (Float.isNaN(value) || Float.isInfinite(value)) {
			return min;
		}
		return Math.max(min, Math.min(max, value));
	}
}
