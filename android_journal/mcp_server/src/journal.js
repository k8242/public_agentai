// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

import {
  DEFAULT_SPREADSHEET_TITLE,
  GoogleSheetsDriveAdapter,
  STAGE3_CONFIG_STORAGE_KEY,
} from '../../companion_web/js/api/sheetsAdapter.js';
import {
  ENTRIES_HEADERS,
  SYNC_META_HEADERS,
  TAB_ENTRIES,
  TAB_SYNC_META,
  TAB_TAG_TREE,
  TAG_TREE_HEADERS,
  entriesToTableRows,
  metaToTableRows,
  normalizeTagPath,
  tagsToTableRows,
} from '../../companion_web/js/api/workbook.js';

const DEVICE_ID = 'mcp-server';
// Stands in for the ID of a row typed into the sheet by hand, until an app syncs and assigns a real one.
const UNSYNCED_ID_PREFIX = 'unsynced-row-';
const HEADERS = { [TAB_ENTRIES]: ENTRIES_HEADERS, [TAB_TAG_TREE]: TAG_TREE_HEADERS, [TAB_SYNC_META]: SYNC_META_HEADERS };

/**
 * One reading of the synced spreadsheet, using the web client's parsing and note-building code.
 *
 * Unlike the web client it never rewrites the spreadsheet. The only writes are appended rows and
 * the SyncMeta row, so a mistake or a lost connection here cannot change or remove existing notes.
 */
class SheetSnapshot extends GoogleSheetsDriveAdapter {
  constructor({ fetchImpl, sheetsBaseUrl, driveBaseUrl } = {}) {
    const config = JSON.stringify({ deviceId: DEVICE_ID });
    super({
      fetchImpl,
      sheetsBaseUrl,
      driveBaseUrl,
      useIndexedDb: false,
      storage: { getItem: (key) => (key === STAGE3_CONFIG_STORAGE_KEY ? config : null), setItem() {} },
    });
  }

  /** The web client pushes the whole workbook shortly after a change. Appending replaces that here. */
  _scheduleCloudSync() {}

  async load(accessToken) {
    this._accessToken = accessToken;
    this.spreadsheetId = await this.findExistingSpreadsheet();
    if (!this.spreadsheetId) {
      throw new Error(
        `No "${DEFAULT_SPREADSHEET_TITLE}" spreadsheet is visible. Sync ThreadLog to Google Sheets first, and use an OAuth client from the same Google Cloud project as the app.`,
      );
    }
    const workbook = await this.readWorkbook(this.spreadsheetId);
    workbook.entries.forEach((row, i) => {
      row.entryId ||= `${UNSYNCED_ID_PREFIX}${i + 1}`;
    });
    await this._adoptRemoteWorkbook(workbook);
  }

  _valuesUrl(suffix) {
    return `${this.sheetsBaseUrl}/v4/spreadsheets/${encodeURIComponent(this.spreadsheetId)}/values${suffix}`;
  }

  _sendJson(url, method, body) {
    return this._googleFetch(url, {
      method,
      headers: { 'Content-Type': 'application/json; charset=utf-8' },
      body: JSON.stringify(body),
    });
  }

  /** Rows are appended by position, so refuse if someone moved or renamed columns by hand. */
  async _checkHeaders() {
    const tabs = Object.keys(HEADERS);
    const query = new URLSearchParams(tabs.map((tab) => ['ranges', `${tab}!1:1`]));
    const { valueRanges = [] } = await this._googleFetch(this._valuesUrl(`:batchGet?${query}`));
    tabs.forEach((tab, i) => {
      const actual = valueRanges[i]?.values?.[0] ?? [];
      if (HEADERS[tab].some((name, column) => actual[column] !== name)) {
        throw new Error(
          `The columns of the "${tab}" tab are not in ThreadLog's usual order. Nothing was saved. Tap Sync Now in the app to restore them, then try again.`,
        );
      }
    });
  }

