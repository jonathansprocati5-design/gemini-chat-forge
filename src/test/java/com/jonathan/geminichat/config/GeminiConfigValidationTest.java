package com.jonathan.geminichat.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GeminiConfigValidationTest {

    @Test
    void acceptsValidGeminiModelIds() {
        assertTrue(GeminiConfig.isValidModelId("gemini-3.5-flash-lite"));
        assertTrue(GeminiConfig.isValidModelId("gemini-3.8-flash"));
        assertTrue(GeminiConfig.isValidModelId("gemini-2.5-flash-lite"));
        assertTrue(GeminiConfig.isValidModelId("models_v1.2-test"));
    }

    @Test
    void rejectsInvalidModelIds() {
        assertFalse(GeminiConfig.isValidModelId(null));
        assertFalse(GeminiConfig.isValidModelId(""));
        assertFalse(GeminiConfig.isValidModelId("   "));
        assertFalse(GeminiConfig.isValidModelId("../evil"));
        assertFalse(GeminiConfig.isValidModelId("gemini/flash"));
        assertFalse(GeminiConfig.isValidModelId("gemini flash"));
        assertFalse(GeminiConfig.isValidModelId("-leading-dash"));
    }
}
