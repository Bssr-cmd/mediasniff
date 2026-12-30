/**
 * MediaSniff — Universal Main World Inject Script
 * Runs natively inside the MAIN execution world across all pages and iframes.
 * Bypasses strict page CSP policies and hooks fetch, XMLHttpRequest, Hls.js,
 * and HTMLMediaElement to intercept HLS (.m3u8), DASH (.mpd), and player configurations.
 */
(function () {
  'use strict';

  // Guard against multiple executions in same frame
  if (window.__mediaSniffInjectLoaded) return;
  window.__mediaSniffInjectLoaded = true;

  // ─── Universal Manifest Reporter ────────────────────────────────────
  const reportedManifests = new Map(); // url -> boolean (hasContent)

  function isSegmentOrChunkUrl(u) {
    if (!u || typeof u !== 'string') return false;
    if (/\.(ts|m4s|m4f|cmfv|cmfa|cmft|m2ts)(\?|#|$)/i.test(u)) return true;
    if (/\/(?:seg-\d+|segment\d+|chunk-)/i.test(u)) return true;
    if (/[?&](?:bytestart|byteend|sq)=/i.test(u)) return true;
    return false;
  }

  function isManifestPathUrl(u, ext) {
    if (!u || typeof u !== 'string' || isSegmentOrChunkUrl(u)) return false;
    return ext === 'm3u8' ? /\.m3u8(\?|#|$)/i.test(u) : /\.mpd(\?|#|$)/i.test(u);
  }

  function reportManifest(url, content, manifestType) {
    if (!url || typeof url !== 'string') return;
    try {
      url = new URL(url, document.baseURI).href;
    } catch (_) {}

    const trimmed = typeof content === 'string' ? content.trim() : '';
    const hasManifestBody =
      trimmed.startsWith('#EXTM3U') ||
      (trimmed.includes('<MPD') && trimmed.includes('</MPD>')) ||
      (trimmed.startsWith('{') && trimmed.includes('"video"'));
    if (!hasManifestBody && isSegmentOrChunkUrl(url)) return;

    const alreadyHasContent = reportedManifests.get(url);
    if (alreadyHasContent && !content) return;
    if (content) {
      reportedManifests.set(url, true);
    } else if (!reportedManifests.has(url)) {
      reportedManifests.set(url, false);
    } else {
      return;
    }

    window.postMessage({
      type: 'MS_MANIFEST_DETECTED',
      url,
      content: content || null,
      manifestType: manifestType || 'hls'
    }, '*');
  }

  // ─── Google Video URL & Passive PO Token Sniffer ──────────────────────
  const reportedGoogleVideo = new Set();
  function extractPoTokenFromVideoPlaybackUrl(rawUrl) {
    try {
      const u = new URL(rawUrl, location.href);
      const pot = u.searchParams.get('pot');
      if (pot && pot.length >= 20 && pot !== window._lastYtPoToken) {
        window._lastYtPoToken = pot;
        let docid = u.searchParams.get('docid');
        if (!docid) {
          docid = new URLSearchParams(location.search).get('v')
            || location.pathname.match(/\/(?:shorts|live)\/([a-zA-Z0-9_-]+)/)?.[1]
            || null;
        }
        window.postMessage({
          type: 'MS_YT_POTOKEN',
          poToken: pot,
          videoId: docid || null
        }, '*');
      }
    } catch (_) {}
  }

  function checkGoogleVideoUrl(url) {
    if (!url || typeof url !== 'string' || !url.includes('googlevideo.com/videoplayback')) return;
    extractPoTokenFromVideoPlaybackUrl(url);
    if (reportedGoogleVideo.has(url)) return;
    reportedGoogleVideo.add(url);
    try {
      window.postMessage({ type: 'MS_GOOGLEVIDEO_URL', url }, '*');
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
        if (isManifestPathUrl(name, 'm3u8')) {
          reportManifest(name, null, 'hls');
        } else if (isManifestPathUrl(name, 'mpd')) {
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
  const _ytPlayerCache = new Map(); // videoId -> { data, jsUrl, visitorData, poToken, score }
  const _watchFallbackInflight = new Map(); // videoId -> Promise
  const _watchFallbackAttempted = new Set(); // videoIds already fetched via watch HTML fallback

  function getActiveYtPageVideoId() {
    try {
      return new URLSearchParams(location.search).get('v')
        || location.pathname.match(/\/(?:shorts|live)\/([a-zA-Z0-9_-]+)/)?.[1]
        || null;
    } catch (_) {
      return null;
    }
  }

  function getYtCfgMeta() {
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
    const poToken = window._lastYtPoToken
      || (window.ytcfg && typeof window.ytcfg.get === 'function' && window.ytcfg.get('PO_TOKEN'))
      || window.ytcfg?.data_?.PO_TOKEN
      || null;
    return { jsUrl, visitorData, poToken };
  }

  function scorePlayerResponse(r) {
    if (!r || typeof r !== 'object') return 0;
    const fmtScore = ((r.streamingData?.adaptiveFormats?.length || 0) * 10) + (r.streamingData?.formats?.length || 0);
    const hasCaptions = (r.captions?.playerCaptionsTracklistRenderer?.captionTracks?.length || 0) > 0;
    return fmtScore + (hasCaptions ? 500 : 0);
  }

  function extractYtPlayerObjects(parsed) {
    const found = [];
    if (!parsed) return found;
    if (Array.isArray(parsed)) {
      for (const item of parsed) found.push(...extractYtPlayerObjects(item));
      return found;
    }
    if (typeof parsed === 'object') {
      if (parsed.playerResponse && typeof parsed.playerResponse === 'object') {
        found.push(parsed.playerResponse);
      } else if (parsed.streamingData && parsed.videoDetails?.videoId) {
        found.push(parsed);
      }
    }
    return found;
  }

  function handleYouTubeApiText(rawText, harvestedPoToken = null) {
    if (!rawText || typeof rawText !== 'string') return;
    const clean = rawText.replace(/^\)\]\}'\s*/, '').trim();
    if (!clean) return;
    const objects = [];
    try {
      objects.push(...extractYtPlayerObjects(JSON.parse(clean)));
    } catch (_) {
      // Streaming get_watch can return newline-delimited or chunked JSON objects
      for (const line of clean.split(/\r?\n/)) {
        const t = line.trim();
        if (!t || (t[0] !== '{' && t[0] !== '[')) continue;
        try {
          objects.push(...extractYtPlayerObjects(JSON.parse(t)));
        } catch (_) {}
      }
    }
    const meta = getYtCfgMeta();
    const pageVideoId = getActiveYtPageVideoId();
    for (const data of objects) {
      const entry = cacheYtPlayerResponse(data, {
        jsUrl: meta.jsUrl,
        visitorData: meta.visitorData,
        poToken: harvestedPoToken || meta.poToken || null,
      });
      const vid = data?.videoDetails?.videoId;
      if (entry && (!pageVideoId || vid === pageVideoId)) {
        emitYtEntry(entry);
      }
    }
  }

  function emitYtEntry(entry, force = false) {
    const response = entry?.data;
    if (!response) return false;
    const videoId = response.videoDetails?.videoId;
    if (!videoId) return false;
    const fmtCount = (response.streamingData?.adaptiveFormats?.length || 0) + (response.streamingData?.formats?.length || 0);
    const subCount = response.captions?.playerCaptionsTracklistRenderer?.captionTracks?.length || 0;
    const sigKey = `${videoId}:${fmtCount}:${subCount}`;
    if (!force && window._lastSentYtVideoId === videoId && window._lastSentYtSig === sigKey) {
      return Boolean(response.streamingData);
    }
    window._lastSentYtVideoId = videoId;
    window._lastSentYtSig = sigKey;
    window.postMessage({
      type: 'MS_YT_RESPONSE',
      data: response,
      jsUrl: entry.jsUrl,
      visitorData: entry.visitorData,
      poToken: entry.poToken
    }, '*');
    return Boolean(response.streamingData);
  }

  function cacheYtPlayerResponse(response, extra = {}) {
    try {
      if (!response || typeof response !== 'object') return null;
      if (response.adPlacement || response.playerAds || response.adSlots) return null;
      const vid = response.videoDetails?.videoId;
      if (!vid || (!response.streamingData && !vid)) return null;
      const meta = getYtCfgMeta();
      const score = scorePlayerResponse(response);
      const hasCaptions = (response.captions?.playerCaptionsTracklistRenderer?.captionTracks?.length || 0) > 0;
      const hasAdaptive = (response.streamingData?.adaptiveFormats?.length || 0) > 0;
      const prev = _ytPlayerCache.get(vid);
      if (prev && prev.score > score) {
        return prev;
      }
      const entry = {
        data: response,
        jsUrl: extra.jsUrl || meta.jsUrl,
        visitorData: extra.visitorData || meta.visitorData,
        poToken: extra.poToken || meta.poToken,
        score,
        hasCaptions,
        hasAdaptive,
      };
      if (_ytPlayerCache.has(vid)) _ytPlayerCache.delete(vid);
      _ytPlayerCache.set(vid, entry);
      if (_ytPlayerCache.size > 12) {
        _ytPlayerCache.delete(_ytPlayerCache.keys().next().value);
      }
      return entry;
    } catch (_) {
      return null;
    }
  }

  function extractJsonBlock(text, marker) {
    let from = 0;
    while (true) {
      const idx = text.indexOf(marker, from);
      if (idx === -1) return null;
      const after = text.slice(idx + marker.length, idx + marker.length + 12);
      if (!/^\s*=/.test(after)) { from = idx + marker.length; continue; }
      const eqIdx = text.indexOf('{', idx);
      if (eqIdx === -1) return null;
      let depth = 0;
      let inStr = false;
      let esc = false;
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

  async function fetchWatchPlayerResponse(videoId) {
    if (!videoId || !location.hostname.includes('youtube.com')) return null;
    const cached = _ytPlayerCache.get(videoId);
    if (cached && cached.hasAdaptive && cached.hasCaptions) return cached;
    if (_watchFallbackInflight.has(videoId)) return await _watchFallbackInflight.get(videoId);
    if (_watchFallbackAttempted.has(videoId)) return cached || null;
    _watchFallbackAttempted.add(videoId);

    const p = (async () => {
      try {
        const resp = await fetch(`https://www.youtube.com/watch?v=${encodeURIComponent(videoId)}`, {
          credentials: 'same-origin',
        });
        if (!resp.ok) return null;
        const html = await resp.text();
        const playerResp = extractJsonBlock(html, 'ytInitialPlayerResponse');
        if (!playerResp || playerResp.videoDetails?.videoId !== videoId) return null;

        let jsUrl = html.match(/"PLAYER_JS_URL"\s*:\s*"([^"]+)"/)?.[1]
          || html.match(/"jsUrl"\s*:\s*"([^"]+)"/)?.[1]
          || null;
        if (jsUrl && jsUrl.startsWith('//')) jsUrl = 'https:' + jsUrl;
        else if (jsUrl && jsUrl.startsWith('/')) jsUrl = 'https://www.youtube.com' + jsUrl;
        const visitorData = html.match(/"VISITOR_DATA"\s*:\s*"([^"]+)"/)?.[1] || null;

        const entry = cacheYtPlayerResponse(playerResp, { jsUrl, visitorData });
        if (entry && getActiveYtPageVideoId() === videoId) {
          emitYtEntry(entry, true);
        }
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

  function ensureWatchFallbackIfIncomplete(videoId) {
    if (!videoId || _watchFallbackAttempted.has(videoId)) return;
    const cached = _ytPlayerCache.get(videoId);
    if (!cached || !cached.hasAdaptive || !cached.hasCaptions || window._lastSentYtVideoId !== videoId) {
      fetchWatchPlayerResponse(videoId);
    }
  }

  function getPlayerResponse(force = false) {
    try {
      const pageVideoId = location.hostname.includes('youtube.com') ? getActiveYtPageVideoId() : null;
      const rawCandidates = [];

      if (pageVideoId && _ytPlayerCache.has(pageVideoId)) {
        rawCandidates.push(_ytPlayerCache.get(pageVideoId));
      }
      const moviePlayer = document.getElementById('movie_player');
      if (moviePlayer && typeof moviePlayer.getPlayerResponse === 'function') {
        const mpResp = moviePlayer.getPlayerResponse();
        if (mpResp) rawCandidates.push({ data: mpResp });
      }
      const flexy = document.querySelector('ytd-watch-flexy');
      if (flexy?.playerData?.playerResponse) {
        rawCandidates.push({ data: flexy.playerData.playerResponse });
      }
      if (flexy?.__data?.playerData?.playerResponse) {
        rawCandidates.push({ data: flexy.__data.playerData.playerResponse });
      }
      const ytdApp = document.querySelector('ytd-app');
      if (ytdApp?.data?.playerResponse) {
        rawCandidates.push({ data: ytdApp.data.playerResponse });
      }
      if (window.ytInitialPlayerResponse) {
        rawCandidates.push({ data: window.ytInitialPlayerResponse });
      }

      // Pick the richest matching candidate (adaptiveFormats + captions preferred)
      let best = null;
      const meta = getYtCfgMeta();
      for (const c of rawCandidates) {
        const r = c?.data;
        if (!r || r.adPlacement || r.playerAds || r.adSlots) continue;
        const vid = r.videoDetails?.videoId;
        if (!vid || (!r.streamingData && !vid)) continue;
        if (pageVideoId && vid !== pageVideoId) continue;
        const s = scorePlayerResponse(r);
        if (!best || s > best.score) {
          best = {
            data: r,
            jsUrl: c.jsUrl || meta.jsUrl,
            visitorData: c.visitorData || meta.visitorData,
            poToken: c.poToken || meta.poToken,
            score: s
          };
        }
      }
      if (!best) return false;

      if (best.score > 0 && best.data?.videoDetails?.videoId) {
        cacheYtPlayerResponse(best.data, best);
      }
      return emitYtEntry(best, force);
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
        window.postMessage({ type: 'MS_VIMEO_RESPONSE', data: config }, '*');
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
                window.postMessage({ type: 'MS_VIMEO_RESPONSE', data: parsed }, '*');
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
    const hasVideoUrl = typeof root.video_url === 'string' && (root.is_video === true || root.__typename === 'GraphVideo');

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
    } else if (node.video_url) {
      videoVersions = [{
        url: node.video_url,
        width: node.dimensions?.width || 0,
        height: node.dimensions?.height || 0,
        label: node.dimensions?.height ? `${node.dimensions.height}p` : 'HD Video',
        isDirect: true
      }];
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
      window.postMessage({ type: 'MS_INSTAGRAM_RESPONSE', data: newItems }, '*');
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
        if (text.includes('video_versions') || text.includes('video_dash_manifest') || text.includes('"GraphVideo"')) {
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
          const objMarkers = ['"xdt_shortcode_media"', '"xdt_api__v1__media__shortcode__web_info"', '"items"'];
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

  function extractPoTokenFromGenerateItText(text) {
    if (!text || typeof text !== 'string') return null;
    try {
      const cleaned = text.replace(/^\)\]\}'\s*/, '').trim();
      if (!cleaned.startsWith('[')) return null;
      const arr = JSON.parse(cleaned);
      if (Array.isArray(arr)) {
        // Waa/GenerateIT jspb array: [integrityToken, ttlSec, refreshThreshold, websafeFallbackToken]
        if (typeof arr[3] === 'string' && arr[3].length >= 24) return arr[3];
        if (typeof arr[0] === 'string' && arr[0].length >= 24 && !arr[2]) {
          return arr[0].replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
        }
      }
    } catch (_) {}
    return null;
  }

  function extractPoTokenFromSabrBody(body) {
    if (!body) return null;
    try {
      let bytes = null;
      if (body instanceof Uint8Array) bytes = body;
      else if (body instanceof ArrayBuffer) bytes = new Uint8Array(body);
      else if (ArrayBuffer.isView(body)) bytes = new Uint8Array(body.buffer, body.byteOffset, body.byteLength);
      if (!bytes || bytes.length < 32 || bytes.length > 262144) return null;
      // Search printable ASCII slice for websafe BotGuard token (M[a-zA-Z0-9_-]{35,})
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

  function publishYtPoToken(pt, videoId = null) {
    if (!pt || typeof pt !== 'string' || pt.length < 24 || pt === window._lastYtPoToken) return;
    window._lastYtPoToken = pt;
    window.postMessage({
      type: 'MS_YT_POTOKEN',
      poToken: pt,
      videoId: videoId || null
    }, '*');
  }

  // ─── Hook window.fetch ──────────────────────────────────────────────
  try {
    const originalFetch = window.fetch;
    window.fetch = function (...args) {
      const url = typeof args[0] === 'string' ? args[0] : (args[0] instanceof URL ? args[0].href : args[0]?.url);
      if (url && typeof url === 'string') {
        const urlLower = url.toLowerCase();
        // Immediately report HLS/DASH requests without waiting for network completion
        if (isManifestPathUrl(url, 'm3u8')) {
          reportManifest(url, null, 'hls');
        } else if (isManifestPathUrl(url, 'mpd')) {
          reportManifest(url, null, 'dash');
        } else if (urlLower.includes('master.json') || (url.includes('vimeocdn.com') && url.includes('master.json'))) {
          reportManifest(url, null, 'hls');
        } else if (url.includes('googlevideo.com/videoplayback')) {
          checkGoogleVideoUrl(url);
          const sabrPt = extractPoTokenFromSabrBody(args[1]?.body);
          if (sabrPt) publishYtPoToken(sabrPt);
        }
      }

      const result = originalFetch.apply(this, args);
      try {
        if (!url || typeof url !== 'string') return result;

        const urlLower = url.toLowerCase();

        // 0. Passive Waa/GenerateIT PO Token interception
        if (url.includes('Waa/GenerateIT')) {
          result.then(response => {
            if (response.ok) {
              response.clone().text().then(txt => {
                const pt = extractPoTokenFromGenerateItText(txt);
                if (pt) publishYtPoToken(pt);
              }).catch(() => {});
            }
          }).catch(() => {});
          return result;
        }

        // 1. YouTube player data + passive PO token harvesting (player & get_watch)
        if (url.includes('/youtubei/v1/player') || url.includes('/youtubei/v1/get_watch')) {
          let reqPoTokenPromise = Promise.resolve(null);
          try {
            const rawBody = args[1]?.body;
            if (typeof rawBody === 'string' && rawBody.includes('poToken')) {
              const parsedReq = JSON.parse(rawBody);
              const pt = parsedReq?.serviceIntegrityDimensions?.poToken || null;
              if (pt) {
                window._lastYtPoToken = pt;
                window.postMessage({
                  type: 'MS_YT_POTOKEN',
                  poToken: pt,
                  videoId: parsedReq?.videoId || null
                }, '*');
                reqPoTokenPromise = Promise.resolve(pt);
              }
            } else if (typeof Request !== 'undefined' && args[0] instanceof Request) {
              reqPoTokenPromise = args[0].clone().text().then(txt => {
                if (txt && txt.includes('poToken')) {
                  const parsedReq = JSON.parse(txt);
                  const pt = parsedReq?.serviceIntegrityDimensions?.poToken || null;
                  if (pt) {
                    window._lastYtPoToken = pt;
                    window.postMessage({
                      type: 'MS_YT_POTOKEN',
                      poToken: pt,
                      videoId: parsedReq?.videoId || null
                    }, '*');
                  }
                  return pt;
                }
                return null;
              }).catch(() => null);
            }
          } catch (_) {}

          result.then(async response => {
            if (response.ok) {
              const harvestedPoToken = await reqPoTokenPromise;
              response.clone().text().then(txt => {
                handleYouTubeApiText(txt, harvestedPoToken);
              }).catch(() => {});
            }
          }).catch(() => {});
          return result;
        }

        // 2. Vimeo player config
        if ((url.includes('player.vimeo.com/video/') || url.includes('/config')) && !url.includes('.js')) {
          result.then(response => {
            if (response.ok) {
              response.clone().json().then(data => {
                if (data && (data.request?.files || data.files || data.video)) {
                  window.postMessage({ type: 'MS_VIMEO_RESPONSE', data }, '*');
                }
              }).catch(() => {});
            }
          }).catch(() => {});
        }

        // 2b. Instagram GraphQL & API responses
        if ((location.hostname.includes('instagram.com') || url.includes('/graphql/query') || url.includes('/api/v1/')) && !url.includes('.js') && !url.includes('.css')) {
          result.then(response => {
            if (response.ok) {
              response.clone().text().then(text => {
                if (text && (text.includes('video_versions') || text.includes('video_dash_manifest') || text.includes('"GraphVideo"'))) {
                  try {
                    const data = JSON.parse(text);
                    const nodes = findInstagramMediaNodes(data);
                    if (nodes.length > 0) {
                      reportInstagramMedia(nodes.map(formatInstagramItem));
                    }
                  } catch (_) {}
                }
              }).catch(() => {});
            }
          }).catch(() => {});
        }

        // 3. Inspect response text for HLS / DASH manifests
        if (!isSegmentOrChunkUrl(url) && !/\.(m4v|m4a|js|css|png|jpg|jpeg|gif|webp|woff|woff2|svg|ico)(\?|#|$)/i.test(url)) {
          result.then(response => {
            if (!response.ok) return;
            const ct = (response.headers.get('content-type') || '').toLowerCase();
            const cl = parseInt(response.headers.get('content-length') || '0');
            if (cl > 0 && cl > 2 * 1024 * 1024) { /* skip, too large */ }
            else if (ct.includes('mpegurl') || ct.includes('x-mpegurl') || isManifestPathUrl(url, 'm3u8') || urlLower.includes('master.json')) {
              response.clone().text().then(content => {
                reportManifest(url, content, 'hls');
              }).catch(() => {});
            } else if (ct.includes('dash+xml') || isManifestPathUrl(url, 'mpd')) {
              response.clone().text().then(content => {
                reportManifest(url, content.includes('<MPD') ? content : content, 'dash');
              }).catch(() => {});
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
        if (isManifestPathUrl(this._msUrl, 'm3u8')) {
          reportManifest(this._msUrl, null, 'hls');
        } else if (isManifestPathUrl(this._msUrl, 'mpd')) {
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
          if (pt) publishYtPoToken(pt, parsedBody?.videoId || null);
        } else if (reqUrl.includes('googlevideo.com/videoplayback') && bodyArg) {
          const sabrPt = extractPoTokenFromSabrBody(bodyArg);
          if (sabrPt) publishYtPoToken(sabrPt);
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
              if (!isSegmentOrChunkUrl(this._msUrl) && (isManifestPathUrl(this._msUrl, 'm3u8') || isManifestPathUrl(this._msUrl, 'mpd') || urlLower.includes('master.json') || urlLower.includes('player.vimeo.com') || urlLower.includes('/manifest') || url.includes('Waa/GenerateIT'))) {
                responseText = new TextDecoder('utf-8').decode(new Uint8Array(this.response, 0, Math.min(this.response.byteLength, 65536)));
              }
            }
          } catch (_) {}

          if (url.includes('Waa/GenerateIT') && responseText) {
            const pt = extractPoTokenFromGenerateItText(responseText);
            if (pt) publishYtPoToken(pt);
          }

          if ((url.includes('/youtubei/v1/player') || url.includes('/youtubei/v1/get_watch')) && responseText) {
            handleYouTubeApiText(responseText);
          }

          // Vimeo config
          if ((url.includes('player.vimeo.com/video/') || url.includes('/config')) && !url.includes('.js') && responseText) {
            try {
              const data = JSON.parse(responseText);
              if (data && (data.request?.files || data.files || data.video)) {
                window.postMessage({ type: 'MS_VIMEO_RESPONSE', data }, '*');
              }
            } catch (_) {}
          }

          // Instagram GraphQL / API responses
          if ((location.hostname.includes('instagram.com') || url.includes('/graphql/query') || url.includes('/api/v1/')) && responseText) {
            if (responseText.includes('video_versions') || responseText.includes('video_dash_manifest') || responseText.includes('"GraphVideo"')) {
              try {
                const data = JSON.parse(responseText);
                const nodes = findInstagramMediaNodes(data);
                if (nodes.length > 0) {
                  reportInstagramMedia(nodes.map(formatInstagramItem));
                }
              } catch (_) {}
            }
          }

          // Vimeo / general master.json
          if (urlLower.includes('master.json') || (url.includes('vimeocdn.com') && url.includes('master.json'))) {
            reportManifest(url, responseText, 'hls');
          }

          // HLS .m3u8
          if (!isSegmentOrChunkUrl(url)) {
            if (isManifestPathUrl(url, 'm3u8') || (responseText && responseText.startsWith('#EXTM3U'))) {
              const content = (responseText && responseText.startsWith('#EXTM3U')) ? responseText : null;
              reportManifest(url, content, 'hls');
            } else if (isManifestPathUrl(url, 'mpd') || (responseText && responseText.includes('<MPD'))) {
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
          if (isManifestPathUrl(val, 'm3u8')) {
            reportManifest(val, null, 'hls');
          } else if (isManifestPathUrl(val, 'mpd')) {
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
    try {
      const queryUrl = `https://www.instagram.com/graphql/query/?doc_id=8845758582119845&variables=${encodeURIComponent(JSON.stringify({ shortcode }))}`;
      const resp = await fetch(queryUrl, { credentials: 'include', headers: { 'X-Requested-With': 'XMLHttpRequest' } });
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
      const resp2 = await fetch(fallbackUrl, { credentials: 'include', headers: { 'X-Requested-With': 'XMLHttpRequest' } });
      if (resp2.ok) {
        const json2 = await resp2.json();
        const nodes2 = findInstagramMediaNodes(json2);
        if (nodes2.length > 0) {
          reportInstagramMedia(nodes2.map(formatInstagramItem));
        }
      }
    } catch (_) {}
  }

  // ─── Page Messages & Scrapers ───────────────────────────────────────
  window.addEventListener('message', (event) => {
    if (event && event.data) {
      if (event.data.type === 'MS_REQUEST_YT_DATA') {
        const ok = getPlayerResponse(true);
        const vid = getActiveYtPageVideoId();
        const cached = vid ? _ytPlayerCache.get(vid) : null;
        if (vid && (!ok || !cached?.hasAdaptive || !cached?.hasCaptions)) {
          ensureWatchFallbackIfIncomplete(vid);
        }
      }
      if (event.data.type === 'MS_REQUEST_VIMEO_DATA') {
        getVimeoConfig();
      }
      if (event.data.type === 'MS_TRIGGER_INJECT_SCAN') {
        window._lastSentYtVideoId = null;
        window._lastSentYtSig = null;
        runScrapers(event.data.shortcode, true);
        const vid = getActiveYtPageVideoId();
        if (vid) ensureWatchFallbackIfIncomplete(vid);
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
          if (isManifestPathUrl(m[0], 'm3u8')) {
            reportManifest(m[0], null, 'hls');
          }
        }
        const mpdMatches = text.matchAll(/https?:\/\/[^\s"'<>]+\.mpd[^\s"'<>]*/gi);
        for (const m of mpdMatches) {
          if (isManifestPathUrl(m[0], 'mpd')) {
            reportManifest(m[0], null, 'dash');
          }
        }
      }
    } catch (_) {}
  }

  let _lastInjectHref = location.href;
  function runScrapers(shortcodeHint, forceYt = false) {
    if (location.href !== _lastInjectHref) {
      _lastInjectHref = location.href;
      window._lastSentYtVideoId = null;
      forceYt = true;
    }
    if (location.hostname.includes('youtube.com')) {
      scanPerformanceEntries();
      const ok = getPlayerResponse(forceYt);
      const vid = getActiveYtPageVideoId();
      const cached = vid ? _ytPlayerCache.get(vid) : null;
      if (vid && (!ok || !cached?.hasAdaptive || !cached?.hasCaptions)) {
        ensureWatchFallbackIfIncomplete(vid);
      }
    }
    getVimeoConfig();
    if (location.hostname.includes('instagram.com')) {
      scanInstagramScripts();
      const sc = shortcodeHint || location.pathname.match(/\/(?:reel|reels|p)\/([a-zA-Z0-9_-]+)/)?.[1];
      if (sc) {
        fetchInstagramReelData(sc);
      }
    }
  }

  setTimeout(runScrapers, 500);
  setTimeout(runScrapers, 1500);
  setInterval(runScrapers, 5000);

  // Instant YouTube SPA navigation update
  let _spaTimers = [];
  function scheduleYtSpaScan() {
    for (const id of _spaTimers) clearTimeout(id);
    _spaTimers = [];
    window._lastSentYtVideoId = null;
    window._lastSentYtSig = null;
    getPlayerResponse(true);
    for (const delay of [150, 450, 1000, 2200]) {
      _spaTimers.push(setTimeout(() => { getPlayerResponse(false); }, delay));
    }
    _spaTimers.push(setTimeout(() => {
      const vid = getActiveYtPageVideoId();
      if (vid) ensureWatchFallbackIfIncomplete(vid);
    }, 550));
  }

  for (const ytEvt of ['yt-navigate-start', 'yt-page-data-updated', 'yt-navigate-finish']) {
    document.addEventListener(ytEvt, (ev) => {
      if (ev?.detail?.pageData?.playerResponse) {
        cacheYtPlayerResponse(ev.detail.pageData.playerResponse);
      }
      scheduleYtSpaScan();
    });
  }

  try {
    const origPushState = history.pushState;
    history.pushState = function (...args) {
      const ret = origPushState.apply(this, args);
      if (location.hostname.includes('youtube.com')) scheduleYtSpaScan();
      return ret;
    };
    const origReplaceState = history.replaceState;
    history.replaceState = function (...args) {
      const ret = origReplaceState.apply(this, args);
      if (location.hostname.includes('youtube.com')) scheduleYtSpaScan();
      return ret;
    };
    window.addEventListener('popstate', () => {
      if (location.hostname.includes('youtube.com')) scheduleYtSpaScan();
    });
  } catch (_) {}
})();
