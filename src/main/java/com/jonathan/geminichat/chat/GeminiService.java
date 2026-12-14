package com.jonathan.geminichat.chat;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.jonathan.geminichat.bridge.AccountLinkStore;
import com.jonathan.geminichat.bridge.DiscordActionBridge;
import com.jonathan.geminichat.config.GeminiConfig;
import com.jonathan.geminichat.context.GameContextCollector;
import com.jonathan.geminichat.gemini.GeminiClient;
import com.jonathan.geminichat.memory.ConversationMemory;
import com.jonathan.geminichat.tools.GameQueryDetector;
import com.jonathan.geminichat.tools.ServerToolExecutor;
import com.jonathan.geminichat.vision.ScreenCaptureManager;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Central coordinator shared by Minecraft in-game chat and the local Discord HTTP bridge.
 * Avoids heavy server-thread game queries on casual chat by running game context & tools
 * strictly on demand when {@code onDemandToolsOnly = true}.
 */
public final class GeminiService {
    private static final Logger LOGGER = LoggerFactory.getLogger(GeminiService.class);

    public record ExternalPromptRequest(
            String prompt,
            String discordUserId,
            String discordUsername,
            TriggerParser.Visibility visibility,
            String source,
            List<GeminiClient.MediaAttachment> attachments
    ) {
    }

    public record ExternalPromptResult(
            boolean success,
            String reply,
            String errorMessage,
            TriggerParser.Visibility visibility,
            int toolCallsExecuted,
            String linkedMinecraftName,
            boolean playerOnline
    ) {
        public static ExternalPromptResult fail(String errorMessage, TriggerParser.Visibility visibility) {
            return new ExternalPromptResult(false, null, errorMessage, visibility, 0, null, false);
        }
    }

    private final GeminiClient geminiClient;
    private final ConversationMemory memory;
    private final AccountLinkStore accountLinkStore;
    private final ScreenCaptureManager screenCaptureManager;
    private final DiscordActionBridge actionBridge;
    private final Map<String, Long> lastRequestMillis = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastPttMillis = new ConcurrentHashMap<>();
    private final ExecutorService executor;

    public GeminiService(AccountLinkStore accountLinkStore, ScreenCaptureManager screenCaptureManager) {
        this(accountLinkStore, screenCaptureManager, null);
    }

