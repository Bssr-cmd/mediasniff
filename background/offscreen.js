import { SegmentDownloader } from '../lib/segment-downloader.js';
import { Transmuxer } from '../lib/transmuxer.js';
import { WASMMuxer } from '../lib/muxer.js';
import { TSToMP4Converter } from '../lib/ts-converter.js';
import { FMP4ToMP4Converter } from '../lib/fmp4-converter.js';
import { MKVMuxer } from '../lib/mkv-muxer.js';
import { YouTubeDownloader } from '../lib/youtube-downloader.js';
import { SabrDownloader } from '../lib/yt-sabr.js';
import { MediaEligibilityDetector, StreamValidator } from '../lib/media-eligibility.js';

export const MEDIA_SNIFF_BUILD = 'YT-AUDIO-FIX-2026-09-14-01';
console.log('[MediaSniff Offscreen] Build:', MEDIA_SNIFF_BUILD);

function parseCipher(cipherStr) {
  const params = {};
  const parts = cipherStr.split('&');
  for (const part of parts) {
    const equalIdx = part.indexOf('=');
    if (equalIdx > 0) {
      const key = decodeURIComponent(part.substring(0, equalIdx));
      const val = decodeURIComponent(part.substring(equalIdx + 1));
      params[key] = val;
    }
  }
  return {
    url: params.url,
    s: params.s,
    sp: params.sp || 'sig'
  };
}

const activeDownloads = new Map(); // itemId -> Task
const recentlyCompleted = new Map(); // itemId -> { itemId, status, statusLabel, downloadId, errorType, timestamp }
let _heartbeatInterval = null;

function syncOffscreenHeartbeat() {
  if (activeDownloads.size > 0 && !_heartbeatInterval) {
    _heartbeatInterval = setInterval(() => {
      if (activeDownloads.size === 0) {
        clearInterval(_heartbeatInterval);
        _heartbeatInterval = null;
        return;
      }
      try {
        chrome.runtime.sendMessage({
          type: 'OFFSCREEN_HEARTBEAT',
          activeIds: Array.from(activeDownloads.keys())
        }, () => { void chrome.runtime.lastError; });
      } catch (_) {}
    }, 15000);
  } else if (activeDownloads.size === 0 && _heartbeatInterval) {
    clearInterval(_heartbeatInterval);
    _heartbeatInterval = null;
  }
}

function recordCompletedOutcome(payload) {
  recentlyCompleted.set(payload.itemId, {
    itemId: payload.itemId,
    status: payload.status,
    statusLabel: payload.statusLabel,
    downloadId: payload.downloadId || null,
    errorType: payload.errorType || null,
    timestamp: Date.now()
  });
  if (recentlyCompleted.size > 60) {
    const oldestKey = recentlyCompleted.keys().next().value;
    if (oldestKey !== undefined) recentlyCompleted.delete(oldestKey);
  }
}

class DownloadTask {
  constructor(itemId, item, downloadType, options) {
    this.itemId = itemId;
    this.item = item;
    this.downloadType = downloadType;
    this.options = options;
    this.downloader = null;
    this.abortController = new AbortController();
  }

  getBestDirectVideoUrl(targetHeight) {
    const directVideos = this.item.directVideoUrls;
    if (!directVideos || typeof directVideos !== 'object') return null;

    let parsedTarget = 1080;
    if (targetHeight !== undefined && targetHeight !== null) {
      const match = String(targetHeight).match(/\d+/);
      if (match) parsedTarget = parseInt(match[0], 10);
    }

    const entries = [];
    let defaultUrl = null;

    for (const [key, url] of Object.entries(directVideos)) {
      if (!url || typeof url !== 'string') continue;
      if (key === 'default') {
        defaultUrl = url;
        continue;
      }
      const match = String(key).match(/\d+/);
      if (match) {
        entries.push({
          height: parseInt(match[0], 10),
          url
        });
      }
    }

    // Also inspect any stored availableQualities metadata on the item
    if (this.item.availableQualities && Array.isArray(this.item.availableQualities)) {
      for (const q of this.item.availableQualities) {
        if (q.height && !entries.some(e => e.height === q.height)) {
          const matched = directVideos[q.height] || directVideos[`${q.height}p`] || directVideos[q.label] || directVideos[q.itag];
          if (matched && typeof matched === 'string') {
            entries.push({ height: q.height, url: matched });
          }
        }
      }
    }

    entries.sort((a, b) => b.height - a.height);

    if (entries.length > 0) {
      // 1. Exact requested height
      const exact = entries.find(e => e.height === parsedTarget);
      if (exact) return exact.url;

      // 2. Highest height <= requested
      const candidate = entries.find(e => e.height <= parsedTarget);
      if (candidate) return candidate.url;

      // 3. Highest available overall
      return entries[0].url;
    }

    if (defaultUrl) return defaultUrl;

    const values = Object.values(directVideos).filter(v => typeof v === 'string' && v.length > 0);
    return values[0] || null;
  }

  async start() {
    try {
      this.reportProgress(0, 'Preparing...', '');
      if (this.downloadType === 'audio') {
        await this.downloadAudioOnly();
      } else if (this.downloadType === 'youtube') {
        await this.downloadYouTube();
      } else if (this.downloadType === 'ytdlp') {
        await this.downloadYTDLP();
      } else if (this.downloadType === 'mux') {
        await this.downloadMux();
      } else if (this.downloadType === 'stream') {
        await this.downloadStream();
      } else {
        throw new Error('Unknown download type: ' + this.downloadType);
      }
    } catch (err) {
      if (this.abortController.signal.aborted) {
        this.reportStatus('cancelled', 'Cancelled');
      } else {
        console.error('[MediaSniff Offscreen] Download error:', err);
        let msg = err?.message || String(err);
        let extra = {};
        if (err?.name === 'NotReadableError' || /could not be read.*permission problems/i.test(msg)) {
          msg = 'Stream exceeds browser Blob save limit (~2 GB). Click "Stream to Disk" on this card to save directly to disk.';
          extra.errorType = 'STREAM_TOO_LARGE';
        } else if (err instanceof RangeError || /array buffer allocation failed|out of memory|exceeds.*blob/i.test(msg)) {
          msg = 'Stream is too large for in-browser Blob memory (~2 GB limit). Click "Stream to Disk" on this card instead.';
          extra.errorType = 'STREAM_TOO_LARGE';
        }
        this.reportStatus('failed', 'Error: ' + msg, extra);
      }
    } finally {
      activeDownloads.delete(this.itemId);
      syncOffscreenHeartbeat();
    }
  }
  async fetchPlaylist(url, referer) {
    try {
      const response = await new Promise((resolve) => {
        chrome.runtime.sendMessage({ type: 'FETCH_MANIFEST', url, referer }, (resp) => {
          if (chrome.runtime.lastError) {
            resolve(null);
          } else {
            resolve(resp);
          }
        });
      });
      if (response && response.success && response.text) {
        return response.text;
      }
    } catch (_) {}

    const resp = await fetch(url, { signal: this.abortController.signal, credentials: 'include' });
    if (!resp.ok) {
      throw new Error(`Failed to fetch playlist (${resp.status} ${resp.statusText || 'Error'})`);
    }
    return await resp.text();
  }

  async _fetchSelectedSubtitles(subIndices = null, referer = null, fallbackCaptions = null) {
    this._lastSubtitleFailures = 0;
    const subs = Array.isArray(this.item.subtitles) ? this.item.subtitles : [];
    const targetIndices = (Array.isArray(subIndices) && subIndices.length > 0)
      ? subIndices
      : (this.options.embedSub || this.options.embedMkv ? subs.map((_, i) => i) : []);
    if (subs.length === 0 || targetIndices.length === 0) return [];

    let fbCaps = Array.isArray(fallbackCaptions) ? [...fallbackCaptions] : [];
    let innertubeCapsLoaded = false;
    const ensureInnertubeCaps = async () => {
      if (innertubeCapsLoaded) return fbCaps;
      innertubeCapsLoaded = true;
      if (fbCaps.length > 0 || !this.item.youtubeId) return fbCaps;
      try {
        const it = await YouTubeDownloader.getInnertubeStreams(this.item.youtubeId, {
          hintVisitorData: this.item.visitorData || null,
          hintPoToken: this.item.poToken || null,
        });
        const caps = YouTubeDownloader.extractCaptionsList(it?.playerResponse);
        if (caps.length > 0) fbCaps = caps;
      } catch (_) {}
      return fbCaps;
    };

    const tryFetchText = async (url) => {
      if (!url) return '';
      if (url.includes('.m3u8')) {
        const m3u8Text = await this.fetchPlaylist(url, referer);
        const { HLSParser } = await import(chrome.runtime.getURL('lib/hls-parser.js'));
        const parsedSub = HLSParser.parse(m3u8Text, url);
        const parts = ['WEBVTT\n'];
        for (const seg of (parsedSub.segments || [])) {
          const sUrl = typeof seg === 'string' ? seg : seg?.url;
          if (!sUrl) continue;
          const segTxt = await this.fetchPlaylist(sUrl, referer);
          parts.push(segTxt.replace(/^WEBVTT.*[\r\n]*/i, '').replace(/^X-TIMESTAMP-MAP.*[\r\n]*/im, '').trim());
        }
        return parts.join('\n\n');
      }
      const txt = await this.fetchPlaylist(url, referer);
      return (txt && txt.trim()) ? txt : '';
    };

    const results = [];
    for (const idx of targetIndices) {
      const sub = subs[idx];
      if (!sub?.url) continue;
      let text = '';
      const candidateUrls = [sub.url];
      if (this.item.poToken && sub.url.includes('youtube.com/api/timedtext') && !sub.url.includes('pot=')) {
        candidateUrls.push(`${sub.url}&pot=${encodeURIComponent(this.item.poToken)}&potc=1`);
      }

      for (const u of candidateUrls) {
        try {
          text = await tryFetchText(u);
          if (text) break;
        } catch (subErr) {
          console.warn('[MediaSniff Offscreen] Subtitle fetch attempt failed:', subErr.message);
        }
      }

      // If WEB timedtext returned empty/failed (common when PO-token gated), try Innertube caption URL for matching language
      if (!text && this.item.youtubeId) {
        const caps = await ensureInnertubeCaps();
        const wantLang = String(sub.language || '').toLowerCase();
        const wantBase = wantLang.split(/[-_]/)[0];
        const matchingCap = caps.find(c => String(c.language || '').toLowerCase() === wantLang)
          || caps.find(c => wantBase && String(c.language || '').toLowerCase().split(/[-_]/)[0] === wantBase);
        if (matchingCap?.url && !candidateUrls.includes(matchingCap.url)) {
          try {
            text = await tryFetchText(matchingCap.url);
          } catch (fbSubErr) {
            console.warn('[MediaSniff Offscreen] Innertube caption fallback failed:', fbSubErr.message);
          }
        }
      }

      if (text && text.trim()) {
        results.push({
          text,
          language: sub.language || 'und',
          name: sub.filename || sub.language || `Subtitle ${idx + 1}`
        });
      } else {
        this._lastSubtitleFailures++;
      }
    }
    return results;
  }

  async _downloadAudioRenditionData(rendition, referer, progStart = 40, progSpan = 30) {
    let audioSegments = rendition?.segments;
    let audioInitUrl = rendition?.initUrl;
    const audioUrl = rendition?.url || rendition?.uri;

    if ((!audioSegments || audioSegments.length === 0 || !audioInitUrl) && audioUrl) {
      this.reportProgress(progStart, 'Fetching audio playlist...', '');
      const text = await this.fetchPlaylist(audioUrl, referer);
      const { HLSParser } = await import(chrome.runtime.getURL('lib/hls-parser.js'));
      const parsed = HLSParser.parse(text, audioUrl);
      if (parsed.segments && parsed.segments.length > 0) {
        audioSegments = parsed.segments;
        audioInitUrl = parsed.initSegment || null;
      } else if (parsed.variants && parsed.variants.length > 0) {
        const aFirst = parsed.variants[0];
        const aFirstUrl = aFirst.url || aFirst.uri;
        const aParsed2 = HLSParser.parse(await this.fetchPlaylist(aFirstUrl, referer), aFirstUrl);
        audioSegments = aParsed2.segments;
        audioInitUrl = aParsed2.initSegment || null;
      }
    }
    if (!audioSegments || audioSegments.length === 0) {
      throw new Error('Audio download failed: no audio segments found in playlist for required audio rendition.');
    }

    let isFmp4 = !!audioInitUrl;
    let isTs = false;
    let preloadedFirstSegment = null;
    const renditionContainer = (rendition?.container || rendition?.mimeType || '').toLowerCase();
    if (renditionContainer.includes('mp2t') || renditionContainer.includes('ts')) {
      isTs = true; isFmp4 = false;
    } else if (renditionContainer.includes('mp4') || renditionContainer.includes('cmaf')) {
      isFmp4 = true; isTs = false;
    }

    const audioDownloader = new SegmentDownloader({
      concurrency: 8,
      referer,
      onProgress: (p) => {
        const overall = Math.round(progStart + (p.percent / 100) * progSpan);
        this.reportProgress(overall, `Audio (${rendition?.language || rendition?.name || 'track'}): ${p.completed}/${p.total}`, p.speedLabel);
      }
    });
    audioDownloader.abortController = this.abortController;

    if (!isFmp4 && !isTs && audioSegments.length > 0) {
      const firstSeg = audioSegments[0];
      const firstSegUrl = typeof firstSeg === 'string' ? firstSeg : firstSeg?.url;
      const firstSegByteRange = typeof firstSeg === 'object' ? (firstSeg.byteRange || firstSeg.encryption?.byteRange) : null;
      try {
        preloadedFirstSegment = await audioDownloader.fetchWithRetry(firstSegUrl, firstSegByteRange);
        if (preloadedFirstSegment && preloadedFirstSegment.byteLength >= 4) {
          const u8 = new Uint8Array(preloadedFirstSegment);
          const b4 = preloadedFirstSegment.byteLength >= 8 ? String.fromCharCode(...u8.subarray(4, 8)) : '';
          if (['styp', 'moof', 'ftyp', 'moov', 'emsg', 'prft'].includes(b4)) {
            isFmp4 = true; isTs = false;
          } else if (u8[0] === 0x47 || (u8[0] === 0xFF && (u8[1] & 0xF0) === 0xF0)) {
            isTs = true; isFmp4 = false;
          } else {
            isFmp4 = WASMMuxer.detectFormat(preloadedFirstSegment) === 'mp4';
            isTs = !isFmp4;
          }
        }
      } catch (_) {}
    }

    if (isFmp4 && !audioInitUrl) {
      throw new Error('Audio initialization segment URL (EXT-X-MAP) is required but missing from fMP4/CMAF audio playlist.');
    }

    const audioResult = await audioDownloader.downloadAll(audioSegments, isFmp4 ? audioInitUrl : null, preloadedFirstSegment);
    const aFragCheck = StreamValidator.validateFragments(audioSegments, audioResult.segments, 'audio');
    if (!aFragCheck.valid) throw new Error(aFragCheck.error);

    let hasDrm = false;
    if (audioResult.init) {
      const aInitCheck = StreamValidator.validateInitSegment(audioResult.init);
      if (aInitCheck.protectionBoxes.length > 0) hasDrm = true;
    }
    if (isFmp4 && (!audioResult || !audioResult.init || audioResult.init.byteLength === 0)) {
      throw new Error('Audio initialization segment download failed: missing or empty for fMP4/CMAF audio.');
    }
    return { audioResult, isFmp4, isTs, hasDrm };
  }

