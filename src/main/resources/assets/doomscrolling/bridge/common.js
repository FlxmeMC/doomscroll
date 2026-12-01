// Shared helpers for the site bridges. Injected before any page script runs, so the document may still be empty here.
(function () {
	'use strict';
	if (window.top !== window || window.__dsCommon) return;
	if (!/^https?:$/.test(location.protocol)) return;

	const MAX_ITEMS = 400;
	const MAX_REPLIES = 200;
	const MAX_TEXT = 4000;
	const MAX_COMMENTS_CHARS = 900000;
	const MAX_TAP_CHARS = 12000000;
	const host = String(location.hostname || '').toLowerCase();

	// ------------------------------------------------------------------ errors and messages

	const debugTimes = new Map();

	function send(kind, obj) {
		try {
			if (typeof window.__dsSend !== 'function') return false;
			window.__dsSend(JSON.stringify(Object.assign({k: kind}, obj || {})));
			return true;
		} catch (_) {
			return false;
		}
	}

	// At most one message per distinct text every 10 seconds.
	function debug(msg) {
		const text = String(msg).slice(0, 500);
		const now = Date.now();
		if (now - (debugTimes.get(text) || 0) < 10000) return;
		if (debugTimes.size > 200) debugTimes.clear();
		debugTimes.set(text, now);
		send('debug', {msg: text});
	}

	// Tells the mod that the page is about to show another video, so it can slide there. Call right before scrolling.
	// settled says whether the new video is what the page draws; left out, that is the case at once.
	function swipe(dir, settled) {
		const send = window.__dsSend;
		if (typeof send !== 'function') return;
		send('ds:swipe:' + (dir < 0 ? -1 : 1));
		const until = performance.now() + 900;
		const check = () => {
			if (settled && performance.now() < until && !safe(settled, true)) requestAnimationFrame(check);
			// Frames drawn after this animation frame show the new video.
			else send('ds:swipe:@' + (performance.timeOrigin + performance.now() + 1));
		};
		requestAnimationFrame(check);
	}

	function event(name, extra) {
		send('event', Object.assign({name: name}, extra || {}));
	}

	function safe(fn, fallback) {
		try {
			return fn();
		} catch (e) {
			debug('error: ' + (e && e.stack ? e.stack.slice(0, 400) : e));
			return fallback;
		}
	}

	// setInterval that never throws and does nothing while the page is hidden.
	function loop(fn, ms) {
		return setInterval(() => {
			if (document.hidden) return;
			safe(fn);
		}, ms);
	}

	// The returned function gives the time that passed unnoticed (frozen or hidden page) since its last call, else 0.
	function createGapClock() {
		let last = performance.now();
		return () => {
			const now = performance.now();
			const gap = now - last;
			last = now;
			return gap > 2000 ? gap : 0;
		};
	}

	// Stops automatic requests to an api that refuses them: one minute, doubling up to 15.
	function createBackoff() {
		let fails = 0;
		let until = -1e9;
		return {
			fail() {
				until = performance.now() + Math.min(900000, 60000 * Math.pow(2, fails++));
			},
			ok() {
				fails = 0;
				until = -1e9;
			},
			waiting() {
				return performance.now() < until;
			}
		};
	}

	// ------------------------------------------------------------------ config

	const config = {
		showCaption: true,
		autoScroll: true,
		autoScrollDelayMs: 250,
		volume: 0.65,
		muted: false,
		subtitles: false
	};
	const configListeners = [];

	function clamp(v, lo, hi) {
		return Math.max(lo, Math.min(hi, v));
	}

	function mergeConfig(next) {
		if (!next || typeof next !== 'object') return;
		for (const key of ['showCaption', 'autoScroll', 'muted', 'subtitles']) {
			if (key in next) config[key] = !!next[key];
		}
		if ('autoScrollDelayMs' in next) config.autoScrollDelayMs = clamp(Number(next.autoScrollDelayMs) || 0, 0, 60000);
		if ('volume' in next) {
			const v = Number(next.volume);
			config.volume = Number.isFinite(v) ? clamp(v, 0, 1) : config.volume;
		}
	}

	function configure(next) {
		mergeConfig(next);
		safe(() => setAttr('data-ds-cc', config.subtitles ? '1' : '0'));
		for (const l of configListeners) safe(() => l(config));
		safe(enforceAudio);
		safe(renderCaption);
	}

	function onConfig(listener) {
		configListeners.push(listener);
	}

	// ------------------------------------------------------------------ document helpers

	// Runs cb as soon as <html> exists (init scripts run before the parser creates it).
	function whenRoot(cb) {
		if (document.documentElement) {
			safe(cb);
			return;
		}
		const mo = new MutationObserver(() => {
			if (!document.documentElement) return;
			mo.disconnect();
			safe(cb);
		});
		mo.observe(document, {childList: true});
	}

	function whenBody(cb) {
		if (document.body) {
			safe(cb);
			return;
		}
		const mo = new MutationObserver(() => {
			if (!document.body) return;
			mo.disconnect();
			safe(cb);
		});
		mo.observe(document, {childList: true, subtree: true});
	}

	function setAttr(name, value) {
		whenRoot(() => {
			if (document.documentElement.getAttribute(name) !== value) document.documentElement.setAttribute(name, value);
		});
	}

	// Adds a stylesheet; falls back to a constructed sheet when the page CSP blocks inline styles. Same id replaces.
	const constructed = new Map();
	let styleCount = 0;

	function dsStyle(css, id) {
		const styleId = id || 'ds-style-' + (++styleCount);
		const apply = () => {
			let el = document.getElementById(styleId);
			if (!el) {
				el = document.createElement('style');
				el.id = styleId;
				el.setAttribute('data-ds', '1');
				(document.head || document.documentElement).appendChild(el);
			}
			if (el.textContent !== css) el.textContent = css;
			const blocked = !el.sheet || (css.trim() && el.sheet.cssRules.length === 0);
			if (blocked && typeof CSSStyleSheet === 'function' && 'adoptedStyleSheets' in document) {
				let sheet = constructed.get(styleId);
				if (!sheet) {
					sheet = new CSSStyleSheet();
					constructed.set(styleId, sheet);
				}
				sheet.replaceSync(css);
				if (!document.adoptedStyleSheets.includes(sheet)) {
					document.adoptedStyleSheets = document.adoptedStyleSheets.concat(sheet);
				}
			}
		};
		whenRoot(() => {
			apply();
			// Pages that rebuild <head> can drop the element.
			document.addEventListener('DOMContentLoaded', () => safe(apply));
			window.addEventListener('load', () => safe(apply));
		});
	}

	function isShown(el) {
		if (!el || !el.isConnected) return false;
		const r = el.getBoundingClientRect();
		if (r.width <= 0 || r.height <= 0) return false;
		const s = getComputedStyle(el);
		return s.display !== 'none' && s.visibility !== 'hidden';
	}

	// Like isShown, but also false inside something transparent, such as a dialog that is fading out.
	function isVisible(el) {
		return isShown(el) && (typeof el.checkVisibility !== 'function' || el.checkVisibility({opacityProperty: true, visibilityProperty: true}));
	}

	// Area of the element inside the viewport, 0..1 of the viewport.
	function visibleRatio(el) {
		if (!el) return 0;
		const r = el.getBoundingClientRect();
		const w = Math.max(0, Math.min(r.right, innerWidth) - Math.max(r.left, 0));
		const h = Math.max(0, Math.min(r.bottom, innerHeight) - Math.max(r.top, 0));
		return (w * h) / Math.max(1, innerWidth * innerHeight);
	}

	function mostVisible(elements) {
		let best = null;
		let bestRatio = 0;
		for (const el of elements) {
			const ratio = visibleRatio(el);
			if (ratio > bestRatio) {
				best = el;
				bestRatio = ratio;
			}
		}
		return best;
	}

	// ------------------------------------------------------------------ text and numbers

	function oneLine(text, max) {
		const s = String(text == null ? '' : text).replace(/\s+/g, ' ').trim();
		return clip(s, max || 200);
	}

	// Cuts without splitting a surrogate pair.
	function clip(text, max) {
		const s = String(text == null ? '' : text);
		if (s.length <= max) return s;
		let end = max;
		const code = s.charCodeAt(end - 1);
		if (code >= 0xD800 && code <= 0xDBFF) end--;
		return s.slice(0, end);
	}

	// 1234 gives 1.2K. Other strings pass through unchanged.
	function formatCount(n) {
		if (n == null || n === '') return '';
		if (typeof n === 'string' && !/^\d+$/.test(n)) return n;
		const v = Number(n);
		if (!Number.isFinite(v) || v < 0) return '';
		const unit = (x, s) => (x >= 100 ? Math.floor(x) : Math.floor(x * 10) / 10) + s;
		if (v < 1000) return String(Math.floor(v));
		if (v < 1e6) return unit(v / 1e3, 'K');
		if (v < 1e9) return unit(v / 1e6, 'M');
		return unit(v / 1e9, 'B');
	}

	// "1.2K", "3,4 Mio." and "1234" to a number, -1 when unknown. Only used for ordering and reply counts.
	function parseCount(text) {
		if (typeof text === 'number') return text;
		const m = String(text || '').replace(/\s/g, ' ').match(/(\d[\d.,]*) ?([A-Za-z]*)/);
		if (!m) return -1;
		const suffix = m[2].toLowerCase();
		let mult = 1;
		if (/^(k|tsd|rb|mil)$/.test(suffix)) mult = 1e3;
		else if (/^(m|mio|mn|jt)$/.test(suffix)) mult = 1e6;
		else if (/^(b|mrd|md)$/.test(suffix)) mult = 1e9;
		if (mult === 1) return parseInt(m[1].replace(/[.,]/g, ''), 10);
		return Math.round(parseFloat(m[1].replace(',', '.')) * mult);
	}

	// Epoch seconds, epoch milliseconds or an ISO string to "3d".
	function timeAgo(ts) {
		let ms = typeof ts === 'string' && !/^\d+$/.test(ts) ? Date.parse(ts) : Number(ts);
		if (!Number.isFinite(ms) || ms <= 0) return '';
		if (ms < 1e11) ms *= 1000;
		const s = Math.max(0, (Date.now() - ms) / 1000);
		if (s < 60) return Math.floor(s) + 's';
		if (s < 3600) return Math.floor(s / 60) + 'm';
		if (s < 86400) return Math.floor(s / 3600) + 'h';
		if (s < 604800) return Math.floor(s / 86400) + 'd';
		if (s < 2629800) return Math.floor(s / 604800) + 'w';
		if (s < 31557600) return Math.floor(s / 2629800) + 'mo';
		return Math.floor(s / 31557600) + 'y';
	}

	function formatTime(sec) {
		const s = Math.max(0, Math.floor(Number(sec) || 0));
		return Math.floor(s / 60) + ':' + String(s % 60).padStart(2, '0');
	}

	// Depth first search through JSON, calls visit(object, key) for every object. Return true from visit to stop descending.
	function walk(root, visit, maxNodes) {
		const stack = [[root, '']];
		let left = maxNodes || 200000;
		while (stack.length && left-- > 0) {
			const [node, key] = stack.pop();
			if (!node || typeof node !== 'object') continue;
			const isArray = Array.isArray(node);
			if (!isArray && visit(node, key) === true) continue;
			const keys = Object.keys(node);
			for (let i = keys.length - 1; i >= 0; i--) {
				const child = node[keys[i]];
				if (child && typeof child === 'object') stack.push([child, isArray ? key : keys[i]]);
			}
		}
	}

	// Every value stored under the property name, in document order.
	function findAll(root, name, limit) {
		const out = [];
		const max = limit || 10000;
		walk(root, (node) => {
			if (out.length < max && Object.prototype.hasOwnProperty.call(node, name)) out.push(node[name]);
			return out.length >= max;
		});
		return out;
	}

	// ------------------------------------------------------------------ network tap

	const taps = [];
	let tapInstalled = false;

	function tapMatches(url) {
		for (const t of taps) {
			t.regex.lastIndex = 0;
			if (t.regex.test(url)) return true;
		}
		return false;
	}

	function dispatchTap(text, url, sent) {
		if (typeof text !== 'string' || !text || text.length > MAX_TAP_CHARS) return;
		for (const t of taps) {
			t.regex.lastIndex = 0;
			if (t.regex.test(url)) safe(() => t.cb(text, url, sent));
		}
	}

	function bodyText(body) {
		if (typeof body === 'string') return body;
		return body instanceof URLSearchParams ? String(body) : '';
	}

	function installTap() {
		if (tapInstalled) return;
		tapInstalled = true;
		const nativeFetch = window.fetch;
		if (typeof nativeFetch === 'function') {
			window.fetch = function fetch(input) {
				const promise = nativeFetch.apply(this === undefined ? window : this, arguments);
				try {
					const raw = typeof input === 'string' ? input : (input && input.url) || String(input);
					const url = new URL(raw, location.href).href;
					if (tapMatches(url)) {
						const sent = bodyText(arguments[1] && arguments[1].body);
						// Registered before the page gets the promise, so the clone happens before the body is read.
						promise.then((res) => {
							try {
								res.clone().text().then((text) => dispatchTap(text, url, sent), () => {});
							} catch (_) {}
						}, () => {});
					}
				} catch (_) {}
				return promise;
			};
		}
		const xhr = window.XMLHttpRequest && window.XMLHttpRequest.prototype;
		if (xhr) {
			const urls = new WeakMap();
			const nativeOpen = xhr.open;
			const nativeSend = xhr.send;
			xhr.open = function open(method, url) {
				try {
					urls.set(this, new URL(String(url), location.href).href);
				} catch (_) {}
				return nativeOpen.apply(this, arguments);
			};
			xhr.send = function send() {
				try {
					const url = urls.get(this);
					if (url && tapMatches(url)) {
						const sent = bodyText(arguments[0]);
						this.addEventListener('load', () => {
							try {
								const type = this.responseType;
								let text = '';
								if (type === '' || type === 'text') text = this.responseText;
								else if (type === 'json') text = JSON.stringify(this.response);
								else if (type === 'arraybuffer' && this.response) text = new TextDecoder().decode(this.response);
								setTimeout(() => dispatchTap(text, url, sent), 0);
							} catch (_) {}
						}, {once: true});
					}
				} catch (_) {}
				return nativeSend.apply(this, arguments);
			};
		}
	}

	// cb(text, url, sent) for every fetch or XHR response whose absolute url matches, sent being a textual request body.
	// Never alters responses.
	function tapResponses(regex, cb) {
		taps.push({regex: regex, cb: cb});
		safe(installTap);
	}

	// ------------------------------------------------------------------ audio

	let activeVideo = null;
	let activeAudio = null;
	let audioHandler = null;
	const detached = new Set();
	const playTimes = new WeakMap();
	let mediaTracked = false;

	// new Audio() never enters the document, so the only place to notice it is the call that starts it.
	function trackMedia() {
		const proto = window.HTMLMediaElement && window.HTMLMediaElement.prototype;
		if (mediaTracked || !proto) return;
		mediaTracked = true;
		const nativePlay = proto.play;
		proto.play = function play() {
			try {
				if (this.paused) playTimes.set(this, performance.now());
				if (!this.isConnected) noteDetached(this);
			} catch (_) {}
			return nativePlay.apply(this, arguments);
		};
	}

	function noteDetached(el) {
		for (const ref of detached) {
			const known = ref.deref();
			if (known === el) return;
			if (!known || known.isConnected) detached.delete(ref);
		}
		detached.add(new WeakRef(el));
		if (detached.size > 40) detached.delete(detached.values().next().value);
	}

	// Every media element of the page, including detached ones once trackMedia() is on.
	function allMedia() {
		const out = Array.from(document.querySelectorAll('video, audio'));
		for (const ref of detached) {
			const el = ref.deref();
			if (el && !el.isConnected) out.push(el);
		}
		return out;
	}

	// When a paused element was last asked to play, 0 when never seen.
	function playedAt(el) {
		return playTimes.get(el) || 0;
	}

	function setVolume(el, volume, muted) {
		if (Math.abs(el.volume - volume) > 0.011) el.volume = volume;
		if (el.muted !== muted) el.muted = muted;
	}

	function enforceAudio() {
		for (const el of allMedia()) {
			const audible = el === activeVideo || el === activeAudio;
			if (audible && audioHandler && audioHandler(el, config) === true) continue;
			setVolume(el, config.volume, config.muted || !audible);
		}
		if (activeVideo && !activeVideo.isConnected) setVolume(activeVideo, config.volume, config.muted);
	}

	// Makes video (and audio, for posts with separate sound) the only audible one.
	// handler(el, config) may return true to take over for the audible element.
	function setActiveVideo(video, handler, audio) {
		if (handler !== undefined) audioHandler = handler;
		activeVideo = video || null;
		activeAudio = audio || null;
		safe(enforceAudio);
	}

	for (const type of ['play', 'playing', 'loadedmetadata', 'volumechange']) {
		document.addEventListener(type, (e) => {
			const el = e.target;
			if (!el || !/^(VIDEO|AUDIO)$/.test(el.tagName || '')) return;
			safe(enforceAudio);
		}, true);
	}

	// ------------------------------------------------------------------ caption overlay

	const caption = {channel: '', title: '', visible: false};

	const CAPTION_CSS = `
		#ds-caption-overlay {
			display: none;
			position: fixed !important;
			left: 0; right: 0; bottom: 0;
			z-index: 2147483647;
			pointer-events: none;
			box-sizing: border-box;
			padding: 46px 15vw 14px 3.4vw;
			background: linear-gradient(to top, rgba(15,15,15,.90) 0%, rgba(15,15,15,.48) 58%, rgba(15,15,15,0) 100%);
			font-family: "Roboto", "Segoe UI", "Segoe UI Emoji", "Apple Color Emoji", "Noto Color Emoji", sans-serif;
			text-align: start;
		}
		#ds-caption-overlay.ds-visible { display: block !important; }
		#ds-caption-channel {
			color: #fff;
			font-size: clamp(12px, 3.6vw, 26px);
			font-weight: 700;
			line-height: 1.25;
			text-shadow: 0 1px 3px rgba(0,0,0,.85);
			white-space: nowrap;
			overflow: hidden;
			text-overflow: ellipsis;
			margin-bottom: 3px;
		}
		#ds-caption-title {
			color: #f1f1f1;
			font-size: clamp(11px, 3.3vw, 24px);
			font-weight: 400;
			line-height: 1.3;
			text-shadow: 0 1px 3px rgba(0,0,0,.85);
			display: -webkit-box;
			-webkit-line-clamp: 2;
			-webkit-box-orient: vertical;
			overflow: hidden;
			overflow-wrap: anywhere;
		}
	`;

	function renderCaption() {
		const show = config.showCaption && caption.visible && !!(caption.channel || caption.title);
		let box = document.getElementById('ds-caption-overlay');
		if (!box) {
			if (!show || !document.body) return;
			dsStyle(CAPTION_CSS, 'ds-caption-style');
			box = document.createElement('div');
			box.id = 'ds-caption-overlay';
			for (const id of ['ds-caption-channel', 'ds-caption-title']) {
				const line = document.createElement('div');
				line.id = id;
				line.dir = 'auto';
				box.appendChild(line);
			}
			document.body.appendChild(box);
		}
		box.classList.toggle('ds-visible', show);
		if (!show) return;
		const ch = document.getElementById('ds-caption-channel');
		const ti = document.getElementById('ds-caption-title');
		if (ch && ch.textContent !== caption.channel) ch.textContent = caption.channel;
		if (ti && ti.textContent !== caption.title) ti.textContent = caption.title;
	}

	function setCaption(channel, title, visible) {
		caption.channel = oneLine(channel, 80);
		caption.title = oneLine(title, 200);
		caption.visible = visible !== false;
		safe(renderCaption);
	}

	// ------------------------------------------------------------------ state

	const STATE_DEFAULTS = {
		id: '', title: '', channel: '', avatar: '', t: 0, d: 0, r: 1, p: true, m: false, l: false, s: false,
		sh: false, b: false, vr: false, bg: false, url: '', likes: '', commentsCount: ''
	};

	function num(v) {
		return Number.isFinite(v) ? Math.round(v * 100) / 100 : 0;
	}

	// Fields that come straight from a video element.
	function videoState(video) {
		if (!video) return {t: 0, d: 0, r: 1, p: true, b: false, vr: false};
		const d = Number.isFinite(video.duration) ? video.duration : 0;
		return {
			t: num(video.currentTime),
			d: num(d),
			r: num(video.playbackRate) || 1,
			p: !!video.paused,
			b: !video.paused && !video.ended && video.readyState < 3,
			vr: video.readyState >= 2 && video.videoWidth > 0 && d > 0.1
		};
	}

	// read() returns a (partial) state object. push(true) forces a message.
	// Sends on change, at least every 400ms while playing (polled every 200ms) and every 2s otherwise.
	function createStatePusher(read) {
		let lastKey = '';
		let lastMs = 0;
		let lastT = 0;
		const pusher = {
			last: null,
			push(force) {
				const s = Object.assign({}, STATE_DEFAULTS, {m: config.muted, url: location.href}, safe(read, null) || {});
				// A gate stands in for the video, even when one is loaded behind it.
				if (s.bg) Object.assign(s, {vr: false, p: true, b: false});
				s.title = oneLine(s.title, 300);
				s.channel = oneLine(s.channel, 100);
				s.avatar = clip(s.avatar, 2000);
				s.url = clip(s.url, 2000);
				s.likes = oneLine(s.likes, 24);
				s.commentsCount = oneLine(s.commentsCount, 24);
				s.t = num(s.t);
				s.d = num(s.d);
				pusher.last = s;
				const now = performance.now();
				const key = JSON.stringify(Object.assign({}, s, {t: 0}));
				const age = now - lastMs;
				const jumped = s.t < lastT - 0.3 || s.t > lastT + age / 1000 * (s.r || 1) + 0.75;
				const due = age >= (s.p ? 2000 : 340);
				if (!force && key === lastKey && !due && !jumped) return s;
				if (send('state', s)) {
					lastKey = key;
					lastMs = now;
					lastT = s.t;
				}
				return s;
			},
			start(intervalMs) {
				loop(() => pusher.push(false), intervalMs || 200);
				document.addEventListener('visibilitychange', () => {
					if (!document.hidden) pusher.push(true);
				});
			},
			// Pushes a few times shortly after, for actions whose effect shows up late.
			soon() {
				for (const ms of [30, 150, 400]) setTimeout(() => pusher.push(false), ms);
			}
		};
		return pusher;
	}

	// ------------------------------------------------------------------ autoscroll

	// next() moves on, blocked() (optional) holds that back. Call tick(id, video) from the poll loop, noteSeek() after
	// seeking by hand and hold(ms) when the page is already moving to another video.
	function createAutoScroll(next, blocked) {
		const RETRY_MS = [3000, 5000, 10000, 10000, 10000];
		let curId = null;
		let lastT = 0;
		let lastD = 0;
		let seekMs = -1e9;
		let holdMs = -1e9;
		let atEnd = false;
		let timer = null;
		let tries = 0;
		let gaveUp = false;
		const cancel = () => {
			clearTimeout(timer);
			timer = null;
			tries = 0;
			gaveUp = false;
		};
		const allowed = () => config.autoScroll && !document.hidden && !(blocked && blocked());
		const schedule = (ms) => {
			timer = setTimeout(() => {
				timer = null;
				if (!allowed()) return;
				const id = curId;
				const done = tries;
				safe(() => next());
				// Nothing to move to yet. next() cancels, so the retry is set up after it.
				if (curId !== id) return;
				clearTimeout(timer);
				tries = done + 1;
				gaveUp = done >= RETRY_MS.length;
				if (!gaveUp) schedule(RETRY_MS[done]);
			}, ms);
		};
		return {
			cancel: cancel,
			noteSeek() {
				seekMs = performance.now();
				cancel();
			},
			hold(ms) {
				holdMs = performance.now() + ms;
			},
			tick(id, video) {
				if (id !== curId) {
					curId = id;
					lastT = 0;
					lastD = 0;
					holdMs = -1e9;
					atEnd = false;
					cancel();
				}
				if (timer && !allowed()) cancel();
				if (!id || !video || !Number.isFinite(video.duration) || video.duration < 0.5) return;
				const now = performance.now();
				const t = video.currentTime;
				const d = video.duration;
				const manual = now - seekMs < 700;
				const sameLength = Math.abs(d - lastD) < 0.5;
				const wrapped = sameLength && !manual && lastT >= d - 0.9 && t < Math.min(1, d * 0.4) && lastT - t > d * 0.4;
				const ended = video.ended || (!video.loop && !video.paused && t >= d - 0.12);
				lastT = t;
				lastD = d;
				if (now < holdMs) return;
				if (!atEnd && (wrapped || ended)) event('end', {id: id});
				atEnd = ended;
				if (timer || !allowed()) return;
				if (wrapped || (ended && !gaveUp)) {
					tries = 0;
					gaveUp = false;
					schedule(config.autoScrollDelayMs);
				}
			}
		};
	}

	// ------------------------------------------------------------------ comments

	function comment(src, depth) {
		const c = src || {};
		const replies = depth ? [] : (c.replies || []).slice(0, MAX_REPLIES).map((r) => comment(r, 1));
		return {
			id: clip(c.id, 200),
			author: oneLine(c.author, 100),
			handle: oneLine(c.handle, 100),
			avatar: clip(c.avatar, 2000),
			text: clip(String(c.text == null ? '' : c.text).replace(/\r\n?/g, '\n').trim(), MAX_TEXT),
			likes: typeof c.likes === 'number' ? formatCount(c.likes) : oneLine(c.likes, 24),
			time: oneLine(c.time, 48),
			pinned: !!c.pinned,
			hearted: !!c.hearted,
			creator: !!c.creator,
			verified: !!c.verified,
			edited: !!c.edited,
			replyCount: Math.max(0, Math.floor(Number(c.replyCount) || 0)),
			replies: replies,
			repliesOpen: !!c.repliesOpen,
			repliesLoading: !!c.repliesLoading,
			repliesHasMore: !!c.repliesHasMore
		};
	}

	// channel.state holds the k:"comments" payload (raw items allowed). Call push() after every change; sends are throttled
	// to 4/s. push(true) sends at once and even when nothing changed, because the receiver may have dropped what it had.
	function createComments() {
		const state = {
			id: '', open: false, loading: false, signIn: false, disabled: false, error: '', total: '', sort: '',
			sorts: [], hasMore: false, items: []
		};
		let timer = null;
		let lastMs = -1e9;
		let lastJson = '';
		const flush = () => {
			timer = null;
			const payload = {
				id: state.id, open: !!state.open, loading: !!state.loading, signIn: !!state.signIn,
				disabled: !!state.disabled, error: oneLine(state.error, 200), total: oneLine(state.total, 32),
				sort: oneLine(state.sort, 40),
				sorts: (state.sorts || []).slice(0, 8).map((s) => ({id: clip(s.id, 40), label: oneLine(s.label, 40)})),
				hasMore: !!state.hasMore && state.items.length < MAX_ITEMS,
				items: state.items.slice(0, MAX_ITEMS).map((c) => comment(c, 0))
			};
			let json = JSON.stringify(payload);
			while (json.length > MAX_COMMENTS_CHARS && payload.items.length > 20) {
				payload.items = payload.items.slice(0, Math.floor(payload.items.length * 0.8));
				payload.hasMore = false;
				json = JSON.stringify(payload);
			}
			if (json === lastJson) return;
			if (send('comments', payload)) {
				lastJson = json;
				lastMs = performance.now();
			}
		};
		return {
			state: state,
			full() {
				return state.items.length >= MAX_ITEMS;
			},
			set(patch) {
				Object.assign(state, patch);
				this.push();
			},
			push(force) {
				if (force || !state.open) {
					clearTimeout(timer);
					timer = null;
					if (force) lastJson = '';
					safe(flush);
					return;
				}
				if (timer) return;
				const wait = Math.max(0, 255 - (performance.now() - lastMs));
				if (wait === 0) safe(flush);
				else timer = setTimeout(() => safe(flush), wait);
			}
		};
	}

	// ------------------------------------------------------------------ bridge installation

	const METHODS = ['next', 'prev', 'togglePlayPause', 'setPaused', 'toggleLike', 'seekRatio', 'setCommentsOpen',
		'isCommentsOpen', 'loadMoreComments', 'loadReplies', 'setCommentsSort', 'retryComments'];

	// Publishes window.__doomscrolling. Missing methods become no-ops and nothing ever throws to the caller.
	function install(api) {
		if (window.__doomscrolling) return false;
		const bridge = {
			configure(next) {
				configure(next);
				if (typeof api.configure === 'function') safe(() => api.configure(config));
			}
		};
		for (const name of METHODS) {
			bridge[name] = function () {
				const args = arguments;
				return typeof api[name] === 'function' ? safe(() => api[name].apply(api, args)) : undefined;
			};
		}
		window.__doomscrolling = bridge;
		return true;
	}

	mergeConfig(window.__dsConfig);
	setAttr('data-ds-cc', config.subtitles ? '1' : '0');

	const ds = window.__dsCommon = {
		version: 1, host, config, configure, onConfig, MAX_REPLIES,
		send, debug, event, swipe, safe, loop, createGapClock, createBackoff,
		whenRoot, whenBody, setAttr, dsStyle, isShown, isVisible, visibleRatio, mostVisible,
		clamp, clip, oneLine, formatCount, parseCount, timeAgo, formatTime, walk, findAll,
		tapResponses, trackMedia, allMedia, playedAt, setActiveVideo, enforceAudio, setCaption,
		pageGate: null, videoState, createStatePusher, createAutoScroll, createComments, comment, install
	};

	// Pages without a site bridge (sign in, consent) still report where they are.
	setTimeout(() => {
		if (window.__doomscrolling) return;
		install({});
		const pusher = createStatePusher(() => ({
			title: document.title,
			channel: host,
			// Google's traffic check page, or what a site file reports for a page it has no bridge for.
			bg: (host.endsWith('google.com') && location.pathname.startsWith('/sorry')) || !!(ds.pageGate && ds.pageGate())
		}));
		pusher.push(true);
		pusher.start(1000);
	}, 0);
})();
