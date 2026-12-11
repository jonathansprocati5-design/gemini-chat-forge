package com.jonathan.geminichat.memory;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe sliding-window conversation memory shared across Minecraft chat and Discord.
 * Supports optional JSON disk persistence so memory survives server restarts.
 */
public final class ConversationMemory {
    private static final Logger LOGGER = LoggerFactory.getLogger(ConversationMemory.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final String PUBLIC_KEY = "public";

    public record ChatMessage(String role, String text) {
    }

    private final Map<String, Deque<ChatMessage>> conversations = new ConcurrentHashMap<>();
    private final Object ioLock = new Object();
    private volatile Path persistencePath;

    public static String privateKey(UUID playerUuid) {
        return "private:" + playerUuid;
    }

    public static String privateDiscordKey(String discordUserId) {
        return "discord:" + discordUserId;
    }

    public void enablePersistence(Path filePath) {
        this.persistencePath = filePath;
        loadFromDisk();
    }

    public void disablePersistence() {
        this.persistencePath = null;
    }

    public List<ChatMessage> getHistory(String conversationKey) {
        Deque<ChatMessage> deque = conversations.get(conversationKey);
        if (deque == null) {
            return List.of();
        }
        synchronized (deque) {
            return new ArrayList<>(deque);
        }
    }

    public void appendTurn(String conversationKey, String userMessage, String modelReply, int maxMessages) {
        if (maxMessages <= 0) {
            return;
        }
        Deque<ChatMessage> deque = conversations.computeIfAbsent(conversationKey, k -> new ArrayDeque<>());
        synchronized (deque) {
            if (userMessage != null && !userMessage.isBlank()) {
                deque.addLast(new ChatMessage("user", userMessage));
            }
            if (modelReply != null && !modelReply.isBlank()) {
                deque.addLast(new ChatMessage("model", modelReply));
            }
            trimDeque(deque, maxMessages);
        }
        saveToDisk();
    }

    public int clear(String conversationKey) {
        Deque<ChatMessage> removed = conversations.remove(conversationKey);
        int size = 0;
        if (removed != null) {
            synchronized (removed) {
                size = removed.size();
                removed.clear();
            }
        }
        if (size > 0) {
            saveToDisk();
        }
        return size;
    }

    public void clearAll() {
        conversations.clear();
    }

    public int size(String conversationKey) {
        Deque<ChatMessage> deque = conversations.get(conversationKey);
        if (deque == null) {
            return 0;
        }
        synchronized (deque) {
            return deque.size();
        }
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
                JsonObject convsObj = new JsonObject();
                for (Map.Entry<String, Deque<ChatMessage>> entry : conversations.entrySet()) {
                    Deque<ChatMessage> deque = entry.getValue();
                    JsonArray arr = new JsonArray();
                    synchronized (deque) {
                        for (ChatMessage msg : deque) {
                            JsonObject m = new JsonObject();
                            m.addProperty("role", msg.role());
                            m.addProperty("text", msg.text());
                            arr.add(m);
                        }
                    }
                    if (!arr.isEmpty()) {
                        convsObj.add(entry.getKey(), arr);
                    }
                }
                root.add("conversations", convsObj);

                Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
                Files.writeString(tmp, GSON.toJson(root), StandardCharsets.UTF_8);
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception e) {
                // Fallback non-atomic move on filesystems that don't support ATOMIC_MOVE
                try {
                    Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
                    if (Files.exists(tmp)) {
                        Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (Exception ignored) {
                    LOGGER.warn("Nao foi possivel salvar memoria em {}", path, e);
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
                if (!root.has("conversations") || !root.get("conversations").isJsonObject()) {
                    return;
                }
                JsonObject convsObj = root.getAsJsonObject("conversations");
                conversations.clear();
                for (Map.Entry<String, JsonElement> entry : convsObj.entrySet()) {
                    if (!entry.getValue().isJsonArray()) continue;
                    Deque<ChatMessage> deque = new ArrayDeque<>();
                    for (JsonElement el : entry.getValue().getAsJsonArray()) {
                        if (!el.isJsonObject()) continue;
                        JsonObject m = el.getAsJsonObject();
                        if (m.has("role") && m.has("text")) {
                            deque.addLast(new ChatMessage(m.get("role").getAsString(), m.get("text").getAsString()));
                        }
                    }
                    while (!deque.isEmpty() && !"user".equals(deque.peekFirst().role())) {
                        deque.removeFirst();
                    }
                    if (!deque.isEmpty()) {
                        conversations.put(entry.getKey(), deque);
                    }
                }
                LOGGER.info("Memoria do Gemini carregada de {} ({} conversas).", path, conversations.size());
            } catch (Exception e) {
                LOGGER.warn("Nao foi possivel carregar memoria de {}", path, e);
            }
        }
    }

    private static void trimDeque(Deque<ChatMessage> deque, int maxMessages) {
        while (deque.size() > maxMessages) {
            deque.removeFirst();
        }
        // Gemini API requires conversation history to start with a "user" turn
        while (!deque.isEmpty() && !"user".equals(deque.peekFirst().role())) {
            deque.removeFirst();
        }
    }
}
