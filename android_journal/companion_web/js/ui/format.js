// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

/**
 * Pure formatting, escaping, tag color resolution, and sorting utilities
 * shared by the ThreadLog Companion Web Client (browser + Node tests).
 */

/**
 * All 11 TagColorPreset values matching Android `TagColorPreset` in DomainEnums.kt.
 */
export const TAG_COLOR_PRESETS = Object.freeze([
  Object.freeze({
    token: 'default',
    label: 'Default',
    swatch: '#6B7280',
    lightBg: '#E5E7EB',
    lightFg: '#1F2937',
    darkBg: '#374151',
    darkFg: '#E5E7EB',
  }),
  Object.freeze({
    token: 'coral',
    label: 'Coral',
    swatch: '#EA580C',
    lightBg: '#FFEDD5',
    lightFg: '#9A3412',
    darkBg: '#7C2D12',
    darkFg: '#FED7AA',
  }),
  Object.freeze({
    token: 'amber',
    label: 'Amber',
    swatch: '#D97706',
    lightBg: '#FEF3C7',
    lightFg: '#92400E',
    darkBg: '#78350F',
    darkFg: '#FDE68A',
  }),
  Object.freeze({
    token: 'emerald',
    label: 'Emerald',
    swatch: '#059669',
    lightBg: '#D1FAE5',
    lightFg: '#065F46',
    darkBg: '#064E3B',
    darkFg: '#A7F3D0',
  }),
  Object.freeze({
    token: 'teal',
    label: 'Teal',
    swatch: '#0D9488',
    lightBg: '#CCFBF1',
    lightFg: '#115E59',
    darkBg: '#134E4A',
    darkFg: '#99F6E4',
  }),
  Object.freeze({
    token: 'sky',
    label: 'Sky',
    swatch: '#0284C7',
    lightBg: '#E0F2FE',
    lightFg: '#075985',
    darkBg: '#0C4A6E',
    darkFg: '#BAE6FD',
  }),
  Object.freeze({
    token: 'indigo',
    label: 'Indigo',
    swatch: '#4F46E5',
    lightBg: '#E0E7FF',
    lightFg: '#3730A3',
    darkBg: '#312E81',
    darkFg: '#C7D2FE',
  }),
  Object.freeze({
    token: 'violet',
    label: 'Violet',
    swatch: '#7C3AED',
    lightBg: '#EDE9FE',
    lightFg: '#5B21B6',
    darkBg: '#4C1D95',
    darkFg: '#DDD6FE',
  }),
  Object.freeze({
    token: 'pink',
    label: 'Pink',
    swatch: '#DB2777',
    lightBg: '#FCE7F3',
    lightFg: '#9D174D',
    darkBg: '#831843',
    darkFg: '#FBCFE8',
  }),
  Object.freeze({
    token: 'rose',
    label: 'Rose',
    swatch: '#E11D48',
    lightBg: '#FFE4E6',
    lightFg: '#9F1239',
    darkBg: '#881337',
    darkFg: '#FECDD3',
  }),
  Object.freeze({
    token: 'slate',
    label: 'Slate',
    swatch: '#475569',
    lightBg: '#E2E8F0',
    lightFg: '#1E293B',
    darkBg: '#334155',
    darkFg: '#CBD5E1',
  }),
]);

const PRESET_BY_TOKEN = new Map(TAG_COLOR_PRESETS.map((p) => [p.token, p]));
const PRESET_INDEX = new Map(TAG_COLOR_PRESETS.map((p, idx) => [p.token, idx]));

/**
 * Fallback palettes by `rootCategory` matching Android `tagColorPair`.
 */
const ROOT_CATEGORY_FALLBACKS = Object.freeze({
  PEOPLE: Object.freeze({
    swatch: '#0F766E',
    lightBg: '#CCFBF1',
    lightFg: '#115E59',
    darkBg: '#134E4A',
    darkFg: '#99F6E4',
  }),
  TOPICS: Object.freeze({
    swatch: '#0369A1',
    lightBg: '#E0F2FE',
    lightFg: '#075985',
    darkBg: '#0C4A6E',
    darkFg: '#BAE6FD',
  }),
  PROJECTS: Object.freeze({
    swatch: '#4338CA',
    lightBg: '#E0E7FF',
    lightFg: '#3730A3',
    darkBg: '#312E81',
    darkFg: '#C7D2FE',
  }),
  AUTO: Object.freeze({
    swatch: '#B45309',
    lightBg: '#FEF3C7',
    lightFg: '#92400E',
    darkBg: '#78350F',
    darkFg: '#FDE68A',
  }),
  OTHER: Object.freeze({
    swatch: '#64748B',
    lightBg: '#E5E7EB',
    lightFg: '#1F2937',
    darkBg: '#374151',
    darkFg: '#E5E7EB',
  }),
});