    public GeminiService(
            AccountLinkStore accountLinkStore,
            ScreenCaptureManager screenCaptureManager,
            DiscordActionBridge actionBridge
    ) {
        this.geminiClient = new GeminiClient();
        this.memory = new ConversationMemory();
        this.accountLinkStore = accountLinkStore;
        this.screenCaptureManager = screenCaptureManager;
        this.actionBridge = actionBridge;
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

    public AccountLinkStore getAccountLinkStore() {
        return accountLinkStore;
    }

    public ScreenCaptureManager getScreenCaptureManager() {
        return screenCaptureManager;
    }

    public DiscordActionBridge getDiscordActionBridge() {
        return actionBridge;
    }

    /**
     * Triggered when a player presses the in-game Push-to-Talk hotkey (F8/F9) or runs {@code /gemini falar}.
     * Arms the player's linked Discord microphone without leaving Minecraft!
     */
    public void requestDiscordPttArm(ServerPlayer player, boolean isPrivate) {
        MinecraftServer server = player.getServer();
        if (server == null) {
            return;
        }
        UUID playerUuid = player.getUUID();
        long now = System.currentTimeMillis();
        Long prev = lastPttMillis.put(playerUuid, now);
        if (prev != null && (now - prev) < 400L) {
            return;
        }

        if (actionBridge == null || !actionBridge.isBotConnected()) {
            player.displayClientMessage(
                    Component.literal("[Gemini] Bot do Discord nao conectado a ponte (v2.4.0+).")
                            .withStyle(ChatFormatting.RED),
                    true
            );
            return;
        }

        Optional<AccountLinkStore.LinkedAccount> linkedOpt = accountLinkStore.findByMinecraftUuid(playerUuid);
        if (linkedOpt.isEmpty()) {
            player.displayClientMessage(
                    Component.literal("[Gemini] Vincule sua conta primeiro: /gemini link")
                            .withStyle(ChatFormatting.YELLOW),
                    true
            );
            player.sendSystemMessage(Component.literal(
                            "[Gemini] Para usar a tecla de falar no Discord, vincule sua conta: rode '/gemini link' aqui e '/link <codigo>' no Discord.")
                    .withStyle(ChatFormatting.YELLOW));
            return;
        }

        AccountLinkStore.LinkedAccount linked = linkedOpt.get();
        JsonObject payload = new JsonObject();
        payload.addProperty("discordUserId", linked.discordUserId());
        payload.addProperty("minecraftName", player.getGameProfile().getName());
        payload.addProperty("visibility", isPrivate ? "PRIVATE" : "PUBLIC");

        actionBridge.dispatch("arm_ptt", payload, 6).thenAccept(res -> server.execute(() -> {
            ServerPlayer current = server.getPlayerList().getPlayer(playerUuid);
            if (current == null) {
                return;
            }
            if (res.ok()) {
                current.displayClientMessage(
                        Component.literal(isPrivate
                                        ? "[Gemini] Microfone PRIVADO aberto no Discord! Pode falar..."
                                        : "[Gemini] Microfone aberto no Discord! Pode falar...")
                                .withStyle(ChatFormatting.GREEN, ChatFormatting.BOLD),
                        true
                );
                current.playNotifySound(SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.MASTER, 0.35f, 1.35f);
            } else {
                current.displayClientMessage(
                        Component.literal("[Gemini] " + res.message()).withStyle(ChatFormatting.RED),
                        true
                );
                current.sendSystemMessage(Component.literal("[Gemini Discord] " + res.message())
                        .withStyle(ChatFormatting.YELLOW));
            }
        }));
    }

    /**
     * Direct in-game music control ({@code /gemini play} / {@code /gemini music ...}) with zero LLM latency.
     */
    public void requestDiscordMusic(ServerPlayer player, String action, String query, Integer volume) {
        MinecraftServer server = player.getServer();
        if (server == null) {
            return;
        }
        UUID playerUuid = player.getUUID();
        String playerName = player.getGameProfile().getName();
        String normAction = action != null ? action.trim().toLowerCase(Locale.ROOT) : "queue";

        if (actionBridge == null || !actionBridge.isBotConnected()) {
            player.sendSystemMessage(Component.literal(
                            "[Gemini Musica] Bot do Discord nao esta conectado a ponte (verifique se o bot v2.4.0+ esta rodando).")
                    .withStyle(ChatFormatting.RED));
            return;
        }

        if ("play".equals(normAction) && query != null && !query.isBlank()) {
            player.sendSystemMessage(Component.literal("[Gemini Musica] Buscando '" + query + "' para tocar no Discord...")
                    .withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC));
        }

        Optional<AccountLinkStore.LinkedAccount> linkedOpt = accountLinkStore.findByMinecraftUuid(playerUuid);
        JsonObject payload = new JsonObject();
        payload.addProperty("action", normAction);
        if (query != null && !query.isBlank()) {
            payload.addProperty("query", query.trim());
        }
        if (volume != null) {
            payload.addProperty("volume", volume);
        }
        linkedOpt.ifPresent(acc -> payload.addProperty("discordUserId", acc.discordUserId()));
        payload.addProperty("requestedBy", playerName);

        actionBridge.dispatch("discord_music", payload, 15).thenAccept(res -> server.execute(() -> {
            if (res.ok()) {
                boolean broadcast = "play".equals(normAction) || "skip".equals(normAction)
                        || "pause".equals(normAction) || "resume".equals(normAction) || "stop".equals(normAction);
                Component msg = Component.literal("[Gemini Musica] ")
                        .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
                        .append(Component.literal(res.message()).withStyle(ChatFormatting.WHITE));
                if (broadcast) {
                    server.getPlayerList().broadcastSystemMessage(msg, false);
                } else {
                    ServerPlayer current = server.getPlayerList().getPlayer(playerUuid);
                    if (current != null) {
                        current.sendSystemMessage(msg);
                    }
                }
            } else {
                ServerPlayer current = server.getPlayerList().getPlayer(playerUuid);
                if (current != null) {
                    current.sendSystemMessage(Component.literal("[Gemini Musica] " + res.message())
                            .withStyle(ChatFormatting.RED));
                }
            }
        }));
    }

