import { spawn } from 'node:child_process';
import {
  AudioPlayerStatus,
  StreamType,
  createAudioPlayer,
  createAudioResource,
} from '@discordjs/voice';

const MAX_QUEUE_SIZE = 50;
const MAX_PLAYLIST_IMPORT = 20;

export function formatDuration(seconds) {
  const total = Math.max(0, Math.floor(Number(seconds) || 0));
  if (!total) return 'ao vivo / desconhecida';
  const hrs = Math.floor(total / 3600);
  const mins = Math.floor((total % 3600) / 60);
  const secs = total % 60;
  const pad = (n) => String(n).padStart(2, '0');
  return hrs > 0 ? `${hrs}:${pad(mins)}:${pad(secs)}` : `${mins}:${pad(secs)}`;
}

export function isHttpUrl(input) {
  return /^https?:\/\/\S+$/i.test(String(input || '').trim());
}

/**
 * Checks whether a binary exists and can be spawned cleanly (e.g. yt-dlp, ffmpeg).
 */
export function checkBinaryAvailable(binaryPath, versionArg = '--version') {
  return new Promise((resolve) => {
    try {
      const proc = spawn(binaryPath, [versionArg], {
        shell: false,
        stdio: ['ignore', 'pipe', 'pipe'],
      });
      let out = '';
      proc.stdout.on('data', (d) => {
        out += d.toString('utf8');
      });
      proc.on('error', () => resolve({ available: false, version: '' }));
      proc.on('close', (code) => {
        const firstLine = out.split(/\r?\n/)[0]?.trim() || '';
        resolve({ available: code === 0, version: firstLine });
      });
    } catch {
      resolve({ available: false, version: '' });
    }
  });
}

/**
 * Manages per-guild online music queues using yt-dlp (online search & extraction)
 * and ffmpeg (decoding to 48kHz stereo PCM with live volume control).
 * Cooperates cleanly with VoiceManager TTS playback by pausing and resuming seamlessly.
 */
export class MusicManager {
  constructor({ config, spawnFn = spawn }) {
    this.config = config;
    this.spawnFn = spawnFn;
    this.states = new Map(); // guildId -> musicState
  }

  getState(guildId) {
    return this.states.get(guildId) || null;
  }

  getOrCreateState(guildId, { connection, textChannel }) {
    let state = this.states.get(guildId);
    if (state) {
      state.connection = connection;
      if (textChannel) state.textChannel = textChannel;
      return state;
    }

    const player = createAudioPlayer();
    state = {
      guildId,
      connection,
      textChannel,
      player,
      queue: [],
      currentTrack: null,
      currentResource: null,
      activeProcesses: [],
      volumePercent: this.config.musicDefaultVolume ?? 50,
      pausedByUser: false,
      pausedForTts: false,
    };

    player.on(AudioPlayerStatus.Idle, () => {
      if (state.pausedForTts) return;
      this._killActiveProcesses(state);
      state.currentTrack = null;
      state.currentResource = null;
      state.pausedByUser = false;
      this._playNext(state).catch((err) => {
        console.error('[MusicManager] Erro ao avancar para a proxima musica:', err.message);
      });
    });

    player.on('error', (err) => {
      console.error('[MusicManager] Erro no player de musica:', err.message);
      this._killActiveProcesses(state);
      const failedTitle = state.currentTrack?.title || 'faixa';
      state.currentTrack = null;
      state.currentResource = null;
      if (state.textChannel) {
        state.textChannel
          .send(`⚠️ Erro ao reproduzir **${failedTitle}**, pulando para a proxima...`)
          .catch(() => {});
      }
      this._playNext(state).catch(() => {});
    });

    this.states.set(guildId, state);
    return state;
  }

