/**
 * HTTP client communicating with the Minecraft Forge mod's embedded GeminiBridgeServer.
 * Supports chat, linking, memory clear, AND bidirectional action polling (PTT & Discord music from Minecraft).
 */
export class BridgeClient {
  constructor({ bridgeUrl, bridgeToken }) {
    this.bridgeUrl = String(bridgeUrl || 'http://127.0.0.1:25585').replace(/\/+$/, '');
    this.bridgeToken = String(bridgeToken || '').trim();
  }

  async _request(path, method = 'GET', body = null, signal = undefined) {
    const headers = {
      Authorization: `Bearer ${this.bridgeToken}`,
    };
    const options = { method, headers, signal };
    if (body !== null) {
      headers['Content-Type'] = 'application/json';
      options.body = JSON.stringify(body);
    }

    const res = await fetch(`${this.bridgeUrl}${path}`, options);
    const text = await res.text();
    let json = {};
    try {
      json = text ? JSON.parse(text) : {};
    } catch {
      json = { success: false, error: `Resposta invalida da ponte Minecraft (HTTP ${res.status})` };
    }
    return { status: res.status, ok: res.ok, data: json };
  }

  async health() {
    try {
      const { ok, data, status } = await this._request('/api/v1/health', 'GET');
      if (!ok) {
        return { ok: false, error: data.error || `HTTP ${status}` };
      }
      return data;
    } catch (err) {
      return { ok: false, error: err.message };
    }
  }

  async chat({ prompt, discordUserId, discordUsername, visibility = 'PUBLIC', source = 'discord_chat', attachments = [] }) {
    const { data, status } = await this._request('/api/v1/chat', 'POST', {
      prompt,
      discordUserId,
      discordUsername,
      visibility,
      source,
      attachments,
    });
    if (data.success === undefined) {
      return { success: false, error: data.error || `HTTP ${status}` };
    }
    return data;
  }

  async linkAccount({ code, discordUserId, discordUsername }) {
    const { data, status } = await this._request('/api/v1/link', 'POST', {
      code,
      discordUserId,
      discordUsername,
    });
    if (!data.success) {
      return { success: false, error: data.error || `HTTP ${status}` };
    }
    return data;
  }

  async unlinkAccount({ discordUserId }) {
    const { data } = await this._request('/api/v1/unlink', 'POST', { discordUserId });
    return data;
  }

  async clearMemory({ discordUserId, scope = 'private' }) {
    const { data, status } = await this._request('/api/v1/memory/clear', 'POST', {
      discordUserId,
      scope,
    });
    if (!data.success) {
      return { success: false, error: data.error || `HTTP ${status}` };
    }
    return data;
  }

  async pollActions({ signal } = {}) {
    const { ok, data, status } = await this._request('/api/v1/actions/poll', 'GET', null, signal);
    if (!ok) {
      throw new Error(data.error || `HTTP ${status}`);
    }
    return Array.isArray(data.actions) ? data.actions : [];
  }

  async reportActionResult({ id, ok, message, data = null }) {
    try {
      const res = await this._request('/api/v1/actions/result', 'POST', {
        id,
        ok: Boolean(ok),
        message: String(message || ''),
        data,
      });
      return res.ok;
    } catch (err) {
      console.warn(`[Bridge] Falha ao enviar resultado da acao ${id}: ${err.message}`);
      return false;
    }
  }
}
