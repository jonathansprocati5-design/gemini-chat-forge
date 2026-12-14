/**
 * Pure-JS PCM / WAV audio helpers for Discord 48kHz stereo capture/playback and Gemini STT/TTS.
 * Supports both full WAV buffers and real-time chunk-by-chunk SSE streaming PCM upsampling
 * with zero external ffmpeg dependency required!
 */

/**
 * Downsamples 48kHz 16-bit signed LE stereo PCM (Discord Opus decode output)
 * into 16kHz 16-bit signed LE mono PCM (ideal for Gemini audio transcription).
 *
 * @param {Buffer} pcm48kStereo
 * @returns {Buffer}
 */
export function downsample48kStereoTo16kMono(pcm48kStereo) {
  const inputStereoFrames = Math.floor(pcm48kStereo.length / 4);
  const outputSamples = Math.floor(inputStereoFrames / 3);
  const out = Buffer.allocUnsafe(outputSamples * 2);

  for (let i = 0; i < outputSamples; i++) {
    let sum = 0;
    const baseFrame = i * 3;
    for (let k = 0; k < 3; k++) {
      const offset = (baseFrame + k) * 4;
      const left = pcm48kStereo.readInt16LE(offset);
      const right = pcm48kStereo.readInt16LE(offset + 2);
      sum += (left + right) * 0.5;
    }
    const avg = Math.max(-32768, Math.min(32767, Math.round(sum / 3)));
    out.writeInt16LE(avg, i * 2);
  }
  return out;
}

/**
 * Computes root-mean-square amplitude of 16-bit signed LE PCM samples.
 *
 * @param {Buffer} pcm16
 * @returns {number}
 */
export function computeRms16(pcm16) {
  const sampleCount = Math.floor(pcm16.length / 2);
  if (sampleCount === 0) return 0;
  let sumSq = 0;
  for (let i = 0; i < sampleCount; i++) {
    const sample = pcm16.readInt16LE(i * 2);
    sumSq += sample * sample;
  }
  return Math.sqrt(sumSq / sampleCount);
}

/**
 * Wraps raw signed 16-bit LE PCM bytes with a standard 44-byte RIFF WAV header.
 *
 * @param {Buffer} pcmData
 * @param {number} sampleRate
 * @param {number} channels
 * @returns {Buffer}
 */
export function pcmToWav(pcmData, sampleRate = 16000, channels = 1) {
  const bitsPerSample = 16;
  const byteRate = sampleRate * channels * (bitsPerSample / 8);
  const blockAlign = channels * (bitsPerSample / 8);
  const header = Buffer.alloc(44);

  header.write('RIFF', 0, 'ascii');
  header.writeUInt32LE(36 + pcmData.length, 4);
  header.write('WAVE', 8, 'ascii');
  header.write('fmt ', 12, 'ascii');
  header.writeUInt32LE(16, 16);
  header.writeUInt16LE(1, 20); // PCM format = 1
  header.writeUInt16LE(channels, 22);
  header.writeUInt32LE(sampleRate, 24);
  header.writeUInt32LE(byteRate, 28);
  header.writeUInt16LE(blockAlign, 32);
  header.writeUInt16LE(bitsPerSample, 34);
  header.write('data', 36, 'ascii');
  header.writeUInt32LE(pcmData.length, 40);

  return Buffer.concat([header, pcmData]);
}

/**
 * Checks whether a buffer starts with a standard RIFF/WAVE header.
 *
 * @param {Buffer} buf
 * @returns {boolean}
 */
export function isWavBuffer(buf) {
  return (
    Buffer.isBuffer(buf) &&
    buf.length >= 12 &&
    buf.subarray(0, 4).toString('ascii') === 'RIFF' &&
    buf.subarray(8, 12).toString('ascii') === 'WAVE'
  );
}

/**
 * Extracts sample rate from a MIME string like "audio/L16;codec=pcm;rate=24000".
 *
 * @param {string} mimeType
 * @param {number} fallback
 * @returns {number}
 */
export function parseSampleRateFromMime(mimeType, fallback = 24000) {
  const rateMatch = /rate=(\d+)/i.exec(String(mimeType || ''));
  const parsed = rateMatch ? Number.parseInt(rateMatch[1], 10) : fallback;
  return Number.isFinite(parsed) && parsed > 0 ? parsed : fallback;
}

/**
 * Ensures TTS audio returned by Gemini is a playable WAV buffer.
 * Gemini 3.8 TTS unary returns WAV directly; streaming & legacy TTS return 24kHz 16-bit mono PCM.
 *
 * @param {Buffer} audioBytes
 * @param {string} mimeType
 * @returns {Buffer}
 */
export function ensureWavBuffer(audioBytes, mimeType = '') {
  if (isWavBuffer(audioBytes)) {
    return audioBytes;
  }
  const sampleRate = parseSampleRateFromMime(mimeType, 24000);
  return pcmToWav(audioBytes, sampleRate, 1);
}

