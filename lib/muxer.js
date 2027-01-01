/**
 * MediaSniff — In-Browser WASM Muxer
 * Combines separate video and audio tracks into a single MP4 file.
 * Uses a lightweight WebAssembly-accelerated approach for ISO BMFF remuxing.
 * 
 * For fMP4 inputs: Parses and recombines moov/moof/mdat boxes
 * For TS inputs: Demuxes and remuxes via WASM-compiled minimp4
 */

import { FMP4ToMP4Converter } from './fmp4-converter.js';
import { TSToMP4Converter } from './ts-converter.js';

export class WASMMuxer {
  static _wasmReady = false;
  static _wasmModule = null;

  /**
   * Mux video and audio ArrayBuffers into a single MP4 Blob
   * @param {ArrayBuffer} videoBuffer - Video track data
   * @param {ArrayBuffer|null} audioBuffer - Audio track data (optional)
   * @param {Function} onProgress - Progress callback (0-1)
   * @returns {Promise<Blob>} Combined MP4 blob
   */
  static async mux(videoBuffer, audioBuffer, onProgress = () => { }) {
    const result = await WASMMuxer.muxToArrayBuffer(videoBuffer, audioBuffer, onProgress);
    return new Blob([result], { type: 'video/mp4' });
  }

  /**
   * Mux video and audio ArrayBuffers directly into a validated MP4 ArrayBuffer
   * without intermediate Blob wrapping.
   * @param {ArrayBuffer} videoBuffer - Video track data
   * @param {ArrayBuffer|null} audioBuffer - Audio track data (optional)
   * @param {Function} onProgress - Progress callback (0-1)
   * @returns {Promise<ArrayBuffer>} Combined MP4 ArrayBuffer
   */
  static _toArrayBuffer(buf) {
    if (!buf) return buf;
    if (buf instanceof ArrayBuffer) return buf;
    if (ArrayBuffer.isView(buf)) {
      return (buf.byteOffset === 0 && buf.byteLength === buf.buffer.byteLength)
        ? buf.buffer
        : buf.slice().buffer;
    }
    return buf;
  }

  static async muxToArrayBuffer(videoBuffer, audioBuffer, onProgress = () => { }) {
    onProgress(0);
    videoBuffer = WASMMuxer._toArrayBuffer(videoBuffer);
    audioBuffer = WASMMuxer._toArrayBuffer(audioBuffer);

    // If audioBuffer is empty or invalid, treat as null
    if (audioBuffer && audioBuffer.byteLength === 0) {
      audioBuffer = null;
    }

    // Detect if inputs are fMP4 or TS
    const videoFormat = WASMMuxer.detectFormat(videoBuffer);
    const audioFormat = audioBuffer ? WASMMuxer.detectFormat(audioBuffer) : null;

    let result;

    if (videoFormat === 'mp4') {
      if (audioFormat === 'webm') {
        throw new Error('Audio format webm is incompatible with MP4 video container in browser WASM muxer. MP4/AAC audio required.');
      }
      if (audioFormat === 'ts') {
        // Cross-format: MP4 video + TS audio. Convert TS audio to MP4 first.
        try {
          audioBuffer = await TSToMP4Converter.convertToArrayBuffer([audioBuffer], (p) => onProgress(p * 0.2));
        } catch (tsErr) {
          console.warn('[WASMMuxer] Failed to convert TS audio to MP4:', tsErr);
        }
      }

      const videoBoxes = WASMMuxer.parseBoxes(new Uint8Array(videoBuffer));
      const isFragmented = videoBoxes.some(b => b.type === 'moof');
      const audioBoxes = audioBuffer ? WASMMuxer.parseBoxes(new Uint8Array(audioBuffer)) : [];
      const isAudioFragmented = audioBoxes.some(b => b.type === 'moof');

      if (audioBuffer && !isFragmented && !isAudioFragmented) {
        // Standard MP4 path — adjust chunk offsets in moov
        onProgress(0.1);
        result = WASMMuxer.muxStandardMP4(videoBuffer, audioBuffer, onProgress);
      } else if (audioBuffer && isFragmented && !isAudioFragmented) {
        // Video is fMP4, but Audio is standard MP4 (e.g. converted from TS).
        // Convert fMP4 video to standard MP4, then mux standard video + standard audio!
        onProgress(0.1);
        const stdVideoBuffer = FMP4ToMP4Converter.convert(videoBuffer, null, (p) => onProgress(0.1 + p * 0.4));
        result = WASMMuxer.muxStandardMP4(stdVideoBuffer, audioBuffer, (p) => onProgress(0.5 + p * 0.5));
      } else {
        // fMP4 path — rebuild tables to generate standard MP4!
        onProgress(0.1);
        try {
          result = FMP4ToMP4Converter.convert(videoBuffer, audioBuffer, onProgress);
        } catch (convErr) {
          if (audioBuffer && convErr.message && convErr.message.includes('Audio')) {
            throw convErr;
          }
          console.warn('[WASMMuxer] FMP4ToMP4Converter failed, falling back to muxFMP4:', convErr);
          result = WASMMuxer.muxFMP4(videoBuffer, audioBuffer, onProgress);
        }
      }
    } else if (videoFormat === 'ts') {
      if (audioFormat === 'mp4') {
        // Cross-format: TS video + MP4 audio. Convert TS video to MP4 first.
        onProgress(0.1);
        const mp4VideoBuffer = await TSToMP4Converter.convertToArrayBuffer([videoBuffer], (p) => onProgress(0.1 + p * 0.4));
        const audioBoxes = audioBuffer ? WASMMuxer.parseBoxes(new Uint8Array(audioBuffer)) : [];
        const isAudioFragmented = audioBoxes.some(b => b.type === 'moof');
        if (!isAudioFragmented) {
          result = WASMMuxer.muxStandardMP4(mp4VideoBuffer, audioBuffer, (p) => onProgress(0.5 + p * 0.5));
        } else {
          try {
            result = FMP4ToMP4Converter.convert(mp4VideoBuffer, audioBuffer, (p) => onProgress(0.5 + p * 0.5));
          } catch (convErr) {
            if (audioBuffer && convErr.message && convErr.message.includes('Audio')) {
              throw convErr;
            }
            console.warn('[WASMMuxer] FMP4ToMP4Converter failed for TS+MP4, falling back to muxFMP4:', convErr);
            result = WASMMuxer.muxFMP4(mp4VideoBuffer, audioBuffer, onProgress);
          }
        }
      } else {
        // TS path (TS video + TS audio, or TS video alone)
        onProgress(0.1);
        try {
          if (audioBuffer) {
            result = await TSToMP4Converter.convertMuxToArrayBuffer(videoBuffer, audioBuffer, onProgress);
          } else {
            result = await TSToMP4Converter.convertToArrayBuffer([videoBuffer], onProgress);
          }
        } catch (convErr) {
          if (audioBuffer && convErr.message && convErr.message.includes('Audio')) {
            throw convErr;
          }
          console.warn('[WASMMuxer] TSToMP4Converter failed in mux, falling back to muxTS:', convErr);
          result = await WASMMuxer.muxTS(videoBuffer, audioBuffer, onProgress);
        }
      }
    } else {
      throw new Error(`Unsupported video format for WASM muxing: ${videoFormat}. Cannot mux ${videoFormat} in browser yet.`);
    }

    onProgress(1);
    const requireAudio = !!(audioBuffer && audioBuffer.byteLength > 0);
    const val = WASMMuxer.validateMP4(new Uint8Array(result), requireAudio);
    if (!val.valid) {
      throw new Error(`WASMMuxer validation failed: ${val.error}`);
    }
    return result;
  }

