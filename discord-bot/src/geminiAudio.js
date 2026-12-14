import { ensureWavBuffer, parseSampleRateFromMime, stripWavHeaderIfPresent } from './audio.js';

export const FALLBACK_TTS_MODEL = 'gemini-2.5-flash-preview-tts';
const TTS_FALLBACK_ORDER = [
  'gemini-3.8-flash-lite-tts',
  'gemini-3.8-flash-tts',
  FALLBACK_TTS_MODEL,
];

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

function sanitizeTextForTts(text) {
  return String(text || '')
    .replace(/```[\s\S]*?```/g, '')
    .replace(/[*_`#]/g, '')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, 1200);
}

/**
 * Minimal Gemini REST client dedicated to fast audio transcription (STT)
 * and low-latency SSE streaming speech synthesis (TTS) with live voice/style control
 * and sticky automatic fallback.
 */
export class GeminiAudioClient {
  constructor({ apiKey, apiBaseUrl, sttModel, ttsModel, ttsVoice, ttsStyle = '', ttsStreaming = true }) {
    this.apiKey = apiKey;
    this.apiBaseUrl = String(apiBaseUrl || 'https://generativelanguage.googleapis.com/v1beta').replace(/\/+$/, '');
    this.sttModel = sttModel || 'gemini-3.5-flash-lite';
    this.ttsModel = ttsModel || 'gemini-3.8-flash-lite-tts';
    this.activeTtsModel = this.ttsModel;
    this.ttsVoice = ttsVoice || 'Kore';
    this.ttsStyle = String(ttsStyle || '').trim();
    this.ttsStreaming = ttsStreaming !== false;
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
      ttsStreaming: this.ttsStreaming,
    };
  }

  _candidateTtsModels() {
    const ordered = [this.activeTtsModel];
    for (const fallback of TTS_FALLBACK_ORDER) {
      if (!ordered.includes(fallback)) {
        ordered.push(fallback);
      }
    }
    return ordered;
  }

  _buildTtsPayload(modelName, cleanText, voiceName, style) {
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

    return {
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
   * Streams raw PCM audio chunks in real time via Gemini's {@code :streamGenerateContent?alt=sse}
   * endpoint so Discord voice playback begins as soon as the very first audio chunk arrives
   * (~0.5–1.5s TTFA instead of waiting 5–10s for a full unary WAV).
   * Automatically falls back to alternative models or unary synthesis if streaming is unavailable.
   *
   * @param {string} text
   * @param {{ voice?: string, style?: string, signal?: AbortSignal, onPcmChunk: (pcm: Buffer, sampleRate: number, channels: number) => void }} options
   * @returns {Promise<{ model: string, streamed: boolean, firstChunkMs: number, totalMs: number, totalPcmBytes: number }>}
   */
  async streamSpeech(text, options = {}) {
    const cleanText = sanitizeTextForTts(text);
    if (!cleanText) {
      throw new Error('Texto vazio para sintese de voz.');
    }

    const voiceName = options.voice ? String(options.voice).trim() : this.ttsVoice;
    const style = options.style !== undefined ? String(options.style || '').trim() : this.ttsStyle;
    const signal = options.signal;
    const onPcmChunk = options.onPcmChunk;

    if (!this.ttsStreaming) {
      return await this._unaryIntoCallback(cleanText, voiceName, style, onPcmChunk);
    }

    const candidates = this._candidateTtsModels();
    let lastError = null;

    for (let i = 0; i < candidates.length; i++) {
      const modelName = candidates[i];
      try {
        const result = await this._callStreamTtsModel(modelName, cleanText, voiceName, style, signal, onPcmChunk);
        if (modelName !== this.activeTtsModel) {
          this.activeTtsModel = modelName;
        }
        return result;
      } catch (err) {
        if (err?.name === 'AbortError' || signal?.aborted) {
          throw err;
        }
        lastError = err;
        // If we already streamed audio bytes to the caller, don't retry and duplicate audio
        if (err?.emittedAudio) {
          throw err;
        }
        const retryable = /HTTP (?:400|403|404|429|500|503)|nao retornou dados de audio/i.test(err.message);
        if (!retryable) {
          throw err;
        }
        if (i + 1 < candidates.length) {
          console.warn(
            `[Gemini TTS] Streaming em '${modelName}' falhou (${err.message}). Tentando '${candidates[i + 1]}'...`
          );
        }
      }
    }

    // Final safety net: unary synthesizeSpeech (covers endpoints/proxies without SSE support)
    console.warn(`[Gemini TTS] Streaming indisponivel (${lastError?.message}). Usando modo padrao...`);
    return await this._unaryIntoCallback(cleanText, voiceName, style, onPcmChunk);
  }

  async _unaryIntoCallback(cleanText, voiceName, style, onPcmChunk) {
    const t0 = Date.now();
    const wav = await this.synthesizeSpeech(cleanText, { voice: voiceName, style });
    const parsed = stripWavHeaderIfPresent(wav, 24000, 1);
    const elapsed = Date.now() - t0;
    if (parsed.pcmData.length > 0 && typeof onPcmChunk === 'function') {
      onPcmChunk(parsed.pcmData, parsed.sampleRate, parsed.channels);
    }
    return {
      model: this.activeTtsModel,
      streamed: false,
      firstChunkMs: elapsed,
      totalMs: elapsed,
      totalPcmBytes: parsed.pcmData.length,
    };
  }

  async _callStreamTtsModel(modelName, cleanText, voiceName, style, signal, onPcmChunk) {
    const t0 = Date.now();
    const endpoint = `${this.apiBaseUrl}/models/${encodeURIComponent(modelName)}:streamGenerateContent?alt=sse`;
    const payload = this._buildTtsPayload(modelName, cleanText, voiceName, style);

    const res = await fetch(endpoint, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Accept: 'text/event-stream',
        'x-goog-api-key': this.apiKey,
      },
      body: JSON.stringify(payload),
      signal,
    });

    if (!res.ok) {
      const errText = await res.text().catch(() => '');
      throw new Error(`Gemini TTS stream (${modelName}) HTTP ${res.status}: ${errText.slice(0, 200)}`);
    }

    if (!res.body || typeof res.body.getReader !== 'function') {
      throw new Error(`Gemini TTS stream (${modelName}) sem ReadableStream na resposta.`);
    }

    const reader = res.body.getReader();
    const decoder = new TextDecoder('utf-8');
    let lineBuffer = '';
    let firstChunkMs = -1;
    let totalPcmBytes = 0;
    let streamSampleRate = 24000;
    let streamChannels = 1;
    let firstAudioChunk = true;

    const handleJsonEvent = (jsonStr) => {
      if (!jsonStr || jsonStr === '[DONE]') return;
      let parsed;
      try {
        parsed = JSON.parse(jsonStr);
      } catch {
        return;
      }

      const candidates = parsed?.candidates || [];
      for (const cand of candidates) {
        const parts = cand?.content?.parts || [];
        for (const part of parts) {
          const inline = part?.inlineData;
          if (!inline?.data) continue;
          const rawBytes = Buffer.from(inline.data, 'base64');
          if (rawBytes.length === 0) continue;

          let pcmChunk = rawBytes;
          if (firstAudioChunk) {
            firstAudioChunk = false;
            const mimeRate = parseSampleRateFromMime(inline.mimeType, 24000);
            const stripped = stripWavHeaderIfPresent(rawBytes, mimeRate, 1);
            pcmChunk = stripped.pcmData;
            streamSampleRate = stripped.sampleRate;
            streamChannels = stripped.channels;
          }

          if (pcmChunk.length > 0) {
            if (firstChunkMs === -1) {
              firstChunkMs = Date.now() - t0;
            }
            totalPcmBytes += pcmChunk.length;
            if (typeof onPcmChunk === 'function') {
              onPcmChunk(pcmChunk, streamSampleRate, streamChannels);
            }
          }
        }
      }
    };

    try {
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        lineBuffer += decoder.decode(value, { stream: true });

        let newlineIdx;
        while ((newlineIdx = lineBuffer.indexOf('\n')) !== -1) {
          const line = lineBuffer.slice(0, newlineIdx).trim();
          lineBuffer = lineBuffer.slice(newlineIdx + 1);
          if (line.startsWith('data:')) {
            handleJsonEvent(line.slice(5).trim());
          }
        }
      }
      const trailing = (lineBuffer + decoder.decode()).trim();
      if (trailing.startsWith('data:')) {
        handleJsonEvent(trailing.slice(5).trim());
      }
    } catch (err) {
      if (totalPcmBytes > 0) {
        err.emittedAudio = true;
      }
      throw err;
    } finally {
      try {
        reader.releaseLock();
      } catch {
        // ignore
      }
    }

    if (totalPcmBytes === 0) {
      throw new Error(`Gemini TTS stream (${modelName}) nao retornou dados de audio.`);
    }

    return {
      model: modelName,
      streamed: true,
      firstChunkMs: firstChunkMs === -1 ? Date.now() - t0 : firstChunkMs,
      totalMs: Date.now() - t0,
      totalPcmBytes,
    };
  }

  /**
   * Unary speech synthesis returning a full WAV buffer (kept as fallback and for tests).
   *
   * @param {string} text
   * @param {{ voice?: string, style?: string }} [overrides]
   * @returns {Promise<Buffer>}
   */
  async synthesizeSpeech(text, overrides = {}) {
    const cleanText = sanitizeTextForTts(text);
    if (!cleanText) {
      throw new Error('Texto vazio para sintese de voz.');
    }

    const voiceName = overrides.voice ? String(overrides.voice).trim() : this.ttsVoice;
    const style = overrides.style !== undefined ? String(overrides.style || '').trim() : this.ttsStyle;
    const candidates = this._candidateTtsModels();
    let lastError = null;

    for (let i = 0; i < candidates.length; i++) {
      const modelName = candidates[i];
      try {
        const wav = await this._callTtsModel(modelName, cleanText, voiceName, style);
        if (modelName !== this.activeTtsModel) {
          this.activeTtsModel = modelName;
        }
        return wav;
      } catch (err) {
        lastError = err;
        const shouldFallback = /HTTP (?:400|403|404|429)/.test(err.message);
        if (!shouldFallback || i + 1 >= candidates.length) {
          throw err;
        }
        console.warn(
          `[Gemini TTS] Modelo '${modelName}' falhou (${err.message}). Trocando automaticamente para '${candidates[i + 1]}'...`
        );
      }
    }

    throw lastError;
  }

  async _callTtsModel(modelName, cleanText, voiceName, style) {
    const endpoint = `${this.apiBaseUrl}/models/${encodeURIComponent(modelName)}:generateContent`;
    const payload = this._buildTtsPayload(modelName, cleanText, voiceName, style);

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
