import assert from 'node:assert/strict';
import http from 'node:http';
import test from 'node:test';
import { ActionPoller } from '../src/actionPoller.js';
import { StreamingPcmUpsampler, pcmToWav, stripWavHeaderIfPresent } from '../src/audio.js';
import { GeminiAudioClient } from '../src/geminiAudio.js';
import { startLocalHotkeyServer } from '../src/hotkeyServer.js';
import { VoiceManager } from '../src/voiceManager.js';

test('StreamingPcmUpsampler converts 24kHz mono chunks to 48kHz stereo seamlessly across boundaries', () => {
  const upsampler = new StreamingPcmUpsampler(24000, 1);

  const chunk1 = Buffer.alloc(6); // 3 mono samples: 1000, 2000, 3000
  chunk1.writeInt16LE(1000, 0);
  chunk1.writeInt16LE(2000, 2);
  chunk1.writeInt16LE(3000, 4);

  const chunk2 = Buffer.alloc(4); // 2 mono samples: 4000, 5000
  chunk2.writeInt16LE(4000, 0);
  chunk2.writeInt16LE(5000, 2);

  const out1 = upsampler.push(chunk1);
  const out2 = upsampler.push(chunk2);
  const tail = upsampler.flush();

  assert.equal(out1.length, (3 * 2 - 1) * 4); // 20 bytes
  assert.equal(out2.length, 2 * 2 * 4); // 16 bytes
  assert.equal(tail.length, 4); // 4 bytes -> total 40 bytes (5 * 2 * 4)
  // First stereo frame of chunk2 interpolates between prevSample (3000) and curr (4000) = 3500
  assert.equal(out2.readInt16LE(0), 3500);
  assert.equal(out2.readInt16LE(2), 3500);
  assert.equal(out2.readInt16LE(4), 4000);
  assert.equal(out2.readInt16LE(6), 4000);

  // stripWavHeaderIfPresent handles both WAV-prefixed and raw PCM chunks
  const wavChunk = pcmToWav(chunk1, 24000, 1);
  const stripped = stripWavHeaderIfPresent(wavChunk);
  assert.equal(stripped.hadWavHeader, true);
  assert.equal(stripped.sampleRate, 24000);
  assert.equal(stripped.pcmData.length, 6);

  const rawStripped = stripWavHeaderIfPresent(chunk1, 24000, 1);
  assert.equal(rawStripped.hadWavHeader, false);
  assert.equal(rawStripped.pcmData.length, 6);
});

test('GeminiAudioClient.streamSpeech parses incremental SSE PCM audio chunks with sticky model fallback', async () => {
  const hitUrls = [];
  const server = http.createServer((req, res) => {
    hitUrls.push(req.url);
    req.resume();
    req.on('end', () => {
      if (req.url.includes('gemini-3.8-flash-lite-tts:streamGenerateContent')) {
        res.writeHead(429, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ error: { message: 'rate limit' } }));
        return;
      }
      res.writeHead(200, { 'Content-Type': 'text/event-stream' });
      const pcmA = Buffer.alloc(16, 1).toString('base64');
      const pcmB = Buffer.alloc(24, 2).toString('base64');
      const ev1 = JSON.stringify({
        candidates: [{ content: { parts: [{ inlineData: { mimeType: 'audio/l16;rate=24000', data: pcmA } }] } }],
      });
      const ev2 = JSON.stringify({
        candidates: [{ content: { parts: [{ inlineData: { mimeType: 'audio/l16;rate=24000', data: pcmB } }] } }],
      });
      res.write(`data: ${ev1}\n\n`);
      res.write(`data: ${ev2}\n\n`);
      res.end();
    });
  });

  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const baseUrl = `http://127.0.0.1:${server.address().port}`;
  try {
    const client = new GeminiAudioClient({
      apiKey: 'fake',
      apiBaseUrl: baseUrl,
      ttsModel: 'gemini-3.8-flash-lite-tts',
      ttsVoice: 'Kore',
      ttsStyle: 'animado',
      ttsStreaming: true,
    });

    const received = [];
    const stats = await client.streamSpeech('Oi pessoal!', {
      onPcmChunk: (buf, rate, ch) => received.push({ len: buf.length, rate, ch }),
    });

    assert.equal(stats.streamed, true);
    assert.equal(stats.model, 'gemini-3.8-flash-tts');
    assert.equal(stats.totalPcmBytes, 40);
    assert.deepEqual(received, [
      { len: 16, rate: 24000, ch: 1 },
      { len: 24, rate: 24000, ch: 1 },
    ]);
    // Sticky fallback switched activeTtsModel to gemini-3.8-flash-tts
    assert.equal(client.getVoiceSettings().ttsModel, 'gemini-3.8-flash-tts');
    assert.equal(hitUrls.length, 2);
  } finally {
    await new Promise((r) => server.close(r));
  }
});

