export class FMP4ToMP4Converter {
  static _getHandlerType(trak) {
    const mdia = FMP4ToMP4Converter.parseSubBoxes(trak.data, 8).find(b => b.type === 'mdia');
    if (!mdia) return '';
    const hdlr = FMP4ToMP4Converter.parseSubBoxes(mdia.data, 8).find(b => b.type === 'hdlr');
    if (!hdlr || hdlr.data.length < 20) return '';
    return String.fromCharCode(hdlr.data[16], hdlr.data[17], hdlr.data[18], hdlr.data[19]);
  }

  static _parseTrackInput(input) {
    if (!input) return null;
    // Support segmented { init, segments } without monolithic mergeToArrayBuffer allocations
    if (typeof input === 'object' && !ArrayBuffer.isView(input) && !(input instanceof ArrayBuffer) && Array.isArray(input.segments)) {
      const initBuf = input.init
        ? (input.init instanceof Uint8Array ? input.init : new Uint8Array(input.init))
        : null;
      const segs = input.segments.filter(Boolean);
      const initBoxes = initBuf && initBuf.byteLength >= 8 ? FMP4ToMP4Converter.parseBoxes(initBuf) : [];
      let moovBox = initBoxes.find(b => b.type === 'moov') || null;
      let seg0Boxes = null;
      if (!moovBox && segs.length > 0) {
        const s0 = segs[0] instanceof Uint8Array ? segs[0] : new Uint8Array(segs[0]);
        seg0Boxes = FMP4ToMP4Converter.parseBoxes(s0);
        moovBox = seg0Boxes.find(b => b.type === 'moov') || null;
      }
      const traks = moovBox ? FMP4ToMP4Converter.parseSubBoxes(moovBox.data, 8).filter(b => b.type === 'trak') : [];
      return { isSegmented: true, initBuf, initBoxes, segs, moovBox, traks };
    }

    const u8 = input instanceof Uint8Array ? input : new Uint8Array(input);
    const rawBuffer = u8.byteOffset === 0 && u8.byteLength === u8.buffer.byteLength ? u8.buffer : u8;
    const boxes = FMP4ToMP4Converter.parseBoxes(u8);
    const moovBox = boxes.find(b => b.type === 'moov') || null;
    const traks = moovBox ? FMP4ToMP4Converter.parseSubBoxes(moovBox.data, 8).filter(b => b.type === 'trak') : [];
    return { isSegmented: false, boxes, rawBuffer, moovBox, traks };
  }

  static _extractTrackSamples(parsedTrack, defaults, targetTrackId) {
    if (!parsedTrack.isSegmented) {
      return FMP4ToMP4Converter.extractSamples(parsedTrack.boxes, defaults, targetTrackId, parsedTrack.rawBuffer);
    }

    const out = { samples: [], data: [], totalDuration: 0 };
    if (parsedTrack.initBoxes && parsedTrack.initBoxes.length > 0 && parsedTrack.initBuf) {
      const initBuf = parsedTrack.initBuf.byteOffset === 0 && parsedTrack.initBuf.byteLength === parsedTrack.initBuf.buffer.byteLength
        ? parsedTrack.initBuf.buffer
        : parsedTrack.initBuf;
      FMP4ToMP4Converter.extractSamples(parsedTrack.initBoxes, defaults, targetTrackId, initBuf, out);
    }
    for (let i = 0; i < parsedTrack.segs.length; i++) {
      const seg = parsedTrack.segs[i];
      if (!seg) continue;
      const u8 = seg instanceof Uint8Array ? seg : new Uint8Array(seg);
      if (u8.byteLength < 8) continue;
      const segBoxes = FMP4ToMP4Converter.parseBoxes(u8);
      const buf = u8.byteOffset === 0 && u8.byteLength === u8.buffer.byteLength ? u8.buffer : u8;
      FMP4ToMP4Converter.extractSamples(segBoxes, defaults, targetTrackId, buf, out);
    }
    return out;
  }

