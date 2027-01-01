// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

import { AdapterError, DataAdapter } from './dataAdapter.js';

export const LAN_TOKEN_STORAGE_KEY = 'threadlog_lan_token';

/**
 * In-memory storage fallback for non-browser environments (e.g. Node unit tests).
 */
function createMemoryStorage() {
  const map = new Map();
  return {
    getItem(key) {
      return map.has(key) ? map.get(key) : null;
    },
    setItem(key, value) {
      map.set(key, String(value));
    },
    removeItem(key) {
      map.delete(key);
    },
  };
}

/**
 * Stage 1 DataAdapter communicating with the Android phone's local Wi-Fi
 * Companion HTTP/1.1 REST + Server-Sent Events (SSE) server.
 */
export class LanDataAdapter extends DataAdapter {
  /**
   * @param {Object} [options]
   * @param {string} [options.baseUrl=''] Base URL (empty = same-origin relative URLs)
   * @param {Storage} [options.storage] Storage implementation (defaults to sessionStorage)
   * @param {string} [options.storageKey='threadlog_lan_token']
   * @param {typeof fetch} [options.fetchImpl] Custom fetch implementation
   * @param {typeof EventSource} [options.EventSourceImpl] Custom EventSource implementation
   * @param {() => void} [options.onUnauthorized] Callback fired when any authenticated request returns 401
   */
  constructor(options = {}) {
    super();
    this.baseUrl = (options.baseUrl ?? '').replace(/\/+$/, '');
    this.storageKey = options.storageKey ?? LAN_TOKEN_STORAGE_KEY;
    this.storage = options.storage ?? resolveDefaultStorage();
    this.fetchImpl = options.fetchImpl ?? globalThis.fetch?.bind(globalThis);
    this.EventSourceImpl = options.EventSourceImpl ?? globalThis.EventSource;
    this.onUnauthorized = options.onUnauthorized ?? null;
    /** @type {EventSource|null} */
    this._eventSource = null;
    /** @type {((status: 'live'|'reconnecting'|'disconnected') => void)|null} */
    this._statusCallback = null;
  }

  /** @returns {string|null} */
  getToken() {
    try {
      const value = this.storage?.getItem(this.storageKey);
      return value && value.trim().length > 0 ? value : null;
    } catch {
      return null;
    }
  }

  /** @param {string} token */
  setToken(token) {
    try {
      if (token) {
        this.storage?.setItem(this.storageKey, token);
      } else {
        this.storage?.removeItem(this.storageKey);
      }
    } catch {
      // Ignore storage quota/privacy mode failures.
    }
  }

  clearToken() {
    try {
      this.storage?.removeItem(this.storageKey);
    } catch {
      // Ignore storage errors.
    }
  }

  isAuthenticated() {
    return this.getToken() !== null;
  }

  closeEventSource() {
    if (this._eventSource) {
      try {
        this._eventSource.close();
      } catch {
        // Ignore close errors.
      }
      this._eventSource = null;
    }
    if (this._statusCallback) {
      this._statusCallback('disconnected');
    }
  }

  /**
   * @param {string} path
   * @param {Object} [opts]
   * @param {string} [opts.method='GET']
   * @param {unknown} [opts.body]
   * @param {Record<string, string>} [opts.headers]
   * @param {boolean} [opts.auth=true]
   * @param {boolean} [opts.rawBody=false]
   * @returns {Promise<any>}
   */
  async _request(path, opts = {}) {
    const {
      method = 'GET',
      body = undefined,
      headers = {},
      auth = true,
      rawBody = false,
    } = opts;

    if (!this.fetchImpl) {
      throw new AdapterError('Fetch API is unavailable in this environment', 0, 'NO_FETCH');
    }

    const reqHeaders = { ...headers };
    if (auth) {
      const token = this.getToken();
      if (token) {
        reqHeaders.Authorization = `Bearer ${token}`;
      }
    }

    let requestBody = body;
    if (!rawBody && body !== undefined) {
      if (!reqHeaders['Content-Type'] && !reqHeaders['content-type']) {
        reqHeaders['Content-Type'] = 'application/json';
      }
      requestBody = JSON.stringify(body);
    }

    const url = `${this.baseUrl}${path}`;
    let response;
    try {
      response = await this.fetchImpl(url, {
        method,
        headers: reqHeaders,
        body: requestBody,
      });
    } catch (err) {
      throw new AdapterError(
        err?.message || 'Unable to reach ThreadLog companion server',
        0,
        'NETWORK_ERROR',
        { details: err },
      );
    }

    if (response.status === 401 && auth) {
      this.clearToken();
      this.closeEventSource();
      this.onUnauthorized?.();
      throw new AdapterError('Session expired or unauthorized. Please pair again.', 401, 'UNAUTHORIZED');
    }

    const contentType = response.headers?.get?.('content-type') || '';
    const text = response.status === 204 ? '' : await response.text();
    let parsed = null;
    if (text) {
      if (contentType.includes('application/json')) {
        try {
          parsed = JSON.parse(text);
        } catch {
          parsed = null;
        }
      } else {
        try {
          parsed = JSON.parse(text);
        } catch {
          parsed = { message: text };
        }
      }
    }

    if (!response.ok) {
      const retryHeader = response.headers?.get?.('retry-after');
      const retryAfterSeconds =
        parsed?.retryAfterSeconds ??
        (retryHeader && !Number.isNaN(Number(retryHeader)) ? Number(retryHeader) : null);
      const message =
        parsed?.error ||
        parsed?.message ||
        `Request failed with status ${response.status}`;
      const code =
        response.status === 429
          ? 'RATE_LIMITED'
          : response.status === 401
            ? 'UNAUTHORIZED'
            : `HTTP_${response.status}`;
      throw new AdapterError(message, response.status, code, {
        retryAfterSeconds,
        details: parsed,
      });
    }

    return parsed ?? {};
  }

