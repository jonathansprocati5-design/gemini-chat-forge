import fs from 'node:fs';
import path from 'node:path';

/**
 * Official 30 core prebuilt voices supported by Gemini TTS models
 * (plus support for custom Google AI Studio voice IDs like voice_...).
 */
export const PREBUILT_VOICES = [
  // Feminine voices (14)
  { name: 'Kore', gender: 'F', desc: 'Firme e clara (padrao)' },
  { name: 'Aoede', gender: 'F', desc: 'Leve e natural' },
  { name: 'Zephyr', gender: 'F', desc: 'Brilhante e expressiva' },
  { name: 'Leda', gender: 'F', desc: 'Jovem e leve' },
  { name: 'Callirrhoe', gender: 'F', desc: 'Descontraida' },
  { name: 'Despina', gender: 'F', desc: 'Suave' },
  { name: 'Erinome', gender: 'F', desc: 'Clara e direta' },
  { name: 'Sulafat', gender: 'F', desc: 'Calorosa e acolhedora' },
  { name: 'Gacrux', gender: 'F', desc: 'Madura' },
  { name: 'Achernar', gender: 'F', desc: 'Macia e delicada' },
  { name: 'Autonoe', gender: 'F', desc: 'Brilhante' },
  { name: 'Laomedeia', gender: 'F', desc: 'Animada' },
  { name: 'Pulcherrima', gender: 'F', desc: 'Confiante' },
  { name: 'Vindemiatrix', gender: 'F', desc: 'Gentil' },

  // Masculine voices (16)
  { name: 'Puck', gender: 'M', desc: 'Animada e descontraida' },
  { name: 'Charon', gender: 'M', desc: 'Informativa e firme' },
  { name: 'Fenrir', gender: 'M', desc: 'Empolgada e energica' },
  { name: 'Orus', gender: 'M', desc: 'Firme e seria' },
  { name: 'Achird', gender: 'M', desc: 'Amigavel' },
  { name: 'Zubenelgenubi', gender: 'M', desc: 'Casual e relaxada' },
  { name: 'Algieba', gender: 'M', desc: 'Suave' },
  { name: 'Algenib', gender: 'M', desc: 'Grave e rouca' },
  { name: 'Iapetus', gender: 'M', desc: 'Clara' },
  { name: 'Umbriel', gender: 'M', desc: 'Descontraida' },
  { name: 'Enceladus', gender: 'M', desc: 'Sussurrada / dramatica' },
  { name: 'Rasalgethi', gender: 'M', desc: 'Informativa' },
  { name: 'Alnilam', gender: 'M', desc: 'Firme' },
  { name: 'Schedar', gender: 'M', desc: 'Equilibrada' },
  { name: 'Sadachbia', gender: 'M', desc: 'Vivaz' },
  { name: 'Sadaltager', gender: 'M', desc: 'Confiante / sabia' },
];

export const STYLE_PRESETS = [
  { label: 'Neutro (remover estilo)', value: 'neutro' },
  { label: 'Animado e amigavel', value: 'animado e amigavel' },
  { label: 'Serio e dramatico (apocalipse zumbi)', value: 'serio, tenso e dramatico como sobrevivente de apocalipse zumbi' },
  { label: 'Calmo e tranquilo', value: 'calmo, suave e tranquilo' },
  { label: 'Engracado e sarcastico', value: 'divertido, brincalhao e levemente sarcastico' },
  { label: 'Sussurrando com suspense', value: 'sussurrando baixo com tom de suspense' },
  { label: 'Narrador epico de filme', value: 'narrador epico de cinema com voz imponente' },
  { label: 'Rapido e energico (gamer)', value: 'rapido, empolgado e energico como gamer em acao' },
  { label: 'Robo futurista / IA tatica', value: 'tom de inteligencia artificial tatica, preciso e robotico' },
];

const VOICE_ID_REGEX = /^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$/;

/**
 * Normalizes a voice name (matching prebuilt voices case-insensitively,
 * or allowing custom Google AI Studio voice IDs).
 */
export function resolveVoiceName(input) {
  const trimmed = String(input || '').trim();
  if (!trimmed || !VOICE_ID_REGEX.test(trimmed)) {
    return null;
  }
  const found = PREBUILT_VOICES.find((v) => v.name.toLowerCase() === trimmed.toLowerCase());
  return found ? found.name : trimmed;
}