  static _prepareMP4Layout(videoInput, audioInput, onProgress = () => {}, { audioOnly = false } = {}) {
    onProgress(0.1);

    const vParsed = FMP4ToMP4Converter._parseTrackInput(videoInput);
    const aParsed = audioInput ? FMP4ToMP4Converter._parseTrackInput(audioInput) : null;

    if (!vParsed || !vParsed.moovBox) throw new Error('Video missing moov box');
    if (vParsed.traks.length === 0) throw new Error('Video missing trak');

    const videoMoov = vParsed.moovBox;
    const videoTraks = vParsed.traks;
    const audioMoov = aParsed?.moovBox || null;
    const audioTraks = aParsed?.traks || [];

    onProgress(0.3);

    if (audioOnly) {
      const sourceParsed = aParsed && audioTraks.length > 0 ? aParsed : vParsed;
      const mainSoundTrak = sourceParsed.traks.find(t => FMP4ToMP4Converter._getHandlerType(t) === 'soun');
      if (!mainSoundTrak) {
        throw new Error('No audio (soun) track found in MP4 stream.');
      }
      const soundTrackId = FMP4ToMP4Converter.getTrackId(mainSoundTrak.data);
      const soundDefaults = FMP4ToMP4Converter.extractTrexDefaults(sourceParsed.moovBox.data, soundTrackId);
      const soundTrackData = FMP4ToMP4Converter._extractTrackSamples(sourceParsed, soundDefaults, soundTrackId);
      if (!soundTrackData || soundTrackData.samples.length === 0) {
        throw new Error('Audio MP4 contains no extractable samples.');
      }
      onProgress(0.5);
      const newSoundTrak = FMP4ToMP4Converter.rebuildTrak(mainSoundTrak.data, soundTrackData, 1);
      const newMoov = FMP4ToMP4Converter.rebuildMoov(sourceParsed.moovBox.data, newSoundTrak, null);
      onProgress(0.7);
      const ftyp = FMP4ToMP4Converter.createFtyp();
      const totalMdatSize = soundTrackData.data.reduce((acc, a) => acc + a.length, 0);
      const mdatHeader = new Uint8Array(8);
      const view = new DataView(mdatHeader.buffer);
      view.setUint32(0, totalMdatSize + 8);
      mdatHeader[4] = 0x6D; mdatHeader[5] = 0x64; mdatHeader[6] = 0x61; mdatHeader[7] = 0x74;
      FMP4ToMP4Converter.patchStco(newMoov, 1, ftyp.length + newMoov.length + 8);
      return { ftyp, newMoov, mdatHeader, totalMdatSize, videoTrackData: soundTrackData, audioTrackData: null };
    }

    // Select the actual video trak (handler_type === 'vide') if multiple traks exist
    const mainVideoTrak = videoTraks.find(trak => FMP4ToMP4Converter._getHandlerType(trak) === 'vide') || videoTraks[0];

    // Parse samples and extract raw mdat data using track-specific mvex/trex defaults
    const videoTrackId = FMP4ToMP4Converter.getTrackId(mainVideoTrak.data);
    const videoDefaults = FMP4ToMP4Converter.extractTrexDefaults(videoMoov.data, videoTrackId);
    const videoTrackData = FMP4ToMP4Converter._extractTrackSamples(vParsed, videoDefaults, videoTrackId);
    if (!videoTrackData || videoTrackData.samples.length === 0) {
      throw new Error('Video fMP4 contains no extractable samples.');
    }

    let audioTrackData = null;
    let audioTrackId = null;
    let sourceAudioTrak = null;
    if (aParsed) {
      if (!audioMoov) {
        throw new Error('Audio input does not contain a valid MP4 moov box.');
      }
      if (audioTraks.length === 0) {
        throw new Error('Audio buffer missing trak box');
      }
      const mainAudioTrak = audioTraks.find(trak => FMP4ToMP4Converter._getHandlerType(trak) === 'soun') || audioTraks[0];
      sourceAudioTrak = mainAudioTrak;
      audioTrackId = FMP4ToMP4Converter.getTrackId(mainAudioTrak.data);
      const audioDefaults = FMP4ToMP4Converter.extractTrexDefaults(audioMoov.data, audioTrackId);
      audioTrackData = FMP4ToMP4Converter._extractTrackSamples(aParsed, audioDefaults, audioTrackId);

      if (!audioTrackData || audioTrackData.samples.length === 0) {
        throw new Error('Audio MP4 contains no extractable samples.');
      }
    } else if (videoTraks.length > 1) {
      // HLS Multiplexed Stream Support!
      const altAudioTrak = videoTraks.find(t => FMP4ToMP4Converter._getHandlerType(t) === 'soun') || videoTraks[1];
      sourceAudioTrak = altAudioTrak;
      audioTrackId = FMP4ToMP4Converter.getTrackId(altAudioTrak.data);
      const altDefaults = FMP4ToMP4Converter.extractTrexDefaults(videoMoov.data, audioTrackId);
      audioTrackData = FMP4ToMP4Converter._extractTrackSamples(vParsed, altDefaults, audioTrackId);
    }

    onProgress(0.5);
    
    // Build new traks
    const newVideoTrak = FMP4ToMP4Converter.rebuildTrak(mainVideoTrak.data, videoTrackData, 1);
    let newAudioTrak = null;
    if (audioTrackData && sourceAudioTrak) {
      newAudioTrak = FMP4ToMP4Converter.rebuildTrak(sourceAudioTrak.data, audioTrackData, 2);
    }
    if (aParsed && !newAudioTrak) {
      throw new Error('Audio MP4 failed to generate audio trak box.');
    }
    
    // Rebuild moov
    const newMoov = FMP4ToMP4Converter.rebuildMoov(videoMoov.data, newVideoTrak, newAudioTrak);
    
    onProgress(0.7);
    
    // Compute offsets
    // ftyp = 32 bytes
    const ftyp = FMP4ToMP4Converter.createFtyp();
    const videoDataLen = videoTrackData.data.reduce((acc, a) => acc + a.length, 0);
    const audioDataLen = audioTrackData ? audioTrackData.data.reduce((acc, a) => acc + a.length, 0) : 0;
    
    const totalMdatSize = videoDataLen + audioDataLen;
    const mdatHeader = new Uint8Array(8);
    const view = new DataView(mdatHeader.buffer);
    view.setUint32(0, totalMdatSize + 8);
    mdatHeader[4] = 0x6D; mdatHeader[5] = 0x64; mdatHeader[6] = 0x61; mdatHeader[7] = 0x74; // 'mdat'
    
    // We need to patch stco (chunk offsets)
    // Video chunk offset = ftyp.length + newMoov.length + 8
    const videoChunkOffset = ftyp.length + newMoov.length + 8;
    const audioChunkOffset = videoChunkOffset + videoDataLen;
    
    FMP4ToMP4Converter.patchStco(newMoov, 1, videoChunkOffset);
    if (newAudioTrak) {
      FMP4ToMP4Converter.patchStco(newMoov, 2, audioChunkOffset);
    }

    return { ftyp, newMoov, mdatHeader, totalMdatSize, videoTrackData, audioTrackData };
  }

