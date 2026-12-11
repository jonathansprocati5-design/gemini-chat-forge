package com.jonathan.geminichat.memory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe sliding-window conversation memory for public chat and per-player private chats.
 */
public final class ConversationMemory {

    public static final String PUBLIC_KEY = "public";

    public record ChatMessage(String role, String text) {
    }

    private final Map<String, Deque<ChatMessage>> conversations = new ConcurrentHashMap<>();

    public static String privateKey(UUID playerUuid) {
        return "private:" + playerUuid;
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
            while (deque.size() > maxMessages) {
                deque.removeFirst();
            }
            // Gemini API requires conversation history to start with a "user" turn
            while (!deque.isEmpty() && !"user".equals(deque.peekFirst().role())) {
                deque.removeFirst();
            }
        }
    }

    public int clear(String conversationKey) {
        Deque<ChatMessage> removed = conversations.remove(conversationKey);
        if (removed == null) {
            return 0;
        }
        synchronized (removed) {
            int size = removed.size();
            removed.clear();
            return size;
        }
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
}
