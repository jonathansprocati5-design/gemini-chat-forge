import assert from 'node:assert/strict';
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { buildSlashCommands } from '../src/commands.js';
import { GeminiAudioClient } from '../src/geminiAudio.js';
import {
  PREBUILT_VOICES,
  getStyleAutocompleteChoices,
  getVoiceAutocompleteChoices,
  loadSavedVoiceSettings,
  normalizeStyle,
  resolveVoiceName,
  saveVoiceSettings,
} from '../src/voiceCatalog.js';

test('voiceCatalog has all 30 prebuilt voices and resolves names & custom IDs', () => {
  assert.equal(PREBUILT_VOICES.length, 30);
  assert.equal(resolveVoiceName('kore'), 'Kore');
  assert.equal(resolveVoiceName('PUCK'), 'Puck');
  assert.equal(resolveVoiceName('voice_custom_123'), 'voice_custom_123');
  assert.equal(resolveVoiceName('invalid voice!'), null);

  assert.equal(normalizeStyle('neutro'), '');
  assert.equal(normalizeStyle('padrão'), '');
  assert.equal(normalizeStyle('animado e amigavel'), 'animado e amigavel');

  const voiceChoices = getVoiceAutocompleteChoices('fen');
  assert.ok(voiceChoices.some((c) => c.value === 'Fenrir'));

  const styleChoices = getStyleAutocompleteChoices('pirata dramatico');
  assert.equal(styleChoices[0].value, 'pirata dramatico');
});

test('voiceCatalog persists and reloads voice/style settings from disk', () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'gemini-voice-'));
  const file = path.join(tmpDir, 'voice-settings.json');
  try {
    saveVoiceSettings(file, { ttsVoice: 'Fenrir', ttsStyle: 'serio e dramatico' });
    const loaded = loadSavedVoiceSettings(file);
    assert.deepEqual(loaded, { ttsVoice: 'Fenrir', ttsStyle: 'serio e dramatico' });
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});

test('GeminiAudioClient sends speechMetadata.style on Gemini 3.8 TTS and falls back on 2.5 TTS', async () => {
  const capturedPayloads = [];
  const server = http.createServer((req, res) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      capturedPayloads.push(JSON.parse(Buffer.concat(chunks).toString('utf8')));
      const fakePcm = Buffer.alloc(16, 1).toString('base64');
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(
        JSON.stringify({
          candidates: [
            {
              content: {
                parts: [{ inlineData: { mimeType: 'audio/L16;codec=pcm;rate=24000', data: fakePcm } }],
              },
            },
          ],
        })
      );
    });
  });

  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const baseUrl = `http://127.0.0.1:${server.address().port}`;

  try {
    const client38 = new GeminiAudioClient({
      apiKey: 'fake',
      apiBaseUrl: baseUrl,
      ttsModel: 'gemini-3.8-flash-lite-tts',
      ttsVoice: 'Puck',
      ttsStyle: 'animado e amigavel',
    });
    await client38.synthesizeSpeech('Cuidado com a horda!');
    assert.equal(capturedPayloads[0].contents[0].parts[0].text, 'Cuidado com a horda!');
    assert.deepEqual(capturedPayloads[0].contents[0].parts[0].speechMetadata, { style: 'animado e amigavel' });
    assert.equal(
      capturedPayloads[0].generationConfig.speechConfig.voiceConfig.prebuiltVoiceConfig.voiceName,
      'Puck'
    );

    const client25 = new GeminiAudioClient({
      apiKey: 'fake',
      apiBaseUrl: baseUrl,
      ttsModel: 'gemini-2.5-flash-preview-tts',
      ttsVoice: 'Charon',
      ttsStyle: 'sussurrando',
    });
    await client25.synthesizeSpeech('Eles estao vindo.');
    assert.equal(capturedPayloads[1].contents[0].parts[0].speechMetadata, undefined);
    assert.ok(capturedPayloads[1].contents[0].parts[0].text.includes('sussurrando'));

    const commandNames = buildSlashCommands().map((c) => c.name);
    assert.ok(commandNames.includes('voice'));
  } finally {
    await new Promise((r) => server.close(r));
  }
});

