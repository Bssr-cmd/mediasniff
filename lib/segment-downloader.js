/**
 * Concurrent Segment Downloader
 * Downloads media segments with parallelism, retries, and progress reporting.
 */

export class SegmentDownloader {
  constructor(options = {}) {
    this.concurrency = options.concurrency || 8;
    this.maxRetries = options.maxRetries || 3;
    this.retryDelay = options.retryDelay || 1000;
    this.abortController = new AbortController();
    this.onProgress = options.onProgress || (() => { });
    this.bytesDownloaded = 0;
    this.startTime = 0;
    this.referer = options.referer || null;
    this.keyCache = new Map(); // keyUri -> Promise<CryptoKey>
  }

  /**
   * Fetch and import a raw 16-byte AES-128 key for HLS segment decryption (cached per key URI).
   * @param {string} keyUri
   * @returns {Promise<CryptoKey>}
   */
  async _getAesKey(keyUri) {
    if (!keyUri) {
      throw new Error('HLS AES-128 segment is missing key URI');
    }
    if (this.keyCache.has(keyUri)) {
      return await this.keyCache.get(keyUri);
    }

    const promise = (async () => {
      let keyBuffer;
      if (keyUri.startsWith('data:')) {
        const commaIdx = keyUri.indexOf(',');
        const header = commaIdx !== -1 ? keyUri.slice(0, commaIdx) : '';
        const body = commaIdx !== -1 ? keyUri.slice(commaIdx + 1) : keyUri;
        if (header.includes(';base64')) {
          const bin = atob(body);
          const bytes = new Uint8Array(bin.length);
          for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
          keyBuffer = bytes.buffer;
        } else {
          const decoded = decodeURIComponent(body);
          const bytes = new Uint8Array(decoded.length);
          for (let i = 0; i < decoded.length; i++) bytes[i] = decoded.charCodeAt(i) & 0xff;
          keyBuffer = bytes.buffer;
        }
      } else {
        keyBuffer = await this.fetchWithRetry(keyUri, null);
      }

      if (!keyBuffer || keyBuffer.byteLength !== 16) {
        throw new Error(`Invalid HLS AES-128 key length (${keyBuffer?.byteLength || 0} bytes, expected 16)`);
      }

      return await crypto.subtle.importKey(
        'raw',
        keyBuffer,
        { name: 'AES-CBC' },
        false,
        ['decrypt']
      );
    })().catch((err) => {
      this.keyCache.delete(keyUri);
      throw err;
    });

    this.keyCache.set(keyUri, promise);
    return await promise;
  }

  /**
   * Build the 16-byte AES-CBC initialization vector from #EXT-X-KEY IV or media sequence number (RFC 8216).
   * @param {string|null} ivHex
   * @param {number} sequence
   * @returns {Uint8Array}
   */
  _buildAesIv(ivHex, sequence) {
    const iv = new Uint8Array(16);
    if (ivHex && typeof ivHex === 'string') {
      const clean = ivHex.replace(/^0x/i, '').trim().padStart(32, '0').slice(-32);
      for (let i = 0; i < 16; i++) {
        iv[i] = parseInt(clean.slice(i * 2, i * 2 + 2), 16) || 0;
      }
      return iv;
    }
    const seq = BigInt(Number.isFinite(sequence) && sequence >= 0 ? Math.floor(sequence) : 0);
    new DataView(iv.buffer).setBigUint64(8, seq, false);
    return iv;
  }

  /**
   * Decrypt a downloaded segment when HLS AES-128 encryption is active.
   * @param {ArrayBuffer} buf
   * @param {object|null} encryption
   * @param {number} sequence
   * @returns {Promise<ArrayBuffer>}
   */
  async _maybeDecryptSegment(buf, encryption, sequence) {
    if (!encryption || !encryption.method || encryption.method.toUpperCase() === 'NONE') {
      return buf;
    }
    const method = encryption.method.toUpperCase();
    if (method !== 'AES-128') {
      // SAMPLE-AES / DRM schemes cannot be decrypted via WebCrypto clear-key; return raw buffer for caller DRM handling.
      return buf;
    }
    const cryptoKey = await this._getAesKey(encryption.uri);
    const iv = this._buildAesIv(encryption.iv, sequence);
    try {
      return await crypto.subtle.decrypt({ name: 'AES-CBC', iv }, cryptoKey, buf);
    } catch (err) {
      throw new Error(`HLS AES-128 decryption failed at sequence ${sequence}: ${err.message}`);
    }
  }

