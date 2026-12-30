import { TSToMP4Converter } from "./lib/ts-converter.js";
import { FMP4ToMP4Converter } from "./lib/fmp4-converter.js";
import { MKVMuxer } from "./lib/mkv-muxer.js";
import { YouTubeDownloader } from "./lib/youtube-downloader.js";
import { Transmuxer } from "./lib/transmuxer.js";
import { WASMMuxer } from "./lib/muxer.js";
import { SegmentDownloader } from "./lib/segment-downloader.js";
import { HLSParser } from "./lib/hls-parser.js";
import { DASHParser } from "./lib/dash-parser.js";
import { MediaEligibilityDetector, StreamValidator } from "./lib/media-eligibility.js";

const urlParams = new URLSearchParams(window.location.search);
const itemId = urlParams.get("itemId");
const tabId = parseInt(urlParams.get("tabId"));
const qualityIndex = parseInt(urlParams.get("qualityIndex") || "0");
const audioIndex = parseInt(urlParams.get("audioIndex") || "0");
const ytQualityParam = urlParams.get("ytQuality") || "1080";
const isYouTubeParam = urlParams.get("isYouTube") === "1";
const embedMkvParam = urlParams.get("embedMkv") === "1";
const subIndicesParam = (urlParams.get("subIndices") || "")
  .split(",").map(s => parseInt(s, 10)).filter(n => !isNaN(n));
const audioIndicesParam = (urlParams.get("audioIndices") || "")
  .split(",").map(s => parseInt(s, 10)).filter(n => !isNaN(n));
let filename = urlParams.get("filename") || "download.mp4";

if (!/\.(mp4|m4a|mkv|webm)$/i.test(filename)) {
  filename = filename.replace(/\.[^.]+$/, '') + '.mp4';
}

async function fetchPlaylist(url, referer) {
  try {
    const response = await new Promise((resolve) => {
      chrome.runtime.sendMessage({ type: 'FETCH_MANIFEST', url, referer }, (resp) => {
        if (chrome.runtime.lastError) resolve(null);
        else resolve(resp);
      });
    });
    if (response && response.success && response.text) {
      return response.text;
    }
  } catch (_) {}

  const resp = await fetch(url, { credentials: 'include' });
  if (!resp.ok) {
    throw new Error(`Failed to fetch playlist (${resp.status} ${resp.statusText || 'Error'})`);
  }
  return await resp.text();
}

async function resolvePlaylistSegments(targetUrl, referer, variantIndex = 0) {
  const text = await fetchPlaylist(targetUrl, referer);
  let parsed;
  if (text.trim().startsWith('#EXTM3U')) {
    parsed = HLSParser.parse(text, targetUrl);
  } else if (text.trim().startsWith('<') && text.includes('<MPD')) {
    parsed = DASHParser.parse(text, targetUrl);
  } else {
    throw new Error('Unknown manifest format');
  }

  if (parsed.segments && parsed.segments.length > 0) {
    return {
      segments: parsed.segments,
      initUrl: parsed.initSegment || null,
      audioRenditions: parsed.audioRenditions || null,
      variants: parsed.variants || null
    };
  }
  if (parsed.variants && parsed.variants.length > 0) {
    const subVar = parsed.variants[variantIndex] || parsed.variants[0];
    const subUrl = subVar.url || subVar.uri;
    const subText = await fetchPlaylist(subUrl, referer);
    const subParsed = HLSParser.parse(subText, subUrl);
    return {
      segments: subParsed.segments || [],
      initUrl: subParsed.initSegment || null,
      audioRenditions: parsed.audioRenditions || null,
      variants: parsed.variants || null
    };
  }
  return { segments: [], initUrl: null, audioRenditions: parsed.audioRenditions || null, variants: parsed.variants || null };
}

async function writeBufferInBatches(buffer, writable, onProgress = () => {}) {
  const data = buffer instanceof Uint8Array ? buffer : new Uint8Array(buffer);
  const CHUNK = 4 * 1024 * 1024;
  for (let offset = 0; offset < data.length; offset += CHUNK) {
    const end = Math.min(offset + CHUNK, data.length);
    await writable.write(data.subarray(offset, end));
    onProgress(end / data.length);
  }
}

