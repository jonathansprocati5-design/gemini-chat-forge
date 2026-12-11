package com.jonathan.geminichat;

import com.jonathan.geminichat.chat.ChatEventHandler;
import com.jonathan.geminichat.chat.GeminiService;
import com.jonathan.geminichat.command.GeminiCommands;
import com.jonathan.geminichat.config.GeminiConfig;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Main entry point for Gemini Chat (server-side-only Forge 1.20.1 mod).
 */
@Mod(GeminiChatMod.MOD_ID)
public final class GeminiChatMod {
    public static final String MOD_ID = "geminichat";
    private static final Logger LOGGER = LoggerFactory.getLogger(GeminiChatMod.class);

    private final GeminiService geminiService;

    public GeminiChatMod() {
        // Mark as server-side-only so vanilla/modpack clients do not need this mod installed
        ModLoadingContext.get().registerExtensionPoint(
                IExtensionPoint.DisplayTest.class,
                () -> new IExtensionPoint.DisplayTest(
                        () -> IExtensionPoint.DisplayTest.IGNORESERVERONLY,
                        (remoteVersion, isFromServer) -> true
                )
        );

        // Register common config stored in config/geminichat.toml (never synced to clients)
        ModLoadingContext.get().registerConfig(
                ModConfig.Type.COMMON,
                GeminiConfig.SPEC,
                GeminiConfig.CONFIG_FILE_NAME
        );

        this.geminiService = new GeminiService();

        MinecraftForge.EVENT_BUS.register(new ChatEventHandler(geminiService));
        MinecraftForge.EVENT_BUS.register(new GeminiCommands(geminiService));
        MinecraftForge.EVENT_BUS.register(this);

        LOGGER.info("Gemini Chat carregado (server-side only). Configure sua API Key em config/{}",
                GeminiConfig.CONFIG_FILE_NAME);
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        LOGGER.info("Encerrando workers do Gemini Chat...");
        geminiService.shutdown();
    }
}
