import { ActionRowBuilder, ButtonBuilder, ButtonStyle, REST, Routes, SlashCommandBuilder } from 'discord.js';

export const PANEL_BUTTON_IDS = {
  PTT_PUBLIC: 'gemini_ptt_public',
  PTT_PRIVATE: 'gemini_ptt_private',
  TTS_STOP: 'gemini_tts_stop',
  MUSIC_TOGGLE: 'gemini_music_toggle',
  MUSIC_SKIP: 'gemini_music_skip',
};

/**
 * Builds the interactive Discord button bar posted on /join (and /voice-mode ptt)
 * so players can talk to Gemini on demand without the bot capturing casual call chatter.
 */
export function buildVoiceControlPanel() {
  return new ActionRowBuilder().addComponents(
    new ButtonBuilder()
      .setCustomId(PANEL_BUTTON_IDS.PTT_PUBLIC)
      .setLabel('🎙️ Falar com Gemini')
      .setStyle(ButtonStyle.Primary),
    new ButtonBuilder()
      .setCustomId(PANEL_BUTTON_IDS.PTT_PRIVATE)
      .setLabel('🔒 Falar Privado')
      .setStyle(ButtonStyle.Secondary),
    new ButtonBuilder()
      .setCustomId(PANEL_BUTTON_IDS.TTS_STOP)
      .setLabel('⏹️ Parar Fala')
      .setStyle(ButtonStyle.Danger),
    new ButtonBuilder()
      .setCustomId(PANEL_BUTTON_IDS.MUSIC_TOGGLE)
      .setLabel('⏯️ Música')
      .setStyle(ButtonStyle.Secondary),
    new ButtonBuilder()
      .setCustomId(PANEL_BUTTON_IDS.MUSIC_SKIP)
      .setLabel('⏭️ Pular')
      .setStyle(ButtonStyle.Secondary)
  );
}