async function writeSegmentsToWritable(initBuffer, segments, writable, onProgress = () => {}) {
  const BATCH_LIMIT = 4 * 1024 * 1024;
  let totalBytes = initBuffer ? initBuffer.byteLength : 0;
  for (let i = 0; i < segments.length; i++) {
    if (segments[i]) totalBytes += segments[i].byteLength;
  }

  let batch = [];
  let batchBytes = 0;
  let written = 0;

  const flush = async () => {
    if (batchBytes === 0) return;
    const out = new Uint8Array(batchBytes);
    let off = 0;
    for (let i = 0; i < batch.length; i++) {
      out.set(batch[i], off);
      off += batch[i].length;
    }
    await writable.write(out);
    written += batchBytes;
    batch = [];
    batchBytes = 0;
    if (totalBytes > 0) onProgress(Math.min(1, written / totalBytes));
  };

  const pushPart = async (part) => {
    if (!part || part.byteLength === 0) return;
    const u8 = part instanceof Uint8Array ? part : new Uint8Array(part);
    if (u8.length >= BATCH_LIMIT) {
      await flush();
      await writable.write(u8);
      written += u8.length;
      if (totalBytes > 0) onProgress(Math.min(1, written / totalBytes));
      return;
    }
    if (batchBytes + u8.length > BATCH_LIMIT) {
      await flush();
    }
    batch.push(u8);
    batchBytes += u8.length;
  };

  if (initBuffer) await pushPart(initBuffer);
  for (let i = 0; i < segments.length; i++) {
    const seg = segments[i];
    segments[i] = null;
    await pushPart(seg);
  }
  await flush();
  onProgress(1);
}

function waitForAudioSaveClick(audioFilename, statusEl) {
  return new Promise((resolve) => {
    const card = document.querySelector(".card");
    const btn = document.createElement("button");
    btn.textContent = `Save Separate Audio (${audioFilename})`;
    btn.style.padding = "10px 18px";
    btn.style.marginTop = "14px";
    btn.style.cursor = "pointer";
    btn.onclick = () => {
      btn.disabled = true;
      btn.textContent = "Selecting file...";
      resolve(btn);
    };
    card.appendChild(btn);
    statusEl.textContent = `DRM video saved (unmuxed). Click below to save audio separately.`;
    statusEl.style.color = "#f59e0b";
  });
}

