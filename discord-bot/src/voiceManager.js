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
import OpusScript from 'opusscript';
import { computeRms16, downsample48kStereoTo16kMono, pcmToWav, wavToPcm48kStereo } from './audio.js';
import { parseMusicVoiceCommand } from './musicIntent.js';
import { formatDuration } from './musicManager.js';
import { parseVoiceTranscript } from './wakeword.js';

// 200ms of 48kHz 16-bit stereo silence used to prime Discord's UDP receive pipeline on join
const PRIMING_SILENCE_PCM = Buffer.alloc(48000 * 2 * 2 * 0.2);

/**
 * Manages Discord voice channel sessions: primes UDP receive on join, captures user speech
 * with resilient per-packet Opus decoding and DAVE E2EE support, transcribes via Gemini STT,
 * handles direct voice music commands or forwards prompts to the Minecraft Forge bridge,
 * and plays back Gemini TTS while cleanly pausing/resuming music.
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
    this.wakeWords = [...(config.wakeWords || ['gemini', 'gemino'])];
  }

  addWakeWord(word) {
    const cleaned = String(word || '').trim().toLowerCase();
    if (cleaned && cleaned.length >= 3 && !this.wakeWords.includes(cleaned)) {
      this.wakeWords.push(cleaned);
    }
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
      daveEncryption: true,
    });

    connection.on('debug', (msg) => {
      if (/DAVE|decrypt|fail|error|transition/i.test(msg)) {
        console.log(`[Voice Debug] ${msg}`);
      }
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

    // Prime Discord's UDP voice receive stream by playing a tiny 200ms silence frame
    try {
      session.isPlaying = true;
      const silenceResource = createAudioResource(Readable.from([PRIMING_SILENCE_PCM]), {
        inputType: StreamType.Raw,
      });
      player.play(silenceResource);
      console.log(
        `[Voice] Conectado em "${voiceChannel.name}" (modo=${this.voiceMode}, palavras-chave=[${this.wakeWords.join(', ')}], TTS=${this.ttsEnabled ? 'ON' : 'OFF'}).`
      );
    } catch (err) {
      session.isPlaying = false;
      console.warn('[Voice] Aviso ao enviar silence frame inicial:', err.message);
    }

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

    const speakerLabel = member?.displayName || member?.user?.username || userId;
    console.log(`[Voice] Capturando audio de ${speakerLabel}...`);

    session.activeStreams.add(userId);
    const opusStream = session.connection.receiver.subscribe(userId, {
      end: {
        behavior: EndBehaviorType.AfterSilence,
        duration: this.config.voiceSilenceMs,
      },
    });

    const opusDecoder = new OpusScript(48000, 2, OpusScript.Application.AUDIO);
    const pcmChunks = [];
    let totalBytes = 0;
    let packetErrors = 0;
    const maxBytes = Math.floor((this.config.voiceMaxSpeechMs / 1000) * 48000 * 2 * 2);
    let finished = false;

    const finalize = (reason = 'end') => {
      if (finished) return;
      finished = true;
      session.activeStreams.delete(userId);
      try {
        opusStream.destroy();
      } catch {
        // ignore
      }
      try {
        opusDecoder.delete();
      } catch {
        // ignore
      }

      if (totalBytes === 0) {
        console.log(
          `[Voice] Nenhum audio decodificado de ${speakerLabel} (motivo=${reason}, errosPacote=${packetErrors}).`
        );
        return;
      }

      const fullPcm48k = Buffer.concat(pcmChunks, totalBytes);
      const durationMs = Math.round((fullPcm48k.length / (48000 * 2 * 2)) * 1000);
      if (durationMs < this.config.voiceMinSpeechMs) {
        console.log(
          `[Voice] Audio curto de ${speakerLabel} descartado (${durationMs}ms < ${this.config.voiceMinSpeechMs}ms).`
        );
        return;
      }

      const pcm16kMono = downsample48kStereoTo16kMono(fullPcm48k);
      const rms = Math.round(computeRms16(pcm16kMono));
      if (rms < this.config.voiceMinRms) {
        console.log(
          `[Voice] Audio baixo de ${speakerLabel} descartado (rms=${rms} < ${this.config.voiceMinRms}). Dica: diminua VOICE_MIN_RMS no .env.`
        );
        return;
      }

      console.log(`[Voice] Enviando fala de ${speakerLabel} para STT (${durationMs}ms, rms=${rms})...`);
      const wavBuffer = pcmToWav(pcm16kMono, 16000, 1);
      this._processSpokenUtterance(session, userId, speakerLabel, wavBuffer).catch((err) => {
        console.error(`[VoiceManager] Erro ao processar fala de ${speakerLabel}:`, err.message);
      });
    };

    opusStream.on('data', (opusPacket) => {
      try {
        const pcm = opusDecoder.decode(opusPacket);
        if (!pcm || pcm.length === 0) return;
        if (totalBytes + pcm.length > maxBytes) {
          finalize('max_duration');
          return;
        }
        pcmChunks.push(pcm);
        totalBytes += pcm.length;
      } catch {
        // Skip single corrupted/DAVE-transition packet instead of aborting the whole sentence
        packetErrors++;
      }
    });

    opusStream.on('error', (err) => {
      console.warn(`[Voice] Erro no stream de audio de ${speakerLabel}: ${err.message}`);
      finalize('stream_error');
    });
    opusStream.on('end', () => finalize('silence'));
    opusStream.on('close', () => finalize('close'));
  }

  async _processSpokenUtterance(session, userId, speakerLabel, wavBuffer) {
    const transcript = await this.audioClient.transcribeAudio(wavBuffer);
    if (!transcript) {
      console.log(`[Voice STT] Audio de ${speakerLabel} transcrito como vazio/ruido.`);
      return;
    }

    console.log(`[Voice STT] ${speakerLabel} disse: "${transcript}"`);
    const parsed = parseVoiceTranscript(transcript, this.wakeWords, this.voiceMode);
    if (!parsed.triggered) {
      console.log(
        `[Voice] Ignorado (modo=wakeword, diga uma das palavras [${this.wakeWords.join(', ')}] ou use /voice-mode always).`
      );
      return;
    }

    const member = await session.voiceChannel.guild.members.fetch(userId).catch(() => null);
    const username = member?.displayName || member?.user?.username || speakerLabel;
    console.log(`[Voice] Acionado por ${username} (${parsed.visibility}): ${parsed.prompt}`);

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
      console.warn(errMsg);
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
      if (session.textChannel) {
        await session.textChannel
          .send(`⚠️ [Gemini TTS] Nao foi possivel gerar audio (${err.message.slice(0, 140)}).`)
          .catch(() => {});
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
    if (session.isPlaying) {
      return;
    }
    if (session.playbackQueue.length === 0) {
      this.musicManager?.resumeAfterTts(session.guildId);
      return;
    }

    const wavBuffer = session.playbackQueue.shift();
    session.isPlaying = true;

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
