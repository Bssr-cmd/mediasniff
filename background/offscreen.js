import { SegmentDownloader } from '../lib/segment-downloader.js';
import { Transmuxer } from '../lib/transmuxer.js';
import { WASMMuxer } from '../lib/muxer.js';
import { TSToMP4Converter } from '../lib/ts-converter.js';
import { FMP4ToMP4Converter } from '../lib/fmp4-converter.js';
import { YouTubeDownloader } from '../lib/youtube-downloader.js';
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
        try {
          const ytRes = await YouTubeDownloader.getDownloadUrl(targetWatchUrl, '1080', {
            preferMp4: true,
            hintVisitorData: this.item.visitorData || null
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
        } catch (_) {}

        const directAud = this._cleanGoogleVideoUrl(this.getBestDirectAudioUrl(false, true));
        if (directAud) {
          addAudioCand(directAud, { origin: 'https://www.youtube.com', referer: 'https://www.youtube.com/' });
        }

        if (this.item.rawAdaptiveFormats?.length > 0) {
          let decipher = null;
          if (this.item.jsUrl && this.item.rawAdaptiveFormats.some(f => f.signatureCipher || f.cipher)) {
            try { decipher = await YouTubeDownloader.getDecipherFunction(this.item.jsUrl); } catch (_) {}
          }
          const audioFmts = this.item.rawAdaptiveFormats
            .filter(f => f.mimeType?.startsWith('audio/'))
            .sort((a, b) => {
              const aMp4 = a.mimeType?.includes('mp4') ? 1 : 0;
              const bMp4 = b.mimeType?.includes('mp4') ? 1 : 0;
              if (aMp4 !== bMp4) return bMp4 - aMp4;
              return (b.bitrate || 0) - (a.bitrate || 0);
            });
          for (const f of audioFmts) {
            let resolved = f.url || null;
            if (!resolved && (f.signatureCipher || f.cipher)) {
              const p = parseCipher(f.signatureCipher || f.cipher);
              if (p.url && !p.s) resolved = p.url;
              else if (p.url && p.s && decipher) {
                try {
                  const u = new URL(p.url);
                  u.searchParams.set(p.sp, decipher(p.s));
                  u.searchParams.set('ratebypass', 'yes');
                  resolved = u.href;
                } catch (_) {}
              }
            }
            if (resolved) addAudioCand(resolved, { origin: 'https://www.youtube.com', referer: 'https://www.youtube.com/' });
          }
        }

        if (candidates.length === 0) {
          throw new Error('No YouTube audio stream found.');
        }

        let lastErr = null;
        for (const cand of candidates) {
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
                  this.reportProgress(96, 'Saving audio...', '');
                  await this.triggerSave(new Blob([outBuf], { type: 'audio/mp4' }), audioFilename);
                  this.reportStatus('complete', 'Audio saved!');
                  return;
                }
              }
            }

            let audioBuf = await YouTubeDownloader.downloadStreamBuffer(
              cand.url,
              (p) => this.reportProgress(Math.round(10 + p.percent * 0.8), `Audio: ${p.sizeLabel}`, p.speedLabel),
              this.abortController.signal,
              cand.fetchOptions
            );
            const fmt = WASMMuxer.detectFormat(audioBuf);
            const isWebm = fmt === 'webm' || cand.url.includes('mime=audio%2Fwebm') || cand.url.includes('mime=audio/webm');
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
            this.reportProgress(97, 'Saving audio...', '');
            await this.triggerSave(new Blob([audioBuf], { type: outMime }), outName);
            this.reportStatus('complete', 'Audio saved!');
            return;
          } catch (e) {
            if (e.name === 'AbortError' || this.abortController.signal.aborted) throw e;
            lastErr = e;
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
          await this.triggerSave(new Blob([outBuf], { type: 'audio/mp4' }), audioFilename);
          this.reportStatus('complete', 'Audio saved!');
          return;
        }
      }
      const extMatch = (this.item.mimeType || '').includes('mp3') ? '.mp3' : (this.item.mimeType || '').includes('webm') ? '.webm' : '.m4a';
      await this.triggerSave(new Blob([buf], { type: this.item.mimeType || 'audio/mp4' }), rawBase + extMatch);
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
        await this.triggerSave(new Blob([buf], { type: 'audio/mp4' }), audioFilename);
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
      await this.triggerSave(new Blob([outBuf], { type: 'audio/mp4' }), audioFilename);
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
    await this.triggerSave(new Blob([outBuf], { type: 'audio/mp4' }), audioFilename);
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
    // 2. Download audio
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
      if (!cand || !cand.videoUrl) return;
      if (!cand.isCombined && !cand.audioUrl) return;
      // Reject container mismatch upfront (MP4 video + WebM audio fails in browser WASM muxer)
      if (!cand.isCombined && !cand.isHlsManifest && !this._isWebmUrl(cand.videoUrl) && this._isWebmUrl(cand.audioUrl)) {
        return;
      }
      const key = `${cand.videoUrl}||${cand.audioUrl || ''}`;
      if (seenPairs.has(key)) return;
      seenPairs.add(key);
      candidates.push(cand);
    };

    try {
      // ─── Candidate 1: Primary Innertube (IOS -> fallback clients) ───
      const triedClients = [];
      let hlsFallbackCandidate = null;
      const addInnertubeCandidate = async ({ innertubeOnly = true } = {}) => {
        if (!targetWatchUrl) return null;
        try {
          const result = await YouTubeDownloader.getDownloadUrl(targetWatchUrl, targetHeightStr, {
            preferMp4: true,
            skipClients: triedClients,
            innertubeOnly,
            hintVisitorData: this.item.visitorData || null,
          });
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
            return result.clientName || 'fallback';
          }
        } catch (fbErr) {
          console.warn('[MediaSniff Offscreen] YouTubeDownloader.getDownloadUrl error:', fbErr.message);
        }
        return null;
      };

      await addInnertubeCandidate({ innertubeOnly: false });
      if (hlsFallbackCandidate) {
        pushCandidate(hlsFallbackCandidate);
      }

      // ─── Candidate 2: Direct Captured googlevideo URLs ───
      {
        const rawDirectVid = this.getBestDirectVideoUrl(requestedQuality) || this.item.videoUrl || null;
        const videoUrl = this._cleanGoogleVideoUrl(rawDirectVid);
        const isWebm = this._isWebmUrl(videoUrl) || (this.item.mimeType && this.item.mimeType.includes('webm'));
        const audioUrl = this._cleanGoogleVideoUrl(this.getBestDirectAudioUrl(isWebm, true));
        if (videoUrl && audioUrl) {
          pushCandidate({
            source: 'direct_captured',
            videoUrl,
            audioUrl,
            isCombined: false,
            filename: this.options.filename || null,
            fetchOptions: {
              origin: 'https://www.youtube.com',
              referer: 'https://www.youtube.com/',
            }
          });
        }
      }

      // ─── Candidate 3: Raw Adaptive Formats (with deciphering, preferring MP4/AVC1) ───
      if (this.item.rawAdaptiveFormats && this.item.rawAdaptiveFormats.length > 0) {
        try {
          const adaptiveFormats = this.item.rawAdaptiveFormats;
          const formats = this.item.rawFormats || [];

          const hasCipher = adaptiveFormats.some(f => f.signatureCipher || f.cipher)
            || formats.some(f => f.signatureCipher || f.cipher);

          let decipher = null;
          if (hasCipher && this.item.jsUrl) {
            try {
              decipher = await YouTubeDownloader.getDecipherFunction(this.item.jsUrl);
            } catch (e) {}
          }

          const parseCipher = (cipher) => {
            const params = new URLSearchParams(cipher);
            return {
              url: params.get('url'),
              s: params.get('s'),
              sp: params.get('sp') || 'sig'
            };
          };

          const resolveStreamUrl = (fmt) => {
            if (fmt.url) return fmt.url;
            const cipherStr = fmt.signatureCipher || fmt.cipher;
            if (!cipherStr) return null;

            const parsed = parseCipher(cipherStr);
            if (!parsed.url) return null;

            if (parsed.s) {
              if (decipher) {
                try {
                  const signature = decipher(parsed.s);
                  const urlObj = new URL(parsed.url);
                  urlObj.searchParams.set(parsed.sp, signature);
                  urlObj.searchParams.set('ratebypass', 'yes');
                  return urlObj.href;
                } catch (err) {
                  return null;
                }
              }
              return null;
            }
            return parsed.url;
          };

          const scoreAdaptiveVideo = (f) => {
            const m = f.mimeType || '';
            return (m.includes('video/mp4') ? 2000 : 0) + (m.includes('avc1') ? 500 : 0);
          };

          const videoStreams = adaptiveFormats
            .filter(f => f.mimeType?.startsWith('video/') && (f.mimeType?.includes('mp4') || f.mimeType?.includes('webm')))
            .map(f => {
              try { return { ...f, resolvedUrl: resolveStreamUrl(f) }; }
              catch (e) { return { ...f, resolvedUrl: null }; }
            })
            .filter(f => f.resolvedUrl)
            .sort((a, b) => {
              const ha = a.height || 0;
              const hb = b.height || 0;
              if (ha !== hb) return hb - ha;
              const sa = scoreAdaptiveVideo(a);
              const sb = scoreAdaptiveVideo(b);
              if (sa !== sb) return sb - sa;
              return (b.bitrate || 0) - (a.bitrate || 0);
            });

          const audioStreams = adaptiveFormats
            .filter(f => f.mimeType?.startsWith('audio/') && (f.mimeType?.includes('mp4') || f.mimeType?.includes('webm')))
            .map(f => {
              try { return { ...f, resolvedUrl: resolveStreamUrl(f) }; }
              catch (e) { return { ...f, resolvedUrl: null }; }
            })
            .filter(f => f.resolvedUrl)
            .sort((a, b) => (b.bitrate || 0) - (a.bitrate || 0));

          this._resolvedVideoStreams = videoStreams;
          this._resolvedAudioStreams = audioStreams;

          const mp4AudioStream = audioStreams.find(a => (a.mimeType?.includes('mp4') || a.mimeType?.includes('aac')) && a.resolvedUrl) || null;
          const webmAudioStream = audioStreams.find(a => (a.mimeType?.includes('webm') || a.mimeType?.includes('opus')) && a.resolvedUrl) || null;
          const fallbackMp4Aud = this._cleanGoogleVideoUrl(this.getBestDirectAudioUrl(false, true));
          const fallbackWebmAud = this._cleanGoogleVideoUrl(this.getBestDirectAudioUrl(true, true));

          const mp4Pool = videoStreams.filter(f => f.mimeType?.includes('video/mp4'));
          const webmPool = videoStreams.filter(f => f.mimeType?.includes('video/webm'));

          // Push strictly container-matched MP4+M4A candidate first
          if (mp4Pool.length > 0 && (mp4AudioStream?.resolvedUrl || fallbackMp4Aud)) {
            const bestMp4 = mp4Pool.find(f => (f.height || 0) <= targetHeight) || mp4Pool[0];
            pushCandidate({
              source: 'raw_adaptive',
              videoUrl: bestMp4.resolvedUrl,
              audioUrl: mp4AudioStream?.resolvedUrl || fallbackMp4Aud,
              isCombined: false,
              filename: this.options.filename || null,
              fetchOptions: {
                origin: 'https://www.youtube.com',
                referer: 'https://www.youtube.com/',
              }
            });
          }
          // Defer WebM+WebM adaptive candidate until after combined MP4 check
          if (webmPool.length > 0 && (webmAudioStream?.resolvedUrl || fallbackWebmAud)) {
            const bestWebm = webmPool.find(f => (f.height || 0) <= targetHeight) || webmPool[0];
            this._pendingWebmCand = {
              source: 'raw_adaptive_webm',
              videoUrl: bestWebm.resolvedUrl,
              audioUrl: webmAudioStream?.resolvedUrl || fallbackWebmAud,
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

      // ─── Candidate 4: Direct combined MP4 format fallback from rawFormats ───
      if (this.item.rawFormats?.length > 0) {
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

      console.log('[YT RESOLVED CANDIDATES]', candidates.map(c => ({ source: c.source, isCombined: c.isCombined })));

      if (candidates.length === 0) {
        throw new Error('Unable to resolve YouTube video/audio streams: no usable direct, adaptive, or fallback URL was found.');
      }

      this.reportProgress(10, 'Stream URLs resolved', '');

      // ─── Download & Mux across candidates with automatic 403/format fallback ───
      let lastErr = null;
      for (let idx = 0; idx < candidates.length; idx++) {
        if (this.abortController.signal.aborted) {
          throw new DOMException('Aborted', 'AbortError');
        }
        const cand = candidates[idx];
        const title = this.item.filename || this.item.title || (this.item.youtubeId ? `YouTube Video ${this.item.youtubeId}` : 'YouTube Video');
        const isWebmCand = cand.videoUrl.includes('mime=video%2Fwebm') || cand.videoUrl.includes('mime=video/webm');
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
            this.reportProgress(20, idx > 0 ? `Fallback (${cand.source}): downloading video...` : 'Downloading video stream...', '');
            let videoBuffer = await YouTubeDownloader.downloadStreamBuffer(
              cand.videoUrl,
              (p) => {
                const overall = Math.round(20 + p.percent * 0.30);
                this.reportProgress(overall, `Video: ${p.sizeLabel}`, p.speedLabel);
              },
              this.abortController.signal,
              cand.fetchOptions
            );

            this.reportProgress(50, 'Downloading audio stream...', '');
            let audioBuffer = await YouTubeDownloader.downloadStreamBuffer(
              cand.audioUrl,
              (p) => {
                const overall = Math.round(50 + p.percent * 0.30);
                this.reportProgress(overall, `Audio: ${p.sizeLabel}`, p.speedLabel);
              },
              this.abortController.signal,
              cand.fetchOptions
            );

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

            // Only delegate to native companion if browser WASM muxer cannot handle the container (e.g. WebM)
            if (videoFormat === 'webm' || audioFormat === 'webm') {
              try {
                const nativeResult = await this.triggerNativeDownload(
                  cand.videoUrl,
                  cand.audioUrl,
                  resultFilename
                );
                if (nativeResult && (nativeResult.status === 'complete' || nativeResult.success)) {
                  this.reportStatus('complete', nativeResult.statusLabel || 'Complete!');
                  return;
                }
              } catch (_) {}
              if (videoFormat === 'mp4' && audioFormat === 'webm') {
                throw new Error('Incompatible audio container (received WebM audio for MP4 video container).');
              }
            }

            // In-browser WASM Mux (82% to 95%)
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
          console.warn(`[MediaSniff YouTube] Candidate ${cand.source} failed (${candErr.message}), trying next candidate...`);
          // If an Innertube client failed during stream download, lazily query the next Innertube client
          if (cand.source.startsWith('innertube:')) {
            await addInnertubeCandidate({ innertubeOnly: true });
          }
        }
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
      chrome.runtime.sendMessage({
        type: 'TRIGGER_DOWNLOAD_SAVE',
        url: url,
        filename: sanitized
      }, (response) => {
        setTimeout(() => URL.revokeObjectURL(url), 60000);
        if (chrome.runtime.lastError) {
          reject(new Error(chrome.runtime.lastError.message));
        } else if (response && response.success) {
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
    chrome.runtime.sendMessage({
      type: 'BACKGROUND_DOWNLOAD_PROGRESS',
      itemId: this.itemId,
      status: 'downloading',
      percent,
      statusLabel,
      speedLabel
    });
  }
  reportStatus(status, statusLabel, extra = {}) {
    chrome.runtime.sendMessage({
      type: 'BACKGROUND_DOWNLOAD_PROGRESS',
      itemId: this.itemId,
      status,
      percent: status === 'complete' ? 100 : 0,
      statusLabel,
      speedLabel: '',
      ...extra
    });
  }
}
chrome.runtime.onMessage.addListener((message, sender, sendResponse) => {
  if (message.type === 'PING_OFFSCREEN') {
    sendResponse({ ready: true });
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
    const task = new DownloadTask(itemId, item, downloadType, options);
    activeDownloads.set(itemId, task);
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