  static extractAudioOnly(mediaBuffer, onProgress = () => {}) {
    const { ftyp, newMoov, mdatHeader, totalMdatSize, videoTrackData } =
      FMP4ToMP4Converter._prepareMP4Layout(mediaBuffer, null, onProgress, { audioOnly: true });

    onProgress(0.9);
    const totalLen = ftyp.length + newMoov.length + mdatHeader.length + totalMdatSize;
    const result = new Uint8Array(totalLen);
    let offset = 0;
    result.set(ftyp, offset); offset += ftyp.length;
    result.set(newMoov, offset); offset += newMoov.length;
    result.set(mdatHeader, offset); offset += mdatHeader.length;
    for (const chunk of videoTrackData.data) {
      result.set(chunk, offset); offset += chunk.length;
    }
    onProgress(1.0);
    return result.buffer;
  }

  /**
   * Assemble standard MP4 directly into a Blob from sample chunk views without allocating
   * a second monolithic output ArrayBuffer in RAM (works for { init, segments } inputs).
   */
  static convertToBlob(videoInput, audioInput, onProgress = () => {}) {
    const { ftyp, newMoov, mdatHeader, totalMdatSize, videoTrackData, audioTrackData } =
      FMP4ToMP4Converter._prepareMP4Layout(videoInput, audioInput, (p) => onProgress(p * 0.85));

    onProgress(0.95);
    const parts = [ftyp, newMoov, mdatHeader];
    for (let i = 0; i < videoTrackData.data.length; i++) {
      parts.push(videoTrackData.data[i]);
    }
    if (audioTrackData) {
      for (let i = 0; i < audioTrackData.data.length; i++) {
        parts.push(audioTrackData.data[i]);
      }
    }
    const blob = new Blob(parts, { type: 'video/mp4' });
    onProgress(1.0);
    return { blob, totalBytes: ftyp.length + newMoov.length + mdatHeader.length + totalMdatSize, newMoov };
  }

  static convert(videoBuffer, audioBuffer, onProgress = () => {}) {
    const { ftyp, newMoov, mdatHeader, totalMdatSize, videoTrackData, audioTrackData } =
      FMP4ToMP4Converter._prepareMP4Layout(videoBuffer, audioBuffer, onProgress);
    
    onProgress(0.9);
    
    // Assemble final file
    const totalLen = ftyp.length + newMoov.length + mdatHeader.length + totalMdatSize;
    const result = new Uint8Array(totalLen);
    let offset = 0;
    
    result.set(ftyp, offset); offset += ftyp.length;
    result.set(newMoov, offset); offset += newMoov.length;
    result.set(mdatHeader, offset); offset += mdatHeader.length;
    
    for (const chunk of videoTrackData.data) {
      result.set(chunk, offset); offset += chunk.length;
    }
    if (audioTrackData) {
      for (const chunk of audioTrackData.data) {
        result.set(chunk, offset); offset += chunk.length;
      }
    }
    
    onProgress(1.0);
    return result.buffer;
  }

  /**
   * Stream converted fMP4 tracks directly to a FileSystemWritableFileStream
   * in ~4 MB batches without allocating a full contiguous output ArrayBuffer in memory
   * or issuing hundreds of thousands of per-sample IPC writes.
   */
  static async convertToWritable(videoBuffer, audioBuffer, writable, onProgress = () => {}) {
    const { ftyp, newMoov, mdatHeader, totalMdatSize, videoTrackData, audioTrackData } =
      FMP4ToMP4Converter._prepareMP4Layout(videoBuffer, audioBuffer, (p) => onProgress(p * 0.7));

    await writable.write(ftyp);
    await writable.write(newMoov);
    await writable.write(mdatHeader);

    const BATCH_LIMIT = 4 * 1024 * 1024;
    let batch = [];
    let batchBytes = 0;
    let written = 0;

    const flush = async () => {
      if (batchBytes === 0) return;
      const buf = new Uint8Array(batchBytes);
      let off = 0;
      for (let i = 0; i < batch.length; i++) {
        buf.set(batch[i], off);
        off += batch[i].length;
      }
      await writable.write(buf);
      written += batchBytes;
      batch = [];
      batchBytes = 0;
      if (totalMdatSize > 0) onProgress(0.7 + 0.3 * Math.min(1, written / totalMdatSize));
    };

    const writeChunks = async (chunks) => {
      for (let i = 0; i < chunks.length; i++) {
        const c = chunks[i];
        chunks[i] = null;
        if (!c || c.length === 0) continue;
        if (c.length >= BATCH_LIMIT) {
          await flush();
          await writable.write(c);
          written += c.length;
          if (totalMdatSize > 0) onProgress(0.7 + 0.3 * Math.min(1, written / totalMdatSize));
          continue;
        }
        if (batchBytes + c.length > BATCH_LIMIT) {
          await flush();
        }
        batch.push(c);
        batchBytes += c.length;
      }
    };

    await writeChunks(videoTrackData.data);
    if (audioTrackData) {
      await writeChunks(audioTrackData.data);
    }
    await flush();
    onProgress(1.0);
  }

