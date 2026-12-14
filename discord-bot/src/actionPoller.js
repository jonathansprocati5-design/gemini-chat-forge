import { buildVoiceControlPanel } from './commands.js';
import { formatDuration } from './musicManager.js';

/**
 * Background long-polling worker listening to the Minecraft Forge server's
 * {@code /api/v1/actions/poll} queue so players inside Minecraft can:
 * - Press their Minecraft PTT keybind (F8/F9) or run /gemini falar to arm their Discord mic
 * - Control Discord music (/gemini play, /gemini music ..., or "@gemini /play ..." via AI tool)
 * - Stop Gemini TTS playback
 */
export class ActionPoller {
  constructor({ client, bridgeClient, voiceManager, musicManager, config }) {
    this.client = client;
    this.bridgeClient = bridgeClient;
    this.voiceManager = voiceManager;
    this.musicManager = musicManager;
    this.config = config;
    this.running = false;
    this.abortController = null;
    this.wasConnected = false;
  }

  start() {
    if (this.running) return;
    this.running = true;
    this._loop().catch((err) => {
      console.error('[Bridge Actions] Loop encerrado com erro:', err.message);
    });
  }

  stop() {
    this.running = false;
    try {
      this.abortController?.abort();
    } catch {
      // ignore
    }
    this.abortController = null;
  }

  async _loop() {
    let backoffMs = 2000;
    while (this.running) {
      this.abortController = new AbortController();
      try {
        const actions = await this.bridgeClient.pollActions({ signal: this.abortController.signal });
        if (!this.wasConnected) {
          this.wasConnected = true;
          console.log('[Bridge Actions] Canal bidirecional Minecraft <-> Discord conectado!');
        }
        backoffMs = 2000;

        for (const action of actions) {
          this._handleAction(action).catch((err) => {
            console.error(`[Bridge Actions] Erro na acao ${action?.type}:`, err.message);
          });
        }
      } catch (err) {
        if (!this.running || err?.name === 'AbortError') {
          break;
        }
        if (this.wasConnected) {
          this.wasConnected = false;
          console.warn(`[Bridge Actions] Conexao com o Minecraft perdida (${err.message}). Reconectando...`);
        }
        await new Promise((r) => setTimeout(r, backoffMs));
        backoffMs = Math.min(10000, backoffMs + 2000);
      }
    }
  }

  async _handleAction(action) {
    const id = action?.id;
    const type = String(action?.type || '').trim();
    const payload = action?.payload || {};

    let result;
    try {
      if (type === 'arm_ptt') {
        result = await this.handleArmPtt(payload);
      } else if (type === 'discord_music') {
        result = await this.handleDiscordMusic(payload);
      } else if (type === 'stop_tts') {
        const session = this.voiceManager.getAnyActiveSession();
        const stopped = session ? this.voiceManager.stopSpeaking(session.guildId) : false;
        result = { ok: true, message: stopped ? 'Fala do Gemini interrompida.' : 'O Gemini nao estava falando.' };
      } else {
        result = { ok: false, message: `Acao desconhecida: ${type}` };
      }
    } catch (err) {
      result = { ok: false, message: err.message || 'Erro interno no bot do Discord.' };
    }

    if (id) {
      await this.bridgeClient.reportActionResult({
        id,
        ok: Boolean(result.ok),
        message: result.message || '',
        data: result.data || null,
      });
    }
    return result;
  }

  /**
   * Finds a Discord member's current voice channel across the bot's guilds.
   */
  async _findMemberVoiceChannel(discordUserId) {
    if (!discordUserId || !this.client?.guilds?.cache) return null;
    for (const guild of this.client.guilds.cache.values()) {
      const voiceState = guild.voiceStates?.cache?.get(discordUserId);
      if (voiceState?.channel) {
        return { guild, voiceChannel: voiceState.channel };
      }
      const cachedMember = guild.members?.cache?.get(discordUserId);
      if (cachedMember?.voice?.channel) {
        return { guild, voiceChannel: cachedMember.voice.channel };
      }
      const fetched = await guild.members.fetch(discordUserId).catch(() => null);
      if (fetched?.voice?.channel) {
        return { guild, voiceChannel: fetched.voice.channel };
      }
    }
    return null;
  }