  /** @returns {Promise<import('./dataAdapter.js').ServerInfo>} */
  async getInfo() {
    return this._request('/api/info', { method: 'GET', auth: false });
  }

  /**
   * @param {string} pin
   * @returns {Promise<{ token: string }>}
   */
  async pair(pin) {
    const data = await this._request('/api/pair', {
      method: 'POST',
      body: { pin: String(pin).trim() },
      auth: false,
    });
    if (!data?.token) {
      throw new AdapterError('Server did not return a session token', 500, 'INVALID_PAIR_RESPONSE');
    }
    this.setToken(data.token);
    return data;
  }

  async disconnect() {
    this.closeEventSource();
    const hadToken = this.isAuthenticated();
    if (hadToken) {
      try {
        await this._request('/api/disconnect', { method: 'POST', auth: true });
      } catch {
        // Always complete local disconnect even if server already shut down.
      }
    }
    this.clearToken();
  }

  /**
   * Subscribe to real-time SSE changes from `/api/events?token=...`.
   * @param {(payload: unknown) => void} onChange
   * @param {(status: 'live'|'reconnecting'|'disconnected') => void} [onStatusChange]
   * @returns {() => void}
   */
  subscribeChanges(onChange, onStatusChange) {
    this.closeEventSource();
    this._statusCallback = onStatusChange ?? null;

    const token = this.getToken();
    if (!token || !this.EventSourceImpl) {
      onStatusChange?.('disconnected');
      return () => {};
    }

    const url = `${this.baseUrl}/api/events?token=${encodeURIComponent(token)}`;
    const es = new this.EventSourceImpl(url);
    this._eventSource = es;

    const handleConnected = () => {
      if (this._eventSource !== es) return;
      onStatusChange?.('live');
    };

    const handleChange = (event) => {
      if (this._eventSource !== es) return;
      let payload = event?.data ?? null;
      if (typeof payload === 'string' && payload.length > 0) {
        try {
          payload = JSON.parse(payload);
        } catch {
          // Keep raw string if non-JSON.
        }
      }
      onChange?.(payload);
    };

    const handleError = () => {
      if (this._eventSource !== es) return;
      // EventSource.CLOSED === 2
      if (es.readyState === 2) {
        onStatusChange?.('disconnected');
      } else {
        onStatusChange?.('reconnecting');
      }
    };

    es.addEventListener('connected', handleConnected);
    es.addEventListener('open', handleConnected);
    es.addEventListener('change', handleChange);
    es.addEventListener('error', handleError);

    return () => {
      if (this._eventSource === es) {
        this._eventSource = null;
      }
      es.removeEventListener('connected', handleConnected);
      es.removeEventListener('open', handleConnected);
      es.removeEventListener('change', handleChange);
      es.removeEventListener('error', handleError);
      try {
        es.close();
      } catch {
        // Ignore close errors.
      }
      onStatusChange?.('disconnected');
    };
  }

  /** @returns {Promise<import('./dataAdapter.js').TagsResponse>} */
  async getTags() {
    return this._request('/api/tags', { method: 'GET' });
  }

