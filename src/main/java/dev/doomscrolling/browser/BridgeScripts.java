package dev.doomscrolling.browser;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.doomscrolling.config.DoomscrollingConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Loads the page scripts from the jar and builds the small scripts Java runs in the pages. */
public final class BridgeScripts {

	public static final List<String> FILES = List.of("common.js", "youtube.js", "instagram.js", "tiktok.js");

	private static final Logger LOGGER = LoggerFactory.getLogger("doomscrolling");
	private static final String ROOT = "/assets/doomscrolling/";
	private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

	private static volatile String bridgeSource;
	private static volatile String commentsHtml;

	private BridgeScripts() {
	}

	/** The document-start script for the feed page. */
	public static String initScript(DoomscrollingConfig config) {
		String source = bridgeSource;
		if (source == null) {
			source = joinSources(name -> readResource("bridge/" + name));
			bridgeSource = source;
		}
		return initScript(config, source);
	}

	static String initScript(DoomscrollingConfig config, String source) {
		return "if(window.top===window){window.__dsConfig=" + configJson(config) + ";}\n" + source;
	}

	static String joinSources(Function<String, String> reader) {
		StringBuilder sb = new StringBuilder(64 * 1024);
		for (String name : FILES) {
			String source = reader.apply(name);
			if (source == null || source.isBlank()) {
				LOGGER.error("Missing Doomscroll page script {}", name);
				continue;
			}
			sb.append("try{\n").append(source).append("\n}catch(e){try{console.error('[doomscroll] ")
					.append(name).append("',e);}catch(_){}}\n");
		}
		return sb.toString();
	}

	public static String commentsHtml() {
		String html = commentsHtml;
		if (html == null) {
			html = readResource("comments/index.html");
			if (html == null) {
				LOGGER.error("Missing the Doomscroll comments page");
				html = "<!doctype html><meta charset=utf-8><style>body{background:#0f0f0f}</style>";
			}
			commentsHtml = html;
		}
		return html;
	}

	public static String configJson(DoomscrollingConfig config) {
		JsonObject obj = new JsonObject();
		obj.addProperty("showCaption", config.layoutMode == DoomscrollingConfig.LayoutMode.CARD);
		obj.addProperty("autoScroll", config.autoScroll);
		obj.addProperty("autoScrollDelayMs", Math.max(0, config.autoScrollDelayMs));
		obj.addProperty("volume", Math.round(clamp01(config.volume) * 1000.0f) / 1000.0);
		obj.addProperty("muted", config.muted);
		obj.addProperty("subtitles", config.subtitles);
		return escapeForScript(obj.toString());
	}

	public static String configure(DoomscrollingConfig config) {
		return "(function(c){window.__dsConfig=Object.assign(window.__dsConfig||{},c);"
				+ "if(window.__doomscrolling)window.__doomscrolling.configure(c);})(" + configJson(config) + ")";
	}

	/** Calls a bridge method when the bridge is installed. Arguments: Boolean, Number or String. */
	public static String bridgeCall(String method, Object... args) {
		return call("__doomscrolling", method, args);
	}

	/**
	 * Re-opens comments on a freshly loaded page (full reloads reset the page-side state)
	 * without restarting them on pages where they are already open.
	 */
	public static String commentsResync() {
		return "(function(b){if(b&&b.isCommentsOpen&&!b.isCommentsOpen())b.setCommentsOpen(true);})(window.__doomscrolling)";
	}

	/**
	 * Waits for the comments page to be ready, then hands it a JSON payload; the newest call per method wins.
	 * A revision above zero is left in {@code window.__dsRev} once delivered.
	 */
	public static String commentsCall(String method, String json, int revision) {
		requireIdentifier(method);
		return "(function(){const q=window.__dsPending=window.__dsPending||{};"
				+ "q." + method + "=" + quote(json) + ";"
				+ "let n=0;(function run(){const c=window.__dsComments;"
				+ "if(!c){if(n++<100)setTimeout(run,60);return;}"
				+ "const j=q." + method + ";if(j===undefined)return;delete q." + method + ";"
				+ "c." + method + "(JSON.parse(j));"
				+ (revision > 0 ? "window.__dsRev=" + revision + ";" : "")
				+ "})();})()";
	}

	public static String commentsRevision() {
		return "String(window.__dsRev||0)";
	}

	public static String commentsScroll(double cssPixels) {
		return call("__dsComments", "scrollBy", cssPixels);
	}

	private static String call(String target, String method, Object... args) {
		requireIdentifier(method);
		StringBuilder sb = new StringBuilder(96);
		sb.append("if(window.").append(target).append(")window.").append(target).append('.').append(method).append('(');
		for (int i = 0; i < args.length; i++) {
			if (i > 0) sb.append(',');
			sb.append(literal(args[i]));
		}
		return sb.append(");").toString();
	}

	private static String literal(Object value) {
		if (value == null) return "null";
		if (value instanceof Boolean b) return b.toString();
		if (value instanceof Number n) {
			double d = n.doubleValue();
			if (Double.isNaN(d) || Double.isInfinite(d)) return "0";
			return d == Math.rint(d) && Math.abs(d) < 1e15 ? Long.toString((long) d) : Double.toString(d);
		}
		return quote(value.toString());
	}

	/** A JavaScript string literal that is also safe inside html. */
	public static String quote(String value) {
		return escapeForScript(new JsonPrimitive(value == null ? "" : value).toString());
	}

	private static String escapeForScript(String json) {
		StringBuilder sb = null;
		for (int i = 0; i < json.length(); i++) {
			char c = json.charAt(i);
			boolean escape = c == '<' || c == '>' || c == ' ' || c == ' ' || isLoneSurrogate(json, i);
			if (escape && sb == null) {
				sb = new StringBuilder(json.length() + 64).append(json, 0, i);
			}
			if (sb != null) {
				if (escape) {
					sb.append(String.format("\\u%04x", (int) c));
				} else {
					sb.append(c);
				}
			}
		}
		return sb == null ? json : sb.toString();
	}

	private static boolean isLoneSurrogate(String s, int i) {
		char c = s.charAt(i);
		if (Character.isHighSurrogate(c)) {
			return i + 1 >= s.length() || !Character.isLowSurrogate(s.charAt(i + 1));
		}
		return Character.isLowSurrogate(c) && (i == 0 || !Character.isHighSurrogate(s.charAt(i - 1)));
	}

	private static void requireIdentifier(String method) {
		if (!IDENTIFIER.matcher(method).matches()) {
			throw new IllegalArgumentException("Not a method name: " + method);
		}
	}

	private static String readResource(String path) {
		try (InputStream in = BridgeScripts.class.getResourceAsStream(ROOT + path)) {
			return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			LOGGER.error("Could not read {}", path, e);
			return null;
		}
	}

	private static float clamp01(float value) {
		return Float.isNaN(value) ? 0.0f : Math.max(0.0f, Math.min(1.0f, value));
	}
}
