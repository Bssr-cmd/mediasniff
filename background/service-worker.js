/**
 * MediaSniff — Background Service Worker
 * Core detection engine that monitors network requests for media content.
 */
import { HLSParser } from '../lib/hls-parser.js';
import { DASHParser } from '../lib/dash-parser.js';
import { MediaEligibilityDetector } from '../lib/media-eligibility.js';
import { MSG_TYPE, generateMediaId, ERROR_TYPE, classifyError } from '../shared/protocol.js';

export const MEDIA_SNIFF_BUILD = 'YT-AUDIO-FIX-2026-09-14-01';
console.log('[MediaSniff SW] Build:', MEDIA_SNIFF_BUILD);

const STORAGE_KEY_UI_MODE = 'uiDisplayMode';
let currentUiDisplayMode = 'popup';

async function applyUiDisplayMode(mode = 'popup') {
  const isSidePanel = mode === 'sidepanel';
  currentUiDisplayMode = isSidePanel ? 'sidepanel' : 'popup';
  try {
    await chrome.sidePanel?.setOptions?.({ path: 'popup/popup.html', enabled: true });
  } catch (_) {}
  try {
    if (isSidePanel) {
      await chrome.action?.setPopup?.({ popup: '' });
      await chrome.sidePanel?.setPanelBehavior?.({ openPanelOnActionClick: true });
    } else {
      await chrome.sidePanel?.setPanelBehavior?.({ openPanelOnActionClick: false });
      await chrome.action?.setPopup?.({ popup: 'popup/popup.html' });
    }
  } catch (_) {}
}

async function syncUiDisplayModeFromStorage() {
  try {
    const data = await chrome.storage?.local?.get?.({ [STORAGE_KEY_UI_MODE]: 'popup' });
    await applyUiDisplayMode(data?.[STORAGE_KEY_UI_MODE] || 'popup');
  } catch (_) {
    await applyUiDisplayMode('popup');
  }
}

syncUiDisplayModeFromStorage();
chrome.runtime?.onInstalled?.addListener(() => { syncUiDisplayModeFromStorage(); });
chrome.runtime?.onStartup?.addListener(() => { syncUiDisplayModeFromStorage(); });

// Fallback safety net if user clicks action before setPopup / setPanelBehavior finishes on cold boot
chrome.action?.onClicked?.addListener((tab) => {
  if (currentUiDisplayMode === 'sidepanel') {
    if (tab?.windowId != null) {
      chrome.sidePanel?.open?.({ windowId: tab.windowId }).catch(() => {});
    }
    applyUiDisplayMode('sidepanel');
  } else {
    chrome.action?.setPopup?.({ popup: 'popup/popup.html' });
    if (typeof chrome.action?.openPopup === 'function') {
      chrome.action.openPopup(tab?.windowId != null ? { windowId: tab.windowId } : undefined).catch(() => {});
    }
  }
});

// ─── Native Messaging Bridge ─────────────────────────────────────────
// Single managed connection to the native companion app (coapp.py).
// The service worker is the ONLY context allowed to call connectNative in MV3.
// All other contexts (offscreen, popup) communicate via chrome.runtime messages.
const NATIVE_HOST = 'net.mediasniff.coapp';

class NativeMessagingBridge {
  constructor() {
    this._port = null;
    this._connected = false;
    this._listeners = new Map();    // itemId -> { onMessage, onDone }
    this._pendingPing = null;       // resolve for active ping
    this._inflightPing = null;      // shared Promise for concurrent ping() calls
    this._connectPromise = null;    // shared Promise for concurrent connect() calls
    this._reconnectTimer = null;
  }

  /** Cancel an ongoing download on the native host */
  cancelDownload(itemId) {
    this._listeners.delete(itemId);
    if (this._connected && this._port) {
      try {
        this._port.postMessage({ action: 'cancel', jobId: itemId });
      } catch (_) {}
    }
  }

  /** Check if native host permission is available */
  async _hasPermission() {
    try {
      return await chrome.permissions.contains({ permissions: ['nativeMessaging'] });
    } catch (_) {
      return false;
    }
  }

  /** Open a persistent port to the native host. Returns true if connected. */
  async connect() {
    if (this._connected && this._port) return true;
    if (this._connectPromise) return this._connectPromise;

    this._connectPromise = (async () => {
      if (!(await this._hasPermission())) return false;
      try {
        this._port = chrome.runtime.connectNative(NATIVE_HOST);
        this._connected = true;

        this._port.onMessage.addListener((msg) => this._handleMessage(msg));
        this._port.onDisconnect.addListener(() => this._handleDisconnect());

        console.log('[MediaSniff NativeBridge] Connected to', NATIVE_HOST);
        return true;
      } catch (e) {
        console.warn('[MediaSniff NativeBridge] Failed to connect:', e.message);
        this._connected = false;
        this._port = null;
        return false;
      } finally {
        this._connectPromise = null;
      }
    })();

    return this._connectPromise;
  }

  /** Send a ping and wait for pong. Deduplicates concurrent pings safely. */
  async ping() {
    if (this._inflightPing) return this._inflightPing;

    this._inflightPing = (async () => {
      const connected = await this.connect();
      if (!connected) return false;

      return await new Promise((resolve) => {
        const timeout = setTimeout(() => {
          this._pendingPing = null;
          resolve(false);
        }, 3000);

        this._pendingPing = (msg) => {
          clearTimeout(timeout);
          this._pendingPing = null;
          resolve(Boolean(msg && msg.status === 'pong'));
        };

        try {
          this._port.postMessage({ action: 'ping' });
        } catch (e) {
          clearTimeout(timeout);
          this._pendingPing = null;
          resolve(false);
        }
      });
    })();

    try {
      return await this._inflightPing;
    } finally {
      this._inflightPing = null;
    }
  }

  /** Send a download command to the native app. Returns immediately.
   *  Progress and completion are routed via the listener callbacks. */
  sendDownload(itemId, payload, { onProgress, onComplete, onFailed }) {
    if (!this._connected || !this._port) {
      if (onFailed) onFailed('Native host not connected');
      return false;
    }

    payload.jobId = itemId;
    this._listeners.set(itemId, {
      onMessage: (msg) => {
        if (msg.status === 'progress' && onProgress) {
          onProgress(msg);
        } else if (msg.status === 'complete') {
          this._listeners.delete(itemId);
          if (onComplete) onComplete(msg);
        } else if (msg.status === 'failed') {
          this._listeners.delete(itemId);
          if (onFailed) onFailed(msg.statusLabel || msg.error || 'Native download failed');
        }
      }
    });

    try {
      this._port.postMessage(payload);
      return true;
    } catch (e) {
      this._listeners.delete(itemId);
      if (onFailed) onFailed(e.message);
      return false;
    }
  }

  /** Whether the bridge is currently connected */
  get isConnected() {
    return this._connected;
  }

  /** Internal: route incoming messages to the right listener with correlation safety */
  _handleMessage(msg) {
    // Ping response
    if (msg.status === 'pong' && this._pendingPing) {
      this._pendingPing(msg);
      return;
    }

    // Correlation-safe routing by jobId or itemId
    const targetId = msg.jobId || msg.itemId;
    if (targetId && this._listeners.has(targetId)) {
      const listener = this._listeners.get(targetId);
      if (listener.onMessage) {
        listener.onMessage(msg);
        return;
      }
    }

    // Fallback: route to first listener if no targetId specified
    for (const [, listener] of this._listeners) {
      if (listener.onMessage) {
        listener.onMessage(msg);
        return;
      }
    }

    console.log('[MediaSniff NativeBridge] Unrouted message:', msg);
  }

  /** Internal: handle port disconnect */
  _handleDisconnect() {
    const err = chrome.runtime.lastError;
    console.warn('[MediaSniff NativeBridge] Disconnected:', err?.message || 'unknown');
    this._connected = false;
    this._port = null;
    if (this._pendingPing) {
      try { this._pendingPing({ status: 'disconnected' }); } catch (_) {}
      this._pendingPing = null;
    }

    // Fail all pending listeners with correlation
    for (const [itemId, listener] of this._listeners) {
      if (listener.onMessage) {
        listener.onMessage({ status: 'failed', statusLabel: 'Host disconnected: ' + (err?.message || 'unknown'), jobId: itemId });
      }
    }
    this._listeners.clear();

    // Reject pending ping
    if (this._pendingPing) {
      this._pendingPing({ status: 'pong_failed' });
      this._pendingPing = null;
    }
  }

  /** Disconnect and clean up */
  disconnect() {
    if (this._port) {
      try { this._port.disconnect(); } catch (_) {}
    }
    this._port = null;
    this._connected = false;
    this._listeners.clear();
    this._pendingPing = null;
  }
}

const nativeBridge = new NativeMessagingBridge();

/**
 * Extract cookies for a URL and format them into Netscape HTTP Cookie File format
 * suitable for yt-dlp.
 * SECURITY: Cookie values are never logged or exposed to popup/UI.
 */
async function extractNetscapeCookies(targetUrl) {
  if (!chrome.cookies) return null;
  try {
    const urlObj = new URL(targetUrl);
    const domain = urlObj.hostname;

    // Get cookies for the exact URL
    const urlCookies = await chrome.cookies.getAll({ url: targetUrl });
    
    // Also get domain-level cookies (e.g. for .youtube.com or root domain)
    let domainCookies = [];
    const domainParts = domain.split('.');
    if (domainParts.length >= 2) {
      const rootDomain = domainParts.slice(-2).join('.');
      domainCookies = await chrome.cookies.getAll({ domain: rootDomain });
    }

    // Deduplicate by domain + path + name
    const cookieMap = new Map();
    for (const c of [...domainCookies, ...urlCookies]) {
      const key = `${c.domain}#${c.path}#${c.name}`;
      cookieMap.set(key, c);
    }

    if (cookieMap.size === 0) return null;

    const lines = [
      '# Netscape HTTP Cookie File',
      '# http://curl.haxx.se/rfc/cookie_spec.html',
      '# This is a generated file! Do not edit.'
    ];

    for (const c of cookieMap.values()) {
      let cookieDomain = c.domain || domain;
      const isSubdomain = cookieDomain.startsWith('.') || (domainParts.length > 2 && !cookieDomain.startsWith('.'));
      if (isSubdomain && !cookieDomain.startsWith('.')) {
        cookieDomain = '.' + cookieDomain;
      }
      const includeSubdomains = cookieDomain.startsWith('.') ? 'TRUE' : 'FALSE';
      const path = c.path || '/';
      const isSecure = c.secure ? 'TRUE' : 'FALSE';
      const expiry = c.expirationDate ? Math.round(c.expirationDate) : Math.round(Date.now() / 1000 + 86400);
      const name = c.name;
      const value = c.value;

      lines.push(`${cookieDomain}\t${includeSubdomains}\t${path}\t${isSecure}\t${expiry}\t${name}\t${value}`);
    }

    console.log(`[MediaSniff] Prepared cookie delegation (${cookieMap.size} cookies) for ${domain}`);
    return lines.join('\n') + '\n';
  } catch (err) {
    console.warn('[MediaSniff] Cookie extraction failed:', err.message);
    return null;
  }
}

// ─── Per-Tab Media Registry & Storage Sync ───────────────────────────
const mediaRegistry = new Map(); // tabId -> Map<id, MediaItem>
let idCounter = 0;

const tabLastOrigin = new Map();
const tabLastTitle = new Map();
const tabLastMeta = new Map(); // tabId -> { title, rawTitle, thumbnail, hasEmeMediaKeys, pageUrl }
const requestHeadersCache = new Map(); // normalizedUrl -> { timeStamp, headers }
const pendingDownloadFilenames = new Map(); // downloadId -> filename
const pendingDownloadUrlFilenames = new Map(); // url -> { filename, expiresAt }
const pendingYouTubeAudio = new Map(); // `${tabId}_${videoId}` -> { mp4, webm, default }
const pendingYouTubeVideo = new Map(); // `${tabId}_${videoId}` -> { [heightStr]: url, default: url }
const pendingYouTubePoTokens = new Map(); // tabId -> { poToken, videoId }

function getActiveYouTubeVideoId(tabUrl) {
  if (!tabUrl || typeof tabUrl !== 'string') return null;
  try {
    const u = new URL(tabUrl);
    const host = u.hostname.toLowerCase();
    if (!host.includes('youtube.com') && !host.includes('youtu.be')) return null;

    if (host.includes('youtu.be')) {
      const vid = u.pathname.slice(1).split('/')[0];
      return (/^[a-zA-Z0-9_-]{11}$/.test(vid)) ? vid : null;
    }

    // Must be watch, shorts, or live
    if (u.pathname === '/watch' || u.pathname.startsWith('/watch/')) {
      const v = u.searchParams.get('v');
      return (v && /^[a-zA-Z0-9_-]{11}$/.test(v)) ? v : (v || null);
    }

    const shortsMatch = u.pathname.match(/^\/shorts\/([a-zA-Z0-9_-]{11})/);
    if (shortsMatch) {
      return shortsMatch[1];
    }

    const liveMatch = u.pathname.match(/^\/live\/([a-zA-Z0-9_-]{11})/);
    if (liveMatch) {
      return liveMatch[1];
    }

    return null;
  } catch (_) {
    return null;
  }
}

function extractYouTubePlaylistId(rawUrl) {
  if (!rawUrl || typeof rawUrl !== 'string') return null;
  try {
    const u = new URL(rawUrl);
    const host = u.hostname.toLowerCase();
    if (!host.includes('youtube.com') && !host.includes('youtu.be') && !host.includes('youtube-nocookie.com')) {
      return null;
    }
    const listId = u.searchParams.get('list');
    if (listId && /^[a-zA-Z0-9_-]{4,}$/.test(listId)) {
      return listId;
    }
  } catch (_) {}
  const m = String(rawUrl).match(/[?&]list=([a-zA-Z0-9_-]{4,})/);
  return m ? m[1] : null;
}

async function computeYouTubeAuthHeaders() {
  try {
    const origin = 'https://www.youtube.com';
    let cookies = [];
    if (chrome.cookies?.getAll) {
      cookies = await chrome.cookies.getAll({ domain: '.youtube.com' });
    }
    const getVal = (name) => cookies.find(c => c.name === name)?.value || null;
    const sapisid = getVal('SAPISID') || getVal('__Secure-3PAPISID');
    const apisid1p = getVal('__Secure-1PAPISID');
    const apisid3p = getVal('__Secure-3PAPISID');
    const ts = Math.floor(Date.now() / 1000);
    const sha1Hex = async (str) => {
      const buf = await crypto.subtle.digest('SHA-1', new TextEncoder().encode(str));
      return Array.from(new Uint8Array(buf)).map(b => b.toString(16).padStart(2, '0')).join('');
    };
    const authParts = [];
    if (sapisid) authParts.push(`SAPISIDHASH ${ts}_${await sha1Hex(`${ts} ${sapisid} ${origin}`)}`);
    if (apisid1p) authParts.push(`SAPISID1PHASH ${ts}_${await sha1Hex(`${ts} ${apisid1p} ${origin}`)}`);
    if (apisid3p) authParts.push(`SAPISID3PHASH ${ts}_${await sha1Hex(`${ts} ${apisid3p} ${origin}`)}`);
    return {
      ok: authParts.length > 0,
      authorization: authParts.join(' ') || null,
      hasCookies: cookies.length > 0
    };
  } catch (err) {
    return { ok: false, authorization: null, hasCookies: false, error: err.message };
  }
}

async function extractPlaylistFromYouTubeTab(tabId, listId) {
  if (tabId == null || !chrome.scripting?.executeScript) return null;
  try {
    const tab = await chrome.tabs.get(tabId).catch(() => null);
    if (!tab?.url || extractYouTubePlaylistId(tab.url) !== listId) return null;

    const results = await chrome.scripting.executeScript({
      target: { tabId },
      world: 'MAIN',
      func: (targetListId) => {
        try {
          const out = { title: '', author: '', videos: [] };
          const seen = new Set();
          const parseDur = (raw) => {
            if (!raw) return 0;
            const parts = String(raw).trim().split(':').map(n => parseInt(n, 10)).filter(n => !isNaN(n));
            if (parts.length === 3) return parts[0] * 3600 + parts[1] * 60 + parts[2];
            if (parts.length === 2) return parts[0] * 60 + parts[1];
            if (parts.length === 1) return parts[0];
            return 0;
          };
          const add = (vid, title, channel, durSec) => {
            if (!vid || !/^[a-zA-Z0-9_-]{11}$/.test(vid) || seen.has(vid)) return;
            seen.add(vid);
            out.videos.push({
              videoId: vid,
              url: 'https://www.youtube.com/watch?v=' + vid,
              title: String(title || '').trim() || ('YouTube Video ' + vid),
              channel: channel ? String(channel).trim() : null,
              durationSec: Number(durSec) || 0,
              thumbnailUrl: 'https://i.ytimg.com/vi/' + vid + '/hqdefault.jpg',
              index: out.videos.length + 1
            });
          };

          // 1. Live DOM playlist panel / playlist page renderers
          const panelTitleEl = document.querySelector(
            'ytd-playlist-panel-renderer #header-description h3, ' +
            'ytd-playlist-panel-renderer .title, ' +
            'ytd-playlist-header-renderer h1, ' +
            'yt-dynamic-sizing-formatted-string#text'
          );
          if (panelTitleEl?.textContent) out.title = panelTitleEl.textContent.trim();

          const rows = document.querySelectorAll(
            'ytd-playlist-panel-video-renderer, ytm-playlist-panel-video-renderer, ytd-playlist-video-renderer'
          );
          for (const row of rows) {
            const link = row.querySelector('a#wc-endpoint, a#video-title, a[href*="v="]');
            const href = link?.getAttribute('href') || '';
            const vm = href.match(/[?&]v=([a-zA-Z0-9_-]{11})/);
            if (!vm) continue;
            const titleEl = row.querySelector('#video-title, .playlist-video-title, span#video-title');
            const chanEl = row.querySelector('#byline, ytd-channel-name a, #channel-name a, #byline-container');
            const durEl = row.querySelector('ytd-thumbnail-overlay-time-status-renderer #text, badge-shape .badge-shape-wiz__text, .ytp-time-duration');
            add(vm[1], titleEl?.textContent || link?.getAttribute('title') || '', chanEl?.textContent || '', parseDur(durEl?.textContent));
          }

          // 2. Fallback/supplement from live YouTube app state (ytd-app or window.ytInitialData)
          if (out.videos.length === 0) {
            const ytText = (obj) => {
              if (!obj || typeof obj !== 'object') return '';
              if (typeof obj.simpleText === 'string' && obj.simpleText.trim()) return obj.simpleText.trim();
              if (typeof obj.content === 'string' && obj.content.trim()) return obj.content.trim();
              if (Array.isArray(obj.runs)) return obj.runs.map(r => r?.text || '').join('').trim();
              return '';
            };
            const roots = [
              document.querySelector('ytd-app')?.data?.response,
              window.ytInitialData
            ].filter(Boolean);
            const walk = (node) => {
              if (!node || typeof node !== 'object') return;
              if (Array.isArray(node)) { for (const x of node) walk(x); return; }
              if (!out.title && node.playlistPanelRenderer) {
                out.title = ytText(node.playlistPanelRenderer.titleText) || String(node.playlistPanelRenderer.title || '').trim();
              }
              if (!out.title && node.playlistHeaderRenderer) {
                out.title = ytText(node.playlistHeaderRenderer.title);
                out.author = ytText(node.playlistHeaderRenderer.ownerText);
              }
              if (node.playlistPanelVideoRenderer) {
                const p = node.playlistPanelVideoRenderer;
                add(p.videoId, ytText(p.title), ytText(p.longBylineText) || ytText(p.shortBylineText), parseDur(ytText(p.lengthText)));
              }
              if (node.playlistVideoRenderer) {
                const p = node.playlistVideoRenderer;
                add(p.videoId, ytText(p.title), ytText(p.shortBylineText) || ytText(p.longBylineText), parseInt(p.lengthSeconds, 10) || parseDur(ytText(p.lengthText)));
              }
              for (const v of Object.values(node)) {
                if (v && typeof v === 'object') walk(v);
              }
            };
            for (const r of roots) walk(r);
          }

          if (out.videos.length === 0) return null;
          return {
            playlistId: targetListId,
            url: location.href,
            title: out.title || document.title.replace(/\s*-\s*YouTube$/i, '').trim() || ('YouTube Playlist (' + targetListId + ')'),
            author: out.author || null,
            videos: out.videos
          };
        } catch (_) {
          return null;
        }
      },
      args: [listId]
    });
    const res = results?.[0]?.result;
    return res?.videos?.length > 0 ? res : null;
  } catch (_) {
    return null;
  }
}

async function fetchYouTubePlaylist(playlistUrl, tabId = null) {
  const listId = extractYouTubePlaylistId(playlistUrl);
  if (!listId) {
    throw new Error('Not a valid YouTube playlist URL (missing ?list= parameter).');
  }

  // Strategy 1: Read directly from the open YouTube tab (handles Mixes RD..., Watch Later, Liked, private playlists)
  if (tabId != null) {
    const tabPlaylist = await extractPlaylistFromYouTubeTab(tabId, listId);
    if (tabPlaylist) return tabPlaylist;
  }

  const watchVid = getActiveYouTubeVideoId(playlistUrl);
  const canonicalUrl = `https://www.youtube.com/playlist?list=${encodeURIComponent(listId)}`;
  const isMixOrRadio = listId.startsWith('RD');
  const auth = await computeYouTubeAuthHeaders();
  const items = [];
  const seenIds = new Set();
  let playlistTitle = null;
  let playlistAuthor = null;

  const ytText = (obj) => {
    if (!obj || typeof obj !== 'object') return '';
    if (typeof obj.simpleText === 'string' && obj.simpleText.trim()) return obj.simpleText.trim();
    if (typeof obj.content === 'string' && obj.content.trim()) return obj.content.trim();
    if (Array.isArray(obj.runs)) {
      return obj.runs.map(r => (r && typeof r.text === 'string' ? r.text : '')).join('').trim();
    }
    return '';
  };

  const parseDurationLabel = (raw) => {
    if (!raw || typeof raw !== 'string') return 0;
    const parts = raw.trim().split(':').map(p => parseInt(p, 10)).filter(n => !isNaN(n));
    if (parts.length === 3) return parts[0] * 3600 + parts[1] * 60 + parts[2];
    if (parts.length === 2) return parts[0] * 60 + parts[1];
    if (parts.length === 1) return parts[0];
    return 0;
  };

  const addItem = (vid, rawTitle, rawChannel, durSec) => {
    if (!vid || typeof vid !== 'string' || !/^[a-zA-Z0-9_-]{11}$/.test(vid) || seenIds.has(vid)) return;
    seenIds.add(vid);
    const title = String(rawTitle || '').trim() || `YouTube Video ${vid}`;
    const chan = rawChannel ? String(rawChannel).trim() : '';
    items.push({
      videoId: vid,
      url: `https://www.youtube.com/watch?v=${vid}`,
      title,
      channel: (chan && chan !== '•') ? chan : null,
      durationSec: Number(durSec) || 0,
      thumbnailUrl: `https://i.ytimg.com/vi/${vid}/hqdefault.jpg`,
      index: items.length + 1
    });
  };

  const walkJson = (node, continuations) => {
    if (!node || typeof node !== 'object') return;
    if (Array.isArray(node)) {
      for (const el of node) walkJson(el, continuations);
      return;
    }

    if (!playlistTitle && node.playlistPanelRenderer) {
      playlistTitle = ytText(node.playlistPanelRenderer.titleText) || String(node.playlistPanelRenderer.title || '').trim() || null;
      playlistAuthor = playlistAuthor || ytText(node.playlistPanelRenderer.longBylineText) || null;
    }
    if (!playlistTitle && node.playlistHeaderRenderer) {
      const hdr = node.playlistHeaderRenderer;
      playlistTitle = ytText(hdr.title) || null;
      playlistAuthor = ytText(hdr.ownerText) || null;
    }
    if (!playlistTitle && node.playlistMetadataRenderer?.title) {
      playlistTitle = String(node.playlistMetadataRenderer.title).trim() || null;
    }
    if (!playlistTitle && node.pageHeaderViewModel?.title?.dynamicTextViewModel?.text?.content) {
      playlistTitle = String(node.pageHeaderViewModel.title.dynamicTextViewModel.text.content).trim() || null;
    }

    if (node.playlistVideoRenderer) {
      const pvr = node.playlistVideoRenderer;
      const vid = pvr.videoId;
      const title = ytText(pvr.title);
      const chan = ytText(pvr.shortBylineText) || ytText(pvr.longBylineText);
      const dur = parseInt(pvr.lengthSeconds, 10) || parseDurationLabel(ytText(pvr.lengthText));
      if (vid && title) addItem(vid, title, chan, dur);
    }

    if (node.playlistPanelVideoRenderer) {
      const ppr = node.playlistPanelVideoRenderer;
      const vid = ppr.videoId;
      const title = ytText(ppr.title);
      const chan = ytText(ppr.longBylineText) || ytText(ppr.shortBylineText);
      const dur = parseDurationLabel(ytText(ppr.lengthText));
      if (vid && title) addItem(vid, title, chan, dur);
    }

    if (node.musicResponsiveListItemRenderer) {
      const mr = node.musicResponsiveListItemRenderer;
      const vid = mr.overlay?.musicItemThumbnailOverlayRenderer?.content?.musicPlayButtonRenderer?.playNavigationEndpoint?.watchEndpoint?.videoId;
      if (vid) {
        const cols = Array.isArray(mr.flexColumns) ? mr.flexColumns : [];
        const t = ytText(cols[0]?.musicResponsiveListItemFlexColumnRenderer?.text);
        const ch = ytText(cols[1]?.musicResponsiveListItemFlexColumnRenderer?.text).split('•')[0].trim();
        addItem(vid, t, ch, 0);
      }
    }

    const tok = node.continuationCommand?.token;
    if (typeof tok === 'string' && tok.trim() && !continuations.includes(tok)) {
      continuations.push(tok);
    }

    for (const val of Object.values(node)) {
      if (val && typeof val === 'object') walkJson(val, continuations);
    }
  };

  const postBrowseOrNext = async (endpoint, payload) => {
    try {
      await setYouTubeHeadersSessionRule({
        clientName: 'WEB',
        origin: 'https://www.youtube.com',
        referer: watchVid ? `https://www.youtube.com/watch?v=${watchVid}&list=${listId}` : canonicalUrl
      });
      const headers = {
        'Content-Type': 'application/json',
        'X-YouTube-Client-Name': '1',
        'X-YouTube-Client-Version': '2.20260401.00.00'
      };
      if (auth.authorization) {
        headers['Authorization'] = auth.authorization;
        headers['X-Goog-AuthUser'] = '0';
        headers['X-Origin'] = 'https://www.youtube.com';
      }
      const resp = await fetch(`https://www.youtube.com/youtubei/v1/${endpoint}?prettyPrint=false`, {
        method: 'POST',
        credentials: 'include',
        headers,
        body: JSON.stringify(payload)
      });
      if (!resp.ok) return null;
      return await resp.json();
    } catch (_) {
      return null;
    }
  };

  const webCtx = {
    client: {
      clientName: 'WEB',
      clientVersion: '2.20260401.00.00',
      hl: 'en',
      gl: 'US'
    }
  };

  if (!isMixOrRadio) {
    const browseId = listId.startsWith('VL') ? listId : `VL${listId}`;
    const continuations = [];
    const browseRoot = await postBrowseOrNext('browse', { browseId, context: webCtx });
    if (browseRoot) walkJson(browseRoot, continuations);

    let page = 0;
    while (continuations.length > 0 && items.length < 200 && page < 2) {
      const tok = continuations.shift();
      page++;
      const contRoot = await postBrowseOrNext('browse', { continuation: tok, context: webCtx });
      if (contRoot) walkJson(contRoot, continuations);
    }
  }

  if (items.length === 0) {
    const nextPayload = { playlistId: listId, context: webCtx };
    if (watchVid) nextPayload.videoId = watchVid;
    const nextRoot = await postBrowseOrNext('next', nextPayload);
    if (nextRoot) walkJson(nextRoot, []);
  }

  if (items.length === 0) {
    const htmlUrls = [];
    if (watchVid) {
      htmlUrls.push(`https://www.youtube.com/watch?v=${encodeURIComponent(watchVid)}&list=${encodeURIComponent(listId)}`);
    }
    if (!isMixOrRadio) {
      htmlUrls.push(canonicalUrl);
    }
    for (const hUrl of htmlUrls) {
      try {
        const resp = await fetch(hUrl, { credentials: 'include' });
        if (resp.ok) {
          const html = await resp.text();
          const initialData = _extractBalancedJson(html, 'ytInitialData');
          if (initialData) walkJson(initialData, []);
          if (items.length > 0) break;
        }
      } catch (_) {}
    }
  }

  // Optional coapp fallback if Innertube returned empty and companion app is connected
  if (items.length === 0 && await nativeBridge.ping()) {
    const nativeTargetUrl = watchVid ? `https://www.youtube.com/watch?v=${encodeURIComponent(watchVid)}&list=${encodeURIComponent(listId)}` : canonicalUrl;
    try {
      const cookies = await extractNetscapeCookies(nativeTargetUrl);
      const jobId = `plfetch_${Date.now()}`;
      const nativeRes = await new Promise((resolve) => {
        nativeBridge.sendDownload(jobId, {
          action: 'fetch_playlist',
          jobId,
          url: nativeTargetUrl,
          ...(cookies ? { cookies } : {})
        }, {
          onProgress: () => {},
          onComplete: (msg) => resolve(msg?.playlist || null),
          onFailed: () => resolve(null)
        });
      });
      if (nativeRes?.videos?.length > 0) {
        return nativeRes;
      }
    } catch (_) {}
  }

  if (activeDownloads.size === 0 && !playlistBatchState.active && !streamToDiskBatchActive) {
    clearYouTubeHeadersSessionRule({ force: true }).catch(() => {});
  }

  if (items.length === 0) {
    throw new Error('Could not load playlist videos. Make sure the playlist is public or you are signed in.');
  }

  return {
    playlistId: listId,
    url: watchVid ? `https://www.youtube.com/watch?v=${encodeURIComponent(watchVid)}&list=${encodeURIComponent(listId)}` : canonicalUrl,
    title: playlistTitle || `YouTube Playlist (${listId})`,
    author: playlistAuthor || null,
    videos: items
  };
}

// Eagerly restore all tabs from storage on service worker spin-up
const storageInitPromise = (async () => {
  try {
    const storage = chrome.storage?.session || chrome.storage?.local;
    if (storage) {
      const all = await storage.get(null);
      for (const [key, val] of Object.entries(all)) {
        if (key.startsWith('tab_media_') && Array.isArray(val) && val.length > 0) {
          const tabId = parseInt(key.replace('tab_media_', ''));
          if (!isNaN(tabId)) {
            const map = new Map();
            for (const item of val) {
              map.set(item.id, item);
            }
            mediaRegistry.set(tabId, map);
            idCounter = Math.max(idCounter, ...Array.from(map.keys()).map(k => parseInt(k.replace('media_', '')) || 0));
          }
        }
      }
    }
  } catch (e) {
    console.warn('[MediaSniff] Failed to initialize media registry from storage:', e);
  }
})();
// ─── Active Background Downloads Registry ────────────────────────────
const activeDownloads = new Map(); // itemId -> taskState
let offscreenCreating = null;
async function ensureOffscreen() {
  if (!(await chrome.offscreen.hasDocument())) {
    if (offscreenCreating) {
      await offscreenCreating;
    } else {
      try {
        offscreenCreating = chrome.offscreen.createDocument({
          url: 'background/offscreen.html',
          reasons: ['BLOBS'],
          justification: 'Media downloading, stream multiplexing, and assembling'
        });
        await offscreenCreating;
      } finally {
        offscreenCreating = null;
      }
    }
  }

  // Verify offscreen ES modules finished loading and listener is attached
  for (let i = 0; i < 25; i++) {
    try {
      const pong = await new Promise((resolve) => {
        chrome.runtime.sendMessage({ type: 'PING_OFFSCREEN' }, (resp) => {
          if (chrome.runtime.lastError) resolve(null);
          else resolve(resp);
        });
      });
      if (pong?.ready) return;
    } catch (_) {}
    await new Promise(r => setTimeout(r, 40));
  }
}

