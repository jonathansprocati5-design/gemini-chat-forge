import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { PassThrough } from 'node:stream';
import test from 'node:test';
import { buildSlashCommands } from '../src/commands.js';
import { parseMusicVoiceCommand } from '../src/musicIntent.js';
import { MusicManager, formatDuration, isHttpUrl } from '../src/musicManager.js';

function createMockProc(stdoutText, exitCode = 0) {
  const proc = new EventEmitter();
  proc.stdout = new PassThrough();
  proc.stderr = new PassThrough();
  proc.stdin = new PassThrough();
  proc.killed = false;
  proc.kill = () => {
    proc.killed = true;
  };
  queueMicrotask(() => {
    if (stdoutText) proc.stdout.end(stdoutText);
    else proc.stdout.end();
    proc.stderr.end();
    proc.emit('close', exitCode);
  });
  return proc;
}

test('parseMusicVoiceCommand recognizes play, pause, resume, skip, stop, volume, and nowplaying', () => {
  assert.deepEqual(parseMusicVoiceCommand('toca Linkin Park In The End'), {
    action: 'play',
    query: 'Linkin Park In The End',
  });
  assert.deepEqual(parseMusicVoiceCommand('coloca a música Sweet Child O Mine!'), {
    action: 'play',
    query: 'Sweet Child O Mine',
  });
  assert.deepEqual(parseMusicVoiceCommand('pausa a música'), { action: 'pause' });
  assert.deepEqual(parseMusicVoiceCommand('continua a musica'), { action: 'resume' });
  assert.deepEqual(parseMusicVoiceCommand('pula essa faixa'), { action: 'skip' });
  assert.deepEqual(parseMusicVoiceCommand('para a musica'), { action: 'stop' });
  assert.deepEqual(parseMusicVoiceCommand('aumenta o volume para 75%'), {
    action: 'volume',
    volume: 75,
  });
  assert.deepEqual(parseMusicVoiceCommand('qual música está tocando?'), {
    action: 'nowplaying',
  });
});

test('parseMusicVoiceCommand does not hijack Minecraft server commands or normal chat', () => {
  assert.equal(parseMusicVoiceCommand('coloca de dia'), null);
  assert.equal(parseMusicVoiceCommand('bota chuva'), null);
  assert.equal(parseMusicVoiceCommand('o que tem na minha tela?'), null);
  assert.equal(parseMusicVoiceCommand('qual a melhor arma do Cursed Walking?'), null);
});

test('MusicManager resolves search queries safely with -- separator and handles playlists', async () => {
  const spawnCalls = [];
  const mockSpawn = (bin, args) => {
    spawnCalls.push({ bin, args });
    const fakeJson = JSON.stringify({
      entries: [
        {
          id: 'abc123',
          title: 'In The End - Linkin Park',
          duration: 216,
          uploader: 'Linkin Park',
        },
      ],
    });
    return createMockProc(fakeJson, 0);
  };

  const mgr = new MusicManager({
    config: { ytdlpPath: 'yt-dlp', ffmpegPath: 'ffmpeg', musicDefaultVolume: 50 },
    spawnFn: mockSpawn,
  });

  const tracks = await mgr.resolveTracks('linkin park in the end', 'Jonathan');
  assert.equal(tracks.length, 1);
  assert.equal(tracks[0].title, 'In The End - Linkin Park');
  assert.equal(tracks[0].url, 'https://www.youtube.com/watch?v=abc123');
  assert.equal(tracks[0].duration, 216);

  // Verify argument isolation (`--` before target) prevents flag injection
  assert.equal(spawnCalls[0].bin, 'yt-dlp');
  const sepIndex = spawnCalls[0].args.indexOf('--');
  assert.ok(sepIndex >= 0);
  assert.equal(spawnCalls[0].args[sepIndex + 1], 'ytsearch1:linkin park in the end');
});

test('formatDuration, isHttpUrl, volume clamping, and slash command definitions work properly', () => {
  assert.equal(formatDuration(216), '3:36');
  assert.equal(formatDuration(3661), '1:01:01');
  assert.equal(formatDuration(0), 'ao vivo / desconhecida');

  assert.equal(isHttpUrl('https://youtu.be/dQw4w9WgXcQ'), true);
  assert.equal(isHttpUrl('linkin park'), false);

  const mgr = new MusicManager({ config: { musicDefaultVolume: 50 } });
  assert.equal(mgr.setVolume('guild-1', 200), 150);
  assert.equal(mgr.setVolume('guild-1', -10), 0);

  const commandNames = buildSlashCommands().map((c) => c.name);
  for (const required of ['join', 'leave', 'play', 'pause', 'resume', 'skip', 'stop', 'queue', 'volume']) {
    assert.ok(commandNames.includes(required), `Missing slash command /${required}`);
  }
});
