package com.jonathan.geminichat.chat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Parses in-game chat messages for Gemini trigger prefixes such as
 * {@code @gemini-public}, {@code @gemini-private}, and {@code @gemini}.
 */
public final class TriggerParser {

    public enum Visibility {
        PUBLIC,
        PRIVATE
    }

    public record ParsedTrigger(Visibility visibility, String prompt, String matchedTrigger) {
        public boolean isPublic() {
            return visibility == Visibility.PUBLIC;
        }

        public boolean isPrivate() {
            return visibility == Visibility.PRIVATE;
        }
    }

    private record TriggerRule(String prefix, Visibility visibility) {
    }

    private TriggerParser() {
    }

    public static Optional<ParsedTrigger> parse(
            String rawMessage,
            String publicTrigger,
            String privateTrigger,
            String defaultTrigger,
            boolean defaultReplyPublic
    ) {
        if (rawMessage == null || rawMessage.isBlank()) {
            return Optional.empty();
        }

        String trimmed = rawMessage.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);

        List<TriggerRule> rules = new ArrayList<>(3);
        if (publicTrigger != null && !publicTrigger.isBlank()) {
            rules.add(new TriggerRule(publicTrigger.trim(), Visibility.PUBLIC));
        }
        if (privateTrigger != null && !privateTrigger.isBlank()) {
            rules.add(new TriggerRule(privateTrigger.trim(), Visibility.PRIVATE));
        }
        if (defaultTrigger != null && !defaultTrigger.isBlank()) {
            rules.add(new TriggerRule(
                    defaultTrigger.trim(),
                    defaultReplyPublic ? Visibility.PUBLIC : Visibility.PRIVATE
            ));
        }

        // Match longer prefixes first so @gemini-public / @gemini-private win over @gemini.
        rules.sort(Comparator.comparingInt((TriggerRule r) -> r.prefix().length()).reversed());

        for (TriggerRule rule : rules) {
            String lowerPrefix = rule.prefix().toLowerCase(Locale.ROOT);
            if (!lower.startsWith(lowerPrefix)) {
                continue;
            }

            int prefixLen = rule.prefix().length();
            if (trimmed.length() == prefixLen) {
                return Optional.of(new ParsedTrigger(rule.visibility(), "", rule.prefix()));
            }

            char nextChar = trimmed.charAt(prefixLen);
            if (Character.isWhitespace(nextChar) || nextChar == ':' || nextChar == ',') {
                String remainder = trimmed.substring(prefixLen);
                if (!remainder.isEmpty() && (remainder.charAt(0) == ':' || remainder.charAt(0) == ',')) {
                    remainder = remainder.substring(1);
                }
                return Optional.of(new ParsedTrigger(rule.visibility(), remainder.trim(), rule.prefix()));
            }
        }

        return Optional.empty();
    }
}
