import { REST, Routes, SlashCommandBuilder } from 'discord.js';

export function buildSlashCommands() {
  return [
    new SlashCommandBuilder()
      .setName('join')
      .setDescription('Faz o Gemini entrar na sua call de voz e comecar a ouvir.'),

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
      .setDescription('Escolhe como o Gemini ativa na call de voz.')
      .addStringOption((opt) =>
        opt
          .setName('modo')
          .setDescription('Palavra-chave ("Gemini...") ou ouvir tudo')
          .setRequired(true)
          .addChoices(
            { name: 'Palavra-chave (dizer "Gemini...")', value: 'wakeword' },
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
