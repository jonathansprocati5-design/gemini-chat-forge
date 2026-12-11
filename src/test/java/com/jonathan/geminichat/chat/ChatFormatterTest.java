package com.jonathan.geminichat.chat;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChatFormatterTest {

    @Test
    void stripsMarkdownAndTruncates() {
        String raw = "### Dica\nUse **municao 9mm** na `glock`.\n\n\n\nBoa sorte!";
        String cleaned = ChatFormatter.sanitizeForMinecraft(raw, 200);
        assertFalse(cleaned.contains("**"));
        assertFalse(cleaned.contains("###"));
        assertFalse(cleaned.contains("`"));
        assertTrue(cleaned.contains("municao 9mm"));

        String truncated = ChatFormatter.sanitizeForMinecraft("abcdefghij", 8);
        assertEquals("abcde...", truncated);
    }

    @Test
    void splitsLongLinesAtWordBoundaries() {
        String text = "Palavra1 Palavra2 Palavra3 Palavra4 Palavra5 Palavra6 Palavra7 Palavra8 Palavra9 Palavra10";
        List<String> chunks = ChatFormatter.splitIntoChunks(text, 42);
        assertTrue(chunks.size() >= 2);
        for (String chunk : chunks) {
            assertTrue(chunk.length() <= 42);
        }
    }
}
