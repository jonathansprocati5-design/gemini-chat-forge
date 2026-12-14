import { PassThrough, Readable } from 'node:stream';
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
import {
  StreamingPcmUpsampler,
  computeRms16,
  downsample48kStereoTo16kMono,
  pcmToWav,
  wavToPcm48kStereo,
} from './audio.js';
import { parseMusicVoiceCommand } from './musicIntent.js';
import { formatDuration } from './musicManager.js';
import { parseVoiceTranscript } from './wakeword.js';

// 200ms of 48kHz 16-bit stereo silence used to prime Discord's UDP receive pipeline on join
const PRIMING_SILENCE_PCM = Buffer.alloc(48000 * 2 * 2 * 0.2);

// ~120ms pre-buffer of 48kHz stereo 16-bit PCM before starting Discord playback (smooth, stutter-free streaming)
const STREAM_PREBUFFER_BYTES = 48000 * 4 * 0.12;

/**
 * Manages Discord voice channel sessions:
 * - Default mode is Push-to-Talk ("ptt"): ignores all casual conversation (0% CPU/STT) until
 *   a user triggers it via the Discord panel, /falar, Minecraft keybind (F8), or Windows global hotkey.
 * - Uses real-time SSE streaming TTS (starts speaking as soon as the first ~120ms of audio arrives)
 *   and sends Discord chat + starts TTS in parallel to minimize latency.
 * - Handles voice music commands, forwards prompts to the Minecraft Forge bridge,
 *   and cleanly pauses/resumes music during Gemini speech.
 */
export class VoiceManager {
  constructor({ config, audioClient, bridgeClient, musicManager = null }) {
    this.config = config;
    this.audioClient = audioClient;
    this.bridgeClient = bridgeClient;
    this.musicManager = musicManager;
    this.sessions = new Map(); // guildId -> session
    this.lastActiveGuildId = null;
    this.lastPttUserByGuild = new Map(); // guildId -> userId
    this.voiceMode = ['ptt', 'wakeword', 'always'].includes(config.voiceMode) ? config.voiceMode : 'ptt';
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
    this.voiceMode = ['ptt', 'wakeword', 'always'].includes(mode) ? mode : 'ptt';
  }

  setTtsEnabled(enabled) {
    this.ttsEnabled = Boolean(enabled);
  }

  getSession(guildId) {
    return this.sessions.get(guildId) || null;
  }

  getAnyActiveSession() {
    if (this.lastActiveGuildId && this.sessions.has(this.lastActiveGuildId)) {
      return this.sessions.get(this.lastActiveGuildId);
    }
    const first = this.sessions.values().next();
    return first.done ? null : first.value;
  }

  /**
   * Resolves the best target Discord user ID for local Windows hotkey requests
   * when HOTKEY_DISCORD_USER_ID is not explicitly set in .env.
   */
  resolveDefaultHotkeyUser(session) {
    if (!session) return null;
    const configured = String(this.config.hotkeyDiscordUserId || '').trim();
    if (configured) return configured;

    const lastUser = this.lastPttUserByGuild.get(session.guildId);
    if (lastUser) return lastUser;

    const members = session.voiceChannel?.members;
    if (members && typeof members.values === 'function') {
      const humans = [...members.values()].filter((m) => !m.user?.bot);
      if (humans.length === 1) {
        return humans[0].id;
      }
    }
    return null;
  }

  isTtsActive(guildId) {
    const session = this.sessions.get(guildId);
    return Boolean(session && (session.isPlaying || session.playbackQueue.length > 0));
  }