  async _fetchAudioThumbnailBytes() {
    const vidId = this.item?.youtubeId || YouTubeDownloader._extractVideoId(this.item?.url || this.item?.pageUrl || '');
    const candidates = [
      this.options?.thumbnailUrl,
      this.item?.thumbnail,
      vidId ? `https://i.ytimg.com/vi/${vidId}/hqdefault.jpg` : null,
      vidId ? `https://i.ytimg.com/vi/${vidId}/mqdefault.jpg` : null
    ].filter(Boolean);

    for (const thumbUrl of [...new Set(candidates)]) {
      try {
        const ctrl = new AbortController();
        const timer = setTimeout(() => ctrl.abort(), 5000);
        const resp = await fetch(thumbUrl, { signal: ctrl.signal });
        clearTimeout(timer);
        if (!resp.ok) continue;
        const buf = await resp.arrayBuffer();
        if (!buf || buf.byteLength < 256) continue;
        const u8 = new Uint8Array(buf);
        const isJpeg = u8[0] === 0xff && u8[1] === 0xd8;
        const isPng = u8[0] === 0x89 && u8[1] === 0x50 && u8[2] === 0x4e && u8[3] === 0x47;
        if (isJpeg || isPng) {
          return { bytes: u8, mimeType: isPng ? 'image/png' : 'image/jpeg' };
        }
        // Convert WebP or other image formats to JPEG via OffscreenCanvas for MP4 covr compatibility
        if (typeof createImageBitmap === 'function' && typeof OffscreenCanvas === 'function') {
          const ct = resp.headers.get('content-type') || 'image/webp';
          const bmp = await createImageBitmap(new Blob([u8], { type: ct }));
          const canvas = new OffscreenCanvas(bmp.width, bmp.height);
          const ctx = canvas.getContext('2d');
          ctx.drawImage(bmp, 0, 0);
          bmp.close();
          const jpegBlob = await canvas.convertToBlob({ type: 'image/jpeg', quality: 0.9 });
          return { bytes: new Uint8Array(await jpegBlob.arrayBuffer()), mimeType: 'image/jpeg' };
        }
      } catch (_) {}
    }
    return null;
  }

  async _saveAudioBuffer(audioBuf, filename, mimeType = 'audio/mp4') {
    let finalBuf = audioBuf;
    if (audioBuf && audioBuf.byteLength > 0) {
      const thumb = await this._fetchAudioThumbnailBytes();
      const cleanTitle = (this.item?.title || filename || '').replace(/\.[^.]+$/, '');
      const artist = this.item?.author || this.item?.channel || '';
      const u8 = new Uint8Array(audioBuf);
      const lowerName = String(filename || '').toLowerCase();
      const lowerMime = String(mimeType || '').toLowerCase();

      const isOgg = (u8.length >= 4 && u8[0] === 0x4f && u8[1] === 0x67 && u8[2] === 0x67 && u8[3] === 0x53)
        || lowerMime.includes('ogg') || lowerMime.includes('opus') || lowerName.endsWith('.ogg') || lowerName.endsWith('.opus');
      const isWebm = (u8.length >= 4 && u8[0] === 0x1a && u8[1] === 0x45 && u8[2] === 0xdf && u8[3] === 0xa3)
        || lowerMime.includes('webm') || lowerName.endsWith('.webm');
      const isMp3 = lowerMime.includes('mpeg') || lowerMime.includes('mp3') || lowerName.endsWith('.mp3')
        || (u8.length >= 3 && u8[0] === 0x49 && u8[1] === 0x44 && u8[2] === 0x33)
        || (u8.length >= 2 && u8[0] === 0xff && (u8[1] & 0xe0) === 0xe0 && (u8[1] & 0x06) !== 0);
      const isMp4 = lowerMime === 'audio/mp4' || lowerName.endsWith('.m4a') || lowerName.endsWith('.mp4')
        || WASMMuxer.detectFormat(audioBuf) === 'mp4';

      if (thumb?.bytes?.byteLength > 0 || cleanTitle || artist) {
        if (isOgg && (u8.length >= 4 && u8[0] === 0x4f && u8[1] === 0x67 && u8[2] === 0x67 && u8[3] === 0x53)) {
          finalBuf = WASMMuxer.embedOggOpusMetadata(audioBuf, thumb?.bytes || null, thumb?.mimeType || 'image/jpeg', cleanTitle, artist);
        } else if (isWebm) {
          finalBuf = WASMMuxer.embedWebmMetadata(audioBuf, thumb?.bytes || null, thumb?.mimeType || 'image/jpeg', cleanTitle, artist);
        } else if (isMp3) {
          finalBuf = WASMMuxer.embedMp3Metadata(audioBuf, thumb?.bytes || null, thumb?.mimeType || 'image/jpeg', cleanTitle, artist);
        } else if (isMp4 && thumb?.bytes?.byteLength > 0) {
          finalBuf = WASMMuxer.embedM4aThumbnail(audioBuf, thumb.bytes, thumb.mimeType, cleanTitle, artist);
        }
      }
    }
    await this.triggerSave(new Blob([finalBuf], { type: mimeType }), filename);
  }

