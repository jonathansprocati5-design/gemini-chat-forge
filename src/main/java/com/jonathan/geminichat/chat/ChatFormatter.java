package com.jonathan.geminichat.chat;

import java.util.ArrayList;
import java.util.List;

/**
 * Formats Gemini responses cleanly for Minecraft in-game chat (stripping heavy Markdown
 * and splitting long responses into readable lines).
 */
public final class ChatFormatter {

    private ChatFormatter() {
    }

    public static String sanitizeForMinecraft(String text, int maxResponseLength) {
        if (text == null || text.isBlank()) {
            return "";
        }

        String cleaned = text
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                // Remove fenced code block markers while keeping inner text
                .replaceAll("(?m)^```[a-zA-Z0-9_-]*\\s*$", "")
                // Remove markdown bold/italic/code markers
                .replace("**", "")
                .replace("__", "")
                .replace("`", "")
                // Strip heading prefixes
                .replaceAll("(?m)^#{1,6}\\s+", "")
                // Collapse 3+ consecutive newlines
                .replaceAll("\n{3,}", "\n\n")
                .trim();

        if (maxResponseLength > 3 && cleaned.length() > maxResponseLength) {
            cleaned = cleaned.substring(0, maxResponseLength - 3).trim() + "...";
        }

        return cleaned;
    }

    public static List<String> splitIntoChunks(String text, int maxChunkSize) {
        List<String> chunks = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return chunks;
        }

        int effectiveChunk = Math.max(40, maxChunkSize);
        String[] paragraphs = text.split("\n");

        for (String paragraph : paragraphs) {
            String line = paragraph.trim();
            if (line.isEmpty()) {
                continue;
            }

            while (line.length() > effectiveChunk) {
                int splitAt = line.lastIndexOf(' ', effectiveChunk);
                if (splitAt < effectiveChunk / 2) {
                    splitAt = effectiveChunk;
                }
                chunks.add(line.substring(0, splitAt).trim());
                line = line.substring(splitAt).trim();
            }

            if (!line.isEmpty()) {
                chunks.add(line);
            }
        }

        return chunks;
    }
}