  /**
   * Opens a single-utterance Push-to-Talk capture window ONLY for the specified user.
   * Automatically disarms after one valid spoken phrase or after timeoutMs.
   */
  armUserForSingleUtterance(
    guildId,
    userId,
    { visibility = 'PUBLIC', timeoutMs = this.config.voicePttTimeoutMs || 15000, onTimeout = null, onCaptured = null } = {}
  ) {
    const session = this.sessions.get(guildId);
    if (!session) {
      return { armed: false, reason: 'Nao estou conectado a nenhum canal de voz.' };
    }

    this.disarmUser(guildId, userId);
    this.lastActiveGuildId = guildId;
    this.lastPttUserByGuild.set(guildId, userId);

    const safeTimeout = Math.max(5000, Number(timeoutMs) || 15000);
    const timer = setTimeout(() => {
      const current = session.armedListeners.get(userId);
      if (current && current.timer === timer) {
        session.armedListeners.delete(userId);
        try {
          onTimeout?.();
        } catch {
          // ignore callback errors
        }
      }
    }, safeTimeout);

    const armedEntry = {
      visibility: visibility === 'PRIVATE' ? 'PRIVATE' : 'PUBLIC',
      armedAt: Date.now(),
      expiresAt: Date.now() + safeTimeout,
      timer,
      onCaptured,
    };
    session.armedListeners.set(userId, armedEntry);

    // If user already has an open mic active in Discord, start capturing immediately
    const speakingUsers = session.connection?.receiver?.speaking?.users;
    if (speakingUsers && typeof speakingUsers.has === 'function' && speakingUsers.has(userId)) {
      if (!session.activeStreams.has(userId)) {
        this._handleUserSpeakingStart(session, userId);
      }
    }

    return { armed: true, timeoutMs: safeTimeout };
  }

  disarmUser(guildId, userId) {
    const session = this.sessions.get(guildId);
    if (!session) return false;
    const existing = session.armedListeners.get(userId);
    if (!existing) return false;
    clearTimeout(existing.timer);
    session.armedListeners.delete(userId);
    return true;
  }

  /**
   * Immediately stops current Gemini TTS speech (including aborting active SSE HTTP streams),
   * clears queued TTS clips, and resumes music if paused.
   */
  stopSpeaking(guildId) {
    const session = this.sessions.get(guildId);
    if (!session) return false;
    const wasActive = session.isPlaying || session.playbackQueue.length > 0 || Boolean(session.currentTtsAbort);

    if (session.currentTtsAbort) {
      try {
        session.currentTtsAbort.abort();
      } catch {
        // ignore
      }
      session.currentTtsAbort = null;
    }
    if (session.currentTtsStream) {
      try {
        session.currentTtsStream.destroy();
      } catch {
        // ignore
      }
      session.currentTtsStream = null;
    }

    while (session.playbackQueue.length > 0) {
      const queued = session.playbackQueue.shift();
      queued?.onStarted?.({ ok: false, aborted: true, firstAudioMs: 0 });
    }

    session.isPlaying = false;
    try {
      session.player.stop(true);
    } catch {
      // ignore
    }
    this.musicManager?.resumeAfterTts(guildId);
    return wasActive;
  }

