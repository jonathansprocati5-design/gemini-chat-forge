import { ensureWavBuffer } from './audio.js';

export const FALLBACK_TTS_MODEL = 'gemini-2.5-flash-preview-tts';

/**
 * Resolves the fastest valid Gemini thinkingLevel for the given STT model.
 * Uses MINIMAL on flash-lite / 3.6-flash / 3-flash and LOW on 3.8-flash / Gemini 4.
 */
export function resolveSttThinkingLevel(modelName) {
  const m = String(modelName || '').trim().toLowerCase();
  if (!m.startsWith('gemini-3') && !m.startsWith('gemini-4')) {
    return null;
  }
  const supportsMinimal =
    m.includes('flash-lite') || m.startsWith('gemini-3.6-flash') || m.startsWith('gemini-3-flash');
  return supportsMinimal ? 'MINIMAL' : 'LOW';
}

/**
 * Minimal Gemini REST client dedicated to fast audio transcription (STT)
 * and speech synthesis (TTS) with live voice, tone/style control, and sticky automatic fallback.
 */
export class GeminiAudioClient {
  constructor({ apiKey, apiBaseUrl, sttModel, ttsModel, ttsVoice, ttsStyle = '' }) {
    this.apiKey = apiKey;
    this.apiBaseUrl = String(apiBaseUrl || 'https://generativelanguage.googleapis.com/v1beta').replace(/\/+$/, '');
    this.sttModel = sttModel || 'gemini-3.5-flash-lite';
    this.ttsModel = ttsModel || 'gemini-3.8-flash-lite-tts';
    this.activeTtsModel = this.ttsModel;
    this.ttsVoice = ttsVoice || 'Kore';
    this.ttsStyle = String(ttsStyle || '').trim();
  }

  setVoice(voiceName) {
    if (voiceName && String(voiceName).trim()) {
      this.ttsVoice = String(voiceName).trim();
    }
  }

  setStyle(styleText) {
    this.ttsStyle = String(styleText || '').trim();
  }

  getVoiceSettings() {
    return {
      ttsModel: this.activeTtsModel,
      configuredTtsModel: this.ttsModel,
      ttsVoice: this.ttsVoice,
      ttsStyle: this.ttsStyle,
    };
  }

