import assert from 'node:assert/strict';
import test from 'node:test';
import { parseDiscordTextTrigger, parseVoiceTranscript } from '../src/wakeword.js';

test('parseVoiceTranscript detects accented wake words and extracts prompt', () => {
  const res = parseVoiceTranscript('Ei Gêmini, o que tem na minha frente?', ['gemini'], 'wakeword');
  assert.equal(res.triggered, true);
  assert.equal(res.visibility, 'PUBLIC');
  assert.equal(res.prompt, 'o que tem na minha frente?');
});

test('parseVoiceTranscript ignores speech without wake word in wakeword mode', () => {
  const res = parseVoiceTranscript('Cuidado com o zumbi ali na direita!', ['gemini'], 'wakeword');
  assert.equal(res.triggered, false);
});

test('parseVoiceTranscript detects spoken private mode and always mode', () => {
  const priv = parseVoiceTranscript('Gemini no privado qual minha vida agora?', ['gemini'], 'wakeword');
  assert.equal(priv.triggered, true);
  assert.equal(priv.visibility, 'PRIVATE');
  assert.equal(priv.prompt, 'qual minha vida agora?');

  const always = parseVoiceTranscript('Quantos jogadores estao online?', ['gemini'], 'always');
  assert.equal(always.triggered, true);
  assert.equal(always.prompt, 'Quantos jogadores estao online?');

  const pttDirect = parseVoiceTranscript('Me conta uma piada curta', ['gemini'], 'ptt');
  assert.equal(pttDirect.triggered, true);
  assert.equal(pttDirect.prompt, 'Me conta uma piada curta');

  const pttWithWake = parseVoiceTranscript('Gemini, toca Linkin Park', ['gemini'], 'ptt');
  assert.equal(pttWithWake.triggered, true);
  assert.equal(pttWithWake.prompt, 'toca Linkin Park');

  const spacedEmpty = parseVoiceTranscript('VAZ IO', ['gemini'], 'ptt');
  assert.equal(spacedEmpty.triggered, false);
});

test('parseDiscordTextTrigger handles @gemini-public, @gemini-private, mentions, and auto-channel', () => {
  const pub = parseDiscordTextTrigger('@gemini-public analisa esse print', '12345');
  assert.deepEqual(pub, { triggered: true, prompt: 'analisa esse print', visibility: 'PUBLIC' });

  const priv = parseDiscordTextTrigger('@gemini-private: dica secreta', '12345');
  assert.deepEqual(priv, { triggered: true, prompt: 'dica secreta', visibility: 'PRIVATE' });

  const mention = parseDiscordTextTrigger('<@12345> olha minha tela', '12345');
  assert.deepEqual(mention, { triggered: true, prompt: 'olha minha tela', visibility: 'PUBLIC' });

  const auto = parseDiscordTextTrigger('o que e esse bloco?', '12345', true, false);
  assert.deepEqual(auto, { triggered: true, prompt: 'o que e esse bloco?', visibility: 'PUBLIC' });

  const ignored = parseDiscordTextTrigger('vamos lootear a cidade', '12345', false, false);
  assert.equal(ignored.triggered, false);
});
