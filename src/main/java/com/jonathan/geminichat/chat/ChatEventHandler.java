package com.jonathan.geminichat.chat;

import com.jonathan.geminichat.config.GeminiConfig;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.Optional;

/**
 * Listens to Forge {@link ServerChatEvent} for {@code @gemini-public}, {@code @gemini-private},
 * and {@code @gemini} chat mentions.
 */
public final class ChatEventHandler {

    private final GeminiService geminiService;

    public ChatEventHandler(GeminiService geminiService) {
        this.geminiService = geminiService;
    }

    @SubscribeEvent(priority = EventPriority.NORMAL)
    public void onServerChat(ServerChatEvent event) {
        ServerPlayer player = event.getPlayer();
        if (player == null) {
            return;
        }

        String rawText = event.getRawText();
        Optional<TriggerParser.ParsedTrigger> parsedOpt = TriggerParser.parse(
                rawText,
                GeminiConfig.PUBLIC_TRIGGER.get(),
                GeminiConfig.PRIVATE_TRIGGER.get(),
                GeminiConfig.DEFAULT_TRIGGER.get(),
                GeminiConfig.DEFAULT_REPLY_PUBLIC.get()
        );

        if (parsedOpt.isEmpty()) {
            return;
        }

        TriggerParser.ParsedTrigger parsed = parsedOpt.get();

        if (parsed.isPrivate()) {
            // Cancel public chat broadcast so private questions stay private
            event.setCanceled(true);
            geminiService.handlePlayerPrompt(player, TriggerParser.Visibility.PRIVATE, parsed.prompt(), true);
        } else {
            // Allow the player's public chat message to appear normally, then reply right after
            geminiService.handlePlayerPrompt(player, TriggerParser.Visibility.PUBLIC, parsed.prompt(), false);
        }
    }
}
