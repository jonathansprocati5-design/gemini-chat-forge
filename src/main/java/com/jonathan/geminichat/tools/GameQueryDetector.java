package com.jonathan.geminichat.tools;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Lightweight, zero-overhead (&lt; 0.1ms) local intent detector that decides whether a user's
 * message actually requests live Minecraft server/player/vision/OP data or Discord music control.
 * Prevents heavy server-thread world queries and unnecessary Gemini tool-calling round-trips
 * during ordinary conversation.
 */
public final class GameQueryDetector {

    public record Detection(
            boolean needsGameInfo,
            boolean needsVision,
            boolean needsScreenCapture,
            boolean needsOpAction,
            boolean needsDiscordMusic
    ) {
        public boolean needsAnyTool() {
            return needsGameInfo || needsVision || needsScreenCapture || needsOpAction || needsDiscordMusic;
        }

        public boolean needsMinecraftServerState() {
            return needsGameInfo || needsVision || needsScreenCapture || needsOpAction;
        }
    }

    private static final Pattern GAME_INFO_PATTERN = Pattern.compile(
            "\\b("
                    + "tps|mspt|lag|lagado|servidor|server|online|jogadores|players|quem ta|quem esta|"
                    + "mods?|modpack|instalad[oa]s?|versao|cursed|"
                    + "inventario|mochila|backpack|armadura|equipad[oa]|efeitos?|pocao|pocoes|"
                    + "minha mao|na mao|segurando|estou segurando|to segurando|esse item|este item|esta arma|essa arma|municao|"
                    + "minha vida|meu hp|hp|fome|xp|experiencia|nivel|bioma|dimensao|coordenadas?|coords?|onde eu to|onde estou|onde fica|posicao|"
                    + "que horas|horario|que dia|clima|chovendo|noite|dia no jogo|status do"
                    + ")\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern VISION_PATTERN = Pattern.compile(
            "\\b("
                    + "olha|olhe|olhar|veja|ver|enxerga|enxergar|mira|mirando|apontando|"
                    + "na minha frente|minha frente|ao redor|por perto|perto de mim|atras de mim|"
                    + "que bloco|esse bloco|este bloco|que mob|esse mob|que zumbi|esse zumbi|que bicho|esse bicho|que entidade|"
                    + "o que e isso|que e isso|oq e isso|o que tem aqui|que tem aqui"
                    + ")\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern SCREEN_CAPTURE_PATTERN = Pattern.compile(
            "\\b("
                    + "tela|print|screenshot|captura|capturar|menu|interface|hud|gui|jei|receita|craft|crafting|bancada|construcao|construi|minha casa|base"
                    + ")\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern OP_ACTION_PATTERN = Pattern.compile(
            "\\b("
                    + "comando|executa|executar|rode|rodar|muda o clima|mudar o clima|tira a chuva|tirar a chuva|limpa o clima|coloca chuva|bota chuva|"
                    + "coloca de dia|colocar de dia|muda para dia|mudar para dia|bota de dia|poe de dia|faz amanhecer|amanhecer|"
                    + "coloca de noite|colocar de noite|muda para noite|bota de noite|poe de noite|"
                    + "teleporta|teleportar|teleporte|tp|puxa|puxar|traz|trazer|"
                    + "gamemode|criativo|sobrevivencia|espectador|give|me da|da um|dar um|spawn|invoca|sumona|cura|curar|heal|kill|matar|inspeciona|inspecionar|inventario do|inventario da|onde esta o|onde ta o"
                    + ")\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern DISCORD_MUSIC_PATTERN = Pattern.compile(
            "(?:/(?:play|pause|resume|skip|stop|queue|volume)\\b|\\b("
                    + "play|toca|tocar|toque|coloca uma musica|bota uma musica|poe uma musica|"
                    + "musica|musicas|cancao|playlist|youtube|soundcloud|"
                    + "pausa|pausar|pause|retoma|retomar|resume|continua a musica|continuar a musica|"
                    + "pula|pular|skip|proxima musica|"
                    + "para a musica|parar a musica|parar musica|stop music|"
                    + "fila|queue|volume|tocando agora|qual musica"
                    + ")\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private GameQueryDetector() {
    }

    public static Detection analyze(String rawPrompt, boolean hasUserImageAttachments) {
        if (rawPrompt == null || rawPrompt.isBlank()) {
            return new Detection(false, false, false, false, false);
        }
        String norm = stripAccents(rawPrompt).toLowerCase(Locale.ROOT);

        boolean needsGameInfo = GAME_INFO_PATTERN.matcher(norm).find();
        boolean needsVision = VISION_PATTERN.matcher(norm).find();
        // If the user already sent a Discord screenshot attachment, don't auto-capture their MC screen unless they ask
        boolean needsScreen = !hasUserImageAttachments && SCREEN_CAPTURE_PATTERN.matcher(norm).find();
        boolean needsOp = OP_ACTION_PATTERN.matcher(norm).find();
        boolean needsMusic = DISCORD_MUSIC_PATTERN.matcher(norm).find();

        // Explicit screen requests also benefit from raycast vision context
        if (needsScreen) {
            needsVision = true;
        }

        return new Detection(needsGameInfo, needsVision, needsScreen, needsOp, needsMusic);
    }

    static String stripAccents(String input) {
        String normalized = Normalizer.normalize(input, Normalizer.Form.NFD);
        return normalized.replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
    }
}