const ROOT_CATEGORY_ORDER = Object.freeze({
  PEOPLE: 0,
  TOPICS: 1,
  PROJECTS: 2,
  AUTO: 3,
  OTHER: 4,
});

/**
 * Resolve tag chip background, foreground, and swatch colors for light/dark theme.
 * Matches Android `TagColorPreset.fromToken` + `tagColorPair` fallback behavior.
 *
 * @param {string|null|undefined} colorToken
 * @param {string|null|undefined} rootCategory
 * @param {boolean} [isDark=false]
 * @returns {{ bg: string, fg: string, swatch: string, token: string }}
 */
export function resolveTagColors(colorToken, rootCategory = 'OTHER', isDark = false) {
  const normalized = String(colorToken ?? '').trim().toLowerCase();
  if (normalized && normalized !== 'default') {
    const preset = PRESET_BY_TOKEN.get(normalized);
    if (preset) {
      return {
        token: preset.token,
        swatch: preset.swatch,
        bg: isDark ? preset.darkBg : preset.lightBg,
        fg: isDark ? preset.darkFg : preset.lightFg,
      };
    }
  }

  const fallbackKey =
    normalized && normalized !== 'default'
      ? normalized.toUpperCase()
      : String(rootCategory ?? 'OTHER').trim().toUpperCase();

  const fallback = ROOT_CATEGORY_FALLBACKS[fallbackKey] ?? ROOT_CATEGORY_FALLBACKS.OTHER;
  return {
    token: 'default',
    swatch: fallback.swatch,
    bg: isDark ? fallback.darkBg : fallback.lightBg,
    fg: isDark ? fallback.darkFg : fallback.lightFg,
  };
}

/**
 * Helper to read core tag properties from either a flat TagSummary or `{ tag: Tag, ... }` wrapper.
 * @param {Object} item
 */
function unwrapTagMeta(item) {
  const core = item?.tag && typeof item.tag === 'object' ? item.tag : item || {};
  return {
    leafName: String(core.leafName ?? core.fullPath ?? '').toLowerCase(),
    fullPath: String(core.fullPath ?? core.leafName ?? '').toLowerCase(),
    colorToken: String(core.colorToken ?? '').trim().toLowerCase(),
    rootCategory: String(core.rootCategory ?? 'OTHER').trim().toUpperCase(),
    entryCount: Number(item?.entryCount ?? 0),
    latestCreatedAtMs:
      item?.latestCreatedAtMs !== undefined && item?.latestCreatedAtMs !== null
        ? Number(item.latestCreatedAtMs)
        : -Infinity,
  };
}

/**
 * Sort tags matching Android `TagSortOrder`:
 *  - `RECENT`: latestCreatedAtMs desc, then leafName asc, then fullPath asc
 *  - `NAME_ASC`: leafName asc, then fullPath asc
 *  - `MOST_USED`: entryCount desc, then leafName asc, then fullPath asc
 *  - `COLOR`: custom TagColorPreset ordinal asc (non-default first), then rootCategory ordinal, then leafName asc
 *
 * @template T
 * @param {T[]} tags
 * @param {'RECENT'|'NAME_ASC'|'MOST_USED'|'COLOR'} [sortOrder='RECENT']
 * @returns {T[]}
 */