  static parseBoxes(data) {
    const boxes = [];
    let offset = 0;
    const view = new DataView(data.buffer, data.byteOffset, data.byteLength);

    while (offset + 8 <= data.length) {
      let size = view.getUint32(offset);
      const type = String.fromCharCode(data[offset + 4], data[offset + 5], data[offset + 6], data[offset + 7]);
      let headerSize = 8;

      if (size === 0) {
        size = data.length - offset;
      } else if (size === 1 && offset + 16 <= data.length) {
        size = Number(view.getBigUint64(offset + 8));
        headerSize = 16;
      }
      if (size < 8 || offset + size > data.length) {
        if (type === 'mdat' && offset + 8 <= data.length) {
          size = data.length - offset;
        } else {
          break;
        }
      }

      boxes.push({ type, offset, size, headerSize, data: data.subarray(offset, offset + size) });
      offset += size;
    }
    return boxes;
  }

  static parseSubBoxes(data, startOffset) {
    const boxes = [];
    let offset = startOffset;
    const view = new DataView(data.buffer, data.byteOffset, data.byteLength);

    while (offset + 8 <= data.length) {
      const size = view.getUint32(offset);
      const type = String.fromCharCode(data[offset + 4], data[offset + 5], data[offset + 6], data[offset + 7]);

      if (size < 8 || offset + size > data.length) break;
      boxes.push({ type, offset, size, data: data.subarray(offset, offset + size) });
      offset += size;
    }
    return boxes;
  }

  static getTrackId(trakData) {
    const tkhd = FMP4ToMP4Converter.parseSubBoxes(trakData, 8).find(b => b.type === 'tkhd');
    if (!tkhd) return 1;
    const view = new DataView(tkhd.data.buffer, tkhd.data.byteOffset, tkhd.data.byteLength);
    const version = view.getUint8(8);
    return version === 1 ? view.getUint32(28) : view.getUint32(20);
  }

  static extractTrexDefaults(moovData, targetTrackId) {
    const mvex = FMP4ToMP4Converter.parseSubBoxes(moovData, 8).find(b => b.type === 'mvex');
    if (!mvex) return { duration: 0, size: 0, flags: 0 };
    const trexes = FMP4ToMP4Converter.parseSubBoxes(mvex.data, 8).filter(b => b.type === 'trex');
    if (trexes.length === 0) return { duration: 0, size: 0, flags: 0 };

    let matchedTrex = trexes[0];
    if (targetTrackId !== undefined) {
      for (const t of trexes) {
        const view = new DataView(t.data.buffer, t.data.byteOffset, t.data.byteLength);
        const tid = view.getUint32(12);
        if (tid === targetTrackId) {
          matchedTrex = t;
          break;
        }
      }
    }
    const view = new DataView(matchedTrex.data.buffer, matchedTrex.data.byteOffset, matchedTrex.data.byteLength);
    return {
      duration: view.getUint32(20),
      size: view.getUint32(24),
      flags: view.getUint32(28)
    };
  }

