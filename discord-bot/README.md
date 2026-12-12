# Gemini Chat — Bot de Voz, Música Online & Imagens no Discord (`v2.3.0`)

Bot companheiro em **Node.js** que se conecta à ponte HTTP local do mod **Gemini Chat (Forge 1.20.1)** para compartilhar a mesma memória de conversa, contexto sob demanda do Minecraft, visão 3D, captura de tela opcional, ferramentas do servidor e **música online na call**.

## Requisitos

- **Node.js 18.18+** (recomendado **Node.js 22 LTS**)
- Mod **Gemini Chat v2.3.0+** rodando no servidor Minecraft Forge 1.20.1 com a ponte ativada (`/gemini bridge gentoken`)
- **Para voz do Gemini (STT/TTS) e prints:** zero dependências externas de sistema (conversão de áudio em JS puro + `opusscript`, `@noble/ciphers` e `@snazzah/davey` já vêm no `npm install`).
- **Para tocar música online na call (`/play` e voz):** instale **`yt-dlp`** e **`ffmpeg`** no computador onde o bot roda:
  - **Windows (PowerShell):**
    ```powershell
    winget install yt-dlp.yt-dlp Gyan.FFmpeg
    ```
    *(Depois feche e abra o terminal novamente para o Windows reconhecer `yt-dlp` e `ffmpeg` no `PATH`.)*
  - **Linux (Ubuntu/Debian):**
    ```bash
    sudo apt-get update && sudo apt-get install -y ffmpeg yt-dlp
    ```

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
   - *(Opcional)* `DISCORD_GUILD_ID` (ID do seu servidor Discord para os comandos aparecerem na hora)

4. Instale e inicie:
   ```bash
   npm install
   npm start
   ```

## Modo Botão / Push-to-Talk (`VOICE_MODE=ptt` — Padrão da v2.3.0)

Por padrão, o bot **não captura nem transcreve** a conversa normal dos amigos na call (0% de uso de API e sem spam no terminal):
- Ao rodar `/join`, o bot posta um **Painel de Voz com botões**:
  - **🎙️ Falar com Gemini** — escuta apenas **a sua próxima frase** (janela de 15s) e responde na call!
  - **🔒 Falar Privado** — escuta sua próxima frase e envia a resposta só na sua DM.
  - **⏹️ Parar Fala** — interrompe o Gemini imediatamente caso ele esteja falando.
  - **⏯️ Música** / **⏭️ Pular** — controla a música com 1 clique.
- Você também pode usar `/falar` (ou `/falar privado:true`) em qualquer canal.
- Se preferir voltar para palavra-chave automática, use `/voice-mode wakeword` (ou `/voice-mode always`).

## Voz e Tom/Estilo do Gemini na Call (`/voice`)

Você pode escolher entre as **30 vozes prontas** do Gemini (14 femininas e 16 masculinas, ou um ID customizado do Google AI Studio) e ainda definir um **tom/estilo de fala** ao vivo no Discord — tudo salvo automaticamente em `voice-settings.json`:

- `/voice set voz:<nome> estilo:<tom> [testar:true|false]` — troca a voz e/ou o estilo na hora (com autocompletar e frase de teste imediata se o bot estiver na call!).
  - Exemplos de estilo: `animado e amigavel`, `serio, tenso e dramatico como sobrevivente de apocalipse zumbi`, `sussurrando com suspense`, `narrador epico de filme`, `neutro` (para limpar o estilo).
- `/voice list` — mostra todas as 30 vozes prontas com descrição.
- `/voice status` — mostra a voz, o estilo e o modelo TTS ativos.
- `/voice reset` — volta para a voz padrão (`Kore`) e estilo neutro.

## Música Online na Call (Comandos e Voz)

Quando o Gemini precisar falar uma resposta na call enquanto uma música estiver tocando, o bot **pausa a música automaticamente**, fala a resposta e **retoma a música exatamente de onde parou**.

### Comandos Slash
- `/play <busca ou link>` — entra na sua call automaticamente, busca online (YouTube, SoundCloud, links e playlists de até 20 faixas) e toca/enfileira.
- `/pause` / `/resume` — pausa ou retoma a música.
- `/skip` — pula para a próxima da fila.
- `/stop` — para a música e limpa a fila.
- `/queue` — mostra o que está tocando, volume e a fila.
- `/volume <0-150>` — ajusta o volume em tempo real.

### Por voz na call (clicando em **🎙️ Falar com Gemini** ou em modo `wakeword`)
- *"toca Linkin Park In The End"* (ou *"coloca música de apocalipse"*)
- *"pausa a música"* / *"continua a música"*
- *"pula a música"* / *"para a música"*
- *"volume 40"*
- *"qual música está tocando?"*

## Dicas de uso (Minecraft + Visão)

- **Vincular conta:** rode `/gemini link` no Minecraft e depois `/link <CODIGO>` no Discord. Com a conta vinculada, você pode falar *"olha minha tela"* ou *"o que eu estou mirando?"* e ele consulta seu jogador ao vivo (e **só** consulta o jogo quando você pede!).
- **Prints no Discord:** cole um print no chat marcando `@Bot`, escrevendo `@gemini-public` / `@gemini-private`, usando `/ask` ou enviando no canal configurado em `AUTO_CHAT_CHANNEL_ID`.
