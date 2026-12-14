package com.jonathan.geminichat.tools;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GameQueryDetectorTest {

    @Test
    void casualConversationDoesNotTriggerAnyGameTool() {
        String[] casualPrompts = {
                "Oi Gemini, tudo bem?",
                "Voce consegue me responder?",
                "Me conta uma piada curta",
                "Qual a capital da Franca?",
                "O que voce acha de filmes de terror?",
                "Acho que funcionou, ele so demora um pouco",
                "Fala ai meu consagrado"
        };

        for (String prompt : casualPrompts) {
            GameQueryDetector.Detection det = GameQueryDetector.analyze(prompt, false);
            assertFalse(det.needsAnyTool(), "Prompt casual nao deveria acionar ferramentas: " + prompt);
            assertFalse(det.needsGameInfo());
            assertFalse(det.needsVision());
            assertFalse(det.needsScreenCapture());
            assertFalse(det.needsOpAction());
        }
    }

    @Test
    void gameStatusAndInventoryPromptsTriggerGameInfoOnly() {
        GameQueryDetector.Detection tps = GameQueryDetector.analyze("Como esta o TPS do servidor agora?", false);
        assertTrue(tps.needsGameInfo());
        assertFalse(tps.needsVision());
        assertFalse(tps.needsScreenCapture());
        assertFalse(tps.needsOpAction());

        GameQueryDetector.Detection inv = GameQueryDetector.analyze("Qual minha vida e o que tem no meu inventário?", false);
        assertTrue(inv.needsGameInfo());
        assertFalse(inv.needsScreenCapture());

        GameQueryDetector.Detection players = GameQueryDetector.analyze("Quem está online no server?", false);
        assertTrue(players.needsGameInfo());
    }

    @Test
    void visionAndScreenPromptsTriggerCorrectFlags() {
        GameQueryDetector.Detection raycast = GameQueryDetector.analyze("Olha o que tem na minha frente, que bloco e esse?", false);
        assertTrue(raycast.needsVision());
        assertFalse(raycast.needsScreenCapture());

        GameQueryDetector.Detection screen = GameQueryDetector.analyze("Tira um print da minha tela e ve essa receita no JEI", false);
        assertTrue(screen.needsScreenCapture());
        assertTrue(screen.needsVision());
    }

    @Test
    void discordImageAttachmentSuppressesAutoMinecraftScreenCapture() {
        GameQueryDetector.Detection det = GameQueryDetector.analyze("Analisa esse print da minha tela", true);
        assertFalse(det.needsScreenCapture(), "Ja ha imagem anexada do Discord, nao precisa capturar tela do Minecraft");
    }

    @Test
    void opCommandPromptsTriggerOpActionFlag() {
        GameQueryDetector.Detection weather = GameQueryDetector.analyze("Tira a chuva e coloca de dia por favor", false);
        assertTrue(weather.needsOpAction());

        GameQueryDetector.Detection tp = GameQueryDetector.analyze("Me teleporta pro spawn", false);
        assertTrue(tp.needsOpAction());
    }

    @Test
    void discordMusicPromptsTriggerMusicWithoutMinecraftServerState() {
        GameQueryDetector.Detection slashPlay = GameQueryDetector.analyze("/play Linkin Park In The End", false);
        assertTrue(slashPlay.needsDiscordMusic());
        assertTrue(slashPlay.needsAnyTool());
        assertFalse(slashPlay.needsMinecraftServerState());

        GameQueryDetector.Detection voicePlay = GameQueryDetector.analyze("Toca uma musica de rock por favor", false);
        assertTrue(voicePlay.needsDiscordMusic());

        GameQueryDetector.Detection skip = GameQueryDetector.analyze("Pula essa musica e coloca volume 40", false);
        assertTrue(skip.needsDiscordMusic());
    }
}