  /**
   * Resolves a search query or URL via yt-dlp without using shell interpolation.
   *
   * @param {string} rawQuery
   * @param {string} requestedBy
   * @returns {Promise<Array<{ title: string, url: string, duration: number, uploader: string, requestedBy: string }>>}
   */
  resolveTracks(rawQuery, requestedBy) {
    const query = String(rawQuery || '').trim();
    if (!query) {
      return Promise.reject(new Error('Informe o nome da musica ou um link.'));
    }

    const target = isHttpUrl(query) ? query : `ytsearch1:${query}`;
    const args = [
      '--dump-single-json',
      '--flat-playlist',
      '--no-warnings',
      '--skip-download',
      '--playlist-end',
      String(MAX_PLAYLIST_IMPORT),
      '--',
      target,
    ];

    return new Promise((resolve, reject) => {
      const proc = this.spawnFn(this.config.ytdlpPath || 'yt-dlp', args, {
        shell: false,
        stdio: ['ignore', 'pipe', 'pipe'],
      });

      let stdout = '';
      let stderr = '';
      const timer = setTimeout(() => {
        try {
          proc.kill('SIGTERM');
        } catch {
          // ignore
        }
        reject(new Error('Tempo esgotado buscando a musica online (yt-dlp).'));
      }, 25_000);

      proc.stdout.on('data', (chunk) => {
        stdout += chunk.toString('utf8');
      });
      proc.stderr.on('data', (chunk) => {
        stderr += chunk.toString('utf8');
      });

      proc.on('error', (err) => {
        clearTimeout(timer);
        if (err.code === 'ENOENT') {
          reject(
            new Error(
              `Executavel '${this.config.ytdlpPath || 'yt-dlp'}' nao encontrado! Instale yt-dlp (Windows: winget install yt-dlp.yt-dlp) ou configure YTDLP_PATH no .env.`
            )
          );
        } else {
          reject(new Error(`Falha ao executar yt-dlp: ${err.message}`));
        }
      });

      proc.on('close', (code) => {
        clearTimeout(timer);
        if (code !== 0 || !stdout.trim()) {
          const detail = stderr.trim().split(/\r?\n/).slice(-2).join(' ');
          reject(new Error(`Nao foi possivel encontrar a musica online${detail ? `: ${detail}` : '.'}`));
          return;
        }

        try {
          const parsed = JSON.parse(stdout);
          const entries = Array.isArray(parsed.entries) ? parsed.entries : [parsed];
          const tracks = entries
            .filter(Boolean)
            .slice(0, MAX_PLAYLIST_IMPORT)
            .map((entry) => {
              const webpageUrl =
                entry.webpage_url ||
                (isHttpUrl(entry.url)
                  ? entry.url
                  : entry.id
                    ? `https://www.youtube.com/watch?v=${entry.id}`
                    : '');
              return {
                title: entry.title || 'Musica sem titulo',
                url: webpageUrl,
                duration: Number(entry.duration) || 0,
                uploader: entry.uploader || entry.channel || '',
                requestedBy,
              };
            })
            .filter((t) => Boolean(t.url));

          if (tracks.length === 0) {
            reject(new Error('Nenhuma musica encontrada para essa busca.'));
            return;
          }
          resolve(tracks);
        } catch (err) {
          reject(new Error(`Erro ao interpretar resultado da busca online: ${err.message}`));
        }
      });
    });
  }

  /**
   * Searches and queues one or more tracks for a guild, starting playback if idle.
   */
  async enqueue({ guildId, connection, textChannel, query, requestedBy, isTtsActive = false }) {
    const tracks = await this.resolveTracks(query, requestedBy);
    const state = this.getOrCreateState(guildId, { connection, textChannel });

    const remainingSpace = Math.max(0, MAX_QUEUE_SIZE - state.queue.length);
    if (remainingSpace === 0) {
      throw new Error(`A fila de musicas esta cheia (maximo ${MAX_QUEUE_SIZE} musicas).`);
    }

    const added = tracks.slice(0, remainingSpace);
    state.queue.push(...added);

    const startedImmediately = !state.currentTrack && !state.pausedForTts && !isTtsActive;
    if (startedImmediately) {
      await this._playNext(state);
    }

    return {
      added,
      startedImmediately,
      currentTrack: state.currentTrack,
      queueLength: state.queue.length,
    };
  }

  async _playNext(state) {
    if (state.pausedForTts) return;
    if (state.queue.length === 0) {
      state.currentTrack = null;
      state.currentResource = null;
      return;
    }

    const track = state.queue.shift();
    state.currentTrack = track;
    state.pausedByUser = false;

    const ytdlpBin = this.config.ytdlpPath || 'yt-dlp';
    const ffmpegBin = this.config.ffmpegPath || 'ffmpeg';

    const ytdlp = this.spawnFn(
      ytdlpBin,
      [
        '-f',
        'bestaudio/best',
        '--no-playlist',
        '--no-warnings',
        '--quiet',
        '-o',
        '-',
        '--',
        track.url,
      ],
      { shell: false, stdio: ['ignore', 'pipe', 'pipe'] }
    );

    const ffmpeg = this.spawnFn(
      ffmpegBin,
      [
        '-loglevel',
        'error',
        '-i',
        'pipe:0',
        '-vn',
        '-f',
        's16le',
        '-ar',
        '48000',
        '-ac',
        '2',
        'pipe:1',
      ],
      { shell: false, stdio: ['pipe', 'pipe', 'pipe'] }
    );

    state.activeProcesses = [ytdlp, ffmpeg];

    ytdlp.on('error', (err) => {
      console.error('[MusicManager] Erro no processo yt-dlp:', err.message);
      ffmpeg.stdin.destroy();
    });
    ffmpeg.on('error', (err) => {
      console.error('[MusicManager] Erro no processo ffmpeg:', err.message);
      if (err.code === 'ENOENT' && state.textChannel) {
        state.textChannel
          .send(
            `❌ Executavel \`${ffmpegBin}\` nao encontrado! Instale o FFmpeg (Windows: \`winget install Gyan.FFmpeg\`) ou configure \`FFMPEG_PATH\` no \`.env\`.`
          )
          .catch(() => {});
      }
      ytdlp.kill('SIGTERM');
    });

    ffmpeg.stdin.on('error', () => {
      // Ignore EPIPE when track is skipped/stopped early
    });
    ytdlp.stdout.on('error', () => {});
    ytdlp.stdout.pipe(ffmpeg.stdin);

    const resource = createAudioResource(ffmpeg.stdout, {
      inputType: StreamType.Raw,
      inlineVolume: true,
    });
    resource.volume?.setVolume(state.volumePercent / 100);
    state.currentResource = resource;

    state.connection.subscribe(state.player);
    state.player.play(resource);
  }