  async downloadAudioOnly() {
    const referer = this.options.referer || this.item.referer || null;
    const rawBase = (this.options.filename || this.item.title || this.item.filename || 'audio').replace(/\.[^.]+$/, '');
    const audioFilename = `${rawBase}.m4a`;

    // ─── 1. YouTube Audio-Only Path ───────────────────────────────────
    const isYouTube = this.item.source === 'youtube' || (this.item.url && (this.item.url.includes('youtube.com') || this.item.url.includes('googlevideo.com')));
    if (isYouTube) {
      this.reportProgress(5, 'Resolving YouTube audio stream...', '');
      const targetWatchUrl = this.item.url || this.item.pageUrl || (this.item.youtubeId ? `https://www.youtube.com/watch?v=${this.item.youtubeId}` : null);
      const candidates = [];
      const seen = new Set();
      const addAudioCand = (url, fetchOptions = {}) => {
        if (!url || seen.has(url)) return;
        seen.add(url);
        candidates.push({ url, fetchOptions });
      };

      const candIsWebm = (u) => Boolean(u && (
        u.includes('mime=video%2Fwebm') || u.includes('mime=video/webm') ||
        u.includes('mime=audio%2Fwebm') || u.includes('mime=audio/webm') ||
        /[?&]itag=(?:249|250|251|242|243|244|247|248|271|278|302|303|308|313|315|335|336|337)(?:&|$)/.test(u)
      ));

      try {
        const selAudIdx = this.options.audioIndex !== undefined ? parseInt(this.options.audioIndex, 10) : 0;
        const selRend = this.item.audioRenditions?.[selAudIdx] || null;
        const targetAudLang = this.options.audioLangs?.[0] || selRend?.language || null;
        const targetAudId = this.options.audioTrackId || selRend?.id || null;
        const targetAudName = selRend?.name || null;
        const isContainerOnlyAud = Boolean(
          selRend?.isContainerChoice ||
          (YouTubeDownloader.isGenericAudioLabel(selRend?.name) && !selRend?.id && (!selRend?.language || selRend.language === 'und'))
        );
        const wantsSpecificAud = Boolean(!isContainerOnlyAud && ((targetAudLang && targetAudLang !== 'und' && !selRend?.isDefault) || (targetAudId && !selRend?.isDefault)));
        let pendingDirectAud = null;
        let pendingSabrAud = null;

        try {
          const ytRes = await YouTubeDownloader.getDownloadUrl(targetWatchUrl, '1080', {
            preferMp4: true,
            hintVisitorData: this.item.visitorData || null,
            hintPoToken: this.item.poToken || null,
            hintJsUrl: this.item.jsUrl || null,
            targetAudioLang: targetAudLang,
            targetAudioTrackId: targetAudId,
            targetAudioName: targetAudName,
            strictAudioMatch: wantsSpecificAud,
          });
          if (ytRes?.audioUrl && !candIsWebm(ytRes.audioUrl)) {
            addAudioCand(ytRes.audioUrl, {
              userAgent: ytRes.clientUserAgent || null,
              origin: ytRes.clientOrigin || null,
              referer: ytRes.clientReferer || null
            });
          } else if (ytRes?.hlsManifestUrl) {
            addAudioCand(ytRes.hlsManifestUrl, {
              isHls: true,
              userAgent: ytRes.clientUserAgent || null,
              origin: ytRes.clientOrigin || null,
              referer: ytRes.clientReferer || null
            });
          }
          if (ytRes?.sabr?.serverAbrStreamingUrl && ytRes.sabr.sabrAudioFormat) {
            pendingSabrAud = { sabr: ytRes.sabr, videoId: ytRes.videoId, fetchOptions: { origin: 'https://www.youtube.com', referer: 'https://www.youtube.com/' } };
          }
        } catch (_) {}

        const directAud = this._cleanGoogleVideoUrl(this.getBestDirectAudioUrl(false, true));
        if (directAud) {
          if (!wantsSpecificAud && !(this.item.rawAdaptiveFormats?.length > 0)) {
            addAudioCand(directAud, { origin: 'https://www.youtube.com', referer: 'https://www.youtube.com/' });
          } else {
            pendingDirectAud = directAud;
          }
        }

        let rawAudioResolved = false;
        const addRawAudioCandidates = async () => {
          if (rawAudioResolved) return;
          rawAudioResolved = true;
          if (this.item.rawAdaptiveFormats?.length > 0) {
            const vidIdAud = this.item.youtubeId || YouTubeDownloader._extractVideoId(targetWatchUrl);
            const solvedJsUrl = await YouTubeDownloader.getWatchJsUrl(vidIdAud, this.item.jsUrl);
            const rawAudPot = await YouTubeDownloader.ensurePoToken(vidIdAud, this.item.visitorData || null, this.item.poToken || null);
            const resolvedAudios = await YouTubeDownloader.resolveFormatsWithSolver(
              this.item.rawAdaptiveFormats.filter(f => f.mimeType?.startsWith('audio/')),
              solvedJsUrl,
              rawAudPot
            );
            const audioFmts = resolvedAudios
              .filter(f => f.resolvedUrl)
              .sort((a, b) => {
                const aMatch = wantsSpecificAud && YouTubeDownloader.matchesAudioTrack(a, targetAudLang, targetAudId, targetAudName) ? 1 : 0;
                const bMatch = wantsSpecificAud && YouTubeDownloader.matchesAudioTrack(b, targetAudLang, targetAudId, targetAudName) ? 1 : 0;
                if (aMatch !== bMatch) return bMatch - aMatch;
                const aMp4 = a.mimeType?.includes('mp4') ? 1 : 0;
                const bMp4 = b.mimeType?.includes('mp4') ? 1 : 0;
                if (aMp4 !== bMp4) return bMp4 - aMp4;
                return (b.bitrate || 0) - (a.bitrate || 0);
              });
            for (const f of audioFmts) {
              addAudioCand(f.resolvedUrl, { origin: 'https://www.youtube.com', referer: 'https://www.youtube.com/' });
            }
            if (!pendingSabrAud && this.item.serverAbrStreamingUrl && this.item.videoPlaybackUstreamerConfig) {
              const rawAudPool = this.item.rawAdaptiveFormats.filter(f => f.mimeType?.startsWith('audio/')).sort((a, b) => (b.bitrate || 0) - (a.bitrate || 0));
              const sa = YouTubeDownloader.selectAudioStream(rawAudPool, { targetAudioLang: targetAudLang, targetAudioTrackId: targetAudId, targetAudioName: targetAudName, strict: false });
              if (sa) {
                pendingSabrAud = {
                  videoId: vidIdAud,
                  sabr: {
                    serverAbrStreamingUrl: this.item.serverAbrStreamingUrl,
                    videoPlaybackUstreamerConfig: this.item.videoPlaybackUstreamerConfig,
                    sabrAudioFormat: sa,
                    poToken: rawAudPot,
                    clientInfo: { clientName: 1, clientVersion: '2.20260114.08.00', hl: 'en' }
                  },
                  fetchOptions: { origin: 'https://www.youtube.com', referer: 'https://www.youtube.com/' }
                };
              }
            }
          }
          if (pendingDirectAud) {
            addAudioCand(pendingDirectAud, { origin: 'https://www.youtube.com', referer: 'https://www.youtube.com/' });
          }
          if (pendingSabrAud) {
            candidates.push({ url: `sabr:${pendingSabrAud.sabr.sabrAudioFormat?.itag || 140}`, isSabrAudio: true, ...pendingSabrAud });
            pendingSabrAud = null;
          }
        };

        if (candidates.length === 0) {
          await addRawAudioCandidates();
        }

        if (candidates.length === 0) {
          throw new Error('No YouTube audio stream found.');
        }

        let lastErr = null;
        for (let aIdx = 0; aIdx < candidates.length; aIdx++) {
          const cand = candidates[aIdx];
          try {
            if (cand.fetchOptions?.isHls) {
              const hlsMaster = await this.fetchPlaylist(cand.url, null);
              const { HLSParser } = await import(chrome.runtime.getURL('lib/hls-parser.js'));
              const parsed = HLSParser.parse(hlsMaster, cand.url);
              const aTrack = parsed.audioTracks?.[0];
              if (aTrack?.uri || aTrack?.url) {
                const aPlaylistUrl = aTrack.uri || aTrack.url;
                const aText = await this.fetchPlaylist(aPlaylistUrl, null);
                const aParsed = HLSParser.parse(aText, aPlaylistUrl);
                if (aParsed.segments?.length > 0) {
                  const dl = new SegmentDownloader({
                    concurrency: 6,
                    onProgress: (p) => this.reportProgress(Math.round(10 + p.percent * 0.8), `Audio: ${p.completed}/${p.total}`, p.speedLabel)
                  });
                  dl.abortController = this.abortController;
                  const res = await dl.downloadAll(aParsed.segments, aParsed.initSegment || null);
                  const outBuf = aParsed.initSegment
                    ? FMP4ToMP4Converter.extractAudioOnly(Transmuxer.mergeToArrayBuffer(res.init, res.segments))
                    : await TSToMP4Converter.convertMuxToArrayBuffer(null, res.segments);
                  this.reportProgress(96, 'Embedding thumbnail & saving audio...', '');
                  await this._saveAudioBuffer(outBuf, audioFilename, 'audio/mp4');
                  this.reportStatus('complete', 'Audio saved!');
                  return;
                }
              }
            }

            let audioBuf;
            if (cand.isSabrAudio) {
              const sCfg = cand.sabr;
              const vidId = cand.videoId || this.item.youtubeId || YouTubeDownloader._extractVideoId(targetWatchUrl);
              await YouTubeDownloader._setClientHeaders({
                origin: cand.fetchOptions?.origin || 'https://www.youtube.com',
                referer: cand.fetchOptions?.referer || 'https://www.youtube.com/',
              });
              const sPot = sCfg.poToken || await YouTubeDownloader.ensurePoToken(vidId, this.item.visitorData || null, this.item.poToken || null) || YouTubeDownloader.createColdStartToken(vidId || 'dQw4w9WgXcQ');
              const sabrOut = await SabrDownloader.download({
                serverAbrStreamingUrl: sCfg.serverAbrStreamingUrl,
                videoPlaybackUstreamerConfig: sCfg.videoPlaybackUstreamerConfig,
                videoId: vidId,
                audioFormat: sCfg.sabrAudioFormat,
                poToken: sPot,
                clientInfo: sCfg.clientInfo,
                audioOnly: true,
                signal: this.abortController.signal,
                onMintPoToken: async (spsStatus) => {
                  const minted = await YouTubeDownloader.ensurePoToken(vidId, this.item.visitorData || null, null, spsStatus === 3);
                  return minted || (spsStatus === 2 ? YouTubeDownloader.createColdStartToken(vidId || 'dQw4w9WgXcQ') : null);
                },
                onProgress: (p) => this.reportProgress(Math.round(10 + p.percent * 0.8), `Audio SABR: ${p.sizeLabel}`, p.speedLabel),
              });
              audioBuf = sabrOut.audioBuffer;
            } else {
              audioBuf = await YouTubeDownloader.downloadStreamBuffer(
                cand.url,
                (p) => this.reportProgress(Math.round(10 + p.percent * 0.8), `Audio: ${p.sizeLabel}`, p.speedLabel),
                this.abortController.signal,
                cand.fetchOptions
              );
            }
            const fmt = WASMMuxer.detectFormat(audioBuf);
            const isWebm = fmt === 'webm' || (!cand.isSabrAudio && (cand.url.includes('mime=audio%2Fwebm') || cand.url.includes('mime=audio/webm'))) || Boolean(cand.sabr?.sabrAudioFormat?.mimeType?.includes('webm'));
            if (!isWebm && fmt === 'mp4') {
              const boxes = WASMMuxer.parseBoxes(new Uint8Array(audioBuf));
              if (boxes.some(b => b.type === 'moof')) {
                this.reportProgress(92, 'Finalizing M4A...', '');
                audioBuf = FMP4ToMP4Converter.extractAudioOnly(audioBuf);
              }
            }
            const outExt = isWebm ? '.webm' : '.m4a';
            const outName = rawBase + outExt;
            const outMime = isWebm ? 'audio/webm' : 'audio/mp4';
            this.reportProgress(97, isWebm ? 'Saving audio...' : 'Embedding thumbnail & saving audio...', '');
            await this._saveAudioBuffer(audioBuf, outName, outMime);
            this.reportStatus('complete', 'Audio saved!');
            return;
          } catch (e) {
            if (e.name === 'AbortError' || this.abortController.signal.aborted) throw e;
            lastErr = e;
            if (!rawAudioResolved) await addRawAudioCandidates();
          }
        }
        throw lastErr || new Error('YouTube audio download failed.');
      } finally {
        await YouTubeDownloader._clearClientHeaders();
      }
    }

    // ─── 2. Direct Progressive Audio / Video File ─────────────────────
    const audioIndex = this.options.audioIndex !== undefined ? parseInt(this.options.audioIndex, 10) : 0;
    const audioRendition = this.item.audioRenditions?.[audioIndex] || this.item.audioRenditions?.[0] || null;
    if (!audioRendition && this.item.streamType === 'direct' && (!this.item.variants || this.item.variants.length === 0)) {
      this.reportProgress(10, 'Downloading audio track...', '');
      const resp = await fetch(this.item.url, { signal: this.abortController.signal, credentials: 'include' });
      if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
      const buf = await resp.arrayBuffer();
      const fmt = WASMMuxer.detectFormat(buf);
      if (fmt === 'mp4') {
        const boxes = WASMMuxer.parseBoxes(new Uint8Array(buf));
        if (boxes.some(b => b.type === 'moov')) {
          const outBuf = FMP4ToMP4Converter.extractAudioOnly(buf);
          await this._saveAudioBuffer(outBuf, audioFilename, 'audio/mp4');
          this.reportStatus('complete', 'Audio saved!');
          return;
        }
      }
      const extMatch = (this.item.mimeType || '').includes('mp3') ? '.mp3' : (this.item.mimeType || '').includes('webm') ? '.webm' : '.m4a';
      const outMime = this.item.mimeType || 'audio/mp4';
      await this._saveAudioBuffer(buf, rawBase + extMatch, outMime);
      this.reportStatus('complete', 'Audio saved!');
      return;
    }

    // ─── 3. Separate Audio Rendition (HLS/DASH) ───────────────────────
    if (audioRendition) {
      let audioSegments = audioRendition.segments;
      let audioInitUrl = audioRendition.initUrl;
      const aUrl = audioRendition.url || audioRendition.uri;

      if ((!audioSegments || audioSegments.length === 0) && aUrl && (audioRendition.isDash || audioRendition.isDirect || this.item.source === 'instagram')) {
        this.reportProgress(15, 'Downloading audio track...', '');
        const resp = await fetch(aUrl, { signal: this.abortController.signal });
        if (!resp.ok) throw new Error(`Audio track failed: HTTP ${resp.status}`);
        let buf = await resp.arrayBuffer();
        const fmt = WASMMuxer.detectFormat(buf);
        if (fmt === 'mp4') {
          buf = FMP4ToMP4Converter.extractAudioOnly(buf);
        } else if (fmt === 'ts') {
          buf = await TSToMP4Converter.convertMuxToArrayBuffer(null, [buf]);
        }
        await this._saveAudioBuffer(buf, audioFilename, 'audio/mp4');
        this.reportStatus('complete', 'Audio saved!');
        return;
      }

      if ((!audioSegments || audioSegments.length === 0) && aUrl) {
        this.reportProgress(8, 'Fetching audio playlist...', '');
        const text = await this.fetchPlaylist(aUrl, referer);
        const { HLSParser } = await import(chrome.runtime.getURL('lib/hls-parser.js'));
        const parsed = HLSParser.parse(text, aUrl);
        if (parsed.segments?.length > 0) {
          audioSegments = parsed.segments;
          audioInitUrl = parsed.initSegment || null;
        } else if (parsed.variants?.[0]) {
          const vUrl = parsed.variants[0].url || parsed.variants[0].uri;
          const vParsed = HLSParser.parse(await this.fetchPlaylist(vUrl, referer), vUrl);
          audioSegments = vParsed.segments;
          audioInitUrl = vParsed.initSegment || null;
        }
      }
      if (!audioSegments || audioSegments.length === 0) {
        throw new Error('No audio segments found in audio rendition.');
      }

      const dl = new SegmentDownloader({
        concurrency: 8,
        referer,
        onProgress: (p) => this.reportProgress(Math.round(10 + p.percent * 0.78), `Audio: ${p.completed}/${p.total}`, p.speedLabel)
      });
      dl.abortController = this.abortController;
      const res = await dl.downloadAll(audioSegments, audioInitUrl || null);
      this.reportProgress(90, 'Converting audio to M4A...', '');
      const fmt = Transmuxer.detectFormat(res.init, res.segments[0]);
      const outBuf = (fmt === 'ts' && !res.init)
        ? await TSToMP4Converter.convertMuxToArrayBuffer(null, res.segments, (p) => this.reportProgress(Math.round(90 + p * 8), 'Converting audio to M4A...', ''))
        : FMP4ToMP4Converter.extractAudioOnly(Transmuxer.mergeToArrayBuffer(res.init, res.segments), (p) => this.reportProgress(Math.round(90 + p * 8), 'Finalizing M4A...', ''));
      await this._saveAudioBuffer(outBuf, audioFilename, 'audio/mp4');
      this.reportStatus('complete', 'Audio saved!');
      return;
    }

    // ─── 4. Muxed Stream without Separate Audio Track (e.g. Wistia MPEG-TS HLS) ─
    // Pick smallest variant (least video overhead while retaining identical audio track)
    let segments = null;
    let initUrl = null;
    let targetUrl = this.item.url;
    if (this.item.variants?.length > 0) {
      const variants = [...this.item.variants].sort((a, b) => (a.bandwidth || 0) - (b.bandwidth || 0));
      const smallVar = variants[0];
      targetUrl = smallVar.url || smallVar.uri;
      segments = smallVar.segments;
      initUrl = smallVar.initUrl;
    } else if (this.item.segments?.length > 0) {
      segments = this.item.segments;
      initUrl = this.item.initUrl;
    }
    if (!segments || segments.length === 0) {
      this.reportProgress(8, 'Parsing stream for audio...', '');
      const text = await this.fetchPlaylist(targetUrl, referer);
      const { HLSParser } = await import(chrome.runtime.getURL('lib/hls-parser.js'));
      const parsed = HLSParser.parse(text, targetUrl);
      if (parsed.audioTracks?.length > 0) {
        const aUrl = parsed.audioTracks[0].uri || parsed.audioTracks[0].url;
        if (aUrl) {
          const aParsed = HLSParser.parse(await this.fetchPlaylist(aUrl, referer), aUrl);
          segments = aParsed.segments;
          initUrl = aParsed.initSegment || null;
        }
      }
      if (!segments?.length) {
        if (parsed.segments?.length > 0) {
          segments = parsed.segments;
          initUrl = parsed.initSegment || null;
        } else if (parsed.variants?.length > 0) {
          const lowest = [...parsed.variants].sort((a, b) => (a.bandwidth || 0) - (b.bandwidth || 0))[0];
          const vParsed = HLSParser.parse(await this.fetchPlaylist(lowest.url, referer), lowest.url);
          segments = vParsed.segments;
          initUrl = vParsed.initSegment || null;
        }
      }
    }
    if (!segments || segments.length === 0) {
      throw new Error('No audio or media segments found.');
    }

    const dl = new SegmentDownloader({
      concurrency: 8,
      referer,
      onProgress: (p) => this.reportProgress(Math.round(10 + p.percent * 0.78), `Extracting audio: ${p.completed}/${p.total}`, p.speedLabel)
    });
    dl.abortController = this.abortController;
    const res = await dl.downloadAll(segments, initUrl);
    this.reportProgress(90, 'Extracting audio track (.m4a)...', '');
    const fmt = Transmuxer.detectFormat(res.init, res.segments[0]);
    const outBuf = (fmt === 'ts' && !res.init)
      ? await TSToMP4Converter.convertMuxToArrayBuffer(null, res.segments, (p) => this.reportProgress(Math.round(90 + p * 8), 'Extracting audio track (.m4a)...', ''))
      : FMP4ToMP4Converter.extractAudioOnly(Transmuxer.mergeToArrayBuffer(res.init, res.segments), (p) => this.reportProgress(Math.round(90 + p * 8), 'Extracting audio track (.m4a)...', ''));
    await this._saveAudioBuffer(outBuf, audioFilename, 'audio/mp4');
    this.reportStatus('complete', 'Audio saved!');
  }
  async downloadStream() {
    // If the stream has separate audio renditions and video variants, delegate to downloadMux
    if (this.item.audioRenditions && this.item.audioRenditions.length > 0 && this.item.variants && this.item.variants.length > 0) {
      console.log('[MediaSniff Offscreen] Stream has separate audio renditions, delegating downloadStream to downloadMux');
      return await this.downloadMux();
    }

    let targetUrl = this.item.url;
    let segments = null;
    let initUrl = null;
    const qualityIndex = this.options.qualityIndex !== undefined ? parseInt(this.options.qualityIndex) : 0;
    if (this.item.variants && this.item.variants.length > 0) {
      const variant = this.item.variants[qualityIndex];
      targetUrl = variant.url;
      segments = variant.segments;
      initUrl = variant.initUrl;
    } else if (this.item.segments && this.item.segments.length > 0) {
      segments = this.item.segments;
      initUrl = this.item.initUrl;
    }
    const referer = this.options.referer || this.item.referer || null;
    if (!segments || segments.length === 0) {
      this.reportProgress(5, 'Parsing stream...', '');
      const text = await this.fetchPlaylist(targetUrl, referer);
      let parsed;
      if (text.trim().startsWith('#EXTM3U')) {
        const { HLSParser } = await import(chrome.runtime.getURL('lib/hls-parser.js'));
        parsed = HLSParser.parse(text, targetUrl);
      } else if (text.trim().startsWith('<') && text.includes('<MPD')) {
        const { DASHParser } = await import(chrome.runtime.getURL('lib/dash-parser.js'));
        parsed = DASHParser.parse(text, targetUrl);
      } else {
        throw new Error('Unknown manifest format');
      }

      if (parsed.audioRenditions && parsed.audioRenditions.length > 0 && parsed.variants && parsed.variants.length > 0) {
        console.log('[MediaSniff Offscreen] Parsed manifest has separate audio renditions, delegating to downloadMux');
        this.item.audioRenditions = parsed.audioRenditions;
        this.item.variants = parsed.variants;
        return await this.downloadMux();
      }

      if (parsed.type === 'media' || (parsed.segments && parsed.segments.length > 0)) {
        segments = parsed.segments;
        initUrl = parsed.initSegment || null;
      } else if (parsed.variants && parsed.variants.length > 0) {
        const firstVariant = parsed.variants[0];
        const text2 = await this.fetchPlaylist(firstVariant.url, referer);
        const parsed2 = HLSParser.parse(text2, firstVariant.url);
        segments = parsed2.segments;
        initUrl = parsed2.initSegment || null;
      }
    }
    if (!segments || segments.length === 0) {
      throw new Error('No segments found');
    }
    this.downloader = new SegmentDownloader({
      concurrency: 8,
      referer,
      onProgress: (p) => {
        this.reportProgress(
          p.percent,
          `Downloading chunks: ${p.completed}/${p.total}`,
          p.speedLabel
        );
      }
    });
    this.downloader.abortController = this.abortController; // share abort controller
    const result = await this.downloader.downloadAll(segments, initUrl);
    this.reportProgress(90, 'Assembling video...', '');
    const format = Transmuxer.detectFormat(result.init, result.segments[0]);

    let finalBlob;
    let finalFilename = this.options.filename || 'download';

    if (format === 'ts') {
      // MPEG-TS segments: Transmux H.264 video and AAC audio from TS
      // into a standard ISO BMFF MP4 container (.mp4).
      this.reportProgress(92, 'Converting MPEG-TS to MP4...', '');
      try {
        finalBlob = TSToMP4Converter.convert(result.segments, (progress) => {
          const overall = Math.round(92 + progress * 0.06);
          this.reportProgress(overall, 'Converting MPEG-TS to MP4...', '');
        });
      } catch (convErr) {
        console.error('[MediaSniff Offscreen] TSToMP4Converter failed:', convErr);
        throw new Error('Transmuxing MPEG-TS to MP4 failed: ' + convErr.message);
      }
      // Ensure .mp4 extension
      finalFilename = finalFilename.replace(/\.[^.]+$/, '') + '.mp4';
    } else if (this.options.embedMkv && (this.options.subIndices?.length > 0 || this.options.embedSub)) {
      const subs = await this._fetchSelectedSubtitles(this.options.subIndices, referer);
      const subWarn = (Array.isArray(this.options.subIndices) && this.options.subIndices.length > 0 && subs.length === 0)
        ? ' (warning: captions unavailable)'
        : '';
      if (subs.length > 0) {
        this.reportProgress(92, 'Muxing MKV with subtitles...', '');
        const mkv = MKVMuxer.muxToBlob({
          video: { init: result.init, segments: result.segments },
          audios: [],
          subtitles: subs
        }, (p) => this.reportProgress(Math.round(92 + p * 0.06), 'Muxing MKV with subtitles...', ''));
        result.segments.length = 0;
        if (mkv.totalBytes > 1.9 * 1024 * 1024 * 1024) {
          throw new RangeError('Output exceeds browser 2 GB Blob save limit');
        }
        finalBlob = mkv.blob;
        finalFilename = finalFilename.replace(/\.[^.]+$/, '') + '.mkv';
        await this.triggerSave(finalBlob, finalFilename);
        this.reportStatus('complete', 'Complete!');
        return;
      }
      // Fall through to standard MP4 if no subtitle text loaded
      const res = FMP4ToMP4Converter.convertToBlob({ init: result.init, segments: result.segments }, null, (progress) => {
        this.reportProgress(Math.round(92 + progress * 0.06), 'Building MP4 container...', '');
      });
      result.segments.length = 0;
      if (res.totalBytes > 1.9 * 1024 * 1024 * 1024) {
        throw new RangeError('Output exceeds browser 2 GB Blob save limit');
      }
      finalBlob = res.blob;
      if (!/\.mp4$/i.test(finalFilename)) finalFilename = finalFilename.replace(/\.[^.]+$/, '.mp4');
    } else {
      // fMP4/CMAF segments: use zero-copy Blob assembly without allocating giant contiguous ArrayBuffers
      this.reportProgress(92, 'Building MP4 container...', '');
      try {
        const res = FMP4ToMP4Converter.convertToBlob({ init: result.init, segments: result.segments }, null, (progress) => {
          const overall = Math.round(92 + progress * 0.06);
          this.reportProgress(overall, 'Building MP4 container...', '');
        });
        result.segments.length = 0;
        if (res.totalBytes > 1.9 * 1024 * 1024 * 1024) {
          throw new RangeError('Output exceeds browser 2 GB Blob save limit');
        }
        finalBlob = res.blob;
      } catch (muxErr) {
        if (muxErr instanceof RangeError || /exceeds.*blob/i.test(muxErr?.message || '')) {
          throw muxErr;
        }
        console.warn('[MediaSniff Offscreen] Low-memory FMP4ToMP4Converter failed, falling back:', muxErr.message);
        try {
          let rawBuffer = Transmuxer.mergeToArrayBuffer(result.init, result.segments);
          finalBlob = await WASMMuxer.mux(rawBuffer, null, (progress) => {
            const overall = Math.round(92 + progress * 0.06);
            this.reportProgress(overall, 'Building MP4 container...', '');
          });
          rawBuffer = null;
        } catch (fallbackErr) {
          finalBlob = Transmuxer.merge(result.init, result.segments);
        }
      }
      // Ensure .mp4 extension
      if (!/\.mp4$/i.test(finalFilename)) {
        finalFilename = finalFilename.replace(/\.[^.]+$/, '.mp4');
      }
    }

    await this.triggerSave(finalBlob, finalFilename);
    this.reportStatus('complete', 'Complete!');
  }
  async downloadMux() {
    const qualityIndex = this.options.qualityIndex !== undefined ? parseInt(this.options.qualityIndex) : 0;
    const audioIndex = this.options.audioIndex !== undefined ? parseInt(this.options.audioIndex) : 0;
    const videoVariant = this.item.variants?.[qualityIndex] || this.item.variants?.[0];
    const audioRendition = this.item.audioRenditions?.[audioIndex] || this.item.audioRenditions?.[0];
    const referer = this.options.referer || this.item.referer || null;

    // 1. Download video
    this.reportProgress(5, 'Downloading video...', '');
    let videoSegments = videoVariant?.segments;
    let videoInitUrl = videoVariant?.initUrl;
    const videoUrl = videoVariant?.url || videoVariant?.uri;
    const isHls = this.item.streamType === 'hls' || this.item.type === 'hls' || Boolean(videoVariant?.isHls);

    // Direct stream track muxing (e.g. Instagram DASH single-file tracks, NEVER for HLS streams)
    if (!isHls && (!videoSegments || videoSegments.length === 0) && videoUrl && (videoVariant.isDash || videoVariant.isDirect || this.item.source === 'instagram')) {
      this.reportProgress(10, 'Downloading video track...', '');
      const respV = await fetch(videoUrl, { signal: this.abortController?.signal });
      if (!respV.ok) throw new Error(`Failed to download video track: ${respV.status}`);
      let videoBuffer = await respV.arrayBuffer();

      // Content sniffing: verify videoBuffer is not an HLS playlist starting with #EXTM3U
      const headerStr = new TextDecoder('utf-8').decode(new Uint8Array(videoBuffer.slice(0, 15)));
      if (headerStr.startsWith('#EXTM3U')) {
        const textV = new TextDecoder('utf-8').decode(videoBuffer);
        const { HLSParser } = await import(chrome.runtime.getURL('lib/hls-parser.js'));
        const parsedV = HLSParser.parse(textV, videoUrl);
        if (parsedV.segments && parsedV.segments.length > 0) {
          videoSegments = parsedV.segments;
          videoInitUrl = parsedV.initSegment || null;
        }
      } else {
        let audioBuffer = null;
        const directAudioUrl = audioRendition?.url || audioRendition?.uri;
        if (directAudioUrl) {
          this.reportProgress(50, 'Downloading audio track...', '');
          const respA = await fetch(directAudioUrl, { signal: this.abortController?.signal });
          if (!respA.ok) throw new Error(`Failed to download audio track: HTTP ${respA.status}`);
          audioBuffer = await respA.arrayBuffer();
        }
        if (audioRendition && (!audioBuffer || audioBuffer.byteLength === 0)) {
          throw new Error('Audio download failed: unable to fetch audio track for muxing.');
        }

        this.reportProgress(80, 'Muxing tracks (WASM)...', '');
        const muxedBuf = await WASMMuxer.muxToArrayBuffer(videoBuffer, audioBuffer, (progress) => {
          const overall = Math.round(80 + progress * 0.15);
          this.reportProgress(overall, 'Muxing tracks (WASM)...', '');
        });
        videoBuffer = null;
        audioBuffer = null;

        const val = WASMMuxer.validateMP4(new Uint8Array(muxedBuf), !!audioRendition);
        if (!val.valid) {
          throw new Error(`Generated MP4 validation failed: ${val.error}`);
        }

        let muxFilename = this.options.filename || 'download.mp4';
        muxFilename = muxFilename.replace(/\.[^.]+$/, '') + '.mp4';
        await this.triggerSave(new Blob([muxedBuf], { type: 'video/mp4' }), muxFilename);
        this.reportStatus('complete', 'Complete!');
        return;
      }
    }

    if ((!videoSegments || videoSegments.length === 0) && videoUrl) {
      this.reportProgress(6, 'Fetching video playlist...', '');
      const textV = await this.fetchPlaylist(videoUrl, referer);
      const { HLSParser } = await import(chrome.runtime.getURL('lib/hls-parser.js'));
      const parsedV = HLSParser.parse(textV, videoUrl);
      if (parsedV.segments && parsedV.segments.length > 0) {
        videoSegments = parsedV.segments;
        videoInitUrl = parsedV.initSegment || null;
      } else if (parsedV.variants && parsedV.variants.length > 0) {
        const vFirst = parsedV.variants[0];
        const vFirstUrl = vFirst.url || vFirst.uri;
        const vText2 = await this.fetchPlaylist(vFirstUrl, referer);
        const vParsed2 = HLSParser.parse(vText2, vFirstUrl);
        videoSegments = vParsed2.segments;
        videoInitUrl = vParsed2.initSegment || null;
      }
    }

    if (!videoSegments || videoSegments.length === 0) {
      throw new Error('No video segments found');
    }
    const videoDownloader = new SegmentDownloader({
      concurrency: 8,
      referer,
      onProgress: (p) => {
        const overall = Math.round(p.percent * 0.4);
        this.reportProgress(overall, `Video: ${p.completed}/${p.total}`, p.speedLabel);
      }
    });
    videoDownloader.abortController = this.abortController;
    let videoResult = await videoDownloader.downloadAll(videoSegments, videoInitUrl);
    const vFragCheck = StreamValidator.validateFragments(videoSegments, videoResult.segments, 'video');
    if (!vFragCheck.valid) {
      throw new Error(vFragCheck.error);
    }
    let drmDetected = false;
    if (videoResult.init) {
      const vInitCheck = StreamValidator.validateInitSegment(videoResult.init);
      if (!vInitCheck.valid) {
        console.warn('[MediaSniff Offscreen] Video init segment warning:', vInitCheck.error);
      } else if (vInitCheck.protectionBoxes.length > 0) {
        drmDetected = true;
        console.warn('[MediaSniff Offscreen] DRM protection boxes detected in video init:', vInitCheck.protectionBoxes);
      }
    }
    const codecCheck = StreamValidator.validateCodecCompatibility(videoVariant?.codecs || '', audioRendition?.codecs || '', 'mp4');
    if (codecCheck.warnings.length > 0) {
      console.warn('[MediaSniff Offscreen] Track codec warning:', codecCheck.warnings.join(' '));
    }
    const videoDetectedFmt = Transmuxer.detectFormat(videoResult.init, videoResult.segments[0]);
    let videoBuffer = null;
    // Keep fMP4 segment arrays unmerged to avoid multi-GB contiguous ArrayBuffer allocation
    const videoIsFmp4Segments = videoDetectedFmt === 'mp4' && (
      Boolean(videoResult.init) ||
      (videoResult.segments[0] && WASMMuxer.parseBoxes(new Uint8Array(videoResult.segments[0])).some(b => b.type === 'moof'))
    );
    const extraAudioIndices = (Array.isArray(this.options.audioIndices) && this.options.audioIndices.length > 0)
      ? this.options.audioIndices
      : (audioRendition ? [audioIndex] : []);
    const wantsMkv = Boolean(
      this.options.embedMkv ||
      extraAudioIndices.length > 1 ||
      /\.mkv$/i.test(this.options.filename || '') ||
      videoDetectedFmt === 'webm'
    );

    if (wantsMkv && !drmDetected) {
      const subs = await this._fetchSelectedSubtitles(this.options.subIndices, referer);
      const subWarn = (Array.isArray(this.options.subIndices) && this.options.subIndices.length > 0 && subs.length === 0)
        ? ' (warning: captions unavailable)'
        : '';
      const audioInputs = [];
      for (let k = 0; k < extraAudioIndices.length; k++) {
        const aIdx = extraAudioIndices[k];
        const r = this.item.audioRenditions?.[aIdx];
        if (!r) continue;
        const span = Math.round(30 / extraAudioIndices.length);
        const startPct = 40 + k * span;
        const dlA = await this._downloadAudioRenditionData(r, referer, startPct, span);
        if (dlA.hasDrm) drmDetected = true;
        let aBufOrSegs;
        if (dlA.isTs) {
          aBufOrSegs = await TSToMP4Converter.convertToArrayBuffer(dlA.audioResult.segments);
        } else {
          aBufOrSegs = { init: dlA.audioResult.init, segments: dlA.audioResult.segments };
        }
        audioInputs.push({
          buffer: aBufOrSegs,
          language: r.language || 'und',
          name: r.name || r.language || `Audio ${k + 1}`
        });
      }

      this.reportProgress(76, 'Preparing video track for MKV...', '');
      const vInputForMkv = (videoDetectedFmt === 'ts')
        ? await TSToMP4Converter.convertToArrayBuffer(videoResult.segments)
        : { init: videoResult.init, segments: videoResult.segments };

      this.reportProgress(82, 'Muxing Matroska (.mkv) with captions & audio...', '');
      const mkv = MKVMuxer.muxToBlob({
        video: vInputForMkv,
        audios: audioInputs,
        subtitles: subs
      }, (p) => this.reportProgress(Math.round(82 + p * 0.15), 'Muxing Matroska (.mkv)...', ''));

      videoResult.segments.length = 0;
      videoResult = null;
      if (mkv.totalBytes > 1.9 * 1024 * 1024 * 1024) {
        throw new RangeError('Output exceeds browser 2 GB Blob save limit');
      }

      this.reportProgress(98, 'Saving MKV...', '');
      const mkvName = (this.options.filename || 'download.mkv').replace(/\.[^.]+$/, '') + '.mkv';
      await this.triggerSave(mkv.blob, mkvName);
      this.reportStatus('complete', `Complete!${subWarn}`);
      return;
      await this.triggerSave(mkv.blob, mkvName);
      this.reportStatus('complete', 'Complete!');
      return;
    }

    // 2. Download audio (single track MP4/TS fast path)
    this.reportProgress(40, 'Downloading audio...', '');
    let audioSegments = audioRendition?.segments;
    let audioInitUrl = audioRendition?.initUrl;
    const audioUrl = audioRendition?.url || audioRendition?.uri;

    // If audio rendition is required, fetch audio playlist if segments or initUrl are missing
    if ((!audioSegments || audioSegments.length === 0 || !audioInitUrl) && audioUrl) {
      this.reportProgress(41, 'Fetching audio playlist...', '');
      try {
        const text = await this.fetchPlaylist(audioUrl, referer);
        const { HLSParser } = await import(chrome.runtime.getURL('lib/hls-parser.js'));
        const parsed = HLSParser.parse(text, audioUrl);
        if (parsed.segments && parsed.segments.length > 0) {
          audioSegments = parsed.segments;
          audioInitUrl = parsed.initSegment || null;
        } else if (parsed.variants && parsed.variants.length > 0) {
          const aFirst = parsed.variants[0];
          const aFirstUrl = aFirst.url || aFirst.uri;
          const aText2 = await this.fetchPlaylist(aFirstUrl, referer);
          const aParsed2 = HLSParser.parse(aText2, aFirstUrl);
          audioSegments = aParsed2.segments;
          audioInitUrl = aParsed2.initSegment || null;
        }
      } catch (aErr) {
        console.error('[MediaSniff Offscreen] Failed to fetch audio playlist:', aErr);
        throw new Error('Audio playlist fetch failed: ' + aErr.message);
      }
    }

    // Fail immediately if required audio rendition has no segments
    if (audioRendition && (!audioSegments || audioSegments.length === 0)) {
      throw new Error('Audio download failed: no audio segments found in playlist for required audio rendition.');
    }

    // Determine whether the audio rendition is MPEG-TS or fMP4/CMAF
    // Prefer playlist/container metadata, and probe first segment's magic bytes where necessary
    let isFmp4 = !!audioInitUrl;
    let isTs = false;
    let preloadedFirstSegment = null;

    const renditionContainer = (audioRendition?.container || audioRendition?.mimeType || '').toLowerCase();
    if (renditionContainer.includes('mp2t') || renditionContainer.includes('ts')) {
      isTs = true;
      isFmp4 = false;
    } else if (renditionContainer.includes('mp4') || renditionContainer.includes('cmaf')) {
      isFmp4 = true;
      isTs = false;
    }

    const audioDownloader = new SegmentDownloader({
      concurrency: 8,
      referer,
      onProgress: (p) => {
        const overall = Math.round(40 + p.percent * 0.3);
        this.reportProgress(overall, `Audio: ${p.completed}/${p.total}`, p.speedLabel);
      }
    });
    audioDownloader.abortController = this.abortController;

    // If still undetermined, probe the first segment's magic bytes
    if (!isFmp4 && !isTs && audioSegments && audioSegments.length > 0) {
      const firstSeg = audioSegments[0];
      const firstSegUrl = typeof firstSeg === 'string' ? firstSeg : firstSeg?.url;
      const firstSegByteRange = typeof firstSeg === 'object' ? (firstSeg.byteRange || firstSeg.encryption?.byteRange) : null;
      try {
        preloadedFirstSegment = await audioDownloader.fetchWithRetry(firstSegUrl, firstSegByteRange);
        if (preloadedFirstSegment && preloadedFirstSegment.byteLength >= 4) {
          const u8 = new Uint8Array(preloadedFirstSegment);
          const v = new DataView(preloadedFirstSegment);
          let b4 = '';
          if (preloadedFirstSegment.byteLength >= 8) {
            b4 = String.fromCharCode(v.getUint8(4), v.getUint8(5), v.getUint8(6), v.getUint8(7));
          }
          if (b4 === 'styp' || b4 === 'moof' || b4 === 'ftyp' || b4 === 'moov' || b4 === 'emsg' || b4 === 'prft') {
            isFmp4 = true;
            isTs = false;
          } else if (u8[0] === 0x47 || (u8[0] === 0xFF && (u8[1] & 0xF0) === 0xF0)) {
            isTs = true;
            isFmp4 = false;
          } else {
            const detected = WASMMuxer.detectFormat(preloadedFirstSegment);
            if (detected === 'mp4') {
              isFmp4 = true;
              isTs = false;
            } else {
              isTs = true;
              isFmp4 = false;
            }
          }
        }
      } catch (probeErr) {
        console.warn('[MediaSniff Offscreen] Failed probing first audio segment:', probeErr);
      }
    }

    console.log('[MediaSniff Offscreen] Audio rendition format detected:', {
      isFmp4,
      isTs,
      hasAudioInitUrl: !!audioInitUrl,
      renditionContainer
    });

    // For fMP4/CMAF audio, require #EXT-X-MAP
    if (audioRendition && isFmp4 && !audioInitUrl) {
      throw new Error('Audio initialization segment URL (EXT-X-MAP) is required but missing from fMP4/CMAF audio playlist.');
    }

    let audioResult = null;
    let audioBuffer = null;
    if (audioSegments && audioSegments.length > 0) {
      audioResult = await audioDownloader.downloadAll(audioSegments, isFmp4 ? audioInitUrl : null, preloadedFirstSegment);
      const aFragCheck = StreamValidator.validateFragments(audioSegments, audioResult.segments, 'audio');
      if (!aFragCheck.valid) {
        throw new Error(aFragCheck.error);
      }
      if (audioResult.init) {
        const aInitCheck = StreamValidator.validateInitSegment(audioResult.init);
        if (!aInitCheck.valid) {
          console.warn('[MediaSniff Offscreen] Audio init segment warning:', aInitCheck.error);
        } else if (aInitCheck.protectionBoxes.length > 0) {
          drmDetected = true;
          console.warn('[MediaSniff Offscreen] DRM protection boxes detected in audio init:', aInitCheck.protectionBoxes);
        }
      }

      // For fMP4/CMAF audio, require audioResult.init
      if (audioRendition && isFmp4 && (!audioResult || !audioResult.init || audioResult.init.byteLength === 0)) {
        throw new Error('Audio initialization segment download failed: audioResult.init is missing or empty for fMP4/CMAF audio.');
      }

      if (videoDetectedFmt === 'ts' && (isTs || !audioRendition)) {
        // Fast low-memory TS+TS path: avoid contiguous videoBuffer, audioBuffer, and muxedBuffer allocations
        const vSegs = videoResult.segments;
        const aSegs = audioResult ? audioResult.segments : null;
        videoResult = null;
        audioResult = null;
        if (audioRendition && (!aSegs || aSegs.length === 0)) {
          throw new Error('Audio download failed: merged TS audio buffer is empty.');
        }
        this.reportProgress(75, 'Muxing TS tracks to MP4...', '');
        const muxedBlob = TSToMP4Converter.convertMux(vSegs, aSegs, (progress) => {
          const overall = Math.round(75 + progress * 0.20);
          this.reportProgress(overall, 'Muxing TS tracks to MP4...', '');
        });
        vSegs.length = 0;
        if (aSegs) aSegs.length = 0;

        if (this.options.embedSub && this.item.subtitles?.length > 0) {
          this.reportProgress(96, 'Downloading subtitle...', '');
          const subUrl = this.item.subtitles[0].url;
          const subResp = await fetch(subUrl, { signal: this.abortController.signal });
          const subBlob = await subResp.blob();
          const subName = this.options.filename.replace(/\.[^.]+$/, '') + '.' + (this.item.subtitles[0].format || 'vtt');
          await this.triggerSave(subBlob, subName);
        }

        this.reportProgress(98, 'Saving video...', '');
        const muxFilename = (this.options.filename || 'download.mp4').replace(/\.[^.]+$/, '') + '.mp4';
        await this.triggerSave(muxedBlob, muxFilename);
        this.reportStatus('complete', 'Complete!');
        return;
      }

      if (videoIsFmp4Segments && (!audioRendition || isFmp4)) {
        // Zero-copy fMP4+fMP4 Blob path: eliminates both videoBuffer and output ArrayBuffer giant allocations!
        this.reportProgress(78, 'Muxing tracks (streaming MP4)...', '');
        try {
          const aInput = audioResult ? { init: audioResult.init, segments: audioResult.segments } : null;
          const vInput = { init: videoResult.init, segments: videoResult.segments };
          const conv = FMP4ToMP4Converter.convertToBlob(vInput, aInput, (progress) => {
            const overall = Math.round(78 + progress * 0.17);
            this.reportProgress(overall, 'Muxing tracks (streaming MP4)...', '');
          });
          videoResult.segments.length = 0;
          if (audioResult?.segments) audioResult.segments.length = 0;
          videoResult = null;
          audioResult = null;

          if (conv.totalBytes > 1.9 * 1024 * 1024 * 1024) {
            throw new RangeError('Output exceeds browser 2 GB Blob save limit');
          }

          if (this.options.embedSub && this.item.subtitles?.length > 0) {
            this.reportProgress(96, 'Downloading subtitle...', '');
            const subUrl = this.item.subtitles[0].url;
            const subResp = await fetch(subUrl, { signal: this.abortController.signal });
            const subBlob = await subResp.blob();
            const subName = this.options.filename.replace(/\.[^.]+$/, '') + '.' + (this.item.subtitles[0].format || 'vtt');
            await this.triggerSave(subBlob, subName);
          }

          this.reportProgress(98, 'Saving video...', '');
          const muxFilename = (this.options.filename || 'download.mp4').replace(/\.[^.]+$/, '') + '.mp4';
          await this.triggerSave(conv.blob, muxFilename);
          if (drmDetected) {
            this.reportStatus('complete', 'Saved (DRM-encrypted stream — unplayable without DRM license)');
          } else {
            this.reportStatus('complete', 'Complete!');
          }
          return;
        } catch (fmp4Err) {
          if (fmp4Err instanceof RangeError || /exceeds.*blob/i.test(fmp4Err?.message || '')) {
            throw fmp4Err;
          }
          console.warn('[MediaSniff Offscreen] Direct chunked fMP4 mux fallback to WASMMuxer:', fmp4Err.message);
        }
      }

      if (audioResult && audioResult.segments && audioResult.segments.length > 0) {
        audioBuffer = Transmuxer.mergeToArrayBuffer(audioResult.init, audioResult.segments);
      }
      audioResult = null;
    }

    if (!videoBuffer && videoResult) {
      videoBuffer = Transmuxer.mergeToArrayBuffer(videoResult.init, videoResult.segments);
      videoResult = null;
    }

    // For fMP4/CMAF audio, retain the existing merged-buffer moov/moof/mdat validation
    if (audioRendition && isFmp4) {
      if (!audioBuffer || audioBuffer.byteLength === 0) {
        throw new Error('Audio download failed: merged audio buffer is empty.');
      }
      const audioBoxes = WASMMuxer.parseBoxes ? WASMMuxer.parseBoxes(new Uint8Array(audioBuffer)) : [];
      const hasMoov = audioBoxes.some(b => b.type === 'moov');
      const hasMoof = audioBoxes.some(b => b.type === 'moof');
      const hasMdat = audioBoxes.some(b => b.type === 'mdat');

      console.log('[fMP4 Audio Verification]', {
        audioBytes: audioBuffer.byteLength,
        hasMoov,
        hasMoof,
        hasMdat,
        boxCount: audioBoxes.length,
        boxTypes: audioBoxes.map(b => b.type)
      });

      if (!hasMoov) {
        throw new Error('Audio buffer verification failed: missing moov box in merged audio buffer.');
      }
      if (!hasMoof || !hasMdat) {
        throw new Error('Audio buffer verification failed: missing moof or mdat fragment box in merged audio buffer.');
      }
    } else if (audioRendition && isTs) {
      if (!audioBuffer || audioBuffer.byteLength === 0) {
        throw new Error('Audio download failed: merged TS audio buffer is empty.');
      }
      console.log('[MPEG-TS Audio Verification]', {
        audioBytes: audioBuffer.byteLength,
        isTs: true
      });
    }
    console.log('[MediaSniff Mux] Final buffers:', {
      videoBytes: videoBuffer.byteLength,
      audioBytes: audioBuffer?.byteLength || 0,
      videoFormat: WASMMuxer.detectFormat(videoBuffer),
      audioFormat: audioBuffer ? WASMMuxer.detectFormat(audioBuffer) : null
    });
    this.reportProgress(75, 'Muxing tracks (WASM)...', '');
    let muxedBuffer = await WASMMuxer.muxToArrayBuffer(videoBuffer, audioBuffer, (progress) => {
      const overall = Math.round(75 + progress * 0.20);
      this.reportProgress(overall, 'Muxing tracks (WASM)...', '');
    });
    videoBuffer = null;
    audioBuffer = null;
    // 4. Subtitle auto-embed if requested
    if (this.options.embedSub && this.item.subtitles?.length > 0) {
      this.reportProgress(96, 'Downloading subtitle...', '');
      const subUrl = this.item.subtitles[0].url;
      const subResp = await fetch(subUrl, { signal: this.abortController.signal });
      const subBlob = await subResp.blob();
      const subName = this.options.filename.replace(/\.[^.]+$/, '') + '.' + (this.item.subtitles[0].format || 'vtt');
      await this.triggerSave(subBlob, subName);
    }
    // 5. Save video — detect actual output format and fix extension
    this.reportProgress(98, 'Saving video...', '');
    let muxFilename = this.options.filename;
    let outputFormat = WASMMuxer.detectFormat(muxedBuffer);
    if (outputFormat === 'ts') {
      try {
        const mp4Buf = await TSToMP4Converter.convertToArrayBuffer([muxedBuffer]);
        muxedBuffer = mp4Buf;
        outputFormat = 'mp4';
      } catch (convErr) {
        console.error('[MediaSniff Offscreen] TS-to-MP4 conversion in downloadMux failed:', convErr);
        throw new Error('Converting muxed TS to MP4 failed: ' + convErr.message);
      }
    }
    const val = WASMMuxer.validateMP4(new Uint8Array(muxedBuffer), !!audioRendition);
    if (!val.valid) {
      throw new Error(`Generated MP4 validation failed: ${val.error}`);
    }

    muxFilename = muxFilename.replace(/\.[^.]+$/, '') + '.mp4';
    await this.triggerSave(new Blob([muxedBuffer], { type: 'video/mp4' }), muxFilename);
    if (drmDetected || val.encrypted) {
      this.reportStatus('complete', 'Saved (DRM-encrypted stream — unplayable without DRM license)');
    } else {
      this.reportStatus('complete', 'Complete!');
    }
  }