  static extractSamples(boxes, defaults, targetTrackId, buffer, outResult = null) {
    const def = defaults || { duration: 0, size: 0, flags: 0 };
    const result = outResult || {
      samples: [],
      data: [],
      totalDuration: 0
    };
    const bufUnderlying = buffer instanceof Uint8Array ? buffer.buffer : buffer;
    const bufBaseOffset = buffer instanceof Uint8Array ? buffer.byteOffset : 0;
    const bufLen = buffer.byteLength;

    // Pre-scan moof boxes to detect all track IDs present across trafs
    let actualTrackId = targetTrackId;
    if (targetTrackId !== undefined) {
      let foundTarget = false;
      let firstFoundId = null;
      for (const box of boxes) {
        if (box.type === 'moof') {
          const trafs = FMP4ToMP4Converter.parseSubBoxes(box.data, 8).filter(b => b.type === 'traf');
          for (const traf of trafs) {
            const tfhd = FMP4ToMP4Converter.parseSubBoxes(traf.data, 8).find(b => b.type === 'tfhd');
            if (tfhd && tfhd.data.length >= 16) {
              const tfhdView = new DataView(tfhd.data.buffer, tfhd.data.byteOffset, tfhd.data.byteLength);
              const tid = tfhdView.getUint32(12);
              if (firstFoundId === null) firstFoundId = tid;
              if (tid === targetTrackId) {
                foundTarget = true;
                break;
              }
            }
          }
          if (foundTarget) break;
        }
      }
      // If targetTrackId is not found (e.g. audio init.mp4 tkhd has track_ID=2 but .m4s fragments have tfhd track_ID=1),
      // match the actual track ID present in the fragments to avoid dropping audio samples
      if (!foundTarget && firstFoundId !== null) {
        console.warn(`[FMP4ToMP4Converter] Track ID ${targetTrackId} not found in moof trafs, using actual track ID ${firstFoundId}`);
        actualTrackId = firstFoundId;
      }
    }

    let currentMoof = null;

    for (let i = 0; i < boxes.length; i++) {
      const box = boxes[i];
      if (box.type === 'moof') {
        currentMoof = box;
      } else if (box.type === 'mdat' && currentMoof) {
        const trafs = FMP4ToMP4Converter.parseSubBoxes(currentMoof.data, 8).filter(b => b.type === 'traf');
        const mdatHdr = box.headerSize || 8;
        let runningMdatOffset = box.offset + mdatHdr;

        for (const traf of trafs) {
          const tfhd = FMP4ToMP4Converter.parseSubBoxes(traf.data, 8).find(b => b.type === 'tfhd');
          const truns = FMP4ToMP4Converter.parseSubBoxes(traf.data, 8).filter(b => b.type === 'trun');
          if (!tfhd || truns.length === 0) continue;

          const tfhdView = new DataView(tfhd.data.buffer, tfhd.data.byteOffset, tfhd.data.byteLength);
          const tfhdFlags = tfhdView.getUint32(8) & 0xFFFFFF;
          const trackId = tfhdView.getUint32(12);

          // If multiple tracks exist in this moof, filter by actualTrackId
          if (actualTrackId !== undefined && trackId !== actualTrackId && trafs.length > 1) {
            continue;
          }

          let defDur = def.duration || 0;
          let defSize = def.size || 0;
          let defFlags = def.flags || 0;

          let tfhdOffset = 16;
          if (tfhdFlags & 0x000001) tfhdOffset += 8; // base_data_offset
          if (tfhdFlags & 0x000002) tfhdOffset += 4; // sample_description_index
          if (tfhdFlags & 0x000008) { defDur = tfhdView.getUint32(tfhdOffset); tfhdOffset += 4; }
          if (tfhdFlags & 0x000010) { defSize = tfhdView.getUint32(tfhdOffset); tfhdOffset += 4; }
          if (tfhdFlags & 0x000020) { defFlags = tfhdView.getUint32(tfhdOffset); tfhdOffset += 4; }

          for (const trun of truns) {
            const trunView = new DataView(trun.data.buffer, trun.data.byteOffset, trun.data.byteLength);
            const trunFlags = trunView.getUint32(8) & 0xFFFFFF;
            const sampleCount = trunView.getUint32(12);

            let trunOffset = 16;
            let currentAbsoluteOffset = runningMdatOffset;

            if (trunFlags & 0x000001) {
              const dataOffset = trunView.getInt32(trunOffset);
              trunOffset += 4;
              // ISO BMFF: data_offset is relative to moof box start by default (or base_data_offset)
              const moofRelativeOffset = currentMoof.offset + dataOffset;
              if (moofRelativeOffset >= box.offset && moofRelativeOffset < box.offset + box.size) {
                currentAbsoluteOffset = moofRelativeOffset;
              } else {
                const mdatRelativeOffset = (box.offset + mdatHdr) + dataOffset;
                if (mdatRelativeOffset >= box.offset && mdatRelativeOffset < box.offset + box.size) {
                  currentAbsoluteOffset = mdatRelativeOffset;
                }
              }
            }

            let firstSampleFlags = defFlags;
            if (trunFlags & 0x000004) {
              firstSampleFlags = trunView.getUint32(trunOffset);
              trunOffset += 4;
            }

            for (let s = 0; s < sampleCount; s++) {
              let dur = defDur;
              let size = defSize;
              let ctts = 0;
              let flags = (s === 0) ? firstSampleFlags : defFlags;

              if (trunFlags & 0x000100) { dur = trunView.getUint32(trunOffset); trunOffset += 4; }
              if (trunFlags & 0x000200) { size = trunView.getUint32(trunOffset); trunOffset += 4; }
              if (trunFlags & 0x000400) { flags = trunView.getUint32(trunOffset); trunOffset += 4; }
              if (trunFlags & 0x000800) { ctts = trunView.getInt32(trunOffset); trunOffset += 4; }

              // For audio, default sample duration to 1024 if missing/zero
              if (dur === 0) {
                dur = 1024;
              }

              let isSync = (flags & 0x00010000) === 0;

              if (currentAbsoluteOffset + size <= bufLen) {
                const sampleData = new Uint8Array(bufUnderlying, bufBaseOffset + currentAbsoluteOffset, size);
                result.data.push(sampleData);

                // NAL Unit parsing for AVC/HEVC IDR detection if video
                let isIDR = false;
                let offset = 0;
                while (offset + 4 < sampleData.length) {
                  const nalLength = (sampleData[offset] << 24) | (sampleData[offset+1] << 16) | (sampleData[offset+2] << 8) | sampleData[offset+3];
                  if (nalLength <= 0 || offset + 4 + nalLength > sampleData.length) break;

                  const nalHeader = sampleData[offset + 4];
                  const nalTypeH264 = nalHeader & 0x1F;
                  const nalTypeH265 = (nalHeader >> 1) & 0x3F;

                  if (nalTypeH264 === 5 || nalTypeH265 === 19 || nalTypeH265 === 20 || nalTypeH265 === 21) {
                    isIDR = true;
                    break;
                  }
                  offset += 4 + nalLength;
                }

                if (isIDR) {
                  isSync = true;
                }

                result.samples.push({ duration: dur, size: size, ctts: ctts, sync: isSync });
                result.totalDuration += dur;
              } else {
                console.warn(`Sample offset ${currentAbsoluteOffset} with size ${size} exceeds buffer bounds (${buffer.byteLength})!`);
              }

              currentAbsoluteOffset += size;
              runningMdatOffset = Math.max(runningMdatOffset, currentAbsoluteOffset);
            }
          }
        }
        currentMoof = null;
      }
    }
    return result;
  }

  static writeBox(type, payload) {
    const box = new Uint8Array(8 + payload.length);
    const view = new DataView(box.buffer);
    view.setUint32(0, box.length);
    box[4] = type.charCodeAt(0);
    box[5] = type.charCodeAt(1);
    box[6] = type.charCodeAt(2);
    box[7] = type.charCodeAt(3);
    box.set(payload, 8);
    return box;
  }