export function buildSlashCommands() {
  return [
    new SlashCommandBuilder()
      .setName('join')
      .setDescription('Faz o Gemini entrar na sua call de voz e abre o painel com botao de falar.'),

    new SlashCommandBuilder()
      .setName('falar')
      .setDescription('Abre o microfone do Gemini apenas para sua proxima frase (sem capturar conversa normal).')
      .addBooleanOption((opt) =>
        opt.setName('privado').setDescription('Se true, responde apenas na sua DM sem falar na call')
      ),

    new SlashCommandBuilder()
      .setName('leave')
      .setDescription('Desconecta o Gemini da call de voz atual e para a musica.'),

    new SlashCommandBuilder()
      .setName('play')
      .setDescription('Busca e toca uma musica online na call de voz (YouTube, SoundCloud, URL, playlist).')
      .addStringOption((opt) =>
        opt
          .setName('busca')
          .setDescription('Nome da musica ou link (YouTube, SoundCloud, etc.)')
          .setRequired(true)
      ),

    new SlashCommandBuilder()
      .setName('pause')
      .setDescription('Pausa a musica atual na call.'),

    new SlashCommandBuilder()
      .setName('resume')
      .setDescription('Continua a musica pausada na call.'),

    new SlashCommandBuilder()
      .setName('skip')
      .setDescription('Pula para a proxima musica da fila.'),

    new SlashCommandBuilder()
      .setName('stop')
      .setDescription('Para a musica e limpa toda a fila (mantem o bot na call).'),

    new SlashCommandBuilder()
      .setName('queue')
      .setDescription('Mostra a musica tocando agora e a fila de reproducao.'),

    new SlashCommandBuilder()
      .setName('volume')
      .setDescription('Ajusta o volume da musica na call (0 a 150%).')
      .addIntegerOption((opt) =>
        opt
          .setName('nivel')
          .setDescription('Volume em porcentagem (ex: 50)')
          .setMinValue(0)
          .setMaxValue(150)
          .setRequired(true)
      ),

    new SlashCommandBuilder()
      .setName('voice-mode')
      .setDescription('Escolhe como o Gemini escuta na call de voz.')
      .addStringOption((opt) =>
        opt
          .setName('modo')
          .setDescription('Botao/falar (recomendado), palavra-chave ou sempre ouvindo')
          .setRequired(true)
          .addChoices(
            { name: 'Botao / /falar — nao captura conversa normal (Recomendado)', value: 'ptt' },
            { name: 'Palavra-chave (ouve toda fala para procurar "Gemini")', value: 'wakeword' },
            { name: 'Sempre ouvindo na call', value: 'always' }
          )
      ),

    new SlashCommandBuilder()
      .setName('tts')
      .setDescription('Ativa ou desativa a resposta falada (voz) do Gemini na call.')
      .addBooleanOption((opt) =>
        opt.setName('ativo').setDescription('True para responder por voz, False apenas em texto').setRequired(true)
      ),

    new SlashCommandBuilder()
      .setName('voice')
      .setDescription('Escolhe a voz e o tom/estilo de fala do Gemini na call de voz.')
      .addSubcommand((sub) =>
        sub
          .setName('set')
          .setDescription('Altera a voz e/ou o tom/estilo do Gemini (salvo automaticamente).')
          .addStringOption((opt) =>
            opt
              .setName('voz')
              .setDescription('Nome da voz (ex: Kore, Puck, Charon, Fenrir, Aoede) ou ID customizado')
              .setAutocomplete(true)
          )
          .addStringOption((opt) =>
            opt
              .setName('estilo')
              .setDescription('Tom/estilo da fala (ex: animado e amigavel, sussurrando, ou "neutro" para limpar)')
              .setAutocomplete(true)
          )
          .addBooleanOption((opt) =>
            opt
              .setName('testar')
              .setDescription('Se true e o bot estiver na call, fala uma frase curta de teste na hora (padrao: true)')
          )
      )
      .addSubcommand((sub) =>
        sub
          .setName('list')
          .setDescription('Lista todas as 30 vozes prontas do Gemini (femininas e masculinas) e exemplos de estilo.')
      )
      .addSubcommand((sub) =>
        sub.setName('status').setDescription('Mostra a voz, o tom/estilo e o modelo TTS ativos agora.')
      )
      .addSubcommand((sub) =>
        sub.setName('reset').setDescription('Volta para a voz padrao (Kore) e remove o tom/estilo personalizado.')
      ),

    new SlashCommandBuilder()
      .setName('link')
      .setDescription('Vincula sua conta do Discord ao seu jogador no Minecraft usando o codigo de /gemini link.')
      .addStringOption((opt) =>
        opt.setName('codigo').setDescription('Codigo de 6 caracteres gerado no Minecraft').setRequired(true)
      ),

    new SlashCommandBuilder()
      .setName('unlink')
      .setDescription('Desvincula sua conta do Discord do servidor Minecraft.'),

    new SlashCommandBuilder()
      .setName('ask')
      .setDescription('Pergunta algo ao Gemini com memoria compartilhada com o Minecraft (aceita print/imagem).')
      .addStringOption((opt) =>
        opt.setName('pergunta').setDescription('Sua pergunta para o Gemini').setRequired(true)
      )
      .addBooleanOption((opt) =>
        opt.setName('privado').setDescription('Se true, a resposta aparece apenas para voce (memoria privada)')
      )
      .addAttachmentOption((opt) =>
        opt.setName('imagem').setDescription('Print ou imagem opcional para o Gemini analisar')
      ),

    new SlashCommandBuilder()
      .setName('clear')
      .setDescription('Limpa a memoria compartilhada de conversa do Gemini.')
      .addBooleanOption((opt) =>
        opt.setName('publico').setDescription('Se true, limpa a memoria publica (requer OP vinculado no Minecraft)')
      ),

    new SlashCommandBuilder()
      .setName('status')
      .setDescription('Mostra o status da conexao com o servidor Minecraft Forge, voz e musica.'),
  ];
}

export async function registerSlashCommands({ token, clientId, guildId }) {
  const rest = new REST({ version: '10' }).setToken(token);
  const body = buildSlashCommands().map((cmd) => cmd.toJSON());

  if (guildId) {
    await rest.put(Routes.applicationGuildCommands(clientId, guildId), { body });
    console.log(`[Discord] Comandos slash registrados no servidor ${guildId}.`);
  } else {
    await rest.put(Routes.applicationCommands(clientId), { body });
    console.log('[Discord] Comandos slash registrados globalmente.');
  }
}
