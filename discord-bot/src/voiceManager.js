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
import { parseVoiceTranscript } from './wakeword.js';

/**
 * Manages Discord voice channel sessions: captures user speech with DAVE E2EE support,
 * transcribes via Gemini STT, checks wake-word, forwards to the Minecraft Forge bridge
 * (sharing memory, context, vision, and tools), and plays back Gemini TTS in the call.
 */
export class VoiceManager {
  constructor({ config, audioClient, bridgeClient }) {
    this.config = config;
    this.audioClient = audioClient;
    this.bridgeClient = bridgeClient;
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

  async join({ voiceChannel, textChannel }) {
    const guildId = voiceChannel.guild.id;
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
      console.error('[VoiceManager] Erro no player de audio:', err.message);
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
    decoder.on('error', () => {
      // Single corrupted UDP packet can happen in Discord voice; safely finalize
      finalize();
    });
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

    // Send text transcript/reply in DM (if private) or bound text channel (if public)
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

    // Speak the reply in the voice channel when public & TTS enabled
    if (this.ttsEnabled && parsed.visibility === 'PUBLIC') {
      try {
        const ttsWav = await this.audioClient.synthesizeSpeech(replyText);
        this.enqueueWavPlayback(session, ttsWav);
      } catch (err) {
        console.error('[VoiceManager] Falha no Gemini TTS (resposta enviada em texto):', err.message);
      }
    }
  }

  enqueueWavPlayback(session, wavBuffer) {
    session.playbackQueue.push(wavBuffer);
    if (!session.isPlaying) {
      this._drainPlaybackQueue(session);
    }
  }

  _drainPlaybackQueue(session) {
    if (session.isPlaying || session.playbackQueue.length === 0) {
      return;
    }
    const wavBuffer = session.playbackQueue.shift();
    session.isPlaying = true;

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
