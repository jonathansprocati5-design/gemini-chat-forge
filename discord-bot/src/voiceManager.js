import { Readable } from 'node:stream';
import {
  AudioPlayerStatus,
  EndBehaviorType,
  StreamType,
  VoiceConnectionStatus,
  createAudioPlayer,
  createAudioResource,
  entersState,
  joinVoiceChannel,
} from '@discordjs/voice';
import prism from 'prism-media';
import { computeRms16, downsample48kStereoTo16kMono, pcmToWav, wavToPcm48kStereo } from './audio.js';
import { parseMusicVoiceCommand } from './musicIntent.js';
import { formatDuration } from './musicManager.js';
import { parseVoiceTranscript } from './wakeword.js';

/**
 * Manages Discord voice channel sessions: captures user speech with DAVE E2EE support,
 * transcribes via Gemini STT, handles direct voice music commands or forwards prompts
 * to the Minecraft Forge bridge, and plays back Gemini TTS while cleanly pausing/resuming music.
 */
export class VoiceManager {
  constructor({ config, audioClient, bridgeClient, musicManager = null }) {
    this.config = config;
    this.audioClient = audioClient;
    this.bridgeClient = bridgeClient;
    this.musicManager = musicManager;
    this.sessions = new Map(); // guildId -> session
    this.voiceMode = config.voiceMode;
    this.ttsEnabled = config.ttsEnabled;
  }

  setVoiceMode(mode) {
    this.voiceMode = mode === 'always' ? 'always' : 'wakeword';
  }

  setTtsEnabled(enabled) {
    this.ttsEnabled = Boolean(enabled);
  }

  getSession(guildId) {
    return this.sessions.get(guildId) || null;
  }

  isTtsActive(guildId) {
    const session = this.sessions.get(guildId);
    return Boolean(session && (session.isPlaying || session.playbackQueue.length > 0));
  }

  async join({ voiceChannel, textChannel }) {
    const guildId = voiceChannel.guild.id;
    const existing = this.sessions.get(guildId);
    if (existing && existing.voiceChannel.id === voiceChannel.id) {
      if (textChannel) existing.textChannel = textChannel;
      return existing;
    }

    this.leave(guildId);

    const connection = joinVoiceChannel({
      channelId: voiceChannel.id,
      guildId,
      adapterCreator: voiceChannel.guild.voiceAdapterCreator,
      selfDeaf: false,
      selfMute: false,
    });

    await entersState(connection, VoiceConnectionStatus.Ready, 20_000);

    const player = createAudioPlayer();
    connection.subscribe(player);

    const session = {
      guildId,
      voiceChannel,
      textChannel,
      connection,
      player,
      activeStreams: new Set(),
      playbackQueue: [],
      isPlaying: false,
    };

    player.on(AudioPlayerStatus.Idle, () => {
      session.isPlaying = false;
      this._drainPlaybackQueue(session);
    });

    player.on('error', (err) => {
      console.error('[VoiceManager] Erro no player de voz TTS:', err.message);
      session.isPlaying = false;
      this._drainPlaybackQueue(session);
    });

    connection.on(VoiceConnectionStatus.Disconnected, async () => {
      try {
        await Promise.race([
          entersState(connection, VoiceConnectionStatus.Signalling, 5_000),
          entersState(connection, VoiceConnectionStatus.Connecting, 5_000),
        ]);
      } catch {
        this.leave(guildId);
      }
    });

    connection.receiver.speaking.on('start', (userId) => {
      this._handleUserSpeakingStart(session, userId);
    });

    this.sessions.set(guildId, session);
    return session;
  }

  leave(guildId) {
    const session = this.sessions.get(guildId);
    this.musicManager?.cleanupGuild(guildId);
    if (!session) return false;
    this.sessions.delete(guildId);
    try {
      session.player.stop(true);
    } catch {
      // ignore
    }
    try {
      session.connection.destroy();
    } catch {
      // ignore
    }
    return true;
  }

  leaveAll() {
    for (const guildId of [...this.sessions.keys()]) {
      this.leave(guildId);
    }
    this.musicManager?.cleanupAll();
  }

