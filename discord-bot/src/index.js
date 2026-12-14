import path from 'node:path';
import { Client, Events, GatewayIntentBits, MessageFlags } from 'discord.js';
import { ActionPoller } from './actionPoller.js';
import { BridgeClient } from './bridgeClient.js';
import { PANEL_BUTTON_IDS, buildVoiceControlPanel, registerSlashCommands } from './commands.js';
import { loadConfig, validateConfig } from './config.js';
import { GeminiAudioClient } from './geminiAudio.js';
import { startLocalHotkeyServer } from './hotkeyServer.js';
import { MusicManager, checkBinaryAvailable, formatDuration } from './musicManager.js';
import {
  formatVoiceListMessage,
  getStyleAutocompleteChoices,
  getVoiceAutocompleteChoices,
  loadSavedVoiceSettings,
  normalizeStyle,
  resolveVoiceName,
  saveVoiceSettings,
} from './voiceCatalog.js';
import { VoiceManager } from './voiceManager.js';
import { parseDiscordTextTrigger } from './wakeword.js';

const SUPPORTED_IMAGE_MIME = new Set(['image/png', 'image/jpeg', 'image/jpg', 'image/webp', 'image/gif']);
const MAX_IMAGE_BYTES = 6 * 1024 * 1024;
const MAX_IMAGES_PER_MESSAGE = 4;

function formatVoiceModeLabel(mode, wakeWords) {
  if (mode === 'ptt') {
    return 'Botao / F8 / /falar (nao captura conversa normal)';
  }
  if (mode === 'always') {
    return 'Sempre ouvindo na call';
  }
  const preview = (wakeWords || ['gemini']).slice(0, 6).join(', ');
  return `Palavra-chave (${preview})`;
}

async function downloadImageAttachments(attachmentsCollection) {
  const results = [];
  for (const att of attachmentsCollection.values()) {
    if (results.length >= MAX_IMAGES_PER_MESSAGE) break;
    const rawMime = String(att.contentType || '').split(';')[0].trim().toLowerCase();
    const inferredMime = rawMime || inferImageMimeFromName(att.name);
    if (!inferredMime || !SUPPORTED_IMAGE_MIME.has(inferredMime)) continue;
    if (att.size && att.size > MAX_IMAGE_BYTES) continue;

    try {
      const res = await fetch(att.url);
      if (!res.ok) continue;
      const arrBuf = await res.arrayBuffer();
      const buf = Buffer.from(arrBuf);
      if (buf.length === 0 || buf.length > MAX_IMAGE_BYTES) continue;
      results.push({
        mimeType: inferredMime === 'image/jpg' ? 'image/jpeg' : inferredMime,
        data: buf.toString('base64'),
        displayName: att.name || `discord_image_${results.length + 1}`,
      });
    } catch (err) {
      console.warn('[Discord] Falha ao baixar anexo de imagem:', err.message);
    }
  }
  return results;
}

function inferImageMimeFromName(filename) {
  const lower = String(filename || '').toLowerCase();
  if (lower.endsWith('.png')) return 'image/png';
  if (lower.endsWith('.jpg') || lower.endsWith('.jpeg')) return 'image/jpeg';
  if (lower.endsWith('.webp')) return 'image/webp';
  if (lower.endsWith('.gif')) return 'image/gif';
  return '';
}

function splitDiscordMessage(text, limit = 1950) {
  const str = String(text || '').trim();
  if (!str) return [];
  const chunks = [];
  let remaining = str;
  while (remaining.length > limit) {
    let idx = remaining.lastIndexOf('\n', limit);
    if (idx < limit / 2) idx = remaining.lastIndexOf(' ', limit);
    if (idx < limit / 2) idx = limit;
    chunks.push(remaining.slice(0, idx).trim());
    remaining = remaining.slice(idx).trim();
  }
  if (remaining) chunks.push(remaining);
  return chunks;
}

