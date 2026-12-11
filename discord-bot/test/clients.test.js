import assert from 'node:assert/strict';
import http from 'node:http';
import test from 'node:test';
import { isWavBuffer } from '../src/audio.js';
import { BridgeClient } from '../src/bridgeClient.js';
import { GeminiAudioClient } from '../src/geminiAudio.js';

function startMockServer(handler) {
  return new Promise((resolve) => {
    const server = http.createServer(handler);
    server.listen(0, '127.0.0.1', () => {
      const addr = server.address();
      resolve({
        url: `http://127.0.0.1:${addr.port}`,
        close: () => new Promise((res) => server.close(res)),
      });
    });
  });
}

test('BridgeClient sends Bearer auth and image attachments to Forge bridge', async () => {
  let lastAuth = '';
  let lastBody = null;

  const mock = await startMockServer((req, res) => {
    lastAuth = req.headers.authorization || '';
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      lastBody = chunks.length ? JSON.parse(Buffer.concat(chunks).toString('utf8')) : null;
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(
        JSON.stringify({
          success: true,
          reply: 'Voce esta segurando uma AK-47!',
          linkedMinecraftName: 'JonathanMC',
          playerOnline: true,
        })
      );
    });
  });

  try {
    const client = new BridgeClient({ bridgeUrl: mock.url, bridgeToken: 'secret-token-123' });
    const out = await client.chat({
      prompt: 'O que e isso no print?',
      discordUserId: '42',
      discordUsername: 'Jonathan',
      visibility: 'PUBLIC',
      source: 'discord_chat',
      attachments: [{ mimeType: 'image/png', data: 'AQID', displayName: 'print.png' }],
    });

    assert.equal(lastAuth, 'Bearer secret-token-123');
    assert.equal(lastBody.attachments.length, 1);
    assert.equal(lastBody.attachments[0].mimeType, 'image/png');
    assert.equal(out.success, true);
    assert.equal(out.reply, 'Voce esta segurando uma AK-47!');
  } finally {
    await mock.close();
  }
});

test('GeminiAudioClient transcribes WAV audio and synthesizes TTS WAV output', async () => {
  const mock = await startMockServer((req, res) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      const body = JSON.parse(Buffer.concat(chunks).toString('utf8'));
      res.writeHead(200, { 'Content-Type': 'application/json' });

      if (req.url.includes('gemini-3.5-flash-lite:generateContent')) {
        assert.equal(body.contents[0].parts[1].inlineData.mimeType, 'audio/wav');
        res.end(
          JSON.stringify({
            candidates: [{ content: { parts: [{ text: 'Gemini, como esta o TPS?' }] } }],
          })
        );
        return;
      }

      if (req.url.includes('gemini-3.8-flash-lite-tts:generateContent')) {
        assert.deepEqual(body.generationConfig.responseModalities, ['AUDIO']);
        const fakePcm = Buffer.alloc(16, 1).toString('base64');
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
        return;
      }

      res.writeHead(404);
      res.end();
    });
  });

  try {
    const audioClient = new GeminiAudioClient({
      apiKey: 'fake-api-key',
      apiBaseUrl: mock.url,
      sttModel: 'gemini-3.5-flash-lite',
      ttsModel: 'gemini-3.8-flash-lite-tts',
      ttsVoice: 'Kore',
    });

    const transcript = await audioClient.transcribeAudio(Buffer.from('RIFFfake'));
    assert.equal(transcript, 'Gemini, como esta o TPS?');

    const ttsWav = await audioClient.synthesizeSpeech('O servidor esta a 20 TPS!');
    assert.equal(isWavBuffer(ttsWav), true);
    assert.equal(ttsWav.readUInt32LE(24), 24000);
  } finally {
    await mock.close();
  }
});