    /**
     * Handles an in-game Minecraft player prompt (must be called on the server main thread).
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
        String linkedDiscordId = accountLinkStore.findByMinecraftUuid(playerUuid)
                .map(AccountLinkStore.LinkedAccount::discordUserId)
                .orElse(null);

        long remainingCooldown = checkAndRecordCooldown("mc:" + playerUuid, isOp);
        if (remainingCooldown > 0) {
            player.sendSystemMessage(Component.literal("[Gemini] Aguarde " + remainingCooldown + "s antes de perguntar novamente.")
                    .withStyle(ChatFormatting.YELLOW));
            return;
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

        boolean onDemandOnly = GeminiConfig.ON_DEMAND_TOOLS_ONLY.get();
        GameQueryDetector.Detection detection = onDemandOnly
                ? GameQueryDetector.analyze(prompt, false)
                : null;

        // Only collect heavy world/biome/inventory snapshot when explicitly enabled AND (not on-demand or game info asked)
        String contextSnapshot = (GeminiConfig.INCLUDE_PLAYER_CONTEXT.get() && (!onDemandOnly || detection.needsGameInfo()))
                ? GameContextCollector.collectPlayerContextSummary(player, opLevel)
                : "";

        String conversationKey = visibility == TriggerParser.Visibility.PUBLIC
                ? ConversationMemory.PUBLIC_KEY
                : ConversationMemory.privateKey(playerUuid);

        int maxMemory = GeminiConfig.MEMORY_MAX_MESSAGES.get();
        List<ConversationMemory.ChatMessage> history = maxMemory > 0
                ? memory.getHistory(conversationKey)
                : List.of();

        GeminiClient.RequestConfig requestConfig = snapshotRequestConfig(apiKey);
        boolean enableTools = GeminiConfig.ENABLE_TOOLS.get();
        boolean enableOpTools = GeminiConfig.ENABLE_OP_TOOLS.get();
        boolean enableRaycast = GeminiConfig.ENABLE_RAYCAST_VISION.get();
        boolean enableScreenCap = GeminiConfig.ENABLE_SCREEN_CAPTURE.get();
        int maxResponseLength = GeminiConfig.MAX_RESPONSE_LENGTH.get();
        int chunkSize = GeminiConfig.CHAT_CHUNK_SIZE.get();
        String publicPrefix = GeminiConfig.CHAT_PREFIX.get();
        String privatePrefix = GeminiConfig.PRIVATE_CHAT_PREFIX.get();

        String storedUserTurn = playerName + ": " + prompt;
        String promptWithContext = contextSnapshot.isEmpty()
                ? storedUserTurn
                : contextSnapshot + "\nMensagem do jogador " + playerName + ":\n" + prompt;

        ServerToolExecutor toolExecutor = enableTools
                ? new ServerToolExecutor(server, playerUuid, playerName, linkedDiscordId, isOp, enableOpTools, opLevel,
                        enableRaycast, enableScreenCap, screenCaptureManager, actionBridge)
                : null;
        JsonArray toolsSchema = toolExecutor != null ? toolExecutor.buildToolsSchema(detection) : null;

        long startMs = System.currentTimeMillis();
        executor.submit(() -> {
            GeminiClient.Response response = geminiClient.generateReplyMultimodal(
                    requestConfig,
                    history,
                    promptWithContext,
                    List.of(),
                    toolsSchema,
                    toolsSchema != null ? toolExecutor::execute : null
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

                LOGGER.info("[Gemini {}] {} -> {} chars ({} tool calls, {}ms)",
                        visibility, playerName, sanitized.length(), response.toolCallsExecuted(),
                        System.currentTimeMillis() - startMs);
            });
        });
    }

    /**
     * Handles an external prompt coming from the Discord voice/image bot bridge.
     * In on-demand mode, ordinary conversation skips the Minecraft server main thread completely!
     */
    public CompletableFuture<ExternalPromptResult> handleExternalPrompt(MinecraftServer server, ExternalPromptRequest req) {
        CompletableFuture<ExternalPromptResult> resultFuture = new CompletableFuture<>();
        if (server == null) {
            resultFuture.complete(ExternalPromptResult.fail("Servidor Minecraft ainda nao esta pronto.", req.visibility()));
            return resultFuture;
        }

        List<GeminiClient.MediaAttachment> attachments = req.attachments() != null ? req.attachments() : List.of();
        String promptText = req.prompt() != null ? req.prompt().trim() : "";
        if (promptText.isEmpty() && attachments.isEmpty()) {
            resultFuture.complete(ExternalPromptResult.fail("Mensagem vazia.", req.visibility()));
            return resultFuture;
        }
        if (promptText.isEmpty()) {
            promptText = "Analise esta imagem e me diga o que voce ve.";
        }

        String apiKey = GeminiConfig.resolveApiKey();
        if (apiKey.isBlank()) {
            resultFuture.complete(ExternalPromptResult.fail(
                    "API Key do Gemini nao configurada no servidor Minecraft (config/geminichat.toml).",
                    req.visibility()
            ));
            return resultFuture;
        }

        final String finalPromptText = promptText;
        TriggerParser.Visibility visibility = req.visibility() != null
                ? req.visibility()
                : TriggerParser.Visibility.PUBLIC;
        String discordId = req.discordUserId() != null ? req.discordUserId().trim() : "unknown";
        String discordName = req.discordUsername() != null && !req.discordUsername().isBlank()
                ? req.discordUsername().trim()
                : discordId;
        String sourceTag = req.source() != null && !req.source().isBlank() ? req.source() : "discord";

        Optional<AccountLinkStore.LinkedAccount> linkedOpt = accountLinkStore.findByDiscordId(discordId);
        UUID linkedUuid = linkedOpt.map(AccountLinkStore.LinkedAccount::minecraftUuid).orElse(null);
        String linkedMcName = linkedOpt.map(AccountLinkStore.LinkedAccount::minecraftName).orElse(null);
        String displaySpeaker = linkedMcName != null ? linkedMcName : discordName;

        boolean onDemandOnly = GeminiConfig.ON_DEMAND_TOOLS_ONLY.get();
        GameQueryDetector.Detection detection = onDemandOnly
                ? GameQueryDetector.analyze(finalPromptText, !attachments.isEmpty())
                : null;
        boolean needsServerState = !onDemandOnly || detection.needsMinecraftServerState();

        // Fast path: ordinary chat (and Discord music requests) skip the Minecraft server main thread!
        if (!needsServerState) {
            executor.submit(() -> runExternalGeminiCall(
                    server,
                    resultFuture,
                    apiKey,
                    finalPromptText,
                    attachments,
                    visibility,
                    discordId,
                    linkedUuid,
                    linkedMcName,
                    displaySpeaker,
                    sourceTag,
                    false,
                    false,
                    "",
                    detection
            ));
            return resultFuture;
        }

        // Game/vision/OP path: check online player & OP status safely on the server main thread
        server.execute(() -> {
            int opLevel = GeminiConfig.OP_PERMISSION_LEVEL.get();
            ServerPlayer onlinePlayer = linkedUuid != null ? server.getPlayerList().getPlayer(linkedUuid) : null;
            boolean playerOnline = onlinePlayer != null;
            boolean isOp = onlinePlayer != null
                    ? onlinePlayer.hasPermissions(opLevel)
                    : ServerToolExecutor.isOfflineOp(server, linkedUuid, linkedMcName, opLevel);

            String contextSnapshot = "";
            if (GeminiConfig.INCLUDE_PLAYER_CONTEXT.get() && (!onDemandOnly || detection.needsGameInfo())) {
                if (onlinePlayer != null) {
                    contextSnapshot = GameContextCollector.collectPlayerContextSummary(onlinePlayer, opLevel);
                }
            }

            final String finalContextSnapshot = contextSnapshot;
            executor.submit(() -> runExternalGeminiCall(
                    server,
                    resultFuture,
                    apiKey,
                    finalPromptText,
                    attachments,
                    visibility,
                    discordId,
                    linkedUuid,
                    linkedMcName,
                    displaySpeaker,
                    sourceTag,
                    playerOnline,
                    isOp,
                    finalContextSnapshot,
                    detection
            ));
        });

        return resultFuture;
    }

