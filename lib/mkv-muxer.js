/**
 * MediaSniff — Pure-JS Matroska (.mkv) & WebM Demuxer/Muxer
 *
 * Supports muxing arbitrary combinations of:
 *   - WebM inputs: VP8 (V_VP8), VP9 (V_VP9), AV1 (V_AV1), Opus (A_OPUS), Vorbis (A_VORBIS)
 *   - ISO BMFF / fMP4 inputs: AVC/H.264, HEVC/H.265, AV1, VP9, AAC (A_AAC), Opus (A_OPUS)
 *   - Multiple audio tracks (multi-language) with ISO-639-2 language metadata
 *   - Embedded subtitles (WebVTT / SRT -> S_TEXT/UTF8 BlockGroup + BlockDuration)
 *   - SeekHead + Info(Duration) + Cues keyframe index for instant seeking
 *   - Both Blob output (in-browser downloads) and batched FileSystemWritableFileStream output
 */

import { FMP4ToMP4Converter } from './fmp4-converter.js';

const ISO_639_1_TO_2 = {
  en: 'eng', hi: 'hin', ta: 'tam', te: 'tel', ml: 'mal', kn: 'kan', bn: 'ben',
  mr: 'mar', gu: 'guj', pa: 'pan', ur: 'urd', es: 'spa', fr: 'fre', de: 'ger',
  it: 'ita', pt: 'por', ru: 'rus', ja: 'jpn', ko: 'kor', zh: 'chi', ar: 'ara',
  tr: 'tur', vi: 'vie', th: 'tha', id: 'ind', ms: 'may', nl: 'dut', pl: 'pol',
  uk: 'ukr', sv: 'swe', no: 'nor', da: 'dan', fi: 'fin', cs: 'ces', el: 'ell',
  he: 'heb', ro: 'rum', hu: 'hun', bg: 'bul', hr: 'hrv', sr: 'srp', sk: 'slo',
  sl: 'slv', lt: 'lit', lv: 'lav', et: 'est'
};

export function toMatroskaLang(lang) {
  if (!lang || typeof lang !== 'string') return 'und';
  const base = lang.trim().toLowerCase().split(/[-_]/)[0];
  if (ISO_639_1_TO_2[base]) return ISO_639_1_TO_2[base];
  if (/^[a-z]{3}$/.test(base)) return base;
  return 'und';
}

// ─── Low-level EBML Encoding Helpers ────────────────────────────────────────

function readVintId(u8, offset) {
  if (offset >= u8.length) return null;
  const first = u8[offset];
  if (first === 0) return null;
  let mask = 0x80;
  let len = 1;
  while (len <= 4 && (first & mask) === 0) {
    mask >>= 1;
    len++;
  }
  if (len > 4 || offset + len > u8.length) return null;
  let id = 0;
  for (let i = 0; i < len; i++) {
    id = (id * 256) + u8[offset + i];
  }
  return { id, length: len };
}

function readVintSize(u8, offset, allowSigned = false) {
  if (offset >= u8.length) return null;
  const first = u8[offset];
  if (first === 0) return null;
  let mask = 0x80;
  let len = 1;
  while (len <= 8 && (first & mask) === 0) {
    mask >>= 1;
    len++;
  }
  if (len > 8 || offset + len > u8.length) return null;

  let val = BigInt(first & (mask - 1));
  let allOnes = (first & (mask - 1)) === (mask - 1);
  for (let i = 1; i < len; i++) {
    const b = u8[offset + i];
    val = (val << 8n) | BigInt(b);
    if (b !== 0xff) allOnes = false;
  }

  if (!allowSigned && allOnes) {
    return { value: -1, unknown: true, length: len };
  }
  if (allowSigned && !allOnes) {
    const bias = (1n << BigInt(len * 7 - 1)) - 1n;
    return { value: Number(val - bias), unknown: false, length: len };
  }
  return { value: Number(val), unknown: false, length: len };
}

function readUIntBE(u8, offset, len) {
  let val = 0;
  for (let i = 0; i < len; i++) {
    val = val * 256 + u8[offset + i];
  }
  return val;
}

function readFloatBE(u8, offset, len) {
  const view = new DataView(u8.buffer, u8.byteOffset + offset, len);
  if (len === 4) return view.getFloat32(0, false);
  if (len === 8) return view.getFloat64(0, false);
  return 0;
}

function readUtf8(u8, offset, len) {
  const slice = u8.subarray(offset, offset + len);
  let end = slice.length;
  while (end > 0 && slice[end - 1] === 0) end--;
  return new TextDecoder('utf-8').decode(slice.subarray(0, end));
}

function encodeVintSize(size) {
  const n = BigInt(size);
  if (n < 0x7fn) {
    return new Uint8Array([0x80 | Number(n)]);
  }
  if (n < 0x3fffn) {
    return new Uint8Array([0x40 | Number(n >> 8n), Number(n & 0xffn)]);
  }
  if (n < 0x1fffffn) {
    return new Uint8Array([0x20 | Number(n >> 16n), Number((n >> 8n) & 0xffn), Number(n & 0xffn)]);
  }
  if (n < 0x0fffffffn) {
    return new Uint8Array([
      0x10 | Number(n >> 24n),
      Number((n >> 16n) & 0xffn),
      Number((n >> 8n) & 0xffn),
      Number(n & 0xffn)
    ]);
  }
  if (n < 0x07ffffffffn) {
    return new Uint8Array([
      0x08 | Number(n >> 32n),
      Number((n >> 24n) & 0xffn),
      Number((n >> 16n) & 0xffn),
      Number((n >> 8n) & 0xffn),
      Number(n & 0xffn)
    ]);
  }
  const out = new Uint8Array(8);
  out[0] = 0x01;
  for (let i = 7; i >= 1; i--) {
    out[i] = Number((n >> BigInt((7 - i) * 8)) & 0xffn);
  }
  return out;
}

function encodeTrackVint(trackNum) {
  if (trackNum < 127) {
    return new Uint8Array([0x80 | trackNum]);
  }
  if (trackNum < 16383) {
    return new Uint8Array([0x40 | (trackNum >> 8), trackNum & 0xff]);
  }
  throw new Error(`Track number ${trackNum} exceeds supported VINT range`);
}

function encodeUInt(value, fixedBytes = 0) {
  const n = BigInt(Math.max(0, Math.floor(value)));
  if (fixedBytes > 0) {
    const out = new Uint8Array(fixedBytes);
    for (let i = fixedBytes - 1; i >= 0; i--) {
      out[i] = Number((n >> BigInt((fixedBytes - 1 - i) * 8)) & 0xffn);
    }
    return out;
  }
  if (n === 0n) return new Uint8Array([0]);
  const bytes = [];
  let tmp = n;
  while (tmp > 0n) {
    bytes.unshift(Number(tmp & 0xffn));
    tmp >>= 8n;
  }
  return new Uint8Array(bytes);
}

function encodeFloat64(val) {
  const out = new Uint8Array(8);
  new DataView(out.buffer).setFloat64(0, val, false);
  return out;
}

function encodeAscii(str) {
  const s = String(str || '');
  const out = new Uint8Array(s.length);
  for (let i = 0; i < s.length; i++) out[i] = s.charCodeAt(i) & 0xff;
  return out;
}

function encodeUtf8(str) {
  return new TextEncoder().encode(String(str || ''));
}

function concatBytes(parts) {
  let total = 0;
  for (let i = 0; i < parts.length; i++) {
    total += parts[i].byteLength;
  }
  const out = new Uint8Array(total);
  let off = 0;
  for (let i = 0; i < parts.length; i++) {
    const p = parts[i];
    out.set(p instanceof Uint8Array ? p : new Uint8Array(p), off);
    off += p.byteLength;
  }
  return out;
}

function idBytes(idNum) {
  if (idNum <= 0xff) return new Uint8Array([idNum]);
  if (idNum <= 0xffff) return new Uint8Array([idNum >> 8, idNum & 0xff]);
  if (idNum <= 0xffffff) return new Uint8Array([(idNum >> 16) & 0xff, (idNum >> 8) & 0xff, idNum & 0xff]);
  return new Uint8Array([
    (idNum >>> 24) & 0xff,
    (idNum >>> 16) & 0xff,
    (idNum >>> 8) & 0xff,
    idNum & 0xff
  ]);
}

