/**
 * HTTP client communicating with the Minecraft Forge GeminiChat mod's local bridge.
 */
export class BridgeClient {
  constructor({ bridgeUrl, bridgeToken }) {
    this.bridgeUrl = String(bridgeUrl || 'http://127.0.0.1:25585').replace(/\/+$/, '');
    this.bridgeToken = String(bridgeToken || '').trim();
  }

  async _request(method, path, body = undefined, timeoutMs = 45000) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    try {
      const res = await fetch(`${this.bridgeUrl}${path}`, {
        method,
        headers: {
          Authorization: `Bearer ${this.bridgeToken}`,
          'Content-Type': 'application/json',
        },
        body: body !== undefined ? JSON.stringify(body) : undefined,
        signal: controller.signal,
      });

      const text = await res.text();
      let json = {};
      try {
        json = text ? JSON.parse(text) : {};
      } catch {
        json = { success: false, error: text };
      }

      if (!res.ok && json.success === undefined) {
        return { success: false, status: res.status, error: json.error || `HTTP ${res.status}` };
      }
      return { status: res.status, ...json };
    } catch (err) {
      if (err?.name === 'AbortError') {
        return { success: false, error: 'Tempo esgotado conectando ao servidor Minecraft.' };
      }
      return {
        success: false,
        error: `Nao foi possivel conectar a ponte do servidor Minecraft (${this.bridgeUrl}): ${err.message}`,
      };
    } finally {
      clearTimeout(timer);
    }
  }

  health() {
    return this._request('GET', '/api/v1/health', undefined, 5000);
  }

  chat({ prompt, discordUserId, discordUsername, visibility = 'PUBLIC', source = 'discord_chat', attachments = [] }) {
    return this._request('POST', '/api/v1/chat', {
      prompt,
      discordUserId,
      discordUsername,
      visibility,
      source,
      attachments,
    });
  }

  linkAccount({ code, discordUserId, discordUsername }) {
    return this._request('POST', '/api/v1/link', {
      code,
      discordUserId,
      discordUsername,
    });
  }

  unlinkAccount({ discordUserId }) {
    return this._request('POST', '/api/v1/unlink', { discordUserId });
  }

  clearMemory({ discordUserId, scope = 'private' }) {
    return this._request('POST', '/api/v1/memory/clear', { discordUserId, scope });
  }
}