/**
 * If a chunk begins with a RIFF/WAVE header, strips it and extracts the PCM metadata & payload.
 * Otherwise treats the entire buffer as raw headerless 16-bit LE PCM.
 *
 * @param {Buffer} chunk
 * @param {number} defaultSampleRate
 * @param {number} defaultChannels
 * @returns {{ pcmData: Buffer, sampleRate: number, channels: number, hadWavHeader: boolean }}
 */
export function stripWavHeaderIfPresent(chunk, defaultSampleRate = 24000, defaultChannels = 1) {
  if (!isWavBuffer(chunk)) {
    return {
      pcmData: chunk,
      sampleRate: defaultSampleRate,
      channels: defaultChannels,
      hadWavHeader: false,
    };
  }

  let sampleRate = defaultSampleRate;
  let channels = defaultChannels;
  let pcmData = chunk;

  let offset = 12;
  while (offset + 8 <= chunk.length) {
    const chunkId = chunk.subarray(offset, offset + 4).toString('ascii');
    const chunkSize = chunk.readUInt32LE(offset + 4);
    const dataStart = offset + 8;
    const dataEnd = Math.min(chunk.length, dataStart + chunkSize);

    if (chunkId === 'fmt ' && dataEnd - dataStart >= 16) {
      channels = chunk.readUInt16LE(dataStart + 2);
      sampleRate = chunk.readUInt32LE(dataStart + 4);
    } else if (chunkId === 'data') {
      // In streaming WAV chunks, chunkSize may exceed this first chunk's length — take rest of buffer
      pcmData = chunk.subarray(dataStart);
      break;
    }

    offset = dataStart + chunkSize + (chunkSize % 2);
  }

  return { pcmData, sampleRate, channels, hadWavHeader: true };
}

/**
 * Stateful streaming PCM upsampler converting arbitrary chunks of 16-bit signed LE PCM
 * (typically 24kHz mono from Gemini 3.8 SSE streaming TTS) into 48kHz stereo PCM
 * for @discordjs/voice StreamType.Raw with seamless zero-click chunk boundaries.
 */
export class StreamingPcmUpsampler {
  constructor(sampleRate = 24000, channels = 1) {
    this.sampleRate = sampleRate;
    this.channels = channels;
    this.prevSample = 0;
    this.hasPrev = false;
    this.carryByte = null;
  }

  configure(sampleRate, channels) {
    if (sampleRate > 0) this.sampleRate = sampleRate;
    if (channels === 1 || channels === 2) this.channels = channels;
  }

  /**
   * Processes one raw 16-bit LE PCM chunk and returns 48kHz stereo PCM immediately.
   *
   * @param {Buffer} rawChunk
   * @returns {Buffer}
   */
  push(rawChunk) {
    if (!rawChunk || rawChunk.length === 0) {
      return Buffer.alloc(0);
    }

    let pcm = rawChunk;
    if (this.carryByte !== null) {
      pcm = Buffer.concat([this.carryByte, rawChunk]);
      this.carryByte = null;
    }

    const bytesPerFrame = this.channels * 2;
    const remainder = pcm.length % bytesPerFrame;
    if (remainder !== 0) {
      this.carryByte = Buffer.from(pcm.subarray(pcm.length - remainder));
      pcm = pcm.subarray(0, pcm.length - remainder);
    }

    const srcFrames = Math.floor(pcm.length / bytesPerFrame);
    if (srcFrames === 0) {
      return Buffer.alloc(0);
    }

    // Fast path 1: 24kHz mono -> 48kHz stereo (official Gemini 3.8 streaming TTS default)
    // Produces bit-for-bit identical linear interpolation regardless of chunk boundaries!
    if (this.sampleRate === 24000 && this.channels === 1) {
      if (!this.hasPrev) {
        const out = Buffer.allocUnsafe((srcFrames * 2 - 1) * 4);
        let prev = pcm.readInt16LE(0);
        out.writeInt16LE(prev, 0);
        out.writeInt16LE(prev, 2);
        let outOffset = 4;
        for (let i = 1; i < srcFrames; i++) {
          const curr = pcm.readInt16LE(i * 2);
          const mid = Math.round((prev + curr) * 0.5);
          out.writeInt16LE(mid, outOffset);
          out.writeInt16LE(mid, outOffset + 2);
          out.writeInt16LE(curr, outOffset + 4);
          out.writeInt16LE(curr, outOffset + 6);
          outOffset += 8;
          prev = curr;
        }
        this.prevSample = prev;
        this.hasPrev = true;
        return out;
      }

      const out = Buffer.allocUnsafe(srcFrames * 2 * 4);
      let prev = this.prevSample;
      for (let i = 0; i < srcFrames; i++) {
        const curr = pcm.readInt16LE(i * 2);
        const mid = Math.round((prev + curr) * 0.5);
        const base = i * 8;
        out.writeInt16LE(mid, base);
        out.writeInt16LE(mid, base + 2);
        out.writeInt16LE(curr, base + 4);
        out.writeInt16LE(curr, base + 6);
        prev = curr;
      }
      this.prevSample = prev;
      return out;
    }

    // Fast path 2: 48kHz mono -> 48kHz stereo
    if (this.sampleRate === 48000 && this.channels === 1) {
      const out = Buffer.allocUnsafe(srcFrames * 4);
      for (let i = 0; i < srcFrames; i++) {
        const sample = pcm.readInt16LE(i * 2);
        const base = i * 4;
        out.writeInt16LE(sample, base);
        out.writeInt16LE(sample, base + 2);
      }
      return out;
    }

    // Fast path 3: already 48kHz stereo
    if (this.sampleRate === 48000 && this.channels === 2) {
      return Buffer.from(pcm);
    }

    // Generic linear resampling fallback for any other sample rate
    const targetRate = 48000;
    const dstFrames = Math.max(1, Math.round((srcFrames * targetRate) / this.sampleRate));
    const out = Buffer.allocUnsafe(dstFrames * 4);
    const ratio = this.sampleRate / targetRate;

    for (let i = 0; i < dstFrames; i++) {
      const srcPos = i * ratio;
      const idx0 = Math.min(srcFrames - 1, Math.floor(srcPos));
      const idx1 = Math.min(srcFrames - 1, idx0 + 1);
      const frac = srcPos - idx0;

      const l0 = pcm.readInt16LE(idx0 * bytesPerFrame);
      const l1 = pcm.readInt16LE(idx1 * bytesPerFrame);
      const left = Math.max(-32768, Math.min(32767, Math.round(l0 + (l1 - l0) * frac)));

      let right = left;
      if (this.channels === 2) {
        const r0 = pcm.readInt16LE(idx0 * bytesPerFrame + 2);
        const r1 = pcm.readInt16LE(idx1 * bytesPerFrame + 2);
        right = Math.max(-32768, Math.min(32767, Math.round(r0 + (r1 - r0) * frac)));
      }

      out.writeInt16LE(left, i * 4);
      out.writeInt16LE(right, i * 4 + 2);
    }

    return out;
  }

