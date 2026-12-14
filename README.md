# Gemini Chat — Forge 1.20.1 + Bot de Voz, Música & Imagens no Discord (v2.4.0)

Mod para **Minecraft Forge 1.20.1** (pronto para modpacks como **Cursed Walking**) que integra o **Google Gemini** ao chat do jogo e a um **bot de voz, música online e imagens no Discord**, compartilhando a **mesma memória persistente**, contexto sob demanda do servidor, visão 3D, captura opcional de tela do Minecraft, **atalho de teclado para falar sem sair do jogo** e **controle de música do Discord direto de dentro do Minecraft**.

> **Instalação flexível:**
> - **No servidor:** obrigatório colocar o `.jar` em `mods/`.
> - **Nos jogadores (cliente):** **totalmente opcional**! Quem não instalar entra normalmente no modpack original e já usa chat + visão 3D (`look_at_target`) + `/gemini play` + voz/música/prints no Discord. Quem instalar o mesmo `.jar` na pasta `mods/` do cliente desbloqueia a **captura real da tela do Minecraft** (`capture_player_screen`) e a **tecla de atalho `F8`/`F9` no teclado** para falar com o Gemini no Discord sem dar Alt+Tab!

---

## O que tem na v2.4.0

### 1. Tecla de Atalho no Teclado (sem abrir o Discord!)
- **Dentro do Minecraft (mod no cliente):** aperte **`F8`** (público) ou **`F9`** (privado) a qualquer momento — totalmente personalizável em **Opções → Controles → Gemini Chat** (inclusive botões laterais do mouse!). O Minecraft exibe um aviso acima da hotbar com um ping sonoro avisando que o Gemini abriu seu microfone no Discord (e o bot até entra na sua call automaticamente se ainda não estiver nela!).
- **Global no Windows (`discord-bot/atalho-teclado.bat`):** não instalou o mod no cliente ou quer usar fora do jogo? Dê dois cliques em **`atalho-teclado.bat`** (zero instalação!) e aperte **`F8`** em qualquer tela/jogo (`Shift+F8` interrompe a fala do Gemini).
- **Via comando no Minecraft:** `/gemini falar` ou `/gemini falar privado`.

### 2. Voz (TTS) Ultra-Rápida com Streaming SSE em Tempo Real
- Em vez de esperar o áudio inteiro ser gerado antes de tocar, a `v2.4.0` usa o endpoint oficial de **streaming SSE** (`:streamGenerateContent?alt=sse`) do Gemini 3.8 TTS com conversão de PCM em tempo real (JS puro) e pré-buffer de apenas ~120ms — começando a falar assim que o primeiro trecho de áudio chega!
- Além disso, o texto no canal do Discord e o áudio na call disparam **em paralelo**, e o botão **⏹️ Parar Fala** (ou `Shift+F8`) aborta o download instantaneamente.

### 3. Integração Bidirecional Minecraft ↔ Discord (Música direto do Mine!)
- **Via chat/IA dentro do Minecraft:** digite `@gemini /play Linkin Park`, `@gemini toca uma música animada`, `@gemini pula a música`, `@gemini pausa` ou `@gemini volume 40` — o Gemini agora tem a ferramenta **`control_discord_music`** e controla a call do Discord de verdade!
- **Comandos diretos (instantâneos, sem chamar a IA):** `/gemini play <busca ou link>`, `/gemini music pause|resume|skip|stop|queue|volume <0-150>`.
- **Auto-join inteligente:** se sua conta estiver vinculada (`/gemini link` → `/link <codigo>`) e o bot não estiver em nenhuma call ainda, ele entra automaticamente na sua call atual do Discord!

### 4. Modo Rápido + Consultas Sob Demanda (zero lag em conversa normal!)
- **Consultas pesadas só quando você pedir (`onDemandToolsOnly = true`):** conversas casuais **não** consultam o mundo/inventário/bioma nem tocam na thread principal do servidor Minecraft.
- **Modo de raciocínio rápido (`thinkingLevel = "FAST"`):** aplica `MINIMAL` no `gemini-3.5-flash-lite` (e `LOW` no `gemini-3.8-flash`) no chat e no STT.
- **Modo Botão / Tecla padrão na call (`VOICE_MODE=ptt`):** zero captura de conversa normal na call!

### 5. Chat, Memória Persistente & Visão em 3 Camadas
- `@gemini-public`, `@gemini-private`, `@gemini`, memória persistente compartilhada (`config/geminichat-memory.json`).
- **Visão 3D (`look_at_target`)**, **Captura real da tela do Minecraft (`capture_player_screen`)** e **Prints no Discord**.
- **30 vozes prontas + tom/estilo ao vivo (`/voice set`)** e **música online (`yt-dlp` + `ffmpeg`)** com pausa/retomada automática quando o Gemini fala.
- **Ferramentas OP protegidas** (`CommandGuard` + auditoria): `inspect_other_player` e `run_server_command`.

---

## Instalação Rápida — Mod Forge 1.20.1

1. Baixe `geminichat-forge-1.20.1-2.4.0.jar` na aba [**Releases**](../../releases).
2. Coloque o `.jar` na pasta `mods/` do seu **servidor Forge 1.20.1**.
   - *(Recomendado)* Coloque o mesmo `.jar` na pasta `mods/` do cliente dos jogadores para liberar a **tecla `F8` de falar no Discord dentro do jogo** e a **captura real de tela (`capture_player_screen`)**.