    private void runExternalGeminiCall(
            MinecraftServer server,
            CompletableFuture<ExternalPromptResult> resultFuture,
            String apiKey,
            String finalPromptText,
            List<GeminiClient.MediaAttachment> attachments,
            TriggerParser.Visibility visibility,
            String discordId,
            UUID linkedUuid,
            String linkedMcName,
            String displaySpeaker,
            String sourceTag,
            boolean playerOnline,
            boolean isOp,
            String contextSnapshot,
            GameQueryDetector.Detection detection
    ) {
        long startMs = System.currentTimeMillis();
        String cooldownKey = linkedUuid != null ? "mc:" + linkedUuid : "discord:" + discordId;
        long remainingCooldown = checkAndRecordCooldown(cooldownKey, isOp);
        if (remainingCooldown > 0) {
            resultFuture.complete(ExternalPromptResult.fail(
                    "Aguarde " + remainingCooldown + "s antes de perguntar novamente.",
                    visibility
            ));
            return;
        }

        String conversationKey;
        if (visibility == TriggerParser.Visibility.PUBLIC) {
            conversationKey = ConversationMemory.PUBLIC_KEY;
        } else if (linkedUuid != null) {
            conversationKey = ConversationMemory.privateKey(linkedUuid);
        } else {
            conversationKey = ConversationMemory.privateDiscordKey(discordId);
        }

        int maxMemory = GeminiConfig.MEMORY_MAX_MESSAGES.get();
        List<ConversationMemory.ChatMessage> history = maxMemory > 0
                ? memory.getHistory(conversationKey)
                : List.of();

        GeminiClient.RequestConfig requestConfig = snapshotRequestConfig(apiKey);
        int opLevel = GeminiConfig.OP_PERMISSION_LEVEL.get();
        boolean enableTools = GeminiConfig.ENABLE_TOOLS.get();
        boolean enableOpTools = GeminiConfig.ENABLE_OP_TOOLS.get();
        boolean enableRaycast = GeminiConfig.ENABLE_RAYCAST_VISION.get();
        boolean enableScreenCap = GeminiConfig.ENABLE_SCREEN_CAPTURE.get();
        boolean mirrorPublic = GeminiConfig.MIRROR_DISCORD_PUBLIC_TO_MINECRAFT.get();
        String mirrorPrefix = GeminiConfig.DISCORD_MIRROR_PREFIX.get();
        String publicPrefix = GeminiConfig.CHAT_PREFIX.get();
        int maxResponseLength = GeminiConfig.MAX_RESPONSE_LENGTH.get();
        int chunkSize = GeminiConfig.CHAT_CHUNK_SIZE.get();

        String attachmentNote = attachments.isEmpty() ? "" : " [+" + attachments.size() + " imagem(ns) do Discord]";
        String storedUserTurn = displaySpeaker + " (Discord): " + finalPromptText + attachmentNote;
        String promptWithContext = contextSnapshot.isEmpty()
                ? displaySpeaker + " (" + sourceTag + "): " + finalPromptText
                : contextSnapshot + "\nMensagem de " + displaySpeaker + " via " + sourceTag + ":\n" + finalPromptText;

        ServerToolExecutor toolExecutor = enableTools
                ? new ServerToolExecutor(server, linkedUuid, displaySpeaker, discordId, isOp, enableOpTools, opLevel,
                        enableRaycast, enableScreenCap, screenCaptureManager, actionBridge)
                : null;
        JsonArray toolsSchema = toolExecutor != null ? toolExecutor.buildToolsSchema(detection) : null;

        GeminiClient.Response response = geminiClient.generateReplyMultimodal(
                requestConfig,
                history,
                promptWithContext,
                attachments,
                toolsSchema,
                toolsSchema != null ? toolExecutor::execute : null
        );

        if (!response.success()) {
            resultFuture.complete(ExternalPromptResult.fail(response.errorMessage(), visibility));
            return;
        }

        String discordReply = response.text().trim();
        String mcSanitized = ChatFormatter.sanitizeForMinecraft(discordReply, maxResponseLength);
        if (maxMemory > 0 && !mcSanitized.isEmpty()) {
            memory.appendTurn(conversationKey, storedUserTurn, mcSanitized, maxMemory);
        }

        if (visibility == TriggerParser.Visibility.PUBLIC && mirrorPublic && !mcSanitized.isEmpty()) {
            server.execute(() -> {
                server.getPlayerList().broadcastSystemMessage(
                        Component.literal(mirrorPrefix + " ")
                                .withStyle(ChatFormatting.BLUE, ChatFormatting.BOLD)
                                .append(Component.literal(displaySpeaker + ": ").withStyle(ChatFormatting.GOLD))
                                .append(Component.literal(finalPromptText + attachmentNote).withStyle(ChatFormatting.GRAY)),
                        false
                );
                List<String> lines = ChatFormatter.splitIntoChunks(mcSanitized, chunkSize);
                broadcastPublicReply(server, publicPrefix, displaySpeaker, lines);
            });
        }

        LOGGER.info("[Gemini {} via {}] {} -> {} chars ({} tool calls, {}ms)",
                visibility, sourceTag, displaySpeaker, discordReply.length(),
                response.toolCallsExecuted(), System.currentTimeMillis() - startMs);

        resultFuture.complete(new ExternalPromptResult(
                true,
                discordReply,
                null,
                visibility,
                response.toolCallsExecuted(),
                linkedMcName,
                playerOnline
        ));
    }