  /**
   * Called by VoiceManager right before Gemini speaks TTS in the voice channel.
   * Cleanly pauses active music without losing playback position.
   */
  pauseForTts(guildId) {
    const state = this.states.get(guildId);
    if (!state) return;
    state.pausedForTts = true;
    if (state.currentTrack && !state.pausedByUser) {
      state.player.pause(true);
    }
  }

  /**
   * Called by VoiceManager as soon as Gemini finishes speaking TTS.
   * Re-subscribes the music player and resumes right where it paused (or starts queued tracks).
   */
  resumeAfterTts(guildId) {
    const state = this.states.get(guildId);
    if (!state) return;
    state.pausedForTts = false;

    if (state.currentTrack) {
      state.connection.subscribe(state.player);
      if (!state.pausedByUser) {
        state.player.unpause();
      }
    } else if (state.queue.length > 0) {
      this._playNext(state).catch((err) => {
        console.error('[MusicManager] Erro ao retomar fila apos TTS:', err.message);
      });
    }
  }

  pause(guildId) {
    const state = this.states.get(guildId);
    if (!state || !state.currentTrack) return false;
    state.pausedByUser = true;
    return state.player.pause(true);
  }

  resume(guildId) {
    const state = this.states.get(guildId);
    if (!state || !state.currentTrack) return false;
    state.pausedByUser = false;
    if (!state.pausedForTts) {
      state.connection.subscribe(state.player);
      return state.player.unpause();
    }
    return true;
  }

  skip(guildId) {
    const state = this.states.get(guildId);
    if (!state || !state.currentTrack) return null;
    const skipped = state.currentTrack;
    state.pausedByUser = false;
    this._killActiveProcesses(state);
    state.player.stop(true);
    return skipped;
  }

  stop(guildId) {
    const state = this.states.get(guildId);
    if (!state) return false;
    const hadAnything = Boolean(state.currentTrack) || state.queue.length > 0;
    state.queue = [];
    state.currentTrack = null;
    state.currentResource = null;
    state.pausedByUser = false;
    this._killActiveProcesses(state);
    state.player.stop(true);
    return hadAnything;
  }

  setVolume(guildId, percent) {
    const clamped = Math.max(0, Math.min(150, Math.round(Number(percent) || 0)));
    const state = this.states.get(guildId);
    if (state) {
      state.volumePercent = clamped;
      state.currentResource?.volume?.setVolume(clamped / 100);
    }
    return clamped;
  }

  getQueueSnapshot(guildId) {
    const state = this.states.get(guildId);
    if (!state) {
      return {
        currentTrack: null,
        queue: [],
        volumePercent: this.config.musicDefaultVolume ?? 50,
        paused: false,
      };
    }
    return {
      currentTrack: state.currentTrack,
      queue: [...state.queue],
      volumePercent: state.volumePercent,
      paused: state.pausedByUser,
    };
  }

  cleanupGuild(guildId) {
    const state = this.states.get(guildId);
    if (!state) return;
    this.states.delete(guildId);
    state.queue = [];
    state.currentTrack = null;
    state.currentResource = null;
    this._killActiveProcesses(state);
    try {
      state.player.stop(true);
    } catch {
      // ignore
    }
  }

  cleanupAll() {
    for (const guildId of [...this.states.keys()]) {
      this.cleanupGuild(guildId);
    }
  }

  _killActiveProcesses(state) {
    for (const proc of state.activeProcesses) {
      try {
        if (!proc.killed) {
          proc.kill('SIGTERM');
        }
      } catch {
        // ignore
      }
    }
    state.activeProcesses = [];
  }
}