3. Inicie o servidor para gerar `config/geminichat.toml`.
4. Crie sua chave no **Google AI Studio** (https://aistudio.google.com/apikey) e coloque em `config/geminichat.toml`:
   ```toml
   [api]
   apiKey = "SUA_API_KEY_AQUI"
   model = "gemini-3.5-flash-lite"
   thinkingLevel = "FAST"
   ```
5. Rode `/gemini reload` e confirme com `/gemini status`.

---

## Instalação Rápida — Bot de Voz, Música & Imagens no Discord

Requisitos: **Node.js 18.18+** (recomendado Node 22 LTS) e, para música online, **`yt-dlp` + `ffmpeg`** (`winget install yt-dlp.yt-dlp Gyan.FFmpeg` no Windows).

1. No servidor Minecraft (como OP ou no console), ative a ponte HTTP local gerando um token seguro:
   ```text
   /gemini bridge gentoken
   ```
   Copie o `BRIDGE_TOKEN` gerado.
2. Baixe `gemini-discord-bot-v2.4.0.zip` na aba [**Releases**](../../releases) (ou use a pasta [`discord-bot/`](discord-bot/)).
3. Crie um bot no [Discord Developer Portal](https://discord.com/developers/applications):
   - Em **Bot → Privileged Gateway Intents**, ative **Message Content Intent**.
   - Convide o bot para seu servidor com permissões de **ler/enviar mensagens**, **conectar/falar em voz** e **usar comandos de aplicativo**.
4. Dentro da pasta `discord-bot/`:
   ```bash
   cp .env.example .env
   # Edite o arquivo .env com DISCORD_TOKEN, GEMINI_API_KEY e BRIDGE_TOKEN
   npm install
   npm start
   ```
5. Vincule sua conta do Minecraft ao Discord (necessário para a tecla `F8`, auto-join, memória privada e visão):
   - No Minecraft: `/gemini link`
   - No Discord: `/link <CODIGO>`
6. Entre em uma call no Discord e aperte **`F8`** direto dentro do Minecraft (ou rode `atalho-teclado.bat` no Windows, ou use `/join` + botão)!

Veja mais detalhes em [`discord-bot/README.md`](discord-bot/README.md).

---

## Comandos no Minecraft

| Comando / Atalho | Permissão | Descrição |
| --- | --- | --- |
| Tecla **`F8`** / **`F9`** *(mod cliente)* | Todos | Abre seu microfone do Gemini no Discord (público / privado) sem sair do jogo |
| `/gemini falar [privado]` | Todos | Abre seu microfone do Gemini no Discord via comando |
| `/gemini play <busca ou link>` | Todos | Toca música online na sua call do Discord direto do Minecraft |
| `/gemini music pause\|resume\|skip\|stop\|queue\|volume` | Todos | Controla a reprodução e fila de músicas do Discord direto do Minecraft |
| `/gemini public <mensagem>` | Todos | Pergunta ao Gemini no chat público (aceita pedidos de música também!) |
| `/gemini private <mensagem>` | Todos | Pergunta ao Gemini no privado |
| `/gemini model [nome]` | Todos / OP | Mostra ou altera o modelo Gemini ativo (com autocompletar) |
| `/gemini vision [on\|off\|status]` | Todos | Controla sua permissão de captura de tela neste servidor |
| `/geminiclient vision [on\|off\|status]` | Cliente opcional | Controla a captura de tela localmente no seu PC |
| `/gemini link` / `/gemini unlink` | Todos | Vincula ou desvincula sua conta do Discord |
| `/gemini bridge status\|gentoken` | OP | Mostra status (e se o bot está conectado) ou gera o `BRIDGE_TOKEN` |
| `/gemini clear [public]` | Todos / OP | Limpa sua memória privada ou a memória pública |
| `/gemini status` | Todos | Mostra modelo, thinking, consultas sob demanda, ponte/bot e vínculo Discord |
| `/gemini reload` | OP | Recarrega `config/geminichat.toml` e reinicia a bridge se necessário |

## Comandos no Discord

| Comando / Uso | Descrição |
| --- | --- |
| `/join` / `/leave` | Entra na call e abre o **Painel de Voz** com botões (ou desconecta) |
| `/falar [privado]` | Escuta apenas a sua próxima frase (15s) sem capturar a conversa normal da call |
| `atalho-teclado.bat` *(Windows)* | Atalho global `F8` (falar) e `Shift+F8` (parar fala) em qualquer janela |
| `/play <busca ou link>` | Busca e toca música online (YouTube, SoundCloud, playlists) na call |
| `/pause` / `/resume` / `/skip` / `/stop` | Controla a reprodução e a fila de músicas |
| `/queue` / `/volume <0-150>` | Mostra a fila de músicas ou ajusta o volume |
| `/voice-mode <ptt\|wakeword\|always>` | Alterna entre Botão/F8/`/falar` (padrão), palavra-chave ou sempre ouvindo |
| `/tts <true\|false>` | Liga/desliga resposta falada (voz) do Gemini na call |
| `/voice set\|list\|status\|reset` | Escolhe entre as 30 vozes do Gemini + tom/estilo ao vivo (com teste na call e salvo em disco) |
| `/link <codigo>` / `/unlink` | Vincula ou desvincula sua conta do Minecraft |
| `/ask <pergunta> [privado] [imagem]` | Faz uma pergunta (com print opcional) usando a memória compartilhada |
| `/clear [publico]` | Limpa memória privada (ou pública se OP vinculado) |
| `/status` | Verifica conexão com o servidor Minecraft Forge, voz e música |
| Enviar print/imagem + `@gemini` ou `@Bot` | Analisa prints/imagens diretamente no chat do Discord |

---

## Compilar e Testar do Código-Fonte

### Mod Forge 1.20.1 (requer JDK 17)
```bash
./gradlew test build
# JAR gerado em: build/libs/geminichat-forge-1.20.1-2.4.0.jar
```

### Bot do Discord (requer Node.js 18.18+)
```bash
cd discord-bot
npm install
npm test
```

---

## Licença

MIT — veja [LICENSE](LICENSE).
