package com.jonathan.geminichat.client;

import com.jonathan.geminichat.config.GeminiClientConfig;
import com.jonathan.geminichat.network.ClientCapabilitiesPacket;
import com.jonathan.geminichat.network.GeminiNetwork;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.config.ModConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client-only bootstrap registered strictly on {@code Dist.CLIENT}.
 * Handles client privacy config, announcing capabilities to the server on login,
 * and registering the local {@code /geminiclient vision on|off|status} command.
 */
public final class ClientBootstrap {
    private static final Logger LOGGER = LoggerFactory.getLogger(ClientBootstrap.class);

    private ClientBootstrap() {
    }

    public static void init() {
        ModLoadingContext.get().registerConfig(
                ModConfig.Type.CLIENT,
                GeminiClientConfig.SPEC,
                GeminiClientConfig.CLIENT_CONFIG_FILE_NAME
        );
        MinecraftForge.EVENT_BUS.register(new ClientEvents());
        LOGGER.info("Gemini Chat cliente opcional inicializado (captura de tela controlavel em /geminiclient vision).");
    }

    public static void sendCapabilitiesToServer() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getConnection() != null) {
            GeminiNetwork.CHANNEL.sendToServer(
                    new ClientCapabilitiesPacket(GeminiClientConfig.ALLOW_SCREEN_CAPTURE.get())
            );
        }
    }

    public static final class ClientEvents {

        @SubscribeEvent
        public void onClientLogin(ClientPlayerNetworkEvent.LoggingIn event) {
            sendCapabilitiesToServer();
        }

        @SubscribeEvent
        public void onRegisterClientCommands(RegisterClientCommandsEvent event) {
            event.getDispatcher().register(Commands.literal("geminiclient")
                    .then(Commands.literal("vision")
                            .then(Commands.literal("on").executes(ctx -> {
                                GeminiClientConfig.setAllowScreenCapture(true);
                                sendCapabilitiesToServer();
                                ctx.getSource().sendSuccess(() -> Component.literal(
                                                "[Gemini Cliente] Captura de tela ATIVADA neste PC.")
                                        .withStyle(ChatFormatting.GREEN), false);
                                return 1;
                            }))
                            .then(Commands.literal("off").executes(ctx -> {
                                GeminiClientConfig.setAllowScreenCapture(false);
                                sendCapabilitiesToServer();
                                ctx.getSource().sendSuccess(() -> Component.literal(
                                                "[Gemini Cliente] Captura de tela DESATIVADA neste PC.")
                                        .withStyle(ChatFormatting.YELLOW), false);
                                return 1;
                            }))
                            .then(Commands.literal("status").executes(ctx -> {
                                boolean allowed = GeminiClientConfig.ALLOW_SCREEN_CAPTURE.get();
                                ctx.getSource().sendSuccess(() -> Component.literal(
                                                "[Gemini Cliente] Captura de tela neste PC: " + (allowed ? "ATIVADA" : "DESATIVADA"))
                                        .withStyle(ChatFormatting.AQUA), false);
                                return 1;
                            }))));
        }
    }
}
