import { ensureWavBuffer } from './audio.js';

/**
 * Minimal Gemini REST client dedicated to audio transcription (STT)
 * and speech synthesis (TTS) with live voice & tone/style control.
 */
export class GeminiAudioClient {
  constructor({ apiKey, apiBaseUrl, sttModel, ttsModel, ttsVoice, ttsStyle = '' }) {
    this.apiKey = apiKey;
    this.apiBaseUrl = String(apiBaseUrl || 'https://generativelanguage.googleapis.com/v1beta').replace(/\/+$/, '');
    this.sttModel = sttModel || 'gemini-3.5-flash-lite';
    this.ttsModel = ttsModel || 'gemini-3.8-flash-lite-tts';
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
      ttsModel: this.ttsModel,
      ttsVoice: this.ttsVoice,
      ttsStyle: this.ttsStyle,
    };
  }

  /**
   * Transcribes a 16kHz mono WAV clip into text using Gemini Flash-Lite.
   *
   * @param {Buffer} wavBuffer
   * @returns {Promise<string>}
   */
  async transcribeAudio(wavBuffer) {
    const endpoint = `${this.apiBaseUrl}/models/${encodeURIComponent(this.sttModel)}:generateContent`;
    const payload = {
      contents: [
        {
          role: 'user',
          parts: [
            {
              text:
                'Transcreva fielmente em portugues (ou no idioma falado) apenas o que o jogador disse neste audio. ' +
                'Nao explique nem responda a pergunta, apenas transcreva. ' +
                'Se houver apenas ruido, respiracao, teclado ou silencio, responda exatamente: VAZIO',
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
      generationConfig: {
        maxOutputTokens: 200,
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
      throw new Error(`Gemini STT HTTP ${res.status}: ${errText.slice(0, 200)}`);
    }

    const data = await res.json();
    const parts = data?.candidates?.[0]?.content?.parts || [];
    const text = parts
      .filter((p) => typeof p?.text === 'string' && !p.thought)
      .map((p) => p.text)
      .join(' ')
      .trim();

    if (!text || /^vazio\.?$/i.test(text)) {
      return '';
    }
    return text;
  }

  /**
   * Synthesizes spoken audio (WAV buffer) from text using Gemini TTS.
   * Uses structured {@code part.speechMetadata.style} on Gemini 3.8+ TTS models
   * (so style instructions are never spoken aloud), with inline prefix fallback for legacy 2.5 TTS.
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
    const isLegacy25 = /^gemini-2\.5-/i.test(this.ttsModel);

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

    const endpoint = `${this.apiBaseUrl}/models/${encodeURIComponent(this.ttsModel)}:generateContent`;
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
      throw new Error(`Gemini TTS HTTP ${res.status}: ${errText.slice(0, 200)}`);
    }

    const data = await res.json();
    const parts = data?.candidates?.[0]?.content?.parts || [];
    const audioPart = parts.find((p) => p?.inlineData?.data);
    if (!audioPart) {
      throw new Error('Gemini TTS nao retornou dados de audio.');
    }

    const rawBytes = Buffer.from(audioPart.inlineData.data, 'base64');
    return ensureWavBuffer(rawBytes, audioPart.inlineData.mimeType || '');
  }
}