export function sortTags(tags, sortOrder = 'RECENT') {
  if (!Array.isArray(tags)) return [];
  const copy = [...tags];
  const order = String(sortOrder || 'RECENT').toUpperCase();

  copy.sort((rawA, rawB) => {
    const a = unwrapTagMeta(rawA);
    const b = unwrapTagMeta(rawB);

    if (order === 'NAME_ASC') {
      return a.leafName.localeCompare(b.leafName) || a.fullPath.localeCompare(b.fullPath);
    }

    if (order === 'MOST_USED') {
      if (b.entryCount !== a.entryCount) return b.entryCount - a.entryCount;
      return a.leafName.localeCompare(b.leafName) || a.fullPath.localeCompare(b.fullPath);
    }

    if (order === 'COLOR') {
      const presetA =
        a.colorToken && a.colorToken !== 'default' && PRESET_INDEX.has(a.colorToken)
          ? PRESET_INDEX.get(a.colorToken)
          : Number.MAX_SAFE_INTEGER;
      const presetB =
        b.colorToken && b.colorToken !== 'default' && PRESET_INDEX.has(b.colorToken)
          ? PRESET_INDEX.get(b.colorToken)
          : Number.MAX_SAFE_INTEGER;
      if (presetA !== presetB) return presetA - presetB;

      const catA = ROOT_CATEGORY_ORDER[a.rootCategory] ?? ROOT_CATEGORY_ORDER.OTHER;
      const catB = ROOT_CATEGORY_ORDER[b.rootCategory] ?? ROOT_CATEGORY_ORDER.OTHER;
      if (catA !== catB) return catA - catB;

      return a.leafName.localeCompare(b.leafName) || a.fullPath.localeCompare(b.fullPath);
    }

    // Default: RECENT
    if (b.latestCreatedAtMs !== a.latestCreatedAtMs) {
      return b.latestCreatedAtMs - a.latestCreatedAtMs;
    }
    return a.leafName.localeCompare(b.leafName) || a.fullPath.localeCompare(b.fullPath);
  });

  return copy;
}

/**
 * Compute disambiguated display labels for tags sharing the same leaf name.
 * @param {Array<{ id: string, leafName?: string, fullPath?: string, displayLabel?: string }>} tags
 * @returns {Map<string, string>}
 */
export function computeTagDisplayLabels(tags) {
  const result = new Map();
  if (!Array.isArray(tags)) return result;

  const byLeaf = new Map();
  for (const t of tags) {
    const leaf = String(t.leafName || t.fullPath || '').toLowerCase();
    const list = byLeaf.get(leaf) || [];
    list.push(t);
    byLeaf.set(leaf, list);
  }

  for (const t of tags) {
    if (t.displayLabel) {
      result.set(t.id, t.displayLabel);
      continue;
    }
    const leaf = String(t.leafName || t.fullPath || '');
    const siblings = byLeaf.get(leaf.toLowerCase()) || [];
    if (siblings.length <= 1) {
      result.set(t.id, leaf);
    } else {
      const parts = String(t.fullPath || leaf).split('/').filter(Boolean);
      const shortPath = parts.length >= 2 ? parts.slice(-2).join('/') : String(t.fullPath || leaf);
      result.set(t.id, shortPath);
    }
  }
  return result;
}

/**
 * Strict HTML entity escaping for XSS prevention.
 * @param {unknown} str
 * @returns {string}
 */
export function escapeHtml(str) {
  if (str === null || str === undefined) return '';
  return String(str)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

/**
 * Render WhatsApp-style formatted note body safely into HTML:
 *  - Fenced code blocks: ```...```
 *  - Inline code: `...`
 *  - Bold: *text*
 *  - Italic: _text_
 *  - Strikethrough: ~text~
 *  - Clickable http:// and https:// URLs with target="_blank" rel="noopener noreferrer"
 *  - Preserves newlines as `<br>` outside fenced code blocks
 *  - 100% XSS-safe: all user text is strictly HTML-escaped before any tags are added.
 *
 * @param {string|null|undefined} bodyRaw
 * @returns {string}
 */
export function renderFormattedBody(bodyRaw) {
  if (!bodyRaw) return '';
  const source = String(bodyRaw).replace(/\r\n/g, '\n');

  /** @type {string[]} */
  const tokens = [];
  const stash = (html) => {
    const idx = tokens.length;
    tokens.push(html);
    return `\u0000TLTOK${idx}\u0000`;
  };

  // 1. Extract fenced code blocks ```[lang]\n...\n```
  let working = source.replace(/```(?:[a-zA-Z0-9_+-]*\n)?([\s\S]*?)```/g, (_match, code) => {
    const trimmed = code.endsWith('\n') ? code.slice(0, -1) : code;
    return stash(`<pre class="code-block"><code>${escapeHtml(trimmed)}</code></pre>`);
  });

  // 2. Extract inline code `...` (single line)
  working = working.replace(/`([^`\n]+)`/g, (_match, code) => {
    return stash(`<code class="inline-code">${escapeHtml(code)}</code>`);
  });

  // 3. Escape all remaining plain text strictly before creating any HTML tags.
  working = escapeHtml(working);

  // 4. Extract & linkify http(s) URLs (protecting hrefs from _italic_ / *bold* replacement).
  //    Note: `&` inside URLs is already escaped to `&amp;` by step 3.
  const urlRegex = /\bhttps?:\/\/[^\s<>"'`\u0000]+/gi;
  working = working.replace(urlRegex, (rawMatch) => {
    let url = rawMatch;
    let trailing = '';
    while (url.length > 0 && /[.,!?;:)\]]$/.test(url)) {
      const last = url[url.length - 1];
      if (last === ')' && (url.match(/\(/g) || []).length >= (url.match(/\)/g) || []).length) {
        break;
      }
      trailing = last + trailing;
      url = url.slice(0, -1);
    }
    if (!/^https?:\/\/.+/i.test(url)) {
      return rawMatch;
    }
    const anchor = `<a href="${url}" target="_blank" rel="noopener noreferrer" class="msg-link">${url}</a>`;
    return stash(anchor) + trailing;
  });

  // 5. WhatsApp inline formatting (bold, italic, strikethrough) on escaped prose.
  working = working.replace(/(^|[\s([{\u0000])\*([^\s*](?:[^*\n]*?[^\s*])?)\*(?=$|[\s.,!?;:)\]}\u0000])/g, '$1<strong>$2</strong>');
  working = working.replace(/(^|[\s([{\u0000])_([^\s_](?:[^_\n]*?[^\s_])?)_(?=$|[\s.,!?;:)\]}\u0000])/g, '$1<em>$2</em>');
  working = working.replace(/(^|[\s([{\u0000])~([^\s~](?:[^~\n]*?[^\s~])?)~(?=$|[\s.,!?;:)\]}\u0000])/g, '$1<del>$2</del>');

  // 6. Convert remaining newlines to <br> (removing extra <br> immediately around block <pre>).
  working = working.replace(/\n/g, '<br>');

  // 7. Restore stashed HTML tokens.
  working = working.replace(/\u0000TLTOK(\d+)\u0000/g, (_match, idxStr) => tokens[Number(idxStr)] ?? '');

  // Clean up redundant <br> directly after/before block-level code blocks.
  working = working
    .replace(/<br>(<pre class="code-block">)/g, '$1')
    .replace(/(<\/pre>)<br>/g, '$1');

  return working;
}