async function startDownload() {
  const statusEl = document.getElementById("status");
  const fillEl = document.getElementById("fill");
  let writable = null;
  
  try {
    statusEl.textContent = "Please select where to save the file...";
    const handle = await window.showSaveFilePicker({ suggestedName: filename });
    writable = await handle.createWritable();

    statusEl.textContent = "Preparing stream metadata...";
    const prepResp = await new Promise((resolve) => {
      chrome.runtime.sendMessage({
        type: "PREPARE_STREAM_TO_DISK",
        itemId,
        tabId: !isNaN(tabId) ? tabId : null,
        qualityIndex,
        audioIndex
      }, (resp) => {
        if (chrome.runtime.lastError) resolve({ success: false, error: chrome.runtime.lastError.message });
        else resolve(resp);
      });
    });

    let item = prepResp?.success ? prepResp.item : null;
    if (!item) {
      const msg = { type: "GET_MEDIA" };
      if (tabId && !isNaN(tabId)) msg.tabId = tabId;
      const response = await new Promise(r => chrome.runtime.sendMessage(msg, r));
      const allMedia = response?.media || [];
      item = allMedia.find(m => m.id === itemId);
    }
    if (!item) throw new Error(prepResp?.error || "Media item not found");

    const referer = prepResp?.referer || item.referer || null;
    const selectedVariant = item.variants?.[qualityIndex] || item.variants?.[0] || null;
    const initialElig = item.eligibility || MediaEligibilityDetector.classify(item);
    if (initialElig.showWarning) {
      statusEl.textContent = `⚠️ ${initialElig.warning}`;
    }

    const isYtItem = isYouTubeParam || item.source === 'youtube' || (item.url && (item.url.includes('youtube.com') || item.url.includes('googlevideo.com')));
    if (isYtItem) {
      await handleYouTubeStreamToDisk(item, writable, statusEl, fillEl);
      writable = null;
      return;
    }

    // Resolve video segments (exact parity with offscreen downloadMux/downloadStream)
    let videoSegments = null;
    let videoInitUrl = null;
    let targetUrl = item.url;

    if (item.variants && item.variants.length > 0) {
      const v = selectedVariant;
      targetUrl = v.url || v.uri || item.url;
      videoSegments = v.segments;
      videoInitUrl = v.initUrl || null;
    } else if (item.segments && item.segments.length > 0) {
      videoSegments = item.segments;
      videoInitUrl = item.initUrl || null;
    }

    if (!videoSegments || videoSegments.length === 0) {
      statusEl.textContent = "Fetching video playlist...";
      const resolved = await resolvePlaylistSegments(targetUrl, referer, qualityIndex);
      videoSegments = resolved.segments;
      videoInitUrl = resolved.initUrl;
      if (!item.audioRenditions?.length && resolved.audioRenditions?.length) {
        item.audioRenditions = resolved.audioRenditions;
      }
    }

    if (!videoSegments || videoSegments.length === 0) {
      throw new Error("No video segments found in stream.");
    }

    // Resolve optional separate audio rendition
    const audioRendition = item.audioRenditions?.[audioIndex] || item.audioRenditions?.[0] || null;
    let audioSegments = audioRendition?.segments || null;
    let audioInitUrl = audioRendition?.initUrl || null;
    const audioUrl = audioRendition?.url || audioRendition?.uri || null;
    if (audioRendition && (!audioSegments || audioSegments.length === 0 || !audioInitUrl) && audioUrl) {
      statusEl.textContent = "Fetching audio playlist...";
      const resolvedA = await resolvePlaylistSegments(audioUrl, referer, 0);
      audioSegments = resolvedA.segments;
      audioInitUrl = resolvedA.initUrl;
    }
    if (audioRendition && (!audioSegments || audioSegments.length === 0)) {
      throw new Error("Audio download failed: no audio segments found in playlist for required audio rendition.");
    }
    const hasSeparateAudio = Boolean(audioSegments && audioSegments.length > 0);

    // Download video segments via SegmentDownloader (handles byteRange, init objects, credentials, DNR referer, retries)
    const videoPctEnd = hasSeparateAudio ? 50 : 85;
    const videoDownloader = new SegmentDownloader({
      concurrency: 8,
      referer,
      onProgress: (p) => {
        const pct = Math.round((p.percent / 100) * videoPctEnd);
        fillEl.style.width = pct + "%";
        statusEl.textContent = `Downloading video: ${p.completed}/${p.total} (${pct}%)${p.speedLabel ? ' · ' + p.speedLabel : ''}`;
      }
    });
    let videoResult = await videoDownloader.downloadAll(videoSegments, videoInitUrl);
    const vFragCheck = StreamValidator.validateFragments(videoSegments, videoResult.segments, 'video');
    if (!vFragCheck.valid) {
      throw new Error(vFragCheck.error);
    }
    let drmDetected = initialElig.state === 'DRM_PROTECTED';
    if (videoResult.init) {
      const vInitCheck = StreamValidator.validateInitSegment(videoResult.init);
      if (!vInitCheck.valid) {
        console.warn('[MediaSniff Downloader] Video init segment warning:', vInitCheck.error);
      } else if (vInitCheck.protectionBoxes.length > 0) {
        drmDetected = true;
        console.warn('[MediaSniff Downloader] DRM protection boxes detected in video init:', vInitCheck.protectionBoxes);
      }
    }
    const codecCheck = StreamValidator.validateCodecCompatibility(selectedVariant?.codecs || '', audioRendition?.codecs || '', 'mp4');
    if (codecCheck.warnings.length > 0) {
      console.warn('[MediaSniff Downloader] Track codec warning:', codecCheck.warnings.join(' '));
    }
    const videoDetectedFmt = Transmuxer.detectFormat(videoResult.init, videoResult.segments[0]);

    // Download & probe audio rendition if present (exact parity with offscreen downloadMux)
    let audioResult = null;
    let isFmp4Audio = Boolean(audioInitUrl);
    let isTsAudio = false;
    if (hasSeparateAudio) {
      let preloadedFirstSegment = null;
      const renditionContainer = (audioRendition?.container || audioRendition?.mimeType || '').toLowerCase();
      if (renditionContainer.includes('mp2t') || renditionContainer.includes('ts')) {
        isTsAudio = true;
        isFmp4Audio = false;
      } else if (renditionContainer.includes('mp4') || renditionContainer.includes('cmaf')) {
        isFmp4Audio = true;
        isTsAudio = false;
      }

      const audioDownloader = new SegmentDownloader({
        concurrency: 8,
        referer,
        onProgress: (p) => {
          const pct = Math.round(50 + (p.percent / 100) * 35);
          fillEl.style.width = pct + "%";
          statusEl.textContent = `Downloading audio: ${p.completed}/${p.total} (${pct}%)${p.speedLabel ? ' · ' + p.speedLabel : ''}`;
        }
      });

      if (!isFmp4Audio && !isTsAudio && audioSegments.length > 0) {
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
              isFmp4Audio = true;
              isTsAudio = false;
            } else if (u8[0] === 0x47 || (u8[0] === 0xFF && (u8[1] & 0xF0) === 0xF0)) {
              isTsAudio = true;
              isFmp4Audio = false;
            } else {
              const detected = WASMMuxer.detectFormat(preloadedFirstSegment);
              if (detected === 'mp4') {
                isFmp4Audio = true;
                isTsAudio = false;
              } else {
                isTsAudio = true;
                isFmp4Audio = false;
              }
            }
          }
        } catch (probeErr) {
          console.warn('[MediaSniff Downloader] Failed probing first audio segment:', probeErr);
        }
      }

      if (audioRendition && isFmp4Audio && !audioInitUrl) {
        throw new Error('Audio initialization segment URL (EXT-X-MAP) is required but missing from fMP4/CMAF audio playlist.');
      }

      audioResult = await audioDownloader.downloadAll(audioSegments, isFmp4Audio ? audioInitUrl : null, preloadedFirstSegment);
      const aFragCheck = StreamValidator.validateFragments(audioSegments, audioResult.segments, 'audio');
      if (!aFragCheck.valid) {
        throw new Error(aFragCheck.error);
      }
      if (audioResult.init) {
        const aInitCheck = StreamValidator.validateInitSegment(audioResult.init);
        if (!aInitCheck.valid) {
          console.warn('[MediaSniff Downloader] Audio init segment warning:', aInitCheck.error);
        } else if (aInitCheck.protectionBoxes.length > 0) {
          drmDetected = true;
          console.warn('[MediaSniff Downloader] DRM protection boxes detected in audio init:', aInitCheck.protectionBoxes);
        }
      }
      if (audioRendition && isFmp4Audio && (!audioResult || !audioResult.init || audioResult.init.byteLength === 0)) {
        throw new Error('Audio initialization segment download failed: missing or empty for fMP4/CMAF audio.');
      }
    }

    // For DRM streams, do NOT mux — write raw video and raw audio separately
    if (drmDetected) {
      statusEl.textContent = "DRM stream detected — saving raw video without muxing...";
      fillEl.style.width = "88%";
      await writeSegmentsToWritable(videoResult.init, videoResult.segments, writable, (p) => {
        const overall = Math.round(88 + p * (hasSeparateAudio ? 6 : 11));
        fillEl.style.width = overall + "%";
        statusEl.textContent = `Writing raw DRM video (${Math.round(p * 100)}%)...`;
      });
      videoResult = null;
      await writable.close();
      writable = null;

      if (hasSeparateAudio && audioResult) {
        const audioExt = isTsAudio ? ".ts" : ".m4a";
        const audioFilename = filename.replace(/\.[^.]+$/, "") + audioExt;
        const audioBtn = await waitForAudioSaveClick(audioFilename, statusEl);
        let audioWritable = null;
        try {
          const audioHandle = await window.showSaveFilePicker({ suggestedName: audioFilename });
          audioWritable = await audioHandle.createWritable();
          audioBtn.style.display = "none";
          await writeSegmentsToWritable(audioResult.init, audioResult.segments, audioWritable, (p) => {
            const overall = Math.round(94 + p * 6);
            fillEl.style.width = overall + "%";
            statusEl.textContent = `Writing raw DRM audio (${Math.round(p * 100)}%)...`;
          });
          audioResult = null;
          fillEl.style.width = "100%";
          statusEl.textContent = "Finalizing audio file on disk...";
          await audioWritable.close();
          audioWritable = null;
          statusEl.textContent = "Saved DRM video and audio separately (unmuxed).";
          statusEl.style.color = "#f59e0b";
        } catch (audioSaveErr) {
          if (audioWritable) {
            try { await audioWritable.abort(); } catch (_) {}
          }
          throw audioSaveErr;
        }
      } else {
        fillEl.style.width = "100%";
        statusEl.textContent = "Saved raw DRM video without muxing.";
        statusEl.style.color = "#f59e0b";
      }
      return;
    }

    const wantsMkvDisk = Boolean(
      embedMkvParam ||
      audioIndicesParam.length > 1 ||
      /\.mkv$/i.test(filename) ||
      videoDetectedFmt === 'webm'
    );

    if (wantsMkvDisk && !drmDetected) {
      const subs = await fetchSubtitleEntries(item, subIndicesParam, referer);
      const selectedAIndices = audioIndicesParam.length > 0
        ? audioIndicesParam
        : (audioRendition ? [audioIndex] : []);
      const audioInputs = [];

      if (selectedAIndices.length === 1 && audioResult && selectedAIndices[0] === audioIndex) {
        let aIn = isTsAudio
          ? await TSToMP4Converter.convertToArrayBuffer(audioResult.segments)
          : { init: audioResult.init, segments: audioResult.segments };
        audioInputs.push({
          buffer: aIn,
          language: audioRendition?.language || 'und',
          name: audioRendition?.name || audioRendition?.language || 'Audio 1'
        });
        audioResult = null;
      } else {
        audioResult = null;
        for (let k = 0; k < selectedAIndices.length; k++) {
          const r = item.audioRenditions?.[selectedAIndices[k]];
          if (!r) continue;
          let rSegs = r.segments;
          let rInit = r.initUrl;
          const rUrl = r.url || r.uri;
          if ((!rSegs || rSegs.length === 0 || !rInit) && rUrl) {
            const rRes = await resolvePlaylistSegments(rUrl, referer, 0);
            rSegs = rRes.segments;
            rInit = rRes.initUrl;
          }
          if (!rSegs || rSegs.length === 0) continue;
          const dlA = new SegmentDownloader({ concurrency: 8, referer });
          const resA = await dlA.downloadAll(rSegs, rInit || null);
          const aFmt = Transmuxer.detectFormat(resA.init, resA.segments[0]);
          const aIn = aFmt === 'ts'
            ? await TSToMP4Converter.convertToArrayBuffer(resA.segments)
            : { init: resA.init, segments: resA.segments };
          audioInputs.push({
            buffer: aIn,
            language: r.language || 'und',
            name: r.name || r.language || `Audio ${k + 1}`
          });
        }
      }

      statusEl.textContent = "Muxing Matroska (.mkv) directly to disk...";
      const vIn = videoDetectedFmt === 'ts'
        ? await TSToMP4Converter.convertToArrayBuffer(videoResult.segments)
        : { init: videoResult.init, segments: videoResult.segments };
      await MKVMuxer.muxToWritable({ video: vIn, audios: audioInputs, subtitles: subs }, writable, (p) => {
        const overall = Math.round(88 + p * 11);
        fillEl.style.width = overall + "%";
        statusEl.textContent = `Writing MKV to disk (${Math.round(p * 100)}%)...`;
      });
      videoResult.segments.length = 0;
      videoResult = null;
      fillEl.style.width = "100%";
      statusEl.textContent = "Finalizing file on disk (flushing & closing)...";
      await writable.close();
      writable = null;
      statusEl.textContent = "Download Complete! Saved as MKV.";
      statusEl.style.color = "#4caf50";
      return;
    }

    // Mux & stream directly to disk
    if (videoDetectedFmt === 'ts' && (!hasSeparateAudio || isTsAudio)) {
      statusEl.textContent = "Transmuxing & writing MP4 to disk...";
      fillEl.style.width = "88%";
      const vSegs = videoResult.segments;
      const aSegs = audioResult ? audioResult.segments : null;
      videoResult = null;
      audioResult = null;
      await TSToMP4Converter.convertMuxToWritable(vSegs, aSegs, writable, (p) => {
        const overall = Math.round(88 + p * 11);
        fillEl.style.width = overall + "%";
        statusEl.textContent = `Writing MP4 to disk (${Math.round(p * 100)}%)...`;
      });
      vSegs.length = 0;
      if (aSegs) aSegs.length = 0;
    } else {
      statusEl.textContent = "Remuxing tracks to disk...";
      fillEl.style.width = "88%";

      const isVFrag = videoDetectedFmt === 'mp4' && (
        Boolean(videoResult.init) ||
        (videoResult.segments[0] && WASMMuxer.parseBoxes(new Uint8Array(videoResult.segments[0])).some(b => b.type === 'moof'))
      );
      const isAFrag = !audioResult || (
        Boolean(audioResult.init) ||
        (audioResult.segments?.[0] && WASMMuxer.parseBoxes(new Uint8Array(audioResult.segments[0])).some(b => b.type === 'moof'))
      );

      let usedDirectWritable = false;
      if (isVFrag && isAFrag) {
        try {
          await FMP4ToMP4Converter.convertToWritable(
            { init: videoResult.init, segments: videoResult.segments },
            audioResult ? { init: audioResult.init, segments: audioResult.segments } : null,
            writable,
            (p) => {
              const overall = Math.round(88 + p * 11);
              fillEl.style.width = overall + "%";
              statusEl.textContent = `Writing MP4 to disk (${Math.round(p * 100)}%)...`;
            }
          );
          videoResult.segments.length = 0;
          if (audioResult?.segments) audioResult.segments.length = 0;
          videoResult = null;
          audioResult = null;
          usedDirectWritable = true;
        } catch (convErr) {
          if (audioResult && convErr.message && convErr.message.includes('Audio')) {
            throw convErr;
          }
          console.warn('[MediaSniff Downloader] Direct segmented FMP4ToMP4Converter failed, falling back to WASMMuxer:', convErr);
        }
      }

      if (!usedDirectWritable) {
        let vBuf = Transmuxer.mergeToArrayBuffer(videoResult.init, videoResult.segments);
        videoResult = null;
        let aBuf = audioResult ? Transmuxer.mergeToArrayBuffer(audioResult.init, audioResult.segments) : null;
        audioResult = null;

        let muxedBuffer = await WASMMuxer.muxToArrayBuffer(vBuf, aBuf, (p) => {
          const overall = Math.round(88 + p * 5);
          fillEl.style.width = overall + "%";
          statusEl.textContent = `Muxing tracks (${Math.round(p * 100)}%)...`;
        });
        vBuf = null;
        aBuf = null;
        if (WASMMuxer.detectFormat(muxedBuffer) === 'ts') {
          muxedBuffer = TSToMP4Converter.convertToArrayBuffer([muxedBuffer]);
        }
        const val = WASMMuxer.validateMP4(new Uint8Array(muxedBuffer), hasSeparateAudio);
        if (!val.valid) {
          throw new Error(`Generated MP4 validation failed: ${val.error}`);
        }
        await writeBufferInBatches(muxedBuffer, writable, (p) => {
          const overall = Math.round(93 + p * 6);
          fillEl.style.width = overall + "%";
          statusEl.textContent = `Writing MP4 to disk (${Math.round(p * 100)}%)...`;
        });
        muxedBuffer = null;
      }
    }

    fillEl.style.width = "100%";
    statusEl.textContent = "Finalizing file on disk (flushing & closing)...";
    await writable.close();
    writable = null;

    if (drmDetected) {
      statusEl.textContent = "Saved MP4 (DRM-encrypted stream — unplayable without DRM license).";
      statusEl.style.color = "#f59e0b";
    } else {
      statusEl.textContent = "Download Complete! Saved as MP4.";
      statusEl.style.color = "#4caf50";
    }
    
  } catch (err) {
    console.error("[MediaSniff Downloader] Error:", err);
    statusEl.textContent = "Error: " + err.message;
    statusEl.style.color = "#f44336";
    if (writable) {
      try { await writable.abort(); } catch (_) {}
    }
  } finally {
    chrome.runtime.sendMessage({ type: "CLEAR_DOWNLOAD_HEADERS" }).catch(() => {});
  }
}