  static writeFullBox(type, version, flags, payload) {
    const fullPayload = new Uint8Array(4 + payload.length);
    const view = new DataView(fullPayload.buffer);
    view.setUint32(0, (version << 24) | (flags & 0xFFFFFF));
    fullPayload.set(payload, 4);
    return FMP4ToMP4Converter.writeBox(type, fullPayload);
  }

  static rebuildTrak(trakData, trackInfo, trackId) {
    const mdia = FMP4ToMP4Converter.parseSubBoxes(trakData, 8).find(b => b.type === 'mdia');
    const minf = FMP4ToMP4Converter.parseSubBoxes(mdia.data, 8).find(b => b.type === 'minf');
    const stbl = FMP4ToMP4Converter.parseSubBoxes(minf.data, 8).find(b => b.type === 'stbl');
    const stsd = FMP4ToMP4Converter.parseSubBoxes(stbl.data, 8).find(b => b.type === 'stsd');

    // Build stts
    let sttsEntries = [];
    let currentDur = -1;
    let currentCount = 0;
    for (const s of trackInfo.samples) {
      if (s.duration === currentDur) {
        currentCount++;
      } else {
        if (currentCount > 0) sttsEntries.push({ count: currentCount, dur: currentDur });
        currentDur = s.duration;
        currentCount = 1;
      }
    }
    if (currentCount > 0) sttsEntries.push({ count: currentCount, dur: currentDur });

    const sttsPayload = new Uint8Array(4 + sttsEntries.length * 8);
    const sttsView = new DataView(sttsPayload.buffer);
    sttsView.setUint32(0, sttsEntries.length);
    for (let i = 0; i < sttsEntries.length; i++) {
      sttsView.setUint32(4 + i*8, sttsEntries[i].count);
      sttsView.setUint32(8 + i*8, sttsEntries[i].dur);
    }
    const sttsBox = FMP4ToMP4Converter.writeFullBox('stts', 0, 0, sttsPayload);

    // Build stsz
    const stszPayload = new Uint8Array(8 + trackInfo.samples.length * 4);
    const stszView = new DataView(stszPayload.buffer);
    stszView.setUint32(0, 0); // uniform size = 0
    stszView.setUint32(4, trackInfo.samples.length);
    for (let i = 0; i < trackInfo.samples.length; i++) {
      stszView.setUint32(8 + i * 4, trackInfo.samples[i].size);
    }
    const stszBox = FMP4ToMP4Converter.writeFullBox('stsz', 0, 0, stszPayload);

    // stsc (1 chunk mapped to 1 sample per chunk)
    const stscPayload = new Uint8Array(16);
    const stscView = new DataView(stscPayload.buffer);
    stscView.setUint32(0, 1);
    stscView.setUint32(4, 1); // first_chunk
    stscView.setUint32(8, 1); // samples_per_chunk (1 for robust seeking)
    stscView.setUint32(12, 1); // sample_description_index
    const newStsc = FMP4ToMP4Converter.writeFullBox('stsc', 0, 0, stscPayload);

    // stco (N entries, patched later)
    const stcoPayload = new Uint8Array(4 + trackInfo.samples.length * 4);
    const stcoView = new DataView(stcoPayload.buffer);
    stcoView.setUint32(0, trackInfo.samples.length);
    let currentRelativeOffset = 0;
    for (let i = 0; i < trackInfo.samples.length; i++) {
      stcoView.setUint32(4 + i * 4, currentRelativeOffset);
      currentRelativeOffset += trackInfo.samples[i].size;
    }
    const newStco = FMP4ToMP4Converter.writeFullBox('stco', 0, 0, stcoPayload);

    // Build ctts (if needed)
    const hasCtts = trackInfo.samples.some(s => s.ctts !== 0);
    let cttsBox = new Uint8Array(0);
    if (hasCtts) {
      let cttsEntries = [];
      let currentOffset = -1;
      let currentCount = 0;
      for (const s of trackInfo.samples) {
        if (s.ctts === currentOffset) {
          currentCount++;
        } else {
          if (currentCount > 0) cttsEntries.push({ count: currentCount, offset: currentOffset });
          currentOffset = s.ctts;
          currentCount = 1;
        }
      }
      if (currentCount > 0) cttsEntries.push({ count: currentCount, offset: currentOffset });

      const cttsPayload = new Uint8Array(4 + cttsEntries.length * 8);
      const cttsView = new DataView(cttsPayload.buffer);
      cttsView.setUint32(0, cttsEntries.length);
      for (let i = 0; i < cttsEntries.length; i++) {
        cttsView.setUint32(4 + i*8, cttsEntries[i].count);
        cttsView.setInt32(8 + i*8, cttsEntries[i].offset);
      }
      const cttsVersion = trackInfo.samples.some(s => s.ctts < 0) ? 1 : 0;
      cttsBox = FMP4ToMP4Converter.writeFullBox('ctts', cttsVersion, 0, cttsPayload);
    }

    // Build stss (Sync Sample Box)
    let stssBox = null;
    const syncSamples = [];
    for (let i = 0; i < trackInfo.samples.length; i++) {
      if (trackInfo.samples[i].sync) {
        syncSamples.push(i + 1); // 1-based index
      }
    }
    
    const hdlr = FMP4ToMP4Converter.parseSubBoxes(mdia.data, 8).find(b => b.type === 'hdlr');
    let isVideo = false;
    if (hdlr) {
      const hdlrView = new DataView(hdlr.data.buffer, hdlr.data.byteOffset, hdlr.data.byteLength);
      const handlerType = String.fromCharCode(hdlrView.getUint8(16), hdlrView.getUint8(17), hdlrView.getUint8(18), hdlrView.getUint8(19));
      isVideo = (handlerType === 'vide');
    }

    // Guard: never write an empty stss box for video (0 sync samples breaks decoding/seeking)
    if (isVideo && trackInfo.samples.length > 0 && syncSamples.length === 0) {
      syncSamples.push(1);
    }

    // Only write stss if not all samples are sync samples, OR if it's a video track (safeguard)
    if ((syncSamples.length > 0 && syncSamples.length < trackInfo.samples.length) || (isVideo && syncSamples.length > 0)) {
      const stssPayload = new Uint8Array(4 + syncSamples.length * 4);
      const stssView = new DataView(stssPayload.buffer);
      stssView.setUint32(0, syncSamples.length);
      for (let i = 0; i < syncSamples.length; i++) {
        stssView.setUint32(4 + i * 4, syncSamples[i]);
      }
      stssBox = FMP4ToMP4Converter.writeFullBox('stss', 0, 0, stssPayload);
    }

    // Assemble new stbl
    const boxes = [stsd.data, sttsBox, newStsc, stszBox, newStco];
    if (stssBox) boxes.push(stssBox);
    if (hasCtts) boxes.push(cttsBox);
    const newStblData = FMP4ToMP4Converter.concatBoxes(boxes);
    const newStbl = FMP4ToMP4Converter.writeBox('stbl', newStblData);

    // Replace stbl in minf
    const minfSubs = FMP4ToMP4Converter.parseSubBoxes(minf.data, 8).filter(b => b.type !== 'stbl');
    minfSubs.push({ data: newStbl });
    const newMinfData = FMP4ToMP4Converter.concatBoxes(minfSubs.map(b => b.data));
    const newMinf = FMP4ToMP4Converter.writeBox('minf', newMinfData);

    // Replace minf in mdia
    const mdiaSubs = FMP4ToMP4Converter.parseSubBoxes(mdia.data, 8).filter(b => b.type !== 'minf');
    mdiaSubs.push({ data: newMinf });
    
    // Update mdhd duration
    const mdhdBox = mdiaSubs.find(b => b.type === 'mdhd');
    if (mdhdBox) {
      const view = new DataView(mdhdBox.data.buffer, mdhdBox.data.byteOffset, mdhdBox.data.byteLength);
      const version = view.getUint8(8);
      if (version === 1) {
        view.setBigUint64(32, BigInt(trackInfo.totalDuration));
      } else {
        view.setUint32(24, trackInfo.totalDuration);
      }
    }
    const newMdiaData = FMP4ToMP4Converter.concatBoxes(mdiaSubs.map(b => b.data));
    const newMdia = FMP4ToMP4Converter.writeBox('mdia', newMdiaData);

    // Update tkhd trackId and duration
    const trakSubs = FMP4ToMP4Converter.parseSubBoxes(trakData, 8).filter(b => b.type !== 'mdia' && b.type !== 'edts');
    const tkhdBox = trakSubs.find(b => b.type === 'tkhd');
    if (tkhdBox) {
      const view = new DataView(tkhdBox.data.buffer, tkhdBox.data.byteOffset, tkhdBox.data.byteLength);
      const version = view.getUint8(8);
      
      // Need to scale trackInfo.totalDuration from mdhd timescale to mvhd timescale.
      // For now, we will assume they are similar or fallback to 0 (players use mdhd if tkhd is 0, BUT mvhd is critical).
      // Actually, many players require tkhd duration to be accurate to the mvhd timescale.
      // YouTube typically uses 1000 for mvhd and various for mdhd. We'll set tkhd to trackInfo.totalDuration scaled by 1000/timescale if possible.
      // Without timescale parsing, setting it to 0 is safer than wrong, but we will pass down scaled duration later.
      // Wait, we can just parse the mdhd timescale!
      let timescale = 1;
      if (mdhdBox) {
        const mdhdView = new DataView(mdhdBox.data.buffer, mdhdBox.data.byteOffset, mdhdBox.data.byteLength);
        const mdhdVersion = mdhdView.getUint8(8);
        timescale = mdhdVersion === 1 ? mdhdView.getUint32(28) : mdhdView.getUint32(20);
      }
      
      // We will set a generic scaled duration assuming mvhd uses 1000 (typical).
      const scaledDur = Math.floor(trackInfo.totalDuration * (1000 / timescale));
      
      if (version === 1) {
        view.setUint32(28, trackId); // track_ID is at 28
        view.setBigUint64(36, 0n); // duration patched perfectly in rebuildMoov
      } else {
        view.setUint32(20, trackId); // track_ID is at 20
        view.setUint32(28, 0); // duration patched perfectly in rebuildMoov
      }
    }
    
    trakSubs.push({ data: newMdia });
    const newTrakData = FMP4ToMP4Converter.concatBoxes(trakSubs.map(b => b.data));
    return FMP4ToMP4Converter.writeBox('trak', newTrakData);
  }

