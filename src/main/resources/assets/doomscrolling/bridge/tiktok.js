// TikTok For You bridge. Needs common.js.
(function () {
	'use strict';
	if (window.top !== window) return;
	const ds = window.__dsCommon;
	if (!ds || window.__doomscrolling || !/(^|\.)tiktok\.com$/.test(ds.host)) return;

	const VIDEO_PATH = /^\/@[^/]*\/(?:video|photo)\/(\d+)/;
	const FEED_PATH = /^\/(?:[a-z]{2}(?:-[A-Za-z]{2,4})?\/?)?(?:(?:foryou|following)\/?)?$/;
	const AUTH_PATH = /^\/(?:[a-z]{2}(?:-[A-Za-z]{2,4})?\/)?(?:login|signup|passport|verify|age)/i;
	const POST = 'article, [data-e2e="recommend-list-item-container"]';
	const ID = /^\d{15,22}$/;
	const SLIDE_SECONDS = 3.2;
	const RETRY_KEY = 'ds-tt-retry';

	function onFeed() {
		return FEED_PATH.test(location.pathname) || VIDEO_PATH.test(location.pathname);
	}

	function $(selector, root) {
		return (root || document).querySelector(selector);
	}

	function $$(selector, root) {
		return Array.from((root || document).querySelectorAll(selector));
	}

	// ------------------------------------------------------------------ layout

	const CSS = `
		html[data-ds-tt="1"], html[data-ds-tt="1"] body {
			background: #000 !important;
			overflow: hidden !important;
			margin: 0 !important;
			scrollbar-width: none !important;
		}
		html[data-ds-tt="1"] ::-webkit-scrollbar { display: none !important; }
		html[data-ds-tt="1"] tiktok-cookie-banner,
		html[data-ds-tt="1"] [class*="TUXToastProvider"],
		html[data-ds-tt="1"] [data-e2e="side-nav-shell"],
		html[data-ds-tt="1"] [data-e2e="side-nav-skeleton"] { display: none !important; }
		html[data-ds-tt="1"] [data-e2e="anchoring-chrome-host"],
		html[data-ds-tt="1"] [data-e2e="anchoring-scroll-controls"] { opacity: 0 !important; }
		html[data-ds-tt="1"] #column-list-container {
			position: fixed !important;
			inset: 0 !important;
			width: 100vw !important;
			min-width: 100vw !important;
			max-width: 100vw !important;
			height: 100vh !important;
			min-height: 100vh !important;
			max-height: 100vh !important;
			margin: 0 !important;
			padding: 0 !important;
			border: 0 !important;
			border-radius: 0 !important;
			transform: none !important;
			translate: none !important;
			background: #000 !important;
			scroll-behavior: auto !important;
			scrollbar-width: none !important;
			z-index: 2147483000 !important;
		}
		html[data-ds-tt="1"] #main-content-homepage_hot,
		html[data-ds-tt="1"] [data-e2e="anchoring-player-column"] {
			transform: none !important;
			translate: none !important;
			filter: none !important;
			contain: none !important;
			will-change: auto !important;
		}
		html[data-ds-tt="1"] body #column-list-container article {
			position: relative !important;
			display: block !important;
			width: 100vw !important;
			min-width: 100vw !important;
			max-width: 100vw !important;
			height: 100vh !important;
			min-height: 100vh !important;
			max-height: 100vh !important;
			margin: 0 !important;
			padding: 0 !important;
			border: 0 !important;
			border-radius: 0 !important;
			overflow: hidden !important;
			transform: none !important;
			translate: none !important;
			transition: none !important;
			background: #000 !important;
			scroll-snap-align: start !important;
			scroll-snap-stop: always !important;
		}
		html[data-ds-tt="1"] body #column-list-container article > div,
		html[data-ds-tt="1"] body #column-list-container article section,
		html[data-ds-tt="1"] body #column-list-container article div:has(video),
		html[data-ds-tt="1"] body #column-list-container article div:has(> span > picture) {
			position: absolute !important;
			inset: 0 !important;
			width: 100% !important;
			min-width: 0 !important;
			max-width: none !important;
			height: 100% !important;
			min-height: 0 !important;
			max-height: none !important;
			margin: 0 !important;
			padding: 0 !important;
			border: 0 !important;
			border-radius: 0 !important;
			transform: none !important;
			translate: none !important;
			transition: none !important;
			box-shadow: none !important;
			aspect-ratio: auto !important;
		}
		html[data-ds-tt="1"] body #column-list-container article section[class*="ActionBar"],
		html[data-ds-tt="1"] body #column-list-container article [data-e2e="anchoring-ambient"],
		html[data-ds-tt="1"] body #column-list-container article [data-key-interaction="video_card"],
		html[data-ds-tt="1"] body #column-list-container article tt-vod-sr-wrap { display: none !important; }
		html[data-ds-tt="1"] body #column-list-container article video {
			position: absolute !important;
			inset: 0 !important;
			left: 0 !important;
			top: 0 !important;
			width: 100vw !important;
			height: 100vh !important;
			max-width: none !important;
			max-height: none !important;
			opacity: 1 !important;
			visibility: visible !important;
			border-radius: 0 !important;
			transform: none !important;
			translate: none !important;
			object-fit: cover !important;
			background: transparent !important;
		}
		html[data-ds-tt="1"] body #column-list-container article picture img {
			width: 100% !important;
			height: 100% !important;
			object-fit: cover !important;
		}
		html[data-ds-tt="1"] body #column-list-container article[data-ds-fit="contain"] video,
		html[data-ds-tt="1"] body #column-list-container article[data-ds-fit="contain"] picture img {
			object-fit: contain !important;
			background: #000 !important;
		}
		html[data-ds-tt="1"] video[data-ds-solo] {
			position: fixed !important;
			inset: 0 !important;
			width: 100vw !important;
			height: 100vh !important;
			opacity: 1 !important;
			object-fit: contain !important;
			background: #000 !important;
			z-index: 2147483000 !important;
		}
		#ds-tt-photo {
			display: none;
			position: fixed !important;
			inset: 0 !important;
			z-index: 2147483001 !important;
			background: #000 !important;
			pointer-events: none !important;
		}
		#ds-tt-photo.ds-visible { display: block !important; }
		#ds-tt-photo img {
			position: absolute;
			inset: 0;
			width: 100%;
			height: 100%;
			object-fit: contain;
			opacity: 0;
			transition: opacity .18s linear;
		}
		#ds-tt-photo img.ds-on { opacity: 1; }
		#ds-tt-dots {
			position: absolute;
			top: max(8px, 1.4vh);
			left: 4vw;
			right: 4vw;
			display: flex;
			gap: 3px;
		}
		#ds-tt-dots i { flex: 1; height: 3px; border-radius: 2px; background: rgba(255,255,255,.32); }
		#ds-tt-dots i.ds-on { background: rgba(255,255,255,.95); }
		#ds-tt-subs {
			display: none;
			position: fixed !important;
			left: 7vw;
			right: 7vw;
			bottom: 19vh;
			z-index: 2147483646 !important;
			pointer-events: none !important;
			text-align: center;
			font-family: "Segoe UI", "Segoe UI Emoji", "Noto Color Emoji", sans-serif;
		}
		#ds-tt-subs.ds-visible { display: block !important; }
		#ds-tt-subs span {
			display: inline-block;
			max-width: 100%;
			padding: .22em .55em;
			border-radius: .35em;
			background: rgba(0,0,0,.62);
			color: #fff;
			font-size: clamp(13px, 4.5vw, 32px);
			font-weight: 600;
			line-height: 1.28;
			white-space: pre-line;
			overflow-wrap: anywhere;
		}
	`;
	ds.dsStyle(CSS, 'ds-tt-style');
	ds.trackMedia();

	// ------------------------------------------------------------------ posts

	const items = new Map();
	let baseQuery = null;

	// The page's own query for its api, reused for comment requests.
	function noteQuery(url) {
		try {
			const u = new URL(url, location.href);
			if (!/(^|\.)tiktok\.com$/.test(u.hostname) || !u.searchParams.get('device_id')) return;
			const out = {};
			for (const [k, v] of u.searchParams) {
				if (!/^(aid|app_\w+|browser_\w+|channel|cookie_enabled|data_collection_enabled|device_id|device_platform|focus_state|history_len|is_fullscreen|is_page_visible|odinId|os|priority_region|region|screen_\w+|tz_name|user_is_login|webcast_language|WebIdLastTime)$/.test(k)) continue;
				out[k] = v;
			}
			baseQuery = out;
		} catch (_) {}
	}

	function first(urls) {
		return Array.isArray(urls) ? String(urls.find((u) => /^https:/.test(u)) || '') : '';
	}

	function image(value) {
		if (!value) return '';
		if (typeof value === 'string') return value;
		return first(value.urlList || value.url_list || value.UrlList);
	}

	function noteItem(raw) {
		const id = raw && String(raw.id || '');
		if (!ID.test(id)) return null;
		const known = items.get(id);
		const author = raw.author && typeof raw.author === 'object' ? raw.author : {uniqueId: raw.author};
		const stats = raw.statsV2 || raw.stats || {};
		const video = raw.video || {};
		const photos = ((raw.imagePost || {}).images || []).map((i) => image(i.imageURL)).filter(Boolean).slice(0, 40);
		const captions = ((video.claInfo || {}).captionInfos || []).map((c) => ({
			url: c.url || first(c.urlList), lang: String(c.language || c.languageCode || ''), original: !!c.isOriginalCaption,
			format: String(c.captionFormat || 'webvtt')
		})).concat((video.subtitleInfos || []).map((c) => ({
			url: c.Url || first(c.UrlList), lang: String(c.LanguageCodeName || ''), original: /ASR/i.test(c.Source || ''),
			format: String(c.Format || 'webvtt')
		}))).filter((c) => /^https:/.test(c.url) && /vtt/i.test(c.format));
		const item = {
			id: id,
			title: String(raw.desc || ''),
			handle: String(author.uniqueId || ''),
			name: String(author.nickname || raw.nickname || ''),
			authorId: String(author.id || raw.authorId || ''),
			avatar: image(author.avatarMedium) || image(author.avatarThumb) || image(raw.avatarThumb),
			likes: stats.diggCount != null ? stats.diggCount : '',
			comments: stats.commentCount != null ? stats.commentCount : '',
			liked: !!raw.digged,
			commentsOff: Number(raw.itemCommentStatus) === 3,
			photos: photos,
			captions: captions,
			duration: Number(video.duration) || 0,
			live: !!(raw.liveRoomInfo && (raw.liveRoomInfo.roomID || raw.liveRoomInfo.roomId))
		};
		if (known && !item.handle) return known;
		items.delete(id);
		items.set(id, item);
		if (items.size > 300) items.delete(items.keys().next().value);
		return item;
	}

	ds.tapResponses(/\/api\/(?:[\w-]+\/)*(?:item_list|detail)\//, (text, url) => {
		noteQuery(url);
		if (text.charCodeAt(0) !== 123) return;
		const json = JSON.parse(text);
		for (const raw of json.itemList || json.items || []) noteItem(raw);
		if (json.itemInfo) noteItem(json.itemInfo.itemStruct);
	});

	let fiberKey = '';

	// Reads the post out of React props, for posts that came from the page cache instead of the network.
	function reactItem(article) {
		const el = $('section', article) || article.firstElementChild || article;
		if (!fiberKey || !el[fiberKey]) fiberKey = Object.keys(el).find((k) => k.startsWith('__reactFiber')) || '';
		let fiber = fiberKey && el[fiberKey];
		let id = '';
		for (let i = 0; fiber && i < 18; i++, fiber = fiber.return) {
			const p = fiber.memoizedProps;
			if (!p || typeof p !== 'object') continue;
			if (p.item && typeof p.item === 'object' && ID.test(p.item.id)) return {id: String(p.item.id), item: p.item};
			if (!id && ID.test(p.id) && 'itemList' in p) id = String(p.id);
		}
		return id ? {id: id, item: null} : null;
	}

	function articles() {
		return $$('#column-list-container article, [data-e2e="recommend-list-item-container"]');
	}

	function articleVideo(article) {
		return article && ($('[id^="xgwrapper"] video', article) || $('video', article));
	}

	const seen = new WeakMap();

	function articleId(article) {
		if (!article) return '';
		const wrapper = $('[id^="xgwrapper"]', article);
		const m = wrapper && /(\d{15,22})$/.exec(wrapper.id);
		const id = m ? m[1] : '';
		// Without a player only the live props tell, the element may hold another post by now.
		if (id && seen.get(article) === id && items.has(id)) return id;
		const found = ds.safe(() => reactItem(article), null);
		const real = id || (found && found.id) || '';
		if (found && found.item && found.id === real) noteItem(found.item);
		if (real) seen.set(article, real);
		return real;
	}

	function activeArticle(list) {
		let best = null;
		let bestArea = 0.2;
		for (const a of list) {
			const area = ds.visibleRatio(a);
			if (area > bestArea) {
				best = a;
				bestArea = area;
			}
		}
		return best;
	}

	function isLive(article, item) {
		if (item && item.live) return true;
		if ($('[id^="xgwrapper"]', article)) return false;
		return !!$('a[href*="/live"], [data-e2e*="live-card"], [data-e2e="feed-live"]', article);
	}

	function photosOf(article, item) {
		if (item && item.photos.length) return item.photos;
		if ($('video', article) && !$('[class*="PhotoVideo"], [class*="PhotoSlide"]', article)) return [];
		const urls = $$('img[class*="PhotoSlide"], [class*="PhotoVideo"] .swiper-slide img, .swiper-slide img', article)
			.map((i) => i.currentSrc || i.src).filter((u) => /^https:/.test(u));
		return Array.from(new Set(urls)).slice(0, 40);
	}

	// ------------------------------------------------------------------ gates and nags

	let loginSince = 0;
	let skipTries = 0;
	let gate = '';
	let frozenSince = 0;
	let frozenDir = 0;
	let captchaSince = 0;
	let declinedAt = 0;
	let offSince = 0;
	let errorSince = 0;
	let blocked = false;
	let feedEnd = 0;

	const MODAL = '#login-modal, [data-e2e="login-modal"], #loginContainer';
	const CAPTCHA = '#captcha-verify-container-main-page, #captcha_container, .captcha_verify_container, .captcha-verify-container, '
		+ '#tiktok-verify-ele, [id^="captcha-verify"], .secsdk-captcha-drag-icon';

	function bigEnough(el) {
		const r = el.getBoundingClientRect();
		return r.width > 60 && r.height > 60 && getComputedStyle(el).display !== 'none';
	}

	function loginModal() {
		return $$(MODAL).find((el) => bigEnough(el) && ds.isVisible(el)) || null;
	}

	function captchaShown() {
		return $$(CAPTCHA).some((el) => bigEnough(el) && ds.isVisible(el)) || (document.title === 'Verify to continue' && !$('main'));
	}

	// The site's own skip or close control, known by its name in the markup and by nothing else.
	function skipControl(modal) {
		return $('[data-e2e="modal-close-inner-button"], [class*="--DivSkip"][role="button"], [class*="--DivCloseWrapper"]', modal)
			|| $('[data-e2e="modal-close-inner-button"]', modal.parentElement || document);
	}

	function updateGate() {
		let next = '';
		const modal = loginModal();
		const now = performance.now();
		if (!modal) {
			loginSince = 0;
			skipTries = 0;
		} else {
			if (!loginSince) loginSince = now;
			const form = $$('[role="combobox"], select', modal).length >= 2 || $('input[type="password"], input[name="mobile"]', modal);
			const skip = form || skipTries >= 3 ? null : skipControl(modal);
			if (skip && now - loginSince > 150 + skipTries * 900) {
				skipTries++;
				skip.click();
			}
			if (form) next = 'age or login form';
			else if (now - loginSince > (skip || signedIn() ? 4000 : 1500)) next = 'login';
		}
		if (captchaBlocks(now)) next = 'captcha';
		if (!next && blocked) next = 'feed blocked';
		if (!next && feedEnd) {
			if (articles().length > feedEnd) feedEnd = 0;
			else next = 'no further videos without signing in';
		}
		if (frozenSince) {
			if (!feedFrozen() || signedIn()) {
				// It was only locked for a moment, so the step that ran into it is made up for.
				const d = now - frozenSince < 800 ? frozenDir : 0;
				frozenSince = 0;
				if (d) setTimeout(() => ds.safe(() => step(d)), 0);
			} else if (!next && now - frozenSince > 800) next = 'feed locked until sign in';
		}
		if (next !== gate) {
			gate = next;
			if (gate) ds.debug('tiktok gate: ' + gate);
		}
	}

	// Anything outside the feed cannot be shown: sign in and verification pages, or wherever the site went.
	function offFeedGate(now) {
		if (AUTH_PATH.test(location.pathname) || captchaShown()) return 'login or verification page';
		const playing = $$('video').some((v) => !v.paused && ds.isShown(v));
		offSince = playing ? 0 : offSince || now;
		return offSince && now - offSince > 5000 ? 'left the feed' : '';
	}

	// TikTok locks scrolling for guests that still have to pass its login or age prompt. The lock is respected.
	function feedFrozen() {
		const box = $('#column-list-container');
		return !!box && getComputedStyle(box).overflowY === 'hidden';
	}

	// A verification that shows up right after a comment request only blocks the comments. It is closed once, if it
	// stays or comes back without such a request it is a gate.
	function captchaBlocks(now) {
		if (!captchaShown()) {
			captchaSince = 0;
			declinedAt = 0;
			return false;
		}
		if (!captchaSince) {
			captchaSince = now;
			if (comments.state.open && now - lastCommentRequest < 5000) {
				declinedAt = now;
				commentRefused('TikTok asks for a verification before it shows comments.');
				const close = $('#captcha_close_button') || $('[class*="verify-bar-close"], .verify-bar-close--icon');
				if (close) close.click();
			}
		}
		return !declinedAt || now - declinedAt > 2500;
	}

	// Reloads are counted across page loads and only forgiven once several posts not seen before have played.
	const retry = {n: 0, t: 0, ids: [], fresh: 0};

	function readRetry() {
		try {
			const v = JSON.parse(sessionStorage.getItem(RETRY_KEY) || '{}');
			retry.n = Date.now() - v.t < 900000 ? Number(v.n) || 0 : 0;
			retry.t = Number(v.t) || 0;
			retry.ids = Array.isArray(v.ids) ? v.ids.slice(-40).map(String) : [];
		} catch (_) {}
	}

	function writeRetry(n) {
		retry.n = n;
		retry.t = Date.now();
		retry.fresh = 0;
		saveRetry();
	}

	function saveRetry() {
		try {
			sessionStorage.setItem(RETRY_KEY, JSON.stringify({n: retry.n, t: retry.t, ids: retry.ids}));
		} catch (_) {}
	}

	function notePlayed(id) {
		skips = 0;
		if (!id || retry.ids.includes(id)) return;
		retry.ids.push(id);
		if (retry.ids.length > 40) retry.ids.shift();
		if (++retry.fresh >= 3) retry.n = 0;
		saveRetry();
	}

	// The lone button of TikTok's own error box, nothing else on the page is ever taken for it.
	function errorButton() {
		const box = $('main [class*="ErrorContainer"]');
		if (!box || $(POST)) return null;
		const buttons = $$('button, a, [role="button"]', box);
		const b = buttons.length === 1 ? buttons[0] : null;
		return b && b.tagName === 'BUTTON' && !b.hasAttribute('data-e2e') && !b.hasAttribute('aria-pressed') && !b.closest('a, form') ? b : null;
	}

	// TikTok often fails the first feed request. Use its Refresh button once, reload twice, then report a gate.
	function watchFeed(present) {
		const now = performance.now();
		if (present) {
			errorSince = 0;
			blocked = false;
			return;
		}
		if (blocked || document.readyState === 'loading' || VIDEO_PATH.test(location.pathname)) return;
		const button = errorButton();
		if (!errorSince) errorSince = now;
		const age = now - errorSince;
		if (retry.n >= 3) {
			if (age > (button ? 5000 : 12000)) blocked = true;
			return;
		}
		if (age < (button ? [1200, 3500, 5000][retry.n] : 12000)) return;
		const n = retry.n;
		writeRetry(n + 1);
		errorSince = now;
		ds.debug('tiktok feed did not load, retry ' + (n + 1));
		if (n === 0 && button) button.click();
		else location.reload();
	}

	// ------------------------------------------------------------------ navigation

	let dir = 1;
	let pending = null;
	let curId = '';
	let curSince = 0;
	let curArticle = null;
	let userPaused = false;
	let lastPlayTry = 0;
	let stuckTries = 0;
	let skips = 0;

	function navButton(d) {
		return $('[data-e2e="feed-navigation-' + (d > 0 ? 'next' : 'prev') + '"]') || $(d > 0 ? '[data-e2e="arrow-right"]' : '[data-e2e="arrow-left"]');
	}

	function pressArrow(d) {
		const name = d > 0 ? 'ArrowDown' : 'ArrowUp';
		const code = d > 0 ? 40 : 38;
		const target = document.body || document;
		for (const type of ['keydown', 'keyup']) {
			target.dispatchEvent(new KeyboardEvent(type, {key: name, code: name, keyCode: code, which: code, bubbles: true, cancelable: true}));
		}
	}

	function scrollToArticle(target) {
		const box = $('#column-list-container');
		if (box && box.contains(target) && box.scrollHeight > box.clientHeight + 2) {
			box.scrollTo({top: target.offsetTop, behavior: 'instant'});
		}
		if (ds.visibleRatio(target) < 0.6) target.scrollIntoView({behavior: 'instant', block: 'start'});
	}

	// The gate is re-checked here so a step can never run past an age, login or captcha wall.
	function step(d) {
		if (!onFeed()) return false;
		closePanel();
		if (d < 0) feedEnd = 0;
		ds.safe(updateGate);
		if (gate === 'feed blocked' && Date.now() - retry.t > 5000) {
			writeRetry(1);
			location.reload();
		}
		if (gate || loginSince) return false;
		dir = d;
		userPaused = false;
		autoScroll.cancel();
		if (feedFrozen() && !signedIn()) {
			const b = navButton(d);
			if (b && !b.disabled) {
				b.click();
				pusher.soon();
				return true;
			}
			if (!frozenSince) frozenSince = performance.now();
			frozenDir = d;
			return false;
		}
		const list = articles();
		const from = activeArticle(list);
		if (!list.length) {
			const b = navButton(d);
			if (b && !b.disabled) b.click();
			else pressArrow(d);
			return true;
		}
		const index = list.indexOf(from);
		const target = list[index + d];
		if (!target) {
			if (d > 0 && !pending) pending = {since: performance.now(), from: from, asked: false};
			return false;
		}
		pending = null;
		autoScroll.hold(1500);
		ds.swipe(d);
		scrollToArticle(target);
		ds.safe(tick);
		if (from && curArticle === from) {
			const b = navButton(d);
			if (b && !b.disabled) b.click();
			else pressArrow(d);
		}
		pusher.soon();
		return true;
	}

	function servePending(list) {
		if (!pending) return;
		const now = performance.now();
		const index = list.indexOf(pending.from);
		if (index < 0 || activeArticle(list) !== pending.from) pending = null;
		else if (list[index + 1]) {
			pending = null;
			step(1);
		} else if (!pending.asked && now - pending.since > 450) {
			// Asking for a post past the end makes the page load more.
			pending.asked = true;
			const b = navButton(1);
			if (b && !b.disabled) b.click();
			else pressArrow(1);
		} else if (now - pending.since > 9000 * Math.pow(3, Math.min(2, retry.n))) {
			pending = null;
			ds.debug('tiktok feed has no further videos');
			if (retry.n < 3) {
				writeRetry(retry.n + 1);
				location.reload();
			} else feedEnd = list.length;
		}
	}

	// ------------------------------------------------------------------ photo posts

	const photo = {id: '', urls: [], t: 0, index: -1, last: 0, ready: false, paused: false, duration: 0, box: null};

	function photoBox() {
		if (photo.box && photo.box.isConnected) return photo.box;
		if (!document.body) return null;
		const box = document.createElement('div');
		box.id = 'ds-tt-photo';
		for (let i = 0; i < 2; i++) box.appendChild(document.createElement('img'));
		const dots = document.createElement('div');
		dots.id = 'ds-tt-dots';
		box.appendChild(dots);
		document.body.appendChild(box);
		photo.box = box;
		photo.index = -1;
		return box;
	}

	function showPhotos(id, urls) {
		if (photo.id === id && photo.urls.length === urls.length) return;
		photo.id = id;
		photo.urls = urls;
		photo.t = 0;
		photo.index = -1;
		photo.last = performance.now();
		photo.ready = false;
		photo.paused = false;
		photo.duration = urls.length > 1 ? urls.length * SLIDE_SECONDS : 6;
		const box = photoBox();
		if (!box) {
			photo.id = '';
			return;
		}
		const dots = $('#ds-tt-dots', box);
		dots.textContent = '';
		if (urls.length > 1) for (let i = 0; i < urls.length; i++) dots.appendChild(document.createElement('i'));
		box.classList.add('ds-visible');
	}

	function hidePhotos() {
		if (!photo.id) return;
		photo.id = '';
		photo.urls = [];
		if (photo.box) {
			photo.box.classList.remove('ds-visible');
			for (const img of $$('img', photo.box)) {
				img.className = '';
				img.removeAttribute('src');
			}
		}
	}

	function tickPhotos() {
		if (!photo.id) return;
		const box = photoBox();
		if (!box) return;
		const now = performance.now();
		const delta = Math.min(1, (now - photo.last) / 1000);
		photo.last = now;
		if (!photo.paused && photo.ready && !gate) photo.t += delta;
		if (photo.t >= photo.duration) photo.t = 0;
		const index = Math.min(photo.urls.length - 1, Math.floor(photo.t / photo.duration * photo.urls.length));
		const imgs = $$('img', box);
		if (index !== photo.index) {
			photo.index = index;
			const show = imgs[index % 2];
			const url = photo.urls[index];
			if (show.getAttribute('src') !== url) show.src = url;
			show.classList.add('ds-on');
			imgs[(index + 1) % 2].classList.remove('ds-on');
			Array.from($('#ds-tt-dots', box).children).forEach((d, i) => d.classList.toggle('ds-on', i <= index));
			const id = photo.id;
			const ahead = photo.urls[index + 1];
			if (ahead) setTimeout(() => {
				if (photo.id === id && photo.index === index) imgs[(index + 1) % 2].src = ahead;
			}, 400);
		}
		const cur = imgs[index % 2];
		if (!photo.ready && (cur.complete || now - curSince > 4000)) photo.ready = true;
	}

	const photoMedia = {
		get duration() {
			return photo.duration;
		},
		get currentTime() {
			return photo.t;
		},
		get paused() {
			return photo.paused;
		},
		ended: false,
		loop: true
	};

	// The music of a photo post is an audio element of its own, inside the post or not in the document at all.
	let heldAudio = null;

	function photoAudio() {
		if (!photo.id || !curArticle) return null;
		const inside = $$('audio', curArticle);
		const pool = inside.length ? inside : ds.allMedia().filter((el) =>
			el.tagName === 'AUDIO' && !el.closest(POST) && ds.playedAt(el) >= curSince - 1500);
		return pool.find((el) => !el.paused) || (pool.includes(heldAudio) ? heldAudio : pool[0]) || null;
	}

	function serveAudio(audio, hold) {
		for (const el of ds.allMedia()) {
			if (el.tagName === 'AUDIO' && el !== audio && !el.paused && performance.now() - curSince > 400) el.pause();
		}
		if (audio && hold) {
			if (!audio.paused) {
				heldAudio = audio;
				audio.pause();
			}
		} else if (audio && heldAudio === audio) {
			heldAudio = null;
			if (audio.paused) audio.play().catch(() => {});
		}
	}

	// ------------------------------------------------------------------ subtitles

	const subs = {id: '', cues: [], box: null};

	function parseVtt(text) {
		const cues = [];
		const stamp = (s) => {
			const p = s.trim().replace(',', '.').split(':').map(Number);
			return p.reduce((a, b) => a * 60 + b, 0);
		};
		for (const block of String(text).slice(0, 500000).replace(/\r/g, '').split(/\n\n+/)) {
			const lines = block.split('\n');
			const i = lines.findIndex((l) => l.includes('-->'));
			if (i < 0) continue;
			const [a, b] = lines[i].split('-->');
			const start = stamp(a);
			const end = stamp(b.trim().split(/\s/)[0]);
			const body = lines.slice(i + 1).join('\n').replace(/<[^>]*>/g, '').trim();
			if (body && end > start) cues.push({start: start, end: end, text: body});
			if (cues.length >= 5000) break;
		}
		return cues;
	}

	function pickCaption(list) {
		const langs = (navigator.languages || [navigator.language]).map((l) => String(l).slice(0, 2).toLowerCase());
		for (const l of langs) {
			const hit = list.find((c) => c.lang.slice(0, 2).toLowerCase() === l);
			if (hit) return hit;
		}
		return list.find((c) => c.original) || list[0];
	}

	function loadSubs(id) {
		if (subs.id === id) return;
		const item = items.get(id);
		if (!item) return;
		subs.id = id;
		subs.cues = [];
		const caption = pickCaption(item.captions);
		if (!caption) return;
		fetch(caption.url).then((r) => r.ok ? r.text() : '').then((text) => {
			if (subs.id === id) subs.cues = parseVtt(text);
		}).catch(() => ds.debug('tiktok captions failed to load'));
	}

	function tickSubs() {
		const on = ds.config.subtitles && !gate && curId && !photo.id;
		if (on) loadSubs(curId);
		const v = on ? articleVideo(curArticle) : null;
		const t = v ? v.currentTime : -1;
		const cue = v && subs.id === curId ? subs.cues.find((c) => t >= c.start && t < c.end) : null;
		let box = subs.box;
		if (!box || !box.isConnected) {
			if (!cue || !document.body) return;
			box = subs.box = document.createElement('div');
			box.id = 'ds-tt-subs';
			const span = document.createElement('span');
			span.dir = 'auto';
			box.appendChild(span);
			document.body.appendChild(box);
		}
		box.classList.toggle('ds-visible', !!cue);
		if (cue && box.firstChild.textContent !== cue.text) box.firstChild.textContent = cue.text;
	}

	// ------------------------------------------------------------------ account and like

	let signed = null;

	function signedIn() {
		if (signed != null) return signed;
		if ($('#header-login-button, #top-right-login-button, [data-e2e="top-login-button"], [data-e2e="nav-login-button"]')) return false;
		const el = document.getElementById('__UNIVERSAL_DATA_FOR_REHYDRATION__');
		if (!el || document.readyState === 'loading') return false;
		signed = !!ds.safe(() => {
			const ctx = JSON.parse(el.textContent).__DEFAULT_SCOPE__['webapp.app-context'] || {};
			return !!(ctx.user && (ctx.user.uid || ctx.user.uniqueId));
		}, false);
		return signed;
	}

	// An action of the current post: inside it, or in the one bar the current layout keeps beside the feed. That bar
	// follows the active post a little later, so it must have settled and show the same like count.
	function actionButton(name) {
		let icon = curArticle && $('[data-e2e="' + name + '"]', curArticle);
		if (!icon) {
			const shared = $$('[data-e2e="' + name + '"], [data-e2e="browse-' + name + '"]').filter((el) => !el.closest(POST));
			if (shared.length !== 1 || performance.now() - curSince < 500 || !barIsCurrent()) return null;
			icon = shared[0];
		}
		return icon.closest('button, [role="button"]');
	}

	function barIsCurrent() {
		const item = items.get(curId);
		const shown = $$('[data-e2e="like-count"], [data-e2e="browse-like-count"]').filter((el) => !el.closest(POST));
		if (!item || item.likes === '' || shown.length !== 1) return true;
		const bar = ds.parseCount(shown[0].textContent);
		const want = Number(item.likes);
		return !(bar >= 0) || Math.abs(bar - want) <= Math.max(5, want * 0.08);
	}

	function likeButton() {
		return actionButton('like-icon');
	}

	function isLiked() {
		const b = likeButton();
		const pressed = b && b.getAttribute('aria-pressed');
		if (pressed === 'true' || pressed === 'false') return pressed === 'true';
		const item = items.get(curId);
		return !!(item && item.liked);
	}

	// ------------------------------------------------------------------ comments

	const comments = ds.createComments();
	const cm = {run: 0, cursor: 0, hasMore: false, busy: false, seen: new Map(), reopen: null, panel: false, viaPanel: false};
	const commentBackoff = ds.createBackoff();
	let lastCommentRequest = -1e9;
	let lastRefusal = '';

	function commentError(text, signIn) {
		cm.busy = false;
		comments.set({loading: false, error: text, signIn: !!signIn && !signedIn()});
	}

	// Asking on for every video would only make it worse, so automatic requests pause. What is still on its way is dropped.
	function commentRefused(text) {
		cm.run++;
		lastRefusal = text;
		if (!commentBackoff.waiting()) commentBackoff.fail();
		commentError(text, true);
	}

	// A list the panel has filled only ends early, that says nothing about the next video.
	function pageRefused(text) {
		if (cm.panel && comments.state.items.length) commentError('Could not load more comments.', true);
		else commentRefused(text);
	}

	function apiGet(path, params) {
		if (!baseQuery) {
			const entries = performance.getEntriesByType('resource');
			for (let i = entries.length - 1; i >= 0 && !baseQuery; i--) {
				if (/tiktok\.com\/api\/.*[?&]device_id=/.test(entries[i].name)) noteQuery(entries[i].name);
			}
		}
		const u = new URL(path, location.origin);
		const query = Object.assign({aid: '1988', app_name: 'tiktok_web', device_platform: 'web_pc'}, baseQuery || {}, params);
		for (const k of Object.keys(query)) u.searchParams.set(k, query[k]);
		lastCommentRequest = performance.now();
		const ctl = new AbortController();
		const timer = setTimeout(() => ctl.abort(), 12000);
		// window.fetch is the page's wrapper, which signs api requests.
		return window.fetch(u.href, {credentials: 'include', signal: ctl.signal}).then((r) => [401, 403, 429].includes(r.status) ? '' : r.text()).then((text) => {
			clearTimeout(timer);
			return text ? JSON.parse(text) : null;
		}, (e) => {
			clearTimeout(timer);
			throw e;
		});
	}

	function toComment(raw) {
		const user = raw.user || {};
		const item = items.get(comments.state.id) || {};
		const labels = Array.isArray(raw.label_list) ? raw.label_list : [];
		let text = String(raw.text || '');
		if (!text && Array.isArray(raw.image_list) && raw.image_list.length) text = '[image]';
		return {
			id: String(raw.cid || ''),
			author: String(user.nickname || user.unique_id || ''),
			handle: user.unique_id ? '@' + user.unique_id : '',
			avatar: image(user.avatar_thumb) || image(user.avatar_medium),
			text: text,
			likes: Number(raw.digg_count) > 0 ? ds.formatCount(Number(raw.digg_count)) : '',
			time: ds.timeAgo(raw.create_time),
			pinned: !!raw.author_pin || Number(raw.stick_position) > 0,
			hearted: !!raw.is_author_digged,
			creator: (!!item.authorId && String(user.uid || '') === item.authorId)
				|| (!!item.handle && user.unique_id === item.handle)
				|| labels.some((l) => Number(l && l.type) === 1),
			verified: !!(user.custom_verify || user.enterprise_verify_reason || Number(user.verification_type) === 1),
			edited: !!raw.is_edited,
			replyCount: Number(raw.reply_comment_total) || 0,
			replies: [],
			repliesOpen: false,
			repliesLoading: false,
			repliesHasMore: Number(raw.reply_comment_total) > 0,
			rc: 0
		};
	}

	function absorb(json) {
		const added = [];
		for (const raw of json.comments || []) {
			if (!raw || !raw.cid || cm.seen.has(String(raw.cid))) continue;
			const c = toComment(raw);
			if (!c.text) continue;
			cm.seen.set(c.id, c);
			added.push(c);
		}
		const list = comments.state.items.concat(added);
		const pinned = list.filter((c) => c.pinned);
		comments.state.items = pinned.length ? pinned.concat(list.filter((c) => !c.pinned)) : list;
		cm.cursor = Number(json.cursor) || cm.cursor + 20;
		cm.hasMore = !!Number(json.has_more);
		const total = Number(json.total);
		if (total > 0) comments.state.total = ds.formatCount(total);
	}

	function resetComments(id) {
		cm.run++;
		cm.cursor = 0;
		cm.hasMore = false;
		cm.busy = false;
		cm.viaPanel = false;
		cm.seen = new Map();
		const item = items.get(id);
		comments.set({
			id: id, loading: true, signIn: false, disabled: false, error: '', sort: '', sorts: [], hasMore: false, items: [],
			total: item && item.comments !== '' ? ds.formatCount(item.comments) : ''
		});
	}

	function loadComments(firstPage, byUser) {
		const id = comments.state.id;
		if (!id || cm.busy) return;
		if (cm.panel && !firstPage) {
			pagePanel();
			return;
		}
		if (!byUser && commentBackoff.waiting()) {
			commentError(lastRefusal, true);
			return;
		}
		cm.busy = true;
		const run = cm.run;
		comments.set({loading: true, error: ''});
		apiGet('/api/comment/list/', {aweme_id: id, cursor: String(cm.cursor), count: '20', enter_from: 'tiktok_web', fromWeb: '1'}).then((json) => {
			if (run !== cm.run) return;
			ds.safe(() => finishPage(json, firstPage));
		}, (e) => {
			if (run === cm.run) commentError('Could not load comments.', false);
			ds.debug('tiktok comments: ' + e);
		});
	}

	const NO_COMMENTS = 'TikTok did not return comments. It may want you to sign in or verify first.';

	function finishPage(json, firstPage) {
		if (!json) {
			if (firstPage && !cm.panel) openPanel();
			else pageRefused(NO_COMMENTS);
			return;
		}
		const code = Number(json.status_code != null ? json.status_code : json.statusCode) || 0;
		if (code !== 0 && !Array.isArray(json.comments)) {
			const item = items.get(comments.state.id);
			if (item && item.commentsOff) {
				cm.busy = false;
				comments.set({loading: false, disabled: true});
			} else if (/^102\d\d$/.test(code)) commentError('This post is not available.', false);
			else pageRefused('TikTok refused the comments (' + code + ').');
			return;
		}
		cm.busy = false;
		commentBackoff.ok();
		absorb(json);
		const item = items.get(comments.state.id);
		const empty = !comments.state.items.length;
		comments.set({
			loading: false, error: '', signIn: false,
			hasMore: cm.hasMore && !comments.full(),
			disabled: empty && !!(item && item.commentsOff)
		});
	}

	// Fallback: let the page open its own comment panel (covered by the video) and read the response it gets.
	function openPanel() {
		const wait = 600 - (performance.now() - curSince);
		if (wait > 0) {
			const queued = cm.run;
			setTimeout(() => ds.safe(() => {
				if (queued === cm.run) openPanel();
			}), wait);
			return;
		}
		const button = actionButton('comment-icon');
		const list = $('#column-list-container');
		if (!button || (list && list.getAttribute('data-comment-panel-open') === 'true')) {
			commentRefused(NO_COMMENTS);
			return;
		}
		cm.panel = cm.viaPanel = true;
		const run = cm.run;
		lastCommentRequest = performance.now();
		button.click();
		setTimeout(() => {
			if (run === cm.run && cm.busy && !comments.state.items.length) commentRefused(NO_COMMENTS);
		}, 7000);
	}

	// The panel loads on by itself once its own list is at the end.
	function pagePanel() {
		const close = $('[data-key-interaction="comment_close"]');
		const root = close && (close.closest('aside') || close.closest('section'));
		const lists = root ? [root].concat($$('*', root)).filter((el) =>
			el.scrollHeight > el.clientHeight + 4 && /auto|scroll/.test(getComputedStyle(el).overflowY)) : [];
		const run = cm.run;
		const cursor = cm.cursor;
		cm.busy = true;
		comments.set({loading: true, error: '', signIn: false});
		for (const el of lists) {
			// A list that already is at the end only notices a move.
			el.scrollTo({top: Math.max(0, el.scrollTop - 400), behavior: 'instant'});
			setTimeout(() => el.scrollTo({top: el.scrollHeight, behavior: 'instant'}), 60);
		}
		setTimeout(() => {
			if (run === cm.run && cm.busy && cm.cursor === cursor) pageRefused(NO_COMMENTS);
		}, 7000);
	}

	function closePanel() {
		if (!cm.panel) return;
		cm.panel = false;
		const b = $('[data-key-interaction="comment_close"] button');
		if (b) b.click();
	}

	ds.tapResponses(/\/api\/comment\/list\/(?:\?|$)/, (text, url) => {
		const q = new URL(url).searchParams;
		if (!cm.panel || q.get('aweme_id') !== comments.state.id || text.charCodeAt(0) !== 123) return;
		finishPage(JSON.parse(text), false);
	});

	function setCommentsOpen(open) {
		open = !!open;
		if (open === comments.state.open) {
			if (open) comments.push(true);
			return;
		}
		if (!open) {
			cm.run++;
			cm.busy = false;
			clearTimeout(cm.reopen);
			closePanel();
			comments.set({open: false, loading: false});
			return;
		}
		comments.state.open = true;
		// A list from the panel can only go on with the panel open.
		if (curId && comments.state.id === curId && comments.state.items.length && !comments.state.error && !(cm.viaPanel && cm.hasMore)) {
			comments.push(true);
			return;
		}
		resetComments(curId);
		if (curId) loadComments(true);
	}

	// Comments follow the video. The delay keeps fast scrolling from asking for every video on the way.
	function followComments() {
		if (!comments.state.open || comments.state.id === curId) return;
		closePanel();
		resetComments(curId);
		clearTimeout(cm.reopen);
		const id = curId;
		cm.reopen = setTimeout(() => {
			if (comments.state.open && comments.state.id === id && curId === id) loadComments(true);
		}, 350);
	}

	function loadReplies(id) {
		const c = cm.seen.get(String(id));
		if (!c || c.repliesLoading) return;
		c.repliesOpen = true;
		if (!c.repliesHasMore) {
			comments.push(true);
			return;
		}
		const run = cm.run;
		c.repliesLoading = true;
		comments.push();
		const done = () => {
			c.repliesLoading = false;
			if (cm.seen.get(c.id) === c) comments.push();
		};
		apiGet('/api/comment/list/reply/', {item_id: comments.state.id, comment_id: c.id, cursor: String(c.rc), count: '10', enter_from: 'tiktok_web', fromWeb: '1'})
			.then((json) => {
				if (run === cm.run && json && Array.isArray(json.comments)) {
					const known = new Set(c.replies.map((r) => r.id));
					for (const raw of json.comments) {
						if (!raw || !raw.cid || known.has(String(raw.cid))) continue;
						const r = toComment(raw);
						if (r.text && c.replies.length < ds.MAX_REPLIES) c.replies.push(r);
					}
					c.rc = Number(json.cursor) || c.rc + 10;
					c.repliesHasMore = !!Number(json.has_more) && c.replies.length < ds.MAX_REPLIES;
				} else if (run === cm.run) {
					ds.debug('tiktok replies came back empty');
					c.repliesOpen = c.replies.length > 0;
				}
				done();
			}, () => {
				c.repliesOpen = c.replies.length > 0;
				done();
			});
	}

	// ------------------------------------------------------------------ main loop

	let solo = null;

	function media() {
		return curArticle ? articleVideo(curArticle) : solo;
	}

	// Pages without a known list of posts: the video that plays.
	function soloVideo() {
		const all = $$('video').filter((v) => v === solo || v.getBoundingClientRect().width * v.getBoundingClientRect().height > 10000);
		const keep = all.includes(solo) ? solo : null;
		if (keep && (!keep.paused || userPaused || gate)) return keep;
		return all.find((v) => !v.paused) || keep || all.sort((a, b) => ds.visibleRatio(b) - ds.visibleRatio(a))[0] || null;
	}

	function markSolo(video) {
		if (solo && solo !== video) solo.removeAttribute('data-ds-solo');
		solo = video;
		if (video && !video.hasAttribute('data-ds-solo')) video.setAttribute('data-ds-solo', '1');
	}

	function wrapperId(video) {
		const m = video && /(\d{15,22})$/.exec((video.closest('[id^="xgwrapper"]') || video).id);
		return m ? m[1] : '';
	}

	function fit(article, video) {
		if (!article || !video || !video.videoWidth) return;
		const ratio = video.videoWidth / video.videoHeight;
		const view = innerWidth / Math.max(1, innerHeight);
		const kept = Math.min(ratio, view) / Math.max(ratio, view);
		const want = ratio <= 0.8 && kept > 0.7 ? 'cover' : 'contain';
		if (article.getAttribute('data-ds-fit') !== want) article.setAttribute('data-ds-fit', want);
	}

	function tryPlay(v) {
		const now = performance.now();
		if (now - lastPlayTry < 700) return;
		lastPlayTry = now;
		const p = v.play();
		if (p && p.catch) p.catch(() => {});
	}

	const gapClock = ds.createGapClock();

	// Time spent frozen or hidden must not count as waiting.
	function skipGap(gap) {
		curSince += gap;
		if (loginSince) loginSince += gap;
		if (errorSince) errorSince += gap;
		if (frozenSince) frozenSince += gap;
		if (captchaSince) captchaSince += gap;
		if (declinedAt) declinedAt += gap;
		if (offSince) offSince += gap;
		if (pending) pending.since += gap;
	}

	function tick() {
		const feed = onFeed();
		const now = performance.now();
		const gap = gapClock();
		if (gap) skipGap(gap);
		ds.setAttr('data-ds-tt', feed ? '1' : '0');
		if (!feed) {
			hidePhotos();
			markSolo(null);
			curArticle = null;
			ds.setActiveVideo(null);
			ds.setCaption('', '', false);
			gate = offFeedGate(now);
			return;
		}
		offSince = 0;
		const list = articles();
		const article = activeArticle(list) || (list.includes(curArticle) ? curArticle : null);
		const before = solo;
		markSolo(list.length ? article && article.tagName !== 'ARTICLE' ? articleVideo(article) : null : soloVideo());
		updateGate();
		watchFeed(list.length > 0 || (!!solo && solo.readyState > 0));
		servePending(list);

		const moved = article !== curArticle || (!article && !!solo && solo !== before);
		const path = VIDEO_PATH.exec(location.pathname);
		let id = article ? articleId(article) : solo ? (path && path[1]) || wrapperId(solo) : curId;
		if (!moved && !id) id = curId;
		// The same post may be mounted anew, and an id that only shows up late is no new post either.
		const fresh = (id !== curId && (moved || !!curId)) || (moved && (!!article || !!solo) && !id);
		curArticle = article;
		curId = id;
		if (fresh) {
			curSince = now;
			userPaused = false;
			stuckTries = 0;
			heldAudio = null;
		}
		const item = items.get(curId);
		const v = media();

		const photos = curArticle && !(item && item.live) ? photosOf(curArticle, item) : [];
		if (photos.length && curId) showPhotos(curId, photos);
		else hidePhotos();
		tickPhotos();
		const hold = userPaused || !!gate;
		if (photo.id) photo.paused = hold;

		const audio = photoAudio();
		serveAudio(audio, hold);
		ds.setActiveVideo(audio ? null : v, undefined, audio);
		if (curArticle) fit(curArticle, v);
		for (const a of list) {
			if (a === curArticle) continue;
			const other = articleVideo(a);
			if (other && !other.paused && now - curSince > 400) other.pause();
		}
		if (v) {
			if (hold) {
				if (!v.paused) v.pause();
			} else if (v.paused && !v.ended && v.readyState >= 2) tryPlay(v);
			if (!hold && v.readyState >= 3 && v.currentTime > 1) notePlayed(curId);
		} else if (photo.id && photo.t > 1) notePlayed(curId);

		autoScroll.tick(curId, gate ? null : photo.id ? photoMedia : v);
		watchStuck(v, item, now);
		followComments();
		ds.setCaption(item ? item.handle ? '@' + item.handle : item.name : domChannel(), item ? item.title : domTitle(), !gate && !!curId);
	}

	// Live rooms and posts that never become playable are skipped.
	function watchStuck(v, item, now) {
		// Skipping on and on means the trouble is not the post.
		if (!curArticle || gate || loginSince || userPaused || skips >= 8) return;
		const age = now - curSince;
		if (isLive(curArticle, item)) {
			if (age > 700 && stuckTries < 2) {
				stuckTries++;
				skips++;
				if (!step(dir) && dir < 0) step(1);
			}
			return;
		}
		if (photo.id) return;
		const ok = v && v.readyState >= 2 && v.videoWidth > 0;
		if (ok) return;
		if (age > 14000 && stuckTries < 1) {
			stuckTries++;
			skips++;
			ds.debug('tiktok skipped a post that did not play');
			if (!step(dir)) step(1);
		}
	}

	function domChannel() {
		const a = (curArticle && $('[data-e2e="video-author-uniqueid"]', curArticle)) || $('[data-e2e="video-author-avatar"]');
		if (!a) return '';
		const m = /\/@([^/?]+)/.exec(a.getAttribute('href') || '');
		return m ? '@' + m[1] : ds.oneLine(a.textContent, 80);
	}

	function domTitle() {
		const el = (curArticle && $('[data-e2e="video-desc"]', curArticle)) || $('[data-e2e="video-desc"], [data-e2e="browse-video-desc"]');
		return el ? ds.oneLine(el.textContent, 300) : '';
	}

	function domCount(name) {
		const el = (curArticle && $('[data-e2e="' + name + '"]', curArticle)) || $('[data-e2e="' + name + '"]');
		return el ? ds.oneLine(el.textContent, 16) : '';
	}

	function read() {
		const feed = onFeed();
		if (!feed) return {title: document.title, channel: ds.host, s: signedIn(), bg: !!gate};
		const item = items.get(curId);
		const v = media();
		const base = photo.id ? {
			t: Math.min(photo.t, photo.duration), d: photo.duration, r: 1, p: photo.paused, b: !photo.ready, vr: photo.ready
		} : ds.videoState(v);
		return Object.assign(base, {
			id: curId,
			title: item ? item.title : domTitle(),
			channel: item ? item.handle ? '@' + item.handle : item.name : domChannel(),
			avatar: item ? item.avatar : '',
			l: isLiked(),
			s: signedIn(),
			sh: true,
			bg: !!gate,
			likes: item && item.likes !== '' ? ds.formatCount(item.likes) : domCount('like-count'),
			commentsCount: item && item.comments !== '' ? ds.formatCount(item.comments) : domCount('comment-count'),
			url: location.href
		});
	}

	const pusher = ds.createStatePusher(read);
	const autoScroll = ds.createAutoScroll(() => step(1), () => userPaused || !!comments.state.open);

	function setPaused(p) {
		userPaused = !!p;
		const v = media();
		if (photo.id) photo.paused = userPaused;
		if (userPaused) {
			if (v) v.pause();
		} else if (!gate) {
			lastPlayTry = 0;
			if (v) tryPlay(v);
		}
		serveAudio(photoAudio(), userPaused || !!gate);
		pusher.soon();
	}

	const installed = ds.install({
		next() {
			step(1);
		},
		prev() {
			step(-1);
		},
		togglePlayPause() {
			const v = media();
			setPaused(photo.id ? !photo.paused : v ? !v.paused : !userPaused);
		},
		setPaused: setPaused,
		toggleLike() {
			if (!signedIn()) {
				ds.event('signin_required');
				return;
			}
			const b = likeButton();
			if (!b) return;
			const before = isLiked();
			const id = curId;
			b.click();
			let tries = 0;
			const check = () => {
				if (curId !== id) return;
				const now = isLiked();
				if (now !== before) {
					const item = items.get(id);
					if (item) item.liked = now;
					ds.event(now ? 'liked' : 'unliked');
					pusher.push(true);
				} else if (++tries < 12) setTimeout(() => ds.safe(check), 100);
			};
			setTimeout(() => ds.safe(check), 60);
		},
		seekRatio(ratio) {
			const r = ds.clamp(Number(ratio) || 0, 0, 1);
			autoScroll.noteSeek();
			if (photo.id) {
				photo.t = r * Math.max(0, photo.duration - 0.1);
				tickPhotos();
			} else {
				const v = media();
				if (!v || !Number.isFinite(v.duration) || v.duration <= 0) return;
				v.currentTime = r * Math.max(0, v.duration - 0.05);
			}
			pusher.push(true);
		},
		setCommentsOpen: setCommentsOpen,
		isCommentsOpen() {
			return !!comments.state.open;
		},
		loadMoreComments() {
			if (comments.state.open && cm.hasMore && !comments.full()) loadComments(false);
		},
		loadReplies: loadReplies,
		setCommentsSort() {},
		retryComments() {
			if (!comments.state.open) return;
			if (comments.state.items.length && comments.state.id === curId) loadComments(false, true);
			else {
				closePanel();
				resetComments(curId);
				if (curId) loadComments(true, true);
			}
			comments.push(true);
		}
	});
	if (!installed) return;

	readRetry();
	ds.setAttr('data-ds-tt', onFeed() ? '1' : '0');
	ds.loop(tick, 200);
	ds.loop(tickSubs, 120);
	pusher.start(200);
	// Reacts to a new active post without waiting for the next poll.
	document.addEventListener('scroll', () => ds.safe(() => {
		if (document.hidden || !onFeed()) return;
		const article = activeArticle(articles());
		if (article && article !== curArticle) tick();
	}), true);
	document.addEventListener('playing', () => ds.safe(() => {
		if (!document.hidden) pusher.push(false);
	}), true);
})();