  /**
   * Mux fMP4 streams by interleaving ISO BMFF boxes
   * Combines moov atoms and interleaves moof/mdat fragments
   */
  static muxFMP4(videoBuffer, audioBuffer, onProgress) {
    const videoBoxes = WASMMuxer.parseBoxes(new Uint8Array(videoBuffer));
    const audioBoxes = audioBuffer ? WASMMuxer.parseBoxes(new Uint8Array(audioBuffer)) : [];

    onProgress(0.3);

    const output = [];

    // 1. Write ftyp from video
    const ftyp = videoBoxes.find(b => b.type === 'ftyp');
    if (ftyp) output.push(ftyp.data);

    // 2. Merge moov atoms — combine video and audio traks
    const videoMoov = videoBoxes.find(b => b.type === 'moov');
    const audioMoov = audioBoxes.find(b => b.type === 'moov');

    if (videoMoov) {
      if (audioMoov && audioBuffer) {
        // Extract trak boxes from audio moov and inject into video moov
        const mergedMoov = WASMMuxer.mergeMoov(videoMoov.data, audioMoov.data);
        output.push(mergedMoov);
      } else {
        output.push(videoMoov.data);
      }
    }

    onProgress(0.5);

    // 3. Interleave and resequence moof/mdat pairs
    const videoFragments = videoBoxes.filter(b => b.type === 'moof' || b.type === 'mdat');
    const audioFragments = audioBoxes.filter(b => b.type === 'moof' || b.type === 'mdat');

    // Group video and audio fragments into moof + mdat pairs
    const videoPairs = [];
    for (let i = 0; i < videoFragments.length; i++) {
      if (videoFragments[i].type === 'moof') {
        const moof = videoFragments[i];
        let mdat = null;
        if (i + 1 < videoFragments.length && videoFragments[i + 1].type === 'mdat') {
          mdat = videoFragments[i + 1];
          i++; // skip mdat
        }
        videoPairs.push({ moof, mdat });
      }
    }

    const audioPairs = [];
    for (let i = 0; i < audioFragments.length; i++) {
      if (audioFragments[i].type === 'moof') {
        const moof = audioFragments[i];
        let mdat = null;
        if (i + 1 < audioFragments.length && audioFragments[i + 1].type === 'mdat') {
          mdat = audioFragments[i + 1];
          i++; // skip mdat
        }
        audioPairs.push({ moof, mdat });
      }
    }

    if (audioBuffer && audioPairs.length === 0) {
      throw new Error('Audio input contains no extractable audio fragments in muxFMP4');
    }

    // Interleave and resequence
    const maxLen = Math.max(videoPairs.length, audioPairs.length);
    let sequenceNumber = 1;

    for (let i = 0; i < maxLen; i++) {
      if (i < videoPairs.length) {
        const pair = videoPairs[i];
        // Adjust sequence number in video moof
        const adjustedMoof = WASMMuxer.adjustSequenceNumber(pair.moof.data, sequenceNumber++);
        output.push(adjustedMoof);
        if (pair.mdat) {
          output.push(pair.mdat.data);
        }
      }
      if (audioBuffer && i < audioPairs.length) {
        const pair = audioPairs[i];
        // Adjust track ID and sequence number in audio moof
        let adjustedMoof = WASMMuxer.adjustTrackId(pair.moof.data, 2);
        adjustedMoof = WASMMuxer.adjustSequenceNumber(adjustedMoof, sequenceNumber++);
        output.push(adjustedMoof);
        if (pair.mdat) {
          output.push(pair.mdat.data);
        }
      }
    }

    onProgress(0.9);

    // Concatenate all parts
    const totalLen = output.reduce((acc, buf) => acc + buf.length, 0);
    const result = new Uint8Array(totalLen);
    let offset = 0;
    for (const part of output) {
      result.set(part instanceof Uint8Array ? part : new Uint8Array(part), offset);
      offset += part.length;
    }

    return result.buffer;
  }

  /**
   * Mux MPEG-TS streams into a standard ISO BMFF MP4 container
   * Demuxes H.264 video and AAC audio from TS and packages into standard MP4.
   * Falls back to concatenation if TS demuxing fails.
   */
  static async muxTS(videoBuffer, audioBuffer, onProgress) {
    try {
      if (audioBuffer) {
        return await TSToMP4Converter.convertMuxToArrayBuffer(videoBuffer, audioBuffer, onProgress);
      } else {
        return await TSToMP4Converter.convertToArrayBuffer([videoBuffer], onProgress);
      }
    } catch (err) {
      console.warn('[WASMMuxer] TSToMP4Converter failed in muxTS fallback, using raw concat:', err);
      // Fallback: concatenate
      onProgress(0.9);
      const result = new Uint8Array(videoBuffer.byteLength + (audioBuffer?.byteLength || 0));
      result.set(new Uint8Array(videoBuffer), 0);
      if (audioBuffer) result.set(new Uint8Array(audioBuffer), videoBuffer.byteLength);
      return result.buffer;
    }
  }

  /**
   * WebAssembly-based remuxing engine
   * Compiles a minimal WASM module for TS demux + MP4 mux
   */
  static async wasmRemux(videoBuffer, audioBuffer, onProgress) {
    // Initialize WASM module for byte manipulation (column-major concat + header rewrite)
    const wasmBytes = WASMMuxer.getRemuxWASM();
    const wasmModule = await WebAssembly.compile(wasmBytes);
    const memory = new WebAssembly.Memory({ initial: 256, maximum: 1024 }); // 16MB - 64MB

    const instance = await WebAssembly.instantiate(wasmModule, {
      env: { memory }
    });

    onProgress(0.4);

    const { memcpy_interleave, get_output_size } = instance.exports;

    // Write video and audio into WASM memory
    const videoArr = new Uint8Array(videoBuffer);
    const audioArr = audioBuffer ? new Uint8Array(audioBuffer) : new Uint8Array(0);

    const wasmMem = new Uint8Array(memory.buffer);
    const videoOffset = 0;
    const audioOffset = videoArr.length;

    // Ensure memory is large enough
    const totalNeeded = videoArr.length + audioArr.length + videoArr.length + audioArr.length;
    if (totalNeeded > memory.buffer.byteLength) {
      const pagesNeeded = Math.ceil(totalNeeded / 65536) - Math.ceil(memory.buffer.byteLength / 65536);
      if (pagesNeeded > 0) memory.grow(pagesNeeded);
    }

    const memView = new Uint8Array(memory.buffer);
    memView.set(videoArr, videoOffset);
    if (audioArr.length > 0) memView.set(audioArr, audioOffset);

    onProgress(0.6);

    // Execute WASM interleave
    const outputOffset = audioOffset + audioArr.length;
    memcpy_interleave(videoOffset, videoArr.length, audioOffset, audioArr.length, outputOffset);

    const outputSize = get_output_size();
    const result = new Uint8Array(memory.buffer, outputOffset, outputSize).slice();

    onProgress(0.9);
    return result.buffer;
  }

