package dev.doomscrolling.browser;

import dev.doomscrolling.config.DoomscrollingConfig.FeedPlatform;

import java.util.Locale;

public record ShortsState(
		String videoId,
		String title,
		String channel,
		String avatar,
		double currentTimeSec,
		double durationSec,
		long capturedAtNanos,
		float playbackRate,
		boolean paused,
		boolean muted,
		boolean liked,
		boolean signedIn,
		boolean onShortsPage,
		boolean loading,
		boolean buffering,
		boolean videoReady,
		boolean botGateDetected,
		String likes,
		String commentsCount,
		String currentUrl
) {

	public static final ShortsState INITIAL = initialFor(FeedPlatform.YOUTUBE_SHORTS);

	public static ShortsState initialFor(FeedPlatform platform) {
		FeedPlatform active = platform != null ? platform : FeedPlatform.YOUTUBE_SHORTS;
		return new ShortsState(
				"",
				active.displayName(),
				"Loading...",
				"",
				0.0,
				0.0,
				0L,
				1.0f,
				true,
				false,
				false,
				false,
				true,
				true,
				false,
				false,
				false,
				"",
				"",
				active.feedUrl()
		);
	}

	public double interpolatedTimeSec(long nowNanos) {
		if (durationSec <= 0.0) {
			return Math.max(0.0, currentTimeSec);
		}
		if (paused || buffering || loading || capturedAtNanos <= 0L) {
			return clamp(currentTimeSec, 0.0, durationSec);
		}
		double elapsedSec = Math.max(0.0, (nowNanos - capturedAtNanos) / 1_000_000_000.0);
		double rate = playbackRate > 0.05f ? playbackRate : 1.0;
		return clamp(currentTimeSec + elapsedSec * rate, 0.0, durationSec);
	}

	public float interpolatedProgress(long nowNanos) {
		if (durationSec <= 0.05) {
			return 0.0f;
		}
		return (float) clamp(interpolatedTimeSec(nowNanos) / durationSec, 0.0, 1.0);
	}

	public String displayTitle() {
		if (title != null && !title.isBlank()) {
			return title;
		}
		FeedPlatform platform = FeedPlatform.ownerOf(currentUrl);
		if (isSignInUrl(currentUrl)) {
			return (platform != null ? platform.shortName() : "Google") + " Sign-In";
		}
		FeedPlatform shown = platform != null ? platform : FeedPlatform.YOUTUBE_SHORTS;
		return loading ? "Loading " + shown.feedLabel() + "..." : shown.displayName();
	}

	public String displayChannel() {
		if (channel != null && !channel.isBlank()) {
			return channel;
		}
		if (!onShortsPage && isSignInUrl(currentUrl)) {
			return "Local account session";
		}
		return signedIn ? FeedPlatform.fromUrl(currentUrl).displayName() : "Guest";
	}

	public ShortsState withUrl(String url, boolean isLoading) {
		return new ShortsState(
				videoId, title, channel, avatar, currentTimeSec, durationSec, capturedAtNanos, playbackRate,
				paused, muted, liked, signedIn, isFeedUrl(url), isLoading, buffering, videoReady, botGateDetected,
				likes, commentsCount, url == null ? "" : url
		);
	}

	/** Same video, different pause flag, with the clock restarted from the interpolated position. */
	public ShortsState withPaused(boolean nowPaused, long nowNanos) {
		return new ShortsState(
				videoId, title, channel, avatar, interpolatedTimeSec(nowNanos), durationSec, nowNanos, playbackRate,
				nowPaused, muted, liked, signedIn, onShortsPage, loading, buffering, videoReady, botGateDetected,
				likes, commentsCount, currentUrl
		);
	}

	public ShortsState withTime(double timeSec, long nowNanos) {
		return new ShortsState(
				videoId, title, channel, avatar, clamp(timeSec, 0.0, Math.max(0.0, durationSec)), durationSec, nowNanos, playbackRate,
				paused, muted, liked, signedIn, onShortsPage, loading, buffering, videoReady, botGateDetected,
				likes, commentsCount, currentUrl
		);
	}

	public ShortsState withLiked(boolean nowLiked) {
		return new ShortsState(
				videoId, title, channel, avatar, currentTimeSec, durationSec, capturedAtNanos, playbackRate,
				paused, muted, nowLiked, signedIn, onShortsPage, loading, buffering, videoReady, botGateDetected,
				likes, commentsCount, currentUrl
		);
	}

	public static boolean isShortsUrl(String url) {
		return FeedPlatform.YOUTUBE_SHORTS.ownsUrl(url) && pathOf(url).startsWith("/shorts");
	}

	public static boolean isInstagramUrl(String url) {
		return FeedPlatform.INSTAGRAM_REELS.ownsUrl(url);
	}

	public static boolean isReelsUrl(String url) {
		if (!isInstagramUrl(url)) {
			return false;
		}
		String path = pathOf(url) + "/";
		if (path.startsWith("/reels/audio/")) {
			return false;
		}
		return path.startsWith("/reels/") || path.contains("/reel/");
	}

	public static boolean isTikTokFeedUrl(String url) {
		if (!FeedPlatform.TIKTOK_FOR_YOU.ownsUrl(url)) {
			return false;
		}
		String path = pathOf(url);
		return path.equals("/") || path.endsWith("/foryou") || path.endsWith("/following") || path.contains("/video/");
	}

	public static boolean isFeedUrl(String url) {
		return isShortsUrl(url) || isReelsUrl(url) || isTikTokFeedUrl(url);
	}

	public static boolean isSignInUrl(String url) {
		if (url == null || url.isEmpty()) {
			return false;
		}
		if (FeedPlatform.hostOf(url).equals("accounts.google.com")) {
			return true;
		}
		String path = pathOf(url);
		if (isInstagramUrl(url)) {
			return path.startsWith("/accounts/login")
					|| path.startsWith("/accounts/emailsignup")
					|| path.startsWith("/challenge")
					|| path.startsWith("/two_factor");
		}
		return FeedPlatform.TIKTOK_FOR_YOU.ownsUrl(url) && (path.startsWith("/login") || path.startsWith("/signup"));
	}

	/** Lower-case path without query or trailing slash (the root stays "/"). */
	static String pathOf(String url) {
		if (url == null) {
			return "/";
		}
		int start = url.indexOf("://");
		int slash = url.indexOf('/', start >= 0 ? start + 3 : 0);
		if (slash < 0) {
			return "/";
		}
		int end = url.length();
		for (int i = slash; i < url.length(); i++) {
			char c = url.charAt(i);
			if (c == '?' || c == '#') {
				end = i;
				break;
			}
		}
		while (end > slash + 1 && url.charAt(end - 1) == '/') {
			end--;
		}
		return url.substring(slash, end).toLowerCase(Locale.ROOT);
	}

	public static String formatTimestamp(double seconds) {
		if (Double.isNaN(seconds) || Double.isInfinite(seconds) || seconds < 0.0) {
			return "0:00";
		}
		int total = (int) Math.floor(seconds);
		int mins = total / 60;
		int secs = total % 60;
		return secs < 10 ? mins + ":0" + secs : mins + ":" + secs;
	}

	private static double clamp(double value, double min, double max) {
		if (Double.isNaN(value) || Double.isInfinite(value)) {
			return min;
		}
		return Math.max(min, Math.min(max, value));
	}

	/**
	 * Follows one load of the feed page: which messages already come from the new document, when the page was last
	 * heard from and whether the site blocks playback. Thread safe; all times are monotonic milliseconds.
	 */
	public static final class FeedMonitor {

		private static final long GATE_STABLE_MS = 900L;
		private static final long LOADING_TIMEOUT_MS = 12_000L;

		private boolean awaitingDocument;
		private boolean heard;
		private boolean loaded;
		private long loadedAtMs;
		private long startedMs;
		private long aliveMs;
		private long gateSinceMs;
		private int serial;

		/** A new load was requested. Until its document arrives everything still comes from the old one. */
		public synchronized void begin(long now) {
			awaitingDocument = true;
			restart(now);
		}

		/** The page is gone; the next thing that counts is a new document. */
		public synchronized void expectDocument() {
			awaitingDocument = true;
		}

		/** Starts over without discarding messages. */
		public synchronized void restart(long now) {
			serial++;
			heard = false;
			loaded = false;
			gateSinceMs = 0L;
			startedMs = now;
			aliveMs = now;
		}

		public synchronized void documentArrived(long now) {
			if (awaitingDocument) {
				awaitingDocument = false;
				restart(now);
			}
		}

		public synchronized boolean acceptsMessages() {
			return !awaitingDocument;
		}

		/** Silence before this moment was expected (asleep, engine not ready). */
		public synchronized void excuseSilence(long now) {
			aliveMs = now;
			if (!loaded) {
				startedMs = now;
			}
		}

		public synchronized void onState(boolean gated, boolean videoReady, long now) {
			heard = true;
			aliveMs = now;
			if (!gated) {
				gateSinceMs = 0L;
			} else if (gateSinceMs == 0L) {
				gateSinceMs = now;
			}
			if (gated || videoReady) {
				markLoaded(now);
			}
		}

		/** A page that talks but never gets a video is shown as it is after a while. */
		public synchronized void expireLoading(long now) {
			if (heard && now - startedMs > LOADING_TIMEOUT_MS) {
				markLoaded(now);
			}
		}

		private void markLoaded(long now) {
			if (!loaded) {
				loaded = true;
				loadedAtMs = now;
			}
		}

		/** The site shows a login, age or captcha wall. Its video may well be loaded behind that. */
		public synchronized boolean gated(long now) {
			return gateSinceMs != 0L && now - gateSinceMs >= GATE_STABLE_MS;
		}

		public synchronized boolean loaded() {
			return loaded;
		}

		public synchronized long loadedAtMs() {
			return loadedAtMs;
		}

		/** Time since the page was last heard from. */
		public synchronized long silentMs(long now) {
			return now - aliveMs;
		}

		public synchronized int serial() {
			return serial;
		}
	}
}