  /**
   * @param {import('./dataAdapter.js').EntriesQueryParams} [params]
   * @returns {Promise<import('./dataAdapter.js').EntriesResponse>}
   */
  async getEntries(params = {}) {
    const search = new URLSearchParams();
    const allowedKeys = [
      'mode',
      'tagId',
      'tagPath',
      'untaggedOnly',
      'hideTodos',
      'todoMode',
      'priority',
      'sort',
      'q',
      'limit',
      'offset',
    ];
    for (const key of allowedKeys) {
      const value = params[key];
      if (value === undefined || value === null || value === '') continue;
      search.set(key, String(value));
    }
    const qs = search.toString();
    return this._request(qs ? `/api/entries?${qs}` : '/api/entries', { method: 'GET' });
  }

  /** @param {{ from: string, to: string, tagPath?: string }} params */
  async getEntriesByDate({ from, to, tagPath }) {
    const search = new URLSearchParams({ from, to });
    if (tagPath) search.set('tagPath', tagPath);
    return this._request(`/api/entries/by-date?${search}`, { method: 'GET' });
  }

  /** @param {{ month: string, tagPath?: string }} params */
  async getCalendarMonth({ month, tagPath }) {
    const search = new URLSearchParams({ month });
    if (tagPath) search.set('tagPath', tagPath);
    return this._request(`/api/calendar?${search}`, { method: 'GET' });
  }

  /**
   * @param {import('./dataAdapter.js').CreateEntryPayload} payload
   * @returns {Promise<{ entry: Object }>}
   */
  async createEntry(payload) {
    return this._request('/api/entries', {
      method: 'POST',
      body: payload,
    });
  }

  /**
   * @param {string} id
   * @param {import('./dataAdapter.js').UpdateEntryPatch} patch
   * @returns {Promise<{ entry: Object }>}
   */
  async updateEntry(id, patch) {
    return this._request(`/api/entries/${encodeURIComponent(id)}`, {
      method: 'PATCH',
      body: patch,
    });
  }

  /** @param {string} id */
  async deleteEntry(id) {
    await this._request(`/api/entries/${encodeURIComponent(id)}`, {
      method: 'DELETE',
    });
  }

  /** @param {string} id */
  async restoreEntry(id) {
    return this._request(`/api/entries/${encodeURIComponent(id)}/restore`, {
      method: 'POST',
    });
  }

  /** @param {string} fullPath */
  async createTag(fullPath) {
    return this._request('/api/tags', {
      method: 'POST',
      body: { fullPath },
    });
  }

  /**
   * @param {string} tagId
   * @param {string} colorToken
   */
  async updateTagColor(tagId, colorToken) {
    return this._request(`/api/tags/${encodeURIComponent(tagId)}`, {
      method: 'PATCH',
      body: { colorToken },
    });
  }

  /** @param {string} tagId */
  async deleteTag(tagId) {
    await this._request(`/api/tags/${encodeURIComponent(tagId)}`, {
      method: 'DELETE',
    });
  }

  /** @param {'RECENT'|'NAME_ASC'|'MOST_USED'|'COLOR'} tagSortOrder */
  async updateTagSortOrder(tagSortOrder) {
    return this._request('/api/settings', {
      method: 'PATCH',
      body: { tagSortOrder },
    });
  }

  /**
   * Upload raw media bytes to `POST /api/media` with `Content-Type: file.type`.
   * @param {File|Blob|Uint8Array} file
   * @param {string} [fallbackMimeType='application/octet-stream']
   * @returns {Promise<{ attachment: Object }>}
   */
  async uploadMedia(file, fallbackMimeType = 'application/octet-stream') {
    const contentType = (file && typeof file.type === 'string' && file.type) || fallbackMimeType;
    return this._request('/api/media', {
      method: 'POST',
      body: file,
      headers: { 'Content-Type': contentType },
      rawBody: true,
    });
  }

  /** @param {string} attachmentId */
  mediaUrl(attachmentId) {
    const token = this.getToken() || '';
    return `${this.baseUrl}/api/media/${encodeURIComponent(attachmentId)}?token=${encodeURIComponent(token)}`;
  }

  /** @param {string} bookmarkId */
  thumbnailUrl(bookmarkId) {
    const token = this.getToken() || '';
    return `${this.baseUrl}/api/thumbnails/${encodeURIComponent(bookmarkId)}?token=${encodeURIComponent(token)}`;
  }
}

function resolveDefaultStorage() {
  try {
    if (typeof globalThis.sessionStorage !== 'undefined') {
      return globalThis.sessionStorage;
    }
  } catch {
    // Fallback when sessionStorage is blocked.
  }
  return createMemoryStorage();
}
