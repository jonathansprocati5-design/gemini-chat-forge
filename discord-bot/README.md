# Gemini Chat — Bot de Voz, Música Online & Imagens no Discord (`v2.4.0`)

Bot companheiro em **Node.js** que se conecta à ponte HTTP bidirecional do mod **Gemini Chat (Forge 1.20.1)** para compartilhar a mesma memória de conversa, contexto sob demanda do Minecraft, visão 3D, captura de tela opcional, **tecla de atalho no teclado**, **streaming TTS em tempo real** e **música online na call (controlável direto de dentro do Minecraft!)**.

## Requisitos

- **Node.js 18.18+** (recomendado **Node.js 22 LTS**)
- Mod **Gemini Chat v2.4.0+** rodando no servidor Minecraft Forge 1.20.1 com a ponte ativada (`/gemini bridge gentoken`)
- **Para voz do Gemini (STT + Streaming TTS em tempo real) e prints:** zero dependências externas de sistema (conversão PCM em JS puro + `opusscript`, `@noble/ciphers` e `@snazzah/davey` já vêm no `npm install`).
- **Para tocar música online na call (`/play`, `/gemini play` no Minecraft e voz):** instale **`yt-dlp`** e **`ffmpeg`** no computador onde o bot roda:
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

## Tecla de Atalho sem Abrir o Discord (`VOICE_MODE=ptt`)

Por padrão, o bot **não captura nem transcreve** a conversa normal dos amigos na call (0% de uso de API e sem spam no terminal). Para abrir o microfone do Gemini sem dar Alt+Tab pro Discord:

1. **Tecla nativa dentro do Minecraft (melhor opção — funciona para todos os jogadores com o mod no cliente):**
   - Vincule sua conta 1 vez: `/gemini link` no Minecraft → `/link <CODIGO>` no Discord.
   - Aperte **`F8`** (falar público) ou **`F9`** (falar privado) dentro do Minecraft! Você pode trocar a tecla em **Opções → Controles → Gemini Chat** (aceita até botões laterais do mouse).
2. **Atalho Global no Windows (`atalho-teclado.bat` — funciona em qualquer tela/jogo, sem mod no cliente):**
   - Com o bot rodando (`npm start`), dê dois cliques em **`atalho-teclado.bat`**.
   - Aperte **`F8`** (configurável em `HOTKEY_KEY` no `.env`) para abrir o microfone com um beep sutil, ou **`Shift+F8`** para interromper a fala do Gemini.
3. **Painel de Botões no Discord (`/join`) ou `/falar`:**
   - Botões **🎙️ Falar com Gemini**, **🔒 Falar Privado**, **⏹️ Parar Fala**, **⏯️ Música** e **⏭️ Pular**.

## Voz Ultra-Rápida (Streaming SSE) e Tom/Estilo (`/voice`)

- O bot usa **`TTS_STREAMING=true`** por padrão (`:streamGenerateContent?alt=sse` no Gemini 3.8 TTS), começando a falar na call assim que chegam os primeiros ~120ms de áudio, em paralelo com o texto no canal!
- Você pode escolher entre as **30 vozes prontas** do Gemini e um **tom/estilo de fala** ao vivo — tudo salvo em `voice-settings.json`:
  - `/voice set voz:<nome> estilo:<tom> [testar:true|false]`
  - `/voice list` | `/voice status` | `/voice reset`

## Música Online na Call (Discord + Minecraft!)

Quando o Gemini precisar falar enquanto uma música estiver tocando, o bot **pausa a música automaticamente**, fala a resposta e **retoma a música exatamente de onde parou**.

### Direto de dentro do Minecraft (v2.4.0)
- Comandos instantâneos: `/gemini play <busca ou link>`, `/gemini music pause|resume|skip|stop|queue|volume <0-150>`
- Pelo chat com a IA: `@gemini /play Linkin Park`, `@gemini toca uma música de terror`, `@gemini pula a música`, `@gemini volume 40`

### No Discord (Slash e Voz)
- `/play <busca ou link>`, `/pause`, `/resume`, `/skip`, `/stop`, `/queue`, `/volume <0-150>`
- Por voz (apertando `F8` ou clicando em **🎙️ Falar com Gemini**): *"toca Linkin Park"*, *"pausa a música"*, *"pula"*, *"volume 40"*, *"qual música está tocando?"*
