// YouTube Shorts bridge. Needs common.js.
(function () {
	'use strict';
	if (window.top !== window || !window.__dsCommon || window.__doomscrolling) return;
	const ds = window.__dsCommon;
	const config = ds.config;

	if (ds.host === 'consent.youtube.com') {
		// Full page cookie prompt: submit the form that carries the reject flag, once. Otherwise the user has to answer.
		const started = performance.now();
		const reject = ds.loop(() => {
			for (const form of document.querySelectorAll('form[action*="/save"]')) {
				const flag = form.querySelector('input[name="set_eom"]');
				const buttons = form.querySelectorAll('button, input[type="submit"]');
				if (!flag || flag.value !== 'true' || buttons.length !== 1) continue;
				clearInterval(reject);
				buttons[0].click();
				return;
			}
		}, 500);
		ds.pageGate = () => performance.now() - started > 4000;
		return;
	}
	if (!/^(www\.|m\.)?youtube\.com$/.test(ds.host)) return;

	ds.setAttr('data-ds-platform', 'youtube');

	// ------------------------------------------------------------------ style

	// The page derives the current index from scrollTop and the average slide height, so the scroller must hold
	// nothing but equally tall slides. The active video itself is fixed and does not depend on the scroll position.
	ds.dsStyle(`
		html[data-ds-feed="1"], html[data-ds-feed="1"] body {
			background: #0f0f0f !important;
			overflow: hidden !important;
			margin: 0 !important;
			padding: 0 !important;
			min-width: 0 !important;
			scrollbar-width: none !important;
		}
		html[data-ds-feed="1"] *::-webkit-scrollbar { display: none !important; }
		html[data-ds-feed="1"] #shorts-container { scrollbar-width: none !important; }
		html[data-ds-feed="1"] ytd-masthead,
		html[data-ds-feed="1"] #masthead-container,
		html[data-ds-feed="1"] tp-yt-app-drawer,
		html[data-ds-feed="1"] ytd-mini-guide-renderer,
		html[data-ds-feed="1"] #guide,
		html[data-ds-feed="1"] ytd-miniplayer,
		html[data-ds-feed="1"] #cinematics,
		html[data-ds-feed="1"] #shorts-cinematic-container,
		html[data-ds-feed="1"] #cinematic-container,
		html[data-ds-feed="1"] #cinematic-shorts-scrim,
		html[data-ds-feed="1"] ytd-popup-container,
		html[data-ds-feed="1"] tp-yt-iron-overlay-backdrop,
		html[data-ds-feed="1"] tp-yt-paper-dialog,
		html[data-ds-feed="1"] ytd-consent-bump-v2-lightbox,
		html[data-ds-feed="1"] .navigation-container,
		html[data-ds-feed="1"] #header.ytd-shorts,
		html[data-ds-feed="1"] #scrubber,
		html[data-ds-feed="1"] #sticker-layer,
		html[data-ds-feed="1"] #error-screen,
		html[data-ds-feed="1"] yt-playability-error-supported-renderers,
		html[data-ds-feed="1"] ytd-shorts-player-controls,
		html[data-ds-feed="1"] shorts-video-ads,
		html[data-ds-feed="1"] .pip-blur-filter,
		html[data-ds-feed="1"] .html5-video-player > :not(.html5-video-container):not(.ytp-caption-window-container) {
			display: none !important;
		}
		html[data-ds-feed="1"] ytd-reel-player-overlay-renderer,
		html[data-ds-feed="1"] ytd-reel-player-overlay-renderer-cow,
		html[data-ds-feed="1"] yt-reel-player-overlay-view-model,
		html[data-ds-feed="1"] reel-action-bar-view-model,
		html[data-ds-feed="1"] #experiment-overlay,
		html[data-ds-feed="1"] ytd-reel-video-renderer .overlay {
			visibility: hidden !important;
			opacity: 0 !important;
			pointer-events: none !important;
		}
		html[data-ds-feed="1"] ytd-app, html[data-ds-feed="1"] #content.ytd-app,
		html[data-ds-feed="1"] ytd-page-manager, html[data-ds-feed="1"] #page-manager {
			margin: 0 !important;
			padding: 0 !important;
			min-width: 0 !important;
			background: #0f0f0f !important;
		}
		html[data-ds-feed="1"] ytd-shorts {
			position: fixed !important;
			inset: 0 !important;
			width: 100vw !important;
			height: 100vh !important;
			min-width: 0 !important;
			min-height: 0 !important;
			max-width: none !important;
			margin: 0 !important;
			padding: 0 !important;
			background: #0f0f0f !important;
		}
		html[data-ds-feed="1"] #shorts-container {
			position: absolute !important;
			inset: 0 !important;
			width: 100vw !important;
			height: 100vh !important;
			max-height: none !important;
			margin: 0 !important;
			padding: 0 !important;
			scroll-behavior: auto !important;
		}
		html[data-ds-feed="1"] #shorts-inner-container {
			width: 100vw !important;
			max-width: none !important;
			margin: 0 !important;
			padding: 0 !important;
		}
		html[data-ds-feed="1"] .reel-video-in-sequence-new {
			width: 100vw !important;
			min-width: 0 !important;
			max-width: none !important;
			height: 100vh !important;
			min-height: 0 !important;
			max-height: none !important;
			margin: 0 !important;
			scroll-snap-align: start !important;
			scroll-margin: 0 !important;
			padding: 0 !important;
			border-radius: 0 !important;
			transform: none !important;
			contain: none !important;
		}
		html[data-ds-feed="1"] #shorts-inner-container > :not(.reel-video-in-sequence-new):not(ytd-reel-video-renderer) {
			position: absolute !important;
			top: 0 !important;
			height: 0 !important;
			min-height: 0 !important;
			margin: 0 !important;
			padding: 0 !important;
		}
		html[data-ds-feed="1"] .reel-video-in-sequence-thumbnail {
			position: absolute !important;
			inset: 0 !important;
			width: 100vw !important;
			height: 100vh !important;
			margin: 0 !important;
			border-radius: 0 !important;
			opacity: 1 !important;
			background-size: cover !important;
			background-position: center !important;
		}
		html[data-ds-feed="1"] .reel-video-in-sequence-new:has(ytd-reel-video-renderer) .reel-video-in-sequence-thumbnail {
			position: fixed !important;
		}
		html[data-ds-feed="1"] ytd-reel-video-renderer:not([is-active]) { transform: none !important; }
		html[data-ds-feed="1"] #reel-overlay-container,
		html[data-ds-feed="1"] ytd-reel-video-renderer,
		html[data-ds-feed="1"] #short-video-container,
		html[data-ds-feed="1"] .player-wrapper,
		html[data-ds-feed="1"] #player-container,
		html[data-ds-feed="1"] ytd-shorts ytd-player,
		html[data-ds-feed="1"] ytd-shorts ytd-player > #container,
		html[data-ds-feed="1"] ytd-shorts .html5-video-player,
		html[data-ds-feed="1"] ytd-shorts .html5-video-container {
			position: fixed !important;
			inset: 0 !important;
			width: 100vw !important;
			height: 100vh !important;
			min-width: 0 !important;
			min-height: 0 !important;
			max-width: none !important;
			max-height: none !important;
			margin: 0 !important;
			padding: 0 !important;
			border-radius: 0 !important;
			transform: none !important;
			contain: none !important;
			background: transparent !important;
			box-shadow: none !important;
		}
		html[data-ds-feed="1"] ytd-shorts video {
			position: fixed !important;
			inset: 0 !important;
			left: 0 !important;
			top: 0 !important;
			width: 100vw !important;
			height: 100vh !important;
			max-width: none !important;
			max-height: none !important;
			margin: 0 !important;
			border-radius: 0 !important;
			transform: none !important;
			object-fit: cover !important;
		}
		html[data-ds-feed="1"][data-ds-fit="contain"] ytd-shorts video {
			object-fit: contain !important;
			background: #0f0f0f !important;
		}
		html[data-ds-feed="1"] #shorts-panel-container,
		html[data-ds-feed="1"] ytd-engagement-panel-section-list-renderer,
		html[data-ds-feed="1"] #anchored-panel,
		html[data-ds-feed="1"] #watch-while-engagement-panel {
			opacity: 0 !important;
			pointer-events: none !important;
			z-index: -1 !important;
		}
		html[data-ds-feed="1"] #shorts-panel-container {
			position: fixed !important;
			left: 0 !important;
			top: 0 !important;
			width: 100vw !important;
			height: 100vh !important;
			transform: none !important;
		}
		html[data-ds-feed="1"] ytd-shorts *, html[data-ds-feed="1"] ytd-shorts *::before, html[data-ds-feed="1"] ytd-shorts *::after {
			transition: none !important;
			animation-duration: 0.001ms !important;
		}
		html[data-ds-feed="1"][data-ds-cc="0"] .ytp-caption-window-container { display: none !important; }
		html[data-ds-feed="1"][data-ds-cc="1"] .ytp-caption-window-container {
			display: block !important;
			position: fixed !important;
			inset: auto 4% 78px 4% !important;
			width: auto !important;
			height: auto !important;
			z-index: 2147483646 !important;
			pointer-events: none !important;
		}
		html[data-ds-feed="1"][data-ds-cc="1"] .caption-window {
			position: static !important;
			width: 100% !important;
			max-width: 100% !important;
			height: auto !important;
			margin: 0 auto !important;
			transform: none !important;
			text-align: center !important;
			background: transparent !important;
		}
		html[data-ds-feed="1"][data-ds-cc="1"] .captions-text { display: inline !important; white-space: normal !important; }
		html[data-ds-feed="1"][data-ds-cc="1"] .ytp-caption-segment {
			font-family: "YouTube Sans", "Roboto", "Segoe UI", sans-serif !important;
			font-size: clamp(14px, 5.2vw, 34px) !important;
			line-height: 1.28 !important;
			font-weight: 700 !important;
			padding: 2px 7px !important;
			border-radius: 4px !important;
			background: rgba(12, 12, 12, 0.80) !important;
			color: #fff !important;
			text-shadow: 0 1px 3px rgba(0, 0, 0, 0.92) !important;
			white-space: pre-wrap !important;
		}
	`, 'ds-youtube-style');

	// ------------------------------------------------------------------ page lookups

	function onFeed() {
		return /^\/shorts(\/|$)/.test(location.pathname);
	}

	function currentId() {
		const m = location.pathname.match(/^\/shorts\/([\w-]{6,})/);
		return m ? m[1] : '';
	}

	function container() {
		return document.getElementById('shorts-container');
	}

	function slides() {
		const c = container();
		if (!c) return [];
		const list = c.querySelectorAll('.reel-video-in-sequence-new');
		if (list.length) return Array.from(list);
		return Array.from(c.querySelectorAll('ytd-reel-video-renderer.reel-video-in-sequence, ytd-reel-video-renderer'));
	}

	function activeReel() {
		const reels = document.querySelectorAll('ytd-shorts ytd-reel-video-renderer');
		if (reels.length <= 1) return reels[0] || null;
		for (const r of reels) if (r.hasAttribute('is-active')) return r;
		for (const r of reels) if (r.querySelector('.html5-video-player')) return r;
		return ds.mostVisible(reels) || reels[0];
	}

	function activePlayer() {
		const reel = activeReel();
		const inReel = reel && reel.querySelector('.html5-video-player');
		if (inReel) return inReel;
		const players = document.querySelectorAll('ytd-shorts .html5-video-player');
		return players[0] || document.querySelector('#shorts-player, #movie_player');
	}

	function activeVideo() {
		const player = activePlayer();
		const own = player && player.querySelector('video');
		if (own) return own;
		const all = document.querySelectorAll('ytd-shorts video');
		for (const v of all) if (!v.paused && v.readyState > 0) return v;
		return all[0] || null;
	}

	function text(root, selectors) {
		if (!root) return '';
		for (const sel of selectors) {
			const el = root.querySelector(sel);
			const t = el ? ds.oneLine(el.textContent, 300) : '';
			if (t) return t;
		}
		return '';
	}

	function cfg(key) {
		try {
			return window.ytcfg && typeof window.ytcfg.get === 'function' ? window.ytcfg.get(key) : undefined;
		} catch (_) {
			return undefined;
		}
	}

	function signedIn() {
		const logged = cfg('LOGGED_IN');
		if (typeof logged === 'boolean') return logged;
		return !!document.querySelector('ytd-masthead #avatar-btn');
	}

	// ------------------------------------------------------------------ video metadata from responses

	const META_MAX = 60;
	const metas = new Map();

	function meta(id) {
		let m = metas.get(id);
		if (!m) {
			m = {title: '', channel: '', avatar: '', likes: '', commentsCount: '', comments: null};
			metas.set(id, m);
			if (metas.size > META_MAX) metas.delete(metas.keys().next().value);
		}
		return m;
	}

	function plain(t) {
		if (t == null) return '';
		if (typeof t === 'string') return t;
		if (typeof t.content === 'string') return t.content;
		if (typeof t.simpleText === 'string') return t.simpleText;
		if (Array.isArray(t.runs)) return t.runs.map(runText).join('');
		return '';
	}

	function runText(r) {
		if (!r) return '';
		if (r.emoji) {
			const e = r.emoji;
			if (!e.isCustomEmoji && e.emojiId) return e.emojiId;
			if (Array.isArray(e.shortcuts) && e.shortcuts[0]) return e.shortcuts[0];
		}
		return r.text || '';
	}

	function imageUrl(sources) {
		if (!Array.isArray(sources) || !sources.length) return '';
		const s = sources.find((x) => x && x.width >= 72) || sources[sources.length - 1];
		const url = String((s && s.url) || '');
		return url.startsWith('//') ? 'https:' + url : url;
	}

	function firstOf(root, name) {
		return ds.findAll(root, name, 1)[0];
	}

	function base64(s) {
		try {
			return atob(s.replace(/-/g, '+').replace(/_/g, '/').replace(/=+$/, ''));
		} catch (_) {
			return '';
		}
	}

	// Continuation tokens carry the video id inside two layers of base64.
	function tokenMentions(token, id) {
		try {
			const outer = base64(decodeURIComponent(token));
			if (outer.includes(id)) return true;
			for (const run of outer.match(/[\w+/=%-]{16,}/g) || []) {
				const chunk = run.replace(/%3D/gi, '');
				for (let skip = 0; skip < 4; skip++) {
					const len = (chunk.length - skip) & ~3;
					if (base64(chunk.substr(skip, len)).includes(id)) return true;
				}
			}
		} catch (_) {}
		return false;
	}

	function sortMenu(root) {
		const menu = firstOf(root, 'sortFilterSubMenuRenderer');
		if (!menu || !Array.isArray(menu.subMenuItems)) return null;
		const out = [];
		menu.subMenuItems.forEach((item, i) => {
			const command = item.serviceEndpoint && item.serviceEndpoint.continuationCommand;
			if (!command || !command.token) return;
			out.push({
				id: i === 0 ? 'top' : i === 1 ? 'newest' : 'sort' + i,
				label: plain(item.title),
				selected: !!item.selected,
				token: command.token,
				api: apiOf(item.serviceEndpoint)
			});
		});
		return out.length ? out : null;
	}

	function apiOf(endpoint) {
		const url = endpoint && endpoint.commandMetadata && endpoint.commandMetadata.webCommandMetadata
			&& endpoint.commandMetadata.webCommandMetadata.apiUrl;
		const m = String(url || '').match(/\/youtubei\/v1\/([\w/]+)/);
		return m ? m[1] : 'next';
	}

	// {token, api} of a continuationItemRenderer, whatever wraps the command.
	function continuationOf(item) {
		const c = item && item.continuationItemRenderer;
		if (!c) return null;
		const endpoint = c.continuationEndpoint
			|| (c.button && c.button.buttonRenderer && c.button.buttonRenderer.command);
		if (!endpoint) return null;
		const command = endpoint.continuationCommand || firstOf(endpoint, 'continuationCommand');
		return command && command.token ? {token: command.token, api: apiOf(endpoint)} : null;
	}

	// Entry point of the comments of one video from an engagement panel.
	function commentsPanel(root) {
		for (const panel of ds.findAll(root, 'engagementPanelSectionListRenderer', 20)) {
			const key = (panel.targetId || '') + '|' + ((panel.identifier && panel.identifier.tag) || '');
			if (!/comments/.test(key)) continue;
			const item = firstOf(panel.content, 'continuationItemRenderer');
			const cont = item && continuationOf({continuationItemRenderer: item});
			if (!cont) continue;
			const header = panel.header && panel.header.engagementPanelTitleHeaderRenderer;
			return {
				token: cont.token,
				api: cont.api,
				sorts: sortMenu(header || panel.header),
				total: plain(header && header.contextualInfo)
			};
		}
		return null;
	}

	function ingestReel(json) {
		if (!json || typeof json !== 'object') return;
		const endpoint = json.replacementEndpoint || json.currentVideoEndpoint || {};
		const panel = commentsPanel(json.engagementPanels || json);
		const watch = endpoint.reelWatchEndpoint || endpoint.watchEndpoint || {};
		let id = watch.videoId || '';
		if (!id && panel) {
			const known = [currentId(), ...sequenceIds()];
			id = known.find((k) => k && tokenMentions(panel.token, k)) || '';
		}
		if (!id) return;
		const m = meta(id);
		if (panel) {
			m.comments = panel;
			if (panel.total) m.commentsCount = panel.total;
		}
		const title = firstOf(json.overlay, 'shortsVideoTitleViewModel');
		if (title) m.title = plain(title.text) || m.title;
		const bar = firstOf(json.overlay, 'reelChannelBarViewModel');
		if (bar) {
			m.channel = plain(bar.channelName) || m.channel;
			const image = firstOf(bar, 'image');
			m.avatar = imageUrl(image && image.sources) || m.avatar;
		}
		const like = firstOf(json.overlay, 'likeButtonViewModel');
		const likeButton = like && firstOf(like, 'defaultButtonViewModel');
		if (likeButton && likeButton.buttonViewModel) m.likes = plain(likeButton.buttonViewModel.title) || m.likes;
		for (const b of ds.findAll(json.overlay, 'buttonViewModel', 40)) {
			if (b && /COMMENT/.test(String(b.iconName)) && b.title && !m.commentsCount) m.commentsCount = plain(b.title);
		}
		// "Likes" as a label means there is no public count.
		if (m.likes && !/\d/.test(m.likes)) m.likes = '';
		if (m.commentsCount && !/\d/.test(m.commentsCount)) m.commentsCount = '';
	}

	let sequence = [];

	function sequenceIds() {
		return sequence.slice(-80);
	}

	function ingestSequence(json) {
		for (const e of ds.findAll(json, 'reelWatchEndpoint', 200)) {
			if (e && e.videoId && !sequence.includes(e.videoId)) sequence.push(e.videoId);
		}
		if (sequence.length > 400) sequence = sequence.slice(-300);
	}

	let initialRead = null;

	function readInitialData() {
		const data = window.ytInitialData;
		if (!data || data === initialRead) return;
		initialRead = data;
		ingestReel(data);
	}

	const nativeFetch = window.fetch;

	ds.tapResponses(/\/youtubei\/v1\/(reel\/reel_item_watch|reel\/reel_watch_sequence|browse|next)\b/, (body, url) => {
		const json = JSON.parse(body.replace(/^\)\]\}'\s*/, ''));
		if (/reel_item_watch/.test(url)) ingestReel(json);
		else if (/reel_watch_sequence/.test(url)) ingestSequence(json);
		else if (/comments/.test(body.slice(0, 400000))) ingestNativeComments(json, body);
		if (json.engagementPanels && !/reel_item_watch/.test(url)) ingestReel(json);
	});

	// ------------------------------------------------------------------ calling the page's own api

	async function innertube(api, body) {
		const context = cfg('INNERTUBE_CONTEXT');
		if (!context) throw new Error('no page context');
		const headers = {'Content-Type': 'application/json'};
		const add = (name, value) => {
			if (value != null && value !== '') headers[name] = String(value);
		};
		add('X-Youtube-Client-Name', cfg('INNERTUBE_CONTEXT_CLIENT_NAME'));
		add('X-Youtube-Client-Version', cfg('INNERTUBE_CONTEXT_CLIENT_VERSION'));
		add('X-Goog-Visitor-Id', cfg('VISITOR_DATA') || (context.client && context.client.visitorData));
		const abort = new AbortController();
		const timer = setTimeout(() => abort.abort(), 12000);
		try {
			const res = await nativeFetch.call(window, '/youtubei/v1/' + api + '?prettyPrint=false', {
				method: 'POST',
				credentials: 'same-origin',
				headers: headers,
				body: JSON.stringify(Object.assign({context: context}, body)),
				signal: abort.signal
			});
			if (!res.ok) throw new Error('http ' + res.status);
			return await res.json();
		} finally {
			clearTimeout(timer);
		}
	}

	// ------------------------------------------------------------------ comments parsing

	function entities(json) {
		const map = new Map();
		const batch = json.frameworkUpdates && json.frameworkUpdates.entityBatchUpdate;
		for (const m of (batch && batch.mutations) || []) {
			if (m && m.entityKey && m.payload) map.set(m.entityKey, m.payload);
		}
		return map;
	}

	// "2 days ago (edited)": the part in brackets is the only localised marker for edits.
	function splitTime(value) {
		const m = String(value || '').match(/^(.*?)\s*[(\uFF08][^()\uFF08\uFF09]+[)\uFF09]\s*$/);
		return m ? {time: m[1], edited: true} : {time: String(value || ''), edited: false};
	}

	function handleOf(endpoint, name) {
		const url = endpoint && firstOf(endpoint, 'canonicalBaseUrl');
		if (typeof url === 'string' && url.startsWith('/@')) return url.slice(1);
		return String(name || '').startsWith('@') ? name : '';
	}

	function fromViewModel(vm, ents) {
		const payload = ents.get(vm.commentKey) || {};
		const c = payload.commentEntityPayload;
		if (!c) return null;
		const props = c.properties || {};
		const author = c.author || {};
		const bar = c.toolbar || {};
		const state = (ents.get(vm.toolbarStateKey || props.toolbarStateKey) || {}).engagementToolbarStateEntityPayload || {};
		const surface = (ents.get(vm.commentSurfaceKey) || {}).commentSurfaceEntityPayload || {};
		const when = splitTime(props.publishedTime);
		const liked = state.likeState === 'TOOLBAR_LIKE_STATE_LIKED';
		return {
			id: props.commentId || vm.commentId || vm.commentKey,
			author: author.displayName || '',
			handle: handleOf(author.channelCommand, author.displayName),
			avatar: author.avatarThumbnailUrl || imageUrl(c.avatar && c.avatar.image && c.avatar.image.sources) || '',
			text: plain(props.content).replace(/^[\u200B\s]+/, ''),
			likes: String((liked ? bar.likeCountLiked : bar.likeCountNotliked) || '').trim(),
			time: when.time,
			edited: when.edited,
			pinned: !!(vm.pinnedText || surface.pinnedText || props.pinnedText),
			hearted: state.heartState === 'TOOLBAR_HEART_STATE_HEARTED',
			creator: !!author.isCreator,
			verified: !!(author.isVerified || author.isArtist),
			replyCount: Math.max(0, ds.parseCount(String(bar.replyCount || '0').trim())),
			replies: []
		};
	}

	// Older payload shape, still served in some experiments.
	function fromRenderer(r) {
		const when = splitTime(plain(r.publishedTimeText));
		const badge = r.authorCommentBadge && r.authorCommentBadge.authorCommentBadgeRenderer;
		const actions = r.actionButtons && r.actionButtons.commentActionButtonsRenderer;
		const icon = badge && badge.icon && badge.icon.iconType;
		return {
			id: r.commentId,
			author: plain(r.authorText),
			handle: handleOf(r.authorEndpoint, plain(r.authorText)),
			avatar: imageUrl(r.authorThumbnail && r.authorThumbnail.thumbnails),
			text: plain(r.contentText),
			likes: plain(r.voteCount),
			time: when.time,
			edited: when.edited,
			pinned: !!r.pinnedCommentBadge,
			hearted: !!(actions && actions.creatorHeart),
			creator: !!r.authorIsChannelOwner,
			verified: /CHECK|OFFICIAL/.test(String(icon)),
			replyCount: Number(r.replyCount) || 0,
			replies: []
		};
	}

	function parseThread(item, ents) {
		const thread = item.commentThreadRenderer;
		let c = null;
		if (thread) {
			const vm = thread.commentViewModel && (thread.commentViewModel.commentViewModel || thread.commentViewModel);
			const legacy = thread.comment && thread.comment.commentRenderer;
			c = vm ? fromViewModel(vm, ents) : legacy ? fromRenderer(legacy) : null;
			if (!c) return null;
			const reps = thread.replies && thread.replies.commentRepliesRenderer;
			if (reps) {
				c.conts = [];
				const inline = [].concat(reps.teaserContents || [], reps.contents || [], reps.subThreads || []);
				for (const sub of inline) {
					const cont = continuationOf(sub);
					if (cont) {
						c.conts.push(cont);
						continue;
					}
					addReply(c, parseThread(sub, ents));
				}
				if (!c.replyCount) {
					const label = reps.viewReplies && reps.viewReplies.buttonRenderer && plain(reps.viewReplies.buttonRenderer.text);
					c.replyCount = Math.max(0, ds.parseCount(label || '0'));
				}
			}
			return c;
		}
		if (item.commentViewModel) return fromViewModel(item.commentViewModel.commentViewModel || item.commentViewModel, ents);
		if (item.commentRenderer) return fromRenderer(item.commentRenderer);
		return null;
	}

	// Replies to replies are shown flat, right after the one they answer.
	function addReply(parent, reply, after) {
		if (!reply || parent.replies.some((r) => r.id === reply.id)) return;
		const nested = reply.replies || [];
		reply.replies = [];
		let at = parent.replies.length;
		if (after) {
			const i = parent.replies.findIndex((r) => r.id === after);
			if (i >= 0) at = i + 1;
		}
		parent.replies.splice(at, 0, reply);
		for (const n of nested) addReply(parent, n, reply.id);
		if (reply.conts && reply.conts.length) {
			parent.conts = (parent.conts || []).concat(reply.conts.map((k) => ({token: k.token, api: k.api, after: reply.id})));
			reply.conts = null;
		}
	}

	// Reads every comment, header and continuation out of one response.
	function parsePage(json) {
		const ents = entities(json);
		const page = {items: [], cont: null, sorts: null, total: '', header: false, message: '', found: false};
		const commands = [].concat(json.onResponseReceivedEndpoints || [], json.onResponseReceivedCommands || [],
			json.onResponseReceivedActions || []);
		const lists = [];
		for (const cmd of commands) {
			const reload = cmd && cmd.reloadContinuationItemsCommand;
			const append = cmd && cmd.appendContinuationItemsAction;
			const part = reload || append;
			if (part && Array.isArray(part.continuationItems)) lists.push(part.continuationItems);
			else if (part) page.found = true;
		}
		for (const list of lists) {
			page.found = true;
			for (const item of list) {
				if (!item) continue;
				if (item.commentsHeaderRenderer) {
					const h = item.commentsHeaderRenderer;
					page.header = true;
					page.total = plain(h.countText) || plain(h.commentsCount) || page.total;
					page.sorts = sortMenu(h) || page.sorts;
					continue;
				}
				if (item.messageRenderer) {
					page.message = plain(item.messageRenderer.text);
					continue;
				}
				const cont = continuationOf(item);
				if (cont) {
					page.cont = cont;
					continue;
				}
				const c = parseThread(item, ents);
				if (c && c.id) page.items.push(c);
			}
		}
		return page;
	}

	// ------------------------------------------------------------------ comments session

	const channel = ds.createComments();
	const cs = channel.state;
	const backoff = ds.createBackoff();
	let gen = 0;
	let sess = null;

	function newSession(id) {
		return {
			gen: ++gen, id: id, next: null, sorts: [], busy: false, started: false, ids: new Set(), retry: null,
			native: false, nativeClicks: 0, nativeAt: 0, startedAt: performance.now()
		};
	}

	function exposeSorts(s) {
		cs.sorts = s.sorts.map((x) => ({id: x.id, label: x.label}));
	}

	function digits(label) {
		const m = String(label || '').match(/\d[\d.,\u00A0\u202F ]*(?:\s?[^\d\s()]{1,5}\.?)?/);
		return m ? m[0].trim().split(/\s+(?=[^\d]{4,}$)/)[0] : '';
	}

	function openComments(id, byUser) {
		closeNativePanel();
		const s = sess = newSession(id);
		const m = id ? meta(id) : null;
		Object.assign(cs, {
			id: id, open: true, loading: true, signIn: false, disabled: false, error: '',
			total: (m && m.commentsCount) || '', sort: 'top', hasMore: false, items: []
		});
		channel.push();
		if (!id) return;
		if (!byUser && backoff.waiting()) {
			Object.assign(cs, {loading: false, error: LIMITED, sorts: []});
			channel.push();
			return;
		}
		// Quick skipping should not fire a request per video.
		setTimeout(() => {
			if (sess === s) startSession(s, null);
		}, s.gen === 1 ? 0 : 180);
	}

	const LIMITED = 'YouTube asks to wait a moment';

	// Notes a rate limit, after which only the user's own retry asks again.
	function limited(e) {
		if (!/http (401|403|429)/.test(String(e))) return false;
		if (!backoff.waiting()) backoff.fail();
		return true;
	}

	async function commentsEntry(id) {
		readInitialData();
		for (let i = 0; i < 8; i++) {
			const known = meta(id).comments || panelFromDom(id);
			if (known) return known;
			await new Promise((r) => setTimeout(r, 100));
			if (currentId() !== id) return null;
		}
		const json = await innertube('next', {videoId: id});
		return entryFromWatch(json) || commentsPanel(json.engagementPanels);
	}

	function entryFromWatch(json) {
		for (const section of ds.findAll(json.contents, 'itemSectionRenderer', 40)) {
			if (!/comment/.test(String(section.sectionIdentifier) + String(section.targetId))) continue;
			const first = (section.contents || [])[0];
			const cont = continuationOf(first);
			if (cont) return {token: cont.token, api: cont.api, sorts: null, total: ''};
			if (first && first.messageRenderer) return {disabled: true, message: plain(first.messageRenderer.text)};
		}
		return null;
	}

	// The panel element keeps its data object, which works even when the response was not tapped.
	function panelFromDom(id) {
		for (const el of document.querySelectorAll('ytd-shorts ytd-engagement-panel-section-list-renderer')) {
			const holder = el.polymerController || el.inst || el;
			const data = holder.data || el.data;
			if (!data) continue;
			const entry = commentsPanel({engagementPanelSectionListRenderer: data});
			if (entry && tokenMentions(entry.token, id)) return entry;
		}
		return null;
	}

	async function startSession(s, sort) {
		if (s.busy) return;
		s.busy = true;
		s.retry = () => startSession(s, sort);
		cs.loading = true;
		cs.error = '';
		channel.push();
		try {
			let entry = null;
			if (sort) entry = s.sorts.find((x) => x.id === sort) || null;
			if (!entry) entry = await commentsEntry(s.id);
			if (sess !== s) return;
			if (!entry) throw new Error('no comments entry');
			if (entry.disabled) {
				cs.disabled = true;
				cs.loading = false;
				return;
			}
			if (entry.sorts) {
				s.sorts = entry.sorts;
				exposeSorts(s);
			}
			if (entry.total) cs.total = entry.total;
			const page = parsePage(await innertube(entry.api || 'browse', {continuation: entry.token}));
			if (sess !== s) return;
			if (!page.found) throw new Error('unexpected comments response');
			applyPage(s, page, true);
			if (sort) cs.sort = sort;
			backoff.ok();
		} catch (e) {
			const wait = limited(e);
			if (sess !== s) return;
			ds.debug('youtube comments: ' + e);
			if (currentId() !== s.id) {
				// Already on the way to another video.
				setTimeout(() => ds.safe(() => {
					if (sess === s) openComments(currentId());
				}), 400);
			} else if (wait || sort) {
				Object.assign(cs, {loading: false, error: wait ? LIMITED : 'Could not load comments'});
				exposeSorts(s);
			} else startNative(s);
		} finally {
			s.busy = false;
			if (sess === s) channel.push();
		}
	}

	function applyPage(s, page, reset) {
		s.started = true;
		if (reset) {
			cs.items = [];
			s.ids.clear();
		}
		for (const c of page.items) {
			if (s.ids.has(c.id)) continue;
			s.ids.add(c.id);
			finishItem(c);
			cs.items.push(c);
		}
		s.next = page.cont;
		if (page.sorts) {
			s.sorts = page.sorts;
			const selected = page.sorts.find((x) => x.selected);
			if (selected) cs.sort = selected.id;
		}
		exposeSorts(s);
		if (page.total && /\d/.test(page.total)) cs.total = digits(page.total) || page.total;
		cs.loading = false;
		cs.error = '';
		cs.hasMore = !!s.next && !channel.full();
		cs.disabled = reset && cs.items.length === 0 && !page.header && !!page.message;
		if (cs.total) meta(s.id).commentsCount = cs.total;
	}

	function finishItem(c) {
		c.replyCount = Math.max(c.replyCount || 0, c.replies.length);
		c.repliesHasMore = !!(c.conts && c.conts.length) && c.replies.length < 200;
	}

	async function loadMore() {
		const s = sess;
		if (!s || !cs.open || s.busy) return;
		if (s.native) {
			nativeLoadMore();
			return;
		}
		if (!s.next || channel.full()) return;
		s.busy = true;
		s.retry = loadMore;
		cs.loading = true;
		cs.error = '';
		channel.push();
		try {
			const page = parsePage(await innertube(s.next.api, {continuation: s.next.token}));
			if (sess !== s) return;
			if (!page.found) throw new Error('unexpected comments response');
			applyPage(s, page, false);
		} catch (e) {
			if (sess !== s) return;
			ds.debug('youtube comments page: ' + e);
			cs.loading = false;
			cs.error = limited(e) ? LIMITED : 'Could not load more comments';
		} finally {
			s.busy = false;
			if (sess === s) channel.push();
		}
	}

	async function loadReplies(id) {
		const s = sess;
		const c = s && cs.items.find((x) => x.id === id);
		if (!c || c.repliesLoading) return;
		c.repliesOpen = true;
		if (!c.conts || !c.conts.length) {
			channel.push();
			return;
		}
		const cont = c.conts[0];
		c.repliesLoading = true;
		channel.push();
		try {
			const page = parsePage(await innertube(cont.api, {continuation: cont.token}));
			if (sess !== s) return;
			c.conts = c.conts.filter((x) => x !== cont);
			let anchor = cont.after;
			for (const r of page.items) {
				addReply(c, r, anchor);
				if (anchor) anchor = r.id;
			}
			if (page.cont) c.conts.unshift({token: page.cont.token, api: page.cont.api, after: anchor});
		} catch (e) {
			ds.debug('youtube replies: ' + e);
		} finally {
			c.repliesLoading = false;
			finishItem(c);
			if (sess === s) channel.push();
		}
	}

	function setSort(id) {
		if (!sess || !cs.open || (cs.sort === id && !cs.error) || !sess.sorts.some((x) => x.id === id)) return;
		const before = cs.sort;
		// A new session leaves a page that is still loading for the old order behind.
		const s = sess = Object.assign(newSession(sess.id), {sorts: sess.sorts});
		Object.assign(cs, {sort: id, items: [], hasMore: false});
		startSession(s, id).then(() => {
			if (sess !== s || s.started) return;
			cs.sort = before;
			channel.push();
		});
	}

	function retryComments() {
		const s = sess;
		if (!cs.open) return;
		if (s && cs.error && s.retry && !s.native && !s.busy && s.id === currentId()) s.retry();
		else openComments(currentId() || (s && s.id) || '', true);
		channel.push(true);
	}

	function setCommentsOpen(open) {
		if (open) {
			if (cs.open && sess && sess.id === currentId()) {
				channel.push(true);
				return;
			}
			openComments(currentId());
		} else {
			sess = null;
			Object.assign(cs, {open: false, loading: false, error: '', items: [], hasMore: false});
			closeNativePanel();
			channel.push();
		}
	}

	// ------------------------------------------------------------------ comments through the (invisible) native panel

	function nativePanel() {
		return document.querySelector('ytd-shorts ytd-engagement-panel-section-list-renderer[target-id*="comments"]');
	}

	function nativeExpanded() {
		const p = nativePanel();
		return !!p && /EXPANDED/.test(p.getAttribute('visibility') || '');
	}

	function commentsButton() {
		const reel = activeReel();
		if (!reel) return null;
		const direct = reel.querySelector('#comments-button button');
		if (direct) return direct;
		// By its speech bubble, never by its place: without comments another action would be in that place.
		for (const b of reel.querySelectorAll('reel-action-bar-view-model > button-view-model button:not([aria-pressed])')) {
			const path = b.querySelector('svg path');
			if (path && /^M1 6a4 4 0 014-4h14a4 4 0 014 4v10/.test(path.getAttribute('d') || '')) return b;
			if (/^view \S+ comments?$/i.test(b.getAttribute('aria-label') || '')) return b;
		}
		return null;
	}

	let panelOpened = false;

	function startNative(s) {
		s.native = true;
		s.nativeAt = performance.now();
		s.nativeClicks = 0;
		exposeSorts(s);
		cs.loading = true;
		channel.push();
		nativeTick();
	}

	function nativeTick() {
		const s = sess;
		if (!s || !s.native || !cs.open) return;
		const age = performance.now() - s.nativeAt;
		if (!nativeExpanded() && s.nativeClicks < 3 && age > s.nativeClicks * 2500) {
			s.nativeClicks++;
			const b = commentsButton();
			if (b) {
				panelOpened = true;
				b.click();
			}
		}
		if (s.next === null && cs.items.every((c) => c.scraped)) scrapePanel(s);
		if (!cs.items.length && age > 9000 && cs.loading) {
			cs.loading = false;
			cs.error = 'Could not load comments';
			channel.push();
		}
	}

	// Comment pages the site itself loaded for its panel. Every comment carries a link that names its video.
	function ingestNativeComments(json, body) {
		const s = sess;
		if (!s || !s.native || !cs.open) return;
		if (!body.includes('v=' + s.id + '&lc=') && !body.includes('v=' + s.id + '\\u0026lc=') && !body.includes('/shorts/' + s.id)) return;
		const page = parsePage(json);
		if (!page.found || (!page.items.length && !page.header && !page.message)) return;
		if (page.items.some((c) => String(c.id).includes('.')) && s.started) return;
		const reset = !s.started || page.header || cs.items.some((c) => c.scraped);
		if (reset) cs.items = [];
		applyPage(s, page, reset);
		channel.push();
	}

	function nativeLoadMore() {
		const p = nativePanel();
		if (!p) return;
		// Only the panel's own scroller may move, so no scrollIntoView here.
		for (const el of p.querySelectorAll('#contents, #content')) {
			if (el.scrollHeight > el.clientHeight + 4 && /auto|scroll/.test(getComputedStyle(el).overflowY)) el.scrollTop = el.scrollHeight;
		}
	}

	function closeNativePanel() {
		if (!panelOpened) return;
		panelOpened = false;
		const p = nativePanel();
		if (!p || !nativeExpanded()) return;
		const b = p.querySelector('#visibility-button button');
		if (b) b.click();
	}

	function nodeText(el) {
		if (!el) return '';
		let out = '';
		const visit = (n) => {
			if (n.nodeType === 3) out += n.nodeValue;
			else if (n.nodeName === 'IMG') out += n.getAttribute('alt') || '';
			else if (n.nodeName === 'BR') out += '\n';
			else n.childNodes.forEach(visit);
		};
		visit(el);
		return out.trim();
	}

	function scrapePanel(s) {
		const panel = nativePanel();
		if (!panel) return;
		const items = [];
		for (const node of panel.querySelectorAll('ytd-comment-thread-renderer')) {
			if (items.length >= 200) break;
			const root = node.querySelector('#comment, ytd-comment-view-model, ytd-comment-renderer') || node;
			const body = nodeText(root.querySelector('#content-text'));
			if (!body) continue;
			const author = text(root, ['#author-text', '#header-author a', 'a[href*="/@"]']);
			const link = root.querySelector('#published-time-text a, a[href*="lc="]');
			const href = (link && link.getAttribute('href')) || '';
			// The panel may still show the comments of the previous video.
			if (!href.includes('v=' + s.id) && !href.includes('/shorts/' + s.id)) continue;
			const lc = href.match(/[?&]lc=([^&]+)/);
			const when = splitTime(ds.oneLine(link ? link.textContent : text(root, ['#published-time-text']), 48));
			const img = root.querySelector('#author-thumbnail img, yt-img-shadow img');
			const badge = root.querySelector('#author-comment-badge');
			items.push({
				scraped: true,
				id: lc ? lc[1] : 'dom' + items.length,
				author: author,
				handle: author.startsWith('@') ? author : '',
				avatar: (img && img.src) || '',
				text: body,
				likes: text(root, ['#vote-count-middle']),
				time: when.time,
				edited: when.edited,
				pinned: !!root.querySelector('#pinned-comment-badge > *'),
				hearted: !!root.querySelector('#creator-heart > *'),
				creator: !!(badge && badge.querySelector('[creator]')),
				verified: false,
				// Replies cannot be loaded from here.
				replyCount: 0,
				replies: []
			});
		}
		if (!items.length) return;
		cs.items = items;
		cs.loading = false;
		cs.error = '';
		cs.hasMore = !!panel.querySelector('ytd-continuation-item-renderer');
		const count = text(panel, ['ytd-engagement-panel-title-header-renderer #contextual-info']);
		if (count) cs.total = count;
		channel.push();
	}

	// ------------------------------------------------------------------ navigation

	let pendingIndex = -1;
	let pendingFrom = '';
	let pendingMs = 0;
	let navToken = 0;

	function currentIndex(list) {
		const reel = activeReel();
		const holder = reel && list.findIndex((el) => el === reel || el.contains(reel));
		if (reel && holder >= 0) return holder;
		const c = container();
		let best = 0;
		let dist = Infinity;
		list.forEach((el, i) => {
			const d = Math.abs(el.getBoundingClientRect().top - c.getBoundingClientRect().top);
			if (d < dist) {
				dist = d;
				best = i;
			}
		});
		return best;
	}

	let shownCaption = '';
	let staleCaption = '';
	let staleCaptionMs = 0;

	// All slides share one player, which shows the old video until it gets a new source.
	function swipe(dir, fromId) {
		const video = activeVideo();
		const src = video ? video.currentSrc : '';
		ds.swipe(dir, () => {
			const v = activeVideo();
			if (v && v === video && v.currentSrc === src && currentId() === fromId) return false;
			// Title and channel of the new video are known a little later.
			staleCaption = shownCaption;
			staleCaptionMs = performance.now();
			ds.setCaption('', '', false);
			return true;
		});
	}

	function scrollToSlide(el) {
		measureSlides(false);
		syncThrottle(el);
		const c = container();
		const top = el.getBoundingClientRect().top - c.getBoundingClientRect().top + c.scrollTop;
		const target = Math.max(0, Math.round(top));
		if (Math.abs(c.scrollTop - target) < 1) c.dispatchEvent(new Event('scroll'));
		else c.scrollTo({top: target, behavior: 'instant'});
	}

	function controller() {
		const host = document.querySelector('ytd-shorts');
		return host && (host.polymerController || host.inst || host);
	}

	// The page re-scrolls to the last index it knew up to 500ms late, which would undo a quick second step.
	function syncThrottle(el) {
		ds.safe(() => {
			const ctrl = controller();
			const throttle = ctrl && ctrl.scrollToVideoThrottle;
			const i = slides().indexOf(el);
			if (!throttle || typeof throttle.fire !== 'function' || i < 0) return;
			const before = Array.isArray(ctrl.shortsProcessedPrevSequence) ? ctrl.shortsProcessedPrevSequence.length : 0;
			throttle.fire(i - before, 'instant');
		});
	}

	// The page swallows the first scroll after loading or a layout change and only measures the slides then.
	function measureSlides(force) {
		const ctrl = controller();
		if (!ctrl || typeof ctrl.updateItemHeight !== 'function') return;
		if (force || !ctrl.itemHeight || ctrl.shouldUpdateItemHeight) {
			ds.safe(() => {
				ctrl.updateItemHeight();
				if (ctrl.shouldUpdateItemHeight) ctrl.shouldUpdateItemHeight = false;
			});
		}
	}

	// A resize moves every slide; put the active one back before the page maps the scroll position to another video.
	function onResize() {
		if (!onFeed()) return;
		const list = slides();
		const reel = activeReel();
		const el = reel && list.find((x) => x === reel || x.contains(reel));
		if (!el) return;
		measureSlides(true);
		scrollToSlide(el);
	}

	function navButton(dir) {
		return document.querySelector(dir > 0 ? '#navigation-button-down button' : '#navigation-button-up button');
	}

	function pressKey(dir) {
		const key = dir > 0 ? 'ArrowDown' : 'ArrowUp';
		const code = dir > 0 ? 40 : 38;
		document.dispatchEvent(new KeyboardEvent('keydown', {key: key, code: key, keyCode: code, which: code, bubbles: true, cancelable: true}));
	}

	function navigate(dir) {
		if (!onFeed()) return;
		autoScroll.cancel();
		const now = performance.now();
		const fromId = currentId();
		const list = slides();
		if (document.querySelector('ytd-shorts-carousel')) {
			// A newer layout without slides that can be scrolled to.
			const button = navButton(dir);
			autoScroll.hold(2500);
			swipe(dir, fromId);
			if (button) button.click();
			else pressKey(dir);
			pusher.soon();
			return;
		}
		// Presses that arrive before the page moved count from the slide already requested.
		const chained = pendingIndex >= 0 && now - pendingMs < 900 && pendingFrom === fromId;
		const from = chained ? pendingIndex : currentIndex(list);
		const target = from + dir;
		if (target < 0) return;
		// The address may follow late, the old video must not count as ended meanwhile.
		autoScroll.hold(2500);
		pendingFrom = fromId;
		pendingMs = now;
		pendingIndex = target;
		const token = ++navToken;
		if (list[target]) {
			swipe(dir, fromId);
			scrollToSlide(list[target]);
		} else {
			// Still loading, or the end of the loaded part: the page appends more when it sees the last slides.
			pendingIndex = Math.max(0, list.length - 1);
			if (list.length) scrollToSlide(list[list.length - 1]);
			waitForSlide(token, target, fromId, 0);
			return;
		}
		setTimeout(() => ds.safe(() => checkNav(token, dir, fromId, target, 0)), 350);
		pusher.soon();
	}

	let aloneSince = 0;

	// Now and then the page never asks for the rest of the feed. At most one new load per minute.
	function mayReload() {
		try {
			const last = Number(sessionStorage.getItem('ds-yt-reload')) || 0;
			if (Math.abs(Date.now() - last) < 60000) return false;
			sessionStorage.setItem('ds-yt-reload', String(Date.now()));
			return true;
		} catch (_) {
			return false;
		}
	}

	function waitForSlide(token, target, fromId, tries) {
		if (token !== navToken) return;
		if (tries > 25) {
			pendingIndex = -1;
			ds.debug('youtube feed has no further videos yet');
			return;
		}
		const list = slides();
		if (list[target]) {
			pendingIndex = target;
			pendingMs = performance.now();
			swipe(1, fromId);
			scrollToSlide(list[target]);
			setTimeout(() => ds.safe(() => checkNav(token, 1, fromId, target, 0)), 350);
			return;
		}
		if (list.length > 1) aloneSince = 0;
		else if (!aloneSince) aloneSince = performance.now();
		else if (performance.now() - aloneSince > 1800 && mayReload()) {
			ds.debug('youtube feed stopped after one video, loading it again');
			location.assign('/shorts');
			return;
		}
		setTimeout(() => ds.safe(() => waitForSlide(token, target, fromId, tries + 1)), 200);
	}

	function checkNav(token, dir, fromId, target, step) {
		if (token !== navToken) return;
		if (currentId() !== fromId) {
			pendingIndex = -1;
			// Bounced to some other slide after all.
			const el = slides()[target];
			if (el && step === 0 && Math.abs(el.getBoundingClientRect().top) > innerHeight * 0.5) {
				ds.debug('youtube navigation bounced');
				scrollToSlide(el);
			}
			return;
		}
		if (step >= 3) {
			pendingIndex = -1;
			ds.debug('youtube navigation had no effect');
			return;
		}
		const list = slides();
		if (list[target] && currentIndex(list) === target) {
			// Already moving, only the address is late.
			setTimeout(() => ds.safe(() => checkNav(token, dir, fromId, target, step + 1)), 500);
			return;
		}
		if (step === 0 && list[target]) {
			const c = container();
			c.scrollTo({top: Math.max(0, c.scrollTop - 1), behavior: 'instant'});
			scrollToSlide(list[target]);
		} else if (step <= 1 && navButton(dir)) {
			navButton(dir).click();
		} else {
			pressKey(dir);
		}
		setTimeout(() => ds.safe(() => checkNav(token, dir, fromId, target, step + 1)), 500);
	}

	// ------------------------------------------------------------------ captions

	let captionsKey = '';
	let captionsTries = 0;

	function trackList(player) {
		try {
			const list = player.getOption('captions', 'tracklist', {includeAsr: true});
			return Array.isArray(list) ? list : [];
		} catch (_) {
			return [];
		}
	}

	function syncCaptions(id, video) {
		const key = id + ':' + config.subtitles;
		if (key !== captionsKey) {
			captionsKey = key;
			captionsTries = 0;
		}
		if (captionsTries < 0 || captionsTries > 20) return;
		const player = activePlayer();
		if (!player || typeof player.loadModule !== 'function') return;
		if (config.subtitles && (!video || video.readyState < 2)) return;
		captionsTries++;
		if (!config.subtitles) {
			if (typeof player.unloadModule === 'function') player.unloadModule('captions');
			captionsTries = -1;
			return;
		}
		player.loadModule('captions');
		const tracks = trackList(player);
		if (!tracks.length) return;
		const lang = String(cfg('HL') || navigator.language || 'en').slice(0, 2);
		const pick = tracks.find((t) => String(t.languageCode).startsWith(lang) && t.kind !== 'asr')
			|| tracks.find((t) => String(t.languageCode).startsWith(lang))
			|| tracks.find((t) => t.kind !== 'asr') || tracks[0];
		player.setOption('captions', 'track', pick);
		captionsTries = -1;
	}

	// ------------------------------------------------------------------ dialogs

	let consentTried = false;
	let consentSince = 0;

	function dataOf(el) {
		const holder = el.polymerController || el.inst || el;
		return holder.data || el.data || null;
	}

	// The cookie prompt is only answered when its own data names the rejecting button, and only once.
	function checkConsent(now) {
		const box = document.querySelector('ytd-consent-bump-v2-lightbox');
		if (!box) {
			consentSince = 0;
			return;
		}
		if (!consentSince) consentSince = now;
		if (consentTried || now - consentSince < 600) return;
		const data = dataOf(box) || {};
		const key = Object.keys(data).find((k) => /^(reject|deny)\w*Button$/i.test(k));
		const want = key && data[key] && data[key].buttonRenderer;
		const own = want && Array.from(box.querySelectorAll('ytd-button-renderer')).filter((el) => dataOf(el) === want);
		const button = own && own.length === 1 ? own[0].querySelector('button') : null;
		if (!button) return;
		consentTried = true;
		button.click();
	}

	// ------------------------------------------------------------------ state

	let lastId = null;
	let userPaused = false;
	let gateSince = 0;
	let brokenSince = 0;
	let offSince = 0;
	let playedMs = 0;
	let walled = false;
	let brokenSkips = 0;
	let skipMs = -1e9;
	let idMs = 0;
	let resumeMs = -1e9;
	let resumes = 0;

	// The address changes before the page has moved its reel, until then the buttons still act on the previous video.
	function reelIsCurrent() {
		if (performance.now() - idMs < 800) return false;
		const player = activePlayer();
		const data = player && typeof player.getVideoData === 'function' ? ds.safe(() => player.getVideoData(), null) : null;
		return !data || !data.video_id || data.video_id === currentId();
	}

	function likeButton() {
		if (!reelIsCurrent()) return null;
		const reel = activeReel();
		return reel && (reel.querySelector('like-button-view-model button') || reel.querySelector('#like-button button'));
	}

	function isLiked() {
		const b = likeButton();
		return !!b && b.getAttribute('aria-pressed') === 'true';
	}

	// "gate": sign in wall, "wall": the same with an account, "broken": this video cannot play, "": fine or still loading.
	function blockState(ready) {
		if (ready) return '';
		const error = document.querySelector('ytd-shorts #error-screen yt-player-interstitial-renderer')
			|| document.querySelector('ytd-shorts #error-screen yt-player-error-message-renderer')
			|| document.querySelector('ytd-shorts #error-screen ytd-enforcement-message-view-model')
			|| document.querySelector('ytd-shorts yt-playability-error-supported-renderers #container > *');
		let status = '';
		try {
			const player = activePlayer();
			const res = player && typeof player.getPlayerResponse === 'function' ? player.getPlayerResponse() : null;
			status = (res && res.playabilityStatus && res.playabilityStatus.status) || '';
		} catch (_) {}
		if (!error && status !== 'LOGIN_REQUIRED') return '';
		const wall = status === 'LOGIN_REQUIRED'
			|| !!(error && error.querySelector('a[href*="accounts.google.com"], a[href*="ServiceLogin"], a[href*="/signin"]'));
		if (wall && !signedIn()) return 'gate';
		// With an account it can be just this video, so it is skipped like any other broken one first.
		return wall ? 'wall' : error ? 'broken' : '';
	}

	// Trouble that only the user can end: a wall, a page that is not the feed, a prompt or videos that all refuse to play.
	function gated(feed, vs, now) {
		if (!feed) return !!offSince && now - offSince > 5000;
		if (gateSince && now - gateSince > 250) return true;
		if (brokenSince && (brokenSkips >= 3 || (walled && now - brokenSince > 4000))) return true;
		return !!consentSince && now - Math.max(consentSince, playedMs) > 3000 && !userPaused;
	}

	function readState() {
		readInitialData();
		const feed = onFeed();
		const id = currentId();
		const reel = activeReel();
		const video = activeVideo();
		const m = id ? meta(id) : null;
		const vs = ds.videoState(video);
		const block = feed ? blockState(vs.vr) : '';
		const now = performance.now();
		offSince = feed ? 0 : offSince || now;
		if (vs.vr && !vs.p) playedMs = now;
		// The error element can linger for a moment while the next video loads.
		gateSince = block === 'gate' ? gateSince || now : 0;
		walled = block === 'wall';
		brokenSince = walled || block === 'broken' ? brokenSince || now : 0;
		const fresh = reel && m;
		const title = (m && m.title) || (fresh && text(reel, ['.ytShortsVideoTitleViewModelShortsVideoTitle', '.ytShortsVideoTitleViewModelHost',
			'yt-shorts-video-title-view-model', 'h2.title', '#overlay h2'])) || '';
		const ch = (m && m.channel) || (fresh && text(reel, ['.ytReelChannelBarViewModelChannelName', 'yt-reel-channel-bar-view-model a',
			'#channel-name a', 'a[href*="/@"]'])) || '';
		const img = fresh && reel.querySelector('yt-reel-channel-bar-view-model img, #channel-info img, #avatar img');
		const labels = fresh ? reel.querySelectorAll('reel-action-bar-view-model .ytSpecButtonShapeWithLabelLabel') : [];
		const count = (el) => {
			const t = el ? ds.oneLine(el.textContent, 24) : '';
			return /\d/.test(t) ? t : '';
		};
		const likeLabel = fresh && reel.querySelector('like-button-view-model .ytSpecButtonShapeWithLabelLabel, #like-button [id="text"]');
		return Object.assign({
			id: id,
			title: title,
			channel: ch,
			avatar: (m && m.avatar) || (img && img.src) || '',
			l: isLiked(),
			s: signedIn(),
			sh: feed,
			bg: gated(feed, vs, now),
			likes: (m && m.likes) || count(likeLabel),
			commentsCount: (m && m.commentsCount) || count(labels.length > 1 ? labels[1] : null)
		}, vs);
	}

	const pusher = ds.createStatePusher(readState);
	const autoScroll = ds.createAutoScroll(() => navigate(1), () => userPaused || !!cs.open);

	function onNewVideo(id) {
		lastId = id;
		idMs = performance.now();
		pendingIndex = -1;
		userPaused = false;
		brokenSince = 0;
		gateSince = 0;
		resumes = 0;
		if (cs.open && id) openComments(id);
	}

	// The address can change before the page has moved its player, so only then is it certain which video is the one.
	function keepOnePlaying(video, now) {
		if (!video || now - idMs < 800) return;
		for (const v of document.querySelectorAll('video')) {
			if (v !== video && !v.paused) v.pause();
		}
		// Also ends "Video paused. Continue watching?" without pressing anything in a dialog.
		if (!userPaused && video.paused && !video.ended && video.readyState >= 2 && resumes < 5 && now - resumeMs > 1500) {
			resumeMs = now;
			resumes++;
			const p = video.play();
			if (p && p.catch) p.catch(() => {});
		}
		if (!video.paused && video.currentTime > 1) {
			brokenSkips = 0;
			if (now - resumeMs > 60000) resumes = 0;
		}
	}

	// Moves past a video that cannot play. After three in a row the trouble is not the video, so it slows down more and more.
	function skipBroken(now) {
		if (!brokenSince || !config.autoScroll || cs.open || userPaused || pendingIndex >= 0) return;
		const wait = brokenSkips < 3 ? 2500 : Math.min(600000, 30000 * Math.pow(2, brokenSkips - 3));
		if (now - brokenSince < 2500 || now - skipMs < wait) return;
		skipMs = now;
		brokenSkips++;
		navigate(1);
	}

	const gapClock = ds.createGapClock();

	// Player API first so the page agrees. The player may sit below that volume (loudness normalisation), never above.
	function audio(el) {
		const player = el.closest && el.closest('.html5-video-player');
		if (player && typeof player.isMuted === 'function') {
			try {
				if (player.isMuted() !== config.muted) player[config.muted ? 'mute' : 'unMute']();
				const v = Math.round(config.volume * 100);
				if (Math.abs(player.getVolume() - v) > 1) player.setVolume(v);
				return el.muted === config.muted && el.volume <= config.volume + 0.011 && el.volume >= config.volume * 0.15;
			} catch (_) {}
		}
		return false;
	}

	function tick() {
		const now = performance.now();
		const gap = gapClock();
		if (gap) {
			// Time spent frozen or hidden must not count as waiting.
			idMs += gap;
			if (offSince) offSince += gap;
			if (consentSince) consentSince += gap;
			if (brokenSince) brokenSince += gap;
		}
		const feed = onFeed();
		ds.setAttr('data-ds-feed', feed ? '1' : '0');
		const id = currentId();
		const video = activeVideo();
		if (id !== lastId) onNewVideo(id);
		ds.setActiveVideo(feed ? video : null, audio);
		if (video && video.videoWidth > 0) {
			ds.setAttr('data-ds-fit', video.videoWidth / video.videoHeight > 0.85 ? 'contain' : 'cover');
		}
		if (feed) checkConsent(now);
		const s = pusher.push(false);
		shownCaption = s.channel + ' ' + s.title;
		const stale = shownCaption === staleCaption && now - staleCaptionMs < 1500;
		ds.setCaption(s.channel, s.title, feed && !!id && !stale);
		if (!feed) return;
		if (!s.bg) keepOnePlaying(video, now);
		autoScroll.tick(id, s.bg ? null : video);
		syncCaptions(id, video);
		nativeTick();
		skipBroken(now);
	}

	function setPaused(paused) {
		const v = activeVideo();
		userPaused = !!paused;
		if (!v) return;
		resumes = 0;
		if (paused) {
			if (!v.paused) v.pause();
		} else if (v.paused) {
			const p = v.play();
			if (p && p.catch) p.catch(() => {});
		}
		pusher.soon();
	}

	ds.install({
		configure() {
			tick();
		},
		next() {
			navigate(1);
		},
		prev() {
			navigate(-1);
		},
		togglePlayPause() {
			const v = activeVideo();
			if (v) setPaused(!v.paused);
		},
		setPaused: setPaused,
		toggleLike() {
			if (!signedIn()) {
				ds.event('signin_required');
				return;
			}
			// While a step is under way the button may still belong to the previous video.
			const b = pendingIndex >= 0 ? null : likeButton();
			if (!b) return;
			const before = isLiked();
			const id = currentId();
			b.click();
			let tries = 0;
			const check = () => {
				if (currentId() !== id) return;
				const now = isLiked();
				if (now !== before) {
					ds.event(now ? 'liked' : 'unliked');
					pusher.push(true);
				} else if (++tries < 8) {
					setTimeout(() => ds.safe(check), 100);
				}
			};
			setTimeout(() => ds.safe(check), 60);
		},
		seekRatio(ratio) {
			const v = activeVideo();
			if (!v || !Number.isFinite(v.duration) || v.duration <= 0) return;
			autoScroll.noteSeek();
			v.currentTime = ds.clamp(Number(ratio) || 0, 0, 1) * Math.max(0, v.duration - 0.05);
			pusher.push(true);
		},
		setCommentsOpen: setCommentsOpen,
		isCommentsOpen() {
			return !!cs.open;
		},
		loadMoreComments: loadMore,
		loadReplies: loadReplies,
		setCommentsSort: setSort,
		retryComments: retryComments
	});

	window.addEventListener('resize', () => ds.safe(onResize));
	ds.setAttr('data-ds-feed', onFeed() ? '1' : '0');
	tick();
	ds.loop(tick, 200);
	document.addEventListener('visibilitychange', () => {
		if (!document.hidden) ds.safe(() => pusher.push(true));
	});
})();