  getBestDirectVideoUrl(requestedQuality) {
    const directVideo = this.item.directVideoUrls;
    if (!directVideo) return null;

    // Direct match for requested quality
    const targetHeight = (String(requestedQuality).match(/\d+/) ? parseInt(String(requestedQuality).match(/\d+/)[0], 10) : 1080);
    const targetStr = String(targetHeight);

    if (directVideo[targetStr]) return directVideo[targetStr];
    if (directVideo[requestedQuality]) return directVideo[requestedQuality];

    // Find closest available quality <= requested
    const availableHeights = Object.keys(directVideo)
      .map(k => parseInt(k, 10))
      .filter(h => !isNaN(h) && h > 0)
      .sort((a, b) => b - a);

    const matchOrLower = availableHeights.find(h => h <= targetHeight);
    if (matchOrLower && directVideo[String(matchOrLower)]) {
      return directVideo[String(matchOrLower)];
    }

    // Otherwise highest available
    if (availableHeights.length > 0 && directVideo[String(availableHeights[0])]) {
      return directVideo[String(availableHeights[0])];
    }

    return directVideo['default'] || null;
  }

  _isWebmUrl(u) {
    if (!u || typeof u !== 'string') return false;
    return u.includes('mime=video%2Fwebm') || u.includes('mime=video/webm') ||
      u.includes('mime=audio%2Fwebm') || u.includes('mime=audio/webm') ||
      /[?&]itag=(?:249|250|251|242|243|244|247|248|271|278|302|303|308|313|315|335|336|337)(?:&|$)/.test(u);
  }