  /**
   * Emits the final trailing interpolated frame at end-of-stream (for 24kHz mono fast path).
   *
   * @returns {Buffer}
   */
  flush() {
    if (this.sampleRate === 24000 && this.channels === 1 && this.hasPrev) {
      const out = Buffer.allocUnsafe(4);
      out.writeInt16LE(this.prevSample, 0);
      out.writeInt16LE(this.prevSample, 2);
      this.hasPrev = false;
      return out;
    }
    return Buffer.alloc(0);
  }
}

/**
 * Parses a 16-bit PCM WAV buffer (including non-44-byte headers with extra chunks)
 * and linearly resamples it to 48kHz 16-bit signed LE stereo PCM for @discordjs/voice StreamType.Raw.
 *
 * @param {Buffer} wavBuffer
 * @returns {Buffer}
 */
export function wavToPcm48kStereo(wavBuffer) {
  if (!isWavBuffer(wavBuffer)) {
    throw new Error('Buffer de audio invalido (cabecalho RIFF/WAVE ausente).');
  }

  let sampleRate = 24000;
  let channels = 1;
  let bitsPerSample = 16;
  let audioFormat = 1;
  let pcmData = null;

  let offset = 12;
  while (offset + 8 <= wavBuffer.length) {
    const chunkId = wavBuffer.subarray(offset, offset + 4).toString('ascii');
    const chunkSize = wavBuffer.readUInt32LE(offset + 4);
    const dataStart = offset + 8;
    const dataEnd = Math.min(wavBuffer.length, dataStart + chunkSize);

    if (chunkId === 'fmt ' && dataEnd - dataStart >= 16) {
      audioFormat = wavBuffer.readUInt16LE(dataStart);
      channels = wavBuffer.readUInt16LE(dataStart + 2);
      sampleRate = wavBuffer.readUInt32LE(dataStart + 4);
      bitsPerSample = wavBuffer.readUInt16LE(dataStart + 14);
    } else if (chunkId === 'data') {
      pcmData = wavBuffer.subarray(dataStart, dataEnd);
      break;
    }

    // RIFF chunks are word-aligned (even byte boundary)
    offset = dataStart + chunkSize + (chunkSize % 2);
  }

  if (!pcmData || pcmData.length === 0) {
    throw new Error('WAV sem bloco de dados PCM.');
  }
  if (audioFormat !== 1 || bitsPerSample !== 16 || channels < 1 || channels > 2 || sampleRate <= 0) {
    throw new Error(
      `Formato WAV nao suportado (format=${audioFormat}, bits=${bitsPerSample}, ch=${channels}, rate=${sampleRate}).`
    );
  }

  const upsampler = new StreamingPcmUpsampler(sampleRate, channels);
  const body = upsampler.push(pcmData);
  const tail = upsampler.flush();
  return tail.length > 0 ? Buffer.concat([body, tail]) : body;
}