  /**
   * Transcribes a 16kHz mono WAV clip into text using Gemini Flash-Lite with fast thinking.
   *
   * @param {Buffer} wavBuffer
   * @param {{ wakeWordHint?: string[] }} [options]
   * @returns {Promise<string>}
   */
  async transcribeAudio(wavBuffer, options = {}) {
    const endpoint = `${this.apiBaseUrl}/models/${encodeURIComponent(this.sttModel)}:generateContent`;
    const hints = Array.isArray(options.wakeWordHint)
      ? options.wakeWordHint.map((w) => String(w || '').trim()).filter(Boolean).slice(0, 8)
      : [];
    const hintLine =
      hints.length > 0 ? ` Nomes/chamadas comuns na call: ${hints.join(', ')}.` : '';

    const generationConfig = {
      maxOutputTokens: 160,
    };
    const thinkingLevel = resolveSttThinkingLevel(this.sttModel);
    if (thinkingLevel) {
      generationConfig.thinkingConfig = { thinkingLevel };
    }

    const payload = {
      contents: [
        {
          role: 'user',
          parts: [
            {
              text:
                'Transcreva fielmente em portugues (ou no idioma falado) apenas o que o jogador disse neste audio. ' +
                'Nao explique nem responda a pergunta, apenas transcreva.' +
                hintLine +
                ' Se houver apenas ruido, respiracao, teclado ou silencio, responda exatamente: VAZIO',
            },
            {
              inlineData: {
                mimeType: 'audio/wav',
                data: wavBuffer.toString('base64'),
              },
            },
          ],
        },
      ],
      generationConfig,
    };

    const res = await fetch(endpoint, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'x-goog-api-key': this.apiKey,
      },
      body: JSON.stringify(payload),
    });

    if (!res.ok) {
      const errText = await res.text().catch(() => '');
      throw new Error(`Gemini STT HTTP ${res.status}: ${errText.slice(0, 200)}`);
    }

    const data = await res.json();
    const parts = data?.candidates?.[0]?.content?.parts || [];
    const text = parts
      .filter((p) => typeof p?.text === 'string' && !p.thought)
      .map((p) => p.text)
      .join(' ')
      .trim();

    if (!text || /^v\s*a\s*z\s*i\s*o\.?$/i.test(text)) {
      return '';
    }
    return text;
  }

  /**
   * Synthesizes spoken audio (WAV buffer) from text using Gemini TTS.
   * Uses structured {@code part.speechMetadata.style} on Gemini 3.8+ TTS models,
   * and automatically falls back (sticky) to {@code gemini-2.5-flash-preview-tts} if the
   * configured 3.8 TTS model is unavailable or quota-limited on the API key's tier.
   *
   * @param {string} text
   * @param {{ voice?: string, style?: string }} [overrides]
   * @returns {Promise<Buffer>}
   */
  async synthesizeSpeech(text, overrides = {}) {
    const cleanText = String(text || '')
      .replace(/```[\s\S]*?```/g, '')
      .replace(/[*_`#]/g, '')
      .replace(/\s+/g, ' ')
      .trim()
      .slice(0, 1200);

    if (!cleanText) {
      throw new Error('Texto vazio para sintese de voz.');
    }

    const voiceName = overrides.voice ? String(overrides.voice).trim() : this.ttsVoice;
    const style = overrides.style !== undefined ? String(overrides.style || '').trim() : this.ttsStyle;
    const primaryModel = this.activeTtsModel;

    try {
      return await this._callTtsModel(primaryModel, cleanText, voiceName, style);
    } catch (err) {
      const shouldFallback =
        primaryModel !== FALLBACK_TTS_MODEL &&
        /HTTP (?:400|403|404|429)/.test(err.message);
      if (!shouldFallback) {
        throw err;
      }
      console.warn(
        `[Gemini TTS] Modelo '${primaryModel}' falhou (${err.message}). Trocando automaticamente para '${FALLBACK_TTS_MODEL}' para evitar atrasos...`
      );
      const wav = await this._callTtsModel(FALLBACK_TTS_MODEL, cleanText, voiceName, style);
      this.activeTtsModel = FALLBACK_TTS_MODEL;
      return wav;
    }
  }

  async _callTtsModel(modelName, cleanText, voiceName, style) {
    const isLegacy25 = /^gemini-2\.5-/i.test(modelName);
    let textPart;
    if (style && isLegacy25) {
      textPart = { text: `Speak in this style (${style}): ${cleanText}` };
    } else if (style) {
      textPart = {
        text: cleanText,
        speechMetadata: { style },
      };
    } else {
      textPart = { text: cleanText };
    }

    const endpoint = `${this.apiBaseUrl}/models/${encodeURIComponent(modelName)}:generateContent`;
    const payload = {
      contents: [
        {
          role: 'user',
          parts: [textPart],
        },
      ],
      generationConfig: {
        responseModalities: ['AUDIO'],
        speechConfig: {
          voiceConfig: {
            prebuiltVoiceConfig: {
              voiceName,
            },
          },
        },
      },
    };

    const res = await fetch(endpoint, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'x-goog-api-key': this.apiKey,
      },
      body: JSON.stringify(payload),
    });

    if (!res.ok) {
      const errText = await res.text().catch(() => '');
      throw new Error(`Gemini TTS (${modelName}) HTTP ${res.status}: ${errText.slice(0, 200)}`);
    }

    const data = await res.json();
    const parts = data?.candidates?.[0]?.content?.parts || [];
    const audioPart = parts.find((p) => p?.inlineData?.data);
    if (!audioPart) {
      throw new Error(`Gemini TTS (${modelName}) nao retornou dados de audio.`);
    }

    const rawBytes = Buffer.from(audioPart.inlineData.data, 'base64');
    return ensureWavBuffer(rawBytes, audioPart.inlineData.mimeType || '');
  }
}