test('GeminiAudioClient falls back through 3.8-flash-tts to gemini-2.5-flash-preview-tts when 3.8 models return HTTP 429', async () => {
  const hitModels = [];
  const server = http.createServer((req, res) => {
    hitModels.push(req.url);
    req.resume();
    req.on('end', () => {
      if (req.url.includes('gemini-3.8-flash')) {
        res.writeHead(429, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ error: { message: 'Quota exceeded on free tier' } }));
        return;
      }
      const fakePcm = Buffer.alloc(16, 2).toString('base64');
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(
        JSON.stringify({
          candidates: [
            {
              content: {
                parts: [{ inlineData: { mimeType: 'audio/L16;codec=pcm;rate=24000', data: fakePcm } }],
              },
            },
          ],
        })
      );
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
    });
    const wav = await client.synthesizeSpeech('Testando fallback');
    assert.ok(wav.length > 44);
    assert.equal(hitModels.length, 3);
    assert.ok(hitModels[0].includes('gemini-3.8-flash-lite-tts'));
    assert.ok(hitModels[1].includes('gemini-3.8-flash-tts'));
    assert.ok(hitModels[2].includes('gemini-2.5-flash-preview-tts'));
    assert.equal(client.getVoiceSettings().ttsModel, 'gemini-2.5-flash-preview-tts');

    // Second call must go straight to sticky fallback without retrying failed 3.8 models
    const wav2 = await client.synthesizeSpeech('Segunda chamada rapida');
    assert.ok(wav2.length > 44);
    assert.equal(hitModels.length, 4);
    assert.ok(hitModels[3].includes('gemini-2.5-flash-preview-tts'));
  } finally {
    await new Promise((r) => server.close(r));
  }
});

test('GeminiAudioClient sends MINIMAL thinkingConfig on STT, handles spaced VAZIO, and builds PTT commands/panel', async () => {
  const capturedBodies = [];
  let responseText = 'VAZ IO';
  const server = http.createServer((req, res) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      capturedBodies.push(JSON.parse(Buffer.concat(chunks).toString('utf8')));
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(
        JSON.stringify({
          candidates: [{ content: { parts: [{ text: responseText }] } }],
        })
      );
    });
  });

  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const baseUrl = `http://127.0.0.1:${server.address().port}`;
  try {
    const client = new GeminiAudioClient({
      apiKey: 'fake',
      apiBaseUrl: baseUrl,
      sttModel: 'gemini-3.5-flash-lite',
    });

    const empty = await client.transcribeAudio(Buffer.from('RIFFfake'), { wakeWordHint: ['gemini', 'gemino'] });
    assert.equal(empty, '');
    assert.deepEqual(capturedBodies[0].generationConfig.thinkingConfig, { thinkingLevel: 'MINIMAL' });
    assert.ok(capturedBodies[0].contents[0].parts[0].text.includes('gemini, gemino'));

    responseText = 'Como esta o TPS?';
    const text = await client.transcribeAudio(Buffer.from('RIFFfake'));
    assert.equal(text, 'Como esta o TPS?');

    const cmds = buildSlashCommands();
    const names = cmds.map((c) => c.name);
    assert.ok(names.includes('falar'));
    const voiceModeCmd = cmds.find((c) => c.name === 'voice-mode').toJSON();
    const choiceValues = voiceModeCmd.options[0].choices.map((ch) => ch.value);
    assert.deepEqual(choiceValues, ['ptt', 'wakeword', 'always']);
  } finally {
    await new Promise((r) => server.close(r));
  }
});

test('loadConfig defaults to ptt mode with faster silence cutoff and VoiceManager ignores unarmed speakers', async () => {
  const { loadConfig } = await import('../src/config.js');
  const { buildVoiceControlPanel, PANEL_BUTTON_IDS } = await import('../src/commands.js');
  const { VoiceManager } = await import('../src/voiceManager.js');

  const cfg = loadConfig({});
  assert.equal(cfg.voiceMode, 'ptt');
  assert.equal(cfg.voiceSilenceMs, 650);
  assert.equal(cfg.voiceDebugDrops, false);

  const panel = buildVoiceControlPanel().toJSON();
  assert.equal(panel.components.length, 5);
  assert.equal(panel.components[0].custom_id, PANEL_BUTTON_IDS.PTT_PUBLIC);

  let subscribeCalled = false;
  const vm = new VoiceManager({ config: cfg, audioClient: {}, bridgeClient: {} });
  const fakeSession = {
    guildId: 'g1',
    voiceChannel: { guild: { members: { cache: new Map() } } },
    connection: {
      receiver: {
        speaking: { users: new Set() },
        subscribe: () => {
          subscribeCalled = true;
          throw new Error('Should not subscribe for unarmed user in PTT mode');
        },
      },
    },
    player: { stop: () => {} },
    activeStreams: new Set(),
    armedListeners: new Map(),
    playbackQueue: [],
    isPlaying: false,
  };
  vm.sessions.set('g1', fakeSession);

  // Unarmed user speaking in PTT mode must be completely ignored without subscribing
  vm._handleUserSpeakingStart(fakeSession, 'user-casual');
  assert.equal(subscribeCalled, false);

  // Arming user adds them to armedListeners and disarmUser cleans up
  const armed = vm.armUserForSingleUtterance('g1', 'user-1', { visibility: 'PRIVATE', timeoutMs: 10000 });
  assert.equal(armed.armed, true);
  assert.equal(fakeSession.armedListeners.get('user-1').visibility, 'PRIVATE');
  assert.equal(vm.disarmUser('g1', 'user-1'), true);
  assert.equal(fakeSession.armedListeners.has('user-1'), false);
});