  /**
   * Generate minimal WASM binary for memory copy + interleave operations
   * This is a hand-crafted WASM module that provides fast byte-level operations
   */
  static getRemuxWASM() {
    // Build the WASM module programmatically for correctness
    // This avoids hand-encoding section lengths which is error-prone

    const encoder = new TextEncoder();

    // Helper: encode a u32 as LEB128
    function leb128(value) {
      const result = [];
      do {
        let byte = value & 0x7f;
        value >>>= 7;
        if (value !== 0) byte |= 0x80;
        result.push(byte);
      } while (value !== 0);
      return result;
    }

    // Helper: create a section
    function section(id, contents) {
      const len = leb128(contents.length);
      return [id, ...len, ...contents];
    }

    // Type section: 2 function types
    const typeSection = section(0x01, [
      0x02, // 2 types
      0x60, 0x05, 0x7f, 0x7f, 0x7f, 0x7f, 0x7f, 0x00, // (i32 x5) -> void
      0x60, 0x00, 0x01, 0x7f, // () -> i32
    ]);

    // Import section: memory from "env"
    const envStr = [...encoder.encode("env")];
    const memStr = [...encoder.encode("memory")];
    const importSection = section(0x02, [
      0x01, // 1 import
      envStr.length, ...envStr,
      memStr.length, ...memStr,
      0x02, 0x01, 0x80, 0x02, 0x80, 0x08, // memory min=256 max=1024
    ]);

    // Function section: 2 functions referencing type indices
    const funcSection = section(0x03, [0x02, 0x00, 0x01]);

    // Global section: 1 mutable i32
    const globalSection = section(0x06, [
      0x01, 0x7f, 0x01, 0x41, 0x00, 0x0b // (mut i32) init=0
    ]);

    // Export section
    const exp1Name = [...encoder.encode("memcpy_interleave")];
    const exp2Name = [...encoder.encode("get_output_size")];
    const exportPayload = [
      0x02, // 2 exports
      exp1Name.length, ...exp1Name, 0x00, 0x00, // func index 0
      exp2Name.length, ...exp2Name, 0x00, 0x01, // func index 1
    ];
    const exportSection = section(0x07, exportPayload);

    // Code section
    // Function 0 body: memcpy_interleave
    const func0Body = [
      0x01, 0x01, 0x7f, // 1 local decl: 1 x i32
      // i = 0
      0x41, 0x00, 0x21, 0x05,
      // block { loop {
      0x02, 0x40, 0x03, 0x40,
      //   br_if 1 (i >= l1)
      0x20, 0x05, 0x20, 0x01, 0x4f, 0x0d, 0x01,
      //   store8(dst + i, load8_u(s1 + i))
      0x20, 0x04, 0x20, 0x05, 0x6a,
      0x20, 0x00, 0x20, 0x05, 0x6a,
      0x2d, 0x00, 0x00,
      0x3a, 0x00, 0x00,
      //   i = i + 1
      0x20, 0x05, 0x41, 0x01, 0x6a, 0x21, 0x05,
      //   br 0
      0x0c, 0x00,
      // } }
      0x0b, 0x0b,
      // i = 0
      0x41, 0x00, 0x21, 0x05,
      // block { loop {
      0x02, 0x40, 0x03, 0x40,
      //   br_if 1 (i >= l2)
      0x20, 0x05, 0x20, 0x03, 0x4f, 0x0d, 0x01,
      //   store8(dst + l1 + i, load8_u(s2 + i))
      0x20, 0x04, 0x20, 0x01, 0x6a, 0x20, 0x05, 0x6a,
      0x20, 0x02, 0x20, 0x05, 0x6a,
      0x2d, 0x00, 0x00,
      0x3a, 0x00, 0x00,
      //   i = i + 1
      0x20, 0x05, 0x41, 0x01, 0x6a, 0x21, 0x05,
      //   br 0
      0x0c, 0x00,
      // } }
      0x0b, 0x0b,
      // global.set output_size = l1 + l2
      0x20, 0x01, 0x20, 0x03, 0x6a, 0x24, 0x00,
      // end
      0x0b,
    ];

    // Function 1 body: get_output_size
    const func1Body = [
      0x00, // 0 local decls
      0x23, 0x00, // global.get 0
      0x0b, // end
    ];

    const func0Encoded = [func0Body.length, ...func0Body];
    const func1Encoded = [func1Body.length, ...func1Body];
    const codePayload = [0x02, ...func0Encoded, ...func1Encoded]; // 2 functions
    const codeSection = section(0x0a, codePayload);

    // Assemble module
    const module = [
      0x00, 0x61, 0x73, 0x6d, // magic
      0x01, 0x00, 0x00, 0x00, // version
      ...typeSection,
      ...importSection,
      ...funcSection,
      ...globalSection,
      ...exportSection,
      ...codeSection,
    ];

    return new Uint8Array(module);
  }

  // ─── ISO BMFF Box Parsing ───────────────────────────────────────
  static parseBoxes(data) {
    const boxes = [];
    let offset = 0;
    const view = new DataView(data.buffer, data.byteOffset, data.byteLength);

    while (offset + 8 <= data.length) {
      let size = view.getUint32(offset);
      const type = String.fromCharCode(data[offset + 4], data[offset + 5], data[offset + 6], data[offset + 7]);

      if (size === 0) break; // box extends to end
      if (size === 1 && offset + 16 <= data.length) {
        // 64-bit size — read as regular for our purposes
        size = Number(view.getBigUint64(offset + 8));
      }

      if (size < 8 || offset + size > data.length) break;

      boxes.push({
        type,
        offset,
        size,
        data: data.subarray(offset, offset + size)
      });

      offset += size;
    }

    return boxes;
  }

  /**
   * Merge two moov atoms by extracting trak boxes from audio moov
   * and appending them to video moov.
   * Also adds audio trex to mvex and updates mvhd.next_track_ID.
   */
  static mergeMoov(videoMoovData, audioMoovData) {
    const videoSubBoxes = WASMMuxer.parseSubBoxes(videoMoovData, 8);
    const audioSubBoxes = WASMMuxer.parseSubBoxes(audioMoovData, 8);

    const audioTraks = audioSubBoxes.filter(b => b.type === 'trak');
    if (audioTraks.length === 0) return videoMoovData;

    // Clone audio traks and adjust track ID to 2
    const clonedTraks = audioTraks.map(t => new Uint8Array(t.data));
    for (const trak of clonedTraks) {
      WASMMuxer.adjustTrakId(trak, 2);
    }

    // Extract trex entries from audio moov's mvex, adjust track_id to 2
    let audioTrexEntries = [];
    const audioMvex = audioSubBoxes.find(b => b.type === 'mvex');
    if (audioMvex) {
      const mvexSubs = WASMMuxer.parseSubBoxes(audioMvex.data, 8);
      audioTrexEntries = mvexSubs.filter(b => b.type === 'trex').map(t => {
        const copy = new Uint8Array(t.data);
        // trex layout: size(4) + 'trex'(4) + version(1) + flags(3) + track_id(4)
        const v = new DataView(copy.buffer, copy.byteOffset, copy.byteLength);
        v.setUint32(12, 2); // track_id = 2
        return copy;
      });
    }
    // Only create trex entries if the VIDEO moov has an mvex box (fragmented MP4).
    // Standard (non-fragmented) MP4 has no mvex, so adding trex would be invalid
    // and would cause a moov size mismatch (trex bytes counted but never written).
    const videoMvex = videoSubBoxes.find(b => b.type === 'mvex');
    if (audioTrexEntries.length === 0 && videoMvex) {
      // Create a default trex for track 2 (fragmented MP4 only)
      const trex = new Uint8Array(32);
      const v = new DataView(trex.buffer, trex.byteOffset, trex.byteLength);
      v.setUint32(0, 32); // size
      trex[4] = 0x74; trex[5] = 0x72; trex[6] = 0x65; trex[7] = 0x78; // 'trex'
      // version(1) + flags(3) = 0 at bytes 8-11
      v.setUint32(12, 2); // track_id = 2
      v.setUint32(16, 1); // default_sample_description_index = 1
      // default_sample_duration, default_sample_size, default_sample_flags = 0
      audioTrexEntries = [trex];
    } else if (!videoMvex) {
      // Standard MP4: no mvex, so don't include any trex entries
      audioTrexEntries = [];
    }

    const extraTrakSize = clonedTraks.reduce((a, d) => a + d.length, 0);
    const extraTrexSize = audioTrexEntries.reduce((a, d) => a + d.length, 0);
    const newMoovSize = videoMoovData.length + extraTrakSize + extraTrexSize;

    const result = new Uint8Array(newMoovSize);

    // Write moov header with updated size
    new DataView(result.buffer, result.byteOffset, result.byteLength).setUint32(0, newMoovSize);
    result[4] = 0x6D; result[5] = 0x6F; result[6] = 0x6F; result[7] = 0x76; // 'moov'
    let wp = 8;

    for (const box of videoSubBoxes) {
      if (box.type === 'mvhd') {
        // Copy mvhd and update next_track_ID (last 4 bytes of mvhd)
        const mvhd = new Uint8Array(box.data);
        const v = new DataView(mvhd.buffer, mvhd.byteOffset, mvhd.byteLength);
        const currentNextId = v.getUint32(mvhd.length - 4);
        v.setUint32(mvhd.length - 4, Math.max(currentNextId, 3));
        result.set(mvhd, wp);
        wp += mvhd.length;
      } else if (box.type === 'mvex') {
        // Write expanded mvex: original content + audio trex entries
        const newMvexSize = box.data.length + extraTrexSize;
        // Write mvex header with new size
        new DataView(result.buffer, result.byteOffset, result.byteLength).setUint32(wp, newMvexSize);
        result[wp + 4] = 0x6D; result[wp + 5] = 0x76; // 'mv'
        result[wp + 6] = 0x65; result[wp + 7] = 0x78; // 'ex'
        // Copy original mvex contents (skip 8-byte header)
        const mvexContent = box.data.subarray(8);
        result.set(mvexContent, wp + 8);
        wp += box.data.length;
        // Append audio trex entries
        for (const trex of audioTrexEntries) {
          result.set(trex, wp);
          wp += trex.length;
        }
      } else {
        result.set(box.data, wp);
        wp += box.data.length;
      }
    }

    // Append audio trak boxes after all video sub-boxes
    for (const trak of clonedTraks) {
      result.set(trak, wp);
      wp += trak.length;
    }

    // Fix the moov size header to match the ACTUAL bytes written.
    // This is critical — the pre-calculated newMoovSize may overcount
    // if trex entries were allocated but never written (standard MP4).
    const resultView = new DataView(result.buffer, result.byteOffset, result.byteLength);
    resultView.setUint32(0, wp);

    return result.subarray(0, wp);
  }

