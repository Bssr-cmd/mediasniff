/**
 * MediaSniff — Media Eligibility & Stream Validation
 * Separates protection/eligibility classification (CLEAR / DRM_PROTECTED / UNKNOWN)
 * from download execution and validates fragments, init segments, and codecs.
 */

export const PROTECTION_STATE = {
  CLEAR: 'CLEAR',
  DRM_PROTECTED: 'DRM_PROTECTED',
  UNKNOWN: 'UNKNOWN'
};

export class MediaEligibilityDetector {
  static STATE = PROTECTION_STATE;

  /**
   * Scan an ISO BMFF buffer (e.g. init segment) for protection boxes (pssh, sinf, schm, encv, enca).
   * Read-only inspection; never modifies or decrypts media.
   * @param {ArrayBuffer|Uint8Array|null} buffer
   * @returns {string[]} Detected box types
   */
  static scanProtectionBoxes(buffer) {
    if (!buffer || buffer.byteLength < 8) return [];
    const data = buffer instanceof Uint8Array ? buffer : new Uint8Array(buffer);
    const found = new Set();
    const targetContainers = new Set(['moov', 'trak', 'mdia', 'minf', 'stbl', 'stsd', 'sinf', 'mvex']);
    const protectionBoxes = new Set(['pssh', 'sinf', 'schm', 'schi', 'tenc', 'encv', 'enca', 'enct', 'frma']);

    const scanRange = (start, end, depth = 0) => {
      if (depth > 8) return;
      let offset = start;
      while (offset + 8 <= end) {
        const view = new DataView(data.buffer, data.byteOffset + offset, 8);
        let size = view.getUint32(0);
        const type = String.fromCharCode(data[offset + 4], data[offset + 5], data[offset + 6], data[offset + 7]);

        let headerLen = 8;
        if (size === 1 && offset + 16 <= end) {
          const hi = new DataView(data.buffer, data.byteOffset + offset + 8, 8);
          size = Number(hi.getBigUint64(0));
          headerLen = 16;
        } else if (size === 0) {
          size = end - offset;
        }

        if (size < 8 || offset + size > end) break;

        if (protectionBoxes.has(type)) {
          found.add(type);
        }

        if (targetContainers.has(type)) {
          // stsd is a FullBox with 8-byte payload prefix (4B version/flags + 4B entry_count)
          const childStart = type === 'stsd' ? offset + headerLen + 8 : offset + headerLen;
          if (childStart < offset + size) {
            scanRange(childStart, offset + size, depth + 1);
          }
        }
        offset += size;
      }
    };

    scanRange(0, data.length, 0);
    return Array.from(found);
  }

