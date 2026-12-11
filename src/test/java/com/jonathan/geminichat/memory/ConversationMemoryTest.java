package com.jonathan.geminichat.memory;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ConversationMemoryTest {

    @Test
    void separatesPublicAndPrivateHistories() {
        ConversationMemory memory = new ConversationMemory();
        UUID playerA = UUID.randomUUID();
        UUID playerB = UUID.randomUUID();

        memory.appendTurn(ConversationMemory.PUBLIC_KEY, "A: oi", "ola todos", 10);
        memory.appendTurn(ConversationMemory.privateKey(playerA), "A: segredo", "resposta A", 10);

        assertEquals(2, memory.size(ConversationMemory.PUBLIC_KEY));
        assertEquals(2, memory.size(ConversationMemory.privateKey(playerA)));
        assertEquals(0, memory.size(ConversationMemory.privateKey(playerB)));
    }

    @Test
    void trimsHistoryAndAlwaysStartsWithUserTurn() {
        ConversationMemory memory = new ConversationMemory();
        memory.appendTurn("public", "u1", "m1", 3);
        memory.appendTurn("public", "u2", "m2", 3);

        List<ConversationMemory.ChatMessage> history = memory.getHistory("public");
        assertEquals(2, history.size());
        assertEquals("user", history.get(0).role());
        assertEquals("u2", history.get(0).text());
        assertEquals("model", history.get(1).role());
        assertEquals("m2", history.get(1).text());
    }

    @Test
    void clearsSpecificKey() {
        ConversationMemory memory = new ConversationMemory();
        memory.appendTurn("public", "u1", "m1", 10);
        assertEquals(2, memory.clear("public"));
        assertEquals(0, memory.size("public"));
    }

    @Test
    void persistsAndReloadsFromDisk(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir) {
        java.nio.file.Path file = tempDir.resolve("geminichat-memory.json");
        ConversationMemory memory = new ConversationMemory();
        memory.enablePersistence(file);
        memory.appendTurn(ConversationMemory.PUBLIC_KEY, "Steve: oi", "ola Steve!", 10);

        ConversationMemory reloaded = new ConversationMemory();
        reloaded.enablePersistence(file);
        List<ConversationMemory.ChatMessage> history = reloaded.getHistory(ConversationMemory.PUBLIC_KEY);
        assertEquals(2, history.size());
        assertEquals("Steve: oi", history.get(0).text());
        assertEquals("ola Steve!", history.get(1).text());
    }
}