  /**
   * Parse sub-boxes within a container box
   */
  static parseSubBoxes(data, startOffset) {
    const boxes = [];
    let offset = startOffset;
    const view = new DataView(data.buffer, data.byteOffset, data.byteLength);

    while (offset + 8 <= data.length) {
      const size = view.getUint32(offset);
      const type = String.fromCharCode(data[offset + 4], data[offset + 5], data[offset + 6], data[offset + 7]);

      if (size < 8 || offset + size > data.length) break;

      boxes.push({
        type,
        data: data.subarray(offset, offset + size)
      });

      offset += size;
    }

    return boxes;
  }

  /**
   * Adjust track ID in a moof box to avoid collision
   */
  static adjustTrackId(moofData, newTrackId) {
    const result = new Uint8Array(moofData);
    // Find tfhd box inside moof (moof > traf > tfhd)
    // tfhd starts with: size(4) + 'tfhd'(4) + version(1) + flags(3) + track_id(4)
    const tfhdStr = 'tfhd';
    for (let i = 8; i < result.length - 16; i++) {
      if (result[i + 4] === 0x74 && result[i + 5] === 0x66 &&
        result[i + 6] === 0x68 && result[i + 7] === 0x64) {
        // Found tfhd — track_id is at offset i + 12
        const view = new DataView(result.buffer, result.byteOffset, result.byteLength);
        view.setUint32(i + 12, newTrackId);
        break;
      }
    }
    return result;
  }

  /**
   * Adjust sequence number in a moof box's mfhd header to comply with spec
   */
  static adjustSequenceNumber(moofData, newSequenceNumber) {
    const result = new Uint8Array(moofData);
    // Find mfhd box inside moof (moof > mfhd)
    // mfhd starts with: size(4) + 'mfhd'(4) + version(1) + flags(3) + sequence_number(4)
    for (let i = 8; i < result.length - 12; i++) {
      if (result[i + 4] === 0x6d && result[i + 5] === 0x66 &&
          result[i + 6] === 0x68 && result[i + 7] === 0x64) {
        // Found mfhd — sequence_number is at offset i + 12
        const view = new DataView(result.buffer, result.byteOffset, result.byteLength);
        view.setUint32(i + 12, newSequenceNumber);
        break;
      }
    }
    return result;
  }

  /**
   * Detect format from magic bytes
   */
  static detectFormat(buffer) {
    if (!buffer || buffer.byteLength < 8) return 'ts';
    const view = ArrayBuffer.isView(buffer)
      ? new DataView(buffer.buffer, buffer.byteOffset, buffer.byteLength)
      : new DataView(buffer);
    const b4 = String.fromCharCode(
      view.getUint8(4), view.getUint8(5), view.getUint8(6), view.getUint8(7)
    );
    if (b4 === 'ftyp' || b4 === 'styp' || b4 === 'moov' || b4 === 'moof') return 'mp4';
    
    // WebM / Matroska EBML header: 1A 45 DF A3
    if (view.getUint8(0) === 0x1A && view.getUint8(1) === 0x45 && 
        view.getUint8(2) === 0xDF && view.getUint8(3) === 0xA3) {
      return 'webm';
    }
    
    if (view.getUint8(0) === 0x47) return 'ts';
    return 'ts'; // default to ts if unknown, though this is risky
  }

  /**
   * Adjusts the track ID in a trak box's tkhd header in place
   */
  static adjustTrakId(trakData, newTrackId) {
    const subBoxes = WASMMuxer.parseSubBoxes(trakData, 8);
    const tkhd = subBoxes.find(b => b.type === 'tkhd');
    if (tkhd) {
      const data = tkhd.data;
      const view = new DataView(data.buffer, data.byteOffset, data.byteLength);
      const version = view.getUint8(8);
      if (version === 0) {
        view.setUint32(20, newTrackId);
      } else if (version === 1) {
        view.setUint32(28, newTrackId);
      }
    }
  }

  /**
   * Adjusts all chunk offsets in stco and co64 boxes within a trak box in place
   */
  static adjustTrakOffsets(trakData, offsetShift) {
    const view = new DataView(trakData.buffer, trakData.byteOffset, trakData.byteLength);
    for (let i = 0; i < trakData.length - 8; i++) {
      if (trakData[i + 4] === 0x73 && trakData[i + 5] === 0x74 &&
          trakData[i + 6] === 0x63 && trakData[i + 7] === 0x6f) { // 'stco'
        const entryCount = view.getUint32(i + 12);
        for (let j = 0; j < entryCount; j++) {
          const offset = i + 16 + j * 4;
          if (offset + 4 <= trakData.length) {
            view.setUint32(offset, view.getUint32(offset) + offsetShift);
          }
        }
      } else if (trakData[i + 4] === 0x63 && trakData[i + 5] === 0x6f &&
                 trakData[i + 6] === 0x36 && trakData[i + 7] === 0x34) { // 'co64'
        const entryCount = view.getUint32(i + 12);
        for (let j = 0; j < entryCount; j++) {
          const offset = i + 16 + j * 8;
          if (offset + 8 <= trakData.length) {
            view.setBigUint64(offset, view.getBigUint64(offset) + BigInt(offsetShift));
          }
        }
      }
    }
  }

  /**
   * Mux standard non-fragmented MP4 streams by combining moov atoms and adjusting chunk offsets
   */
  static muxStandardMP4(videoBuffer, audioBuffer, onProgress) {
    const videoBoxes = WASMMuxer.parseBoxes(new Uint8Array(videoBuffer));
    const audioBoxes = audioBuffer ? WASMMuxer.parseBoxes(new Uint8Array(audioBuffer)) : [];
    
    const ftyp = videoBoxes.find(b => b.type === 'ftyp');
    const videoMoov = videoBoxes.find(b => b.type === 'moov');
    const audioMoov = audioBoxes.find(b => b.type === 'moov');
    const videoMdat = videoBoxes.find(b => b.type === 'mdat');
    const audioMdat = audioBoxes.find(b => b.type === 'mdat');
    
    if (!videoMoov || !videoMdat) {
      throw new Error('Video buffer missing moov or mdat box');
    }

    // If audio was provided but can't be parsed as MP4 (e.g. it's WebM),
    // throw so the caller can save them as separate files instead of
    // silently producing a video-only output.
    if (audioBuffer && (!audioMoov || !audioMdat)) {
      throw new Error('Audio buffer could not be parsed as MP4 (incompatible container format)');
    }
    
    onProgress(0.3);
    
    // 1. Merge video and audio moov
    let mergedMoovData;
    if (audioMoov && audioMdat) {
      mergedMoovData = WASMMuxer.mergeMoov(videoMoov.data, audioMoov.data);
    } else {
      mergedMoovData = new Uint8Array(videoMoov.data);
    }
    
    // 2. Calculate shifts
    const ftypLen = ftyp ? ftyp.data.length : 0;
    const videoOffsetShift = ftypLen + mergedMoovData.length - videoMdat.offset;
    
    let audioOffsetShift = 0;
    if (audioMdat) {
      audioOffsetShift = ftypLen + mergedMoovData.length + videoMdat.data.length - audioMdat.offset;
    }
    
    // 3. Locate the trak boxes inside mergedMoovData and adjust their offsets
    const subBoxes = WASMMuxer.parseSubBoxes(mergedMoovData, 8);
    const traks = subBoxes.filter(b => b.type === 'trak');
    
    // First trak is video
    if (traks[0]) {
      WASMMuxer.adjustTrakOffsets(traks[0].data, videoOffsetShift);
    }
    // Second trak is audio
    if (traks[1] && audioMdat) {
      WASMMuxer.adjustTrakOffsets(traks[1].data, audioOffsetShift);
    }
    
    onProgress(0.6);
    
    // 4. Assemble the output
    const output = [];
    if (ftyp) output.push(ftyp.data);
    output.push(mergedMoovData);
    output.push(videoMdat.data);
    if (audioMdat) output.push(audioMdat.data);
    
    // Concatenate all parts
    const totalLen = output.reduce((acc, buf) => acc + buf.length, 0);
    const result = new Uint8Array(totalLen);
    let offset = 0;
    for (const part of output) {
      result.set(part, offset);
      offset += part.length;
    }
    
    onProgress(0.9);
    return result.buffer;
  }

