package com.jonathan.geminichat.chat;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class TriggerParserTest {

    @Test
    void parsesPublicTrigger() {
        Optional<TriggerParser.ParsedTrigger> result = TriggerParser.parse(
                "@gemini-public Qual a melhor arma do Cursed Walking?",
                "@gemini-public", "@gemini-private", "@gemini", true
        );
        assertTrue(result.isPresent());
        assertEquals(TriggerParser.Visibility.PUBLIC, result.get().visibility());
        assertEquals("Qual a melhor arma do Cursed Walking?", result.get().prompt());
    }

    @Test
    void parsesPrivateTriggerCaseInsensitiveWithColon() {
        Optional<TriggerParser.ParsedTrigger> result = TriggerParser.parse(
                "@GEMINI-PRIVATE: onde acho municao 9mm?",
                "@gemini-public", "@gemini-private", "@gemini", true
        );
        assertTrue(result.isPresent());
        assertEquals(TriggerParser.Visibility.PRIVATE, result.get().visibility());
        assertEquals("onde acho municao 9mm?", result.get().prompt());
    }

    @Test
    void parsesDefaultTriggerRespectingDefaultVisibility() {
        Optional<TriggerParser.ParsedTrigger> pub = TriggerParser.parse(
                "@gemini ola",
                "@gemini-public", "@gemini-private", "@gemini", true
        );
        assertTrue(pub.isPresent());
        assertTrue(pub.get().isPublic());
        assertEquals("ola", pub.get().prompt());

        Optional<TriggerParser.ParsedTrigger> priv = TriggerParser.parse(
                "@gemini, ola",
                "@gemini-public", "@gemini-private", "@gemini", false
        );
        assertTrue(priv.isPresent());
        assertTrue(priv.get().isPrivate());
        assertEquals("ola", priv.get().prompt());
    }

    @Test
    void ignoresUnknownSuffixesAndRegularChat() {
        assertTrue(TriggerParser.parse(
                "@gemini-other teste",
                "@gemini-public", "@gemini-private", "@gemini", true
        ).isEmpty());

        assertTrue(TriggerParser.parse(
                "alguem sabe onde fica a base?",
                "@gemini-public", "@gemini-private", "@gemini", true
        ).isEmpty());
    }

    @Test
    void returnsEmptyPromptWhenOnlyTriggerIsSent() {
        Optional<TriggerParser.ParsedTrigger> result = TriggerParser.parse(
                "@gemini-public",
                "@gemini-public", "@gemini-private", "@gemini", true
        );
        assertTrue(result.isPresent());
        assertEquals("", result.get().prompt());
    }
}
