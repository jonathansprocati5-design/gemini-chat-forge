package com.jonathan.geminichat.chat;

import com.google.gson.JsonArray;
import com.jonathan.geminichat.config.GeminiConfig;
import com.jonathan.geminichat.context.GameContextCollector;
import com.jonathan.geminichat.gemini.GeminiClient;
import com.jonathan.geminichat.memory.ConversationMemory;
import com.jonathan.geminichat.tools.ServerToolExecutor;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Coordinates cooldown checks, player context collection, conversation memory,
 * asynchronous Gemini API calls, and formatted public/private chat replies.
 */
public final class GeminiService {
    private static final Logger LOGGER = LoggerFactory.getLogger(GeminiService.class);

    private final GeminiClient geminiClient;
    private final ConversationMemory memory;
    private final Map<UUID, Long> lastRequestMillis = new ConcurrentHashMap<>();
    private final ExecutorService executor;

    public GeminiService() {
        this.geminiClient = new GeminiClient();
        this.memory = new ConversationMemory();
        AtomicInteger counter = new AtomicInteger(1);
        this.executor = Executors.newFixedThreadPool(4, runnable -> {
            Thread t = new Thread(runnable, "GeminiChat-Worker-" + counter.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    public ConversationMemory getMemory() {
        return memory;
    }

    /**
     * Handles a player prompt (must be called on the server main thread).
     */
    public void handlePlayerPrompt(
            ServerPlayer player,
            TriggerParser.Visibility visibility,
            String prompt,
            boolean echoPrivatePrompt
    ) {
        MinecraftServer server = player.getServer();
        if (server == null) {
            return;
        }

        if (prompt == null || prompt.isBlank()) {
            sendUsageHint(player);
            return;
        }

        int opLevel = GeminiConfig.OP_PERMISSION_LEVEL.get();
        boolean isOp = player.hasPermissions(opLevel);
        UUID playerUuid = player.getUUID();
        String playerName = player.getGameProfile().getName();

        // Check cooldown
        int cooldownSeconds = GeminiConfig.COOLDOWN_SECONDS.get();
        if (cooldownSeconds > 0 && !(isOp && GeminiConfig.OP_BYPASS_COOLDOWN.get())) {
            long now = System.currentTimeMillis();
            Long last = lastRequestMillis.get(playerUuid);
            if (last != null) {
                long elapsedMs = now - last;
                long cooldownMs = cooldownSeconds * 1000L;
                if (elapsedMs < cooldownMs) {
                    long remainingSec = Math.max(1L, (cooldownMs - elapsedMs + 999L) / 1000L);
                    player.sendSystemMessage(Component.literal("[Gemini] Aguarde " + remainingSec + "s antes de perguntar novamente.")
                            .withStyle(ChatFormatting.YELLOW));
                    return;
                }
            }
            lastRequestMillis.put(playerUuid, now);
        }

        String apiKey = GeminiConfig.resolveApiKey();
        if (apiKey.isBlank()) {
            player.sendSystemMessage(Component.literal("[Gemini] API Key nao configurada! Um admin deve configurar config/geminichat.toml ou a variavel GEMINI_API_KEY.")
                    .withStyle(ChatFormatting.RED));
            return;
        }

        if (visibility == TriggerParser.Visibility.PRIVATE && echoPrivatePrompt) {
            player.sendSystemMessage(
                    Component.literal("[Voce -> Gemini Privado] ")
                            .withStyle(ChatFormatting.LIGHT_PURPLE)
                            .append(Component.literal(prompt).withStyle(ChatFormatting.GRAY))
            );
        }

        if (GeminiConfig.SHOW_THINKING_INDICATOR.get()) {
            String modeLabel = visibility == TriggerParser.Visibility.PUBLIC ? "publico" : "privado";
            player.sendSystemMessage(Component.literal("Gemini esta pensando (" + modeLabel + ")...")
                    .withStyle(ChatFormatting.DARK_GRAY, ChatFormatting.ITALIC));
        }

        // Snapshot all config and live game state safely on the server thread
        String contextSnapshot = GeminiConfig.INCLUDE_PLAYER_CONTEXT.get()
                ? GameContextCollector.collectPlayerContextSummary(player, opLevel)
                : "";

        String conversationKey = visibility == TriggerParser.Visibility.PUBLIC
                ? ConversationMemory.PUBLIC_KEY
                : ConversationMemory.privateKey(playerUuid);

        int maxMemory = GeminiConfig.MEMORY_MAX_MESSAGES.get();
        List<ConversationMemory.ChatMessage> history = maxMemory > 0
                ? memory.getHistory(conversationKey)
                : List.of();

        GeminiClient.RequestConfig requestConfig = new GeminiClient.RequestConfig(
                apiKey,
                GeminiConfig.MODEL.get(),
                GeminiConfig.API_BASE_URL.get(),
                GeminiConfig.SYSTEM_PROMPT.get(),
                GeminiConfig.REQUEST_TIMEOUT_SECONDS.get(),
                GeminiConfig.MAX_OUTPUT_TOKENS.get(),
                GeminiConfig.MAX_TOOL_ROUNDS.get()
        );

        boolean enableTools = GeminiConfig.ENABLE_TOOLS.get();
        boolean enableOpTools = GeminiConfig.ENABLE_OP_TOOLS.get();
        int maxResponseLength = GeminiConfig.MAX_RESPONSE_LENGTH.get();
        int chunkSize = GeminiConfig.CHAT_CHUNK_SIZE.get();
        String publicPrefix = GeminiConfig.CHAT_PREFIX.get();
        String privatePrefix = GeminiConfig.PRIVATE_CHAT_PREFIX.get();

        String storedUserTurn = playerName + ": " + prompt;
        String promptWithContext = contextSnapshot.isEmpty()
                ? storedUserTurn
                : contextSnapshot + "\nMensagem do jogador " + playerName + ":\n" + prompt;

        ServerToolExecutor toolExecutor = enableTools
                ? new ServerToolExecutor(server, playerUuid, playerName, isOp, enableOpTools, opLevel)
                : null;
        JsonArray toolsSchema = toolExecutor != null ? toolExecutor.buildToolsSchema() : null;

        executor.submit(() -> {
            GeminiClient.Response response = geminiClient.generateReply(
                    requestConfig,
                    history,
                    promptWithContext,
                    toolsSchema,
                    toolExecutor != null ? toolExecutor::execute : null
            );

            server.execute(() -> {
                if (!response.success()) {
                    ServerPlayer currentPlayer = server.getPlayerList().getPlayer(playerUuid);
                    if (currentPlayer != null) {
                        currentPlayer.sendSystemMessage(Component.literal("[Gemini] " + response.errorMessage())
                                .withStyle(ChatFormatting.RED));
                    }
                    return;
                }

                String sanitized = ChatFormatter.sanitizeForMinecraft(response.text(), maxResponseLength);
                if (sanitized.isEmpty()) {
                    return;
                }

                if (maxMemory > 0) {
                    memory.appendTurn(conversationKey, storedUserTurn, sanitized, maxMemory);
                }

                List<String> lines = ChatFormatter.splitIntoChunks(sanitized, chunkSize);
                if (visibility == TriggerParser.Visibility.PUBLIC) {
                    broadcastPublicReply(server, publicPrefix, playerName, lines);
                } else {
                    sendPrivateReply(server, playerUuid, privatePrefix, lines);
                }

                LOGGER.info("[Gemini {}] {} -> {} caracteres ({} tool calls)",
                        visibility, playerName, sanitized.length(), response.toolCallsExecuted());
            });
        });
    }

    private void broadcastPublicReply(MinecraftServer server, String prefix, String requesterName, List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            MutableComponent msg;
            if (i == 0) {
                msg = Component.literal(prefix + " ")
                        .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
                        .append(Component.literal("@" + requesterName + " ").withStyle(ChatFormatting.GOLD))
                        .append(Component.literal(lines.get(i)).withStyle(ChatFormatting.WHITE));
            } else {
                msg = Component.literal("  " + lines.get(i)).withStyle(ChatFormatting.WHITE);
            }
            server.getPlayerList().broadcastSystemMessage(msg, false);
        }
    }

    private void sendPrivateReply(MinecraftServer server, UUID playerUuid, String prefix, List<String> lines) {
        ServerPlayer player = server.getPlayerList().getPlayer(playerUuid);
        if (player == null) {
            return;
        }
        for (int i = 0; i < lines.size(); i++) {
            MutableComponent msg;
            if (i == 0) {
                msg = Component.literal(prefix + " ")
                        .withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD)
                        .append(Component.literal(lines.get(i)).withStyle(ChatFormatting.WHITE));
            } else {
                msg = Component.literal("  " + lines.get(i)).withStyle(ChatFormatting.WHITE);
            }
            player.sendSystemMessage(msg);
        }
    }

    private void sendUsageHint(ServerPlayer player) {
        String pub = GeminiConfig.PUBLIC_TRIGGER.get();
        String priv = GeminiConfig.PRIVATE_TRIGGER.get();
        player.sendSystemMessage(Component.literal(
                        "[Gemini] Use '" + pub + " <pergunta>' (chat publico), '" + priv
                                + " <pergunta>' (privado) ou '/gemini public|private <pergunta>'.")
                .withStyle(ChatFormatting.YELLOW));
    }

    public void shutdown() {
        executor.shutdownNow();
        memory.clearAll();
        lastRequestMillis.clear();
    }
}
