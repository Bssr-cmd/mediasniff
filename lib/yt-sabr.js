'use strict';

/**
 * Pure-JS YouTube UMP (application/vnd.yt-ump) reader and SABR downloader.
 * Zero external dependencies — runs in MV3 offscreen document and Node tests.
 * Wire protocol and state machine modeled on MIT-licensed LuanRT/googlevideo.
 */

export const UMPPartId = {
  UNKNOWN: 0,
  ONESIE_HEADER: 10,
  ONESIE_DATA: 11,
  ONESIE_ENCRYPTED_MEDIA: 12,
  MEDIA_HEADER: 20,
  MEDIA: 21,
  MEDIA_END: 22,
  CONFIG: 30,
  LIVE_METADATA: 31,
  NEXT_REQUEST_POLICY: 35,
  FORMAT_INITIALIZATION_METADATA: 42,
  SABR_REDIRECT: 43,
  SABR_ERROR: 44,
  SABR_SEEK: 45,
  RELOAD_PLAYER_RESPONSE: 46,
  SABR_CONTEXT_UPDATE: 57,
  STREAM_PROTECTION_STATUS: 58,
  SABR_CONTEXT_SENDING_POLICY: 59,
  END_OF_TRACK: 62,
};

const EnabledTrackTypes = {
  VIDEO_AND_AUDIO: 0,
  AUDIO_ONLY: 1,
  VIDEO_ONLY: 2,
};

const SEEK_SOURCE_SABR_SEEK_TO_HEAD = 10;

// ─── Byte Utilities ──────────────────────────────────────────────────────────

