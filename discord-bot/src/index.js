import { Client, Events, GatewayIntentBits, MessageFlags } from 'discord.js';
import { BridgeClient } from './bridgeClient.js';
import { registerSlashCommands } from './commands.js';
import { loadConfig, validateConfig } from './config.js';
import { GeminiAudioClient } from './geminiAudio.js';
import { VoiceManager } from './voiceManager.js';
import { parseDiscordTextTrigger } from './wakeword.js';

const SUPPORTED_IMAGE_MIME = new Set(['image/png', 'image/jpeg', 'image/jpg', 'image/webp', 'image/gif']);
const MAX_IMAGE_BYTES = 6 * 1024 * 1024;
const MAX_IMAGES_PER_MESSAGE = 4;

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

  const bridgeClient = new BridgeClient({
    bridgeUrl: config.bridgeUrl,
    bridgeToken: config.bridgeToken,
  });

  const audioClient = new GeminiAudioClient({
    apiKey: config.geminiApiKey,
    apiBaseUrl: config.geminiApiBaseUrl,
    sttModel: config.sttModel,
    ttsModel: config.ttsModel,
    ttsVoice: config.ttsVoice,
  });

  const voiceManager = new VoiceManager({
    config,
    audioClient,
    bridgeClient,
  });

  const client = new Client({
    intents: [
      GatewayIntentBits.Guilds,
      GatewayIntentBits.GuildVoiceStates,
      GatewayIntentBits.GuildMessages,
      GatewayIntentBits.MessageContent,
      GatewayIntentBits.DirectMessages,
    ],
  });

  client.once(Events.ClientReady, async (readyClient) => {
    console.log(`[Discord] Bot logado como ${readyClient.user.tag}`);
    try {
      await registerSlashCommands({
        token: config.discordToken,
        clientId: readyClient.user.id,
        guildId: config.discordGuildId,
      });
    } catch (err) {
      console.error('[Discord] Erro ao registrar comandos slash:', err.message);
    }

    const health = await bridgeClient.health();
    if (health.ok) {
      console.log(
        `[Bridge] Conectado ao servidor Minecraft! Modelo: ${health.model} | Jogadores online: ${health.onlinePlayers}/${health.maxPlayers}`
      );
    } else {
      console.warn(`[Bridge] Aviso: servidor Minecraft ainda nao acessivel em ${config.bridgeUrl} (${health.error})`);
    }
  });

  // Handle Slash Commands
  client.on(Events.InteractionCreate, async (interaction) => {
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
        await voiceManager.join({ voiceChannel, textChannel: interaction.channel });
        const modeDesc =
          voiceManager.voiceMode === 'wakeword'
            ? `palavra-chave (${config.wakeWords.join(', ')})`
            : 'sempre ouvindo';
        await interaction.editReply(
          `🎙️ Conectado em **${voiceChannel.name}**! Modo: **${modeDesc}** | Voz (TTS): **${voiceManager.ttsEnabled ? 'ON' : 'OFF'}**.`
        );
        return;
      }

      if (commandName === 'leave') {
        const left = voiceManager.leave(interaction.guildId);
        await interaction.reply(left ? '👋 Sai do canal de voz.' : 'Nao estou em nenhum canal de voz.');
        return;
      }

      if (commandName === 'voice-mode') {
        const mode = interaction.options.getString('modo', true);
        voiceManager.setVoiceMode(mode);
        await interaction.reply(
          `🎚️ Modo de voz alterado para: **${mode === 'always' ? 'Sempre ouvindo' : `Palavra-chave (${config.wakeWords.join(', ')})`}**.`
        );
        return;
      }

      if (commandName === 'tts') {
        const ativo = interaction.options.getBoolean('ativo', true);
        voiceManager.setTtsEnabled(ativo);
        await interaction.reply(`🔊 Resposta por voz (TTS) na call: **${ativo ? 'ATIVADA' : 'DESATIVADA'}**.`);
        return;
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
            ].join('\n')
          );
        } else {
          await interaction.editReply(`❌ Ponte Minecraft offline: ${health.error}`);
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
        'Use `@gemini-public <pergunta>`, `@gemini-private <pergunta>`, ou envie um print junto com sua pergunta!'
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
