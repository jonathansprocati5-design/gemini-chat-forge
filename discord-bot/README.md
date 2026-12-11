# Gemini Chat — Bot de Voz & Imagens no Discord

Bot companheiro em **Node.js** que se conecta à ponte HTTP local do mod **Gemini Chat (Forge 1.20.1)** para compartilhar a mesma memória de conversa, contexto em tempo real do Minecraft, visão 3D, captura de tela opcional e ferramentas do servidor.

## Requisitos

- **Node.js 18.18+** (recomendado **Node.js 22 LTS**)
- Mod **Gemini Chat v2.0.0+** rodando no servidor Minecraft Forge 1.20.1 com a ponte ativada (`/gemini bridge gentoken`)
- **Zero dependências externas de sistema:** não precisa instalar `ffmpeg` nem compilador C++ manualmente (a conversão de áudio é feita em JavaScript puro, e `opusscript`, `@noble/ciphers` e `@snazzah/davey` já vêm no `npm install`).

## Configuração passo a passo

1. No [Discord Developer Portal](https://discord.com/developers/applications):
   - Crie uma aplicação → aba **Bot** → copie o **Token**.
   - Ative **Message Content Intent** em *Privileged Gateway Intents*.
   - Em **OAuth2 → URL Generator**, marque `bot` e `applications.commands`, e as permissões:
     - `Send Messages`, `Read Message History`, `Add Reactions`, `Connect`, `Speak`.
   - Abra o link gerado para adicionar o bot no seu servidor Discord.

2. No servidor Minecraft (como OP ou no console), rode:
   ```text
   /gemini bridge gentoken
   ```
   Copie o token exibido.

3. Nesta pasta (`discord-bot/`), copie `.env.example` para `.env` e preencha:
   - `DISCORD_TOKEN`
   - `GEMINI_API_KEY`
   - `BRIDGE_TOKEN` (o token gerado no passo 2)
   - *(Opcional)* `DISCORD_GUILD_ID` (ID do seu servidor Discord para os comandos `/join`, `/link`, etc. aparecerem instantaneamente)

4. Instale e inicie:
   ```bash
   npm install
   npm start
   ```

## Dicas de uso

- **Vincular conta:** rode `/gemini link` no Minecraft e depois `/link <CODIGO>` no Discord. Com a conta vinculada, você pode falar na call *"Gemini, olha minha tela"* ou *"Gemini, o que eu estou mirando?"* e ele consulta seu jogador ao vivo!
- **Resposta privada na call:** diga *"Gemini no privado, qual meu inventário?"* — a resposta vai só na sua DM do Discord.
- **Prints no Discord:** cole um print no chat marcando `@Bot`, escrevendo `@gemini-public` / `@gemini-private`, usando `/ask` ou enviando no canal configurado em `AUTO_CHAT_CHANNEL_ID`.
