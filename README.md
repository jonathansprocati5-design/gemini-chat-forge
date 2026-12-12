# Gemini Chat — Forge 1.20.1 + Bot de Voz, Música & Imagens no Discord (v2.3.0)

Mod para **Minecraft Forge 1.20.1** (pronto para modpacks como **Cursed Walking**) que integra o **Google Gemini** ao chat do jogo e a um **bot de voz, música online e imagens no Discord**, compartilhando a **mesma memória persistente**, contexto sob demanda do servidor, visão 3D, captura opcional de tela do Minecraft e ferramentas (*Function Calling*).

> **Instalação flexível:**
> - **No servidor:** obrigatório colocar o `.jar` em `mods/`.
> - **Nos jogadores (cliente):** **totalmente opcional**! Quem não instalar entra normalmente no modpack original e já usa chat + visão 3D (`look_at_target`) + voz/música/prints no Discord. Quem instalar o mesmo `.jar` na pasta `mods/` do cliente desbloqueia a **captura real da tela do Minecraft** (`capture_player_screen`) com controle total de privacidade.

---

## O que tem na v2.3.0

### 1. Modo Rápido + Consultas Sob Demanda (zero lag em conversa normal!)
- **Consultas pesadas só quando você pedir (`onDemandToolsOnly = true`):** conversas casuais no Minecraft ou no Discord **não** consultam o mundo/inventário/bioma nem tocam na thread principal do servidor Minecraft — o Gemini só aciona ferramentas quando a pergunta envolve o servidor, inventário, visão 3D, tela ou ações de OP.
- **Modo de raciocínio rápido (`thinkingLevel = "FAST"`):** aplica `MINIMAL` no `gemini-3.5-flash-lite` (e `LOW` no `gemini-3.8-flash`) tanto no chat quanto na transcrição de voz (STT), reduzindo drasticamente a demora nas respostas.
- **Modo Botão / Push-to-Talk padrão na call (`VOICE_MODE=ptt`):** o bot **não** fica capturando nem transcrevendo a conversa normal da call! Ao usar `/join`, aparece um **Painel de Voz com botões** (**🎙️ Falar com Gemini**, **🔒 Falar Privado**, **⏹️ Parar Fala**, **⏯️ Música**, **⏭️ Pular**), além do comando `/falar`.

### 2. Chat público e privado no Minecraft
- `@gemini-public <pergunta>` — responde para **todos** no servidor.
- `@gemini-private <pergunta>` — oculta a pergunta do chat público e responde **só para você**.
- `@gemini <pergunta>` — usa o modo padrão configurado em `defaultReplyPublic`.
- Comandos `/gemini public`, `/gemini private`, `/gemini model`, `/gemini vision`, `/gemini link`, `/gemini clear`, `/gemini status`, `/gemini bridge` e `/gemini reload`.

### 3. Memória compartilhada e persistente
- Histórico separado para o **chat público** (compartilhado entre Minecraft e Discord) e para o **chat privado de cada jogador** (unificado entre Minecraft e Discord ao vincular contas).
- Salvo automaticamente em `config/geminichat-memory.json` (`persistMemory = true`) para o Gemini lembrar mesmo após reiniciar o servidor.

### 4. Visão completa do Gemini (3 camadas!)
1. **Visão 3D no servidor via Raycast (`look_at_target`) — *para todos, sem mod no cliente*:**
   - Identifica exatamente qual bloco (inclusive blocos/bancadas de mods, coordenadas e estado) ou qual mob/zumbi/jogador está na mira, além das entidades próximas ao redor e sua direção (`frente`, `atras`, `esquerda`, `direita`).
2. **Captura real da tela do Minecraft (`capture_player_screen`) — *mod opcional no cliente*:**
   - Quando o jogador instala o mesmo `.jar` no cliente e faz uma pergunta visual (seja no chat do Minecraft ou falando na call do Discord!), o servidor solicita uma captura JPEG leve da janela do Minecraft para o Gemini enxergar menus de mods, JEI, HUD, inventário e construções.
   - **Privacidade:** exibe aviso na tela toda vez que captura, e o jogador pode desativar quando quiser no cliente (`/geminiclient vision off` ou `config/geminichat-client.toml`) ou no servidor (`/gemini vision off`).
3. **Prints e imagens no chat do Discord:**
   - Qualquer jogador pode colar prints/imagens no Discord (com `@gemini`, mencionando o bot, respondendo ao bot, usando `/ask` ou no canal automático) e o Gemini analisa usando a mesma memória e contexto do servidor.