  getBestDirectAudioUrl(isWebm, strictContainer = false) {
    const directAudio = this.item.directAudioUrls || {};
    const itemAudio = this.item.audioUrl || this.item.audio || null;

    if (isWebm) {
      if (directAudio.webm) return directAudio.webm;
      if (directAudio.default && this._isWebmUrl(directAudio.default)) return directAudio.default;
      if (itemAudio && this._isWebmUrl(itemAudio)) return itemAudio;
      if (!strictContainer) {
        if (directAudio.default) return directAudio.default;
        if (itemAudio) return itemAudio;
        if (directAudio.mp4) return directAudio.mp4;
      }
    } else {
      if (directAudio.mp4) return directAudio.mp4;
      if (directAudio.default && !this._isWebmUrl(directAudio.default)) {
        return directAudio.default;
      }
      if (itemAudio && !this._isWebmUrl(itemAudio)) {
        return itemAudio;
      }
      if (!strictContainer) {
        if (directAudio.default) return directAudio.default;
        if (itemAudio) return itemAudio;
        if (directAudio.webm) return directAudio.webm;
      }
    }

    return null;
  }

  _cleanGoogleVideoUrl(rawUrl) {
    if (!rawUrl || typeof rawUrl !== 'string') return rawUrl;
    try {
      const u = new URL(rawUrl);
      if (!u.hostname.includes('googlevideo.com')) return rawUrl;
      const sparams = new Set((u.searchParams.get('sparams') || '').split(',').map(s => s.trim()).filter(Boolean));
      for (const key of ['range', 'sq', 'rn', 'rbuf']) {
        u.searchParams.delete(key);
      }
      if (!sparams.has('ump')) u.searchParams.delete('ump');
      if (!sparams.has('srfvp')) u.searchParams.delete('srfvp');
      return u.toString();
    } catch (_) {
      return rawUrl;
    }
  }

