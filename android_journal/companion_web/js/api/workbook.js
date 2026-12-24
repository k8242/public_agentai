// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

/**
 * Pure-JS ThreadLog 3-tab workbook mapper, canonical SHA-256 content hasher,
 * UUID v7 generator, and 3-way sync diff engine.
 *
 * Wire-compatible with Android's `WorkbookMapper.kt`, `SyncDiffEngine.kt`,
 * and `ContentHasher.kt` (`Entries!A1:Q`, `TagTree!A1:F`, `SyncMeta!A1:G`).
 */

export const SCHEMA_VERSION = 1;
export const PROVENANCE_APP_NAME = 'ThreadLog';
export const PROVENANCE_SCHEMA_ORIGIN = 'io.github.k8242.threadlog';
export const PROVENANCE_GENERATOR = `${PROVENANCE_APP_NAME} (${PROVENANCE_SCHEMA_ORIGIN})`;
export const PROVENANCE_UPSTREAM_URL = 'https://github.com/k8242/public_agentai';
export const PROVENANCE_LICENSE = 'MIT';

export const TAB_ENTRIES = 'Entries';
export const TAB_TAG_TREE = 'TagTree';
export const TAB_SYNC_META = 'SyncMeta';

export const ENTRIES_HEADERS = Object.freeze([
  'entry_id',
  'created_at_iso',
  'zone_id',
  'body_raw',
  'visible_tags',
  'hidden_auto_tags',
  'rejected_tags',
  'bookmarks_pipe',
  'media_drive_ids',
  'reply_to_id',
  'updated_at_iso',
  'deleted',
  'task_status',
  'reactions',
  'task_priority',
  'is_highlighted',
  'archived_at_iso',
]);

export const TAG_TREE_HEADERS = Object.freeze([
  'tag_id',
  'full_path',
  'leaf_name',
  'root_category',
  'color_token',
  'aliases',
]);

export const SYNC_META_HEADERS = Object.freeze([
  'schema_version',
  'last_export_iso',
  'device_id',
  'entry_count',
  'checksum',
  'generator',
  'upstream',
]);

const BOOKMARK_RECORD_DELIMITER = ';;';
const BOOKMARK_FIELD_DELIMITER = '|';

/** Lexicographical UTF-16 code-unit comparator matching Kotlin `String.compareTo`. */
function compareCodeUnits(a, b) {
  const sa = String(a ?? '');
  const sb = String(b ?? '');
  if (sa < sb) return -1;
  if (sa > sb) return 1;
  return 0;
}

/**
 * Compute lowercase 64-character SHA-256 hex digest using Web Crypto API
 * (available natively in browsers and Node >= 20).
 *
 * @param {string|Uint8Array|ArrayBuffer} input
 * @returns {Promise<string>}
 */
export async function sha256Hex(input) {
  let bytes;
  if (typeof input === 'string') {
    bytes = new TextEncoder().encode(input);
  } else if (input instanceof Uint8Array) {
    bytes = input;
  } else if (input instanceof ArrayBuffer) {
    bytes = new Uint8Array(input);
  } else {
    bytes = new TextEncoder().encode(String(input ?? ''));
  }

  const subtle = globalThis.crypto?.subtle;
  if (!subtle) {
    throw new Error('Web Crypto API (crypto.subtle) is required for SHA-256 hashing');
  }
  const digest = await subtle.digest('SHA-256', bytes);
  const view = new Uint8Array(digest);
  let hex = '';
  for (let i = 0; i < view.length; i += 1) {
    hex += view[i].toString(16).padStart(2, '0');
  }
  return hex;
}

/**
 * Generate an RFC 9562 UUID v7 string (48-bit Unix epoch ms + 74 random bits).
 *
 * @param {number} [nowMs=Date.now()]
 * @returns {string}
 */