### 5. Bot de voz, música online e imagens no Discord (`discord-bot/`)
- Conecta na call de voz do Discord (já preparado para criptografia **DAVE E2EE** via `@snazzah/davey`).
- **Painel de Voz interativo (`VOICE_MODE=ptt` padrão):** clique em **🎙️ Falar com Gemini** (ou digite `/falar`) para abrir o microfone apenas para a sua próxima frase — sem capturar a conversa normal dos amigos nem gastar cota de API! Também suporta `/voice-mode wakeword` e `/voice-mode always`.
- **Música online na call (YouTube, SoundCloud, URLs e playlists via `yt-dlp` + `ffmpeg`):**
  - Comandos `/play`, `/pause`, `/resume`, `/skip`, `/stop`, `/queue` e `/volume`, além de controle **por voz** (*"toca..."*, *"pausa"*, *"pula"*, *"volume 50"*).
  - **Pausa/retomada automática:** quando o Gemini fala uma resposta na call, a música pausa automaticamente e continua exatamente de onde parou logo em seguida!
- **30 vozes prontas + tom/estilo ao vivo (`/voice set`)** com fallback automático persistente de TTS.
- Vinculação fácil de conta: `/gemini link` no Minecraft → `/link <codigo>` no Discord.

### 6. Ferramentas (*Function Calling* sob demanda)
- **Todos os jogadores:** `get_online_players`, `get_server_status`, `get_player_details`, `search_installed_mods`, `look_at_target`, `capture_player_screen`.
- **Somente OPs (com proteção em `CommandGuard` e log de auditoria):** `inspect_other_player` e `run_server_command` (bloqueando `stop`, `op`, `deop`, `ban`, `whitelist`, etc., inclusive tentativas via `execute ... run ...`).

---

## Instalação Rápida — Mod Forge 1.20.1

1. Baixe `geminichat-forge-1.20.1-2.3.0.jar` na aba [**Releases**](../../releases).
2. Coloque o `.jar` na pasta `mods/` do seu **servidor Forge 1.20.1**.
   - *(Opcional)* Se algum jogador quiser que o Gemini enxergue menus/tela real do Minecraft (`capture_player_screen`), basta colocar o mesmo `.jar` na pasta `mods/` do cliente dele.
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
2. Baixe `gemini-discord-bot-v2.3.0.zip` na aba [**Releases**](../../releases) (ou use a pasta [`discord-bot/`](discord-bot/)).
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
5. Para vincular sua conta do Minecraft ao Discord (unificando memória privada, visão da sua tela e permissões de OP):
   - No Minecraft: `/gemini link`
   - No Discord: `/link <CODIGO>`
6. Entre em uma call no Discord, digite `/join` e clique em **🎙️ Falar com Gemini** (ou use `/falar`) quando quiser perguntar algo!

Veja mais detalhes em [`discord-bot/README.md`](discord-bot/README.md).

---

## Comandos no Minecraft

| Comando | Permissão | Descrição |
| --- | --- | --- |
| `/gemini public <mensagem>` | Todos | Pergunta ao Gemini no chat público |
| `/gemini private <mensagem>` | Todos | Pergunta ao Gemini no privado |
| `/gemini model` | Todos | Mostra o modelo Gemini ativo |
| `/gemini model <nome>` | OP | Altera o modelo na hora (com autocompletar) e salva no `.toml` |
| `/gemini vision [on\|off\|status]` | Todos | Controla sua permissão de captura de tela neste servidor |
| `/geminiclient vision [on\|off\|status]` | Cliente opcional | Controla a captura de tela localmente no seu PC |
| `/gemini link` | Todos | Gera um código (5 min) para vincular sua conta no Discord |
| `/gemini unlink` | Todos | Desvincula sua conta do Discord |
| `/gemini bridge status` | OP | Mostra status da ponte HTTP local do Discord |
| `/gemini bridge gentoken` | OP | Gera um token seguro, ativa e inicia a ponte HTTP do Discord |
| `/gemini clear` | Todos | Limpa sua memória privada compartilhada |
| `/gemini clear public` | OP | Limpa a memória pública do servidor |
| `/gemini status` | Todos | Mostra modelo, thinking, consultas sob demanda, API Key, visão, bridge e vínculo Discord |
| `/gemini reload` | OP | Recarrega `config/geminichat.toml` e reinicia a bridge se necessário |

## Comandos no Discord

| Comando / Uso | Descrição |
| --- | --- |
| `/join` / `/leave` | Entra na call e abre o **Painel de Voz** com botões (ou desconecta) |
| `/falar [privado]` | Escuta apenas a sua próxima frase (15s) sem capturar a conversa normal da call |
| `/play <busca ou link>` | Busca e toca música online (YouTube, SoundCloud, playlists) na call |
| `/pause` / `/resume` / `/skip` / `/stop` | Controla a reprodução e a fila de músicas |
| `/queue` / `/volume <0-150>` | Mostra a fila de músicas ou ajusta o volume |
| `/voice-mode <ptt\|wakeword\|always>` | Alterna entre Botão/`/falar` (padrão), palavra-chave ou sempre ouvindo |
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
# JAR gerado em: build/libs/geminichat-forge-1.20.1-2.3.0.jar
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