  async downloadYouTube() {
    console.log('[YT RESOLVE] INPUT', {
      itemId: this.itemId,
      youtubeId: this.item.youtubeId,
      requestedQuality: this.options.ytQuality,
      directVideoKeys: Object.keys(this.item.directVideoUrls || {}),
      hasDirectAudio: !!this.item.directAudioUrls,
      hasRawAdaptive: !!this.item.rawAdaptiveFormats?.length,
      videoUrlPresent: !!this.item.videoUrl,
      audioUrlPresent: !!this.item.audioUrl
    });

    this.reportProgress(0, 'Preparing...', '');
    this.reportProgress(5, 'Resolving YouTube streams...', '');

    const requestedQuality = this.options.ytQuality || '1080';
    const targetHeight = (String(requestedQuality).match(/\d+/) ? parseInt(String(requestedQuality).match(/\d+/)[0], 10) : 1080);
    const targetHeightStr = String(targetHeight);
    const targetWatchUrl = this.item.url || this.item.pageUrl || (this.item.youtubeId ? `https://www.youtube.com/watch?v=${this.item.youtubeId}` : null);

    const candidates = [];
    const seenPairs = new Set();
    const pushCandidate = (cand) => {
      if (!cand) return;
      if (!cand.isSabr) {
        if (!cand.videoUrl) return;
        if (!cand.isCombined && !cand.audioUrl) return;
      } else if (!cand.sabr?.serverAbrStreamingUrl) {
        return;
      }
      const key = cand.isSabr
        ? `sabr:${cand.sabr.sabrVideoFormat?.itag || 0}:${cand.sabr.sabrAudioFormat?.itag || 0}:${cand.sabr.serverAbrStreamingUrl.slice(0, 64)}`
        : `${cand.videoUrl}||${cand.audioUrl || ''}`;
      if (seenPairs.has(key)) return;
      seenPairs.add(key);
      candidates.push(cand);
    };

    const selAudioIdx = this.options.audioIndex !== undefined ? parseInt(this.options.audioIndex, 10) : 0;
    const selRendition = this.item.audioRenditions?.[selAudioIdx] || null;
    const targetAudioLang = this.options.audioLangs?.[0] || selRendition?.language || null;
    const targetAudioTrackId = this.options.audioTrackId || selRendition?.id || null;
    const targetAudioName = selRendition?.name || null;
    const isContainerOnlyChoice = Boolean(
      selRendition?.isContainerChoice ||
      (YouTubeDownloader.isGenericAudioLabel(selRendition?.name) && !selRendition?.id && (!selRendition?.language || selRendition.language === 'und'))
    );
    const wantsNonDefaultAudio = Boolean(
      (!isContainerOnlyChoice && ((targetAudioLang && targetAudioLang !== 'und' && !selRendition?.isDefault) || (targetAudioTrackId && !selRendition?.isDefault))) ||
      (Array.isArray(this.options.audioIndices) && this.options.audioIndices.length > 1)
    );
    let ytFallbackCaptions = [];
    let pendingDirectCaptured = null;
    const deferredSabrBackups = [];
    const enqueueDeferredSabr = () => {
      if (deferredSabrBackups.length === 0) return;
      deferredSabrBackups.sort((a, b) => {
        const rank = (s) => s.includes('VISIONOS') ? 0 : s.includes('WEB') ? 1 : s.includes('TVHTML5') ? 2 : s.includes('raw_sabr') ? 3 : 4;
        return rank(String(a.source || '')) - rank(String(b.source || ''));
      });
      while (deferredSabrBackups.length > 0) pushCandidate(deferredSabrBackups.shift());
    };

    try {
      // ─── Candidate 1: Primary Innertube (VISIONOS / IOS -> fallback clients) ───
      const triedClients = [];
      let hlsFallbackCandidate = null;
      const addInnertubeCandidate = async ({ innertubeOnly = true, strictAudioMatch = wantsNonDefaultAudio } = {}) => {
        if (!targetWatchUrl) return null;
        try {
          const result = await YouTubeDownloader.getDownloadUrl(targetWatchUrl, targetHeightStr, {
            preferMp4: true,
            allowWebmForHd: true,
            skipClients: triedClients,
            innertubeOnly,
            hintVisitorData: this.item.visitorData || null,
            hintPoToken: this.item.poToken || null,
            hintJsUrl: this.item.jsUrl || null,
            targetAudioLang,
            targetAudioTrackId,
            targetAudioName,
            strictAudioMatch,
          });
          if (result?.captions?.length > 0) {
            if (ytFallbackCaptions.length === 0) ytFallbackCaptions = result.captions;
            if (!this.item.subtitles || this.item.subtitles.length === 0) {
              this.item.subtitles = result.captions;
            }
          }
          if (result?.clientName) {
            triedClients.push(result.clientName);
          }
          if (result?.hlsManifestUrl && !hlsFallbackCandidate) {
            hlsFallbackCandidate = {
              source: `innertube_hls:${result.clientName || 'yt'}`,
              videoUrl: result.hlsManifestUrl,
              audioUrl: null,
              isCombined: true,
              isHlsManifest: true,
              captions: result.captions || ytFallbackCaptions,
              filename: this.options.filename || result.filename || null,
              fetchOptions: {
                clientName: result.clientName || null,
                userAgent: result.clientUserAgent || null,
                origin: result.clientOrigin || null,
                referer: result.clientReferer || null,
              }
            };
          }
          if (result && (result.url || result.videoUrl)) {
            const cand = {
              source: result.clientName ? `innertube:${result.clientName}` : 'fallback',
              videoUrl: result.url || result.videoUrl,
              audioUrl: result.isCombined ? null : (result.audioUrl || null),
              audioTracks: result.audioTracks || [],
              captions: result.captions || ytFallbackCaptions,
              isCombined: Boolean(result.isCombined),
              filename: this.options.filename || result.filename || null,
              fetchOptions: {
                clientName: result.clientName || null,
                userAgent: result.clientUserAgent || null,
                origin: result.clientOrigin || null,
                referer: result.clientReferer || null,
              }
            };
            pushCandidate(cand);
            if (result.sabr?.serverAbrStreamingUrl) {
              const sabrCand = {
                source: `innertube_sabr:${result.clientName || 'yt'}`,
                isSabr: true,
                isCombined: false,
                sabr: result.sabr,
                videoId: result.videoId || this.item.youtubeId || YouTubeDownloader._extractVideoId(targetWatchUrl),
                audioTracks: result.audioTracks || [],
                captions: result.captions || ytFallbackCaptions,
                filename: this.options.filename || result.filename || null,
                fetchOptions: cand.fetchOptions
              };
              deferredSabrBackups.push(sabrCand);
            }
            return result.clientName || 'fallback';
          }
          if (result && result.isSabr && result.sabr?.serverAbrStreamingUrl) {
            deferredSabrBackups.push({
              source: `innertube_sabr:${result.clientName || 'yt'}`,
              isSabr: true,
              isCombined: false,
              sabr: result.sabr,
              videoId: result.videoId || this.item.youtubeId || YouTubeDownloader._extractVideoId(targetWatchUrl),
              audioTracks: result.audioTracks || [],
              captions: result.captions || ytFallbackCaptions,
              filename: this.options.filename || result.filename || null,
              fetchOptions: {
                clientName: result.clientName || null,
                userAgent: result.clientUserAgent || null,
                origin: result.clientOrigin || null,
                referer: result.clientReferer || null,
              }
            });
            return result.clientName || 'sabr';
          }
        } catch (fbErr) {
          console.warn('[MediaSniff Offscreen] YouTubeDownloader.getDownloadUrl error:', fbErr.message);
        }
        return null;
      };

      await addInnertubeCandidate({ innertubeOnly: false, strictAudioMatch: wantsNonDefaultAudio });
      if (hlsFallbackCandidate && !wantsNonDefaultAudio) {
        pushCandidate(hlsFallbackCandidate);
      }

      // ─── Candidate 2: Direct Captured googlevideo URLs (defer after rawAdaptiveFormats; playback URLs often carry UMP/SABR params) ───
      {
        const rawDirectVid = this.getBestDirectVideoUrl(requestedQuality) || this.item.videoUrl || null;
        const videoUrl = this._cleanGoogleVideoUrl(rawDirectVid);
        const isWebm = this._isWebmUrl(videoUrl) || (this.item.mimeType && this.item.mimeType.includes('webm'));
        const audioUrl = this._cleanGoogleVideoUrl(
          this.getBestDirectAudioUrl(isWebm, true) ||
          (targetHeight >= 1440 ? this.getBestDirectAudioUrl(isWebm, false) : null)
        );
        if (videoUrl && audioUrl) {
          const directCand = {
            source: 'direct_captured',
            videoUrl,
            audioUrl,
            isCombined: false,
            filename: this.options.filename || null,
            fetchOptions: {
              origin: 'https://www.youtube.com',
              referer: 'https://www.youtube.com/',
            }
          };
          if (!wantsNonDefaultAudio && !(this.item.rawAdaptiveFormats?.length > 0)) {
            pushCandidate(directCand);
          } else {
            pendingDirectCaptured = directCand;
          }
        }
      }

      // ─── Candidate 3: Lazy Raw Adaptive Formats + SABR fallback (only resolved if Innertube Candidate 1 is empty or fails) ───
      let rawAdaptiveResolved = false;
      const addRawAdaptiveCandidates = async () => {
        if (rawAdaptiveResolved) return;
        rawAdaptiveResolved = true;
        const vidIdRaw = this.item.youtubeId || YouTubeDownloader._extractVideoId(targetWatchUrl);
        let rawPoToken = this.item.poToken || null;
        if (this.item.rawAdaptiveFormats && this.item.rawAdaptiveFormats.length > 0) {
          try {
            const adaptiveFormats = this.item.rawAdaptiveFormats;
            const solvedJsUrl = await YouTubeDownloader.getWatchJsUrl(vidIdRaw, this.item.jsUrl);
            rawPoToken = await YouTubeDownloader.ensurePoToken(vidIdRaw, this.item.visitorData || null, this.item.poToken || null);
            const resolvedAdaptive = await YouTubeDownloader.resolveFormatsWithSolver(adaptiveFormats, solvedJsUrl, rawPoToken);

            const scoreAdaptiveVideo = (f) => {
              const m = f.mimeType || '';
              return (m.includes('video/mp4') ? 2000 : 0) + (m.includes('avc1') ? 500 : 0);
            };

            const videoStreams = resolvedAdaptive
              .filter(f => f.resolvedUrl && f.mimeType?.startsWith('video/') && (f.mimeType?.includes('mp4') || f.mimeType?.includes('webm')))
              .sort((a, b) => {
                const ha = a.height || 0;
                const hb = b.height || 0;
                if (ha !== hb) return hb - ha;
                const sa = scoreAdaptiveVideo(a);
                const sb = scoreAdaptiveVideo(b);
                if (sa !== sb) return sb - sa;
                return (b.bitrate || 0) - (a.bitrate || 0);
              });

            const audioStreams = resolvedAdaptive
              .filter(f => f.resolvedUrl && f.mimeType?.startsWith('audio/') && (f.mimeType?.includes('mp4') || f.mimeType?.includes('webm')))
              .sort((a, b) => (b.bitrate || 0) - (a.bitrate || 0));

            this._resolvedVideoStreams = videoStreams;
            this._resolvedAudioStreams = audioStreams;

            const mp4AudPool = audioStreams.filter(a => (a.mimeType?.includes('mp4') || a.mimeType?.includes('aac')) && a.resolvedUrl);
            const webmAudPool = audioStreams.filter(a => (a.mimeType?.includes('webm') || a.mimeType?.includes('opus')) && a.resolvedUrl);
            const mp4AudioStream = YouTubeDownloader.selectAudioStream(mp4AudPool, { targetAudioLang, targetAudioTrackId, targetAudioName, strict: wantsNonDefaultAudio })
              || (!wantsNonDefaultAudio ? (mp4AudPool.find(a => a.audioTrack?.audioIsDefault) || mp4AudPool[0]) : null);
            const webmAudioStream = YouTubeDownloader.selectAudioStream(webmAudPool, { targetAudioLang, targetAudioTrackId, targetAudioName, strict: wantsNonDefaultAudio })
              || (!wantsNonDefaultAudio ? (webmAudPool.find(a => a.audioTrack?.audioIsDefault) || webmAudPool[0]) : null);
            const rawAudioTracks = YouTubeDownloader.extractAudioTracksMap(audioStreams);
            const fallbackMp4Aud = !wantsNonDefaultAudio ? this._cleanGoogleVideoUrl(this.getBestDirectAudioUrl(false, true)) : null;
            const fallbackWebmAud = !wantsNonDefaultAudio ? this._cleanGoogleVideoUrl(this.getBestDirectAudioUrl(true, true)) : null;

            const mp4Pool = videoStreams.filter(f => f.mimeType?.includes('video/mp4'));
            const webmPool = videoStreams.filter(f => f.mimeType?.includes('video/webm'));
            const bestMp4 = mp4Pool.length > 0 ? (mp4Pool.find(f => (f.height || 0) <= targetHeight) || mp4Pool[0]) : null;
            const bestWebm = webmPool.length > 0 ? (webmPool.find(f => (f.height || 0) <= targetHeight) || webmPool[0]) : null;
            const webmUnlocksHigherHd = targetHeight >= 1440 && bestWebm && (webmAudioStream?.resolvedUrl || fallbackWebmAud) &&
              (!bestMp4 || !(mp4AudioStream?.resolvedUrl || fallbackMp4Aud) || ((bestWebm.height || 0) > (bestMp4.height || 0) && (bestWebm.height || 0) <= targetHeight));

            if (webmUnlocksHigherHd) {
              pushCandidate({
                source: 'raw_adaptive_webm',
                videoUrl: bestWebm.resolvedUrl,
                audioUrl: webmAudioStream?.resolvedUrl || fallbackWebmAud,
                audioTracks: rawAudioTracks,
                captions: ytFallbackCaptions,
                isCombined: false,
                filename: this.options.filename || null,
                fetchOptions: {
                  origin: 'https://www.youtube.com',
                  referer: 'https://www.youtube.com/',
                }
              });
            }

            // Push container-matched MP4+M4A (or MP4+Opus -> MKV if no M4A available)
            if (bestMp4 && (mp4AudioStream?.resolvedUrl || fallbackMp4Aud || webmAudioStream?.resolvedUrl || fallbackWebmAud)) {
              pushCandidate({
                source: 'raw_adaptive',
                videoUrl: bestMp4.resolvedUrl,
                audioUrl: mp4AudioStream?.resolvedUrl || fallbackMp4Aud || webmAudioStream?.resolvedUrl || fallbackWebmAud,
                audioTracks: rawAudioTracks,
                captions: ytFallbackCaptions,
                isCombined: false,
                filename: this.options.filename || null,
                fetchOptions: {
                  origin: 'https://www.youtube.com',
                  referer: 'https://www.youtube.com/',
                }
              });
            }
            if (!webmUnlocksHigherHd && bestWebm && (webmAudioStream?.resolvedUrl || fallbackWebmAud)) {
              this._pendingWebmCand = {
                source: 'raw_adaptive_webm',
                videoUrl: bestWebm.resolvedUrl,
                audioUrl: webmAudioStream?.resolvedUrl || fallbackWebmAud,
                audioTracks: rawAudioTracks,
                captions: ytFallbackCaptions,
                isCombined: false,
                filename: this.options.filename || null,
                fetchOptions: {
                  origin: 'https://www.youtube.com',
                  referer: 'https://www.youtube.com/',
                }
              };
            }
          } catch (err) {
            console.warn('[MediaSniff Offscreen] Direct resolution from memory registry failed:', err.message);
          }
        }

        // Candidate 4: Direct combined MP4 format fallback from rawFormats
        if (this.item.rawFormats?.length > 0 && !wantsNonDefaultAudio) {
          const directCombined = this.item.rawFormats.find(f => f.url && !f.signatureCipher && !f.cipher);
          if (directCombined?.url) {
            pushCandidate({
              source: 'raw_combined',
              videoUrl: directCombined.url,
              audioUrl: null,
              isCombined: true,
              filename: this.options.filename || null,
              fetchOptions: {
                origin: 'https://www.youtube.com',
                referer: 'https://www.youtube.com/',
              }
            });
          }
        }
        if (this._pendingWebmCand) {
          pushCandidate(this._pendingWebmCand);
          this._pendingWebmCand = null;
        }
        if (this.item.serverAbrStreamingUrl && this.item.videoPlaybackUstreamerConfig && this.item.rawAdaptiveFormats?.length > 0) {
          const sabrRawV = this.item.rawAdaptiveFormats
            .filter(f => f.mimeType?.startsWith('video/') && (f.mimeType?.includes('mp4') || f.mimeType?.includes('webm')))
            .sort((a, b) => (b.height || 0) - (a.height || 0));
          const sabrRawA = this.item.rawAdaptiveFormats
            .filter(f => f.mimeType?.startsWith('audio/'))
            .sort((a, b) => (b.bitrate || 0) - (a.bitrate || 0));
          const sv = sabrRawV.find(f => (f.height || 0) <= targetHeight) || sabrRawV[0];
          const sa = YouTubeDownloader.selectAudioStream(sabrRawA, { targetAudioLang, targetAudioTrackId, targetAudioName, strict: false });
          if (sv && sa) {
            deferredSabrBackups.push({
              source: 'raw_sabr',
              isSabr: true,
              isCombined: false,
              videoId: vidIdRaw,
              captions: ytFallbackCaptions,
              filename: this.options.filename || null,
              sabr: {
                serverAbrStreamingUrl: this.item.serverAbrStreamingUrl,
                videoPlaybackUstreamerConfig: this.item.videoPlaybackUstreamerConfig,
                sabrVideoFormat: sv,
                sabrAudioFormat: sa,
                poToken: rawPoToken || this.item.poToken || YouTubeDownloader._poTokenCache?.value || null,
                clientInfo: { clientName: 1, clientVersion: '2.20260114.08.00', hl: 'en' }
              },
              fetchOptions: {
                origin: 'https://www.youtube.com',
                referer: 'https://www.youtube.com/',
              }
            });
          }
        }
        if (pendingDirectCaptured) {
          pushCandidate(pendingDirectCaptured);
          pendingDirectCaptured = null;
        }
      };

      if (candidates.length === 0) {
        await addRawAdaptiveCandidates();
      }
      if (candidates.length === 0 && wantsNonDefaultAudio) {
        await addInnertubeCandidate({ innertubeOnly: false, strictAudioMatch: false });
        if (hlsFallbackCandidate) pushCandidate(hlsFallbackCandidate);
        if (pendingDirectCaptured) pushCandidate(pendingDirectCaptured);
      }

      console.log('[YT RESOLVED CANDIDATES]', candidates.map(c => ({ source: c.source, isCombined: c.isCombined })));

      if (candidates.length === 0) {
        throw new Error('Unable to resolve YouTube video/audio streams: no usable direct, adaptive, or fallback URL was found.');
      }

      this.reportProgress(10, 'Stream URLs resolved', '');

      // ─── Download & Mux across candidates with automatic 403/format fallback ───
      let lastErr = null;
      const candErrors = [];
      let innertubeClientsExhausted = false;
      let triedExternalFallback = false;
      for (let idx = 0; idx < candidates.length; idx++) {
        if (this.abortController.signal.aborted) {
          throw new DOMException('Aborted', 'AbortError');
        }
        const cand = candidates[idx];
        const title = this.item.filename || this.item.title || (this.item.youtubeId ? `YouTube Video ${this.item.youtubeId}` : 'YouTube Video');
        const sabrVidMime = cand.sabr?.sabrVideoFormat?.mimeType || '';
        const isWebmCand = (!cand.isSabr && (cand.videoUrl.includes('mime=video%2Fwebm') || cand.videoUrl.includes('mime=video/webm'))) || sabrVidMime.includes('webm');
        let resultFilename = cand.filename || `${title}${isWebmCand ? '.webm' : '.mp4'}`;
        if (isWebmCand && !resultFilename.endsWith('.webm') && !cand.isCombined) {
          resultFilename = resultFilename.replace(/\.[^.]+$/, '') + '.webm';
        }

        try {
          console.log(`[MediaSniff YouTube] Trying candidate ${idx + 1}/${candidates.length} (${cand.source})`);
          let finalBuffer;

          if (cand.isHlsManifest) {
            finalBuffer = await this._downloadYouTubeHlsCandidate(cand, targetHeight);
          } else if (cand.isCombined) {
            this.reportProgress(20, idx > 0 ? `Fallback (${cand.source}): downloading...` : 'Downloading from YouTube...', '');
            finalBuffer = await YouTubeDownloader.downloadStreamBuffer(
              cand.videoUrl,
              (p) => {
                const overall = Math.round(20 + p.percent * 0.75);
                this.reportProgress(overall, `Downloading: ${p.sizeLabel}`, p.speedLabel);
              },
              this.abortController.signal,
              cand.fetchOptions
            );
          } else {
            let videoBuffer;
            let audioBuffer;
            if (cand.isSabr) {
              const sCfg = cand.sabr;
              const vidId = cand.videoId || this.item.youtubeId || YouTubeDownloader._extractVideoId(targetWatchUrl);
              await YouTubeDownloader._setClientHeaders({
                userAgent: cand.fetchOptions?.userAgent || null,
                origin: cand.fetchOptions?.origin || 'https://www.youtube.com',
                referer: cand.fetchOptions?.referer || 'https://www.youtube.com/',
              });
              const sPot = sCfg.poToken || await YouTubeDownloader.ensurePoToken(vidId, this.item.visitorData || null, this.item.poToken || null) || YouTubeDownloader.createColdStartToken(vidId || 'dQw4w9WgXcQ');
              this.reportProgress(20, `Downloading via SABR/UMP (${cand.source})...`, 'SABR');
              const sClientMap = {
                MWEB: { clientName: 2, clientVersion: '2.20260114.08.00', hl: 'en' },
                WEB: { clientName: 1, clientVersion: '2.20260114.08.00', hl: 'en' },
                TVHTML5: { clientName: 7, clientVersion: '7.20260114.12.00', hl: 'en' },
                VISIONOS: { clientName: 101, clientVersion: '1.02', hl: 'en' },
                IOS: { clientName: 5, clientVersion: '21.02.3', hl: 'en' },
                ANDROID_VR: { clientName: 28, clientVersion: '1.65.10', hl: 'en' },
                ANDROID: { clientName: 3, clientVersion: '21.02.35', hl: 'en' },
              };
              const sUrlC = (() => { try { return new URL(sCfg.serverAbrStreamingUrl).searchParams.get('c')?.toUpperCase(); } catch (_) { return null; } })();
              const sClientInfo = (sUrlC && sClientMap[sUrlC]) || sCfg.clientInfo;
              const sabrOut = await SabrDownloader.download({
                serverAbrStreamingUrl: sCfg.serverAbrStreamingUrl,
                videoPlaybackUstreamerConfig: sCfg.videoPlaybackUstreamerConfig,
                videoId: vidId,
                videoFormat: sCfg.sabrVideoFormat,
                audioFormat: sCfg.sabrAudioFormat,
                poToken: sPot,
                clientInfo: sClientInfo,
                audioOnly: false,
                signal: this.abortController.signal,
                onMintPoToken: async (spsStatus) => {
                  const minted = await YouTubeDownloader.ensurePoToken(vidId, this.item.visitorData || null, null, spsStatus === 3);
                  return minted || (spsStatus === 2 ? YouTubeDownloader.createColdStartToken(vidId || 'dQw4w9WgXcQ') : null);
                },
                onProgress: (p) => {
                  const overall = Math.round(20 + p.percent * 0.60);
                  this.reportProgress(overall, `SABR: ${p.sizeLabel}`, p.speedLabel);
                },
              });
              videoBuffer = sabrOut.videoBuffer;
              audioBuffer = sabrOut.audioBuffer;
            } else {
              this.reportProgress(20, idx > 0 ? `Fallback (${cand.source}): downloading video...` : 'Downloading video stream...', '');
              videoBuffer = await YouTubeDownloader.downloadStreamBuffer(
                cand.videoUrl,
                (p) => {
                  const overall = Math.round(20 + p.percent * 0.30);
                  this.reportProgress(overall, `Video: ${p.sizeLabel}`, p.speedLabel);
                },
                this.abortController.signal,
                cand.fetchOptions
              );

              this.reportProgress(50, 'Downloading audio stream...', '');
              audioBuffer = await YouTubeDownloader.downloadStreamBuffer(
                cand.audioUrl,
                (p) => {
                  const overall = Math.round(50 + p.percent * 0.30);
                  this.reportProgress(overall, `Audio: ${p.sizeLabel}`, p.speedLabel);
                },
                this.abortController.signal,
                cand.fetchOptions
              );
            }

            if (!audioBuffer || audioBuffer.byteLength === 0) {
              throw new Error('YouTube audio download failed (empty buffer).');
            }

            this.reportProgress(80, 'Muxing tracks...', '');

            const videoFormat = WASMMuxer.detectFormat(videoBuffer);
            const audioFormat = WASMMuxer.detectFormat(audioBuffer);

            console.log('[MediaSniff YouTube] Final buffers:', {
              source: cand.source,
              videoBytes: videoBuffer.byteLength,
              audioBytes: audioBuffer.byteLength,
              videoFormat,
              audioFormat
            });

            if (!audioBuffer || audioBuffer.byteLength === 0) {
              throw new Error('Audio buffer is empty. Cannot produce a valid video with audio.');
            }

            const requestedAudioIndices = Array.isArray(this.options.audioIndices) && this.options.audioIndices.length > 1
              ? this.options.audioIndices
              : null;
            const wantsMultiAudio = Boolean(requestedAudioIndices && cand.audioTracks?.length > 1);
            const wantsMkvYt = Boolean(
              this.options.embedMkv ||
              wantsMultiAudio ||
              videoFormat === 'webm' ||
              audioFormat === 'webm' ||
              /\.mkv$/i.test(resultFilename)
            );

            if (wantsMkvYt) {
              if (this.options.forceNative) {
                try {
                  const nativeResult = await this.triggerNativeDownload(cand.videoUrl, cand.audioUrl, resultFilename);
                  if (nativeResult && (nativeResult.status === 'complete' || nativeResult.success)) {
                    this.reportStatus('complete', nativeResult.statusLabel || 'Complete!');
                    return;
                  }
                } catch (_) {}
              }

              const audioInputs = [{
                buffer: audioBuffer,
                language: targetAudioLang || selRendition?.language || 'und',
                name: selRendition?.name || 'Audio 1'
              }];

              if (wantsMultiAudio) {
                const seenAudUrls = new Set([cand.audioUrl]);
                for (const aIdx of requestedAudioIndices) {
                  if (aIdx === selAudioIdx) continue;
                  const rend = this.item.audioRenditions?.[aIdx];
                  const matchTr = cand.audioTracks.find(t =>
                    (rend?.id && t.trackId === rend.id) ||
                    (rend?.language && rend.language !== 'und' && t.language && String(t.language).toLowerCase().split(/[-_]/)[0] === String(rend.language).toLowerCase().split(/[-_]/)[0]) ||
                    (rend?.name && t.name && String(t.name).toLowerCase() === String(rend.name).toLowerCase())
                  ) || cand.audioTracks[aIdx];
                  if (!matchTr?.url || seenAudUrls.has(matchTr.url)) continue;
                  seenAudUrls.add(matchTr.url);
                  this.reportProgress(78, `Downloading audio (${rend?.name || matchTr.name})...`, '');
                  const extraBuf = await YouTubeDownloader.downloadStreamBuffer(matchTr.url, () => {}, this.abortController.signal, cand.fetchOptions);
                  if (extraBuf && extraBuf.byteLength > 0) {
                    audioInputs.push({
                      buffer: extraBuf,
                      language: rend?.language || matchTr.language || 'und',
                      name: rend?.name || matchTr.name || 'Audio'
                    });
                  }
                }
              }

              this.reportProgress(82, 'Muxing 4K / Multi-codec MKV in-browser...', '');
              const subs = await this._fetchSelectedSubtitles(this.options.subIndices, 'https://www.youtube.com/', cand.captions || ytFallbackCaptions);
              const subWarn = (Array.isArray(this.options.subIndices) && this.options.subIndices.length > 0 && subs.length === 0)
                ? ' (warning: captions unavailable)'
                : '';
              const mkv = MKVMuxer.muxToBlob({
                video: videoBuffer,
                audios: audioInputs,
                subtitles: subs
              }, (progress) => {
                const overall = Math.round(82 + progress * 0.14);
                this.reportProgress(overall, 'Muxing MKV in-browser...', '');
              });
              videoBuffer = null;
              audioBuffer = null;

              if (mkv.totalBytes > 1.9 * 1024 * 1024 * 1024) {
                throw new RangeError('Output exceeds browser 2 GB Blob save limit');
              }

              this.reportProgress(98, 'Saving MKV...', '');
              const mkvFilename = resultFilename.replace(/\.[^.]+$/, '') + '.mkv';
              await this.triggerSave(mkv.blob, mkvFilename);
              this.reportStatus('complete', `Complete!${subWarn}`);
              return;
            }

            // In-browser MP4 WASM Mux (82% to 95%)
            this.reportProgress(82, 'Remuxing tracks (WASM)...', '');
            finalBuffer = await WASMMuxer.muxToArrayBuffer(videoBuffer, audioBuffer, (progress) => {
              const overall = Math.round(82 + progress * 0.13);
              this.reportProgress(overall, 'Remuxing tracks (WASM)...', '');
            });
            videoBuffer = null;
            audioBuffer = null;
          }

          // ─── 95% Validating output MP4 ───
          this.reportProgress(95, 'Validating output MP4...', '');
          const finalFormat = WASMMuxer.detectFormat(finalBuffer);
          if (finalFormat === 'mp4') {
            const val = WASMMuxer.validateMP4(new Uint8Array(finalBuffer), !cand.isCombined);
            if (!val.valid) {
              throw new Error(`Generated MP4 validation failed: ${val.error}`);
            }
          }

          // ─── 100% Saving ───
          this.reportProgress(98, 'Saving video...', '');
          const finalMime = finalFormat === 'webm' ? 'video/webm' : 'video/mp4';
          await this.triggerSave(new Blob([finalBuffer], { type: finalMime }), resultFilename);
          finalBuffer = null;
          this.reportStatus('complete', 'Complete!');
          return;
        } catch (candErr) {
          if (candErr.name === 'AbortError' || this.abortController.signal.aborted) {
            throw candErr;
          }
          lastErr = candErr;
          candErrors.push(`${cand.source}: ${candErr.message}`);
          console.warn(`[MediaSniff YouTube] Candidate ${cand.source} failed (${candErr.message}), trying next candidate...`);
          // Try ALL direct/HLS Innertube clients first, then raw_adaptive, then deferred SABR, then external fallbacks
          if (!innertubeClientsExhausted && idx >= candidates.length) {
            const addedClient = await addInnertubeCandidate({ innertubeOnly: true });
            if (!addedClient) {
              innertubeClientsExhausted = true;
            }
          }
          if (idx >= candidates.length && !rawAdaptiveResolved) {
            await addRawAdaptiveCandidates();
          }
          if (idx >= candidates.length) {
            enqueueDeferredSabr();
          }
          if (idx >= candidates.length && !triedExternalFallback) {
            triedExternalFallback = true;
            await addInnertubeCandidate({ innertubeOnly: false, strictAudioMatch: false });
            enqueueDeferredSabr();
          }
        }
      }

      if (candErrors.length > 0) {
        const potFlag = (YouTubeDownloader._poTokenCache?.value || this.item.poToken) ? 'yes' : 'no';
        throw new Error(`${lastErr?.message || 'All YouTube download candidates failed'} [${candErrors.join(' | ')} | pot=${potFlag} | raw=${this.item.rawAdaptiveFormats?.length || 0}]`);
      }
      throw lastErr || new Error('All YouTube download candidates failed.');
    } finally {
      await YouTubeDownloader._clearClientHeaders();
    }
  }