test('ActionPoller handles arm_ptt and discord_music from Minecraft and reports result back', async () => {
  const reportedResults = [];
  const fakeBridge = {
    reportActionResult: async (r) => {
      reportedResults.push(r);
      return true;
    },
  };

  const fakeSession = {
    guildId: 'g1',
    voiceChannel: { id: 'vc1', name: 'Geral', members: new Map([['u1', { id: 'u1', user: { bot: false } }]]) },
    textChannel: { send: async () => {} },
    connection: { receiver: { speaking: { users: new Set() } } },
    player: { stop: () => {} },
    activeStreams: new Set(),
    armedListeners: new Map(),
    playbackQueue: [],
    isPlaying: false,
  };

  const vm = new VoiceManager({
    config: { voiceMode: 'ptt', ttsEnabled: true, voicePttTimeoutMs: 15000 },
    audioClient: {},
    bridgeClient: fakeBridge,
  });
  vm.sessions.set('g1', fakeSession);
  vm.lastActiveGuildId = 'g1';

  const fakeMusic = {
    enqueue: async ({ query }) => ({
      added: [{ title: `Track: ${query}`, url: 'https://youtu.be/test', duration: 215 }],
      startedImmediately: true,
      queueLength: 0,
    }),
    pause: () => true,
    skip: () => ({ title: 'Old Song' }),
  };

  const poller = new ActionPoller({
    client: { guilds: { cache: new Map() } },
    bridgeClient: fakeBridge,
    voiceManager: vm,
    musicManager: fakeMusic,
    config: { voicePttTimeoutMs: 15000 },
  });

  // 1) arm_ptt from Minecraft F8 keybind
  const pttRes = await poller._handleAction({
    id: 'act-1',
    type: 'arm_ptt',
    payload: { discordUserId: 'u1', visibility: 'PUBLIC' },
  });
  assert.equal(pttRes.ok, true);
  assert.equal(fakeSession.armedListeners.has('u1'), true);
  vm.disarmUser('g1', 'u1');

  // 2) discord_music play from Minecraft chat / Gemini tool
  const playRes = await poller._handleAction({
    id: 'act-2',
    type: 'discord_music',
    payload: { action: 'play', query: 'Linkin Park In The End', requestedBy: 'Thiago' },
  });
  assert.equal(playRes.ok, true);
  assert.ok(playRes.message.includes('Track: Linkin Park In The End'));
  assert.equal(reportedResults.length, 2);
  assert.equal(reportedResults[1].id, 'act-2');
  assert.equal(reportedResults[1].ok, true);
});

test('startLocalHotkeyServer arms default PTT user and handles /stop-tts on loopback HTTP', async () => {
  const vm = new VoiceManager({
    config: { voiceMode: 'ptt', ttsEnabled: true, voicePttTimeoutMs: 12000, hotkeyDiscordUserId: '' },
    audioClient: {},
    bridgeClient: {},
  });
  const fakeSession = {
    guildId: 'g1',
    voiceChannel: {
      id: 'vc1',
      name: 'Geral',
      members: new Map([['u-solo', { id: 'u-solo', user: { bot: false } }]]),
    },
    connection: { receiver: { speaking: { users: new Set() } } },
    player: { stop: () => {} },
    activeStreams: new Set(),
    armedListeners: new Map(),
    playbackQueue: [],
    isPlaying: true,
  };
  vm.sessions.set('g1', fakeSession);
  vm.lastActiveGuildId = 'g1';

  // Use ephemeral port via custom listen test
  const server = startLocalHotkeyServer({
    port: 25689,
    voiceManager: vm,
    config: { voicePttTimeoutMs: 12000 },
  });
  await new Promise((r) => (server.listening ? r() : server.once('listening', r)));

  try {
    const resPtt = await fetch('http://127.0.0.1:25689/ptt', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ visibility: 'PUBLIC' }),
    });
    const bodyPtt = await resPtt.json();
    assert.equal(resPtt.status, 200);
    assert.equal(bodyPtt.ok, true);
    assert.equal(bodyPtt.userId, 'u-solo');
    assert.equal(fakeSession.armedListeners.has('u-solo'), true);

    const resStop = await fetch('http://127.0.0.1:25689/stop-tts', { method: 'POST' });
    const bodyStop = await resStop.json();
    assert.equal(bodyStop.ok, true);
    assert.equal(bodyStop.stopped, true);
  } finally {
    vm.disarmUser('g1', 'u-solo');
    await new Promise((r) => server.close(r));
  }
});