  _handleUserSpeakingStart(session, userId) {
    if (session.activeStreams.has(userId)) {
      return;
    }

    const member = session.voiceChannel.guild.members.cache.get(userId);
    if (member?.user?.bot) {
      return;
    }

    session.activeStreams.add(userId);
    const opusStream = session.connection.receiver.subscribe(userId, {
      end: {
        behavior: EndBehaviorType.AfterSilence,
        duration: this.config.voiceSilenceMs,
      },
    });

    const decoder = new prism.opus.Decoder({
      rate: 48000,
      channels: 2,
      frameSize: 960,
    });

    const pcmChunks = [];
    let totalBytes = 0;
    const maxBytes = Math.floor((this.config.voiceMaxSpeechMs / 1000) * 48000 * 2 * 2);
    let finished = false;

    const finalize = () => {
      if (finished) return;
      finished = true;
      session.activeStreams.delete(userId);
      try {
        opusStream.destroy();
        decoder.destroy();
      } catch {
        // ignore
      }

      if (totalBytes === 0) return;
      const fullPcm48k = Buffer.concat(pcmChunks, totalBytes);
      const durationMs = (fullPcm48k.length / (48000 * 2 * 2)) * 1000;
      if (durationMs < this.config.voiceMinSpeechMs) {
        return;
      }

      const pcm16kMono = downsample48kStereoTo16kMono(fullPcm48k);
      const rms = computeRms16(pcm16kMono);
      if (rms < this.config.voiceMinRms) {
        return;
      }

      const wavBuffer = pcmToWav(pcm16kMono, 16000, 1);
      this._processSpokenUtterance(session, userId, wavBuffer).catch((err) => {
        console.error('[VoiceManager] Erro ao processar fala:', err.message);
      });
    };

    decoder.on('data', (chunk) => {
      if (totalBytes + chunk.length > maxBytes) {
        finalize();
        return;
      }
      pcmChunks.push(chunk);
      totalBytes += chunk.length;
    });

    opusStream.on('error', () => finalize());
    decoder.on('error', () => finalize());
    decoder.on('end', finalize);
    opusStream.on('end', finalize);

    opusStream.pipe(decoder);
  }

  async _processSpokenUtterance(session, userId, wavBuffer) {
    const transcript = await this.audioClient.transcribeAudio(wavBuffer);
    if (!transcript) {
      return;
    }

    const parsed = parseVoiceTranscript(transcript, this.config.wakeWords, this.voiceMode);
    if (!parsed.triggered) {
      return;
    }

    const member = await session.voiceChannel.guild.members.fetch(userId).catch(() => null);
    const username = member?.displayName || member?.user?.username || userId;
    console.log(`[Voice] ${username} (${parsed.visibility}): ${parsed.prompt}`);

    // Direct voice music controls (e.g. "Gemini, toca...", "Gemini, pausa", "Gemini, pula")
    if (this.musicManager && this.config.musicVoiceCommands !== false) {
      const musicCmd = parseMusicVoiceCommand(parsed.prompt);
      if (musicCmd) {
        await this._handleVoiceMusicCommand(session, username, musicCmd);
        return;
      }
    }

    const result = await this.bridgeClient.chat({
      prompt: parsed.prompt,
      discordUserId: userId,
      discordUsername: username,
      visibility: parsed.visibility,
      source: 'discord_voice',
    });

    if (!result.success) {
      const errMsg = `[Gemini Voz] ${result.error || 'Erro ao consultar o servidor Minecraft.'}`;
      if (session.textChannel) {
        await session.textChannel.send(errMsg).catch(() => {});
      }
      return;
    }

    const replyText = result.reply || '';
    if (!replyText) return;

    if (parsed.visibility === 'PRIVATE' && member?.user) {
      await member.user
        .send(`🎙️ **Você (voz privada):** ${parsed.prompt}\n✨ **Gemini:** ${replyText.slice(0, 1800)}`)
        .catch(() => {});
    } else if (session.textChannel) {
      const mcTag = result.linkedMinecraftName ? ` (${result.linkedMinecraftName})` : '';
      await session.textChannel
        .send(`🎙️ **${username}${mcTag}:** ${parsed.prompt}\n✨ **Gemini:** ${replyText.slice(0, 1800)}`)
        .catch(() => {});
    }

    if (this.ttsEnabled && parsed.visibility === 'PUBLIC') {
      await this.speakText(session, replyText);
    }
  }

