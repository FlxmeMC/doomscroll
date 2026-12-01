package dev.doomscrolling.browser;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * Parses the strings pages send through {@code window.__dsSend}. Everything in them comes from a web
 * page, so nothing is trusted: sizes are capped, types are coerced and only known keys are kept.
 */
public final class BridgeMessages {

	public static final int MAX_MESSAGE_CHARS = 4_000_000;
	public static final int MAX_STATE_CHARS = 64_000;
	public static final int MAX_COMMENTS = 400;
	public static final int MAX_REPLIES = 200;
	public static final int MAX_COMMENT_TEXT = 4_000;

	private static final int MAX_COMMENTS_JSON_CHARS = 1_500_000;
	private static final int MAX_ID = 200;
	private static final int MAX_LABEL = 200;
	private static final int MAX_TITLE = 600;
	private static final int MAX_URL = 2_048;
	private static final Pattern SPACES = Pattern.compile("\\s+");
	private static final Set<String> EVENTS = Set.of("liked", "unliked", "signin_required", "end");
	private static final Set<String> UI_ACTIONS = Set.of("close", "loadMore", "replies", "sort", "retry", "signIn");

	public sealed interface Message permits State, Comments, Event, Ui, Debug {
	}

	public record State(ShortsState state) implements Message {
	}

	/** json is rebuilt from known keys only, ready to hand to the comments page. */
	public record Comments(String videoId, boolean open, boolean loading, int itemCount, String sort, JsonArray sorts,
			String json) implements Message {
	}

	public record Event(String name) implements Message {
	}

	public record Ui(String action, String id) implements Message {
	}

	public record Debug(String text) implements Message {
	}

	private BridgeMessages() {
	}

	/** Returns null for anything that is not a well-formed known message. */
	public static Message parse(String raw, long nowNanos) {
		if (raw == null || raw.isEmpty() || raw.length() > MAX_MESSAGE_CHARS) {
			return null;
		}
		try {
			JsonElement element = JsonParser.parseString(raw);
			if (!element.isJsonObject()) {
				return null;
			}
			JsonObject obj = element.getAsJsonObject();
			return switch (string(obj, "k", 16)) {
				case "state" -> raw.length() > MAX_STATE_CHARS ? null : new State(parseState(obj, nowNanos));
				case "comments" -> parseComments(obj);
				case "event" -> parseEvent(obj);
				case "ui" -> parseUi(obj);
				case "debug" -> new Debug(string(obj, "msg", 600));
				default -> null;
			};
		} catch (RuntimeException | StackOverflowError e) {
			return null;
		}
	}

	private static ShortsState parseState(JsonObject obj, long nowNanos) {
		String url = string(obj, "url", MAX_URL);
		float rate = (float) number(obj, "r", 1.0);
		return new ShortsState(
				string(obj, "id", MAX_ID),
				singleLine(string(obj, "title", MAX_TITLE)),
				singleLine(string(obj, "channel", MAX_LABEL)),
				httpsUrl(obj, "avatar"),
				Math.max(0.0, number(obj, "t", 0.0)),
				Math.max(0.0, number(obj, "d", 0.0)),
				nowNanos,
				rate > 0.05f && rate <= 16.0f ? rate : 1.0f,
				bool(obj, "p", true),
				bool(obj, "m", false),
				bool(obj, "l", false),
				bool(obj, "s", false),
				bool(obj, "sh", ShortsState.isFeedUrl(url)),
				false,
				bool(obj, "b", false),
				bool(obj, "vr", false),
				bool(obj, "bg", false),
				singleLine(string(obj, "likes", 40)),
				singleLine(string(obj, "commentsCount", 40)),
				url
		);
	}

	private static Event parseEvent(JsonObject obj) {
		String name = string(obj, "name", 40);
		return EVENTS.contains(name) ? new Event(name) : null;
	}

	private static Ui parseUi(JsonObject obj) {
		String action = string(obj, "a", 40);
		return UI_ACTIONS.contains(action) ? new Ui(action, string(obj, "id", MAX_ID)) : null;
	}

	private static Comments parseComments(JsonObject obj) {
		JsonObject out = new JsonObject();
		String videoId = string(obj, "id", MAX_ID);
		boolean open = bool(obj, "open", false);
		boolean loading = bool(obj, "loading", false);
		out.addProperty("k", "comments");
		out.addProperty("id", videoId);
		out.addProperty("open", open);
		out.addProperty("loading", loading);
		out.addProperty("signIn", bool(obj, "signIn", false));
		out.addProperty("disabled", bool(obj, "disabled", false));
		out.add("error", errorValue(obj.get("error")));
		out.addProperty("total", singleLine(string(obj, "total", 60)));
		String selected = string(obj, "sort", MAX_LABEL);
		out.addProperty("sort", selected);
		JsonArray sorts = new JsonArray();
		for (JsonElement el : array(obj, "sorts")) {
			if (sorts.size() >= 8) break;
			if (!el.isJsonObject()) continue;
			JsonObject sort = new JsonObject();
			sort.addProperty("id", string(el.getAsJsonObject(), "id", MAX_LABEL));
			sort.addProperty("label", singleLine(string(el.getAsJsonObject(), "label", 80)));
			sorts.add(sort);
		}
		out.add("sorts", sorts);
		out.addProperty("hasMore", bool(obj, "hasMore", false));

		int[] budget = {MAX_COMMENTS_JSON_CHARS};
		JsonArray items = items(array(obj, "items"), MAX_COMMENTS, true, budget);
		out.add("items", items);
		return new Comments(videoId, open, loading, items.size(), selected, sorts, out.toString());
	}

