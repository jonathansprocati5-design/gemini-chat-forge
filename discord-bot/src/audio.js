/**
 * Pure-JS PCM / WAV audio helpers for Discord 48kHz stereo capture/playback and Gemini STT/TTS.
 * Zero external ffmpeg dependency required!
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
 * Ensures TTS audio returned by Gemini is a playable WAV buffer.
 * Gemini 3.8 TTS returns WAV directly; legacy TTS models return 24kHz 16-bit mono PCM.
 *
 * @param {Buffer} audioBytes
 * @param {string} mimeType
 * @returns {Buffer}
 */
export function ensureWavBuffer(audioBytes, mimeType = '') {
  if (isWavBuffer(audioBytes)) {
    return audioBytes;
  }
  const rateMatch = /rate=(\d+)/i.exec(String(mimeType));
  const sampleRate = rateMatch ? Number.parseInt(rateMatch[1], 10) : 24000;
  return pcmToWav(audioBytes, sampleRate, 1);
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

  const bytesPerFrame = channels * 2;
  const srcFrames = Math.floor(pcmData.length / bytesPerFrame);
  if (srcFrames === 0) {
    return Buffer.alloc(0);
  }

  const targetRate = 48000;
  const dstFrames = Math.max(1, Math.round((srcFrames * targetRate) / sampleRate));
  const out = Buffer.allocUnsafe(dstFrames * 4);
  const ratio = sampleRate / targetRate;

  for (let i = 0; i < dstFrames; i++) {
    const srcPos = i * ratio;
    const idx0 = Math.min(srcFrames - 1, Math.floor(srcPos));
    const idx1 = Math.min(srcFrames - 1, idx0 + 1);
    const frac = srcPos - idx0;

    const l0 = pcmData.readInt16LE(idx0 * bytesPerFrame);
    const l1 = pcmData.readInt16LE(idx1 * bytesPerFrame);
    const left = Math.max(-32768, Math.min(32767, Math.round(l0 + (l1 - l0) * frac)));

    let right = left;
    if (channels === 2) {
      const r0 = pcmData.readInt16LE(idx0 * bytesPerFrame + 2);
      const r1 = pcmData.readInt16LE(idx1 * bytesPerFrame + 2);
      right = Math.max(-32768, Math.min(32767, Math.round(r0 + (r1 - r0) * frac)));
    }

    out.writeInt16LE(left, i * 4);
    out.writeInt16LE(right, i * 4 + 2);
  }

  return out;
}
