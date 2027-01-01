// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

/**
 * Stage 3 DataAdapter — Standalone Cloud Web App & Offline Workspace.
 *
 * Implements the exact same {@link DataAdapter} contract as Stage 1's `LanDataAdapter`,
 * enabling the shared ThreadLog web frontend to run standalone on GitHub Pages or
 * `http://localhost` without the phone Wi-Fi server:
 *
 *  - Cloud Mode (`cloud`): Browser Google Identity Services (GIS) OAuth (`drive.file`)
 *    talking directly to Google Sheets API v4 (`Entries`, `TagTree`, `SyncMeta`) and
 *    Google Drive API v3 (`ThreadLog_Media/`), with pull-before-push 3-way conflict safety.
 *  - Offline Mode (`offline`): Zero-cloud local browser workspace backed by IndexedDB
 *    with `.zip`, `.xlsx`, `.csv`, and `.json` import/export.
 */

import { AdapterError, DataAdapter } from './dataAdapter.js';
import { getLocalDateKey, sortTags } from '../ui/format.js';
import {
  MAX_MEDIA_BYTES,
  decodeCsvWorkbook,
  decodeXlsxWorkbook,
  decodeZipBackup,
  encodeCsvWorkbook,
  encodeXlsxWorkbook,
  encodeZipBackup,
} from './offlineCodecs.js';
import {
  SCHEMA_VERSION,
  TAB_ENTRIES,
  TAB_SYNC_META,
  TAB_TAG_TREE,
  applySyncMerge,
  computeContentChecksum,
  computeRemoteRowContentHash,
  computeSyncDiff,
  computeWorkbookChecksum,
  decodeBookmarksPipe,
  encodeBookmarksPipe,
  encodeMediaToken,
  entriesToTableRows,
  formatEpochMsWithZone,
  generateUuidV7,
  inferRootCategory,
  metaToTableRows,
  normalizeTagPath,
  normalizeTaskPriority,
  normalizeTaskStatus,
  parseIsoToEpochMs,
  parseMediaToken,
  sha256Hex,
  synthesizeTagTreeFromEntries,
  tableRowsToWorkbook,
  tagsToTableRows,
} from './workbook.js';

export const DRIVE_FILE_SCOPE = 'https://www.googleapis.com/auth/drive.file';
export const DEFAULT_SHEETS_BASE_URL = 'https://sheets.googleapis.com';
export const DEFAULT_DRIVE_BASE_URL = 'https://www.googleapis.com';
export const DEFAULT_SPREADSHEET_TITLE = 'ThreadLog Backup';
export const DEFAULT_MEDIA_FOLDER_NAME = 'ThreadLog_Media';

export const STAGE3_CONFIG_STORAGE_KEY = 'threadlog_stage3_config_v1';
const IDB_NAME = 'threadlog_stage3_workspace';
const IDB_VERSION = 1;
const IDB_STORE_STATE = 'state';
const IDB_STORE_MEDIA = 'media';

const PRIORITY_WEIGHT = Object.freeze({
  HIGH: 3,
  MEDIUM: 2,
  LOW: 1,
  NONE: 0,
});

function createMemoryStorage() {
  const map = new Map();
  return {
    getItem: (k) => (map.has(k) ? map.get(k) : null),
    setItem: (k, v) => map.set(k, String(v)),
    removeItem: (k) => map.delete(k),
  };
}

function resolveLocalStorage() {
  try {
    if (typeof globalThis.localStorage !== 'undefined') {
      return globalThis.localStorage;
    }
  } catch {
    // Ignore privacy-mode failures.
  }
  return createMemoryStorage();
}