/**
 * Format an entry's capture timestamp in its IANA `zoneId` with optional hex daily ordinal,
 * e.g. `2:14 PM · 0x1`.
 *
 * @param {number} createdAtMs
 * @param {string|null|undefined} [zoneId]
 * @param {number|null|undefined} [dailyOrdinal]
 * @returns {string}
 */
export function formatTimestamp(createdAtMs, zoneId, dailyOrdinal) {
  const ms = Number(createdAtMs);
  if (!Number.isFinite(ms)) return '';
  const date = new Date(ms);

  let timeStr = '';
  const tz = typeof zoneId === 'string' && zoneId.trim() ? zoneId.trim() : undefined;
  try {
    timeStr = new Intl.DateTimeFormat('en-US', {
      hour: 'numeric',
      minute: '2-digit',
      hour12: true,
      ...(tz ? { timeZone: tz } : {}),
    }).format(date);
  } catch {
    // Fallback if IANA timezone string is invalid or unsupported.
    timeStr = new Intl.DateTimeFormat('en-US', {
      hour: 'numeric',
      minute: '2-digit',
      hour12: true,
      timeZone: 'UTC',
    }).format(date);
  }

  const ord = Number(dailyOrdinal);
  if (Number.isInteger(ord) && ord > 0) {
    return `${timeStr} · 0x${ord.toString(16)}`;
  }
  return timeStr;
}

/**
 * Format a YYYY-MM-DD localDate string for chat date divider pills.
 * @param {string|null|undefined} localDate
 * @param {number} [createdAtMs]
 * @param {string} [zoneId]
 * @returns {string}
 */
export function formatDateHeading(localDate, createdAtMs, zoneId) {
  const todayLocal = getLocalDateKey(Date.now());
  const yesterdayLocal = getLocalDateKey(Date.now() - 86_400_000);
  const key = localDate || (createdAtMs ? getLocalDateKey(createdAtMs, zoneId) : '');
  if (!key) return '';
  if (key === todayLocal) return 'Today';
  if (key === yesterdayLocal) return 'Yesterday';

  const parts = key.split('-').map(Number);
  if (parts.length === 3 && parts.every(Number.isFinite)) {
    const dt = new Date(Date.UTC(parts[0], parts[1] - 1, parts[2], 12, 0, 0));
    try {
      return new Intl.DateTimeFormat('en-US', {
        weekday: 'short',
        month: 'short',
        day: 'numeric',
        year: 'numeric',
        timeZone: 'UTC',
      }).format(dt);
    } catch {
      return key;
    }
  }
  return key;
}

