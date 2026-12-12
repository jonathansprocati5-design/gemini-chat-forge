/**
 * Accent-insensitive wake-word, Push-to-Talk & Discord chat trigger parser.
 */

export function stripAccents(text) {
  return String(text || '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '');
}

/**
 * Parses a spoken voice transcript.
 *
 * @param {string} rawTranscript
 * @param {string[]} wakeWords
 * @param {'ptt'|'wakeword'|'always'} voiceMode
 * @returns {{ triggered: boolean, prompt: string, visibility: 'PUBLIC'|'PRIVATE' }}
 */
export function parseVoiceTranscript(rawTranscript, wakeWords = ['gemini'], voiceMode = 'wakeword') {
  const cleaned = String(rawTranscript || '').trim();
  if (!cleaned || /^v\s*a\s*z\s*i\s*o\.?$/i.test(stripAccents(cleaned))) {
    return { triggered: false, prompt: '', visibility: 'PUBLIC' };
  }

  const normalized = stripAccents(cleaned).toLowerCase();
  let remainder = cleaned;

  if (voiceMode === 'wakeword') {
    let matchedIndex = -1;
    let matchedLength = 0;

    for (const rawWord of wakeWords) {
      const word = stripAccents(rawWord).toLowerCase().trim();
      if (!word) continue;
      const escaped = word.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
      const regex = new RegExp(`(?:^|[\\s,.;:!?¡¿"'(])${escaped}(?=$|[\\s,.;:!?)'"-])`, 'i');
      const match = regex.exec(normalized);
      if (match) {
        const wordStart = match.index + (match[0].length - word.length);
        if (matchedIndex === -1 || wordStart < matchedIndex) {
          matchedIndex = wordStart;
          matchedLength = word.length;
        }
      }
    }

    if (matchedIndex === -1) {
      return { triggered: false, prompt: '', visibility: 'PUBLIC' };
    }

    // Keep text after the wake word (or full sentence if wake word appeared at the very end)
    const afterWake = cleaned.slice(matchedIndex + matchedLength).replace(/^[\s,.:;!?-]+/, '').trim();
    const beforeWake = cleaned.slice(0, matchedIndex).replace(/[\s,.:;!?-]+$/, '').trim();
    remainder = afterWake || beforeWake;
  } else if (voiceMode === 'ptt') {
    // In Push-to-Talk mode, any speech triggers; if the user still starts with a wakeword ("Gemini, ..."), strip it cleanly
    for (const rawWord of wakeWords) {
      const word = stripAccents(rawWord).toLowerCase().trim();
      if (!word) continue;
      const escaped = word.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
      const leadingRegex = new RegExp(`^(?:ei\\s+|oi\\s+|ola\\s+)?${escaped}[\\s,.:;!?-]+(.+)$`, 'i');
      const match = leadingRegex.exec(normalized);
      if (match && match[1].trim()) {
        const prefixLen = cleaned.length - match[1].length;
        remainder = cleaned.slice(prefixLen).trim();
        break;
      }
    }
  }

  let visibility = 'PUBLIC';
  const normRem = stripAccents(remainder).toLowerCase();
  const privateMatch = /^(?:no\s+)?privado[\s,.:;-]+(.*)$/i.exec(normRem);
  const publicMatch = /^(?:no\s+)?publico[\s,.:;-]+(.*)$/i.exec(normRem);

  if (privateMatch) {
    visibility = 'PRIVATE';
    const prefixLen = remainder.length - privateMatch[1].length;
    remainder = remainder.slice(prefixLen).trim();
  } else if (publicMatch) {
    visibility = 'PUBLIC';
    const prefixLen = remainder.length - publicMatch[1].length;
    remainder = remainder.slice(prefixLen).trim();
  }

  if (!remainder) {
    return { triggered: false, prompt: '', visibility };
  }

  return { triggered: true, prompt: remainder, visibility };
}

/**
 * Parses a Discord text chat message for @gemini-public, @gemini-private, @gemini,
 * bot mention, or auto-channel participation.
 *
 * @param {string} rawContent
 * @param {string} botUserId
 * @param {boolean} isAutoChannel
 * @param {boolean} isReplyToBot
 * @returns {{ triggered: boolean, prompt: string, visibility: 'PUBLIC'|'PRIVATE' }}
 */
export function parseDiscordTextTrigger(rawContent, botUserId, isAutoChannel = false, isReplyToBot = false) {
  const trimmed = String(rawContent || '').trim();
  const lower = trimmed.toLowerCase();

  const rules = [
    { prefix: '@gemini-private', visibility: 'PRIVATE' },
    { prefix: '@gemini-public', visibility: 'PUBLIC' },
    { prefix: '@gemini', visibility: 'PUBLIC' },
  ];

  for (const rule of rules) {
    if (lower.startsWith(rule.prefix)) {
      const next = trimmed[rule.prefix.length];
      if (next === undefined || /[\s:,]/.test(next)) {
        const prompt = trimmed.slice(rule.prefix.length).replace(/^[\s:,]+/, '').trim();
        return { triggered: true, prompt, visibility: rule.visibility };
      }
    }
  }

  if (botUserId) {
    const mentionRegex = new RegExp(`<@!?${botUserId}>`, 'g');
    if (mentionRegex.test(trimmed)) {
      const prompt = trimmed.replace(mentionRegex, '').trim();
      return { triggered: true, prompt, visibility: 'PUBLIC' };
    }
  }

  if (isAutoChannel || isReplyToBot) {
    return { triggered: true, prompt: trimmed, visibility: 'PUBLIC' };
  }

  return { triggered: false, prompt: '', visibility: 'PUBLIC' };
}