  _pickTextChannel(guild, voiceChannel) {
    if (this.config.autoChatChannelId) {
      const configured = guild.channels?.cache?.get(this.config.autoChatChannelId);
      if (configured?.isTextBased?.()) return configured;
    }
    if (voiceChannel?.isTextBased?.()) {
      return voiceChannel;
    }
    if (guild.systemChannel?.isTextBased?.()) {
      return guild.systemChannel;
    }
    const textChan = guild.channels?.cache?.find(
      (ch) => ch.isTextBased?.() && typeof ch.send === 'function'
    );
    return textChan || null;
  }

  /**
   * Ensures a voice session exists for the requester (either reusing the active call
   * or auto-joining the linked Discord user's current voice channel!).
   */
  async _ensureVoiceSession(discordUserId) {
    if (discordUserId) {
      const found = await this._findMemberVoiceChannel(discordUserId);
      if (found) {
        const existing = this.voiceManager.getSession(found.guild.id);
        if (existing && existing.voiceChannel.id === found.voiceChannel.id) {
          return { session: existing, joinedNow: false };
        }
        const textChannel = existing?.textChannel || this._pickTextChannel(found.guild, found.voiceChannel);
        const session = await this.voiceManager.join({
          voiceChannel: found.voiceChannel,
          textChannel,
          initiatedByUserId: discordUserId,
        });
        if (textChannel) {
          textChannel
            .send({
              content: `🎙️ Conectado automaticamente em **${found.voiceChannel.name}** (acionado pelo Minecraft)!`,
              components: [buildVoiceControlPanel()],
            })
            .catch(() => {});
        }
        return { session, joinedNow: true };
      }
    }

    const active = this.voiceManager.getAnyActiveSession();
    if (active) {
      return { session: active, joinedNow: false };
    }
    return { session: null, joinedNow: false };
  }

  async handleArmPtt(payload) {
    const discordUserId = String(payload.discordUserId || '').trim();
    const visibility = String(payload.visibility || 'PUBLIC').toUpperCase() === 'PRIVATE' ? 'PRIVATE' : 'PUBLIC';
    if (!discordUserId) {
      return { ok: false, message: 'Conta do Discord nao informada. Vincule com /gemini link.' };
    }

    const found = await this._findMemberVoiceChannel(discordUserId);
    let session = null;
    if (found) {
      const ensured = await this._ensureVoiceSession(discordUserId);
      session = ensured.session;
    } else {
      const active = this.voiceManager.getAnyActiveSession();
      if (!active) {
        return { ok: false, message: 'Entre em uma call de voz no Discord primeiro!' };
      }
      // Check if user is in active channel
      const inCall = active.voiceChannel?.members?.has?.(discordUserId);
      if (!inCall) {
        return {
          ok: false,
          message: `Voce precisa estar na call "${active.voiceChannel?.name || 'de voz'}" no Discord para falar!`,
        };
      }
      session = active;
    }

    const armed = this.voiceManager.armUserForSingleUtterance(session.guildId, discordUserId, {
      visibility,
      timeoutMs: this.config.voicePttTimeoutMs,
    });
    if (!armed.armed) {
      return { ok: false, message: armed.reason || 'Nao foi possivel abrir o microfone.' };
    }

    const secs = Math.round((armed.timeoutMs || 15000) / 1000);
    return {
      ok: true,
      message: `Microfone aberto no Discord (${secs}s)! Pode falar.`,
      data: { timeoutSeconds: secs, channelName: session.voiceChannel?.name || '' },
    };
  }