  async _downloadYouTubeHlsCandidate(cand, targetHeight = 1080) {
    const fetchOpts = cand.fetchOptions || {};
    await YouTubeDownloader._setClientHeaders({
      userAgent: fetchOpts.userAgent || null,
      origin: fetchOpts.origin || '__REMOVE__',
      referer: fetchOpts.referer || '__REMOVE__',
    });

    this.reportProgress(15, 'Fetching YouTube HLS playlist...', '');
    const masterResp = await fetch(cand.videoUrl, {
      signal: this.abortController.signal,
      credentials: 'omit',
    });
    if (!masterResp.ok) {
      throw new Error(`YouTube HLS master failed: HTTP ${masterResp.status}`);
    }
    const masterText = await masterResp.text();
    const { HLSParser } = await import(chrome.runtime.getURL('lib/hls-parser.js'));
    const parsedMaster = HLSParser.parse(masterText, cand.videoUrl);

    let videoPlaylistUrl = cand.videoUrl;
    let audioPlaylistUrl = null;
    if (parsedMaster.variants && parsedMaster.variants.length > 0) {
      const sorted = [...parsedMaster.variants].sort((a, b) => (b.height || 0) - (a.height || 0));
      const chosen = sorted.find(v => (v.height || 0) <= targetHeight) || sorted[0];
      videoPlaylistUrl = chosen.url || chosen.uri || cand.videoUrl;
      if (parsedMaster.audioTracks && parsedMaster.audioTracks.length > 0) {
        const audioMatch = (chosen.audioGroup
          ? parsedMaster.audioTracks.find(a => a.groupId === chosen.audioGroup)
          : null) || parsedMaster.audioTracks.find(a => a.isDefault) || parsedMaster.audioTracks[0];
        audioPlaylistUrl = audioMatch?.uri || audioMatch?.url || null;
      }
    }

    const vResp = await fetch(videoPlaylistUrl, {
      signal: this.abortController.signal,
      credentials: 'omit',
    });
    if (!vResp.ok) throw new Error(`YouTube HLS video playlist failed: HTTP ${vResp.status}`);
    const parsedVideo = HLSParser.parse(await vResp.text(), videoPlaylistUrl);
    if (!parsedVideo.segments || parsedVideo.segments.length === 0) {
      throw new Error('YouTube HLS video playlist contained no segments.');
    }

    const vDownloader = new SegmentDownloader({
      concurrency: 6,
      onProgress: (p) => {
        const overall = Math.round(20 + p.percent * (audioPlaylistUrl ? 0.35 : 0.70));
        this.reportProgress(overall, `HLS Video: ${p.completed}/${p.total}`, p.speedLabel);
      }
    });
    vDownloader.abortController = this.abortController;
    let vResult = await vDownloader.downloadAll(parsedVideo.segments, parsedVideo.initSegment || null);
    const vFmt = Transmuxer.detectFormat(vResult.init, vResult.segments[0]);
    let videoBuffer = null;
    if (audioPlaylistUrl || vFmt !== 'ts') {
      videoBuffer = Transmuxer.mergeToArrayBuffer(vResult.init, vResult.segments);
      vResult = null;
    }

    let audioBuffer = null;
    if (audioPlaylistUrl) {
      const aResp = await fetch(audioPlaylistUrl, {
        signal: this.abortController.signal,
        credentials: 'omit',
      });
      if (!aResp.ok) throw new Error(`YouTube HLS audio playlist failed: HTTP ${aResp.status}`);
      const parsedAudio = HLSParser.parse(await aResp.text(), audioPlaylistUrl);
      if (parsedAudio.segments && parsedAudio.segments.length > 0) {
        const aDownloader = new SegmentDownloader({
          concurrency: 6,
          onProgress: (p) => {
            const overall = Math.round(55 + p.percent * 0.25);
            this.reportProgress(overall, `HLS Audio: ${p.completed}/${p.total}`, p.speedLabel);
          }
        });
        aDownloader.abortController = this.abortController;
        let aResult = await aDownloader.downloadAll(parsedAudio.segments, parsedAudio.initSegment || null);
        audioBuffer = Transmuxer.mergeToArrayBuffer(aResult.init, aResult.segments);
        aResult = null;
      }
    }

    if (!audioBuffer && vFmt === 'ts') {
      this.reportProgress(90, 'Converting MPEG-TS to MP4...', '');
      return TSToMP4Converter.convertToArrayBuffer(vResult.segments, (progress) => {
        this.reportProgress(Math.round(90 + progress * 0.06), 'Converting MPEG-TS to MP4...', '');
      });
    }

    this.reportProgress(82, 'Remuxing HLS tracks (WASM)...', '');
    return await WASMMuxer.muxToArrayBuffer(videoBuffer, audioBuffer, (progress) => {
      this.reportProgress(Math.round(82 + progress * 0.13), 'Remuxing HLS tracks (WASM)...', '');
    });
  }
  triggerNativeDownload(videoUrl, audioUrl, filename) {
    return new Promise((resolve, reject) => {
      chrome.runtime.sendMessage({
        type: 'TRIGGER_NATIVE_MUX',
        itemId: this.itemId,
        videoUrl,
        audioUrl,
        filename
      }, (response) => {
        if (chrome.runtime.lastError) {
          reject(new Error(chrome.runtime.lastError.message));
        } else if (response && response.success) {
          resolve({ status: "complete", statusLabel: response.statusLabel });
        } else {
          reject(new Error(response?.error || 'Native muxing failed'));
        }
      });
    });
  }