function ebmlEl(idNum, payloadParts) {
  const payload = Array.isArray(payloadParts) ? concatBytes(payloadParts) : (payloadParts instanceof Uint8Array ? payloadParts : new Uint8Array(payloadParts));
  const idArr = idBytes(idNum);
  const szArr = encodeVintSize(payload.byteLength);
  return concatBytes([idArr, szArr, payload]);
}

function ebmlElHeader(idNum, payloadLen) {
  return concatBytes([idBytes(idNum), encodeVintSize(payloadLen)]);
}

// ─── Matroska Element IDs ───────────────────────────────────────────────────
const ID_EBML = 0x1A45DFA3;
const ID_EBML_VERSION = 0x4286;
const ID_EBML_READ_VERSION = 0x42F7;
const ID_EBML_MAX_ID_LEN = 0x42F2;
const ID_EBML_MAX_SIZE_LEN = 0x42F3;
const ID_DOCTYPE = 0x4282;
const ID_DOCTYPE_VERSION = 0x4287;
const ID_DOCTYPE_READ_VERSION = 0x4285;

const ID_SEGMENT = 0x18538067;
const ID_SEEK_HEAD = 0x114D9B74;
const ID_SEEK = 0x4DBB;
const ID_SEEK_ID = 0x53AB;
const ID_SEEK_POSITION = 0x53AC;

const ID_INFO = 0x1549A966;
const ID_TIMESTAMP_SCALE = 0x2AD7B1;
const ID_MUXING_APP = 0x4D80;
const ID_WRITING_APP = 0x5741;
const ID_DURATION = 0x4489;

const ID_TRACKS = 0x1654AE6B;
const ID_TRACK_ENTRY = 0xAE;
const ID_TRACK_NUMBER = 0xD7;
const ID_TRACK_UID = 0x73C5;
const ID_TRACK_TYPE = 0x83;
const ID_FLAG_ENABLED = 0xB9;
const ID_FLAG_DEFAULT = 0x88;
const ID_FLAG_LACING = 0x9C;
const ID_DEFAULT_DURATION = 0x23E383;
const ID_TRACK_NAME = 0x536E;
const ID_LANGUAGE = 0x22B59C;
const ID_CODEC_ID = 0x86;
const ID_CODEC_PRIVATE = 0x63A2;
const ID_CODEC_DELAY = 0x56AA;
const ID_SEEK_PRE_ROLL = 0x56BB;
const ID_VIDEO = 0xE0;
const ID_PIXEL_WIDTH = 0xB0;
const ID_PIXEL_HEIGHT = 0xBA;
const ID_AUDIO = 0xE1;
const ID_SAMPLING_FREQ = 0xB5;
const ID_CHANNELS = 0x9F;
const ID_BIT_DEPTH = 0x6264;

const ID_CLUSTER = 0x1F43B675;
const ID_CLUSTER_TIMESTAMP = 0xE7;
const ID_SIMPLE_BLOCK = 0xA3;
const ID_BLOCK_GROUP = 0xA0;
const ID_BLOCK = 0xA1;
const ID_BLOCK_DURATION = 0x9B;

const ID_CUES = 0x1C53BB6B;
const ID_CUE_POINT = 0xBB;
const ID_CUE_TIME = 0xB3;
const ID_CUE_TRACK_POSITIONS = 0xB7;
const ID_CUE_TRACK = 0xF7;
const ID_CUE_CLUSTER_POSITION = 0xF1;

export class MKVMuxer {
  // ─── Subtitle Parsers (WebVTT / SRT -> cues) ──────────────────────────────

  static parseTimestampMs(raw) {
    const clean = String(raw || '').trim().replace(',', '.');
    const parts = clean.split(':');
    if (parts.length === 3) {
      const h = parseInt(parts[0], 10) || 0;
      const m = parseInt(parts[1], 10) || 0;
      const s = parseFloat(parts[2]) || 0;
      return Math.round(((h * 3600) + (m * 60) + s) * 1000);
    }
    if (parts.length === 2) {
      const m = parseInt(parts[0], 10) || 0;
      const s = parseFloat(parts[1]) || 0;
      return Math.round(((m * 60) + s) * 1000);
    }
    return Math.round((parseFloat(clean) || 0) * 1000);
  }

  static parseSubtitles(rawText) {
    if (!rawText || typeof rawText !== 'string') return [];
    const trimmed = rawText.replace(/^\uFEFF/, '').trim();
    const decodeEntities = (s) => s
      .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(parseInt(n, 10)))
      .replace(/&#x([0-9a-fA-F]+);/g, (_, h) => String.fromCodePoint(parseInt(h, 16)))
      .replace(/&amp;/g, '&')
      .replace(/&lt;/g, '<')
      .replace(/&gt;/g, '>')
      .replace(/&quot;/g, '"')
      .replace(/&#39;|&apos;/g, "'")
      .replace(/&nbsp;/g, ' ');

    const cues = [];

    // Support YouTube XML timedtext responses (<transcript><text start=".." dur=".."> or <timedtext><p t=".." d="..">)
    if (trimmed.startsWith('<')) {
      const xmlTextRe = /<text\b([^>]*)>([\s\S]*?)<\/text>/gi;
      let m;
      while ((m = xmlTextRe.exec(trimmed)) !== null) {
        const attrs = m[1];
        const startM = attrs.match(/\bstart="([^"]+)"/i);
        const durM = attrs.match(/\bdur="([^"]+)"/i);
        if (!startM) continue;
        const startMs = Math.round(parseFloat(startM[1]) * 1000);
        const durMs = durM ? Math.round(parseFloat(durM[1]) * 1000) : 2000;
        const text = decodeEntities(m[2].replace(/<[^>]+>/g, '')).trim();
        if (Number.isFinite(startMs) && durMs > 0 && text) {
          cues.push({ startMs, endMs: startMs + durMs, text });
        }
      }
      if (cues.length === 0) {
        const srv3Re = /<p\b([^>]*)>([\s\S]*?)<\/p>/gi;
        while ((m = srv3Re.exec(trimmed)) !== null) {
          const attrs = m[1];
          const tM = attrs.match(/\bt="(\d+)"/i);
          const dM = attrs.match(/\bd="(\d+)"/i);
          if (!tM) continue;
          const startMs = parseInt(tM[1], 10);
          const durMs = dM ? parseInt(dM[1], 10) : 2000;
          const text = decodeEntities(m[2].replace(/<[^>]+>/g, '')).trim();
          if (Number.isFinite(startMs) && durMs > 0 && text) {
            cues.push({ startMs, endMs: startMs + durMs, text });
          }
        }
      }
      if (cues.length > 0) {
        return MKVMuxer.deduplicateSubtitleCues(cues);
      }
    }

    const normalized = trimmed.replace(/\r\n?/g, '\n');
    const blocks = normalized.split(/\n{2,}/);

    for (const block of blocks) {
      const lines = block.split('\n').map(l => l.trimEnd()).filter(Boolean);
      if (lines.length === 0) continue;

      // Skip WebVTT header and non-cue metadata blocks
      if (/^(WEBVTT|NOTE|STYLE|REGION)\b/i.test(lines[0])) continue;

      let timingIdx = -1;
      for (let i = 0; i < Math.min(lines.length, 3); i++) {
        if (lines[i].includes('-->')) {
          timingIdx = i;
          break;
        }
      }
      if (timingIdx === -1) continue;

      const timingLine = lines[timingIdx];
      const m = timingLine.match(/(\d{1,2}:)?\d{1,2}:\d{2}[.,]\d{1,3}\s*-->\s*(\d{1,2}:)?\d{1,2}:\d{2}[.,]\d{1,3}/);
      if (!m) continue;

      const [startStr, endStr] = m[0].split('-->').map(s => s.trim());
      const startMs = MKVMuxer.parseTimestampMs(startStr);
      const endMs = MKVMuxer.parseTimestampMs(endStr);
      if (endMs <= startMs) continue;

      const rawBody = lines.slice(timingIdx + 1).join('\n');
      const cleanedText = rawBody
        .replace(/<\d{1,2}:\d{2}(?::\d{2})?[.,]\d{1,3}>/g, '')
        .replace(/<\/?[a-z][^>]*>/gi, '')
        .replace(/&amp;/g, '&')
        .replace(/&lt;/g, '<')
        .replace(/&gt;/g, '>')
        .replace(/&nbsp;/gi, ' ')
        .trim();

      if (cleanedText) {
        cues.push({ startMs, endMs, text: cleanedText });
      }
    }

