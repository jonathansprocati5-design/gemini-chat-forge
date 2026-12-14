package com.jonathan.geminichat.client;

import com.jonathan.geminichat.config.GeminiClientConfig;
import com.jonathan.geminichat.network.ClientCapabilitiesPacket;
import com.jonathan.geminichat.network.GeminiNetwork;
import com.jonathan.geminichat.network.PttArmRequestPacket;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client-only bootstrap registered strictly on {@code Dist.CLIENT}.
 * Handles client privacy config, announcing capabilities to the server on login,
 * registering customizable Push-to-Talk keybindings (default F8 / F9) so players can
 * arm the Discord Gemini voice bot without leaving Minecraft, and {@code /geminiclient}.
 */
public final class ClientBootstrap {
    private static final Logger LOGGER = LoggerFactory.getLogger(ClientBootstrap.class);

    public static final KeyMapping KEY_PTT_PUBLIC = new KeyMapping(
            "key.geminichat.ptt_public",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_F8,
            "key.categories.geminichat"
    );

    public static final KeyMapping KEY_PTT_PRIVATE = new KeyMapping(
            "key.geminichat.ptt_private",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_F9,
            "key.categories.geminichat"
    );

    private ClientBootstrap() {
    }

    public static void init() {
        ModLoadingContext.get().registerConfig(
                ModConfig.Type.CLIENT,
                GeminiClientConfig.SPEC,
                GeminiClientConfig.CLIENT_CONFIG_FILE_NAME
        );
        FMLJavaModLoadingContext.get().getModEventBus().addListener(ClientBootstrap::onRegisterKeyMappings);
        MinecraftForge.EVENT_BUS.register(new ClientEvents());
        LOGGER.info("Gemini Chat cliente opcional inicializado (atalho Discord PTT: F8/F9 em Opcoes -> Controles; captura em /geminiclient vision).");
    }

    private static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(KEY_PTT_PUBLIC);
        event.register(KEY_PTT_PRIVATE);
    }

    public static void sendCapabilitiesToServer() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getConnection() != null) {
            GeminiNetwork.CHANNEL.sendToServer(
                    new ClientCapabilitiesPacket(GeminiClientConfig.ALLOW_SCREEN_CAPTURE.get())
            );
        }
    }

    private static void sendPttArmRequest(boolean isPrivate) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getConnection() == null || mc.player == null) {
            return;
        }
        mc.player.displayClientMessage(
                Component.literal(isPrivate
                                ? "[Gemini] Abrindo microfone privado no Discord..."
                                : "[Gemini] Abrindo microfone no Discord...")
                        .withStyle(ChatFormatting.YELLOW),
                true
        );
        GeminiNetwork.CHANNEL.sendToServer(new PttArmRequestPacket(isPrivate));
    }

    public static final class ClientEvents {

        @SubscribeEvent
        public void onClientLogin(ClientPlayerNetworkEvent.LoggingIn event) {
            sendCapabilitiesToServer();
        }

        @SubscribeEvent
        public void onClientTick(TickEvent.ClientTickEvent event) {
            if (event.phase != TickEvent.Phase.END) {
                return;
            }
            while (KEY_PTT_PUBLIC.consumeClick()) {
                sendPttArmRequest(false);
            }
            while (KEY_PTT_PRIVATE.consumeClick()) {
                sendPttArmRequest(true);
            }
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
