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
  function _msCurrentYouTubeId() {
    try {
      const m = location.href.match(/(?:[?&]v=|\/shorts\/|\/live\/|\/embed\/)([a-zA-Z0-9_-]{11})/);
      if (m && m[1]) return m[1];
      const vd = window.ytInitialPlayerResponse?.videoDetails?.videoId;
      if (vd && /^[a-zA-Z0-9_-]{11}$/.test(vd)) return vd;
    } catch (_) {}
    return '';
  }
  function _msExtractPageThumbnail() {
    try {
      if (location.hostname.includes('youtube.com')) {
        const ytId = _msCurrentYouTubeId();
        if (ytId) return 'https://i.ytimg.com/vi/' + ytId + '/hqdefault.jpg';
      }
      if (_msCachedThumbHref === location.href && _msCachedThumbVal) {
        return _msCachedThumbVal;
      }
      let found = '';
      const videoPoster = document.querySelector('video[poster]');
      if (videoPoster?.poster && videoPoster.poster.startsWith('http')) found = videoPoster.poster;
      if (!found) {
        const ogImage = document.querySelector('meta[property="og:image"], meta[property="og:image:secure_url"]');
        if (ogImage?.content && ogImage.content.startsWith('http')) found = ogImage.content;
      }
      if (!found) {
        const twImage = document.querySelector('meta[name="twitter:image"]');
        if (twImage?.content && twImage.content.startsWith('http')) found = twImage.content;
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
      if (found) {
        _msCachedThumbHref = location.href;
        _msCachedThumbVal = found;
      }
      return found;
    } catch (_) {}
    return '';
  }

  window.__msSnifferEnabled = window.__msSnifferEnabled !== false;
  window.__msBackgroundPlayEnabled = window.__msBackgroundPlayEnabled !== false;

  const _msPageMediaHandlers = {};
  try {
    if (typeof MediaSession !== 'undefined' && MediaSession.prototype) {
      if (typeof MediaSession.prototype.setActionHandler === 'function') {
        const _origSetActionHandler = MediaSession.prototype.setActionHandler;
        MediaSession.prototype.setActionHandler = function (action, handler) {
          try {
            if (typeof handler === 'function') {
              _msPageMediaHandlers[action] = handler;
            } else if (handler === null) {
              delete _msPageMediaHandlers[action];
            }
          } catch (_) {}
          return _origSetActionHandler.apply(this, arguments);
        };
      }
      const _origMetaDesc = Object.getOwnPropertyDescriptor(MediaSession.prototype, 'metadata');
      if (_origMetaDesc && _origMetaDesc.set) {
        Object.defineProperty(MediaSession.prototype, 'metadata', {
          configurable: true,
          get() { return _origMetaDesc.get.call(this); },
          set(val) {
            const res = _origMetaDesc.set.call(this, val);
            setTimeout(() => { try { _msReportPlayState(false, true); } catch (_) {} }, 120);
            return res;
          }
        });
      }
    }
  } catch (_) {}

  function _msIsMusicSite() {
    const h = (location.hostname || '').toLowerCase();
    return h === 'music.youtube.com' || h.endsWith('.music.youtube.com') ||
      h === 'soundcloud.com' || h.endsWith('.soundcloud.com');
  }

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

  // YouTube & Media Background Playback optimization + Fullscreen rotation protection + Unmute + Touch guard
  let _msLastUserActionAt = 0;
  let _msFsTransitionUntil = 0;
  let _msFsWasPlaying = false;
  let _msWantAutoPlayNextUntil = 0;
  let _msSuppressPauseUntil = 0;
  let _msLastPlayingAt = 0;
  let _msUserExplicitlyMuted = false;
  let _msLastSentMetaKey = '';
  const _msYtHistoryStack = [];
  function _msRecordYouTubeHistory() {
    try {
      if (!location.hostname.includes('youtube.com')) return;
      if (!/\/(?:watch|shorts|live)\b/.test(location.pathname)) return;
      const cur = location.href;
      if (_msYtHistoryStack.length === 0 || _msYtHistoryStack[_msYtHistoryStack.length - 1] !== cur) {
        _msYtHistoryStack.push(cur);
        if (_msYtHistoryStack.length > 40) _msYtHistoryStack.shift();
      }
    } catch (_) {}
  }
  _msRecordYouTubeHistory();

  let _msOrigHiddenGetter = null;
  function _msKeepAliveNow() {
    return window.__msBackgroundPlayEnabled !== false ||
      Date.now() < _msFsTransitionUntil ||
      Date.now() < _msWantAutoPlayNextUntil;
  }
  try {
    const _markUserTouch = () => { _msLastUserActionAt = Date.now(); };
    for (const uevt of ['pointerdown', 'touchstart', 'mousedown', 'keydown']) {
      document.addEventListener(uevt, _markUserTouch, true);
    }
    const _docProto = Object.getPrototypeOf(document);
    const _origHiddenDesc = Object.getOwnPropertyDescriptor(_docProto, 'hidden') || Object.getOwnPropertyDescriptor(Document.prototype, 'hidden');
    const _origVisDesc = Object.getOwnPropertyDescriptor(_docProto, 'visibilityState') || Object.getOwnPropertyDescriptor(Document.prototype, 'visibilityState');
    _msOrigHiddenGetter = _origHiddenDesc?.get ? () => _origHiddenDesc.get.call(document) : null;
    const _origHasFocus = document.hasFocus ? document.hasFocus.bind(document) : null;
    Object.defineProperty(document, 'hidden', {
      configurable: true,
      get() {
        if (_msKeepAliveNow()) return false;
        return _origHiddenDesc && _origHiddenDesc.get ? _origHiddenDesc.get.call(document) : false;
      }
    });
    Object.defineProperty(document, 'visibilityState', {
      configurable: true,
      get() {
        if (_msKeepAliveNow()) return 'visible';
        return _origVisDesc && _origVisDesc.get ? _origVisDesc.get.call(document) : 'visible';
      }
    });
    Object.defineProperty(document, 'webkitHidden', {
      configurable: true,
      get() { return _msKeepAliveNow() ? false : document.hidden; }
    });
    Object.defineProperty(document, 'webkitVisibilityState', {
      configurable: true,
      get() { return _msKeepAliveNow() ? 'visible' : document.visibilityState; }
    });
    if (_origHasFocus) {
      document.hasFocus = function () {
        if (_msKeepAliveNow()) return true;
        return _origHasFocus();
      };
    }
    const _blockVis = (ev) => {
      if (_msKeepAliveNow()) {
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

  window.__msMarkFullscreenTransition = function () {
    try {
      const media = Array.from(document.querySelectorAll('video'));
      const anyPlaying = media.some((m) => !m.paused && !m.ended);
      if (anyPlaying || (Date.now() - _msLastPlayingAt < 2500) || _msLastPlayReport === true) {
        _msFsWasPlaying = true;
      }
      _msFsTransitionUntil = Date.now() + 3200;
      if (_msFsWasPlaying) {
        for (const ms of [100, 320, 650, 1100, 1700]) {
          setTimeout(() => {
            if (!_msFsWasPlaying || Date.now() > _msFsTransitionUntil) return;
            const target = Array.from(document.querySelectorAll('video')).find((m) => !m.ended && (m.readyState >= 1 || m.currentTime > 0));
            if (target && target.paused) {
              target.play().catch(() => {});
            }
          }, ms);
        }
      }
    } catch (_) {}
  };
  document.addEventListener('fullscreenchange', () => window.__msMarkFullscreenTransition(), true);
  document.addEventListener('webkitfullscreenchange', () => window.__msMarkFullscreenTransition(), true);

  function _msEnforceUnmuted(targetMedia) {
    try {
      if (!location.hostname.includes('youtube.com') || _msUserExplicitlyMuted || _msYtWasPlayingAd) return;
      const unmuteBtns = document.querySelectorAll(
        'button.ytp-unmute, .ytp-unmute, .ytm-unmute-button, ' +
        'button[aria-label*="Tap to unmute" i], button[aria-label*="Unmute" i]'
      );
      for (const btn of unmuteBtns) {
        if (btn && btn.offsetParent !== null && typeof btn.click === 'function') {
          btn.click();
        }
      }
      const list = targetMedia ? [targetMedia] : Array.from(document.querySelectorAll('video'));
      for (const v of list) {
        if (v && v.muted) {
          v.muted = false;
          if (v.volume === 0) v.volume = 1;
        }
      }
    } catch (_) {}
  }

  // Remove touch-to-play/pause on YouTube (both mobile & desktop) so pinch-zoom and changing options never pause playback
  try {
    let _msLastTouchEndAt = 0;
    let _msLastMultiTouchAt = 0;
    let _msTouchStartX = 0;
    let _msTouchStartY = 0;
    let _msTouchMoved = false;
    let _msControlsHideTimer = null;

    document.addEventListener('touchstart', (ev) => {
      try {
        if (ev.touches && ev.touches.length >= 2) {
          _msLastMultiTouchAt = Date.now();
          _msSuppressPauseUntil = Date.now() + 1000;
        }
        if (ev.touches && ev.touches.length === 1) {
          _msTouchStartX = ev.touches[0].clientX;
          _msTouchStartY = ev.touches[0].clientY;
          _msTouchMoved = false;
        }
      } catch (_) {}
    }, true);

    document.addEventListener('touchmove', (ev) => {
      try {
        if (ev.touches && ev.touches.length >= 2) {
          _msLastMultiTouchAt = Date.now();
          _msTouchMoved = true;
          _msSuppressPauseUntil = Date.now() + 1000;
        } else if (ev.touches && ev.touches.length === 1 && !_msTouchMoved) {
          const dx = ev.touches[0].clientX - _msTouchStartX;
          const dy = ev.touches[0].clientY - _msTouchStartY;
          if ((dx * dx + dy * dy) > 196) _msTouchMoved = true;
        }
      } catch (_) {}
    }, true);

    document.addEventListener('touchend', () => { _msLastTouchEndAt = Date.now(); }, true);

    document.addEventListener('click', (ev) => {
      try {
        if (!location.hostname.includes('youtube.com')) return;
        const t = ev.target;
        if (!t || !t.closest) return;

        // Track explicit Play/Pause and Mute button clicks
        const muteBtn = t.closest('.ytp-mute-button, button[aria-label*="Mute" i], button[aria-label*="Unmute" i], .ytp-unmute');
        if (muteBtn) {
          if (muteBtn.classList.contains('ytp-unmute') || /unmute/i.test(muteBtn.getAttribute('aria-label') || '')) {
            _msUserExplicitlyMuted = false;
          } else {
            setTimeout(() => {
              const vid = document.querySelector('video');
              _msUserExplicitlyMuted = Boolean(vid && vid.muted);
            }, 60);
          }
          return;
        }
        if (t.closest('.ytp-play-button, button[aria-label*="Pause" i], button[aria-label*="Play" i]')) {
          _msSuppressPauseUntil = 0;
          _msFsWasPlaying = false;
          return;
        }

        const isTouch = ev.pointerType === 'touch' || (Date.now() - _msLastTouchEndAt < 750);
        if (!isTouch) return;
        const player = t.closest('#movie_player, .html5-video-player, ytm-player');
        if (!player || player.classList.contains('unstarted-mode')) return;
        if (t.closest(
          'button, a, input, [role="button"], [role="slider"], [role="menuitem"], ' +
          '.ytp-chrome-bottom, .ytp-chrome-top, .ytp-settings-menu, .ytp-popup, .ytp-panel, ' +
          '.ytp-large-play-button, .ytp-cued-thumbnail-overlay, .ytp-pause-overlay, ' +
          '.ytp-ce-element, .ytp-cards-teaser, .ytp-endscreen-content, .ytp-autonav-endscreen-countdown-overlay, ' +
          '.ytp-ad-overlay-container, .ytp-ad-player-overlay, .ytp-ad-skip-button-container, ' +
          '.player-controls-content, .player-controls-top, .player-controls-bottom, ' +
          'ytm-bottom-sheet-renderer, tp-yt-paper-dialog'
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
        if (t.matches('video, .html5-video-container, .ytp-iv-video-content, .html5-video-player, .player-controls-background, ytm-player') ||
            t.closest('.html5-video-container, .ytp-iv-video-content, .player-controls-background')) {
          ev.stopPropagation();
          ev.stopImmediatePropagation();
          ev.preventDefault();
          _msSuppressPauseUntil = Date.now() + 750;

          // Do not even toggle controls if user was pinch-zooming or dragging
          if (_msTouchMoved || (Date.now() - _msLastMultiTouchAt < 900)) return;

          if (_msControlsHideTimer) { clearTimeout(_msControlsHideTimer); _msControlsHideTimer = null; }
          const vid = player.querySelector('video');
          if (window.__msDesktopMode) {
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
          } else {
            // Mobile YouTube: wake controls gently via mousemove without pausing playback
            try {
              const rect = player.getBoundingClientRect();
              player.dispatchEvent(new MouseEvent('mousemove', {
                bubbles: true,
                clientX: rect.left + rect.width * 0.5,
                clientY: rect.top + rect.height * 0.5
              }));
            } catch (_) {}
          }
        }
      } catch (_) {}
    }, true);

    // Block YouTube desktop right-click menu (Loop/Copy URL/Stats) & HTML5 drag ghost frame on long-press
    const _msBlockYtPlayerPopupOrDrag = (ev) => {
      try {
        if (!location.hostname.includes('youtube.com')) return;
        const t = ev.target;
        if (!t || !t.closest) return;
        if (t.closest('#movie_player, .html5-video-player, ytm-player, video, .html5-video-container, .ytp-iv-video-content, .ytp-contextmenu')) {
          ev.preventDefault();
          ev.stopPropagation();
          ev.stopImmediatePropagation();
          if (ev.type === 'contextmenu') {
            document.querySelectorAll('.ytp-contextmenu').forEach((el) => {
              try { el.remove(); } catch (_) {}
            });
          }
        }
      } catch (_) {}
    };
    document.addEventListener('contextmenu', _msBlockYtPlayerPopupOrDrag, true);
    document.addEventListener('dragstart', _msBlockYtPlayerPopupOrDrag, true);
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
          '.ytp-contextmenu {',
          '  display: none !important;',
          '  pointer-events: none !important;',
          '}',
          '#movie_player, #movie_player *, .html5-video-container, .ytp-iv-video-content {',
          '  -webkit-user-drag: none !important;',
          '  user-drag: none !important;',
          '  -webkit-touch-callout: none !important;',
          '  -webkit-user-select: none !important;',
          '  user-select: none !important;',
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
      _msEnforceUnmuted();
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
  let _msPausedByAppBackground = false;
  let _msAppBgTarget = null;
  window.__msMarkBgTransition = function () {
    _msSysTransitionUntil = Date.now() + 2800;
    try { if (typeof _msReportPlayState === 'function') _msReportPlayState(false, true); } catch (_) {}
  };

  window.__msPauseForAppBackground = function () {
    try {
      const target = Array.from(document.querySelectorAll('video, audio')).find((m) => !m.paused && !m.ended)
        || (_msLastPlayingTarget && document.contains(_msLastPlayingTarget) && !_msLastPlayingTarget.ended &&
            (_msLastPlayReport === true || (Date.now() - _msLastPlayingAt) < 4000) ? _msLastPlayingTarget : null);
      if (target) {
        _msPausedByAppBackground = true;
        _msAppBgTarget = target;
        _msLastPlayingTarget = target;
        if (!target.paused) target.pause();
      }
    } catch (_) {}
  };

  window.__msResumeFromAppBackground = function (forceResume) {
    try {
      const shouldResume = Boolean(forceResume) || _msPausedByAppBackground;
      if (!shouldResume) return;
      _msPausedByAppBackground = false;
      const resumeRequestedAt = Date.now();
      const target = (_msAppBgTarget && document.contains(_msAppBgTarget) ? _msAppBgTarget : null)
        || (_msLastPlayingTarget && document.contains(_msLastPlayingTarget) ? _msLastPlayingTarget : null)
        || Array.from(document.querySelectorAll('video, audio')).find((m) => m.readyState >= 1 && m.paused && !m.ended)
        || Array.from(document.querySelectorAll('video, audio')).find((m) => !m.ended);
      _msAppBgTarget = null;
      if (target && !target.ended) {
        _msLastPlayingTarget = target;
        _msEnforceUnmuted(target);
        if (target.paused) target.play().catch(() => {});
        for (const delay of [140, 420]) {
          setTimeout(() => {
            if (_msLastUserActionAt > resumeRequestedAt) return;
            if (!target.ended && target.paused && !document.hidden) {
              _msEnforceUnmuted(target);
              target.play().catch(() => {});
            }
            if (typeof _msReportPlayState === 'function') _msReportPlayState(false, true);
          }, delay);
        }
      }
    } catch (_) {}
  };

  window.__msPauseByUser = function () {
    try {
      _msLastUserActionAt = Date.now();
      _msPausedByAppBackground = false;
      _msAppBgTarget = null;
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
  let _msSuppressPauseReportUntil = 0;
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

  let _msLastMetaVid = '';
  let _msLastMetaForPrevVid = '';

  function _msExtractMediaMeta(target) {
    let title = '';
    let artist = '';
    let artworkUrl = '';
    try {
      const isMusic = _msIsMusicSite();
      const msMeta = (typeof navigator !== 'undefined' && navigator.mediaSession) ? navigator.mediaSession.metadata : null;
      const currentVid = location.href.match(/(?:[?&]v=|\/shorts\/|\/live\/)([a-zA-Z0-9_-]{11})/)?.[1] || '';
      const rawVd = window.ytInitialPlayerResponse?.videoDetails;
      const moviePlayer = document.getElementById('movie_player');
      const playerVd = (moviePlayer && typeof moviePlayer.getVideoData === 'function')
        ? (() => { try { return moviePlayer.getVideoData(); } catch (_) { return null; } })()
        : null;
      const ytVd = (playerVd && playerVd.title && (!currentVid || !playerVd.video_id || playerVd.video_id === currentVid))
        ? playerVd
        : ((rawVd && (!currentVid || rawVd.videoId === currentVid)) ? rawVd : null);

      const msTitleRaw = msMeta && msMeta.title ? String(msMeta.title).trim() : '';
      if (currentVid && _msLastMetaVid && _msLastMetaVid !== currentVid && msTitleRaw) {
        // Track changed; remember previous MediaSession title briefly so a stale value doesn't win over player data
        if (!_msLastMetaForPrevVid) _msLastMetaForPrevVid = _msLastSentMetaKey.split('|')[0] || '';
      }
      if (currentVid) _msLastMetaVid = currentVid;
      const msLooksStale = Boolean(_msLastMetaForPrevVid && msTitleRaw && msTitleRaw === _msLastMetaForPrevVid && ytVd?.title && ytVd.title !== msTitleRaw);

      if (isMusic) {
        // Prefer fresh player-bar / movie_player video data over stale playlist headers or lagging MediaSession
        const ytmTitleEl = document.querySelector(
          'ytmusic-player-bar .middle-controls .title, ytmusic-player-bar yt-formatted-string.title, ytmusic-player-page .song-title, #movie_player .ytp-title-link'
        );
        const ytmDomTitle = (ytmTitleEl?.textContent || '').trim();
        const headerTitle = (document.querySelector('ytmusic-detail-header-renderer h2, ytmusic-responsive-header-renderer h1.title')?.textContent || '').trim();

        if (ytVd?.title) {
          title = String(ytVd.title).trim();
        } else if (ytmDomTitle && ytmDomTitle !== headerTitle) {
          title = ytmDomTitle;
        } else if (msTitleRaw && !msLooksStale && msTitleRaw !== headerTitle) {
          title = msTitleRaw;
        } else if (ytmDomTitle) {
          title = ytmDomTitle;
        } else if (msTitleRaw) {
          title = msTitleRaw;
        }

        if (ytVd?.author) {
          artist = String(ytVd.author).trim();
        } else {
          const ytmArtist = document.querySelector('ytmusic-player-bar .middle-controls .byline a, ytmusic-player-bar .byline a, ytmusic-player-bar .byline')?.textContent;
          if (ytmArtist && ytmArtist.trim()) artist = ytmArtist.trim().split('•')[0].trim();
          if (!artist && msMeta?.artist) artist = String(msMeta.artist).trim();
        }

        if (msMeta && Array.isArray(msMeta.artwork) && msMeta.artwork.length > 0 && !msLooksStale) {
          const sortedArt = msMeta.artwork.slice().filter((a) => a && a.src && String(a.src).startsWith('http'));
          if (sortedArt.length > 0) artworkUrl = String(sortedArt[sortedArt.length - 1].src);
        }
        if (!artworkUrl) {
          const ytmImg = document.querySelector('ytmusic-player-bar img.image, ytmusic-player-bar .thumbnail-image-wrapper img')?.src;
          if (ytmImg && ytmImg.startsWith('http') && !ytmImg.startsWith('data:')) artworkUrl = ytmImg;
        }
      }

      if (!title && ytVd?.title) title = String(ytVd.title);
      if (!artist && ytVd?.author) artist = String(ytVd.author);
      if (!artworkUrl && currentVid) {
        artworkUrl = 'https://i.ytimg.com/vi/' + currentVid + '/hqdefault.jpg';
      } else if (!artworkUrl && (ytVd?.videoId || ytVd?.video_id)) {
        artworkUrl = 'https://i.ytimg.com/vi/' + (ytVd.videoId || ytVd.video_id) + '/hqdefault.jpg';
      }
      if (!title) {
        const domTitle = document.querySelector('h2.slim-video-information-title, ytm-slim-video-information-renderer h2, ytd-watch-metadata h1, #movie_player .ytp-title-link')?.textContent;
        const cleanDom = (domTitle || '').trim();
        const docTitle = (document.title || '').replace(/\s*-\s*YouTube(?:\s+Music)?$/i, '').trim();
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

  function _msCollectRoots(root, out, depth) {
    if (!root || depth > 5 || out.length > 60) return;
    out.push(root);
    try {
      const all = root.querySelectorAll('*');
      for (let i = 0; i < all.length && out.length <= 60; i++) {
        if (all[i].shadowRoot) _msCollectRoots(all[i].shadowRoot, out, depth + 1);
      }
    } catch (_) {}
  }

  function _msFindUsableControl(selectors, disallowAncestorSelector) {
    const roots = [];
    _msCollectRoots(document, roots, 0);
    for (const sel of selectors) {
      for (const root of roots) {
        try {
          const nodes = root.querySelectorAll(sel);
          for (const rawEl of nodes) {
            if (disallowAncestorSelector && rawEl.closest?.(disallowAncestorSelector)) continue;
            const el = rawEl.querySelector?.('button, [role="button"]') || rawEl;
            if (!el || el.disabled || el.hasAttribute('disabled') || el.getAttribute('aria-disabled') === 'true') continue;
            if (disallowAncestorSelector && el.closest?.(disallowAncestorSelector)) continue;
            if (el.tagName === 'A' && !el.getAttribute('href')) continue;
            const rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
            if (rect && (rect.width <= 0 || rect.height <= 0)) continue;
            return el;
          }
        } catch (_) {}
      }
    }
    return null;
  }

  function _msTriggerYtmQueueStep(delta) {
    try {
      const items = Array.from(document.querySelectorAll('ytmusic-player-queue-item'));
      if (!items.length) return false;
      let curIdx = items.findIndex((it) =>
        it.hasAttribute('selected') ||
        it.getAttribute('play-button-state') === 'playing' ||
        it.getAttribute('play-button-state') === 'paused'
      );
      if (curIdx < 0) curIdx = 0;
      const targetIdx = curIdx + delta;
      if (targetIdx < 0 || targetIdx >= items.length) return false;
      const targetItem = items[targetIdx];
      const clickTarget = targetItem.querySelector('ytmusic-play-button-renderer, .thumbnail-overlay, a[href*="/watch"], .song-title') || targetItem;
      clickTarget.click();
      return true;
    } catch (_) {
      return false;
    }
  }

  function _msPickNextYouTubeLink() {
    const curVid = _msCurrentYouTubeId();
    const selectors = [
      '#movie_player a.ytp-next-button[href*="/watch"]',
      '#secondary yt-lockup-view-model a[href*="/watch?v="]',
      '#secondary ytd-compact-video-renderer a#thumbnail[href*="/watch?v="]',
      '#secondary ytd-playlist-panel-video-renderer a[href*="/watch?v="]',
      'ytd-watch-next-secondary-results-renderer a[href*="/watch?v="]',
      '#related a[href*="/watch?v="]',
      'ytm-autonav-bar a[href*="/watch"]',
      'ytm-video-with-context-renderer a[href*="/watch?v="]',
      'ytm-compact-video-renderer a[href*="/watch?v="]',
      'ytm-playlist-panel-video-renderer a[href*="/watch?v="]',
      'a[href*="/watch?v="]'
    ];
    for (const sel of selectors) {
      const links = document.querySelectorAll(sel);
      for (const a of links) {
        if (!a || !a.href) continue;
        const vid = a.href.match(/[?&]v=([a-zA-Z0-9_-]{11})/)?.[1] || '';
        if (vid && vid !== curVid) return a;
      }
    }
    return null;
  }

  window.__msNextMedia = function () {
    try {
      _msWantAutoPlayNextUntil = Date.now() + 9000;
      _msSysTransitionUntil = Date.now() + 9000;
      _msSuppressPauseReportUntil = Date.now() + 2500;
      _msLastUserActionAt = 0;

      const hostLower = (location.hostname || '').toLowerCase();
      const isYtMusic = hostLower === 'music.youtube.com' || hostLower.endsWith('.music.youtube.com');
      const curTarget = (_msLastPlayingTarget && document.contains(_msLastPlayingTarget) ? _msLastPlayingTarget : null)
        || Array.from(document.querySelectorAll('video, audio')).find((m) => !m.paused);

      if (isYtMusic) {
        const ignoreYtmCarousels = 'ytmusic-carousel-shelf-renderer, #previous-items-button, #next-items-button, .next-items-button, .previous-items-button';
        const ytmNextBtn = _msFindUsableControl([
          'ytmusic-player-bar .next-button',
          'ytmusic-player-page .next-button',
          '#player-page .next-button',
          'tp-yt-paper-icon-button.next-button',
          '.next-button',
          'ytmusic-player-bar button[aria-label="Next" i]',
          'ytmusic-player-page button[aria-label="Next" i]',
          '#player-page button[aria-label="Next" i]',
          'button[aria-label*="Next song" i]',
          'button[aria-label*="Next track" i]',
          '[role="button"][aria-label*="Next song" i]',
          '[role="button"][aria-label*="Next track" i]',
          'button[aria-label="Next" i]',
          '.ytp-next-button'
        ], ignoreYtmCarousels);
        if (ytmNextBtn) {
          ytmNextBtn.click();
          setTimeout(() => _msReportPlayState(false, true), 450);
          return;
        }
        if (typeof _msPageMediaHandlers.nexttrack === 'function') {
          _msPageMediaHandlers.nexttrack({ action: 'nexttrack' });
          setTimeout(() => _msReportPlayState(false, true), 450);
          return;
        }
        const ytmPlayer = document.getElementById('movie_player');
        if (ytmPlayer && typeof ytmPlayer.nextVideo === 'function') {
          ytmPlayer.nextVideo();
          setTimeout(() => _msReportPlayState(false, true), 450);
          return;
        }
        if (_msTriggerYtmQueueStep(1)) {
          setTimeout(() => _msReportPlayState(false, true), 450);
          return;
        }
        // Keyboard shortcut Shift+N on YT Music
        try {
          document.dispatchEvent(new KeyboardEvent('keydown', { key: 'N', code: 'KeyN', shiftKey: true, bubbles: true }));
        } catch (_) {}
        return;
      }

      // Immediately stop current video/audio on regular video sites so old track stops without waiting for next page load
      if (curTarget && !curTarget.paused) {
        try { curTarget.pause(); } catch (_) {}
      }

      if (hostLower.includes('youtube.com')) {
        const moviePlayer = document.getElementById('movie_player');
        if (moviePlayer && typeof moviePlayer.getPlaylist === 'function' &&
            typeof moviePlayer.nextVideo === 'function') {
          const pl = moviePlayer.getPlaylist();
          if (Array.isArray(pl) && pl.length > 1) {
            moviePlayer.nextVideo();
            return;
          }
        }
        const upNext = _msPickNextYouTubeLink();
        if (upNext) {
          const prevHref = location.href;
          const nextHref = upNext.href;
          upNext.click();
          setTimeout(() => {
            if (location.href === prevHref && nextHref && nextHref !== prevHref) {
              location.assign(nextHref);
            }
          }, 350);
          return;
        }
      }

      if (typeof _msPageMediaHandlers.nexttrack === 'function') {
        _msPageMediaHandlers.nexttrack({ action: 'nexttrack' });
        setTimeout(() => _msReportPlayState(false, true), 350);
        return;
      }

      const nextBtn = _msFindUsableControl([
        '#movie_player a.ytp-next-button[href]',
        'button[aria-label*="Next video" i]',
        'button[aria-label*="Next song" i]',
        'button[aria-label*="Next track" i]',
        '.ytp-next-button[href]',
        'a[aria-label*="Next video" i]'
      ]);
      if (nextBtn) {
        nextBtn.click();
        return;
      }
      if (curTarget) {
        curTarget.currentTime = Math.min(isFinite(curTarget.duration) ? curTarget.duration : curTarget.currentTime + 15, curTarget.currentTime + 15);
        setTimeout(() => _msReportPlayState(false, true), 60);
      }
    } catch (_) {}
  };

  window.__msPrevMedia = function () {
    try {
      _msWantAutoPlayNextUntil = Date.now() + 9000;
      _msSysTransitionUntil = Date.now() + 9000;
      _msSuppressPauseReportUntil = Date.now() + 2500;
      _msLastUserActionAt = 0;

      const hostLower = (location.hostname || '').toLowerCase();
      const isYtMusic = hostLower === 'music.youtube.com' || hostLower.endsWith('.music.youtube.com');
      const target = (_msLastPlayingTarget && document.contains(_msLastPlayingTarget) ? _msLastPlayingTarget : null)
        || Array.from(document.querySelectorAll('video, audio')).find((m) => m.readyState >= 1);

      if (isYtMusic) {
        const ignoreYtmCarousels = 'ytmusic-carousel-shelf-renderer, #previous-items-button, #next-items-button, .next-items-button, .previous-items-button';
        const ytmPrevBtn = _msFindUsableControl([
          'ytmusic-player-bar .previous-button',
          'ytmusic-player-page .previous-button',
          '#player-page .previous-button',
          'tp-yt-paper-icon-button.previous-button',
          '.previous-button',
          'ytmusic-player-bar button[aria-label="Previous" i]',
          'ytmusic-player-page button[aria-label="Previous" i]',
          '#player-page button[aria-label="Previous" i]',
          'button[aria-label*="Previous song" i]',
          'button[aria-label*="Previous track" i]',
          '[role="button"][aria-label*="Previous song" i]',
          '[role="button"][aria-label*="Previous track" i]',
          'button[aria-label="Previous" i]',
          '.ytp-prev-button'
        ], ignoreYtmCarousels);
        if (ytmPrevBtn) {
          ytmPrevBtn.click();
          setTimeout(() => _msReportPlayState(false, true), 450);
          return;
        }
        if (typeof _msPageMediaHandlers.previoustrack === 'function') {
          _msPageMediaHandlers.previoustrack({ action: 'previoustrack' });
          setTimeout(() => _msReportPlayState(false, true), 450);
          return;
        }
        const ytmPlayer = document.getElementById('movie_player');
        if (ytmPlayer && typeof ytmPlayer.previousVideo === 'function') {
          ytmPlayer.previousVideo();
          setTimeout(() => _msReportPlayState(false, true), 450);
          return;
        }
        if (_msTriggerYtmQueueStep(-1)) {
          setTimeout(() => _msReportPlayState(false, true), 450);
          return;
        }
      }

      if (hostLower.includes('youtube.com')) {
        const moviePlayer = document.getElementById('movie_player');
        if (moviePlayer && typeof moviePlayer.getPlaylist === 'function' &&
            typeof moviePlayer.previousVideo === 'function') {
          const pl = moviePlayer.getPlaylist();
          const idx = typeof moviePlayer.getPlaylistIndex === 'function' ? moviePlayer.getPlaylistIndex() : 0;
          if (Array.isArray(pl) && pl.length > 1 && idx > 0) {
            if (target && !target.paused) { try { target.pause(); } catch (_) {} }
            moviePlayer.previousVideo();
            return;
          }
        }
        const prevBtn = document.querySelector('#movie_player a.ytp-prev-button[href], button[aria-label*="Previous video" i], .ytp-prev-button[href]');
        const isUsable = prevBtn && !prevBtn.disabled && prevBtn.getAttribute('aria-disabled') !== 'true' &&
          (prevBtn.tagName !== 'A' || Boolean(prevBtn.getAttribute('href')));
        if (isUsable) {
          if (target && !target.paused) { try { target.pause(); } catch (_) {} }
          prevBtn.click();
          return;
        }
        if (_msYtHistoryStack.length >= 2) {
          if (target && !target.paused) { try { target.pause(); } catch (_) {} }
          const curHref = location.href;
          _msYtHistoryStack.pop();
          const prevHref = _msYtHistoryStack[_msYtHistoryStack.length - 1];
          history.back();
          setTimeout(() => {
            if (location.href === curHref && prevHref && prevHref !== curHref) {
              location.assign(prevHref);
            }
          }, 350);
          return;
        }
        if (history.length > 1) {
          if (target && !target.paused) { try { target.pause(); } catch (_) {} }
          history.back();
          return;
        }
      }

      if (typeof _msPageMediaHandlers.previoustrack === 'function') {
        _msPageMediaHandlers.previoustrack({ action: 'previoustrack' });
        setTimeout(() => _msReportPlayState(false, true), 350);
        return;
      }

      if (target) {
        target.currentTime = 0;
        if (target.paused) target.play().catch(() => {});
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
        _msLastPlayingAt = Date.now();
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
      const meta = _msExtractMediaMeta(refTarget);
      const metaKey = (meta.title || '') + '|' + (meta.artworkUrl || '');
      if (forceReport || playing !== _msLastPlayReport || (playing && metaKey !== _msLastSentMetaKey)) {
        _msLastPlayReport = playing;
        _msLastSentMetaKey = metaKey;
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
    function _msAutoPlayNextIfPending(evTarget) {
      if (Date.now() >= _msWantAutoPlayNextUntil) return;
      const v = (evTarget && (evTarget.tagName === 'VIDEO' || evTarget.tagName === 'AUDIO'))
        ? evTarget
        : document.querySelector('video, audio');
      if (v && !v.ended) {
        _msEnforceUnmuted(v);
        if (v.paused) v.play().catch(() => {});
      }
    }
    document.addEventListener('play', (ev) => {
      if (ev && ev.target && (ev.target.tagName === 'VIDEO' || ev.target.tagName === 'AUDIO')) {
        _msLastPlayingTarget = ev.target;
        _msLastPlayingAt = Date.now();
        _msEnforceUnmuted(ev.target);
      }
      setTimeout(() => _msReportPlayState(false, true), 120);
      setTimeout(() => _msReportPlayState(false, true), 550);
    }, true);
    document.addEventListener('playing', (ev) => {
      if (ev && ev.target && (ev.target.tagName === 'VIDEO' || ev.target.tagName === 'AUDIO')) {
        _msLastPlayingTarget = ev.target;
        _msLastPlayingAt = Date.now();
        _msEnforceUnmuted(ev.target);
        if (Date.now() < _msWantAutoPlayNextUntil) _msWantAutoPlayNextUntil = 0;
        _msSuppressPauseReportUntil = 0;
      }
      setTimeout(() => _msReportPlayState(false, true), 80);
      setTimeout(() => _msReportPlayState(false, true), 950);
    }, true);
    document.addEventListener('loadedmetadata', (ev) => {
      _msAutoPlayNextIfPending(ev?.target);
      setTimeout(() => _msReportPlayState(false, true), 160);
    }, true);
    document.addEventListener('loadeddata', (ev) => {
      _msEnforceUnmuted(ev?.target);
      _msAutoPlayNextIfPending(ev?.target);
    }, true);
    document.addEventListener('canplay', (ev) => _msAutoPlayNextIfPending(ev?.target), true);
    document.addEventListener('volumechange', (ev) => {
      if (ev?.target?.tagName === 'VIDEO' && ev.target.muted) {
        setTimeout(() => _msEnforceUnmuted(ev.target), 60);
      }
    }, true);
    document.addEventListener('seeked', () => setTimeout(() => _msReportPlayState(false, true), 80), true);
    document.addEventListener('durationchange', () => setTimeout(() => _msReportPlayState(false, true), 150), true);
    document.addEventListener('ratechange', () => setTimeout(() => _msReportPlayState(false, true), 80), true);
    document.addEventListener('ended', (ev) => {
      setTimeout(() => _msReportPlayState(false, true), 100);
      // In background playback on YouTube / YT Music, advance if page auto-advance stalled due to throttling
      const trulyInBg = _msOrigHiddenGetter ? Boolean(_msOrigHiddenGetter()) : false;
      if (trulyInBg && window.__msBackgroundPlayEnabled !== false && location.hostname.includes('youtube.com')) {
        const endedVid = _msCurrentYouTubeId();
        const endedSrc = ev?.target?.currentSrc || '';
        const delayMs = _msIsMusicSite() ? 650 : 250;
        setTimeout(() => {
          const mediaEl = ev?.target;
          const stillEnded = (mediaEl && mediaEl.ended) ||
            (endedVid && _msCurrentYouTubeId() === endedVid && (!mediaEl || mediaEl.paused));
          const srcSame = !endedSrc || !mediaEl || mediaEl.currentSrc === endedSrc;
          if (stillEnded && srcSame) {
            window.__msNextMedia();
          }
        }, delayMs);
      }
    }, true);
    document.addEventListener('pause', (ev) => {
      const v = ev?.target;
      if (v && (v.tagName === 'VIDEO' || v.tagName === 'AUDIO') && !v.ended) {
        const blockedByTouch = Date.now() < _msSuppressPauseUntil;
        const blockedByFs = Date.now() < _msFsTransitionUntil && _msFsWasPlaying;
        const blockedByNext = Date.now() < _msWantAutoPlayNextUntil && v.currentTime < 2.0;
        if (blockedByTouch || blockedByFs || blockedByNext) {
          setTimeout(() => {
            if (!v.ended && v.paused && (Date.now() < _msSuppressPauseUntil || Date.now() < _msFsTransitionUntil || Date.now() < _msWantAutoPlayNextUntil)) {
              v.play().catch(() => {});
            }
          }, 50);
          return;
        }
        if (Date.now() < _msSuppressPauseReportUntil) return;
      }
      setTimeout(() => _msReportPlayState(true, true), 80);
    }, true);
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

      const _msHost = location.hostname.toLowerCase();
      if (_msHost.includes('instagram.com') || _msHost.includes('youtube.com')) return;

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
        let elTitle = el.getAttribute('aria-label') || el.getAttribute('title') || el.getAttribute('data-title') || '';
        if (!elTitle) {
          try {
            const container = el.closest('figure, [class*="player" i], [class*="video" i], [class*="media" i], [class*="lesson" i], [class*="card" i], article, section');
            if (container) {
              const cap = container.querySelector('figcaption, h1, h2, h3, [class*="title" i], [class*="caption" i], [class*="heading" i]');
              const txt = cap?.textContent?.replace(/\s+/g, ' ').trim();
              if (txt && txt.length >= 3 && txt.length <= 110 && !/^(create next app|next\.js app|react app|vite app|vite \+ react|vue app|document|loading\.{0,3})$/i.test(txt)) {
                elTitle = txt;
              }
            }
          } catch (_) {}
        }
        if (!elTitle) elTitle = document.title || '';
        const elPoster = el.poster || '';
        const elDur = (Number.isFinite(el.duration) && el.duration > 0) ? Math.round(el.duration) : 0;
        if (elDur === 0 && !el._msDurHooked) {
          el._msDurHooked = true;
          el.addEventListener('loadedmetadata', () => setTimeout(_msScanDomAndEmbeds, 250), { once: true });
        }

        for (const entry of rawList) {
          const raw = entry.u;
          if (!raw || raw.startsWith('blob:') || raw.startsWith('data:') || _msIsSegmentOrChunkUrl(raw) || _msIsChunkUrl(raw)) continue;
          try {
            const resolved = new URL(raw, document.baseURI).href;
            if (!resolved.startsWith('http')) continue;
            if (!(_MS_MEDIA_REGEX.test(resolved) || el.tagName === 'VIDEO' || el.tagName === 'AUDIO')) continue;
            if (_msIsManifestPathUrl(resolved, 'm3u8')) {
              reportManifest(resolved, null, 'hls');
              continue;
            }
            if (_msIsManifestPathUrl(resolved, 'mpd')) {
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
      const head = document.head;
      if (!head) {
        if (!window._msVpHeadWait && document.documentElement) {
          window._msVpHeadWait = true;
          document.addEventListener('DOMContentLoaded', () => _msStartViewportLockObserver(), { once: true });
        }
        return;
      }
      if (head._msVpObserved) return;
      head._msVpObserved = true;
      const obs = new MutationObserver(() => {
        if (!window.__msDesktopMode) return;
        const meta = document.querySelector('meta[name="viewport"]');
        const cur = meta ? (meta.getAttribute('content') || '') : '';
        if (!meta || (cur !== _msLastViewportContent && (/device-width|initial-scale\s*=\s*1(\.0)?(?:[,;\s]|$)/i.test(cur) || !cur))) {
          _msWriteDesktopViewportOnce();
        }
      });
      obs.observe(head, { childList: true, subtree: true, attributes: true, attributeFilter: ['content', 'name'] });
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

  function _msIsSegmentOrChunkUrl(u) {
    if (!u || typeof u !== 'string') return false;
    if (/\.(ts|m4s|m4f|cmfv|cmfa|cmft|m2ts)(\?|#|$)/i.test(u)) return true;
    if (/\/(?:seg-\d+|segment\d+|chunk-)/i.test(u)) return true;
    if (/[?&](?:bytestart|byteend|sq)=/i.test(u)) return true;
    return false;
  }

  function _msIsManifestPathUrl(u, ext) {
    if (!u || typeof u !== 'string' || _msIsSegmentOrChunkUrl(u)) return false;
    return ext === 'm3u8' ? /\.m3u8(\?|#|$)/i.test(u) : /\.mpd(\?|#|$)/i.test(u);
  }

  function reportManifest(url, content, manifestType) {
    if (!url || typeof url !== 'string') return;
    url = url.replace(/\\u0026/gi, '&').replace(/\\\//g, '/').replace(/\\+$/, '');
    try {
      url = new URL(url, document.baseURI).href;
    } catch (_) {}

    const trimmed = typeof content === 'string' ? content.trim() : '';
    const hasManifestBody =
      trimmed.startsWith('#EXTM3U') ||
      (trimmed.includes('<MPD') && trimmed.includes('</MPD>')) ||
      (trimmed.startsWith('{') && trimmed.includes('"video"'));
    if (!hasManifestBody && _msIsSegmentOrChunkUrl(url)) return;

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

  // ─── Google Video URL & Passive PO Token Sniffer ──────────────────────
  const reportedGoogleVideo = new Set();
  function _msPublishPoToken(pot, videoId = null) {
    if (!pot || typeof pot !== 'string' || pot.length < 20 || pot === window._lastYtPoToken) return;
    window._lastYtPoToken = pot;
    emitMs({
      type: 'MS_YT_POTOKEN',
      poToken: pot,
      videoId: videoId || null
    });
  }

  function _msExtractPoTokenFromVideoPlaybackUrl(rawUrl) {
    try {
      const u = new URL(rawUrl, location.href);
      const pot = u.searchParams.get('pot');
      if (pot && pot.length >= 20 && pot !== window._lastYtPoToken) {
        let docid = u.searchParams.get('docid');
        if (!docid) {
          docid = new URLSearchParams(location.search).get('v')
            || location.pathname.match(/\/(?:shorts|live)\/([a-zA-Z0-9_-]+)/)?.[1]
            || null;
        }
        _msPublishPoToken(pot, docid);
      }
    } catch (_) {}
  }

  function _msExtractPoTokenFromGenerateItText(text) {
    if (!text || typeof text !== 'string') return null;
    try {
      const cleaned = text.replace(/^\)\]\}'\s*/, '').trim();
      if (!cleaned.startsWith('[')) return null;
      const arr = JSON.parse(cleaned);
      if (Array.isArray(arr)) {
        if (typeof arr[3] === 'string' && arr[3].length >= 24) return arr[3];
        if (typeof arr[0] === 'string' && arr[0].length >= 24 && !arr[2]) {
          return arr[0].replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
        }
      }
    } catch (_) {}
    return null;
  }

  function _msExtractPoTokenFromSabrBody(body) {
    if (!body) return null;
    try {
      let bytes = null;
      if (body instanceof Uint8Array) bytes = body;
      else if (body instanceof ArrayBuffer) bytes = new Uint8Array(body);
      else if (ArrayBuffer.isView(body)) bytes = new Uint8Array(body.buffer, body.byteOffset, body.byteLength);
      if (!bytes || bytes.length < 32 || bytes.length > 262144) return null;
      let ascii = '';
      for (let i = 0; i < Math.min(bytes.length, 4096); i++) {
        const b = bytes[i];
        ascii += (b >= 33 && b <= 126) ? String.fromCharCode(b) : ' ';
      }
      const m = ascii.match(/\b(M[A-Za-z0-9_-]{35,})\b/);
      return m ? m[1] : null;
    } catch (_) {
      return null;
    }
  }

  function checkGoogleVideoUrl(url) {
    if (!url || typeof url !== 'string' || !url.includes('googlevideo.com/videoplayback')) return;
    _msExtractPoTokenFromVideoPlaybackUrl(url);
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
        if (_msIsManifestPathUrl(name, 'm3u8')) {
          reportManifest(name, null, 'hls');
        } else if (_msIsManifestPathUrl(name, 'mpd')) {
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
            if (_msIsManifestPathUrl(name, 'm3u8')) {
              reportManifest(name, null, 'hls');
            } else if (_msIsManifestPathUrl(name, 'mpd')) {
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

  // ─── YouTube Detection (SPA Cache + /get_watch + Watch Hydration) ──
  const _ytPlayerCache = new Map();
  const _watchFallbackInflight = new Map();
  const _watchFallbackAttempted = new Set();

  function _msGetYtCfgMeta() {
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
      || window.ytcfg?.data_?.VISITOR_DATA || null;
    const poToken = window._lastYtPoToken
      || (window.ytcfg && typeof window.ytcfg.get === 'function' && window.ytcfg.get('PO_TOKEN'))
      || window.ytcfg?.data_?.PO_TOKEN || null;
    return { jsUrl, visitorData, poToken };
  }

  function _msScorePlayerResponse(r) {
    if (!r || typeof r !== 'object') return 0;
    const fmtScore = ((r.streamingData?.adaptiveFormats?.length || 0) * 10) + (r.streamingData?.formats?.length || 0);
    const hasCaps = (r.captions?.playerCaptionsTracklistRenderer?.captionTracks?.length || 0) > 0;
    return fmtScore + (hasCaps ? 500 : 0);
  }

  function _msCacheYtPlayerResponse(response, extra = {}) {
    try {
      if (!response || typeof response !== 'object') return null;
      const hasActiveAds = Boolean(
        response?.adPlacement ||
        (Array.isArray(response?.adPlacements) && response.adPlacements.length > 0 && !response.videoDetails?.videoId) ||
        (Array.isArray(response?.playerAds) && response.playerAds.length > 0 && !response.videoDetails?.videoId) ||
        (Array.isArray(response?.adSlots) && response.adSlots.length > 0 && !response.videoDetails?.videoId)
      );
      if (hasActiveAds) return null;
      const vid = response.videoDetails?.videoId;
      if (!vid || (!response.streamingData && !vid)) return null;
      const meta = _msGetYtCfgMeta();
      const score = _msScorePlayerResponse(response);
      const prev = _ytPlayerCache.get(vid);
      if (prev && prev.score > score) return prev;
      const entry = {
        data: response,
        jsUrl: extra.jsUrl || meta.jsUrl,
        visitorData: extra.visitorData || meta.visitorData,
        poToken: extra.poToken || meta.poToken,
        score,
        hasCaptions: (response.captions?.playerCaptionsTracklistRenderer?.captionTracks?.length || 0) > 0,
        hasAdaptive: (response.streamingData?.adaptiveFormats?.length || 0) > 0,
      };
      if (_ytPlayerCache.has(vid)) _ytPlayerCache.delete(vid);
      _ytPlayerCache.set(vid, entry);
      if (_ytPlayerCache.size > 12) _ytPlayerCache.delete(_ytPlayerCache.keys().next().value);
      return entry;
    } catch (_) {
      return null;
    }
  }

  function _msEmitYtEntry(entry, force = false) {
    const response = entry?.data;
    if (!response) return false;
    const videoId = response.videoDetails?.videoId;
    if (!videoId) return false;
    const fmtCount = (response.streamingData?.adaptiveFormats?.length || 0) + (response.streamingData?.formats?.length || 0);
    const subCount = response.captions?.playerCaptionsTracklistRenderer?.captionTracks?.length || 0;
    const sigKey = videoId + ':' + fmtCount + ':' + subCount;
    if (!force && window._lastSentYtVideoId === videoId && window._lastSentYtSig === sigKey) {
      return Boolean(response.streamingData);
    }
    window._lastSentYtVideoId = videoId;
    window._lastSentYtSig = sigKey;
    emitMs({ type: 'MS_YT_RESPONSE', data: response, jsUrl: entry.jsUrl, visitorData: entry.visitorData, poToken: entry.poToken }, '*');
    return Boolean(response.streamingData);
  }

  function _msExtractYtPlayerObjects(parsed) {
    const found = [];
    if (!parsed) return found;
    if (Array.isArray(parsed)) {
      for (const it of parsed) found.push(..._msExtractYtPlayerObjects(it));
      return found;
    }
    if (typeof parsed === 'object') {
      if (parsed.playerResponse && typeof parsed.playerResponse === 'object') found.push(parsed.playerResponse);
      else if (parsed.streamingData && parsed.videoDetails?.videoId) found.push(parsed);
    }
    return found;
  }

  function _msHandleYouTubeApiText(rawText, harvestedPoToken = null) {
    if (!rawText || typeof rawText !== 'string') return;
    const clean = rawText.replace(/^\)\]\}'\s*/, '').trim();
    if (!clean) return;
    const objects = [];
    try {
      objects.push(..._msExtractYtPlayerObjects(JSON.parse(clean)));
    } catch (_) {
      for (const line of clean.split(/\r?\n/)) {
        const t = line.trim();
        if (!t || (t[0] !== '{' && t[0] !== '[')) continue;
        try { objects.push(..._msExtractYtPlayerObjects(JSON.parse(t))); } catch (_) {}
      }
    }
    const meta = _msGetYtCfgMeta();
    const pageVideoId = _msCurrentYouTubeId();
    for (const data of objects) {
      if (window.__msAdBlockEnabled !== false) _msStripYtAds(data);
      const entry = _msCacheYtPlayerResponse(data, {
        jsUrl: meta.jsUrl,
        visitorData: meta.visitorData,
        poToken: harvestedPoToken || meta.poToken || null,
      });
      if (entry && (!pageVideoId || data?.videoDetails?.videoId === pageVideoId)) {
        _msEmitYtEntry(entry);
      }
    }
  }

  async function _msFetchWatchPlayerResponse(videoId) {
    if (!videoId || !location.hostname.includes('youtube.com')) return null;
    const cached = _ytPlayerCache.get(videoId);
    if (cached && cached.hasAdaptive && cached.hasCaptions) return cached;
    if (_watchFallbackInflight.has(videoId)) return await _watchFallbackInflight.get(videoId);
    if (_watchFallbackAttempted.has(videoId)) return cached || null;
    _watchFallbackAttempted.add(videoId);
    const p = (async () => {
      try {
        const resp = await fetch('https://www.youtube.com/watch?v=' + encodeURIComponent(videoId), { credentials: 'same-origin' });
        if (!resp.ok) return null;
        const html = await resp.text();
        const mIdx = html.indexOf('ytInitialPlayerResponse');
        if (mIdx === -1) return null;
        const eq = html.indexOf('{', mIdx);
        if (eq === -1) return null;
        const jsonStr = extractBalancedJson(html, eq, '{', '}');
        if (!jsonStr) return null;
        const playerResp = JSON.parse(jsonStr);
        if (!playerResp || playerResp.videoDetails?.videoId !== videoId) return null;
        if (window.__msAdBlockEnabled !== false) _msStripYtAds(playerResp);
        let jsUrl = html.match(/"PLAYER_JS_URL"\s*:\s*"([^"]+)"/)?.[1] || html.match(/"jsUrl"\s*:\s*"([^"]+)"/)?.[1] || null;
        if (jsUrl && jsUrl.startsWith('//')) jsUrl = 'https:' + jsUrl;
        else if (jsUrl && jsUrl.startsWith('/')) jsUrl = 'https://www.youtube.com' + jsUrl;
        const visitorData = html.match(/"VISITOR_DATA"\s*:\s*"([^"]+)"/)?.[1] || null;
        const entry = _msCacheYtPlayerResponse(playerResp, { jsUrl, visitorData });
        if (entry && _msCurrentYouTubeId() === videoId) _msEmitYtEntry(entry, true);
        return entry;
      } catch (_) {
        return null;
      } finally {
        _watchFallbackInflight.delete(videoId);
      }
    })();
    _watchFallbackInflight.set(videoId, p);
    return await p;
  }

  function _msEnsureWatchFallbackIfIncomplete(videoId) {
    if (!videoId || _watchFallbackAttempted.has(videoId)) return;
    const cached = _ytPlayerCache.get(videoId);
    if (!cached || !cached.hasAdaptive || !cached.hasCaptions || window._lastSentYtVideoId !== videoId) {
      _msFetchWatchPlayerResponse(videoId);
    }
  }

  function getPlayerResponse(force = false) {
    try {
      const pageVideoId = location.hostname.includes('youtube.com') ? _msCurrentYouTubeId() : null;
      const rawCandidates = [];
      if (pageVideoId && _ytPlayerCache.has(pageVideoId)) rawCandidates.push(_ytPlayerCache.get(pageVideoId));
      const moviePlayer = document.getElementById('movie_player');
      if (moviePlayer && typeof moviePlayer.getPlayerResponse === 'function') {
        const mpResp = moviePlayer.getPlayerResponse();
        if (mpResp) rawCandidates.push({ data: mpResp });
      }
      const flexy = document.querySelector('ytd-watch-flexy');
      if (flexy?.playerData?.playerResponse) rawCandidates.push({ data: flexy.playerData.playerResponse });
      if (flexy?.__data?.playerData?.playerResponse) rawCandidates.push({ data: flexy.__data.playerData.playerResponse });
      const ytdApp = document.querySelector('ytd-app');
      if (ytdApp?.data?.playerResponse) rawCandidates.push({ data: ytdApp.data.playerResponse });
      if (window.ytInitialPlayerResponse) rawCandidates.push({ data: window.ytInitialPlayerResponse });

      let best = null;
      const meta = _msGetYtCfgMeta();
      for (const c of rawCandidates) {
        const r = c?.data;
        if (!r || r.adPlacement || (Array.isArray(r.adPlacements) && r.adPlacements.length > 0 && !r.videoDetails?.videoId)) continue;
        const vid = r.videoDetails?.videoId;
        if (!vid || (!r.streamingData && !vid)) continue;
        if (pageVideoId && vid !== pageVideoId) continue;
        const s = _msScorePlayerResponse(r);
        if (!best || s > best.score) {
          best = { data: r, jsUrl: c.jsUrl || meta.jsUrl, visitorData: c.visitorData || meta.visitorData, poToken: c.poToken || meta.poToken, score: s };
        }
      }
      if (!best) return false;
      if (best.score > 0 && best.data?.videoDetails?.videoId) _msCacheYtPlayerResponse(best.data, best);
      return _msEmitYtEntry(best, force);
    } catch (e) { /* ignore */ }
    return false;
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
        if (_msIsManifestPathUrl(url, 'm3u8')) {
          reportManifest(url, null, 'hls');
        } else if (_msIsManifestPathUrl(url, 'mpd')) {
          reportManifest(url, null, 'dash');
        } else if (urlLower.includes('master.json') || (url.includes('vimeocdn.com') && url.includes('master.json'))) {
          reportManifest(url, null, 'hls');
        } else if (url.includes('googlevideo.com/videoplayback')) {
          checkGoogleVideoUrl(url);
          const sabrPt = _msExtractPoTokenFromSabrBody(args[1]?.body);
          if (sabrPt) _msPublishPoToken(sabrPt);
        }
      }

      const result = originalFetch.apply(this, args);
      try {
        if (!url || typeof url !== 'string') return result;

        const urlLower = url.toLowerCase();

        if (url.includes('Waa/GenerateIT')) {
          result.then(response => {
            if (response.ok) {
              response.clone().text().then(txt => {
                const pt = _msExtractPoTokenFromGenerateItText(txt);
                if (pt) _msPublishPoToken(pt);
              }).catch(() => {});
            }
          }).catch(() => {});
        }

        // 1. YouTube player/get_watch data + PO token harvesting + Brave-style ad stripping before player sees it
        if (url.includes('/youtubei/v1/player') || url.includes('/youtubei/v1/get_watch')) {
          let reqPoTokenPromise = Promise.resolve(null);
          try {
            const rawBody = args[1]?.body;
            if (typeof rawBody === 'string' && rawBody.includes('poToken')) {
              const parsedReq = JSON.parse(rawBody);
              const pt = parsedReq?.serviceIntegrityDimensions?.poToken || null;
              if (pt) {
                _msPublishPoToken(pt, parsedReq?.videoId || null);
                reqPoTokenPromise = Promise.resolve(pt);
              }
            } else if (typeof Request !== 'undefined' && args[0] instanceof Request) {
              reqPoTokenPromise = args[0].clone().text().then(txt => {
                if (txt && txt.includes('poToken')) {
                  const parsedReq = JSON.parse(txt);
                  const pt = parsedReq?.serviceIntegrityDimensions?.poToken || null;
                  if (pt) _msPublishPoToken(pt, parsedReq?.videoId || null);
                  return pt;
                }
                return null;
              }).catch(() => null);
            }
          } catch (_) {}

          return result.then(async (response) => {
            if (!response.ok) return response;
            try {
              const harvestedPoToken = await reqPoTokenPromise;
              const rawText = await response.clone().text();
              _msHandleYouTubeApiText(rawText, harvestedPoToken);
              if (url.includes('/youtubei/v1/player') && window.__msAdBlockEnabled !== false &&
                  (rawText.includes('"adPlacements"') || rawText.includes('"playerAds"') || rawText.includes('"adSlots"'))) {
                const data = JSON.parse(rawText.replace(/^\)\]\}'\s*/, ''));
                const hadAds = Boolean(data && (data.adPlacements?.length || data.playerAds?.length || data.adSlots?.length || data.adBreakHeartbeatParams));
                if (hadAds) {
                  _msStripYtAds(data);
                  emitMs({ type: 'MS_BLOCKED_AD' });
                  return new Response(JSON.stringify(data), {
                    status: response.status,
                    statusText: response.statusText,
                    headers: response.headers
                  });
                }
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
        if (!_msIsSegmentOrChunkUrl(url) && !/\.(m4v|m4a|js|css|png|jpg|jpeg|gif|webp|woff|woff2|svg|ico)(\?|#|$)/i.test(url)) {
          result.then(response => {
            if (!response.ok) return;
            const ct = (response.headers.get('content-type') || '').toLowerCase();
            const cl = parseInt(response.headers.get('content-length') || '0');
            if (cl > 0 && cl > 2 * 1024 * 1024) { /* skip, too large */ }
            else if (ct.includes('mpegurl') || ct.includes('x-mpegurl') || _msIsManifestPathUrl(url, 'm3u8') || urlLower.includes('master.json')) {
              response.clone().text().then(content => {
                reportManifest(url, content, 'hls');
              }).catch(() => {});
            } else if (ct.includes('dash+xml') || _msIsManifestPathUrl(url, 'mpd')) {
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
        if (_msIsManifestPathUrl(this._msUrl, 'm3u8')) {
          reportManifest(this._msUrl, null, 'hls');
        } else if (_msIsManifestPathUrl(this._msUrl, 'mpd')) {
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
      try {
        const reqUrl = this._msUrl || '';
        const bodyArg = args[0];
        if (reqUrl.includes('/youtubei/v1/player') && typeof bodyArg === 'string' && bodyArg.includes('poToken')) {
          const parsedBody = JSON.parse(bodyArg);
          const pt = parsedBody?.serviceIntegrityDimensions?.poToken || null;
          if (pt) _msPublishPoToken(pt, parsedBody?.videoId || null);
        } else if (reqUrl.includes('googlevideo.com/videoplayback') && bodyArg) {
          const sabrPt = _msExtractPoTokenFromSabrBody(bodyArg);
          if (sabrPt) _msPublishPoToken(sabrPt);
        }
      } catch (_) {}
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
              if (!_msIsSegmentOrChunkUrl(this._msUrl) && (_msIsManifestPathUrl(this._msUrl, 'm3u8') || _msIsManifestPathUrl(this._msUrl, 'mpd') || urlLower.includes('master.json') || urlLower.includes('player.vimeo.com') || urlLower.includes('/manifest') || url.includes('Waa/GenerateIT'))) {
                responseText = new TextDecoder('utf-8').decode(new Uint8Array(this.response, 0, Math.min(this.response.byteLength, 65536)));
              }
            }
          } catch (_) {}

          if (url.includes('Waa/GenerateIT') && responseText) {
            const pt = _msExtractPoTokenFromGenerateItText(responseText);
            if (pt) _msPublishPoToken(pt);
          }

          if ((url.includes('/youtubei/v1/player') || url.includes('/youtubei/v1/get_watch')) && responseText) {
            _msHandleYouTubeApiText(responseText);
          }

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

          // HLS .m3u8 / DASH .mpd (strictly ignore Wistia/CDN segment chunks)
          if (!_msIsSegmentOrChunkUrl(url)) {
            if (_msIsManifestPathUrl(url, 'm3u8') || (responseText && responseText.startsWith('#EXTM3U'))) {
              const content = (responseText && responseText.startsWith('#EXTM3U')) ? responseText : null;
              reportManifest(url, content, 'hls');
            } else if (_msIsManifestPathUrl(url, 'mpd') || (responseText && responseText.includes('<MPD'))) {
              reportManifest(url, responseText, 'dash');
            }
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
          if (_msIsManifestPathUrl(val, 'm3u8')) {
            reportManifest(val, null, 'hls');
          } else if (_msIsManifestPathUrl(val, 'mpd')) {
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
          const u = m[0].replace(/\\u0026/gi, '&').replace(/\\\//g, '/').replace(/\\+$/, '');
          if (_msIsManifestPathUrl(u, 'm3u8')) reportManifest(u, null, 'hls');
        }
        const mpdMatches = text.matchAll(/https?:\/\/[^\s"'<>]+\.mpd[^\s"'<>]*/gi);
        for (const m of mpdMatches) {
          const u = m[0].replace(/\\u0026/gi, '&').replace(/\\\//g, '/').replace(/\\+$/, '');
          if (_msIsManifestPathUrl(u, 'mpd')) reportManifest(u, null, 'dash');
        }
      }
    } catch (_) {}
  }

  let _lastInjectHref = location.href;
  function runScrapers(shortcodeHint, forceYt = false) {
    if (location.href !== _lastInjectHref) {
      _lastInjectHref = location.href;
      _msRecordYouTubeHistory();
      _msUserExplicitlyMuted = false;
      _msCachedThumbHref = '';
      _msCachedThumbVal = '';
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
      const ok = getPlayerResponse(forceYt);
      const vid = _msCurrentYouTubeId();
      const cached = vid ? _ytPlayerCache.get(vid) : null;
      if (vid && (!ok || !cached?.hasAdaptive || !cached?.hasCaptions)) {
        _msEnsureWatchFallbackIfIncomplete(vid);
      }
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

  // Instant YouTube SPA navigation update with self-healing watch fallback
  let _msYtNavTimer = null;
  for (const ytEvt of ['yt-navigate-start', 'yt-page-data-updated', 'yt-navigate-finish']) {
    document.addEventListener(ytEvt, (ev) => {
      if (ev?.detail?.pageData?.playerResponse) {
        _msCacheYtPlayerResponse(ev.detail.pageData.playerResponse);
      }
      if (window.__msDesktopMode && window.__msFitDesktopViewport) {
        window.__msFitDesktopViewport(true);
      }
      if (_msYtNavTimer) clearTimeout(_msYtNavTimer);
      _msYtNavTimer = setTimeout(() => {
        _msYtNavTimer = null;
        window._lastSentYtVideoId = null;
        window._lastSentYtSig = null;
        const ok = getPlayerResponse(true);
        const vid = _msCurrentYouTubeId();
        const cached = vid ? _ytPlayerCache.get(vid) : null;
        if (vid && (!ok || !cached?.hasAdaptive || !cached?.hasCaptions)) {
          setTimeout(() => _msEnsureWatchFallbackIfIncomplete(vid), 350);
        }
        _msCleanYouTubeAppUi();
      }, 150);
    });
  }
})();