    private long checkAndRecordCooldown(String key, boolean isOp) {
        int cooldownSeconds = GeminiConfig.COOLDOWN_SECONDS.get();
        if (cooldownSeconds <= 0 || (isOp && GeminiConfig.OP_BYPASS_COOLDOWN.get())) {
            return 0L;
        }
        long now = System.currentTimeMillis();
        Long last = lastRequestMillis.get(key);
        if (last != null) {
            long elapsedMs = now - last;
            long cooldownMs = cooldownSeconds * 1000L;
            if (elapsedMs < cooldownMs) {
                return Math.max(1L, (cooldownMs - elapsedMs + 999L) / 1000L);
            }
        }
        lastRequestMillis.put(key, now);
        return 0L;
    }

    private GeminiClient.RequestConfig snapshotRequestConfig(String apiKey) {
        return new GeminiClient.RequestConfig(
                apiKey,
                GeminiConfig.MODEL.get(),
                GeminiConfig.API_BASE_URL.get(),
                GeminiConfig.SYSTEM_PROMPT.get(),
                GeminiConfig.REQUEST_TIMEOUT_SECONDS.get(),
                GeminiConfig.MAX_OUTPUT_TOKENS.get(),
                GeminiConfig.MAX_TOOL_ROUNDS.get(),
                GeminiConfig.THINKING_LEVEL.get()
        );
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
        memory.saveToDisk();
        executor.shutdownNow();
        lastRequestMillis.clear();
    }
}