  _append(tab, rows) {
    const query = 'valueInputOption=RAW&insertDataOption=INSERT_ROWS';
    return this._sendJson(this._valuesUrl(`/${encodeURIComponent(`${tab}!A1`)}:append?${query}`), 'POST', { values: rows });
  }

  /** Creates a note exactly as the web client would, then appends it and any new tags. */
  async addNote({ tagPaths, ...payload }) {
    await this._checkHeaders();
    const tagsBefore = new Set(this._tagRows);
    const tagIds = tagPaths.map((path) => this._ensureTagPathHierarchy(path)?.tagId).filter(Boolean);
    const { entry } = await this.createEntry({ ...payload, tagIds });
    const newTags = this._tagRows.filter((tag) => !tagsBefore.has(tag));

    if (newTags.length > 0) {
      await this._append(TAB_TAG_TREE, tagsToTableRows(newTags).slice(1));
    }
    const row = this._entryRows.find((candidate) => candidate.entryId === entry.id);
    try {
      await this._append(TAB_ENTRIES, entriesToTableRows([row]).slice(1));
    } catch (error) {
      if (error.status >= 400 && error.status < 500) throw error;
      throw new Error(`Google did not confirm the save (${error.message}). Search for the note before trying again, so it is not added twice.`);
    }

    // App versions without the fix for issue 1 notice changes only through this checksum.
    const { meta } = await this._buildCurrentWorkbook();
    let warning;
    try {
      const range = `${TAB_SYNC_META}!A2`;
      await this._sendJson(this._valuesUrl(`/${encodeURIComponent(range)}?valueInputOption=RAW`), 'PUT', {
        values: metaToTableRows(meta).slice(1),
      });
    } catch (error) {
      warning = `The note is saved, but updating the sheet's sync record failed: ${error.message}`;
    }
    return { entry, newTagPaths: newTags.map((tag) => tag.fullPath), warning };
  }
}

/** Turns "#Work", "@lex", "+garden", a full path or a bare leaf name into a tag path. */
function resolveTagPath(input, tags) {
  const raw = input.trim();
  const inFolder = (folder) => {
    const name = normalizeTagPath(raw.slice(1));
    return name.toLowerCase().startsWith(`${folder}/`) ? name : `${folder}/${name}`;
  };
  if (raw.startsWith('@')) return inFolder('people');
  if (raw.startsWith('+')) return inFolder('projects');

  const path = normalizeTagPath(raw);
  const lower = path.toLowerCase();
  const exact = tags.find((tag) => tag.fullPath.toLowerCase() === lower);
  if (exact) return exact.fullPath;
  const byLeaf = tags.filter((tag) => tag.leafName.toLowerCase() === lower);
  return byLeaf.length === 1 ? byLeaf[0].fullPath : path;
}

function toNote(entry) {
  return {
    id: entry.id,
    date: entry.localDate,
    created_at: new Date(entry.createdAtMs).toISOString(),
    text: entry.bodyRaw,
    tags: entry.tags.map((tag) => tag.fullPath),
    ...(entry.taskStatus !== 'NONE' && { todo: entry.taskStatus === 'DONE' ? 'done' : 'open' }),
    ...(entry.taskPriority !== 'NONE' && { priority: entry.taskPriority.toLowerCase() }),
    ...(entry.isHighlighted && { highlighted: true }),
    ...(entry.isArchived && { archived: true }),
    ...(entry.replyToId && { reply_to: entry.replyToId }),
    ...(entry.bookmarks.length > 0 && { links: entry.bookmarks.map((b) => ({ url: b.urlRaw, title: b.title })) }),
    ...(entry.attachments.length > 0 && { image_count: entry.attachments.length }),
  };
}

const PRIORITY_ORDER = { HIGH: 3, MEDIUM: 2, LOW: 1, NONE: 0 };

/** The journal operations offered over MCP. Each call reads the spreadsheet afresh. */
export class Journal {
  /** @param {{ getAccessToken: () => Promise<string>, sheetsBaseUrl?: string, driveBaseUrl?: string }} options */
  constructor({ getAccessToken, ...sheetOptions }) {
    this.getAccessToken = getAccessToken;
    this.sheetOptions = sheetOptions;
  }

