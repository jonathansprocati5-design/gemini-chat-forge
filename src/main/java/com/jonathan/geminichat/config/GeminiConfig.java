package com.jonathan.geminichat.config;

import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.electronwill.nightconfig.core.io.WritingMode;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Server configuration stored in {@code config/geminichat.toml} (never synced to clients).
 */
public final class GeminiConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger(GeminiConfig.class);
    public static final String CONFIG_FILE_NAME = "geminichat.toml";

    private static final Pattern MODEL_ID_PATTERN =
            Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$");
    private static final String TOKEN_ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    public static final ForgeConfigSpec SPEC;

    // API settings
    public static final ForgeConfigSpec.ConfigValue<String> API_KEY;
    public static final ForgeConfigSpec.ConfigValue<String> MODEL;
    public static final ForgeConfigSpec.ConfigValue<String> THINKING_LEVEL;
    public static final ForgeConfigSpec.ConfigValue<String> API_BASE_URL;
    public static final ForgeConfigSpec.IntValue REQUEST_TIMEOUT_SECONDS;
    public static final ForgeConfigSpec.IntValue MAX_OUTPUT_TOKENS;

    // Chat & trigger settings
    public static final ForgeConfigSpec.ConfigValue<String> PUBLIC_TRIGGER;
    public static final ForgeConfigSpec.ConfigValue<String> PRIVATE_TRIGGER;
    public static final ForgeConfigSpec.ConfigValue<String> DEFAULT_TRIGGER;
    public static final ForgeConfigSpec.BooleanValue DEFAULT_REPLY_PUBLIC;
    public static final ForgeConfigSpec.ConfigValue<String> CHAT_PREFIX;
    public static final ForgeConfigSpec.ConfigValue<String> PRIVATE_CHAT_PREFIX;
    public static final ForgeConfigSpec.IntValue MAX_RESPONSE_LENGTH;
    public static final ForgeConfigSpec.IntValue CHAT_CHUNK_SIZE;
    public static final ForgeConfigSpec.BooleanValue SHOW_THINKING_INDICATOR;

    // Cooldown & memory
    public static final ForgeConfigSpec.IntValue COOLDOWN_SECONDS;
    public static final ForgeConfigSpec.BooleanValue OP_BYPASS_COOLDOWN;
    public static final ForgeConfigSpec.IntValue MEMORY_MAX_MESSAGES;
    public static final ForgeConfigSpec.BooleanValue PERSIST_MEMORY;

    // Context & persona
    public static final ForgeConfigSpec.BooleanValue INCLUDE_PLAYER_CONTEXT;
    public static final ForgeConfigSpec.BooleanValue ON_DEMAND_TOOLS_ONLY;
    public static final ForgeConfigSpec.ConfigValue<String> SYSTEM_PROMPT;

    // Function calling / tools & OP controls
    public static final ForgeConfigSpec.BooleanValue ENABLE_TOOLS;
    public static final ForgeConfigSpec.BooleanValue ENABLE_OP_TOOLS;
    public static final ForgeConfigSpec.IntValue OP_PERMISSION_LEVEL;
    public static final ForgeConfigSpec.IntValue MAX_TOOL_ROUNDS;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> BLOCKED_OP_COMMANDS;

    // Vision settings (3D raycast + optional client screenshot capture)
    public static final ForgeConfigSpec.BooleanValue ENABLE_RAYCAST_VISION;
    public static final ForgeConfigSpec.DoubleValue RAYCAST_MAX_DISTANCE;
    public static final ForgeConfigSpec.DoubleValue NEARBY_ENTITY_RADIUS;
    public static final ForgeConfigSpec.BooleanValue ENABLE_SCREEN_CAPTURE;
    public static final ForgeConfigSpec.IntValue SCREEN_CAPTURE_TIMEOUT_SECONDS;
    public static final ForgeConfigSpec.IntValue SCREEN_CAPTURE_MAX_WIDTH;
    public static final ForgeConfigSpec.DoubleValue SCREEN_CAPTURE_JPEG_QUALITY;

    // Local HTTP Bridge settings (Discord voice & image bot integration)
    public static final ForgeConfigSpec.BooleanValue ENABLE_BRIDGE;
    public static final ForgeConfigSpec.ConfigValue<String> BRIDGE_HOST;
    public static final ForgeConfigSpec.IntValue BRIDGE_PORT;
    public static final ForgeConfigSpec.ConfigValue<String> BRIDGE_TOKEN;
    public static final ForgeConfigSpec.BooleanValue MIRROR_DISCORD_PUBLIC_TO_MINECRAFT;
    public static final ForgeConfigSpec.ConfigValue<String> DISCORD_MIRROR_PREFIX;

    private static final String DEFAULT_SYSTEM_PROMPT =
            "Voce e o assistente Gemini integrado a um servidor de Minecraft Forge 1.20.1 "
                    + "rodando o modpack Cursed Walking (apocalipse zumbi com armas de fogo, hordas, "
                    + "sobrevivencia, mochilas e mods variados), alem de conversar e tocar musicas via Discord (voz e texto). "
                    + "Responda sempre em portugues do Brasil (a menos que o jogador escreva em outro idioma), "
                    + "de forma BEM curta, natural, amigavel e direta (1 a 3 frases curtas), ideal para ler no chat ou ouvir por voz. "
                    + "Evite markdown pesado (tabelas, blocos de codigo, listas longas). "
                    + "Voce PODE controlar musicas online na call do Discord usando a ferramenta control_discord_music "
                    + "sempre que o jogador pedir (inclusive via /play, 'toca ...', pausar, pular, parar, volume ou fila, mesmo dentro do Minecraft). "
                    + "NAO consulte dados do servidor, inventario, visao ou comandos em conversas casuais: "
                    + "so use ferramentas quando o jogador pedir explicitamente informacoes do jogo, musica no Discord, visao/tela ou acoes de OP.";

    private static final List<String> DEFAULT_BLOCKED_COMMANDS = Arrays.asList(
            "stop",
            "op",
            "deop",
            "ban",
            "ban-ip",
            "pardon",
            "pardon-ip",
            "whitelist",
            "save-off"
    );

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();

        builder.comment("Configuracoes da API do Google Gemini").push("api");
        API_KEY = builder
                .comment("Sua chave de API do Google AI Studio (https://aistudio.google.com/apikey).",
                        "Se deixar vazio, o mod tenta usar a variavel de ambiente GEMINI_API_KEY.")
                .define("apiKey", "");
        MODEL = builder
                .comment("Modelo do Gemini a ser usado. Exemplos: gemini-3.5-flash-lite (rapido e economico), gemini-3.8-flash (mais inteligente).")
                .define("model", "gemini-3.5-flash-lite");
        THINKING_LEVEL = builder
                .comment("Nivel de raciocinio do Gemini: FAST (padrao — usa MINIMAL no 3.5-flash-lite e LOW no 3.8-flash para respostas rapidas), MINIMAL, LOW, MEDIUM, HIGH ou DEFAULT.")
                .define("thinkingLevel", "FAST");
        API_BASE_URL = builder
                .comment("URL base da API Gemini (nao altere a menos que use proxy/endpoint customizado).")
                .define("apiBaseUrl", "https://generativelanguage.googleapis.com/v1beta");
        REQUEST_TIMEOUT_SECONDS = builder
                .comment("Tempo maximo (em segundos) aguardando resposta da API do Gemini.")
                .defineInRange("requestTimeoutSeconds", 30, 5, 120);
        MAX_OUTPUT_TOKENS = builder
                .comment("Limite maximo de tokens de saida por resposta do Gemini.")
                .defineInRange("maxOutputTokens", 384, 64, 4096);
        builder.pop();

        builder.comment("Configuracoes de chat e gatilhos").push("chat");
        PUBLIC_TRIGGER = builder
                .comment("Prefixo para chamar o Gemini com resposta PUBLICA (todos no servidor veem).")
                .define("publicTrigger", "@gemini-public");
        PRIVATE_TRIGGER = builder
                .comment("Prefixo para chamar o Gemini com resposta PRIVADA (apenas quem perguntou ve).")
                .define("privateTrigger", "@gemini-private");
        DEFAULT_TRIGGER = builder
                .comment("Prefixo padrao/curto que usa o modo definido em defaultReplyPublic.")
                .define("defaultTrigger", "@gemini");
        DEFAULT_REPLY_PUBLIC = builder
                .comment("Define se o prefixo padrao (@gemini) responde publicamente (true) ou no privado (false).")
                .define("defaultReplyPublic", true);
        CHAT_PREFIX = builder
                .comment("Tag exibida antes das respostas publicas do Gemini no chat.")
                .define("chatPrefix", "[Gemini]");
        PRIVATE_CHAT_PREFIX = builder
                .comment("Tag exibida antes das respostas privadas do Gemini no chat.")
                .define("privateChatPrefix", "[Gemini Privado]");
        MAX_RESPONSE_LENGTH = builder
                .comment("Tamanho maximo (em caracteres) da resposta exibida no chat.")
                .defineInRange("maxResponseLength", 700, 100, 4000);
        CHAT_CHUNK_SIZE = builder
                .comment("Quantidade maxima de caracteres por linha enviada ao chat do Minecraft.")
                .defineInRange("chatChunkSize", 220, 80, 500);
        SHOW_THINKING_INDICATOR = builder
                .comment("Se true, avisa ao jogador que o Gemini esta gerando a resposta.")
                .define("showThinkingIndicator", true);
        builder.pop();

        builder.comment("Controle de cooldown e memoria de conversa").push("limits");
        COOLDOWN_SECONDS = builder
                .comment("Tempo de espera (em segundos) entre perguntas de um mesmo jogador (0 desativa).")
                .defineInRange("cooldownSeconds", 5, 0, 300);
        OP_BYPASS_COOLDOWN = builder
                .comment("Se true, jogadores OP ignoram o cooldown.")
                .define("opBypassCooldown", true);
        MEMORY_MAX_MESSAGES = builder
                .comment("Quantidade maxima de mensagens guardadas na memoria por conversa (0 desativa memoria).")
                .defineInRange("memoryMaxMessages", 12, 0, 100);
        PERSIST_MEMORY = builder
                .comment("Se true, salva o historico de conversas em config/geminichat-memory.json para sobreviver a reinicios do servidor.")
                .define("persistMemory", true);
        builder.pop();

        builder.comment("Contexto do jogo e personalidade do assistente").push("context");
        INCLUDE_PLAYER_CONTEXT = builder
                .comment("Se true (e onDemandToolsOnly = false), envia automaticamente o contexto completo do jogador em toda mensagem. Recomendado: false (consultas apenas quando solicitado).")
                .define("includePlayerContext", false);
        ON_DEMAND_TOOLS_ONLY = builder
                .comment("Se true (recomendado), consultas pesadas ao mundo/servidor e ferramentas so sao ativadas quando o jogador pedir explicitamente algo sobre o jogo, visao ou comandos.")
                .define("onDemandToolsOnly", true);
        SYSTEM_PROMPT = builder
                .comment("Instrucao de sistema (personalidade, regras do servidor e informacoes do modpack).")
                .define("systemPrompt", DEFAULT_SYSTEM_PROMPT);
        builder.pop();

        builder.comment("Ferramentas (Function Calling) e permissoes de OP").push("tools");
        ENABLE_TOOLS = builder
                .comment("Se true, permite que o Gemini use ferramentas de leitura (jogadores online, TPS/status, inventario/detalhes do jogador, busca de mods instalados, visao).")
                .define("enableTools", true);
        ENABLE_OP_TOOLS = builder
                .comment("Se true, jogadores OP podem pedir para o Gemini inspecionar outros jogadores e executar comandos de servidor.")
                .define("enableOpTools", true);
        OP_PERMISSION_LEVEL = builder
                .comment("Nivel minimo de permissao OP (1 a 4) exigido para usar ferramentas administrativas.")
                .defineInRange("opPermissionLevel", 2, 1, 4);
        MAX_TOOL_ROUNDS = builder
                .comment("Numero maximo de rodadas de chamadas de ferramenta por pergunta.")
                .defineInRange("maxToolRounds", 5, 1, 10);
        BLOCKED_OP_COMMANDS = builder
                .comment("Lista de comandos bloqueados mesmo quando um OP usa a ferramenta run_server_command.")
                .defineListAllowEmpty("blockedOpCommands", () -> DEFAULT_BLOCKED_COMMANDS, o -> o instanceof String);
        builder.pop();

        builder.comment("Visao do Gemini: Raycast 3D (server-side) e captura opcional de tela do cliente").push("vision");
        ENABLE_RAYCAST_VISION = builder
                .comment("Se true, ativa a ferramenta 'look_at_target' (visao 3D no servidor: bloco/mob na mira e entidades proximas, sem precisar de mod no cliente).")
                .define("enableRaycastVision", true);
        RAYCAST_MAX_DISTANCE = builder
                .comment("Distancia maxima (em blocos) para o raycast 3D da visao do jogador.")
                .defineInRange("raycastMaxDistance", 24.0, 4.0, 64.0);
        NEARBY_ENTITY_RADIUS = builder
                .comment("Raio (em blocos) para listar mobs/entidades proximas ao jogador no look_at_target.")
                .defineInRange("nearbyEntityRadius", 16.0, 4.0, 48.0);
        ENABLE_SCREEN_CAPTURE = builder
                .comment("Se true, ativa a ferramenta 'capture_player_screen' para jogadores que tiverem este mod instalado opcionalmente no cliente.")
                .define("enableScreenCapture", true);
        SCREEN_CAPTURE_TIMEOUT_SECONDS = builder
                .comment("Tempo maximo (em segundos) aguardando o cliente enviar a captura de tela.")
                .defineInRange("screenCaptureTimeoutSeconds", 12, 3, 30);
        SCREEN_CAPTURE_MAX_WIDTH = builder
                .comment("Largura maxima (em pixels) da captura de tela enviada pelo cliente (imagens maiores sao redimensionadas).")
                .defineInRange("screenCaptureMaxWidth", 1024, 320, 1920);
        SCREEN_CAPTURE_JPEG_QUALITY = builder
                .comment("Qualidade JPEG (0.30 a 0.95) da captura de tela do cliente.")
                .defineInRange("screenCaptureJpegQuality", 0.72, 0.30, 0.95);
        builder.pop();

        builder.comment("Ponte HTTP local para o bot de voz e imagens do Discord (memoria e ferramentas compartilhadas)").push("bridge");
        ENABLE_BRIDGE = builder
                .comment("Se true, inicia o servidor HTTP local para o bot do Discord (requer bridgeToken configurado ou gerado com /gemini bridge gentoken).")
                .define("enableBridge", false);
        BRIDGE_HOST = builder
                .comment("Endereco local da ponte HTTP. Mantenha 127.0.0.1 para aceitar apenas conexoes do proprio PC do servidor.")
                .define("bridgeHost", "127.0.0.1");
        BRIDGE_PORT = builder
                .comment("Porta TCP da ponte HTTP local.")
                .defineInRange("bridgePort", 25585, 1024, 65535);
        BRIDGE_TOKEN = builder
                .comment("Token secreto compartilhado entre este mod e o bot do Discord (use '/gemini bridge gentoken' para gerar automaticamente).")
                .define("bridgeToken", "");
        MIRROR_DISCORD_PUBLIC_TO_MINECRAFT = builder
                .comment("Se true, perguntas e respostas PUBLICAS feitas pelo Discord tambem aparecem no chat do Minecraft.")
                .define("mirrorDiscordPublicToMinecraft", true);
        DISCORD_MIRROR_PREFIX = builder
                .comment("Tag exibida no chat do Minecraft quando uma interacao publica vem do Discord.")
                .define("discordMirrorPrefix", "[Discord]");
        builder.pop();

        SPEC = builder.build();
    }

    private GeminiConfig() {
    }

    public static String resolveApiKey() {
        String configured = API_KEY.get();
        if (configured != null && !configured.isBlank()) {
            return configured.trim();
        }
        String env = System.getenv("GEMINI_API_KEY");
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        return "";
    }

    public static boolean isApiKeyConfigured() {
        return !resolveApiKey().isBlank();
    }

    public static boolean isValidModelId(String modelId) {
        return modelId != null && MODEL_ID_PATTERN.matcher(modelId.trim()).matches();
    }

    public static boolean setModel(String newModel) {
        if (!isValidModelId(newModel)) {
            return false;
        }
        String trimmed = newModel.trim();
        MODEL.set(trimmed);
        MODEL.save();
        LOGGER.info("Modelo do Gemini alterado para '{}' e salvo em {}.", trimmed, CONFIG_FILE_NAME);
        return true;
    }

    public static String generateAndSaveBridgeToken() {
        StringBuilder sb = new StringBuilder(36);
        for (int i = 0; i < 36; i++) {
            sb.append(TOKEN_ALPHABET.charAt(SECURE_RANDOM.nextInt(TOKEN_ALPHABET.length())));
        }
        String token = sb.toString();
        BRIDGE_TOKEN.set(token);
        BRIDGE_TOKEN.save();
        ENABLE_BRIDGE.set(true);
        ENABLE_BRIDGE.save();
        LOGGER.info("Novo token da ponte HTTP do Discord gerado e bridge ativada em {}.", CONFIG_FILE_NAME);
        return token;
    }

    public static boolean reloadFromDisk() {
        try {
            Path configPath = FMLPaths.CONFIGDIR.get().resolve(CONFIG_FILE_NAME);
            CommentedFileConfig fileConfig = CommentedFileConfig.builder(configPath)
                    .sync()
                    .autosave()
                    .writingMode(WritingMode.REPLACE)
                    .build();
            fileConfig.load();
            SPEC.setConfig(fileConfig);
            LOGGER.info("Configuracao {} recarregada com sucesso.", configPath);
            return true;
        } catch (Exception e) {
            LOGGER.error("Falha ao recarregar {}", CONFIG_FILE_NAME, e);
            return false;
        }
    }
}