	private static JsonArray items(JsonArray source, int limit, boolean topLevel, int[] budget) {
		JsonArray out = new JsonArray();
		for (JsonElement el : source) {
			if (out.size() >= limit || budget[0] <= 0) break;
			if (!el.isJsonObject()) continue;
			JsonObject in = el.getAsJsonObject();
			String text = string(in, "text", MAX_COMMENT_TEXT).strip();
			String author = singleLine(string(in, "author", MAX_LABEL));
			if (text.isEmpty() && author.isEmpty()) continue;
			JsonObject item = new JsonObject();
			item.addProperty("id", string(in, "id", MAX_ID));
			item.addProperty("author", author);
			item.addProperty("handle", singleLine(string(in, "handle", MAX_LABEL)));
			item.addProperty("avatar", httpsUrl(in, "avatar"));
			item.addProperty("text", text);
			item.add("likes", scalar(in.get("likes")));
			item.add("time", scalar(in.get("time")));
			for (String flag : new String[] {"pinned", "hearted", "creator", "verified", "edited"}) {
				item.addProperty(flag, bool(in, flag, false));
			}
			budget[0] -= 360 + text.length() + author.length();
			if (topLevel) {
				item.add("replyCount", scalar(in.get("replyCount")));
				item.add("replies", items(array(in, "replies"), MAX_REPLIES, false, budget));
				item.addProperty("repliesOpen", bool(in, "repliesOpen", false));
				item.addProperty("repliesLoading", bool(in, "repliesLoading", false));
				item.addProperty("repliesHasMore", bool(in, "repliesHasMore", false));
			}
			out.add(item);
		}
		return out;
	}

	private static JsonElement errorValue(JsonElement el) {
		if (el == null || !el.isJsonPrimitive()) {
			return new JsonPrimitive("");
		}
		JsonPrimitive p = el.getAsJsonPrimitive();
		return p.isBoolean() ? p : new JsonPrimitive(clip(p.getAsString(), 300));
	}

	/** Counts and times may be numbers or preformatted labels; both pass through, capped. */
	private static JsonElement scalar(JsonElement el) {
		if (el == null || !el.isJsonPrimitive()) {
			return new JsonPrimitive("");
		}
		JsonPrimitive p = el.getAsJsonPrimitive();
		if (p.isNumber()) {
			double v = p.getAsDouble();
			return Double.isNaN(v) || Double.isInfinite(v) ? new JsonPrimitive("") : new JsonPrimitive((long) v);
		}
		return new JsonPrimitive(singleLine(clip(p.getAsString(), 60)));
	}

	private static JsonArray array(JsonObject obj, String key) {
		JsonElement el = obj.get(key);
		return el != null && el.isJsonArray() ? el.getAsJsonArray() : new JsonArray();
	}

	private static String httpsUrl(JsonObject obj, String key) {
		JsonElement el = obj.get(key);
		if (el == null || !el.isJsonPrimitive()) {
			return "";
		}
		String url = el.getAsString();
		return url.length() <= MAX_URL && url.startsWith("https://") ? url : "";
	}

	private static String string(JsonObject obj, String key, int max) {
		JsonElement el = obj.get(key);
		return el != null && el.isJsonPrimitive() ? clip(el.getAsString(), max) : "";
	}

	private static double number(JsonObject obj, String key, double fallback) {
		JsonElement el = obj.get(key);
		if (el == null || !el.isJsonPrimitive()) {
			return fallback;
		}
		try {
			double v = el.getAsDouble();
			return Double.isNaN(v) || Double.isInfinite(v) ? fallback : v;
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	private static boolean bool(JsonObject obj, String key, boolean fallback) {
		JsonElement el = obj.get(key);
		if (el == null || !el.isJsonPrimitive()) {
			return fallback;
		}
		JsonPrimitive p = el.getAsJsonPrimitive();
		if (p.isNumber()) {
			return p.getAsDouble() != 0.0;
		}
		return p.getAsBoolean();
	}

	private static String clip(String value, int max) {
		if (value.length() <= max) {
			return value;
		}
		int end = Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max;
		return value.substring(0, end);
	}

	private static String singleLine(String value) {
		return value.isEmpty() ? value : SPACES.matcher(value).replaceAll(" ").strip();
	}

	/** Drops characters the Minecraft font has no glyphs for (emoji, joiners, variation selectors). */
	public static String sanitizeForMinecraftFont(String input) {
		if (input == null || input.isEmpty()) {
			return "";
		}
		StringBuilder sb = new StringBuilder(input.length());
		int i = 0;
		while (i < input.length()) {
			int cp = input.codePointAt(i);
			i += Character.charCount(cp);
			if (cp > 0xFFFF || cp == 0x200D || cp == 0xFE0F || cp == 0xFE0E || cp == 0x00A7
					|| Character.isSurrogate((char) cp)
					|| Character.getType(cp) == Character.FORMAT
					|| (cp >= 0x2600 && cp <= 0x27BF)) {
				continue;
			}
			sb.appendCodePoint(Character.isISOControl(cp) ? ' ' : cp);
		}
		return SPACES.matcher(sb).replaceAll(" ").strip();
	}
}