  /**
   * Download all segments
   * @param {Array<{url: string}>} segments
   * @param {string|null} initUrl - Optional initialization segment URL
   * @returns {Promise<{init: ArrayBuffer|null, segments: ArrayBuffer[]}>}
   */
  async downloadAll(segments, initUrl = null, preloadedFirstSegment = null) {
    if (!segments || segments.length === 0) {
      return { init: null, segments: [] };
    }

    let init = null;
    if (initUrl) {
      const initActualUrl = typeof initUrl === 'object' ? initUrl.url : initUrl;
      const initByteRange = typeof initUrl === 'object' ? initUrl.byteRange : null;
      if (typeof initActualUrl === 'string' && initActualUrl.startsWith('data:')) {
        try {
          const commaIdx = initActualUrl.indexOf(',');
          const b64 = commaIdx !== -1 ? initActualUrl.slice(commaIdx + 1) : initActualUrl;
          const bin = atob(b64);
          const bytes = new Uint8Array(bin.length);
          for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
          init = bytes.buffer;
        } catch (_) {
          init = await this.fetchWithRetry(initActualUrl, initByteRange);
        }
      } else if (typeof initActualUrl === 'string' && !initActualUrl.startsWith('http://') && !initActualUrl.startsWith('https://') && !initActualUrl.startsWith('/') && initActualUrl.length > 50 && !initActualUrl.includes(' ')) {
        const isBase64 = /^[A-Za-z0-9+/]+={0,2}$/.test(initActualUrl) && initActualUrl.length % 4 === 0;
        if (isBase64) {
          try {
            const bin = atob(initActualUrl);
            const bytes = new Uint8Array(bin.length);
            for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
            init = bytes.buffer;
          } catch (_) {
            init = await this.fetchWithRetry(new URL(initActualUrl, this.referer || undefined).href, initByteRange);
          }
        } else {
          init = await this.fetchWithRetry(new URL(initActualUrl, this.referer || undefined).href, initByteRange);
        }
      } else {
        init = await this.fetchWithRetry(initActualUrl, initByteRange);
      }
    }

    const results = new Array(segments.length);
    let completed = 0;
    const total = segments.length;
    this.bytesDownloaded = 0;
    this.startTime = Date.now();

    let queue = [];
    if (preloadedFirstSegment && segments.length > 0) {
      const firstSeg = segments[0];
      const decryptedFirst = typeof firstSeg === 'object' && firstSeg?.encryption
        ? await this._maybeDecryptSegment(preloadedFirstSegment, firstSeg.encryption, firstSeg.sequence ?? 0)
        : preloadedFirstSegment;
      results[0] = decryptedFirst;
      completed = 1;
      this.bytesDownloaded += decryptedFirst.byteLength;
      queue = segments.slice(1).map((seg, idx) => ({ seg, idx: idx + 1 }));
    } else {
      queue = segments.map((seg, idx) => ({ seg, idx }));
    }
    let queueIdx = 0;

    const worker = async () => {
      while (queueIdx < queue.length) {
        const item = queue[queueIdx++];
        if (!item) break;
        try {
          const segUrl = typeof item.seg === 'string' ? item.seg : item.seg?.url;
          if (!segUrl) {
            throw new Error(`Invalid segment at index ${item.idx}: URL is missing`);
          }
          const byteRange = typeof item.seg === 'object' ? (item.seg.byteRange || item.seg.encryption?.byteRange) : null;
          const rawBuf = await this.fetchWithRetry(segUrl, byteRange);
          const encryption = typeof item.seg === 'object' ? item.seg.encryption : null;
          const sequence = typeof item.seg === 'object' && Number.isFinite(item.seg.sequence) ? item.seg.sequence : item.idx;
          const buf = await this._maybeDecryptSegment(rawBuf, encryption, sequence);
          results[item.idx] = buf;
          this.bytesDownloaded += buf.byteLength;
          completed++;
          const elapsed = (Date.now() - this.startTime) / 1000;
          const speed = elapsed > 0 ? this.bytesDownloaded / elapsed : 0;
          this.onProgress({
            completed,
            total,
            percent: total > 0 ? Math.round((completed / total) * 100) : 100,
            currentSegment: item.idx,
            bytesDownloaded: this.bytesDownloaded,
            speed,
            speedLabel: formatSpeed(speed)
          });
        } catch (err) {
          if (this.abortController.signal.aborted) throw new Error('Download aborted');
          throw err;
        }
      }
    };

    // Launch concurrent workers
    const workers = [];
    for (let i = 0; i < Math.min(this.concurrency, segments.length); i++) {
      workers.push(worker());
    }
    await Promise.all(workers);

    return { init, segments: results };
  }