  async handleDiscordMusic(payload) {
    if (!this.musicManager) {
      return { ok: false, message: 'Modulo de musica indisponivel no bot do Discord.' };
    }

    const action = String(payload.action || 'play').trim().toLowerCase();
    const query = String(payload.query || '').trim();
    const discordUserId = String(payload.discordUserId || '').trim();
    const requestedBy = String(payload.requestedBy || 'Minecraft').trim();

    if (action === 'play') {
      if (!query) {
        return { ok: false, message: 'Informe o nome da musica ou link para tocar.' };
      }
      const { session } = await this._ensureVoiceSession(discordUserId);
      if (!session) {
        return {
          ok: false,
          message:
            'Entre em uma call no Discord e use /join (ou vincule sua conta com /gemini link) para eu entrar na sua call e tocar a musica!',
        };
      }

      const res = await this.musicManager.enqueue({
        guildId: session.guildId,
        connection: session.connection,
        textChannel: session.textChannel,
        query,
        requestedBy: `${requestedBy} (Minecraft)`,
        isTtsActive: this.voiceManager.isTtsActive(session.guildId),
      });

      const first = res.added[0];
      const msg =
        res.added.length > 1
          ? `${res.added.length} musicas adicionadas da playlist! ${res.startedImmediately ? `Tocando agora: ${first.title}` : `Fila: ${res.queueLength} musicas.`}`
          : res.startedImmediately
            ? `Tocando agora no Discord: ${first.title} (${formatDuration(first.duration)})`
            : `Adicionada na fila (#${res.queueLength}): ${first.title} (${formatDuration(first.duration)})`;

      if (session.textChannel) {
        session.textChannel.send(`🎮 **${requestedBy}** (Minecraft): 🎵 ${msg}`).catch(() => {});
      }

      return {
        ok: true,
        message: msg,
        data: {
          title: first.title,
          url: first.url,
          duration: formatDuration(first.duration),
          startedImmediately: res.startedImmediately,
          queueLength: res.queueLength,
        },
      };
    }

    const session = this.voiceManager.getAnyActiveSession();
    if (!session) {
      return { ok: false, message: 'O bot nao esta conectado a nenhuma call no Discord no momento.' };
    }
    const guildId = session.guildId;

    if (action === 'pause') {
      const ok = this.musicManager.pause(guildId);
      return { ok, message: ok ? 'Musica pausada no Discord.' : 'Nenhuma musica tocando para pausar.' };
    }
    if (action === 'resume') {
      const ok = this.musicManager.resume(guildId);
      return { ok, message: ok ? 'Musica retomada no Discord.' : 'Nenhuma musica pausada.' };
    }
    if (action === 'skip') {
      const skipped = this.musicManager.skip(guildId);
      return {
        ok: Boolean(skipped),
        message: skipped ? `Musica pulada: ${skipped.title}.` : 'Nenhuma musica tocando para pular.',
      };
    }
    if (action === 'stop') {
      const stopped = this.musicManager.stop(guildId);
      return {
        ok: stopped,
        message: stopped ? 'Musica parada e fila limpa no Discord.' : 'Nenhuma musica tocando.',
      };
    }
    if (action === 'volume') {
      const level = Number(payload.volume);
      if (!Number.isFinite(level)) {
        return { ok: false, message: 'Informe um nivel de volume entre 0 e 150.' };
      }
      const applied = this.musicManager.setVolume(guildId, Math.round(level));
      return { ok: true, message: `Volume da musica no Discord ajustado para ${applied}%.` };
    }
    if (action === 'queue' || action === 'nowplaying') {
      const snap = this.musicManager.getQueueSnapshot(guildId);
      if (!snap.currentTrack && snap.queue.length === 0) {
        return { ok: true, message: 'A fila de musicas no Discord esta vazia.' };
      }
      const nextTitles = snap.queue.slice(0, 3).map((t, i) => `${i + 1}. ${t.title}`).join(' | ');
      const msg = snap.currentTrack
        ? `Tocando${snap.paused ? ' (pausada)' : ''}: ${snap.currentTrack.title} (${formatDuration(snap.currentTrack.duration)}) | Vol: ${snap.volumePercent}% | Fila: ${snap.queue.length}${nextTitles ? ` (${nextTitles})` : ''}`
        : `Fila com ${snap.queue.length} musica(s): ${nextTitles}`;
      return { ok: true, message: msg };
    }

    return { ok: false, message: `Acao de musica nao suportada: '${action}'.` };
  }
}