  /**
   * Classify a media item's protection & download eligibility.
   * Both DRM_PROTECTED and UNKNOWN allow download attempts with a warning badge.
   * @param {object} item
   * @param {object|null} parsedManifest
   * @param {ArrayBuffer|Uint8Array|null} initBuffer
   */
  static classify(item = {}, parsedManifest = null, initBuffer = null) {
    const reasons = [];
    let isDrm = false;
    let isUnknown = false;

    const method = String(
      parsedManifest?.encryptionMethod || item?.encryptionMethod || ''
    ).toUpperCase();

    if (item?.isProtected || parsedManifest?.isProtected) {
      isDrm = true;
      reasons.push('Manifest signals DRM protection (Widevine/PlayReady/FairPlay/SAMPLE-AES)');
    }

    if (method && method !== 'NONE') {
      if (method.includes('SAMPLE-AES') || method.includes('CENC') || method.includes('WIDEVINE') || method.includes('PLAYREADY') || method.includes('FAIRPLAY')) {
        isDrm = true;
        reasons.push(`DRM encryption method detected (${method})`);
      } else if (method.includes('AES-128')) {
        isUnknown = true;
        reasons.push('HLS AES-128 encryption detected (key will be fetched and decrypted automatically)');
      } else {
        isUnknown = true;
        reasons.push(`Stream uses encryption method: ${method}`);
      }
    }

    if (parsedManifest?.type === 'mpd' && parsedManifest?.periods?.length > 0) {
      const hasEncryptedSet = parsedManifest.periods.some(p =>
        (p.videoSets || []).some(s => s.isEncrypted) ||
        (p.audioSets || []).some(s => s.isEncrypted)
      );
      if (hasEncryptedSet) {
        isDrm = true;
        reasons.push('DASH ContentProtection element present');
      }
    }

    if (!isDrm && item?.isEncrypted) {
      if (!method || method === 'NONE') {
        isUnknown = true;
        reasons.push('Manifest flagged as encrypted (protection scheme unverified)');
      }
    }

    if (initBuffer) {
      const protBoxes = MediaEligibilityDetector.scanProtectionBoxes(initBuffer);
      if (protBoxes.length > 0) {
        isDrm = true;
        reasons.push(`Init segment contains protection boxes: ${protBoxes.join(', ')}`);
      }
    }

    if (!isDrm && !isUnknown) {
      const isStream = item?.streamType === 'hls' || item?.streamType === 'dash' || item?.streamType === 'mux';
      if (isStream && !item?.parsed && !parsedManifest) {
        isUnknown = true;
        reasons.push('Stream manifest not yet parsed; protection status unknown');
      }
    }

    const state = isDrm
      ? PROTECTION_STATE.DRM_PROTECTED
      : isUnknown
        ? PROTECTION_STATE.UNKNOWN
        : PROTECTION_STATE.CLEAR;

    const warning = state === PROTECTION_STATE.DRM_PROTECTED
      ? `DRM-protected stream (${reasons[0] || 'protected content'}) — download may produce unplayable/encrypted output.`
      : state === PROTECTION_STATE.UNKNOWN
        ? `Unverified protection status (${reasons[0] || 'unknown'}) — download attempted with caution.`
        : null;

    return {
      state,
      allowDownload: true,
      showWarning: state !== PROTECTION_STATE.CLEAR,
      warning,
      reasons
    };
  }
}

export class StreamValidator {
  /**
   * Validate downloaded fragment sequence and buffer completeness.
   */
  static validateFragments(segments = [], downloadedBuffers = [], label = 'stream') {
    const missingIndices = [];
    const emptyIndices = [];
    const sequenceGaps = [];
    let totalBytes = 0;

    if (!Array.isArray(segments) || segments.length === 0) {
      return {
        valid: false,
        missingIndices: [],
        emptyIndices: [],
        sequenceGaps: [],
        totalBytes: 0,
        error: `No ${label} segments provided`
      };
    }

    let prevSeq = null;
    for (let i = 0; i < segments.length; i++) {
      const seg = segments[i];
      if (seg && typeof seg === 'object' && typeof seg.sequence === 'number') {
        if (prevSeq !== null && seg.sequence !== prevSeq + 1) {
          sequenceGaps.push({ index: i, expected: prevSeq + 1, actual: seg.sequence });
        }
        prevSeq = seg.sequence;
      }

      const buf = downloadedBuffers[i];
      if (!buf) {
        missingIndices.push(i);
      } else if (buf.byteLength === 0) {
        emptyIndices.push(i);
      } else {
        totalBytes += buf.byteLength;
      }
    }

    const valid = missingIndices.length === 0 && emptyIndices.length === 0 && totalBytes > 0;
    let error = null;
    if (!valid) {
      const parts = [];
      if (missingIndices.length > 0) parts.push(`${missingIndices.length} missing`);
      if (emptyIndices.length > 0) parts.push(`${emptyIndices.length} empty`);
      error = `${label} fragment validation failed: ${parts.join(', ')} of ${segments.length} segments`;
    }

    return { valid, missingIndices, emptyIndices, sequenceGaps, totalBytes, error };
  }