  async _handleVoiceMusicCommand(session, username, cmd) {
    const guildId = session.guildId;
    const sendText = (msg) => session.textChannel?.send(msg).catch(() => {});

    try {
      if (cmd.action === 'play') {
        await sendText(`🔎 **${username}** pediu por voz: \`${cmd.query}\`...`);
        const res = await this.musicManager.enqueue({
          guildId,
          connection: session.connection,
          textChannel: session.textChannel,
          query: cmd.query,
          requestedBy: username,
          isTtsActive: this.isTtsActive(guildId),
        });
        const first = res.added[0];
        if (res.startedImmediately) {
          await sendText(`🎵 Tocando agora: **${first.title}** (${formatDuration(first.duration)})`);
        } else {
          await sendText(`➕ Adicionada na fila (#${res.queueLength}): **${first.title}**`);
        }
        return;
      }

      if (cmd.action === 'pause') {
        const ok = this.musicManager.pause(guildId);
        await sendText(ok ? `⏸️ **${username}** pausou a musica por voz.` : 'Nenhuma musica tocando para pausar.');
        return;
      }

      if (cmd.action === 'resume') {
        const ok = this.musicManager.resume(guildId);
        await sendText(ok ? `▶️ **${username}** retomou a musica por voz.` : 'Nenhuma musica pausada.');
        return;
      }

      if (cmd.action === 'skip') {
        const skipped = this.musicManager.skip(guildId);
        await sendText(skipped ? `⏭️ **${username}** pulou **${skipped.title}**.` : 'Nenhuma musica tocando para pular.');
        return;
      }

      if (cmd.action === 'stop') {
        const stopped = this.musicManager.stop(guildId);
        await sendText(stopped ? `⏹️ **${username}** parou a musica e limpou a fila.` : 'Nenhuma musica tocando.');
        return;
      }

      if (cmd.action === 'volume') {
        const vol = this.musicManager.setVolume(guildId, cmd.volume);
        await sendText(`🔊 **${username}** ajustou o volume da musica para **${vol}%**.`);
        return;
      }

      if (cmd.action === 'nowplaying') {
        const snap = this.musicManager.getQueueSnapshot(guildId);
        const msg = snap.currentTrack
          ? `🎵 Tocando agora: **${snap.currentTrack.title}** (${formatDuration(snap.currentTrack.duration)}) | Fila: ${snap.queue.length} | Volume: ${snap.volumePercent}%`
          : 'Nenhuma musica tocando no momento.';
        await sendText(msg);
        if (this.ttsEnabled) {
          await this.speakText(
            session,
            snap.currentTrack ? `Está tocando ${snap.currentTrack.title}.` : 'Não há nenhuma música tocando agora.'
          );
        }
      }
    } catch (err) {
      await sendText(`❌ [Musica] ${err.message}`);
    }
  }

  async speakText(session, text) {
    try {
      const ttsWav = await this.audioClient.synthesizeSpeech(text);
      this.enqueueWavPlayback(session, ttsWav);
    } catch (err) {
      console.error('[VoiceManager] Falha no Gemini TTS (resposta enviada em texto):', err.message);
    }
  }

  enqueueWavPlayback(session, wavBuffer) {
    session.playbackQueue.push(wavBuffer);
    if (!session.isPlaying) {
      this._drainPlaybackQueue(session);
    }
  }

  _drainPlaybackQueue(session) {
    if (session.isPlaying) {
      return;
    }
    if (session.playbackQueue.length === 0) {
      // Resume background music right where it paused once Gemini finishes speaking
      this.musicManager?.resumeAfterTts(session.guildId);
      return;
    }

    const wavBuffer = session.playbackQueue.shift();
    session.isPlaying = true;

    // Pause active music cleanly and switch subscription to the TTS player
    this.musicManager?.pauseForTts(session.guildId);
    session.connection.subscribe(session.player);

    try {
      const pcm48kStereo = wavToPcm48kStereo(wavBuffer);
      const resource = createAudioResource(Readable.from([pcm48kStereo]), {
        inputType: StreamType.Raw,
      });
      session.player.play(resource);
    } catch (err) {
      console.error('[VoiceManager] Erro ao decodificar WAV TTS para reproducao:', err.message);
      session.isPlaying = false;
      this._drainPlaybackQueue(session);
    }
  }
}