async function main() {
  const config = loadConfig();
  const missing = validateConfig(config);
  if (missing.length > 0) {
    console.error(`[ERRO] Variaveis obrigatorias ausentes no .env: ${missing.join(', ')}`);
    console.error('Copie .env.example para .env e preencha os valores.');
    process.exit(1);
  }

  const voiceSettingsPath = path.resolve(process.cwd(), config.voiceSettingsFile || 'voice-settings.json');
  const savedVoice = loadSavedVoiceSettings(voiceSettingsPath);
  const initialVoice = savedVoice?.ttsVoice || config.ttsVoice;
  const initialStyle = savedVoice?.ttsStyle !== null && savedVoice?.ttsStyle !== undefined ? savedVoice.ttsStyle : config.ttsStyle;

  const bridgeClient = new BridgeClient({
    bridgeUrl: config.bridgeUrl,
    bridgeToken: config.bridgeToken,
  });

  const audioClient = new GeminiAudioClient({
    apiKey: config.geminiApiKey,
    apiBaseUrl: config.geminiApiBaseUrl,
    sttModel: config.sttModel,
    ttsModel: config.ttsModel,
    ttsVoice: initialVoice,
    ttsStyle: initialStyle,
    ttsStreaming: config.ttsStreaming,
  });

  const musicManager = new MusicManager({ config });

  const voiceManager = new VoiceManager({
    config,
    audioClient,
    bridgeClient,
    musicManager,
  });

  let musicToolsStatus = { ytdlp: false, ffmpeg: false };

  const client = new Client({
    intents: [
      GatewayIntentBits.Guilds,
      GatewayIntentBits.GuildVoiceStates,
      GatewayIntentBits.GuildMessages,
      GatewayIntentBits.MessageContent,
      GatewayIntentBits.DirectMessages,
    ],
  });

  const actionPoller = new ActionPoller({
    client,
    bridgeClient,
    voiceManager,
    musicManager,
    config,
  });

  const hotkeyServer = startLocalHotkeyServer({
    port: config.hotkeyPort,
    voiceManager,
    config,
  });

  async function armUserForVoice(interaction, isPrivate) {
    const voiceChannel = interaction.member?.voice?.channel;
    if (!voiceChannel) {
      await interaction.reply({
        content: 'Entre em um canal de voz primeiro para falar com o Gemini!',
        flags: MessageFlags.Ephemeral,
      });
      return;
    }

    const existing = voiceManager.getSession(interaction.guildId);
    if (existing && existing.voiceChannel.id !== voiceChannel.id) {
      await interaction.reply({
        content: `O Gemini esta na call **${existing.voiceChannel.name}**. Entre la ou use \`/join\` na sua call!`,
        flags: MessageFlags.Ephemeral,
      });
      return;
    }

    let deferred = false;
    if (!existing) {
      await interaction.deferReply({ flags: MessageFlags.Ephemeral });
      deferred = true;
      await voiceManager.join({
        voiceChannel,
        textChannel: interaction.channel,
        initiatedByUserId: interaction.user.id,
      });
    }

    const armed = voiceManager.armUserForSingleUtterance(interaction.guildId, interaction.user.id, {
      visibility: isPrivate ? 'PRIVATE' : 'PUBLIC',
      timeoutMs: config.voicePttTimeoutMs,
    });

    const secs = Math.round((armed.timeoutMs || config.voicePttTimeoutMs) / 1000);
    const msg = armed.armed
      ? isPrivate
        ? `🔒 **Pode falar no privado agora!** Estou ouvindo só você pelos próximos **${secs}s** (1 frase) — vou responder na sua DM.`
        : `🎙️ **Pode falar agora!** Estou ouvindo só você pelos próximos **${secs}s** (1 frase).`
      : `❌ ${armed.reason || 'Nao foi possivel abrir o microfone agora.'}`;

    if (deferred) {
      await interaction.editReply(msg);
    } else {
      await interaction.reply({ content: msg, flags: MessageFlags.Ephemeral });
    }
  }

  client.once(Events.ClientReady, async (readyClient) => {
    console.log(`[Discord] Bot logado como ${readyClient.user.tag}`);
    voiceManager.addWakeWord(readyClient.user.username);
    try {
      await registerSlashCommands({
        token: config.discordToken,
        clientId: readyClient.user.id,
        guildId: config.discordGuildId,
      });
    } catch (err) {
      console.error('[Discord] Erro ao registrar comandos slash:', err.message);
    }

    const [ytdlpCheck, ffmpegCheck, health] = await Promise.all([
      checkBinaryAvailable(config.ytdlpPath, '--version'),
      checkBinaryAvailable(config.ffmpegPath, '-version'),
      bridgeClient.health(),
    ]);
    musicToolsStatus = { ytdlp: ytdlpCheck.available, ffmpeg: ffmpegCheck.available };

    if (ytdlpCheck.available && ffmpegCheck.available) {
      console.log(`[Musica] Pronta! yt-dlp (${ytdlpCheck.version}) + ffmpeg detectados.`);
    } else {
      console.warn(
        `[Musica] Aviso: yt-dlp=${ytdlpCheck.available ? 'OK' : 'FALTANDO'}, ffmpeg=${ffmpegCheck.available ? 'OK' : 'FALTANDO'}. ` +
          'Para tocar musica online, instale ambos (Windows: winget install yt-dlp.yt-dlp Gyan.FFmpeg).'
      );
    }

    if (health.ok) {
      console.log(
        `[Bridge] Conectado ao servidor Minecraft! Modelo: ${health.model} | Jogadores online: ${health.onlinePlayers}/${health.maxPlayers}`
      );
    } else {
      console.warn(`[Bridge] Aviso: servidor Minecraft ainda nao acessivel em ${config.bridgeUrl} (${health.error})`);
    }

    // Start bidirectional Minecraft <-> Discord action listener (PTT hotkey + music from Minecraft)
    actionPoller.start();
  });

  // Handle Slash Commands, Autocomplete & Interactive Voice Control Panel Buttons
  client.on(Events.InteractionCreate, async (interaction) => {
    if (interaction.isAutocomplete()) {
      if (interaction.commandName === 'voice') {
        const focused = interaction.options.getFocused(true);
        if (focused.name === 'voz') {
          await interaction.respond(getVoiceAutocompleteChoices(focused.value)).catch(() => {});
        } else if (focused.name === 'estilo') {
          await interaction.respond(getStyleAutocompleteChoices(focused.value)).catch(() => {});
        }
      }
      return;
    }

    if (interaction.isButton()) {
      try {
        if (interaction.customId === PANEL_BUTTON_IDS.PTT_PUBLIC) {
          await armUserForVoice(interaction, false);
          return;
        }
        if (interaction.customId === PANEL_BUTTON_IDS.PTT_PRIVATE) {
          await armUserForVoice(interaction, true);
          return;
        }
        if (interaction.customId === PANEL_BUTTON_IDS.TTS_STOP) {
          const stopped = voiceManager.stopSpeaking(interaction.guildId);
          await interaction.reply({
            content: stopped ? '⏹️ Fala do Gemini interrompida.' : 'O Gemini nao estava falando no momento.',
            flags: MessageFlags.Ephemeral,
          });
          return;
        }
        if (interaction.customId === PANEL_BUTTON_IDS.MUSIC_TOGGLE) {
          const snap = musicManager.getQueueSnapshot(interaction.guildId);
          if (!snap.currentTrack) {
            await interaction.reply({
              content: 'Nenhuma musica tocando no momento. Use `/play <musica>`.',
              flags: MessageFlags.Ephemeral,
            });
            return;
          }
          if (snap.paused) {
            musicManager.resume(interaction.guildId);
            await interaction.reply({ content: '▶️ Musica retomada.', flags: MessageFlags.Ephemeral });
          } else {
            musicManager.pause(interaction.guildId);
            await interaction.reply({ content: '⏸️ Musica pausada.', flags: MessageFlags.Ephemeral });
          }
          return;
        }
        if (interaction.customId === PANEL_BUTTON_IDS.MUSIC_SKIP) {
          const skipped = musicManager.skip(interaction.guildId);
          await interaction.reply({
            content: skipped ? `⏭️ Musica pulada: **${skipped.title}**.` : 'Nenhuma musica tocando para pular.',
            flags: MessageFlags.Ephemeral,
          });
          return;
        }
      } catch (err) {
        console.error('[Discord] Erro no botao do painel de voz:', err);
        const msg = `❌ Erro no botao: ${err.message}`;
        if (interaction.deferred || interaction.replied) {
          await interaction.editReply(msg).catch(() => {});
        } else {
          await interaction.reply({ content: msg, flags: MessageFlags.Ephemeral }).catch(() => {});
        }
      }
      return;
    }

    if (!interaction.isChatInputCommand()) return;

    const { commandName } = interaction;
    try {
      if (commandName === 'join') {
        const voiceChannel = interaction.member?.voice?.channel;
        if (!voiceChannel) {
          await interaction.reply({
            content: 'Entre em um canal de voz primeiro antes de usar `/join`.',
            flags: MessageFlags.Ephemeral,
          });
          return;
        }
        await interaction.deferReply();
        await voiceManager.join({
          voiceChannel,
          textChannel: interaction.channel,
          initiatedByUserId: interaction.user.id,
        });
        const modeDesc = formatVoiceModeLabel(voiceManager.voiceMode, voiceManager.wakeWords);
        const hint =
          voiceManager.voiceMode === 'ptt'
            ? 'Aperte **`F8`** no Minecraft (ou no `atalho-teclado.bat`), clique em **🎙️ Falar com Gemini** abaixo ou use `/falar` — sua conversa normal **não** será capturada!'
            : 'Use os botões abaixo, `/play <musica>` ou chame o Gemini por voz.';
        await interaction.editReply({
          content:
            `🎙️ Conectado em **${voiceChannel.name}**!\n` +
            `- **Modo:** ${modeDesc} | **Voz (TTS):** ${voiceManager.ttsEnabled ? 'ON (streaming)' : 'OFF'}\n` +
            `- ${hint}`,
          components: [buildVoiceControlPanel()],
        });
        return;
      }

      if (commandName === 'falar') {
        const isPrivate = interaction.options.getBoolean('privado') || false;
        await armUserForVoice(interaction, isPrivate);
        return;
      }

      if (commandName === 'leave') {
        const left = voiceManager.leave(interaction.guildId);
        await interaction.reply(left ? '👋 Sai do canal de voz e parei a musica.' : 'Nao estou em nenhum canal de voz.');
        return;
      }

      if (commandName === 'play') {
        const voiceChannel = interaction.member?.voice?.channel;
        if (!voiceChannel) {
          await interaction.reply({
            content: 'Entre em um canal de voz primeiro antes de usar `/play`.',
            flags: MessageFlags.Ephemeral,
          });
          return;
        }
        const query = interaction.options.getString('busca', true);
        await interaction.deferReply();

        const session = await voiceManager.join({
          voiceChannel,
          textChannel: interaction.channel,
          initiatedByUserId: interaction.user.id,
        });
        const username = interaction.member?.displayName || interaction.user.username;

        const res = await musicManager.enqueue({
          guildId: interaction.guildId,
          connection: session.connection,
          textChannel: interaction.channel,
          query,
          requestedBy: username,
          isTtsActive: voiceManager.isTtsActive(interaction.guildId),
        });

        const first = res.added[0];
        if (res.added.length > 1) {
          await interaction.editReply(
            `🎶 **${res.added.length} musicas** adicionadas da playlist! ${res.startedImmediately ? `Tocando agora: **${first.title}**` : `Fila atual: ${res.queueLength} musicas.`}`
          );
        } else if (res.startedImmediately) {
          await interaction.editReply(
            `🎵 Tocando agora: **${first.title}** (${formatDuration(first.duration)})\n🔗 ${first.url}`
          );
        } else {
          await interaction.editReply(
            `➕ Adicionada na fila (#${res.queueLength}): **${first.title}** (${formatDuration(first.duration)})`
          );
        }
        return;
      }

      if (commandName === 'pause') {
        const ok = musicManager.pause(interaction.guildId);
        await interaction.reply(ok ? '⏸️ Musica pausada.' : 'Nenhuma musica tocando para pausar.');
        return;
      }

      if (commandName === 'resume') {
        const ok = musicManager.resume(interaction.guildId);
        await interaction.reply(ok ? '▶️ Musica retomada.' : 'Nenhuma musica pausada.');
        return;
      }

      if (commandName === 'skip') {
        const skipped = musicManager.skip(interaction.guildId);
        await interaction.reply(
          skipped ? `⏭️ Musica pulada: **${skipped.title}**.` : 'Nenhuma musica tocando para pular.'
        );
        return;
      }

      if (commandName === 'stop') {
        const stopped = musicManager.stop(interaction.guildId);
        await interaction.reply(
          stopped ? '⏹️ Musica parada e fila limpa.' : 'Nenhuma musica tocando no momento.'
        );
        return;
      }

      if (commandName === 'volume') {
        const level = interaction.options.getInteger('nivel', true);
        const applied = musicManager.setVolume(interaction.guildId, level);
        await interaction.reply(`🔊 Volume da musica ajustado para **${applied}%**.`);
        return;
      }

      if (commandName === 'queue') {
        const snap = musicManager.getQueueSnapshot(interaction.guildId);
        if (!snap.currentTrack && snap.queue.length === 0) {
          await interaction.reply('🎵 A fila de musicas esta vazia. Use `/play <musica>` ou clique em **Falar com Gemini** e diga *"toca..."*!');
          return;
        }
        const lines = [];
        if (snap.currentTrack) {
          lines.push(
            `🎵 **Tocando agora${snap.paused ? ' (pausada)' : ''}:** ${snap.currentTrack.title} (${formatDuration(snap.currentTrack.duration)}) — pedido por ${snap.currentTrack.requestedBy}`
          );
        }
        lines.push(`🔊 **Volume:** ${snap.volumePercent}%`);
        if (snap.queue.length > 0) {
          lines.push('**Proximas na fila:**');
          snap.queue.slice(0, 10).forEach((t, idx) => {
            lines.push(`${idx + 1}. ${t.title} (${formatDuration(t.duration)}) — ${t.requestedBy}`);
          });
          if (snap.queue.length > 10) {
            lines.push(`... e mais ${snap.queue.length - 10} musica(s).`);
          }
        }
        await interaction.reply(lines.join('\n'));
        return;
      }

      if (commandName === 'voice-mode') {
        const mode = interaction.options.getString('modo', true);
        voiceManager.setVoiceMode(mode);
        const label = formatVoiceModeLabel(voiceManager.voiceMode, voiceManager.wakeWords);
        await interaction.reply({
          content: `🎚️ Modo de voz alterado para: **${label}**.`,
          components: voiceManager.voiceMode === 'ptt' ? [buildVoiceControlPanel()] : [],
        });
        return;
      }

      if (commandName === 'tts') {
        const ativo = interaction.options.getBoolean('ativo', true);
        voiceManager.setTtsEnabled(ativo);
        await interaction.reply(`🔊 Resposta por voz (TTS) na call: **${ativo ? 'ATIVADA' : 'DESATIVADA'}**.`);
        return;
      }

      if (commandName === 'voice') {
        const sub = interaction.options.getSubcommand();
        if (sub === 'list') {
          const cur = audioClient.getVoiceSettings();
          await interaction.reply({
            content: formatVoiceListMessage(cur.ttsVoice, cur.ttsStyle),
            flags: MessageFlags.Ephemeral,
          });
          return;
        }

        if (sub === 'status') {
          const cur = audioClient.getVoiceSettings();
          const fallbackNote =
            cur.ttsModel !== cur.configuredTtsModel ? ` *(fallback automático de \`${cur.configuredTtsModel}\`)*` : '';
          await interaction.reply({
            content: [
              `🗣️ **Voz atual do Gemini:** \`${cur.ttsVoice}\``,
              `🎭 **Tom/Estilo atual:** ${cur.ttsStyle ? `\`${cur.ttsStyle}\`` : '*padrao (neutro)*'}`,
              `🤖 **Modelo TTS ativo:** \`${cur.ttsModel}\`${fallbackNote}`,
              `🔊 **TTS na call:** ${voiceManager.ttsEnabled ? 'ATIVADO' : 'DESATIVADO'}`,
            ].join('\n'),
            flags: MessageFlags.Ephemeral,
          });
          return;
        }

        if (sub === 'reset') {
          audioClient.setVoice('Kore');
          audioClient.setStyle('');
          saveVoiceSettings(voiceSettingsPath, { ttsVoice: 'Kore', ttsStyle: '' });
          await interaction.reply('🔄 Voz do Gemini restaurada para **`Kore`** e estilo redefinido para **neutro**.');
          return;
        }

        if (sub === 'set') {
          const rawVoice = interaction.options.getString('voz');
          const rawStyle = interaction.options.getString('estilo');
          const shouldTest = interaction.options.getBoolean('testar') ?? true;

          if (!rawVoice && rawStyle === null) {
            await interaction.reply({
              content: 'Informe pelo menos `voz` ou `estilo`! Ex.: `/voice set voz:Puck estilo:animado e amigavel`. Use `/voice list` para ver todas as 30 vozes.',
              flags: MessageFlags.Ephemeral,
            });
            return;
          }

          if (rawVoice) {
            const resolved = resolveVoiceName(rawVoice);
            if (!resolved) {
              await interaction.reply({
                content: `❌ Nome de voz invalido: \`${rawVoice}\`. Use \`/voice list\` para ver as 30 vozes disponiveis.`,
                flags: MessageFlags.Ephemeral,
              });
              return;
            }
            audioClient.setVoice(resolved);
          }

          if (rawStyle !== null) {
            audioClient.setStyle(normalizeStyle(rawStyle));
          }

          const updated = audioClient.getVoiceSettings();
          saveVoiceSettings(voiceSettingsPath, {
            ttsVoice: updated.ttsVoice,
            ttsStyle: updated.ttsStyle,
          });

          const session = voiceManager.getSession(interaction.guildId);
          const willSpeakPreview = Boolean(shouldTest && session && voiceManager.ttsEnabled);

          await interaction.reply(
            [
              `🗣️ Voz do Gemini atualizada e salva!`,
              `- **Voz:** \`${updated.ttsVoice}\``,
              `- **Tom/Estilo:** ${updated.ttsStyle ? `\`${updated.ttsStyle}\`` : '*padrao (neutro)*'}`,
              willSpeakPreview ? '- 🔊 Falando frase de teste na call agora...' : '',
            ]
              .filter(Boolean)
              .join('\n')
          );

          if (willSpeakPreview) {
            const previewText = updated.ttsStyle
              ? `Olá! Agora estou falando com a voz ${updated.ttsVoice}, no estilo ${updated.ttsStyle}.`
              : `Olá! Agora estou falando com a voz ${updated.ttsVoice}.`;
            voiceManager.speakText(session, previewText).catch(() => {});
          }
          return;
        }
      }

      if (commandName === 'link') {
        const code = interaction.options.getString('codigo', true);
        await interaction.deferReply({ flags: MessageFlags.Ephemeral });
        const res = await bridgeClient.linkAccount({
          code,
          discordUserId: interaction.user.id,
          discordUsername: interaction.member?.displayName || interaction.user.username,
        });
        if (res.success) {
          await interaction.editReply(
            `✅ Conta vinculada ao jogador **${res.minecraftName}**! Agora sua memoria privada, contexto no jogo, visao e permissoes estao sincronizados.`
          );
        } else {
          await interaction.editReply(`❌ ${res.error || 'Nao foi possivel vincular.'}`);
        }
        return;
      }

      if (commandName === 'unlink') {
        await interaction.deferReply({ flags: MessageFlags.Ephemeral });
        const res = await bridgeClient.unlinkAccount({ discordUserId: interaction.user.id });
        await interaction.editReply(
          res.unlinked
            ? '✅ Sua conta do Discord foi desvinculada do Minecraft.'
            : 'Sua conta nao estava vinculada.'
        );
        return;
      }

      if (commandName === 'clear') {
        const isPublic = interaction.options.getBoolean('publico') || false;
        await interaction.deferReply({ flags: MessageFlags.Ephemeral });
        const res = await bridgeClient.clearMemory({
          discordUserId: interaction.user.id,
          scope: isPublic ? 'public' : 'private',
        });
        if (res.success) {
          await interaction.editReply(
            `🧹 Memoria **${res.scope}** limpa (${res.removedMessages} mensagens removidas).`
          );
        } else {
          await interaction.editReply(`❌ ${res.error || 'Falha ao limpar memoria.'}`);
        }
        return;
      }

      if (commandName === 'status') {
        await interaction.deferReply({ flags: MessageFlags.Ephemeral });
        const health = await bridgeClient.health();
        const session = voiceManager.getSession(interaction.guildId);
        const musicSnap = musicManager.getQueueSnapshot(interaction.guildId);
        const voiceCfg = audioClient.getVoiceSettings();
        const voiceLine = `- **Voz TTS:** \`${voiceCfg.ttsVoice}\` | **Estilo:** ${voiceCfg.ttsStyle ? `\`${voiceCfg.ttsStyle}\`` : 'neutro'} (${voiceCfg.ttsModel})`;
        const musicLine = `- **Musica online:** yt-dlp=${musicToolsStatus.ytdlp ? 'OK' : 'FALTANDO'}, ffmpeg=${musicToolsStatus.ffmpeg ? 'OK' : 'FALTANDO'} | ${musicSnap.currentTrack ? `Tocando: ${musicSnap.currentTrack.title} (vol ${musicSnap.volumePercent}%)` : 'Parada'}`;

        if (health.ok) {
          await interaction.editReply(
            [
              '✅ **Ponte Minecraft Online**',
              `- **Modelo Gemini:** \`${health.model}\``,
              `- **Jogadores online:** ${health.onlinePlayers}/${health.maxPlayers}`,
              `- **Contas vinculadas:** ${health.linkedAccounts}`,
              `- **Memoria publica:** ${health.publicMemorySize} msgs`,
              `- **Visao 3D / Tela:** ${health.raycastVisionEnabled ? 'ON' : 'OFF'} / ${health.screenCaptureEnabled ? 'ON' : 'OFF'}`,
              `- **Call de voz:** ${session ? `Conectado em ${session.voiceChannel.name}` : 'Desconectado'} (modo: ${voiceManager.voiceMode}, TTS: ${voiceManager.ttsEnabled ? 'ON' : 'OFF'})`,
              voiceLine,
              musicLine,
            ].join('\n')
          );
        } else {
          await interaction.editReply(`❌ Ponte Minecraft offline: ${health.error}\n${voiceLine}\n${musicLine}`);
        }
        return;
      }

      if (commandName === 'ask') {
        const pergunta = interaction.options.getString('pergunta', true);
        const isPrivate = interaction.options.getBoolean('privado') || false;
        const imgAttachment = interaction.options.getAttachment('imagem');
        await interaction.deferReply({ flags: isPrivate ? MessageFlags.Ephemeral : undefined });

        const attachments = imgAttachment
          ? await downloadImageAttachments(new Map([[imgAttachment.id, imgAttachment]]))
          : [];

        const res = await bridgeClient.chat({
          prompt: pergunta,
          discordUserId: interaction.user.id,
          discordUsername: interaction.member?.displayName || interaction.user.username,
          visibility: isPrivate ? 'PRIVATE' : 'PUBLIC',
          source: 'discord_chat',
          attachments,
        });

        if (!res.success) {
          await interaction.editReply(`❌ ${res.error || 'Erro ao consultar Gemini.'}`);
          return;
        }

        const chunks = splitDiscordMessage(res.reply);
        await interaction.editReply(chunks[0] || 'Sem resposta.');
        for (let i = 1; i < chunks.length; i++) {
          await interaction.followUp({
            content: chunks[i],
            flags: isPrivate ? MessageFlags.Ephemeral : undefined,
          });
        }
      }
    } catch (err) {
      console.error(`[Discord] Erro no comando /${commandName}:`, err);
      const replyContent = `❌ Erro inesperado: ${err.message}`;
      if (interaction.deferred || interaction.replied) {
        await interaction.editReply(replyContent).catch(() => {});
      } else {
        await interaction.reply({ content: replyContent, flags: MessageFlags.Ephemeral }).catch(() => {});
      }
    }
  });

  // Handle Discord Text Messages + Image/Screenshot Attachments
  client.on(Events.MessageCreate, async (message) => {
    if (message.author.bot) return;

    const isAutoChannel =
      Boolean(config.autoChatChannelId) && message.channelId === config.autoChatChannelId;
    const isReplyToBot = Boolean(
      message.reference?.messageId &&
        message.mentions?.repliedUser?.id === client.user?.id
    );

    const parsed = parseDiscordTextTrigger(
      message.content,
      client.user?.id,
      isAutoChannel,
      isReplyToBot
    );

    const hasImageAttachments = message.attachments.some((att) => {
      const mime = String(att.contentType || '').split(';')[0].trim().toLowerCase();
      return SUPPORTED_IMAGE_MIME.has(mime || inferImageMimeFromName(att.name));
    });

    if (!parsed.triggered) {
      return;
    }

    if (!parsed.prompt && !hasImageAttachments) {
      await message.reply(
        'Use `@gemini-public <pergunta>`, `@gemini-private <pergunta>`, `/falar`, `/play <musica>`, ou envie um print junto com sua pergunta!'
      );
      return;
    }

    try {
      await message.channel.sendTyping();
      const attachments = await downloadImageAttachments(message.attachments);
      const res = await bridgeClient.chat({
        prompt: parsed.prompt,
        discordUserId: message.author.id,
        discordUsername: message.member?.displayName || message.author.username,
        visibility: parsed.visibility,
        source: 'discord_chat',
        attachments,
      });

      if (!res.success) {
        await message.reply(`❌ ${res.error || 'Erro ao consultar Gemini.'}`);
        return;
      }

      const chunks = splitDiscordMessage(res.reply);
      if (parsed.visibility === 'PRIVATE') {
        for (const chunk of chunks) {
          await message.author.send(`✨ **[Gemini Privado]** ${chunk}`);
        }
        if (message.guild) {
          await message.react('📩').catch(() => {});
        }
      } else {
        for (let i = 0; i < chunks.length; i++) {
          if (i === 0) {
            await message.reply(chunks[i]);
          } else {
            await message.channel.send(chunks[i]);
          }
        }
      }
    } catch (err) {
      console.error('[Discord] Erro ao responder mensagem:', err);
      await message.reply(`❌ Erro ao processar sua mensagem: ${err.message}`).catch(() => {});
    }
  });

  const shutdown = () => {
    console.log('[Discord] Encerrando bot...');
    actionPoller.stop();
    try {
      hotkeyServer?.close();
    } catch {
      // ignore
    }
    voiceManager.leaveAll();
    client.destroy();
    process.exit(0);
  };
  process.on('SIGINT', shutdown);
  process.on('SIGTERM', shutdown);

  await client.login(config.discordToken);
}

main().catch((err) => {
  console.error('[Discord] Falha fatal ao iniciar bot:', err);
  process.exit(1);
});