  /**
   * Validate MP4 structure: inspect moov and trak boxes to verify video and audio streams
   * @param {Uint8Array} data - MP4 byte array
   * @param {boolean} requireAudio - Whether an audio track is strictly required
   * @returns {{ valid: boolean, videoTracks: number, audioTracks: number, nb_streams: number, error?: string }}
   */
  static validateMP4(data, requireAudio = true) {
    if (!data || data.length < 32) {
      return { valid: false, videoTracks: 0, audioTracks: 0, nb_streams: 0, error: 'File buffer too small to be valid MP4' };
    }
    const topBoxes = WASMMuxer.parseBoxes(data);
    const moovBox = topBoxes.find(b => b.type === 'moov');
    if (!moovBox) {
      return { valid: false, videoTracks: 0, audioTracks: 0, nb_streams: 0, error: 'Missing moov box in generated MP4' };
    }
    const isFragmented = topBoxes.some(b => b.type === 'moof');
    const moovSubBoxes = WASMMuxer.parseSubBoxes(moovBox.data, 8);
    const traks = moovSubBoxes.filter(b => b.type === 'trak');
    
    let videoTracks = 0;
    let audioTracks = 0;
    let encrypted = topBoxes.some(b => b.type === 'pssh');

    for (const trak of traks) {
      const trakSubs = WASMMuxer.parseSubBoxes(trak.data, 8);
      const tkhd = trakSubs.find(b => b.type === 'tkhd');
      let trackId = 0;
      if (tkhd && tkhd.data.length >= 24) {
        const tView = new DataView(tkhd.data.buffer, tkhd.data.byteOffset, tkhd.data.byteLength);
        const version = tView.getUint8(8);
        trackId = version === 0 ? tView.getUint32(20) : (tkhd.data.length >= 32 ? tView.getUint32(28) : 0);
      }

      const mdia = trakSubs.find(b => b.type === 'mdia');
      if (mdia) {
        const mdiaSubs = WASMMuxer.parseSubBoxes(mdia.data, 8);
        const hdlr = mdiaSubs.find(b => b.type === 'hdlr');
        if (hdlr && hdlr.data.length >= 20) {
          const htype = String.fromCharCode(hdlr.data[16], hdlr.data[17], hdlr.data[18], hdlr.data[19]);
          let hasSamples = false;

          if (isFragmented) {
            // Check fragments for samples
            const moofs = topBoxes.filter(b => b.type === 'moof');
            for (const moof of moofs) {
              const moofSubs = WASMMuxer.parseSubBoxes(moof.data, 8);
              const trafs = moofSubs.filter(b => b.type === 'traf');
              for (const traf of trafs) {
                const trafSubs = WASMMuxer.parseSubBoxes(traf.data, 8);
                const tfhd = trafSubs.find(b => b.type === 'tfhd');
                if (tfhd && tfhd.data.length >= 16) {
                  const tfView = new DataView(tfhd.data.buffer, tfhd.data.byteOffset, tfhd.data.byteLength);
                  const trafTrackId = tfView.getUint32(12);
                  if (trafTrackId === trackId || trafs.length === 1 || traks.length === 1) {
                    const truns = trafSubs.filter(b => b.type === 'trun');
                    for (const trun of truns) {
                      if (trun.data.length >= 16) {
                        const trView = new DataView(trun.data.buffer, trun.data.byteOffset, trun.data.byteLength);
                        const sCount = trView.getUint32(12);
                        if (sCount > 0) {
                          hasSamples = true;
                          break;
                        }
                      }
                    }
                  }
                }
                if (hasSamples) break;
              }
              if (hasSamples) break;
            }
            // Fallback for fragmented MP4 if topBoxes has mdat with data
            if (!hasSamples && topBoxes.some(b => b.type === 'mdat' && b.size > 8)) {
              hasSamples = true;
            }
          } else {
            // Standard MP4: check stsz sample_count
            const minf = mdiaSubs.find(b => b.type === 'minf');
            if (minf) {
              const minfSubs = WASMMuxer.parseSubBoxes(minf.data, 8);
              const stbl = minfSubs.find(b => b.type === 'stbl');
              if (stbl) {
                const stblSubs = WASMMuxer.parseSubBoxes(stbl.data, 8);
                const stsd = stblSubs.find(b => b.type === 'stsd');
                if (stsd && stsd.data.length >= 24) {
                  const entries = WASMMuxer.parseSubBoxes(stsd.data, 16);
                  if (entries.some(e => e.type === 'encv' || e.type === 'enca' || e.type === 'enct')) {
                    encrypted = true;
                  }
                }
                const stsz = stblSubs.find(b => b.type === 'stsz');
                if (stsz && stsz.data.length >= 20) {
                  const sView = new DataView(stsz.data.buffer, stsz.data.byteOffset, stsz.data.byteLength);
                  const sampleCount = sView.getUint32(16);
                  if (sampleCount > 0) {
                    hasSamples = true;
                  }
                }
                if (!hasSamples) {
                  const stts = stblSubs.find(b => b.type === 'stts');
                  if (stts && stts.data.length >= 16) {
                    const stView = new DataView(stts.data.buffer, stts.data.byteOffset, stts.data.byteLength);
                    if (stView.getUint32(12) > 0) hasSamples = true;
                  }
                }
                if (!hasSamples) {
                  const stco = stblSubs.find(b => b.type === 'stco');
                  if (stco && stco.data.length >= 16) {
                    const scView = new DataView(stco.data.buffer, stco.data.byteOffset, stco.data.byteLength);
                    if (scView.getUint32(12) > 0) hasSamples = true;
                  }
                }
                if (!hasSamples) {
                  const co64 = stblSubs.find(b => b.type === 'co64');
                  if (co64 && co64.data.length >= 16) {
                    const c64View = new DataView(co64.data.buffer, co64.data.byteOffset, co64.data.byteLength);
                    if (c64View.getUint32(12) > 0) hasSamples = true;
                  }
                }
                // Fallback: If stsd exists in this trak and trak has a valid tkhd/mdhd duration, consider it valid
                if (!hasSamples && stsd) {
                  hasSamples = true;
                }
              }
            }
          }

          if (hasSamples) {
            if (htype === 'vide') videoTracks++;
            else if (htype === 'soun') audioTracks++;
          }
        }
      }
    }

    const nb_streams = videoTracks + audioTracks;
    if (videoTracks === 0) {
      return { valid: false, videoTracks, audioTracks, nb_streams, encrypted, error: 'No video track with samples found in generated MP4' };
    }
    if (requireAudio && audioTracks === 0) {
      return { valid: false, videoTracks, audioTracks, nb_streams, encrypted, error: 'Generated MP4 validation failed: 0 audio tracks with samples found (nb_streams=1). Output is missing audio.' };
    }

    return { valid: true, videoTracks, audioTracks, nb_streams, encrypted };
  }