  async _load() {
    const sheet = new SheetSnapshot(this.sheetOptions);
    await sheet.load(await this.getAccessToken());
    return sheet;
  }

  async search({ query = '', tag, todo, priority, startDate, endDate, includeArchived = false, sort = 'newest', limit = 20, offset = 0 } = {}) {
    const sheet = await this._load();
    const words = query.toLowerCase().split(/\s+/).filter(Boolean);
    const tagPath = tag && resolveTagPath(tag, (await sheet.getTags()).tags).toLowerCase();
    const status = { open: 'TODO', done: 'DONE' }[todo];

    const matches = (await sheet.getAllEntries({ startDate, endDate, includeArchived })).filter((entry) => {
      const paths = entry.tags.map((t) => t.fullPath.toLowerCase());
      if (tagPath && !paths.some((path) => path === tagPath || path.startsWith(`${tagPath}/`))) return false;
      if (todo && (status ? entry.taskStatus !== status : entry.taskStatus === 'NONE')) return false;
      if (priority && entry.taskPriority !== priority.toUpperCase()) return false;
      const haystack = [entry.bodyRaw, ...paths, ...entry.bookmarks.map((b) => b.title ?? '')].join('\n').toLowerCase();
      return words.every((word) => haystack.includes(word));
    });
    matches.sort(
      (a, b) =>
        (sort === 'priority' ? PRIORITY_ORDER[b.taskPriority] - PRIORITY_ORDER[a.taskPriority] : 0) ||
        (sort === 'oldest' ? a.createdAtMs - b.createdAtMs : b.createdAtMs - a.createdAtMs),
    );
    return { total: matches.length, notes: matches.slice(offset, offset + limit).map(toNote) };
  }

  /** A note with the note it replies to and the replies it received. */
  async getNote(id) {
    const entries = await (await this._load()).getAllEntries({ includeArchived: true });
    const entry = entries.find((candidate) => candidate.id === id);
    if (!entry) throw new Error(`There is no note with the ID ${id}. It may have been deleted.`);
    const parent = entries.find((candidate) => candidate.id === entry.replyToId);
    const replies = entries.filter((candidate) => candidate.replyToId === id).sort((a, b) => a.createdAtMs - b.createdAtMs);
    return { note: toNote(entry), in_reply_to: parent ? toNote(parent) : null, replies: replies.map(toNote) };
  }

  async listTags() {
    const { tags, overview } = await (await this._load()).getTags();
    return {
      note_count: overview.allCount,
      open_todo_count: overview.openTodoCount,
      tags: tags
        .map((tag) => ({ path: tag.fullPath, notes: tag.entryCount, open_todos: tag.openTodoCount }))
        .sort((a, b) => b.notes - a.notes || a.path.localeCompare(b.path)),
    };
  }

  async addNote({ text, tags = [], todo = false, priority, replyTo, createdAt }) {
    const sheet = await this._load();
    if (replyTo && !(await sheet.getAllEntries({ includeArchived: true })).some((entry) => entry.id === replyTo)) {
      throw new Error(`There is no note with the ID ${replyTo} to reply to. Nothing was saved.`);
    }
    if (replyTo?.startsWith(UNSYNCED_ID_PREFIX)) {
      throw new Error('That note was typed into the sheet by hand and has no ID yet. Tap Sync Now in the app, then reply to it. Nothing was saved.');
    }
    const known = (await sheet.getTags()).tags;
    const { entry, newTagPaths, warning } = await sheet.addNote({
      bodyRaw: text,
      tagPaths: tags.map((tag) => resolveTagPath(tag, known)),
      isTask: todo || priority !== undefined,
      taskPriority: priority,
      replyToId: replyTo,
      createdAtMs: createdAt === undefined ? undefined : Date.parse(createdAt),
    });
    return { saved: toNote(entry), new_tags: newTagPaths, ...(warning && { warning }) };
  }
}