/** Hour at which a new journal day starts, unless changed. Same as DayStart.kt in the Android app. */
export const DEFAULT_DAY_START_HOUR = 3;
/** Latest hour offered, 6 AM. */
export const MAX_DAY_START_HOUR = 6;

let dayStartHour = DEFAULT_DAY_START_HOUR;

/** @returns {number} */
export function getDayStartHour() {
  return dayStartHour;
}

/**
 * Set the hour (0 to 6) at which a new journal day starts. Anything else restores the default.
 * @param {unknown} hour
 */
export function setDayStartHour(hour) {
  const text = String(hour ?? '').trim();
  const value = text === '' ? NaN : Number(text);
  const valid = Number.isInteger(value) && value >= 0 && value <= MAX_DAY_START_HOUR;
  dayStartHour = valid ? value : DEFAULT_DAY_START_HOUR;
}

/**
 * Compute YYYY-MM-DD key of the journal day a timestamp belongs to, in optional timezone.
 * Before the day start hour, that is still the previous date.
 * @param {number} ms
 * @param {string} [zoneId]
 * @returns {string}
 */
export function getLocalDateKey(ms, zoneId) {
  const date = new Date(ms);
  try {
    const parts = new Intl.DateTimeFormat('en-CA', {
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      hourCycle: 'h23',
      ...(zoneId ? { timeZone: zoneId } : {}),
    }).formatToParts(date);
    const y = parts.find((p) => p.type === 'year')?.value;
    const m = parts.find((p) => p.type === 'month')?.value;
    const d = parts.find((p) => p.type === 'day')?.value;
    const hour = Number(parts.find((p) => p.type === 'hour')?.value);
    if (y && m && d) {
      if (hour >= dayStartHour) return `${y}-${m}-${d}`;
      return new Date(Date.UTC(Number(y), Number(m) - 1, Number(d) - 1)).toISOString().slice(0, 10);
    }
  } catch {
    // Fallback below.
  }
  return new Date(ms - dayStartHour * 3_600_000).toISOString().slice(0, 10);
}

/**
 * Format selected entries in ascending chronological order (`createdAtMs`, tie-broken by `id`),
 * prefixing `[TODO/HIGH]` / `[TODO]` / `[DONE]` and including `#tags` cleanly for copy/paste.
 *
 * Supports both flat entry DTOs and nested `{ entry, tags }` shapes.
 *
 * @param {Array<Object>} entries
 * @returns {string}
 */
export function formatSelectedEntriesForCopy(entries) {
  if (!Array.isArray(entries) || entries.length === 0) return '';

  const normalized = entries.map((raw) => {
    const core = raw?.entry && typeof raw.entry === 'object' ? raw.entry : raw || {};
    const rawTags = Array.isArray(raw?.tags) ? raw.tags : Array.isArray(core?.tags) ? core.tags : [];
    const visibleTags = rawTags
      .filter((t) => {
        const state = t?.state;
        return !state || state === 'USER' || state === 'AUTO_PROMOTED';
      })
      .map((t) => (t?.tag && typeof t.tag === 'object' ? t.tag : t))
      .filter((t) => t && (t.fullPath || t.leafName));

    return {
      id: String(core.id ?? ''),
      createdAtMs: Number(core.createdAtMs ?? 0),
      bodyRaw: String(core.bodyRaw ?? core.bodyPlain ?? '').trim(),
      taskStatus: String(core.taskStatus ?? 'NONE').toUpperCase(),
      taskPriority: String(core.taskPriority ?? 'NONE').toUpperCase(),
      tags: visibleTags,
    };
  });

  normalized.sort((a, b) => {
    if (a.createdAtMs !== b.createdAtMs) return a.createdAtMs - b.createdAtMs;
    return a.id.localeCompare(b.id);
  });

  return normalized
    .map((item) => {
      let prefix = '';
      if (item.taskStatus === 'DONE') {
        prefix = '[DONE]';
      } else if (item.taskStatus === 'TODO') {
        prefix =
          item.taskPriority && item.taskPriority !== 'NONE'
            ? `[TODO/${item.taskPriority}]`
            : '[TODO]';
      }

      const tagString = item.tags
        .map((t) => `#${String(t.fullPath || t.leafName).replace(/^#/, '')}`)
        .join(' ');

      const head = [prefix, item.bodyRaw].filter(Boolean).join(' ');
      if (tagString) {
        return head ? `${head} ${tagString}` : tagString;
      }
      return head;
    })
    .filter((block) => block.length > 0)
    .join('\n\n');
}