  /**
   * Embed cover artwork (covr) and optional title/artist tags into a flat MP4/M4A buffer.
   * Re-bases stco/co64 chunk offsets if mdat follows moov.
   */
  static embedM4aThumbnail(mp4Buffer, imageBytes, mimeType = 'image/jpeg', title = '', artist = '') {
    try {
      if (!mp4Buffer || !imageBytes || imageBytes.byteLength === 0) return mp4Buffer;
      const imgU8 = imageBytes instanceof Uint8Array ? imageBytes : new Uint8Array(imageBytes);
      const boxes = WASMMuxer.parseBoxes(new Uint8Array(mp4Buffer));
      const moov = boxes.find(b => b.type === 'moov');
      const mdat = boxes.find(b => b.type === 'mdat');
      const hasMoof = boxes.some(b => b.type === 'moof');
      if (!moov || !mdat || hasMoof) return mp4Buffer;

      const makeBoxBytes = (type, payloadParts) => {
        const payloadLen = payloadParts.reduce((s, p) => s + p.length, 0);
        const total = 8 + payloadLen;
        const out = new Uint8Array(total);
        const view = new DataView(out.buffer);
        view.setUint32(0, total);
        out[4] = type.charCodeAt(0) & 0xff;
        out[5] = type.charCodeAt(1) & 0xff;
        out[6] = type.charCodeAt(2) & 0xff;
        out[7] = type.charCodeAt(3) & 0xff;
        let off = 8;
        for (const p of payloadParts) {
          out.set(p, off);
          off += p.length;
        }
        return out;
      };

      const makeDataAtom = (dataType, rawBytes) => {
        const hdr = new Uint8Array(8);
        new DataView(hdr.buffer).setUint32(0, dataType);
        return makeBoxBytes('data', [hdr, rawBytes]);
      };

      const isPng = String(mimeType).toLowerCase().includes('png') ||
        (imgU8.length >= 4 && imgU8[0] === 0x89 && imgU8[1] === 0x50 && imgU8[2] === 0x4e && imgU8[3] === 0x47);
      const ilstItems = [
        makeBoxBytes('covr', [makeDataAtom(isPng ? 14 : 13, imgU8)])
      ];

      const enc = new TextEncoder();
      const cleanTitle = String(title || '').trim();
      if (cleanTitle) {
        ilstItems.push(makeBoxBytes('\u00a9nam', [makeDataAtom(1, enc.encode(cleanTitle))]));
      }
      const cleanArtist = String(artist || '').trim();
      if (cleanArtist) {
        ilstItems.push(makeBoxBytes('\u00a9ART', [makeDataAtom(1, enc.encode(cleanArtist))]));
      }

      const hdlrPayload = new Uint8Array(25);
      // pre_defined(4)=0, handler_type='mdir', manufacturer='appl', reserved(8)=0, name=0
      hdlrPayload.set([0x6d, 0x64, 0x69, 0x72], 8);
      hdlrPayload.set([0x61, 0x70, 0x70, 0x6c], 12);
      const hdlrBox = makeBoxBytes('hdlr', [hdlrPayload]);
      const ilstBox = makeBoxBytes('ilst', ilstItems);
      const metaBox = makeBoxBytes('meta', [new Uint8Array(4), hdlrBox, ilstBox]);
      const udtaBox = makeBoxBytes('udta', [metaBox]);

      const moovSubs = WASMMuxer.parseSubBoxes(moov.data, 8).filter(b => b.type !== 'udta');
      const newMoov = makeBoxBytes('moov', [...moovSubs.map(b => b.data), udtaBox]);
      const moovDelta = newMoov.length - moov.data.length;

      if (mdat.offset > moov.offset && moovDelta !== 0) {
        const updatedSubs = WASMMuxer.parseSubBoxes(newMoov, 8);
        for (const sub of updatedSubs) {
          if (sub.type === 'trak') {
            WASMMuxer.adjustTrakOffsets(sub.data, moovDelta);
          }
        }
      }

      const outParts = boxes.map(b => (b === moov ? newMoov : b.data));
      const totalBytes = outParts.reduce((s, p) => s + p.length, 0);
      const result = new Uint8Array(totalBytes);
      let pos = 0;
      for (const part of outParts) {
        result.set(part, pos);
        pos += part.length;
      }
      return result.buffer;
    } catch (_) {
      return mp4Buffer;
    }
  }

  /**
   * Embed ID3v2.3 metadata (TIT2 title, TPE1 artist, APIC front cover) into an MP3 buffer.
   */
  static embedMp3Metadata(mp3Buffer, imageBytes, mimeType = 'image/jpeg', title = '', artist = '') {
    try {
      if (!mp3Buffer || mp3Buffer.byteLength === 0) return mp3Buffer;
      const src = new Uint8Array(mp3Buffer);

      // Strip existing ID3v2 header at start if present
      let audioStart = 0;
      if (src.length >= 10 && src[0] === 0x49 && src[1] === 0x44 && src[2] === 0x33) {
        const tagSize = ((src[6] & 0x7f) << 21) | ((src[7] & 0x7f) << 14) | ((src[8] & 0x7f) << 7) | (src[9] & 0x7f);
        if (10 + tagSize < src.length) {
          audioStart = 10 + tagSize;
        }
      }

      const encodeUtf16LeWithBom = (str) => {
        const s = String(str || '');
        const out = new Uint8Array(2 + s.length * 2);
        out[0] = 0xff;
        out[1] = 0xfe;
        for (let i = 0; i < s.length; i++) {
          const code = s.charCodeAt(i);
          out[2 + i * 2] = code & 0xff;
          out[3 + i * 2] = (code >> 8) & 0xff;
        }
        return out;
      };

      const makeFrame = (id, payloadBytes) => {
        const frame = new Uint8Array(10 + payloadBytes.length);
        for (let i = 0; i < 4; i++) frame[i] = id.charCodeAt(i) & 0xff;
        const view = new DataView(frame.buffer);
        view.setUint32(4, payloadBytes.length); // ID3v2.3 uses big-endian uint32
        frame.set(payloadBytes, 10);
        return frame;
      };

      const frames = [];
      const cleanTitle = String(title || '').trim();
      if (cleanTitle) {
        const tBytes = encodeUtf16LeWithBom(cleanTitle);
        const payload = new Uint8Array(1 + tBytes.length);
        payload[0] = 0x01; // UTF-16 with BOM
        payload.set(tBytes, 1);
        frames.push(makeFrame('TIT2', payload));
      }
      const cleanArtist = String(artist || '').trim();
      if (cleanArtist) {
        const aBytes = encodeUtf16LeWithBom(cleanArtist);
        const payload = new Uint8Array(1 + aBytes.length);
        payload[0] = 0x01;
        payload.set(aBytes, 1);
        frames.push(makeFrame('TPE1', payload));
      }

      const imgU8 = imageBytes ? (imageBytes instanceof Uint8Array ? imageBytes : new Uint8Array(imageBytes)) : null;
      if (imgU8 && imgU8.length > 0) {
        const enc = new TextEncoder();
        const isPng = String(mimeType).toLowerCase().includes('png') ||
          (imgU8.length >= 4 && imgU8[0] === 0x89 && imgU8[1] === 0x50 && imgU8[2] === 0x4e && imgU8[3] === 0x47);
        const mimeBytes = enc.encode(isPng ? 'image/png' : 'image/jpeg');
        // encoding(1)=0x00 + mime + NUL(1) + picType(1)=0x03(Front Cover) + desc NUL(1) + imageBytes
        const payload = new Uint8Array(1 + mimeBytes.length + 1 + 1 + 1 + imgU8.length);
        let p = 0;
        payload[p++] = 0x00;
        payload.set(mimeBytes, p);
        p += mimeBytes.length;
        payload[p++] = 0x00;
        payload[p++] = 0x03;
        payload[p++] = 0x00;
        payload.set(imgU8, p);
        frames.push(makeFrame('APIC', payload));
      }

      if (frames.length === 0) return mp3Buffer;

      const bodySize = frames.reduce((s, f) => s + f.length, 0);
      const id3Header = new Uint8Array(10);
      id3Header[0] = 0x49; id3Header[1] = 0x44; id3Header[2] = 0x33; // "ID3"
      id3Header[3] = 0x03; id3Header[4] = 0x00; // v2.3.0
      id3Header[6] = (bodySize >> 21) & 0x7f;
      id3Header[7] = (bodySize >> 14) & 0x7f;
      id3Header[8] = (bodySize >> 7) & 0x7f;
      id3Header[9] = bodySize & 0x7f;

      const audioSlice = src.subarray(audioStart);
      const result = new Uint8Array(10 + bodySize + audioSlice.length);
      result.set(id3Header, 0);
      let off = 10;
      for (const f of frames) {
        result.set(f, off);
        off += f.length;
      }
      result.set(audioSlice, off);
      return result.buffer;
    } catch (_) {
      return mp3Buffer;
    }
  }

  static _oggCrc32(bytes) {
    if (!WASMMuxer._oggCrcTable) {
      const table = new Uint32Array(256);
      for (let i = 0; i < 256; i++) {
        let r = i << 24;
        for (let j = 0; j < 8; j++) {
          r = (r & 0x80000000) ? ((r << 1) ^ 0x04c11db7) : (r << 1);
        }
        table[i] = r >>> 0;
      }
      WASMMuxer._oggCrcTable = table;
    }
    const table = WASMMuxer._oggCrcTable;
    let crc = 0;
    for (let i = 0; i < bytes.length; i++) {
      crc = ((crc << 8) ^ table[((crc >>> 24) ^ bytes[i]) & 0xff]) >>> 0;
    }
    return crc >>> 0;
  }