/**
 * Normalizes a tone/style string; returns empty string for "neutro"/"none"/"padrao".
 */
export function normalizeStyle(input) {
  const trimmed = String(input || '').trim();
  if (!trimmed) return '';
  if (/^(?:neutro|padrao|padrão|nenhum|normal|off|none|limpar|reset)$/i.test(trimmed)) {
    return '';
  }
  return trimmed.slice(0, 240);
}

export function getVoiceAutocompleteChoices(focusedValue = '') {
  const q = String(focusedValue || '').trim().toLowerCase();
  const matches = PREBUILT_VOICES.filter(
    (v) => !q || v.name.toLowerCase().includes(q) || v.desc.toLowerCase().includes(q)
  );
  return matches.slice(0, 25).map((v) => ({
    name: `${v.name} (${v.gender === 'F' ? 'Fem' : 'Masc'} — ${v.desc})`.slice(0, 100),
    value: v.name,
  }));
}

export function getStyleAutocompleteChoices(focusedValue = '') {
  const q = String(focusedValue || '').trim().toLowerCase();
  const matches = STYLE_PRESETS.filter(
    (s) => !q || s.label.toLowerCase().includes(q) || s.value.toLowerCase().includes(q)
  );
  const choices = matches.slice(0, 24).map((s) => ({
    name: s.label.slice(0, 100),
    value: s.value.slice(0, 100),
  }));
  // Also allow custom free-text typed by the user
  if (q && !choices.some((c) => c.value.toLowerCase() === q)) {
    choices.unshift({
      name: `Estilo personalizado: "${String(focusedValue).trim().slice(0, 70)}"`,
      value: String(focusedValue).trim().slice(0, 100),
    });
  }
  return choices.slice(0, 25);
}

export function formatVoiceListMessage(currentVoice, currentStyle) {
  const fem = PREBUILT_VOICES.filter((v) => v.gender === 'F')
    .map((v) => `\`${v.name}\` (${v.desc})`)
    .join(', ');
  const masc = PREBUILT_VOICES.filter((v) => v.gender === 'M')
    .map((v) => `\`${v.name}\` (${v.desc})`)
    .join(', ');

  return [
    `🗣️ **Voz atual:** \`${currentVoice}\` | **Estilo/tom:** ${currentStyle ? `\`${currentStyle}\`` : '*padrao (neutro)*'}`,
    '',
    `**Vozes Femininas (14):** ${fem}`,
    '',
    `**Vozes Masculinas (16):** ${masc}`,
    '',
    '💡 Use `/voice set voz:<nome> estilo:<tom>` para trocar na hora (aceita estilos livres, ex.: *"sussurrando com suspense"* ou *"narrador epico"*).',
  ].join('\n');
}

export function loadSavedVoiceSettings(filePath) {
  try {
    if (!filePath || !fs.existsSync(filePath)) {
      return null;
    }
    const parsed = JSON.parse(fs.readFileSync(filePath, 'utf8'));
    if (!parsed || typeof parsed !== 'object') return null;
    return {
      ttsVoice: typeof parsed.ttsVoice === 'string' && parsed.ttsVoice.trim() ? parsed.ttsVoice.trim() : null,
      ttsStyle: typeof parsed.ttsStyle === 'string' ? parsed.ttsStyle.trim() : null,
    };
  } catch {
    return null;
  }
}

export function saveVoiceSettings(filePath, { ttsVoice, ttsStyle }) {
  if (!filePath) return;
  try {
    const dir = path.dirname(filePath);
    if (dir && !fs.existsSync(dir)) {
      fs.mkdirSync(dir, { recursive: true });
    }
    const payload = JSON.stringify({ ttsVoice, ttsStyle: ttsStyle || '' }, null, 2);
    const tmp = `${filePath}.tmp`;
    fs.writeFileSync(tmp, payload, 'utf8');
    fs.renameSync(tmp, filePath);
  } catch (err) {
    console.warn('[VoiceCatalog] Nao foi possivel salvar voice-settings.json:', err.message);
  }
}