export function generateUuidV7(nowMs = Date.now()) {
  const ts = BigInt(Math.max(0, Math.floor(Number(nowMs))));
  const bytes = new Uint8Array(16);
  if (globalThis.crypto?.getRandomValues) {
    globalThis.crypto.getRandomValues(bytes);
  } else {
    for (let i = 0; i < 16; i += 1) {
      bytes[i] = Math.floor(Math.random() * 256);
    }
  }

  bytes[0] = Number((ts >> 40n) & 0xffn);
  bytes[1] = Number((ts >> 32n) & 0xffn);
  bytes[2] = Number((ts >> 24n) & 0xffn);
  bytes[3] = Number((ts >> 16n) & 0xffn);
  bytes[4] = Number((ts >> 8n) & 0xffn);
  bytes[5] = Number(ts & 0xffn);

  // Version 7 (0111)
  bytes[6] = (bytes[6] & 0x0f) | 0x70;
  // RFC 4122 variant (10xx)
  bytes[8] = (bytes[8] & 0x3f) | 0x80;

  const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

/**
 * Normalize a hierarchical tag path matching Android `WorkbookMapper.normalizeTagPath`.
 * @param {string|null|undefined} rawPath
 * @returns {string}
 */
export function normalizeTagPath(rawPath) {
  return String(rawPath ?? '')
    .trim()
    .replace(/^#+/, '')
    .replace(/^\/+|\/+$/g, '')
    .split('/')
    .map((seg) => seg.trim())
    .filter(Boolean)
    .join('/');
}

/**
 * Infer root category key (`people`, `topics`, `projects`, `auto`, `other`)
 * and uppercase enum (`PEOPLE`, `TOPICS`, `PROJECTS`, `AUTO`, `OTHER`).
 * @param {string} fullPath
 * @returns {{ key: string, enumName: string }}
 */
export function inferRootCategory(fullPath) {
  const first = normalizeTagPath(fullPath).split('/')[0]?.toLowerCase() || '';
  if (first === 'people') return { key: 'people', enumName: 'PEOPLE' };
  if (first === 'topics') return { key: 'topics', enumName: 'TOPICS' };
  if (first === 'projects') return { key: 'projects', enumName: 'PROJECTS' };
  if (first === 'auto') return { key: 'auto', enumName: 'AUTO' };
  return { key: 'other', enumName: 'OTHER' };
}

export function normalizeTaskStatus(raw) {
  const up = String(raw ?? '').trim().toUpperCase();
  if (up === 'TODO') return 'TODO';
  if (up === 'DONE') return 'DONE';
  return 'NONE';
}

export function normalizeTaskPriority(raw) {
  const up = String(raw ?? '').trim().toUpperCase();
  if (up === 'HIGH') return 'HIGH';
  if (up === 'MEDIUM') return 'MEDIUM';
  if (up === 'LOW') return 'LOW';
  return 'NONE';
}

/**
 * Format epoch milliseconds in an IANA timezone as an ISO-8601 offset datetime
 * (e.g. `2026-11-28T14:14:00-08:00` or `...Z` for UTC).
 *
 * @param {number} epochMs
 * @param {string} [zoneId='UTC']
 * @returns {string}
 */
export function formatEpochMsWithZone(epochMs, zoneId = 'UTC') {
  const ms = Number(epochMs);
  if (!Number.isFinite(ms)) return new Date().toISOString();
  const date = new Date(ms);
  const tz = typeof zoneId === 'string' && zoneId.trim() ? zoneId.trim() : 'UTC';

  if (tz.toUpperCase() === 'UTC' || tz === 'Etc/UTC' || tz === 'Z') {
    return date.toISOString();
  }

  try {
    const parts = new Intl.DateTimeFormat('en-CA', {
      timeZone: tz,
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
      hourCycle: 'h23',
      timeZoneName: 'longOffset',
    }).formatToParts(date);

    const get = (type) => parts.find((p) => p.type === type)?.value || '';
    const year = get('year');
    const month = get('month');
    const day = get('day');
    let hour = get('hour');
    if (hour === '24') hour = '00';
    const minute = get('minute');
    const second = get('second');
    const tzName = get('timeZoneName'); // e.g. "GMT-08:00", "GMT+05:30", "GMT"

    let offset = 'Z';
    if (tzName && tzName !== 'GMT' && tzName !== 'UTC') {
      const m = tzName.match(/([+-]\d{2}):?(\d{2})/);
      if (m) offset = `${m[1]}:${m[2]}`;
    }

    const millis = date.getUTCMilliseconds();
    const frac = millis > 0 ? `.${String(millis).padStart(3, '0')}` : '';
    if (year && month && day && hour && minute && second) {
      return `${year}-${month}-${day}T${hour}:${minute}:${second}${frac}${offset}`;
    }
  } catch {
    // Fall back to UTC ISO string.
  }

  return date.toISOString();
}

/**
 * Parse an ISO-8601 date/time string into epoch milliseconds, returning `null` if invalid.
 * @param {string|null|undefined} iso
 * @returns {number|null}
 */
export function parseIsoToEpochMs(iso) {
  const trimmed = String(iso ?? '').trim();
  if (!trimmed) return null;
  // Strip optional bracketed IANA zone suffix like [America/Los_Angeles]
  const cleaned = trimmed.replace(/\[[^\]]+\]$/, '');
  const parsed = Date.parse(cleaned);
  return Number.isFinite(parsed) ? parsed : null;
}

/**
 * Encode bookmarks into `"url|title;;url2|title2"` format.
 * @param {Array<{ urlRaw: string, title?: string|null }>} bookmarks
 * @returns {string}
 */
export function encodeBookmarksPipe(bookmarks) {
  if (!Array.isArray(bookmarks) || bookmarks.length === 0) return '';
  return [...bookmarks]
    .sort((a, b) => compareCodeUnits(a.urlRaw, b.urlRaw))
    .map((bm) => {
      const url = String(bm.urlRaw ?? '').trim();
      const title = String(bm.title ?? '')
        .replaceAll(BOOKMARK_RECORD_DELIMITER, '; ')
        .replaceAll(BOOKMARK_FIELD_DELIMITER, ' ')
        .trim();
      return `${url}${BOOKMARK_FIELD_DELIMITER}${title}`;
    })
    .join(BOOKMARK_RECORD_DELIMITER);
}

/**
 * Decode `"url|title;;url2|title2"` into `{ url, title }[]`.
 * @param {string|null|undefined} bookmarksPipe
 * @returns {Array<{ url: string, title: string|null }>}
 */
export function decodeBookmarksPipe(bookmarksPipe) {
  const raw = String(bookmarksPipe ?? '').trim();
  if (!raw) return [];
  return raw
    .split(BOOKMARK_RECORD_DELIMITER)
    .map((seg) => seg.trim())
    .filter(Boolean)
    .map((seg) => {
      const pipeIdx = seg.indexOf(BOOKMARK_FIELD_DELIMITER);
      const url = pipeIdx === -1 ? seg : seg.slice(0, pipeIdx).trim();
      if (!url) return null;
      const title = pipeIdx === -1 ? null : seg.slice(pipeIdx + 1).trim() || null;
      return { url, title };
    })
    .filter(Boolean);
}

/**
 * Encode attachment into `"<driveId|localFilename>:<sha256>:<mime>"`.
 * @param {{ driveFileId?: string|null, localFilename?: string, sha256: string, mimeType: string }} attachment
 * @returns {string}
 */
export function encodeMediaToken(attachment) {
  const primaryId =
    (attachment.driveFileId && String(attachment.driveFileId).trim()) ||
    String(attachment.localFilename ?? attachment.id ?? '').trim();
  return `${primaryId}:${String(attachment.sha256 ?? '').trim().toLowerCase()}:${String(attachment.mimeType ?? 'image/jpeg').trim()}`;
}

/**
 * Parse a `media_drive_ids` token.
 * @param {string} token
 * @returns {{ rawToken: string, primaryId: string, sha256: string, mimeType: string|null, isLocalPath: boolean }|null}
 */
export function parseMediaToken(token) {
  const trimmed = String(token ?? '').trim();
  if (!trimmed) return null;
  const parts = trimmed.split(':');
  const primaryId = (parts[0] ?? '').trim();
  const sha256 = (parts[1] ?? '').trim().toLowerCase();
  const mimeType = (parts[2] ?? '').trim() || null;
  if (!primaryId && !sha256) return null;
  return {
    rawToken: trimmed,
    primaryId,
    sha256,
    mimeType,
    isLocalPath: primaryId.startsWith('media/') || primaryId.includes('/'),
  };
}

/**
 * Compute canonical SHA-256 entry sync hash matching Android `WorkbookMapper.computeCanonicalEntryHash`.
 *
 * @param {Object} params
 * @returns {Promise<string>}
 */
export async function computeCanonicalEntryHash({
  bodyRaw = '',
  replyToId = null,
  isDeleted = false,
  visibleTagPaths = [],
  hiddenTagPaths = [],
  rejectedTagPaths = [],
  bookmarkSignatures = [],
  attachmentSha256s = [],
  taskStatus = 'NONE',
  reactions = [],
  taskPriority = 'NONE',
  isHighlighted = false,
  isArchived = false,
}) {
  const normalizedTask = normalizeTaskStatus(taskStatus);
  const normalizedPriority = normalizedTask === 'NONE' ? 'NONE' : normalizeTaskPriority(taskPriority);

  const sortedVisible = [...visibleTagPaths].sort(compareCodeUnits);
  const sortedHidden = [...hiddenTagPaths].sort(compareCodeUnits);
  const sortedRejected = [...rejectedTagPaths].sort(compareCodeUnits);
  const sortedBookmarks = [...bookmarkSignatures].sort(compareCodeUnits);
  const sortedMedia = [...attachmentSha256s].sort(compareCodeUnits);

  const lines = [
    'v1',
    `body=${String(bodyRaw ?? '')}`,
    `reply=${replyToId ? String(replyToId) : ''}`,
    `deleted=${Boolean(isDeleted)}`,
    `visible=${sortedVisible.join(',')}`,
    `hidden=${sortedHidden.join(',')}`,
    `rejected=${sortedRejected.join(',')}`,
    `bookmarks=${sortedBookmarks.join(';;')}`,
    `media=${sortedMedia.join(',')}`,
  ];

  if (normalizedTask !== 'NONE') {
    lines.push(`task=${normalizedTask}`);
  }

  const cleanedReactions = Array.from(
    new Set((reactions || []).map((r) => String(r ?? '').trim()).filter(Boolean)),
  ).sort(compareCodeUnits);
  if (cleanedReactions.length > 0) {
    lines.push(`reactions=${cleanedReactions.join(',')}`);
  }

  if (normalizedPriority !== 'NONE') {
    lines.push(`priority=${normalizedPriority}`);
  }

  if (isHighlighted) {
    lines.push('highlighted=true');
  }

  if (isArchived) {
    lines.push('archived=true');
  }

  return sha256Hex(lines.join('\n'));
}

/**
 * Compute canonical SHA-256 sync hash for a `SheetEntryRow`.
 * @param {Object} row
 * @returns {Promise<string>}
 */
export async function computeRemoteRowContentHash(row) {
  const visiblePaths = (row.visibleTags || []).map(normalizeTagPath).filter(Boolean);
  const hiddenPaths = (row.hiddenAutoTags || []).map(normalizeTagPath).filter(Boolean);
  const rejectedPaths = (row.rejectedTags || []).map(normalizeTagPath).filter(Boolean);
  const bookmarkSignatures = decodeBookmarksPipe(row.bookmarksPipe).map(
    ({ url, title }) => `${url.trim()}|${(title || '').trim()}`,
  );
  const attachmentSha256s = (row.mediaDriveIds || [])
    .map((tok) => parseMediaToken(tok)?.sha256 || '')
    .filter(Boolean);

  return computeCanonicalEntryHash({
    bodyRaw: row.bodyRaw ?? '',
    replyToId: row.replyToId && String(row.replyToId).trim() ? String(row.replyToId).trim() : null,
    isDeleted: Boolean(row.deleted),
    visibleTagPaths: visiblePaths,
    hiddenTagPaths: hiddenPaths,
    rejectedTagPaths: rejectedPaths,
    bookmarkSignatures,
    attachmentSha256s,
    taskStatus: row.taskStatus ?? 'NONE',
    reactions: row.reactions ?? [],
    taskPriority: row.taskPriority ?? 'NONE',
    isHighlighted: Boolean(row.isHighlighted),
    isArchived: Boolean(row.archivedAtIso && String(row.archivedAtIso).trim()),
  });
}

/**
 * Compute deterministic workbook SHA-256 checksum matching Android `WorkbookMapper.computeWorkbookChecksum`.
 *
 * @param {Object[]} entries
 * @param {Object[]} tags
 * @returns {Promise<string>}
 */
export async function computeWorkbookChecksum(entries, tags) {
  const sortedEntries = [...(entries || [])].sort(
    (a, b) =>
      compareCodeUnits(a.entryId, b.entryId) ||
      compareCodeUnits(a.createdAtIso, b.createdAtIso) ||
      compareCodeUnits(a.bodyRaw, b.bodyRaw),
  );

  const lines = [`workbook:v${SCHEMA_VERSION}`];
  for (const row of sortedEntries) {
    const hash = await computeRemoteRowContentHash(row);
    lines.push(
      `E|${row.entryId ?? ''}|${row.createdAtIso ?? ''}|${row.zoneId ?? ''}|${hash}|${row.updatedAtIso ?? ''}`,
    );
  }

  const sortedTags = [...(tags || [])].sort(
    (a, b) =>
      compareCodeUnits(normalizeTagPath(a.fullPath).toLowerCase(), normalizeTagPath(b.fullPath).toLowerCase()) ||
      compareCodeUnits(a.tagId, b.tagId),
  );

  for (const tag of sortedTags) {
    const aliases = (tag.aliases || [])
      .map((a) => String(a ?? '').trim())
      .filter(Boolean)
      .sort(compareCodeUnits)
      .join(',');
    lines.push(
      `T|${tag.tagId ?? ''}|${normalizeTagPath(tag.fullPath)}|${tag.leafName ?? ''}|${tag.rootCategory ?? ''}|${tag.colorToken ?? ''}|${aliases}`,
    );
  }

  return sha256Hex(`${lines.join('\n')}\n`);
}

function joinListCell(values) {
  return (values || [])
    .map((v) => String(v ?? '').trim())
    .filter(Boolean)
    .join(', ');
}

function splitListCell(raw) {
  const s = String(raw ?? '').trim();
  if (!s) return [];
  return s
    .split(',')
    .map((v) => v.trim())
    .filter(Boolean);
}

function parseBooleanCell(raw) {
  const normalized = String(raw ?? '').trim().toLowerCase();
  return normalized === 'true' || normalized === '1' || normalized === 'yes';
}

function isEntriesHeaderRow(row) {
  if (!Array.isArray(row)) return false;
  const norm = row.map((c) => String(c ?? '').trim().toLowerCase());
  return norm.includes('entry_id') || norm.includes('body_raw');
}

export function entriesToTableRows(entries) {
  const rows = [[...ENTRIES_HEADERS]];
  for (const row of entries || []) {
    const distinctReactions = Array.from(new Set((row.reactions || []).filter(Boolean)));
    rows.push([
      String(row.entryId ?? ''),
      String(row.createdAtIso ?? ''),
      String(row.zoneId ?? ''),
      String(row.bodyRaw ?? ''),
      joinListCell(row.visibleTags),
      joinListCell(row.hiddenAutoTags),
      joinListCell(row.rejectedTags),
      String(row.bookmarksPipe ?? ''),
      joinListCell(row.mediaDriveIds),
      String(row.replyToId ?? ''),
      String(row.updatedAtIso ?? ''),
      String(Boolean(row.deleted)),
      normalizeTaskStatus(row.taskStatus),
      joinListCell(distinctReactions),
      normalizeTaskPriority(row.taskPriority),
      String(Boolean(row.isHighlighted)),
      String(row.archivedAtIso ?? ''),
    ]);
  }
  return rows;
}

export function tableRowsToEntries(rows) {
  if (!Array.isArray(rows) || rows.length === 0) return [];
  const headerRow = rows[0];
  const hasHeader = isEntriesHeaderRow(headerRow);
  const colIdx = new Map();
  if (hasHeader) {
    headerRow.forEach((name, idx) => colIdx.set(String(name ?? '').trim().toLowerCase(), idx));
  } else {
    ENTRIES_HEADERS.forEach((name, idx) => colIdx.set(name, idx));
  }
  const dataRows = hasHeader ? rows.slice(1) : rows;

  const cell = (row, colName, fallbackIdx) => {
    const idx = colIdx.has(colName) ? colIdx.get(colName) : fallbackIdx;
    return String(row[idx] ?? '');
  };

  return dataRows
    .filter((row) => Array.isArray(row) && row.some((v) => String(v ?? '').trim().length > 0))
    .map((row) => ({
      entryId: cell(row, 'entry_id', 0).trim(),
      createdAtIso: cell(row, 'created_at_iso', 1).trim(),
      zoneId: cell(row, 'zone_id', 2).trim(),
      bodyRaw: cell(row, 'body_raw', 3),
      visibleTags: splitListCell(cell(row, 'visible_tags', 4)),
      hiddenAutoTags: splitListCell(cell(row, 'hidden_auto_tags', 5)),
      rejectedTags: splitListCell(cell(row, 'rejected_tags', 6)),
      bookmarksPipe: cell(row, 'bookmarks_pipe', 7).trim(),
      mediaDriveIds: splitListCell(cell(row, 'media_drive_ids', 8)),
      replyToId: cell(row, 'reply_to_id', 9).trim() || null,
      updatedAtIso: cell(row, 'updated_at_iso', 10).trim() || null,
      deleted: parseBooleanCell(cell(row, 'deleted', 11)),
      taskStatus: normalizeTaskStatus(cell(row, 'task_status', 12)),
      reactions: Array.from(new Set(splitListCell(cell(row, 'reactions', 13)))),
      taskPriority: normalizeTaskPriority(cell(row, 'task_priority', 14)),
      isHighlighted: parseBooleanCell(cell(row, 'is_highlighted', 15)),
      archivedAtIso: cell(row, 'archived_at_iso', 16).trim() || null,
    }));
}

export function tagsToTableRows(tags) {
  const rows = [[...TAG_TREE_HEADERS]];
  for (const tag of tags || []) {
    rows.push([
      String(tag.tagId ?? ''),
      String(tag.fullPath ?? ''),
      String(tag.leafName ?? ''),
      String(tag.rootCategory ?? 'other'),
      String(tag.colorToken ?? 'default'),
      joinListCell(tag.aliases),
    ]);
  }
  return rows;
}

export function tableRowsToTags(rows) {
  if (!Array.isArray(rows) || rows.length === 0) return [];
  const headerRow = rows[0];
  const hasHeader =
    Array.isArray(headerRow) &&
    headerRow.some((c) => String(c ?? '').trim().toLowerCase() === 'full_path');
  const colIdx = new Map();
  if (hasHeader) {
    headerRow.forEach((name, idx) => colIdx.set(String(name ?? '').trim().toLowerCase(), idx));
  } else {
    TAG_TREE_HEADERS.forEach((name, idx) => colIdx.set(name, idx));
  }
  const dataRows = hasHeader ? rows.slice(1) : rows;

  const cell = (row, colName, fallbackIdx) => {
    const idx = colIdx.has(colName) ? colIdx.get(colName) : fallbackIdx;
    return String(row[idx] ?? '');
  };

  return dataRows
    .filter((row) => Array.isArray(row) && row.some((v) => String(v ?? '').trim().length > 0))
    .map((row) => {
      const fullPath = normalizeTagPath(cell(row, 'full_path', 1));
      if (!fullPath) return null;
      const cat = inferRootCategory(fullPath);
      const leafName = cell(row, 'leaf_name', 2).trim() || fullPath.split('/').pop() || fullPath;
      const rootCategory = cell(row, 'root_category', 3).trim() || cat.key;
      const colorToken = cell(row, 'color_token', 4).trim() || cat.key;
      return {
        tagId: cell(row, 'tag_id', 0).trim(),
        fullPath,
        leafName,
        rootCategory,
        colorToken,
        aliases: splitListCell(cell(row, 'aliases', 5)),
      };
    })
    .filter(Boolean);
}

export function metaToTableRows(meta) {
  return [
    [...SYNC_META_HEADERS],
    [
      String(meta?.schemaVersion ?? SCHEMA_VERSION),
      String(meta?.lastExportIso ?? new Date().toISOString()),
      String(meta?.deviceId ?? ''),
      String(meta?.entryCount ?? 0),
      String(meta?.checksum ?? ''),
      PROVENANCE_GENERATOR,
      PROVENANCE_UPSTREAM_URL,
    ],
  ];
}

export async function tableRowsToMeta(rows, fallbackEntries = [], fallbackTags = []) {
  const hasHeader =
    Array.isArray(rows?.[0]) &&
    rows[0].some((c) => {
      const s = String(c ?? '').trim().toLowerCase();
      return s === 'schema_version' || s === 'checksum';
    });
  const headerRow = hasHeader ? rows[0] : SYNC_META_HEADERS;
  const colIdx = new Map();
  headerRow.forEach((name, idx) => colIdx.set(String(name ?? '').trim().toLowerCase(), idx));
  const dataRow = (hasHeader ? rows.slice(1) : rows || []).find(
    (r) => Array.isArray(r) && r.some((v) => String(v ?? '').trim().length > 0),
  );

  const computedChecksum = await computeWorkbookChecksum(fallbackEntries, fallbackTags);
  if (!dataRow) {
    return {
      schemaVersion: SCHEMA_VERSION,
      lastExportIso: new Date().toISOString(),
      deviceId: '',
      entryCount: fallbackEntries.length,
      checksum: computedChecksum,
    };
  }

  const cell = (colName, fallbackIdx) => {
    const idx = colIdx.has(colName) ? colIdx.get(colName) : fallbackIdx;
    return String(dataRow[idx] ?? '').trim();
  };

  const schemaVersion = parseInt(cell('schema_version', 0), 10) || SCHEMA_VERSION;
  const lastExportIso = cell('last_export_iso', 1) || new Date().toISOString();
  const deviceId = cell('device_id', 2);
  const parsedCount = parseInt(cell('entry_count', 3), 10);
  const entryCount = Number.isFinite(parsedCount) ? parsedCount : fallbackEntries.length;
  const checksum = cell('checksum', 4) || computedChecksum;

  return {
    schemaVersion,
    lastExportIso,
    deviceId,
    entryCount,
    checksum,
  };
}

export function synthesizeTagTreeFromEntries(entries) {
  const allPaths = new Set();
  for (const entry of entries || []) {
    const rawPaths = [
      ...(entry.visibleTags || []),
      ...(entry.hiddenAutoTags || []),
      ...(entry.rejectedTags || []),
    ];
    for (const raw of rawPaths) {
      const normalized = normalizeTagPath(raw);
      if (!normalized) continue;
      const segments = normalized.split('/');
      let prefix = '';
      for (let i = 0; i < segments.length; i += 1) {
        prefix = i === 0 ? segments[i] : `${prefix}/${segments[i]}`;
        allPaths.add(prefix);
      }
    }
  }

  return Array.from(allPaths)
    .sort((a, b) => compareCodeUnits(a.toLowerCase(), b.toLowerCase()))
    .map((fullPath) => {
      const cat = inferRootCategory(fullPath);
      return {
        tagId: '',
        fullPath,
        leafName: fullPath.split('/').pop() || fullPath,
        rootCategory: cat.key,
        colorToken: cat.key,
        aliases: [],
      };
    });
}

export async function tableRowsToWorkbook({ entryRows = [], tagRows = [], metaRows = [] }) {
  const entries = tableRowsToEntries(entryRows);
  const parsedTags = tableRowsToTags(tagRows);
  const tags = parsedTags.length > 0 ? parsedTags : synthesizeTagTreeFromEntries(entries);
  const meta = await tableRowsToMeta(metaRows, entries, tags);
  return { entries, tags, meta };
}

/**
 * Checksum of a workbook as it reads back from its sheet tabs, ignoring the stored
 * `SyncMeta.checksum` cell. That cell only changes when an app writes the sheet, so it
 * cannot reveal rows a person edited by hand. Mirrors Android `WorkbookMapper.computeContentChecksum`.
 *
 * @param {{ entries: Object[], tags: Object[] }} workbook
 * @returns {Promise<string>}
 */
export async function computeContentChecksum(workbook) {
  const readBack = await tableRowsToWorkbook({
    entryRows: entriesToTableRows(workbook.entries || []),
    tagRows: tagsToTableRows(workbook.tags || []),
  });
  return computeWorkbookChecksum(readBack.entries, readBack.tags);
}

/**
 * Pure 3-way sync diff engine mirroring Android `SyncDiffEngine.kt`.
 *
 * Compares local SheetEntryRow[] + SheetTagRow[], `lastSyncedHashes` (Record<entryId, sha256>),
 * and an incoming remote BackupWorkbook to detect non-conflicting changes and real conflicts.
 *
 * @param {Object} params
 * @param {Object[]} params.localEntries SheetEntryRow[]
 * @param {Object[]} params.localTags SheetTagRow[]
 * @param {Record<string, string>|Map<string, string>} params.lastSyncedHashes
 * @param {{ entries: Object[], tags: Object[], meta: Object }} params.remoteWorkbook
 * @returns {Promise<{
 *   newItems: Object[],
 *   editedItems: Object[],
 *   deletedItems: Object[],
 *   conflicts: Object[],
 *   tagChangesCount: number,
 *   remoteWorkbook: Object,
 * }>}
 */
export async function computeSyncDiff({
  localEntries = [],
  localTags = [],
  lastSyncedHashes = {},
  remoteWorkbook,
}) {
  const localById = new Map(localEntries.map((e) => [String(e.entryId || '').trim(), e]));
  const getBaseHash = (id) =>
    lastSyncedHashes instanceof Map ? lastSyncedHashes.get(id) ?? null : lastSyncedHashes?.[id] ?? null;

  const newItems = [];
  const editedItems = [];
  const deletedItems = [];
  const conflicts = [];

  const remoteEntries = remoteWorkbook?.entries || [];
  for (let i = 0; i < remoteEntries.length; i += 1) {
    const remoteRow = remoteEntries[i];
    const remoteEntryId = String(remoteRow.entryId ?? '').trim();

    if (!remoteEntryId) {
      if (remoteRow.deleted) continue;
      newItems.push({
        diffKey: `new_row_${i}`,
        changeType: 'NEW_FROM_REMOTE',
        localRow: null,
        remoteRow,
      });
      continue;
    }

    const localRow = localById.get(remoteEntryId);
    if (!localRow) {
      if (remoteRow.deleted) continue;
      newItems.push({
        diffKey: remoteEntryId,
        changeType: 'NEW_FROM_REMOTE',
        localRow: null,
        remoteRow,
      });
      continue;
    }

    const localHash = await computeRemoteRowContentHash(localRow);
    const remoteHash = await computeRemoteRowContentHash(remoteRow);
    const baseHash = getBaseHash(remoteEntryId);

    if (localHash === remoteHash) continue;

    if (remoteRow.deleted && !localRow.deleted) {
      if (baseHash && localHash !== baseHash) {
        conflicts.push({
          diffKey: remoteEntryId,
          changeType: 'CONFLICT',
          localRow,
          remoteRow,
        });
      } else {
        deletedItems.push({
          diffKey: remoteEntryId,
          changeType: 'DELETED_FROM_REMOTE',
          localRow,
          remoteRow,
        });
      }
      continue;
    }

    if (baseHash && localHash === baseHash && remoteHash !== baseHash) {
      editedItems.push({
        diffKey: remoteEntryId,
        changeType: 'EDITED_FROM_REMOTE',
        localRow,
        remoteRow,
      });
      continue;
    }

    if (baseHash && localHash !== baseHash && remoteHash === baseHash) {
      // Local-only edit since last sync; keep local.
      continue;
    }

    conflicts.push({
      diffKey: remoteEntryId,
      changeType: 'CONFLICT',
      localRow,
      remoteRow,
    });
  }

  // Count tag differences
  const localTagByPath = new Map(
    localTags.map((t) => [normalizeTagPath(t.fullPath).toLowerCase(), t]),
  );
  let tagChangesCount = 0;
  const seenRemoteTags = new Set();
  for (const rt of remoteWorkbook?.tags || []) {
    const path = normalizeTagPath(rt.fullPath);
    if (!path) continue;
    const key = path.toLowerCase();
    if (seenRemoteTags.has(key)) continue;
    seenRemoteTags.add(key);
    const lt = localTagByPath.get(key);
    if (!lt) {
      tagChangesCount += 1;
    } else if (
      (rt.leafName && rt.leafName !== lt.leafName) ||
      (rt.colorToken && rt.colorToken !== lt.colorToken)
    ) {
      tagChangesCount += 1;
    }
  }

  return {
    newItems,
    editedItems,
    deletedItems,
    conflicts,
    tagChangesCount,
    remoteWorkbook,
  };
}

/**
 * Merge a remote diff and user conflict decisions into local workbook rows.
 *
 * @param {Object} params
 * @param {Object[]} params.localEntries
 * @param {Object[]} params.localTags
 * @param {Object} params.diff Result of `computeSyncDiff`
 * @param {Record<string, 'KEEP_LOCAL'|'KEEP_REMOTE'|'KEEP_BOTH'>} [params.resolutions={}]
 * @returns {{ entries: Object[], tags: Object[] }}
 */
export function applySyncMerge({ localEntries = [], localTags = [], diff, resolutions = {} }) {
  const entryMap = new Map();
  for (const row of localEntries) {
    entryMap.set(row.entryId, { ...row });
  }

  // Apply non-conflicting remote additions
  for (const item of diff.newItems || []) {
    const id = item.remoteRow.entryId?.trim() || generateUuidV7();
    entryMap.set(id, { ...item.remoteRow, entryId: id });
  }

  // Apply non-conflicting remote edits
  for (const item of diff.editedItems || []) {
    entryMap.set(item.remoteRow.entryId, { ...item.remoteRow });
  }

  // Apply non-conflicting remote deletions
  for (const item of diff.deletedItems || []) {
    entryMap.set(item.remoteRow.entryId, { ...item.remoteRow, deleted: true });
  }

  // Apply conflict resolutions
  for (const conflict of diff.conflicts || []) {
    const decision = resolutions[conflict.diffKey] || 'KEEP_LOCAL';
    if (decision === 'KEEP_REMOTE') {
      entryMap.set(conflict.remoteRow.entryId, { ...conflict.remoteRow });
    } else if (decision === 'KEEP_BOTH') {
      // Keep local under original ID, duplicate remote under a fresh UUIDv7
      const copyId = generateUuidV7();
      entryMap.set(copyId, {
        ...conflict.remoteRow,
        entryId: copyId,
        deleted: false,
        updatedAtIso: new Date().toISOString(),
      });
    }
    // KEEP_LOCAL keeps existing local entry as-is.
  }

  // Merge tags (union by normalized lowercase path; remote updates fill missing metadata)
  const tagMap = new Map();
  for (const t of localTags) {
    const key = normalizeTagPath(t.fullPath).toLowerCase();
    if (key) tagMap.set(key, { ...t });
  }
  for (const rt of diff.remoteWorkbook?.tags || []) {
    const normPath = normalizeTagPath(rt.fullPath);
    const key = normPath.toLowerCase();
    if (!key) continue;
    const existing = tagMap.get(key);
    if (!existing) {
      tagMap.set(key, {
        ...rt,
        tagId: rt.tagId || generateUuidV7(),
        fullPath: normPath,
      });
    } else {
      tagMap.set(key, {
        ...existing,
        colorToken: existing.colorToken && existing.colorToken !== 'default' ? existing.colorToken : rt.colorToken || existing.colorToken,
        aliases: Array.from(new Set([...(existing.aliases || []), ...(rt.aliases || [])])),
      });
    }
  }

  return {
    entries: Array.from(entryMap.values()),
    tags: Array.from(tagMap.values()),
  };
}