  static rebuildMoov(moovData, videoTrak, audioTrak) {
    const moovSubs = FMP4ToMP4Converter.parseSubBoxes(moovData, 8).filter(b => b.type !== 'trak' && b.type !== 'mvex');
    
    // Update mvhd duration
    const mvhdBox = moovSubs.find(b => b.type === 'mvhd');
    if (mvhdBox) {
      const view = new DataView(mvhdBox.data.buffer, mvhdBox.data.byteOffset, mvhdBox.data.byteLength);
      const version = view.getUint8(8);
      const timescale = version === 1 ? view.getUint32(28) : view.getUint32(20);
      
      // Calculate max duration from traks strictly using exact timescales
      let maxScaledDur = 0;
      const extractAndPatchTrakDur = (trakData) => {
        if (!trakData) return 0;
        
        // Find mdhd to get the correct, uncorrupted local duration
        const mdia = FMP4ToMP4Converter.parseSubBoxes(trakData, 8).find(b => b.type === 'mdia');
        if (!mdia) return 0;
        const mdhd = FMP4ToMP4Converter.parseSubBoxes(mdia.data, 8).find(b => b.type === 'mdhd');
        if (!mdhd) return 0;
        
        const mView = new DataView(mdhd.data.buffer, mdhd.data.byteOffset, mdhd.data.byteLength);
        const mVersion = mView.getUint8(8);
        const mTimescale = mVersion === 1 ? mView.getUint32(28) : mView.getUint32(20);
        const mDuration = mVersion === 1 ? Number(mView.getBigUint64(32)) : mView.getUint32(24);
        
        // Mathematically correct scaling to global mvhd timescale
        const correctScaledDur = Math.floor(mDuration * (timescale / mTimescale));
        
        // Patch tkhd with the exact scaled duration
        const tkhd = FMP4ToMP4Converter.parseSubBoxes(trakData, 8).find(b => b.type === 'tkhd');
        if (tkhd) {
          const tView = new DataView(tkhd.data.buffer, tkhd.data.byteOffset, tkhd.data.byteLength);
          const tVersion = tView.getUint8(8);
          if (tVersion === 1) {
            tView.setBigUint64(36, BigInt(correctScaledDur));
          } else {
            tView.setUint32(28, correctScaledDur);
          }
        }
        
        return correctScaledDur;
      };
      
      const vDur = extractAndPatchTrakDur(videoTrak);
      const aDur = extractAndPatchTrakDur(audioTrak);
      maxScaledDur = Math.max(vDur, aDur);
      
      if (version === 1) {
        view.setBigUint64(32, BigInt(maxScaledDur));
      } else {
        view.setUint32(24, maxScaledDur);
      }
    }
    
    const newSubs = moovSubs.map(b => b.data);
    newSubs.push(videoTrak);
    if (audioTrak) newSubs.push(audioTrak);
    
    return FMP4ToMP4Converter.writeBox('moov', FMP4ToMP4Converter.concatBoxes(newSubs));
  }

