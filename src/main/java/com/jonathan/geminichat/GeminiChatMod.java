package com.jonathan.geminichat;

import com.jonathan.geminichat.bridge.AccountLinkStore;
import com.jonathan.geminichat.bridge.DiscordActionBridge;
import com.jonathan.geminichat.bridge.GeminiBridgeServer;
import com.jonathan.geminichat.chat.ChatEventHandler;
import com.jonathan.geminichat.chat.GeminiService;
import com.jonathan.geminichat.client.ClientBootstrap;
import com.jonathan.geminichat.command.GeminiCommands;
import com.jonathan.geminichat.config.GeminiConfig;
import com.jonathan.geminichat.network.GeminiNetwork;
import com.jonathan.geminichat.vision.ScreenCaptureManager;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/**
 * Main entry point for Gemini Chat v2.4.0 (Forge 1.20.1).
 * Works 100% server-side for all players, with optional client-side installation
 * unlocking live Minecraft window screenshot capture and in-game Discord PTT keybinds.
 */
@Mod(GeminiChatMod.MOD_ID)
public final class GeminiChatMod {
    public static final String MOD_ID = "geminichat";
    private static final Logger LOGGER = LoggerFactory.getLogger(GeminiChatMod.class);

    private static volatile ScreenCaptureManager screenCaptureManagerInstance;
    private static volatile GeminiService geminiServiceInstance;

    private final AccountLinkStore accountLinkStore;
    private final ScreenCaptureManager screenCaptureManager;
    private final DiscordActionBridge discordActionBridge;
    private final GeminiService geminiService;
    private final GeminiBridgeServer bridgeServer;

    public GeminiChatMod() {
        // Optional on clients: players without this mod join seamlessly; players with it unlock screen capture & PTT hotkey
        ModLoadingContext.get().registerExtensionPoint(
                IExtensionPoint.DisplayTest.class,
                () -> new IExtensionPoint.DisplayTest(
                        () -> IExtensionPoint.DisplayTest.IGNORESERVERONLY,
                        (remoteVersion, isFromServer) -> true
                )
        );

        // Register server/common config stored in config/geminichat.toml (never synced to clients)
        ModLoadingContext.get().registerConfig(
                ModConfig.Type.COMMON,
                GeminiConfig.SPEC,
                GeminiConfig.CONFIG_FILE_NAME
        );

        // Register optional network channel (accepts missing mod on both ends)
        GeminiNetwork.register();

        this.accountLinkStore = new AccountLinkStore();
        this.screenCaptureManager = new ScreenCaptureManager();
        this.discordActionBridge = new DiscordActionBridge();
        screenCaptureManagerInstance = this.screenCaptureManager;

        this.geminiService = new GeminiService(accountLinkStore, screenCaptureManager, discordActionBridge);
        geminiServiceInstance = this.geminiService;
        this.bridgeServer = new GeminiBridgeServer(geminiService, discordActionBridge);

        MinecraftForge.EVENT_BUS.register(new ChatEventHandler(geminiService));
        MinecraftForge.EVENT_BUS.register(new GeminiCommands(geminiService, bridgeServer));
        MinecraftForge.EVENT_BUS.register(this);

        // Strictly isolated client-only init (never loaded on dedicated servers)
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> ClientBootstrap::init);

        LOGGER.info("Gemini Chat v2.4.0 carregado. Configure sua API Key em config/{}",
                GeminiConfig.CONFIG_FILE_NAME);
    }

    public static ScreenCaptureManager getScreenCaptureManager() {
        return screenCaptureManagerInstance;
    }

    public static GeminiService getGeminiService() {
        return geminiServiceInstance;
    }

    @SubscribeEvent
    public void onServerStarted(ServerStartedEvent event) {
        Path configDir = FMLPaths.CONFIGDIR.get();
        accountLinkStore.enablePersistence(configDir.resolve("geminichat-links.json"));
        if (GeminiConfig.PERSIST_MEMORY.get()) {
            geminiService.getMemory().enablePersistence(configDir.resolve("geminichat-memory.json"));
        } else {
            geminiService.getMemory().disablePersistence();
        }
        bridgeServer.startOrRestart(event.getServer());
    }

    @SubscribeEvent
    public void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() != null) {
            screenCaptureManager.onPlayerLogout(event.getEntity().getUUID());
        }
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        LOGGER.info("Encerrando Gemini Chat (bridge, workers, capturas e memoria)...");
        discordActionBridge.shutdown();
        bridgeServer.stop();
        screenCaptureManager.shutdown();
        geminiService.shutdown();
    }
}