document.addEventListener("DOMContentLoaded", () => {
  // We need a user gesture to trigger showSaveFilePicker
  const btn = document.createElement("button");
  btn.textContent = "Start Download";
  btn.style.padding = "10px 20px";
  btn.style.cursor = "pointer";
  btn.onclick = () => {
    btn.style.display = "none";
    startDownload();
  };
  document.querySelector(".card").appendChild(btn);
});

async function fetchSubtitleEntries(item, subIndices, referer = null, fallbackCaptions = null) {
  const subs = Array.isArray(item?.subtitles) ? item.subtitles : [];
  if (subs.length === 0) return [];
  const targets = (Array.isArray(subIndices) && subIndices.length > 0)
    ? subIndices
    : (embedMkvParam ? subs.map((_, i) => i) : []);
  if (targets.length === 0) return [];

  let fbCaps = Array.isArray(fallbackCaptions) ? [...fallbackCaptions] : [];
  let loadedInnertubeCaps = false;
  const getCaps = async () => {
    if (loadedInnertubeCaps) return fbCaps;
    loadedInnertubeCaps = true;
    if (fbCaps.length > 0 || !item?.youtubeId) return fbCaps;
    try {
      const it = await YouTubeDownloader.getInnertubeStreams(item.youtubeId, {
        hintVisitorData: item.visitorData || null,
        hintPoToken: item.poToken || null
      });
      const c = YouTubeDownloader.extractCaptionsList(it?.playerResponse);
      if (c.length > 0) fbCaps = c;
    } catch (_) {}
    return fbCaps;
  };

  const tryReadText = async (url) => {
    if (!url) return '';
    if (url.includes('.m3u8')) {
      const m3u8Text = await fetchPlaylist(url, referer);
      const parsed = HLSParser.parse(m3u8Text, url);
      const parts = ['WEBVTT\n'];
      for (const seg of (parsed.segments || [])) {
        const sUrl = typeof seg === 'string' ? seg : seg?.url;
        if (!sUrl) continue;
        const segTxt = await fetchPlaylist(sUrl, referer);
        parts.push(segTxt.replace(/^WEBVTT.*[\r\n]*/i, '').replace(/^X-TIMESTAMP-MAP.*[\r\n]*/im, '').trim());
      }
      return parts.join('\n\n');
    }
    const txt = await fetchPlaylist(url, referer);
    return (txt && txt.trim()) ? txt : '';
  };

  const out = [];
  for (const idx of targets) {
    const sub = subs[idx];
    if (!sub?.url) continue;
    let text = '';
    const urls = [sub.url];
    if (item?.poToken && sub.url.includes('youtube.com/api/timedtext') && !sub.url.includes('pot=')) {
      urls.push(`${sub.url}&pot=${encodeURIComponent(item.poToken)}&potc=1`);
    }
    for (const u of urls) {
      try {
        text = await tryReadText(u);
        if (text) break;
      } catch (_) {}
    }
    if (!text && item?.youtubeId) {
      const caps = await getCaps();
      const wantLang = String(sub.language || '').toLowerCase();
      const wantBase = wantLang.split(/[-_]/)[0];
      const mCap = caps.find(c => String(c.language || '').toLowerCase() === wantLang)
        || caps.find(c => wantBase && String(c.language || '').toLowerCase().split(/[-_]/)[0] === wantBase);
      if (mCap?.url && !urls.includes(mCap.url)) {
        try { text = await tryReadText(mCap.url); } catch (_) {}
      }
    }
    if (text && text.trim()) {
      out.push({
        text,
        language: sub.language || 'und',
        name: sub.filename || sub.language || `Subtitle ${idx + 1}`
      });
    }
  }
  return out;
}