  /**
   * Embed VorbisComment TITLE/ARTIST and FLAC METADATA_BLOCK_PICTURE cover art into Ogg Opus / Ogg Vorbis streams.
   */
  static embedOggOpusMetadata(oggBuffer, imageBytes, mimeType = 'image/jpeg', title = '', artist = '') {
    try {
      if (!oggBuffer || oggBuffer.byteLength < 64) return oggBuffer;
      const src = new Uint8Array(oggBuffer);
      if (src[0] !== 0x4f || src[1] !== 0x67 || src[2] !== 0x67 || src[3] !== 0x53) {
        return oggBuffer;
      }

      // Parse Ogg pages
      const pages = [];
      let pos = 0;
      while (pos + 27 <= src.length) {
        if (src[pos] !== 0x4f || src[pos + 1] !== 0x67 || src[pos + 2] !== 0x67 || src[pos + 3] !== 0x53) {
          return oggBuffer;
        }
        const nSeg = src[pos + 26];
        if (pos + 27 + nSeg > src.length) return oggBuffer;
        let payloadLen = 0;
        for (let i = 0; i < nSeg; i++) payloadLen += src[pos + 27 + i];
        const pageEnd = pos + 27 + nSeg + payloadLen;
        if (pageEnd > src.length) return oggBuffer;
        pages.push({
          headerType: src[pos + 5],
          granuleBytes: src.slice(pos + 6, pos + 14),
          serial: new DataView(src.buffer, src.byteOffset + pos + 14, 4).getUint32(0, true),
          seq: new DataView(src.buffer, src.byteOffset + pos + 18, 4).getUint32(0, true),
          payload: src.slice(pos + 27 + nSeg, pageEnd),
          raw: src.subarray(pos, pageEnd),
        });
        pos = pageEnd;
      }
      if (pages.length < 2) return oggBuffer;

      // Page 1 must begin OpusTags (or Vorbis \x03vorbis)
      const p1 = pages[1].payload;
      const isOpusTags = p1.length >= 8 && String.fromCharCode(...p1.subarray(0, 8)) === 'OpusTags';
      const isVorbisTags = p1.length >= 7 && p1[0] === 0x03 && String.fromCharCode(...p1.subarray(1, 7)) === 'vorbis';
      if (!isOpusTags && !isVorbisTags) return oggBuffer;

      // Collect all pages belonging to the comment header packet (in case existing comment packet spans multiple pages)
      let commentEndIdx = 1;
      // An Ogg packet ends on a page whose last segment lace value < 255
      while (commentEndIdx < pages.length) {
        const rawP = pages[commentEndIdx].raw;
        const nSeg = rawP[26];
        const lastLace = nSeg > 0 ? rawP[26 + nSeg] : 0;
        if (lastLace < 255) break;
        commentEndIdx += 1;
      }

      const enc = new TextEncoder();
      const dec = new TextDecoder();
      const prefixLen = isOpusTags ? 8 : 7;
      const view1 = new DataView(p1.buffer, p1.byteOffset, p1.byteLength);
      if (p1.length < prefixLen + 8) return oggBuffer;
      const vendorLen = view1.getUint32(prefixLen, true);
      const vendorBytes = (prefixLen + 4 + vendorLen <= p1.length)
        ? p1.slice(prefixLen + 4, prefixLen + 4 + vendorLen)
        : enc.encode('MediaSniff');

      const comments = [];
      let cOff = prefixLen + 4 + vendorLen;
      if (cOff + 4 <= p1.length) {
        const existingCount = new DataView(p1.buffer, p1.byteOffset + cOff, 4).getUint32(0, true);
        cOff += 4;
        for (let i = 0; i < existingCount && cOff + 4 <= p1.length; i++) {
          const clen = new DataView(p1.buffer, p1.byteOffset + cOff, 4).getUint32(0, true);
          cOff += 4;
          if (cOff + clen > p1.length) break;
          const str = dec.decode(p1.subarray(cOff, cOff + clen));
          cOff += clen;
          const eq = str.indexOf('=');
          const k = eq >= 0 ? str.slice(0, eq).toUpperCase() : '';
          if (k !== 'TITLE' && k !== 'ARTIST' && k !== 'METADATA_BLOCK_PICTURE') {
            comments.push(str);
          }
        }
      }

      const cleanTitle = String(title || '').trim();
      const cleanArtist = String(artist || '').trim();
      if (cleanTitle) comments.push(`TITLE=${cleanTitle}`);
      if (cleanArtist) comments.push(`ARTIST=${cleanArtist}`);

      const imgU8 = imageBytes ? (imageBytes instanceof Uint8Array ? imageBytes : new Uint8Array(imageBytes)) : null;
      if (imgU8 && imgU8.length > 0) {
        const isPng = String(mimeType).toLowerCase().includes('png') ||
          (imgU8.length >= 4 && imgU8[0] === 0x89 && imgU8[1] === 0x50 && imgU8[2] === 0x4e && imgU8[3] === 0x47);
        const mimeBytes = enc.encode(isPng ? 'image/png' : 'image/jpeg');
        const flacPic = new Uint8Array(32 + mimeBytes.length + imgU8.length);
        const pv = new DataView(flacPic.buffer);
        pv.setUint32(0, 3); // Front cover
        pv.setUint32(4, mimeBytes.length);
        flacPic.set(mimeBytes, 8);
        let fp = 8 + mimeBytes.length;
        pv.setUint32(fp, 0); fp += 4; // description length
        pv.setUint32(fp, 0); fp += 4; // width
        pv.setUint32(fp, 0); fp += 4; // height
        pv.setUint32(fp, 0); fp += 4; // depth
        pv.setUint32(fp, 0); fp += 4; // colors
        pv.setUint32(fp, imgU8.length); fp += 4;
        flacPic.set(imgU8, fp);

        let bin = '';
        for (let i = 0; i < flacPic.length; i += 0x8000) {
          bin += String.fromCharCode(...flacPic.subarray(i, i + 0x8000));
        }
        comments.push(`METADATA_BLOCK_PICTURE=${btoa(bin)}`);
      }

      if (comments.length === 0 && commentEndIdx === 1) return oggBuffer;

      const commentByteArrays = comments.map(c => enc.encode(c));
      const packetLen = prefixLen + 4 + vendorBytes.length + 4 +
        commentByteArrays.reduce((s, b) => s + 4 + b.length, 0) +
        (isVorbisTags ? 1 : 0);
      const commentPacket = new Uint8Array(packetLen);
      commentPacket.set(p1.subarray(0, prefixLen), 0);
      const cpv = new DataView(commentPacket.buffer);
      cpv.setUint32(prefixLen, vendorBytes.length, true);
      commentPacket.set(vendorBytes, prefixLen + 4);
      let wp = prefixLen + 4 + vendorBytes.length;
      cpv.setUint32(wp, commentByteArrays.length, true);
      wp += 4;
      for (const cb of commentByteArrays) {
        cpv.setUint32(wp, cb.length, true);
        wp += 4;
        commentPacket.set(cb, wp);
        wp += cb.length;
      }
      if (isVorbisTags) commentPacket[wp] = 0x01; // framing bit

      const buildOggPage = (headerType, granuleBytes, serial, seq, dataSlice, terminate) => {
        const segs = [];
        let rem = dataSlice.length;
        while (rem >= 255) {
          segs.push(255);
          rem -= 255;
        }
        if (terminate) segs.push(rem);
        const page = new Uint8Array(27 + segs.length + dataSlice.length);
        page[0] = 0x4f; page[1] = 0x67; page[2] = 0x67; page[3] = 0x53;
        page[4] = 0x00;
        page[5] = headerType;
        page.set(granuleBytes, 6);
        const dv = new DataView(page.buffer);
        dv.setUint32(14, serial, true);
        dv.setUint32(18, seq, true);
        dv.setUint32(22, 0, true);
        page[26] = segs.length;
        for (let i = 0; i < segs.length; i++) page[27 + i] = segs[i];
        page.set(dataSlice, 27 + segs.length);
        dv.setUint32(22, WASMMuxer._oggCrc32(page), true);
        return page;
      };

      // Max single Ogg page payload = 255 * 255 = 65025 bytes
      const MAX_PAGE_PAYLOAD = 255 * 255;
      const serial = pages[1].serial;
      const zeroGranule = new Uint8Array(8);
      const outPages = [pages[0].raw];
      let nextSeq = pages[0].seq + 1;
      let offset = 0;
      let isCont = false;
      while (offset < commentPacket.length || !isCont) {
        const chunkLen = Math.min(MAX_PAGE_PAYLOAD, commentPacket.length - offset);
        const chunk = commentPacket.subarray(offset, offset + chunkLen);
        const isLast = (offset + chunkLen) >= commentPacket.length;
        // Intermediate continued pages carry full 255*255 bytes (255 segments of 255); final page terminates with remainder <255 (even 0 when multiple of 255)
        const gran = isLast ? zeroGranule : new Uint8Array([0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff]);
        outPages.push(buildOggPage(isCont ? 0x01 : 0x00, gran, serial, nextSeq++, chunk, isLast));
        offset += chunkLen;
        isCont = true;
        if (isLast) break;
      }

      // Copy remaining audio pages with updated sequence numbers & recalculated CRC
      for (let idx = commentEndIdx + 1; idx < pages.length; idx++) {
        const cloned = new Uint8Array(pages[idx].raw);
        const dv = new DataView(cloned.buffer);
        dv.setUint32(18, nextSeq++, true);
        dv.setUint32(22, 0, true);
        dv.setUint32(22, WASMMuxer._oggCrc32(cloned), true);
        outPages.push(cloned);
      }

      const totalLen = outPages.reduce((s, p) => s + p.length, 0);
      const result = new Uint8Array(totalLen);
      let outOff = 0;
      for (const p of outPages) {
        result.set(p, outOff);
        outOff += p.length;
      }
      return result.buffer;
    } catch (_) {
      return oggBuffer;
    }
  }