export function base64ToU8(b64) {
  if (!b64 || typeof b64 !== 'string') return new Uint8Array(0);
  const norm = b64.replace(/-/g, '+').replace(/_/g, '/');
  const padded = norm.padEnd(norm.length + (4 - (norm.length % 4)) % 4, '=');
  const bin = atob(padded);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

export function concatUint8Arrays(chunks) {
  if (!chunks || chunks.length === 0) return new Uint8Array(0);
  if (chunks.length === 1) return chunks[0];
  let total = 0;
  for (let i = 0; i < chunks.length; i++) total += chunks[i].length;
  const out = new Uint8Array(total);
  let off = 0;
  for (let i = 0; i < chunks.length; i++) {
    out.set(chunks[i], off);
    off += chunks[i].length;
  }
  return out;
}

export function u8ToArrayBuffer(u8) {
  if (!u8) return null;
  if (u8 instanceof ArrayBuffer) return u8;
  if (u8.byteOffset === 0 && u8.byteLength === u8.buffer.byteLength) {
    return u8.buffer;
  }
  return u8.slice().buffer;
}

export class CompositeBuffer {
  constructor(chunks = []) {
    this.chunks = [];
    this.totalLength = 0;
    this.currentChunkIndex = 0;
    this.currentChunkOffset = 0;
    for (const c of chunks) this.append(c);
  }

  append(data) {
    if (data instanceof Uint8Array) {
      if (data.length === 0) return;
      const last = this.chunks[this.chunks.length - 1];
      if (last && last.buffer === data.buffer && last.byteOffset + last.length === data.byteOffset) {
        this.chunks[this.chunks.length - 1] = new Uint8Array(last.buffer, last.byteOffset, last.length + data.length);
        this.resetFocus();
      } else {
        this.chunks.push(data);
      }
      this.totalLength += data.length;
    } else if (data && Array.isArray(data.chunks)) {
      for (const c of data.chunks) this.append(c);
    }
  }

  resetFocus() {
    this.currentChunkIndex = 0;
    this.currentChunkOffset = 0;
  }

  focus(position) {
    if (
      this.chunks.length === 0 ||
      position < this.currentChunkOffset ||
      position >= this.currentChunkOffset + this.chunks[this.currentChunkIndex].length
    ) {
      if (position < this.currentChunkOffset) this.resetFocus();
      while (
        this.currentChunkIndex < this.chunks.length &&
        this.currentChunkOffset + this.chunks[this.currentChunkIndex].length <= position
      ) {
        this.currentChunkOffset += this.chunks[this.currentChunkIndex].length;
        this.currentChunkIndex += 1;
      }
    }
  }

  canReadBytes(position, length) {
    return position + length <= this.totalLength;
  }

  getUint8(position) {
    this.focus(position);
    return this.chunks[this.currentChunkIndex][position - this.currentChunkOffset];
  }

  split(position) {
    const extracted = new CompositeBuffer();
    const remaining = new CompositeBuffer();
    let rem = position;
    for (const chunk of this.chunks) {
      if (rem >= chunk.length) {
        extracted.append(chunk);
        rem -= chunk.length;
      } else if (rem > 0) {
        extracted.append(new Uint8Array(chunk.buffer, chunk.byteOffset, rem));
        remaining.append(new Uint8Array(chunk.buffer, chunk.byteOffset + rem, chunk.length - rem));
        rem = 0;
      } else {
        remaining.append(chunk);
      }
    }
    return { extractedBuffer: extracted, remainingBuffer: remaining };
  }

  toUint8Array() {
    return concatUint8Arrays(this.chunks);
  }
}

// ─── UMP Framing Reader ──────────────────────────────────────────────────────

export class UmpReader {
  constructor(callbacks) {
    this.callbacks = callbacks;
    this.buf = new CompositeBuffer();
  }

  readVarInt(offset) {
    if (!this.buf.canReadBytes(offset, 1)) return [-1, offset];
    const b0 = this.buf.getUint8(offset);
    const len = b0 < 128 ? 1 : b0 < 192 ? 2 : b0 < 224 ? 3 : b0 < 240 ? 4 : 5;
    if (!this.buf.canReadBytes(offset, len)) return [-1, offset];

    if (len === 1) return [b0, offset + 1];
    if (len === 2) {
      const b1 = this.buf.getUint8(offset + 1);
      return [(b0 & 0x3f) | (b1 << 6), offset + 2];
    }
    if (len === 3) {
      const b1 = this.buf.getUint8(offset + 1);
      const b2 = this.buf.getUint8(offset + 2);
      return [(b0 & 0x1f) | (b1 << 5) | (b2 << 13), offset + 3];
    }
    if (len === 4) {
      const b1 = this.buf.getUint8(offset + 1);
      const b2 = this.buf.getUint8(offset + 2);
      const b3 = this.buf.getUint8(offset + 3);
      return [(b0 & 0x0f) | (b1 << 4) | (b2 << 12) | (b3 << 20), offset + 4];
    }
    const b1 = this.buf.getUint8(offset + 1);
    const b2 = this.buf.getUint8(offset + 2);
    const b3 = this.buf.getUint8(offset + 3);
    const b4 = this.buf.getUint8(offset + 4);
    return [(b1 | (b2 << 8) | (b3 << 16) | (b4 << 24)) >>> 0, offset + 5];
  }

  async feed(chunk) {
    this.buf.append(chunk);
    while (true) {
      let off = 0;
      const [partType, o1] = this.readVarInt(off);
      off = o1;
      const [partSize, o2] = this.readVarInt(off);
      off = o2;
      if (partType < 0 || partSize < 0) break;
      if (!this.buf.canReadBytes(off, partSize)) break;

      const afterHeader = this.buf.split(off).remainingBuffer;
      const { extractedBuffer, remainingBuffer } = afterHeader.split(partSize);
      this.buf = remainingBuffer;
      await this.callbacks.onPart(partType, extractedBuffer);
    }
  }

  dispose() {
    this.buf = new CompositeBuffer();
  }
}

// ─── Minimal Protobuf Encoder & Decoder (with BigInt 64-bit safety) ──────────

const _te = new TextEncoder();
const _td = new TextDecoder('utf-8', { fatal: false });

export class ProtoWriter {
  constructor() {
    this.bytes = [];
  }

  writeVarInt(val) {
    let v = typeof val === 'bigint' ? val : BigInt(Math.trunc(Number(val) || 0));
    if (v < 0n) v = BigInt.asUintN(64, v);
    while (v >= 0x80n) {
      this.bytes.push(Number((v & 0x7fn) | 0x80n));
      v >>= 7n;
    }
    this.bytes.push(Number(v));
  }

  writeTag(fieldNum, wireType) {
    this.writeVarInt((fieldNum << 3) | wireType);
  }

  writeIntField(fieldNum, val) {
    if (val === undefined || val === null) return;
    this.writeTag(fieldNum, 0);
    this.writeVarInt(val);
  }

  writeBoolField(fieldNum, val) {
    if (val === undefined || val === null) return;
    this.writeTag(fieldNum, 0);
    this.bytes.push(val ? 1 : 0);
  }

  writeBytesField(fieldNum, u8) {
    if (!u8 || u8.length === 0) return;
    this.writeTag(fieldNum, 2);
    this.writeVarInt(u8.length);
    for (let i = 0; i < u8.length; i++) this.bytes.push(u8[i]);
  }

  writeStringField(fieldNum, str) {
    if (str === undefined || str === null || str === '') return;
    this.writeBytesField(fieldNum, _te.encode(String(str)));
  }

  writeMessageField(fieldNum, fn) {
    const child = new ProtoWriter();
    fn(child);
    const buf = child.finish();
    if (buf.length > 0) this.writeBytesField(fieldNum, buf);
  }

  finish() {
    return new Uint8Array(this.bytes);
  }
}

export class ProtoReader {
  constructor(buf) {
    this.buf = buf instanceof Uint8Array ? buf : new Uint8Array(buf || 0);
    this.pos = 0;
  }

  readVarIntBig() {
    let res = 0n;
    let shift = 0n;
    while (this.pos < this.buf.length) {
      const b = this.buf[this.pos++];
      res |= BigInt(b & 0x7f) << shift;
      if ((b & 0x80) === 0) return res;
      shift += 7n;
      if (shift > 70n) throw new Error('Malformed protobuf varint');
    }
    throw new Error('Truncated protobuf varint');
  }

  readVarIntNum() {
    const bi = this.readVarIntBig();
    return Number(BigInt.asIntN(64, bi));
  }

  readBytes() {
    const len = Number(this.readVarIntBig());
    const start = this.pos;
    const end = Math.min(this.buf.length, start + len);
    this.pos = end;
    return this.buf.subarray(start, end);
  }

  readString() {
    return _td.decode(this.readBytes());
  }

  skipField(wireType) {
    if (wireType === 0) {
      this.readVarIntBig();
    } else if (wireType === 1) {
      this.pos += 8;
    } else if (wireType === 2) {
      const len = Number(this.readVarIntBig());
      this.pos += len;
    } else if (wireType === 5) {
      this.pos += 4;
    } else {
      throw new Error(`Unsupported protobuf wireType ${wireType}`);
    }
  }

  forEach(cb) {
    while (this.pos < this.buf.length) {
      const tag = Number(this.readVarIntBig());
      const field = tag >>> 3;
      const wire = tag & 7;
      const handled = cb(field, wire, this);
      if (handled === false) this.skipField(wire);
    }
  }
}

// ─── Protobuf Message Encoders / Decoders ────────────────────────────────────

function writeFormatId(w, fmt) {
  if (!fmt) return;
  if (fmt.itag !== undefined) w.writeIntField(1, fmt.itag);
  if (fmt.lastModified !== undefined && fmt.lastModified !== '0' && fmt.lastModified !== 0) {
    w.writeTag(2, 0);
    w.writeVarInt(BigInt(String(fmt.lastModified)));
  }
  if (fmt.xtags) w.writeStringField(3, fmt.xtags);
}

function readFormatId(buf) {
  const out = { itag: 0, lastModified: '0', xtags: '' };
  new ProtoReader(buf).forEach((f, w, r) => {
    if (f === 1 && w === 0) out.itag = r.readVarIntNum();
    else if (f === 2 && w === 0) out.lastModified = r.readVarIntBig().toString();
    else if (f === 3 && w === 2) out.xtags = r.readString();
    else return false;
  });
  return out;
}

function readTimeRange(buf) {
  const out = { startTicks: 0, durationTicks: 0, timescale: 0 };
  new ProtoReader(buf).forEach((f, w, r) => {
    if (f === 1 && w === 0) out.startTicks = r.readVarIntNum();
    else if (f === 2 && w === 0) out.durationTicks = r.readVarIntNum();
    else if (f === 3 && w === 0) out.timescale = r.readVarIntNum();
    else return false;
  });
  return out;
}

export function decodeFormatInitMetadata(buf) {
  const out = { videoId: '', formatId: null, endTimeMs: 0, endSegmentNum: 0, mimeType: '', endTimeTicks: 0, endTimeTimescale: 1000 };
  new ProtoReader(buf).forEach((f, w, r) => {
    if (f === 1 && w === 2) out.videoId = r.readString();
    else if (f === 2 && w === 2) out.formatId = readFormatId(r.readBytes());
    else if (f === 3 && w === 0) out.endTimeMs = r.readVarIntNum();
    else if (f === 4 && w === 0) out.endSegmentNum = r.readVarIntNum();
    else if (f === 5 && w === 2) out.mimeType = r.readString();
    else if (f === 9 && w === 0) out.endTimeTicks = r.readVarIntNum();
    else if (f === 10 && w === 0) out.endTimeTimescale = r.readVarIntNum();
    else return false;
  });
  return out;
}

export function decodeMediaHeader(buf) {
  const out = {
    headerId: 0, videoId: '', itag: 0, lmt: '0', xtags: '',
    segmentByteRangeStart: 0, compressionType: 0,
    isInitializationSegment: false, segmentNum: 0, bitrateBps: 0,
    startMs: 0, durationMs: 0, formatId: null, segmentLengthBytes: 0, timeRange: null,
  };
  new ProtoReader(buf).forEach((f, w, r) => {
    if (f === 1 && w === 0) out.headerId = r.readVarIntNum();
    else if (f === 2 && w === 2) out.videoId = r.readString();
    else if (f === 3 && w === 0) out.itag = r.readVarIntNum();
    else if (f === 4 && w === 0) out.lmt = r.readVarIntBig().toString();
    else if (f === 5 && w === 2) out.xtags = r.readString();
    else if (f === 6 && w === 0) out.segmentByteRangeStart = r.readVarIntNum();
    else if (f === 7 && w === 0) out.compressionType = r.readVarIntNum();
    else if (f === 8 && w === 0) out.isInitializationSegment = r.readVarIntNum() !== 0;
    else if (f === 9 && w === 0) out.segmentNum = r.readVarIntNum();
    else if (f === 10 && w === 0) out.bitrateBps = r.readVarIntNum();
    else if (f === 11 && w === 0) out.startMs = r.readVarIntNum();
    else if (f === 12 && w === 0) out.durationMs = r.readVarIntNum();
    else if (f === 13 && w === 2) out.formatId = readFormatId(r.readBytes());
    else if (f === 14 && w === 0) out.segmentLengthBytes = r.readVarIntNum();
    else if (f === 15 && w === 2) out.timeRange = readTimeRange(r.readBytes());
    else return false;
  });
  return out;
}

export function decodeNextRequestPolicy(buf) {
  const out = { maxTimeSinceLastRequestMs: 0, backoffTimeMs: 0, playbackCookie: null, videoId: '' };
  new ProtoReader(buf).forEach((f, w, r) => {
    if (f === 3 && w === 0) out.maxTimeSinceLastRequestMs = r.readVarIntNum();
    else if (f === 4 && w === 0) out.backoffTimeMs = r.readVarIntNum();
    else if (f === 7 && w === 2) out.playbackCookie = r.readBytes();
    else if (f === 8 && w === 2) out.videoId = r.readString();
    else return false;
  });
  return out;
}

export function decodeSabrRedirect(buf) {
  let url = '';
  new ProtoReader(buf).forEach((f, w, r) => {
    if (f === 1 && w === 2) url = r.readString();
    else return false;
  });
  return { url };
}

export function decodeSabrError(buf) {
  let type = '';
  let code = 0;
  new ProtoReader(buf).forEach((f, w, r) => {
    if (f === 1 && w === 2) type = r.readString();
    else if (f === 2 && w === 0) code = r.readVarIntNum();
    else return false;
  });
  return { type, code };
}

export function decodeSabrSeek(buf) {
  const out = { seekMediaTime: 0, seekMediaTimescale: 1000, seekSource: 0 };
  new ProtoReader(buf).forEach((f, w, r) => {
    if (f === 1 && w === 0) out.seekMediaTime = r.readVarIntNum();
    else if (f === 2 && w === 0) out.seekMediaTimescale = r.readVarIntNum();
    else if (f === 3 && w === 0) out.seekSource = r.readVarIntNum();
    else return false;
  });
  return out;
}

export function decodeStreamProtectionStatus(buf) {
  const out = { status: 0, maxRetries: 5 };
  new ProtoReader(buf).forEach((f, w, r) => {
    if (f === 1 && w === 0) out.status = r.readVarIntNum();
    else if (f === 2 && w === 0) out.maxRetries = r.readVarIntNum();
    else return false;
  });
  return out;
}

export function decodeSabrContextUpdate(buf) {
  const out = { type: undefined, scope: 0, value: null, sendByDefault: false, writePolicy: 0 };
  new ProtoReader(buf).forEach((f, w, r) => {
    if (f === 1 && w === 0) out.type = r.readVarIntNum();
    else if (f === 2 && w === 0) out.scope = r.readVarIntNum();
    else if (f === 3 && w === 2) out.value = r.readBytes();
    else if (f === 4 && w === 0) out.sendByDefault = r.readVarIntNum() !== 0;
    else if (f === 5 && w === 0) out.writePolicy = r.readVarIntNum();
    else return false;
  });
  return out;
}

export function decodeSabrContextSendingPolicy(buf) {
  const out = { startPolicy: [], stopPolicy: [], discardPolicy: [] };
  new ProtoReader(buf).forEach((f, w, r) => {
    if (f === 1 && w === 0) out.startPolicy.push(r.readVarIntNum());
    else if (f === 2 && w === 0) out.stopPolicy.push(r.readVarIntNum());
    else if (f === 3 && w === 0) out.discardPolicy.push(r.readVarIntNum());
    else return false;
  });
  return out;
}

function getVideoCodecNum(mimeType = '') {
  const m = String(mimeType).toLowerCase();
  if (m.includes('av01')) return 8;
  if (m.includes('vp9') || m.includes('vp09')) return 4;
  return 2; // avc1 / H.264 default
}

function getAudioCodecNum(mimeType = '') {
  const m = String(mimeType).toLowerCase();
  if (m.includes('opus') || m.includes('webm')) return 3;
  if (m.includes('ec-3')) return 5;
  if (m.includes('ac-3')) return 7;
  return 1; // mp4a / AAC default
}

export function encodeVideoPlaybackAbrRequest({
  abrState,
  initializationFormatIds = [],
  bufferedRanges = [],
  videoPlaybackUstreamerConfig,
  selectedAudioFormatIds = [],
  selectedVideoFormatIds = [],
  streamerContext = {},
}) {
  const w = new ProtoWriter();

  if (abrState) {
    w.writeMessageField(1, (cw) => {
      if (abrState.stickyResolution) cw.writeIntField(21, abrState.stickyResolution);
      cw.writeBoolField(22, Boolean(abrState.clientViewportIsFlexible));
      if (abrState.bandwidthEstimateBytesPerSec) cw.writeIntField(23, abrState.bandwidthEstimateBytesPerSec);
      cw.writeIntField(28, abrState.playerTimeMs ?? 0);
      cw.writeIntField(29, abrState.timeSinceLastSeek ?? 0);
      cw.writeIntField(34, abrState.visibility ?? 2);
      cw.writeIntField(36, abrState.elapsedWallTimeMs ?? 0);

      if (abrState.videoFormat || abrState.audioFormat) {
        cw.writeMessageField(38, (mw) => {
          if (abrState.videoFormat) {
            const vf = abrState.videoFormat;
            mw.writeMessageField(1, (vw) => {
              vw.writeIntField(1, getVideoCodecNum(vf.mimeType));
              vw.writeBoolField(2, true);
              if (vf.height) vw.writeIntField(3, vf.height);
              if (vf.width) vw.writeIntField(4, vf.width);
              if (vf.fps) vw.writeIntField(11, vf.fps);
              if (vf.bitrate) vw.writeIntField(12, vf.bitrate);
              vw.writeBoolField(15, Boolean(vf.colorInfo?.primaries?.includes('2020')));
            });
          }
          if (abrState.audioFormat) {
            const af = abrState.audioFormat;
            mw.writeMessageField(2, (aw) => {
              aw.writeIntField(1, getAudioCodecNum(af.mimeType));
              aw.writeIntField(2, af.audioChannels || 2);
              aw.writeIntField(6, 0);
            });
          }
          mw.writeIntField(5, 3);
        });
      }

      cw.writeIntField(39, abrState.timeSinceLastActionMs ?? 0);
      cw.writeIntField(40, abrState.enabledTrackTypesBitfield ?? EnabledTrackTypes.VIDEO_AND_AUDIO);
      cw.writeBoolField(46, Boolean(abrState.drcEnabled));
      if (abrState.audioTrackId) cw.writeStringField(69, abrState.audioTrackId);
      cw.writeBoolField(71, true);
      cw.writeBoolField(85, false);
    });
  }

  for (const fmt of initializationFormatIds) {
    w.writeMessageField(2, (fw) => writeFormatId(fw, fmt));
  }

  for (const br of bufferedRanges) {
    w.writeMessageField(3, (bw) => {
      bw.writeMessageField(1, (fw) => writeFormatId(fw, br.formatId));
      bw.writeIntField(2, br.startTimeMs ?? 0);
      bw.writeIntField(3, br.durationMs ?? 0);
      bw.writeIntField(4, br.startSegmentIndex ?? 0);
      bw.writeIntField(5, br.endSegmentIndex ?? 0);
      bw.writeMessageField(6, (tw) => {
        tw.writeIntField(1, br.startTimeMs ?? 0);
        tw.writeIntField(2, br.durationMs ?? 0);
        tw.writeIntField(3, 1000);
      });
    });
  }

  if (videoPlaybackUstreamerConfig) {
    const uCfg = videoPlaybackUstreamerConfig instanceof Uint8Array
      ? videoPlaybackUstreamerConfig
      : base64ToU8(videoPlaybackUstreamerConfig);
    w.writeBytesField(5, uCfg);
  }

  for (const fmt of selectedAudioFormatIds) {
    w.writeMessageField(16, (fw) => writeFormatId(fw, fmt));
  }
  for (const fmt of selectedVideoFormatIds) {
    w.writeMessageField(17, (fw) => writeFormatId(fw, fmt));
  }

  w.writeMessageField(19, (sw) => {
    const ci = streamerContext.clientInfo || { clientName: 1, clientVersion: '2.20260114.08.00', hl: 'en' };
    sw.writeMessageField(1, (cw) => {
      if (ci.hl) cw.writeStringField(1, ci.hl);
      if (ci.deviceMake) cw.writeStringField(12, ci.deviceMake);
      if (ci.deviceModel) cw.writeStringField(13, ci.deviceModel);
      cw.writeIntField(16, ci.clientName ?? 1);
      if (ci.clientVersion) cw.writeStringField(17, ci.clientVersion);
      if (ci.osName) cw.writeStringField(18, ci.osName);
      if (ci.osVersion) cw.writeStringField(19, ci.osVersion);
    });
    if (streamerContext.poTokenBytes?.length) {
      sw.writeBytesField(2, streamerContext.poTokenBytes);
    }
    if (streamerContext.playbackCookie?.length) {
      sw.writeBytesField(3, streamerContext.playbackCookie);
    }
    for (const ctx of (streamerContext.sabrContexts || [])) {
      sw.writeMessageField(5, (scw) => {
        scw.writeIntField(1, ctx.type);
        scw.writeBytesField(2, ctx.value);
      });
    }
    for (const uType of (streamerContext.unsentSabrContexts || [])) {
      sw.writeIntField(6, uType);
    }
  });

  return w.finish();
}

// ─── Track & URL Helpers ─────────────────────────────────────────────────────

function formatKey(f) {
  const fid = f?.formatId || f;
  return `${fid?.itag || 0}:${fid?.xtags || ''}`;
}

function getNextFallbackUrl(urlObj) {
  try {
    const u = new URL(urlObj.href);
    const fbHost = u.searchParams.get('fallback_host');
    if (fbHost && fbHost !== u.hostname) {
      u.hostname = fbHost;
      u.searchParams.delete('fallback_host');
      return u;
    }
    const fvip = urlObj.searchParams.get('fvip');
    const mnRaw = urlObj.searchParams.get('mn');
    const fbCount = parseInt(urlObj.searchParams.get('fallback_count') || '0', 10);
    if (!fvip || !mnRaw) return null;
    const mn = mnRaw.split(',');
    const nextIdx = fbCount + 1;
    if (nextIdx >= mn.length || !mn[nextIdx]) return null;
    const suffix = u.hostname.replace(/^[^.]*/, '');
    const prefix = u.hostname.startsWith('rr') ? 'rr' : 'r';
    u.hostname = `${prefix}${fvip}---${mn[nextIdx]}${suffix}`;
    u.searchParams.set('fallback_count', String(nextIdx));
    return u;
  } catch (_) {
    return null;
  }
}

function toFormatId(fmt) {
  if (!fmt) return null;
  return {
    itag: fmt.itag,
    lastModified: String(fmt.lastModified || fmt.lmt || '0'),
    xtags: fmt.xtags || '',
  };
}

// ─── SabrDownloader ──────────────────────────────────────────────────────────

export class SabrDownloader {
  /**
   * Downloads complete elementary/fragmented streams via YouTube SABR + UMP protocol.
   * Returns { videoBuffer, audioBuffer, videoMime, audioMime }.
   */
  static async download({
    serverAbrStreamingUrl,
    videoPlaybackUstreamerConfig,
    videoId,
    videoFormat = null,
    audioFormat,
    poToken = null,
    clientInfo = { clientName: 1, clientVersion: '2.20260114.08.00', hl: 'en' },
    audioOnly = false,
    signal = null,
    onMintPoToken = null,
    onProgress = null,
    fetchFn = null,
  }) {
    if (!serverAbrStreamingUrl) throw new Error('Missing serverAbrStreamingUrl');
    if (!audioFormat && !videoFormat) throw new Error('Missing SABR target formats');
    const doFetch = fetchFn || globalThis.fetch.bind(globalThis);

    const enabledBitfield = audioOnly
      ? EnabledTrackTypes.AUDIO_ONLY
      : (videoFormat && audioFormat ? EnabledTrackTypes.VIDEO_AND_AUDIO : (audioFormat ? EnabledTrackTypes.AUDIO_ONLY : EnabledTrackTypes.VIDEO_ONLY));

    const tracks = new Map();
    const mkTrack = (type, fmt) => {
      const state = {
        type,
        formatId: toFormatId(fmt),
        mimeType: fmt.mimeType || '',
        targetDurationSec: fmt.targetDurationSec || 0,
        endSegmentNum: 0,
        endTimeMs: 0,
        trackedSegments: new Map(), // segmentNum -> { startMs, durationMs }
        initChunks: [],
        mediaChunks: new Map(), // segmentNum -> Uint8Array
        bufferedSummary: null,
        totalBytes: 0,
        expectedBytes: Number(fmt.contentLength) || 0,
      };
      tracks.set(formatKey(state.formatId), state);
      return state;
    };

    const videoTrack = (!audioOnly && videoFormat) ? mkTrack('video', videoFormat) : null;
    const audioTrack = audioFormat ? mkTrack('audio', audioFormat) : null;

    let streamingUrl = new URL(serverAbrStreamingUrl);
    let poTokenBytes = poToken ? base64ToU8(poToken) : undefined;
    let playbackCookie = null;
    const sabrContexts = new Map();
    const activeContexts = new Set();
    let backoffTimeMs = 0;
    let requestNumber = 0;
    let playerTimeMs = 0;
    let spsRejectCount = 0;
    const startedAt = Date.now();
    let stalledIterations = 0;

    const refreshSummary = (track) => {
      let first = null;
      let last = null;
      for (const seg of track.trackedSegments.values()) {
        if (!first || seg.segmentNum < first.segmentNum) first = seg;
        if (!last || seg.segmentNum > last.segmentNum) last = seg;
      }
      if (!first || !last) {
        track.bufferedSummary = null;
        return;
      }
      track.bufferedSummary = {
        startTimeMs: first.startMs,
        durationMs: Math.max(0, last.startMs + last.durationMs - first.startMs),
        startSegmentIndex: first.segmentNum,
        endSegmentIndex: last.segmentNum,
      };
    };

    const allDone = () => {
      const vDone = !videoTrack || (videoTrack.endSegmentNum > 0 && videoTrack.trackedSegments.has(videoTrack.endSegmentNum));
      const aDone = !audioTrack || (audioTrack.endSegmentNum > 0 && audioTrack.trackedSegments.has(audioTrack.endSegmentNum));
      return vDone && aDone;
    };

    const expectedBytesTotal = (videoTrack?.expectedBytes || 0) + (audioTrack?.expectedBytes || 0);
    const maxRequests = Math.min(2500, Math.max(500, Math.ceil(expectedBytesTotal / (256 * 1024)) + 300));
    let transientRetries = 0;
    let potRefreshedFor403 = false;
    for (let iter = 0; iter < maxRequests && !allDone(); iter++) {
      if (signal?.aborted) throw new DOMException('Aborted', 'AbortError');
      if (backoffTimeMs > 0) {
        await new Promise((r) => setTimeout(r, Math.min(backoffTimeMs, 5000)));
        backoffTimeMs = 0;
      }

      const bufferedRanges = [];
      const initFormatIds = [];
      for (const tr of [videoTrack, audioTrack]) {
        if (!tr) continue;
        if (tr.initChunks.length > 0) initFormatIds.push(tr.formatId);
        if (tr.bufferedSummary) {
          bufferedRanges.push({ formatId: tr.formatId, ...tr.bufferedSummary });
        }
      }

      const elapsed = Date.now() - startedAt;
      const sendSabrCtx = [];
      const unsentCtx = [];
      for (const [t, c] of sabrContexts.entries()) {
        if (activeContexts.has(t)) sendSabrCtx.push(c);
        else unsentCtx.push(t);
      }

      const reqBody = encodeVideoPlaybackAbrRequest({
        abrState: {
          playerTimeMs,
          elapsedWallTimeMs: elapsed,
          timeSinceLastSeek: elapsed,
          timeSinceLastActionMs: elapsed,
          bandwidthEstimateBytesPerSec: 8 * 1024 * 1024,
          stickyResolution: videoFormat?.height || 0,
          enabledTrackTypesBitfield: enabledBitfield,
          audioTrackId: audioFormat?.audioTrack?.id || '',
          videoFormat,
          audioFormat,
        },
        initializationFormatIds: initFormatIds,
        bufferedRanges,
        videoPlaybackUstreamerConfig,
        selectedAudioFormatIds: audioTrack ? [audioTrack.formatId] : [],
        selectedVideoFormatIds: videoTrack ? [videoTrack.formatId] : [],
        streamerContext: {
          clientInfo,
          poTokenBytes,
          playbackCookie,
          sabrContexts: sendSabrCtx,
          unsentSabrContexts: unsentCtx,
        },
      });

      streamingUrl.searchParams.set('rn', String(requestNumber++));
      const reqCtrl = new AbortController();
      let reqTimedOut = false;
      const onOuterAbort = () => reqCtrl.abort();
      if (signal) signal.addEventListener('abort', onOuterAbort, { once: true });
      const reqTimer = setTimeout(() => {
        reqTimedOut = true;
        reqCtrl.abort();
      }, 45000);
      let resp;
      try {
        resp = await doFetch(streamingUrl.href, {
          method: 'POST',
          headers: {
            'Content-Type': 'application/x-protobuf',
            'Accept': 'application/vnd.yt-ump',
            'Accept-Encoding': 'identity',
          },
          body: reqBody,
          signal: reqCtrl.signal,
        });
      } catch (netErr) {
        if (signal?.aborted && !reqTimedOut) throw new DOMException('Aborted', 'AbortError');
        if (netErr.name === 'AbortError' && !reqTimedOut) throw netErr;
        const fb = getNextFallbackUrl(streamingUrl);
        if (fb) {
          streamingUrl = fb;
          continue;
        }
        if (transientRetries < 2) {
          transientRetries++;
          await new Promise((r) => setTimeout(r, 500 * transientRetries));
          continue;
        }
        throw reqTimedOut ? new Error('SABR request timed out (45s)') : netErr;
      } finally {
        clearTimeout(reqTimer);
        if (signal) signal.removeEventListener('abort', onOuterAbort);
      }

      if (!resp.ok) {
        if ((resp.status === 403 || resp.status === 429 || resp.status === 500 || resp.status === 502 || resp.status === 503) && transientRetries < 2) {
          transientRetries++;
          if (resp.status === 403) {
            if (!potRefreshedFor403 && typeof onMintPoToken === 'function') {
              potRefreshedFor403 = true;
              const freshPot = await onMintPoToken(3).catch(() => null);
              if (freshPot) poTokenBytes = base64ToU8(freshPot);
            }
            const fb = getNextFallbackUrl(streamingUrl);
            if (fb) streamingUrl = fb;
          }
          await new Promise((r) => setTimeout(r, 450 * transientRetries));
          continue;
        }
        throw new Error(`SABR HTTP ${resp.status}`);
      }
      transientRetries = 0;
      const cType = (resp.headers.get('content-type') || '').toLowerCase();
      if (!cType.includes('vnd.yt-ump') && !cType.includes('octet-stream') && cType !== '') {
        throw new Error(`Unexpected SABR content-type: ${cType}`);
      }

      let gotNewSegment = false;
      let serverSeeked = false;
      let fatalError = null;
      const pendingSegs = new Map();

      const ump = new UmpReader({
        onPart: async (type, data) => {
          if (fatalError) return;
          if (type === UMPPartId.SABR_ERROR) {
            const se = decodeSabrError(data.toUint8Array());
            fatalError = new Error(`SABR Error: ${se.type || 'UNKNOWN'} (${se.code})`);
          } else if (type === UMPPartId.FORMAT_INITIALIZATION_METADATA) {
            const meta = decodeFormatInitMetadata(data.toUint8Array());
            if (videoId && meta.videoId && meta.videoId !== videoId) return;
            const tr = tracks.get(formatKey(meta.formatId));
            if (tr) {
              if (meta.endSegmentNum > 0) tr.endSegmentNum = meta.endSegmentNum;
              if (meta.endTimeMs > 0) tr.endTimeMs = meta.endTimeMs;
              if (meta.mimeType && !tr.mimeType) tr.mimeType = meta.mimeType;
            }
          } else if (type === UMPPartId.MEDIA_HEADER) {
            const mh = decodeMediaHeader(data.toUint8Array());
            if (videoId && mh.videoId && mh.videoId !== videoId) return;
            const fk = formatKey(mh.formatId || mh);
            const tr = tracks.get(fk);
            if (!tr) return;
            const segNum = mh.isInitializationSegment ? 0 : mh.segmentNum;
            if (!mh.isInitializationSegment && tr.trackedSegments.has(segNum)) return;
            pendingSegs.set(mh.headerId, {
              mh,
              tr,
              segNum,
              chunks: [],
              loaded: 0,
            });
          } else if (type === UMPPartId.MEDIA) {
            if (data.totalLength < 1) return;
            const headerId = data.getUint8(0);
            const seg = pendingSegs.get(headerId);
            if (!seg) return;
            const payload = data.split(1).remainingBuffer;
            seg.chunks.push(...payload.chunks);
            seg.loaded += payload.totalLength;
          } else if (type === UMPPartId.MEDIA_END) {
            if (data.totalLength < 1) return;
            const headerId = data.getUint8(0);
            const seg = pendingSegs.get(headerId);
            pendingSegs.delete(headerId);
            if (!seg) return;
            if (seg.mh.segmentLengthBytes > 0 && seg.loaded !== seg.mh.segmentLengthBytes) return;
            const assembled = concatUint8Arrays(seg.chunks);
            if (seg.mh.isInitializationSegment) {
              if (seg.tr.initChunks.length === 0) {
                seg.tr.initChunks.push(assembled);
                seg.tr.totalBytes += assembled.length;
              }
            } else {
              let durMs = seg.mh.durationMs;
              if (durMs <= 0 && seg.mh.timeRange?.durationTicks > 0 && seg.mh.timeRange?.timescale > 0) {
                durMs = Math.ceil((seg.mh.timeRange.durationTicks / seg.mh.timeRange.timescale) * 1000);
              }
              if (durMs <= 0) durMs = (seg.tr.targetDurationSec || 5) * 1000;
              let stMs = seg.mh.startMs;
              if (stMs <= 0 && seg.mh.timeRange?.startTicks > 0 && seg.mh.timeRange?.timescale > 0) {
                stMs = Math.floor((seg.mh.timeRange.startTicks / seg.mh.timeRange.timescale) * 1000);
              }
              seg.tr.mediaChunks.set(seg.segNum, assembled);
              seg.tr.totalBytes += assembled.length;
              seg.tr.trackedSegments.set(seg.segNum, { segmentNum: seg.segNum, startMs: stMs, durationMs: durMs });
              refreshSummary(seg.tr);
              gotNewSegment = true;
            }
          } else if (type === UMPPartId.NEXT_REQUEST_POLICY) {
            const pol = decodeNextRequestPolicy(data.toUint8Array());
            if (pol.playbackCookie?.length) playbackCookie = pol.playbackCookie;
            if (pol.backoffTimeMs > 0) backoffTimeMs = pol.backoffTimeMs;
          } else if (type === UMPPartId.SABR_REDIRECT) {
            const red = decodeSabrRedirect(data.toUint8Array());
            if (red.url) streamingUrl = new URL(red.url);
          } else if (type === UMPPartId.SABR_SEEK) {
            const sk = decodeSabrSeek(data.toUint8Array());
            if (sk.seekSource === SEEK_SOURCE_SABR_SEEK_TO_HEAD && sk.seekMediaTimescale > 0) {
              playerTimeMs = Math.floor((sk.seekMediaTime / sk.seekMediaTimescale) * 1000);
              serverSeeked = true;
            }
          } else if (type === UMPPartId.SABR_CONTEXT_UPDATE) {
            const cu = decodeSabrContextUpdate(data.toUint8Array());
            if (cu.type !== undefined && cu.value?.length) {
              if (!(cu.writePolicy === 2 && sabrContexts.has(cu.type))) {
                sabrContexts.set(cu.type, { type: cu.type, value: cu.value });
                if (cu.sendByDefault) activeContexts.add(cu.type);
              }
            }
          } else if (type === UMPPartId.SABR_CONTEXT_SENDING_POLICY) {
            const csp = decodeSabrContextSendingPolicy(data.toUint8Array());
            for (const t of csp.startPolicy) activeContexts.add(t);
            for (const t of csp.stopPolicy) activeContexts.delete(t);
            for (const t of csp.discardPolicy) sabrContexts.delete(t);
          } else if (type === UMPPartId.STREAM_PROTECTION_STATUS) {
            const sps = decodeStreamProtectionStatus(data.toUint8Array());
            if (sps.status === 3 || sps.status === 2) {
              if (sps.status === 3) {
                spsRejectCount++;
                if (spsRejectCount > (sps.maxRetries || 5)) {
                  fatalError = new Error(`SABR StreamProtectionStatus rejected after ${spsRejectCount} attempts`);
                  return;
                }
              }
              if (typeof onMintPoToken === 'function') {
                const freshPot = await onMintPoToken(sps.status);
                if (freshPot) poTokenBytes = base64ToU8(freshPot);
              }
            }
          }
        },
      });

      const bodyBytes = new Uint8Array(await resp.arrayBuffer());
      await ump.feed(bodyBytes);
      ump.dispose();

      if (fatalError) throw fatalError;

      if (!serverSeeked) {
        let minBuf = Infinity;
        for (const tr of [videoTrack, audioTrack]) {
          if (!tr) continue;
          if (!tr.bufferedSummary) { minBuf = 0; break; }
          minBuf = Math.min(minBuf, tr.bufferedSummary.startTimeMs + tr.bufferedSummary.durationMs);
        }
        if (Number.isFinite(minBuf) && minBuf > playerTimeMs) {
          playerTimeMs = Math.round(minBuf);
        }
      }

      if (onProgress) {
        let gotBytes = 0;
        let estBytes = 0;
        for (const tr of [videoTrack, audioTrack]) {
          if (!tr) continue;
          gotBytes += tr.totalBytes;
          estBytes += tr.expectedBytes;
        }
        const pct = estBytes > 0 ? Math.min(99, Math.round((gotBytes / estBytes) * 100)) : 0;
        onProgress({
          percent: pct,
          received: gotBytes,
          total: estBytes,
          sizeLabel: `${(gotBytes / (1024 * 1024)).toFixed(1)} MB`,
          speedLabel: 'SABR',
        });
      }

      if (gotNewSegment) {
        stalledIterations = 0;
      } else {
        stalledIterations++;
        if (stalledIterations >= 6) {
          if (allDone()) break;
          const vCount = videoTrack ? `${videoTrack.mediaChunks.size}/${videoTrack.endSegmentNum}` : 'ok';
          const aCount = audioTrack ? `${audioTrack.mediaChunks.size}/${audioTrack.endSegmentNum}` : 'ok';
          throw new Error(`SABR stream stopped incomplete (v=${vCount}, a=${aCount})`);
        }
      }
    }

    const isTrackComplete = (tr) => {
      if (!tr) return true;
      if (tr.endSegmentNum > 0) return tr.trackedSegments.has(tr.endSegmentNum);
      if (tr.endTimeMs > 0) {
        const endBuf = tr.bufferedSummary ? (tr.bufferedSummary.startTimeMs + tr.bufferedSummary.durationMs) : 0;
        return endBuf + 6000 >= tr.endTimeMs;
      }
      if (tr.expectedBytes > 0) return tr.totalBytes >= Math.floor(tr.expectedBytes * 0.9);
      return false;
    };

    if (!allDone() && (!isTrackComplete(videoTrack) || !isTrackComplete(audioTrack))) {
      const vCount = videoTrack ? `${videoTrack.mediaChunks.size}/${videoTrack.endSegmentNum}` : 'ok';
      const aCount = audioTrack ? `${audioTrack.mediaChunks.size}/${audioTrack.endSegmentNum}` : 'ok';
      throw new Error(`SABR stream incomplete (v=${vCount}, a=${aCount})`);
    }

    const assembleTrack = (tr) => {
      if (!tr) return null;
      const parts = [...tr.initChunks];
      const segNums = Array.from(tr.mediaChunks.keys()).sort((a, b) => a - b);
      for (const sn of segNums) parts.push(tr.mediaChunks.get(sn));
      return concatUint8Arrays(parts);
    };

    const videoBuffer = u8ToArrayBuffer(assembleTrack(videoTrack));
    const audioBuffer = u8ToArrayBuffer(assembleTrack(audioTrack));
    if (videoTrack && (!videoBuffer || videoBuffer.byteLength === 0)) {
      throw new Error('SABR returned empty video buffer');
    }
    if (audioTrack && (!audioBuffer || audioBuffer.byteLength === 0)) {
      throw new Error('SABR returned empty audio buffer');
    }

    return {
      videoBuffer,
      audioBuffer,
      videoMime: videoTrack?.mimeType || '',
      audioMime: audioTrack?.mimeType || '',
    };
  }
}
