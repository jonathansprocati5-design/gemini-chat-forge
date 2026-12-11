package com.jonathan.geminichat.tools;

import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Validates OP commands requested via Gemini function calling against the blocked command list,
 * including namespace prefixes (e.g. {@code minecraft:stop}) and {@code execute ... run ...} chains.
 */
public final class CommandGuard {

    public record ValidationResult(boolean allowed, String normalizedCommand, String reason) {
    }

    private CommandGuard() {
    }

    public static ValidationResult validate(String rawCommand, Collection<? extends String> blockedCommands) {
        if (rawCommand == null || rawCommand.isBlank()) {
            return new ValidationResult(false, "", "Comando vazio.");
        }
        if (rawCommand.contains("\n") || rawCommand.contains("\r")) {
            return new ValidationResult(false, "", "Comandos com multiplas linhas nao sao permitidos.");
        }

        String normalized = rawCommand.trim();
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1).trim();
        }
        if (normalized.isEmpty()) {
            return new ValidationResult(false, "", "Comando vazio.");
        }

        Set<String> blocked = new HashSet<>();
        if (blockedCommands != null) {
            for (String cmd : blockedCommands) {
                if (cmd != null && !cmd.isBlank()) {
                    blocked.add(stripNamespace(cmd.trim().toLowerCase(Locale.ROOT)));
                }
            }
        }

        String[] tokens = normalized.split("\\s+");
        String baseCommand = stripNamespace(tokens[0].toLowerCase(Locale.ROOT));
        if (blocked.contains(baseCommand)) {
            return new ValidationResult(false, normalized, "O comando '" + baseCommand + "' esta bloqueado na configuracao.");
        }

        // Prevent bypassing blocked commands via `execute ... run <blocked>`
        if ("execute".equals(baseCommand)) {
            for (int i = 1; i < tokens.length - 1; i++) {
                if ("run".equalsIgnoreCase(tokens[i])) {
                    String subCmd = stripNamespace(tokens[i + 1].toLowerCase(Locale.ROOT));
                    if (blocked.contains(subCmd)) {
                        return new ValidationResult(false, normalized,
                                "O subcomando '" + subCmd + "' dentro de execute esta bloqueado na configuracao.");
                    }
                }
            }
        }

        return new ValidationResult(true, normalized, "OK");
    }

    private static String stripNamespace(String token) {
        int colon = token.indexOf(':');
        if (colon >= 0 && colon + 1 < token.length()) {
            return token.substring(colon + 1);
        }
        return token;
    }
}