    return MKVMuxer.deduplicateSubtitleCues(cues);
  }

  static deduplicateSubtitleCues(rawCues) {
    if (!Array.isArray(rawCues) || rawCues.length === 0) return [];

    // Collapse repeated consecutive lines within each individual cue first
    const normalized = [];
    for (const c of rawCues) {
      if (!c || !Number.isFinite(c.startMs) || !Number.isFinite(c.endMs) || c.endMs <= c.startMs) continue;
      const lines = String(c.text || '')
        .replace(/\r\n?/g, '\n')
        .split('\n')
        .map(l => l.trim())
        .filter(Boolean);
      const dedupLines = [];
      for (const line of lines) {
        if (dedupLines.length === 0 || dedupLines[dedupLines.length - 1] !== line) {
          dedupLines.push(line);
        }
      }
      if (dedupLines.length === 0) continue;
      normalized.push({
        startMs: Math.round(c.startMs),
        endMs: Math.round(c.endMs),
        text: dedupLines.join('\n')
      });
    }

    normalized.sort((a, b) => (a.startMs - b.startMs) || (a.endMs - b.endMs));

    const cleaned = [];
    for (const cur of normalized) {
      // Merge with any recently added active overlapping cue having identical text
      let mergedActive = false;
      const scanFloor = Math.max(0, cleaned.length - 16);
      for (let i = cleaned.length - 1; i >= scanFloor; i--) {
        const active = cleaned[i];
        if (active.endMs + 20 >= cur.startMs && active.text === cur.text) {
          active.endMs = Math.max(active.endMs, cur.endMs);
          mergedActive = true;
          break;
        }
      }
      if (mergedActive) continue;

      const prev = cleaned[cleaned.length - 1];
      if (prev) {
        const prevLines = prev.text.split('\n');
        const curLines = cur.text.split('\n');
        const prevLastLine = prevLines[prevLines.length - 1];

        // YouTube rolling VTT pause cue (<= 150ms repeating previous last line)
        if ((cur.endMs - cur.startMs) <= 150 && curLines.length === 1 && curLines[0] === prevLastLine && cur.startMs <= prev.endMs + 50) {
          prev.endMs = Math.max(prev.endMs, cur.endMs);
          continue;
        }

        // YouTube rolling 2-line caption repeating the previous cue's line on top
        if (curLines.length > 1 && curLines[0] === prevLastLine && cur.startMs <= prev.endMs + 100) {
          curLines.shift();
          cur.text = curLines.join('\n').trim();
          if (!cur.text) continue;
        }

        // Trim tiny transition overlaps when rolling text advances
        if (cur.startMs < prev.endMs && (prev.endMs - cur.startMs) <= 150) {
          prev.endMs = cur.startMs;
        }
      }

      if (cur.endMs > cur.startMs && cur.text) {
        cleaned.push(cur);
      }
    }

    return cleaned.filter(c => c.endMs > c.startMs && c.text);
  }

  // ─── WebM / Matroska Demuxer ──────────────────────────────────────────────

  static _unpackBlockFrames(blockBytes) {
    if (blockBytes.length < 4) return [];
    const trackVint = readVintSize(blockBytes, 0, false);
    if (!trackVint || trackVint.length + 3 > blockBytes.length) return [];

    let off = trackVint.length;
    const relTime = new DataView(blockBytes.buffer, blockBytes.byteOffset + off, 2).getInt16(0, false);
    off += 2;
    const flags = blockBytes[off++];
    const keyframe = (flags & 0x80) !== 0;
    const lacing = (flags >> 1) & 0x03;

    const payload = blockBytes.subarray(off);
    const frames = [];

    if (lacing === 0 || payload.length === 0) {
      frames.push(payload);
    } else {
      const numFramesMinus1 = payload[0];
      const numFrames = numFramesMinus1 + 1;
      let pOff = 1;
      const sizes = [];

      if (lacing === 1) {
        // Xiph lacing
        for (let i = 0; i < numFrames - 1; i++) {
          let sz = 0;
          while (pOff < payload.length) {
            const b = payload[pOff++];
            sz += b;
            if (b !== 255) break;
          }
          sizes.push(sz);
        }
      } else if (lacing === 2) {
        // Fixed-size lacing
        const each = Math.floor((payload.length - 1) / numFrames);
        for (let i = 0; i < numFrames - 1; i++) sizes.push(each);
      } else if (lacing === 3) {
        // EBML lacing
        const first = readVintSize(payload, pOff, false);
        if (first && !first.unknown) {
          sizes.push(first.value);
          pOff += first.length;
          let prev = first.value;
          for (let i = 1; i < numFrames - 1; i++) {
            const delta = readVintSize(payload, pOff, true);
            if (!delta) break;
            pOff += delta.length;
            prev += delta.value;
            sizes.push(Math.max(0, prev));
          }
        }
      }

      let used = 0;
      for (const s of sizes) {
        if (pOff + used + s <= payload.length) {
          frames.push(payload.subarray(pOff + used, pOff + used + s));
          used += s;
        }
      }
      if (pOff + used <= payload.length) {
        frames.push(payload.subarray(pOff + used));
      }
    }

    return { trackNumber: trackVint.value, relTime, keyframe, frames };
  }

  static extractFromWebM(bufferInput, { language = 'und', name = '' } = {}) {
    const u8 = bufferInput instanceof Uint8Array ? bufferInput : new Uint8Array(bufferInput);
    const len = u8.length;

    let timestampScale = 1000000; // ns per tick
    const trackMetaMap = new Map();
    const trackFramesMap = new Map();

    const walk = (start, end, cb) => {
      let off = start;
      while (off < end) {
        const idInfo = readVintId(u8, off);
        if (!idInfo) break;
        const sizeInfo = readVintSize(u8, off + idInfo.length, false);
        if (!sizeInfo) break;
        const dataStart = off + idInfo.length + sizeInfo.length;
        const dataEnd = sizeInfo.unknown ? end : Math.min(end, dataStart + sizeInfo.value);
        if (dataEnd < dataStart) break;
        cb(idInfo.id, dataStart, dataEnd);
        if (sizeInfo.unknown && dataEnd === end) break;
        off = dataEnd;
      }
    };

    const parseTrackEntry = (start, end) => {
      const t = {
        trackNumber: 1,
        trackType: 1,
        codecId: '',
        codecPrivate: null,
        defaultDuration: 0,
        codecDelay: 0,
        seekPreRoll: 0,
        language: toMatroskaLang(language),
        name,
        width: 0,
        height: 0,
        sampleRate: 48000,
        channels: 2,
        bitDepth: 0
      };
      walk(start, end, (id, s, e) => {
        if (id === ID_TRACK_NUMBER) t.trackNumber = readUIntBE(u8, s, e - s);
        else if (id === ID_TRACK_TYPE) t.trackType = readUIntBE(u8, s, e - s);
        else if (id === ID_CODEC_ID) t.codecId = readUtf8(u8, s, e - s);
        else if (id === ID_CODEC_PRIVATE) t.codecPrivate = u8.subarray(s, e);
        else if (id === ID_DEFAULT_DURATION) t.defaultDuration = readUIntBE(u8, s, e - s);
        else if (id === ID_CODEC_DELAY) t.codecDelay = readUIntBE(u8, s, e - s);
        else if (id === ID_SEEK_PRE_ROLL) t.seekPreRoll = readUIntBE(u8, s, e - s);
        else if (id === ID_LANGUAGE && t.language === 'und') t.language = toMatroskaLang(readUtf8(u8, s, e - s));
        else if (id === ID_VIDEO) {
          walk(s, e, (vid, vs, ve) => {
            if (vid === ID_PIXEL_WIDTH) t.width = readUIntBE(u8, vs, ve - vs);
            else if (vid === ID_PIXEL_HEIGHT) t.height = readUIntBE(u8, vs, ve - vs);
          });
        } else if (id === ID_AUDIO) {
          walk(s, e, (aid, as, ae) => {
            if (aid === ID_SAMPLING_FREQ) t.sampleRate = readFloatBE(u8, as, ae - as);
            else if (aid === ID_CHANNELS) t.channels = readUIntBE(u8, as, ae - as);
            else if (aid === ID_BIT_DEPTH) t.bitDepth = readUIntBE(u8, as, ae - as);
          });
        }
      });
      trackMetaMap.set(t.trackNumber, t);
      if (!trackFramesMap.has(t.trackNumber)) trackFramesMap.set(t.trackNumber, []);
    };

    const parseCluster = (start, end) => {
      let clusterTsTicks = 0;
      walk(start, end, (id, s, e) => {
        if (id === ID_CLUSTER_TIMESTAMP) {
          clusterTsTicks = readUIntBE(u8, s, e - s);
        } else if (id === ID_SIMPLE_BLOCK) {
          const parsed = MKVMuxer._unpackBlockFrames(u8.subarray(s, e));
          if (!parsed.frames) return;
          const timeMs = Math.round(((clusterTsTicks + parsed.relTime) * timestampScale) / 1000000);
          let arr = trackFramesMap.get(parsed.trackNumber);
          if (!arr) {
            arr = [];
            trackFramesMap.set(parsed.trackNumber, arr);
          }
          const meta = trackMetaMap.get(parsed.trackNumber);
          const defFrameMs = meta?.defaultDuration ? Math.round(meta.defaultDuration / 1000000) : 0;
          for (let i = 0; i < parsed.frames.length; i++) {
            arr.push({
              timeMs: timeMs + i * defFrameMs,
              durationMs: defFrameMs,
              keyframe: parsed.keyframe && i === 0,
              data: parsed.frames[i]
            });
          }
        } else if (id === ID_BLOCK_GROUP) {
          let blkParsed = null;
          let blkDurTicks = 0;
          walk(s, e, (gid, gs, ge) => {
            if (gid === ID_BLOCK) blkParsed = MKVMuxer._unpackBlockFrames(u8.subarray(gs, ge));
            else if (gid === ID_BLOCK_DURATION) blkDurTicks = readUIntBE(u8, gs, ge - gs);
          });
          if (blkParsed && blkParsed.frames) {
            const timeMs = Math.round(((clusterTsTicks + blkParsed.relTime) * timestampScale) / 1000000);
            const durMs = Math.round((blkDurTicks * timestampScale) / 1000000);
            let arr = trackFramesMap.get(blkParsed.trackNumber);
            if (!arr) {
              arr = [];
              trackFramesMap.set(blkParsed.trackNumber, arr);
            }
            for (let i = 0; i < blkParsed.frames.length; i++) {
              arr.push({
                timeMs,
                durationMs: durMs,
                keyframe: true,
                data: blkParsed.frames[i]
              });
            }
          }
        }
      });
    };

    walk(0, len, (topId, topS, topE) => {
      if (topId === ID_SEGMENT) {
        walk(topS, topE, (segId, s, e) => {
          if (segId === ID_INFO) {
            walk(s, e, (infoId, is, ie) => {
              if (infoId === ID_TIMESTAMP_SCALE) {
                timestampScale = readUIntBE(u8, is, ie - is) || 1000000;
              }
            });
          } else if (segId === ID_TRACKS) {
            walk(s, e, (tid, ts, te) => {
              if (tid === ID_TRACK_ENTRY) parseTrackEntry(ts, te);
            });
          } else if (segId === ID_CLUSTER) {
            parseCluster(s, e);
          }
        });
      }
    });

    const tracks = [];
    for (const [tn, meta] of trackMetaMap.entries()) {
      const frames = trackFramesMap.get(tn) || [];
      if (frames.length > 0) {
        let maxTimeMs = 0;
        for (let i = 0; i < frames.length; i++) {
          const endT = frames[i].timeMs + (frames[i].durationMs || 0);
          if (endT > maxTimeMs) maxTimeMs = endT;
        }
        tracks.push({ ...meta, frames, durationMs: maxTimeMs });
      }
    }
    return tracks;
  }

  // ─── ISO BMFF / fMP4 Track Extractor -> MKV Normalized Tracks ────────────

  static _parseEsdsAudioSpecificConfig(esdsData) {
    // esds is a FullBox: skip 4 bytes size, 4 bytes 'esds', 4 bytes version+flags
    let off = 12;
    const readLen = () => {
      let len = 0;
      for (let i = 0; i < 4 && off < esdsData.length; i++) {
        const b = esdsData[off++];
        len = (len << 7) | (b & 0x7f);
        if ((b & 0x80) === 0) break;
      }
      return len;
    };
    while (off < esdsData.length) {
      const tag = esdsData[off++];
      const len = readLen();
      if (tag === 0x03) {
        off += 2; // ES_ID
        const flags = esdsData[off++];
        if (flags & 0x80) off += 2;
        if (flags & 0x40) off += 1 + esdsData[off];
        if (flags & 0x20) off += 2;
      } else if (tag === 0x04) {
        off += 13; // objectTypeIndication(1) + streamType(1) + bufferSizeDB(3) + maxBitrate(4) + avgBitrate(4)
      } else if (tag === 0x05) {
        return esdsData.subarray(off, Math.min(esdsData.length, off + len));
      } else {
        off += len;
      }
    }
    return null;
  }

  static _convertDopsToOpusHead(dopsPayload, channelsFallback = 2) {
    if (!dopsPayload || dopsPayload.length < 11) return null;
    const dv = new DataView(dopsPayload.buffer, dopsPayload.byteOffset, dopsPayload.byteLength);
    const channels = dopsPayload[1] || channelsFallback;
    const preSkip = dv.getUint16(2, false);
    const inputRate = dv.getUint32(4, false) || 48000;
    const outputGain = dv.getInt16(8, false);
    const mapFamily = dopsPayload[10];

    const extraLen = mapFamily !== 0 ? (2 + channels) : 0;
    const out = new Uint8Array(19 + extraLen);
    const magic = encodeAscii('OpusHead');
    out.set(magic, 0);
    out[8] = 1; // Opus version
    out[9] = channels;
    const ov = new DataView(out.buffer);
    ov.setUint16(10, preSkip, true); // little-endian
    ov.setUint32(12, inputRate, true); // little-endian
    ov.setInt16(16, outputGain, true); // little-endian
    out[18] = mapFamily;
    if (extraLen > 0 && dopsPayload.length >= 11 + extraLen) {
      out.set(dopsPayload.subarray(11, 11 + extraLen), 19);
    }
    return { codecPrivate: out, preSkip, channels };
  }

  static _convertVpcCToMkvPrivate(vpcCPayload) {
    if (!vpcCPayload || vpcCPayload.length < 7) return null;
    const profile = vpcCPayload[4];
    const level = vpcCPayload[5];
    const flagsByte = vpcCPayload[6];
    const bitDepth = (flagsByte >> 4) & 0x0f;
    const chromaSub = (flagsByte >> 1) & 0x07;
    return new Uint8Array([
      1, 1, profile,
      2, 1, level,
      3, 1, bitDepth || 8,
      4, 1, chromaSub
    ]);
  }

  static _parseStsdTrackConfig(trakData, handlerType) {
    const mdia = FMP4ToMP4Converter.parseSubBoxes(trakData, 8).find(b => b.type === 'mdia');
    const mdhd = mdia ? FMP4ToMP4Converter.parseSubBoxes(mdia.data, 8).find(b => b.type === 'mdhd') : null;
    let timescale = 1000;
    if (mdhd && mdhd.data.length >= 24) {
      const mv = new DataView(mdhd.data.buffer, mdhd.data.byteOffset, mdhd.data.byteLength);
      const ver = mv.getUint8(8);
      timescale = (ver === 1 ? mv.getUint32(28) : mv.getUint32(20)) || 1000;
    }

    const minf = mdia ? FMP4ToMP4Converter.parseSubBoxes(mdia.data, 8).find(b => b.type === 'minf') : null;
    const stbl = minf ? FMP4ToMP4Converter.parseSubBoxes(minf.data, 8).find(b => b.type === 'stbl') : null;
    const stsd = stbl ? FMP4ToMP4Converter.parseSubBoxes(stbl.data, 8).find(b => b.type === 'stsd') : null;
    if (!stsd || stsd.data.length < 24) return null;

    const entries = FMP4ToMP4Converter.parseSubBoxes(stsd.data, 16);
    const entry = entries[0];
    if (!entry) return null;

    const eData = entry.data;
    const ev = new DataView(eData.buffer, eData.byteOffset, eData.byteLength);

    if (handlerType === 'vide') {
      const width = eData.length >= 36 ? ev.getUint16(32, false) : 0;
      const height = eData.length >= 36 ? ev.getUint16(34, false) : 0;
      const subBoxes = eData.length > 86 ? FMP4ToMP4Converter.parseSubBoxes(eData, 86) : [];
      let codecId = '';
      let codecPrivate = null;
      const t = entry.type;

      if (t === 'avc1' || t === 'avc3' || t === 'encv') {
        const avcC = subBoxes.find(b => b.type === 'avcC');
        const hvcC = subBoxes.find(b => b.type === 'hvcC');
        const av1C = subBoxes.find(b => b.type === 'av1C');
        const vpcC = subBoxes.find(b => b.type === 'vpcC');
        if (avcC) {
          codecId = 'V_MPEG4/ISO/AVC';
          codecPrivate = avcC.data.subarray(8);
        } else if (hvcC) {
          codecId = 'V_MPEGH/ISO/HEVC';
          codecPrivate = hvcC.data.subarray(8);
        } else if (av1C) {
          codecId = 'V_AV1';
          codecPrivate = av1C.data.subarray(8);
        } else if (vpcC) {
          codecId = 'V_VP9';
          codecPrivate = MKVMuxer._convertVpcCToMkvPrivate(vpcC.data.subarray(8));
        }
      } else if (t === 'hvc1' || t === 'hev1') {
        codecId = 'V_MPEGH/ISO/HEVC';
        const hvcC = subBoxes.find(b => b.type === 'hvcC');
        if (hvcC) codecPrivate = hvcC.data.subarray(8);
      } else if (t === 'av01') {
        codecId = 'V_AV1';
        const av1C = subBoxes.find(b => b.type === 'av1C');
        if (av1C) codecPrivate = av1C.data.subarray(8);
      } else if (t === 'vp09' || t === 'vp08') {
        codecId = t === 'vp08' ? 'V_VP8' : 'V_VP9';
        const vpcC = subBoxes.find(b => b.type === 'vpcC');
        if (vpcC) codecPrivate = MKVMuxer._convertVpcCToMkvPrivate(vpcC.data.subarray(8));
      }
      if (!codecId) return null;
      return { trackType: 1, codecId, codecPrivate, width, height, timescale };
    }

    if (handlerType === 'soun') {
      const version = eData.length >= 18 ? ev.getUint16(16, false) : 0;
      const channels = eData.length >= 26 ? ev.getUint16(24, false) : 2;
      const sampleRate = eData.length >= 36 ? (ev.getUint32(32, false) >>> 16) : 48000;
      const childOff = version === 1 ? 52 : (version === 2 ? 72 : 36);
      const subBoxes = eData.length > childOff ? FMP4ToMP4Converter.parseSubBoxes(eData, childOff) : [];

      if (entry.type === 'Opus') {
        const dOps = subBoxes.find(b => b.type === 'dOps');
        const opusInfo = dOps ? MKVMuxer._convertDopsToOpusHead(dOps.data.subarray(8), channels) : null;
        const preSkip = opusInfo?.preSkip || 312;
        return {
          trackType: 2,
          codecId: 'A_OPUS',
          codecPrivate: opusInfo?.codecPrivate || null,
          channels: opusInfo?.channels || channels,
          sampleRate: 48000,
          codecDelay: Math.round((preSkip * 1e9) / 48000),
          seekPreRoll: 80000000,
          timescale
        };
      }

      const esds = subBoxes.find(b => b.type === 'esds');
      const asc = esds ? MKVMuxer._parseEsdsAudioSpecificConfig(esds.data) : null;
      return {
        trackType: 2,
        codecId: 'A_AAC',
        codecPrivate: asc,
        channels,
        sampleRate: sampleRate || 44100,
        codecDelay: 0,
        seekPreRoll: 0,
        timescale
      };
    }

    return null;
  }

  static extractFromMP4(mp4Input, { expectedType = null, language = 'und', name = '' } = {}) {
    const parsed = FMP4ToMP4Converter._parseTrackInput(mp4Input);
    if (!parsed || !parsed.moovBox || parsed.traks.length === 0) {
      throw new Error('MP4 input missing moov/trak box');
    }

    const isFragmented = parsed.isSegmented
      ? true
      : parsed.boxes.some(b => b.type === 'moof');

    const extracted = [];
    for (const trak of parsed.traks) {
      const htype = FMP4ToMP4Converter._getHandlerType(trak);
      if (expectedType && htype !== expectedType) continue;
      if (htype !== 'vide' && htype !== 'soun') continue;

      const cfg = MKVMuxer._parseStsdTrackConfig(trak.data, htype);
      if (!cfg) continue;

      let trackData = null;
      if (isFragmented) {
        const trackId = FMP4ToMP4Converter.getTrackId(trak.data);
        const defs = FMP4ToMP4Converter.extractTrexDefaults(parsed.moovBox.data, trackId);
        trackData = FMP4ToMP4Converter._extractTrackSamples(parsed, defs, trackId);
      } else {
        trackData = MKVMuxer._extractStandardMP4Samples(trak.data, parsed.rawBuffer);
      }

      if (!trackData || trackData.samples.length === 0) continue;

      const frames = [];
      let dtsTicks = 0;
      const scale = cfg.timescale || 1000;
      let maxTimeMs = 0;
      let totalDurTicks = 0;
      for (let i = 0; i < trackData.samples.length; i++) {
        const s = trackData.samples[i];
        const dtsMs = Math.max(0, Math.round((dtsTicks * 1000) / scale));
        const ptsTicks = dtsTicks + (s.ctts || 0);
        const timeMs = Math.max(0, Math.round((ptsTicks * 1000) / scale));
        const durMs = Math.max(0, Math.round((s.duration * 1000) / scale));
        const keyframe = htype === 'soun' ? true : Boolean(s.sync);
        frames.push({
          dtsMs,
          timeMs,
          durationMs: durMs,
          keyframe,
          data: trackData.data[i]
        });
        if (timeMs + durMs > maxTimeMs) maxTimeMs = timeMs + durMs;
        dtsTicks += s.duration;
        totalDurTicks += s.duration;
      }

      const defaultDuration = (trackData.samples.length > 0 && totalDurTicks > 0)
        ? Math.round((totalDurTicks * 1e9) / (scale * trackData.samples.length))
        : 0;

      // Ensure frame 0 is marked keyframe for video if metadata lacked sync flags
      if (htype === 'vide' && frames.length > 0 && !frames.some(f => f.keyframe)) {
        frames[0].keyframe = true;
      }

      extracted.push({
        ...cfg,
        defaultDuration: cfg.defaultDuration || defaultDuration,
        language: toMatroskaLang(language),
        name,
        frames,
        durationMs: maxTimeMs
      });
    }

    return extracted;
  }

  static _extractStandardMP4Samples(trakData, rawBuffer) {
    const mdia = FMP4ToMP4Converter.parseSubBoxes(trakData, 8).find(b => b.type === 'mdia');
    const minf = mdia ? FMP4ToMP4Converter.parseSubBoxes(mdia.data, 8).find(b => b.type === 'minf') : null;
    const stbl = minf ? FMP4ToMP4Converter.parseSubBoxes(minf.data, 8).find(b => b.type === 'stbl') : null;
    if (!stbl) return null;

    const subs = FMP4ToMP4Converter.parseSubBoxes(stbl.data, 8);
    const stts = subs.find(b => b.type === 'stts');
    const stsz = subs.find(b => b.type === 'stsz');
    const stsc = subs.find(b => b.type === 'stsc');
    const stco = subs.find(b => b.type === 'stco');
    const co64 = subs.find(b => b.type === 'co64');
    const stss = subs.find(b => b.type === 'stss');
    const ctts = subs.find(b => b.type === 'ctts');
    if (!stts || !stsz || !stsc || (!stco && !co64)) return null;

    // 1. Sample durations from stts
    const durations = [];
    {
      const v = new DataView(stts.data.buffer, stts.data.byteOffset, stts.data.byteLength);
      const count = v.getUint32(12);
      for (let i = 0; i < count; i++) {
        const sc = v.getUint32(16 + i * 8);
        const sd = v.getUint32(20 + i * 8);
        for (let k = 0; k < sc; k++) durations.push(sd);
      }
    }

    // 2. Sample sizes from stsz
    const sizes = [];
    {
      const v = new DataView(stsz.data.buffer, stsz.data.byteOffset, stsz.data.byteLength);
      const uniformSize = v.getUint32(12);
      const sampleCount = v.getUint32(16);
      for (let i = 0; i < sampleCount; i++) {
        sizes.push(uniformSize > 0 ? uniformSize : v.getUint32(20 + i * 4));
      }
    }

    // 3. Composition time offsets from ctts
    const cttsArr = new Array(sizes.length).fill(0);
    if (ctts) {
      const v = new DataView(ctts.data.buffer, ctts.data.byteOffset, ctts.data.byteLength);
      const ver = v.getUint8(8);
      const count = v.getUint32(12);
      let idx = 0;
      for (let i = 0; i < count && idx < sizes.length; i++) {
        const sc = v.getUint32(16 + i * 8);
        const co = ver === 1 ? v.getInt32(20 + i * 8) : v.getUint32(20 + i * 8);
        for (let k = 0; k < sc && idx < sizes.length; k++) cttsArr[idx++] = co;
      }
    }

    // 4. Keyframes from stss
    const syncSet = new Set();
    if (stss) {
      const v = new DataView(stss.data.buffer, stss.data.byteOffset, stss.data.byteLength);
      const count = v.getUint32(12);
      for (let i = 0; i < count; i++) syncSet.add(v.getUint32(16 + i * 4));
    }

    // 5. Chunk offsets from stco / co64
    const chunkOffsets = [];
    if (stco) {
      const v = new DataView(stco.data.buffer, stco.data.byteOffset, stco.data.byteLength);
      const count = v.getUint32(12);
      for (let i = 0; i < count; i++) chunkOffsets.push(v.getUint32(16 + i * 4));
    } else if (co64) {
      const v = new DataView(co64.data.buffer, co64.data.byteOffset, co64.data.byteLength);
      const count = v.getUint32(12);
      for (let i = 0; i < count; i++) chunkOffsets.push(Number(v.getBigUint64(16 + i * 8)));
    }

    // 6. Map chunks to samples via stsc
    const stscEntries = [];
    {
      const v = new DataView(stsc.data.buffer, stsc.data.byteOffset, stsc.data.byteLength);
      const count = v.getUint32(12);
      for (let i = 0; i < count; i++) {
        stscEntries.push({
          firstChunk: v.getUint32(16 + i * 12),
          samplesPerChunk: v.getUint32(20 + i * 12)
        });
      }
    }

    const bufU8 = rawBuffer instanceof Uint8Array ? rawBuffer : new Uint8Array(rawBuffer);
    const out = { samples: [], data: [], totalDuration: 0 };
    let sampleIdx = 0;
    let stscIdx = 0;
    for (let chunkIdx = 0; chunkIdx < chunkOffsets.length && sampleIdx < sizes.length; chunkIdx++) {
      const chunkNum1 = chunkIdx + 1;
      while (stscIdx + 1 < stscEntries.length && chunkNum1 >= stscEntries[stscIdx + 1].firstChunk) {
        stscIdx++;
      }
      const nSamples = stscEntries[stscIdx]?.samplesPerChunk || 1;
      let offset = chunkOffsets[chunkIdx];
      for (let s = 0; s < nSamples && sampleIdx < sizes.length; s++) {
        const size = sizes[sampleIdx];
        const dur = durations[sampleIdx] ?? 1024;
        if (offset + size <= bufU8.byteLength) {
          out.data.push(bufU8.subarray(offset, offset + size));
          out.samples.push({
            duration: dur,
            size,
            ctts: cttsArr[sampleIdx] || 0,
            sync: stss ? syncSet.has(sampleIdx + 1) : true
          });
          out.totalDuration += dur;
        }
        offset += size;
        sampleIdx++;
      }
    }
    return out;
  }

  static extractNormalizedTracks(input, opts = {}) {
    if (!input) return [];
    // Detect segmented MP4 { init, segments } vs raw WebM/MP4 buffer
    if (typeof input === 'object' && !ArrayBuffer.isView(input) && !(input instanceof ArrayBuffer) && Array.isArray(input.segments)) {
      const initU8 = input.init ? (input.init instanceof Uint8Array ? input.init : new Uint8Array(input.init)) : null;
      const firstSeg = input.segments.find(Boolean);
      const firstU8 = initU8 || (firstSeg ? (firstSeg instanceof Uint8Array ? firstSeg : new Uint8Array(firstSeg)) : null);
      if (firstU8 && firstU8.length >= 4 && firstU8[0] === 0x1A && firstU8[1] === 0x45 && firstU8[2] === 0xDF && firstU8[3] === 0xA3) {
        const parts = [];
        if (initU8) parts.push(initU8);
        for (const s of input.segments) if (s) parts.push(s instanceof Uint8Array ? s : new Uint8Array(s));
        return MKVMuxer.extractFromWebM(concatBytes(parts), opts);
      }
      return MKVMuxer.extractFromMP4(input, opts);
    }

    const u8 = input instanceof Uint8Array ? input : new Uint8Array(input);
    if (u8.length >= 4 && u8[0] === 0x1A && u8[1] === 0x45 && u8[2] === 0xDF && u8[3] === 0xA3) {
      return MKVMuxer.extractFromWebM(u8, opts);
    }
    return MKVMuxer.extractFromMP4(u8, opts);
  }

  // ─── Matroska Layout & Cluster Assembly ───────────────────────────────────

  static _prepareMKVLayout({ video, audios = [], subtitles = [] }, onProgress = () => {}) {
    onProgress(0.05);
    const tracks = [];
    let nextTrackNum = 1;

    if (video) {
      const vTracks = MKVMuxer.extractNormalizedTracks(video, { expectedType: 'vide', name: 'Video' });
      const vTrack = vTracks.find(t => t.trackType === 1) || vTracks[0];
      if (!vTrack) throw new Error('MKVMuxer: No video track found');
      tracks.push({ ...vTrack, trackNumber: nextTrackNum++, isDefault: true });
    }

    for (let i = 0; i < audios.length; i++) {
      const aInput = audios[i];
      if (!aInput) continue;
      const buf = aInput.buffer !== undefined ? aInput.buffer : aInput;
      const lang = aInput.language || aInput.lang || 'und';
      const name = aInput.name || (lang !== 'und' ? lang.toUpperCase() : `Audio ${i + 1}`);
      const aTracks = MKVMuxer.extractNormalizedTracks(buf, { expectedType: 'soun', language: lang, name });
      for (const aTrack of aTracks) {
        if (aTrack.trackType === 2) {
          tracks.push({ ...aTrack, trackNumber: nextTrackNum++, isDefault: i === 0 });
        }
      }
    }

    const mediaDurationMs = Math.max(0, ...tracks.map(t => t.durationMs || 0));

    for (let i = 0; i < subtitles.length; i++) {
      const sub = subtitles[i];
      if (!sub || !sub.text) continue;
      const cues = MKVMuxer.parseSubtitles(sub.text);
      if (cues.length === 0) continue;
      const lang = toMatroskaLang(sub.language || sub.lang || 'und');
      const frames = [];
      let subMaxEndMs = 0;
      for (const c of cues) {
        if (!Number.isFinite(c.startMs) || !Number.isFinite(c.endMs)) continue;
        const rawStart = Math.round(c.startMs);
        const rawEnd = Math.round(c.endMs);
        if (rawEnd <= 0 || rawEnd <= rawStart) continue;
        const startMs = Math.max(0, rawStart);
        // Drop subtitle cues that begin at or beyond actual media duration so they never extend the timeline
        if (mediaDurationMs > 0 && startMs >= mediaDurationMs) continue;
        const endMs = mediaDurationMs > 0 ? Math.min(rawEnd, mediaDurationMs) : rawEnd;
        const durationMs = endMs - startMs;
        if (durationMs <= 0) continue;
        if (endMs > subMaxEndMs) subMaxEndMs = endMs;
        frames.push({
          timeMs: startMs,
          durationMs,
          keyframe: true,
          data: encodeUtf8(c.text),
          isSubtitle: true
        });
      }
      if (frames.length === 0) continue;
      tracks.push({
        trackNumber: nextTrackNum++,
        trackType: 17, // 0x11 = Subtitle
        codecId: 'S_TEXT/UTF8',
        codecPrivate: null,
        language: lang,
        name: sub.name || (lang !== 'und' ? lang.toUpperCase() : `Subtitle ${i + 1}`),
        isDefault: i === 0,
        frames,
        durationMs: mediaDurationMs > 0 ? Math.min(subMaxEndMs, mediaDurationMs) : subMaxEndMs
      });
    }

    if (tracks.length === 0) {
      throw new Error('MKVMuxer: No valid video, audio, or subtitle tracks to mux');
    }

    onProgress(0.25);

    // Flatten and interleave strictly in DECODE order (dtsMs + per-track seq) so B-frame tracks
    // (H.264 High / HEVC) never reorder P/B frames before their references!
    // Never let subtitle tracks extend the container Duration beyond actual video/audio media duration.
    const allItems = [];
    let totalDurationMs = mediaDurationMs > 0 ? mediaDurationMs : 0;
    for (const tr of tracks) {
      if (mediaDurationMs <= 0 && tr.durationMs > totalDurationMs) totalDurationMs = tr.durationMs;
      const tvint = encodeTrackVint(tr.trackNumber);
      for (let i = 0; i < tr.frames.length; i++) {
        const f = tr.frames[i];
        if (!f.data || f.data.length === 0) continue;
        allItems.push({
          trackNumber: tr.trackNumber,
          trackType: tr.trackType,
          tvint,
          seq: i,
          dtsMs: f.dtsMs !== undefined ? f.dtsMs : f.timeMs,
          timeMs: f.timeMs,
          durationMs: f.durationMs || 0,
          keyframe: f.keyframe,
          isSubtitle: Boolean(f.isSubtitle || tr.trackType === 17),
          data: f.data
        });
      }
    }

    allItems.sort((a, b) => {
      if (a.dtsMs !== b.dtsMs) return a.dtsMs - b.dtsMs;
      if (a.trackNumber === b.trackNumber) return a.seq - b.seq;
      return a.trackNumber - b.trackNumber;
    });

    onProgress(0.45);

    // Build EBML Header
    const ebmlHeader = ebmlEl(ID_EBML, [
      ebmlEl(ID_EBML_VERSION, encodeUInt(1)),
      ebmlEl(ID_EBML_READ_VERSION, encodeUInt(1)),
      ebmlEl(ID_EBML_MAX_ID_LEN, encodeUInt(4)),
      ebmlEl(ID_EBML_MAX_SIZE_LEN, encodeUInt(8)),
      ebmlEl(ID_DOCTYPE, encodeAscii('matroska')),
      ebmlEl(ID_DOCTYPE_VERSION, encodeUInt(4)),
      ebmlEl(ID_DOCTYPE_READ_VERSION, encodeUInt(2))
    ]);

    // Build Info
    const infoEl = ebmlEl(ID_INFO, [
      ebmlEl(ID_TIMESTAMP_SCALE, encodeUInt(1000000)),
      ebmlEl(ID_MUXING_APP, encodeUtf8('MediaSniff MKVMuxer')),
      ebmlEl(ID_WRITING_APP, encodeUtf8('MediaSniff')),
      ebmlEl(ID_DURATION, encodeFloat64(Math.max(1, totalDurationMs)))
    ]);

    // Build Tracks
    const trackEls = tracks.map(tr => {
      const parts = [
        ebmlEl(ID_TRACK_NUMBER, encodeUInt(tr.trackNumber)),
        ebmlEl(ID_TRACK_UID, encodeUInt(tr.trackNumber)),
        ebmlEl(ID_TRACK_TYPE, encodeUInt(tr.trackType)),
        ebmlEl(ID_FLAG_ENABLED, encodeUInt(1)),
        ebmlEl(ID_FLAG_DEFAULT, encodeUInt(tr.isDefault ? 1 : 0)),
        ebmlEl(ID_FLAG_LACING, encodeUInt(0)),
        ebmlEl(ID_LANGUAGE, encodeAscii(tr.language || 'und')),
        ebmlEl(ID_CODEC_ID, encodeAscii(tr.codecId))
      ];
      if (tr.name) parts.push(ebmlEl(ID_TRACK_NAME, encodeUtf8(tr.name)));
      if (tr.defaultDuration > 0) parts.push(ebmlEl(ID_DEFAULT_DURATION, encodeUInt(tr.defaultDuration)));
      if (tr.codecDelay > 0) parts.push(ebmlEl(ID_CODEC_DELAY, encodeUInt(tr.codecDelay)));
      if (tr.seekPreRoll > 0) parts.push(ebmlEl(ID_SEEK_PRE_ROLL, encodeUInt(tr.seekPreRoll)));
      if (tr.codecPrivate && tr.codecPrivate.byteLength > 0) {
        parts.push(ebmlEl(ID_CODEC_PRIVATE, tr.codecPrivate));
      }
      if (tr.trackType === 1 && tr.width > 0 && tr.height > 0) {
        parts.push(ebmlEl(ID_VIDEO, [
          ebmlEl(ID_PIXEL_WIDTH, encodeUInt(tr.width)),
          ebmlEl(ID_PIXEL_HEIGHT, encodeUInt(tr.height))
        ]));
      } else if (tr.trackType === 2) {
        const aParts = [
          ebmlEl(ID_SAMPLING_FREQ, encodeFloat64(tr.sampleRate || 48000)),
          ebmlEl(ID_CHANNELS, encodeUInt(tr.channels || 2))
        ];
        if (tr.bitDepth > 0) aParts.push(ebmlEl(ID_BIT_DEPTH, encodeUInt(tr.bitDepth)));
        parts.push(ebmlEl(ID_AUDIO, aParts));
      }
      return ebmlEl(ID_TRACK_ENTRY, parts);
    });
    const tracksEl = ebmlEl(ID_TRACKS, trackEls);

    // Helper to build fixed-size SeekHead (8-byte SeekPosition ensures constant byte length)
    const buildSeekHead = (infoPos, tracksPos, cuesPos) => {
      const makeEntry = (targetId, pos) => ebmlEl(ID_SEEK, [
        ebmlEl(ID_SEEK_ID, idBytes(targetId)),
        ebmlEl(ID_SEEK_POSITION, encodeUInt(pos, 8))
      ]);
      return ebmlEl(ID_SEEK_HEAD, [
        makeEntry(ID_INFO, infoPos),
        makeEntry(ID_TRACKS, tracksPos),
        makeEntry(ID_CUES, cuesPos)
      ]);
    };

    const dummySeekHead = buildSeekHead(0, 0, 0);
    const infoPos = dummySeekHead.byteLength;
    const tracksPos = infoPos + infoEl.byteLength;

    // Partition sorted items into Clusters (new cluster every video keyframe >= 2000ms apart or > 25000ms span)
    const videoTrackNum = tracks.find(t => t.trackType === 1)?.trackNumber || tracks[0].trackNumber;
    const clusters = []; // { timestamp, blocks: Uint8Array[], payloadLen, cueTimes: number[] }
    let curCluster = null;

    const flushCluster = () => {
      if (!curCluster || curCluster.blocks.length === 0) return;
      const tsEl = ebmlEl(ID_CLUSTER_TIMESTAMP, encodeUInt(curCluster.timestamp));
      const payloadLen = tsEl.byteLength + curCluster.blocksBytes;
      const hdr = ebmlElHeader(ID_CLUSTER, payloadLen);
      clusters.push({
        header: hdr,
        tsEl,
        blocks: curCluster.blocks,
        totalBytes: hdr.byteLength + payloadLen,
        cuePoints: curCluster.cuePoints
      });
      curCluster = null;
    };

    let lastClusterTs = 0;
    for (let i = 0; i < allItems.length; i++) {
      const it = allItems[i];
      const shouldSplit = curCluster && (
        (it.dtsMs - curCluster.timestamp > 20000) ||
        (it.timeMs - curCluster.timestamp > 25000) ||
        (it.trackNumber === videoTrackNum && it.keyframe && (it.dtsMs - curCluster.timestamp >= 2000))
      );
      if (shouldSplit) {
        flushCluster();
      }
      if (!curCluster) {
        const baseTs = Math.max(lastClusterTs, Math.min(it.dtsMs, it.timeMs));
        lastClusterTs = baseTs;
        curCluster = { timestamp: baseTs, blocks: [], blocksBytes: 0, cuePoints: [] };
      }

      const relTs = Math.max(-32768, Math.min(32767, Math.round(it.timeMs - curCluster.timestamp)));
      let blockEl;
      if (it.isSubtitle) {
        // Subtitle requires BlockGroup (Block + BlockDuration)
        const blkPayload = new Uint8Array(it.tvint.byteLength + 3 + it.data.byteLength);
        blkPayload.set(it.tvint, 0);
        new DataView(blkPayload.buffer).setInt16(it.tvint.byteLength, relTs, false);
        blkPayload[it.tvint.byteLength + 2] = 0x00;
        blkPayload.set(it.data, it.tvint.byteLength + 3);
        blockEl = ebmlEl(ID_BLOCK_GROUP, [
          ebmlEl(ID_BLOCK, blkPayload),
          ebmlEl(ID_BLOCK_DURATION, encodeUInt(Math.max(1, it.durationMs)))
        ]);
      } else {
        const sbPayload = new Uint8Array(it.tvint.byteLength + 3 + it.data.byteLength);
        sbPayload.set(it.tvint, 0);
        new DataView(sbPayload.buffer).setInt16(it.tvint.byteLength, relTs, false);
        sbPayload[it.tvint.byteLength + 2] = it.keyframe ? 0x80 : 0x00;
        sbPayload.set(it.data, it.tvint.byteLength + 3);
        blockEl = ebmlEl(ID_SIMPLE_BLOCK, sbPayload);
      }

      if (it.trackNumber === videoTrackNum && it.keyframe && curCluster.cuePoints.length === 0) {
        curCluster.cuePoints.push(it.timeMs);
      }
      curCluster.blocks.push(blockEl);
      curCluster.blocksBytes += blockEl.byteLength;
    }
    flushCluster();

    // Compute exact Cluster offsets relative to Segment Data start & build Cues
    let cursor = tracksPos + tracksEl.byteLength;
    const cuePointEls = [];
    for (let c = 0; c < clusters.length; c++) {
      const cl = clusters[c];
      const clusterPos = cursor;
      for (const ct of cl.cuePoints) {
        cuePointEls.push(ebmlEl(ID_CUE_POINT, [
          ebmlEl(ID_CUE_TIME, encodeUInt(ct)),
          ebmlEl(ID_CUE_TRACK_POSITIONS, [
            ebmlEl(ID_CUE_TRACK, encodeUInt(videoTrackNum)),
            ebmlEl(ID_CUE_CLUSTER_POSITION, encodeUInt(clusterPos))
          ])
        ]));
      }
      cursor += cl.totalBytes;
    }

    const cuesPos = cursor;
    const cuesEl = cuePointEls.length > 0 ? ebmlEl(ID_CUES, cuePointEls) : new Uint8Array(0);
    const seekHeadEl = buildSeekHead(infoPos, tracksPos, cuesPos);

    const segmentPayloadSize = seekHeadEl.byteLength + infoEl.byteLength + tracksEl.byteLength +
      clusters.reduce((acc, c) => acc + c.totalBytes, 0) + cuesEl.byteLength;
    const segmentHeader = ebmlElHeader(ID_SEGMENT, segmentPayloadSize);

    onProgress(0.75);
    return {
      ebmlHeader,
      segmentHeader,
      seekHeadEl,
      infoEl,
      tracksEl,
      clusters,
      cuesEl,
      totalBytes: ebmlHeader.byteLength + segmentHeader.byteLength + segmentPayloadSize
    };
  }

  // ─── Public Muxing APIs ───────────────────────────────────────────────────

  static muxToBlob(inputs, onProgress = () => {}) {
    const layout = MKVMuxer._prepareMKVLayout(inputs, (p) => onProgress(p * 0.85));
    const parts = [
      layout.ebmlHeader,
      layout.segmentHeader,
      layout.seekHeadEl,
      layout.infoEl,
      layout.tracksEl
    ];
    for (let i = 0; i < layout.clusters.length; i++) {
      const cl = layout.clusters[i];
      parts.push(cl.header, cl.tsEl);
      for (let j = 0; j < cl.blocks.length; j++) {
        parts.push(cl.blocks[j]);
      }
    }
    if (layout.cuesEl.byteLength > 0) parts.push(layout.cuesEl);
    onProgress(1.0);
    return {
      blob: new Blob(parts, { type: 'video/x-matroska' }),
      totalBytes: layout.totalBytes
    };
  }

  static muxToArrayBuffer(inputs, onProgress = () => {}) {
    const layout = MKVMuxer._prepareMKVLayout(inputs, (p) => onProgress(p * 0.85));
    const out = new Uint8Array(layout.totalBytes);
    let off = 0;
    const push = (arr) => { out.set(arr, off); off += arr.byteLength; };

    push(layout.ebmlHeader);
    push(layout.segmentHeader);
    push(layout.seekHeadEl);
    push(layout.infoEl);
    push(layout.tracksEl);
    for (let i = 0; i < layout.clusters.length; i++) {
      const cl = layout.clusters[i];
      push(cl.header);
      push(cl.tsEl);
      for (let j = 0; j < cl.blocks.length; j++) {
        push(cl.blocks[j]);
      }
    }
    if (layout.cuesEl.byteLength > 0) push(layout.cuesEl);
    onProgress(1.0);
    return out.buffer;
  }

  static async muxToWritable(inputs, writable, onProgress = () => {}) {
    const layout = MKVMuxer._prepareMKVLayout(inputs, (p) => onProgress(p * 0.7));
    await writable.write(concatBytes([
      layout.ebmlHeader,
      layout.segmentHeader,
      layout.seekHeadEl,
      layout.infoEl,
      layout.tracksEl
    ]));

    const BATCH_LIMIT = 4 * 1024 * 1024;
    let batch = [];
    let batchBytes = 0;
    let written = 0;
    const totalData = Math.max(1, layout.totalBytes);

    const flush = async () => {
      if (batchBytes === 0) return;
      await writable.write(concatBytes(batch));
      written += batchBytes;
      batch = [];
      batchBytes = 0;
      onProgress(0.7 + 0.3 * Math.min(1, written / totalData));
    };

    const pushPart = async (part) => {
      if (!part || part.byteLength === 0) return;
      if (part.byteLength >= BATCH_LIMIT) {
        await flush();
        await writable.write(part);
        written += part.byteLength;
        onProgress(0.7 + 0.3 * Math.min(1, written / totalData));
        return;
      }
      if (batchBytes + part.byteLength > BATCH_LIMIT) {
        await flush();
      }
      batch.push(part);
      batchBytes += part.byteLength;
    };

    for (let i = 0; i < layout.clusters.length; i++) {
      const cl = layout.clusters[i];
      await pushPart(cl.header);
      await pushPart(cl.tsEl);
      for (let j = 0; j < cl.blocks.length; j++) {
        await pushPart(cl.blocks[j]);
        cl.blocks[j] = null;
      }
    }
    if (layout.cuesEl.byteLength > 0) {
      await pushPart(layout.cuesEl);
    }
    await flush();
    onProgress(1.0);
  }
}
