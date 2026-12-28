/**
 * MediaSniff — Universal Main World Inject Script
 * Runs natively inside the MAIN execution world across all pages and iframes.
 * Bypasses strict page CSP policies and hooks fetch, XMLHttpRequest, Hls.js,
 * and HTMLMediaElement to intercept HLS (.m3u8), DASH (.mpd), and player configurations.
 */
(function () {
  'use strict';

  if (window.__msInjected) {
    if (window.__msApplyCosmeticAdBlock) window.__msApplyCosmeticAdBlock();
    if (typeof window.__msDesktopMode === 'boolean' && window.__msFitDesktopViewport) {
      window.__msFitDesktopViewport(window.__msDesktopMode);
    }
    return;
  }
  window.__msInjected = true;

  // Android WebView native bridge adapter (replaces window.postMessage -> content.js)
  const _msIsTopWindow = (() => {
    try { return window.self === window.top; } catch (_) { return false; }
  })();

  let _msCachedThumbHref = '';
  let _msCachedThumbVal = '';
  function _msExtractPageThumbnail() {
    try {
      if (_msCachedThumbHref === location.href && _msCachedThumbVal) {
        return _msCachedThumbVal;
      }
      let found = '';
      const ogImage = document.querySelector('meta[property="og:image"], meta[property="og:image:secure_url"]');
      if (ogImage?.content && ogImage.content.startsWith('http')) found = ogImage.content;
      if (!found) {
        const twImage = document.querySelector('meta[name="twitter:image"]');
        if (twImage?.content && twImage.content.startsWith('http')) found = twImage.content;
      }
      if (!found) {
        const videoPoster = document.querySelector('video[poster]');
        if (videoPoster?.poster && videoPoster.poster.startsWith('http')) found = videoPoster.poster;
      }
      if (!found) {
        const schema = document.querySelector('script[type="application/ld+json"]');
        if (schema) {
          try {
            const json = JSON.parse(schema.textContent || '{}');
            const t = Array.isArray(json.thumbnailUrl) ? json.thumbnailUrl[0] : (json.thumbnailUrl || json.image?.url);
            if (t && typeof t === 'string' && t.startsWith('http')) found = t;
          } catch (_) {}
        }
      }
      _msCachedThumbHref = location.href;
      _msCachedThumbVal = found;
      return found;
    } catch (_) {}
    return '';
  }

  window.__msSnifferEnabled = window.__msSnifferEnabled !== false;
  window.__msBackgroundPlayEnabled = window.__msBackgroundPlayEnabled !== false;

  const _MS_NON_SNIFF_TYPES = new Set(['MS_SPA_NAVIGATED', 'MS_BLOCKED_AD', 'MS_MEDIA_PLAY_STATE']);

  function emitMs(payload) {
    try {
      if (payload && typeof payload === 'object') {
        if (window.__msSnifferEnabled === false && !_MS_NON_SNIFF_TYPES.has(payload.type)) {
          return;
        }
        if (!payload.pageTitle) payload.pageTitle = document.title || '';
        payload.pageUrl = payload.pageUrl || location.href;
        if (!payload.pageThumbnail) payload.pageThumbnail = _msExtractPageThumbnail();
        if (!payload.userAgent && typeof navigator !== 'undefined') payload.userAgent = navigator.userAgent || '';
      }
      if (window.MediaSniffBridge && typeof window.MediaSniffBridge.postMessage === 'function') {
        window.MediaSniffBridge.postMessage(JSON.stringify(payload));
      }
    } catch (_) {}
  }

  // YouTube & Media Background Playback optimization (keeps playing when minimized / PiP / screen locked)
  let _msLastUserActionAt = 0;
  try {
    const _markUserTouch = () => { _msLastUserActionAt = Date.now(); };
    for (const uevt of ['pointerdown', 'touchstart', 'mousedown', 'keydown']) {
      document.addEventListener(uevt, _markUserTouch, true);
    }
    const _docProto = Object.getPrototypeOf(document);
    const _origHiddenDesc = Object.getOwnPropertyDescriptor(_docProto, 'hidden') || Object.getOwnPropertyDescriptor(Document.prototype, 'hidden');
    const _origVisDesc = Object.getOwnPropertyDescriptor(_docProto, 'visibilityState') || Object.getOwnPropertyDescriptor(Document.prototype, 'visibilityState');
    const _origHasFocus = document.hasFocus ? document.hasFocus.bind(document) : null;
    Object.defineProperty(document, 'hidden', {
      configurable: true,
      get() {
        if (window.__msBackgroundPlayEnabled !== false) return false;
        return _origHiddenDesc && _origHiddenDesc.get ? _origHiddenDesc.get.call(document) : false;
      }
    });
    Object.defineProperty(document, 'visibilityState', {
      configurable: true,
      get() {
        if (window.__msBackgroundPlayEnabled !== false) return 'visible';
        return _origVisDesc && _origVisDesc.get ? _origVisDesc.get.call(document) : 'visible';
      }
    });
    Object.defineProperty(document, 'webkitHidden', {
      configurable: true,
      get() { return window.__msBackgroundPlayEnabled !== false ? false : document.hidden; }
    });
    Object.defineProperty(document, 'webkitVisibilityState', {
      configurable: true,
      get() { return window.__msBackgroundPlayEnabled !== false ? 'visible' : document.visibilityState; }
    });
    if (_origHasFocus) {
      document.hasFocus = function () {
        if (window.__msBackgroundPlayEnabled !== false) return true;
        return _origHasFocus();
      };
    }
    const _blockVis = (ev) => {
      if (window.__msBackgroundPlayEnabled !== false) {
        ev.stopImmediatePropagation();
      }
    };
    document.addEventListener('visibilitychange', _blockVis, true);
    document.addEventListener('webkitvisibilitychange', _blockVis, true);
    document.addEventListener('freeze', _blockVis, true);
    window.addEventListener('pagehide', _blockVis, true);
    window.addEventListener('blur', _blockVis, true);
    document.addEventListener('blur', _blockVis, true);
  } catch (_) {}

  // In Desktop Mode on YouTube, touching the video area shows/hides player controls instead of irritatingly toggling play/pause
  try {
    let _msLastTouchEndAt = 0;
    let _msControlsHideTimer = null;
    document.addEventListener('touchend', () => { _msLastTouchEndAt = Date.now(); }, true);
    document.addEventListener('click', (ev) => {
      try {
        if (!window.__msDesktopMode || !location.hostname.includes('youtube.com')) return;
        const isTouch = ev.pointerType === 'touch' || (Date.now() - _msLastTouchEndAt < 700);
        if (!isTouch) return;
        const t = ev.target;
        if (!t || !t.closest) return;
        const player = t.closest('#movie_player, .html5-video-player');
        if (!player || player.classList.contains('unstarted-mode')) return;
        if (t.closest(
          'button, a, input, [role="button"], [role="slider"], [role="menuitem"], ' +
          '.ytp-chrome-bottom, .ytp-chrome-top, .ytp-settings-menu, .ytp-popup, .ytp-panel, ' +
          '.ytp-large-play-button, .ytp-cued-thumbnail-overlay, .ytp-pause-overlay, ' +
          '.ytp-ce-element, .ytp-cards-teaser, .ytp-endscreen-content, .ytp-autonav-endscreen-countdown-overlay, ' +
          '.ytp-ad-overlay-container, .ytp-ad-player-overlay, .ytp-ad-skip-button-container'
        )) {
          if (_msControlsHideTimer) { clearTimeout(_msControlsHideTimer); _msControlsHideTimer = null; }
          if (player.classList.contains('ms-show-controls')) {
            _msControlsHideTimer = setTimeout(() => {
              player.classList.remove('ms-show-controls');
              player.classList.add('ytp-autohide');
            }, 3500);
          }
          return;
        }
        if (t.matches('video, .html5-video-container, .ytp-iv-video-content, .html5-video-player') ||
            t.closest('.html5-video-container, .ytp-iv-video-content')) {
          ev.stopPropagation();
          ev.stopImmediatePropagation();
          ev.preventDefault();
          if (_msControlsHideTimer) { clearTimeout(_msControlsHideTimer); _msControlsHideTimer = null; }
          const vid = player.querySelector('video');
          const showing = player.classList.contains('ms-show-controls') || !player.classList.contains('ytp-autohide');
          if (!showing || (vid && vid.paused)) {
            player.classList.add('ms-show-controls');
            player.classList.remove('ytp-autohide');
            if (!vid || !vid.paused) {
              _msControlsHideTimer = setTimeout(() => {
                player.classList.remove('ms-show-controls');
                player.classList.add('ytp-autohide');
              }, 3500);
            }
          } else {
            player.classList.remove('ms-show-controls');
            player.classList.add('ytp-autohide');
          }
        }
      } catch (_) {}
    }, true);
  } catch (_) {}

  // Ensure YouTube/HTML5 video renders full frame without cropping (NEVER set max-height:100% because .html5-video-container has 0 height!)
  function _msEnsureVideoFitCss() {
    try {
      if (!document.getElementById('__msVideoFitStyle') && (document.head || document.documentElement)) {
        const st = document.createElement('style');
        st.id = '__msVideoFitStyle';
        st.textContent = [
          'video, .html5-main-video, #movie_player video, .html5-video-player video {',
          '  object-fit: contain !important;',
          '}',
          '#movie_player.ms-show-controls .ytp-chrome-bottom,',
          '#movie_player.ms-show-controls .ytp-chrome-top,',
          '#movie_player.ms-show-controls .ytp-gradient-bottom,',
          '#movie_player.ms-show-controls .ytp-gradient-top {',
          '  opacity: 1 !important; pointer-events: auto !important;',
          '}',
          'ytm-app-promo-banner-renderer, ytm-mealbar-promo-renderer, ytd-mealbar-promo-renderer,',
          'ytd-statement-banner-renderer, ytm-mobile-topbar-renderer a[href*="applink"],',
          'a[href^="intent://"], button[aria-label="Open App"], a[aria-label="Open App"] {',
          '  display: none !important;',
          '}'
        ].join('\n');
        (document.head || document.documentElement).appendChild(st);
      }
    } catch (_) {}
  }

  function _msCleanYouTubeAppUi() {
    try {
      if (!location.hostname.includes('youtube.com')) return;
      _msEnsureVideoFitCss();
      const btns = document.querySelectorAll('ytm-mobile-topbar-renderer button, ytm-mobile-topbar-renderer a, ytm-app-promo-banner-renderer');
      for (const el of btns) {
        const txt = (el.textContent || '').trim().toLowerCase();
        if (txt === 'open app' || txt === 'get app' || el.tagName === 'YTM-APP-PROMO-BANNER-RENDERER') {
          el.style.setProperty('display', 'none', 'important');
        }
      }
      if (window.__msBackgroundPlayEnabled !== false) {
        const idleConfirm = document.querySelector('yt-confirm-dialog-renderer #confirm-button button, ytm-confirm-dialog-renderer button');
        const dialogTxt = idleConfirm?.closest('yt-confirm-dialog-renderer, ytm-confirm-dialog-renderer')?.textContent || '';
        if (/continue watching/i.test(dialogTxt)) {
          idleConfirm.click();
        }
      }
    } catch (_) {}
  }

  window.__msSetZoomToFill = function (enabled) {
    try {
      const existing = document.getElementById('__msZoomFillStyle');
      if (!enabled) {
        if (existing) existing.remove();
        return;
      }
      if (!existing && (document.head || document.documentElement)) {
        const st = document.createElement('style');
        st.id = '__msZoomFillStyle';
        st.textContent = [
          ':fullscreen .html5-video-container, :-webkit-full-screen .html5-video-container,',
          '.ytp-fullscreen .html5-video-container, #movie_player.ytp-fullscreen .html5-video-container,',
          '.html5-video-player.ytp-fullscreen .html5-video-container {',
          '  width: 100% !important; height: 100% !important; left: 0 !important; top: 0 !important; transform: none !important;',
          '}',
          ':fullscreen video, :-webkit-full-screen video,',
          '.ytp-fullscreen video, #movie_player.ytp-fullscreen video, .html5-video-player.ytp-fullscreen video {',
          '  position: absolute !important; left: 0 !important; top: 0 !important;',
          '  width: 100% !important; height: 100% !important;',
          '  max-width: none !important; max-height: none !important;',
          '  object-fit: cover !important;',
          '}'
        ].join('\n');
        (document.head || document.documentElement).appendChild(st);
      }
    } catch (_) {}
  };

  let _msSysTransitionUntil = 0;
  let _msLastPlayingTarget = null;
  window.__msMarkBgTransition = function () {
    _msSysTransitionUntil = Date.now() + 2800;
    try { if (typeof _msReportPlayState === 'function') _msReportPlayState(false, true); } catch (_) {}
  };

  window.__msPauseByUser = function () {
    try {
      _msLastUserActionAt = Date.now();
      window.__msPausedByFocus = false;
      _msFocusPausedMedia = null;
      const target = (_msLastPlayingTarget && document.contains(_msLastPlayingTarget) ? _msLastPlayingTarget : null)
        || Array.from(document.querySelectorAll('video, audio')).find((m) => !m.paused && !m.ended)
        || Array.from(document.querySelectorAll('video, audio')).find((m) => m.readyState >= 1);
      if (target && !target.paused) target.pause();
      setTimeout(() => { if (typeof _msReportPlayState === 'function') _msReportPlayState(true, true); }, 50);
    } catch (_) {}
  };

  window.__msResumePlayback = function () {
    try {
      window.__msPausedByFocus = false;
      _msFocusPausedMedia = null;
      const target = (_msLastPlayingTarget && document.contains(_msLastPlayingTarget) ? _msLastPlayingTarget : null)
        || Array.from(document.querySelectorAll('video, audio')).find((m) => m.readyState >= 1 && m.paused && !m.ended)
        || Array.from(document.querySelectorAll('video, audio')).find((m) => !m.ended);
      if (target) {
        _msLastPlayingTarget = target;
        if (target.paused) target.play().catch(() => {});
        setTimeout(() => { if (typeof _msReportPlayState === 'function') _msReportPlayState(false, true); }, 100);
      }
    } catch (_) {}
  };

  // Report live play/pause transitions + clean AudioFocus pause/resume/duck hooks (never fight OS audio focus)
  let _msLastPlayReport = null;
  let _msFocusPausedMedia = null;
  let _msSavedVolume = 1;
  window.__msPausedByFocus = false;

  window.__msPauseForAudioFocus = function () {
    try {
      const media = Array.from(document.querySelectorAll('video, audio'));
      const playing = media.find((m) => !m.paused && !m.ended && m.readyState >= 1)
        || media.find((m) => !m.paused && !m.ended);
      if (playing) {
        _msFocusPausedMedia = playing;
        window.__msPausedByFocus = true;
        playing.pause();
      }
    } catch (_) {}
  };

  window.__msResumeFromAudioFocus = function () {
    try {
      const target = (_msFocusPausedMedia && document.contains(_msFocusPausedMedia) ? _msFocusPausedMedia : null)
        || (_msLastPlayingTarget && document.contains(_msLastPlayingTarget) ? _msLastPlayingTarget : null)
        || Array.from(document.querySelectorAll('video, audio')).find((m) => m.readyState >= 1 && m.paused && !m.ended);
      window.__msPausedByFocus = false;
      _msFocusPausedMedia = null;
      if (target && target.paused && !target.ended) {
        target.play().catch(() => {});
      }
    } catch (_) {}
  };

  window.__msSetAudioDuck = function (ducked) {
    try {
      const media = Array.from(document.querySelectorAll('video, audio'));
      for (const m of media) {
        if (ducked) {
          if (m.volume > 0.25) _msSavedVolume = m.volume;
          m.volume = 0.2;
        } else {
          m.volume = _msSavedVolume;
        }
      }
    } catch (_) {}
  };

  function _msExtractMediaMeta(target) {
    let title = '';
    let artist = '';
    let artworkUrl = '';
    try {
      const currentVid = location.href.match(/(?:[?&]v=|\/shorts\/|\/live\/)([a-zA-Z0-9_-]{11})/)?.[1] || '';
      const rawVd = window.ytInitialPlayerResponse?.videoDetails;
      const ytVd = (rawVd && (!currentVid || rawVd.videoId === currentVid)) ? rawVd : null;
      if (ytVd?.title) title = String(ytVd.title);
      if (ytVd?.author) artist = String(ytVd.author);
      if (currentVid) {
        artworkUrl = 'https://i.ytimg.com/vi/' + currentVid + '/hqdefault.jpg';
      } else if (ytVd?.videoId) {
        artworkUrl = 'https://i.ytimg.com/vi/' + ytVd.videoId + '/hqdefault.jpg';
      }
      if (!title) {
        const domTitle = document.querySelector('h2.slim-video-information-title, ytm-slim-video-information-renderer h2, ytd-watch-metadata h1, #movie_player .ytp-title-link')?.textContent;
        const cleanDom = (domTitle || '').trim();
        const docTitle = (document.title || '').replace(/\s*-\s*YouTube$/i, '').trim();
        title = cleanDom || docTitle;
      }
      if (!artist) {
        const ch = document.querySelector('ytm-slim-owner-renderer .slim-owner-channel-name, ytd-channel-name a, .ytp-title-channel-name, [itemprop="author"] [itemprop="name"]');
        artist = (ch?.textContent || '').trim() || location.hostname.replace(/^www\./, '');
      }
      if (!artworkUrl) {
        artworkUrl = _msExtractPageThumbnail();
      }
    } catch (_) {}
    const dur = (target && isFinite(target.duration) && target.duration > 0) ? Math.round(target.duration * 1000) : 0;
    const pos = (target && isFinite(target.currentTime) && target.currentTime >= 0) ? Math.round(target.currentTime * 1000) : 0;
    const spd = (target && target.playbackRate > 0) ? target.playbackRate : 1.0;
    return { title, artist, artworkUrl, durationMs: dur, positionMs: pos, playbackSpeed: spd };
  }

  window.__msSeekMediaTo = function (ms) {
    try {
      const target = (_msLastPlayingTarget && document.contains(_msLastPlayingTarget) ? _msLastPlayingTarget : null)
        || Array.from(document.querySelectorAll('video, audio')).find((m) => m.readyState >= 1);
      if (target && isFinite(ms)) {
        target.currentTime = Math.max(0, ms / 1000);
        setTimeout(() => _msReportPlayState(false, true), 60);
      }
    } catch (_) {}
  };

  window.__msNextMedia = function () {
    try {
      const nextBtn = document.querySelector('#movie_player a.ytp-next-button[href], button[aria-label*="Next video" i], .ytp-next-button[href], a[aria-label*="Next video" i]');
      const isUsable = nextBtn && !nextBtn.disabled && nextBtn.getAttribute('aria-disabled') !== 'true' &&
        (nextBtn.tagName !== 'A' || Boolean(nextBtn.getAttribute('href')));
      if (isUsable) {
        nextBtn.click();
        return;
      }
      if (location.hostname.includes('youtube.com')) {
        const upNextLink = document.querySelector('ytm-autonav-bar a[href*="/watch"], ytm-video-with-context-renderer a[href*="/watch?v="], ytd-compact-video-renderer a#thumbnail[href*="/watch?v="]');
        if (upNextLink && upNextLink.href) {
          upNextLink.click();
          return;
        }
      }
      const target = (_msLastPlayingTarget && document.contains(_msLastPlayingTarget) ? _msLastPlayingTarget : null)
        || Array.from(document.querySelectorAll('video, audio')).find((m) => m.readyState >= 1);
      if (target) {
        target.currentTime = Math.min(isFinite(target.duration) ? target.duration : target.currentTime + 15, target.currentTime + 15);
        setTimeout(() => _msReportPlayState(false, true), 60);
      }
    } catch (_) {}
  };

  window.__msPrevMedia = function () {
    try {
      const target = (_msLastPlayingTarget && document.contains(_msLastPlayingTarget) ? _msLastPlayingTarget : null)
        || Array.from(document.querySelectorAll('video, audio')).find((m) => m.readyState >= 1);
      if (target && target.currentTime > 6) {
        target.currentTime = Math.max(0, target.currentTime - 15);
        setTimeout(() => _msReportPlayState(false, true), 60);
        return;
      }
      const prevBtn = document.querySelector('#movie_player a.ytp-prev-button[href], button[aria-label*="Previous" i], .ytp-prev-button[href]');
      const isUsable = prevBtn && !prevBtn.disabled && prevBtn.getAttribute('aria-disabled') !== 'true';
      if (isUsable) {
        prevBtn.click();
      } else if (history.length > 1 && location.hostname.includes('youtube.com')) {
        history.back();
      } else if (target) {
        target.currentTime = 0;
        setTimeout(() => _msReportPlayState(false, true), 60);
      }
    } catch (_) {}
  };

  function _msReportPlayState(isPauseEvt, forceReport) {
    try {
      const media = Array.from(document.querySelectorAll('video, audio'));
      const active = media.find((m) => !m.paused && !m.ended && (m.readyState >= 1 || m.currentTime > 0));
      const playing = Boolean(active);
      if (active) {
        _msLastPlayingTarget = active;
      }
      if (playing && window.__msPausedByFocus) {
        window.__msPausedByFocus = false;
        _msFocusPausedMedia = null;
      }
      const recentTouch = (Date.now() - _msLastUserActionAt) < 900;
      const inTransition = Date.now() < _msSysTransitionUntil;
      const refTarget = active
        || (_msLastPlayingTarget && document.contains(_msLastPlayingTarget) ? _msLastPlayingTarget : null)
        || media[0];
      if (!playing && isPauseEvt && _msLastPlayReport === true && inTransition &&
          window.__msBackgroundPlayEnabled !== false && !window.__msPausedByFocus && !recentTouch) {
        const target = refTarget && refTarget.readyState >= 1 && refTarget.paused && !refTarget.ended ? refTarget : null;
        if (target) {
          setTimeout(() => {
            if (!window.__msPausedByFocus && (Date.now() < _msSysTransitionUntil) &&
                (Date.now() - _msLastUserActionAt > 700) && target.paused && !target.ended) {
              target.play().catch(() => {});
            }
          }, 80);
          return;
        }
      }
      if (forceReport || playing !== _msLastPlayReport) {
        _msLastPlayReport = playing;
        const meta = _msExtractMediaMeta(refTarget);
        emitMs({
          type: 'MS_MEDIA_PLAY_STATE',
          playing,
          ended: Boolean(refTarget && refTarget.ended),
          byUser: Boolean(isPauseEvt && recentTouch),
          pageTitle: meta.title || document.title || '',
          title: meta.title,
          artist: meta.artist,
          artworkUrl: meta.artworkUrl,
          durationMs: meta.durationMs,
          positionMs: meta.positionMs,
          playbackSpeed: meta.playbackSpeed
        });
      }
    } catch (_) {}
  }
  try {
    document.addEventListener('play', (ev) => {
      if (ev && ev.target && (ev.target.tagName === 'VIDEO' || ev.target.tagName === 'AUDIO')) {
        _msLastPlayingTarget = ev.target;
      }
      setTimeout(() => _msReportPlayState(false, true), 120);
    }, true);
    document.addEventListener('playing', (ev) => {
      if (ev && ev.target && (ev.target.tagName === 'VIDEO' || ev.target.tagName === 'AUDIO')) {
        _msLastPlayingTarget = ev.target;
      }
      setTimeout(() => _msReportPlayState(false, true), 80);
    }, true);
    document.addEventListener('seeked', () => setTimeout(() => _msReportPlayState(false, true), 80), true);
    document.addEventListener('durationchange', () => setTimeout(() => _msReportPlayState(false, true), 150), true);
    document.addEventListener('ratechange', () => setTimeout(() => _msReportPlayState(false, true), 80), true);
    document.addEventListener('ended', () => setTimeout(() => _msReportPlayState(false, true), 100), true);
    document.addEventListener('pause', () => setTimeout(() => _msReportPlayState(true, true), 80), true);
  } catch (_) {}

  // Safely parse standard JSON, Facebook/IG "for (;;);" JSON, or NDJSON chunks
  function _msParseInstagramPayloadText(text) {
    if (!text || typeof text !== 'string') return [];
    const results = [];
    const trimmed = text.trim().replace(/^for\s*\(;;\);/, '');
    try {
      results.push(JSON.parse(trimmed));
      return results;
    } catch (_) {}
    for (const line of trimmed.split(/\r?\n/)) {
      const l = line.trim().replace(/^for\s*\(;;\);/, '');
      if (!l.startsWith('{')) continue;
      try { results.push(JSON.parse(l)); } catch (_) {}
    }
    return results;
  }

  function _msTextHasInstagramMedia(text) {
    return Boolean(text && (
      text.includes('video_versions') ||
      text.includes('video_dash_manifest') ||
      text.includes('"GraphVideo"') ||
      text.includes('"video_url"') ||
      text.includes('"playable_url"')
    ));
  }

  // Ported from content/content.js: DOM <video>/<audio>/<iframe> embed & manifest scanner
  const _msDomReportedUrls = new Set();
  const _msEmbedReported = new Set();
  const _MS_MEDIA_REGEX = /\.(mp4|webm|mkv|avi|mov|flv|wmv|m4v|mp3|aac|ogg|opus|flac|wav|m4a|m3u8|mpd)(\?|#|$)/i;

  function _msIsChunkUrl(url) {
    if (!url || typeof url !== 'string') return false;
    if (/(?:cdninstagram\.com|fbcdn\.net)/i.test(url)) return true;
    if (/[?&](?:bytestart|byteend)=/i.test(url)) return true;
    if (/[?&]range=\d+-\d+/i.test(url) && !/\.(m3u8|mpd)/i.test(url)) return true;
    if (/(?:vod-adaptive[^/]*\.vimeocdn\.com|skyfire\.vimeocdn\.com)/i.test(url) && !/\.(m3u8|mpd)|master\.json/i.test(url)) return true;
    return false;
  }

  async function _msResolveVimeoConfig(vimeoId, search) {
    if (!vimeoId || _msEmbedReported.has('vimeo_' + vimeoId)) return;
    _msEmbedReported.add('vimeo_' + vimeoId);
    try {
      const resp = await fetch('https://player.vimeo.com/video/' + vimeoId + '/config' + (search || ''), { credentials: 'include' });
      if (resp.ok) {
        const cfg = await resp.json();
        if (cfg && (cfg.request?.files || cfg.files || cfg.video)) {
          emitMs({ type: 'MS_VIMEO_RESPONSE', data: cfg });
        }
      }
    } catch (_) {}
  }

  function _msScanDomAndEmbeds() {
    try {
      const iframes = document.querySelectorAll('iframe');
      for (const iframe of iframes) {
        const src = iframe.src || iframe.getAttribute('data-src');
        if (!src) continue;
        try {
          const u = new URL(src, document.baseURI);
          if (u.hostname.includes('vimeo.com')) {
            const vm = u.pathname.match(/\/video\/([^/?#]+)/);
            if (vm) _msResolveVimeoConfig(vm[1], u.search || '');
          } else if (u.hostname.includes('youtube.com') || u.hostname.includes('youtube-nocookie.com')) {
            const ym = u.pathname.match(/\/(?:embed|v)\/([^/?#]+)/);
            if (ym && !_msEmbedReported.has('yt_' + ym[1])) {
              _msEmbedReported.add('yt_' + ym[1]);
              emitMs({
                type: 'MS_DOM_EMBED',
                embedType: 'youtube',
                id: ym[1],
                url: 'https://www.youtube.com/watch?v=' + ym[1],
                title: iframe.getAttribute('title') || document.title || 'Embedded YouTube Video'
              });
            }
          }
        } catch (_) {}
      }

      const host = location.hostname.toLowerCase();
      if (host.includes('instagram.com') || host.includes('youtube.com')) return;

      const mediaEls = document.querySelectorAll('video, audio');
      for (const el of mediaEls) {
        const rawList = [];
        if (el.currentSrc) rawList.push({ u: el.currentSrc, label: '' });
        if (el.src) rawList.push({ u: el.src, label: '' });
        for (const s of el.querySelectorAll('source')) {
          if (s.src) rawList.push({ u: s.src, label: s.getAttribute('label') || s.getAttribute('res') || s.getAttribute('size') || '' });
        }
        for (const attr of ['data-src', 'data-video', 'data-mp4', 'data-stream', 'data-url', 'data-hls', 'data-hls-url', 'data-playlist', 'data-file', 'data-media']) {
          const val = el.getAttribute(attr);
          if (val) rawList.push({ u: val, label: '' });
        }
        const directVariants = [];
        const seenElUrls = new Set();
        const elTitle = el.getAttribute('title') || el.getAttribute('aria-label') || document.title || '';
        const elPoster = el.poster || '';
        const elDur = (Number.isFinite(el.duration) && el.duration > 0) ? Math.round(el.duration) : 0;
        if (elDur === 0 && !el._msDurHooked) {
          el._msDurHooked = true;
          el.addEventListener('loadedmetadata', () => setTimeout(_msScanDomAndEmbeds, 250), { once: true });
        }

        for (const entry of rawList) {
          const raw = entry.u;
          if (!raw || raw.startsWith('blob:') || raw.startsWith('data:') || _msIsChunkUrl(raw)) continue;
          try {
            const resolved = new URL(raw, document.baseURI).href;
            if (!resolved.startsWith('http')) continue;
            if (!(_MS_MEDIA_REGEX.test(resolved) || el.tagName === 'VIDEO' || el.tagName === 'AUDIO')) continue;
            const low = resolved.toLowerCase();
            if (low.includes('.m3u8')) {
              reportManifest(resolved, null, 'hls');
              continue;
            }
            if (low.includes('.mpd')) {
              reportManifest(resolved, null, 'dash');
              continue;
            }
            const canon = resolved.replace(/([?&])(?:bytestart|byteend|range|sq)=[^&#]*/gi, '').replace(/\?&/, '?').replace(/[?&]$/, '');
            if (seenElUrls.has(canon)) continue;
            seenElUrls.add(canon);
            const hMatch = (entry.label + ' ' + canon).match(/(?:^|[^\d])(2160|1440|1080|720|540|480|360|240)p?(?:[^\d]|$)/i);
            const h = hMatch ? parseInt(hMatch[1], 10) : 0;
            directVariants.push({ url: canon, height: h, label: h > 0 ? (h + 'p') : (entry.label || '') });
          } catch (_) {}
        }

        const domKey = directVariants[0]?.url ? (directVariants[0].url + '|' + elDur) : '';
        if (directVariants.length > 0 && !_msDomReportedUrls.has(domKey)) {
          for (const dv of directVariants) _msDomReportedUrls.add(dv.url);
          _msDomReportedUrls.add(domKey);
          directVariants.sort((a, b) => (b.height || 0) - (a.height || 0));
          emitMs({
            type: 'MS_DOM_MEDIA',
            url: directVariants[0].url,
            title: elTitle,
            poster: elPoster,
            duration: elDur,
            isAudio: el.tagName === 'AUDIO',
            variants: directVariants
          });
        }
      }
    } catch (_) {}
  }

  function _msScanInstagramDomAndMeta() {
    try {
      if (!location.hostname.includes('instagram.com')) return;
      const sc = location.pathname.match(/\/(?:reel|reels|p)\/([a-zA-Z0-9_-]+)/)?.[1] || null;
      const items = [];
      const videoElements = document.querySelectorAll('video');
      for (const v of videoElements) {
        if (v.readyState < 1) {
          v.addEventListener('loadedmetadata', () => setTimeout(_msScanInstagramDomAndMeta, 200), { once: true });
          continue;
        }
        let rawSrc = v.src || v.currentSrc;
        if (!rawSrc || rawSrc.startsWith('blob:') || rawSrc.startsWith('data:')) continue;
        rawSrc = rawSrc.replace(/([?&])(?:bytestart|byteend)=[^&#]*/g, '').replace(/\?&/, '?').replace(/[?&]$/, '');
        const h = v.videoHeight || 720;
        const w = v.videoWidth || 0;
        items.push({
          id: sc || rawSrc,
          shortcode: sc,
          username: '',
          caption: document.title || '',
          duration: v.duration || 0,
          thumbnail: v.poster || document.querySelector('meta[property="og:image"]')?.getAttribute('content') || null,
          videoVersions: [{ url: rawSrc, width: w, height: h, label: h + 'p', isDirect: true }],
          dashVariants: [],
          dashAudio: [],
          pageUrl: sc ? ('https://www.instagram.com/reel/' + sc + '/') : location.href
        });
      }
      if (items.length > 0) {
        reportInstagramMedia(items);
        return;
      }

      if (sc && !reportedIgMedia.has(sc)) {
        const ogVideo = document.querySelector('meta[property="og:video"], meta[property="og:video:secure_url"]')?.getAttribute('content');
        const ogTitle = document.querySelector('meta[property="og:title"]')?.getAttribute('content') || document.title || '';
        const ogImage = document.querySelector('meta[property="og:image"]')?.getAttribute('content') || null;
        if (ogVideo && ogVideo.startsWith('http')) {
          reportInstagramMedia([{
            id: sc,
            shortcode: sc,
            username: '',
            caption: ogTitle,
            thumbnail: ogImage,
            videoVersions: [{ url: ogVideo, width: 0, height: 720, label: '720p', isDirect: true }],
            dashVariants: [],
            dashAudio: [],
            pageUrl: location.href
          }]);
        }
      }
    } catch (_) {}
  }

  // Keep navigator.platform natural Linux/desktop (never spoof Win32 on YouTube/Google where BotGuard checks platform vs GPU)
  try {
    if (window.__msDesktopMode && !location.hostname.includes('youtube.com') && !location.hostname.includes('google.com')) {
      const origNavPlat = Object.getOwnPropertyDescriptor(Navigator.prototype, 'platform');
      Object.defineProperty(navigator, 'platform', {
        configurable: true,
        get() { return window.__msDesktopMode ? 'Linux x86_64' : (origNavPlat?.get ? origNavPlat.get.call(navigator) : 'Linux armv8l'); }
      });
    }
  } catch (_) {}

  window.__msDesktopMode = Boolean(window.__msDesktopMode);
  window.__msAdBlockEnabled = window.__msAdBlockEnabled !== false;
  window.__msScreenDp = window.__msScreenDp || 390;

  let _msLastViewportContent = '';
  function _msIsYouTubeDesktopHost() {
    try {
      const h = location.hostname.toLowerCase();
      return h === 'www.youtube.com' || h === 'youtube.com' || h === 'music.youtube.com';
    } catch (_) { return false; }
  }

  function _msApplyDesktopErgonomicCss(enabled) {
    try {
      const root = document.documentElement;
      const rawDp = Math.max(320, Number(window.__msScreenDp) || 390);
      const useYtPhoneDesktop = Boolean(enabled && rawDp < 680 && _msIsYouTubeDesktopHost());
      if (root) {
        if (useYtPhoneDesktop) root.setAttribute('data-ms-yt-desk-phone', '1');
        else root.removeAttribute('data-ms-yt-desk-phone');
      }
      const existing = document.getElementById('__msYtDeskPhoneStyle');
      if (!useYtPhoneDesktop) {
        if (existing) existing.remove();
        return;
      }
      if (!existing && (document.head || root)) {
        const st = document.createElement('style');
        st.id = '__msYtDeskPhoneStyle';
        st.textContent = [
          'html[data-ms-yt-desk-phone="1"], html[data-ms-yt-desk-phone="1"] body,',
          'html[data-ms-yt-desk-phone="1"] ytd-app, html[data-ms-yt-desk-phone="1"] #page-manager {',
          '  max-width: 100vw !important; overflow-x: hidden !important;',
          '}',
          'html[data-ms-yt-desk-phone="1"] ytd-masthead #container { padding: 0 8px !important; }',
          'html[data-ms-yt-desk-phone="1"] ytd-masthead #center { min-width: 0 !important; flex: 1 1 auto !important; margin: 0 6px !important; }',
          'html[data-ms-yt-desk-phone="1"] ytd-masthead #voice-search-button { display: none !important; }',
          'html[data-ms-yt-desk-phone="1"] ytd-watch-flexy #columns { margin: 0 !important; padding: 0 !important; min-width: 0 !important; }',
          'html[data-ms-yt-desk-phone="1"] ytd-watch-flexy #primary { margin: 0 !important; padding: 0 8px !important; min-width: 0 !important; max-width: 100% !important; box-sizing: border-box !important; }',
          'html[data-ms-yt-desk-phone="1"] ytd-watch-flexy #secondary { margin: 0 !important; padding: 0 8px !important; min-width: 0 !important; max-width: 100% !important; box-sizing: border-box !important; }',
          'html[data-ms-yt-desk-phone="1"] ytd-watch-metadata #actions-inner, html[data-ms-yt-desk-phone="1"] ytd-watch-metadata #top-row { flex-wrap: wrap !important; row-gap: 8px !important; }',
          'html[data-ms-yt-desk-phone="1"] ytd-rich-grid-renderer { --ytd-rich-grid-items-per-row: 1 !important; --ytd-rich-grid-gutter-margin: 10px !important; }'
        ].join('\n');
        (document.head || root).appendChild(st);
      }
    } catch (_) {}
  }

  function _msComputeDesiredDesktopViewport() {
    const rawDp = Math.max(320, Number(window.__msScreenDp) || 390);
    const sw = document.documentElement ? document.documentElement.scrollWidth : 0;
    const bw = document.body ? document.body.scrollWidth : 0;
    const isYtDesk = _msIsYouTubeDesktopHost();

    // Tablet & landscape large screens: use native tablet width cleanly without crushing to 390dp
    if (rawDp >= 680) {
      if (isYtDesk || rawDp >= 980) {
        return 'width=device-width, initial-scale=1.0, minimum-scale=0.5, maximum-scale=5.0, user-scalable=yes';
      }
      const maxContent = Math.max(rawDp, sw, bw);
      if (maxContent <= rawDp + 40) {
        return 'width=device-width, initial-scale=1.0, minimum-scale=0.5, maximum-scale=5.0, user-scalable=yes';
      }
      const tabletTargetW = Math.min(Math.max(1024, maxContent), 1320);
      const tabletScale = Math.max(0.55, Math.min(1.0, rawDp / tabletTargetW)).toFixed(3);
      return 'width=' + tabletTargetW + ', initial-scale=' + tabletScale + ', minimum-scale=0.4, maximum-scale=5.0, user-scalable=yes';
    }

    // Phone portrait (< 680dp): roomy 640px single-column viewport on YouTube Desktop (~2x larger buttons)
    if (isYtDesk) {
      const ytTargetW = 640;
      const ytScale = Math.max(0.45, Math.min(0.95, rawDp / ytTargetW)).toFixed(3);
      return 'width=' + ytTargetW + ', initial-scale=' + ytScale + ', minimum-scale=0.35, maximum-scale=5.0, user-scalable=yes';
    }

    const targetW = Math.min(Math.max(980, sw, bw), 1280);
    const scale = Math.max(0.26, Math.min(0.95, rawDp / targetW)).toFixed(3);
    return 'width=' + targetW + ', initial-scale=' + scale + ', minimum-scale=0.2, maximum-scale=5.0, user-scalable=yes';
  }

  function _msWriteDesktopViewportOnce() {
    try {
      if (!document.head && !document.documentElement) return;
      _msApplyDesktopErgonomicCss(Boolean(window.__msDesktopMode));
      let meta = document.querySelector('meta[name="viewport"]');
      if (!window.__msDesktopMode) {
        if (meta && meta.dataset && meta.dataset.msDesktopForced === '1') {
          const mob = 'width=device-width, initial-scale=1.0';
          _msLastViewportContent = mob;
          meta.setAttribute('content', mob);
          delete meta.dataset.msDesktopForced;
        }
        return;
      }
      if (!meta) {
        meta = document.createElement('meta');
        meta.name = 'viewport';
        (document.head || document.documentElement).appendChild(meta);
      }
      const desired = _msComputeDesiredDesktopViewport();
      if (meta.getAttribute('content') !== desired) {
        _msLastViewportContent = desired;
        meta.setAttribute('content', desired);
      }
      if (meta.dataset) meta.dataset.msDesktopForced = '1';
    } catch (_) {}
  }

  function _msStartViewportLockObserver() {
    try {
      const target = document.head || document.documentElement;
      if (!target || target._msVpObserved) return;
      target._msVpObserved = true;
      const obs = new MutationObserver(() => {
        if (!window.__msDesktopMode) return;
        const meta = document.querySelector('meta[name="viewport"]');
        const cur = meta ? (meta.getAttribute('content') || '') : '';
        if (!meta || (cur !== _msLastViewportContent && (/device-width|initial-scale\s*=\s*1(\.0)?(?:[,;\s]|$)/i.test(cur) || !cur))) {
          _msWriteDesktopViewportOnce();
        }
      });
      obs.observe(target, { childList: true, subtree: true, attributes: true, attributeFilter: ['content', 'name'] });
    } catch (_) {}
  }

  let _msFitTimers = [];
  window.__msFitDesktopViewport = function (forceFlag) {
    try {
      const desk = typeof forceFlag === 'boolean' ? forceFlag : Boolean(window.__msDesktopMode);
      window.__msDesktopMode = desk;
      for (const t of _msFitTimers) clearTimeout(t);
      _msFitTimers = [];

      _msStartViewportLockObserver();
      _msWriteDesktopViewportOnce();
      if (desk) {
        _msFitTimers.push(setTimeout(_msWriteDesktopViewportOnce, 300));
        _msFitTimers.push(setTimeout(_msWriteDesktopViewportOnce, 1000));
        _msFitTimers.push(setTimeout(_msWriteDesktopViewportOnce, 2400));
      }
    } catch (_) {}
  };

  const _msStrippedObjects = typeof WeakSet !== 'undefined' ? new WeakSet() : null;
  function _msStripYtAds(obj, depth = 0) {
    if (!obj || typeof obj !== 'object' || depth > 7 || window.__msAdBlockEnabled === false) return obj;
    if (depth === 0 && _msStrippedObjects && _msStrippedObjects.has(obj)) return obj;
    try {
      if (Array.isArray(obj)) {
        for (let i = obj.length - 1; i >= 0; i--) {
          const item = obj[i];
          if (item && typeof item === 'object' && (
            item.adSlotRenderer ||
            item.inFeedAdLayoutRenderer ||
            item.promotedSparklesWebRenderer ||
            item.promotedVideoRenderer ||
            item.displayAdRenderer ||
            item.bannerPromoRenderer ||
            item.statementBannerRenderer ||
            item.videoAdRenderer ||
            item.command?.adSlotRenderer
          )) {
            obj.splice(i, 1);
          } else if (item && typeof item === 'object') {
            _msStripYtAds(item, depth + 1);
          }
        }
        return obj;
      }
      if ('adPlacements' in obj) obj.adPlacements = [];
      if ('playerAds' in obj) obj.playerAds = [];
      if ('adSlots' in obj) obj.adSlots = [];
      if ('adBreakHeartbeatParams' in obj) delete obj.adBreakHeartbeatParams;
      if (obj.auxiliaryUi?.messageRenderers?.bkaEnforcementMessageViewModel) {
        delete obj.auxiliaryUi.messageRenderers.bkaEnforcementMessageViewModel;
      }
      for (const k of ['playerResponse', 'response', 'contents', 'results', 'entries', 'items', 'onResponseReceivedActions', 'onResponseReceivedEndpoints']) {
        if (obj[k] && typeof obj[k] === 'object') {
          _msStripYtAds(obj[k], depth + 1);
        }
      }
      if (depth === 0 && _msStrippedObjects) _msStrippedObjects.add(obj);
    } catch (_) {}
    return obj;
  }

  // Strict Brave-style YouTube ad shield at document_start:
  // 1) Intercept ytInitialPlayerResponse & ytInitialData setters before inline scripts consume them
  // 2) Intercept JSON.parse fast-path for adPlacements / playerAds / adSlots / adSlotRenderer
  try {
    if (typeof location !== 'undefined' && location.hostname.includes('youtube.com')) {
      let _msYtInitPlayer = window.ytInitialPlayerResponse;
      if (_msYtInitPlayer && window.__msAdBlockEnabled !== false) _msStripYtAds(_msYtInitPlayer);
      Object.defineProperty(window, 'ytInitialPlayerResponse', {
        configurable: true,
        enumerable: true,
        get() { return _msYtInitPlayer; },
        set(val) {
          if (val && typeof val === 'object' && window.__msAdBlockEnabled !== false) {
            const hadAds = Boolean(val.adPlacements?.length || val.playerAds?.length || val.adSlots?.length);
            _msStripYtAds(val);
            if (hadAds) emitMs({ type: 'MS_BLOCKED_AD' });
          }
          _msYtInitPlayer = val;
        }
      });

      let _msYtInitData = window.ytInitialData;
      if (_msYtInitData && window.__msAdBlockEnabled !== false) _msStripYtAds(_msYtInitData);
      Object.defineProperty(window, 'ytInitialData', {
        configurable: true,
        enumerable: true,
        get() { return _msYtInitData; },
        set(val) {
          if (val && typeof val === 'object' && window.__msAdBlockEnabled !== false) {
            _msStripYtAds(val);
          }
          _msYtInitData = val;
        }
      });

      const _origJsonParse = JSON.parse;
      JSON.parse = function (text, reviver) {
        const parsed = _origJsonParse.call(this, text, reviver);
        if (window.__msAdBlockEnabled !== false &&
            typeof text === 'string' &&
            text.length > 500 &&
            (text.indexOf('"adPlacements"') !== -1 || text.indexOf('"playerAds"') !== -1 || text.indexOf('"adSlots"') !== -1 || text.indexOf('"adSlotRenderer"') !== -1)) {
          try {
            if (parsed && typeof parsed === 'object') {
              const hadPlayerAds = Boolean(parsed.adPlacements?.length || parsed.playerAds?.length || parsed.adSlots?.length || parsed.playerResponse?.adPlacements?.length);
              _msStripYtAds(parsed);
              if (hadPlayerAds) emitMs({ type: 'MS_BLOCKED_AD' });
            }
          } catch (_) {}
        }
        return parsed;
      };
    }
  } catch (_) {}

  let _msYtWasPlayingAd = false;
  let _msYtSavedMuted = false;
  let _msYtAdLastReportedAt = 0;
  function _msTickYouTubeAdSkip() {
    try {
      if (window.__msAdBlockEnabled === false || !location.hostname.includes('youtube.com')) return;
      _msStripYtAds(window.ytInitialPlayerResponse);
      const player = document.getElementById('movie_player') || document.querySelector('.html5-video-player');
      const skipBtns = document.querySelectorAll('.ytp-ad-skip-button, .ytp-skip-ad-button, .ytp-ad-skip-button-modern, .ytp-ad-skip-button-slot button, [id^="skip-button"] button, .ytp-ad-skip-button-container button');
      const isAd = Boolean(
        (player && (player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting'))) ||
        skipBtns.length > 0
      );
      const v = player?.querySelector('video') || document.querySelector('video');
      if (isAd) {
        const now = Date.now();
        if (now - _msYtAdLastReportedAt > 2500) {
          _msYtAdLastReportedAt = now;
          emitMs({ type: 'MS_BLOCKED_AD' });
        }
        for (const btn of skipBtns) {
          if (btn && typeof btn.click === 'function') btn.click();
        }
        if (v) {
          if (!_msYtWasPlayingAd) {
            _msYtWasPlayingAd = true;
            _msYtSavedMuted = v.muted;
          }
          v.muted = true;
          if (Number.isFinite(v.duration) && v.duration > 0.3) {
            v.currentTime = v.duration;
          } else {
            v.playbackRate = 16;
          }
        }
      } else if (_msYtWasPlayingAd) {
        _msYtWasPlayingAd = false;
        if (v) {
          v.muted = _msYtSavedMuted;
          if (v.playbackRate > 2) v.playbackRate = 1;
        }
      }
    } catch (_) {}
  }

  // X / Twitter GraphQL & Syndication video extractor
  const _msTwitterReported = new Set();
  function _msScanTwitterJson(root) {
    try {
      if (!root || typeof root !== 'object') return;
      const stack = [{ obj: root, user: '', text: '', poster: '' }];
      const visited = new Set();
      while (stack.length > 0) {
        const cur = stack.pop();
        const node = cur.obj;
        if (!node || typeof node !== 'object' || visited.has(node)) continue;
        visited.add(node);

        const nextUser = node.screen_name ? '@' + node.screen_name : cur.user;
        const nextText = (typeof node.full_text === 'string' && node.full_text) ? node.full_text : cur.text;
        const nextPoster = (typeof node.media_url_https === 'string' && node.media_url_https.startsWith('http')) ? node.media_url_https : cur.poster;

        if (node.video_info && Array.isArray(node.video_info.variants)) {
          const durSec = Math.round((node.video_info.duration_millis || 0) / 1000);
          const mp4Variants = [];
          for (const v of node.video_info.variants) {
            if (!v || !v.url) continue;
            const ct = (v.content_type || '').toLowerCase();
            if (ct.includes('mpegurl') || v.url.toLowerCase().includes('.m3u8')) {
              reportManifest(v.url, null, 'hls');
            } else if (ct.includes('mp4') || v.url.toLowerCase().includes('.mp4')) {
              const resM = v.url.match(/\/(\d{3,4})x(\d{3,4})\//);
              const h = resM ? parseInt(resM[2], 10) : 0;
              mp4Variants.push({
                url: v.url,
                height: h,
                bitrate: v.bitrate || 0,
                label: h > 0 ? (h + 'p (MP4)') : 'MP4'
              });
            }
          }
          mp4Variants.sort((a, b) => (b.height * 1e7 + b.bitrate) - (a.height * 1e7 + a.bitrate));
          if (mp4Variants.length > 0 && !_msTwitterReported.has(mp4Variants[0].url)) {
            _msTwitterReported.add(mp4Variants[0].url);
            const cleanCaption = nextText.replace(/https?:\/\/t\.co\/\S+/g, '').replace(/\s+/g, ' ').trim();
            const title = (nextUser && cleanCaption) ? (nextUser + ' - ' + cleanCaption.slice(0, 70)) : (nextUser || cleanCaption || document.title || 'X Video');
            emitMs({
              type: 'MS_DOM_MEDIA',
              url: mp4Variants[0].url,
              title,
              poster: nextPoster,
              duration: durSec,
              variants: mp4Variants
            });
          }
        }

        if (Array.isArray(node)) {
          for (const item of node) {
            if (item && typeof item === 'object') stack.push({ obj: item, user: nextUser, text: nextText, poster: nextPoster });
          }
        } else {
          for (const k of Object.keys(node)) {
            const child = node[k];
            if (child && typeof child === 'object') stack.push({ obj: child, user: nextUser, text: nextText, poster: nextPoster });
          }
        }
      }
    } catch (_) {}
  }

  const _MS_AD_CSS = [
    'ins.adsbygoogle, .adsbygoogle, amp-ad, amp-sticky-ad',
    '[id^="google_ads_iframe"], [id^="div-gpt-ad"]',
    '[id*="taboola" i], .trc_rbox, .taboola-widget',
    '[id*="outbrain" i], .OUTBRAIN',
    '[class*="ad-banner"], [class*="ad_banner"], [id*="ad-banner"], [id*="ad_banner"]',
    '[class*="popup-ad"], [class*="popunder"], .mgid-widget',
    'iframe[src*="doubleclick.net"], iframe[src*="googlesyndication.com"], iframe[src*="exoclick"], iframe[src*="adsterra"]',
    'ytd-ad-slot-renderer, ytd-in-feed-ad-layout-renderer, ytd-banner-promo-renderer, ytd-promoted-sparkles-web-renderer',
    'ytd-promoted-video-renderer, ytd-display-ad-renderer, ytd-companion-slot-renderer, ytd-statement-banner-renderer',
    'ytm-promoted-sparkles-web-renderer, ytm-companion-slot-renderer, ytm-ad-slot-renderer, ad-slot-renderer',
    '#masthead-ad, #player-ads, .ytd-mealbar-promo-renderer, .ytp-ad-overlay-container, .ytp-ad-text-overlay'
  ].join(', ') + ' { display: none !important; visibility: hidden !important; height: 0 !important; min-height: 0 !important; pointer-events: none !important; }';

  window.__msApplyCosmeticAdBlock = function () {
    try {
      const existing = document.getElementById('__msAdBlockStyle');
      if (window.__msAdBlockEnabled === false) {
        if (existing) existing.remove();
        return;
      }
      if (!existing && (document.head || document.documentElement)) {
        const st = document.createElement('style');
        st.id = '__msAdBlockStyle';
        st.textContent = _MS_AD_CSS;
        (document.head || document.documentElement).appendChild(st);
      }
    } catch (_) {}
  };

  const _MS_POPUP_REGEX = /(doubleclick\.net|googlesyndication\.com|googleadservices\.com|popads\.net|popcash\.net|propellerads|onclickads|adsterra|exoclick|juicyads|trafficjunky|admaven|hilltopads|taboola\.com|outbrain\.com|mgid\.com|revcontent\.com|yandex\.ru\/ads|\/popunder|\/popup\b)/i;
  try {
    const _origWindowOpen = window.open;
    window.open = function (u) {
      try {
        const su = u ? String(u) : '';
        if (window.__msAdBlockEnabled !== false && (!su || su === 'about:blank' || _MS_POPUP_REGEX.test(su))) {
          emitMs({ type: 'MS_BLOCKED_AD' });
          return null;
        }
      } catch (_) {}
      return _origWindowOpen ? _origWindowOpen.apply(this, arguments) : null;
    };
  } catch (_) {}

  try {
    document.addEventListener('click', (ev) => {
      if (window.__msAdBlockEnabled === false) return;
      const a = ev.target && ev.target.closest ? ev.target.closest('a[href]') : null;
      if (!a) return;
      const href = a.getAttribute('href') || '';
      if ((a.target === '_blank' || href.startsWith('http')) && _MS_POPUP_REGEX.test(href)) {
        ev.preventDefault();
        ev.stopPropagation();
        emitMs({ type: 'MS_BLOCKED_AD' });
      }
    }, true);
  } catch (_) {}



  // Guard against multiple executions in same frame
  if (window.__mediaSniffInjectLoaded) return;
  window.__mediaSniffInjectLoaded = true;

  // ─── Universal Manifest Reporter ────────────────────────────────────
  const reportedManifests = new Map(); // url -> boolean (hasContent)

  function reportManifest(url, content, manifestType) {
    if (!url || typeof url !== 'string') return;
    url = url.replace(/\\u0026/gi, '&').replace(/\\\//g, '/').replace(/\\+$/, '');
    try {
      url = new URL(url, document.baseURI).href;
    } catch (_) {}

    const alreadyHasContent = reportedManifests.get(url);
    if (alreadyHasContent && !content) return;
    if (content) {
      reportedManifests.set(url, true);
    } else if (!reportedManifests.has(url)) {
      reportedManifests.set(url, false);
    } else {
      return;
    }

    emitMs({
      type: 'MS_MANIFEST_DETECTED',
      url,
      content: content || null,
      manifestType: manifestType || 'hls'
    }, '*');
  }

  // ─── Google Video URL Sniffer ─────────────────────────────────────────
  const reportedGoogleVideo = new Set();
  function checkGoogleVideoUrl(url) {
    if (!url || typeof url !== 'string' || !url.includes('googlevideo.com/videoplayback')) return;
    if (reportedGoogleVideo.has(url)) return;
    reportedGoogleVideo.add(url);
    try {
      emitMs({ type: 'MS_GOOGLEVIDEO_URL', url }, '*');
    } catch (_) {}
  }

  // ─── Performance API Resource Timing Sniffer ─────────────────────────
  function scanPerformanceEntries() {
    try {
      if (typeof performance === 'undefined' || !performance.getEntriesByType) return;
      const entries = performance.getEntriesByType('resource');
      for (const entry of entries) {
        const name = entry.name;
        if (!name || typeof name !== 'string') continue;
        const nameLower = name.toLowerCase();
        if (nameLower.includes('.m3u8')) {
          reportManifest(name, null, 'hls');
        } else if (nameLower.includes('.mpd')) {
          reportManifest(name, null, 'dash');
        } else if (nameLower.includes('master.json') || (name.includes('vimeocdn.com') && name.includes('master.json'))) {
          reportManifest(name, null, 'hls');
        } else if (name.includes('googlevideo.com/videoplayback')) {
          checkGoogleVideoUrl(name);
        }
      }
    } catch (_) {}
  }

  try {
    if (typeof PerformanceObserver !== 'undefined') {
      const po = new PerformanceObserver((list) => {
        try {
          for (const entry of list.getEntries()) {
            const name = entry.name;
            if (!name || typeof name !== 'string') continue;
            const nameLower = name.toLowerCase();
            if (nameLower.includes('.m3u8')) {
              reportManifest(name, null, 'hls');
            } else if (nameLower.includes('.mpd')) {
              reportManifest(name, null, 'dash');
            } else if (nameLower.includes('master.json') || (name.includes('vimeocdn.com') && name.includes('master.json'))) {
              reportManifest(name, null, 'hls');
            } else if (name.includes('googlevideo.com/videoplayback')) {
              checkGoogleVideoUrl(name);
            }
          }
        } catch (_) {}
      });
      po.observe({ entryTypes: ['resource'] });
    }
  } catch (_) {}

  // ─── YouTube Detection ──────────────────────────────────────────────
  function getPlayerResponse(force = false) {
    try {
      const moviePlayer = document.getElementById('movie_player');
      let response = null;
      if (moviePlayer && typeof moviePlayer.getPlayerResponse === 'function') {
        response = moviePlayer.getPlayerResponse();
      }
      if (!response) {
        response = window.ytInitialPlayerResponse;
      }

      // Skip real active ad player responses (note: stripped playerAds=[] is truthy in JS, so check length/adPlacement)
      const hasActiveAds = Boolean(
        response?.adPlacement ||
        (Array.isArray(response?.adPlacements) && response.adPlacements.length > 0 && !response.videoDetails?.videoId) ||
        (Array.isArray(response?.playerAds) && response.playerAds.length > 0 && !response.videoDetails?.videoId) ||
        (Array.isArray(response?.adSlots) && response.adSlots.length > 0 && !response.videoDetails?.videoId)
      );
      if (response && hasActiveAds) {
        if (window.ytInitialPlayerResponse && !window.ytInitialPlayerResponse.adPlacement && window.ytInitialPlayerResponse.videoDetails?.videoId) {
          response = window.ytInitialPlayerResponse;
        } else {
          return;
        }
      }

      if (response && (response.streamingData || response.videoDetails?.videoId)) {
        const videoId = response.videoDetails?.videoId;
        if (!videoId) return;

        if (location.hostname.includes('youtube.com')) {
          let pageVideoId = null;
          try {
            pageVideoId = new URLSearchParams(location.search).get('v')
              || location.pathname.match(/\/(?:shorts|live)\/([a-zA-Z0-9_-]+)/)?.[1];
          } catch (_) {}
          if (pageVideoId && videoId !== pageVideoId) return;
        }

        let jsUrl = window.ytcfg && typeof window.ytcfg.get === 'function' ? window.ytcfg.get('PLAYER_JS_URL') : null;
        if (!jsUrl) {
          const scripts = Array.from(document.querySelectorAll('script'));
          for (const s of scripts) {
            const src = s.src || '';
            if (src.includes('/base.js') || src.includes('/player_ias') || src.includes('/s/player/')) {
              jsUrl = src;
              break;
            }
          }
        }
        if (jsUrl && jsUrl.startsWith('//')) jsUrl = 'https:' + jsUrl;
        else if (jsUrl && jsUrl.startsWith('/')) jsUrl = 'https://www.youtube.com' + jsUrl;

        const visitorData = (window.ytcfg && typeof window.ytcfg.get === 'function' && window.ytcfg.get('VISITOR_DATA'))
          || window.ytcfg?.data_?.VISITOR_DATA
          || null;

        if (!force && videoId && window._lastSentYtVideoId === videoId) return;
        window._lastSentYtVideoId = videoId;

        emitMs({ type: 'MS_YT_RESPONSE', data: response, jsUrl, visitorData }, '*');
      }
    } catch (e) { /* ignore */ }
  }

  // ─── Vimeo Detection ────────────────────────────────────────────────
  function getVimeoConfig() {
    try {
      const config = window.playerConfig || (window.__vimeo && window.__vimeo.config) || (window.vimeo && window.vimeo.config);
      if (config && (config.request?.files || config.files || config.video)) {
        const vimeoId = config.video?.id;
        if (vimeoId && window._lastSentVimeoId === vimeoId) return;
        window._lastSentVimeoId = vimeoId;
        emitMs({ type: 'MS_VIMEO_RESPONSE', data: config }, '*');
        return;
      }
      const scripts = document.querySelectorAll('script');
      for (const s of scripts) {
        const text = s.textContent || '';
        if (text.includes('playerConfig') || (text.includes('"files"') && text.includes('"hls"'))) {
          const m = text.match(/window\.playerConfig\s*=\s*(\{[\s\S]+?\});\s*(?:var\s|window|<|\n)/)
            || text.match(/var\s+config\s*=\s*(\{[\s\S]+?\});/)
            || text.match(/vimeo\.config\s*=\s*(\{[\s\S]+?\});/);
          if (m) {
            try {
              const parsed = JSON.parse(m[1]);
              if (parsed && (parsed.request?.files || parsed.files || parsed.video)) {
                const parsedVimeoId = parsed.video?.id;
                if (parsedVimeoId && window._lastSentVimeoId === parsedVimeoId) return;
                window._lastSentVimeoId = parsedVimeoId;
                emitMs({ type: 'MS_VIMEO_RESPONSE', data: parsed }, '*');
                return;
              }
            } catch (_) {}
          }
        }
      }
    } catch (e) { /* ignore */ }
  }

  // ─── Instagram Detection ────────────────────────────────────────────
  const reportedIgMediaIds = new Set();

  function findInstagramMediaNodes(root, results = [], seenIds = new Set()) {
    if (!root || typeof root !== 'object') return results;

    const hasVideoVersions = Array.isArray(root.video_versions) && root.video_versions.length > 0;
    const hasDashManifest = typeof root.video_dash_manifest === 'string' && root.video_dash_manifest.includes('<MPD');
    const hasVideoUrl = (typeof root.video_url === 'string' && root.video_url.startsWith('http')) || (typeof root.playable_url === 'string' && root.playable_url.startsWith('http')) || (typeof root.playable_url_quality_hd === 'string' && root.playable_url_quality_hd.startsWith('http'));

    if (hasVideoVersions || hasDashManifest || hasVideoUrl) {
      const id = root.code || root.shortcode || root.id || root.pk || (hasVideoVersions ? root.video_versions[0].url : root.video_url);
      const strId = String(id || '');
      if (!strId || !seenIds.has(strId)) {
        if (strId) seenIds.add(strId);
        results.push(root);
      }
    }

    if (Array.isArray(root)) {
      for (const item of root) {
        findInstagramMediaNodes(item, results, seenIds);
      }
    } else {
      for (const key of Object.keys(root)) {
        if (typeof root[key] === 'object' && root[key] !== null) {
          findInstagramMediaNodes(root[key], results, seenIds);
        }
      }
    }
    return results;
  }

  function parseInstagramDash(dashXml) {
    const dashVariants = [];
    const dashAudio = [];
    if (!dashXml || typeof dashXml !== 'string') return { dashVariants, dashAudio };

    // 1. Try DOMParser if available
    if (typeof DOMParser !== 'undefined') {
      try {
        const parser = new DOMParser();
        const doc = parser.parseFromString(dashXml, 'application/xml');
        const adaptSets = Array.from(doc.querySelectorAll('AdaptationSet'));
        for (const as of adaptSets) {
          const mime = as.getAttribute('mimeType') || '';
          const contentType = as.getAttribute('contentType') || (mime.includes('video') ? 'video' : mime.includes('audio') ? 'audio' : '');
          const isVideo = contentType === 'video' || mime.includes('video');
          const isAudio = contentType === 'audio' || mime.includes('audio');

          const reps = Array.from(as.querySelectorAll('Representation'));
          for (const rep of reps) {
            const width = parseInt(rep.getAttribute('width')) || 0;
            const height = parseInt(rep.getAttribute('height')) || 0;
            const bandwidth = parseInt(rep.getAttribute('bandwidth')) || 0;
            const codecs = rep.getAttribute('codecs') || '';
            const baseUrlEl = rep.querySelector('BaseURL');
            let rawUrl = baseUrlEl ? baseUrlEl.textContent.trim() : '';
            if (!rawUrl) continue;
            const cleanUrl = rawUrl
              .replace(/([?&])(?:bytestart|byteend)=[^&#]*/g, (m, p) => p === '?' ? '?' : '')
              .replace(/\?&/, '?').replace(/\?(?=#|$)/, '');

            if (isVideo) {
              dashVariants.push({
                url: cleanUrl,
                width,
                height,
                bandwidth,
                codecs,
                label: height ? `${height}p` : 'DASH Video',
                isDash: true
              });
            } else if (isAudio) {
              dashAudio.push({
                url: cleanUrl,
                bandwidth,
                codecs,
                label: 'Default Audio',
                isDash: true
              });
            }
          }
        }
        if (dashVariants.length > 0 || dashAudio.length > 0) {
          return { dashVariants, dashAudio };
        }
      } catch (_) {}
    }

    // 2. Regex fallback parser
    try {
      const repRegex = /<Representation\b([^>]*)>([\s\S]*?)<\/Representation>/gi;
      let match;
      while ((match = repRegex.exec(dashXml)) !== null) {
        const attrs = match[1];
        const body = match[2];

        const mimeMatch = attrs.match(/mimeType="([^"]+)"/i);
        const mime = mimeMatch ? mimeMatch[1] : '';
        const widthMatch = attrs.match(/width="(\d+)"/i);
        const width = widthMatch ? parseInt(widthMatch[1]) : 0;
        const heightMatch = attrs.match(/height="(\d+)"/i);
        const height = heightMatch ? parseInt(heightMatch[1]) : 0;
        const bwMatch = attrs.match(/bandwidth="(\d+)"/i);
        const bandwidth = bwMatch ? parseInt(bwMatch[1]) : 0;
        const codecsMatch = attrs.match(/codecs="([^"]+)"/i);
        const codecs = codecsMatch ? codecsMatch[1] : '';

        const baseMatch = body.match(/<BaseURL>([^<]+)<\/BaseURL>/i);
        if (!baseMatch) continue;
        let cleanUrl = baseMatch[1].trim()
          .replace(/&amp;/g, '&')
          .replace(/([?&])(?:bytestart|byteend)=[^&#]*/g, (m, p) => p === '?' ? '?' : '')
          .replace(/\?&/, '?').replace(/\?(?=#|$)/, '');

        if (mime.includes('video') || width > 0 || height > 0) {
          dashVariants.push({
            url: cleanUrl,
            width,
            height,
            bandwidth,
            codecs,
            label: height ? `${height}p` : 'DASH Video',
            isDash: true
          });
        } else if (mime.includes('audio')) {
          dashAudio.push({
            url: cleanUrl,
            bandwidth,
            codecs,
            label: 'Default Audio',
            isDash: true
          });
        }
      }
    } catch (_) {}

    return { dashVariants, dashAudio };
  }

  function formatInstagramItem(node) {
    const shortcode = node.code || node.shortcode || (node.pk ? String(node.pk) : null);
    const user = node.user || node.owner || {};
    const username = user.username || '';
    const fullName = user.full_name || '';
    const caption = node.caption?.text || node.edge_media_to_caption?.edges?.[0]?.node?.text || node.title || '';
    const duration = node.video_duration || 0;

    const thumbCandidates = node.image_versions2?.candidates || [];
    const thumbnail = thumbCandidates[0]?.url || node.display_url || node.thumbnail_src || user.profile_pic_url || null;

    let videoVersions = [];
    if (Array.isArray(node.video_versions)) {
      videoVersions = node.video_versions.map(v => ({
        url: v.url,
        width: v.width || 0,
        height: v.height || 0,
        label: v.height ? `${v.height}p` : 'HD Video',
        isDirect: true
      })).filter(v => v.url);
    } else if (node.playable_url_quality_hd || node.playable_url || node.video_url) {
      if (node.playable_url_quality_hd) {
        videoVersions.push({
          url: node.playable_url_quality_hd,
          width: node.dimensions?.width || 1080,
          height: node.dimensions?.height || 1080,
          label: 'HD Video',
          isDirect: true
        });
      }
      const fallbackVu = node.video_url || node.playable_url;
      if (fallbackVu && fallbackVu !== node.playable_url_quality_hd) {
        videoVersions.push({
          url: fallbackVu,
          width: node.dimensions?.width || 0,
          height: node.dimensions?.height || 720,
          label: node.dimensions?.height ? `${node.dimensions.height}p` : 'SD Video',
          isDirect: true
        });
      }
    }

    // Sort descending by resolution (area, then height) so index 0 is always highest quality
    videoVersions.sort((a, b) => {
      const areaA = (a.width || 0) * (a.height || 0);
      const areaB = (b.width || 0) * (b.height || 0);
      if (areaB !== areaA) return areaB - areaA;
      return (b.height || 0) - (a.height || 0);
    });

    const dashManifest = node.video_dash_manifest || null;
    const { dashVariants, dashAudio } = parseInstagramDash(dashManifest);
    const pageUrl = shortcode ? `https://www.instagram.com/reel/${shortcode}/` : location.href;

    return {
      id: shortcode || String(Date.now()),
      shortcode,
      username,
      fullName,
      caption,
      duration,
      thumbnail,
      videoVersions,
      dashVariants,
      dashAudio,
      dashManifest,
      pageUrl
    };
  }

  const reportedIgMedia = new Map(); // key -> { height, formatCount }

  function reportInstagramMedia(items) {
    if (!items || items.length === 0) return;
    const newItems = items.filter(it => {
      const key = it.shortcode || it.id || it.videoVersions?.[0]?.url;
      if (!key) return false;
      const bestH = it.videoVersions?.[0]?.height || 0;
      const fmtCount = it.videoVersions?.length || 0;
      const prev = reportedIgMedia.get(key);
      if (prev && prev.height >= bestH && prev.formatCount >= fmtCount) {
        return false;
      }
      reportedIgMedia.set(key, { height: bestH, formatCount: fmtCount });
      return true;
    });
    if (newItems.length > 0) {
      emitMs({ type: 'MS_INSTAGRAM_RESPONSE', data: newItems }, '*');
    }
  }

  function extractBalancedJson(text, startIndex, openChar = '{', closeChar = '}') {
    let depth = 0;
    let inString = false;
    let escape = false;
    let start = -1;
    for (let i = startIndex; i < text.length; i++) {
      const ch = text[i];
      if (escape) {
        escape = false;
        continue;
      }
      if (ch === '\\' && inString) {
        escape = true;
        continue;
      }
      if (ch === '"') {
        inString = !inString;
        continue;
      }
      if (!inString) {
        if (ch === openChar) {
          if (depth === 0) start = i;
          depth++;
        } else if (ch === closeChar) {
          depth--;
          if (depth === 0 && start !== -1) {
            return text.slice(start, i + 1);
          }
        }
      }
    }
    return null;
  }

  function scanInstagramScripts() {
    if (!location.hostname.includes('instagram.com')) return;
    try {
      if (window.__additionalData) {
        for (const k of Object.keys(window.__additionalData)) {
          const nodes = findInstagramMediaNodes(window.__additionalData[k]);
          if (nodes.length > 0) reportInstagramMedia(nodes.map(formatInstagramItem));
        }
      }
      if (window._sharedData) {
        const nodes = findInstagramMediaNodes(window._sharedData);
        if (nodes.length > 0) reportInstagramMedia(nodes.map(formatInstagramItem));
      }

      const scripts = document.querySelectorAll('script');
      for (const s of scripts) {
        const text = s.textContent;
        if (!text || text.length > 3000000) continue;
        if (_msTextHasInstagramMedia(text)) {
          // 1. Try direct JSON.parse if script is pure JSON
          try {
            const data = JSON.parse(text);
            const nodes = findInstagramMediaNodes(data);
            if (nodes.length > 0) {
              reportInstagramMedia(nodes.map(formatInstagramItem));
              continue;
            }
          } catch (_) {}

          // 2. Extract balanced JSON objects (e.g. xdt_shortcode_media, xdt_api__v1__media, items)
          const objMarkers = ['"xdt_shortcode_media"', '"xdt_api__v1__media__shortcode__web_info"', '"clips_items"', '"items"', '"media"'];
          for (const marker of objMarkers) {
            let idx = text.indexOf(marker);
            while (idx !== -1) {
              const openBrace = text.indexOf('{', idx + marker.length);
              if (openBrace !== -1 && openBrace - idx < 50) {
                const jsonStr = extractBalancedJson(text, openBrace, '{', '}');
                if (jsonStr) {
                  try {
                    const parsed = JSON.parse(jsonStr);
                    const nodes = findInstagramMediaNodes(parsed);
                    if (nodes.length > 0) {
                      reportInstagramMedia(nodes.map(formatInstagramItem));
                    }
                  } catch (_) {}
                }
              }
              idx = text.indexOf(marker, idx + marker.length);
            }
          }

          // 3. Fallback: Extract isolated video_versions array directly from JS text
          let vvIdx = text.indexOf('"video_versions"');
          while (vvIdx !== -1) {
            const openBracket = text.indexOf('[', vvIdx + 16);
            if (openBracket !== -1 && openBracket - vvIdx < 30) {
              const arrayStr = extractBalancedJson(text, openBracket, '[', ']');
              if (arrayStr) {
                try {
                  const versions = JSON.parse(arrayStr);
                  if (Array.isArray(versions) && versions.length > 0 && versions[0].url) {
                    const scMatch = location.pathname.match(/\/(?:reel|reels|p)\/([a-zA-Z0-9_-]+)/);
                    const shortcode = scMatch ? scMatch[1] : null;
                    const pseudoNode = {
                      shortcode,
                      code: shortcode,
                      video_versions: versions,
                      caption: { text: document.title || '' },
                      user: {}
                    };
                    reportInstagramMedia([formatInstagramItem(pseudoNode)]);
                  }
                } catch (_) {}
              }
            }
            vvIdx = text.indexOf('"video_versions"', vvIdx + 16);
          }
        }
      }
    } catch (_) {}
  }

  // ─── Hook window.fetch ──────────────────────────────────────────────
  try {
    const originalFetch = window.fetch;
    window.fetch = function (...args) {
      const url = typeof args[0] === 'string' ? args[0] : (args[0] instanceof URL ? args[0].href : args[0]?.url);
      if (url && typeof url === 'string') {
        const urlLower = url.toLowerCase();
        // Immediately report HLS/DASH requests without waiting for network completion
        if (urlLower.includes('.m3u8')) {
          reportManifest(url, null, 'hls');
        } else if (urlLower.includes('.mpd')) {
          reportManifest(url, null, 'dash');
        } else if (urlLower.includes('master.json') || (url.includes('vimeocdn.com') && url.includes('master.json'))) {
          reportManifest(url, null, 'hls');
        } else if (url.includes('googlevideo.com/videoplayback')) {
          checkGoogleVideoUrl(url);
        }
      }

      const result = originalFetch.apply(this, args);
      try {
        if (!url || typeof url !== 'string') return result;

        const urlLower = url.toLowerCase();

        // 1. YouTube player data + Brave-style ad stripping before player sees it
        if (url.includes('/youtubei/v1/player')) {
          return result.then(async (response) => {
            if (!response.ok) return response;
            try {
              const data = await response.clone().json();
              const hadAds = Boolean(window.__msAdBlockEnabled !== false && data && (data.adPlacements?.length || data.playerAds?.length || data.adSlots?.length || data.adBreakHeartbeatParams));
              if (window.__msAdBlockEnabled !== false && data) {
                _msStripYtAds(data);
              }
              if (data && data.streamingData && !data.adPlacement) {
                let pageVideoId = null;
                try {
                  pageVideoId = new URLSearchParams(location.search).get('v')
                    || location.pathname.match(/\/(?:shorts|live)\/([a-zA-Z0-9_-]+)/)?.[1];
                } catch (_) {}
                if (!pageVideoId || !data.videoDetails?.videoId || data.videoDetails.videoId === pageVideoId) {
                  let jsUrl = window.ytcfg && typeof window.ytcfg.get === 'function' ? window.ytcfg.get('PLAYER_JS_URL') : null;
                  if (jsUrl && jsUrl.startsWith('//')) jsUrl = 'https:' + jsUrl;
                  else if (jsUrl && jsUrl.startsWith('/')) jsUrl = 'https://www.youtube.com' + jsUrl;
                  const visitorData = (window.ytcfg && typeof window.ytcfg.get === 'function' && window.ytcfg.get('VISITOR_DATA'))
                    || window.ytcfg?.data_?.VISITOR_DATA
                    || null;
                  emitMs({ type: 'MS_YT_RESPONSE', data, jsUrl, visitorData }, '*');
                }
              }
              if (hadAds) {
                emitMs({ type: 'MS_BLOCKED_AD' });
                return new Response(JSON.stringify(data), {
                  status: response.status,
                  statusText: response.statusText,
                  headers: response.headers
                });
              }
            } catch (_) {}
            return response;
          }).catch(() => result);
        }

        // 1b. X / Twitter GraphQL & Tweet API video extraction
        if ((location.hostname.includes('x.com') || location.hostname.includes('twitter.com') || url.includes('/i/api/') || url.includes('syndication.twimg.com')) && !url.includes('.js') && !url.includes('.css')) {
          result.then(response => {
            if (response.ok) {
              response.clone().text().then(text => {
                if (text && text.includes('video_info') && text.includes('variants')) {
                  try { _msScanTwitterJson(JSON.parse(text)); } catch (_) {}
                }
              }).catch(() => {});
            }
          }).catch(() => {});
        }

        // 2. Vimeo player config
        if ((url.includes('player.vimeo.com/video/') || url.includes('/config')) && !url.includes('.js')) {
          result.then(response => {
            if (response.ok) {
              response.clone().json().then(data => {
                if (data && (data.request?.files || data.files || data.video)) {
                  emitMs({ type: 'MS_VIMEO_RESPONSE', data }, '*');
                }
              }).catch(() => {});
            }
          }).catch(() => {});
        }

        // 2b. Instagram GraphQL & API responses (handles NDJSON + for (;;); + video_url)
        if ((location.hostname.includes('instagram.com') || url.includes('/graphql') || url.includes('/api/v1/')) && !url.includes('.js') && !url.includes('.css')) {
          result.then(response => {
            if (response.ok) {
              response.clone().text().then(text => {
                if (_msTextHasInstagramMedia(text)) {
                  for (const data of _msParseInstagramPayloadText(text)) {
                    const nodes = findInstagramMediaNodes(data);
                    if (nodes.length > 0) {
                      reportInstagramMedia(nodes.map(formatInstagramItem));
                    }
                  }
                }
              }).catch(() => {});
            }
          }).catch(() => {});
        }

        // 3. Inspect response text for HLS / DASH manifests
        if (!/\.(ts|m4s|m4f|m4v|m4a|cmfv|cmfa|js|css|png|jpg|jpeg|gif|webp|woff|woff2|svg|ico)(\?|#|$)/i.test(url)) {
          result.then(response => {
            if (!response.ok) return;
            const ct = (response.headers.get('content-type') || '').toLowerCase();
            const cl = parseInt(response.headers.get('content-length') || '0');
            if (cl > 0 && cl > 2 * 1024 * 1024) { /* skip, too large */ }
            else if (ct.includes('mpegurl') || ct.includes('x-mpegurl') || urlLower.includes('.m3u8') || urlLower.includes('master.json')) {
              response.clone().text().then(content => {
                reportManifest(url, content, 'hls');
              }).catch(() => {});
            } else if (ct.includes('dash+xml') || urlLower.includes('.mpd')) {
              response.clone().text().then(content => {
                reportManifest(url, content.includes('<MPD') ? content : content, 'dash');
              }).catch(() => {});
            } else if ((ct.startsWith('video/') || ct.startsWith('audio/')) && !_msIsChunkUrl(url) && !url.includes('googlevideo.com')) {
              const isPartial = (response.status === 206 || Boolean(response.headers.get('content-range'))) && cl > 0 && cl < 500000;
              if (!isPartial && (cl === 0 || cl > 50000)) {
                const canonFetch = url.replace(/([?&])(?:bytestart|byteend|range|sq)=[^&#]*/gi, '').replace(/\?&/, '?').replace(/[?&]$/, '');
                if (!_msDomReportedUrls.has(canonFetch)) {
                  _msDomReportedUrls.add(canonFetch);
                  emitMs({ type: 'MS_DOM_MEDIA', url: canonFetch, title: document.title || '', isAudio: ct.startsWith('audio/') });
                }
              }
            } else if (ct.includes('text') || ct.includes('octet-stream') || ct === '') {
              response.clone().text().then(content => {
                if (content && content.startsWith('#EXTM3U')) {
                  reportManifest(url, content, 'hls');
                } else if (content && content.includes('<MPD') && content.includes('</MPD>')) {
                  reportManifest(url, content, 'dash');
                }
              }).catch(() => {});
            }
          }).catch(() => {});
        }
      } catch (e) { /* ignore */ }
      return result;
    };
  } catch (e) { /* ignore */ }

  // ─── Hook XMLHttpRequest ────────────────────────────────────────────
  try {
    const origOpen = XMLHttpRequest.prototype.open;
    const origSend = XMLHttpRequest.prototype.send;

    XMLHttpRequest.prototype.open = function (method, url, ...rest) {
      this._msUrl = typeof url === 'string' ? url : String(url);
      if (this._msUrl) {
        const uLower = this._msUrl.toLowerCase();
        if (uLower.includes('.m3u8')) {
          reportManifest(this._msUrl, null, 'hls');
        } else if (uLower.includes('.mpd')) {
          reportManifest(this._msUrl, null, 'dash');
        } else if (uLower.includes('master.json') || (this._msUrl.includes('vimeocdn.com') && this._msUrl.includes('master.json'))) {
          reportManifest(this._msUrl, null, 'hls');
        } else if (this._msUrl.includes('googlevideo.com/videoplayback')) {
          checkGoogleVideoUrl(this._msUrl);
        }
      }
      return origOpen.call(this, method, url, ...rest);
    };

    XMLHttpRequest.prototype.send = function (...args) {
      this.addEventListener('load', () => {
        try {
          const url = this._msUrl;
          if (!url) return;
          const urlLower = url.toLowerCase();

          // Safely read response text without throwing InvalidStateError on arraybuffer/blob
          let responseText = null;
          try {
            if (!this.responseType || this.responseType === 'text') {
              responseText = this.responseText;
            } else if (this.responseType === 'arraybuffer' && this.response) {
              const urlLower = this._msUrl?.toLowerCase() || '';
              if (urlLower.includes('.m3u8') || urlLower.includes('.mpd') || urlLower.includes('master.json') || urlLower.includes('player.vimeo.com') || urlLower.includes('/manifest')) {
                responseText = new TextDecoder('utf-8').decode(new Uint8Array(this.response, 0, Math.min(this.response.byteLength, 65536)));
              }
            }
          } catch (_) {}

          // Vimeo config
          if ((url.includes('player.vimeo.com/video/') || url.includes('/config')) && !url.includes('.js') && responseText) {
            try {
              const data = JSON.parse(responseText);
              if (data && (data.request?.files || data.files || data.video)) {
                emitMs({ type: 'MS_VIMEO_RESPONSE', data }, '*');
              }
            } catch (_) {}
          }

          // X / Twitter GraphQL & API responses
          if ((location.hostname.includes('x.com') || location.hostname.includes('twitter.com') || url.includes('/i/api/') || url.includes('syndication.twimg.com')) && responseText) {
            if (responseText.includes('video_info') && responseText.includes('variants')) {
              try { _msScanTwitterJson(JSON.parse(responseText)); } catch (_) {}
            }
          }

          // Instagram GraphQL / API responses (handles NDJSON + for (;;); + video_url)
          if ((location.hostname.includes('instagram.com') || url.includes('/graphql') || url.includes('/api/v1/')) && responseText) {
            if (_msTextHasInstagramMedia(responseText)) {
              for (const data of _msParseInstagramPayloadText(responseText)) {
                const nodes = findInstagramMediaNodes(data);
                if (nodes.length > 0) {
                  reportInstagramMedia(nodes.map(formatInstagramItem));
                }
              }
            }
          }

          // Vimeo / general master.json
          if (urlLower.includes('master.json') || (url.includes('vimeocdn.com') && url.includes('master.json'))) {
            reportManifest(url, responseText, 'hls');
          }

          // HLS .m3u8
          if (urlLower.includes('.m3u8') || (responseText && responseText.startsWith('#EXTM3U'))) {
            const content = (responseText && responseText.startsWith('#EXTM3U')) ? responseText : null;
            reportManifest(url, content, 'hls');
          } else if (urlLower.includes('.mpd') || (responseText && responseText.includes('<MPD'))) {
            reportManifest(url, responseText, 'dash');
          }
        } catch (_) {}
      });
      return origSend.apply(this, args);
    };
  } catch (_) {}

  // ─── Hook Hls.js (window.Hls) ───────────────────────────────────────
  function hookHls(hlsClass) {
    if (!hlsClass || !hlsClass.prototype || hlsClass.prototype._msHooked) return;
    hlsClass.prototype._msHooked = true;
    const origLoad = hlsClass.prototype.loadSource;
    hlsClass.prototype.loadSource = function (url) {
      if (url && typeof url === 'string') {
        reportManifest(url, null, 'hls');
      }
      return origLoad.apply(this, arguments);
    };

    const origOn = hlsClass.prototype.on;
    if (origOn) {
      hlsClass.prototype.on = function (event, handler) {
        if (event === 'hlsManifestLoaded' || event === 'hlsManifestParsed') {
          const wrapped = function (ev, data) {
            try {
              const manifestUrl = data?.networkDetails?.url || data?.url || this.url;
              const content = data?.content || null;
              if (manifestUrl) {
                reportManifest(manifestUrl, content, 'hls');
              }
            } catch (_) {}
            return handler.apply(this, arguments);
          };
          return origOn.call(this, event, wrapped);
        }
        return origOn.apply(this, arguments);
      };
    }
  }

  if (window.Hls) hookHls(window.Hls);
  let currentHls = window.Hls;
  try {
    Object.defineProperty(window, 'Hls', {
      configurable: true,
      enumerable: true,
      get() { return currentHls; },
      set(v) {
        currentHls = v;
        hookHls(v);
      }
    });
  } catch (_) {}

  // ─── Hook MediaSource & URL.createObjectURL ─────────────────────────
  try {
    const origCreateObjectURL = URL.createObjectURL;
    URL.createObjectURL = function (obj) {
      const res = origCreateObjectURL.apply(this, arguments);
      if (obj && (typeof MediaSource !== 'undefined' && obj instanceof MediaSource)) {
        setTimeout(scanPerformanceEntries, 200);
        setTimeout(scanPerformanceEntries, 1000);
        setTimeout(scanPerformanceEntries, 2500);
      }
      return res;
    };
  } catch (_) {}

  // ─── Hook HTMLMediaElement.src ──────────────────────────────────────
  try {
    const desc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
    if (desc && desc.set && !desc.set._msHooked) {
      const origSet = desc.set;
      const hookedSet = function (val) {
        if (val && typeof val === 'string') {
          const vLower = val.toLowerCase();
          if (vLower.includes('.m3u8')) {
            reportManifest(val, null, 'hls');
          } else if (vLower.includes('.mpd')) {
            reportManifest(val, null, 'dash');
          }
        }
        return origSet.call(this, val);
      };
      hookedSet._msHooked = true;
      Object.defineProperty(HTMLMediaElement.prototype, 'src', { ...desc, set: hookedSet });
    }
  } catch (_) {}

  const fetchedIgShortcodes = new Set();
  async function fetchInstagramReelData(shortcode) {
    if (!shortcode || fetchedIgShortcodes.has(shortcode)) return;
    fetchedIgShortcodes.add(shortcode);
    const csrfMatch = (document.cookie || '').match(/csrftoken=([^;]+)/);
    const csrf = csrfMatch ? csrfMatch[1] : '';
    try {
      const vars = JSON.stringify({ shortcode, child_comment_count: 3, fetch_comment_count: 40, parent_comment_count: 24, has_threaded_comments: true });
      const queryUrl = `https://www.instagram.com/graphql/query/?doc_id=8845758582119845&variables=${encodeURIComponent(vars)}`;
      const hdrs = { 'X-Requested-With': 'XMLHttpRequest', 'X-IG-App-ID': '936619743392459' };
      if (csrf) hdrs['X-CSRFToken'] = csrf;
      const resp = await fetch(queryUrl, { credentials: 'include', headers: hdrs });
      if (resp.ok) {
        const json = await resp.json();
        const nodes = findInstagramMediaNodes(json);
        if (nodes.length > 0) {
          reportInstagramMedia(nodes.map(formatInstagramItem));
          return;
        }
      }
    } catch (_) {}

    try {
      const fallbackUrl = `https://www.instagram.com/p/${shortcode}/?__a=1&__d=dis`;
      const resp2 = await fetch(fallbackUrl, { credentials: 'include', headers: { 'X-Requested-With': 'XMLHttpRequest', 'X-IG-App-ID': '936619743392459' } });
      if (resp2.ok) {
        const json2 = await resp2.json();
        const nodes2 = findInstagramMediaNodes(json2);
        if (nodes2.length > 0) {
          reportInstagramMedia(nodes2.map(formatInstagramItem));
          return;
        }
      }
    } catch (_) {}

    for (const embedPath of [`https://www.instagram.com/reel/${shortcode}/embed/`, `https://www.instagram.com/reel/${shortcode}/embed/captioned/`]) {
      try {
        const resp3 = await fetch(embedPath, { credentials: 'include' });
        if (resp3.ok) {
          const html = await resp3.text();
          if (_msTextHasInstagramMedia(html)) {
            const vvIdx = html.indexOf('"video_versions"');
            if (vvIdx !== -1) {
              const ob = html.indexOf('[', vvIdx + 16);
              if (ob !== -1 && ob - vvIdx < 30) {
                const arrStr = extractBalancedJson(html, ob, '[', ']');
                if (arrStr) {
                  try {
                    const versions = JSON.parse(arrStr);
                    if (Array.isArray(versions) && versions.length > 0 && versions[0].url) {
                      reportInstagramMedia([formatInstagramItem({
                        shortcode,
                        code: shortcode,
                        video_versions: versions,
                        caption: { text: document.title || '' },
                        user: {}
                      })]);
                      return;
                    }
                  } catch (_) {}
                }
              }
            }
          }
          const vuMatch = html.match(/"video_url"\s*:\s*"([^"]+)"/)
            || html.match(/"playable_url(?:_quality_hd)?"\s*:\s*"([^"]+)"/)
            || html.match(/<video[^>]+src=["']([^"']+)["']/i);
          if (vuMatch && vuMatch[1] && !vuMatch[1].startsWith('blob:')) {
            const decodedUrl = vuMatch[1].replace(/\\u0026/gi, '&').replace(/\\\//g, '/').replace(/&amp;/g, '&');
            if (decodedUrl.startsWith('http')) {
              reportInstagramMedia([{
                id: shortcode,
                shortcode,
                username: html.match(/"username"\s*:\s*"([^"]+)"/)?.[1] || '',
                caption: document.title || ('Instagram Reel ' + shortcode),
                thumbnail: html.match(/<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']/i)?.[1]?.replace(/&amp;/g, '&') || null,
                videoVersions: [{ url: decodedUrl, width: 0, height: 720, label: '720p', isDirect: true }],
                dashVariants: [],
                dashAudio: [],
                pageUrl: `https://www.instagram.com/reel/${shortcode}/`
              }]);
              return;
            }
          }
        }
      } catch (_) {}
    }
  }

  // ─── Page Messages & Scrapers ───────────────────────────────────────
  window.addEventListener('message', (event) => {
    if (event && event.data) {
      if (event.data.type === 'MS_REQUEST_YT_DATA') {
        getPlayerResponse(true);
      }
      if (event.data.type === 'MS_REQUEST_VIMEO_DATA') {
        getVimeoConfig();
      }
      if (event.data.type === 'MS_TRIGGER_INJECT_SCAN') {
        window._lastSentYtVideoId = null;
        runScrapers(event.data.shortcode, true);
      }
    }
  });

  function scanScriptsForManifests() {
    try {
      const scripts = document.querySelectorAll('script');
      for (const s of scripts) {
        const text = s.textContent || '';
        if (!text || text.length > 500000) continue;
        const m3u8Matches = text.matchAll(/https?:\/\/[^\s"'<>]+\.m3u8[^\s"'<>]*/gi);
        for (const m of m3u8Matches) {
          reportManifest(m[0].replace(/\\u0026/gi, '&').replace(/\\\//g, '/').replace(/\\+$/, ''), null, 'hls');
        }
        const mpdMatches = text.matchAll(/https?:\/\/[^\s"'<>]+\.mpd[^\s"'<>]*/gi);
        for (const m of mpdMatches) {
          reportManifest(m[0].replace(/\\u0026/gi, '&').replace(/\\\//g, '/').replace(/\\+$/, ''), null, 'dash');
        }
      }
    } catch (_) {}
  }

  let _lastInjectHref = location.href;
  function runScrapers(shortcodeHint, forceYt = false) {
    if (location.href !== _lastInjectHref) {
      _lastInjectHref = location.href;
      window._lastSentYtVideoId = null;
      _msDomReportedUrls.clear();
      _msEmbedReported.clear();
      if (location.hostname.includes('instagram.com')) {
        reportedIgMedia.clear();
        fetchedIgShortcodes.clear();
      }
      _msStartViewportLockObserver();
      if (_msIsTopWindow) {
        emitMs({ type: 'MS_SPA_NAVIGATED', url: location.href });
      }
      _msTwitterReported.clear();
      forceYt = true;
    }
    _msTickYouTubeAdSkip();
    _msEnsureVideoFitCss();
    _msCleanYouTubeAppUi();
    const isYtHost = location.hostname.includes('youtube.com');
    const ytAlreadyCaptured = isYtHost && Boolean(window._lastSentYtVideoId);
    if (window.__msSnifferEnabled !== false && (!ytAlreadyCaptured || forceYt)) {
      _msScanDomAndEmbeds();
      if (!isYtHost) scanScriptsForManifests();
    }
    if (_msIsTopWindow && (!ytAlreadyCaptured || forceYt)) {
      const _pgThumb = _msExtractPageThumbnail();
      if (_pgThumb) emitMs({ type: 'MS_PAGE_THUMBNAIL', pageThumbnail: _pgThumb });
      if (window.__msApplyCosmeticAdBlock) window.__msApplyCosmeticAdBlock();
      if (window.__msDesktopMode && window.__msFitDesktopViewport) window.__msFitDesktopViewport(true);
    }
    if (isYtHost) {
      getPlayerResponse(forceYt);
    }
    if (!isYtHost) getVimeoConfig();
    if (location.hostname.includes('instagram.com')) {
      scanInstagramScripts();
      const sc = shortcodeHint || location.pathname.match(/\/(?:reel|reels|p)\/([a-zA-Z0-9_-]+)/)?.[1];
      if (sc) {
        fetchInstagramReelData(sc);
      }
      _msScanInstagramDomAndMeta();
      setTimeout(_msScanInstagramDomAndMeta, 1000);
    }
  }

  window.__msTriggerScan = function (sc) {
    window._lastSentYtVideoId = null;
    _msDomReportedUrls.clear();
    _msEmbedReported.clear();
    reportedIgMedia.clear();
    fetchedIgShortcodes.clear();
    reportedManifests.clear();
    runScrapers(sc, true);
  };
  function _msAttachPlayerObserver() {
    try {
      const player = document.getElementById('movie_player');
      if (!player || player._msPlayerObserved) return;
      player._msPlayerObserved = true;
      const pObs = new MutationObserver(() => _msTickYouTubeAdSkip());
      pObs.observe(player, { attributes: true, attributeFilter: ['class'] });
    } catch (_) {}
  }

  let _msMutTimer = null;
  let _msAdCheckTimer = null;
  function _msStartObserver() {
    try {
      if (location.hostname.includes('youtube.com')) _msAttachPlayerObserver();
      const root = document.documentElement;
      if (!root || root._msObserved) return;
      root._msObserved = true;
      const _msObs = new MutationObserver((muts) => {
        const isYt = location.hostname.includes('youtube.com');
        if (isYt) {
          _msAttachPlayerObserver();
          if (!_msAdCheckTimer) {
            _msAdCheckTimer = setTimeout(() => {
              _msAdCheckTimer = null;
              _msTickYouTubeAdSkip();
            }, 350);
          }
        }
        if (window.__msSnifferEnabled === false || _msMutTimer) return;
        for (let i = 0; i < muts.length; i++) {
          const added = muts[i].addedNodes;
          for (let j = 0; j < added.length; j++) {
            const n = added[j];
            if (n.nodeType !== 1) continue;
            const tag = n.tagName;
            if (tag === 'VIDEO' || tag === 'AUDIO' || tag === 'IFRAME' || (!isYt && n.firstElementChild)) {
              _msMutTimer = setTimeout(() => {
                _msMutTimer = null;
                if (window.__msSnifferEnabled !== false) {
                  _msScanDomAndEmbeds();
                  if (location.hostname.includes('instagram.com')) _msScanInstagramDomAndMeta();
                }
              }, 1200);
              return;
            }
          }
        }
      });
      _msObs.observe(root, { childList: true, subtree: true });
    } catch (_) {}
  }
  if (document.documentElement) { _msStartObserver(); _msStartViewportLockObserver(); }
  setInterval(_msTickYouTubeAdSkip, 1200);
  document.addEventListener('DOMContentLoaded', () => { _msStartObserver(); _msStartViewportLockObserver(); _msEnsureVideoFitCss(); _msCleanYouTubeAppUi(); _msTickYouTubeAdSkip(); if (window.__msApplyCosmeticAdBlock) window.__msApplyCosmeticAdBlock(); if (window.__msDesktopMode && window.__msFitDesktopViewport) window.__msFitDesktopViewport(true); runScrapers(null, false); });
  try {
    const origPush = history.pushState;
    history.pushState = function () {
      const r = origPush.apply(this, arguments);
      setTimeout(() => runScrapers(null, false), 250);
      return r;
    };
    const origReplace = history.replaceState;
    history.replaceState = function () {
      const r = origReplace.apply(this, arguments);
      setTimeout(() => runScrapers(null, false), 250);
      return r;
    };
    window.addEventListener('popstate', () => setTimeout(() => runScrapers(null, false), 250));
  } catch (_) {}
  setTimeout(runScrapers, 500);
  setTimeout(runScrapers, 1800);
  setInterval(runScrapers, 8000);

  // Track <a download="..."> filenames so blob: / data: browser downloads keep the site's filename
  window.__msLastDownloadHint = null;
  window.__msConsumeDownloadFilename = function (targetUrl) {
    try {
      var hint = window.__msLastDownloadHint;
      if (hint && (Date.now() - hint.ts) < 15000) {
        if (!targetUrl || !hint.href || hint.href === targetUrl) {
          window.__msLastDownloadHint = null;
          return hint.filename || "";
        }
      }
      if (targetUrl) {
        var anchors = document.querySelectorAll('a[download]');
        for (var i = 0; i < anchors.length; i++) {
          if (anchors[i].href === targetUrl) {
            return anchors[i].getAttribute('download') || "";
          }
        }
      }
    } catch (_) {}
    return "";
  };
  document.addEventListener('click', function (ev) {
    try {
      var el = ev.target && ev.target.closest ? ev.target.closest('a[download]') : null;
      if (el) {
        var dlName = el.getAttribute('download');
        if (dlName) {
          window.__msLastDownloadHint = {
            href: el.href || "",
            filename: dlName.trim(),
            ts: Date.now()
          };
        }
      }
    } catch (_) {}
  }, true);

  // Instant YouTube SPA navigation update (avoid redundant 100KB bridge serializations for the same videoId)
  let _msYtNavTimer = null;
  for (const ytEvt of ['yt-navigate-start', 'yt-page-data-updated', 'yt-navigate-finish']) {
    document.addEventListener(ytEvt, () => {
      if (window.__msDesktopMode && window.__msFitDesktopViewport) {
        window.__msFitDesktopViewport(true);
      }
      if (_msYtNavTimer) clearTimeout(_msYtNavTimer);
      _msYtNavTimer = setTimeout(() => {
        _msYtNavTimer = null;
        getPlayerResponse(false);
        _msCleanYouTubeAppUi();
      }, 150);
    });
  }
})();
