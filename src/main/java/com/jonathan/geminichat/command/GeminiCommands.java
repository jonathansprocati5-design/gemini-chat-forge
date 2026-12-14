package com.jonathan.geminichat.command;

import com.jonathan.geminichat.bridge.AccountLinkStore;
import com.jonathan.geminichat.bridge.GeminiBridgeServer;
import com.jonathan.geminichat.chat.GeminiService;
import com.jonathan.geminichat.chat.TriggerParser;
import com.jonathan.geminichat.config.GeminiConfig;
import com.jonathan.geminichat.memory.ConversationMemory;
import com.jonathan.geminichat.vision.ScreenCaptureManager;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.List;
import java.util.Optional;

/**
 * Registers the {@code /gemini} command tree:
 * <ul>
 *     <li>{@code /gemini public <mensagem>}</li>
 *     <li>{@code /gemini private <mensagem>}</li>
 *     <li>{@code /gemini play <busca>} / {@code /gemini music play|pause|resume|skip|stop|queue|volume}</li>
 *     <li>{@code /gemini falar [privado]}</li>
 *     <li>{@code /gemini model [nome]} (OP para alterar)</li>
 *     <li>{@code /gemini vision [on|off|status]}</li>
 *     <li>{@code /gemini link} / {@code /gemini unlink}</li>
 *     <li>{@code /gemini bridge status|gentoken} (OP)</li>
 *     <li>{@code /gemini clear [public]}</li>
 *     <li>{@code /gemini status}</li>
 *     <li>{@code /gemini reload} (OP)</li>
 * </ul>
 */
public final class GeminiCommands {

    private static final List<String> SUGGESTED_MODELS = List.of(
            "gemini-3.5-flash-lite",
            "gemini-3.8-flash",
            "gemini-3.1-flash-lite"
    );

    private final GeminiService geminiService;
    private final GeminiBridgeServer bridgeServer;

    public GeminiCommands(GeminiService geminiService, GeminiBridgeServer bridgeServer) {
        this.geminiService = geminiService;
        this.bridgeServer = bridgeServer;
    }

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();

