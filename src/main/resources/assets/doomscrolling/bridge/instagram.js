// Instagram Reels bridge. Instagram's own <video> elements do the playing, this file only picks, frames and drives them.
(function () {
	'use strict';
	if (window.top !== window || !/(^|\.)instagram\.com$/i.test(location.hostname)) return;
	const C = window.__dsCommon;
	if (!C || window.__doomscrolling) return;

	const APP_ID = '936619743392459';
	const ROOT_ATTR = 'data-ds-ig';
	const ROW_ATTR = 'data-ds-ig-row';
	const SCROLLER_ATTR = 'data-ds-ig-scroller';
	const ACTIVE_ATTR = 'data-ds-ig-active';
	const SHORTCODE_ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_';
	const MAX_MEDIA = 600;

	const st = {
		id: '',
		item: null,
		video: null,
		src: '',
		videoMs: -1e9,
		staleCode: '',
		scroller: null,
		userPaused: false,
		endedMs: -1e9,
		lastPlayMs: -1e9,
		navMs: -1e9,
		navItem: null,
		hop: null,
		wantNextUntil: 0,
		blocked: false,
		wallSince: 0,
		stoppedSince: 0,
		offSince: 0,
		popupMs: -1e9,
		noVideoSince: 0,
		marked: null,
		subtitlesKey: '',
		realign: false
	};

	// ------------------------------------------------------------------ routes and session

	function onFeed() {
		return /^\/reels?(\/|$)/i.test(location.pathname) && !/^\/reels\/audio\//i.test(location.pathname);
	}

	function onAuthRoute() {
		return /^\/(accounts\/(login|emailsignup|signup|password|suspended)|challenge|two_factor|consent|auth_platform)/i.test(location.pathname);
	}

	function cookie(name) {
		const m = ('; ' + (document.cookie || '')).match(new RegExp('; ' + name + '=([^;]*)'));
		return m ? m[1] : '';
	}

	// Instagram's own module loader, used read only for request tokens.
	function pageModule(name) {
		try {
			return typeof window.require === 'function' ? window.require(name) : null;
		} catch (_) {
			return null;
		}
	}

	function isSignedIn() {
		if (onAuthRoute()) return false;
		if (/^\d+$/.test(cookie('ds_user_id'))) return !pageSaysGuest();
		return !!document.querySelector('a[href^="/direct/inbox"]');
	}

	// The cookie outlives a revoked session, the page itself then knows no viewer.
	let guestCheck = {at: -1e9, guest: false};

	function pageSaysGuest() {
		const now = performance.now();
		if (now - guestCheck.at > 5000) {
			const user = pageModule('CurrentUserInitialData');
			const viewer = user && pageModule('PolarisViewer');
			guestCheck = {
				at: now,
				guest: !!viewer && user.USER_ID === '0' && user.NON_FACEBOOK_USER_ID === '0' && !viewer.id && !viewer.data
			};
		}
		return guestCheck.guest;
	}

	// ------------------------------------------------------------------ media data

	const media = new Map();

	function pkToCode(pk) {
		try {
			let n = BigInt(pk);
			let code = '';
			while (n > 0n) {
				code = SHORTCODE_ALPHABET[Number(n % 64n)] + code;
				n /= 64n;
			}
			return code;
		} catch (_) {
			return '';
		}
	}

	function codeToPk(code) {
		// Private posts carry a longer code, only the first 11 characters are the id.
		const c = String(code || '').slice(0, 11);
		if (!/^[\w-]{5,11}$/.test(c)) return '';
		let n = 0n;
		for (const ch of c) n = n * 64n + BigInt(SHORTCODE_ALPHABET.indexOf(ch));
		return n.toString();
	}

	function mediaFor(code) {
		return media.get(code) || null;
	}

	function pkFor(code) {
		const m = mediaFor(code);
		return (m && m.pk) || codeToPk(code);
	}

	function countOf(v) {
		if (typeof v === 'number') return v;
		if (v && typeof v.count === 'number') return v.count;
		return undefined;
	}

	function learnMedia(node) {
		const code = node.code || node.shortcode;
		if (typeof code !== 'string' || !/^[\w-]{5,60}$/.test(code)) return;
		const pk = (String(node.pk || node.id || '').match(/\d{10,25}/) || [''])[0];
		if (!pk) return;
		const user = node.user || node.owner || null;
		const cap = node.caption;
		const edge = node.edge_media_to_caption && node.edge_media_to_caption.edges && node.edge_media_to_caption.edges[0];
		const images = node.image_versions2 && node.image_versions2.candidates;
		const fresh = {
			code: code,
			pk: pk,
			title: typeof cap === 'string' ? cap : (cap && cap.text) || (edge && edge.node && edge.node.text),
			username: user && user.username,
			userPk: user && (user.pk || user.id) ? String(user.pk || user.id) : undefined,
			avatar: user && user.profile_pic_url,
			likes: node.like_and_view_counts_disabled ? undefined : countOf(node.like_count !== undefined ? node.like_count : node.edge_media_preview_like),
			comments: countOf(node.comment_count !== undefined ? node.comment_count : node.edge_media_to_comment),
			liked: typeof node.has_liked === 'boolean' ? node.has_liked : undefined,
			commentsDisabled: typeof node.comments_disabled === 'boolean' ? node.comments_disabled : undefined,
			subtitles: typeof node.video_subtitles_uri === 'string' ? node.video_subtitles_uri : undefined,
			poster: images && images[0] ? images[0].url : node.display_url
		};
		if (fresh.title === undefined && !fresh.username && fresh.likes === undefined && !fresh.poster) return;
		const old = media.get(code) || {};
		for (const key in fresh) {
			if (fresh[key] !== undefined && fresh[key] !== null) old[key] = fresh[key];
		}
		media.delete(code);
		media.set(code, old);
		while (media.size > MAX_MEDIA) media.delete(media.keys().next().value);
	}

	function parseJson(text) {
		const body = text.startsWith('for (;;);') ? text.slice(9) : text;
		try {
			return [JSON.parse(body)];
		} catch (_) {
			const out = [];
			for (const line of body.split('\n')) {
				try {
					if (line.trim()) out.push(JSON.parse(line));
				} catch (_) {}
			}
			return out;
		}
	}

	function ingest(text, request) {
		const hasMedia = /"(code|shortcode)"\s*:/.test(text) && /"(video_versions|like_count|caption|profile_pic_url)"\s*:/.test(text);
		const hasComments = native.active && /"(comment_like_count|child_comment_count)"\s*:/.test(text);
		if (!hasMedia && !hasComments) return;
		for (const root of parseJson(text)) {
			if (hasMedia) C.walk(root, learnMedia);
			if (hasComments) native.learn(root, request || '');
		}
	}

	const scanned = new WeakSet();

	function scanScripts() {
		for (const s of document.querySelectorAll('script[type="application/json"]')) {
			if (scanned.has(s)) continue;
			const text = s.textContent || '';
			// A script that is still being parsed has no closing brace yet.
			if (!text || !/[}\]]\s*$/.test(text)) continue;
			scanned.add(s);
			C.safe(() => ingest(text));
		}
	}

	// ------------------------------------------------------------------ feed structure

	function feedVideos() {
		const out = [];
		for (const v of document.querySelectorAll('video')) {
			if (!v.closest('[role="dialog"]')) out.push(v);
		}
		return out;
	}

	function findScroller(el) {
		if (st.scroller && st.scroller.isConnected && st.scroller.contains(el)) return st.scroller;
		for (let cur = el && el.parentElement; cur && cur !== document.body; cur = cur.parentElement) {
			const cs = getComputedStyle(cur);
			if (!/auto|scroll/.test(cs.overflowY)) continue;
			if (cur.scrollHeight > cur.clientHeight + 20 || cs.scrollSnapType !== 'none') {
				st.scroller = cur;
				return cur;
			}
		}
		return null;
	}

	// The box that scrolls as one unit for this video.
	function itemOf(video) {
		const stop = findScroller(video) || document.body;
		let single = video;
		for (let cur = video.parentElement; cur && cur !== stop; cur = cur.parentElement) {
			if (getComputedStyle(cur).scrollSnapAlign !== 'none') return cur;
			if (cur.querySelectorAll('video').length > 1) break;
			single = cur;
		}
		return single;
	}

	function snapDistance(item) {
		const r = item.getBoundingClientRect();
		const view = st.scroller && st.scroller.isConnected ? st.scroller.getBoundingClientRect() : {top: 0, bottom: innerHeight};
		if (/start/.test(getComputedStyle(item).scrollSnapAlign)) return Math.abs(r.top - view.top);
		return Math.abs((r.top + r.bottom) / 2 - (Math.max(view.top, 0) + Math.min(view.bottom, innerHeight)) / 2);
	}

	function pickActive() {
		const videos = feedVideos();
		if (!videos.length) return null;
		const held = performance.now() - st.navMs < 600 ? st.navItem : null;
		let best = null;
		for (const v of videos) {
			const item = itemOf(v);
			if (held && item === held) return {video: v, item: item};
			const r = item.getBoundingClientRect();
			if (r.width < 30 || r.height < 30) continue;
			const d = snapDistance(item);
			if (!best || d < best.d) best = {video: v, item: item, d: d};
		}
		if (best) return best;
		// Mid layout nothing has a size: stay on the current reel.
		const keep = videos.includes(st.video) ? st.video : videos[0];
		return {video: keep, item: itemOf(keep)};
	}

	function fiberId(el) {
		const key = Object.keys(el).find((k) => k.startsWith('__reactFiber$'));
		let fiber = key ? el[key] : null;
		for (let i = 0; fiber && i < 45; i++, fiber = fiber.return) {
			const props = fiber.memoizedProps;
			if (!props || typeof props !== 'object') continue;
			for (const name in props) {
				const v = props[name];
				if (/^(code|shortcode|mediaCode)$/.test(name) && typeof v === 'string' && /^[\w-]{9,60}$/.test(v)) return v;
				if (v && typeof v === 'object' && typeof v.code === 'string' && v.pk && /^[\w-]{9,60}$/.test(v.code)) {
					learnMedia(v);
					return v.code;
				}
				if (/^(media|post|video)_?(id|fbid|pk)$/i.test(name) && /^\d{15,25}(_\d+)?$/.test(String(v))) return pkToCode(String(v).split('_')[0]);
			}
		}
		return '';
	}

	const idCache = new WeakMap();

	function addressCode() {
		const m = location.pathname.match(/^\/reels?\/([\w-]{9,60})/);
		return m ? m[1] : '';
	}

	function idOf(item, video) {
		const src = video.currentSrc || video.src || '';
		const cached = idCache.get(video);
		if (cached && src && cached.src === src && cached.item === item) return cached.id;
		let id = '';
		// The player instance key is "id-vpuid-" + media pk + a 36 character uuid.
		const keyed = item.querySelector('[data-instancekey^="id-vpuid-"]');
		const m = keyed && keyed.getAttribute('data-instancekey').match(/^id-vpuid-(\d{10,25})[0-9a-f-]{36}$/i);
		if (m) id = pkToCode(m[1]);
		if (!id) {
			for (const a of item.querySelectorAll('a[href*="/reel/"], a[href*="/reels/"], a[href*="/p/"]')) {
				const h = (a.getAttribute('href') || '').match(/^(?:https:\/\/www\.instagram\.com)?\/(?:[\w.]+\/)?(?:reels?|p)\/([\w-]{9,60})\/?/);
				if (h && h[1] !== 'audio') {
					id = h[1];
					break;
				}
			}
		}
		if (!id || !mediaFor(id)) {
			const viaPage = C.safe(() => fiberId(video), '');
			if (!id) id = viaPage;
		}
		if (!id) {
			// The address follows the reel that plays, and still names the previous one right after a move.
			if (video !== st.video || src !== st.src || video.paused) return '';
			id = addressCode();
			if (!id || (id === st.staleCode && performance.now() - st.videoMs < 4000)) return '';
		}
		if (src) idCache.set(video, {src: src, item: item, id: id});
		return id;
	}

	// ------------------------------------------------------------------ visuals

	const CSS = `
		html[${ROOT_ATTR}], html[${ROOT_ATTR}] body {
			background: #0f0f0f !important;
			overflow: hidden !important;
		}
		html[${ROOT_ATTR}] ::-webkit-scrollbar { display: none !important; }
		html[${ROOT_ATTR}], html[${ROOT_ATTR}] * { scrollbar-width: none !important; }
		#ds-ig-cover {
			display: none;
			position: fixed;
			inset: 0;
			width: 100vw;
			height: 100vh;
			max-width: none;
			max-height: none;
			margin: 0;
			padding: 0;
			border: 0;
			background: #0f0f0f;
			pointer-events: none;
			z-index: 2147483630;
		}
		html[${ROOT_ATTR}] #ds-ig-cover { display: block !important; }
		html[${ROOT_ATTR}] [${SCROLLER_ATTR}] {
			position: fixed !important;
			inset: 0 !important;
			width: 100vw !important;
			height: 100vh !important;
			max-height: none !important;
			margin: 0 !important;
			padding: 0 !important;
		}
		html[${ROOT_ATTR}] [${ROW_ATTR}] {
			height: 100vh !important;
			min-height: 100vh !important;
			box-sizing: border-box !important;
		}
		html[${ROOT_ATTR}] video[${ACTIVE_ATTR}] {
			visibility: visible !important;
			display: block !important;
			position: fixed !important;
			inset: 0 !important;
			width: 100vw !important;
			height: 100vh !important;
			max-width: none !important;
			max-height: none !important;
			min-width: 0 !important;
			min-height: 0 !important;
			margin: 0 !important;
			padding: 0 !important;
			border: 0 !important;
			border-radius: 0 !important;
			opacity: 1 !important;
			transform: none !important;
			filter: none !important;
			clip-path: none !important;
			overflow: hidden !important;
			object-position: center !important;
			object-fit: cover !important;
			pointer-events: none !important;
			z-index: 2147483640 !important;
			background: #0f0f0f var(--ds-ig-poster, none) center / cover no-repeat !important;
		}
		html[${ROOT_ATTR}] video[${ACTIVE_ATTR}="contain"] {
			object-fit: contain !important;
			background-size: contain !important;
		}
		#ds-caption-overlay[popover] {
			inset: auto 0 0 0 !important;
			width: 100vw;
			max-width: none;
			margin: 0;
			border: 0;
			overflow: hidden;
		}
		html[${ROOT_ATTR}] video::cue {
			font-family: "Roboto", "Segoe UI", sans-serif;
			font-size: clamp(16px, 5.2vw, 34px);
			font-weight: 700;
			background: rgba(12, 12, 12, .8);
			color: #fff;
		}
	`;

	function setRoot(on) {
		const root = document.documentElement;
		if (root && root.hasAttribute(ROOT_ATTR) !== on) root.toggleAttribute(ROOT_ATTR, on);
	}

	// Later popovers paint above earlier ones. Returns true when the element went in (again) and is on top now.
	function toTopLayer(el, again) {
		if (typeof el.showPopover !== 'function') return false;
		try {
			if (el.getAttribute('popover') !== 'manual') el.setAttribute('popover', 'manual');
			const open = el.matches(':popover-open');
			if (open && !again) return false;
			if (open) el.hidePopover();
			el.showPopover();
			return true;
		} catch (_) {
			// A popover attribute without an open popover would hide the element.
			el.removeAttribute('popover');
			return false;
		}
	}

	// Hides the page itself. It must not be done with visibility or display: Instagram stops tracking reels it considers hidden.
	function ensureCover() {
		let cover = document.getElementById('ds-ig-cover');
		if (!cover) {
			if (!document.body) return false;
			cover = document.createElement('div');
			cover.id = 'ds-ig-cover';
			document.body.appendChild(cover);
		}
		return toTopLayer(cover, false);
	}

	// Narrow layouts show two reels at once and Instagram may count the other one as current. One row per screen keeps
	// its own tracking (address, paging, autoplay) on the reel that is shown.
	function fillRows(item) {
		const scroller = st.scroller;
		if (!scroller || !item.isConnected || !scroller.contains(item)) return;
		const snaps = (el) => getComputedStyle(el).scrollSnapAlign !== 'none';
		if (!snaps(item)) return;
		const top = scroller.getBoundingClientRect().top;
		if (!scroller.hasAttribute(SCROLLER_ATTR) && (top > 4 || item.offsetHeight < innerHeight * 0.95)) {
			scroller.setAttribute(SCROLLER_ATTR, '');
			st.realign = true;
		}
		if (!scroller.hasAttribute(SCROLLER_ATTR)) return;
		for (const row of item.parentElement.children) {
			if (row.hasAttribute(ROW_ATTR) || !snaps(row)) continue;
			row.setAttribute(ROW_ATTR, '');
			st.realign = true;
		}
		if (!st.realign) return;
		st.realign = false;
		scrollToItem(item);
	}

	function unmark(video) {
		C.safe(() => {
			if (video.matches(':popover-open')) video.hidePopover();
		});
		video.removeAttribute('popover');
		video.removeAttribute(ACTIVE_ATTR);
		video.style.removeProperty('--ds-ig-poster');
	}

	function posterFor(item, id) {
		const m = mediaFor(id);
		if (m && m.poster) return m.poster;
		const img = item && item.querySelector('img[aria-hidden="true"][src], img[src][alt=""]');
		return img ? img.currentSrc || img.src : '';
	}

	function fitFor(video) {
		const w = video.videoWidth;
		const h = video.videoHeight;
		if (!w || !h) return 'cover';
		const aspect = w / h;
		return aspect <= 0.74 || Math.abs(aspect - innerWidth / Math.max(1, innerHeight)) < 0.12 ? 'cover' : 'contain';
	}

	// The active video goes into the top layer, so no ancestor transform, clip, filter or stacking context can hide it.
	function showVideo(video, item, id) {
		if (st.marked && st.marked !== video) {
			unmark(st.marked);
			st.marked = null;
		}
		const covered = onFeed() && C.safe(ensureCover, false);
		if (!video) return;
		const fit = fitFor(video);
		if (video.getAttribute(ACTIVE_ATTR) !== fit) video.setAttribute(ACTIVE_ATTR, fit);
		const url = video.readyState >= 2 ? '' : posterFor(item, id);
		const poster = url ? 'url("' + url.replace(/["\\\n]/g, '') + '")' : 'none';
		if (video.style.getPropertyValue('--ds-ig-poster') !== poster) video.style.setProperty('--ds-ig-poster', poster);
		st.marked = video;
		const raised = toTopLayer(video, covered);
		const box = document.getElementById('ds-caption-overlay');
		if (box) toTopLayer(box, raised);
	}

	// ------------------------------------------------------------------ dialogs

	// "Not now" and "Dismiss". Nothing else is ever pressed by its label.
	const DECLINE = new Set(['not now', 'dismiss', 'jetzt nicht', 'ahora no', 'pas maintenant', 'plus tard', 'agora n\u00e3o',
		'non ora', 'niet nu', 'nie teraz', 'inte nu', 'ikke nu', 'ikke n\u00e5', 'ei nyt', 'te\u010f ne', 'lain kali',
		'\u015fimdi de\u011fil', '\u043d\u0435 \u0441\u0435\u0439\u0447\u0430\u0441', '\u5f8c\u3067',
		'\ub098\uc911\uc5d0 \ud558\uae30', '\u4ee5\u540e\u518d\u8bf4', '\u7a0d\u5f8c\u518d\u8aaa']);
	// Dialogs that ask for a choice, a date or consent are never answered for the user.
	const ASKS = 'select, [role="combobox"], [role="listbox"], [role="checkbox"], [role="radio"], [role="switch"], '
		+ 'input:not([type="hidden"]), textarea, iframe, a[href*="/challenge"], a[href*="/policies"], a[href*="/legal"], a[href*="/terms"], '
		+ 'a[href*="/privacy"], a[href*="/consent"]';
	// Not even closed: closing a consent or birthday form could count as an answer.
	const UNTOUCHED = 'select, [role="combobox"], [role="listbox"], [role="checkbox"], [role="radio"], [role="switch"], iframe, '
		+ 'a[href*="/policies/cookies"], a[href*="/legal/cookie"], a[href*="/challenge"], a[href*="/consent"]';
	const dismissed = new WeakMap();

	// The X icon by its drawing, the back arrow is built from the same elements.
	function isCloseIcon(svg) {
		if ((svg.getAttribute('aria-label') || '').toLowerCase() === 'close') return true;
		const line = svg.querySelector('polyline');
		return !!line && /^20\.643[ ,]3\.357[ ,]12[ ,]12[ ,]3\.353[ ,]20\.647$/.test((line.getAttribute('points') || '').trim());
	}

	function closeControl(dialog) {
		if (dialog.querySelector(UNTOUCHED)) return null;
		for (const svg of dialog.querySelectorAll('svg')) {
			const button = isCloseIcon(svg) ? svg.closest('button, [role="button"]') : null;
			if (button && dialog.contains(button)) return button;
		}
		return null;
	}

	function declineControl(dialog) {
		if (dialog.querySelector(ASKS)) return null;
		const hits = Array.from(dialog.querySelectorAll('button, [role="button"]'))
			.filter((b) => DECLINE.has(C.oneLine(b.textContent, 40).toLowerCase()));
		return hits.length === 1 ? hits[0] : null;
	}

	// Closes what offers a way to close, with at most three clicks per dialog.
	// Returns true when a modal without any way out covers the feed.
	function handleDialogs() {
		const now = performance.now();
		let wall = false;
		for (const d of document.querySelectorAll('[role="dialog"], [role="alertdialog"]')) {
			if (!C.isVisible(d) || C.visibleRatio(d) < 0.03) continue;
			if (native.active && native.owns(d)) continue;
			const seen = dismissed.get(d) || {n: 0, at: -1e9};
			const way = seen.n < 3 ? closeControl(d) || declineControl(d) : null;
			if (way) {
				if (now - seen.at < 1000 * seen.n) continue;
				dismissed.set(d, {n: seen.n + 1, at: now});
				way.click();
				continue;
			}
			if (d.getAttribute('aria-modal') === 'true' || d.querySelector('input[type="password"]')) wall = true;
		}
		return wall;
	}

	function checkWall() {
		const now = performance.now();
		st.popupMs = now;
		const wall = onFeed() && C.safe(handleDialogs, false);
		if (!wall) st.wallSince = 0;
		else if (!st.wallSince) st.wallSince = now;
		return wall;
	}

	function since(active, start, now) {
		return active ? start || now : 0;
	}

	function updateGate(signed) {
		const now = performance.now();
		const feed = onFeed();
		if (now - st.popupMs >= 350) checkWall();
		st.noVideoSince = since(feed && !st.video && document.readyState === 'complete', st.noVideoSince, now);
		st.offSince = since(!feed && !Array.from(document.querySelectorAll('video')).some((v) => !v.paused && C.isShown(v)), st.offSince, now);
		const wallAge = st.wallSince ? now - st.wallSince : 0;
		// Instagram stops the feed behind its guest wall, a play() of ours that slipped in before must not undo that.
		if (!signed && wallAge > 300 && st.video && !st.video.paused) st.video.pause();
		// With an account the feed may go on behind a dialog, only one that stays stopped is blocked.
		const v = st.video;
		const waiting = !!v && v.ended && now - st.endedMs < C.config.autoScrollDelayMs + 1500;
		st.stoppedSince = since(!st.userPaused && !waiting && (!v || v.paused), st.stoppedSince, now);
		const patience = v && v.readyState < 2 ? 8000 : 1500;
		const stopped = !!st.stoppedSince && now - st.stoppedSince > patience;
		const walled = signed ? wallAge > 1500 && stopped : wallAge > 300;
		const starved = !!st.noVideoSince && now - st.noVideoSince > (signed ? 12000 : 8000);
		const lost = !!st.offSince && now - st.offSince > 5000;
		st.blocked = onAuthRoute() || walled || starved || lost;
	}

	// ------------------------------------------------------------------ playback

	function play(video) {
		if (!video || st.blocked || (!isSignedIn() && (st.wallSince || checkWall()))) return;
		st.lastPlayMs = performance.now();
		const p = video.play();
		if (p && p.catch) p.catch(() => {});
	}

	function keepPlaying(video) {
		if (!video) return;
		for (const v of document.querySelectorAll('video')) {
			if (v !== video && !v.paused) v.pause();
		}
		if (st.userPaused) {
			if (!video.paused) video.pause();
			return;
		}
		if (!video.paused || video.readyState < 2 || performance.now() - st.lastPlayMs < 350) return;
		if (video.ended) {
			// Autoscroll moves on by itself, otherwise the reel loops.
			if (C.config.autoScroll && performance.now() - st.endedMs < C.config.autoScrollDelayMs + 1500) return;
			video.currentTime = 0;
		}
		play(video);
	}

	document.addEventListener('ended', (e) => {
		if (e.target === st.video) st.endedMs = performance.now();
	}, true);

	for (const type of ['play', 'playing']) {
		document.addEventListener(type, (e) => {
			const v = e.target;
			if (!v || v.tagName !== 'VIDEO' || !onFeed()) return;
			C.safe(() => {
				updateActive();
				if (v === st.video ? st.userPaused : !!st.video) v.pause();
			});
		}, true);
	}

	function updateActive() {
		const picked = onFeed() ? C.safe(pickActive, null) : null;
		const video = picked ? picked.video : null;
		const item = picked ? picked.item : null;
		const src = video ? video.currentSrc || video.src || '' : '';
		const same = !!src && video === st.video && src === st.src;
		const id = picked ? idOf(item, video) || (same ? st.id : '') : '';
		const other = !same && (id !== st.id || (!id && video !== st.video));
		if (video !== st.video || src !== st.src) {
			st.staleCode = st.video ? addressCode() : '';
			st.videoMs = performance.now();
		}
		st.item = item;
		st.src = src;
		if (item) C.safe(() => fillRows(item));
		if (video !== st.video) {
			st.video = video;
			C.setActiveVideo(video);
		}
		if (other) {
			st.userPaused = false;
			st.endedMs = -1e9;
			st.stoppedSince = 0;
		}
		if (id !== st.id) {
			st.id = id;
			st.subtitlesKey = '';
			comments.onVideo(id);
		}
		showVideo(video, item, id);
	}

	// ------------------------------------------------------------------ navigation

	function realSibling(el, dir) {
		let cur = el;
		do cur = dir > 0 ? cur.nextElementSibling : cur.previousElementSibling;
		while (cur && cur.getBoundingClientRect().height < 40);
		return cur;
	}

	function neighbour(dir, from) {
		if (!from || !from.isConnected) return null;
		const direct = realSibling(from, dir);
		if (direct) return direct;
		// Lists that wrap their rows: take the next video in document order.
		const items = feedVideos().map(itemOf);
		const i = items.indexOf(from);
		return i < 0 ? null : items[i + dir] || null;
	}

	function scrollToItem(target) {
		const scroller = findScroller(target) || document.scrollingElement;
		const view = scroller === document.scrollingElement ? {top: 0, height: innerHeight} : scroller.getBoundingClientRect();
		const r = target.getBoundingClientRect();
		const center = /center/.test(getComputedStyle(target).scrollSnapAlign);
		const delta = center ? r.top + r.height / 2 - (view.top + view.height / 2) : r.top - view.top;
		scroller.scrollTo({top: scroller.scrollTop + delta, behavior: 'instant'});
	}

	function navigate(dir) {
		autoScroll.cancel();
		st.wantNextUntil = 0;
		if (!onFeed()) return;
		updateActive();
		if ((isSignedIn() ? st.blocked : st.wallSince) || !st.item) return;
		move(dir, st.hop && st.hop.item.isConnected ? st.hop.item : st.item, 0);
	}

	function move(dir, from, skipped) {
		const target = neighbour(dir, from);
		if (target) {
			goTo(target, dir, skipped);
		} else if (dir > 0) {
			// The next page is still loading: touch the end of the list and go as soon as a row appears.
			st.wantNextUntil = performance.now() + 6000;
			const s = findScroller(st.item);
			if (s) s.scrollBy({top: s.scrollHeight, behavior: 'instant'});
		}
	}

	function goTo(target, dir, skipped) {
		st.wantNextUntil = 0;
		st.navItem = target;
		st.navMs = performance.now();
		st.hop = target.querySelector('video') ? null : {item: target, dir: dir, at: st.navMs, skipped: skipped};
		autoScroll.hold(1500);
		native.close();
		C.swipe(dir);
		scrollToItem(target);
		updateActive();
		if (st.item === target && st.video) keepPlaying(st.video);
		pusher.push(false);
		pusher.soon();
	}

	// Rows that stay without a video (suggestions, photo ads) are passed over.
	function serveHop() {
		const h = st.hop;
		if (!h) return;
		if (st.item === h.item || !h.item.isConnected || h.item.querySelector('video')) st.hop = null;
		else if (performance.now() - h.at > 1200) {
			st.hop = null;
			if (h.skipped < 6) move(h.dir, h.item, h.skipped + 1);
		}
	}

	const autoScroll = C.createAutoScroll(() => navigate(1), () => st.userPaused || comments.open);

	// ------------------------------------------------------------------ like

	// Finds an action by its icon path, the labels are only a fallback.
	function actionIcon(root, pathRe, labels) {
		if (!root) return null;
		const icons = Array.from(root.querySelectorAll('svg')).filter((s) => !s.closest('[role="dialog"]'));
		return icons.find((s) => {
			const p = s.querySelector('path');
			return !!p && pathRe.test(p.getAttribute('d') || '');
		}) || icons.find((s) => labels.includes((s.getAttribute('aria-label') || '').toLowerCase())) || null;
	}

	function clickable(svg) {
		return svg ? svg.closest('button, [role="button"]') : null;
	}

	function likeIcon() {
		return actionIcon(st.item, /^M(16\.792[ ,]3\.904|34\.6[ ,]3\.1)/, ['like', 'unlike']);
	}

	function iconLiked(svg) {
		if (!svg) return null;
		if ((svg.getAttribute('aria-label') || '').toLowerCase() === 'unlike') return true;
		const p = svg.querySelector('path');
		if (p && /^M34\.6[ ,]3\.1/.test(p.getAttribute('d') || '')) return true;
		return /rgb\(255, 48, 64\)/.test(getComputedStyle(svg).fill);
	}

	function isLiked() {
		const dom = C.safe(() => iconLiked(likeIcon()), null);
		if (dom !== null) return dom;
		const m = mediaFor(st.id);
		return !!(m && m.liked);
	}

	function toggleLike() {
		if (!isSignedIn()) {
			C.event('signin_required');
			return;
		}
		const button = clickable(likeIcon());
		if (!button) return;
		const before = isLiked();
		const id = st.id;
		button.click();
		let tries = 0;
		const check = () => {
			if (st.id !== id) return;
			const now = isLiked();
			if (now === before && ++tries < 12) {
				setTimeout(() => C.safe(check), 100);
				return;
			}
			if (now !== before) {
				C.event(now ? 'liked' : 'unliked');
				const m = mediaFor(id);
				if (m) {
					if (m.likes !== undefined) m.likes = Math.max(0, m.likes + (now ? 1 : -1));
					m.liked = now;
				}
			}
			pusher.push(true);
		};
		setTimeout(() => C.safe(check), 60);
	}

	// ------------------------------------------------------------------ subtitles

	function parseCues(text) {
		const sec = (s) => s.replace(',', '.').split(':').reduce((a, b) => a * 60 + Number(b), 0);
		const out = [];
		for (const block of text.replace(/\r/g, '').split(/\n{2,}/)) {
			const m = block.match(/((?:\d+:)?\d+:\d+[.,]\d+)\s*-->\s*((?:\d+:)?\d+:\d+[.,]\d+)[^\n]*\n([\s\S]+)/);
			if (m) out.push([sec(m[1]), sec(m[2]), m[3].trim()]);
		}
		return out.slice(0, 2000);
	}

	let subtitlesLoading = '';

	function applySubtitles() {
		const video = st.video;
		if (!video || !st.id) return;
		const on = C.config.subtitles;
		const uri = (mediaFor(st.id) || {}).subtitles || '';
		const key = st.id + '|' + on + '|' + video.textTracks.length + '|' + !!uri;
		if (key === st.subtitlesKey) return;
		st.subtitlesKey = key;
		const tracks = Array.from(video.textTracks);
		for (const t of tracks) {
			if (t.kind === 'metadata') continue;
			// Tracks added for an earlier reel in a recycled element stay hidden.
			t.mode = on && (!t.__dsId || t.__dsId === st.id) ? 'showing' : 'hidden';
		}
		if (!on || !/^https:\/\//.test(uri) || tracks.some((t) => !t.__dsId || t.__dsId === st.id)) return;
		const id = st.id;
		if (subtitlesLoading === id) return;
		subtitlesLoading = id;
		fetchText(uri).then((text) => C.safe(() => {
			const cues = parseCues(text);
			if (!cues.length || st.id !== id || st.video !== video) return;
			if (Array.from(video.textTracks).some((t) => t.__dsId === id)) return;
			const track = video.addTextTrack('captions', 'Doomscroll');
			track.__dsId = id;
			for (const c of cues) {
				const cue = new VTTCue(c[0], c[1], c[2]);
				// Above the caption overlay.
				cue.snapToLines = false;
				cue.line = 74;
				track.addCue(cue);
			}
			track.mode = C.config.subtitles ? 'showing' : 'hidden';
		})).catch(() => {}).then(() => {
			if (subtitlesLoading === id) subtitlesLoading = '';
		});
	}

	// ------------------------------------------------------------------ requests

	// kind: "refused" (sign in), "limit" (slow down), "stale" (the query id is gone) or nothing special.
	class ApiError extends Error {
		constructor(message, kind) {
			super(message);
			this.kind = kind || '';
		}
	}

	async function timed(url, init, read) {
		const abort = new AbortController();
		const timer = setTimeout(() => abort.abort(), 12000);
		try {
			return await read(await fetch(url, Object.assign({signal: abort.signal}, init)));
		} finally {
			clearTimeout(timer);
		}
	}

	function fetchText(url, init) {
		return timed(url, init, (res) => (res.ok ? res.text() : ''));
	}

	function lsdToken() {
		const mod = pageModule('LSD');
		if (mod && typeof mod.token === 'string') return mod.token;
		for (const s of document.scripts) {
			const m = (s.textContent || '').match(/"LSD",\[\],\{"token":"([^"]+)"/);
			if (m) return m[1];
		}
		return '';
	}

	function parseApi(res, text) {
		const refused = () => new ApiError(isSignedIn() ? 'Instagram refused to load the comments' : 'Sign in to see comments', 'refused');
		if (res.redirected && /\/accounts\/login/.test(res.url)) throw refused();
		let json = null;
		try {
			json = JSON.parse(text.startsWith('for (;;);') ? text.slice(9) : text);
		} catch (_) {}
		if (json && (json.require_login || json.message === 'login_required')) throw refused();
		if (json && /challenge|checkpoint|feedback_required/.test(String(json.message) + (json.challenge ? 'challenge' : ''))) {
			throw new ApiError('Instagram wants you to confirm your account', 'limit');
		}
		if (res.status === 429) throw new ApiError('Instagram asks to wait a moment', 'limit');
		if (res.status === 401 || res.status === 403) throw refused();
		if (!res.ok || !json) throw new ApiError('Instagram answered with an error (' + res.status + ')');
		const err = Array.isArray(json.errors) && json.errors[0];
		if (err && !json.data) {
			const kind = err.code === 1675002 ? 'refused' : /document with ID \d+ was not found/i.test(err.message) ? 'stale' : '';
			throw new ApiError(String(err.message || 'Request failed').slice(0, 120), kind);
		}
		if (json.status === 'fail') throw new ApiError(String(json.message || 'Request failed').slice(0, 120));
		return json;
	}

	async function request(url, init) {
		try {
			return await timed(url, Object.assign({credentials: 'include'}, init), async (res) => parseApi(res, await res.text()));
		} catch (e) {
			throw e instanceof ApiError ? e : new ApiError('Could not reach Instagram');
		}
	}

	function restGet(path) {
		return request(path, {
			headers: {'X-IG-App-ID': APP_ID, 'X-Requested-With': 'XMLHttpRequest', 'X-CSRFToken': cookie('csrftoken')}
		});
	}

	// The persisted query Instagram's own logged out post page uses to page through comments.
	const GUEST_QUERY = 'PolarisLoggedOutDesktopWWWPostCommentsPaginationQuery';
	let guestDocId = '29066632289630283';
	let guestDocLookup = null;
	let guestDocMs = -1e9;

	function guestQuery(variables) {
		const lsd = lsdToken();
		const mod = pageModule(GUEST_QUERY + '_instagramRelayOperation');
		return request('/api/graphql', {
			method: 'POST',
			headers: {
				'Content-Type': 'application/x-www-form-urlencoded',
				'X-IG-App-ID': APP_ID,
				'X-FB-LSD': lsd,
				'X-CSRFToken': cookie('csrftoken'),
				'X-FB-Friendly-Name': GUEST_QUERY
			},
			body: new URLSearchParams({
				av: '0', __d: 'www', __user: '0', __a: '1', lsd: lsd,
				fb_api_caller_class: 'RelayModern', fb_api_req_friendly_name: GUEST_QUERY,
				server_timestamps: 'true', variables: JSON.stringify(variables),
				doc_id: typeof mod === 'string' && /^\d+$/.test(mod) ? mod : guestDocId
			})
		});
	}

	// When Instagram retires the query id, read the current one from the scripts its post page loads.
	function lookupGuestDocId(code) {
		if (guestDocLookup) return guestDocLookup;
		if (performance.now() - guestDocMs < 600000) return '';
		guestDocMs = performance.now();
		guestDocLookup = (async () => {
			const html = await fetchText('/p/' + encodeURIComponent(code) + '/', {credentials: 'include'});
			// Only the handful of scripts that page preloads, not the hundreds its resource map knows.
			const found = html.replace(/\\+([/"])/g, '$1').matchAll(/(https:\/\/static\.cdninstagram\.com\/rsrc\.php\/[^"<>\s]+?\.js)","(?:as|data-bootload)/g);
			const urls = Array.from(new Set(Array.from(found, (m) => m[1]))).slice(0, 40);
			const re = new RegExp('"' + GUEST_QUERY + '_instagramRelayOperation"[\\s\\S]{0,120}?exports="(\\d+)"');
			for (let i = 0; i < urls.length; i += 4) {
				const texts = await Promise.all(urls.slice(i, i + 4).map((u) => fetchText(u).catch(() => '')));
				for (const t of texts) {
					const m = t.match(re);
					if (m) return m[1];
				}
			}
			return '';
		})().catch(() => '').then((id) => {
			guestDocLookup = null;
			return id;
		});
		return guestDocLookup;
	}

	// ------------------------------------------------------------------ comments

	function mapComment(node, owner) {
		const user = node.user || node.owner || {};
		const id = String(node.pk || node.id || '');
		const replyCount = Number(node.child_comment_count) || 0;
		let text = typeof node.text === 'string' ? node.text : '';
		if (!text && (node.giphy_media_info || node.is_gif_comment)) text = '[GIF]';
		const userPk = String(user.pk || user.id || '');
		return {
			id: id,
			author: user.username || user.full_name || '',
			handle: user.username ? '@' + user.username : '',
			avatar: typeof user.profile_pic_url === 'string' ? user.profile_pic_url : '',
			text: text,
			likes: node.comment_like_count > 0 ? Number(node.comment_like_count) : '',
			time: C.timeAgo(node.created_at || node.created_at_utc),
			pinned: !!(node.is_pinned || node.pinned),
			hearted: !!(node.is_liked_by_media_owner || node.has_liked_by_media_owner
				|| (Array.isArray(node.liked_by_media_coauthors) && node.liked_by_media_coauthors.length)),
			creator: !!owner && userPk === owner,
			verified: !!user.is_verified,
			edited: !!node.is_edited,
			replyCount: replyCount,
			replies: [],
			repliesOpen: false,
			repliesLoading: false,
			repliesHasMore: replyCount > 0
		};
	}

	// Every provider resolves to {nodes, cursor, hasMore, total?, disabled?, sort?}.
	const guestProvider = {
		sorts: [],
		replies: null,
		async page(code, pk, cursor) {
			const vars = {after: cursor || null, first: cursor ? 20 : 24, media_id: pk};
			let json;
			try {
				json = await guestQuery(vars);
			} catch (e) {
				if (cursor || e.kind !== 'stale') throw e;
				const found = await lookupGuestDocId(code);
				if (!found || found === guestDocId) throw e;
				guestDocId = found;
				json = await guestQuery(vars);
			}
			const conn = C.findAll(json, 'comments_connection', 1)[0] || C.findAll(json, 'xdt_api__v1__media__media_id__comments__connection', 1)[0];
			if (!conn || !Array.isArray(conn.edges)) throw new ApiError('Sign in to see comments', 'refused');
			const info = conn.page_info || {};
			return {
				nodes: conn.edges.map((e) => e && e.node).filter(Boolean),
				cursor: typeof info.end_cursor === 'string' ? info.end_cursor : '',
				hasMore: !!info.has_next_page
			};
		}
	};

	const signedInProvider = {
		sorts: [{id: 'popular', label: 'Top'}, {id: 'recent', label: 'Newest'}],
		async page(code, pk, cursor, sort) {
			const q = new URLSearchParams({can_support_threading: 'true', permalink_enabled: 'false', sort_order: sort || 'popular'});
			if (cursor) q.set('min_id', cursor);
			const json = await restGet('/api/v1/media/' + pk + '/comments/?' + q);
			const next = json.next_min_id;
			return {
				nodes: Array.isArray(json.comments) ? json.comments : [],
				cursor: typeof next === 'string' ? next : next ? JSON.stringify(next) : '',
				hasMore: !!next,
				total: typeof json.comment_count === 'number' ? json.comment_count : undefined,
				disabled: !!json.comments_disabled,
				sort: json.sort_order
			};
		},
		async replies(pk, commentId, cursor) {
			const q = new URLSearchParams(cursor ? {min_id: cursor} : {max_id: ''});
			const json = await restGet('/api/v1/media/' + pk + '/comments/' + encodeURIComponent(commentId) + '/child_comments/?' + q);
			const next = json.next_min_child_cursor;
			return {
				nodes: Array.isArray(json.child_comments) ? json.child_comments : [],
				cursor: typeof next === 'string' ? next : next ? JSON.stringify(next) : '',
				hasMore: !!next
			};
		}
	};

	const comments = {
		ch: C.createComments(),
		open: false,
		sort: 'popular',
		run: 0,
		cursor: '',
		busy: false,
		byId: new Map(),
		provider: null,
		followTimer: null,
		backoff: C.createBackoff(),
		failure: null,

		get s() {
			return this.ch.state;
		},

		setOpen(open) {
			if (!!open === this.open) {
				this.ch.push(true);
				return;
			}
			this.open = !!open;
			clearTimeout(this.followTimer);
			if (this.open) {
				this.load(st.id);
				return;
			}
			this.run++;
			this.busy = false;
			native.close();
			this.ch.set({open: false, loading: false});
		},

		onVideo(id) {
			if (!this.open) return;
			native.close();
			clearTimeout(this.followTimer);
			this.run++;
			this.busy = false;
			this.reset(id);
			// Skipping through several reels must not fire a request for each of them.
			this.followTimer = setTimeout(() => C.safe(() => {
				if (this.open && st.id === id) this.load(id);
			}), 250);
		},

		reset(id) {
			this.cursor = '';
			this.byId.clear();
			const m = mediaFor(id);
			const sorts = this.provider ? this.provider.sorts : [];
			this.ch.set({
				id: id, open: this.open, loading: true, signIn: false, disabled: false, error: '', hasMore: false, items: [],
				total: m && m.comments !== undefined ? C.formatCount(m.comments) : '',
				sort: sorts.length ? this.sort : '', sorts: sorts
			});
		},

		// Only a click on retry asks again while Instagram refuses.
		load(id, byUser) {
			const run = ++this.run;
			this.busy = false;
			this.provider = isSignedIn() ? signedInProvider : guestProvider;
			this.reset(id);
			if (!id) return;
			const m = mediaFor(id);
			if (m && m.commentsDisabled) {
				this.ch.set({loading: false, disabled: true});
				return;
			}
			if (byUser || !this.backoff.waiting()) this.fetchPage(run, id);
			else if (!this.tryNative(id, this.failure)) this.ch.set(this.failurePatch(this.failure));
		},

		// The panel Instagram itself opens may work when the api refuses us, but not when it asks to slow down.
		tryNative(id, e) {
			return this.provider === signedInProvider && !this.cursor && !(e && e.kind === 'limit') && native.open(id);
		},

		failurePatch(e) {
			const signIn = !!e && e.kind === 'refused' && !isSignedIn();
			return {
				loading: false,
				signIn: signIn,
				// A guest limit ends the list, other errors can be retried.
				hasMore: !signIn && this.s.hasMore,
				error: signIn ? '' : String((e && e.message) || 'Could not load comments')
			};
		},

		async fetchPage(run, id) {
			this.busy = true;
			this.ch.set({loading: true, error: ''});
			try {
				const page = await this.provider.page(id, pkFor(id), this.cursor, this.sort);
				this.backoff.ok();
				if (run === this.run) this.apply(page, id);
			} catch (e) {
				C.debug('ig comments: ' + (e && e.message));
				// A refusal in the middle of a list is the guest limit of that list only.
				if (e && (e.kind === 'limit' || (e.kind === 'refused' && !this.cursor))) {
					this.failure = e;
					this.backoff.fail();
				}
				if (run !== this.run || this.tryNative(id, e)) return;
				this.ch.set(this.failurePatch(e));
			} finally {
				if (run === this.run) this.busy = false;
			}
		},

		apply(page, id) {
			const m = mediaFor(id) || {};
			for (const node of page.nodes) this.add(node, m);
			this.cursor = page.cursor || '';
			const patch = {
				loading: false, signIn: false, error: '', disabled: !!page.disabled,
				hasMore: !!(page.hasMore && page.cursor) && !this.ch.full()
			};
			if (page.total !== undefined) patch.total = C.formatCount(page.total);
			if (this.provider === signedInProvider && /^(popular|recent)$/.test(page.sort)) patch.sort = this.sort = page.sort;
			this.ch.set(patch);
		},

		add(node, m) {
			const c = mapComment(node, m.userPk || '');
			if (!c.id || this.byId.has(c.id)) return;
			if (m.username && c.author === m.username) c.creator = true;
			const parent = node.parent_comment_id ? this.byId.get(String(node.parent_comment_id)) : null;
			if (parent && parent.replies.length >= C.MAX_REPLIES) return;
			this.byId.set(c.id, c);
			if (parent) {
				parent.replies.push(c);
				parent.replyCount = Math.max(parent.replyCount, parent.replies.length);
				return;
			}
			this.s.items.push(c);
			if (!Array.isArray(node.preview_child_comments)) return;
			for (const p of node.preview_child_comments) this.add(Object.assign({}, p, {parent_comment_id: c.id}), m);
		},

		loadMore() {
			if (!this.open || this.busy || !this.s.hasMore || !this.s.id) return;
			if (native.active) native.more();
			else this.fetchPage(this.run, this.s.id);
		},

		async loadReplies(commentId) {
			const c = this.byId.get(String(commentId));
			if (!this.open || !c || c.repliesLoading) return;
			c.repliesOpen = true;
			if (!c.repliesHasMore || !this.provider || !this.provider.replies) {
				c.repliesHasMore = false;
				this.ch.push(true);
				return;
			}
			const run = this.run;
			c.repliesLoading = true;
			this.ch.push();
			try {
				const page = await this.provider.replies(pkFor(this.s.id), c.id, c.cursor || '');
				if (run !== this.run) return;
				const m = mediaFor(this.s.id) || {};
				for (const node of page.nodes) this.add(Object.assign({}, node, {parent_comment_id: c.id}), m);
				c.cursor = page.cursor;
				c.repliesHasMore = page.hasMore && page.nodes.length > 0 && c.replies.length < C.MAX_REPLIES;
			} catch (e) {
				if (run !== this.run) return;
				C.debug('ig replies: ' + (e && e.message));
				c.repliesOpen = c.replies.length > 0;
			} finally {
				c.repliesLoading = false;
				if (run === this.run) this.ch.push();
			}
		},

		setSort(sort) {
			if (!this.open || !this.provider || sort === this.sort) return;
			if (!this.provider.sorts.some((s) => s.id === sort)) return;
			this.sort = sort;
			native.close();
			this.load(this.s.id || st.id);
		},

		retry() {
			if (!this.open) return;
			native.close();
			if (this.s.items.length && this.cursor && this.s.id === st.id) this.fetchPage(++this.run, this.s.id);
			else this.load(st.id || this.s.id, true);
			this.ch.push(true);
		}
	};

	// Last resort for signed in accounts when the API refuses: open Instagram's own panel (invisible) and read what it loads.
	const native = {
		active: false,
		id: '',
		timer: null,
		before: null,
		panel: null,
		openedMs: 0,
		backoff: C.createBackoff(),

		open(id) {
			if (this.active || id !== st.id || this.backoff.waiting()) return false;
			const button = C.safe(() => clickable(actionIcon(st.item, /^M20\.656[ ,]17\.008/, ['comment', 'comments'])), null);
			if (!button) return false;
			this.active = true;
			this.id = id;
			this.panel = null;
			this.openedMs = performance.now();
			this.before = new Set(document.querySelectorAll('[role="dialog"]'));
			button.click();
			clearTimeout(this.timer);
			this.timer = setTimeout(() => {
				if (this.active && comments.open && !comments.s.items.length) {
					this.backoff.fail();
					comments.ch.set({loading: false, error: 'Could not load comments'});
				}
			}, 8000);
			return true;
		},

		// The first dialog after the click is the panel, anything later is not ours.
		owns(dialog) {
			if (this.panel) return this.panel === dialog || this.panel.contains(dialog) || dialog.contains(this.panel);
			if (!this.before || this.before.has(dialog) || performance.now() - this.openedMs > 3000) return false;
			if (dialog.querySelector('input[type="password"]')) return false;
			this.panel = dialog;
			return true;
		},

		// Only answers to a request that names this reel count, the feed embeds comments of other reels too.
		learn(root, request) {
			const pk = pkFor(this.id);
			if (!pk || !request.includes(pk)) return;
			const found = [];
			let more = false;
			C.walk(root, (node) => {
				if (typeof node.text === 'string' && node.user && (node.pk || node.id)
					&& ('comment_like_count' in node || 'child_comment_count' in node)) {
					found.push(node);
					return true;
				}
				if (node.has_next_page === true || node.has_more_headload_comments === true) more = true;
				return false;
			});
			if (!found.length || !comments.open || comments.s.id !== this.id) return;
			this.backoff.ok();
			comments.apply({nodes: found, cursor: more ? 'native' : '', hasMore: more}, this.id);
		},

		more() {
			const times = document.querySelectorAll('time');
			let cur = times.length ? times[times.length - 1].parentElement : null;
			for (; cur && cur !== document.body && cur !== st.scroller; cur = cur.parentElement) {
				if (cur.scrollHeight > cur.clientHeight + 20 && /auto|scroll/.test(getComputedStyle(cur).overflowY)) {
					cur.scrollTop = cur.scrollHeight;
					return;
				}
			}
		},

		close() {
			if (!this.active) return;
			this.active = false;
			clearTimeout(this.timer);
			C.safe(() => {
				const mine = Array.from(document.querySelectorAll('[role="dialog"]')).find((d) => this.owns(d));
				const x = mine && closeControl(mine);
				if (x) {
					x.click();
					return;
				}
				const init = {key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true};
				(document.activeElement || document.body).dispatchEvent(new KeyboardEvent('keydown', init));
			});
			this.before = null;
		}
	};

	C.tapResponses(/\/(graphql|api\/(graphql|v1))(\/|\?|$)/, (text, url, sent) => ingest(text, url + ' ' + sent));

	// ------------------------------------------------------------------ state

	// Only used while no structured data is known for the reel.
	function domCaption() {
		const out = {channel: '', title: '', avatar: ''};
		const item = st.item;
		if (!item) return out;
		for (const a of item.querySelectorAll('a[href^="/"]')) {
			const m = (a.getAttribute('href') || '').match(/^\/([\w.]{1,35})\/(?:reels\/)?(?:\?.*)?$/);
			if (m && !/^(reels?|p|explore|direct|accounts|stories|audio|tags|locations)$/i.test(m[1])) {
				out.channel = '@' + m[1];
				break;
			}
		}
		for (const el of item.querySelectorAll('span[dir="auto"], h1')) {
			if (el.closest('a, button')) continue;
			const t = C.oneLine(el.textContent, 200);
			if (t.length > 2 && t.length > out.title.length && !/^[\d.,]+\s?\w?$/.test(t)) out.title = t;
		}
		const img = item.querySelector('a[href^="/"] img');
		if (img) out.avatar = img.src;
		return out;
	}

	function readState() {
		const feed = onFeed();
		const m = mediaFor(st.id) || {};
		const dom = m.username ? {channel: '', title: '', avatar: ''} : domCaption();
		const out = Object.assign(C.videoState(st.video), {
			id: st.id,
			title: m.title || dom.title,
			channel: m.username ? '@' + m.username : dom.channel,
			avatar: m.avatar || dom.avatar,
			l: feed && !!st.id && isLiked(),
			s: isSignedIn(),
			sh: feed,
			bg: st.blocked,
			likes: C.formatCount(m.likes),
			commentsCount: C.formatCount(m.comments)
		});
		C.setCaption(out.channel, out.title, feed && !!st.video && !st.blocked);
		return out;
	}

	const pusher = C.createStatePusher(readState);

	const gapClock = C.createGapClock();

	function tick() {
		const feed = onFeed();
		const gap = gapClock();
		// Time spent frozen or hidden must not count as waiting.
		if (gap) for (const key of ['noVideoSince', 'wallSince', 'stoppedSince', 'offSince', 'wantNextUntil']) if (st[key]) st[key] += gap;
		setRoot(feed);
		C.safe(scanScripts);
		updateActive();
		if (feed && st.wantNextUntil) {
			const target = neighbour(1, st.item);
			if (target) goTo(target, 1, 0);
			else if (performance.now() > st.wantNextUntil) st.wantNextUntil = 0;
		}
		serveHop();
		const signed = isSignedIn();
		updateGate(signed);
		if (!feed) return;
		if (!st.blocked && (signed || !st.wallSince)) {
			keepPlaying(st.video);
			autoScroll.tick(st.id, st.video);
		}
		C.safe(applySubtitles);
	}

	let scrollQueued = false;
	document.addEventListener('scroll', () => {
		if (scrollQueued) return;
		scrollQueued = true;
		requestAnimationFrame(() => {
			scrollQueued = false;
			if (onFeed()) C.safe(updateActive);
		});
	}, true);

	C.install({
		configure() {
			C.safe(applySubtitles);
			pusher.push(true);
		},
		next() {
			navigate(1);
		},
		prev() {
			navigate(-1);
		},
		togglePlayPause() {
			if (st.video) this.setPaused(!st.video.paused);
		},
		setPaused(paused) {
			st.userPaused = !!paused;
			if (!st.video) return;
			if (paused) st.video.pause();
			else play(st.video);
			pusher.soon();
		},
		toggleLike: toggleLike,
		seekRatio(ratio) {
			const v = st.video;
			const r = Number(ratio);
			if (!v || !Number.isFinite(r) || !Number.isFinite(v.duration) || v.duration <= 0) return;
			autoScroll.noteSeek();
			v.currentTime = C.clamp(r * v.duration, 0, Math.max(0, v.duration - 0.05));
			pusher.push(true);
		},
		setCommentsOpen(open) {
			comments.setOpen(open);
		},
		isCommentsOpen() {
			return comments.open;
		},
		loadMoreComments() {
			comments.loadMore();
		},
		loadReplies(id) {
			comments.loadReplies(id);
		},
		setCommentsSort(sort) {
			comments.setSort(sort);
		},
		retryComments() {
			comments.retry();
		}
	});

	C.dsStyle(CSS, 'ds-ig-style');
	C.whenRoot(() => setRoot(onFeed()));
	C.whenBody(() => {
		if (onFeed()) ensureCover();
	});
	C.loop(() => {
		tick();
		pusher.push(false);
	}, 200);
	document.addEventListener('visibilitychange', () => {
		if (document.hidden) return;
		C.safe(tick);
		pusher.push(true);
	});
})();
