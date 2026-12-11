import { stripAccents } from './wakeword.js';

/**
 * Parses spoken voice prompts (after wake-word removal) for direct music controls.
 *
 * Examples:
 * - "toca linkin park in the end" -> { action: 'play', query: 'linkin park in the end' }
 * - "coloca uma musica de zumbi" -> { action: 'play', query: 'musica de zumbi' }
 * - "pausa a musica" -> { action: 'pause' }
 * - "continua a musica" -> { action: 'resume' }
 * - "pula a musica" -> { action: 'skip' }
 * - "para a musica" -> { action: 'stop' }
 * - "volume 50" / "aumenta o volume para 80%" -> { action: 'volume', volume: 50 }
 * - "qual musica esta tocando?" -> { action: 'nowplaying' }
 *
 * @param {string} rawPrompt
 * @returns {{ action: string, query?: string, volume?: number } | null}
 */
export function parseMusicVoiceCommand(rawPrompt) {
  const original = String(rawPrompt || '').trim();
  if (!original) return null;

  const norm = stripAccents(original)
    .toLowerCase()
    .replace(/[?!.]+$/g, '')
    .trim();

  // Pause
  if (
    /^(?:pausa|pausar|pause)(?:\s+(?:a\s+)?(?:musica|som|cancao|faixa))?$/.test(norm)
  ) {
    return { action: 'pause' };
  }

  // Resume
  if (
    /^(?:continua|continuar|retoma|retomar|despausa|despausar|resume|volta\s+a\s+tocar)(?:\s+(?:a\s+)?(?:musica|som|cancao|faixa))?$/.test(
      norm
    )
  ) {
    return { action: 'resume' };
  }

  // Skip
  if (
    /^(?:pula|pular|proxima|proximo|skip|avanca|avancar)(?:\s+(?:a\s+|essa\s+|esta\s+)?(?:musica|faixa|som|cancao))?$/.test(
      norm
    )
  ) {
    return { action: 'skip' };
  }

  // Stop
  if (
    /^(?:para|parar|stop|desliga|desligar|encerra|encerrar|limpa\s+a\s+fila)(?:\s+(?:a\s+|de\s+tocar\s+a\s+|de\s+tocar\s+)?(?:musica|som|fila|cancao))?$/.test(
      norm
    )
  ) {
    return { action: 'stop' };
  }

  // Now playing / Queue
  if (
    /^(?:qual\s+(?:e\s+)?(?:a\s+)?musica(?:\s+(?:que\s+)?esta\s+tocando)?|o\s+que\s+esta\s+tocando|fila\s+de\s+musicas|mostrar?\s+fila)$/.test(
      norm
    )
  ) {
    return { action: 'nowplaying' };
  }

  // Volume
  const volMatch =
    /^(?:(?:coloca|coloque|muda|mude|ajusta|ajuste|deixa|deixe|aumenta|aumente|abaixa|abaixe|diminui|diminua)\s+)?(?:o\s+)?volume(?:\s+(?:para|pra|em|no|a))?\s+(\d{1,3})\s*%?$/.exec(
      norm
    );
  if (volMatch) {
    const level = Math.max(0, Math.min(150, Number.parseInt(volMatch[1], 10)));
    return { action: 'volume', volume: level };
  }

  // Play: preserve original casing/accents of the query for accurate YouTube/SoundCloud search
  const playRegex =
    /^(?:toca|tocar|toque|coloca|colocar|coloque|poe|por|bota|botar|reproduz|reproduzir|play)\s+(?:(?:a\s+musica|uma\s+musica|musica|o\s+som|a\s+faixa|pra\s+tocar|para\s+tocar)\s+)?(.+)$/i;

  const playMatch = playRegex.exec(norm);
  if (playMatch) {
    const matchedQueryNorm = playMatch[1].trim();
    // Avoid hijacking non-music sentences like "coloca de dia" or "bota chuva"
    if (/^(?:de\s+dia|de\s+noite|dia|noite|chuva|sol|limpo|tempestade|criativo|sobrevivencia)$/.test(matchedQueryNorm)) {
      return null;
    }

    // Slice the equivalent suffix from the original string to preserve accents & URLs
    const strippedOriginal = original.replace(/[?!.]+$/g, '').trim();
    const prefixLen = norm.length - matchedQueryNorm.length;
    const rawQuery = strippedOriginal.slice(Math.max(0, prefixLen)).trim();
    const cleanedQuery = rawQuery.replace(/^(?:pra\s+tocar|para\s+tocar)\s+/i, '').trim();

    if (cleanedQuery.length >= 2) {
      return { action: 'play', query: cleanedQuery };
    }
  }

  return null;
}