async function handleYouTubeStreamToDisk(item, writable, statusEl, fillEl) {
  const watchUrl = item.url || item.pageUrl || (item.youtubeId ? `https://www.youtube.com/watch?v=${item.youtubeId}` : null);
  if (!watchUrl) throw new Error('Missing YouTube URL');

  statusEl.textContent = "Resolving YouTube stream URLs...";
  fillEl.style.width = "5%";

  const selectedAudioIndices = audioIndicesParam.length > 0 ? audioIndicesParam : [audioIndex];
  const primaryAudioIdx = selectedAudioIndices[0] || 0;
  const primaryRend = item.audioRenditions?.[primaryAudioIdx] || null;
  const targetAudioLang = primaryRend?.language || null;
  const targetAudioTrackId = primaryRend?.id || null;
  const targetAudioName = primaryRend?.name || null;
  const wantsNonDefaultAudio = Boolean(
    (targetAudioLang && targetAudioLang !== 'und' && !primaryRend?.isDefault) ||
    (targetAudioTrackId && !primaryRend?.isDefault) ||
    selectedAudioIndices.length > 1
  );

  try {
    let resolved = await YouTubeDownloader.getDownloadUrl(watchUrl, ytQualityParam, {
      preferMp4: true,
      allowWebmForHd: true,
      hintVisitorData: item.visitorData || null,
      hintPoToken: item.poToken || null,
      hintJsUrl: item.jsUrl || null,
      targetAudioLang,
      targetAudioTrackId,
      targetAudioName,
      strictAudioMatch: wantsNonDefaultAudio
    });

    if (!resolved && wantsNonDefaultAudio) {
      resolved = await YouTubeDownloader.getDownloadUrl(watchUrl, ytQualityParam, {
        preferMp4: true,
        allowWebmForHd: true,
        hintVisitorData: item.visitorData || null,
        hintPoToken: item.poToken || null,
        hintJsUrl: item.jsUrl || null,
        targetAudioLang,
        targetAudioTrackId,
        targetAudioName,
        strictAudioMatch: false
      });
    }

    if (!resolved && item.rawAdaptiveFormats?.length > 0) {
      const solvedJsUrl = await YouTubeDownloader.getWatchJsUrl(item.youtubeId || YouTubeDownloader._extractVideoId(watchUrl), item.jsUrl);
      const solvedList = await YouTubeDownloader.resolveFormatsWithSolver(item.rawAdaptiveFormats, solvedJsUrl, item.poToken || null);
      const targetHeight = parseInt(ytQualityParam, 10) || 1080;
      const vPool = solvedList.filter(f => f.resolvedUrl && f.mimeType?.startsWith('video/'))
        .sort((a, b) => ((b.height || 0) - (a.height || 0)) || ((b.bitrate || 0) - (a.bitrate || 0)));
      const aPool = solvedList.filter(f => f.resolvedUrl && f.mimeType?.startsWith('audio/'))
        .sort((a, b) => (b.bitrate || 0) - (a.bitrate || 0));
      const vBest = vPool.find(f => (f.height || 0) <= targetHeight) || vPool[0];
      const aBest = YouTubeDownloader.selectAudioStream(aPool, { targetAudioLang, targetAudioTrackId, targetAudioName, strict: false });
      if (vBest?.resolvedUrl && aBest?.resolvedUrl) {
        resolved = {
          url: vBest.resolvedUrl,
          audioUrl: aBest.resolvedUrl,
          audioTracks: YouTubeDownloader.extractAudioTracksMap(aPool),
          isCombined: false,
          clientOrigin: 'https://www.youtube.com',
          clientReferer: 'https://www.youtube.com/'
        };
      }
    }

    if (!resolved) {
      const targetHeight = parseInt(ytQualityParam, 10) || 1080;
      const directVideos = item.directVideoUrls || {};
      const vUrl = directVideos[String(targetHeight)] || directVideos['default'] || Object.values(directVideos)[0] || item.videoUrl;
      const directAud = item.directAudioUrls || {};
      const isWebmV = Boolean(vUrl && (vUrl.includes('mime=video%2Fwebm') || vUrl.includes('mime=video/webm')));
      const aUrl = isWebmV ? (directAud.webm || directAud.default || item.audioUrl) : (directAud.mp4 || directAud.default || directAud.webm || item.audioUrl);
      if (vUrl) {
        resolved = {
          url: vUrl,
          audioUrl: aUrl || null,
          isCombined: !aUrl,
          clientOrigin: 'https://www.youtube.com',
          clientReferer: 'https://www.youtube.com/'
        };
      }
    }

    if (!resolved || !resolved.url) {
      throw new Error('Unable to resolve YouTube stream URLs.');
    }

    const fetchOpts = {
      userAgent: resolved.clientUserAgent || null,
      origin: resolved.clientOrigin || null,
      referer: resolved.clientReferer || null
    };

    if (resolved.isCombined) {
      const buf = await YouTubeDownloader.downloadStreamBuffer(resolved.url, (p) => {
        const pct = Math.round(10 + p.percent * 0.78);
        fillEl.style.width = pct + "%";
        statusEl.textContent = `Downloading video: ${p.sizeLabel} (${pct}%)${p.speedLabel ? ' · ' + p.speedLabel : ''}`;
      }, null, fetchOpts);

      statusEl.textContent = "Writing video directly to disk...";
      fillEl.style.width = "90%";
      await writeBufferInBatches(buf, writable, (p) => {
        fillEl.style.width = Math.round(90 + p * 9) + "%";
      });
    } else {
      const videoBuf = await YouTubeDownloader.downloadStreamBuffer(resolved.url, (p) => {
        const pct = Math.round(10 + p.percent * 0.40);
        fillEl.style.width = pct + "%";
        statusEl.textContent = `Downloading video: ${p.sizeLabel} (${pct}%)${p.speedLabel ? ' · ' + p.speedLabel : ''}`;
      }, null, fetchOpts);

      let audioBuf = await YouTubeDownloader.downloadStreamBuffer(resolved.audioUrl, (p) => {
        const pct = Math.round(50 + p.percent * 0.30);
        fillEl.style.width = pct + "%";
        statusEl.textContent = `Downloading audio: ${p.sizeLabel} (${pct}%)${p.speedLabel ? ' · ' + p.speedLabel : ''}`;
      }, null, fetchOpts);

      const vFmt = WASMMuxer.detectFormat(videoBuf);
      const aFmt = WASMMuxer.detectFormat(audioBuf);
      const wantsMultiAudio = selectedAudioIndices.length > 1 && resolved.audioTracks?.length > 1;
      const useMkv = embedMkvParam || wantsMultiAudio || vFmt === 'webm' || aFmt === 'webm' || /\.mkv$/i.test(filename);

      if (useMkv) {
        const audioInputs = [{
          buffer: audioBuf,
          language: targetAudioLang || primaryRend?.language || 'und',
          name: primaryRend?.name || 'Audio 1'
        }];
        if (wantsMultiAudio) {
          const seenAud = new Set([resolved.audioUrl]);
          for (const aIdx of selectedAudioIndices) {
            if (aIdx === primaryAudioIdx) continue;
            const r = item.audioRenditions?.[aIdx];
            const tr = resolved.audioTracks.find(t =>
              (r?.id && t.trackId === r.id) ||
              (r?.language && r.language !== 'und' && t.language && String(t.language).toLowerCase().split(/[-_]/)[0] === String(r.language).toLowerCase().split(/[-_]/)[0]) ||
              (r?.name && t.name && String(t.name).toLowerCase() === String(r.name).toLowerCase())
            ) || resolved.audioTracks[aIdx];
            if (!tr?.url || seenAud.has(tr.url)) continue;
            seenAud.add(tr.url);
            statusEl.textContent = `Downloading extra audio (${r?.name || tr.name})...`;
            const extraBuf = await YouTubeDownloader.downloadStreamBuffer(tr.url, () => {}, null, fetchOpts);
            if (extraBuf && extraBuf.byteLength > 0) {
              audioInputs.push({ buffer: extraBuf, language: r?.language || tr.language || 'und', name: r?.name || tr.name || 'Audio' });
            }
          }
        }
        statusEl.textContent = "Muxing MKV directly to disk...";
        const subs = await fetchSubtitleEntries(item, subIndicesParam, 'https://www.youtube.com/', resolved.captions || []);
        await MKVMuxer.muxToWritable({
          video: videoBuf,
          audios: audioInputs,
          subtitles: subs
        }, writable, (p) => {
          const pct = Math.round(80 + p * 19);
          fillEl.style.width = pct + "%";
          statusEl.textContent = `Writing MKV to disk (${Math.round(p * 100)}%)...`;
        });
      } else {
        statusEl.textContent = "Muxing standard seekable MP4 directly to disk...";
        await FMP4ToMP4Converter.convertToWritable(videoBuf, audioBuf, writable, (p) => {
          const pct = Math.round(80 + p * 19);
          fillEl.style.width = pct + "%";
          statusEl.textContent = `Writing MP4 to disk (${Math.round(p * 100)}%)...`;
        });
      }
    }

    fillEl.style.width = "100%";
    statusEl.textContent = "Finalizing file on disk (flushing & closing)...";
    await writable.close();
    statusEl.textContent = "Download Complete! Saved directly to disk.";
    statusEl.style.color = "#4caf50";
  } catch (ytErr) {
    try { await writable.abort(); } catch (_) {}
    throw ytErr;
  } finally {
    await YouTubeDownloader._clearClientHeaders();
  }
}
