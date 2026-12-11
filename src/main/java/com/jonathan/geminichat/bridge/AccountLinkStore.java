package com.jonathan.geminichat.bridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe persistent store mapping Discord user IDs to Minecraft player UUIDs/names,
 * with temporary 6-character pairing codes created in-game via {@code /gemini link}.
 */
public final class AccountLinkStore {
    private static final Logger LOGGER = LoggerFactory.getLogger(AccountLinkStore.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final long CODE_TTL_MILLIS = 5 * 60 * 1000L;
    private static final SecureRandom RANDOM = new SecureRandom();

    public record LinkedAccount(
            String discordUserId,
            String discordUsername,
            UUID minecraftUuid,
            String minecraftName,
            long linkedAtMillis
    ) {
    }

    private record PendingCode(UUID minecraftUuid, String minecraftName, long expiresAtMillis) {
    }

    private final Map<String, LinkedAccount> byDiscordId = new ConcurrentHashMap<>();
    private final Map<UUID, LinkedAccount> byMinecraftUuid = new ConcurrentHashMap<>();
    private final Map<String, PendingCode> pendingCodes = new ConcurrentHashMap<>();
    private final Object ioLock = new Object();
    private volatile Path persistencePath;

    public void enablePersistence(Path path) {
        this.persistencePath = path;
        loadFromDisk();
    }

    public String generateLinkCode(UUID minecraftUuid, String minecraftName) {
        purgeExpiredCodes();
        // Remove any previous pending code for this player
        pendingCodes.entrySet().removeIf(e -> e.getValue().minecraftUuid().equals(minecraftUuid));

        String code;
        do {
            StringBuilder sb = new StringBuilder(6);
            for (int i = 0; i < 6; i++) {
                sb.append(CODE_ALPHABET.charAt(RANDOM.nextInt(CODE_ALPHABET.length())));
            }
            code = sb.toString();
        } while (pendingCodes.containsKey(code));

        pendingCodes.put(code, new PendingCode(minecraftUuid, minecraftName, System.currentTimeMillis() + CODE_TTL_MILLIS));
        return code;
    }

    public Optional<LinkedAccount> consumeLinkCode(String rawCode, String discordUserId, String discordUsername) {
        if (rawCode == null || rawCode.isBlank() || discordUserId == null || discordUserId.isBlank()) {
            return Optional.empty();
        }
        purgeExpiredCodes();
        String normalized = rawCode.trim().toUpperCase(Locale.ROOT);
        PendingCode pending = pendingCodes.remove(normalized);
        if (pending == null || pending.expiresAtMillis() < System.currentTimeMillis()) {
            return Optional.empty();
        }

        LinkedAccount linked = linkDirect(
                discordUserId.trim(),
                discordUsername != null ? discordUsername.trim() : discordUserId.trim(),
                pending.minecraftUuid(),
                pending.minecraftName()
        );
        return Optional.of(linked);
    }

    public LinkedAccount linkDirect(String discordUserId, String discordUsername, UUID minecraftUuid, String minecraftName) {
        // Remove stale mappings on either side
        LinkedAccount oldDiscord = byDiscordId.remove(discordUserId);
        if (oldDiscord != null) {
            byMinecraftUuid.remove(oldDiscord.minecraftUuid());
        }
        LinkedAccount oldMc = byMinecraftUuid.remove(minecraftUuid);
        if (oldMc != null) {
            byDiscordId.remove(oldMc.discordUserId());
        }

        LinkedAccount account = new LinkedAccount(
                discordUserId,
                discordUsername,
                minecraftUuid,
                minecraftName,
                System.currentTimeMillis()
        );
        byDiscordId.put(discordUserId, account);
        byMinecraftUuid.put(minecraftUuid, account);
        saveToDisk();
        return account;
    }

    public Optional<LinkedAccount> findByDiscordId(String discordUserId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(byDiscordId.get(discordUserId.trim()));
    }

    public Optional<LinkedAccount> findByMinecraftUuid(UUID minecraftUuid) {
        if (minecraftUuid == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(byMinecraftUuid.get(minecraftUuid));
    }

    public boolean unlinkByDiscordId(String discordUserId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return false;
        }
        LinkedAccount removed = byDiscordId.remove(discordUserId.trim());
        if (removed != null) {
            byMinecraftUuid.remove(removed.minecraftUuid());
            saveToDisk();
            return true;
        }
        return false;
    }

    public boolean unlinkByMinecraftUuid(UUID minecraftUuid) {
        if (minecraftUuid == null) {
            return false;
        }
        LinkedAccount removed = byMinecraftUuid.remove(minecraftUuid);
        if (removed != null) {
            byDiscordId.remove(removed.discordUserId());
            saveToDisk();
            return true;
        }
        return false;
    }

    public int count() {
        return byDiscordId.size();
    }

    private void purgeExpiredCodes() {
        long now = System.currentTimeMillis();
        pendingCodes.entrySet().removeIf(e -> e.getValue().expiresAtMillis() < now);
    }

    public void saveToDisk() {
        Path path = this.persistencePath;
        if (path == null) {
            return;
        }
        synchronized (ioLock) {
            try {
                if (path.getParent() != null) {
                    Files.createDirectories(path.getParent());
                }
                JsonObject root = new JsonObject();
                JsonObject linksObj = new JsonObject();
                for (LinkedAccount account : byDiscordId.values()) {
                    JsonObject entry = new JsonObject();
                    entry.addProperty("discordUsername", account.discordUsername());
                    entry.addProperty("minecraftUuid", account.minecraftUuid().toString());
                    entry.addProperty("minecraftName", account.minecraftName());
                    entry.addProperty("linkedAtMillis", account.linkedAtMillis());
                    linksObj.add(account.discordUserId(), entry);
                }
                root.add("links", linksObj);

                Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
                Files.writeString(tmp, GSON.toJson(root), StandardCharsets.UTF_8);
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception e) {
                try {
                    Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
                    if (Files.exists(tmp)) {
                        Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (Exception ignored) {
                    LOGGER.warn("Nao foi possivel salvar vinculos Discord em {}", path, e);
                }
            }
        }
    }

    public void loadFromDisk() {
        Path path = this.persistencePath;
        if (path == null || !Files.exists(path)) {
            return;
        }
        synchronized (ioLock) {
            try {
                String json = Files.readString(path, StandardCharsets.UTF_8);
                JsonObject root = JsonParser.parseString(json).getAsJsonObject();
                if (!root.has("links") || !root.get("links").isJsonObject()) {
                    return;
                }
                byDiscordId.clear();
                byMinecraftUuid.clear();
                JsonObject linksObj = root.getAsJsonObject("links");
                for (Map.Entry<String, JsonElement> entry : linksObj.entrySet()) {
                    if (!entry.getValue().isJsonObject()) continue;
                    JsonObject obj = entry.getValue().getAsJsonObject();
                    String discordId = entry.getKey();
                    UUID mcUuid = UUID.fromString(obj.get("minecraftUuid").getAsString());
                    String mcName = obj.has("minecraftName") ? obj.get("minecraftName").getAsString() : mcUuid.toString();
                    String discordName = obj.has("discordUsername") ? obj.get("discordUsername").getAsString() : discordId;
                    long linkedAt = obj.has("linkedAtMillis") ? obj.get("linkedAtMillis").getAsLong() : 0L;
                    LinkedAccount acc = new LinkedAccount(discordId, discordName, mcUuid, mcName, linkedAt);
                    byDiscordId.put(discordId, acc);
                    byMinecraftUuid.put(mcUuid, acc);
                }
                LOGGER.info("Vinculos Discord <-> Minecraft carregados de {} ({} contas).", path, byDiscordId.size());
            } catch (Exception e) {
                LOGGER.warn("Nao foi possivel carregar vinculos Discord de {}", path, e);
            }
        }
    }
}