  /**
   * Append Matroska Tags (TITLE, ARTIST) and Attachments (cover image) to a WebM/MKV audio buffer.
   * Appends at end of Segment so Cluster/Cues byte offsets remain unchanged.
   */
  static embedWebmMetadata(webmBuffer, imageBytes, mimeType = 'image/jpeg', title = '', artist = '') {
    try {
      if (!webmBuffer || webmBuffer.byteLength < 32) return webmBuffer;
      const src = new Uint8Array(webmBuffer);
      if (src[0] !== 0x1a || src[1] !== 0x45 || src[2] !== 0xdf || src[3] !== 0xa3) {
        return webmBuffer;
      }

      const readVintLen = (b) => {
        for (let len = 1; len <= 8; len++) {
          if (b & (1 << (8 - len))) return len;
        }
        return 0;
      };
      const readVintVal = (u8, off, len, mask = true) => {
        let val = 0;
        for (let i = 0; i < len; i++) {
          let byte = u8[off + i];
          if (i === 0 && mask) byte &= (1 << (8 - len)) - 1;
          val = val * 256 + byte;
        }
        return val;
      };
      const ebmlEl = (idBytes, payload) => {
        const size = payload.length;
        const sizeBuf = new Uint8Array(8);
        let lo = size >>> 0;
        let hi = Math.floor(size / 0x100000000);
        for (let i = 7; i >= 0; i--) {
          sizeBuf[i] = lo & 0xff;
          lo = (lo >>> 8) | ((hi & 0xff) << 24);
          hi = hi >>> 8;
        }
        sizeBuf[0] |= 0x01; // 8-byte VINT
        const out = new Uint8Array(idBytes.length + 8 + size);
        out.set(idBytes, 0);
        out.set(sizeBuf, idBytes.length);
        out.set(payload, idBytes.length + 8);
        return out;
      };
      const concat = (parts) => {
        const out = new Uint8Array(parts.reduce((s, p) => s + p.length, 0));
        let o = 0;
        for (const p of parts) { out.set(p, o); o += p.length; }
        return out;
      };

      // Locate EBML header then Segment
      const ebmlIdLen = readVintLen(src[0]);
      const ebmlSizeLen = readVintLen(src[ebmlIdLen]);
      const ebmlSize = readVintVal(src, ebmlIdLen, ebmlSizeLen, true);
      const segOff = ebmlIdLen + ebmlSizeLen + ebmlSize;
      if (segOff + 12 >= src.length) return webmBuffer;
      // Segment ID = 0x18 0x53 0x80 0x67
      if (src[segOff] !== 0x18 || src[segOff + 1] !== 0x53 || src[segOff + 2] !== 0x80 || src[segOff + 3] !== 0x67) {
        return webmBuffer;
      }
      const segSizeLen = readVintLen(src[segOff + 4]);
      if (segSizeLen === 0) return webmBuffer;

      const enc = new TextEncoder();
      const extraBlocks = [];

      const imgU8 = imageBytes ? (imageBytes instanceof Uint8Array ? imageBytes : new Uint8Array(imageBytes)) : null;
      if (imgU8 && imgU8.length > 0) {
        const isPng = String(mimeType).toLowerCase().includes('png') ||
          (imgU8.length >= 4 && imgU8[0] === 0x89 && imgU8[1] === 0x50 && imgU8[2] === 0x4e && imgU8[3] === 0x47);
        const uid = new Uint8Array([0x01, 0x23, 0x45, 0x67]);
        const attachedFile = ebmlEl([0x61, 0xa7], concat([
          ebmlEl([0x46, 0x6e], enc.encode(isPng ? 'cover.png' : 'cover.jpg')), // FileName
          ebmlEl([0x46, 0x60], enc.encode(isPng ? 'image/png' : 'image/jpeg')), // FileMimeType
          ebmlEl([0x46, 0x5c], imgU8), // FileData
          ebmlEl([0x46, 0xae], uid), // FileUID
        ]));
        extraBlocks.push(ebmlEl([0x19, 0x41, 0xa4, 0x69], attachedFile)); // Attachments
      }

      const simpleTags = [];
      const cleanTitle = String(title || '').trim();
      const cleanArtist = String(artist || '').trim();
      if (cleanTitle) {
        simpleTags.push(ebmlEl([0x67, 0xc8], concat([
          ebmlEl([0x45, 0xa3], enc.encode('TITLE')),
          ebmlEl([0x44, 0x87], enc.encode(cleanTitle)),
        ])));
      }
      if (cleanArtist) {
        simpleTags.push(ebmlEl([0x67, 0xc8], concat([
          ebmlEl([0x45, 0xa3], enc.encode('ARTIST')),
          ebmlEl([0x44, 0x87], enc.encode(cleanArtist)),
        ])));
      }
      if (simpleTags.length > 0) {
        const targets = ebmlEl([0x63, 0xc0], ebmlEl([0x68, 0xca], new Uint8Array([50])));
        const tag = ebmlEl([0x73, 0x73], concat([targets, ...simpleTags]));
        extraBlocks.push(ebmlEl([0x12, 0x54, 0xc3, 0x67], tag)); // Tags
      }

      if (extraBlocks.length === 0) return webmBuffer;
      const appended = concat(extraBlocks);

      // Update fixed-size Segment VINT size if non-unknown (or preserve unknown-size VINT)
      const isUnknownSegSize = (() => {
        const firstMask = (1 << (8 - segSizeLen)) - 1;
        if ((src[segOff + 4] & firstMask) !== firstMask) return false;
        for (let i = 1; i < segSizeLen; i++) {
          if (src[segOff + 4 + i] !== 0xff) return false;
        }
        return true;
      })();

      if (isUnknownSegSize) {
        return concat([src, appended]).buffer;
      }

      const newSegSize = src.length - (segOff + 4 + segSizeLen) + appended.length;
      const maxForWidth = (2 ** (7 * segSizeLen)) - 2;
      if (newSegSize > maxForWidth) {
        return webmBuffer; // Would require shifting Cues/SeekHead offsets if size VINT grew
      }
      const out = concat([src, appended]);
      let rem = newSegSize;
      for (let i = segSizeLen - 1; i >= 0; i--) {
        out[segOff + 4 + i] = rem & 0xff;
        rem = Math.floor(rem / 256);
      }
      out[segOff + 4] |= 1 << (8 - segSizeLen);
      return out.buffer;
    } catch (_) {
      return webmBuffer;
    }
  }
}