function escapeDriveQueryLiteral(value) {
  return String(value ?? '').replace(/\\/g, '\\\\').replace(/'/g, "\\'");
}

function extractUrlsFromText(text) {
  const matches = String(text ?? '').match(/\bhttps?:\/\/[^\s<>"'`]+/gi) || [];
  const cleaned = [];
  const seen = new Set();
  for (const raw of matches) {
    let url = raw;
    while (url.length > 0 && /[.,!?;:)\]]$/.test(url)) {
      const last = url[url.length - 1];
      if (last === ')' && (url.match(/\(/g) || []).length >= (url.match(/\)/g) || []).length) {
        break;
      }
      url = url.slice(0, -1);
    }
    if (/^https?:\/\/.+/i.test(url) && !seen.has(url)) {
      seen.add(url);
      cleaned.push(url);
    }
  }
  return cleaned;
}

function extractInlineTagPaths(bodyRaw) {
  // Remove fenced & inline code blocks and URLs before scanning for #tag, @person, +project.
  const stripped = String(bodyRaw ?? '')
    .replace(/```[\s\S]*?```/g, ' ')
    .replace(/`[^`\n]+`/g, ' ')
    .replace(/\bhttps?:\/\/[^\s]+/gi, ' ');

  const paths = [];
  const seen = new Set();
  const addPath = (raw) => {
    const norm = normalizeTagPath(raw);
    if (!norm) return;
    const key = norm.toLowerCase();
    if (!seen.has(key)) {
      seen.add(key);
      paths.push(norm);
    }
  };

  // #hierarchical/tag
  for (const m of stripped.matchAll(/(?:^|[\s([{"'])#([A-Za-z0-9_][A-Za-z0-9_/-]*)/g)) {
    addPath(m[1]);
  }
  // @person -> people/<person>
  for (const m of stripped.matchAll(/(?:^|[\s([{"'])@([A-Za-z0-9_][A-Za-z0-9_/-]*)/g)) {
    const raw = m[1];
    addPath(raw.toLowerCase().startsWith('people/') ? raw : `people/${raw}`);
  }
  // +project -> projects/<project>
  for (const m of stripped.matchAll(/(?:^|[\s([{"'])\+([A-Za-z0-9_][A-Za-z0-9_/-]*)/g)) {
    const raw = m[1];
    addPath(raw.toLowerCase().startsWith('projects/') ? raw : `projects/${raw}`);
  }

  return paths;
}

function stripWhatsAppMarkdown(raw) {
  return String(raw ?? '')
    .replace(/```(?:[a-zA-Z0-9_+-]*\n)?([\s\S]*?)```/g, '$1')
    .replace(/`([^`\n]+)`/g, '$1')
    .replace(/\*([^\s*](?:[^*\n]*?[^\s*])?)\*/g, '$1')
    .replace(/_([^\s_](?:[^_\n]*?[^\s_])?)_/g, '$1')
    .replace(/~([^\s~](?:[^~\n]*?[^\s~])?)~/g, '$1')
    .trim();
}

function extractDomain(urlRaw) {
  try {
    return new URL(urlRaw).hostname.replace(/^www\./i, '');
  } catch {
    return 'link';
  }
}

/* ==================== Lightweight IndexedDB Persistence ==================== */

class WorkspacePersistence {
  constructor(useIndexedDb = true) {
    this.useIndexedDb = useIndexedDb && typeof globalThis.indexedDB !== 'undefined';
    this._memoryState = null;
    this._memoryMedia = new Map();
  }

  _openDb() {
    return new Promise((resolve, reject) => {
      const req = globalThis.indexedDB.open(IDB_NAME, IDB_VERSION);
      req.onupgradeneeded = () => {
        const db = req.result;
        if (!db.objectStoreNames.contains(IDB_STORE_STATE)) {
          db.createObjectStore(IDB_STORE_STATE);
        }
        if (!db.objectStoreNames.contains(IDB_STORE_MEDIA)) {
          db.createObjectStore(IDB_STORE_MEDIA);
        }
      };
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => reject(req.error);
    });
  }

  async saveState(snapshot) {
    this._memoryState = snapshot;
    if (!this.useIndexedDb) return;
    try {
      const db = await this._openDb();
      await new Promise((resolve, reject) => {
        const tx = db.transaction(IDB_STORE_STATE, 'readwrite');
        tx.objectStore(IDB_STORE_STATE).put(snapshot, 'workspace');
        tx.oncomplete = () => resolve();
        tx.onerror = () => reject(tx.error);
      });
      db.close();
    } catch {
      // Ignore IndexedDB quota/private-mode errors.
    }
  }

  async loadState() {
    if (this._memoryState) return this._memoryState;
    if (!this.useIndexedDb) return null;
    try {
      const db = await this._openDb();
      const value = await new Promise((resolve, reject) => {
        const tx = db.transaction(IDB_STORE_STATE, 'readonly');
        const req = tx.objectStore(IDB_STORE_STATE).get('workspace');
        req.onsuccess = () => resolve(req.result ?? null);
        req.onerror = () => reject(req.error);
      });
      db.close();
      this._memoryState = value;
      return value;
    } catch {
      return null;
    }
  }

  async saveMedia(sha256, record) {
    this._memoryMedia.set(sha256, record);
    if (!this.useIndexedDb) return;
    try {
      const db = await this._openDb();
      await new Promise((resolve, reject) => {
        const tx = db.transaction(IDB_STORE_MEDIA, 'readwrite');
        tx.objectStore(IDB_STORE_MEDIA).put(record, sha256);
        tx.oncomplete = () => resolve();
        tx.onerror = () => reject(tx.error);
      });
      db.close();
    } catch {
      // Ignore storage errors.
    }
  }

  async loadAllMedia() {
    if (!this.useIndexedDb) return new Map(this._memoryMedia);
    try {
      const db = await this._openDb();
      const map = new Map(this._memoryMedia);
      await new Promise((resolve, reject) => {
        const tx = db.transaction(IDB_STORE_MEDIA, 'readonly');
        const store = tx.objectStore(IDB_STORE_MEDIA);
        const req = store.openCursor();
        req.onsuccess = () => {
          const cursor = req.result;
          if (cursor) {
            map.set(String(cursor.key), cursor.value);
            cursor.continue();
          } else {
            resolve();
          }
        };
        req.onerror = () => reject(req.error);
      });
      db.close();
      return map;
    } catch {
      return new Map(this._memoryMedia);
    }
  }

  async clearAll() {
    this._memoryState = null;
    this._memoryMedia.clear();
    if (!this.useIndexedDb) return;
    try {
      const db = await this._openDb();
      await new Promise((resolve, reject) => {
        const tx = db.transaction([IDB_STORE_STATE, IDB_STORE_MEDIA], 'readwrite');
        tx.objectStore(IDB_STORE_STATE).clear();
        tx.objectStore(IDB_STORE_MEDIA).clear();
        tx.oncomplete = () => resolve();
        tx.onerror = () => reject(tx.error);
      });
      db.close();
    } catch {
      // Ignore errors.
    }
  }
}

/* ==================== Dynamic Google Identity Services Loader ==================== */

let gisLoadPromise = null;

export function loadGoogleIdentityServices() {
  if (globalThis.google?.accounts?.oauth2?.initTokenClient) {
    return Promise.resolve(globalThis.google.accounts.oauth2);
  }
  if (typeof document === 'undefined') {
    return Promise.reject(new Error('Google Identity Services requires a browser environment'));
  }
  if (!gisLoadPromise) {
    gisLoadPromise = new Promise((resolve, reject) => {
      const existing = document.querySelector('script[data-threadlog-gis]');
      if (existing) {
        existing.addEventListener('load', () => resolve(globalThis.google?.accounts?.oauth2));
        existing.addEventListener('error', () => reject(new Error('Failed to load Google Identity Services')));
        return;
      }
      const script = document.createElement('script');
      script.src = 'https://accounts.google.com/gsi/client';
      script.async = true;
      script.defer = true;
      script.dataset.threadlogGis = 'true';
      script.onload = () => {
        if (globalThis.google?.accounts?.oauth2?.initTokenClient) {
          resolve(globalThis.google.accounts.oauth2);
        } else {
          reject(new Error('Google Identity Services loaded but oauth2.initTokenClient is unavailable'));
        }
      };
      script.onerror = () => {
        gisLoadPromise = null;
        reject(new Error('Unable to load Google Identity Services (check internet connection or ad blocker)'));
      };
      document.head.appendChild(script);
    });
  }
  return gisLoadPromise;
}

/* ==================== Client-Side Image Compression (<= 640 KiB) ==================== */

async function compressImageIfNeeded(fileOrBytes) {
  if (fileOrBytes instanceof Uint8Array) {
    if (fileOrBytes.byteLength > MAX_MEDIA_BYTES) {
      throw new AdapterError(
        `Attachment exceeds 640 KiB ceiling (${fileOrBytes.byteLength} bytes)`,
        413,
        'MEDIA_TOO_LARGE',
      );
    }
    return { bytes: fileOrBytes, mimeType: 'image/jpeg', width: 0, height: 0 };
  }

  const file = fileOrBytes;
  const origMime = file?.type || 'image/jpeg';
  const origBuffer = await file.arrayBuffer();
  const origBytes = new Uint8Array(origBuffer);

  // If already <= 640 KiB or running outside browser Canvas, return directly.
  if (
    origBytes.byteLength <= MAX_MEDIA_BYTES &&
    (typeof document === 'undefined' || typeof createImageBitmap === 'undefined')
  ) {
    return { bytes: origBytes, mimeType: origMime, width: 0, height: 0 };
  }

  if (typeof document === 'undefined' || typeof createImageBitmap === 'undefined') {
    throw new AdapterError(
      `Attachment exceeds 640 KiB ceiling (${origBytes.byteLength} bytes)`,
      413,
      'MEDIA_TOO_LARGE',
    );
  }

  const bitmap = await createImageBitmap(file);
  const origW = bitmap.width;
  const origH = bitmap.height;

  if (origBytes.byteLength <= MAX_MEDIA_BYTES) {
    bitmap.close?.();
    return { bytes: origBytes, mimeType: origMime, width: origW, height: origH };
  }

  // Iteratively downscale & compress to <= 640 KiB.
  const canvas = document.createElement('canvas');
  const ctx = canvas.getContext('2d');
  let maxDim = Math.min(2048, Math.max(origW, origH));
  const qualities = [0.84, 0.72, 0.6, 0.48, 0.36];

  for (let pass = 0; pass < 4; pass += 1) {
    const scale = Math.min(1, maxDim / Math.max(origW, origH));
    canvas.width = Math.max(1, Math.round(origW * scale));
    canvas.height = Math.max(1, Math.round(origH * scale));
    ctx.clearRect(0, 0, canvas.width, canvas.height);
    ctx.drawImage(bitmap, 0, 0, canvas.width, canvas.height);

    for (const quality of qualities) {
      const blob = await new Promise((res) => canvas.toBlob(res, 'image/webp', quality));
      if (blob && blob.size <= MAX_MEDIA_BYTES) {
        const bytes = new Uint8Array(await blob.arrayBuffer());
        bitmap.close?.();
        return { bytes, mimeType: 'image/webp', width: canvas.width, height: canvas.height };
      }
      const jpegBlob = await new Promise((res) => canvas.toBlob(res, 'image/jpeg', quality));
      if (jpegBlob && jpegBlob.size <= MAX_MEDIA_BYTES) {
        const bytes = new Uint8Array(await jpegBlob.arrayBuffer());
        bitmap.close?.();
        return { bytes, mimeType: 'image/jpeg', width: canvas.width, height: canvas.height };
      }
    }
    maxDim = Math.round(maxDim * 0.72);
  }

  bitmap.close?.();
  throw new AdapterError('Unable to compress image below 640 KiB ceiling', 413, 'MEDIA_TOO_LARGE');
}

/* ==================== GoogleSheetsDriveAdapter ==================== */

export class GoogleSheetsDriveAdapter extends DataAdapter {
  /**
   * @param {Object} [options]
   * @param {typeof fetch} [options.fetchImpl]
   * @param {string} [options.sheetsBaseUrl]
   * @param {string} [options.driveBaseUrl]
   * @param {Storage} [options.storage]
   * @param {boolean} [options.useIndexedDb=true]
   * @param {(opts: { clientId: string, prompt?: string }) => Promise<{ accessToken: string, expiresIn?: number }>} [options.gisTokenRequester]
   * @param {() => void} [options.onUnauthorized]
   * @param {(diff: Object) => void} [options.onSyncConflict]
   * @param {(status: Object) => void} [options.onSyncStateChange]
   */
  constructor(options = {}) {
    super();
    this.fetchImpl = options.fetchImpl ?? globalThis.fetch?.bind(globalThis);
    this.sheetsBaseUrl = (options.sheetsBaseUrl ?? DEFAULT_SHEETS_BASE_URL).replace(/\/+$/, '');
    this.driveBaseUrl = (options.driveBaseUrl ?? DEFAULT_DRIVE_BASE_URL).replace(/\/+$/, '');
    this.storage = options.storage ?? resolveLocalStorage();
    this.persistence = new WorkspacePersistence(options.useIndexedDb ?? true);
    this.gisTokenRequester = options.gisTokenRequester ?? null;
    this.onUnauthorized = options.onUnauthorized ?? null;
    this.onSyncConflict = options.onSyncConflict ?? null;
    this.onSyncStateChange = options.onSyncStateChange ?? null;

    // Runtime configuration & connection mode ('cloud' | 'offline' | null)
    this.mode = null;
    this.clientId = '';
    this.spreadsheetId = '';
    this.mediaFolderId = '';
    this.deviceId = '';
    this.tagSortOrder = 'RECENT';

    // OAuth token state (kept in memory only — never stored in localStorage)
    this._accessToken = null;
    this._tokenExpiresAtMs = 0;

    // In-memory canonical workbook rows + sync state
    /** @type {Object[]} SheetEntryRow[] */
    this._entryRows = [];
    /** @type {Object[]} SheetTagRow[] */
    this._tagRows = [];
    /** @type {string|null} */
    this._lastRemoteChecksum = null;
    /** @type {Record<string, string>} */
    this._lastSyncedHashes = {};
    /** @type {boolean} */
    this._hasPendingLocalChanges = false;
    /** @type {Object|null} */
    this._pendingConflictDiff = null;
    /** @type {string|null} */
    this._lastSyncAtIso = null;
    /** @type {'idle'|'syncing'|'synced'|'local'|'conflict'|'error'} */
    this._syncStatus = 'idle';
    this._syncError = null;

    // Media cache: sha256 -> { bytes, mimeType, filename, driveFileId, objectUrl }
    this._mediaBySha = new Map();
    this._mediaById = new Map();

    // Listeners & debounced cloud push
    this._changeListeners = new Set();
    this._statusListeners = new Set();
    this._pushTimer = null;
    this._pollTimer = null;
    this._syncInFlight = null;

    this._loadConfig();
  }

  /* ==================== Configuration & Session ==================== */

  _loadConfig() {
    try {
      const raw = this.storage.getItem(STAGE3_CONFIG_STORAGE_KEY);
      if (raw) {
        const cfg = JSON.parse(raw);
        this.clientId = String(cfg.clientId ?? '').trim();
        this.spreadsheetId = String(cfg.spreadsheetId ?? '').trim();
        this.mediaFolderId = String(cfg.mediaFolderId ?? '').trim();
        this.deviceId = String(cfg.deviceId ?? '').trim();
        this.tagSortOrder = cfg.tagSortOrder || 'RECENT';
      }
    } catch {
      // Ignore malformed stored config.
    }
    if (!this.deviceId) {
      this.deviceId = `web-${generateUuidV7().slice(0, 8)}`;
      this._saveConfig();
    }
  }

  _saveConfig() {
    try {
      this.storage.setItem(
        STAGE3_CONFIG_STORAGE_KEY,
        JSON.stringify({
          clientId: this.clientId,
          spreadsheetId: this.spreadsheetId,
          mediaFolderId: this.mediaFolderId,
          deviceId: this.deviceId,
          tagSortOrder: this.tagSortOrder,
        }),
      );
    } catch {
      // Ignore storage quota errors.
    }
  }

  getConfig() {
    return {
      mode: this.mode,
      clientId: this.clientId,
      spreadsheetId: this.spreadsheetId,
      mediaFolderId: this.mediaFolderId,
      deviceId: this.deviceId,
      lastSyncAtIso: this._lastSyncAtIso,
      syncStatus: this._syncStatus,
      syncError: this._syncError,
      hasPendingLocalChanges: this._hasPendingLocalChanges,
      hasConflict: Boolean(this._pendingConflictDiff),
      spreadsheetUrl: this.spreadsheetId
        ? `https://docs.google.com/spreadsheets/d/${encodeURIComponent(this.spreadsheetId)}/edit`
        : null,
    };
  }

  setCloudConfig({ clientId, spreadsheetId } = {}) {
    if (clientId !== undefined) this.clientId = String(clientId).trim();
    if (spreadsheetId !== undefined) this.spreadsheetId = String(spreadsheetId).trim();
    this._saveConfig();
  }

  isAuthenticated() {
    if (this.mode === 'offline') return true;
    if (this.mode === 'cloud') {
      return Boolean(this._accessToken && Date.now() < this._tokenExpiresAtMs - 15_000);
    }
    return false;
  }

  async getInfo() {
    return {
      appName: 'ThreadLog',
      version: '3.0.0',
      requiresPin: false,
      stage: 3,
      mode: this.mode || 'cloud',
      spreadsheetId: this.spreadsheetId || null,
    };
  }

  async pair() {
    throw new AdapterError('Stage 3 uses Google OAuth or Offline mode rather than PIN pairing', 400, 'UNSUPPORTED');
  }

  async hasSavedLocalWorkspace() {
    const saved = await this.persistence.loadState();
    return Boolean(saved && Array.isArray(saved.entries));
  }

  /* ==================== Connect: Cloud (Google OAuth) ==================== */

  /**
   * Sign in with Google Identity Services (`drive.file`), discover or create the
   * `"ThreadLog Backup"` spreadsheet (or use the configured `spreadsheetId`), and pull data.
   *
   * @param {Object} [opts]
   * @param {string} [opts.clientId]
   * @param {string} [opts.spreadsheetId]
   * @param {string} [opts.prompt='']
   * @returns {Promise<{ spreadsheetId: string, entryCount: number, created: boolean }>}
   */
  async connectCloud({ clientId, spreadsheetId, prompt = '' } = {}) {
    if (clientId !== undefined) this.clientId = String(clientId).trim();
    if (spreadsheetId !== undefined) this.spreadsheetId = String(spreadsheetId).trim();
    if (!this.clientId) {
      throw new AdapterError(
        'Please enter your Google OAuth Web Client ID from Google Cloud Console.',
        400,
        'MISSING_CLIENT_ID',
      );
    }
    this._saveConfig();

    await this._acquireAccessToken(prompt);
    this.mode = 'cloud';
    this._setSyncStatus('syncing');

    let created = false;
    // Verify configured spreadsheetId or discover existing "ThreadLog Backup"
    if (this.spreadsheetId) {
      const active = await this.isFileActive(this.spreadsheetId);
      if (!active) {
        this.spreadsheetId = '';
      }
    }

    if (!this.spreadsheetId) {
      const foundId = await this.findExistingSpreadsheet(DEFAULT_SPREADSHEET_TITLE);
      if (foundId) {
        this.spreadsheetId = foundId;
      } else {
        this.spreadsheetId = await this.createWorkbookSpreadsheet(DEFAULT_SPREADSHEET_TITLE);
        created = true;
      }
      this._saveConfig();
    }

    // Load any cached media blobs from IndexedDB
    await this._restoreMediaCache();

    if (created) {
      // Initialize brand-new workbook with empty 3-tab headers
      this._entryRows = [];
      this._tagRows = [];
      const wb = await this._buildCurrentWorkbook();
      await this.writeWorkbook(this.spreadsheetId, wb);
      this._lastRemoteChecksum = await computeContentChecksum(wb);
      this._lastSyncedHashes = {};
      this._hasPendingLocalChanges = false;
    } else {
      const remote = await this.readWorkbook(this.spreadsheetId);
      await this._adoptRemoteWorkbook(remote);
    }

    this._lastSyncAtIso = new Date().toISOString();
    this._setSyncStatus('synced');
    await this._persistWorkspace();
    this._emitChange({ type: 'connected', mode: 'cloud' });

    return {
      spreadsheetId: this.spreadsheetId,
      entryCount: this._entryRows.filter((e) => !e.deleted).length,
      created,
    };
  }

  async _acquireAccessToken(prompt = '') {
    if (this.gisTokenRequester) {
      const res = await this.gisTokenRequester({ clientId: this.clientId, prompt });
      if (!res?.accessToken) {
        throw new AdapterError('Google sign-in did not return an access token', 401, 'OAUTH_FAILED');
      }
      this._accessToken = res.accessToken;
      this._tokenExpiresAtMs = Date.now() + Number(res.expiresIn ?? 3600) * 1000;
      return this._accessToken;
    }

    const oauth2 = await loadGoogleIdentityServices();
    return new Promise((resolve, reject) => {
      try {
        const tokenClient = oauth2.initTokenClient({
          client_id: this.clientId,
          scope: DRIVE_FILE_SCOPE,
          callback: (resp) => {
            if (resp?.error) {
              reject(
                new AdapterError(
                  resp.error_description || `Google OAuth error: ${resp.error}`,
                  401,
                  'OAUTH_ERROR',
                ),
              );
              return;
            }
            if (!resp?.access_token) {
              reject(new AdapterError('Google OAuth did not return an access token', 401, 'OAUTH_FAILED'));
              return;
            }
            this._accessToken = resp.access_token;
            const expiresInSec = Number(resp.expires_in || 3600);
            this._tokenExpiresAtMs = Date.now() + expiresInSec * 1000;
            resolve(this._accessToken);
          },
          error_callback: (err) => {
            reject(
              new AdapterError(
                err?.message || 'Google sign-in popup was closed or blocked.',
                401,
                'OAUTH_POPUP_ERROR',
              ),
            );
          },
        });
        tokenClient.requestAccessToken({ prompt });
      } catch (err) {
        reject(new AdapterError(err?.message || 'Unable to initialize Google OAuth', 500, 'OAUTH_INIT_ERROR'));
      }
    });
  }

  /* ==================== Connect: Offline / Local Workspace ==================== */

  async connectOffline({ resumeSaved = true } = {}) {
    this.mode = 'offline';
    this._accessToken = null;
    this._pendingConflictDiff = null;

    await this._restoreMediaCache();
    if (resumeSaved) {
      const saved = await this.persistence.loadState();
      if (saved && Array.isArray(saved.entries)) {
        this._entryRows = saved.entries;
        this._tagRows = saved.tags || synthesizeTagTreeFromEntries(this._entryRows);
        this._lastRemoteChecksum = saved.lastRemoteChecksum ?? null;
        this._lastSyncedHashes = saved.lastSyncedHashes ?? {};
        this._lastSyncAtIso = saved.lastSyncAtIso ?? null;
      } else {
        this._entryRows = [];
        this._tagRows = [];
      }
    } else {
      this._entryRows = [];
      this._tagRows = [];
      this._lastRemoteChecksum = null;
      this._lastSyncedHashes = {};
      await this._persistWorkspace();
    }

    this._setSyncStatus('local');
    this._emitChange({ type: 'connected', mode: 'offline' });
    return { entryCount: this._entryRows.filter((e) => !e.deleted).length };
  }

  /**
   * Import a local ThreadLog backup file (`.zip`, `.xlsx`, `.csv`, `.json`) into the workspace.
   * @param {{ name: string, bytes?: Uint8Array, text?: string } | File} fileInput
   * @param {{ merge?: boolean }} [opts]
   */
  async importBackupFile(fileInput, { merge = false } = {}) {
    const filename = String(fileInput?.name ?? 'backup.json').toLowerCase();
    let workbook;
    let importedMedia = new Map();

    if (filename.endsWith('.zip')) {
      const bytes = fileInput.bytes ?? new Uint8Array(await fileInput.arrayBuffer());
      const decoded = await decodeZipBackup(bytes);
      workbook = decoded.workbook;
      importedMedia = decoded.mediaBySha256;
    } else if (filename.endsWith('.xlsx')) {
      const bytes = fileInput.bytes ?? new Uint8Array(await fileInput.arrayBuffer());
      workbook = await decodeXlsxWorkbook(bytes);
    } else if (filename.endsWith('.csv')) {
      const text = fileInput.text ?? (await fileInput.text());
      workbook = await decodeCsvWorkbook(text);
    } else if (filename.endsWith('.json')) {
      const text = fileInput.text ?? (await fileInput.text());
      workbook = JSON.parse(text);
    } else {
      throw new AdapterError('Unsupported backup format. Use .zip, .xlsx, .csv, or .json.', 400, 'UNSUPPORTED_FILE');
    }

    if (!workbook || !Array.isArray(workbook.entries)) {
      throw new AdapterError('Invalid ThreadLog backup file: missing entries array', 400, 'INVALID_BACKUP');
    }

    // Store any imported media blobs
    for (const [sha, media] of importedMedia.entries()) {
      await this._cacheMediaBytes(sha, media.bytes, media.mimeType, media.filename, null);
    }

    if (!this.mode) {
      this.mode = 'offline';
    }

    if (merge && this._entryRows.length > 0) {
      const diff = await computeSyncDiff({
        localEntries: this._entryRows,
        localTags: this._tagRows,
        lastSyncedHashes: this._lastSyncedHashes,
        remoteWorkbook: workbook,
      });
      const resolutions = {};
      for (const c of diff.conflicts) resolutions[c.diffKey] = 'KEEP_BOTH';
      const merged = applySyncMerge({
        localEntries: this._entryRows,
        localTags: this._tagRows,
        diff,
        resolutions,
      });
      this._entryRows = merged.entries;
      this._tagRows = this._ensureTagIds(merged.tags);
    } else {
      this._entryRows = workbook.entries.map((row) => ({
        ...row,
        entryId: row.entryId || generateUuidV7(),
      }));
      const rawTags =
        Array.isArray(workbook.tags) && workbook.tags.length > 0
          ? workbook.tags
          : synthesizeTagTreeFromEntries(this._entryRows);
      this._tagRows = this._ensureTagIds(rawTags);
    }

    this._hasPendingLocalChanges = true;
    await this._persistWorkspace();
    this._setSyncStatus(this.mode === 'cloud' ? 'syncing' : 'local');
    this._emitChange({ type: 'imported' });

    if (this.mode === 'cloud') {
      this._scheduleCloudSync();
    }

    return {
      entryCount: this._entryRows.filter((e) => !e.deleted).length,
      tagCount: this._tagRows.length,
      mediaCount: importedMedia.size,
    };
  }

  /**
   * Export the current workspace to `.zip`, `.xlsx`, `.csv`, or `.json`.
   * @param {'zip'|'xlsx'|'csv'|'json'} format
   * @returns {Promise<{ bytes: Uint8Array, mimeType: string, filename: string }>}
   */
  async exportBackup(format = 'zip') {
    const workbook = await this._buildCurrentWorkbook();
    const dateStamp = getLocalDateKey(Date.now());
    const fmt = String(format).toLowerCase();

    if (fmt === 'csv') {
      const csv = encodeCsvWorkbook(workbook);
      return {
        bytes: new TextEncoder().encode(csv),
        mimeType: 'text/csv;charset=utf-8',
        filename: `threadlog-backup-${dateStamp}.csv`,
      };
    }
    if (fmt === 'json') {
      const json = JSON.stringify(workbook, null, 2);
      return {
        bytes: new TextEncoder().encode(json),
        mimeType: 'application/json;charset=utf-8',
        filename: `threadlog-backup-${dateStamp}.json`,
      };
    }
    if (fmt === 'xlsx') {
      const bytes = await encodeXlsxWorkbook(workbook);
      return {
        bytes,
        mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
        filename: `threadlog-backup-${dateStamp}.xlsx`,
      };
    }
    // Default: .zip (manifest + workbook.json + media/*)
    const bytes = await encodeZipBackup(workbook, this._mediaBySha);
    return {
      bytes,
      mimeType: 'application/zip',
      filename: `threadlog-backup-${dateStamp}.zip`,
    };
  }

  /**
   * Load a rich sample week of journal entries (matching the weekly digest workflow)
   * so users can immediately explore Stage 3 and the Weekly Digest Studio without setup.
   */
  async loadSampleWorkspace() {
    this.mode = 'offline';
    const tz = 'America/Los_Angeles';
    // Anchor sample entries to the week of 2026-11-23 (Week 48, 9/13) matching the reference digest!
    const makeIso = (dateStr, hh, mm) => `${dateStr}T${String(hh).padStart(2, '0')}:${String(mm).padStart(2, '0')}:00-08:00`;

    const flightId = generateUuidV7(Date.parse('2026-11-23T21:30:00-08:00'));

    const sampleEntries = [
      {
        entryId: generateUuidV7(Date.parse('2026-11-23T08:15:00-08:00')),
        createdAtIso: makeIso('2026-11-23', 8, 15),
        zoneId: tz,
        bodyRaw: 'Morning pastry at Paris Baguette. Shopping in Myeong Dong — old camera shops were cool.',
        visibleTags: ['journal', 'travel/korea'],
        hiddenAutoTags: [],
        rejectedTags: [],
        bookmarksPipe: '',
        mediaDriveIds: [],
        replyToId: null,
        updatedAtIso: null,
        deleted: false,
        taskStatus: 'NONE',
        reactions: ['☕', '🍺', '🍺'],
        taskPriority: 'NONE',
        isHighlighted: false,
        archivedAtIso: null,
      },
      {
        entryId: flightId,
        createdAtIso: makeIso('2026-11-23', 21, 30),
        zoneId: tz,
        bodyRaw: 'Flew back home in evening. Return flight from Korea — home by around ~9:30p.',
        visibleTags: ['thoughts', 'travel/korea'],
        hiddenAutoTags: [],
        rejectedTags: [],
        bookmarksPipe: '',
        mediaDriveIds: [],
        replyToId: null,
        updatedAtIso: null,
        deleted: false,
        taskStatus: 'NONE',
        reactions: ['🍷', '🍷'],
        taskPriority: 'NONE',
        isHighlighted: false,
        archivedAtIso: null,
      },
      {
        entryId: generateUuidV7(Date.parse('2026-11-23T21:45:00-08:00')),
        createdAtIso: makeIso('2026-11-23', 21, 45),
        zoneId: tz,
        bodyRaw: 'Sutong missed connecting flights, so got rental car. Global Entry facial recognition was a breeze.',
        visibleTags: ['travel/korea'],
        hiddenAutoTags: [],
        rejectedTags: [],
        bookmarksPipe: '',
        mediaDriveIds: [],
        replyToId: flightId,
        updatedAtIso: null,
        deleted: false,
        taskStatus: 'NONE',
        reactions: [],
        taskPriority: 'NONE',
        isHighlighted: false,
        archivedAtIso: null,
      },
      {
        entryId: generateUuidV7(Date.parse('2026-11-24T10:30:00-08:00')),
        createdAtIso: makeIso('2026-11-24', 10, 30),
        zoneId: tz,
        bodyRaw: 'Tools: ThreadLog — polishing Stage 2 OAuth & planning Stage 3 Cloud Web App.',
        visibleTags: ['thoughts', 'projects/threadlog'],
        hiddenAutoTags: [],
        rejectedTags: [],
        bookmarksPipe: '',
        mediaDriveIds: [],
        replyToId: null,
        updatedAtIso: null,
        deleted: false,
        taskStatus: 'NONE',
        reactions: ['☕', '☕', '☕'],
        taskPriority: 'NONE',
        isHighlighted: false,
        archivedAtIso: null,
      },
      {
        entryId: generateUuidV7(Date.parse('2026-11-24T17:10:00-08:00')),
        createdAtIso: makeIso('2026-11-24', 17, 10),
        zoneId: tz,
        bodyRaw: 'Smith pick-up. Spent $80 gas & tolls on the drive.',
        visibleTags: ['spending', 'journal'],
        hiddenAutoTags: [],
        rejectedTags: [],
        bookmarksPipe: '',
        mediaDriveIds: [],
        replyToId: null,
        updatedAtIso: null,
        deleted: false,
        taskStatus: 'NONE',
        reactions: ['🍷', '🍷'],
        taskPriority: 'NONE',
        isHighlighted: false,
        archivedAtIso: null,
      },
      {
        entryId: generateUuidV7(Date.parse('2026-11-25T14:00:00-08:00')),
        createdAtIso: makeIso('2026-11-25', 14, 0),
        zoneId: tz,
        bodyRaw: 'Started reading American Hagwon (book) — rest / nap / reading afternoon. https://example.com/american-hagwon',
        visibleTags: ['reading', 'thoughts'],
        hiddenAutoTags: [],
        rejectedTags: [],
        bookmarksPipe: 'https://example.com/american-hagwon|American Hagwon (book)',
        mediaDriveIds: [],
        replyToId: null,
        updatedAtIso: null,
        deleted: false,
        taskStatus: 'NONE',
        reactions: ['☕', '☕', '☕'],
        taskPriority: 'NONE',
        isHighlighted: false,
        archivedAtIso: null,
      },
      {
        entryId: generateUuidV7(Date.parse('2026-11-26T16:00:00-08:00')),
        createdAtIso: makeIso('2026-11-26', 16, 0),
        zoneId: tz,
        bodyRaw: 'Rainy Thanksgiving Day. Picked up and dropped off parents and fixed their Google TV setups.',
        visibleTags: ['thoughts', 'family'],
        hiddenAutoTags: [],
        rejectedTags: [],
        bookmarksPipe: '',
        mediaDriveIds: [],
        replyToId: null,
        updatedAtIso: null,
        deleted: false,
        taskStatus: 'NONE',
        reactions: ['☕'],
        taskPriority: 'NONE',
        isHighlighted: false,
        archivedAtIso: null,
      },
      {
        entryId: generateUuidV7(Date.parse('2026-11-27T13:20:00-08:00')),
        createdAtIso: makeIso('2026-11-27', 13, 20),
        zoneId: tz,
        bodyRaw: 'Shared in early retirement groupchat: learned to get used to no tips, cheaper food, taking mass transit.',
        visibleTags: ['chats', 'thoughts'],
        hiddenAutoTags: [],
        rejectedTags: [],
        bookmarksPipe: '',
        mediaDriveIds: [],
        replyToId: null,
        updatedAtIso: null,
        deleted: false,
        taskStatus: 'NONE',
        reactions: ['☕', '🍺', '🍺', '🍺', '🍺', '🍺'],
        taskPriority: 'NONE',
        isHighlighted: false,
        archivedAtIso: null,
      },
      {
        entryId: generateUuidV7(Date.parse('2026-11-28T11:00:00-08:00')),
        createdAtIso: makeIso('2026-11-28', 11, 0),
        zoneId: tz,
        bodyRaw: 'No meals out all week, cooked at home — saved money. A full week with family and guests!',
        visibleTags: ['wins', 'thoughts'],
        hiddenAutoTags: [],
        rejectedTags: [],
        bookmarksPipe: '',
        mediaDriveIds: [],
        replyToId: null,
        updatedAtIso: null,
        deleted: false,
        taskStatus: 'DONE',
        reactions: ['☕', '🍷', '🍷', '🍺', '🍺', '🍺'],
        taskPriority: 'MEDIUM',
        isHighlighted: true,
        archivedAtIso: null,
      },
      {
        entryId: generateUuidV7(Date.parse('2026-11-28T18:45:00-08:00')),
        createdAtIso: makeIso('2026-11-28', 18, 45),
        zoneId: tz,
        bodyRaw: 'ThreadLog features, web access, and Google Sheets 2-way backup syncs working smoothly.',
        visibleTags: ['wins', 'projects/threadlog'],
        hiddenAutoTags: [],
        rejectedTags: [],
        bookmarksPipe: '',
        mediaDriveIds: [],
        replyToId: null,
        updatedAtIso: null,
        deleted: false,
        taskStatus: 'DONE',
        reactions: ['🔥'],
        taskPriority: 'HIGH',
        isHighlighted: true,
        archivedAtIso: null,
      },
      {
        entryId: generateUuidV7(Date.parse('2026-11-29T10:15:00-08:00')),
        createdAtIso: makeIso('2026-11-29', 10, 15),
        zoneId: tz,
        bodyRaw: 'Tools, but no clarity. When in doubt, journal. Also picked up Never Enough (book) https://example.com/never-enough',
        visibleTags: ['thoughts', 'reading'],
        hiddenAutoTags: [],
        rejectedTags: [],
        bookmarksPipe: 'https://example.com/never-enough|Never Enough (book)',
        mediaDriveIds: [],
        replyToId: null,
        updatedAtIso: null,
        deleted: false,
        taskStatus: 'NONE',
        reactions: ['☕', '☕', '☕', '☕', '🍷', '🍶'],
        taskPriority: 'NONE',
        isHighlighted: false,
        archivedAtIso: null,
      },
      {
        entryId: generateUuidV7(Date.parse('2026-11-29T15:30:00-08:00')),
        createdAtIso: makeIso('2026-11-29', 15, 30),
        zoneId: tz,
        bodyRaw: 'TIL: Web Crypto API crypto.subtle.digest works identically in modern browsers and Node 22 for SHA-256 sync hashes.',
        visibleTags: ['til', 'projects/threadlog'],
        hiddenAutoTags: [],
        rejectedTags: [],
        bookmarksPipe: '',
        mediaDriveIds: [],
        replyToId: null,
        updatedAtIso: null,
        deleted: false,
        taskStatus: 'NONE',
        reactions: ['💡'],
        taskPriority: 'NONE',
        isHighlighted: false,
        archivedAtIso: null,
      },
      {
        entryId: generateUuidV7(Date.parse('2026-11-29T19:00:00-08:00')),
        createdAtIso: makeIso('2026-11-29', 19, 0),
        zoneId: tz,
        bodyRaw: '$90 city, gas & tolls for Sunday drop-off trip.',
        visibleTags: ['spending', 'journal'],
        hiddenAutoTags: [],
        rejectedTags: [],
        bookmarksPipe: '',
        mediaDriveIds: [],
        replyToId: null,
        updatedAtIso: null,
        deleted: false,
        taskStatus: 'NONE',
        reactions: [],
        taskPriority: 'NONE',
        isHighlighted: false,
        archivedAtIso: null,
      },
      {
        entryId: generateUuidV7(Date.parse('2026-11-29T20:15:00-08:00')),
        createdAtIso: makeIso('2026-11-29', 20, 15),
        zoneId: tz,
        bodyRaw: 'Publish Stage 3 Standalone Cloud Web App to GitHub Pages and test Weekly Digest templates.',
        visibleTags: ['projects/threadlog'],
        hiddenAutoTags: [],
        rejectedTags: [],
        bookmarksPipe: '',
        mediaDriveIds: [],
        replyToId: null,
        updatedAtIso: null,
        deleted: false,
        taskStatus: 'TODO',
        reactions: [],
        taskPriority: 'HIGH',
        isHighlighted: false,
        archivedAtIso: null,
      },
    ];

    this._entryRows = sampleEntries;
    this._tagRows = this._ensureTagIds(synthesizeTagTreeFromEntries(sampleEntries));
    this._lastRemoteChecksum = null;
    this._lastSyncedHashes = {};
    this._hasPendingLocalChanges = false;
    this._setSyncStatus('local');
    await this._persistWorkspace();
    this._emitChange({ type: 'sample_loaded' });
    return { entryCount: sampleEntries.length };
  }

  async disconnect() {
    this._clearTimers();
    const token = this._accessToken;
    this._accessToken = null;
    this._tokenExpiresAtMs = 0;
    this.mode = null;
    this._pendingConflictDiff = null;
    this._setSyncStatus('idle');
    this._emitStatus('disconnected');

    // Best-effort Google token revocation
    if (token && globalThis.google?.accounts?.oauth2?.revoke) {
      try {
        globalThis.google.accounts.oauth2.revoke(token, () => {});
      } catch {
        // Ignore revocation errors.
      }
    }
  }

  /* ==================== Subscriptions & Status ==================== */

  subscribeChanges(onChange, onStatusChange) {
    if (onChange) this._changeListeners.add(onChange);
    if (onStatusChange) {
      this._statusListeners.add(onStatusChange);
      onStatusChange(this.mode === 'cloud' ? 'live' : this.mode === 'offline' ? 'live' : 'disconnected');
    }

    // In cloud mode, gently poll Sheets every 60s when visible to catch Android updates.
    if (this.mode === 'cloud' && !this._pollTimer && typeof setInterval !== 'undefined') {
      this._pollTimer = setInterval(() => {
        if (typeof document !== 'undefined' && document.hidden) return;
        if (this.isAuthenticated() && !this._pendingConflictDiff && !this._syncInFlight) {
          this.syncNow().catch(() => {});
        }
      }, 60_000);
    }

    return () => {
      if (onChange) this._changeListeners.delete(onChange);
      if (onStatusChange) this._statusListeners.delete(onStatusChange);
      if (this._changeListeners.size === 0 && this._pollTimer) {
        clearInterval(this._pollTimer);
        this._pollTimer = null;
      }
    };
  }

  _emitChange(payload) {
    for (const cb of this._changeListeners) {
      try {
        cb(payload);
      } catch {
        // Ignore listener errors.
      }
    }
  }

  _emitStatus(status) {
    for (const cb of this._statusListeners) {
      try {
        cb(status);
      } catch {
        // Ignore listener errors.
      }
    }
  }

  _setSyncStatus(status, errorMessage = null) {
    this._syncStatus = status;
    this._syncError = errorMessage;
    this.onSyncStateChange?.({
      mode: this.mode,
      status,
      error: errorMessage,
      lastSyncAtIso: this._lastSyncAtIso,
      hasPendingLocalChanges: this._hasPendingLocalChanges,
      hasConflict: Boolean(this._pendingConflictDiff),
    });
    if (status === 'synced' || status === 'local') {
      this._emitStatus('live');
    } else if (status === 'syncing') {
      this._emitStatus('reconnecting');
    } else if (status === 'error' || status === 'idle') {
      this._emitStatus('disconnected');
    }
  }

  _clearTimers() {
    if (this._pushTimer) {
      clearTimeout(this._pushTimer);
      this._pushTimer = null;
    }
    if (this._pollTimer) {
      clearInterval(this._pollTimer);
      this._pollTimer = null;
    }
  }

  /* ==================== Pull-Before-Push Safe 2-Way Sync ==================== */

  _scheduleCloudSync() {
    if (this.mode !== 'cloud') return;
    if (this._pushTimer) clearTimeout(this._pushTimer);
    this._pushTimer = setTimeout(() => {
      this._pushTimer = null;
      this.syncNow().catch(() => {});
    }, 850);
  }

  /**
   * Perform a safe pull-before-push 2-way sync with Google Sheets.
   * Never overwrites concurrent remote edits; pauses and invokes `onSyncConflict` on conflicts.
   */
  async syncNow() {
    if (this.mode !== 'cloud') {
      return { status: 'local' };
    }
    if (!this.spreadsheetId) {
      throw new AdapterError('No Google Spreadsheet linked', 400, 'NO_SPREADSHEET');
    }
    if (this._syncInFlight) {
      return this._syncInFlight;
    }

    const run = async () => {
      this._setSyncStatus('syncing');
      try {
        const remote = await this.readWorkbook(this.spreadsheetId);
        // Compare the sheet's actual contents, not its stored SyncMeta checksum, so rows
        // edited by hand in Google Sheets are noticed.
        const remoteChecksum = await computeContentChecksum(remote);
        const remoteChanged = remoteChecksum !== this._lastRemoteChecksum;

        if (remoteChanged) {
          const diff = await computeSyncDiff({
            localEntries: this._entryRows,
            localTags: this._tagRows,
            lastSyncedHashes: this._lastSyncedHashes,
            remoteWorkbook: remote,
          });

          if (diff.conflicts.length > 0) {
            this._pendingConflictDiff = diff;
            this._setSyncStatus('conflict', `${diff.conflicts.length} sync conflict(s) require resolution`);
            this.onSyncConflict?.(diff);
            return { status: 'conflict', diff };
          }

          const hasIncoming =
            diff.newItems.length > 0 ||
            diff.editedItems.length > 0 ||
            diff.deletedItems.length > 0 ||
            diff.tagChangesCount > 0;

          if (hasIncoming) {
            const merged = applySyncMerge({
              localEntries: this._entryRows,
              localTags: this._tagRows,
              diff,
              resolutions: {},
            });
            this._entryRows = merged.entries;
            this._tagRows = this._ensureTagIds(merged.tags);
            this._emitChange({ type: 'remote_merged' });
          }
          this._lastRemoteChecksum = remoteChecksum;
        }

        const currentWb = await this._buildCurrentWorkbook();
        if (
          this._hasPendingLocalChanges ||
          currentWb.meta.checksum !== remote.meta.checksum ||
          (await computeContentChecksum(currentWb)) !== remoteChecksum
        ) {
          await this.writeWorkbook(this.spreadsheetId, currentWb);
          this._lastRemoteChecksum = await computeContentChecksum(currentWb);
          this._lastSyncedHashes = await this._computeHashesMap(currentWb.entries);
          this._hasPendingLocalChanges = false;
        } else {
          this._lastSyncedHashes = await this._computeHashesMap(this._entryRows);
        }

        this._pendingConflictDiff = null;
        this._lastSyncAtIso = new Date().toISOString();
        this._setSyncStatus('synced');
        await this._persistWorkspace();
        return { status: 'synced', checksum: this._lastRemoteChecksum };
      } catch (err) {
        if (err?.status === 401) {
          this._accessToken = null;
          this._tokenExpiresAtMs = 0;
          this._setSyncStatus('error', 'Google session expired. Please reconnect.');
          this.onUnauthorized?.();
        } else {
          this._setSyncStatus('error', err?.message || 'Sync failed');
        }
        throw err;
      } finally {
        this._syncInFlight = null;
      }
    };

    this._syncInFlight = run();
    return this._syncInFlight;
  }

  /**
   * Apply user conflict resolutions (`KEEP_LOCAL` / `KEEP_REMOTE` / `KEEP_BOTH`)
   * and push the merged workbook to Google Sheets.
   *
   * @param {Record<string, 'KEEP_LOCAL'|'KEEP_REMOTE'|'KEEP_BOTH'>} resolutions
   */
  async resolveSyncConflicts(resolutions = {}) {
    if (!this._pendingConflictDiff) {
      return { status: 'synced' };
    }
    const diff = this._pendingConflictDiff;
    const merged = applySyncMerge({
      localEntries: this._entryRows,
      localTags: this._tagRows,
      diff,
      resolutions,
    });
    this._entryRows = merged.entries;
    this._tagRows = this._ensureTagIds(merged.tags);
    this._pendingConflictDiff = null;
    this._hasPendingLocalChanges = true;

    const currentWb = await this._buildCurrentWorkbook();
    if (this.mode === 'cloud' && this.spreadsheetId) {
      this._setSyncStatus('syncing');
      await this.writeWorkbook(this.spreadsheetId, currentWb);
      this._lastRemoteChecksum = await computeContentChecksum(currentWb);
      this._lastSyncedHashes = await this._computeHashesMap(currentWb.entries);
      this._hasPendingLocalChanges = false;
      this._lastSyncAtIso = new Date().toISOString();
      this._setSyncStatus('synced');
    }

    await this._persistWorkspace();
    this._emitChange({ type: 'conflicts_resolved' });
    return { status: 'synced', checksum: this._lastRemoteChecksum };
  }

  async _adoptRemoteWorkbook(remote) {
    this._entryRows = (remote.entries || []).map((row) => ({
      ...row,
      entryId: row.entryId || generateUuidV7(),
    }));
    const rawTags =
      Array.isArray(remote.tags) && remote.tags.length > 0
        ? remote.tags
        : synthesizeTagTreeFromEntries(this._entryRows);
    this._tagRows = this._ensureTagIds(rawTags);
    this._lastRemoteChecksum = await computeContentChecksum(remote);
    this._lastSyncedHashes = await this._computeHashesMap(this._entryRows);
    this._hasPendingLocalChanges = false;
  }

  async _computeHashesMap(entries) {
    const out = {};
    for (const row of entries || []) {
      if (row.entryId) {
        out[row.entryId] = await computeRemoteRowContentHash(row);
      }
    }
    return out;
  }

  async _buildCurrentWorkbook() {
    const sortedEntries = [...this._entryRows].sort((a, b) => {
      const ta = parseIsoToEpochMs(a.createdAtIso) ?? 0;
      const tb = parseIsoToEpochMs(b.createdAtIso) ?? 0;
      if (ta !== tb) return ta - tb;
      return String(a.entryId).localeCompare(String(b.entryId));
    });
    const sortedTags = [...this._tagRows].sort(
      (a, b) =>
        normalizeTagPath(a.fullPath).toLowerCase().localeCompare(normalizeTagPath(b.fullPath).toLowerCase()) ||
        String(a.tagId).localeCompare(String(b.tagId)),
    );
    const checksum = await computeWorkbookChecksum(sortedEntries, sortedTags);
    return {
      entries: sortedEntries,
      tags: sortedTags,
      meta: {
        schemaVersion: SCHEMA_VERSION,
        lastExportIso: new Date().toISOString(),
        deviceId: this.deviceId,
        entryCount: sortedEntries.length,
        checksum,
      },
    };
  }

  async _persistWorkspace() {
    await this.persistence.saveState({
      entries: this._entryRows,
      tags: this._tagRows,
      lastRemoteChecksum: this._lastRemoteChecksum,
      lastSyncedHashes: this._lastSyncedHashes,
      lastSyncAtIso: this._lastSyncAtIso,
    });
  }

  /* ==================== Google Sheets API v4 & Drive API v3 ==================== */

  async _googleFetch(url, options = {}) {
    if (!this.fetchImpl) {
      throw new AdapterError('Fetch API unavailable', 0, 'NO_FETCH');
    }
    if (!this._accessToken) {
      throw new AdapterError('Not authenticated with Google', 401, 'UNAUTHORIZED');
    }

    const headers = {
      Authorization: `Bearer ${this._accessToken}`,
      ...(options.headers || {}),
    };

    let response;
    try {
      response = await this.fetchImpl(url, {
        ...options,
        headers,
      });
    } catch (err) {
      throw new AdapterError(err?.message || 'Network error calling Google API', 0, 'NETWORK_ERROR', { details: err });
    }

    if (response.status === 401) {
      throw new AdapterError('Google OAuth token expired or unauthorized (401)', 401, 'UNAUTHORIZED');
    }

    if (options.expectBinary) {
      if (!response.ok) {
        const errText = await response.text().catch(() => '');
        throw new AdapterError(`Google API error ${response.status}: ${errText.slice(0, 240)}`, response.status, `HTTP_${response.status}`);
      }
      return new Uint8Array(await response.arrayBuffer());
    }

    const text = response.status === 204 ? '' : await response.text();
    let parsed = null;
    if (text) {
      try {
        parsed = JSON.parse(text);
      } catch {
        parsed = { message: text };
      }
    }

    if (!response.ok) {
      const msg = parsed?.error?.message || parsed?.message || `Google API error ${response.status}`;
      throw new AdapterError(msg, response.status, `HTTP_${response.status}`, { details: parsed });
    }
    return parsed ?? {};
  }

  async isFileActive(fileId) {
    if (!fileId) return false;
    const url = `${this.driveBaseUrl}/drive/v3/files/${encodeURIComponent(fileId)}?fields=id,trashed`;
    try {
      const data = await this._googleFetch(url, { method: 'GET' });
      return Boolean(data?.id && !data.trashed);
    } catch (err) {
      if (err?.status === 404) return false;
      throw err;
    }
  }

  async findExistingSpreadsheet(title = DEFAULT_SPREADSHEET_TITLE) {
    const q = `name = '${escapeDriveQueryLiteral(title)}' and mimeType = 'application/vnd.google-apps.spreadsheet' and trashed = false`;
    const params = new URLSearchParams({
      q,
      orderBy: 'modifiedTime desc',
      pageSize: '1',
      fields: 'files(id,name)',
    });
    const data = await this._googleFetch(`${this.driveBaseUrl}/drive/v3/files?${params}`, { method: 'GET' });
    return data?.files?.[0]?.id || null;
  }

  async findExistingMediaFolder(folderName = DEFAULT_MEDIA_FOLDER_NAME) {
    const q = `name = '${escapeDriveQueryLiteral(folderName)}' and mimeType = 'application/vnd.google-apps.folder' and trashed = false`;
    const params = new URLSearchParams({
      q,
      orderBy: 'modifiedTime desc',
      pageSize: '1',
      fields: 'files(id,name)',
    });
    const data = await this._googleFetch(`${this.driveBaseUrl}/drive/v3/files?${params}`, { method: 'GET' });
    return data?.files?.[0]?.id || null;
  }

  async ensureMediaFolder() {
    if (this.mediaFolderId) {
      const active = await this.isFileActive(this.mediaFolderId);
      if (active) return this.mediaFolderId;
    }
    const found = await this.findExistingMediaFolder(DEFAULT_MEDIA_FOLDER_NAME);
    if (found) {
      this.mediaFolderId = found;
      this._saveConfig();
      return found;
    }

    const created = await this._googleFetch(`${this.driveBaseUrl}/drive/v3/files?fields=id`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json; charset=utf-8' },
      body: JSON.stringify({
        name: DEFAULT_MEDIA_FOLDER_NAME,
        mimeType: 'application/vnd.google-apps.folder',
      }),
    });
    if (!created?.id) {
      throw new AdapterError('Google Drive API did not return folder id', 500, 'DRIVE_ERROR');
    }
    this.mediaFolderId = created.id;
    this._saveConfig();
    return created.id;
  }

  async createWorkbookSpreadsheet(title = DEFAULT_SPREADSHEET_TITLE) {
    const data = await this._googleFetch(`${this.sheetsBaseUrl}/v4/spreadsheets`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json; charset=utf-8' },
      body: JSON.stringify({
        properties: { title },
        sheets: [
          { properties: { title: TAB_ENTRIES } },
          { properties: { title: TAB_TAG_TREE } },
          { properties: { title: TAB_SYNC_META } },
        ],
      }),
    });
    if (!data?.spreadsheetId) {
      throw new AdapterError('Google Sheets API did not return spreadsheetId', 500, 'SHEETS_ERROR');
    }
    return data.spreadsheetId;
  }

  async readWorkbook(spreadsheetId) {
    const params = new URLSearchParams();
    params.append('ranges', `${TAB_ENTRIES}!A1:Q`);
    params.append('ranges', `${TAB_TAG_TREE}!A1:F`);
    params.append('ranges', `${TAB_SYNC_META}!A1:G`);

    const data = await this._googleFetch(
      `${this.sheetsBaseUrl}/v4/spreadsheets/${encodeURIComponent(spreadsheetId)}/values:batchGet?${params}`,
      { method: 'GET' },
    );

    const ranges = Array.isArray(data?.valueRanges) ? data.valueRanges : [];
    const findTab = (tabName, fallbackIdx) => {
      const match = ranges.find((r) => {
        const prefix = String(r?.range ?? '').split('!')[0].trim().replace(/^'+|'+$/g, '');
        return prefix.toLowerCase() === tabName.toLowerCase();
      });
      return (match || ranges[fallbackIdx])?.values || [];
    };

    return tableRowsToWorkbook({
      entryRows: findTab(TAB_ENTRIES, 0),
      tagRows: findTab(TAB_TAG_TREE, 1),
      metaRows: findTab(TAB_SYNC_META, 2),
    });
  }

  async writeWorkbook(spreadsheetId, workbook) {
    // 1. Clear stale rows across all three tabs.
    await this._googleFetch(
      `${this.sheetsBaseUrl}/v4/spreadsheets/${encodeURIComponent(spreadsheetId)}/values:batchClear`,
      {
        method: 'POST',
        headers: { 'Content-Type': 'application/json; charset=utf-8' },
        body: JSON.stringify({
          ranges: [`${TAB_ENTRIES}!A:Q`, `${TAB_TAG_TREE}!A:F`, `${TAB_SYNC_META}!A:G`],
        }),
      },
    );

    // 2. Atomically batch-update all three tabs.
    await this._googleFetch(
      `${this.sheetsBaseUrl}/v4/spreadsheets/${encodeURIComponent(spreadsheetId)}/values:batchUpdate`,
      {
        method: 'POST',
        headers: { 'Content-Type': 'application/json; charset=utf-8' },
        body: JSON.stringify({
          valueInputOption: 'RAW',
          data: [
            { range: `${TAB_ENTRIES}!A1`, values: entriesToTableRows(workbook.entries) },
            { range: `${TAB_TAG_TREE}!A1`, values: tagsToTableRows(workbook.tags) },
            { range: `${TAB_SYNC_META}!A1`, values: metaToTableRows(workbook.meta) },
          ],
        }),
      },
    );
  }

  async uploadDriveMediaFile(folderId, filename, mimeType, bytes) {
    if (bytes.byteLength > MAX_MEDIA_BYTES) {
      throw new AdapterError(`Media upload exceeds 640 KiB ceiling (${bytes.byteLength} bytes)`, 413, 'MEDIA_TOO_LARGE');
    }
    const boundary = `threadlog_${generateUuidV7().replace(/-/g, '')}`;
    const encoder = new TextEncoder();
    const metaPart = encoder.encode(
      `--${boundary}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n` +
        JSON.stringify({ name: filename, parents: [folderId] }) +
        `\r\n--${boundary}\r\nContent-Type: ${mimeType}\r\n\r\n`,
    );
    const closingPart = encoder.encode(`\r\n--${boundary}--`);

    const combined = new Uint8Array(metaPart.length + bytes.length + closingPart.length);
    combined.set(metaPart, 0);
    combined.set(bytes, metaPart.length);
    combined.set(closingPart, metaPart.length + bytes.length);

    const data = await this._googleFetch(
      `${this.driveBaseUrl}/upload/drive/v3/files?uploadType=multipart&fields=id`,
      {
        method: 'POST',
        headers: { 'Content-Type': `multipart/related; boundary=${boundary}` },
        body: combined,
      },
    );
    if (!data?.id) {
      throw new AdapterError('Google Drive upload did not return file id', 500, 'DRIVE_UPLOAD_ERROR');
    }
    return data.id;
  }

  async downloadDriveMediaFile(driveFileId) {
    const bytes = await this._googleFetch(
      `${this.driveBaseUrl}/drive/v3/files/${encodeURIComponent(driveFileId)}?alt=media`,
      { method: 'GET', expectBinary: true },
    );
    if (bytes.byteLength > MAX_MEDIA_BYTES) {
      throw new AdapterError(`Remote media exceeds 640 KiB ceiling (${bytes.byteLength} bytes)`, 413, 'MEDIA_TOO_LARGE');
    }
    return bytes;
  }

  /* ==================== Hydration & Query Engine (DataAdapter) ==================== */

  _ensureTagIds(tagRows) {
    const byPath = new Map();
    for (const raw of tagRows || []) {
      const fullPath = normalizeTagPath(raw.fullPath);
      if (!fullPath) continue;
      const key = fullPath.toLowerCase();
      if (!byPath.has(key)) {
        const cat = inferRootCategory(fullPath);
        byPath.set(key, {
          tagId: raw.tagId || generateUuidV7(),
          fullPath,
          leafName: raw.leafName || fullPath.split('/').pop() || fullPath,
          rootCategory: raw.rootCategory || cat.key,
          colorToken: raw.colorToken || 'default',
          aliases: Array.isArray(raw.aliases) ? raw.aliases : [],
        });
      }
    }
    return Array.from(byPath.values());
  }

  _ensureTagPathHierarchy(fullPath) {
    const norm = normalizeTagPath(fullPath);
    if (!norm) return null;
    const segments = norm.split('/');
    let prefix = '';
    let leafTag = null;

    for (let i = 0; i < segments.length; i += 1) {
      prefix = i === 0 ? segments[i] : `${prefix}/${segments[i]}`;
      const existing = this._tagRows.find(
        (t) => normalizeTagPath(t.fullPath).toLowerCase() === prefix.toLowerCase(),
      );
      if (existing) {
        leafTag = existing;
      } else {
        const cat = inferRootCategory(prefix);
        const created = {
          tagId: generateUuidV7(),
          fullPath: prefix,
          leafName: segments[i],
          rootCategory: cat.key,
          colorToken: 'default',
          aliases: [],
        };
        this._tagRows.push(created);
        leafTag = created;
      }
    }
    return leafTag;
  }

  _buildTagRecordsWithStats() {
    const activeEntries = this._entryRows.filter((e) => !e.deleted && !e.archivedAtIso);
    const byPathLower = new Map();
    for (const t of this._tagRows) {
      byPathLower.set(normalizeTagPath(t.fullPath).toLowerCase(), t);
    }

    const stats = new Map();
    for (const entry of activeEntries) {
      const ms = parseIsoToEpochMs(entry.createdAtIso) ?? 0;
      const isOpenTodo = normalizeTaskStatus(entry.taskStatus) === 'TODO';
      const paths = new Set((entry.visibleTags || []).map((p) => normalizeTagPath(p).toLowerCase()).filter(Boolean));
      for (const p of paths) {
        // Count on exact tag AND all ancestors (hierarchical subtree counts).
        const segs = p.split('/');
        let prefix = '';
        for (let i = 0; i < segs.length; i += 1) {
          prefix = i === 0 ? segs[i] : `${prefix}/${segs[i]}`;
          const prev = stats.get(prefix) || { count: 0, openTodos: 0, latestMs: null, latestPreview: null };
          prev.count += 1;
          if (isOpenTodo) prev.openTodos += 1;
          if (prev.latestMs === null || ms > prev.latestMs) {
            prev.latestMs = ms;
            prev.latestPreview = stripWhatsAppMarkdown(entry.bodyRaw).slice(0, 80);
          }
          stats.set(prefix, prev);
        }
      }
    }

    return this._tagRows.map((t) => {
      const norm = normalizeTagPath(t.fullPath);
      const lower = norm.toLowerCase();
      const parentPath = norm.includes('/') ? norm.slice(0, norm.lastIndexOf('/')).toLowerCase() : null;
      const parent = parentPath ? byPathLower.get(parentPath) : null;
      const st = stats.get(lower) || { count: 0, openTodos: 0, latestMs: null, latestPreview: null };
      const cat = inferRootCategory(norm);
      return {
        id: t.tagId,
        parentId: parent ? parent.tagId : null,
        fullPath: norm,
        leafName: t.leafName || norm.split('/').pop() || norm,
        rootCategory: String(t.rootCategory || cat.enumName).toUpperCase(),
        colorToken: t.colorToken || 'default',
        aliases: t.aliases || [],
        entryCount: st.count,
        openTodoCount: st.openTodos,
        latestCreatedAtMs: st.latestMs,
        latestPreview: st.latestPreview,
      };
    });
  }

  _hydrateEntries(rows) {
    const tagByLower = new Map();
    for (const t of this._tagRows) {
      const norm = normalizeTagPath(t.fullPath);
      const cat = inferRootCategory(norm);
      tagByLower.set(norm.toLowerCase(), {
        id: t.tagId,
        fullPath: norm,
        leafName: t.leafName || norm.split('/').pop() || norm,
        rootCategory: String(t.rootCategory || cat.enumName).toUpperCase(),
        colorToken: t.colorToken || 'default',
        aliases: t.aliases || [],
      });
    }

    // Compute per-day chronological ordinal (1-indexed) across all non-deleted entries.
    const activeAll = this._entryRows.filter((r) => !r.deleted);
    const ordinalById = new Map();
    const byDate = new Map();
    for (const r of activeAll) {
      const ms = parseIsoToEpochMs(r.createdAtIso) ?? 0;
      const dateKey = getLocalDateKey(ms, r.zoneId || undefined);
      const list = byDate.get(dateKey) || [];
      list.push({ id: r.entryId, ms });
      byDate.set(dateKey, list);
    }
    for (const list of byDate.values()) {
      list.sort((a, b) => a.ms - b.ms || a.id.localeCompare(b.id));
      list.forEach((item, idx) => ordinalById.set(item.id, idx + 1));
    }

    const rowById = new Map(this._entryRows.map((r) => [r.entryId, r]));

    return rows.map((row) => {
      const createdAtMs = parseIsoToEpochMs(row.createdAtIso) ?? Date.now();
      const updatedAtMs = row.updatedAtIso ? parseIsoToEpochMs(row.updatedAtIso) : null;
      const archivedAtMs = row.archivedAtIso ? parseIsoToEpochMs(row.archivedAtIso) : null;
      const zoneId = row.zoneId || Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
      const localDate = getLocalDateKey(createdAtMs, zoneId);

      const tags = (row.visibleTags || [])
        .map((path) => {
          const norm = normalizeTagPath(path);
          if (!norm) return null;
          const existing = tagByLower.get(norm.toLowerCase());
          if (existing) return { ...existing, state: 'USER' };
          const cat = inferRootCategory(norm);
          return {
            id: `tag:${norm.toLowerCase()}`,
            fullPath: norm,
            leafName: norm.split('/').pop() || norm,
            rootCategory: cat.enumName,
            colorToken: 'default',
            state: 'USER',
          };
        })
        .filter(Boolean);

      const bookmarks = decodeBookmarksPipe(row.bookmarksPipe).map((bm, idx) => ({
        id: `${row.entryId}:bm:${idx}`,
        urlRaw: bm.url,
        title: bm.title,
        domain: extractDomain(bm.url),
        siteName: extractDomain(bm.url),
        description: null,
        isCollapsed: false,
        hasThumbnail: false,
      }));

      const attachments = (row.mediaDriveIds || [])
        .map((tok, idx) => {
          const parsed = parseMediaToken(tok);
          if (!parsed) return null;
          const attId = parsed.sha256 || parsed.primaryId || `${row.entryId}:att:${idx}`;
          if (parsed.sha256 && !this._mediaById.has(attId)) {
            this._mediaById.set(attId, {
              sha256: parsed.sha256,
              driveFileId: parsed.isLocalPath ? null : parsed.primaryId,
              mimeType: parsed.mimeType || 'image/jpeg',
            });
          }
          return {
            id: attId,
            sha256: parsed.sha256,
            driveFileId: parsed.isLocalPath ? null : parsed.primaryId,
            localFilename: parsed.isLocalPath ? parsed.primaryId : `media/${parsed.sha256 || attId}.jpg`,
            mimeType: parsed.mimeType || 'image/jpeg',
          };
        })
        .filter(Boolean);

      let replyPreview = null;
      if (row.replyToId) {
        const parent = rowById.get(row.replyToId);
        if (parent) {
          replyPreview = {
            id: parent.entryId,
            bodyPlain: stripWhatsAppMarkdown(parent.bodyRaw).slice(0, 140),
            createdAtMs: parseIsoToEpochMs(parent.createdAtIso) ?? 0,
          };
        }
      }

      return {
        id: row.entryId,
        createdAtMs,
        zoneId,
        localDate,
        bodyRaw: row.bodyRaw || '',
        bodyPlain: stripWhatsAppMarkdown(row.bodyRaw || ''),
        replyToId: row.replyToId || null,
        replyPreview,
        updatedAtMs,
        isEdited: Boolean(updatedAtMs && updatedAtMs > createdAtMs),
        archivedAtMs,
        isArchived: Boolean(archivedAtMs != null),
        taskStatus: normalizeTaskStatus(row.taskStatus),
        taskPriority: normalizeTaskPriority(row.taskPriority),
        isHighlighted: Boolean(row.isHighlighted),
        reactions: Array.isArray(row.reactions) ? [...row.reactions] : [],
        dailyOrdinal: ordinalById.get(row.entryId) || 1,
        tags,
        bookmarks,
        attachments,
      };
    });
  }

  async getTags() {
    const active = this._entryRows.filter((e) => !e.deleted && !e.archivedAtIso);
    const archived = this._entryRows.filter((e) => !e.deleted && Boolean(e.archivedAtIso));
    const openTodos = active.filter((e) => normalizeTaskStatus(e.taskStatus) === 'TODO');
    const doneTodos = active.filter((e) => normalizeTaskStatus(e.taskStatus) === 'DONE');

    const tags = this._buildTagRecordsWithStats();
    const recentTags = sortTags(tags, 'RECENT').slice(0, 10);

    return {
      tagSortOrder: this.tagSortOrder,
      overview: {
        allCount: active.length,
        openTodoCount: openTodos.length,
        completedTodoCount: doneTodos.length,
        archivedCount: archived.length,
      },
      tags,
      recentTags,
    };
  }

  async getEntries(params = {}) {
    const mode = params.mode || 'all';
    let rows = this._entryRows.filter((r) => !r.deleted);

    if (mode === 'archived') {
      rows = rows.filter((r) => Boolean(r.archivedAtIso));
    } else {
      rows = rows.filter((r) => !r.archivedAtIso);
    }

    // Resolve tag path filter (exact or descendant subtree)
    let filterTagPath = params.tagPath ? normalizeTagPath(params.tagPath).toLowerCase() : '';
    if (!filterTagPath && params.tagId) {
      const t = this._tagRows.find((x) => x.tagId === params.tagId);
      if (t) filterTagPath = normalizeTagPath(t.fullPath).toLowerCase();
    }

    if (filterTagPath) {
      rows = rows.filter((r) =>
        (r.visibleTags || []).some((vp) => {
          const norm = normalizeTagPath(vp).toLowerCase();
          return norm === filterTagPath || norm.startsWith(`${filterTagPath}/`);
        }),
      );
    }

    if (mode === 'all') {
      if (params.untaggedOnly) {
        rows = rows.filter((r) => (r.visibleTags || []).length === 0);
      }
      if (params.hideTodos) {
        rows = rows.filter((r) => normalizeTaskStatus(r.taskStatus) === 'NONE');
      }
    }

    // Compute scoped TODO counts before applying todoMode filter
    const todoOpenCount = rows.filter((r) => normalizeTaskStatus(r.taskStatus) === 'TODO').length;
    const todoCompletedCount = rows.filter((r) => normalizeTaskStatus(r.taskStatus) === 'DONE').length;

    const todoMode = params.todoMode ? String(params.todoMode).toUpperCase() : null;
    if (mode === 'todos' || todoMode) {
      const effectiveTodoMode = todoMode || 'OPEN';
      if (effectiveTodoMode === 'OPEN') {
        rows = rows.filter((r) => normalizeTaskStatus(r.taskStatus) === 'TODO');
      } else if (effectiveTodoMode === 'DONE' || effectiveTodoMode === 'COMPLETED') {
        rows = rows.filter((r) => normalizeTaskStatus(r.taskStatus) === 'DONE');
      } else {
        rows = rows.filter((r) => normalizeTaskStatus(r.taskStatus) !== 'NONE');
      }
      if (params.priority) {
        const prio = normalizeTaskPriority(params.priority);
        rows = rows.filter((r) => normalizeTaskPriority(r.taskPriority) === prio);
      }
    }

    if (params.q && String(params.q).trim()) {
      const needle = String(params.q).trim().toLowerCase();
      rows = rows.filter((r) => {
        if ((r.bodyRaw || '').toLowerCase().includes(needle)) return true;
        if ((r.visibleTags || []).some((t) => t.toLowerCase().includes(needle))) return true;
        if ((r.bookmarksPipe || '').toLowerCase().includes(needle)) return true;
        return false;
      });
    }

    // Sort newest first (or priority desc then newest first)
    const sortMode = String(params.sort || 'NEWEST').toUpperCase();
    rows.sort((a, b) => {
      if (sortMode === 'PRIORITY') {
        const pw =
          (PRIORITY_WEIGHT[normalizeTaskPriority(b.taskPriority)] ?? 0) -
          (PRIORITY_WEIGHT[normalizeTaskPriority(a.taskPriority)] ?? 0);
        if (pw !== 0) return pw;
      }
      const ta = parseIsoToEpochMs(a.createdAtIso) ?? 0;
      const tb = parseIsoToEpochMs(b.createdAtIso) ?? 0;
      if (tb !== ta) return tb - ta;
      return String(b.entryId).localeCompare(String(a.entryId));
    });

    const offset = Math.max(0, Number(params.offset || 0));
    const limit = Math.max(1, Number(params.limit || 50));
    const sliced = rows.slice(offset, offset + limit);
    const hasMore = offset + sliced.length < rows.length;

    return {
      entries: this._hydrateEntries(sliced),
      hasMore,
      todoCounts: {
        openCount: todoOpenCount,
        completedCount: todoCompletedCount,
      },
    };
  }

  /**
   * Retrieve all non-deleted hydrated entries (optionally filtered to `[startDate, endDate]` inclusive
   * in each entry's local date `YYYY-MM-DD`). Used by the Stage 3 Weekly Digest generator.
   *
   * @param {Object} [opts]
   * @param {string|null} [opts.startDate] YYYY-MM-DD
   * @param {string|null} [opts.endDate] YYYY-MM-DD
   * @param {boolean} [opts.includeArchived=false]
   * @returns {Promise<Object[]>}
   */
  async getAllEntries({ startDate = null, endDate = null, includeArchived = false } = {}) {
    let rows = this._entryRows.filter((r) => !r.deleted && (includeArchived || !r.archivedAtIso));
    const hydrated = this._hydrateEntries(rows);
    return hydrated.filter((e) => {
      if (startDate && e.localDate < startDate) return false;
      if (endDate && e.localDate > endDate) return false;
      return true;
    });
  }

  /** @param {{ from: string, to: string, tagPath?: string }} params */
  async getEntriesByDate({ from, to, tagPath = '' }) {
    const wanted = normalizeTagPath(tagPath).toLowerCase();
    const entries = (await this.getAllEntries({ startDate: from, endDate: to })).filter(
      (e) =>
        !wanted ||
        e.tags.some((t) => `${normalizeTagPath(t.fullPath).toLowerCase()}/`.startsWith(`${wanted}/`)),
    );
    return { entries };
  }

  /** @param {{ month: string, tagPath?: string }} params */
  async getCalendarMonth({ month, tagPath = '' }) {
    const { entries } = await this.getEntriesByDate({ from: `${month}-01`, to: `${month}-31`, tagPath });
    const days = new Map();
    for (const e of entries) {
      const day = days.get(e.localDate) ?? {
        localDate: e.localDate,
        entryCount: 0,
        openTodoCount: 0,
        completedTodoCount: 0,
      };
      day.entryCount += 1;
      if (e.taskStatus === 'TODO') day.openTodoCount += 1;
      if (e.taskStatus === 'DONE') day.completedTodoCount += 1;
      days.set(e.localDate, day);
    }
    return { days: [...days.values()] };
  }

  async createEntry(payload) {
    const nowMs = payload.createdAtMs != null ? Number(payload.createdAtMs) : Date.now();
    const zoneId = payload.zoneId || Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
    const bodyRaw = String(payload.bodyRaw ?? '');
    const entryId = generateUuidV7(nowMs);

    // Combine explicitly selected tagIds + inline #tag / @person / +project tokens.
    const visiblePathSet = new Set();
    for (const tagId of payload.tagIds || []) {
      const found = this._tagRows.find((t) => t.tagId === tagId);
      if (found) visiblePathSet.add(normalizeTagPath(found.fullPath));
    }
    for (const inlinePath of extractInlineTagPaths(bodyRaw)) {
      const ensured = this._ensureTagPathHierarchy(inlinePath);
      if (ensured) visiblePathSet.add(ensured.fullPath);
    }

    const bookmarks = extractUrlsFromText(bodyRaw).map((urlRaw) => ({ urlRaw, title: null }));
    const mediaDriveIds = (payload.stagedAttachments || []).map((att) => encodeMediaToken(att));

    const isTask = Boolean(payload.isTask);
    const taskStatus = isTask ? 'TODO' : 'NONE';
    const taskPriority = isTask ? normalizeTaskPriority(payload.taskPriority) : 'NONE';

    const row = {
      entryId,
      createdAtIso: formatEpochMsWithZone(nowMs, zoneId),
      zoneId,
      bodyRaw,
      visibleTags: Array.from(visiblePathSet).sort(),
      hiddenAutoTags: [],
      rejectedTags: [],
      bookmarksPipe: encodeBookmarksPipe(bookmarks),
      mediaDriveIds,
      replyToId: payload.replyToId || null,
      updatedAtIso: null,
      deleted: false,
      taskStatus,
      reactions: [],
      taskPriority,
      isHighlighted: Boolean(payload.isHighlighted),
      archivedAtIso: null,
    };

    this._entryRows.push(row);
    this._hasPendingLocalChanges = true;
    await this._persistWorkspace();
    this._emitChange({ type: 'entry_created', id: entryId });
    this._scheduleCloudSync();

    return { entry: this._hydrateEntries([row])[0] };
  }

  async updateEntry(id, patch = {}) {
    const idx = this._entryRows.findIndex((r) => r.entryId === id);
    if (idx === -1) {
      throw new AdapterError(`Entry not found: ${id}`, 404, 'NOT_FOUND');
    }
    const row = { ...this._entryRows[idx] };
    const nowIso = formatEpochMsWithZone(Date.now(), row.zoneId || 'UTC');

    if (patch.bodyRaw !== undefined) {
      row.bodyRaw = String(patch.bodyRaw);
      // Merge newly added inline tags & URLs
      const tagSet = new Set(row.visibleTags || []);
      for (const inlinePath of extractInlineTagPaths(row.bodyRaw)) {
        const ensured = this._ensureTagPathHierarchy(inlinePath);
        if (ensured) tagSet.add(ensured.fullPath);
      }
      row.visibleTags = Array.from(tagSet).sort();

      const existingBms = new Map(decodeBookmarksPipe(row.bookmarksPipe).map((b) => [b.url, b.title]));
      const nextBms = extractUrlsFromText(row.bodyRaw).map((url) => ({
        urlRaw: url,
        title: existingBms.get(url) ?? null,
      }));
      row.bookmarksPipe = encodeBookmarksPipe(nextBms);
      row.updatedAtIso = nowIso;
    }

    if (patch.taskStatus !== undefined) {
      row.taskStatus = normalizeTaskStatus(patch.taskStatus);
      if (row.taskStatus === 'NONE') {
        row.taskPriority = 'NONE';
      }
      row.updatedAtIso = nowIso;
    }

    if (patch.taskPriority !== undefined) {
      row.taskPriority = normalizeTaskPriority(patch.taskPriority);
      if (row.taskPriority !== 'NONE' && row.taskStatus === 'NONE') {
        row.taskStatus = 'TODO';
      }
      row.updatedAtIso = nowIso;
    }

    if (patch.isHighlighted !== undefined) {
      row.isHighlighted = Boolean(patch.isHighlighted);
      row.updatedAtIso = nowIso;
    }

    if (patch.archived !== undefined) {
      row.archivedAtIso = patch.archived ? nowIso : null;
      row.updatedAtIso = nowIso;
    }

    if (patch.toggleReaction) {
      const emoji = String(patch.toggleReaction).trim();
      const set = new Set(row.reactions || []);
      if (set.has(emoji)) set.delete(emoji);
      else set.add(emoji);
      row.reactions = Array.from(set);
      row.updatedAtIso = nowIso;
    }

    if (patch.addTagId) {
      const tag = this._tagRows.find((t) => t.tagId === patch.addTagId);
      if (tag) {
        const set = new Set(row.visibleTags || []);
        set.add(normalizeTagPath(tag.fullPath));
        row.visibleTags = Array.from(set).sort();
        row.updatedAtIso = nowIso;
      }
    }

    if (patch.removeTagId) {
      const tag = this._tagRows.find((t) => t.tagId === patch.removeTagId);
      if (tag) {
        const targetLower = normalizeTagPath(tag.fullPath).toLowerCase();
        row.visibleTags = (row.visibleTags || []).filter(
          (p) => normalizeTagPath(p).toLowerCase() !== targetLower,
        );
        row.updatedAtIso = nowIso;
      }
    }

    this._entryRows[idx] = row;
    this._hasPendingLocalChanges = true;
    await this._persistWorkspace();
    this._emitChange({ type: 'entry_updated', id });
    this._scheduleCloudSync();

    return { entry: this._hydrateEntries([row])[0] };
  }

  async deleteEntry(id) {
    const idx = this._entryRows.findIndex((r) => r.entryId === id);
    if (idx === -1) return;
    this._entryRows[idx] = {
      ...this._entryRows[idx],
      deleted: true,
      updatedAtIso: formatEpochMsWithZone(Date.now(), this._entryRows[idx].zoneId || 'UTC'),
    };
    this._hasPendingLocalChanges = true;
    await this._persistWorkspace();
    this._emitChange({ type: 'entry_deleted', id });
    this._scheduleCloudSync();
  }

  async restoreEntry(id) {
    const idx = this._entryRows.findIndex((r) => r.entryId === id);
    if (idx === -1) return {};
    this._entryRows[idx] = {
      ...this._entryRows[idx],
      deleted: false,
      updatedAtIso: formatEpochMsWithZone(Date.now(), this._entryRows[idx].zoneId || 'UTC'),
    };
    this._hasPendingLocalChanges = true;
    await this._persistWorkspace();
    this._emitChange({ type: 'entry_restored', id });
    this._scheduleCloudSync();
    return { entry: this._hydrateEntries([this._entryRows[idx]])[0] };
  }

  async createTag(fullPath) {
    const created = this._ensureTagPathHierarchy(fullPath);
    if (!created) {
      throw new AdapterError('Tag path must not be empty', 400, 'INVALID_TAG');
    }
    this._hasPendingLocalChanges = true;
    await this._persistWorkspace();
    this._emitChange({ type: 'tag_created', id: created.tagId });
    this._scheduleCloudSync();
    const record = this._buildTagRecordsWithStats().find((t) => t.id === created.tagId);
    return { tag: record };
  }

  async updateTagColor(tagId, colorToken) {
    const idx = this._tagRows.findIndex((t) => t.tagId === tagId);
    if (idx === -1) throw new AdapterError(`Tag not found: ${tagId}`, 404, 'NOT_FOUND');
    this._tagRows[idx] = { ...this._tagRows[idx], colorToken: String(colorToken || 'default').trim() };
    this._hasPendingLocalChanges = true;
    await this._persistWorkspace();
    this._emitChange({ type: 'tag_updated', id: tagId });
    this._scheduleCloudSync();
    const record = this._buildTagRecordsWithStats().find((t) => t.id === tagId);
    return { tag: record };
  }

  async deleteTag(tagId) {
    const target = this._tagRows.find((t) => t.tagId === tagId);
    if (!target) return;
    const targetLower = normalizeTagPath(target.fullPath).toLowerCase();
    this._tagRows = this._tagRows.filter((t) => {
      const p = normalizeTagPath(t.fullPath).toLowerCase();
      return p !== targetLower && !p.startsWith(`${targetLower}/`);
    });
    for (const row of this._entryRows) {
      row.visibleTags = (row.visibleTags || []).filter((p) => {
        const lower = normalizeTagPath(p).toLowerCase();
        return lower !== targetLower && !lower.startsWith(`${targetLower}/`);
      });
    }
    this._hasPendingLocalChanges = true;
    await this._persistWorkspace();
    this._emitChange({ type: 'tag_deleted', id: tagId });
    this._scheduleCloudSync();
  }

  async updateTagSortOrder(tagSortOrder) {
    this.tagSortOrder = String(tagSortOrder || 'RECENT').toUpperCase();
    this._saveConfig();
  }

  /* ==================== Media Upload, Cache & Lazy Drive Download ==================== */

  async _cacheMediaBytes(sha256, bytes, mimeType, filename, driveFileId) {
    let objectUrl = '';
    if (typeof URL !== 'undefined' && typeof URL.createObjectURL === 'function' && typeof Blob !== 'undefined') {
      const prev = this._mediaBySha.get(sha256);
      if (prev?.objectUrl) {
        objectUrl = prev.objectUrl;
      } else {
        objectUrl = URL.createObjectURL(new Blob([bytes], { type: mimeType }));
      }
    }
    const rec = {
      sha256,
      bytes,
      mimeType,
      filename: filename || `media/${sha256}.jpg`,
      driveFileId: driveFileId || this._mediaBySha.get(sha256)?.driveFileId || null,
      objectUrl,
    };
    this._mediaBySha.set(sha256, rec);
    this._mediaById.set(sha256, rec);
    await this.persistence.saveMedia(sha256, {
      sha256,
      bytes,
      mimeType,
      filename: rec.filename,
      driveFileId: rec.driveFileId,
    });
    return rec;
  }

  async _restoreMediaCache() {
    const all = await this.persistence.loadAllMedia();
    for (const [sha, item] of all.entries()) {
      if (item?.bytes) {
        await this._cacheMediaBytes(sha, item.bytes, item.mimeType || 'image/jpeg', item.filename, item.driveFileId);
      }
    }
  }

  async uploadMedia(file) {
    const { bytes, mimeType, width, height } = await compressImageIfNeeded(file);
    const sha256 = await sha256Hex(bytes);
    const ext = mimeType === 'image/png' ? 'png' : mimeType === 'image/webp' ? 'webp' : 'jpg';
    const localFilename = `media/${sha256}.${ext}`;

    let driveFileId = null;
    if (this.mode === 'cloud' && this.isAuthenticated()) {
      const folderId = await this.ensureMediaFolder();
      driveFileId = await this.uploadDriveMediaFile(folderId, `${sha256}.${ext}`, mimeType, bytes);
    }

    await this._cacheMediaBytes(sha256, bytes, mimeType, localFilename, driveFileId);

    return {
      attachment: {
        id: sha256,
        sha256,
        mimeType,
        sizeBytes: bytes.byteLength,
        width,
        height,
        localFilename,
        driveFileId,
      },
    };
  }

  mediaUrl(attachmentId) {
    const cached = this._mediaBySha.get(attachmentId) || this._mediaById.get(attachmentId);
    if (cached?.objectUrl) return cached.objectUrl;
    // Trigger lazy background fetch from Google Drive when in cloud mode
    if (cached?.driveFileId && this.mode === 'cloud' && this.isAuthenticated() && !cached._downloading) {
      cached._downloading = true;
      this.downloadDriveMediaFile(cached.driveFileId)
        .then((bytes) => this._cacheMediaBytes(cached.sha256, bytes, cached.mimeType, null, cached.driveFileId))
        .then(() => this._emitChange({ type: 'media_loaded', id: attachmentId }))
        .catch(() => {
          cached._downloading = false;
        });
    }
    return '';
  }

  thumbnailUrl() {
    return '';
  }
}