        dispatcher.register(Commands.literal("gemini")
                .then(Commands.literal("public")
                        .then(Commands.argument("mensagem", StringArgumentType.greedyString())
                                .executes(ctx -> handleAsk(ctx, TriggerParser.Visibility.PUBLIC))))
                .then(Commands.literal("private")
                        .then(Commands.argument("mensagem", StringArgumentType.greedyString())
                                .executes(ctx -> handleAsk(ctx, TriggerParser.Visibility.PRIVATE))))
                .then(Commands.literal("play")
                        .then(Commands.argument("busca", StringArgumentType.greedyString())
                                .executes(ctx -> handleDiscordMusic(ctx, "play", StringArgumentType.getString(ctx, "busca"), null))))
                .then(Commands.literal("music")
                        .then(Commands.literal("play")
                                .then(Commands.argument("busca", StringArgumentType.greedyString())
                                        .executes(ctx -> handleDiscordMusic(ctx, "play", StringArgumentType.getString(ctx, "busca"), null))))
                        .then(Commands.literal("pause").executes(ctx -> handleDiscordMusic(ctx, "pause", null, null)))
                        .then(Commands.literal("resume").executes(ctx -> handleDiscordMusic(ctx, "resume", null, null)))
                        .then(Commands.literal("skip").executes(ctx -> handleDiscordMusic(ctx, "skip", null, null)))
                        .then(Commands.literal("stop").executes(ctx -> handleDiscordMusic(ctx, "stop", null, null)))
                        .then(Commands.literal("queue").executes(ctx -> handleDiscordMusic(ctx, "queue", null, null)))
                        .then(Commands.literal("volume")
                                .then(Commands.argument("nivel", IntegerArgumentType.integer(0, 150))
                                        .executes(ctx -> handleDiscordMusic(ctx, "volume", null, IntegerArgumentType.getInteger(ctx, "nivel"))))))
                .then(Commands.literal("falar")
                        .executes(ctx -> handleFalar(ctx, false))
                        .then(Commands.literal("privado").executes(ctx -> handleFalar(ctx, true))))
                .then(Commands.literal("model")
                        .executes(this::handleShowModel)
                        .then(Commands.argument("nome", StringArgumentType.word())
                                .requires(src -> src.hasPermission(GeminiConfig.OP_PERMISSION_LEVEL.get()))
                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(SUGGESTED_MODELS, builder))
                                .executes(this::handleSetModel)))
                .then(Commands.literal("vision")
                        .executes(this::handleVisionStatus)
                        .then(Commands.literal("status").executes(this::handleVisionStatus))
                        .then(Commands.literal("on").executes(ctx -> handleVisionToggle(ctx, true)))
                        .then(Commands.literal("off").executes(ctx -> handleVisionToggle(ctx, false))))
                .then(Commands.literal("link")
                        .executes(this::handleGenerateLinkCode))
                .then(Commands.literal("unlink")
                        .executes(this::handleUnlink))
                .then(Commands.literal("bridge")
                        .requires(src -> src.hasPermission(GeminiConfig.OP_PERMISSION_LEVEL.get()))
                        .then(Commands.literal("status").executes(this::handleBridgeStatus))
                        .then(Commands.literal("gentoken").executes(this::handleBridgeGenToken)))
                .then(Commands.literal("clear")
                        .executes(this::handleClearPrivate)
                        .then(Commands.literal("public")
                                .requires(src -> src.hasPermission(GeminiConfig.OP_PERMISSION_LEVEL.get()))
                                .executes(this::handleClearPublic)))
                .then(Commands.literal("status")
                        .executes(this::handleStatus))
                .then(Commands.literal("reload")
                        .requires(src -> src.hasPermission(GeminiConfig.OP_PERMISSION_LEVEL.get()))
                        .executes(this::handleReload))
        );
    }

    private int handleAsk(CommandContext<CommandSourceStack> ctx, TriggerParser.Visibility visibility) {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[Gemini] Este comando precisa ser executado por um jogador."));
            return 0;
        }

        String prompt = StringArgumentType.getString(ctx, "mensagem");
        if (visibility == TriggerParser.Visibility.PUBLIC) {
            player.getServer().getPlayerList().broadcastSystemMessage(
                    Component.literal("<" + player.getGameProfile().getName() + "> ")
                            .withStyle(ChatFormatting.GRAY)
                            .append(Component.literal(GeminiConfig.PUBLIC_TRIGGER.get() + " " + prompt)
                                    .withStyle(ChatFormatting.WHITE)),
                    false
            );
            geminiService.handlePlayerPrompt(player, TriggerParser.Visibility.PUBLIC, prompt, false);
        } else {
            geminiService.handlePlayerPrompt(player, TriggerParser.Visibility.PRIVATE, prompt, true);
        }
        return 1;
    }

    private int handleShowModel(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        String currentModel = GeminiConfig.MODEL.get();
        String hint = source.hasPermission(GeminiConfig.OP_PERMISSION_LEVEL.get())
                ? " (Use '/gemini model <nome>' para alterar. Ex.: gemini-3.5-flash-lite, gemini-3.8-flash)"
                : "";
        source.sendSuccess(() -> Component.literal("[Gemini] Modelo atual: " + currentModel + hint)
                .withStyle(ChatFormatting.AQUA), false);
        return 1;
    }

    private int handleSetModel(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        String newModel = StringArgumentType.getString(ctx, "nome").trim();
        if (!GeminiConfig.isValidModelId(newModel)) {
            source.sendFailure(Component.literal(
                    "[Gemini] Nome de modelo invalido: '" + newModel + "'. Use apenas letras, numeros, '.', '_' ou '-'."));
            return 0;
        }

        String previousModel = GeminiConfig.MODEL.get();
        if (!GeminiConfig.setModel(newModel)) {
            source.sendFailure(Component.literal("[Gemini] Nao foi possivel salvar o novo modelo."));
            return 0;
        }

        source.sendSuccess(() -> Component.literal(
                        "[Gemini] Modelo alterado de '" + previousModel + "' para '" + newModel
                                + "' e salvo em config/" + GeminiConfig.CONFIG_FILE_NAME + ".")
                .withStyle(ChatFormatting.GREEN), true);
        return 1;
    }

    private int handleVisionStatus(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendSuccess(() -> Component.literal(
                            "[Gemini Visao] Raycast 3D: " + (GeminiConfig.ENABLE_RAYCAST_VISION.get() ? "ON" : "OFF")
                                    + " | Captura de Tela: " + (GeminiConfig.ENABLE_SCREEN_CAPTURE.get() ? "ON" : "OFF"))
                    .withStyle(ChatFormatting.AQUA), false);
            return 1;
        }

        ScreenCaptureManager mgr = geminiService.getScreenCaptureManager();
        boolean hasClient = mgr.hasClientModInstalled(player.getUUID());
        boolean clientAllowed = mgr.isClientCapable(player.getUUID());
        boolean serverAllowed = !mgr.isServerOptedOut(player.getUUID());

        String clientStatus = !hasClient
                ? "Mod opcional NAO instalado no seu cliente (Raycast 3D funciona normal!)"
                : (clientAllowed ? "Mod cliente OK (permitido)" : "Mod cliente instalado (bloqueado em /geminiclient vision)");

        source.sendSuccess(() -> Component.literal(
                        "[Gemini Visao] Raycast 3D: " + (GeminiConfig.ENABLE_RAYCAST_VISION.get() ? "ON" : "OFF")
                                + " | Sua permissao de tela: " + (serverAllowed ? "ON" : "OFF")
                                + " | Cliente: " + clientStatus)
                .withStyle(ChatFormatting.AQUA), false);
        return 1;
    }

    private int handleVisionToggle(CommandContext<CommandSourceStack> ctx, boolean enable) {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[Gemini] Este comando precisa ser executado por um jogador."));
            return 0;
        }
        geminiService.getScreenCaptureManager().setServerOptOut(player.getUUID(), !enable);
        source.sendSuccess(() -> Component.literal(
                        "[Gemini Visao] Captura de tela " + (enable ? "ATIVADA" : "DESATIVADA") + " para voce neste servidor.")
                .withStyle(enable ? ChatFormatting.GREEN : ChatFormatting.YELLOW), false);
        return 1;
    }

    private int handleGenerateLinkCode(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[Gemini] Execute '/gemini link' dentro do Minecraft como jogador."));
            return 0;
        }
        String code = geminiService.getAccountLinkStore()
                .generateLinkCode(player.getUUID(), player.getGameProfile().getName());

        Component codeComponent = Component.literal(code)
                .withStyle(style -> style
                        .withColor(ChatFormatting.GOLD)
                        .withBold(true)
                        .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, "/link " + code))
                        .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                Component.literal("Clique para copiar '/link " + code + "'"))));

        source.sendSuccess(() -> Component.literal("[Gemini] Seu codigo de vinculo com o Discord (valido por 5 min): ")
                .withStyle(ChatFormatting.AQUA)
                .append(codeComponent)
                .append(Component.literal(" — No Discord, use '/link " + code + "'.").withStyle(ChatFormatting.GRAY)), false);
        return 1;
    }

    private int handleUnlink(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[Gemini] Este comando precisa ser executado por um jogador."));
            return 0;
        }
        boolean removed = geminiService.getAccountLinkStore().unlinkByMinecraftUuid(player.getUUID());
        if (removed) {
            source.sendSuccess(() -> Component.literal("[Gemini] Conta do Discord desvinculada com sucesso.")
                    .withStyle(ChatFormatting.GREEN), false);
        } else {
            source.sendSuccess(() -> Component.literal("[Gemini] Sua conta nao estava vinculada ao Discord.")
                    .withStyle(ChatFormatting.YELLOW), false);
        }
        return 1;
    }

    private int handleBridgeStatus(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        boolean running = bridgeServer != null && bridgeServer.isRunning();
        String addr = bridgeServer != null ? bridgeServer.getBoundAddress() : "inativa";
        boolean tokenConfigured = GeminiConfig.BRIDGE_TOKEN.get() != null && !GeminiConfig.BRIDGE_TOKEN.get().isBlank();
        int linked = geminiService.getAccountLinkStore().count();

        source.sendSuccess(() -> Component.literal(
                        "[Gemini Bridge] Estado: " + (running ? "ONLINE (" + addr + ")" : "OFFLINE")
                                + " | Bot Discord: " + (bridgeServer != null && bridgeServer.isDiscordBotConnected() ? "CONECTADO" : "DESCONECTADO")
                                + " | Token: " + (tokenConfigured ? "CONFIGURADO" : "VAZIO")
                                + " | Contas vinculadas: " + linked)
                .withStyle(running ? ChatFormatting.GREEN : ChatFormatting.YELLOW), false);
        return 1;
    }

    private int handleDiscordMusic(CommandContext<CommandSourceStack> ctx, String action, String query, Integer volume) {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[Gemini] Execute este comando como jogador no Minecraft."));
            return 0;
        }
        geminiService.requestDiscordMusic(player, action, query, volume);
        return 1;
    }

    private int handleFalar(CommandContext<CommandSourceStack> ctx, boolean isPrivate) {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[Gemini] Execute este comando como jogador no Minecraft."));
            return 0;
        }
        geminiService.requestDiscordPttArm(player, isPrivate);
        return 1;
    }

    private int handleBridgeGenToken(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        String token = GeminiConfig.generateAndSaveBridgeToken();
        boolean started = bridgeServer != null && bridgeServer.startOrRestart(source.getServer());

        Component tokenComponent = Component.literal(token)
                .withStyle(style -> style
                        .withColor(ChatFormatting.GOLD)
                        .withBold(true)
                        .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, token))
                        .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                Component.literal("Clique para copiar o BRIDGE_TOKEN"))));

        source.sendSuccess(() -> Component.literal("[Gemini Bridge] Novo BRIDGE_TOKEN gerado e salvo: ")
                .withStyle(ChatFormatting.GREEN)
                .append(tokenComponent)
                .append(Component.literal(" | Bridge: " + (started ? bridgeServer.getBoundAddress() : "erro ao iniciar"))
                        .withStyle(ChatFormatting.AQUA)), false);
        return 1;
    }

    private int handleClearPrivate(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[Gemini] Use '/gemini clear public' no console."));
            return 0;
        }
        int removed = geminiService.getMemory().clear(ConversationMemory.privateKey(player.getUUID()));
        source.sendSuccess(() -> Component.literal("[Gemini] Sua memoria privada foi limpa (" + removed + " mensagens removidas).")
                .withStyle(ChatFormatting.GREEN), false);
        return 1;
    }

    private int handleClearPublic(CommandContext<CommandSourceStack> ctx) {
        int removed = geminiService.getMemory().clear(ConversationMemory.PUBLIC_KEY);
        ctx.getSource().sendSuccess(() -> Component.literal("[Gemini] Memoria publica do servidor limpa (" + removed + " mensagens removidas).")
                .withStyle(ChatFormatting.GREEN), true);
        return 1;
    }

    private int handleStatus(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayer();
        int pubMem = geminiService.getMemory().size(ConversationMemory.PUBLIC_KEY);
        int privMem = player != null
                ? geminiService.getMemory().size(ConversationMemory.privateKey(player.getUUID()))
                : 0;
        String discordStatus = "";
        if (player != null) {
            Optional<AccountLinkStore.LinkedAccount> linked = geminiService.getAccountLinkStore()
                    .findByMinecraftUuid(player.getUUID());
            discordStatus = " | Sua conta Discord: " + (linked.isPresent() ? "vinculada (" + linked.get().discordUsername() + ")" : "nao vinculada");
        }
        String bridgeState = (bridgeServer != null && bridgeServer.isRunning())
                ? (bridgeServer.isDiscordBotConnected() ? "ON (bot conectado)" : "ON (aguardando bot)")
                : "OFF";

        String statusMsg = String.format(
                "[Gemini Status] Modelo: %s (thinking=%s) | Consultas sob demanda: %s | API Key: %s | Visao 3D: %s | Tela: %s | Bridge: %s | Memoria: pub=%d, priv=%d%s",
                GeminiConfig.MODEL.get(),
                GeminiConfig.THINKING_LEVEL.get(),
                GeminiConfig.ON_DEMAND_TOOLS_ONLY.get() ? "ON" : "OFF",
                GeminiConfig.isApiKeyConfigured() ? "OK" : "NAO CONFIGURADA",
                GeminiConfig.ENABLE_RAYCAST_VISION.get() ? "ON" : "OFF",
                GeminiConfig.ENABLE_SCREEN_CAPTURE.get() ? "ON" : "OFF",
                bridgeState,
                pubMem,
                privMem,
                discordStatus
        );
        source.sendSuccess(() -> Component.literal(statusMsg).withStyle(ChatFormatting.AQUA), false);
        return 1;
    }

    private int handleReload(CommandContext<CommandSourceStack> ctx) {
        boolean ok = GeminiConfig.reloadFromDisk();
        if (ok) {
            if (bridgeServer != null) {
                bridgeServer.startOrRestart(ctx.getSource().getServer());
            }
            ctx.getSource().sendSuccess(() -> Component.literal("[Gemini] Configuracao recarregada com sucesso (config/" + GeminiConfig.CONFIG_FILE_NAME + ").")
                    .withStyle(ChatFormatting.GREEN), true);
            return 1;
        } else {
            ctx.getSource().sendFailure(Component.literal("[Gemini] Falha ao recarregar configuracao. Veja o log do servidor."));
            return 0;
        }
    }
}
