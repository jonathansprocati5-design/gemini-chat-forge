import { REST, Routes, SlashCommandBuilder } from 'discord.js';

export function buildSlashCommands() {
  return [
    new SlashCommandBuilder()
      .setName('join')
      .setDescription('Faz o Gemini entrar na sua call de voz e comecar a ouvir.'),

    new SlashCommandBuilder()
      .setName('leave')
      .setDescription('Desconecta o Gemini da call de voz atual.'),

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
      .setDescription('Mostra o status da conexao com o servidor Minecraft Forge e do bot de voz.'),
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
