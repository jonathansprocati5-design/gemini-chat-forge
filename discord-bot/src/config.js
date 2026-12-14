import 'dotenv/config';

function parseBool(value, defaultValue) {
  if (value === undefined || value === null || value === '') return defaultValue;
  return ['1', 'true', 'yes', 'on', 'sim'].includes(String(value).trim().toLowerCase());
}

function parseIntSafe(value, defaultValue) {
  const n = Number.parseInt(String(value ?? ''), 10);
  return Number.isFinite(n) ? n : defaultValue;
}

export function loadConfig(env = process.env) {
  const wakeWords = String(env.WAKE_WORDS || 'gemini,gemino,gemine,jemini,geminis')
    .split(',')
    .map((w) => w.trim().toLowerCase())
    .filter(Boolean);

  const voiceModeRaw = String(env.VOICE_MODE || 'ptt').trim().toLowerCase();
  const voiceMode = ['ptt', 'wakeword', 'always'].includes(voiceModeRaw) ? voiceModeRaw : 'ptt';

  return {
    discordToken: String(env.DISCORD_TOKEN || '').trim(),
    discordGuildId: String(env.DISCORD_GUILD_ID || '').trim(),
    geminiApiKey: String(env.GEMINI_API_KEY || '').trim(),
    geminiApiBaseUrl: String(env.GEMINI_API_BASE_URL || 'https://generativelanguage.googleapis.com/v1beta')
      .trim()
      .replace(/\/+$/, ''),
    bridgeUrl: String(env.BRIDGE_URL || 'http://127.0.0.1:25585')
      .trim()
      .replace(/\/+$/, ''),
    bridgeToken: String(env.BRIDGE_TOKEN || '').trim(),
    voiceMode,
    wakeWords: wakeWords.length > 0 ? wakeWords : ['gemini', 'gemino'],
    voiceSilenceMs: Math.max(350, parseIntSafe(env.VOICE_SILENCE_MS, 650)),
    voiceMinSpeechMs: Math.max(200, parseIntSafe(env.VOICE_MIN_SPEECH_MS, 350)),
    voiceMaxSpeechMs: Math.max(3000, parseIntSafe(env.VOICE_MAX_SPEECH_MS, 20000)),
    voiceMinRms: Math.max(0, parseIntSafe(env.VOICE_MIN_RMS, 80)),
    voicePttTimeoutMs: Math.max(5000, parseIntSafe(env.VOICE_PTT_TIMEOUT_MS, 15000)),
    voiceDebugDrops: parseBool(env.VOICE_DEBUG_DROPS, false),
    ttsEnabled: parseBool(env.TTS_ENABLED, true),
    ttsStreaming: parseBool(env.TTS_STREAMING, true),
    ttsModel: String(env.TTS_MODEL || 'gemini-3.8-flash-lite-tts').trim(),
    ttsVoice: String(env.TTS_VOICE || 'Kore').trim(),
    ttsStyle: String(env.TTS_STYLE || '').trim(),
    voiceSettingsFile: String(env.VOICE_SETTINGS_FILE || 'voice-settings.json').trim(),
    sttModel: String(env.STT_MODEL || 'gemini-3.5-flash-lite').trim(),
    hotkeyPort: Math.max(0, Math.min(65535, parseIntSafe(env.HOTKEY_PORT, 25586))),
    hotkeyDiscordUserId: String(env.HOTKEY_DISCORD_USER_ID || '').trim(),
    hotkeyKey: String(env.HOTKEY_KEY || 'F8').trim(),
    ytdlpPath: String(env.YTDLP_PATH || 'yt-dlp').trim(),
    ffmpegPath: String(env.FFMPEG_PATH || 'ffmpeg').trim(),
    musicDefaultVolume: Math.max(0, Math.min(150, parseIntSafe(env.MUSIC_DEFAULT_VOLUME, 50))),
    musicVoiceCommands: parseBool(env.MUSIC_VOICE_COMMANDS, true),
    autoChatChannelId: String(env.AUTO_CHAT_CHANNEL_ID || '').trim(),
  };
}

export function validateConfig(cfg) {
  const missing = [];
  if (!cfg.discordToken) missing.push('DISCORD_TOKEN');
  if (!cfg.geminiApiKey) missing.push('GEMINI_API_KEY');
  if (!cfg.bridgeToken) missing.push('BRIDGE_TOKEN');
  return missing;
}