  async triggerSave(blob, filename) {
    const url = URL.createObjectURL(blob);
    const sanitized = sanitizeFilename(filename, '.mp4');

    return new Promise((resolve, reject) => {
      let settled = false;
      const timer = setTimeout(() => {
        if (settled) return;
        settled = true;
        setTimeout(() => URL.revokeObjectURL(url), 60000);
        reject(new Error('Timed out waiting for Chrome Downloads API'));
      }, 25000);

      chrome.runtime.sendMessage({
        type: 'TRIGGER_DOWNLOAD_SAVE',
        itemId: this.itemId,
        url: url,
        filename: sanitized,
        subfolder: this.options?.subfolder || null
      }, (response) => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        setTimeout(() => URL.revokeObjectURL(url), 120000);
        if (chrome.runtime.lastError) {
          reject(new Error(chrome.runtime.lastError.message));
        } else if (response && response.success) {
          this.lastDownloadId = response.downloadId || null;
          resolve(response.downloadId);
        } else {
          reject(new Error(response?.error || 'Download failed to trigger'));
        }
      });
    });
  }
  cancel() {
    this.abortController.abort();
    if (this.downloader) this.downloader.abort();
  }
  reportProgress(percent, statusLabel, speedLabel) {
    try {
      chrome.runtime.sendMessage({
        type: 'BACKGROUND_DOWNLOAD_PROGRESS',
        itemId: this.itemId,
        status: 'downloading',
        percent,
        statusLabel,
        speedLabel
      }, () => { void chrome.runtime.lastError; });
    } catch (_) {}
  }
  reportStatus(status, statusLabel, extra = {}) {
    const payload = {
      type: 'BACKGROUND_DOWNLOAD_PROGRESS',
      itemId: this.itemId,
      status,
      percent: status === 'complete' ? 100 : 0,
      statusLabel,
      speedLabel: '',
      ...extra
    };
    if (status === 'complete' && !payload.downloadId && this.lastDownloadId) {
      payload.downloadId = this.lastDownloadId;
    }
    recordCompletedOutcome(payload);

    // Deliver terminal status reliably with retry in case MV3 service worker is waking up
    const sendWithRetry = (attempt = 0) => {
      try {
        chrome.runtime.sendMessage(payload, (resp) => {
          const err = chrome.runtime.lastError;
          if (!err && resp?.ok) return;
          if (attempt < 5) {
            setTimeout(() => sendWithRetry(attempt + 1), 250 * (attempt + 1));
          }
        });
      } catch (_) {
        if (attempt < 5) {
          setTimeout(() => sendWithRetry(attempt + 1), 250 * (attempt + 1));
        }
      }
    };
    sendWithRetry(0);
  }
}
chrome.runtime.onMessage.addListener((message, sender, sendResponse) => {
  if (message.type === 'PING_OFFSCREEN') {
    sendResponse({ ready: true });
    return;
  }
  if (message.type === 'GET_OFFSCREEN_STATE') {
    sendResponse({
      ready: true,
      activeIds: Array.from(activeDownloads.keys()),
      recentlyCompleted: Array.from(recentlyCompleted.values())
    });
    return;
  }
  if (message.type === 'START_BACKGROUND_DOWNLOAD') {
    const { itemId, item, downloadType, options } = message;
    console.log('[MediaSniff Offscreen] START_BACKGROUND_DOWNLOAD received:', { itemId, downloadType, options });
    const existing = activeDownloads.get(itemId);
    if (existing) {
      if (!existing.abortController.signal.aborted) {
        sendResponse({ received: true, alreadyActive: true });
        return;
      }
      activeDownloads.delete(itemId);
    }
    recentlyCompleted.delete(itemId);
    const task = new DownloadTask(itemId, item, downloadType, options);
    activeDownloads.set(itemId, task);
    syncOffscreenHeartbeat();
    task.start();
    sendResponse({ received: true });
  }
  if (message.type === 'CANCEL_BACKGROUND_DOWNLOAD') {
    const { itemId } = message;
    const task = activeDownloads.get(itemId);
    if (task) {
      task.cancel();
    }
  }
  if (message.type === 'PARSE_DASH_OFFSCREEN') {
    const { content, url } = message;
    import(chrome.runtime.getURL('lib/dash-parser.js')).then(({ DASHParser }) => {
      try {
        const parsed = DASHParser.parse(content, url);
        sendResponse({ parsed });
      } catch (err) {
        sendResponse({ error: err.message });
      }
    }).catch(err => {
      sendResponse({ error: err.message });
    });
    return true; // async response
  }
});

function sanitizeFilename(rawName, fallbackExt = '') {
  if (!rawName || typeof rawName !== 'string') {
    return fallbackExt ? `download${fallbackExt.startsWith('.') ? fallbackExt : '.' + fallbackExt}` : null;
  }

  // Strip unpaired UTF-16 surrogates & invisible/bidi chars before NFC normalization
  const cleanedRaw = rawName
    .replace(/[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/g, '')
    .replace(/[\x00-\x1f\x7f-\x9f\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF\uFFF0-\uFFFF]/g, '');

  // Trim whitespace and trailing dots from input, normalize Unicode NFC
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