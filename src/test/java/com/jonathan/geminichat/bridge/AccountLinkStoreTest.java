package com.jonathan.geminichat.bridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AccountLinkStoreTest {

    @Test
    void generatesAndConsumesPairingCodeAndPersistsToDisk(@TempDir Path tempDir) {
        Path linksFile = tempDir.resolve("geminichat-links.json");
        AccountLinkStore store = new AccountLinkStore();
        store.enablePersistence(linksFile);

        UUID mcUuid = UUID.randomUUID();
        String code = store.generateLinkCode(mcUuid, "JonathanMC");
        assertEquals(6, code.length());

        // Case-insensitive consumption
        Optional<AccountLinkStore.LinkedAccount> linked = store.consumeLinkCode(
                code.toLowerCase(),
                "9988776655",
                "JonathanDiscord"
        );
        assertTrue(linked.isPresent());
        assertEquals(mcUuid, linked.get().minecraftUuid());
        assertEquals("JonathanMC", linked.get().minecraftName());

        // Code is one-time use
        assertTrue(store.consumeLinkCode(code, "111", "Other").isEmpty());

        // Reload in a fresh store instance from disk
        AccountLinkStore reloaded = new AccountLinkStore();
        reloaded.enablePersistence(linksFile);
        Optional<AccountLinkStore.LinkedAccount> found = reloaded.findByDiscordId("9988776655");
        assertTrue(found.isPresent());
        assertEquals(mcUuid, found.get().minecraftUuid());
        assertEquals("JonathanMC", found.get().minecraftName());

        assertTrue(reloaded.unlinkByMinecraftUuid(mcUuid));
        assertTrue(reloaded.findByDiscordId("9988776655").isEmpty());
    }
}