  /**
   * Fetch a single URL with retry logic
   */
  async fetchWithRetry(url, byteRange = null, attempt = 0) {
    try {
      const headers = {};
      if (byteRange) {
        if (typeof byteRange === 'string') {
          let rangeStart, rangeEnd;
          if (byteRange.includes('@')) {
            const parts = byteRange.split('@');
            const length = parseInt(parts[0]);
            const offset = parts.length > 1 ? parseInt(parts[1]) : 0;
            rangeStart = offset;
            rangeEnd = offset + length - 1;
          } else if (byteRange.includes('-')) {
            const parts = byteRange.split('-');
            rangeStart = parseInt(parts[0]);
            rangeEnd = parseInt(parts[1]);
          }
          if (rangeStart !== undefined && rangeEnd !== undefined && !isNaN(rangeStart) && !isNaN(rangeEnd)) {
            headers['Range'] = `bytes=${rangeStart}-${rangeEnd}`;
          }
        } else if (byteRange.length !== undefined) {
          const offset = byteRange.offset || 0;
          headers['Range'] = `bytes=${offset}-${offset + byteRange.length - 1}`;
        }
      }
      let response = await fetch(url, {
        signal: this.abortController.signal,
        headers,
        credentials: 'include'
        // Note: Referer must be set via declarativeNetRequest (DNR) rules, not here.
      });
      if (response.status === 403) {
        // Retry once without cookies in case CDN rejects third-party credentials alongside Access-Control-Allow-Origin: *
        const retryOmit = await fetch(url, {
          signal: this.abortController.signal,
          headers,
          credentials: 'omit'
        }).catch(() => null);
        if (retryOmit && retryOmit.ok) {
          response = retryOmit;
        }
      }
      if (!response.ok) throw new Error(`HTTP ${response.status}`);
      const buf = await response.arrayBuffer();
      if (!buf || buf.byteLength === 0) {
        throw new Error('Empty segment response (0 bytes)');
      }
      const contentEncoding = response.headers?.get?.('content-encoding');
      const expectedLen = parseInt(response.headers?.get?.('content-length') || '0', 10);
      if (!contentEncoding && expectedLen > 0 && buf.byteLength !== expectedLen) {
        throw new Error(`Truncated segment response (${buf.byteLength}/${expectedLen} bytes)`);
      }
      return buf;
    } catch (err) {
      if (this.abortController.signal.aborted) throw err;
      if (attempt < this.maxRetries) {
        await new Promise(r => setTimeout(r, this.retryDelay * Math.pow(2, attempt)));
        return this.fetchWithRetry(url, byteRange, attempt + 1);
      }
      throw new Error(`Failed to download ${url} after ${this.maxRetries} retries: ${err.message}`);
    }
  }

  abort() {
    this.abortController.abort();
  }
}

function formatSpeed(bytesPerSec) {
  if (bytesPerSec >= 1048576) return `${(bytesPerSec / 1048576).toFixed(1)} MB/s`;
  if (bytesPerSec >= 1024) return `${(bytesPerSec / 1024).toFixed(0)} KB/s`;
  return `${Math.round(bytesPerSec)} B/s`;
}
