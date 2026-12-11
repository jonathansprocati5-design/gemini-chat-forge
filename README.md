# Gemini Chat — Forge 1.20.1 (Server-Side Only)

Mod **100% server-side** para **Minecraft Forge 1.20.1** (pronto para modpacks como **Cursed Walking**) que integra o **Google Gemini** diretamente ao chat do servidor com respostas públicas ou privadas, memória de conversa, contexto em tempo real do jogo e ferramentas (*Function Calling*), incluindo ações administrativas protegidas para OPs.

> **Os jogadores não precisam baixar nada:** basta colocar o arquivo `.jar` na pasta `mods/` do servidor e todo mundo entra normalmente com o modpack original.

---

## Recursos

- **Chat público e privado sob demanda:**
  - `@gemini-public <pergunta>` — responde publicamente para todos no servidor.
  - `@gemini-private <pergunta>` — oculta sua pergunta do chat público e envia a resposta apenas para você.
  - `@gemini <pergunta>` — usa o modo padrão configurado em `defaultReplyPublic` (`true` por padrão).
  - Também disponível via comandos `/gemini public <pergunta>` e `/gemini private <pergunta>`.
- **Zero lag (assíncrono):** todas as chamadas HTTP à API do Gemini rodam fora da *main thread* do servidor, preservando o TPS.
- **Contexto real do jogo (inclusive itens de mods):** lê automaticamente dimensão, bioma, coordenadas, vida, fome, nível de XP, dia/horário, clima, jogadores online e os itens nas mãos (incluindo IDs de mods e dados de armas/munição do Cursed Walking como `GunId`/`Municao`).
- **Memória de conversa:** mantém histórico separado para o chat público e para o chat privado de cada jogador (limpável via `/gemini clear`).
- **Ferramentas (*Function Calling*):**
  - **Para todos os jogadores (somente leitura):**
    - `get_online_players` — lista jogadores online, dimensão, gamemode e ping.
    - `get_server_status` — TPS estimado, MSPT, versão, quantidade de mods, horário e clima.
    - `get_player_details` — inventário resumido, armadura, itens nas mãos, efeitos ativos e status completo do jogador.
    - `search_installed_mods` — busca mods instalados no servidor Forge e suas versões.
  - **Exclusivo para OPs (configurável e protegido):**
    - `inspect_other_player` — inspeciona posição, vida, inventário e efeitos de outro jogador online.
    - `run_server_command` — executa comandos do servidor com as permissões do OP solicitante, com bloqueio contra comandos perigosos (`stop`, `op`, `deop`, `ban`, `whitelist`, etc., inclusive tentativas via `execute ... run ...`) e registro completo no log do servidor.
- **Configuração sem reiniciar:** edite `config/geminichat.toml` e aplique na hora com `/gemini reload`.

---

## Instalação Rápida

1. Baixe o arquivo `geminichat-forge-1.20.1-1.1.0.jar` na aba [**Releases**](../../releases) (ou compile do código-fonte abaixo).
2. Coloque o `.jar` dentro da pasta `mods/` do seu servidor Forge 1.20.1.
3. Inicie o servidor uma vez para gerar o arquivo `config/geminichat.toml`.
4. Crie uma chave de API gratuita no **Google AI Studio**: https://aistudio.google.com/apikey
5. Abra `config/geminichat.toml` e coloque sua chave em `apiKey` (ou defina a variável de ambiente `GEMINI_API_KEY` no sistema):
   ```toml
   [api]
   apiKey = "SUA_API_KEY_AQUI"
   model = "gemini-3.5-flash-lite"
   ```
6. Dentro do jogo (como OP) ou no console, rode:
   ```
   /gemini reload
   ```
   E confirme com `/gemini status`.

---

## Como Usar no Jogo

### No chat
| Mensagem | Comportamento |
| --- | --- |
| `@gemini-public Qual a melhor arma para hordas?` | Pergunta e resposta aparecem para **todos** no chat. |
| `@gemini-private O que eu estou segurando?` | Pergunta é **oculta do chat público** e a resposta vai **só para você**. |
| `@gemini Quantos jogadores estao online?` | Usa o modo padrão (`defaultReplyPublic` no `.toml`). |

### Comandos
| Comando | Permissão | Descrição |
| --- | --- | --- |
| `/gemini public <mensagem>` | Todos | Pergunta ao Gemini no chat público |
| `/gemini private <mensagem>` | Todos | Pergunta ao Gemini no privado |
| `/gemini model` | Todos | Mostra o modelo Gemini ativo no momento |
| `/gemini model <nome>` | OP | Altera o modelo na hora (com autocompletar) e salva em `config/geminichat.toml` |
| `/gemini clear` | Todos | Limpa sua memória privada de conversa |
| `/gemini clear public` | OP | Limpa a memória pública do servidor |
| `/gemini status` | Todos | Mostra modelo ativo, status da API Key, gatilhos e memória |
| `/gemini reload` | OP | Recarrega `config/geminichat.toml` sem reiniciar o servidor |

---

## Principais Opções em `config/geminichat.toml`

- `[api]`
  - `apiKey`: chave do Google AI Studio (ou deixe vazio e use `GEMINI_API_KEY`).
  - `model`: modelo Gemini (`gemini-3.5-flash-lite` por padrão; pode trocar para `gemini-3.8-flash` ou outro modelo suportado).
  - `requestTimeoutSeconds` / `maxOutputTokens`: timeout e limite de tokens.
- `[chat]`
  - `publicTrigger` (`@gemini-public`), `privateTrigger` (`@gemini-private`), `defaultTrigger` (`@gemini`).
  - `defaultReplyPublic`, `chatPrefix`, `privateChatPrefix`, `maxResponseLength`, `chatChunkSize`, `showThinkingIndicator`.
- `[limits]`
  - `cooldownSeconds` (`5`), `opBypassCooldown` (`true`), `memoryMaxMessages` (`12`).
- `[context]`
  - `includePlayerContext` (`true`) e `systemPrompt` (personalidade e regras do servidor, já pré-ajustado para Cursed Walking 1.20.1).
- `[tools]`
  - `enableTools` (`true`), `enableOpTools` (`true`), `opPermissionLevel` (`2`), `maxToolRounds` (`5`), `blockedOpCommands`.

---

## Compilar do Código-Fonte

Requisitos: **Java 17 (JDK 17)**.

```bash
./gradlew test build
```

O `.jar` final (reobfuscado para Forge 1.20.1) será gerado em:
```text
build/libs/geminichat-forge-1.20.1-1.1.0.jar
```

---

## Licença

MIT — veja [LICENSE](LICENSE).