  /**
   * Validate initialization segment structure (ISO BMFF ftyp/moov/trak or MPEG-TS sync).
   */
  static validateInitSegment(initBuffer, expectedFormat = 'auto') {
    if (!initBuffer || initBuffer.byteLength < 8) {
      return {
        valid: false,
        format: 'unknown',
        hasFtyp: false,
        hasMoov: false,
        trakCount: 0,
        protectionBoxes: [],
        error: 'Initialization segment is missing or too small'
      };
    }

    const data = initBuffer instanceof Uint8Array ? initBuffer : new Uint8Array(initBuffer);
    if (data[0] === 0x47 && expectedFormat !== 'mp4') {
      return {
        valid: true,
        format: 'ts',
        hasFtyp: false,
        hasMoov: false,
        trakCount: 0,
        protectionBoxes: [],
        error: null
      };
    }

    let offset = 0;
    let hasFtyp = false;
    let hasMoov = false;
    let trakCount = 0;
    const view = new DataView(data.buffer, data.byteOffset, data.byteLength);

    while (offset + 8 <= data.length) {
      let size = view.getUint32(offset);
      const type = String.fromCharCode(data[offset + 4], data[offset + 5], data[offset + 6], data[offset + 7]);
      if (size === 0) size = data.length - offset;
      else if (size === 1 && offset + 16 <= data.length) size = Number(view.getBigUint64(offset + 8));
      if (size < 8 || offset + size > data.length) break;

      if (type === 'ftyp') hasFtyp = true;
      if (type === 'moov') {
        hasMoov = true;
        let subOff = offset + 8;
        const moovEnd = offset + size;
        while (subOff + 8 <= moovEnd) {
          const subSize = view.getUint32(subOff);
          const subType = String.fromCharCode(data[subOff + 4], data[subOff + 5], data[subOff + 6], data[subOff + 7]);
          if (subSize < 8 || subOff + subSize > moovEnd) break;
          if (subType === 'trak') trakCount++;
          subOff += subSize;
        }
      }
      offset += size;
    }

    const protectionBoxes = MediaEligibilityDetector.scanProtectionBoxes(data);
    const valid = hasMoov && trakCount > 0;
    return {
      valid,
      format: hasFtyp || hasMoov ? 'mp4' : 'unknown',
      hasFtyp,
      hasMoov,
      trakCount,
      protectionBoxes,
      error: valid ? null : 'Initialization segment missing valid moov/trak metadata'
    };
  }

  /**
   * Check track codec compatibility for MP4 container muxing.
   */
  static validateCodecCompatibility(videoCodecs = '', audioCodecs = '', container = 'mp4') {
    const vStr = String(videoCodecs || '').toLowerCase();
    const aStr = String(audioCodecs || '').toLowerCase();
    const warnings = [];
    let compatible = true;

    const parseTokens = (s) => s.split(',').map(t => t.trim()).filter(Boolean);
    const vTokens = parseTokens(vStr);
    const aTokens = parseTokens(aStr);

    const videoCodec = vTokens.find(t => /^(avc|h264|hev|hvc|h265|vp0?9|vp8|av01|mp4v)/.test(t)) || vTokens[0] || null;
    const audioCodec = aTokens.find(t => /^(mp4a|aac|ec-3|ac-3|opus|vorbis|mp3|flac)/.test(t)) || aTokens[0] || null;

    if (container === 'mp4') {
      if (videoCodec && /^(vp0?8|vp0?9)/.test(videoCodec)) {
        compatible = false;
        warnings.push(`Video codec "${videoCodec}" is typically WebM and incompatible with standard MP4 browser muxing.`);
      }
      if (audioCodec && /^(opus|vorbis)/.test(audioCodec)) {
        compatible = false;
        warnings.push(`Audio codec "${audioCodec}" is incompatible with browser MP4 muxing (AAC/MP4A required).`);
      }
      if (audioCodec && /^(ec-3|ac-3)/.test(audioCodec)) {
        warnings.push(`Audio codec "${audioCodec}" (Dolby Digital) may have limited playback support in some browser players.`);
      }
    }

    return {
      compatible,
      videoCodec,
      audioCodec,
      warnings,
      error: compatible ? null : warnings.join(' ')
    };
  }
}