  async join({ voiceChannel, textChannel, initiatedByUserId = null }) {
    const guildId = voiceChannel.guild.id;
    const existing = this.sessions.get(guildId);
    if (existing && existing.voiceChannel.id === voiceChannel.id) {
      if (textChannel) existing.textChannel = textChannel;
      if (initiatedByUserId) this.lastPttUserByGuild.set(guildId, initiatedByUserId);
      this.lastActiveGuildId = guildId;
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
      armedListeners: new Map(), // userId -> { visibility, armedAt, expiresAt, timer, onCaptured }
      playbackQueue: [],
      isPlaying: false,
      currentTtsAbort: null,
      currentTtsStream: null,
    };

    player.on(AudioPlayerStatus.Idle, () => {
      session.isPlaying = false;
      session.currentTtsStream = null;
      this._drainPlaybackQueue(session);
    });

    player.on('error', (err) => {
      console.error('[VoiceManager] Erro no player de voz TTS:', err.message);
      session.isPlaying = false;
      session.currentTtsStream = null;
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
    this.lastActiveGuildId = guildId;
    if (initiatedByUserId) {
      this.lastPttUserByGuild.set(guildId, initiatedByUserId);
    }

    // Prime Discord's UDP voice receive stream by playing a tiny 200ms silence frame
    try {
      session.isPlaying = true;
      const silenceResource = createAudioResource(Readable.from([PRIMING_SILENCE_PCM]), {
        inputType: StreamType.Raw,
      });
      player.play(silenceResource);
      if (this.voiceMode === 'ptt') {
        console.log(
          `[Voice] Conectado em "${voiceChannel.name}" (modo=ptt [Botao / F8 / /falar], TTS=${this.ttsEnabled ? 'ON (streaming)' : 'OFF'}) — conversa normal NAO sera capturada.`
        );
      } else {
        console.log(
          `[Voice] Conectado em "${voiceChannel.name}" (modo=${this.voiceMode}, palavras-chave=[${this.wakeWords.slice(0, 8).join(', ')}], TTS=${this.ttsEnabled ? 'ON (streaming)' : 'OFF'}).`
        );
      }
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
    this.stopSpeaking(guildId);
    for (const entry of session.armedListeners.values()) {
      clearTimeout(entry.timer);
    }
    session.armedListeners.clear();
    this.sessions.delete(guildId);
    if (this.lastActiveGuildId === guildId) {
      this.lastActiveGuildId = null;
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

    const armedAtStart = session.armedListeners.get(userId) || null;
    // In PTT mode, ignore every user who has NOT explicitly armed their mic (button / F8 / /falar)
    if (this.voiceMode === 'ptt' && !armedAtStart) {
      return;
    }

    const speakerLabel = member?.displayName || member?.user?.username || userId;
    if (armedAtStart || this.config.voiceDebugDrops) {
      console.log(`[Voice] Capturando audio de ${speakerLabel}${armedAtStart ? ' (PTT)' : ''}...`);
    }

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
        if (this.config.voiceDebugDrops) {
          console.log(
            `[Voice] Nenhum audio decodificado de ${speakerLabel} (motivo=${reason}, errosPacote=${packetErrors}).`
          );
        }
        return;
      }

      const fullPcm48k = Buffer.concat(pcmChunks, totalBytes);
      const durationMs = Math.round((fullPcm48k.length / (48000 * 2 * 2)) * 1000);
      if (durationMs < this.config.voiceMinSpeechMs) {
        if (this.config.voiceDebugDrops) {
          console.log(
            `[Voice] Audio curto de ${speakerLabel} descartado (${durationMs}ms < ${this.config.voiceMinSpeechMs}ms).`
          );
        }
        return;
      }

      const pcm16kMono = downsample48kStereoTo16kMono(fullPcm48k);
      const rms = Math.round(computeRms16(pcm16kMono));
      if (rms < this.config.voiceMinRms) {
        if (this.config.voiceDebugDrops) {
          console.log(
            `[Voice] Audio baixo de ${speakerLabel} descartado (rms=${rms} < ${this.config.voiceMinRms}).`
          );
        }
        return;
      }

      // Consume the user's PTT slot only after receiving real voice audio (so mouse clicks don't waste it)
      const activeArmed = session.armedListeners.get(userId) || armedAtStart;
      if (activeArmed) {
        clearTimeout(activeArmed.timer);
        session.armedListeners.delete(userId);
      }

      console.log(`[Voice] Enviando fala de ${speakerLabel} para STT (${durationMs}ms, rms=${rms})...`);
      const wavBuffer = pcmToWav(pcm16kMono, 16000, 1);
      this._processSpokenUtterance(session, userId, speakerLabel, wavBuffer, activeArmed).catch((err) => {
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

  async _processSpokenUtterance(session, userId, speakerLabel, wavBuffer, armedInfo = null) {
    const t0 = Date.now();
    const wakeWordHint = !armedInfo && this.voiceMode === 'wakeword' ? this.wakeWords.slice(0, 8) : [];
    const transcript = await this.audioClient.transcribeAudio(wavBuffer, { wakeWordHint });
    const sttMs = Date.now() - t0;

    if (!transcript) {
      if (armedInfo || this.config.voiceDebugDrops) {
        console.log(`[Voice STT] Audio de ${speakerLabel} transcrito como vazio/ruido (${sttMs}ms).`);
      }
      armedInfo?.onCaptured?.({ empty: true });
      return;
    }

    console.log(`[Voice STT] ${speakerLabel} disse (${sttMs}ms): "${transcript}"`);
    const effectiveMode = armedInfo ? 'ptt' : this.voiceMode;
    const parsed = parseVoiceTranscript(transcript, this.wakeWords, effectiveMode);
    if (!parsed.triggered) {
      console.log('[Voice] Ignorado (sem palavra-chave).');
      return;
    }
    if (armedInfo?.visibility === 'PRIVATE') {
      parsed.visibility = 'PRIVATE';
    }
    armedInfo?.onCaptured?.({ empty: false, prompt: parsed.prompt });

    const member = await session.voiceChannel.guild.members.fetch(userId).catch(() => null);
    const username = member?.displayName || member?.user?.username || speakerLabel;
    console.log(`[Voice] Acionado por ${username} (${parsed.visibility}): ${parsed.prompt}`);

    // Direct voice music controls (e.g. "toca...", "pausa", "pula")
    if (this.musicManager && this.config.musicVoiceCommands !== false) {
      const musicCmd = parseMusicVoiceCommand(parsed.prompt);
      if (musicCmd) {
        await this._handleVoiceMusicCommand(session, username, musicCmd);
        return;
      }
    }

    const tBridge = Date.now();
    const result = await this.bridgeClient.chat({
      prompt: parsed.prompt,
      discordUserId: userId,
      discordUsername: username,
      visibility: parsed.visibility,
      source: 'discord_voice',
    });
    const bridgeMs = Date.now() - tBridge;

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

    // Fire Discord text reply AND streaming TTS IN PARALLEL so text network round-trip never delays voice!
    let textPromise = Promise.resolve();
    if (parsed.visibility === 'PRIVATE' && member?.user) {
      textPromise = member.user
        .send(`🎙️ **Você (voz privada):** ${parsed.prompt}\n✨ **Gemini:** ${replyText.slice(0, 1800)}`)
        .catch(() => {});
    } else if (session.textChannel) {
      const mcTag = result.linkedMinecraftName ? ` (${result.linkedMinecraftName})` : '';
      textPromise = session.textChannel
        .send(`🎙️ **${username}${mcTag}:** ${parsed.prompt}\n✨ **Gemini:** ${replyText.slice(0, 1800)}`)
        .catch(() => {});
    }

    let ttsFirstAudioMs = 0;
    let ttsPromise = Promise.resolve();
    if (this.ttsEnabled && parsed.visibility === 'PUBLIC') {
      ttsPromise = this.speakText(session, replyText).then((ms) => {
        ttsFirstAudioMs = ms;
      });
    }

    await Promise.allSettled([textPromise, ttsPromise]);
    console.log(
      `[Voice] Ate comecar a falar: ${Date.now() - t0}ms (STT=${sttMs}ms, Gemini=${bridgeMs}ms, TTS_1o_audio=${ttsFirstAudioMs}ms).`
    );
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

  /**
   * Speaks text via real-time SSE streaming TTS (starts playback as soon as the first ~120ms arrives).
   * Resolves with Time-To-First-Audio in milliseconds.
   */
  speakText(session, text) {
    return new Promise((resolve) => {
      session.playbackQueue.push({
        type: 'stream_text',
        text,
        onStarted: (info) => resolve(info?.firstAudioMs || 0),
      });
      if (!session.isPlaying) {
        this._drainPlaybackQueue(session);
      }
    });
  }

  enqueueWavPlayback(session, wavBuffer) {
    session.playbackQueue.push({ type: 'wav', wavBuffer });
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

    const item = session.playbackQueue.shift();
    session.isPlaying = true;

    if (item.type === 'stream_text') {
      this._playStreamingText(session, item.text, item.onStarted).catch((err) => {
        console.error('[VoiceManager] Erro inesperado no streaming TTS:', err.message);
      });
      return;
    }

    // Legacy unary WAV buffer playback
    this.musicManager?.pauseForTts(session.guildId);
    session.connection.subscribe(session.player);

    try {
      const pcm48kStereo = wavToPcm48kStereo(item.wavBuffer);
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

  async _playStreamingText(session, text, onStarted) {
    const t0 = Date.now();
    const abortController = new AbortController();
    const passThrough = new PassThrough();
    const upsampler = new StreamingPcmUpsampler(24000, 1);

    session.currentTtsAbort = abortController;
    session.currentTtsStream = passThrough;

    let startedPlayback = false;
    let notifiedCaller = false;
    const prebufferChunks = [];
    let prebufferBytes = 0;

    const notifyOnce = (info) => {
      if (!notifiedCaller) {
        notifiedCaller = true;
        onStarted?.(info);
      }
    };

    const startPlayback = () => {
      if (startedPlayback || abortController.signal.aborted) return;
      startedPlayback = true;
      this.musicManager?.pauseForTts(session.guildId);
      session.connection.subscribe(session.player);

      for (const buf of prebufferChunks) {
        if (!passThrough.destroyed && !passThrough.writableEnded) {
          passThrough.write(buf);
        }
      }
      prebufferChunks.length = 0;

      const resource = createAudioResource(passThrough, {
        inputType: StreamType.Raw,
      });
      session.player.play(resource);
      notifyOnce({ ok: true, firstAudioMs: Date.now() - t0 });
    };

    try {
      const stats = await this.audioClient.streamSpeech(text, {
        signal: abortController.signal,
        onPcmChunk: (pcmChunk, sampleRate, channels) => {
          if (abortController.signal.aborted) return;
          upsampler.configure(sampleRate, channels);
          const pcm48k = upsampler.push(pcmChunk);
          if (pcm48k.length === 0) return;

          if (!startedPlayback) {
            prebufferChunks.push(pcm48k);
            prebufferBytes += pcm48k.length;
            if (prebufferBytes >= STREAM_PREBUFFER_BYTES) {
              startPlayback();
            }
          } else if (!passThrough.destroyed && !passThrough.writableEnded) {
            passThrough.write(pcm48k);
          }
        },
      });

      if (abortController.signal.aborted) {
        passThrough.destroy();
        notifyOnce({ ok: false, aborted: true, firstAudioMs: Date.now() - t0 });
        return;
      }

      const tail = upsampler.flush();
      if (tail.length > 0) {
        if (!startedPlayback) {
          prebufferChunks.push(tail);
          prebufferBytes += tail.length;
        } else if (!passThrough.destroyed && !passThrough.writableEnded) {
          passThrough.write(tail);
        }
      }

      // Flush short utterances (< 120ms) that completed before hitting STREAM_PREBUFFER_BYTES
      if (!startedPlayback && prebufferBytes > 0) {
        startPlayback();
      }

      if (!passThrough.destroyed && !passThrough.writableEnded) {
        passThrough.end();
      }

      console.log(
        `[Voice TTS] 1o audio em ${stats.firstChunkMs}ms | download total ${stats.totalMs}ms (modelo=${stats.model}, streaming=${stats.streamed ? 'ON' : 'OFF'}).`
      );

      if (!startedPlayback) {
        // Edge case: stream returned no playable PCM frames
        session.isPlaying = false;
        session.currentTtsAbort = null;
        session.currentTtsStream = null;
        notifyOnce({ ok: false, firstAudioMs: Date.now() - t0 });
        this._drainPlaybackQueue(session);
      } else {
        session.currentTtsAbort = null;
      }
    } catch (err) {
      if (session.currentTtsAbort === abortController) {
        session.currentTtsAbort = null;
      }
      if (abortController.signal.aborted || err?.name === 'AbortError') {
        passThrough.destroy();
        notifyOnce({ ok: false, aborted: true, firstAudioMs: Date.now() - t0 });
        return;
      }

      console.error('[VoiceManager] Falha no Gemini TTS (resposta enviada em texto):', err.message);
      if (session.textChannel) {
        await session.textChannel
          .send(`⚠️ [Gemini TTS] Nao foi possivel gerar audio (${err.message.slice(0, 140)}).`)
          .catch(() => {});
      }

      if (!startedPlayback) {
        passThrough.destroy();
        session.isPlaying = false;
        session.currentTtsStream = null;
        notifyOnce({ ok: false, firstAudioMs: Date.now() - t0 });
        this._drainPlaybackQueue(session);
      } else if (!passThrough.destroyed && !passThrough.writableEnded) {
        passThrough.end();
      }
    }
  }
}