  static concatBoxes(boxes) {
    const totalLen = boxes.reduce((acc, b) => acc + b.length, 0);
    const res = new Uint8Array(totalLen);
    let offset = 0;
    for (const b of boxes) {
      res.set(b, offset);
      offset += b.length;
    }
    return res;
  }

  static createFtyp() {
    const payload = new Uint8Array(16);
    const view = new DataView(payload.buffer);
    // major_brand = isom
    payload[0] = 0x69; payload[1] = 0x73; payload[2] = 0x6F; payload[3] = 0x6D;
    view.setUint32(4, 512); // minor_version
    // compatible_brands = isom, iso2
    payload[8] = 0x69; payload[9] = 0x73; payload[10] = 0x6F; payload[11] = 0x6D;
    payload[12] = 0x69; payload[13] = 0x73; payload[14] = 0x6F; payload[15] = 0x32;
    return FMP4ToMP4Converter.writeBox('ftyp', payload);
  }

  static patchStco(moovBox, trackId, offset) {
    // Traverse mdia -> minf -> stbl -> stco/co64 structurally for the given trackId
    const traks = FMP4ToMP4Converter.parseSubBoxes(moovBox, 8).filter(b => b.type === 'trak');
    for (const trak of traks) {
      if (FMP4ToMP4Converter.getTrackId(trak.data) !== trackId) continue;
      const mdia = FMP4ToMP4Converter.parseSubBoxes(trak.data, 8).find(b => b.type === 'mdia');
      if (!mdia) return;
      const minf = FMP4ToMP4Converter.parseSubBoxes(mdia.data, 8).find(b => b.type === 'minf');
      if (!minf) return;
      const stbl = FMP4ToMP4Converter.parseSubBoxes(minf.data, 8).find(b => b.type === 'stbl');
      if (!stbl) return;
      const stblSubs = FMP4ToMP4Converter.parseSubBoxes(stbl.data, 8);
      const stco = stblSubs.find(b => b.type === 'stco');
      if (stco && stco.data.length >= 16) {
        const view = new DataView(stco.data.buffer, stco.data.byteOffset, stco.data.byteLength);
        const entryCount = view.getUint32(12);
        for (let j = 0; j < entryCount; j++) {
          const pos = 16 + j * 4;
          if (pos + 4 <= stco.data.length) {
            const val = view.getUint32(pos);
            view.setUint32(pos, val + offset);
          }
        }
        return;
      }
      const co64 = stblSubs.find(b => b.type === 'co64');
      if (co64 && co64.data.length >= 16) {
        const view = new DataView(co64.data.buffer, co64.data.byteOffset, co64.data.byteLength);
        const entryCount = view.getUint32(12);
        for (let j = 0; j < entryCount; j++) {
          const pos = 16 + j * 8;
          if (pos + 8 <= co64.data.length) {
            const val = view.getBigUint64(pos);
            view.setBigUint64(pos, val + BigInt(offset));
          }
        }
        return;
      }
    }
  }
}
