package com.jonathan.geminichat.bridge;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class DiscordActionBridgeTest {

    @Test
    void failsFastWhenDiscordBotNotConnected() throws Exception {
        DiscordActionBridge bridge = new DiscordActionBridge();
        assertFalse(bridge.isBotConnected());

        JsonObject payload = new JsonObject();
        payload.addProperty("action", "play");
        payload.addProperty("query", "Linkin Park");

        DiscordActionBridge.ActionResult res = bridge.dispatch("discord_music", payload, 5).get(2, TimeUnit.SECONDS);
        assertFalse(res.ok());
        assertTrue(res.message().contains("nao esta conectado"));
    }

    @Test
    void dispatchesPollsAndCompletesActionRoundTrip() throws Exception {
        DiscordActionBridge bridge = new DiscordActionBridge();
        bridge.recordPollerHeartbeat();
        assertTrue(bridge.isBotConnected());

        JsonObject payload = new JsonObject();
        payload.addProperty("action", "play");
        payload.addProperty("query", "Linkin Park In The End");

        CompletableFuture<DiscordActionBridge.ActionResult> future = bridge.dispatch("discord_music", payload, 5);
        List<DiscordActionBridge.PendingAction> batch = bridge.pollActions(1000);

        assertEquals(1, batch.size());
        DiscordActionBridge.PendingAction action = batch.get(0);
        assertEquals("discord_music", action.type());
        assertEquals("Linkin Park In The End", action.payload().get("query").getAsString());

        JsonObject data = new JsonObject();
        data.addProperty("title", "In The End");
        assertTrue(bridge.completeAction(action.id(), true, "Tocando agora: In The End", data));

        DiscordActionBridge.ActionResult result = future.get(2, TimeUnit.SECONDS);
        assertTrue(result.ok());
        assertEquals("Tocando agora: In The End", result.message());
        assertEquals("In The End", result.data().get("title").getAsString());
        assertEquals(0, bridge.pendingCount());
    }
}
