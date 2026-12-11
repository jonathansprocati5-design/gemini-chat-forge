package com.jonathan.geminichat.command;

import com.jonathan.geminichat.chat.GeminiService;
import com.jonathan.geminichat.chat.TriggerParser;
import com.jonathan.geminichat.config.GeminiConfig;
import com.jonathan.geminichat.memory.ConversationMemory;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.List;

/**
 * Registers the {@code /gemini} command tree:
 * <ul>
 *     <li>{@code /gemini public <mensagem>}</li>
 *     <li>{@code /gemini private <mensagem>}</li>
 *     <li>{@code /gemini model [nome]} (OP para alterar)</li>
 *     <li>{@code /gemini clear} / {@code /gemini clear public}</li>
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

    public GeminiCommands(GeminiService geminiService) {
        this.geminiService = geminiService;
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
                .then(Commands.literal("model")
                        .executes(this::handleShowModel)
                        .then(Commands.argument("nome", StringArgumentType.word())
                                .requires(src -> src.hasPermission(GeminiConfig.OP_PERMISSION_LEVEL.get()))
                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(SUGGESTED_MODELS, builder))
                                .executes(this::handleSetModel)))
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
            // Announce who asked when invoked via slash command so everyone has context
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

        String statusMsg = String.format(
                "[Gemini Status] Modelo: %s | API Key: %s | Gatilhos: %s / %s / %s | Tools: %s (OP Tools: %s) | Memoria: publica=%d, privada=%d",
                GeminiConfig.MODEL.get(),
                GeminiConfig.isApiKeyConfigured() ? "OK" : "NAO CONFIGURADA",
                GeminiConfig.PUBLIC_TRIGGER.get(),
                GeminiConfig.PRIVATE_TRIGGER.get(),
                GeminiConfig.DEFAULT_TRIGGER.get(),
                GeminiConfig.ENABLE_TOOLS.get() ? "ON" : "OFF",
                GeminiConfig.ENABLE_OP_TOOLS.get() ? "ON" : "OFF",
                pubMem,
                privMem
        );
        source.sendSuccess(() -> Component.literal(statusMsg).withStyle(ChatFormatting.AQUA), false);
        return 1;
    }

    private int handleReload(CommandContext<CommandSourceStack> ctx) {
        boolean ok = GeminiConfig.reloadFromDisk();
        if (ok) {
            ctx.getSource().sendSuccess(() -> Component.literal("[Gemini] Configuracao recarregada com sucesso (config/" + GeminiConfig.CONFIG_FILE_NAME + ").")
                    .withStyle(ChatFormatting.GREEN), true);
            return 1;
        } else {
            ctx.getSource().sendFailure(Component.literal("[Gemini] Falha ao recarregar configuracao. Veja o log do servidor."));
            return 0;
        }
    }
}
