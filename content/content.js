/**
 * MediaSniff — Content Script
 * Scans the DOM for <video> and <audio> elements and monitors dynamic additions.
 * Also extracts YouTube player data and page thumbnails.
 */

(function () {
  'use strict';

  // Guard against duplicate injection — re-scan but don't duplicate observers
  if (window.__mediaSniffInjected) {
    // Already running — trigger a fresh scan by clearing reported URLs
    if (window.__mediaSniffRescan) window.__mediaSniffRescan();
    return;
  }
  window.__mediaSniffInjected = true;

  const reportedUrls = new Set();
  const reportedEmbedIds = new Set();

  const MEDIA_REGEX = /\.(mp4|webm|mkv|avi|mov|flv|wmv|m4v|mp3|aac|ogg|opus|flac|wav|m4a|m3u8|mpd)(\?|#|$)/i;

  function parseEmbedUrl(url) {
    try {
      const u = new URL(url, document.baseURI);

      // YouTube Embeds
      if (u.hostname.includes('youtube.com') || u.hostname.includes('youtube-nocookie.com')) {
        const embedMatch = u.pathname.match(/\/embed\/([^/?#]+)/);
        if (embedMatch) {
          return {
            type: 'youtube',
            id: embedMatch[1],
            url: `https://www.youtube.com/watch?v=${embedMatch[1]}`,
            title: 'Embedded YouTube Video'
          };
        }
        const vMatch = u.pathname.match(/\/v\/([^/?#]+)/);
        if (vMatch) {
          return {
            type: 'youtube',
            id: vMatch[1],
            url: `https://www.youtube.com/watch?v=${vMatch[1]}`,
            title: 'Embedded YouTube Video'
          };
        }
      }
      if (u.hostname.includes('youtu.be')) {
        const id = u.pathname.substring(1);
        if (id) {
          return {
            type: 'youtube',
            id: id,
            url: `https://www.youtube.com/watch?v=${id}`,
            title: 'Embedded YouTube Video'
          };
        }
      }

      // Vimeo Embeds
      if (u.hostname.includes('vimeo.com')) {
        const embedMatch = u.pathname.match(/\/video\/([^/?#]+)/);
        if (embedMatch) {
          return {
            type: 'vimeo',
            id: embedMatch[1],
            url: `https://vimeo.com/${embedMatch[1]}`,
            title: 'Embedded Vimeo Video',
            search: u.search || ''
          };
        }
      }

      // Dailymotion Embeds
      if (u.hostname.includes('dailymotion.com')) {
        const embedMatch = u.pathname.match(/\/embed\/video\/([^/?#]+)/);
        if (embedMatch) {
          return {
            type: 'dailymotion',
            id: embedMatch[1],
            url: `https://www.dailymotion.com/video/${embedMatch[1]}`,
            title: 'Embedded Dailymotion Video'
          };
        }
      }
    } catch (e) { /* ignore */ }
    return null;
  }

  function extractEmbeds() {
    const embeds = [];

    // 1. Scan iframes on the current page for video embeds
    const iframes = document.querySelectorAll('iframe');
    for (const iframe of iframes) {
      const src = iframe.src || iframe.getAttribute('data-src');
      if (src) {
        const parsed = parseEmbedUrl(src);
        if (parsed) {
          if (reportedEmbedIds.has(parsed.id)) continue;
          if (parsed.type === 'vimeo') {
            try {
              chrome.runtime.sendMessage({
                type: 'RESOLVE_VIMEO_EMBED',
                vimeoId: parsed.id,
                search: parsed.search || '',
                title: parsed.title,
                pageUrl: location.href
              }).catch(() => {});
            } catch (e) { }
            resolveVimeoFromContentScript(parsed.id, parsed.search || '', parsed.title);
            reportedEmbedIds.add(parsed.id);
          } else {
            const titleAttr = iframe.getAttribute('title') || iframe.getAttribute('aria-label') || '';
            if (titleAttr && titleAttr.trim()) {
              parsed.title = titleAttr.trim();
            }
            embeds.push(parsed);
          }
        }
      }
    }

    // 2. Scan self location (in case we run inside the embed iframe itself)
    const parsedSelf = parseEmbedUrl(location.href);
    if (parsedSelf) {
      if (parsedSelf.type === 'vimeo') {
        resolveVimeoFromContentScript(parsedSelf.id, parsedSelf.search || '', document.title || parsedSelf.title);
      } else {
        parsedSelf.title = document.title || parsedSelf.title;
        embeds.push(parsedSelf);
      }
    }

    return embeds;
  }

  async function resolveVimeoFromContentScript(vimeoId, search = '', defaultTitle = '') {
    if (!vimeoId) return;
    try {
      const configUrl = `https://player.vimeo.com/video/${vimeoId}/config${search || ''}`;
      const resp = await fetch(configUrl, { credentials: 'include' });
      if (resp.ok) {
        const config = await resp.json();
        processVimeoPlayerResponse(config);
      }
    } catch (_) {}
  }

  function isChunkUrl(url) {
    if (!url || typeof url !== 'string') return false;
    if (/(?:cdninstagram\.com|fbcdn\.net)/i.test(url)) return true;
    if (/[?&](?:bytestart|byteend|sq)=/i.test(url)) return true;
    if (/[?&]range=\d+-\d+/i.test(url) && !/\.(m3u8|mpd)/i.test(url)) return true;
    if (/\.(ts|m4s|m4f|cmfv|cmfa|cmft|m2ts)(\?|#|$)/i.test(url)) return true;
    if (/\/(?:seg-\d+|segment\d+|chunk-)/i.test(url)) return true;
    return false;
  }

  const elementContextMap = new Map(); // url -> { title, thumbnail }

  function recordElementContext(url, el) {
    if (!url || !el || url.startsWith('blob:') || url.startsWith('data:')) return;
    if (elementContextMap.has(url)) return;
    let title = '';
    const directAttr = el.getAttribute?.('aria-label') || el.getAttribute?.('title') || el.getAttribute?.('data-title');
    if (directAttr && directAttr.trim() && directAttr.trim().length <= 120) {
      title = directAttr.trim();
    }
    if (!title) {
      try {
        const container = el.closest('figure, [class*="player" i], [class*="video" i], [class*="media" i], [class*="lesson" i], [class*="card" i], article, section');
        if (container) {
          const cap = container.querySelector('figcaption, h1, h2, h3, [class*="title" i], [class*="caption" i], [class*="heading" i]');
          const txt = cap?.textContent?.replace(/\s+/g, ' ').trim();
          if (txt && txt.length >= 3 && txt.length <= 110 && !isBoilerplatePageTitle(txt)) {
            title = txt;
          }
        }
      } catch (_) {}
    }
    let thumb = null;
    try {
      if (el.poster) thumb = resolveMetaAttrUrl(el.poster);
    } catch (_) {}
    let duration = 0;
    try {
      if (typeof el.duration === 'number' && isFinite(el.duration) && el.duration > 0) {
        duration = Math.round(el.duration);
      }
    } catch (_) {}
    if (title || thumb || duration > 0) {
      elementContextMap.set(url, { title: title || null, thumbnail: thumb || null, duration });
    }
  }

  function extractMediaUrls() {
    // If on Instagram, skip DOM media URL extraction entirely.
    // Instagram uses segmented MP4/DASH chunks and custom players,
    // which are handled exclusively by extractInstagramData() and inject.js.
    if (location.hostname.includes('instagram.com')) {
      return [];
    }

    const urls = [];

    // Find all video and audio elements
    const mediaElements = document.querySelectorAll('video, audio');
    for (const el of mediaElements) {
      if (el.src && !el.src.startsWith('blob:') && !el.src.startsWith('data:') && !isChunkUrl(el.src)) {
        urls.push(el.src);
        recordElementContext(el.src, el);
      }
      if (el.currentSrc && !el.currentSrc.startsWith('blob:') && !el.currentSrc.startsWith('data:') && !isChunkUrl(el.currentSrc)) {
        urls.push(el.currentSrc);
        recordElementContext(el.currentSrc, el);
      }
      for (const source of el.querySelectorAll('source')) {
        if (source.src && !source.src.startsWith('blob:') && !source.src.startsWith('data:') && !isChunkUrl(source.src)) {
          urls.push(source.src);
          recordElementContext(source.src, el);
        }
      }
      // Check common data attributes for source URLs (often used by custom players)
      const dataAttrs = ['data-src', 'data-video', 'data-mp4', 'data-stream', 'data-url', 'data-hls', 'data-hls-url', 'data-playlist', 'data-stream-src', 'data-file', 'data-media'];
      for (const attr of dataAttrs) {
        const val = el.getAttribute(attr);
        if (val && !val.startsWith('blob:') && !val.startsWith('data:') && !isChunkUrl(val)) {
          try {
            const resolved = new URL(val, document.baseURI).href;
            if (resolved.startsWith('http') && (MEDIA_REGEX.test(resolved) || /\.(m3u8|mpd)(\?|#|$)/i.test(resolved))) {
              urls.push(resolved);
              recordElementContext(resolved, el);
            }
          } catch (_) { }
        }
      }
    }

    // Check embed and object elements
    const embedsAndObjects = document.querySelectorAll('embed, object');
    for (const el of embedsAndObjects) {
      const src = el.src || el.getAttribute('data');
      if (src && !src.startsWith('blob:') && !src.startsWith('data:') && !isChunkUrl(src)) {
        try {
          const resolved = new URL(src, document.baseURI).href;
          if (resolved.startsWith('http') && (MEDIA_REGEX.test(resolved) || /\.(m3u8|mpd)(\?|#|$)/i.test(resolved))) urls.push(resolved);
        } catch (_) { }
      }
    }

    // Check anchor links pointing directly to media files
    const anchors = document.querySelectorAll('a');
    for (const a of anchors) {
      const href = a.href;
      if (href && MEDIA_REGEX.test(href) && !isChunkUrl(href)) {
        urls.push(href);
      }
    }

    // Check iframes for embedded players (same-origin only)
    try {
      const iframes = document.querySelectorAll('iframe');
      for (const iframe of iframes) {
        try {
          const iframeDoc = iframe.contentDocument;
          if (iframeDoc) {
            const iframeMedia = iframeDoc.querySelectorAll('video, audio');
            for (const el of iframeMedia) {
              if (el.src && !el.src.startsWith('blob:') && !isChunkUrl(el.src)) urls.push(el.src);
              if (el.currentSrc && !el.currentSrc.startsWith('blob:') && !isChunkUrl(el.currentSrc)) urls.push(el.currentSrc);
            }
          }
        } catch (e) { /* Cross-origin iframe */ }
      }
    } catch (e) { /* ignore */ }

    // NOTE: Do NOT regex-scrape unplayed .m3u8/.mpd URLs from <script> tags.
    // Frameworks (Next.js / RSC / catalog JSON) embed hundreds of unplayed lesson URLs
    // in <script> payloads; actual loaded/played streams are captured via webRequest,
    // inject.js (fetch/XHR/Hls.js/HTMLMediaElement), and Resource Timing below.

    // Scan Resource Timing API for manifests and media streams
    try {
      if (typeof performance !== 'undefined' && performance.getEntriesByType) {
        const entries = performance.getEntriesByType('resource');
        for (const entry of entries) {
          const name = entry.name;
          if (!name || typeof name !== 'string' || isChunkUrl(name)) continue;
          const nameLower = name.toLowerCase();
          if (/\.m3u8(\?|#|$)/i.test(name) || /\.mpd(\?|#|$)/i.test(name) || nameLower.includes('master.json') ||
              (name.includes('vimeocdn.com') && (name.includes('playlist.m3u8') || name.includes('/v2/playlist/av/') || name.includes('/avf/')))) {
            urls.push(name);
          } else if (MEDIA_REGEX.test(name) && !/\.(ts|m4s|m4f|cmfv|cmfa|cmft|m2ts|js|css|png|jpg|jpeg|gif|webp|woff|woff2|svg|ico)(\?|#|$)/i.test(name)) {
            urls.push(name);
          }
        }
      }
    } catch (_) {}

    return [...new Set(urls)];
  }

  function reportMedia() {
    reportPageMetadata();
    const meta = extractPageMetadata();
    const bestTitle = meta.title || document.title || '';

    // 1. Report regular direct URLs & manifests
    const urls = extractMediaUrls();
    const newUrls = urls.filter(u => !reportedUrls.has(u));

    if (newUrls.length > 0) {
      newUrls.forEach(u => reportedUrls.add(u));

      const m3u8Urls = newUrls.filter(u => !isChunkUrl(u) && /\.m3u8(\?|#|$)/i.test(u));
      const mpdUrls = newUrls.filter(u => !isChunkUrl(u) && /\.mpd(\?|#|$)/i.test(u));
      const directUrls = newUrls.filter(u => !isChunkUrl(u) && !/\.(m3u8|mpd)(\?|#|$)/i.test(u));

      for (const u of m3u8Urls) {
        try {
          chrome.runtime.sendMessage({
            type: 'MANIFEST_DETECTED',
            url: u,
            manifestType: 'hls',
            pageUrl: location.href,
            title: bestTitle || 'HLS Video',
            thumbnail: meta.thumbnail || null
          }).catch(() => {});
        } catch (_) { }
      }

      for (const u of mpdUrls) {
        try {
          chrome.runtime.sendMessage({
            type: 'MANIFEST_DETECTED',
            url: u,
            manifestType: 'dash',
            pageUrl: location.href,
            title: bestTitle || 'DASH Video',
            thumbnail: meta.thumbnail || null
          }).catch(() => {});
        } catch (_) { }
      }

      if (directUrls.length > 0) {
        const urlMeta = {};
        for (const u of directUrls) {
          if (elementContextMap.has(u)) {
            urlMeta[u] = elementContextMap.get(u);
          }
        }
        try {
          chrome.runtime.sendMessage({
            type: 'DOM_MEDIA',
            urls: directUrls,
            urlMeta,
            title: bestTitle || null,
            thumbnail: meta.thumbnail || null
          }).catch(() => {});
        } catch (e) { /* Extension context invalidated */ }
      }
    }

    // 2. Report embed platforms (YouTube, Vimeo, Dailymotion)
    const embeds = extractEmbeds();
    const newEmbeds = embeds.filter(emb => !reportedEmbedIds.has(emb.type + '-' + emb.id));

    if (newEmbeds.length > 0) {
      newEmbeds.forEach(emb => reportedEmbedIds.add(emb.type + '-' + emb.id));
      try {
        chrome.runtime.sendMessage({ type: 'DOM_EMBED', embeds: newEmbeds }).catch(() => {});
      } catch (e) { /* Extension context invalidated */ }
    }
  }

  // ─── Stream & Platform Detection ──────────────────────────────────
  let ytDataReported = false;
  let lastReportedVideoId = null;
  let lastReportedJsUrl = null;
  let lastReportedFormatCount = 0;
  let lastReportedCaptionsCount = -1;

  // Listen for messages from the MAIN execution world (inject.js)
  window.addEventListener('message', (event) => {
    if (event.source !== window) return;
    if (event.data && event.data.type === 'MS_MANIFEST_DETECTED') {
      const { url, content, manifestType } = event.data;
      if (!url) return;
      const meta = extractPageMetadata();
      try {
        chrome.runtime.sendMessage({
          type: 'MANIFEST_DETECTED',
          url,
          content: content || null,
          manifestType: manifestType || 'hls',
          pageUrl: location.href,
          title: meta.title || document.title || '',
          thumbnail: meta.thumbnail || null
        }).catch(() => {});
      } catch (e) { /* Extension context invalidated */ }
    }
    if (event.data && event.data.type === 'MS_YT_RESPONSE') {
      processYouTubePlayerResponse(event.data.data, event.data.jsUrl, event.data.visitorData || null, event.data.poToken || null);
    }
    if (event.data && event.data.type === 'MS_YT_POTOKEN' && event.data.poToken) {
      try {
        chrome.runtime.sendMessage({
          type: 'YOUTUBE_POTOKEN',
          poToken: event.data.poToken,
          videoId: event.data.videoId || getActiveYouTubePageVideoId() || null
        }).catch(() => {});
      } catch (e) {}
    }
    if (event.data && event.data.type === 'MS_GOOGLEVIDEO_URL') {
      try {
        chrome.runtime.sendMessage({
          type: 'SNIFFED_GOOGLEVIDEO_URL',
          url: event.data.url
        }).catch(() => {});
      } catch (e) { /* Extension context invalidated */ }
    }
    if (event.data && event.data.type === 'MS_VIMEO_RESPONSE') {
      processVimeoPlayerResponse(event.data.data);
    }
    if (event.data && event.data.type === 'MS_INSTAGRAM_RESPONSE') {
      processInstagramResponse(event.data.data);
    }
  });

  function injectPlayerResponseScraper() {
    if (!location.hostname.includes('youtube.com')) return;
    if (ytDataReported) return;

    // Request player response from MAIN-world inject.js without violating CSP or Trusted Types
    window.postMessage({ type: 'MS_REQUEST_YT_DATA' }, '*');
  }

  function processYouTubePlayerResponse(data, mainWorldJsUrl, visitorData = null, poToken = null) {
    if (!data) return;
    if (data.adPlacement || data.playerAds || data.adSlots) return;
    
    const streamingData = data.streamingData || {};
    const videoDetails = data.videoDetails;
    if (!videoDetails || (!data.streamingData && !videoDetails.videoId)) return;
    
    const videoId = videoDetails.videoId;
    if (!videoId) return;

    if (location.hostname.includes('youtube.com')) {
      let pageVideoId = null;
      try {
        pageVideoId = new URLSearchParams(location.search).get('v')
          || location.pathname.match(/\/(?:shorts|live)\/([a-zA-Z0-9_-]+)/)?.[1];
      } catch (_) {}
      if (pageVideoId && videoId !== pageVideoId) return;
    }

    const adaptiveFormats = [];
    if (streamingData.adaptiveFormats) {
      for (const fmt of streamingData.adaptiveFormats) {
        adaptiveFormats.push({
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
          contentLength: parseInt(fmt.contentLength) || 0,
          url: fmt.url || '',
          signatureCipher: fmt.signatureCipher || fmt.cipher || '',
          audioTrack: fmt.audioTrack || null,
        });
      }
    }

    const formats = [];
    if (streamingData.formats) {
      for (const fmt of streamingData.formats) {
        formats.push({
          itag: fmt.itag,
          mimeType: fmt.mimeType || '',
          qualityLabel: fmt.qualityLabel || '',
          bitrate: fmt.bitrate || 0,
          width: fmt.width || 0,
          height: fmt.height || 0,
          contentLength: parseInt(fmt.contentLength) || 0,
          url: fmt.url || '',
          signatureCipher: fmt.signatureCipher || fmt.cipher || '',
          audioTrack: fmt.audioTrack || null,
        });
      }
    }

    // Extract the player JS URL dynamically from loaded scripts or main world parameter
    const allScripts = Array.from(document.querySelectorAll('script'));
    let jsUrl = mainWorldJsUrl || null;
    if (!jsUrl) {
      for (const s of allScripts) {
        const src = s.src || '';
        if (src.includes('/base.js') || src.includes('/player_ias') || src.includes('/s/player/')) {
          jsUrl = src;
          break;
        }
      }
    }
    if (!jsUrl) {
      for (const s of allScripts) {
        const textContent = s.textContent || '';
        const m = textContent.match(/"jsUrl"\s*:\s*"([^"]+)"/)
          || textContent.match(/"js"\s*:\s*"([^"]+)"/)
          || textContent.match(/ytplayer\.config\s*=\s*[\s\S]+?"js"\s*:\s*"([^"]+)"/)
          || textContent.match(/\/s\/player\/[a-zA-Z0-9_-]+\/player_ias\.vflset\/[a-zA-Z0-9_/-]+\/base\.js/);
        if (m) {
          jsUrl = m[1] || m[0];
          if (jsUrl.startsWith('//')) jsUrl = 'https:' + jsUrl;
          else if (jsUrl.startsWith('/')) jsUrl = 'https://www.youtube.com' + jsUrl;
          break;
        }
      }
    }

    const rawCaptions = data.captions?.playerCaptionsTracklistRenderer?.captionTracks || [];
    const subtitles = rawCaptions
      .filter(c => c && c.baseUrl)
      .map(c => {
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
      })
      .sort((a, b) => (a.isAuto ? 1 : 0) - (b.isAuto ? 1 : 0));

    const formatCount = adaptiveFormats.length + formats.length;
    const captionsCount = subtitles.length;

    // Check if we already reported this identical video & state to avoid spamming the background registry
    if (
      lastReportedVideoId === videoId &&
      lastReportedJsUrl === jsUrl &&
      lastReportedFormatCount === formatCount &&
      lastReportedCaptionsCount === captionsCount &&
      formatCount > 0
    ) {
      return;
    }

    lastReportedVideoId = videoId;
    lastReportedJsUrl = jsUrl;
    lastReportedFormatCount = formatCount;
    lastReportedCaptionsCount = captionsCount;
    ytDataReported = true;

    const info = {
      title: videoDetails.title || '',
      author: videoDetails.author || '',
      videoId: videoId,
      lengthSeconds: parseInt(videoDetails.lengthSeconds) || 0,
      thumbnail: videoDetails.thumbnail?.thumbnails?.[videoDetails.thumbnail.thumbnails.length - 1]?.url || '',
      isLive: videoDetails.isLiveContent || false,
    };

    const serverAbrStreamingUrl = streamingData.serverAbrStreamingUrl || '';
    const videoPlaybackUstreamerConfig = data.playerConfig?.mediaCommonConfig?.mediaUstreamerRequestConfig?.videoPlaybackUstreamerConfig || '';

    try {
      chrome.runtime.sendMessage({
        type: 'YOUTUBE_DATA',
        pageUrl: location.href,
        videoInfo: info,
        adaptiveFormats: adaptiveFormats,
        formats: formats,
        subtitles: subtitles,
        jsUrl: jsUrl,
        visitorData: visitorData,
        poToken: poToken,
        serverAbrStreamingUrl: serverAbrStreamingUrl,
        videoPlaybackUstreamerConfig: videoPlaybackUstreamerConfig,
        hasAdaptiveFormats: adaptiveFormats.length > 0,
      }).catch(() => {});
    } catch (e) { /* message send failed */ }
  }

  function getActiveYouTubePageVideoId() {
    try {
      return new URLSearchParams(location.search).get('v')
        || location.pathname.match(/\/(?:shorts|live)\/([a-zA-Z0-9_-]+)/)?.[1]
        || null;
    } catch (_) {
      return null;
    }
  }

  function extractYouTubeData() {
    if (!location.hostname.includes('youtube.com')) return;
    const curPageVid = getActiveYouTubePageVideoId();
    if (ytDataReported && curPageVid && lastReportedVideoId === curPageVid) return;

    // 1. Try dynamic main-world injection scraper (highest reliability)
    window.postMessage({ type: 'MS_REQUEST_YT_DATA' }, '*');

    // 2. Fallback: Parse static script tags (if injection failed or not executed yet)
    try {
      const scripts = document.querySelectorAll('script');
      for (const script of scripts) {
        const text = script.textContent;
        if (!text) continue;

        const startMarker = 'ytInitialPlayerResponse';
        const idx = text.indexOf(startMarker);
        if (idx === -1) continue;
        const eqIdx = text.indexOf('{', idx);
        if (eqIdx === -1) continue;
        let depth = 0, end = eqIdx;
        for (let i = eqIdx; i < text.length; i++) {
          if (text[i] === '{') depth++;
          else if (text[i] === '}') { depth--; if (depth === 0) { end = i + 1; break; } }
        }
        try {
          const data = JSON.parse(text.substring(eqIdx, end));
          processYouTubePlayerResponse(data);
        } catch (e) { /* JSON parse failed */ }
        break;
      }
    } catch (e) { /* ignore */ }
  }

  // ─── Vimeo Detection ────────────────────────────────────────────────
  const reportedVimeoIds = new Set();

  function injectVimeoScraper() {
    
    window.postMessage({ type: 'MS_REQUEST_VIMEO_DATA' }, '*');
  }

  function processVimeoPlayerResponse(config) {
    if (!config) return;
    const video = config.video || {};
    const files = config.request?.files || video.files || {};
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

    const vimeoId = String(video.id || '');
    if (reportedVimeoIds.has(vimeoId)) return;
    reportedVimeoIds.add(vimeoId);
    const title = video.title || document.title || 'Vimeo Video';
    const duration = parseInt(video.duration) || 0;
    const thumbs = video.thumbs || {};
    const thumbnail = thumbs['1280'] || thumbs['960'] || thumbs['640'] || thumbs['base'] || `https://vumbnail.com/${vimeoId}.jpg`;

    try {
      chrome.runtime.sendMessage({
        type: 'VIMEO_DATA',
        vimeoId,
        title,
        duration,
        thumbnail,
        masterHlsUrl,
        progressive,
        pageUrl: location.href
      }).catch(() => {});
    } catch (e) { /* message send failed */ }
  }

  function extractVimeoData() {
    

    injectVimeoScraper();

    try {
      const scripts = document.querySelectorAll('script');
      for (const script of scripts) {
        const text = script.textContent;
        if (!text) continue;

        let cfg = null;
        const match = text.match(/window\.playerConfig\s*=\s*(\{[\s\S]+?\});\s*(?:var\s|window|<)/)
          || text.match(/var\s+config\s*=\s*(\{[\s\S]+?\});/)
          || text.match(/vimeo\.config\s*=\s*(\{[\s\S]+?\});/);
        if (match) {
          try { cfg = JSON.parse(match[1]); } catch (e) { }
        }
        if (!cfg && text.includes('"files"') && (text.includes('"hls"') || text.includes('"progressive"'))) {
          const mFiles = text.match(/(\{[\s\S]*?"files"\s*:\s*\{[\s\S]*?\}\s*[\s\S]*?\})/);
          if (mFiles) {
            try {
              const parsed = JSON.parse(mFiles[1]);
              if (parsed.request?.files || parsed.files) cfg = parsed;
            } catch (e) { }
          }
        }
        if (cfg) {
          processVimeoPlayerResponse(cfg);
          break;
        }
      }
    } catch (e) { /* ignore */ }
  }

  // ─── Instagram Detection ────────────────────────────────────────────
  const reportedInstagramMedia = new Map(); // key -> { height, formatCount }

  function processInstagramResponse(items) {
    if (!items || !Array.isArray(items) || items.length === 0) return;
    const newItems = items.filter(item => {
      const key = item.shortcode || item.id;
      if (!key) return true;
      const bestH = item.videoVersions?.[0]?.height || 0;
      const fmtCount = item.videoVersions?.length || 0;
      const prev = reportedInstagramMedia.get(key);
      if (prev && prev.height >= bestH && prev.formatCount >= fmtCount) {
        return false;
      }
      reportedInstagramMedia.set(key, { height: bestH, formatCount: fmtCount });
      return true;
    });

    if (newItems.length > 0) {
      try {
        chrome.runtime.sendMessage({
          type: 'INSTAGRAM_DATA',
          items: newItems,
          pageUrl: location.href,
          pageTitle: document.title || ''
        }).catch(() => {});
      } catch (e) { /* Extension context invalidated */ }
    }
  }

  function extractInstagramData() {
    if (!location.hostname.includes('instagram.com')) return;

    // 1. Check current URL for reel or post shortcode
    const match = location.pathname.match(/\/(?:reel|reels|p)\/([a-zA-Z0-9_-]+)/);
    const shortcode = match ? match[1] : null;

    // Trigger inject.js scan with shortcode
    try {
      window.postMessage({ type: 'MS_TRIGGER_INJECT_SCAN', shortcode }, '*');
    } catch (_) {}

    // 2. Scan direct video tags on Instagram page ONLY if metadata is loaded and dimensions > 0
    try {
      const videoElements = document.querySelectorAll('video');
      const items = [];
      for (const v of videoElements) {
        if (v.readyState < 1) {
          v.addEventListener('loadedmetadata', () => {
            setTimeout(extractInstagramData, 200);
          }, { once: true });
          continue;
        }

        // Never extract stubs with 0x0 resolution
        if (!v.videoHeight || v.videoHeight === 0 || !v.videoWidth || v.videoWidth === 0) {
          continue;
        }

        let src = v.src || v.currentSrc;
        if (src && !src.startsWith('blob:') && !src.startsWith('data:')) {
          // Clean bytestart & byteend
          src = src.replace(/([?&])(?:bytestart|byteend)=[^&#]*/g, '').replace(/\?&/, '?').replace(/[?&]$/, '');
          items.push({
            id: shortcode || String(Date.now()),
            shortcode,
            username: '',
            caption: document.title || '',
            duration: v.duration || 0,
            thumbnail: v.poster || null,
            videoVersions: [{
              url: src,
              width: v.videoWidth,
              height: v.videoHeight,
              label: `${v.videoHeight}p`
            }],
            dashManifest: null,
            pageUrl: shortcode ? `https://www.instagram.com/reel/${shortcode}/` : location.href
          });
        }
      }
      if (items.length > 0) {
        processInstagramResponse(items);
      }
    } catch (_) {}
  }

  // ─── Thumbnail & Page Metadata Extraction (VDH-grade) ─────────────
  let lastMetaSignature = '';

  function resolveMetaAttrUrl(val) {
    if (!val || typeof val !== 'string') return null;
    const trimmed = val.trim();
    if (!trimmed) return null;
    try {
      return new URL(trimmed, document.baseURI).href;
    } catch (_) {
      return trimmed.startsWith('http') ? trimmed : null;
    }
  }

  function extractThumbnail() {
    // 1. Player/video explicit preview & poster
    const vpPreview = document.querySelector('#vp-preview[data-thumb]');
    if (vpPreview?.getAttribute('data-thumb')) {
      const u = resolveMetaAttrUrl(vpPreview.getAttribute('data-thumb'));
      if (u) return u;
    }

    const videoPoster = document.querySelector('video[poster]');
    if (videoPoster?.poster) {
      const u = resolveMetaAttrUrl(videoPoster.poster);
      if (u) return u;
    }

    // 2. OpenGraph / Twitter / generic *:image meta tags
    const ogImage = document.querySelector('meta[property="og:image"], meta[name="og:image"]');
    if (ogImage?.content) {
      const u = resolveMetaAttrUrl(ogImage.content);
      if (u) return u;
    }

    const twImage = document.querySelector('meta[name="twitter:image"], meta[property="twitter:image"]');
    if (twImage?.content) {
      const u = resolveMetaAttrUrl(twImage.content);
      if (u) return u;
    }

    for (const meta of document.querySelectorAll('meta[name*=":image" i], meta[property*=":image" i]')) {
      const u = resolveMetaAttrUrl(meta.content);
      if (u) return u;
    }

    // 3. Link rel image_src / thumbnail / preload image
    for (const link of document.querySelectorAll('link[rel="image_src"], link[rel="thumbnail"], link[as="image"]')) {
      const u = resolveMetaAttrUrl(link.getAttribute('href'));
      if (u) return u;
    }

    // 4. Schema.org thumbnailUrl
    const schema = document.querySelector('script[type="application/ld+json"]');
    if (schema) {
      try {
        const json = JSON.parse(schema.textContent);
        if (json.thumbnailUrl) return Array.isArray(json.thumbnailUrl) ? json.thumbnailUrl[0] : json.thumbnailUrl;
        if (json.image?.url) return json.image.url;
      } catch (e) { /* ignore */ }
    }

    return null;
  }

  function isBoilerplatePageTitle(t) {
    if (!t || typeof t !== 'string') return true;
    const s = t.trim().toLowerCase();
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
      s === 'loading';
  }

  function extractPageMetadata() {
    let title = '';
    const titleSelectors = [
      'meta[property="og:title"]',
      'meta[name="og:title"]',
      'meta[name="twitter:title"]',
      'meta[property="twitter:title"]',
      'meta[name*=":title" i]',
      'meta[property*=":title" i]'
    ];
    for (const sel of titleSelectors) {
      const el = document.querySelector(sel);
      const val = el?.content?.trim();
      if (val && !isBoilerplatePageTitle(val)) {
        title = val;
        break;
      }
    }
    if (!title && document.title && !isBoilerplatePageTitle(document.title)) {
      title = document.title.trim();
    }
    // If <title>/meta is boilerplate (e.g. "Create Next App"), extract visible player/article heading
    if (!title) {
      const playerVideo = document.querySelector('video');
      const scope = playerVideo?.closest('main, article, section, [class*="player" i], [class*="video" i], div') || document;
      const heading = scope.querySelector('h1, h2, [class*="video-title" i], [class*="lesson-title" i]')
        || document.querySelector('main h1, main h2, h1, h2');
      const hTxt = heading?.textContent?.replace(/\s+/g, ' ').trim();
      if (hTxt && hTxt.length >= 3 && hTxt.length <= 120 && !isBoilerplatePageTitle(hTxt)) {
        title = hTxt;
      }
    }

    let hasEmeMediaKeys = false;
    let videoDuration = 0;
    try {
      const mediaEls = Array.from(document.querySelectorAll('video, audio'));
      hasEmeMediaKeys = mediaEls.some(el => Boolean(el.mediaKeys));
      for (const el of mediaEls) {
        if (typeof el.duration === 'number' && isFinite(el.duration) && el.duration > 0) {
          videoDuration = Math.max(videoDuration, Math.round(el.duration));
        }
      }
    } catch (_) {}

    return {
      title,
      rawTitle: (document.title || '').trim(),
      thumbnail: extractThumbnail(),
      hasEmeMediaKeys,
      duration: videoDuration,
      pageUrl: location.href
    };
  }

  function reportPageMetadata(force = false) {
    try {
      const meta = extractPageMetadata();
      const sig = `${meta.pageUrl}|${meta.title}|${meta.rawTitle}|${meta.thumbnail || ''}|${meta.hasEmeMediaKeys}|${meta.duration}`;
      if (!force && sig === lastMetaSignature) return;
      lastMetaSignature = sig;
      chrome.runtime.sendMessage({
        type: 'PAGE_METADATA',
        ...meta
      }).catch(() => {});
    } catch (_) {}
  }

  // ─── Message Listener ──────────────────────────────────────────────
  if (typeof chrome !== 'undefined' && chrome.runtime?.onMessage) {
    chrome.runtime.onMessage.addListener((message, sender, sendResponse) => {
      if (message.type === 'SCAN_MEDIA_NOW' || message.type === 'MS_RESCAN_NOW') {
        lastMetaSignature = '';
        fullRescan();
        sendResponse({ status: 'scanned' });
        return true;
      }
      if (message.type === 'EXTRACT_THUMBNAIL') {
        const meta = extractPageMetadata();
        sendResponse({ thumbnail: meta.thumbnail, title: meta.title, hasEmeMediaKeys: meta.hasEmeMediaKeys });
        return true;
      }

      // ─── In-Tab YouTube CDN Fetch Proxy ───────────────────────────
      // Fetches googlevideo.com URLs from INSIDE the YouTube tab so the
      // browser sends Origin: https://www.youtube.com instead of
      // chrome-extension://<id>, bypassing the CDN 403 restriction.
      // Encodes binary chunks as base64 because chrome.tabs.sendMessage uses JSON.
      if (message.type === 'YT_FETCH_CHUNK' && message.url) {
        const isYouTube = location.hostname.includes('youtube.com') || location.hostname.includes('youtu.be');
        if (!isYouTube) {
          sendResponse({ ok: false, error: 'Not on YouTube tab' });
          return true;
        }
        (async () => {
          const toBase64 = (arrayBuffer) => {
            const bytes = new Uint8Array(arrayBuffer);
            const CHUNK = 0x8000;
            const parts = [];
            for (let i = 0; i < bytes.length; i += CHUNK) {
              parts.push(String.fromCharCode.apply(null, bytes.subarray(i, i + CHUNK)));
            }
            return btoa(parts.join(''));
          };

          const doTabFetch = async (targetUrl, rangeHeader) => {
            const fetchOpts = { mode: 'cors', credentials: 'include' };
            if (rangeHeader) {
              fetchOpts.headers = { 'Range': rangeHeader };
            }
            try {
              return await fetch(targetUrl, fetchOpts);
            } catch (corsErr) {
              fetchOpts.credentials = 'omit';
              return await fetch(targetUrl, fetchOpts);
            }
          };

          try {
            let targetUrl = message.url;
            let resp = await doTabFetch(targetUrl, message.range || '');

            // Handle YouTube alr=yes redirect body if returned
            if (resp.ok) {
              const cLen = parseInt(resp.headers.get('content-length') || '0', 10);
              const cType = (resp.headers.get('content-type') || '').toLowerCase();
              if (cLen > 0 && cLen < 4096 && (cType.includes('text/') || targetUrl.includes('alr=yes'))) {
                const cloneBuf = await resp.arrayBuffer();
                const maybeText = new TextDecoder().decode(cloneBuf).trim();
                if (/^https:\/\/[^\s]+googlevideo\.com\//.test(maybeText)) {
                  targetUrl = maybeText;
                  resp = await doTabFetch(targetUrl, message.range || '');
                } else {
                  sendResponse({
                    ok: true,
                    status: resp.status,
                    b64: toBase64(cloneBuf),
                    contentRange: resp.headers.get('content-range') || '',
                    contentType: cType || 'video/mp4',
                    contentLength: cLen || cloneBuf.byteLength,
                    resolvedUrl: targetUrl
                  });
                  return;
                }
              }
            }

            if (!resp.ok) {
              sendResponse({ ok: false, status: resp.status, error: `HTTP ${resp.status}` });
              return;
            }

            const buffer = await resp.arrayBuffer();
            sendResponse({
              ok: true,
              status: resp.status,
              b64: toBase64(buffer),
              contentRange: resp.headers.get('content-range') || '',
              contentType: resp.headers.get('content-type') || 'video/mp4',
              contentLength: parseInt(resp.headers.get('content-length') || '0', 10) || buffer.byteLength,
              resolvedUrl: targetUrl
            });
          } catch (err) {
            sendResponse({ ok: false, error: err.message });
          }
        })();
        return true; // keep async channel open
      }
    });
  }

  // ─── Init ──────────────────────────────────────────────────────────
  function fullRescan() {
    reportedUrls.clear();
    reportedEmbedIds.clear();
    reportedInstagramMedia.clear();
    ytDataReported = false;
    reportedVimeoIds.clear();
    lastReportedVideoId = null;
    lastReportedJsUrl = null;
    lastReportedFormatCount = 0;
    lastReportedCaptionsCount = -1;
    try {
      window.postMessage({ type: 'MS_TRIGGER_INJECT_SCAN' }, '*');
    } catch (_) {}
    reportMedia();
    extractYouTubeData();
    extractVimeoData();
    extractInstagramData();
  }

  // Expose for re-injection
  window.__mediaSniffRescan = fullRescan;

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', () => {
      setTimeout(reportMedia, 500);
      setTimeout(extractInstagramData, 1000);
      setTimeout(extractYouTubeData, 1500);
      setTimeout(extractVimeoData, 1500);
    });
  } else {
    setTimeout(reportMedia, 500);
    setTimeout(extractInstagramData, 1000);
    setTimeout(extractYouTubeData, 1500);
    setTimeout(extractVimeoData, 1500);
  }

  // Watch for dynamically added media elements
  const observer = new MutationObserver((mutations) => {
    let hasMedia = false;
    for (const mutation of mutations) {
      for (const node of mutation.addedNodes) {
        if (node.nodeType === Node.ELEMENT_NODE) {
          if (node.tagName === 'VIDEO' || node.tagName === 'AUDIO' ||
            node.tagName === 'SOURCE' || node.querySelector?.('video, audio')) {
            hasMedia = true;
            break;
          }
        }
      }
      if (hasMedia) break;
    }
    if (hasMedia) setTimeout(reportMedia, 300);
  });

  observer.observe(document.documentElement, { childList: true, subtree: true });

  // Periodic re-scan for SPAs
  setInterval(reportMedia, 5000);

  // Re-check YouTube/Vimeo data on SPA navigation
  let lastUrl = location.href;
  setInterval(() => {
    if (location.href !== lastUrl) {
      lastUrl = location.href;
      ytDataReported = false;
      reportedVimeoIds.clear();
      reportedInstagramMedia.clear();
      lastReportedVideoId = null;
      lastReportedJsUrl = null;
      lastReportedFormatCount = 0;
      lastReportedCaptionsCount = -1;
      try { window.postMessage({ type: 'MS_TRIGGER_INJECT_SCAN' }, '*'); } catch (_) {}
      setTimeout(extractInstagramData, 1200);
      setTimeout(extractYouTubeData, 400);
      setTimeout(extractYouTubeData, 1500);
      setTimeout(extractVimeoData, 2000);
    }
  }, 1000);

  for (const ytEvt of ['yt-navigate-start', 'yt-page-data-updated', 'yt-navigate-finish', 'popstate']) {
    const target = ytEvt === 'popstate' ? window : document;
    target.addEventListener(ytEvt, () => {
      lastUrl = location.href;
      ytDataReported = false;
      lastReportedVideoId = null;
      lastReportedJsUrl = null;
      lastReportedFormatCount = 0;
      lastReportedCaptionsCount = -1;
      try { window.postMessage({ type: 'MS_TRIGGER_INJECT_SCAN' }, '*'); } catch (_) {}
      setTimeout(extractYouTubeData, 200);
      setTimeout(extractYouTubeData, 1000);
    });
  }
})();