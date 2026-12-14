import http from 'node:http';

/**
 * Tiny loopback-only (127.0.0.1) HTTP server enabling the bundled Windows global
 * keyboard shortcut script (atalho-teclado.bat / .ps1) to arm Gemini Push-to-Talk
 * from ANY game or app without Alt-Tabbing to Discord.
 */
export function startLocalHotkeyServer({ port = 25586, voiceManager, config }) {
  if (!port || port <= 0) {
    return null;
  }

  const server = http.createServer((req, res) => {
    const send = (status, obj) => {
      res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' });
      res.end(JSON.stringify(obj));
    };

    if (req.method === 'GET' && req.url === '/health') {
      const session = voiceManager.getAnyActiveSession();
      send(200, { ok: true, inVoice: Boolean(session), channel: session?.voiceChannel?.name || null });
      return;
    }

    if (req.method !== 'POST' || (req.url !== '/ptt' && req.url !== '/stop-tts')) {
      send(404, { ok: false, message: 'Rota nao encontrada.' });
      return;
    }

    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      let body = {};
      try {
        const raw = Buffer.concat(chunks).toString('utf8').trim();
        if (raw) body = JSON.parse(raw);
      } catch {
        // ignore invalid body
      }

      const session = voiceManager.getAnyActiveSession();
      if (!session) {
        send(400, { ok: false, message: 'Bot nao esta em nenhuma call. Use /join no Discord primeiro.' });
        return;
      }

      if (req.url === '/stop-tts') {
        const stopped = voiceManager.stopSpeaking(session.guildId);
        send(200, { ok: true, stopped });
        return;
      }

      const requestedUserId = String(body.discordUserId || '').trim();
      const targetUserId = requestedUserId || voiceManager.resolveDefaultHotkeyUser(session);
      if (!targetUserId) {
        send(400, {
          ok: false,
          message:
            'Mais de 1 pessoa na call e HOTKEY_DISCORD_USER_ID nao definido no .env. Clique 1 vez no botao Falar com Gemini ou defina HOTKEY_DISCORD_USER_ID.',
        });
        return;
      }

      const visibility = String(body.visibility || 'PUBLIC').toUpperCase() === 'PRIVATE' ? 'PRIVATE' : 'PUBLIC';
      const armed = voiceManager.armUserForSingleUtterance(session.guildId, targetUserId, {
        visibility,
        timeoutMs: config.voicePttTimeoutMs,
      });

      if (!armed.armed) {
        send(400, { ok: false, message: armed.reason || 'Falha ao abrir microfone.' });
        return;
      }

      console.log(`[Hotkey] Microfone armado via tecla global para usuario ${targetUserId} (${visibility}).`);
      send(200, {
        ok: true,
        userId: targetUserId,
        visibility,
        timeoutMs: armed.timeoutMs,
      });
    });
  });

  server.on('error', (err) => {
    console.warn(`[Hotkey] Nao foi possivel abrir porta local 127.0.0.1:${port} (${err.message}).`);
  });

  server.listen(port, '127.0.0.1', () => {
    console.log(`[Hotkey] Atalho global local pronto em http://127.0.0.1:${port}/ptt (execute atalho-teclado.bat no Windows).`);
  });

  return server;
}
