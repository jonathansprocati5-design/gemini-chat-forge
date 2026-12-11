import assert from 'node:assert/strict';
import test from 'node:test';
import {
  computeRms16,
  downsample48kStereoTo16kMono,
  ensureWavBuffer,
  isWavBuffer,
  pcmToWav,
  wavToPcm48kStereo,
} from '../src/audio.js';

test('downsample48kStereoTo16kMono reduces 48kHz stereo to 16kHz mono accurately', () => {
  // 6 stereo frames at 48kHz = 24 bytes -> 2 mono samples at 16kHz = 4 bytes
  const buf = Buffer.alloc(24);
  for (let frame = 0; frame < 6; frame++) {
    const val = frame < 3 ? 1000 : -2000;
    buf.writeInt16LE(val, frame * 4);
    buf.writeInt16LE(val, frame * 4 + 2);
  }
  const mono = downsample48kStereoTo16kMono(buf);
  assert.equal(mono.length, 4);
  assert.equal(mono.readInt16LE(0), 1000);
  assert.equal(mono.readInt16LE(2), -2000);
});

test('computeRms16 returns expected amplitude', () => {
  const silent = Buffer.alloc(20);
  assert.equal(computeRms16(silent), 0);

  const tone = Buffer.alloc(8);
  tone.writeInt16LE(1000, 0);
  tone.writeInt16LE(-1000, 2);
  tone.writeInt16LE(1000, 4);
  tone.writeInt16LE(-1000, 6);
  assert.equal(computeRms16(tone), 1000);
});

test('pcmToWav and ensureWavBuffer create valid RIFF WAVE headers', () => {
  const rawPcm = Buffer.from([1, 2, 3, 4, 5, 6]);
  const wav = pcmToWav(rawPcm, 16000, 1);
  assert.equal(wav.length, 44 + rawPcm.length);
  assert.equal(isWavBuffer(wav), true);
  assert.equal(wav.readUInt32LE(24), 16000);

  // ensureWavBuffer preserves existing WAV as-is
  assert.equal(ensureWavBuffer(wav, 'audio/wav'), wav);

  // ensureWavBuffer wraps raw PCM with parsed sample rate
  const wrapped = ensureWavBuffer(rawPcm, 'audio/L16;codec=pcm;rate=24000');
  assert.equal(isWavBuffer(wrapped), true);
  assert.equal(wrapped.readUInt32LE(24), 24000);
});

test('wavToPcm48kStereo upsamples 24kHz mono WAV to 48kHz stereo PCM without ffmpeg', () => {
  // 4 samples at 24kHz mono -> 8 stereo frames at 48kHz (32 bytes)
  const mono24k = Buffer.alloc(8);
  mono24k.writeInt16LE(0, 0);
  mono24k.writeInt16LE(1000, 2);
  mono24k.writeInt16LE(2000, 4);
  mono24k.writeInt16LE(3000, 6);

  const wav = pcmToWav(mono24k, 24000, 1);
  const pcm48k = wavToPcm48kStereo(wav);

  assert.equal(pcm48k.length, 32);
  // Frame 0 = 0, Frame 1 = interpolated 500, Frame 2 = 1000 (both L and R equal)
  assert.equal(pcm48k.readInt16LE(0), 0);
  assert.equal(pcm48k.readInt16LE(2), 0);
  assert.equal(pcm48k.readInt16LE(4), 500);
  assert.equal(pcm48k.readInt16LE(6), 500);
  assert.equal(pcm48k.readInt16LE(8), 1000);
  assert.equal(pcm48k.readInt16LE(10), 1000);
});