async function dispatchToOffscreen(payload) {
  await ensureOffscreen();
  for (let attempt = 0; attempt < 4; attempt++) {
    const ack = await new Promise((resolve) => {
      chrome.runtime.sendMessage(payload, (resp) => {
        if (chrome.runtime.lastError) {
          resolve({ error: chrome.runtime.lastError.message });
        } else if (resp && resp.received) {
          resolve(resp);
        } else {
          resolve({ error: 'Offscreen document did not acknowledge message' });
        }
      });
    });
    if (ack?.received) return;
    if (attempt < 3) {
      await new Promise(r => setTimeout(r, 100 * (attempt + 1)));
      await ensureOffscreen();
    } else if (ack?.error) {
      throw new Error(ack.error);
    }
  }
}
// ─── Media Detection Patterns ───────────────────────────────────────
const MEDIA_EXTENSIONS = /\.(mp4|webm|mkv|avi|mov|flv|wmv|m4v|3gp|ogv)(\?|#|$)/i;
const AUDIO_EXTENSIONS = /\.(mp3|aac|ogg|opus|flac|wav|m4a|wma)(\?|#|$)/i;
const HLS_EXTENSIONS = /\.(m3u8)(\?|#|$)/i;
const DASH_EXTENSIONS = /\.(mpd)(\?|#|$)/i;
const SUBTITLE_EXTENSIONS = /\.(vtt|srt|ass|ssa|sub|ttml)(\?|#|$)/i;
// Streaming segments — these are chunks, NOT standalone files
const SEGMENT_PATTERNS = /\.(ts|m4s|m4f|cmfv|cmfa|cmft)(\?|#|$)/i;
const SEGMENT_URL_PATTERNS = [
  /\/seg-\d+/i,          // seg-1, seg-2...
  /\/segment\d+/i,       // segment0, segment1...
  /\/chunk-/i,            // chunk-stream
  /\/frag\(/i,            // frag(123)
  /\/range\/\d+/i,       // range/0, range/1...
  /[?&]sq=\d+/i,         // YouTube sq= sequence
  /[?&]range=/i,          // range= param
  /[?&]bytestart=\d+/i,  // Instagram/Facebook bytestart param
  /[?&]byteend=\d+/i,    // Instagram/Facebook byteend param
  /\.ts\?/i,              // .ts with query params (segment)
];
const MEDIA_MIME_TYPES = [
  'video/', 'audio/',
  'application/x-mpegurl', 'application/vnd.apple.mpegurl',
  'application/dash+xml',
  'application/octet-stream'
];
const GOOGLEVIDEO_PATTERN = /\.googlevideo\.com\//i;
const INSTAGRAM_CDN_PATTERN = /(?:cdninstagram\.com|fbcdn\.net)/i;
const IGNORE_PATTERNS = [
  /^chrome-extension:\/\//,
  /^moz-extension:\/\//,
  /google\.com\/recaptcha/i,
  /googletagmanager\.com/i,
  /doubleclick\.net/i,
  /googlesyndication\.com/i,
];
const MIN_CONTENT_LENGTH = 50000; // 50KB minimum for direct audio files
const MIN_VIDEO_LENGTH = 500000; // 500KB minimum for direct video files (VDH 5e5 threshold)
const HEADERS_CACHE_TTL_MS = 10 * 60 * 1000; // 600s cache TTL (VDH Zb parity)
const ALLOWED_CAPTURED_HEADERS = new Set(['referer', 'origin', 'authorization']);

function stripSensitiveMediaFields(item) {
  if (!item || typeof item !== 'object' || !('requestHeaders' in item)) return item;
  const { requestHeaders: _omit, ...rest } = item;
  return rest;
}

function storeRequestHeaders(url, headersArr) {
  if (!url || !Array.isArray(headersArr) || headersArr.length === 0) return;
  const filtered = [];
  for (const h of headersArr) {
    const lower = (h?.name || '').toLowerCase();
    if (!h?.value || !ALLOWED_CAPTURED_HEADERS.has(lower)) continue;
    filtered.push({ name: h.name, value: h.value });
  }
  if (filtered.length === 0) return;

  const now = Date.now();
  const entry = { timeStamp: now, headers: filtered };
  requestHeadersCache.set(url, entry);
  // Bounded cleanup of stale entries
  if (requestHeadersCache.size > 500) {
    for (const [k, v] of requestHeadersCache.entries()) {
      if (now - v.timeStamp > HEADERS_CACHE_TTL_MS) {
        requestHeadersCache.delete(k);
      }
    }
  }
}

function getCapturedRequestHeaders(url) {
  if (!url) return null;
  const now = Date.now();
  const direct = requestHeadersCache.get(url);
  if (direct && now - direct.timeStamp <= HEADERS_CACHE_TTL_MS) {
    return direct.headers;
  }
  const canonical = getCanonicalMediaKey(url);
  for (const [k, v] of requestHeadersCache.entries()) {
    if (now - v.timeStamp > HEADERS_CACHE_TTL_MS) {
      requestHeadersCache.delete(k);
      continue;
    }
    if (getCanonicalMediaKey(k) === canonical) {
      return v.headers;
    }
  }
  return null;
}

function sanitizeDownloadPath(rawPath, fallbackExt = '.mp4') {
  const str = String(rawPath || '').replace(/\\/g, '/');
  const parts = str.split('/').filter(Boolean);
  if (parts.length <= 1) {
    return sanitizeFilename(parts[0] || rawPath, fallbackExt);
  }
  const filePart = sanitizeFilename(parts.pop(), fallbackExt);
  const dirParts = parts
    .map(d => sanitizeFilename(d, ''))
    .filter(d => d && d !== '.' && d !== '..')
    .map(d => d.replace(/\.+$/, '').trim())
    .filter(Boolean);
  return dirParts.length > 0 ? `${dirParts.join('/')}/${filePart}` : filePart;
}

function registerDownloadFilename(url, filename) {
  const clean = sanitizeDownloadPath(filename, '.mp4');
  if (url && clean) {
    pendingDownloadUrlFilenames.set(url, { filename: clean, expiresAt: Date.now() + 120000 });
  }
  return clean;
}

function toAsciiFallbackFilename(filename) {
  const parts = String(filename || '').replace(/\\/g, '/').split('/').filter(Boolean);
  const baseName = parts.pop() || '';
  const m = baseName.match(/(\.[a-z0-9]{2,5})$/i);
  const ext = m ? m[1].toLowerCase() : '.mp4';
  const rawStem = m ? baseName.slice(0, -m[1].length) : baseName;
  let ascii = rawStem
    .replace(/[^A-Za-z0-9 \-().]/g, '')
    .replace(/\s+/g, ' ')
    .trim()
    .replace(/^[\s.]+|[\s.]+$/g, '');
  if (ascii.length > 80) ascii = ascii.slice(0, 80).trim();
  if (!ascii) ascii = `MediaSniff_${Date.now()}`;
  const asciiDirs = parts
    .map(d => d.replace(/[^A-Za-z0-9 \-().]/g, '').replace(/\s+/g, ' ').trim().replace(/^[\s.]+|[\s.]+$/g, '').slice(0, 60))
    .filter(Boolean);
  return asciiDirs.length > 0 ? `${asciiDirs.join('/')}/${ascii}${ext}` : `${ascii}${ext}`;
}

function downloadWithFilename(dlOptions, callback) {
  const cleanName = registerDownloadFilename(dlOptions.url, dlOptions.filename);
  const opts = { ...dlOptions, filename: cleanName, conflictAction: dlOptions.conflictAction || 'uniquify' };
  chrome.downloads.download(opts, (downloadId) => {
    const errMsg = chrome.runtime.lastError?.message || '';
    if (!downloadId && /invalid filename/i.test(errMsg)) {
      const asciiName = registerDownloadFilename(dlOptions.url, toAsciiFallbackFilename(cleanName));
      chrome.downloads.download({ ...opts, filename: asciiName }, (retryId) => {
        const retryErr = retryId ? null : (chrome.runtime.lastError?.message || 'Invalid filename');
        if (retryId && asciiName) {
          pendingDownloadFilenames.set(retryId, asciiName);
          setTimeout(() => pendingDownloadFilenames.delete(retryId), 120000);
        }
        if (callback) callback(retryId, retryErr);
      });
      return;
    }
    const finalErr = downloadId ? null : (errMsg || 'Download failed');
    if (downloadId && cleanName) {
      pendingDownloadFilenames.set(downloadId, cleanName);
      setTimeout(() => pendingDownloadFilenames.delete(downloadId), 120000);
    }
    if (callback) callback(downloadId, finalErr);
  });
}

if (chrome.downloads?.onDeterminingFilename) {
  chrome.downloads.onDeterminingFilename.addListener((downloadItem, suggest) => {
    let resolvedName = pendingDownloadFilenames.get(downloadItem.id);
    if (!resolvedName) {
      const now = Date.now();
      for (const candidateUrl of [downloadItem.url, downloadItem.finalUrl].filter(Boolean)) {
        const entry = pendingDownloadUrlFilenames.get(candidateUrl);
        if (entry && entry.expiresAt >= now) {
          resolvedName = entry.filename;
          pendingDownloadUrlFilenames.delete(candidateUrl);
          break;
        }
      }
    } else {
      pendingDownloadFilenames.delete(downloadItem.id);
    }
    if (resolvedName) {
      suggest({ filename: resolvedName, conflictAction: 'uniquify' });
    }
  });
}

// ─── Request Monitoring ─────────────────────────────────────────────
try {
  chrome.webRequest.onSendHeaders.addListener(
    (details) => {
      if (details.tabId >= 0 && details.requestHeaders) {
        storeRequestHeaders(details.url, details.requestHeaders);
      }
    },
    { urls: ['<all_urls>'], types: ['media', 'xmlhttprequest', 'other', 'main_frame', 'sub_frame'] },
    ['requestHeaders', 'extraHeaders']
  );
} catch (_) {
  chrome.webRequest.onSendHeaders.addListener(
    (details) => {
      if (details.tabId >= 0 && details.requestHeaders) {
        storeRequestHeaders(details.url, details.requestHeaders);
      }
    },
    { urls: ['<all_urls>'], types: ['media', 'xmlhttprequest', 'other', 'main_frame', 'sub_frame'] },
    ['requestHeaders']
  );
}
chrome.webRequest.onCompleted.addListener(
  handleRequest,
  { urls: ['<all_urls>'], types: ['media', 'xmlhttprequest', 'other'] },
  ['responseHeaders']
);
chrome.webRequest.onBeforeRequest.addListener(
  (details) => {
    if (GOOGLEVIDEO_PATTERN.test(details.url)) {
      handleRequest(details);
    }
  },
  { urls: ['<all_urls>'] }
);
console.log('[MediaSniff SW] Initialized and listening for webRequest');
const inFlightRequests = new Set();
async function handleRequest(details) {
  await storageInitPromise;
  // Skip extension/internal requests
  if (details.tabId < 0) {
    if (details.initiator && details.initiator.startsWith('chrome-extension://')) return;
    if (!GOOGLEVIDEO_PATTERN.test(details.url)) return;
    for (const [tId, map] of mediaRegistry.entries()) {
      if (Array.from(map.values()).some(m => m.source === 'youtube')) {
        details.tabId = tId;
        break;
      }
    }
    if (details.tabId < 0) {
      for (const [tId, origin] of tabLastOrigin.entries()) {
        if (origin.includes('youtube.com')) {
          details.tabId = tId;
          break;
        }
      }
    }
    if (details.tabId < 0) return;
  }
  if (IGNORE_PATTERNS.some(p => p.test(details.url))) return;
  if (details.type === 'image' || details.type === 'stylesheet' || details.type === 'font') return;

  const reqKey = `${details.tabId}_${details.url}_${details.responseHeaders ? 'completed' : 'before'}`;
  if (inFlightRequests.has(reqKey)) return;
  inFlightRequests.add(reqKey);
  setTimeout(() => inFlightRequests.delete(reqKey), 4000);

  let url = details.url;
  const headers = parseHeaders(details.responseHeaders);
  const contentType = (headers['content-type'] || '').toLowerCase();
  const contentLength = parseInt(headers['content-length']) || 0;
  let mediaType = null;
  let streamType = 'direct';
  let mimeType = contentType.split(';')[0].trim();
  // 0. Check for YouTube/Google Video streams (Three-Case Classification)
  if (GOOGLEVIDEO_PATTERN.test(url)) {
    try {
      const urlObj = new URL(url);
      const urlParams = urlObj.searchParams;

      // ─── Case B: Non-media / internal YouTube requests (ads, tracking, pings) ───
      const isAd = urlParams.get('ctier') === 'A' ||
                   urlParams.has('adformat') ||
                   urlParams.has('ad_type') ||
                   urlParams.get('sparams')?.includes('adformat') ||
                   url.includes('&adformat=') ||
                   url.includes('?adformat=') ||
                   url.includes('&ctier=A') ||
                   url.includes('?ctier=A');

      if (isAd) {
        return; // Ads discarded completely
      }

      const itagHeights = {
        401: 2160, 313: 2160, 315: 2160, 272: 2160, 266: 2160, 337: 2160, 701: 2160, 555: 2160,
        400: 1440, 308: 1440, 271: 1440, 336: 1440, 700: 1440, 554: 1440,
        137: 1080, 248: 1080, 399: 1080, 335: 1080, 303: 1080, 299: 1080, 553: 1080,
        136: 720, 247: 720, 398: 720, 22: 720, 302: 720, 298: 720, 552: 720,
        135: 480, 244: 480, 397: 480, 551: 480,
        134: 360, 243: 360, 396: 360, 18: 360, 550: 360,
        133: 240, 242: 240, 395: 240,
        160: 144, 278: 144, 394: 144
      };

      const isHls = HLS_EXTENSIONS.test(url) || contentType.includes('mpegurl');
      const isDash = DASH_EXTENSIONS.test(url) || contentType.includes('dash');
      const itag = urlParams.get('itag') || '';
      const mime = urlParams.get('mime') || contentType || '';

      const itagNum = parseInt(itag, 10);
      const isMp4AudioItag = [140, 139, 141].includes(itagNum);
      const isWebmAudioItag = [251, 250, 249].includes(itagNum);
      const isAudioItag = isMp4AudioItag || isWebmAudioItag;

      const isMp4AudioMime = mime.includes('audio/mp4') || mime.includes('audio/m4a') || mime.includes('audio/aac');
      const isWebmAudioMime = mime.includes('audio/webm') || mime.includes('audio/opus');
      const isAudioMime = mime.startsWith('audio/') || isMp4AudioMime || isWebmAudioMime;

      const isAudio = isAudioItag || isAudioMime;
      const isMp4Audio = isMp4AudioItag || isMp4AudioMime || (isAudio && !isWebmAudioItag && !isWebmAudioMime);
      const isWebmAudio = isWebmAudioItag || isWebmAudioMime;

      const isVideo = !isAudio && ((mime.startsWith('video/') && !mime.startsWith('audio/')) || Boolean(itagHeights[itagNum]) || [137, 136, 135, 134, 133, 160, 248, 247, 244, 243, 242, 278, 399, 398, 397, 396, 395, 394, 18, 22].includes(itagNum));

      if (!isHls && !isDash && !isVideo && !isAudio) {
        return; // Non-media internal googlevideo request ignored
      }

      // Clean URL: strip range, sq, rn, rbuf, and (if not signed in sparams) ump/srfvp
      const sparamsSet = new Set((urlParams.get('sparams') || '').split(',').map(s => s.trim()).filter(Boolean));
      const stripKeys = ['range', 'sq', 'rn', 'rbuf'];
      if (!sparamsSet.has('ump')) stripKeys.push('ump');
      if (!sparamsSet.has('srfvp')) stripKeys.push('srfvp');
      const stripRegex = new RegExp(`([?&])(?:${stripKeys.join('|')})=[^&#]*`, 'g');
      const cleanUrl = url
        .replace(stripRegex, (m, p) => p === '?' ? '?' : '')
        .replace(/\?&/, '?')
        .replace(/\?(?=#|$)/, '');

      const tabMedia = getTabMedia(details.tabId);
      const tabOrigin = tabLastOrigin.get(details.tabId) || '';
      const tabTitle = tabLastTitle.get(details.tabId) || '';

      // Determine active YouTube video ID strictly from valid watch/shorts/live page URLs
      let activeVideoId = getActiveYouTubeVideoId(tabOrigin)
        || getActiveYouTubeVideoId(details.documentUrl)
        || getActiveYouTubeVideoId(details.initiator);

      // If activeVideoId not cached, check current live tab URL
      if (!activeVideoId && details.tabId >= 0) {
        try {
          const tab = await chrome.tabs.get(details.tabId);
          if (tab?.url) {
            tabLastOrigin.set(details.tabId, tab.url);
            if (tab.title) tabLastTitle.set(details.tabId, tab.title);
            activeVideoId = getActiveYouTubeVideoId(tab.url);
          }
        } catch (_) {}
      }

      // Also check if an active YouTube item already exists on this tab or any tab
      let existingYt = Array.from(tabMedia.values()).find(m => m.source === 'youtube' && m.youtubeId);
      if (!existingYt && mediaRegistry.size > 0) {
        for (const map of mediaRegistry.values()) {
          const cand = Array.from(map.values()).find(m => m.source === 'youtube' && m.youtubeId);
          if (cand) {
            existingYt = cand;
            break;
          }
        }
      }
      if (!activeVideoId && existingYt) {
        activeVideoId = existingYt.youtubeId;
      }

      // Check pending YouTube records for this tab
      if (!activeVideoId) {
        for (const k of pendingYouTubeVideo.keys()) {
          if (k.startsWith(`${details.tabId}_`)) {
            const cand = k.slice(`${details.tabId}_`.length);
            if (cand && cand !== 'active') {
              activeVideoId = cand;
              break;
            }
          }
        }
      }
      if (!activeVideoId) {
        for (const k of pendingYouTubeAudio.keys()) {
          if (k.startsWith(`${details.tabId}_`)) {
            const cand = k.slice(`${details.tabId}_`.length);
            if (cand && cand !== 'active') {
              activeVideoId = cand;
              break;
            }
          }
        }
      }

      // If still not found and URL has valid docid parameter
      if (!activeVideoId && urlParams.get('docid')) {
        const d = urlParams.get('docid');
        if (/^[a-zA-Z0-9_-]{11}$/.test(d)) {
          activeVideoId = d;
        }
      }

      // If no valid active video identity exists on the tab, do NOT create or process YouTube media
      if (!activeVideoId && !isAudio) {
        return;
      }

      // For video requests, enforce strict docid matching to reject ads/stray videos
      const docId = urlParams.get('docid') || '';
      if (isVideo && docId && docId !== activeVideoId) {
        return; // Request belongs to another video/ad, ignore it
      }

      const formatHeight = itagHeights[itagNum] || (urlParams.get('lmt') ? 1080 : 720);
      const heightStr = String(formatHeight);

      // Quality ranking for audio itags: 141 > 140 > 139 for MP4; 251 > 250 > 249 for WebM
      const itagRanks = { 141: 300, 140: 200, 139: 100, 251: 250, 250: 150, 249: 50 };
      const incomingAudioRank = itagRanks[itagNum] || 100;

      // Harvest live BotGuard PO token (`pot=`) from any YouTube videoplayback request on this tab
      const capturedPot = urlParams.get('pot');
      if (capturedPot && capturedPot.length >= 20) {
        pendingYouTubePoTokens.set(details.tabId, {
          poToken: capturedPot,
          videoId: docId || activeVideoId || null
        });
      }

      // ─── Case A: Request belongs to an already-known active YouTube item ───
      let ytItem = existingYt || Array.from(tabMedia.values()).find(m => 
        m.source === 'youtube' && (m.youtubeId === activeVideoId || !m.youtubeId)
      );

      if (ytItem) {
        if (capturedPot && capturedPot.length >= 20) {
          ytItem.poToken = capturedPot;
        }
        if (!ytItem.directVideoUrls) ytItem.directVideoUrls = {};
        if (!ytItem.directAudioUrls) ytItem.directAudioUrls = {};

        if (isVideo) {
          ytItem.directVideoUrls[heightStr] = cleanUrl;
          ytItem.directVideoUrls['default'] = cleanUrl;
          ytItem.videoUrl = cleanUrl;

          // Buffer in pendingYouTubeVideo
          let pendingV = pendingYouTubeVideo.get(`${details.tabId}_${activeVideoId || 'active'}`) || {};
          pendingV[heightStr] = cleanUrl;
          pendingV['default'] = cleanUrl;
          pendingYouTubeVideo.set(`${details.tabId}_${activeVideoId || 'active'}`, pendingV);
          if (activeVideoId) {
            pendingYouTubeVideo.set(`${details.tabId}_${activeVideoId}`, pendingV);
          }

          if (!ytItem.availableQualities) ytItem.availableQualities = [];
          if (!ytItem.availableQualities.some(q => q.height === formatHeight)) {
            ytItem.availableQualities.push({
              label: `${formatHeight}p`,
              height: formatHeight,
              width: 0,
              bitrate: parseInt(urlParams.get('bitrate')) || 0,
              itag: itagNum || 0
            });
            ytItem.availableQualities.sort((a, b) => (b.height || 0) - (a.height || 0));
          }
        } else if (isAudio) {
          let pendingA = pendingYouTubeAudio.get(`${details.tabId}_${activeVideoId || 'active'}`) || {};

          if (isMp4Audio) {
            let shouldUpdate = true;
            if (ytItem.directAudioUrls.mp4) {
              try {
                const u = new URL(ytItem.directAudioUrls.mp4);
                const exItag = parseInt(u.searchParams.get('itag'), 10);
                if ((itagRanks[exItag] || 100) > incomingAudioRank) shouldUpdate = false;
              } catch (_) {}
            }
            if (shouldUpdate) {
              ytItem.directAudioUrls.mp4 = cleanUrl;
              ytItem.directAudioUrls.default = cleanUrl;
              ytItem.audioUrl = cleanUrl;
              pendingA.mp4 = cleanUrl;
              pendingA.default = cleanUrl;
            }
          } else if (isWebmAudio) {
            let shouldUpdate = true;
            if (ytItem.directAudioUrls.webm) {
              try {
                const u = new URL(ytItem.directAudioUrls.webm);
                const exItag = parseInt(u.searchParams.get('itag'), 10);
                if ((itagRanks[exItag] || 100) > incomingAudioRank) shouldUpdate = false;
              } catch (_) {}
            }
            if (shouldUpdate) {
              ytItem.directAudioUrls.webm = cleanUrl;
              if (!ytItem.directAudioUrls.default || !ytItem.directAudioUrls.mp4) {
                ytItem.directAudioUrls.default = cleanUrl;
              }
              if (!ytItem.audioUrl) {
                ytItem.audioUrl = cleanUrl;
              }
              pendingA.webm = cleanUrl;
              if (!pendingA.default || !pendingA.mp4) pendingA.default = cleanUrl;
            }
          }

          pendingYouTubeAudio.set(`${details.tabId}_${activeVideoId || 'active'}`, pendingA);
          if (activeVideoId) {
            pendingYouTubeAudio.set(`${details.tabId}_${activeVideoId}`, pendingA);
          }

          console.log('[YT AUDIO RUNTIME CAPTURE]', {
            tabId: details.tabId,
            activeVideoId: activeVideoId || null,
            requestVideoId: urlParams.get('id') || '',
            docid: docId || '',
            itag: itagNum,
            mime,
            matchedItemId: ytItem.id,
            attached: true,
            buffered: true
          });

          console.log('[YT ITEM AFTER AUDIO]', {
            itemId: ytItem.id,
            youtubeId: ytItem.youtubeId,
            directAudioKeys: Object.keys(ytItem.directAudioUrls || {}),
            hasMp4Audio: Boolean(ytItem.directAudioUrls?.mp4),
            hasWebmAudio: Boolean(ytItem.directAudioUrls?.webm),
            hasAudioUrl: Boolean(ytItem.audioUrl)
          });
        }
        notifyPopup(details.tabId);
        return;
      }

      // If YouTube item does not exist yet and this is an audio request:
      // Store in pendingYouTubeAudio so it is merged when video / YOUTUBE_DATA arrives.
      // Do NOT create an audio-only card or a second YouTube card.
      if (isAudio) {
        let pendingA = pendingYouTubeAudio.get(`${details.tabId}_${activeVideoId || 'active'}`) || {};
        if (isMp4Audio) {
          let shouldUpdate = true;
          if (pendingA.mp4) {
            try {
              const u = new URL(pendingA.mp4);
              const exItag = parseInt(u.searchParams.get('itag'), 10);
              if ((itagRanks[exItag] || 100) > incomingAudioRank) shouldUpdate = false;
            } catch (_) {}
          }
          if (shouldUpdate) {
            pendingA.mp4 = cleanUrl;
            pendingA.default = cleanUrl;
          }
        } else if (isWebmAudio) {
          let shouldUpdate = true;
          if (pendingA.webm) {
            try {
              const u = new URL(pendingA.webm);
              const exItag = parseInt(u.searchParams.get('itag'), 10);
              if ((itagRanks[exItag] || 100) > incomingAudioRank) shouldUpdate = false;
            } catch (_) {}
          }
          if (shouldUpdate) {
            pendingA.webm = cleanUrl;
            if (!pendingA.default || !pendingA.mp4) pendingA.default = cleanUrl;
          }
        }
        pendingYouTubeAudio.set(`${details.tabId}_${activeVideoId || 'active'}`, pendingA);
        if (activeVideoId) {
          pendingYouTubeAudio.set(`${details.tabId}_${activeVideoId}`, pendingA);
        }

        console.log('[YT AUDIO RUNTIME CAPTURE]', {
          tabId: details.tabId,
          activeVideoId: activeVideoId || null,
          requestVideoId: urlParams.get('id') || '',
          docid: docId || '',
          itag: itagNum,
          mime,
          matchedItemId: null,
          attached: false,
          buffered: true
        });
        return;
      }

      // ─── Case C: Real downloadable video request before YOUTUBE_DATA arrives ───
      let cleanTitle = '';
      if (tabTitle) {
        cleanTitle = tabTitle
          .replace(/\s*[-–—|]\s*(YouTube|Vimeo).*$/i, '')
          .replace(/[<>:"/\\|?*\x00-\x1f]/g, '')
          .trim();
      }
      if (!cleanTitle || cleanTitle.toLowerCase() === 'youtube') {
        cleanTitle = `YouTube Video ${activeVideoId}`;
      }

      // Buffer this video
      let pendingV = pendingYouTubeVideo.get(`${details.tabId}_${activeVideoId}`) || {};
      pendingV[heightStr] = cleanUrl;
      pendingV['default'] = cleanUrl;
      pendingYouTubeVideo.set(`${details.tabId}_${activeVideoId}`, pendingV);

      // Merge buffered audio if any
      const pendingAudio = pendingYouTubeAudio.get(`${details.tabId}_${activeVideoId}`) || pendingYouTubeAudio.get(`${details.tabId}_active`) || {};

      const id = `media_${++idCounter}`;
      const fallbackItem = {
        id,
        url: `https://www.youtube.com/watch?v=${activeVideoId}`,
        type: 'video',
        streamType: (isHls || isDash) ? (isHls ? 'hls' : 'dash') : 'direct',
        mimeType: mime || 'video/mp4',
        contentLength: contentLength || 0,
        sizeLabel: 'YouTube',
        filename: cleanTitle,
        quality: `${heightStr}p`,
        variants: [],
        audioRenditions: [],
        subtitles: [],
        isEncrypted: false,
        isLive: false,
        totalDuration: 0,
        segmentCount: 0,
        parsed: true,
        source: 'youtube',
        youtubeId: activeVideoId,
        thumbnail: `https://i.ytimg.com/vi/${activeVideoId}/hqdefault.jpg`,
        directVideoUrls: { [heightStr]: cleanUrl, default: cleanUrl },
        directAudioUrls: { ...pendingAudio },
        videoUrl: cleanUrl,
        audioUrl: pendingAudio.mp4 || pendingAudio.default || pendingAudio.webm || null,
        availableQualities: [{
          label: `${heightStr}p`,
          height: formatHeight,
          width: 0,
          bitrate: parseInt(urlParams.get('bitrate')) || 0,
          itag: itagNum || 0
        }],
        timestamp: Date.now()
      };

      console.log('[YT ITEM AFTER AUDIO]', {
        itemId: fallbackItem.id,
        youtubeId: fallbackItem.youtubeId,
        directAudioKeys: Object.keys(fallbackItem.directAudioUrls || {}),
        hasMp4Audio: Boolean(fallbackItem.directAudioUrls?.mp4),
        hasWebmAudio: Boolean(fallbackItem.directAudioUrls?.webm),
        hasAudioUrl: Boolean(fallbackItem.audioUrl)
      });

      tabMedia.set(id, fallbackItem);
      updateBadge(details.tabId);
      notifyPopup(details.tabId);
      return;
    } catch (e) {
      console.warn('[MediaSniff] Error handling googlevideo request:', e.message);
    }
    return;
  }
  // 0b. Check for Vimeo player config
  else if (url.includes('player.vimeo.com/video/') && url.includes('/config')) {
    try {
      // Referer must be set via declarativeNetRequest
      const resp = await fetch(url, { credentials: 'include' });
      if (resp.ok) {
        const config = await resp.json();
        await processVimeoConfig(config, details.tabId, details.initiator || url);
      }
    } catch (e) {
      console.warn('[MediaSniff] Error processing Vimeo config request:', e.message);
    }
    return;
  }
  // 0c. Check for Instagram / Facebook CDN streams
  else if (INSTAGRAM_CDN_PATTERN.test(url)) {
    handleInstagramCdnRequest(details, url, headers, contentType, contentLength);
    return;
  }
  // ─── Intercept individual streaming segments before manifest/media regexes ────
  const isSegment = SEGMENT_PATTERNS.test(url) || SEGMENT_URL_PATTERNS.some(p => p.test(url)) || contentType.includes('mp2t');
  if (isSegment) {
    handleSegmentRequest(details, url, contentType);
    return;
  }
  // 1. Check for HLS manifest
  else if (
    HLS_EXTENSIONS.test(url) ||
    url.toLowerCase().includes('master.json') ||
    contentType.includes('mpegurl') ||
    contentType.includes('x-mpegurl')
  ) {
    mediaType = 'stream';
    streamType = 'hls';
    mimeType = url.includes('master.json') ? 'application/json' : 'application/x-mpegurl';
  }
  // 2. Check for DASH manifest
  else if (DASH_EXTENSIONS.test(url) || contentType.includes('dash+xml')) {
    mediaType = 'stream';
    streamType = 'dash';
    mimeType = 'application/dash+xml';
  }
  const contentRangeTotal = parseContentRangeTotal(headers['content-range']);
  const effectiveLength = contentRangeTotal || contentLength;
  const isRangeUrl = /[?&](?:bytestart|byteend|range|sq)=/i.test(url);
  const tabMedia = getTabMedia(details.tabId);
  const hasManifestOnTab = Array.from(tabMedia.values()).some(
    m => m.streamType === 'hls' || m.streamType === 'dash' || (m.variants && m.variants.length > 0)
  );

  // 3. Check for direct video files
  if (MEDIA_EXTENSIONS.test(url) || contentType.startsWith('video/')) {
    const isSmallChunk = isRangeUrl || (
      (headers['content-range'] || details.statusCode === 206) &&
      (!contentRangeTotal || contentRangeTotal < MIN_VIDEO_LENGTH) &&
      contentLength > 0 && contentLength < MIN_VIDEO_LENGTH
    );
    const passesSize = effectiveLength >= MIN_VIDEO_LENGTH ||
      (effectiveLength === 0 && contentType.startsWith('video/') && !isRangeUrl && !hasManifestOnTab);
    if (!isSmallChunk && passesSize) {
      mediaType = 'video';
    }
  }
  // 4. Check for audio files
  else if (AUDIO_EXTENSIONS.test(url) || contentType.startsWith('audio/')) {
    const isSmallChunk = isRangeUrl || (
      (headers['content-range'] || details.statusCode === 206) &&
      (!contentRangeTotal || contentRangeTotal < MIN_CONTENT_LENGTH) &&
      contentLength > 0 && contentLength < MIN_CONTENT_LENGTH
    );
    const passesSize = effectiveLength >= MIN_CONTENT_LENGTH ||
      (effectiveLength === 0 && contentType.startsWith('audio/') && !isRangeUrl && !hasManifestOnTab);
    if (!isSmallChunk && passesSize) {
      mediaType = 'audio';
    }
  }
  // 5. Check for subtitle/caption files
  else if (SUBTITLE_EXTENSIONS.test(url) || contentType.includes('text/vtt') || contentType.includes('application/x-subrip')) {
    mediaType = 'subtitle';
    streamType = 'direct';
    mimeType = contentType || 'text/vtt';
  }
  if (!mediaType) return;

  // Platform gating (VDH sD pattern): avoid duplicate generic cards on specialized platforms
  try {
    const reqUrlObj = new URL(url);
    if (reqUrlObj.hostname.includes('youtube.com') || reqUrlObj.hostname.includes('youtu.be')) {
      return;
    }
  } catch (_) {}

  const tabOriginUrl = tabLastOrigin.get(details.tabId) || details.initiator || details.documentUrl || '';
  if (
    tabOriginUrl.includes('youtube.com') ||
    tabOriginUrl.includes('youtu.be') ||
    tabOriginUrl.includes('instagram.com')
  ) {
    return;
  }
  if (
    mediaType !== 'subtitle' &&
    Array.from(tabMedia.values()).some(m => m.source === 'vimeo' && m.variants?.length > 0) &&
    (tabOriginUrl.includes('vimeo.com') || url.includes('vimeocdn.com'))
  ) {
    return;
  }

  // Skip if URL already belongs to an existing master playlist's child variants/audio/subtitles
  const isKnownMasterChild = Array.from(tabMedia.values()).some(m => {
    if (!m.variants?.length) return false;
    try {
      const uOriginPath = new URL(url).origin + new URL(url).pathname;
      const matchesChild = (childUrl) => {
        if (!childUrl) return false;
        if (childUrl === url) return true;
        try {
          const cu = new URL(childUrl);
          return (cu.origin + cu.pathname) === uOriginPath;
        } catch { return false; }
      };
      return m.variants.some(v => matchesChild(v.url)) ||
        m.audioRenditions?.some(a => matchesChild(a.url || a.uri)) ||
        m.subtitles?.some(s => matchesChild(s.url));
    } catch { return false; }
  });
  if (isKnownMasterChild) return;

  // Deduplicate exact URL or same origin+pathname (refreshing stale/expiring CDN query tokens
  // on the existing item instead of spawning 100+ duplicate cards for Wistia/HLS ABR playlists).
  const baseUrl = getBaseUrl(url);
  const canonicalKey = getCanonicalMediaKey(url);
  const existingMatch = Array.from(tabMedia.values()).find(m => {
    if (m.url === url) return true;
    if (getCanonicalMediaKey(m.url) === canonicalKey || getBaseUrl(m.url) === baseUrl) return true;
    if (m.variants && m.variants.some(v => v.url === url || getCanonicalMediaKey(v.url) === canonicalKey || getBaseUrl(v.url) === baseUrl)) return true;
    if (m.audioRenditions && m.audioRenditions.some(a => a.url === url || getCanonicalMediaKey(a.url) === canonicalKey || getBaseUrl(a.url) === baseUrl)) return true;
    if (m.subtitles && m.subtitles.some(s => s.url === url || getCanonicalMediaKey(s.url) === canonicalKey || getBaseUrl(s.url) === baseUrl)) return true;
    return false;
  });
  if (existingMatch) {
    let changed = false;
    if (existingMatch.url !== url && getBaseUrl(existingMatch.url) === baseUrl) {
      // Refresh token on existing item so it always holds the newest live query signature
      existingMatch.url = url;
      changed = true;
    }
    const reqHdrs = getCapturedRequestHeaders(url);
    if (reqHdrs) {
      existingMatch.requestHeaders = reqHdrs;
      changed = true;
    }
    if (changed) debouncedPersist(details.tabId);
    return;
  }

  const dispFilename = parseContentDisposition(headers['content-disposition']);
  const detectedExt = mimeToExtension(mimeType);
  let urlFilename = dispFilename || extractFilename(url, mimeType);
  if (dispFilename && detectedExt && !/\.[a-z0-9]{2,5}$/i.test(urlFilename)) {
    urlFilename += `.${detectedExt}`;
  } else if (!dispFilename && detectedExt && !/\.[a-z0-9]{2,5}$/i.test(urlFilename) && streamType === 'direct') {
    urlFilename += `.${detectedExt}`;
  }

  const tabMeta = tabLastMeta.get(details.tabId);
  const rawTabTitle = tabLastTitle.get(details.tabId);
  const resolvedPageTitle = [tabMeta?.title, rawTabTitle].find(t => t && !isBoilerplateTitle(t)) || null;
  const capturedReqHeaders = getCapturedRequestHeaders(url);
  const id = `media_${++idCounter}`;
  const item = {
    id,
    url,
    type: mediaType,
    streamType,
    mimeType,
    contentLength: effectiveLength,
    sizeLabel: formatSize(effectiveLength),
    filename: urlFilename,
    contentDispositionFilename: dispFilename || null,
    title: dispFilename || resolvedPageTitle || null,
    metaTitle: resolvedPageTitle || null,
    thumbnail: tabMeta?.thumbnail || null,
    quality: streamType === 'hls' ? 'HLS Stream' : streamType === 'dash' ? 'DASH Stream' : null,
    variants: [],
    audioRenditions: [],
    subtitles: [],
    isEncrypted: false,
    isLive: false,
    totalDuration: 0,
    segmentCount: 0,
    parsed: false,
    referer: details.initiator || details.documentUrl || null,
    requestHeaders: capturedReqHeaders || null,
    source: (url.includes('youtube.com') || url.includes('googlevideo.com')) ? 'youtube' : undefined,
    pageUrl: (url.includes('youtube.com') || url.includes('googlevideo.com')) ? (details.initiator || details.documentUrl || null) : undefined,
    timestamp: Date.now()
  };
  // For subtitle files, extract format info
  if (mediaType === 'subtitle') {
    const ext = url.match(/\.(vtt|srt|ass|ssa|sub|ttml)/i);
    item.quality = ext ? ext[1].toUpperCase() + ' Subtitle' : 'Subtitle';
    item.subtitleFormat = ext ? ext[1].toLowerCase() : 'vtt';
  }
  // Register media item immediately so it is instantly visible in the popup (0ms delay)
  tabMedia.set(id, item);
  pruneDuplicateTabMedia(details.tabId, item);
  updateBadge(details.tabId);
  notifyPopup(details.tabId);

  // Parse streaming manifests asynchronously in the background without blocking detection
  if (streamType === 'hls' || streamType === 'dash') {
    (async () => {
      try {
        const manifestContent = await fetchManifest(url, item.referer, item.requestHeaders);
        if (manifestContent) {
          if (streamType === 'hls') {
            await parseHLSManifest(item, manifestContent, url, details.tabId);
          } else {
            await parseDASHManifest(item, manifestContent, url, details.tabId);
          }
          item.parsed = true;
          if (tabMedia.has(id)) {
            tabMedia.set(id, item);
            pruneDuplicateTabMedia(details.tabId, item);
          }
          updateBadge(details.tabId);
          notifyPopup(details.tabId);
        }
      } catch (err) {
        console.warn(`[MediaSniff] Background parse for ${streamType} manifest completed with note:`, err.message);
      }
    })();
  }
}

function parseInstagramDash(dashXml) {
  const dashVariants = [];
  const dashAudio = [];
  if (!dashXml || typeof dashXml !== 'string') return { dashVariants, dashAudio };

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

function mergeInstagramFormats(videoVersions = [], dashVariants = [], dashAudio = []) {
  // Filter out any 0x0 stubs
  const validProg = (videoVersions || []).filter(v => v.url && ((v.width || 0) > 0 || (v.height || 0) > 0));
  const progCandidates = (validProg.length > 0 ? validProg : (videoVersions || []).filter(v => v.url)).map(v => ({
    url: v.url,
    width: v.width || 0,
    height: v.height || 0,
    bandwidth: 0,
    isDirect: true,
    isDash: false,
    codecs: null
  }));

  const dashCandidates = (dashVariants || []).filter(v => v.url).map(v => ({
    url: v.url,
    width: v.width || 0,
    height: v.height || 0,
    bandwidth: v.bandwidth || 0,
    isDirect: false,
    isDash: true,
    codecs: v.codecs || null
  }));

  // 1. Determine maximum resolution across BOTH progressive and DASH
  // 2. Prefer progressive ONLY when it provides that maximum
  const allCandidates = [...progCandidates, ...dashCandidates];
  allCandidates.sort((a, b) => {
    const areaA = a.width * a.height;
    const areaB = b.width * b.height;
    if (areaB !== areaA) return areaB - areaA;
    if (b.height !== a.height) return b.height - a.height;
    // Prefer progressive when resolution is identical
    if (a.isDirect && !b.isDirect) return -1;
    if (!a.isDirect && b.isDirect) return 1;
    return (b.bandwidth || 0) - (a.bandwidth || 0);
  });

  // Deduplicate by resolution (keeping highest quality / progressive)
  const seenRes = new Set();
  const variants = [];
  for (const c of allCandidates) {
    const resKey = `${c.width}x${c.height}`;
    if (c.width > 0 && c.height > 0) {
      if (seenRes.has(resKey)) continue;
      seenRes.add(resKey);
    }
    const label = c.height ? `${c.height}p` : 'HD Video';
    variants.push({
      url: c.url,
      resolution: (c.width > 0 && c.height > 0) ? `${c.width}x${c.height}` : null,
      width: c.width,
      height: c.height,
      bandwidth: c.bandwidth,
      label,
      isDirect: c.isDirect,
      isDash: c.isDash,
      codecs: c.codecs
    });
  }

  const audioRenditions = (dashAudio || []).map((a, i) => ({
    url: a.url,
    name: `Audio Track ${i + 1}`,
    language: 'und',
    bandwidth: a.bandwidth || 0,
    codecs: a.codecs || '',
    label: 'Default Audio',
    isDash: true
  }));

  return { variants, audioRenditions };
}

function handleInstagramCdnRequest(details, url, headers, contentType, contentLength) {
  // Never overwrite canonical extracted URLs with random live playback CDN chunks
  return;
}

function handleSegmentRequest(details, url, contentType) {
  if (details.tabId < 0) return;
  const tabMedia = getTabMedia(details.tabId);
  const segUrl = url;

  // VDH dD() rule: NEVER create standalone cards for raw .ts/.m4s/.m2ts/range segments.
  // Only attach segment URLs if a non-master HLS playlist card already owns the CDN host/path.
  for (const m of tabMedia.values()) {
    if (m.streamType === 'hls' && (!m.variants || m.variants.length === 0)) {
      try {
        const segHost = new URL(segUrl).hostname;
        const streamHost = new URL(m.url).hostname;
        if (segHost === streamHost) {
          if (!m.segments) m.segments = [];
          if (!m.segments.includes(segUrl)) {
            m.segments.push(segUrl);
            m.segmentCount = m.segments.length;
            if (!m.quality || m.quality === 'HLS Stream') m.quality = `${m.segments.length} segments`;
            updateBadge(details.tabId);
            notifyPopup(details.tabId, 5000);
          }
          return;
        }
      } catch (_) {}
    }
  }
}

async function tryUpgradeSegmentToPlaylist(item, segUrl, tabId) {
  let u;
  try { u = new URL(segUrl); } catch (_) { return; }
  const query = u.search || '';
  const candidates = [];

  const addCandidate = (candUrl) => {
    try {
      const full = new URL(candUrl).href;
      if (full !== segUrl && !candidates.includes(full)) candidates.push(full);
    } catch (_) {}
  };

  // 1. Domain/Path-specific patterns (Vimeo / Akamai / CDNs)
  if (segUrl.includes('vimeocdn.com') || segUrl.includes('vimeo')) {
    const p = u.pathname;
    const cleanCand = (newPath) => u.origin + newPath + query;
    if (p.includes('/avf/')) {
      addCandidate(cleanCand(p.replace(/\/avf\/.*$/, '/master.json')));
      addCandidate(cleanCand(p.replace(/\/avf\/.*$/, '/master.m3u8')));
      addCandidate(cleanCand(p.replace(/\/avf\/.*$/, '/playlist.m3u8')));
      addCandidate(cleanCand(p.replace(/\/[^/]+\/avf\/.*$/, '/master.json')));
      addCandidate(cleanCand(p.replace(/\/[^/]+\/avf\/.*$/, '/master.m3u8')));
    }
    if (p.includes('/v2/playlist/av/') || p.includes('/playlist/av/')) {
      addCandidate(cleanCand(p.replace(/\/(?:v2\/)?playlist\/av\/.*$/, '/master.json')));
      addCandidate(cleanCand(p.replace(/\/(?:v2\/)?playlist\/av\/.*$/, '/master.m3u8')));
      addCandidate(cleanCand(p.replace(/\/(?:v2\/)?playlist\/av\/.*$/, '/playlist.m3u8')));
    }
    if (p.includes('/parcel/video/') || p.includes('/parcel/audio/')) {
      addCandidate(cleanCand(p.replace(/\/parcel\/(?:video|audio)\/.*$/, '/master.json')));
      addCandidate(cleanCand(p.replace(/\/parcel\/(?:video|audio)\/.*$/, '/master.m3u8')));
      addCandidate(cleanCand(p.replace(/\/parcel\/(?:video|audio)\/.*$/, '/playlist.m3u8')));
    }
  }

  // 2. Universal relative candidates for ANY HLS stream
  const relativeTemplates = [
    'playlist.m3u8',
    'master.m3u8',
    'index.m3u8',
    'live.m3u8',
    '../playlist.m3u8',
    '../master.m3u8',
    '../index.m3u8',
    '../../playlist.m3u8',
    '../../master.m3u8',
    '../../index.m3u8',
    '../../../master.m3u8',
    '../../../master.json'
  ];

  for (const rel of relativeTemplates) {
    try {
      const cand = new URL(rel + query, segUrl).href;
      addCandidate(cand);
    } catch (_) {}
  }

  for (const cand of candidates) {
    try {
      const content = await fetchManifest(cand, item.referer);
      if (content && (content.includes('#EXT-X-STREAM-INF') || content.includes('#EXTM3U') || content.trim().startsWith('{'))) {
        await parseHLSManifest(item, content, cand, tabId);
        item.url = cand;
        item.parsed = true;
        if (item.variants?.length > 0) {
          item.quality = item.variants[0].label;
          item.isLive = false;
        }
        const tabMedia = getTabMedia(tabId);
        if (tabMedia.has(item.id)) {
          tabMedia.set(item.id, item);
        }
        updateBadge(tabId);
        notifyPopup(tabId);
        break;
      }
    } catch (_) {}
  }
}
// ─── HLS Manifest Parsing ───────────────────────────────────────────
async function estimateHLSVariantSizeBytes(variant, parsedMedia, totalDuration, referer = null, requestHeaders = null) {
  const segs = parsedMedia?.segments || variant?.segments || [];
  if (segs.length > 0) {
    let byteRangeTotal = 0;
    let byteRangeCount = 0;
    for (const seg of segs) {
      const br = typeof seg === 'object' ? seg.byteRange : null;
      if (typeof br === 'string' && br.includes('@')) {
        const len = parseInt(br.split('@')[0], 10);
        if (len > 0) {
          byteRangeTotal += len;
          byteRangeCount++;
        }
      }
    }
    if (byteRangeCount === segs.length && byteRangeTotal > 0) {
      return { bytes: byteRangeTotal, exact: true };
    }
  }

  // Prefer RFC 8216 AVERAGE-BANDWIDTH over peak BANDWIDTH (which overstates VBR size 2-3x)
  if (variant?.averageBandwidth > 0 && totalDuration > 0) {
    return { bytes: Math.round((variant.averageBandwidth * totalDuration) / 8), exact: false };
  }

  // Sample up to 5 evenly-spaced segments via lightweight HEAD requests to measure true VBR size
  if (segs.length > 0 && totalDuration > 0) {
    if (referer || requestHeaders) {
      try { await setDownloadHeadersRule(segs[0]?.url || segs[0], referer, [], requestHeaders); } catch (_) {}
    }
    const sampleCount = Math.min(5, segs.length);
    const indices = new Set();
    for (let i = 0; i < sampleCount; i++) {
      const idx = sampleCount === 1 ? 0 : Math.round((i * (segs.length - 1)) / (sampleCount - 1));
      indices.add(idx);
    }

    let sampledBytes = 0;
    let sampledDuration = 0;
    let hits = 0;

    await Promise.all(Array.from(indices).map(async (idx) => {
      const seg = segs[idx];
      const segUrl = typeof seg === 'string' ? seg : seg?.url;
      const segDur = (typeof seg === 'object' && seg?.duration > 0) ? seg.duration : (totalDuration / segs.length);
      if (!segUrl || segDur <= 0) return;
      try {
        const controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
        const timer = controller ? setTimeout(() => controller.abort(), 3500) : null;
        let resp;
        try {
          resp = await fetch(segUrl, { method: 'HEAD', credentials: 'include', signal: controller?.signal });
        } catch (_) {
          resp = await fetch(segUrl, { method: 'HEAD', signal: controller?.signal });
        } finally {
          if (timer) clearTimeout(timer);
        }
        const cl = parseInt(resp?.headers?.get?.('content-length') || '0', 10);
        if (resp?.ok && cl > 0) {
          sampledBytes += cl;
          sampledDuration += segDur;
          hits++;
        }
      } catch (_) {}
    }));

    if (hits > 0 && sampledDuration > 0 && sampledBytes > 0) {
      return { bytes: Math.round((sampledBytes / sampledDuration) * totalDuration), exact: false };
    }
  }

  return { bytes: 0, exact: false };
}

async function parseHLSManifest(item, content, url, tabId = null) {
  if (!content) return;
  const trimmed = content.trim();

  // Support Vimeo master.json format
  if (trimmed.startsWith('{') && (url.includes('master.json') || trimmed.includes('"video"') || trimmed.includes('"base_url"'))) {
    try {
      const json = JSON.parse(trimmed);
      const baseUrl = json.base_url ? new URL(json.base_url, url).href : url;
      if (Array.isArray(json.video) && json.video.length > 0) {
        item.variants = json.video.map(v => ({
          url: v.url ? new URL(v.url, baseUrl).href : (v.id ? `${baseUrl}${v.id}` : ''),
          bandwidth: v.avg_bitrate || v.bitrate || 0,
          resolution: v.width && v.height ? `${v.width}x${v.height}` : null,
          width: v.width || 0,
          height: v.height || 0,
          codecs: v.codecs || 'h264',
          label: `${v.height || 'Video'}p · ${Math.round((v.avg_bitrate || v.bitrate || 0) / 1000)} Kbps`,
          segments: Array.isArray(v.segments) ? v.segments.map(s => new URL(s.url || s, baseUrl).href) : null,
          initUrl: v.init_segment ? (v.init_segment.startsWith('data:') ? v.init_segment : new URL(v.init_segment, baseUrl).href) : null
        })).filter(v => v.url);
        if (Array.isArray(json.audio) && json.audio.length > 0) {
          item.audioRenditions = json.audio.map((a, i) => ({
            url: a.url ? new URL(a.url, baseUrl).href : (a.id ? `${baseUrl}${a.id}` : ''),
            name: a.id || a.title || `Track ${i + 1}`,
            language: a.codecs || a.lang || 'default',
            isDefault: i === 0,
            segments: Array.isArray(a.segments) ? a.segments.map(s => new URL(s.url || s, baseUrl).href) : null,
            initUrl: a.init_segment ? (a.init_segment.startsWith('data:') ? a.init_segment : new URL(a.init_segment, baseUrl).href) : null
          })).filter(a => a.url);
        }
        item.quality = item.variants[0]?.label || 'Master HLS';
        item.sizeLabel = 'HLS';
        item.isLive = false;
        item.parsed = true;
        return;
      }
    } catch (e) {
      console.warn('[MediaSniff] Failed to parse JSON manifest in parseHLSManifest:', e.message);
    }
  }

  const parsed = HLSParser.parse(content, url);
  if (parsed.type === 'master') {
    item.variants = parsed.variants.map(v => ({
      url: v.url,
      bandwidth: v.bandwidth,
      averageBandwidth: v.averageBandwidth || null,
      resolution: v.resolution,
      width: v.width,
      height: v.height,
      codecs: v.codecs,
      label: v.label,
      audioGroup: v.audioGroup || null,
      segments: v.segments || null,
      initUrl: v.initSegment || null
    }));
    item.audioRenditions = (parsed.audioTracks || parsed.audioRenditions || []).map(a => ({
      url: a.uri || a.url,
      groupId: a.groupId || null,
      name: a.name,
      language: a.language,
      codecs: a.codecs || null,
      isDefault: a.isDefault,
      segments: a.segments || null,
      initUrl: a.initSegment || null
    }));
    item.subtitles = (parsed.subtitleTracks || parsed.subtitleRenditions || []).map(s => ({
      url: s.uri || s.url,
      language: s.language || s.name,
      format: 'vtt'
    }));
    item.quality = item.variants.length > 0 ? item.variants[0].label : null;
    item.isLive = false;
    item.isProtected = Boolean(item.isProtected || parsed.isProtected);
    item.isEncrypted = Boolean(item.isEncrypted || parsed.isEncrypted || parsed.isProtected);
    if (parsed.encryptionMethod) item.encryptionMethod = parsed.encryptionMethod;
    item.parsed = true;
    item.eligibility = MediaEligibilityDetector.classify(item, parsed);

    // Deduplicate: remove standalone child/DOM/small progressive cards on this tab
    if (tabId != null) {
      pruneDuplicateTabMedia(tabId, item);
    }

    // Master playlists do not contain #EXTINF durations; probe top variant once in background
    // so video duration, segment count, and measured VBR size display in the popup card.
    const topVariant = item.variants[0];
    if (!item.contentLength && topVariant?.averageBandwidth > 0 && item.totalDuration > 0 &&
        (!item.sizeLabel || item.sizeLabel === 'Unknown' || item.sizeLabel === 'HLS')) {
      const estBytes = Math.round((topVariant.averageBandwidth * item.totalDuration) / 8);
      item.sizeLabel = '~' + formatSize(estBytes);
    }
    if (topVariant?.url && (!item.totalDuration || !item.segmentCount || !item.contentLength)) {
      (async () => {
        try {
          let subParsed = null;
          if (!item.totalDuration || !item.segmentCount || !topVariant.segments?.length) {
            const subText = await fetchManifest(topVariant.url, item.referer, item.requestHeaders);
            if (!subText || !subText.includes('#EXTINF')) return;
            subParsed = HLSParser.parse(subText, topVariant.url);
          }
          if (subParsed && subParsed.segmentCount > 0) {
            topVariant.segments = subParsed.segments;
            topVariant.initUrl = subParsed.initSegment || null;
            item.segmentCount = subParsed.segmentCount;
            if (subParsed.totalDuration > 0) {
              item.totalDuration = subParsed.totalDuration;
            }
            item.isLive = Boolean(subParsed.isLive);
            if (subParsed.isProtected) item.isProtected = true;
            if (subParsed.isEncrypted || subParsed.isProtected) item.isEncrypted = true;
            if (subParsed.encryptionMethod) item.encryptionMethod = subParsed.encryptionMethod;
            item.eligibility = MediaEligibilityDetector.classify(item, subParsed);
          }
          if (!item.contentLength && item.totalDuration > 0 && (!item.sizeLabel || item.sizeLabel === 'Unknown' || item.sizeLabel === 'HLS')) {
            const { bytes, exact } = await estimateHLSVariantSizeBytes(
              topVariant,
              subParsed || { segments: topVariant.segments || item.segments || [] },
              item.totalDuration,
              item.referer,
              item.requestHeaders
            );
            if (bytes > 0) {
              item.sizeLabel = (exact ? '' : '~') + formatSize(bytes);
            }
          }
          if (tabId != null) {
            const tabMedia = getTabMedia(tabId);
            if (tabMedia.has(item.id)) {
              tabMedia.set(item.id, item);
            }
            updateBadge(tabId);
            notifyPopup(tabId, 100);
          }
        } catch (_) {}
      })();
    }
  } else {
    // Media playlist
    item.segmentCount = parsed.segmentCount;
    item.totalDuration = parsed.totalDuration;
    item.isLive = parsed.isLive;
    item.isProtected = Boolean(item.isProtected || parsed.isProtected);
    item.isEncrypted = Boolean(parsed.isEncrypted || parsed.isProtected);
    if (parsed.encryptionMethod) item.encryptionMethod = parsed.encryptionMethod;
    item.quality = `${parsed.segmentCount} segments · ${formatDuration(parsed.totalDuration)}`;
    item.segments = parsed.segments;
    item.initUrl = parsed.initSegment || null;
    item.parsed = true;
    item.eligibility = MediaEligibilityDetector.classify(item, parsed);

    // Deduplicate token refreshes: if another media item in this tab already has the identical segment count & duration
    if (tabId && item.totalDuration > 0 && item.segmentCount > 0) {
      const tabMedia = getTabMedia(tabId);
      const existingMatch = Array.from(tabMedia.values()).find(m => 
        m.id !== item.id && 
        m.segmentCount === item.segmentCount && 
        Math.abs(m.totalDuration - item.totalDuration) < 1.0
      );
      if (existingMatch) {
        existingMatch.url = item.url;
        existingMatch.segments = item.segments;
        existingMatch.timestamp = Date.now();
        tabMedia.delete(item.id);
        return;
      }
    }

    // Check if we can probe and auto-upgrade to master playlist asynchronously
    tryUpgradeToMasterPlaylist(item, url, tabId).catch(() => {});
  }
}

async function tryUpgradeToMasterPlaylist(item, url, tabId = null) {
  let u;
  try { u = new URL(url); } catch (_) { return; }
  const query = u.search || '';
  const candidates = [];

  const addCandidate = (candUrl) => {
    try {
      const full = new URL(candUrl).href;
      if (full !== url && !candidates.includes(full)) candidates.push(full);
    } catch (_) {}
  };

  if (url.includes('vimeocdn.com') || url.includes('vimeo')) {
    const p = u.pathname;
    const cleanCand = (newPath) => u.origin + newPath + query;
    if (p.includes('/avf/')) {
      addCandidate(cleanCand(p.replace(/\/avf\/.*$/, '/master.json')));
      addCandidate(cleanCand(p.replace(/\/avf\/.*$/, '/master.m3u8')));
      addCandidate(cleanCand(p.replace(/\/avf\/.*$/, '/playlist.m3u8')));
      addCandidate(cleanCand(p.replace(/\/[^/]+\/avf\/.*$/, '/master.json')));
      addCandidate(cleanCand(p.replace(/\/[^/]+\/avf\/.*$/, '/master.m3u8')));
    }
    if (p.includes('/v2/playlist/av/') || p.includes('/playlist/av/')) {
      addCandidate(cleanCand(p.replace(/\/(?:v2\/)?playlist\/av\/.*$/, '/master.json')));
      addCandidate(cleanCand(p.replace(/\/(?:v2\/)?playlist\/av\/.*$/, '/master.m3u8')));
      addCandidate(cleanCand(p.replace(/\/(?:v2\/)?playlist\/av\/.*$/, '/playlist.m3u8')));
    }
    if (p.includes('/parcel/video/') || p.includes('/parcel/audio/')) {
      addCandidate(cleanCand(p.replace(/\/parcel\/(?:video|audio)\/.*$/, '/master.json')));
      addCandidate(cleanCand(p.replace(/\/parcel\/(?:video|audio)\/.*$/, '/master.m3u8')));
      addCandidate(cleanCand(p.replace(/\/parcel\/(?:video|audio)\/.*$/, '/playlist.m3u8')));
    }
  }

  const relativeTemplates = [
    '../master.m3u8',
    'master.m3u8',
    '../playlist.m3u8',
    '../../master.m3u8',
    '../../playlist.m3u8',
    '../../../master.m3u8',
    '../../../master.json'
  ];

  for (const rel of relativeTemplates) {
    try {
      const cand = new URL(rel + query, url).href;
      addCandidate(cand);
    } catch (_) {}
  }

  for (const cand of candidates) {
    try {
      const candContent = await fetchManifest(cand, item.referer);
      if (candContent && (candContent.includes('#EXT-X-STREAM-INF') || candContent.includes('#EXTM3U') || candContent.trim().startsWith('{'))) {
        await parseHLSManifest(item, candContent, cand, tabId);
        if (item.variants?.length > 0) {
          item.url = cand;
          item.parsed = true;
          item.quality = item.variants[0].label;
          item.isLive = false;
          if (!item.requestHeaders) {
            item.requestHeaders = getCapturedRequestHeaders(cand) || getCapturedRequestHeaders(cand.split('?')[0]);
          }
          console.log(`[MediaSniff] Successfully upgraded playlist to master: ${cand}`);
          break;
        }
      }
    } catch (_) {}
  }
}
// ─── DASH Manifest Parsing ──────────────────────────────────────────
async function parseDASHManifest(item, content, url, tabId = null) {
  let parsed = DASHParser.parse(content, url);
  
  if (parsed.needsOffscreenParsing) {
    await ensureOffscreen();
    try {
      parsed = await new Promise((resolve, reject) => {
        chrome.runtime.sendMessage({
          type: 'PARSE_DASH_OFFSCREEN',
          content,
          url
        }, (response) => {
          if (chrome.runtime.lastError) reject(new Error(chrome.runtime.lastError.message));
          else if (response?.error) reject(new Error(response.error));
          else resolve(response?.parsed);
        });
      });
    } catch (e) {
      console.warn('[MediaSniff] Offscreen DASH parsing failed:', e);
      return;
    }
  }

  if (!parsed) return;

  item.totalDuration = parsed.totalDuration;
  item.isLive = parsed.isLive;
  item.isProtected = Boolean(item.isProtected || parsed.isProtected);
  item.isEncrypted = Boolean(item.isEncrypted || parsed.isProtected);
  if (parsed.periods && parsed.periods.length > 0) {
    // Prefer the longest non-empty Period (avoids selecting a short pre-roll ad Period on multi-period DASH MPDs)
    const period = parsed.periods.length === 1
      ? parsed.periods[0]
      : [...parsed.periods].sort((a, b) => (b.duration || 0) - (a.duration || 0))[0];
    // Video variants
    if (period.videoSets && period.videoSets.length > 0) {
      for (const vs of period.videoSets) {
        item.isEncrypted = item.isEncrypted || vs.isEncrypted;
        for (const rep of vs.representations) {
          item.variants.push({
            url: rep.baseUrl,
            bandwidth: rep.bandwidth,
            resolution: rep.width && rep.height ? `${rep.width}x${rep.height}` : null,
            width: rep.width,
            height: rep.height,
            codecs: rep.codecs,
            label: rep.label,
            initUrl: rep.initUrl,
            segments: rep.segments,
            segmentCount: rep.segmentCount
          });
        }
      }
    }
    // Audio renditions
    if (period.audioSets && period.audioSets.length > 0) {
      for (const as of period.audioSets) {
        item.isEncrypted = item.isEncrypted || as.isEncrypted;
        for (const rep of as.representations) {
          item.audioRenditions.push({
            url: rep.baseUrl,
            name: `${as.lang || 'default'} (${rep.label})`,
            language: as.lang,
            codecs: rep.codecs,
            bandwidth: rep.bandwidth,
            label: rep.label,
            initUrl: rep.initUrl,
            segments: rep.segments,
            segmentCount: rep.segmentCount
          });
        }
      }
    }
    // Subtitle renditions
    const textSets = period.adaptationSets ? period.adaptationSets.filter(a => a.contentType === 'text' || a.contentType === 'subtitle') : [];
    if (textSets.length > 0) {
      for (const ts of textSets) {
        for (const rep of ts.representations) {
          item.subtitles.push({
            url: rep.baseUrl,
            language: ts.lang || rep.label,
            format: 'vtt'
          });
        }
      }
    }
    item.quality = item.variants.length > 0 ? item.variants[0].label : `DASH · ${formatDuration(item.totalDuration)}`;
  }
  item.parsed = true;
  item.eligibility = MediaEligibilityDetector.classify(item, parsed);
  if (tabId != null) {
    pruneDuplicateTabMedia(tabId, item);
  }
}

// ─── Download Queue, History & Batch Engine ────────────────────────
const STORAGE_KEY_BATCH = 'ms_playlist_batch_v1';
const STORAGE_KEY_HISTORY = 'ms_download_history_v1';
const MAX_DOWNLOAD_HISTORY = 50;

const playlistBatchState = {
  active: false,
  cancelled: false,
  playlistId: '',
  playlistTitle: '',
  playlistFolder: '',
  total: 0,
  completed: 0,
  failed: 0,
  concurrency: 2,
  items: [], // Array of { itemId, videoId, index, title, channel, thumbnailUrl, durationSec, status, percent, statusLabel, speedLabel, error, retriesLeft, jobPayload }
  pending: [], // Array of jobPayloads
  activeJobs: new Map(), // itemId -> { title, percent, statusLabel }
  lastError: null
};

let downloadHistory = []; // Array of single-download records (newest first)
let _persistTimer = null;
let _persistChain = Promise.resolve();
const browserDownloadToItem = new Map(); // chrome downloadId -> { itemId, startedAt }
let _reconcilePromise = null;
let _batchWatchdogTimer = null;

function ensureBatchWatchdog() {
  if (playlistBatchState.active && !_batchWatchdogTimer) {
    _batchWatchdogTimer = setInterval(() => {
      if (!playlistBatchState.active) {
        clearInterval(_batchWatchdogTimer);
        _batchWatchdogTimer = null;
        return;
      }
      reconcileActiveDownloadsAndBatch().catch(() => {});
    }, 15000);
  } else if (!playlistBatchState.active && _batchWatchdogTimer) {
    clearInterval(_batchWatchdogTimer);
    _batchWatchdogTimer = null;
  }
}

function attachDownloadIdToItem(itemId, downloadId) {
  if (!itemId || !downloadId) return;
  browserDownloadToItem.set(downloadId, { itemId, startedAt: Date.now() });
  const batchItem = playlistBatchState.items.find(it => it.itemId === itemId);
  if (batchItem) {
    batchItem.downloadId = downloadId;
  }
  const histItem = downloadHistory.find(h => h.itemId === itemId);
  if (histItem) {
    histItem.downloadId = downloadId;
  }
  schedulePersistDownloadState(true);
}

function completeTrackedItem(itemId, downloadId = null, statusLabel = 'Complete!') {
  if (!itemId) return;
  const activeEntry = playlistBatchState.activeJobs.get(itemId);
  const batchItem = playlistBatchState.items.find(it => it.itemId === itemId);
  const histItem = downloadHistory.find(h => h.itemId === itemId);
  const alreadySettledBatch = batchItem && (batchItem.status === 'complete' || batchItem.status === 'failed' || batchItem.status === 'cancelled');
  const alreadySettledHist = histItem && (histItem.status === 'complete' || histItem.status === 'failed' || histItem.status === 'cancelled');

  if (batchItem && downloadId && !batchItem.downloadId) {
    batchItem.downloadId = downloadId;
  }
  if ((batchItem && !alreadySettledBatch) || activeEntry || activeDownloads.has(itemId) || (histItem && !alreadySettledHist)) {
    activeDownloads.delete(itemId);
    if (activeDownloads.size === 0 && !playlistBatchState.active) {
      clearDownloadHeadersRule();
      clearYouTubeHeadersSessionRule({ force: true });
    }
    upsertSingleHistory({
      itemId,
      status: 'complete',
      percent: 100,
      statusLabel,
      speedLabel: '',
      downloadId: downloadId || undefined,
      errorType: null
    });
    onPlaylistItemProgress(itemId, 'complete', 100, statusLabel, '', null);
    schedulePersistDownloadState(true);
    chrome.runtime.sendMessage({
      type: 'BACKGROUND_DOWNLOAD_PROGRESS',
      itemId,
      status: 'complete',
      percent: 100,
      statusLabel,
      speedLabel: '',
      downloadId: downloadId || undefined,
      _forwarded: true
    }).catch(() => {});
  }
}

async function queryOffscreenState(timeoutMs = 1200) {
  try {
    const hasOffscreen = await chrome.offscreen?.hasDocument?.().catch(() => false);
    if (!hasOffscreen) return { hasOffscreen: false, ready: false, activeIds: [], recentlyCompleted: [] };
    const resp = await new Promise((resolve) => {
      const t = setTimeout(() => resolve(null), timeoutMs);
      try {
        chrome.runtime.sendMessage({ type: 'GET_OFFSCREEN_STATE' }, (r) => {
          clearTimeout(t);
          if (chrome.runtime.lastError) resolve(null);
          else resolve(r || null);
        });
      } catch (_) {
        clearTimeout(t);
        resolve(null);
      }
    });
    return {
      hasOffscreen: true,
      ready: Boolean(resp?.ready),
      activeIds: Array.isArray(resp?.activeIds) ? resp.activeIds : [],
      recentlyCompleted: Array.isArray(resp?.recentlyCompleted) ? resp.recentlyCompleted : []
    };
  } catch (_) {
    return { hasOffscreen: false, ready: false, activeIds: [], recentlyCompleted: [] };
  }
}

async function checkChromeDownloadState(downloadId) {
  if (!downloadId || !chrome.downloads?.search) return null;
  try {
    const results = await chrome.downloads.search({ id: Number(downloadId) });
    return Array.isArray(results) && results.length > 0 ? results[0] : null;
  } catch (_) {
    return null;
  }
}

if (chrome.downloads?.onChanged) {
  chrome.downloads.onChanged.addListener((delta) => {
    if (!delta?.id || !delta?.state?.current) return;
    const nextState = delta.state.current;
    if (nextState !== 'complete' && nextState !== 'interrupted') return;

    (async () => {
      await stateHydratedPromise;
      const mapped = browserDownloadToItem.get(delta.id);
      const itemId = mapped?.itemId
        || playlistBatchState.items.find(it => it.downloadId === delta.id)?.itemId
        || downloadHistory.find(h => h.downloadId === delta.id)?.itemId;
      if (!itemId) return;

      browserDownloadToItem.delete(delta.id);
      if (nextState === 'complete') {
        completeTrackedItem(itemId, delta.id, 'Complete!');
      } else if (nextState === 'interrupted') {
        const batchItem = playlistBatchState.items.find(it => it.itemId === itemId);
        const histItem = downloadHistory.find(h => h.itemId === itemId);
        const isSavingPhase = (batchItem && batchItem.status === 'downloading' && (batchItem.percent || 0) >= 95)
          || (histItem && histItem.status === 'downloading' && (histItem.percent || 0) >= 95);
        if (isSavingPhase) {
          const reason = delta.error?.current || 'Download interrupted';
          activeDownloads.delete(itemId);
          upsertSingleHistory({
            itemId,
            status: 'failed',
            percent: 0,
            statusLabel: reason,
            speedLabel: '',
            errorType: reason
          });
          onPlaylistItemProgress(itemId, 'failed', 0, reason, '', reason);
          schedulePersistDownloadState(true);
        }
      }
    })();
  });
}

function compactJobPayload(job) {
  if (!job || !job.item) return null;
  const it = job.item;
  return {
    itemId: job.itemId,
    title: job.title || it.title || '',
    downloadType: job.downloadType,
    item: {
      id: it.id,
      type: it.type,
      source: it.source,
      youtubeId: it.youtubeId || null,
      url: it.url || '',
      pageUrl: it.pageUrl || '',
      title: it.title || '',
      author: it.author || '',
      thumbnail: it.thumbnail || '',
      totalDuration: Number(it.totalDuration) || 0,
      streamType: it.streamType || null,
      mimeType: it.mimeType || null,
      referer: it.referer || null
    },
    options: job.options ? { ...job.options } : {}
  };
}

async function persistDownloadStateNow() {
  if (_persistTimer) {
    clearTimeout(_persistTimer);
    _persistTimer = null;
  }
  const runPersist = async () => {
    try {
      const batchSnapshotToSave = {
        active: playlistBatchState.active,
        cancelled: playlistBatchState.cancelled,
        playlistId: playlistBatchState.playlistId,
        playlistTitle: playlistBatchState.playlistTitle,
        playlistFolder: playlistBatchState.playlistFolder,
        total: playlistBatchState.total,
        lastError: playlistBatchState.lastError,
        items: playlistBatchState.items.map(it => ({
          itemId: it.itemId,
          videoId: it.videoId,
          index: it.index,
          title: it.title,
          channel: it.channel,
          thumbnailUrl: it.thumbnailUrl,
          durationSec: it.durationSec,
          status: it.status,
          percent: it.percent,
          statusLabel: it.statusLabel,
          speedLabel: it.speedLabel,
          error: it.error,
          downloadId: it.downloadId || null,
          startedAt: it.startedAt || null,
          retriesLeft: it.retriesLeft,
          jobPayload: compactJobPayload(it.jobPayload)
        }))
      };
      const historyToSave = downloadHistory.slice(0, MAX_DOWNLOAD_HISTORY).map(h => ({
        ...h,
        jobPayload: compactJobPayload(h.jobPayload)
      }));
      await chrome.storage.local.set({
        [STORAGE_KEY_BATCH]: batchSnapshotToSave,
        [STORAGE_KEY_HISTORY]: historyToSave
      });
    } catch (err) {
      console.warn('[MediaSniff] Failed persisting download state:', err?.message);
    }
  };
  _persistChain = _persistChain.then(runPersist, runPersist);
  return _persistChain;
}

function schedulePersistDownloadState(immediate = false) {
  if (immediate) {
    persistDownloadStateNow();
    return;
  }
  if (_persistTimer) return;
  _persistTimer = setTimeout(() => {
    persistDownloadStateNow();
  }, 1200);
}

function isPlaylistItemId(itemId) {
  return playlistBatchState.items.some(it => it.itemId === itemId);
}

function upsertSingleHistory({ itemId, item, downloadType, options, status, percent, statusLabel, speedLabel, downloadId, errorType }) {
  if (!itemId || isPlaylistItemId(itemId)) return;
  let existing = downloadHistory.find(h => h.itemId === itemId);
  if (!existing) {
    const title = (options?.filename || item?.title || item?.filename || 'Download').replace(/\.[^.]+$/, '');
    existing = {
      itemId,
      title,
      filename: options?.filename || item?.filename || 'download.mp4',
      url: item?.url || '',
      source: item?.source || item?.streamType || 'media',
      thumbnailUrl: item?.thumbnail || (item?.youtubeId ? `https://i.ytimg.com/vi/${item.youtubeId}/hqdefault.jpg` : (options?.thumbnailUrl || '')),
      downloadType: downloadType || 'stream',
      status: status || 'downloading',
      percent: Number(percent) || 0,
      statusLabel: statusLabel || 'Preparing...',
      speedLabel: speedLabel || '',
      downloadId: downloadId || null,
      errorType: errorType || null,
      timestamp: Date.now(),
      jobPayload: item ? compactJobPayload({ itemId, item, downloadType, options }) : null
    };
    downloadHistory.unshift(existing);
    if (downloadHistory.length > MAX_DOWNLOAD_HISTORY) {
      downloadHistory = downloadHistory.slice(0, MAX_DOWNLOAD_HISTORY);
    }
  } else {
    if ((existing.status === 'complete' || existing.status === 'cancelled') && status === 'downloading') {
      return;
    }
    if (status) existing.status = status;
    if (percent !== undefined && percent !== null) existing.percent = Number(percent) || 0;
    if (statusLabel !== undefined) existing.statusLabel = statusLabel;
    if (speedLabel !== undefined) existing.speedLabel = speedLabel;
    if (downloadId) existing.downloadId = downloadId;
    if (errorType !== undefined) existing.errorType = errorType;
    if (status === 'downloading') existing.timestamp = Date.now();
  }
  broadcastDownloadState();
}

function recordDirectHistory(entry) {
  downloadHistory.unshift({
    ...entry,
    source: 'direct',
    downloadType: 'direct',
    speedLabel: '',
    timestamp: Date.now(),
    jobPayload: null
  });
  if (downloadHistory.length > MAX_DOWNLOAD_HISTORY) {
    downloadHistory = downloadHistory.slice(0, MAX_DOWNLOAD_HISTORY);
  }
  schedulePersistDownloadState(true);
  broadcastDownloadState();
}

function getDownloadStateSnapshot() {
  return {
    active: Array.from(activeDownloads.values()),
    history: downloadHistory.map(h => ({
      itemId: h.itemId,
      title: h.title,
      filename: h.filename,
      url: h.url,
      source: h.source,
      thumbnailUrl: h.thumbnailUrl,
      downloadType: h.downloadType,
      status: h.status,
      percent: h.percent,
      statusLabel: h.statusLabel,
      speedLabel: h.speedLabel,
      downloadId: h.downloadId,
      timestamp: h.timestamp,
      canRetry: Boolean(h.jobPayload)
    })),
    batch: getPlaylistBatchSnapshot()
  };
}

function broadcastDownloadState() {
  chrome.runtime.sendMessage({
    type: 'DOWNLOAD_STATE_UPDATED',
    state: getDownloadStateSnapshot()
  }).catch(() => {});
}

async function reconcileActiveDownloadsAndBatch() {
  if (_reconcilePromise) return _reconcilePromise;
  _reconcilePromise = (async () => {
    try {
      const offState = await queryOffscreenState(1200);
      const activeOffIds = new Set(offState.activeIds || []);
      let changed = false;
      let needsPump = false;

      for (const doneEntry of (offState.recentlyCompleted || [])) {
        if (!doneEntry?.itemId) continue;
        const batchItem = playlistBatchState.items.find(it => it.itemId === doneEntry.itemId);
        const histItem = downloadHistory.find(h => h.itemId === doneEntry.itemId);
        const batchUnsettled = batchItem && batchItem.status !== 'complete' && batchItem.status !== 'failed' && batchItem.status !== 'cancelled';
        const histUnsettled = histItem && histItem.status === 'downloading';
        if (batchUnsettled || histUnsettled || playlistBatchState.activeJobs.has(doneEntry.itemId) || activeDownloads.has(doneEntry.itemId)) {
          if (doneEntry.status === 'complete') {
            completeTrackedItem(doneEntry.itemId, doneEntry.downloadId || null, doneEntry.statusLabel || 'Complete!');
          } else {
            activeDownloads.delete(doneEntry.itemId);
            upsertSingleHistory({
              itemId: doneEntry.itemId,
              status: doneEntry.status,
              percent: 0,
              statusLabel: doneEntry.statusLabel || doneEntry.status,
              speedLabel: '',
              errorType: doneEntry.errorType || null
            });
            onPlaylistItemProgress(doneEntry.itemId, doneEntry.status, 0, doneEntry.statusLabel || doneEntry.status, '', doneEntry.errorType || null);
            changed = true;
          }
        }
      }

      const now = Date.now();
      for (const it of playlistBatchState.items) {
        if (it.status !== 'downloading') continue;

        if (it.downloadId) {
          const dl = await checkChromeDownloadState(it.downloadId);
          if (dl?.state === 'complete') {
            completeTrackedItem(it.itemId, it.downloadId, 'Complete!');
            changed = true;
            continue;
          }
          if (dl?.state === 'interrupted') {
            const errReason = dl.error || 'Download interrupted';
            activeDownloads.delete(it.itemId);
            onPlaylistItemProgress(it.itemId, 'failed', 0, errReason, '', errReason);
            changed = true;
            continue;
          }
          if (dl?.state === 'in_progress') {
            continue;
          }
        }

        const isOffActive = offState.ready && activeOffIds.has(it.itemId);
        const isNativeActive = nativeBridge.isConnected && nativeBridge._listeners.has(it.itemId);
        const startedAt = it.startedAt || playlistBatchState.activeJobs.get(it.itemId)?.startedAt || 0;
        const pastGrace = !startedAt || (now - startedAt) > 10000;

        if (!isOffActive && !isNativeActive && pastGrace && (offState.ready || !offState.hasOffscreen)) {
          playlistBatchState.activeJobs.delete(it.itemId);
          activeDownloads.delete(it.itemId);
          it.status = 'queued';
          it.percent = 0;
          it.statusLabel = 'Queued to resume';
          it.speedLabel = '';
          it.downloadId = null;
          if (it.jobPayload && !playlistBatchState.pending.some(p => p.itemId === it.itemId)) {
            playlistBatchState.pending.push(it.jobPayload);
          }
          changed = true;
          needsPump = true;
        }
      }

      for (const h of downloadHistory) {
        if (h.status !== 'downloading') continue;
        if (h.downloadId) {
          const dl = await checkChromeDownloadState(h.downloadId);
          if (dl?.state === 'complete') {
            completeTrackedItem(h.itemId, h.downloadId, 'Complete!');
            changed = true;
            continue;
          }
        }
        const isOffActive = offState.ready && activeOffIds.has(h.itemId);
        const isNativeActive = nativeBridge.isConnected && nativeBridge._listeners.has(h.itemId);
        const pastGrace = !h.timestamp || (now - h.timestamp) > 10000;
        if (!isOffActive && !isNativeActive && pastGrace && (offState.ready || !offState.hasOffscreen)) {
          activeDownloads.delete(h.itemId);
          h.status = 'failed';
          h.statusLabel = 'Interrupted — click Retry';
          h.speedLabel = '';
          changed = true;
        }
      }

      if (needsPump) {
        pumpPlaylistBatchQueue();
      } else if (playlistBatchState.active) {
        const hasPendingOrActive = playlistBatchState.activeJobs.size > 0 || playlistBatchState.pending.length > 0 ||
          playlistBatchState.items.some(it => it.status === 'queued' || it.status === 'downloading');
        if (!hasPendingOrActive) {
          playlistBatchState.active = false;
          broadcastPlaylistBatchProgress(true);
        } else if (playlistBatchState.pending.length > 0 && playlistBatchState.activeJobs.size < playlistBatchState.concurrency) {
          pumpPlaylistBatchQueue();
        } else if (changed) {
          broadcastPlaylistBatchProgress(true);
        }
      } else if (changed) {
        schedulePersistDownloadState(true);
        broadcastDownloadState();
      }
      ensureBatchWatchdog();
    } catch (err) {
      console.warn('[MediaSniff] reconcileActiveDownloadsAndBatch error:', err?.message);
    } finally {
      _reconcilePromise = null;
    }
  })();
  return _reconcilePromise;
}

const stateHydratedPromise = (async () => {
  try {
    const data = await chrome.storage.local.get([STORAGE_KEY_BATCH, STORAGE_KEY_HISTORY, 'parallelPref']);
    if (data?.parallelPref !== undefined) {
      playlistBatchState.concurrency = Math.max(1, Math.min(4, parseInt(data.parallelPref, 10) || 2));
    }
    const offState = await queryOffscreenState(1000);
    const activeOffIds = new Set(offState.activeIds || []);
    const doneById = new Map((offState.recentlyCompleted || []).map(r => [r.itemId, r]));

    const savedHistory = data?.[STORAGE_KEY_HISTORY];
    if (Array.isArray(savedHistory)) {
      const hydratedHistory = [];
      for (const h of savedHistory) {
        if (h.status === 'downloading' && !activeDownloads.has(h.itemId)) {
          const doneRec = doneById.get(h.itemId);
          if (doneRec?.status === 'complete') {
            hydratedHistory.push({ ...h, status: 'complete', percent: 100, statusLabel: doneRec.statusLabel || 'Complete!', speedLabel: '', downloadId: doneRec.downloadId || h.downloadId || null });
            continue;
          }
          if (h.downloadId) {
            const dl = await checkChromeDownloadState(h.downloadId);
            if (dl?.state === 'complete') {
              hydratedHistory.push({ ...h, status: 'complete', percent: 100, statusLabel: 'Complete!', speedLabel: '' });
              continue;
            }
          }
          const isRunningInOffscreen = offState.ready && activeOffIds.has(h.itemId);
          if (!isRunningInOffscreen) {
            hydratedHistory.push({ ...h, status: 'failed', statusLabel: 'Interrupted — click Retry', speedLabel: '' });
            continue;
          }
          activeDownloads.set(h.itemId, {
            itemId: h.itemId, status: h.status, percent: h.percent || 0, statusLabel: h.statusLabel || 'Downloading...', speedLabel: h.speedLabel || ''
          });
        }
        hydratedHistory.push(h);
      }
      downloadHistory = hydratedHistory;
    }

    const savedBatch = data?.[STORAGE_KEY_BATCH];
    if (savedBatch && Array.isArray(savedBatch.items) && savedBatch.items.length > 0) {
      playlistBatchState.active = Boolean(savedBatch.active);
      playlistBatchState.cancelled = Boolean(savedBatch.cancelled);
      playlistBatchState.playlistId = savedBatch.playlistId || '';
      playlistBatchState.playlistTitle = savedBatch.playlistTitle || '';
      playlistBatchState.playlistFolder = savedBatch.playlistFolder || '';
      playlistBatchState.total = savedBatch.total || savedBatch.items.length;
      playlistBatchState.lastError = savedBatch.lastError || null;
      playlistBatchState.items = savedBatch.items;
      playlistBatchState.pending = [];
      playlistBatchState.activeJobs.clear();

      for (const it of playlistBatchState.items) {
        if (it.downloadId && it.status === 'downloading') {
          browserDownloadToItem.set(it.downloadId, { itemId: it.itemId, startedAt: it.startedAt || Date.now() });
        }
        if (it.status === 'downloading' && !activeDownloads.has(it.itemId)) {
          const doneRec = doneById.get(it.itemId);
          if (doneRec) {
            it.status = doneRec.status;
            it.percent = doneRec.status === 'complete' ? 100 : (it.percent || 0);
            it.statusLabel = doneRec.statusLabel || doneRec.status;
            it.speedLabel = '';
            if (doneRec.downloadId) it.downloadId = doneRec.downloadId;
            if (doneRec.status === 'failed') it.error = doneRec.statusLabel || 'Download failed';
          } else {
            const dl = it.downloadId ? await checkChromeDownloadState(it.downloadId) : null;
            if (dl?.state === 'complete') {
              it.status = 'complete';
              it.percent = 100;
              it.statusLabel = 'Complete!';
              it.speedLabel = '';
            } else {
              const isRunning = dl?.state === 'in_progress' || (offState.ready && activeOffIds.has(it.itemId)) || (!offState.ready && offState.hasOffscreen);
              if (!isRunning) {
                it.status = 'queued';
                it.percent = 0;
                it.statusLabel = 'Queued to resume';
                it.speedLabel = '';
                it.downloadId = null;
              }
            }
          }
        }

        if (it.status === 'queued' && it.jobPayload) {
          playlistBatchState.pending.push(it.jobPayload);
        } else if (it.status === 'downloading') {
          playlistBatchState.activeJobs.set(it.itemId, {
            title: it.title,
            percent: it.percent || 0,
            statusLabel: it.statusLabel || 'Downloading...',
            startedAt: it.startedAt || Date.now()
          });
        }
      }

      if (playlistBatchState.active && !playlistBatchState.cancelled && playlistBatchState.pending.length > 0 && playlistBatchState.activeJobs.size < playlistBatchState.concurrency) {
        setTimeout(() => pumpPlaylistBatchQueue(), 300);
      } else if (playlistBatchState.pending.length === 0 && playlistBatchState.activeJobs.size === 0) {
        playlistBatchState.active = false;
      }
      ensureBatchWatchdog();
    }
  } catch (err) {
    console.warn('[MediaSniff] Failed hydrating download state:', err?.message);
  }
})();

function getPlaylistBatchSnapshot() {
  let activePercentSum = 0;
  let currentTitle = '';
  let currentStatus = '';
  let completed = 0;
  let failed = 0;
  let cancelledCount = 0;

  for (const item of playlistBatchState.items) {
    if (item.status === 'complete') completed += 1;
    else if (item.status === 'failed') failed += 1;
    else if (item.status === 'cancelled') cancelledCount += 1;
    else if (item.status === 'downloading') {
      activePercentSum += Math.max(0, Math.min(100, Number(item.percent) || 0));
      if (!currentTitle) {
        currentTitle = item.title || '';
        currentStatus = item.statusLabel || 'Downloading...';
      }
    }
  }

  playlistBatchState.completed = completed;
  playlistBatchState.failed = failed;
  const total = playlistBatchState.items.length || playlistBatchState.total || 0;
  const settledCount = completed + failed + cancelledCount;
  const overallPercent = total > 0
    ? Math.min(100, Math.round(((settledCount * 100) + activePercentSum) / total))
    : 0;

  return {
    active: playlistBatchState.active,
    cancelled: playlistBatchState.cancelled,
    playlistId: playlistBatchState.playlistId,
    playlistTitle: playlistBatchState.playlistTitle,
    playlistFolder: playlistBatchState.playlistFolder,
    total,
    completed,
    failed,
    cancelledCount,
    remaining: playlistBatchState.pending.length + playlistBatchState.activeJobs.size,
    activeCount: playlistBatchState.activeJobs.size,
    overallPercent,
    currentTitle,
    currentStatus,
    lastError: playlistBatchState.lastError,
    items: playlistBatchState.items.map(it => ({
      itemId: it.itemId,
      videoId: it.videoId,
      index: it.index,
      title: it.title,
      channel: it.channel,
      thumbnailUrl: it.thumbnailUrl,
      durationSec: it.durationSec,
      status: it.status,
      percent: it.percent,
      statusLabel: it.statusLabel,
      speedLabel: it.speedLabel,
      error: it.error,
      downloadId: it.downloadId || null
    }))
  };
}

function broadcastPlaylistBatchProgress(immediatePersist = false) {
  schedulePersistDownloadState(immediatePersist);
  chrome.runtime.sendMessage({
    type: 'PLAYLIST_BATCH_PROGRESS',
    batch: getPlaylistBatchSnapshot()
  }).catch(() => {});
}

function pumpPlaylistBatchQueue() {
  if (!playlistBatchState.active || playlistBatchState.cancelled) {
    ensureBatchWatchdog();
    return;
  }
  let startedAny = false;
  const now = Date.now();
  while (
    playlistBatchState.activeJobs.size < playlistBatchState.concurrency &&
    playlistBatchState.pending.length > 0
  ) {
    const next = playlistBatchState.pending.shift();
    if (!next) break;
    const itemEntry = playlistBatchState.items.find(it => it.itemId === next.itemId);
    if (itemEntry) {
      if (itemEntry.status === 'cancelled') continue;
      itemEntry.status = 'downloading';
      itemEntry.percent = 0;
      itemEntry.statusLabel = 'Starting...';
      itemEntry.speedLabel = '';
      itemEntry.error = '';
      itemEntry.downloadId = null;
      itemEntry.startedAt = now;
    }
    playlistBatchState.activeJobs.set(next.itemId, {
      title: next.title,
      percent: 0,
      statusLabel: 'Starting...',
      startedAt: now
    });
    startedAny = true;
    startDownloadJob(next);
  }
  const hasQueued = playlistBatchState.items.some(it => it.status === 'queued' || it.status === 'downloading');
  if (playlistBatchState.activeJobs.size === 0 && playlistBatchState.pending.length === 0 && !hasQueued) {
    playlistBatchState.active = false;
  }
  ensureBatchWatchdog();
  broadcastPlaylistBatchProgress(startedAny || !playlistBatchState.active);
}

function onPlaylistItemProgress(itemId, status, percent, statusLabel, speedLabel = '', errorType = null) {
  const itemEntry = playlistBatchState.items.find(it => it.itemId === itemId);
  if (!itemEntry && !playlistBatchState.activeJobs.has(itemId)) return;

  const isSettled = itemEntry && (
    itemEntry.status === 'complete' ||
    itemEntry.status === 'cancelled' ||
    (itemEntry.status === 'failed' && !playlistBatchState.activeJobs.has(itemId))
  );
  if (isSettled) return;

  const activeEntry = playlistBatchState.activeJobs.get(itemId);
  if (status === 'complete' || status === 'failed' || status === 'cancelled') {
    playlistBatchState.activeJobs.delete(itemId);
    if (status === 'failed' && itemEntry && itemEntry.retriesLeft > 0 && !playlistBatchState.cancelled && errorType !== 'CANCELLED' && errorType !== 'NATIVE_UNAVAILABLE') {
      itemEntry.retriesLeft -= 1;
      itemEntry.status = 'queued';
      itemEntry.percent = 0;
      itemEntry.statusLabel = 'Transient error — retrying...';
      itemEntry.speedLabel = '';
      itemEntry.error = statusLabel || '';
      itemEntry.downloadId = null;
      playlistBatchState.pending.push(itemEntry.jobPayload);
      broadcastPlaylistBatchProgress(true);
      setTimeout(() => pumpPlaylistBatchQueue(), 1500);
      return;
    }
    if (itemEntry) {
      itemEntry.status = status;
      itemEntry.percent = status === 'complete' ? 100 : (itemEntry.percent || 0);
      itemEntry.statusLabel = statusLabel || status;
      itemEntry.speedLabel = '';
      if (status === 'failed') {
        itemEntry.error = statusLabel || 'Download failed';
        playlistBatchState.lastError = itemEntry.error;
      }
    }
    pumpPlaylistBatchQueue();
  } else {
    if (activeEntry) {
      activeEntry.percent = Number(percent) || 0;
      activeEntry.statusLabel = statusLabel || 'Downloading...';
    }
    if (itemEntry) {
      itemEntry.status = 'downloading';
      itemEntry.percent = Number(percent) || 0;
      itemEntry.statusLabel = statusLabel || 'Downloading...';
      itemEntry.speedLabel = speedLabel || '';
    }
    broadcastPlaylistBatchProgress(false);
  }
}

function sanitizeBatchFilename(rawName, ext = '.mp4') {
  const clean = String(rawName || 'video')
    .normalize('NFC')
    .replace(/[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/g, '')
    .replace(/[\x00-\x1f\x7f-\x9f\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF\uFFF0-\uFFFF]/g, '')
    .replace(/[/\\_]+/g, ' ')
    .replace(/&/g, 'and')
    .replace(/[<>:"|?*]/g, '')
    .replace(/\.{2,}/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
  const base = (clean || 'video').slice(0, 110).replace(/^[\s.]+|[\s.]+$/g, '') || 'video';
  const normExt = ext.startsWith('.') ? ext : `.${ext}`;
  return `${base}${normExt}`;
}

function cancelDownloadJob(itemId) {
  chrome.runtime.sendMessage({
    type: 'CANCEL_BACKGROUND_DOWNLOAD',
    itemId
  }).catch(() => {});
  activeDownloads.delete(itemId);
  if (globalThis._fallbackTracker) {
    globalThis._fallbackTracker.delete(itemId);
  }
  if (nativeBridge.isConnected) {
    nativeBridge.cancelDownload(itemId);
  }
  if (activeDownloads.size === 0 && !playlistBatchState.active && !streamToDiskBatchActive) {
    clearDownloadHeadersRule();
    clearYouTubeHeadersSessionRule({ force: false });
  }
  upsertSingleHistory({
    itemId,
    status: 'cancelled',
    percent: 0,
    statusLabel: 'Download cancelled',
    speedLabel: '',
    errorType: 'CANCELLED'
  });
  schedulePersistDownloadState(true);
  onPlaylistItemProgress(itemId, 'cancelled', 0, 'Download cancelled', '', 'CANCELLED');
  chrome.runtime.sendMessage({
    type: 'BACKGROUND_DOWNLOAD_PROGRESS',
    itemId,
    status: 'cancelled',
    percent: 0,
    statusLabel: 'Download cancelled',
    speedLabel: '',
    errorType: 'CANCELLED'
  }).catch(() => {});
}

function startDownloadJob({ itemId, item, downloadType, options }) {
  console.log('[MediaSniff SW] startDownloadJob:', { itemId, downloadType, options });
  return (async () => {
    // Sync latest direct URLs and audioUrl from mediaRegistry and pending maps
      for (const [tId, tabMedia] of mediaRegistry.entries()) {
        if (tabMedia.has(itemId)) {
          const regItem = tabMedia.get(itemId);
          item = Object.assign({}, regItem, item);
          item.directAudioUrls = Object.assign({}, regItem.directAudioUrls || {}, item.directAudioUrls || {});
          item.directVideoUrls = Object.assign({}, regItem.directVideoUrls || {}, item.directVideoUrls || {});
          if (regItem.audioUrl) item.audioUrl = regItem.audioUrl;
          if (regItem.videoUrl) item.videoUrl = regItem.videoUrl;
          if (regItem.rawAdaptiveFormats) item.rawAdaptiveFormats = regItem.rawAdaptiveFormats;
          if (regItem.rawFormats) item.rawFormats = regItem.rawFormats;
          if (regItem.jsUrl) item.jsUrl = regItem.jsUrl;
          if (regItem.visitorData) item.visitorData = regItem.visitorData;
          if (regItem.poToken) item.poToken = regItem.poToken;
          break;
        }
      }

      const yId = item?.youtubeId || (item?.url && getActiveYouTubeVideoId(item.url));
      if (yId) {
        for (const [key, ptEntry] of pendingYouTubePoTokens.entries()) {
          if (ptEntry?.poToken && (!ptEntry.videoId || ptEntry.videoId === yId) && !item.poToken) {
            item.poToken = ptEntry.poToken;
          }
        }
        for (const [key, pendingA] of pendingYouTubeAudio.entries()) {
          if (key.endsWith(`_${yId}`) || key.endsWith('_active')) {
            item.directAudioUrls = Object.assign({}, item.directAudioUrls || {}, pendingA);
            if (!item.audioUrl && (pendingA.mp4 || pendingA.default || pendingA.webm)) {
              item.audioUrl = pendingA.mp4 || pendingA.default || pendingA.webm;
            }
          }
        }
        for (const [key, pendingV] of pendingYouTubeVideo.entries()) {
          if (key.endsWith(`_${yId}`) || key.endsWith('_active')) {
            item.directVideoUrls = Object.assign({}, item.directVideoUrls || {}, pendingV);
            if (!item.videoUrl) {
              item.videoUrl = pendingV['1080'] || Object.values(pendingV)[0];
            }
          }
        }
      }

      // Keep mediaRegistry updated with these live direct URLs
      for (const [tId, tabMedia] of mediaRegistry.entries()) {
        if (tabMedia.has(itemId)) {
          const regItem = tabMedia.get(itemId);
          regItem.directAudioUrls = Object.assign({}, regItem.directAudioUrls || {}, item.directAudioUrls || {});
          regItem.directVideoUrls = Object.assign({}, regItem.directVideoUrls || {}, item.directVideoUrls || {});
          if (item.audioUrl) regItem.audioUrl = item.audioUrl;
          if (item.videoUrl) regItem.videoUrl = item.videoUrl;
          break;
        }
      }

      if (item.source === 'youtube' || item.youtubeId) {
        console.log('[YT DOWNLOAD SNAPSHOT]', {
          id: item.id,
          youtubeId: item.youtubeId,
          directAudioKeys: Object.keys(item.directAudioUrls || {}),
          directVideoKeys: Object.keys(item.directVideoUrls || {}),
          hasAudioUrl: Boolean(item.audioUrl),
          audioUrl: item.audioUrl,
          options
        });
      }

      const referer = item?.referer || options?.referer || null;
      const involvedUrls = [item?.url];
      const qualityIndex = options?.qualityIndex !== undefined ? parseInt(options.qualityIndex) : 0;
      const audioIndex = options?.audioIndex !== undefined ? parseInt(options.audioIndex) : 0;
      
      const selectedVariant = item?.variants?.[qualityIndex] || item?.variants?.[0];
      if (selectedVariant?.url) involvedUrls.push(selectedVariant.url);
      if (selectedVariant?.initUrl) involvedUrls.push(selectedVariant.initUrl);
      if (selectedVariant?.segments?.[0]) {
        const s0 = selectedVariant.segments[0];
        involvedUrls.push(typeof s0 === 'string' ? s0 : s0?.url);
      }
      const selectedAudio = item?.audioRenditions?.[audioIndex] || item?.audioRenditions?.[0];
      if (selectedAudio?.url) involvedUrls.push(selectedAudio.url);
      if (selectedAudio?.initUrl) involvedUrls.push(selectedAudio.initUrl);
      if (selectedAudio?.segments?.[0]) {
        const a0 = selectedAudio.segments[0];
        involvedUrls.push(typeof a0 === 'string' ? a0 : a0?.url);
      }
      if (Array.isArray(item?.variants)) {
        for (const v of item.variants) {
          if (v?.url) involvedUrls.push(v.url);
          if (v?.initUrl) involvedUrls.push(v.initUrl);
        }
      }

      const isYouTubeEarly = item?.source === 'youtube' || (item?.url && (item.url.includes('youtube.com') || item.url.includes('googlevideo.com')));
      if (!isYouTubeEarly && (referer || item?.requestHeaders)) {
        await setDownloadHeadersRule(item?.url || selectedVariant?.url, referer, involvedUrls.filter(Boolean), item?.requestHeaders || getCapturedRequestHeaders(item?.url));
      }

      // Check if any card on this tab or any tab already has segments for variant
      if (selectedVariant && (!selectedVariant.segments || selectedVariant.segments.length === 0)) {
        for (const mediaMap of mediaRegistry.values()) {
          for (const existingItem of mediaMap.values()) {
            if (existingItem.segments?.length > 0) {
              const urlMatches = existingItem.url === selectedVariant.url ||
                getBaseUrl(existingItem.url) === getBaseUrl(selectedVariant.url) ||
                (selectedVariant.url && existingItem.url.includes(selectedVariant.url.split('?')[0]));
              if (urlMatches) {
                selectedVariant.segments = existingItem.segments;
                selectedVariant.initUrl = existingItem.initUrl;
                console.log('[MediaSniff] Reused pre-sniffed segments from existing card for variant.');
                break;
              }
            }
          }
          if (selectedVariant.segments) break;
        }
      }

      // Pre-fetch variant segments in background service worker if still missing
      if (downloadType === 'stream') {
        if (selectedVariant && (!selectedVariant.segments || selectedVariant.segments.length === 0)) {
          try {
            const vContent = await fetchManifest(selectedVariant.url, referer);
            const vParsed = HLSParser.parse(vContent, selectedVariant.url);
            if (vParsed.segments?.length > 0) {
              selectedVariant.segments = vParsed.segments;
              selectedVariant.initUrl = vParsed.initSegment || null;
            }
          } catch (e) {
            console.warn('[MediaSniff] Failed pre-fetching variant playlist in worker:', e.message);
          }
        } else if ((!item.segments || item.segments.length === 0) && (!item.variants || item.variants.length === 0)) {
          try {
            const mContent = await fetchManifest(item.url, referer);
            const mParsed = HLSParser.parse(mContent, item.url);
            if (mParsed.type === 'media' && mParsed.segments?.length > 0) {
              item.segments = mParsed.segments;
              item.initUrl = mParsed.initSegment || null;
            }
          } catch (e) {
            console.warn('[MediaSniff] Failed pre-fetching stream playlist in worker:', e.message);
          }
        }
      } else if (downloadType === 'mux') {
        if (selectedVariant && (!selectedVariant.segments || selectedVariant.segments.length === 0)) {
          try {
            const vContent = await fetchManifest(selectedVariant.url, referer);
            const vParsed = HLSParser.parse(vContent, selectedVariant.url);
            if (vParsed.segments?.length > 0) {
              selectedVariant.segments = vParsed.segments;
              selectedVariant.initUrl = vParsed.initSegment || null;
            } else if (vParsed.variants?.length > 0) {
              const vSubUrl = vParsed.variants[0].url;
              const vSubContent = await fetchManifest(vSubUrl, referer);
              const vSubParsed = HLSParser.parse(vSubContent, vSubUrl);
              if (vSubParsed.segments?.length > 0) {
                selectedVariant.segments = vSubParsed.segments;
                selectedVariant.initUrl = vSubParsed.initSegment || null;
              }
            }
          } catch (e) {
            console.warn('[MediaSniff] Failed pre-fetching video variant in worker:', e.message);
          }
        }
        if (selectedAudio && selectedAudio.url && (!selectedAudio.segments || selectedAudio.segments.length === 0 || !selectedAudio.initUrl)) {
          try {
            const aContent = await fetchManifest(selectedAudio.url, referer);
            const aParsed = HLSParser.parse(aContent, selectedAudio.url);
            if (aParsed.segments?.length > 0) {
              selectedAudio.segments = aParsed.segments;
              selectedAudio.initUrl = aParsed.initSegment || null;
            } else if (aParsed.variants?.length > 0) {
              const aSubUrl = aParsed.variants[0].url;
              const aSubContent = await fetchManifest(aSubUrl, referer);
              const aSubParsed = HLSParser.parse(aSubContent, aSubUrl);
              if (aSubParsed.segments?.length > 0) {
                selectedAudio.segments = aSubParsed.segments;
                selectedAudio.initUrl = aSubParsed.initSegment || null;
              }
            }
          } catch (e) {
            console.warn('[MediaSniff] Failed pre-fetching audio rendition in worker:', e.message);
          }
        }
      }

      activeDownloads.set(itemId, {
        itemId,
        status: 'downloading',
        percent: 0,
        statusLabel: 'Preparing...',
        speedLabel: ''
      });
      upsertSingleHistory({
        itemId,
        item,
        downloadType,
        options,
        status: 'downloading',
        percent: 0,
        statusLabel: 'Preparing...',
        speedLabel: ''
      });
      schedulePersistDownloadState(true);
      // Broadcast initial state immediately to popup
      chrome.runtime.sendMessage({
        type: 'BACKGROUND_DOWNLOAD_PROGRESS',
        itemId,
        status: 'downloading',
        percent: 0,
        statusLabel: 'Preparing...',
        speedLabel: ''
      }).catch(() => {});

      // Tracking set for fallbacks to avoid duplicate triggers across async events
      if (!globalThis._fallbackTracker) {
        globalThis._fallbackTracker = new Set();
      }
      const fallbackTracker = globalThis._fallbackTracker;

      const broadcastProgress = (status, percent, statusLabel, rawError = null, speedLabel = '') => {
        let errorType = null;
        const isTerminal = (status === 'complete' || status === 'failed' || status === 'cancelled');
        if (isTerminal) {
          activeDownloads.delete(itemId);
          fallbackTracker.delete(itemId);
        } else {
          activeDownloads.set(itemId, {
            itemId,
            status,
            percent,
            statusLabel,
            speedLabel
          });
        }
        if (status === 'failed') {
          const classified = classifyError(statusLabel, rawError);
          statusLabel = classified.message;
          errorType = classified.type;
        }
        upsertSingleHistory({
          itemId,
          status,
          percent: status === 'complete' ? 100 : percent,
          statusLabel,
          speedLabel,
          errorType
        });
        schedulePersistDownloadState(isTerminal);
        onPlaylistItemProgress(itemId, status, percent, statusLabel, speedLabel, errorType);
        chrome.runtime.sendMessage({
          type: 'BACKGROUND_DOWNLOAD_PROGRESS',
          itemId,
          status,
          percent,
          statusLabel,
          speedLabel,
          errorType
        }).catch(() => {});
      };

      const triggerBrowserFallback = async (reason, fallbackType = 'youtube') => {
        if (fallbackTracker.has(itemId)) {
          console.log('[MediaSniff] Fallback already active for item:', itemId);
          return;
        }
        fallbackTracker.add(itemId);
        console.warn(`[MediaSniff] Triggering in-browser fallback (${fallbackType}) for ${itemId}: ${reason}`);
        try {
          await dispatchToOffscreen({
            type: 'START_BACKGROUND_DOWNLOAD',
            itemId,
            item,
            downloadType: fallbackType,
            options
          });
        } catch (fallbackErr) {
          fallbackTracker.delete(itemId);
          broadcastProgress('failed', 0, 'In-browser fallback failed: ' + fallbackErr.message, fallbackErr);
        }
      };

      // Source-aware routing (Phase C):
      // 1. YouTube / yt-dlp / Instagram:
      //    ├─ Explicit audio-only button -> always run in-browser audio extractor
      //    ├─ Native available → native yt-dlp
      //    └─ Native unavailable → existing browser pipeline
      const isExplicitAudioOnly = downloadType === 'audio' || Boolean(options?.audioOnly);
      const isInstagram = item.source === 'instagram' || (item.url && (item.url.includes('instagram.com') || item.url.includes('cdninstagram.com')));
      const isYouTubeItem = item.source === 'youtube' || (item.url && (item.url.includes('youtube.com') || item.url.includes('googlevideo.com')));
      const isYouTube = !isExplicitAudioOnly && downloadType !== 'mux' && (downloadType === 'youtube' || isYouTubeItem);
      const isYtDlp = downloadType === 'ytdlp';

      // Native Companion Routing:
      // Only use native companion (yt-dlp / coapp) when explicitly selected by the user
      // (ytdlp button, Engine: yt-dlp (coapp), native_stream, or options.useNative),
      // or when a stream strictly requires native (requiresNative) and browser wasn't forced.
      const useNativeSelected = Boolean(
        !options?.preferBrowser && (
          isYtDlp ||
          downloadType === 'native_stream' ||
          options?.useNative === true ||
          item.requiresNative
        )
      );

      if (useNativeSelected) {
        const isNativeAvailable = await nativeBridge.ping();

        if (isNativeAvailable) {
          let targetUrl = item.streamType === 'direct' ? item.url : (item.masterUrl || item.url || item.pageUrl);
          if (isInstagram) {
            targetUrl = item.pageUrl || (item.shortcode ? `https://www.instagram.com/reel/${item.shortcode}/` : item.url);
          } else if (isYouTube) {
            const yId = item.youtubeId || (item.url && getActiveYouTubeVideoId(item.url)) || (item.pageUrl && getActiveYouTubeVideoId(item.pageUrl));
            if (yId) {
              targetUrl = `https://www.youtube.com/watch?v=${yId}`;
            } else if (item.pageUrl && item.pageUrl.includes('youtube.com/watch')) {
              targetUrl = item.pageUrl;
            }
          }
          
          // Secure cookie delegation (never logged, never sent to UI)
          const cookies = await extractNetscapeCookies(isInstagram ? 'https://www.instagram.com' : targetUrl);
          
          const selectedVariant = (options?.qualityIndex !== undefined && item.variants?.[options.qualityIndex]) || null;
          const targetQuality = options?.ytQuality || options?.quality || (selectedVariant?.height ? String(selectedVariant.height) : null) || '1080';
          const wantsNativeSubs = Boolean((Array.isArray(options?.subIndices) && options.subIndices.length > 0) || (Array.isArray(options?.subLangs) && options.subLangs.length > 0));
          const wantsMultiAudio = Boolean(options?.allAudio || (options?.audioIndices?.length > 1));
          const wantsAllAudio = Boolean(options?.allAudio);
          let targetFilename = options.filename || (options?.audioOnly ? 'audio.m4a' : 'download.mp4');
          if ((wantsNativeSubs || wantsMultiAudio) && !options?.audioOnly) {
            targetFilename = targetFilename.replace(/\.[^.]+$/, '') + '.mkv';
          }
          const payload = {
            action: 'ytdlp_download',
            jobId: itemId,
            url: targetUrl,
            quality: targetQuality,
            audioOnly: Boolean(downloadType === 'audio' || options?.audioOnly),
            embedSubs: wantsNativeSubs,
            subLangs: Array.isArray(options?.subLangs) ? options.subLangs : [],
            allAudio: wantsAllAudio,
            audioLangs: Array.isArray(options?.audioLangs) ? options.audioLangs : [],
            filename: targetFilename,
            ...(options?.subfolder ? { subfolder: options.subfolder } : {}),
            headers: {
              'User-Agent': navigator.userAgent,
              'Referer': isInstagram ? 'https://www.instagram.com/' : (item.pageUrl || item.url || 'https://www.youtube.com/')
            }
          };
          if (cookies) {
            payload.cookies = cookies;
          }

          console.log(`[MediaSniff] Routing ${isInstagram ? 'Instagram' : isYouTube ? 'YouTube' : 'authenticated stream'} to native yt-dlp:`, itemId);
          nativeBridge.sendDownload(itemId, payload, {
            onProgress: (msg) => broadcastProgress('downloading', msg.percent || 0, msg.statusLabel || 'Downloading...', null, msg.speedLabel || ''),
            onComplete: (msg) => broadcastProgress('complete', 100, msg.statusLabel || 'Completed by yt-dlp!'),
            onFailed: async (errorMsg) => {
              if (isYtDlp || downloadType === 'native_stream') {
                const isHostMissing = /host disconnected|not found|specified native messaging/i.test(errorMsg || '');
                broadcastProgress(
                  'failed',
                  0,
                  isHostMissing ? 'Native companion app (coapp) is not installed or registered. Run coapp\\install.bat.' : (errorMsg || 'yt-dlp failed'),
                  isHostMissing ? 'NATIVE_UNAVAILABLE' : errorMsg
                );
                return;
              }
              console.warn('[MediaSniff] Native yt-dlp failed, falling back to browser offscreen pipeline:', errorMsg);
              if (isInstagram && (item.url || item.directMp4Urls)) {
                let dlUrl = item.url;
                if (item.availableQualities?.length > 0) {
                  dlUrl = item.availableQualities[0].url;
                }
                downloadWithFilename({
                  url: dlUrl,
                  filename: sanitizeFilename(options.filename || item.filename) || 'download.mp4',
                  saveAs: true
                });
                broadcastProgress('complete', 100, 'Downloaded via direct MP4 fallback');
                return;
              }
              const fallbackType = (downloadType === 'audio' || options?.audioOnly)
                ? 'audio'
                : (isYouTube ? 'youtube' : (downloadType === 'mux' || selectedAudio ? 'mux' : 'stream'));
              triggerBrowserFallback(errorMsg, fallbackType);
            }
          });
          return;
        } else if (downloadType === 'ytdlp' || downloadType === 'native_stream') {
          if (isInstagram && (item.url || item.directMp4Urls) && !isYtDlp) {
            let dlUrl = item.url;
            if (item.availableQualities?.length > 0) {
              dlUrl = item.availableQualities[0].url;
            }
            downloadWithFilename({
              url: dlUrl,
              filename: sanitizeFilename(options.filename || item.filename) || 'download.mp4',
              saveAs: true
            });
            broadcastProgress('complete', 100, 'Downloaded via direct MP4');
            return;
          }
          // Explicitly report missing native companion instead of silently running in-browser downloader
          broadcastProgress('failed', 0, 'Native companion app (coapp) not installed or not running. Run coapp\\install.bat.', 'NATIVE_UNAVAILABLE');
          return;
        }
        console.log(`[MediaSniff] Native host unavailable; routing ${isInstagram ? 'Instagram' : isYouTube ? 'YouTube' : 'HLS/DASH'} to in-browser pipeline.`);
      }

      // 3. Public / Simple HLS/DASH or Native Fallback:
      //    → existing browser/WASM path
      const offscreenType = (downloadType === 'audio' || options?.audioOnly)
        ? 'audio'
        : (isYouTube ? 'youtube' : downloadType);
      console.log('[MediaSniff SW] Dispatching START_BACKGROUND_DOWNLOAD to offscreen:', { itemId, downloadType: offscreenType, options });
      await dispatchToOffscreen({
        type: 'START_BACKGROUND_DOWNLOAD',
        itemId, item, downloadType: offscreenType, options
      });
    })().catch(err => {
      console.error('[MediaSniff] Failed to start background download:', err);
      activeDownloads.delete(itemId);
      const classified = classifyError(err.message, err);
      onPlaylistItemProgress(itemId, 'failed', 0, classified.message, '', classified.type);
      chrome.runtime.sendMessage({
        type: 'BACKGROUND_DOWNLOAD_PROGRESS',
        itemId,
        status: 'failed',
        percent: 0,
        statusLabel: classified.message,
        speedLabel: '',
        errorType: classified.type
      }).catch(() => {});
    });
}

  // Start background download (opens offscreen document and delegates task)

// ─── Content Script Messages ────────────────────────────────────────
chrome.runtime.onMessage.addListener((message, sender, sendResponse) => {
  if (message.type === 'GET_MEDIA') {
    const tabId = message.tabId;
    (async () => {
      try {
        if (tabId != null && !isNaN(tabId)) {
          let tabMedia = mediaRegistry.get(tabId);
          if (!tabMedia || tabMedia.size === 0) {
            tabMedia = await restoreTabMedia(tabId);
          }
          let items = tabMedia ? Array.from(tabMedia.values()) : [];
          for (const it of items) {
            if (it && !it.eligibility) {
              it.eligibility = MediaEligibilityDetector.classify(it);
            }
          }
          let tabPlaylistId = null;
          let tabPlaylistUrl = null;
          try {
            const tab = await chrome.tabs.get(tabId);
            if (tab?.url) {
              tabPlaylistId = extractYouTubePlaylistId(tab.url);
              if (tabPlaylistId) tabPlaylistUrl = tab.url;
            }
            const activeYtId = tab?.url ? getActiveYouTubeVideoId(tab.url) : null;
            if (activeYtId) {
              const liveMap = mediaRegistry.get(tabId);
              if (liveMap) {
                let purged = false;
                for (const [mId, m] of liveMap.entries()) {
                  if (m && m.source === 'youtube' && m.youtubeId && m.youtubeId !== activeYtId) {
                    liveMap.delete(mId);
                    purged = true;
                  }
                }
                if (purged) items = Array.from(liveMap.values());
              }
              const hasFullYt = items.some(i =>
                i && i.source === 'youtube' && i.youtubeId === activeYtId &&
                Array.isArray(i.rawAdaptiveFormats) && i.rawAdaptiveFormats.length > 0
              );
              if (!hasFullYt) {
                chrome.tabs.sendMessage(tabId, { type: 'MS_RESCAN_NOW', videoId: activeYtId }).catch(() => {});
                await hydrateYouTubeTabFromWatchPage(tabId, activeYtId);
                const refreshedMap = mediaRegistry.get(tabId);
                if (refreshedMap) {
                  items = Array.from(refreshedMap.values());
                }
              }
            }
            if (activeYtId && !items.some(i => i && (i.youtubeId === activeYtId || (i.source === 'youtube' && i.id === `yt-${activeYtId}`)))) {
              const cleanTitle = (tab.title || `YouTube Video (${activeYtId})`).replace(/\s*-\s*YouTube$/i, '').trim() || `YouTube Video (${activeYtId})`;
              const pendingAudio = pendingYouTubeAudio.get(`${tabId}_${activeYtId}`);
              const pendingVideo = pendingYouTubeVideo.get(`${tabId}_${activeYtId}`);
              const fallbackItem = {
                id: `yt-${activeYtId}`,
                type: 'video',
                source: 'youtube',
                youtubeId: activeYtId,
                url: `https://www.youtube.com/watch?v=${activeYtId}`,
                pageUrl: tab.url,
                title: cleanTitle,
                thumbnail: `https://i.ytimg.com/vi/${activeYtId}/hqdefault.jpg`,
                variants: [],
                availableQualities: [
                  { label: '2160p (4K)', height: 2160, width: 3840 },
                  { label: '1440p (2K)', height: 1440, width: 2560 },
                  { label: '1080p', height: 1080, width: 1920 },
                  { label: '720p', height: 720, width: 1280 },
                  { label: '480p', height: 480, width: 854 },
                  { label: '360p', height: 360, width: 640 }
                ],
                directAudioUrls: pendingAudio ? { ...pendingAudio } : {},
                directVideoUrls: pendingVideo ? { ...pendingVideo } : {},
                audioUrl: pendingAudio?.mp4 || pendingAudio?.webm || pendingAudio?.default || null,
                videoUrl: pendingVideo?.['1080'] || pendingVideo?.['720'] || pendingVideo?.default || null,
                timestamp: Date.now()
              };
              const targetMap = mediaRegistry.get(tabId) || new Map();
              targetMap.set(fallbackItem.id, fallbackItem);
              mediaRegistry.set(tabId, targetMap);
              debouncedPersist(tabId);
              updateBadge(tabId);
              items = Array.from(targetMap.values());
            }
          } catch (_) {}
          sendResponse({ media: items.map(stripSensitiveMediaFields), playlistId: tabPlaylistId, playlistUrl: tabPlaylistUrl });
        } else {
          // If no tabId specified, return all items from all active tab registries
          const allItems = [];
          for (const map of mediaRegistry.values()) {
            allItems.push(...map.values());
          }
          sendResponse({ media: allItems.map(stripSensitiveMediaFields), playlistId: null, playlistUrl: null });
        }
      } catch (err) {
        console.warn('[MediaSniff] Error handling GET_MEDIA:', err);
        sendResponse({ media: [], playlistId: null, playlistUrl: null });
      }
    })();
    return true;
  }
  if (message.type === 'CLEAR_MEDIA') {
    mediaRegistry.delete(message.tabId);
    clearTabMediaStorage(message.tabId);
    updateBadge(message.tabId);
    sendResponse({ success: true });
    return true;
  }
  if (message.type === 'GET_DIAGNOSTIC_STATE') {
    let activeItem = null;
    const allItems = [];
    for (const map of mediaRegistry.values()) {
      allItems.push(...map.values());
    }
    const ytItem = allItems.find(i => i.source === 'youtube' || i.youtubeId);
    if (ytItem) {
      activeItem = {
        id: ytItem.id,
        youtubeId: ytItem.youtubeId,
        directVideoKeys: Object.keys(ytItem.directVideoUrls || {}),
        directAudioKeys: Object.keys(ytItem.directAudioUrls || {}),
        hasMp4Audio: Boolean(ytItem.directAudioUrls?.mp4),
        hasWebmAudio: Boolean(ytItem.directAudioUrls?.webm),
        audioUrl: ytItem.audioUrl,
        videoUrl: ytItem.videoUrl
      };
    }
    sendResponse({
      build: MEDIA_SNIFF_BUILD,
      itemCount: allItems.length,
      activeYouTubeItem: activeItem,
      pendingAudioEntries: Array.from(pendingYouTubeAudio.entries()).map(([k, v]) => ({ key: k, formats: Object.keys(v || {}) })),
      pendingVideoEntries: Array.from(pendingYouTubeVideo.entries()).map(([k, v]) => ({ key: k, formats: Object.keys(v || {}) }))
    });
    return true;
  }
  if (message.type === 'PAGE_METADATA' && sender.tab) {
    const tabId = sender.tab.id;
    const prev = tabLastMeta.get(tabId) || {};
    const cleanIncomingTitle = (message.title && !isBoilerplateTitle(message.title)) ? message.title : '';
    const cleanRawTitle = (message.rawTitle && !isBoilerplateTitle(message.rawTitle)) ? message.rawTitle : '';
    const nextMeta = {
      title: cleanIncomingTitle || prev.title || '',
      rawTitle: cleanRawTitle || prev.rawTitle || '',
      thumbnail: message.thumbnail || prev.thumbnail || null,
      hasEmeMediaKeys: Boolean(message.hasEmeMediaKeys),
      duration: Number(message.duration) > 0 ? Number(message.duration) : (prev.duration || 0),
      pageUrl: message.pageUrl || sender.tab.url || prev.pageUrl || ''
    };
    tabLastMeta.set(tabId, nextMeta);
    if (nextMeta.rawTitle) tabLastTitle.set(tabId, nextMeta.rawTitle);

    const tabMedia = mediaRegistry.get(tabId);
    if (tabMedia && tabMedia.size > 0) {
      let updated = false;
      for (const m of tabMedia.values()) {
        if (!m || m.source === 'youtube' || m.source === 'instagram' || m.source === 'vimeo') continue;
        if (nextMeta.title && !m.contentDispositionFilename && !m.elementTitle && (!m.title || isBoilerplateTitle(m.title) || m.title === m.metaTitle || m.metaTitle !== nextMeta.title)) {
          m.metaTitle = nextMeta.title;
          m.title = nextMeta.title;
          updated = true;
        }
        if (nextMeta.thumbnail && !m.thumbnail) {
          m.thumbnail = nextMeta.thumbnail;
          updated = true;
        }
        if (nextMeta.duration > 0 && !m.totalDuration && tabMedia.size === 1) {
          m.totalDuration = nextMeta.duration;
          updated = true;
        }
        if (nextMeta.hasEmeMediaKeys && !m.isProtected) {
          m.isProtected = true;
          m.eligibility = MediaEligibilityDetector.classify(m);
          updated = true;
        }
      }
      if (updated) {
        debouncedPersist(tabId);
        notifyPopup(tabId, 200);
      }
    }
    return;
  }
  if (message.type === 'MANIFEST_DETECTED') {
  if (sender.tab) {
    const tabId = sender.tab.id;
    handleManifestDetected({
      tabId,
      url: message.url,
      content: message.content,
      manifestType: message.manifestType || 'hls',
      pageUrl: message.pageUrl || sender.tab.url,
      title: message.title,
      thumbnail: message.thumbnail
    });
  }
  return;
}

  if (message.type === 'DOM_MEDIA') {
    if (sender.tab) {
      const tabId = sender.tab.id;
      const tabUrl = sender.tab.url || '';
      // Platform gating: ignore generic DOM elements on specialized platforms
      if (tabUrl.includes('instagram.com') || tabUrl.includes('youtube.com') || tabUrl.includes('youtu.be')) {
        return;
      }
      const tabMedia = getTabMedia(tabId);
      const hasVimeoMaster = Array.from(tabMedia.values()).some(m => m.source === 'vimeo' && m.variants?.length > 0);
      if (hasVimeoMaster && tabUrl.includes('vimeo.com')) {
        return;
      }
      const tabMeta = tabLastMeta.get(tabId);
      const rawTabTitle = tabLastTitle.get(tabId);
      const pageMetaTitle = [message.title, tabMeta?.title, rawTabTitle].find(t => t && !isBoilerplateTitle(t)) || null;
      const pageThumb = message.thumbnail || tabMeta?.thumbnail || null;
      const urlMeta = message.urlMeta || {};

      for (const mediaUrl of message.urls) {
        const ctxMeta = urlMeta[mediaUrl] || null;
        const itemTitle = (ctxMeta?.title && !isBoilerplateTitle(ctxMeta.title)) ? ctxMeta.title : pageMetaTitle;
        const itemThumb = ctxMeta?.thumbnail || pageThumb;

        if (
          INSTAGRAM_CDN_PATTERN.test(mediaUrl) ||
          /[?&](?:bytestart|byteend|sq)=/i.test(mediaUrl) ||
          SEGMENT_PATTERNS.test(mediaUrl) ||
          SEGMENT_URL_PATTERNS.some(p => p.test(mediaUrl))
        ) {
          continue;
        }
        if (HLS_EXTENSIONS.test(mediaUrl)) {
          handleManifestDetected({
            tabId,
            url: mediaUrl,
            manifestType: 'hls',
            pageUrl: sender.tab.url,
            title: itemTitle,
            thumbnail: itemThumb
          });
          continue;
        }
        if (DASH_EXTENSIONS.test(mediaUrl)) {
          handleManifestDetected({
            tabId,
            url: mediaUrl,
            manifestType: 'dash',
            pageUrl: sender.tab.url,
            title: itemTitle,
            thumbnail: itemThumb
          });
          continue;
        }
        const canonical = getCanonicalMediaKey(mediaUrl);
        const existingItem = Array.from(tabMedia.values()).find(m => {
          if (m.url === mediaUrl || getCanonicalMediaKey(m.url) === canonical) return true;
          if (m.variants?.some(v => v.url === mediaUrl || getCanonicalMediaKey(v.url) === canonical)) return true;
          if (m.audioRenditions?.some(a => a.url === mediaUrl || getCanonicalMediaKey(a.url) === canonical)) return true;
          // Suppress DOM stub if exact same manifest host & pathname already registered as parsed HLS/DASH
          try {
            const mu = new URL(m.url);
            const uu = new URL(mediaUrl);
            if (mu.hostname === uu.hostname && mu.pathname === uu.pathname && (m.streamType === 'hls' || m.streamType === 'dash')) return true;
          } catch (_) {}
          return false;
        });
        if (existingItem) {
          // Enrich already-captured webRequest item with per-video element caption/poster if available
          if (ctxMeta?.title && !existingItem.elementTitle && !existingItem.contentDispositionFilename) {
            existingItem.elementTitle = ctxMeta.title;
            existingItem.title = ctxMeta.title;
          }
          if (ctxMeta?.thumbnail && !existingItem.thumbnail) {
            existingItem.thumbnail = ctxMeta.thumbnail;
          }
          if (ctxMeta?.duration > 0 && !existingItem.totalDuration) {
            existingItem.totalDuration = ctxMeta.duration;
          }
          continue;
        }
        const id = `media_${++idCounter}`;
        tabMedia.set(id, {
          id, url: mediaUrl, type: 'video', streamType: 'direct',
          mimeType: 'video/unknown', contentLength: 0, sizeLabel: 'Unknown',
          filename: extractFilename(mediaUrl, ''),
          title: itemTitle || null,
          elementTitle: ctxMeta?.title || null,
          metaTitle: pageMetaTitle || null,
          thumbnail: itemThumb || null,
          quality: 'DOM Element',
          variants: [], audioRenditions: [], subtitles: [], isEncrypted: false, isLive: false,
          totalDuration: ctxMeta?.duration || 0, segmentCount: 0, parsed: false,
          referer: sender.tab.url || null,
          requestHeaders: getCapturedRequestHeaders(mediaUrl),
          source: 'dom', timestamp: Date.now()
        });
      }
      updateBadge(tabId);
      notifyPopup(tabId);
    }
    return;
  }
  if (message.type === 'DOM_EMBED') {
    if (sender.tab) {
      const tabId = sender.tab.id;
      for (const embed of message.embeds) {
        const tabMedia = getTabMedia(tabId);

        if (embed.type === 'vimeo') {
          resolveVimeoConfig(embed.id, sender.tab.url || embed.url, tabId, embed.title);
          continue;
        }

        // Deduplicate: check if this YouTube ID is already registered or URL exists
        const isDuplicate = Array.from(tabMedia.values()).some(m => {
          if (embed.type === 'youtube' && m.source === 'youtube' && m.youtubeId === embed.id) return true;
          if (m.url === embed.url) return true;
          return false;
        });

        if (!isDuplicate) {
          const id = `media_${++idCounter}`;
          if (embed.type === 'youtube') {
            tabMedia.set(id, {
              id,
              url: embed.url,
              type: 'video',
              streamType: 'direct',
              mimeType: 'video/mp4',
              contentLength: 0,
              sizeLabel: 'YouTube',
              filename: embed.title || 'YouTube Video',
              quality: 'Embedded Video',
              variants: [],
              audioRenditions: [],
              subtitles: [],
              isEncrypted: false,
              isLive: false,
              totalDuration: 0,
              segmentCount: 0,
              parsed: true,
              source: 'youtube',
              youtubeId: embed.id,
              thumbnail: `https://img.youtube.com/vi/${embed.id}/hqdefault.jpg`,
              timestamp: Date.now()
            });
          } else {
            tabMedia.set(id, {
              id,
              url: embed.url,
              type: 'video',
              streamType: 'direct',
              mimeType: 'video/unknown',
              contentLength: 0,
              sizeLabel: embed.type.toUpperCase(),
              filename: embed.title || `${embed.type} Video`,
              quality: 'Embedded Video',
              variants: [],
              audioRenditions: [],
              subtitles: [],
              isEncrypted: false,
              isLive: false,
              totalDuration: 0,
              segmentCount: 0,
              parsed: false,
              source: 'dom',
              thumbnail: null,
              timestamp: Date.now()
            });
          }
        }
      }
      updateBadge(tabId);
      notifyPopup(tabId);
    }
    return;
  }
  // Sniffed GoogleVideo URL from content script
  if (message.type === 'SNIFFED_GOOGLEVIDEO_URL') {
    if (sender.tab && message.url) {
      handleRequest({
        tabId: sender.tab.id,
        url: message.url,
        documentUrl: sender.tab.url,
        initiator: sender.tab.url,
        type: 'media'
      });
    }
    return;
  }
  if (message.type === 'YOUTUBE_POTOKEN' && sender.tab && message.poToken) {
    const tabId = sender.tab.id;
    pendingYouTubePoTokens.set(tabId, { poToken: message.poToken, videoId: message.videoId || null });
    const tabMedia = getTabMedia(tabId);
    for (const m of tabMedia.values()) {
      if (m.source === 'youtube' && (!message.videoId || !m.youtubeId || m.youtubeId === message.videoId)) {
        m.poToken = message.poToken;
      }
    }
    return;
  }
  // YouTube player data from content script
  if (message.type === 'YOUTUBE_DATA') {
    if (sender.tab) {
      const tabId = sender.tab.id;
      const tabMedia = getTabMedia(tabId);
      const info = message.videoInfo;
      if (!info || !info.videoId) return;

      // Prefer message.pageUrl (synchronous in-tab location.href) over sender.tab.url (can lag on pushState)
      const tabUrl = message.pageUrl || sender.tab?.url || '';
      const activeVid = getActiveYouTubeVideoId(tabUrl) || getActiveYouTubeVideoId(sender.tab?.url || '');
      if (activeVid && info.videoId !== activeVid) {
        console.log(`[MediaSniff] Ignoring YouTube ad / secondary player response for ${info.videoId} (expected ${activeVid})`);
        return;
      }

      if (activeVid) {
        // Clean up any stale YouTube cards or ad stubs on this tab so only the active video is presented
        for (const [existingId, existingItem] of tabMedia.entries()) {
          if (existingItem.source === 'youtube' && existingItem.youtubeId !== info.videoId) {
            tabMedia.delete(existingId);
          }
        }
      }

      upsertYouTubeDataForTab(tabId, message);
    }
    return;
  }
  // Vimeo player data from content script
  if (message.type === 'VIMEO_DATA') {
    if (sender.tab) {
      const tabId = sender.tab.id;
      const { vimeoId, title, duration, thumbnail, masterHlsUrl, progressive, pageUrl } = message;
      const tabMedia = getTabMedia(tabId);

      // Clean up any existing dummy / stub items for this video
      for (const [mId, m] of tabMedia.entries()) {
        if (m.source === 'vimeo' && m.vimeoId === vimeoId) {
          tabMedia.delete(mId);
        } else if (vimeoId && m.url && m.url.includes(vimeoId) && m.streamType === 'direct' && !m.url.includes('.mp4')) {
          tabMedia.delete(mId);
        } else if (m.url && m.url.includes('skyfire.vimeocdn.com') && (!m.variants || m.variants.length === 0)) {
          tabMedia.delete(mId);
        }
      }

      const id = `media_${++idCounter}`;
      const smartFilename = sanitizeFilename(title) || 'Vimeo Video';

      const item = {
        id,
        url: masterHlsUrl || (progressive?.[0]?.url || ''),
        type: masterHlsUrl ? 'stream' : 'video',
        streamType: masterHlsUrl ? 'hls' : 'direct',
        mimeType: masterHlsUrl ? 'application/x-mpegurl' : (progressive?.[0]?.mime || 'video/mp4'),
        contentLength: 0,
        sizeLabel: masterHlsUrl ? 'HLS' : 'MP4',
        filename: smartFilename,
        quality: null,
        variants: [],
        audioRenditions: [],
        subtitles: [],
        isEncrypted: false,
        isLive: false,
        totalDuration: duration,
        segmentCount: 0,
        parsed: false,
        source: 'vimeo',
        vimeoId,
        thumbnail,
        referer: pageUrl,
        directMp4Urls: {},
        progressive: progressive || [],
        timestamp: Date.now()
      };

      if (progressive) {
        for (const prog of progressive) {
          if (prog.height && prog.url) {
            item.directMp4Urls[String(prog.height)] = prog.url;
            item.directMp4Urls[prog.quality] = prog.url;
          }
        }
      }

      if (masterHlsUrl) {
        fetchManifest(masterHlsUrl, pageUrl).then(async (manifestContent) => {
          await parseHLSManifest(item, manifestContent, masterHlsUrl, tabId);
          item.parsed = true;
          tabMedia.set(id, item);
          pruneDuplicateTabMedia(tabId, item);
          updateBadge(tabId);
          notifyPopup(tabId);
        }).catch((err) => {
          console.warn('[MediaSniff] Failed to fetch Vimeo master manifest:', err.message);
          if (progressive && progressive.length > 0) {
            item.streamType = 'direct';
            item.type = 'video';
            item.variants = progressive.map(p => ({
              url: p.url,
              resolution: `${p.width}x${p.height}`,
              width: p.width,
              height: p.height,
              label: p.quality || `${p.height}p`,
              isDirect: true
            }));
            item.quality = item.variants[0]?.label || 'Direct MP4';
            item.parsed = true;
          }
          tabMedia.set(id, item);
          updateBadge(tabId);
          notifyPopup(tabId);
        });
      } else if (progressive && progressive.length > 0) {
        item.variants = progressive.map(p => ({
          url: p.url,
          resolution: `${p.width}x${p.height}`,
          width: p.width,
          height: p.height,
          label: p.quality || `${p.height}p`,
          isDirect: true
        }));
        item.quality = item.variants[0]?.label || 'Direct MP4';
        item.parsed = true;
        tabMedia.set(id, item);
        updateBadge(tabId);
        notifyPopup(tabId);
      }
    }
    return;
  }
  // Instagram reels/posts from content script
  if (message.type === 'INSTAGRAM_DATA') {
    if (sender.tab) {
      const tabId = sender.tab.id;
      const tabMedia = getTabMedia(tabId);
      const items = message.items || [];

      // Clean up any individual chunk cards, raw CDN stubs, or DOM cards on this tab
      for (const [mId, m] of tabMedia.entries()) {
        if (m.source !== 'instagram' && (
          m.quality === 'DOM Element' ||
          (m.url && (m.url.includes('cdninstagram.com') || m.url.includes('fbcdn.net')))
        )) {
          tabMedia.delete(mId);
        }
      }

      for (const item of items) {
        const shortcode = item.shortcode || item.id;
        const existing = Array.from(tabMedia.values()).find(m => m.source === 'instagram' && (m.shortcode === shortcode || m.id === item.id));

        // Format clean title (code-point safe truncation preserves emojis)
        let captionSnippet = (item.caption || '').replace(/\r?\n/g, ' ').replace(/\s+/g, ' ').trim();
        const capChars = Array.from(captionSnippet);
        if (capChars.length > 60) captionSnippet = capChars.slice(0, 57).join('') + '...';
        let smartTitle = 'Instagram Reel';
        if (item.username && captionSnippet) {
          smartTitle = `@${item.username} - ${captionSnippet}`;
        } else if (item.username) {
          smartTitle = `Instagram Reel by @${item.username}`;
        } else if (captionSnippet) {
          smartTitle = `Instagram Reel - ${captionSnippet}`;
        }

        // Parse DASH manifest if available and not already parsed
        let dashVariants = item.dashVariants || [];
        let dashAudio = item.dashAudio || [];
        if ((!dashVariants || dashVariants.length === 0) && item.dashManifest) {
          const parsedDash = parseInstagramDash(item.dashManifest);
          dashVariants = parsedDash.dashVariants;
          dashAudio = parsedDash.dashAudio;
        }

        // 1. Determine the maximum resolution across BOTH progressive and DASH.
        // 2. Prefer progressive only when it provides that maximum.
        // 3. Otherwise select the DASH representation and mux video + audio.
        const { variants, audioRenditions } = mergeInstagramFormats(item.videoVersions || [], dashVariants, dashAudio);

        const bestVideo = variants[0];
        const progressiveUrl = bestVideo?.url || item.url || '';
        const isDashTop = bestVideo?.isDash === true;

        const availableQualities = variants;

        const directMp4Urls = {};
        for (let idx = 0; idx < variants.length; idx++) {
          const v = variants[idx];
          // Only genuine combined progressive MP4s belong in directMp4Urls;
          // DASH video-only tracks must go through muxing so audio is included.
          if (v.url && v.isDirect && !v.isDash) {
            directMp4Urls[String(idx)] = v.url;
            if (v.height) {
              directMp4Urls[String(v.height)] = v.url;
              directMp4Urls[`${v.height}p`] = v.url;
            }
          }
        }

        if (existing) {
          const existingHeight = existing.variants?.[0]?.height || 0;
          const newHeight = bestVideo?.height || 0;
          if (progressiveUrl && (!existing.url || existing.url.length < 10 || existing.url.includes('/reel/') || newHeight > existingHeight)) {
            existing.url = progressiveUrl;
          }
          if (item.thumbnail && (!existing.thumbnail || existing.thumbnail.length < 10)) {
            existing.thumbnail = item.thumbnail;
          }
          if (availableQualities.length > 0) {
            existing.availableQualities = availableQualities;
          }
          if (Object.keys(directMp4Urls).length > 0) {
            existing.directMp4Urls = { ...existing.directMp4Urls, ...directMp4Urls };
          }
          if (variants.length > 0) {
            existing.variants = variants;
          }
          if (audioRenditions.length > 0) {
            existing.audioRenditions = audioRenditions;
          }
          if (newHeight > existingHeight && newHeight > 0) {
            existing.quality = `${newHeight}p${isDashTop ? ' (HD Mux)' : ''}`;
            existing.streamType = isDashTop ? 'mux' : 'direct';
          }
          if (smartTitle && smartTitle !== 'Instagram Reel' && (existing.filename === 'Instagram Reel' || !existing.filename)) {
            existing.filename = smartTitle;
            existing.title = smartTitle;
          }
          continue;
        }

        const id = `media_${++idCounter}`;
        const reelUrl = item.pageUrl || (shortcode ? `https://www.instagram.com/reel/${shortcode}/` : sender.tab.url);
        tabMedia.set(id, {
          id,
          url: progressiveUrl || reelUrl,
          type: 'video',
          streamType: isDashTop ? 'mux' : 'direct',
          mimeType: 'video/mp4',
          contentLength: 0,
          sizeLabel: 'Instagram',
          filename: smartTitle,
          title: smartTitle !== 'Instagram Reel' ? smartTitle : null,
          quality: bestVideo?.height ? `${bestVideo.height}p${isDashTop ? ' (HD Mux)' : ''}` : 'HD Video',
          variants,
          audioRenditions,
          subtitles: [],
          isEncrypted: false,
          isLive: false,
          totalDuration: item.duration || 0,
          segmentCount: 0,
          parsed: true,
          source: 'instagram',
          shortcode: shortcode,
          pageUrl: reelUrl,
          thumbnail: item.thumbnail,
          availableQualities,
          directMp4Urls,
          timestamp: Date.now()
        });
      }
      updateBadge(tabId);
      notifyPopup(tabId);
    }
    return true;
  }
  if (message.type === 'RESOLVE_VIMEO_EMBED') {
    const tabId = sender.tab?.id;
    if (tabId) {
      resolveVimeoConfig(message.vimeoId, message.pageUrl, tabId, message.title, message.search || '');
    }
    return true;
  }
  if (message.type === 'DOWNLOAD_DIRECT') {
    let saveFilename = sanitizeFilename(message.filename, '.mp4');
    const directId = `direct_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`;
    downloadWithFilename({
      url: message.url,
      filename: saveFilename,
      saveAs: true
    }, (downloadId, errMsg) => {
      recordDirectHistory({
        itemId: directId,
        title: saveFilename,
        filename: saveFilename,
        url: message.url,
        status: downloadId ? 'complete' : 'failed',
        percent: downloadId ? 100 : 0,
        statusLabel: downloadId ? 'Saved via Chrome Downloads' : (errMsg || 'Download failed'),
        downloadId: downloadId || null
      });
    });
    return true;
  }
  // Handle blob-based downloads with proper filenames
  if (message.type === 'DOWNLOAD_BLOB') {
    // The popup sends us base64 data + filename; we create a proper data URL
    const dataUrl = message.dataUrl;
    const filename = sanitizeFilename(message.filename, '.mp4');
    downloadWithFilename({
      url: dataUrl,
      filename: filename,
      saveAs: true
    }, (downloadId) => {
      if (chrome.runtime.lastError) {
        console.warn('[MediaSniff] Download error:', chrome.runtime.lastError.message);
      }
    });
    return true;
  }
  // Get page thumbnail/poster for preview
  if (message.type === 'GET_THUMBNAIL') {
    const tabId = message.tabId;
    try {
      chrome.tabs.sendMessage(tabId, { type: 'EXTRACT_THUMBNAIL' }, (response) => {
        if (chrome.runtime.lastError) {
          sendResponse({ thumbnail: null });
          return;
        }
        sendResponse(response || { thumbnail: null });
      });
    } catch (e) {
      sendResponse({ thumbnail: null });
    }
    return true;
  }
  // Smart naming: get page title for the active tab
  if (message.type === 'GET_PAGE_INFO') {
    const tabId = message.tabId;
    chrome.tabs.get(tabId, (tab) => {
      if (chrome.runtime.lastError) {
        sendResponse({ title: '', url: '' });
        return;
      }
      sendResponse({
        title: tab?.title || '',
        url: tab?.url || ''
      });
    });
    return true;
  }
  // Associate detected subtitles with nearest video
  if (message.type === 'ASSOCIATE_SUBTITLES') {
    const tabMedia = getTabMedia(message.tabId);
    const subs = Array.from(tabMedia.values()).filter(m => m.type === 'subtitle');
    const videos = Array.from(tabMedia.values()).filter(m => m.type === 'stream' || m.type === 'video');
    for (const video of videos) {
      video.subtitles = subs.map(s => ({
        url: s.url,
        filename: s.filename,
        format: s.subtitleFormat || 'vtt',
        language: extractSubLanguage(s.url)
      }));
    }
    sendResponse({ success: true });
    return true;
  }
  // Handle requests from offscreen to trigger downloads (since offscreen cannot call downloads API)
  if (message.type === 'TRIGGER_DOWNLOAD_SAVE') {
    let saveFilename = sanitizeFilename(message.filename, '.mp4');
    if (message.subfolder) {
      const safeFolder = sanitizeFilename(String(message.subfolder), '')?.replace(/\.+$/, '').trim();
      if (safeFolder && safeFolder !== '.' && safeFolder !== '..') {
        saveFilename = `${safeFolder}/${saveFilename}`;
      }
    }
    downloadWithFilename({
      url: message.url,
      filename: saveFilename,
      saveAs: false
    }, (downloadId, errMsg) => {
      if (!downloadId && errMsg) {
        sendResponse({ success: false, error: errMsg });
      } else if (!downloadId && chrome.runtime.lastError) {
        sendResponse({ success: false, error: chrome.runtime.lastError.message });
      } else {
        if (downloadId && message.itemId) {
          attachDownloadIdToItem(message.itemId, downloadId);
        }
        sendResponse({ success: true, downloadId });
      }
    });
    return true;
  }
  // ─── YT_FETCH_CHUNK: Route YouTube CDN fetch through YouTube tab ──────
  // The offscreen document cannot fetch googlevideo.com (gets 403) because
  // the CDN checks Origin. The YouTube tab's content script sends the request
  // from Origin: https://www.youtube.com which the CDN accepts.
  if (message.type === 'YT_FETCH_CHUNK_SW') {
    (async () => {
      try {
        const { url, range } = message;
        const result = await fetchViaYouTubeTab(url, range);
        sendResponse(result || { ok: false, error: 'Empty response from YouTube tab' });
      } catch (err) {
        sendResponse({ ok: false, error: err.message });
      }
    })();
    return true;
  }

  // Session DNR rules scoped strictly to extension contexts (tabIds: [-1]) for YouTube Innertube / CDN requests
  if (message.type === 'SET_YT_CLIENT_HEADERS') {
    (async () => {
      await setYouTubeHeadersSessionRule(message);
      sendResponse({ ok: true });
    })();
    return true;
  }
  if (message.type === 'CLEAR_YT_CLIENT_HEADERS') {
    (async () => {
      await clearYouTubeHeadersSessionRule({ force: Boolean(message.force) });
      sendResponse({ ok: true });
    })();
    return true;
  }
  if (message.type === 'SET_S2D_BATCH_ACTIVE') {
    streamToDiskBatchActive = Boolean(message.active);
    if (!streamToDiskBatchActive && activeDownloads.size === 0 && !playlistBatchState.active) {
      clearYouTubeHeadersSessionRule({ force: true });
    }
    sendResponse({ ok: true });
    return true;
  }
  // Compute authenticated SAPISIDHASH Authorization header from Chrome's YouTube cookies
  if (message.type === 'GET_YT_AUTH_HEADERS') {
    (async () => {
      sendResponse(await computeYouTubeAuthHeaders());
    })();
    return true;
  }

  // Fetch manifest on behalf of offscreen document with full service worker network privileges & DNR rules
  if (message.type === 'FETCH_MANIFEST') {
    (async () => {
      try {
        const text = await fetchManifest(message.url, message.referer);
        sendResponse({ success: true, text });
      } catch (err) {
        sendResponse({ success: false, error: err.message });
      }
    })();
    return true;
  }
  if (message.type === 'CLEAR_DOWNLOAD_HEADERS') {
    (async () => {
      await clearDownloadHeadersRule();
      sendResponse({ ok: true });
    })();
    return true;
  }
  // Prepare Stream-to-Disk download: sync mediaRegistry item, set DNR headers, pre-fetch missing playlists
  if (message.type === 'PREPARE_STREAM_TO_DISK') {
    const { itemId, tabId, qualityIndex = 0, audioIndex = 0 } = message;
    (async () => {
      try {
        let item = null;
        if (tabId && mediaRegistry.has(tabId)) {
          item = mediaRegistry.get(tabId).get(itemId) || null;
        }
        if (!item) {
          for (const tabMedia of mediaRegistry.values()) {
            if (tabMedia.has(itemId)) {
              item = tabMedia.get(itemId);
              break;
            }
          }
        }
        if (!item) {
          sendResponse({ success: false, error: 'Media item not found' });
          return;
        }

        // Clone so we don't mutate registry objects unexpectedly
        item = JSON.parse(JSON.stringify(item));
        const yId = item?.youtubeId || (item?.url && getActiveYouTubeVideoId(item.url));
        if (yId) {
          for (const [key, pendingA] of pendingYouTubeAudio.entries()) {
            if (key.endsWith(`_${yId}`) || key.endsWith('_active')) {
              item.directAudioUrls = Object.assign({}, item.directAudioUrls || {}, pendingA);
              if (!item.audioUrl && (pendingA.mp4 || pendingA.default || pendingA.webm)) {
                item.audioUrl = pendingA.mp4 || pendingA.default || pendingA.webm;
              }
            }
          }
          for (const [key, pendingV] of pendingYouTubeVideo.entries()) {
            if (key.endsWith(`_${yId}`) || key.endsWith('_active')) {
              item.directVideoUrls = Object.assign({}, item.directVideoUrls || {}, pendingV);
              if (!item.videoUrl) {
                item.videoUrl = pendingV['1080'] || Object.values(pendingV)[0];
              }
            }
          }
          const ptEntry = pendingYouTubePoTokens.get(tabId);
          if (ptEntry?.poToken && !item.poToken) item.poToken = ptEntry.poToken;
        }
        const referer = item.referer || null;
        const selectedVariant = item.variants?.[qualityIndex] || item.variants?.[0] || null;
        const selectedAudio = item.audioRenditions?.[audioIndex] || item.audioRenditions?.[0] || null;
        const involvedUrls = [
          item.url,
          selectedVariant?.url || selectedVariant?.uri,
          selectedVariant?.initUrl,
          selectedVariant?.segments?.[0]?.url || selectedVariant?.segments?.[0],
          selectedAudio?.url || selectedAudio?.uri,
          selectedAudio?.initUrl,
          selectedAudio?.segments?.[0]?.url || selectedAudio?.segments?.[0]
        ].filter(Boolean);
        const capturedHeaders = item.requestHeaders || getCapturedRequestHeaders(item.url);

        const isYtPrep = item?.source === 'youtube' || (item?.url && (item.url.includes('youtube.com') || item.url.includes('googlevideo.com')));
        if (!isYtPrep && (referer || capturedHeaders)) {
          await setDownloadHeadersRule(item.url || selectedVariant?.url, referer, involvedUrls, capturedHeaders);
        }

        if (selectedVariant && (!selectedVariant.segments || selectedVariant.segments.length === 0)) {
          for (const mediaMap of mediaRegistry.values()) {
            for (const existingItem of mediaMap.values()) {
              if (existingItem.segments?.length > 0) {
                const vUrl = selectedVariant.url || selectedVariant.uri;
                const urlMatches = existingItem.url === vUrl ||
                  getBaseUrl(existingItem.url) === getBaseUrl(vUrl) ||
                  (vUrl && existingItem.url.includes(vUrl.split('?')[0]));
                if (urlMatches) {
                  selectedVariant.segments = existingItem.segments;
                  selectedVariant.initUrl = existingItem.initUrl;
                  break;
                }
              }
            }
            if (selectedVariant.segments?.length > 0) break;
          }
        }

        const vTarget = selectedVariant?.url || selectedVariant?.uri;
        if (selectedVariant && (!selectedVariant.segments || selectedVariant.segments.length === 0) && vTarget) {
          try {
            const vContent = await fetchManifest(vTarget, referer);
            const vParsed = HLSParser.parse(vContent, vTarget);
            if (vParsed.segments?.length > 0) {
              selectedVariant.segments = vParsed.segments;
              selectedVariant.initUrl = vParsed.initSegment || null;
            } else if (vParsed.variants?.length > 0) {
              const vSubUrl = vParsed.variants[0].url || vParsed.variants[0].uri;
              const vSubContent = await fetchManifest(vSubUrl, referer);
              const vSubParsed = HLSParser.parse(vSubContent, vSubUrl);
              if (vSubParsed.segments?.length > 0) {
                selectedVariant.segments = vSubParsed.segments;
                selectedVariant.initUrl = vSubParsed.initSegment || null;
              }
            }
          } catch (e) {
            console.warn('[MediaSniff] Failed pre-fetching video variant for Stream-to-Disk:', e.message);
          }
        }

        const aTarget = selectedAudio?.url || selectedAudio?.uri;
        if (selectedAudio && aTarget && (!selectedAudio.segments || selectedAudio.segments.length === 0 || !selectedAudio.initUrl)) {
          try {
            const aContent = await fetchManifest(aTarget, referer);
            const aParsed = HLSParser.parse(aContent, aTarget);
            if (aParsed.segments?.length > 0) {
              selectedAudio.segments = aParsed.segments;
              selectedAudio.initUrl = aParsed.initSegment || null;
            } else if (aParsed.variants?.length > 0) {
              const aSubUrl = aParsed.variants[0].url || aParsed.variants[0].uri;
              const aSubContent = await fetchManifest(aSubUrl, referer);
              const aSubParsed = HLSParser.parse(aSubContent, aSubUrl);
              if (aSubParsed.segments?.length > 0) {
                selectedAudio.segments = aSubParsed.segments;
                selectedAudio.initUrl = aSubParsed.initSegment || null;
              }
            }
          } catch (e) {
            console.warn('[MediaSniff] Failed pre-fetching audio rendition for Stream-to-Disk:', e.message);
          }
        }

        sendResponse({ success: true, item, referer });
      } catch (err) {
        sendResponse({ success: false, error: err.message });
      }
    })();
    return true;
  }
  if (message.type === 'START_DOWNLOAD') {
    (async () => {
      await stateHydratedPromise;
      startDownloadJob(message);
      sendResponse({ success: true });
    })();
    return true;
  }

  // Fetch YouTube playlist items via active tab, Innertube, or optional coapp fallback
  if (message.type === 'FETCH_PLAYLIST') {
    (async () => {
      try {
        const playlist = await fetchYouTubePlaylist(message.playlistUrl, message.tabId ?? sender?.tab?.id ?? null);
        sendResponse({ ok: true, playlist });
      } catch (err) {
        sendResponse({ ok: false, error: err?.message || 'Failed to load playlist' });
      }
    })();
    return true;
  }

  // Queue selected playlist videos for managed batch downloading
  if (message.type === 'START_PLAYLIST_BATCH') {
    (async () => {
      await stateHydratedPromise;
      const { playlist, selectedVideos, options = {} } = message;
      if (!Array.isArray(selectedVideos) || selectedVideos.length === 0) {
        sendResponse({ ok: false, error: 'No playlist videos selected.' });
        return;
      }

      const qualityHeight = Math.max(144, Math.min(2160, parseInt(options.qualityHeight, 10) || 1080));
      const isAudioOnly = Boolean(options.isAudioOnly);
      const audioExt = (options.audioExt === 'mp3' || options.audioExt === 'm4a' || options.audioExt === 'opus')
        ? options.audioExt
        : 'm4a';
      const embedMkv = !isAudioOnly && (Boolean(options.embedMkv) || qualityHeight >= 1440);
      const useYtDlp = Boolean(options.useYtDlp) || (isAudioOnly && audioExt === 'mp3');

      const playlistFolder = sanitizeBatchFilename(playlist?.title || 'YouTube Playlist', '').replace(/\.+$/, '').trim() || 'YouTube Playlist';
      const padWidth = String(selectedVideos[selectedVideos.length - 1]?.index || selectedVideos.length).length;

      const jobs = selectedVideos.map((video, idxPos) => {
        const chan = video.channel ? String(video.channel).trim() : '';
        const rawTitle = (chan && !String(video.title || '').toLowerCase().startsWith(chan.toLowerCase()))
          ? `${chan} - ${video.title}`
          : (video.title || `YouTube Video ${video.videoId}`);
        const trackNum = String(video.index || (idxPos + 1)).padStart(Math.max(2, padWidth), '0');
        const ext = isAudioOnly ? `.${audioExt}` : (embedMkv ? '.mkv' : '.mp4');
        const nameBase = isAudioOnly ? `${trackNum}. ${rawTitle}` : `${trackNum}. ${rawTitle} (${qualityHeight}p)`;
        const filename = sanitizeBatchFilename(nameBase, ext);
        const itemId = `pl_${playlist?.playlistId || 'yt'}_${video.videoId}_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`;
        const thumbUrl = video.thumbnailUrl || `https://i.ytimg.com/vi/${video.videoId}/hqdefault.jpg`;
        return {
          itemId,
          title: video.title || rawTitle,
          downloadType: useYtDlp ? 'ytdlp' : (isAudioOnly ? 'audio' : 'youtube'),
          item: {
            id: itemId,
            type: isAudioOnly ? 'audio' : 'video',
            source: 'youtube',
            youtubeId: video.videoId,
            url: video.url || `https://www.youtube.com/watch?v=${video.videoId}`,
            pageUrl: playlist?.url || `https://www.youtube.com/watch?v=${video.videoId}`,
            title: rawTitle,
            author: chan || undefined,
            thumbnail: thumbUrl,
            totalDuration: Number(video.durationSec) || 0,
            variants: [],
            availableQualities: [
              { label: `${qualityHeight}p`, height: qualityHeight, width: 0 }
            ]
          },
          options: {
            filename,
            subfolder: playlistFolder,
            thumbnailUrl: thumbUrl,
            ytQuality: String(qualityHeight),
            quality: String(qualityHeight),
            audioOnly: isAudioOnly,
            embedMkv,
            preferBrowser: !useYtDlp,
            useNative: useYtDlp,
            forceMux: !useYtDlp && !isAudioOnly && embedMkv
          }
        };
      });

      if (!playlistBatchState.active) {
        playlistBatchState.items = [];
        playlistBatchState.pending = [];
        playlistBatchState.activeJobs.clear();
        playlistBatchState.completed = 0;
        playlistBatchState.failed = 0;
        playlistBatchState.total = 0;
        playlistBatchState.lastError = null;
        playlistBatchState.cancelled = false;
      }
      if (options.concurrency !== undefined) {
        playlistBatchState.concurrency = Math.max(1, Math.min(4, parseInt(options.concurrency, 10) || 2));
      }
      playlistBatchState.active = true;
      playlistBatchState.cancelled = false;
      playlistBatchState.playlistId = playlist?.playlistId || '';
      playlistBatchState.playlistTitle = playlist?.title || 'YouTube Playlist';
      playlistBatchState.playlistFolder = playlistFolder;
      for (let i = 0; i < jobs.length; i++) {
        const job = jobs[i];
        const srcVideo = selectedVideos[i] || {};
        playlistBatchState.items.push({
          itemId: job.itemId,
          videoId: srcVideo.videoId || job.item?.youtubeId || '',
          index: srcVideo.index || (i + 1),
          title: job.title,
          channel: srcVideo.channel || '',
          thumbnailUrl: job.item?.thumbnail || '',
          durationSec: Number(srcVideo.durationSec) || 0,
          status: 'queued',
          percent: 0,
          statusLabel: 'Queued',
          speedLabel: '',
          error: '',
          retriesLeft: 1,
          jobPayload: job
        });
      }
      playlistBatchState.total = playlistBatchState.items.length;
      playlistBatchState.pending.push(...jobs);

      pumpPlaylistBatchQueue();
      sendResponse({ ok: true, batch: getPlaylistBatchSnapshot() });
    })();
    return true;
  }

  if (message.type === 'RETRY_FAILED_PLAYLIST_ITEMS') {
    (async () => {
      await stateHydratedPromise;
      let queuedCount = 0;
      for (const entry of playlistBatchState.items) {
        if ((entry.status === 'failed' || entry.status === 'cancelled') && entry.jobPayload) {
          entry.status = 'queued';
          entry.percent = 0;
          entry.statusLabel = 'Queued for retry';
          entry.speedLabel = '';
          entry.error = '';
          entry.downloadId = null;
          entry.retriesLeft = 1;
          if (!playlistBatchState.pending.some(p => p.itemId === entry.itemId)) {
            playlistBatchState.pending.push(entry.jobPayload);
          }
          queuedCount += 1;
        }
      }
      if (queuedCount > 0) {
        playlistBatchState.active = true;
        playlistBatchState.cancelled = false;
        pumpPlaylistBatchQueue();
      }
      sendResponse({ ok: queuedCount > 0, retried: queuedCount, batch: getPlaylistBatchSnapshot() });
    })();
    return true;
  }

  if (message.type === 'RETRY_PLAYLIST_ITEM') {
    (async () => {
      await stateHydratedPromise;
      const entry = playlistBatchState.items.find(it => it.itemId === message.itemId);
      if (!entry) {
        sendResponse({ ok: false, error: 'Item not found' });
        return;
      }
      if (entry.status === 'downloading' || entry.status === 'queued') {
        sendResponse({ ok: true, batch: getPlaylistBatchSnapshot() });
        return;
      }
      entry.status = 'queued';
      entry.percent = 0;
      entry.statusLabel = 'Queued for retry';
      entry.speedLabel = '';
      entry.error = '';
      entry.downloadId = null;
      entry.retriesLeft = 1;
      playlistBatchState.active = true;
      playlistBatchState.cancelled = false;
      playlistBatchState.pending.push(entry.jobPayload);
      pumpPlaylistBatchQueue();
      sendResponse({ ok: true, batch: getPlaylistBatchSnapshot() });
    })();
    return true;
  }

  if (message.type === 'RETRY_FAILED_PLAYLIST_ITEMS') {
    (async () => {
      await stateHydratedPromise;
      let queuedCount = 0;
      for (const entry of playlistBatchState.items) {
        if ((entry.status === 'failed' || entry.status === 'cancelled') && entry.jobPayload) {
          entry.status = 'queued';
          entry.percent = 0;
          entry.statusLabel = 'Queued for retry';
          entry.speedLabel = '';
          entry.error = '';
          entry.downloadId = null;
          entry.retriesLeft = 1;
          if (!playlistBatchState.pending.some(p => p.itemId === entry.itemId)) {
            playlistBatchState.pending.push(entry.jobPayload);
          }
          queuedCount += 1;
        }
      }
      if (queuedCount > 0) {
        playlistBatchState.active = true;
        playlistBatchState.cancelled = false;
        pumpPlaylistBatchQueue();
      }
      sendResponse({ ok: queuedCount > 0, retried: queuedCount, batch: getPlaylistBatchSnapshot() });
    })();
    return true;
  }

  if (message.type === 'CANCEL_PLAYLIST_ITEM') {
    (async () => {
      await stateHydratedPromise;
      const entry = playlistBatchState.items.find(it => it.itemId === message.itemId);
      if (entry) {
        playlistBatchState.pending = playlistBatchState.pending.filter(j => j.itemId !== message.itemId);
        if (entry.status === 'downloading') {
          cancelDownloadJob(message.itemId);
        } else if (entry.status === 'queued') {
          entry.status = 'cancelled';
          entry.statusLabel = 'Cancelled';
          entry.speedLabel = '';
          pumpPlaylistBatchQueue();
        }
      }
      sendResponse({ ok: true, batch: getPlaylistBatchSnapshot() });
    })();
    return true;
  }

  if (message.type === 'GET_PLAYLIST_BATCH_STATUS') {
    (async () => {
      await stateHydratedPromise;
      await reconcileActiveDownloadsAndBatch();
      sendResponse({ batch: getPlaylistBatchSnapshot() });
    })();
    return true;
  }

  if (message.type === 'CANCEL_PLAYLIST_BATCH') {
    (async () => {
      await stateHydratedPromise;
      if (!playlistBatchState.active) {
        playlistBatchState.items = [];
        playlistBatchState.pending = [];
        playlistBatchState.activeJobs.clear();
        playlistBatchState.total = 0;
        playlistBatchState.completed = 0;
        playlistBatchState.failed = 0;
        playlistBatchState.lastError = null;
        playlistBatchState.cancelled = false;
        ensureBatchWatchdog();
        clearYouTubeHeadersSessionRule({ force: true });
        broadcastPlaylistBatchProgress(true);
        sendResponse({ ok: true, batch: getPlaylistBatchSnapshot() });
        return;
      }
      playlistBatchState.cancelled = true;
      playlistBatchState.pending = [];
      for (const entry of playlistBatchState.items) {
        if (entry.status === 'queued') {
          entry.status = 'cancelled';
          entry.statusLabel = 'Cancelled';
        }
      }
      const activeIds = Array.from(playlistBatchState.activeJobs.keys());
      for (const id of activeIds) {
        cancelDownloadJob(id);
      }
      playlistBatchState.activeJobs.clear();
      playlistBatchState.active = false;
      ensureBatchWatchdog();
      broadcastPlaylistBatchProgress(true);
      sendResponse({ ok: true, batch: getPlaylistBatchSnapshot() });
    })();
    return true;
  }

  if (message.type === 'GET_DOWNLOAD_STATE') {
    (async () => {
      await stateHydratedPromise;
      await reconcileActiveDownloadsAndBatch();
      sendResponse(getDownloadStateSnapshot());
    })();
    return true;
  }

  if (message.type === 'SET_PLAYLIST_CONCURRENCY') {
    (async () => {
      await stateHydratedPromise;
      const nextConc = Math.max(1, Math.min(4, parseInt(message.concurrency, 10) || 2));
      playlistBatchState.concurrency = nextConc;
      if (playlistBatchState.active && !playlistBatchState.cancelled) {
        pumpPlaylistBatchQueue();
      }
      sendResponse({ ok: true, concurrency: nextConc });
    })();
    return true;
  }

  if (message.type === 'RETRY_HISTORY_ITEM') {
    (async () => {
      await stateHydratedPromise;
      const entry = downloadHistory.find(h => h.itemId === message.itemId);
      if (!entry?.jobPayload) {
        sendResponse({ ok: false, error: 'Cannot retry this item.' });
        return;
      }
      entry.status = 'downloading';
      entry.percent = 0;
      entry.statusLabel = 'Preparing...';
      entry.speedLabel = '';
      entry.downloadId = null;
      entry.timestamp = Date.now();
      startDownloadJob(entry.jobPayload);
      sendResponse({ ok: true, state: getDownloadStateSnapshot() });
    })();
    return true;
  }

  if (message.type === 'REMOVE_HISTORY_ITEM') {
    (async () => {
      await stateHydratedPromise;
      downloadHistory = downloadHistory.filter(h => h.itemId !== message.itemId);
      schedulePersistDownloadState(true);
      broadcastDownloadState();
      sendResponse({ ok: true, state: getDownloadStateSnapshot() });
    })();
    return true;
  }

  if (message.type === 'CLEAR_DOWNLOAD_HISTORY') {
    (async () => {
      await stateHydratedPromise;
      downloadHistory = downloadHistory.filter(h => h.status === 'downloading');
      schedulePersistDownloadState(true);
      broadcastDownloadState();
      sendResponse({ ok: true, state: getDownloadStateSnapshot() });
    })();
    return true;
  }

  if (message.type === 'SHOW_DOWNLOAD_IN_FOLDER') {
    if (message.downloadId && chrome.downloads?.show) {
      try {
        chrome.downloads.show(Number(message.downloadId));
      } catch (_) {}
    } else if (chrome.downloads?.showDefaultFolder) {
      try {
        chrome.downloads.showDefaultFolder();
      } catch (_) {}
    }
    sendResponse({ ok: true });
    return true;
  }
  
  if (message.type === 'TRIGGER_NATIVE_MUX') {
    const { itemId, videoUrl, audioUrl, filename } = message;
    (async () => {
      try {
        const connected = await nativeBridge.connect();
        if (!connected) {
          sendResponse({ success: false, error: 'Native companion app not installed or not connected.' });
          return;
        }

        // Use a Promise wrapper so sendResponse is called while still valid
        const result = await new Promise((resolve) => {
          nativeBridge.sendDownload(itemId, {
            action: 'download_and_mux',
            jobId: itemId,
            videoUrl,
            audioUrl,
            filename,
            headers: {
              'User-Agent': navigator.userAgent
            }
          }, {
            onProgress: (msg) => {
              chrome.runtime.sendMessage({ type: 'BACKGROUND_DOWNLOAD_PROGRESS', itemId, status: 'downloading', percent: msg.percent || 0, statusLabel: msg.statusLabel || 'Muxing natively...', speedLabel: '' }).catch(() => {});
            },
            onComplete: (msg) => resolve({ success: true, statusLabel: msg.statusLabel || 'Completed by Companion App' }),
            onFailed: (errorMsg) => resolve({ success: false, error: typeof errorMsg === 'string' ? errorMsg : 'Native muxing failed' })
          });
        });
        sendResponse(result);
      } catch (err) {
        sendResponse({ success: false, error: err.message });
      }
    })();
    return true; // keep alive for async sendResponse
  }

  // Cancel background download
  if (message.type === 'CANCEL_DOWNLOAD') {
    cancelDownloadJob(message.itemId);
    sendResponse({ success: true });
    return true;
  }
  // Get list of active background downloads
  if (message.type === 'GET_ACTIVE_DOWNLOADS') {
    sendResponse({ downloads: Array.from(activeDownloads.values()) });
    return true;
  }
  // Native companion app status check — popup queries this instead of calling connectNative directly
  if (message.type === 'NATIVE_PING') {
    (async () => {
      try {
        const pong = await nativeBridge.ping();
        sendResponse({ available: pong });
      } catch (e) {
        sendResponse({ available: false });
      }
    })();
    return true;
  }
  // Keep service worker awake and reconcile active queue while offscreen tasks run
  if (message.type === 'OFFSCREEN_HEARTBEAT') {
    (async () => {
      await stateHydratedPromise;
      await reconcileActiveDownloadsAndBatch();
      sendResponse({ ok: true });
    })();
    return true;
  }

  if (message.type === 'SET_UI_DISPLAY_MODE') {
    (async () => {
      const mode = message.mode === 'sidepanel' ? 'sidepanel' : 'popup';
      await chrome.storage?.local?.set?.({ [STORAGE_KEY_UI_MODE]: mode });
      await applyUiDisplayMode(mode);
      sendResponse({ ok: true, mode });
    })();
    return true;
  }

  // Process progress updates sent from the offscreen document
  if (message.type === 'BACKGROUND_DOWNLOAD_PROGRESS') {
    if (message._forwarded) {
      sendResponse({ ok: true });
      return false;
    }
    (async () => {
      await stateHydratedPromise;
      const { itemId, status, percent, statusLabel, speedLabel, downloadId, errorType } = message;
      const isTerminal = (status === 'complete' || status === 'failed' || status === 'cancelled');

      if (downloadId) {
        attachDownloadIdToItem(itemId, downloadId);
      }

      if (isTerminal) {
        activeDownloads.delete(itemId);
        if (activeDownloads.size === 0 && !playlistBatchState.active) {
          clearDownloadHeadersRule();
          clearYouTubeHeadersSessionRule({ force: true });
        }
      } else {
        activeDownloads.set(itemId, {
          itemId, status, percent, statusLabel, speedLabel
        });
      }
      upsertSingleHistory({
        itemId,
        status,
        percent: status === 'complete' ? 100 : percent,
        statusLabel,
        speedLabel,
        downloadId: downloadId || undefined,
        errorType: errorType || null
      });
      schedulePersistDownloadState(isTerminal);
      onPlaylistItemProgress(itemId, status, percent, statusLabel, speedLabel, errorType || null);
      sendResponse({ ok: true });
      // Forward to popup (if popup is open)
      chrome.runtime.sendMessage({...message, _forwarded: true}).catch(() => {});
      // Close offscreen document if no more active downloads or pending playlist batch work
      if (activeDownloads.size === 0 && !playlistBatchState.active) {
        setTimeout(async () => {
          if (activeDownloads.size === 0 && !playlistBatchState.active && await chrome.offscreen.hasDocument()) {
            chrome.offscreen.closeDocument().catch(() => { });
          }
        }, 60000);
      }
    })();
    return true;
  }
});
// ─── Tab Navigation & Reinjection ───────────────────────────────────
chrome.tabs.onRemoved.addListener((tabId) => {
  mediaRegistry.delete(tabId);
  tabLastOrigin.delete(tabId);
  tabLastTitle.delete(tabId);
  tabLastMeta.delete(tabId);
  for (const key of pendingYouTubeAudio.keys()) {
    if (key.startsWith(`${tabId}_`)) pendingYouTubeAudio.delete(key);
  }
  for (const key of pendingYouTubeVideo.keys()) {
    if (key.startsWith(`${tabId}_`)) pendingYouTubeVideo.delete(key);
  }
  clearTabMediaStorage(tabId);
});

// Seed tabLastOrigin and tabLastTitle from currently open tabs
chrome.tabs.query({}, (tabs) => {
  if (tabs) {
    for (const t of tabs) {
      if (t.id && t.url) {
        try {
          const urlObj = new URL(t.url);
          tabLastOrigin.set(t.id, urlObj.origin + urlObj.pathname + urlObj.search);
        } catch (_) {}
      }
      if (t.id && t.title) {
        tabLastTitle.set(t.id, t.title);
      }
    }
  }
});

chrome.tabs.onUpdated.addListener((tabId, changeInfo, tab) => {
  if (tab?.title) {
    tabLastTitle.set(tabId, tab.title);
  }
  if (changeInfo.url) {
    try {
      const newUrlObj = new URL(changeInfo.url);
      const newUrlPath = newUrlObj.origin + newUrlObj.pathname + newUrlObj.search;
      const oldUrlPath = tabLastOrigin.get(tabId);
      tabLastOrigin.set(tabId, newUrlPath);
      
      const newYtId = getActiveYouTubeVideoId(newUrlPath);
      const existingMap = mediaRegistry.get(tabId);
      const hasStaleYt = Boolean(
        newYtId && existingMap &&
        Array.from(existingMap.values()).some(it => it && it.source === 'youtube' && it.youtubeId && it.youtubeId !== newYtId)
      );

      // Clear previous media on URL change (or when MV3 worker woke with stale YouTube items)
      if ((oldUrlPath && oldUrlPath !== newUrlPath) || hasStaleYt) {
        console.log(`[MediaSniff] Tab ${tabId} navigated from ${oldUrlPath} to ${newUrlPath}, clearing media.`);
        const newYtId = getActiveYouTubeVideoId(newUrlPath);
        const existingMap = mediaRegistry.get(tabId);
        let preservedYt = null;
        if (newYtId && existingMap) {
          for (const item of existingMap.values()) {
            if (item && (item.source === 'youtube' || item.type === 'youtube') && item.youtubeId === newYtId) {
              preservedYt = item;
              break;
            }
          }
        }
        mediaRegistry.delete(tabId);
        tabLastMeta.delete(tabId);
        clearTabMediaStorage(tabId);
        if (preservedYt) {
          const restoredMap = new Map([[preservedYt.id, preservedYt]]);
          mediaRegistry.set(tabId, restoredMap);
          debouncedPersist(tabId);
        }
        for (const key of pendingYouTubeAudio.keys()) {
          if (key.startsWith(`${tabId}_`)) pendingYouTubeAudio.delete(key);
        }
        for (const key of pendingYouTubeVideo.keys()) {
          if (key.startsWith(`${tabId}_`)) pendingYouTubeVideo.delete(key);
        }
        updateBadge(tabId);
        notifyPopup(tabId);
        if (newYtId) {
          setTimeout(() => {
            chrome.tabs.sendMessage(tabId, { type: 'MS_RESCAN_NOW', videoId: newYtId }).catch(() => {});
          }, 250);
          setTimeout(() => {
            chrome.tabs.sendMessage(tabId, { type: 'MS_RESCAN_NOW', videoId: newYtId }).catch(() => {});
          }, 1100);
        }
      }
    } catch (_) {}
  }

  if (changeInfo.status === 'complete' && tab?.url) {
    // Page fully loaded — re-inject content script to catch BFCache and SPA navigations
    injectContentScript(tabId);
  }
});
// Re-inject content script when user switches back to a tab
chrome.tabs.onActivated.addListener(({ tabId }) => {
  chrome.tabs.get(tabId, (tab) => {
    if (chrome.runtime.lastError) return;
    if (tab?.url && !tab.url.startsWith('chrome://') && !tab.url.startsWith('chrome-extension://')) {
      injectContentScript(tabId);
      updateBadge(tabId);
    }
  });
});
function injectContentScript(tabId) {
  chrome.scripting.executeScript({
    target: { tabId, allFrames: true },
    files: ['content/content.js']
  }).catch(() => {});
  chrome.scripting.executeScript({
    target: { tabId, allFrames: true },
    files: ['content/inject.js'],
    world: 'MAIN'
  }).catch(() => {});
}
// ─── Helpers ────────────────────────────────────────────────────────
function getStorageKey(tabId) {
  return `tab_media_${tabId}`;
}

const pendingPersists = new Map();
function debouncedPersist(tabId) {
  if (pendingPersists.has(tabId)) clearTimeout(pendingPersists.get(tabId));
  pendingPersists.set(tabId, setTimeout(() => {
    pendingPersists.delete(tabId);
    persistTabMedia(tabId);
  }, 500));
}

async function persistTabMedia(tabId) {
  await storageInitPromise;
  const tabMedia = mediaRegistry.get(tabId);
  const items = tabMedia ? Array.from(tabMedia.values()).map(stripSensitiveMediaFields) : [];
  const key = getStorageKey(tabId);
  const storage = chrome.storage?.session || chrome.storage?.local;
  if (!storage) return;

  if (items.length === 0) {
    storage.remove(key).catch(() => {});
  } else {
    storage.set({ [key]: items }).catch(() => {});
  }
}

async function restoreTabMedia(tabId) {
  const key = getStorageKey(tabId);
  try {
    const storage = chrome.storage?.session || chrome.storage?.local;
    if (storage) {
      const res = await storage.get(key);
      if (res && Array.isArray(res[key]) && res[key].length > 0) {
        const map = new Map();
        for (const item of res[key]) {
          map.set(item.id, item);
        }
        mediaRegistry.set(tabId, map);
        return map;
      }
    }
  } catch (_) {}
  return mediaRegistry.get(tabId) || null;
}

function clearTabMediaStorage(tabId) {
  const key = getStorageKey(tabId);
  const storage = chrome.storage?.session || chrome.storage?.local;
  if (storage) {
    storage.remove(key).catch(() => {});
  }
}

function getTabMedia(tabId) {
  if (!mediaRegistry.has(tabId)) {
    mediaRegistry.set(tabId, new Map());
  }
  return mediaRegistry.get(tabId);
}

function updateBadge(tabId) {
  const tabMedia = mediaRegistry.get(tabId);
  const count = tabMedia ? tabMedia.size : 0;
  chrome.action.setBadgeText({ text: count > 0 ? String(count) : '', tabId });
  chrome.action.setBadgeBackgroundColor({ color: '#6366f1', tabId });
  if (count > 0) {
    debouncedPersist(tabId);
  } else {
    clearTabMediaStorage(tabId);
  }
}

const popupNotifyTimers = new Map();
function notifyPopup(tabId, debounceMs = 0) {
  // Diagnostic log for active YouTube items on this tab
  const tabMedia = mediaRegistry.get(tabId);
  if (tabMedia) {
    for (const item of tabMedia.values()) {
      if (item.source === 'youtube') {
        console.log(`[YT ITEM] ${JSON.stringify({
          youtubeId: item.youtubeId,
          videoQualities: (item.availableQualities || []).map(q => q.label || `${q.height}p`),
          hasDirectVideo: !!(item.directVideoUrls && Object.keys(item.directVideoUrls).length > 0),
          directAudioKeys: item.directAudioUrls ? Object.keys(item.directAudioUrls) : []
        })}`);
      }
    }
  }

  if (debounceMs <= 0) {
    if (popupNotifyTimers.has(tabId)) {
      clearTimeout(popupNotifyTimers.get(tabId));
      popupNotifyTimers.delete(tabId);
    }
    chrome.runtime.sendMessage({ type: 'MEDIA_UPDATED', tabId }).catch(() => { });
    return;
  }

  if (popupNotifyTimers.has(tabId)) return;
  const timer = setTimeout(() => {
    popupNotifyTimers.delete(tabId);
    chrome.runtime.sendMessage({ type: 'MEDIA_UPDATED', tabId }).catch(() => { });
  }, debounceMs);
  popupNotifyTimers.set(tabId, timer);
}
/**
 * Fetch a googlevideo.com URL via the active YouTube tab's content script,
 * bypassing CDN 403 by using the tab's Origin: https://www.youtube.com.
 * Falls back to direct fetch if no YouTube tab is available.
 */
async function fetchViaYouTubeTab(url, range = '') {
  try {
    // Find an active YouTube tab (prefer watch/shorts/live tabs)
    const tabs = await chrome.tabs.query({ url: ['*://*.youtube.com/*', '*://www.youtube.com/*'] });
    const validTabs = tabs.filter(t => t.id >= 0 && t.url && !t.url.includes('youtube.com/tv'));
    const ytTab = validTabs.find(t => t.active && t.status === 'complete')
      || validTabs.find(t => t.status === 'complete' && (t.url.includes('/watch') || t.url.includes('/shorts') || t.url.includes('/live')))
      || validTabs.find(t => t.status === 'complete')
      || validTabs[0];
    if (!ytTab) {
      return { ok: false, error: 'No active YouTube tab found' };
    }
    return new Promise((resolve) => {
      const timeout = setTimeout(() => resolve({ ok: false, error: 'Tab fetch timeout' }), 45000);
      chrome.tabs.sendMessage(ytTab.id, {
        type: 'YT_FETCH_CHUNK',
        url,
        range
      }, (response) => {
        clearTimeout(timeout);
        if (chrome.runtime.lastError) {
          resolve({ ok: false, error: chrome.runtime.lastError.message });
          return;
        }
        resolve(response || { ok: false, error: 'No response from tab' });
      });
    });
  } catch (err) {
    return { ok: false, error: err.message };
  }
}

const YT_SESSION_RULE_IDS = [3001, 3002, 3003, 3004];
const YT_CLIENT_RULE_IDS = new Set();
let streamToDiskBatchActive = false;

function _clientRuleIdPair(clientName) {
  let h = 0;
  const s = String(clientName || 'default');
  for (let i = 0; i < s.length; i++) {
    h = ((h * 31) + s.charCodeAt(i)) & 0x3ff;
  }
  const base = 3100 + (h % 400) * 2;
  return [base, base + 1];
}

async function setYouTubeHeadersSessionRule({ userAgent = null, origin = null, referer = null, clientName = null } = {}) {
  if (!chrome.declarativeNetRequest?.updateSessionRules) return;
  try {
    const requestHeaders = [];
    if (userAgent) {
      requestHeaders.push({ header: 'User-Agent', operation: 'set', value: userAgent });
    }
    if (origin === '__REMOVE__') {
      requestHeaders.push({ header: 'Origin', operation: 'remove' });
    } else if (origin) {
      requestHeaders.push({ header: 'Origin', operation: 'set', value: origin });
    }
    if (referer === '__REMOVE__') {
      requestHeaders.push({ header: 'Referer', operation: 'remove' });
    } else if (referer) {
      requestHeaders.push({ header: 'Referer', operation: 'set', value: referer });
    }

    if (requestHeaders.length === 0) {
      await clearYouTubeHeadersSessionRule();
      return;
    }

    const baseRules = [
      {
        id: 3001,
        priority: 2,
        action: { type: 'modifyHeaders', requestHeaders },
        condition: {
          tabIds: [-1],
          urlFilter: '||googlevideo.com^',
          resourceTypes: ['xmlhttprequest', 'media', 'other']
        }
      },
      {
        id: 3002,
        priority: 2,
        action: { type: 'modifyHeaders', requestHeaders },
        condition: {
          tabIds: [-1],
          urlFilter: '||youtube.com/youtubei/',
          resourceTypes: ['xmlhttprequest', 'other']
        }
      }
    ];

    const removeIds = [...YT_SESSION_RULE_IDS];
    if (clientName && /^[A-Za-z0-9_]+$/.test(clientName)) {
      const [cid1, cid2] = _clientRuleIdPair(clientName);
      YT_CLIENT_RULE_IDS.add(cid1);
      YT_CLIENT_RULE_IDS.add(cid2);
      removeIds.push(cid1, cid2);
      baseRules.push({
        id: cid1,
        priority: 4,
        action: { type: 'modifyHeaders', requestHeaders },
        condition: {
          tabIds: [-1],
          urlFilter: `||googlevideo.com/videoplayback*c=${clientName}*`,
          resourceTypes: ['xmlhttprequest', 'media', 'other']
        }
      });
      if (chrome.runtime?.id) {
        baseRules.push({
          id: cid2,
          priority: 4,
          action: { type: 'modifyHeaders', requestHeaders },
          condition: {
            initiatorDomains: [chrome.runtime.id],
            urlFilter: `||googlevideo.com/videoplayback*c=${clientName}*`,
            resourceTypes: ['xmlhttprequest', 'media', 'other']
          }
        });
      }
    }

    await chrome.declarativeNetRequest.updateSessionRules({
      removeRuleIds: removeIds,
      addRules: baseRules
    });

    if (chrome.runtime?.id) {
      try {
        await chrome.declarativeNetRequest.updateSessionRules({
          removeRuleIds: [3003, 3004],
          addRules: [
            {
              id: 3003,
              priority: 2,
              action: { type: 'modifyHeaders', requestHeaders },
              condition: {
                initiatorDomains: [chrome.runtime.id],
                urlFilter: '||googlevideo.com^',
                resourceTypes: ['xmlhttprequest', 'media', 'other']
              }
            },
            {
              id: 3004,
              priority: 2,
              action: { type: 'modifyHeaders', requestHeaders },
              condition: {
                initiatorDomains: [chrome.runtime.id],
                urlFilter: '||youtube.com/youtubei/',
                resourceTypes: ['xmlhttprequest', 'other']
              }
            }
          ]
        });
      } catch (_) {
        // tabIds: [-1] rules are already active
      }
    }
  } catch (e) {
    console.warn('[MediaSniff] Failed to set YouTube session DNR rule:', e.message);
  }
}

async function clearYouTubeHeadersSessionRule({ force = false } = {}) {
  if (!chrome.declarativeNetRequest?.updateSessionRules) return;
  if (!force && (activeDownloads.size > 1 || playlistBatchState.active || streamToDiskBatchActive)) {
    return;
  }
  try {
    const allIds = [...YT_SESSION_RULE_IDS, ...YT_CLIENT_RULE_IDS];
    YT_CLIENT_RULE_IDS.clear();
    await chrome.declarativeNetRequest.updateSessionRules({
      removeRuleIds: allIds
    });
  } catch (_) {}
}

async function fetchManifest(url, referer = null, capturedHeaders = null) {
  const hdrs = capturedHeaders || getCapturedRequestHeaders(url);
  if (referer || hdrs) {
    try {
      await setDownloadHeadersRule(url, referer, [], hdrs);
    } catch (_) {}
  }

  // 1. Try with credentials (required for Vimeo and session/cookie-gated platforms)
  try {
    const response = await fetch(url, { credentials: 'include' });
    if (response.ok) {
      return await response.text();
    }
  } catch (_) {}

  // 2. Try standard fetch without credentials (for public HLS/CORS wildcard streams)
  try {
    const response = await fetch(url);
    if (response.ok) {
      return await response.text();
    }
    throw new Error(`HTTP ${response.status}`);
  } catch (err) {
    throw err;
  }
}

// ─── Declarative Net Request Header Rules (Session-Scoped) ──────────
let dnrTaskCounter = 0;

function buildDnrModifyHeaders(referer, capturedHeaders, allowAuth = true) {
  const map = new Map();
  // Referer and Origin are the core headers needed by CDN segment endpoints;
  // do NOT inject Cookie or arbitrary cross-domain X-* headers onto third-party CDN hosts,
  // as that causes HTTP 403 rejections and MV3 DNR rule errors.
  if (referer) {
    let origin = referer;
    try { origin = new URL(referer).origin; } catch (_) {}
    map.set('referer', { header: 'Referer', operation: 'set', value: referer });
    if (origin.startsWith('http')) {
      map.set('origin', { header: 'Origin', operation: 'set', value: origin });
    }
  }
  if (Array.isArray(capturedHeaders)) {
    for (const h of capturedHeaders) {
      const lower = (h.name || '').toLowerCase();
      if (!h.value) continue;
      if (lower === 'referer' || lower === 'origin' || (allowAuth && lower === 'authorization')) {
        map.set(lower, { header: h.name, operation: 'set', value: String(h.value) });
      }
    }
  }
  return Array.from(map.values());
}

async function setDownloadHeadersRule(url, referer, extraUrls = [], capturedHeaders = null) {
  if (!chrome.declarativeNetRequest) return;
  const primaryCaptured = capturedHeaders || getCapturedRequestHeaders(url);
  const baseHeaders = buildDnrModifyHeaders(referer, primaryCaptured, false);

  try {
    dnrTaskCounter++;
    const ruleBase = 1000 + (dnrTaskCounter % 100) * 20;
    const ruleIds = Array.from({ length: 20 }, (_, i) => ruleBase + i);

    const domainUrls = new Map(); // hostname -> string[] URLs seen for that host
    const addUrl = (u) => {
      try {
        if (!u) return;
        const host = new URL(u).hostname;
        if (!host) return;
        if (!domainUrls.has(host)) domainUrls.set(host, []);
        domainUrls.get(host).push(u);
      } catch (_) {}
    };
    addUrl(url);
    if (Array.isArray(extraUrls)) {
      extraUrls.forEach(addUrl);
    }

    const primaryHost = (() => {
      try { return url ? new URL(url).hostname : null; } catch (_) { return null; }
    })();

    const allDomainsStr = Array.from(domainUrls.keys()).join(' ') + ' ' + (referer || '');
    if (allDomainsStr.includes('vimeo')) {
      for (const h of ['vimeocdn.com', 'akamaized.net', 'vimeo.com']) {
        if (!domainUrls.has(h)) domainUrls.set(h, []);
      }
    }

    const rules = [];
    let ruleId = ruleBase;
    for (const [domain, urlsForDomain] of domainUrls.entries()) {
      if (ruleId >= ruleBase + 20) break;

      // Only send Authorization to hosts that explicitly supplied/captured Authorization;
      // never forward Authorization cross-origin onto unrelated CDN/extra domains.
      let hostCaptured = null;
      if (domain === primaryHost && primaryCaptured?.some(h => (h.name || '').toLowerCase() === 'authorization')) {
        hostCaptured = primaryCaptured;
      } else {
        for (const du of urlsForDomain) {
          const cap = getCapturedRequestHeaders(du);
          if (cap && cap.some(h => (h.name || '').toLowerCase() === 'authorization')) {
            hostCaptured = cap;
            break;
          }
        }
      }
      const reqHeaders = hostCaptured
        ? buildDnrModifyHeaders(referer, hostCaptured, true)
        : baseHeaders;
      if (reqHeaders.length === 0) continue;

      const condition = {
        urlFilter: `||${domain}^`,
        resourceTypes: ['xmlhttprequest', 'media', 'other']
      };
      // Scope strictly to extension contexts (covers offscreen, service worker, and Stream-to-Disk tabs)
      if (chrome.runtime?.id) {
        condition.initiatorDomains = [chrome.runtime.id];
      }

      rules.push({
        id: ruleId++,
        priority: 1,
        action: {
          type: 'modifyHeaders',
          requestHeaders: reqHeaders
        },
        condition
      });
    }
    if (rules.length === 0) return;

    if (chrome.declarativeNetRequest.updateSessionRules) {
      await chrome.declarativeNetRequest.updateSessionRules({
        removeRuleIds: ruleIds,
        addRules: rules
      });
    } else {
      await chrome.declarativeNetRequest.updateDynamicRules({
        removeRuleIds: ruleIds,
        addRules: rules
      });
    }
  } catch (e) {
    console.warn('[MediaSniff] Failed to set declarativeNetRequest rule:', e.message);
  }
}

async function clearDownloadHeadersRule() {
  if (!chrome.declarativeNetRequest) return;
  try {
    const allIds = Array.from({ length: 2000 }, (_, i) => 1000 + i);
    if (chrome.declarativeNetRequest.updateSessionRules) {
      await chrome.declarativeNetRequest.updateSessionRules({ removeRuleIds: allIds }).catch(() => {});
    }
    await chrome.declarativeNetRequest.updateDynamicRules({
      removeRuleIds: allIds
    }).catch(() => {});
  } catch (_) {}
}

// ─── Vimeo Resolution Helpers ───────────────────────────────────────
async function resolveVimeoConfig(vimeoId, refererUrl, tabId, defaultTitle = '', search = '') {
  try {
    const configUrl = `https://player.vimeo.com/video/${vimeoId}/config${search || ''}`;
    if (refererUrl) {
      await setDownloadHeadersRule(configUrl, refererUrl);
    }
    const resp = await fetch(configUrl, {
      credentials: 'include'
    });
    if (resp.ok) {
      const config = await resp.json();
      await processVimeoConfig(config, tabId, refererUrl || `https://vimeo.com/${vimeoId}`, defaultTitle);
    }
  } catch (e) {
    console.warn('[MediaSniff] Failed to resolve Vimeo embed config:', e.message);
  }
}

async function processVimeoConfig(config, tabId, pageUrl, defaultTitle = '') {
  if (!config) return;
  const tabMedia = getTabMedia(tabId);
  const video = config.video || {};
  const files = config.request?.files || video.files || {};
  const vimeoId = String(video.id || '');
  const title = video.title || defaultTitle || 'Vimeo Video';
  const duration = parseInt(video.duration) || 0;
  const thumbs = video.thumbs || {};
  const thumbnail = thumbs['1280'] || thumbs['960'] || thumbs['640'] || thumbs['base'] || (vimeoId ? `https://vumbnail.com/${vimeoId}.jpg` : null);

  const hls = files.hls || {};
  const cdns = hls.cdns || {};

  let masterHlsUrl = null;
  for (const cdnName of Object.keys(cdns)) {
    const cdn = cdns[cdnName];
    if (cdn.avc_url) { masterHlsUrl = cdn.avc_url; break; }
    if (cdn.url && !masterHlsUrl) masterHlsUrl = cdn.url;
  }

  const progressive = (files.progressive || []).map(p => ({
    quality: p.quality || `${p.height}p`,
    height: p.height || 0,
    width: p.width || 0,
    url: p.url || '',
    mime: p.mime || 'video/mp4'
  })).filter(p => p.url);

  if (!masterHlsUrl && progressive.length === 0) return;

  // Clean up any dummy stub cards or raw child playlists for this video
  for (const [mId, m] of tabMedia.entries()) {
    if (m.source === 'vimeo' && m.vimeoId === vimeoId) {
      tabMedia.delete(mId);
    } else if (vimeoId && m.url && m.url.includes(vimeoId) && m.streamType === 'direct' && !m.url.includes('.mp4')) {
      tabMedia.delete(mId);
    } else if (m.url && m.url.includes('skyfire.vimeocdn.com') && (!m.variants || m.variants.length === 0)) {
      tabMedia.delete(mId);
    }
  }

  const id = `media_${++idCounter}`;
  const smartFilename = sanitizeFilename(title) || 'Vimeo Video';

  const item = {
    id,
    url: masterHlsUrl || (progressive[0]?.url || ''),
    type: masterHlsUrl ? 'stream' : 'video',
    streamType: masterHlsUrl ? 'hls' : 'direct',
    mimeType: masterHlsUrl ? 'application/x-mpegurl' : (progressive[0]?.mime || 'video/mp4'),
    contentLength: 0,
    sizeLabel: masterHlsUrl ? 'HLS' : 'MP4',
    filename: smartFilename,
    quality: null,
    variants: [],
    audioRenditions: [],
    subtitles: [],
    isEncrypted: false,
    isLive: false,
    totalDuration: duration,
    segmentCount: 0,
    parsed: false,
    source: 'vimeo',
    vimeoId,
    thumbnail,
    referer: pageUrl,
    directMp4Urls: {},
    progressive: progressive,
    timestamp: Date.now()
  };

  for (const prog of progressive) {
    if (prog.height && prog.url) {
      item.directMp4Urls[String(prog.height)] = prog.url;
      item.directMp4Urls[prog.quality] = prog.url;
    }
  }

  if (masterHlsUrl) {
    try {
      const manifestContent = await fetchManifest(masterHlsUrl, pageUrl);
      await parseHLSManifest(item, manifestContent, masterHlsUrl, tabId);
      item.parsed = true;
    } catch (err) {
      console.warn('[MediaSniff] Failed to fetch/parse Vimeo master manifest:', err.message);
    }
  }

  if (item.variants.length === 0 && progressive.length > 0) {
    item.streamType = 'direct';
    item.type = 'video';
    item.variants = progressive.map(p => ({
      url: p.url,
      resolution: `${p.width}x${p.height}`,
      width: p.width,
      height: p.height,
      label: p.quality || `${p.height}p`,
      isDirect: true
    }));
    item.quality = item.variants[0]?.label || 'Direct MP4';
    item.parsed = true;
  }

  tabMedia.set(id, item);
  pruneDuplicateTabMedia(tabId, item);
  updateBadge(tabId);
  notifyPopup(tabId);
}

// ─── Universal Manifest Handler ──────────────────────────────────────
async function handleManifestDetected({ tabId, url, content, manifestType, pageUrl, title, thumbnail = null }) {
  if (!tabId || !url) return;

  // Reject streaming segment chunks (including mid-path .m3u8/*.ts like Wistia) unless caller passed valid manifest text
  const trimmedBody = typeof content === 'string' ? content.trim() : '';
  const hasExplicitManifestBody =
    trimmedBody.startsWith('#EXTM3U') ||
    (trimmedBody.includes('<MPD') && trimmedBody.includes('</MPD>')) ||
    (trimmedBody.startsWith('{') && trimmedBody.includes('"video"'));
  if (!hasExplicitManifestBody && (SEGMENT_PATTERNS.test(url) || SEGMENT_URL_PATTERNS.some(p => p.test(url)))) {
    return;
  }

  const tabMedia = getTabMedia(tabId);
  const tabUrl = tabLastOrigin.get(tabId) || pageUrl || '';

  // Platform gating: prevent duplicate generic manifests on YouTube / Instagram / parsed Vimeo tabs
  if (tabUrl.includes('youtube.com') || tabUrl.includes('youtu.be') || tabUrl.includes('instagram.com')) {
    return;
  }
  if (Array.from(tabMedia.values()).some(m => m.source === 'vimeo' && m.variants?.length > 0) &&
      (tabUrl.includes('vimeo.com') || url.includes('vimeocdn.com'))) {
    return;
  }

  const isSamePlaylistEarly = (url1, url2) => {
    if (!url1 || !url2) return false;
    if (url1 === url2) return true;
    if (getCanonicalMediaKey(url1) === getCanonicalMediaKey(url2)) return true;
    return getBaseUrl(url1) === getBaseUrl(url2);
  };

  // Check if already registered and parsed; refresh token URL if query changed on same origin+pathname
  const existing = Array.from(tabMedia.values()).find(m => isSamePlaylistEarly(m.url, url));
  if (existing) {
    if (existing.url !== url && getBaseUrl(existing.url) === getBaseUrl(url)) {
      existing.url = url;
      const hdrs = getCapturedRequestHeaders(url);
      if (hdrs) existing.requestHeaders = hdrs;
      debouncedPersist(tabId);
    }
    if (existing.parsed && existing.variants?.length > 0) {
      return;
    }
  }

  const tabMeta = tabLastMeta.get(tabId);
  const id = existing ? existing.id : `media_${++idCounter}`;
  const metaTitle = [title, tabMeta?.title, tabLastTitle.get(tabId)].find(t => t && !isBoilerplateTitle(t)) || '';
  const smartFilename = sanitizeFilename(metaTitle) || extractFilename(url, manifestType === 'hls' ? 'application/x-mpegurl' : 'application/dash+xml');

  const item = existing || {
    id,
    url,
    type: 'stream',
    streamType: manifestType,
    mimeType: manifestType === 'hls' ? 'application/x-mpegurl' : 'application/dash+xml',
    contentLength: 0,
    sizeLabel: manifestType.toUpperCase(),
    filename: smartFilename,
    title: metaTitle || null,
    metaTitle: metaTitle || null,
    thumbnail: thumbnail || tabMeta?.thumbnail || null,
    quality: manifestType === 'hls' ? 'HLS Stream' : 'DASH Stream',
    variants: [],
    audioRenditions: [],
    subtitles: [],
    isEncrypted: false,
    isLive: false,
    totalDuration: 0,
    segmentCount: 0,
    parsed: false,
    referer: pageUrl || null,
    requestHeaders: getCapturedRequestHeaders(url),
    timestamp: Date.now()
  };

  item.referer = pageUrl || item.referer;
  if (metaTitle && !item.title) item.title = metaTitle;
  if (metaTitle && !item.metaTitle) item.metaTitle = metaTitle;
  if ((thumbnail || tabMeta?.thumbnail) && !item.thumbnail) item.thumbnail = thumbnail || tabMeta.thumbnail;

  // Check if this new URL is a child of an existing master playlist
  let earlyIsChild = false;
  for (const [, m] of tabMedia.entries()) {
    if (m.variants?.length > 0) {
      const isVariant = m.variants.some(v => isSamePlaylistEarly(v.url, item.url));
      const isAudio = m.audioRenditions?.some(a => isSamePlaylistEarly(a.url, item.url));
      const isSub = m.subtitles?.some(s => isSamePlaylistEarly(s.url, item.url));
      if (isVariant || isAudio || isSub) {
        earlyIsChild = true;
        break;
      }
    }
  }

  if (earlyIsChild) {
    return; // Don't even add it temporarily
  }

  // Register immediately so the item is instantly visible in the popup
  tabMedia.set(id, item);
  updateBadge(tabId);
  notifyPopup(tabId);

  let manifestContent = content;
  if (manifestContent) {
    try {
      if (manifestType === 'hls') {
        await parseHLSManifest(item, manifestContent, url, tabId);
      } else {
        await parseDASHManifest(item, manifestContent, url, tabId);
      }
      item.parsed = true;

      // Link any pre-sniffed segments into matching variants, then remove redundant child cards
      if (item.variants?.length > 0) {
        for (const [mId, m] of tabMedia.entries()) {
          if (mId !== item.id && (!m.variants || m.variants.length === 0)) {
            if (m.segments?.length > 0) {
              const matchVariant = item.variants.find(v => isSamePlaylistEarly(v.url, m.url));
              if (matchVariant && !matchVariant.segments) {
                matchVariant.segments = m.segments;
                matchVariant.initUrl = m.initUrl;
              }
            }
          }
        }
      }

      tabMedia.set(id, item);
      pruneDuplicateTabMedia(tabId, item);
      updateBadge(tabId);
      notifyPopup(tabId);
    } catch (err) {
      console.warn(`[MediaSniff] Failed to parse ${manifestType} manifest:`, err.message);
    }
  } else {
    // Asynchronously fetch manifest in background without blocking UI
    (async () => {
      try {
        const fetchedContent = await fetchManifest(url, pageUrl, item.requestHeaders);
        if (fetchedContent) {
          const trimmedFetched = fetchedContent.trim();
          const isValidFetchedManifest =
            trimmedFetched.startsWith('#EXTM3U') ||
            (trimmedFetched.includes('<MPD') && trimmedFetched.includes('</MPD>')) ||
            (trimmedFetched.startsWith('{') && (trimmedFetched.includes('"video"') || trimmedFetched.includes('"base_url"')));
          if (!isValidFetchedManifest) {
            if (!existing) {
              tabMedia.delete(id);
              updateBadge(tabId);
              notifyPopup(tabId);
            }
            return;
          }
          if (manifestType === 'hls') {
            await parseHLSManifest(item, fetchedContent, url, tabId);
          } else {
            await parseDASHManifest(item, fetchedContent, url, tabId);
          }
          item.parsed = true;

          if (item.variants?.length > 0) {
            for (const [mId, m] of tabMedia.entries()) {
              if (mId !== item.id && (!m.variants || m.variants.length === 0)) {
                let isChild = false;
                const matchVariant = item.variants.find(v => isSamePlaylistEarly(v.url, m.url));
                if (matchVariant) {
                  isChild = true;
                  if (m.segments?.length > 0 && !matchVariant.segments) {
                    matchVariant.segments = m.segments;
                    matchVariant.initUrl = m.initUrl;
                  }
                }
                const matchAudio = item.audioRenditions?.find(a => isSamePlaylistEarly(a.url, m.url));
                if (matchAudio) {
                  isChild = true;
                  if (m.segments?.length > 0 && !matchAudio.segments) {
                    matchAudio.segments = m.segments;
                    matchAudio.initUrl = m.initUrl;
                  }
                }
                const matchSub = item.subtitles?.find(s => isSamePlaylistEarly(s.url, m.url));
                if (matchSub) {
                  isChild = true;
                }
                if (isChild) {
                  tabMedia.delete(mId);
                }
              }
            }
          } else {
            let isChild = false;
            for (const [mId, m] of tabMedia.entries()) {
              if (mId !== item.id && m.variants?.length > 0) {
                const isVariant = m.variants.some(v => isSamePlaylistEarly(v.url, item.url));
                const isAudio = m.audioRenditions.some(a => isSamePlaylistEarly(a.url, item.url));
                const isSub = m.subtitles.some(s => isSamePlaylistEarly(s.url, item.url));
                if (isVariant || isAudio || isSub) {
                  isChild = true;
                  break;
                }
              }
            }
            if (isChild) {
              tabMedia.delete(id);
              updateBadge(tabId);
              notifyPopup(tabId);
              return; // It is a child playlist, remove it from UI
            }
          }

          tabMedia.set(id, item);
          pruneDuplicateTabMedia(tabId, item);
          updateBadge(tabId);
          notifyPopup(tabId);
        }
      } catch (e) {
        console.warn(`[MediaSniff] Failed to fetch detected ${manifestType} manifest:`, e.message);
      }
    })();
  }
}

function parseHeaders(headers) {
  const result = {};
  if (headers) {
    for (const h of headers) {
      result[h.name.toLowerCase()] = h.value;
    }
  }
  return result;
}

function isBoilerplateTitle(raw) {
  if (!raw || typeof raw !== 'string') return true;
  const s = raw.trim().toLowerCase();
  return !s ||
    s === 'create next app' ||
    s === 'next.js app' ||
    s === 'react app' ||
    s === 'vite app' ||
    s === 'vite + react' ||
    s === 'vue app' ||
    s === 'angular' ||
    s === 'document' ||
    s === 'untitled' ||
    s === 'loading...' ||
    s === 'loading' ||
    s === 'instagram' ||
    s === 'youtube' ||
    s === 'vimeo' ||
    s === 'facebook' ||
    s === 'watch' ||
    /^\(\d+\)\s*(?:instagram|youtube|facebook|x|twitter)$/i.test(s);
}

function parseContentRangeTotal(contentRange) {
  if (!contentRange || typeof contentRange !== 'string') return 0;
  const match = contentRange.match(/\/\s*(\d+)\s*$/);
  return match ? (parseInt(match[1], 10) || 0) : 0;
}

function parseContentDisposition(headerVal) {
  if (!headerVal || typeof headerVal !== 'string') return null;
  try {
    // Prefer RFC 5987 filename*=UTF-8''...
    const starMatch = headerVal.match(/filename\*\s*=\s*(?:UTF-8''|utf-8''|['"])?([^;\r\n"']+)/i);
    if (starMatch && starMatch[1]) {
      return decodeURIComponent(starMatch[1].replace(/^['"]|['"]$/g, '').trim());
    }
    const quotedMatch = headerVal.match(/filename\s*=\s*"([^"]+)"/i);
    if (quotedMatch && quotedMatch[1]) {
      return decodeURIComponent(quotedMatch[1].trim());
    }
    const bareMatch = headerVal.match(/filename\s*=\s*([^;\r\n]+)/i);
    if (bareMatch && bareMatch[1]) {
      return decodeURIComponent(bareMatch[1].trim());
    }
  } catch (_) {}
  return null;
}

function mimeToExtension(mimeType) {
  if (!mimeType || typeof mimeType !== 'string') return '';
  const m = mimeType.split(';')[0].trim().toLowerCase();
  const table = {
    'video/mp4': 'mp4',
    'video/webm': 'webm',
    'video/x-matroska': 'mkv',
    'video/quicktime': 'mov',
    'video/x-flv': 'flv',
    'video/x-msvideo': 'avi',
    'video/3gpp': '3gp',
    'video/ogg': 'ogv',
    'audio/mp4': 'm4a',
    'audio/x-m4a': 'm4a',
    'audio/mpeg': 'mp3',
    'audio/mp3': 'mp3',
    'audio/aac': 'aac',
    'audio/webm': 'webm',
    'audio/ogg': 'ogg',
    'audio/flac': 'flac',
    'audio/wav': 'wav',
    'text/vtt': 'vtt',
    'application/x-subrip': 'srt'
  };
  return table[m] || '';
}

function getCanonicalMediaKey(urlStr) {
  if (!urlStr || typeof urlStr !== 'string') return '';
  try {
    const u = new URL(urlStr);
    // Preserve auth/signing params (token, sig, hdnea, hdnts, expires, hmac, policy)
    // so valid tokenized URLs are never dropped as duplicates of expired/403 URLs!
    const ephemeralParams = new Set([
      'range', 'sq', 'rn', 'rbuf', 'bytestart', 'byteend',
      '_', 'ts', 't', 'cb', 'cachebust'
    ]);
    const cleanParams = new URLSearchParams();
    for (const [k, v] of u.searchParams.entries()) {
      if (!ephemeralParams.has(k.toLowerCase())) {
        cleanParams.set(k, v);
      }
    }
    const qs = cleanParams.toString();
    return `${u.origin}${u.pathname}${qs ? '?' + qs : ''}`;
  } catch {
    return urlStr;
  }
}

/**
 * Prune only true redundant noise (child playlists owned by a master playlist and empty/sub-threshold DOM stubs)
 * while preserving distinct tokenized manifests, alternate CDNs, and >= 500KB direct progressive downloads.
 */
function pruneDuplicateTabMedia(tabId, anchorItem = null) {
  const tabMedia = mediaRegistry.get(tabId);
  if (!tabMedia || tabMedia.size <= 1) return;

  const masters = Array.from(tabMedia.values()).filter(
    m => m && (m.streamType === 'dash' || (m.streamType === 'hls' && m.variants?.length > 0))
  );
  if (masters.length === 0) return;

  const childKeys = new Set();
  const childHostPaths = new Set();

  for (const master of masters) {
    for (const v of (master.variants || [])) {
      if (!v?.url) continue;
      childKeys.add(getCanonicalMediaKey(v.url));
      try {
        const vu = new URL(v.url);
        childHostPaths.add(vu.origin + vu.pathname);
      } catch (_) {}
    }
    for (const a of (master.audioRenditions || [])) {
      const aUrl = a?.url || a?.uri;
      if (!aUrl) continue;
      childKeys.add(getCanonicalMediaKey(aUrl));
      try {
        const au = new URL(aUrl);
        childHostPaths.add(au.origin + au.pathname);
      } catch (_) {}
    }
    for (const s of (master.subtitles || [])) {
      if (!s?.url) continue;
      childKeys.add(getCanonicalMediaKey(s.url));
      try {
        const su = new URL(s.url);
        childHostPaths.add(su.origin + su.pathname);
      } catch (_) {}
    }
  }

  const masterIds = new Set(masters.map(m => m.id));

  for (const [mId, m] of tabMedia.entries()) {
    if (!m || masterIds.has(mId)) continue;
    if (m.source === 'youtube' || m.source === 'instagram' || m.source === 'vimeo') continue;
    if (anchorItem && mId === anchorItem.id && m.variants?.length > 0) continue;

    const mKey = getCanonicalMediaKey(m.url);
    let mHostPath = '';
    try {
      const mu = new URL(m.url);
      mHostPath = mu.origin + mu.pathname;
    } catch (_) {}

    // 1. Delete standalone child variant / audio rendition / subtitle cards owned by a master playlist
    if (childKeys.has(mKey) || (mHostPath && childHostPaths.has(mHostPath))) {
      tabMedia.delete(mId);
      continue;
    }

    // 2. Delete DOM Element stubs without verified file size
    if (m.source === 'dom' && (!m.contentLength || m.contentLength < MIN_VIDEO_LENGTH)) {
      tabMedia.delete(mId);
      continue;
    }

    // 3. Only drop tiny sub-500KB HTTP chunks (never drop real >= 500KB direct progressive fallback files)
    if (m.streamType === 'direct' && m.type !== 'subtitle') {
      const sz = m.contentLength || 0;
      if (sz > 0 && sz < MIN_VIDEO_LENGTH) {
        tabMedia.delete(mId);
        continue;
      }
    }
  }
}
function extractFilename(url, mimeType) {
  try {
    const pathname = new URL(url).pathname;
    const parts = pathname.split('/');
    let name = parts[parts.length - 1] || 'media';
    name = decodeURIComponent(name.split('?')[0]);
    name = name.replace(/_/g, ' ').replace(/\s+/g, ' ').trim();
    const ext = name.match(/\.[^.]+$/)?.[0] || '';
    const stem = name.replace(/\.[^.]+$/, '');
    if (stem.length > 56) name = stem.substring(0, 56).trim() + ext;
    return name;
  } catch {
    return 'media';
  }
}
function formatSize(bytes) {
  if (!bytes || bytes === 0) return 'Unknown';
  const units = ['B', 'KB', 'MB', 'GB'];
  const exp = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), 3);
  return `${(bytes / Math.pow(1024, exp)).toFixed(1)} ${units[exp]}`;
}
function formatDuration(seconds) {
  if (!seconds || seconds === 0) return '';
  const h = Math.floor(seconds / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  const s = Math.floor(seconds % 60);
  if (h > 0) return `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  return `${m}:${String(s).padStart(2, '0')}`;
}
function formatBitrate(bps) {
  if (!bps) return '';
  if (bps >= 1000000) return `${(bps / 1000000).toFixed(1)} Mbps`;
  if (bps >= 1000) return `${Math.round(bps / 1000)} Kbps`;
  return `${bps} bps`;
}
function extractSubLanguage(url) {
  // Try to extract language code from subtitle URL
  const langMatch = url.match(/[._-](en|es|fr|de|it|pt|ja|ko|zh|ru|ar|hi|nl|sv|no|da|fi|pl|tr|cs|el|he|th|vi|id|ms|uk|ro|hu|bg|hr|sr|sk|sl|lt|lv|et)[-_.]/i);
  return langMatch ? langMatch[1].toLowerCase() : null;
}
function buildYouTubeAudioRenditions(adaptiveFormats = []) {
  const audioFormats = adaptiveFormats
    .filter(f => f && f.mimeType?.startsWith('audio/'))
    .sort((a, b) => (b.bitrate || 0) - (a.bitrate || 0));
  if (audioFormats.length === 0) return [];

  const byKey = new Map();
  for (const fmt of audioFormats) {
    const trackId = fmt.audioTrack?.id || '';
    const displayName = fmt.audioTrack?.displayName || '';
    const isMp4 = Boolean(fmt.mimeType?.includes('mp4') || fmt.mimeType?.includes('aac'));
    const langMatch = trackId.match(/^([a-zA-Z]{2,3}(?:-[a-zA-Z0-9]+)?)/);
    const language = (langMatch ? langMatch[1] : (displayName ? displayName.toLowerCase().slice(0, 3) : 'und'));
    const hasDubTracks = Boolean(trackId || displayName);
    const groupKey = hasDubTracks ? `track:${trackId || displayName}:${isMp4 ? 'mp4' : 'webm'}` : `codec:${isMp4 ? 'mp4' : 'webm'}`;
    if (byKey.has(groupKey)) continue;

    const codecName = isMp4 ? 'AAC' : 'Opus';
    const kbps = fmt.bitrate ? `${Math.round(fmt.bitrate / 1000)}k` : '';
    const labelParts = [codecName, kbps].filter(Boolean).join(' ');
    const hasAnyDubDefault = audioFormats.some(f => Boolean(f.audioTrack?.audioIsDefault));
    byKey.set(groupKey, {
      id: trackId || null,
      name: displayName || (isMp4 ? 'Original Audio' : 'WebM Audio'),
      language,
      label: labelParts,
      mimeType: fmt.mimeType || '',
      isDefault: hasDubTracks ? (Boolean(fmt.audioTrack?.audioIsDefault) || (!hasAnyDubDefault && isMp4)) : isMp4,
      isContainerChoice: !hasDubTracks,
      isYoutube: true,
      itag: fmt.itag
    });
  }

  // Collapse same dubbed language to highest priority MP4 entry unless single-language where both AAC & Opus are useful
  const renditions = Array.from(byKey.values());
  const uniqueNames = new Set(renditions.map(r => r.id || r.name));
  let filtered = renditions;
  if (uniqueNames.size > 1) {
    const bestPerDub = new Map();
    for (const r of renditions) {
      const k = r.id || r.name;
      const existing = bestPerDub.get(k);
      if (!existing || (!existing.mimeType.includes('mp4') && r.mimeType.includes('mp4'))) {
        bestPerDub.set(k, r);
      }
    }
    filtered = Array.from(bestPerDub.values());
  }

  filtered.sort((a, b) => (b.isDefault ? 1 : 0) - (a.isDefault ? 1 : 0));
  return filtered;
}

/**
 * Shared upserter for YouTube player metadata coming from content script (YOUTUBE_DATA)
 * or background watch-page hydration (hydrateYouTubeTabFromWatchPage).
 */
function upsertYouTubeDataForTab(tabId, message) {
  const info = message?.videoInfo;
  if (!info || !info.videoId) return null;
  const tabMedia = getTabMedia(tabId);
  const reliableThumbnail = info.thumbnail || `https://i.ytimg.com/vi/${info.videoId}/hqdefault.jpg`;

  let existing = Array.from(tabMedia.values()).find(m => m.source === 'youtube' && (m.youtubeId === info.videoId || !m.youtubeId));
  if (!existing && tabMedia.size === 1) {
    const onlyItem = Array.from(tabMedia.values())[0];
    if (onlyItem.source === 'youtube') existing = onlyItem;
  }

  const pendingKey = `${tabId}_${info.videoId}`;
  const pendingAudio = Object.assign({}, pendingYouTubeAudio.get(`${tabId}_active`) || {}, pendingYouTubeAudio.get(pendingKey) || {});
  const pendingVideo = Object.assign({}, pendingYouTubeVideo.get(`${tabId}_active`) || {}, pendingYouTubeVideo.get(pendingKey) || {});

  const videoFormats = (message.adaptiveFormats || []).filter(f => f.mimeType?.startsWith('video/'));
  const bestVideo = [...videoFormats].sort((a, b) => (b.height || 0) - (a.height || 0))[0];
  const qualityLabel = bestVideo
    ? `${bestVideo.qualityLabel || bestVideo.height + 'p'} · ${formatBitrate(bestVideo.bitrate)}`
    : (existing?.quality || 'Unknown');
  const ytAuds = buildYouTubeAudioRenditions(message.adaptiveFormats || []);
  const smartTitle = info.author ? `${info.author} - ${info.title}` : (info.title || existing?.filename || 'YouTube Video');

  const item = existing || {
    id: `media_${++idCounter}`,
    url: `https://www.youtube.com/watch?v=${info.videoId}`,
    type: 'video',
    streamType: 'direct',
    mimeType: 'video/mp4',
    contentLength: 0,
    sizeLabel: 'YouTube',
    variants: [],
    audioRenditions: [],
    subtitles: [],
    isEncrypted: false,
    segmentCount: 0,
    source: 'youtube',
    youtubeId: info.videoId,
    directAudioUrls: {},
    directVideoUrls: {},
    timestamp: Date.now()
  };

  item.quality = qualityLabel;
  item.parsed = true;
  item.sizeLabel = 'YouTube';
  item.filename = smartTitle;
  item.title = smartTitle;
  item.thumbnail = reliableThumbnail;
  item.youtubeId = info.videoId;
  item.url = `https://www.youtube.com/watch?v=${info.videoId}`;
  item.totalDuration = info.lengthSeconds || item.totalDuration || 0;
  item.isLive = info.isLive !== undefined ? info.isLive : Boolean(item.isLive);
  if (message.jsUrl) item.jsUrl = message.jsUrl;
  if (message.visitorData) item.visitorData = message.visitorData;
  if (message.serverAbrStreamingUrl) item.serverAbrStreamingUrl = message.serverAbrStreamingUrl;
  if (message.videoPlaybackUstreamerConfig) item.videoPlaybackUstreamerConfig = message.videoPlaybackUstreamerConfig;
  const tabPoToken = message.poToken || pendingYouTubePoTokens.get(tabId)?.poToken || null;
  if (tabPoToken) item.poToken = tabPoToken;
  if (Array.isArray(message.adaptiveFormats) && message.adaptiveFormats.length > 0) {
    item.rawAdaptiveFormats = message.adaptiveFormats;
    if (ytAuds.length > 0) item.audioRenditions = ytAuds;
  }
  if (Array.isArray(message.subtitles) && message.subtitles.length > 0) {
    item.subtitles = message.subtitles;
  }
  if (Array.isArray(message.formats) && message.formats.length > 0) {
    item.rawFormats = message.formats;
  }
  if (videoFormats.length > 0) {
    item.variants = [];
    item.availableQualities = videoFormats
      .sort((a, b) => (b.height || 0) - (a.height || 0))
      .map(f => ({
        label: f.qualityLabel || `${f.height}p`,
        height: f.height,
        width: f.width,
        bitrate: f.bitrate,
        itag: f.itag
      }));
  }
  if (Object.keys(pendingAudio).length > 0) {
    item.directAudioUrls = Object.assign(item.directAudioUrls || {}, pendingAudio);
    if (!item.audioUrl && (pendingAudio.mp4 || pendingAudio.default || pendingAudio.webm)) {
      item.audioUrl = pendingAudio.mp4 || pendingAudio.default || pendingAudio.webm;
    }
  }
  if (Object.keys(pendingVideo).length > 0) {
    item.directVideoUrls = Object.assign(item.directVideoUrls || {}, pendingVideo);
    if (!item.videoUrl) {
      item.videoUrl = pendingVideo['1080'] || Object.values(pendingVideo)[0] || null;
    }
  }

  tabMedia.set(item.id, item);
  console.log('[YT ITEM AFTER AUDIO]', {
    itemId: item.id,
    youtubeId: item.youtubeId,
    directAudioKeys: Object.keys(item.directAudioUrls || {}),
    hasMp4Audio: Boolean(item.directAudioUrls?.mp4),
    hasWebmAudio: Boolean(item.directAudioUrls?.webm),
    hasAudioUrl: Boolean(item.audioUrl)
  });
  updateBadge(tabId);
  notifyPopup(tabId);
  return item;
}

const _ytWatchHydrateInflight = new Map(); // videoId -> Promise
function _extractBalancedJson(text, marker) {
  let from = 0;
  while (true) {
    const idx = text.indexOf(marker, from);
    if (idx === -1) return null;
    const after = text.slice(idx + marker.length, idx + marker.length + 12);
    if (!/^\s*=/.test(after)) { from = idx + marker.length; continue; }
    const eqIdx = text.indexOf('{', idx);
    if (eqIdx === -1) return null;
    let depth = 0, inStr = false, esc = false;
    for (let i = eqIdx; i < text.length; i++) {
      const ch = text[i];
      if (esc) { esc = false; continue; }
      if (ch === '\\' && inStr) { esc = true; continue; }
      if (ch === '"') { inStr = !inStr; continue; }
      if (inStr) continue;
      if (ch === '{') depth++;
      else if (ch === '}') {
        depth--;
        if (depth === 0) {
          try { return JSON.parse(text.slice(eqIdx, i + 1)); } catch (_) { break; }
        }
      }
    }
    from = idx + marker.length;
  }
}

async function hydrateYouTubeTabFromWatchPage(tabId, videoId) {
  if (!videoId || typeof globalThis.fetch !== 'function') return null;
  if (_ytWatchHydrateInflight.has(videoId)) return await _ytWatchHydrateInflight.get(videoId);
  const p = (async () => {
    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort(), 1800);
    try {
      const resp = await fetch(`https://www.youtube.com/watch?v=${encodeURIComponent(videoId)}`, {
        credentials: 'include',
        signal: ctrl.signal
      });
      if (!resp || !resp.ok) return null;
      const html = await resp.text();
      const playerResp = _extractBalancedJson(html, 'ytInitialPlayerResponse');
      if (!playerResp || playerResp.videoDetails?.videoId !== videoId) return null;

      const streamingData = playerResp.streamingData || {};
      const videoDetails = playerResp.videoDetails || {};
      const adaptiveFormats = (streamingData.adaptiveFormats || []).map(fmt => ({
        itag: fmt.itag,
        mimeType: fmt.mimeType || '',
        qualityLabel: fmt.qualityLabel || '',
        bitrate: fmt.bitrate || 0,
        width: fmt.width || 0,
        height: fmt.height || 0,
        fps: fmt.fps || 0,
        audioChannels: fmt.audioChannels || 2,
        lastModified: fmt.lastModified || '0',
        xtags: fmt.xtags || '',
        targetDurationSec: fmt.targetDurationSec || 0,
        contentLength: parseInt(fmt.contentLength, 10) || 0,
        url: fmt.url || '',
        signatureCipher: fmt.signatureCipher || fmt.cipher || '',
        audioTrack: fmt.audioTrack || null,
      }));
      const formats = (streamingData.formats || []).map(fmt => ({
        itag: fmt.itag,
        mimeType: fmt.mimeType || '',
        qualityLabel: fmt.qualityLabel || '',
        bitrate: fmt.bitrate || 0,
        width: fmt.width || 0,
        height: fmt.height || 0,
        contentLength: parseInt(fmt.contentLength, 10) || 0,
        url: fmt.url || '',
        signatureCipher: fmt.signatureCipher || fmt.cipher || '',
        audioTrack: fmt.audioTrack || null,
      }));
      const rawCaptions = playerResp.captions?.playerCaptionsTracklistRenderer?.captionTracks || [];
      const subtitles = rawCaptions.filter(c => c && c.baseUrl).map(c => {
        const lang = c.languageCode || 'und';
        const nameText = c.name?.simpleText || (c.name?.runs ? c.name.runs.map(r => r.text).join('') : '') || lang;
        const isAuto = c.kind === 'asr';
        const vttUrl = c.baseUrl.includes('fmt=') ? c.baseUrl : `${c.baseUrl}&fmt=vtt`;
        return {
          url: vttUrl,
          format: 'vtt',
          language: lang,
          filename: isAuto && !/auto/i.test(nameText) ? `${nameText} (auto)` : nameText,
          isAuto
        };
      }).sort((a, b) => (a.isAuto ? 1 : 0) - (b.isAuto ? 1 : 0));

      let jsUrl = html.match(/"PLAYER_JS_URL"\s*:\s*"([^"]+)"/)?.[1] || html.match(/"jsUrl"\s*:\s*"([^"]+)"/)?.[1] || null;
      if (jsUrl && jsUrl.startsWith('//')) jsUrl = 'https:' + jsUrl;
      else if (jsUrl && jsUrl.startsWith('/')) jsUrl = 'https://www.youtube.com' + jsUrl;
      const visitorData = html.match(/"VISITOR_DATA"\s*:\s*"([^"]+)"/)?.[1] || null;

      return upsertYouTubeDataForTab(tabId, {
        videoInfo: {
          title: videoDetails.title || '',
          author: videoDetails.author || '',
          videoId,
          lengthSeconds: parseInt(videoDetails.lengthSeconds, 10) || 0,
          thumbnail: videoDetails.thumbnail?.thumbnails?.[videoDetails.thumbnail.thumbnails.length - 1]?.url || '',
          isLive: Boolean(videoDetails.isLiveContent),
        },
        adaptiveFormats,
        formats,
        subtitles,
        jsUrl,
        visitorData,
        serverAbrStreamingUrl: streamingData.serverAbrStreamingUrl || '',
        videoPlaybackUstreamerConfig: playerResp.playerConfig?.mediaCommonConfig?.mediaUstreamerRequestConfig?.videoPlaybackUstreamerConfig || '',
      });
    } catch (_) {
      return null;
    } finally {
      clearTimeout(timer);
      _ytWatchHydrateInflight.delete(videoId);
    }
  })();
  _ytWatchHydrateInflight.set(videoId, p);
  return await p;
}

function sanitizeFilename(rawName, fallbackExt = '') {
  if (!rawName || typeof rawName !== 'string') {
    return fallbackExt ? `download${fallbackExt.startsWith('.') ? fallbackExt : '.' + fallbackExt}` : null;
  }

  // Strip unpaired UTF-16 surrogates & invisible/bidi chars before NFC normalization
  const cleanedRaw = rawName
    .replace(/[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/g, '')
    .replace(/[\x00-\x1f\x7f-\x9f\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF\uFFF0-\uFFFF]/g, '');

  // Trim whitespace and trailing dots from input, normalize Unicode NFC (VDH Wt parity)
  const raw = cleanedRaw.normalize('NFC').trim().replace(/^[\s.]+|[\s.]+$/g, '');
  if (!raw) {
    return fallbackExt ? `download${fallbackExt.startsWith('.') ? fallbackExt : '.' + fallbackExt}` : null;
  }

  let ext = '';
  let stem = raw;

  // Match known media/subtitle extensions or generic 2-5 letter extension
  const extMatch = stem.match(/\.(mp4|webm|m4a|mkv|ts|m4s|mp3|vtt|srt|aac|flv)$/i)
    || stem.match(/\.([a-zA-Z0-9]{2,5})$/i);

  if (extMatch) {
    ext = extMatch[0].toLowerCase();
    stem = stem.slice(0, -extMatch[0].length);
  } else if (fallbackExt) {
    ext = fallbackExt.startsWith('.') ? fallbackExt.toLowerCase() : '.' + fallbackExt.toLowerCase();
  }

  // Sanitize the stem
  let cleanStem = stem
    .replace(/_/g, ' ')
    .replace(/&/g, 'and')
    .replace(/[<>:"/\\|?*\x00-\x1f\x7f-\x9f]/g, '')
    .replace(/\.{2,}/g, ' ')
    .replace(/\s+\./g, '.')
    .replace(/\.\s+/g, ' ')
    .replace(/\s+/g, ' ')
    .replace(/^[\s.]+|[\s.]+$/g, '');

  const reservedRegex = /^(con|prn|aux|nul|com[1-9]|lpt[1-9])$/i;
  if (!cleanStem || reservedRegex.test(cleanStem)) {
    cleanStem = cleanStem ? `${cleanStem}_media` : 'download';
  }

  // Slice by Unicode code points so surrogate pairs (emojis) are never split in half
  const stemChars = Array.from(cleanStem);
  if (stemChars.length > 120) {
    cleanStem = stemChars.slice(0, 120).join('').replace(/^[\s.]+|[\s.]+$/g, '');
  }

  if (!cleanStem) {
    cleanStem = 'download';
  }

  return `${cleanStem}${ext}`;
}
function getBaseUrl(urlStr) {
  try {
    const u = new URL(urlStr);
    const keepParams = ['v', 'id', 'itag', 'mime'];
    const search = new URLSearchParams();
    for (const p of keepParams) {
      if (u.searchParams.has(p)) search.set(p, u.searchParams.get(p));
    }
    const query = search.toString();
    return `${u.origin}${u.pathname}${query ? '?' + query : ''}`;
  } catch {
    return urlStr;
  }
}
