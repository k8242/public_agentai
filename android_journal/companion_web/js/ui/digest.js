// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

/**
 * Stage 3 Weekly Digest Summary Engine (Template-Populated).
 *
 * Pure ES2022 module (browser + Node tests) that computes ISO Monday-start week
 * calendar metadata — including `Week of YYYY-MM-DD (weekOfYear: weekOfQuarter/13)` —
 * extracts structured journal characteristics (topics by day, chats/shares,
 * reading/media & bookmarks, wins/completed TODOs, TIL, spending total + daily
 * breakdown, emoji trackers, and threaded daily logs), and populates user-provided
 * or built-in Markdown / TiddlyWiki templates.
 */

export const DIGEST_CUSTOM_TEMPLATES_KEY = 'threadlog_digest_templates_v1';
export const DIGEST_PREFS_KEY = 'threadlog_digest_prefs_v1';

/**
 * Day metadata matching the weekly digest convention (`sun`, `sat`, `fri`, `thur`, `wed`, `tue`, `mon`).
 * Indexed by offset from Monday (0 = Mon .. 6 = Sun).
 */
const DAY_SPEC_FROM_MON = Object.freeze([
  Object.freeze({ offset: 0, key: 'mon', label: 'Mon', full: 'Monday' }),
  Object.freeze({ offset: 1, key: 'tue', label: 'Tue', full: 'Tuesday' }),
  Object.freeze({ offset: 2, key: 'wed', label: 'Wed', full: 'Wednesday' }),
  Object.freeze({ offset: 3, key: 'thur', label: 'Thur', full: 'Thursday' }),
  Object.freeze({ offset: 4, key: 'fri', label: 'Fri', full: 'Friday' }),
  Object.freeze({ offset: 5, key: 'sat', label: 'Sat', full: 'Saturday' }),
  Object.freeze({ offset: 6, key: 'sun', label: 'Sun', full: 'Sunday' }),
]);

export const DEFAULT_TRACKER_EMOJIS = Object.freeze([
  '☕', '🍷', '🍺', '🍶', '🥃', '🍵',
  '🏃', '🚶', '🚴', '🏋️', '🧘', '😴',
  '🔥', '💪', '📚', '🎉', '❤️', '💡', '✅', '❌',
]);

export const DEFAULT_SECTION_TAGS = Object.freeze({
  topics: ['thoughts', 'thought', 'topics', 'topic', 'ideas', 'idea', 'reflection', 'journal'],
  chats: ['chats', 'chat', 'shares', 'share', 'groupchat', 'social'],
  reading: ['reading', 'read', 'books', 'book', 'media', 'watch', 'podcast', 'article', 'articles'],
  wins: ['wins', 'win', 'accomplishments', 'milestone'],
  til: ['til', 'learned', 'learning'],
  spending: ['spending', 'spend', 'expense', 'expenses', 'money', 'finance', 'budget'],
});

/** Tag path given to digests saved as notes. */
export const SAVED_DIGEST_TAG = 'digest/weekly';

/* ==================== ISO Calendar & Week-of-Quarter Math ==================== */

function parseYmdToUtcNoon(input) {
  if (input instanceof Date) {
    return new Date(Date.UTC(input.getFullYear(), input.getMonth(), input.getDate(), 12, 0, 0));
  }
  const str = String(input ?? '').trim();
  const match = str.match(/^(\d{4})-(\d{2})-(\d{2})/);
  if (match) {
    return new Date(Date.UTC(Number(match[1]), Number(match[2]) - 1, Number(match[3]), 12, 0, 0));
  }
  const now = new Date();
  return new Date(Date.UTC(now.getFullYear(), now.getMonth(), now.getDate(), 12, 0, 0));
}

function formatUtcYmd(utcDate) {
  const y = utcDate.getUTCFullYear();
  const m = String(utcDate.getUTCMonth() + 1).padStart(2, '0');
  const d = String(utcDate.getUTCDate()).padStart(2, '0');
  return `${y}-${m}-${d}`;
}

function addUtcDays(utcDate, days) {
  return new Date(utcDate.getTime() + days * 86_400_000);
}

/**
 * Compute Monday-anchored ISO week metadata & quarter progress for any anchor date.
 *
 * Example: `'2026-11-23'` (or any date in Mon 2026-11-23 .. Sun 2026-11-29) yields:
 *  - `monDate`: `'2026-11-23'`
 *  - `sunDate`: `'2026-11-29'`
 *  - `isoWeekYear`: `2026`
 *  - `weekOfYear`: `48`
 *  - `quarter`: `4`
 *  - `weekOfQuarter`: `9`
 *  - `quarterWeeks`: `13`
 *  - `title`: `'Week of 2026-11-23 (48: 9/13)'`
 *  - `yearTag`: `'z2026'`
 *
 * @param {string|Date} [anchorDate] YYYY-MM-DD or Date (defaults to today)
 */
export function computeWeekCalendarMeta(anchorDate) {
  const anchor = parseYmdToUtcNoon(anchorDate);
  // JS getUTCDay(): Sun=0, Mon=1, ..., Sat=6 -> Monday offset 0..6
  const dayOfWeekFromMon = (anchor.getUTCDay() + 6) % 7;
  const monday = addUtcDays(anchor, -dayOfWeekFromMon);
  const sunday = addUtcDays(monday, 6);
  const thursday = addUtcDays(monday, 3);

  // ISO-8601 week year is the Gregorian year of the week's Thursday.
  const isoWeekYear = thursday.getUTCFullYear();
  const jan4 = new Date(Date.UTC(isoWeekYear, 0, 4, 12, 0, 0));
  const jan4OffsetFromMon = (jan4.getUTCDay() + 6) % 7;
  const week1Monday = addUtcDays(jan4, -jan4OffsetFromMon);

  const weekOfYear = Math.round((monday.getTime() - week1Monday.getTime()) / (7 * 86_400_000)) + 1;
  const quarter = Math.min(4, Math.floor((weekOfYear - 1) / 13) + 1);
  const weekOfQuarter = weekOfYear <= 52 ? ((weekOfYear - 1) % 13) + 1 : weekOfYear - 39;
  const quarterWeeks = 13;

  const monDate = formatUtcYmd(monday);
  const sunDate = formatUtcYmd(sunday);
  const title = `Week of ${monDate} (${weekOfYear}: ${weekOfQuarter}/${quarterWeeks})`;
  const yearTag = `z${isoWeekYear}`;

  const daysAsc = DAY_SPEC_FROM_MON.map((spec) => {
    const dt = addUtcDays(monday, spec.offset);
    const dateKey = formatUtcYmd(dt);
    const monthNum = dt.getUTCMonth() + 1;
    const dayNum = dt.getUTCDate();
    return {
      ...spec,
      dateKey,
      shortDate: `${monthNum}/${dayNum}`,
      headerLabel: `${spec.label} ${monthNum}/${dayNum}`,
    };
  });

  const daysDesc = [...daysAsc].reverse();

  return {
    monDate,
    sunDate,
    dateRange: `${monDate} – ${sunDate}`,
    isoWeekYear,
    year: isoWeekYear,
    yearTag,
    weekOfYear,
    quarter,
    weekOfQuarter,
    quarterWeeks,
    title,
    titleWithEmoji: `📅 ${title}`,
    daysAsc,
    daysDesc,
  };
}

/**
 * Shift a YYYY-MM-DD date string by `deltaDays` days.
 * @param {string} ymd
 * @param {number} deltaDays
 * @returns {string}
 */
export function shiftDateYmd(ymd, deltaDays) {
  return formatUtcYmd(addUtcDays(parseYmdToUtcNoon(ymd), deltaDays));
}

/* ==================== Spending & Emoji Tracker Extractors ==================== */

/**
 * Format dollar amount cleanly: `$90` if whole dollars (or `$90.00` when `alwaysCents` is true).
 * @param {number} amount
 * @param {boolean} [alwaysCents=false]
 * @returns {string}
 */
export function formatCurrency(amount, alwaysCents = false) {
  const num = Number(amount);
  if (!Number.isFinite(num) || num === 0) {
    return alwaysCents ? '$0.00' : '$0';
  }
  const fixed = num.toFixed(2);
  if (!alwaysCents && fixed.endsWith('.00')) {
    return `$${Math.round(num)}`;
  }
  return `$${fixed}`;
}

/**
 * Extract spending items (`$amount` + short note) from an entry.
 * Recognizes `$90`, `$12.50`, `$1,200.00`, skipping placeholder `$00.00`.
 *
 * @param {Object} entry
 * @param {{ spendingTags?: string[], mode?: 'auto'|'tags_only' }} [opts]
 * @returns {Array<{ amount: number, note: string, entryId: string, localDate: string }>}
 */
export function extractSpendingFromEntry(entry, opts = {}) {
  const spendingTags = (opts.spendingTags || DEFAULT_SECTION_TAGS.spending).map((t) => t.toLowerCase());
  const mode = opts.mode || 'auto';
  const hasSpendingTag = entryMatchesAnyTag(entry, spendingTags);
  if (mode === 'tags_only' && !hasSpendingTag) return [];

  const text = String(entry?.bodyPlain || entry?.bodyRaw || '');
  if (!text.includes('$')) return [];

  const items = [];
  const lines = text.split(/\r?\n/);
  const regex = /\$([0-9]{1,3}(?:,[0-9]{3})+(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)/g;

  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line) continue;
    let m;
    regex.lastIndex = 0;
    const matches = [];
    while ((m = regex.exec(line)) !== null) {
      const rawNum = m[1];
      if (rawNum === '00.00') continue;
      const val = parseFloat(rawNum.replace(/,/g, ''));
      if (Number.isFinite(val) && val > 0) {
        matches.push({ amount: val, raw: m[0], index: m.index });
      }
    }
    if (matches.length === 0) continue;

    // Clean note text (strip leading "Spent " / currency token / inline hashtags)
    const cleanedNote = line
      .replace(/(?:^|\s)#[A-Za-z0-9_/-]+/g, '')
      .replace(/^\s*(?:spent|spend|paid)\s+/i, '')
      .replace(regex, '')
      .replace(/^[\s:–—-]+|[\s.,;]+$/g, '')
      .replace(/\s+/g, ' ')
      .trim();

    if (matches.length === 1) {
      items.push({
        amount: matches[0].amount,
        note: cleanedNote,
        entryId: entry.id,
        localDate: entry.localDate,
      });
    } else {
      for (const hit of matches) {
        items.push({
          amount: hit.amount,
          note: cleanedNote,
          entryId: entry.id,
          localDate: entry.localDate,
        });
      }
    }
  }

  return items;
}

/**
 * Format a map/list of emoji tracker counts in the concise journal style:
 *  - count 1..3 -> repeated (`🍷`, `🍷🍷`, `☕☕☕`)
 *  - count >= 4 -> compact multiplier (`☕x4`, `🍺x5`)
 *
 * @param {Array<[string, number]>|Map<string, number>} emojiCounts
 * @returns {string}
 */
export function formatEmojiTrackerRun(emojiCounts) {
  const pairs = emojiCounts instanceof Map ? Array.from(emojiCounts.entries()) : Array.isArray(emojiCounts) ? emojiCounts : [];
  const parts = [];
  for (const [emoji, rawCount] of pairs) {
    const count = Math.floor(Number(rawCount) || 0);
    if (!emoji || count <= 0) continue;
    if (count >= 4) {
      parts.push(`${emoji}x${count}`);
    } else {
      parts.push(emoji.repeat(count));
    }
  }
  return parts.join(' ');
}

function collectEntryEmojiCounts(entry, trackerSet, countsMap) {
  const add = (emoji, n = 1) => {
    countsMap.set(emoji, (countsMap.get(emoji) || 0) + n);
  };

  // 1. Entry reactions (each entry reaction counts once per occurrence)
  for (const reaction of entry.reactions || []) {
    const clean = String(reaction || '').trim();
    if (!clean) continue;
    if (!trackerSet || trackerSet.has(clean)) {
      add(clean, 1);
    }
  }

  // 2. Tracked emojis mentioned inside the entry body (supports explicit `☕x4` multiplier too!)
  const body = String(entry.bodyRaw || '');
  if (body && trackerSet) {
    for (const emoji of trackerSet) {
      if (!body.includes(emoji)) continue;
      const escaped = emoji.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
      const multRegex = new RegExp(`${escaped}\\s*[x×]\\s*(\\d+)`, 'gi');
      let remaining = body;
      let match;
      while ((match = multRegex.exec(body)) !== null) {
        const n = parseInt(match[1], 10);
        if (Number.isFinite(n) && n > 0) add(emoji, n);
      }
      remaining = remaining.replace(multRegex, '');
      const plainHits = remaining.split(emoji).length - 1;
      if (plainHits > 0) add(emoji, plainHits);
    }
  }
}

/* ==================== Tag Matching & Formatting Helpers ==================== */

function getEntryTagPaths(entry) {
  return (entry?.tags || [])
    .map((t) => String(t?.fullPath || t?.leafName || '').trim().toLowerCase())
    .filter(Boolean);
}

export function entryMatchesAnyTag(entry, tagQueries = []) {
  if (!Array.isArray(tagQueries) || tagQueries.length === 0) return false;
  const entryPaths = getEntryTagPaths(entry);
  if (entryPaths.length === 0) return false;

  for (const rawQuery of tagQueries) {
    const q = String(rawQuery || '').trim().replace(/^#+/, '').toLowerCase();
    if (!q) continue;
    for (const ep of entryPaths) {
      const leaf = ep.split('/').pop() || ep;
      if (ep === q || ep.startsWith(`${q}/`) || leaf === q) {
        return true;
      }
    }
  }
  return false;
}

/** True for a digest saved as a note, which would otherwise count its week's notes twice. */
export function isSavedDigest(entry) {
  return getEntryTagPaths(entry).includes(SAVED_DIGEST_TAG);
}

function cleanEntryLineText(entry, { stripInlineTags = true } = {}) {
  let text = String(entry?.bodyPlain || entry?.bodyRaw || '').trim();
  if (stripInlineTags) {
    text = text.replace(/(?:^|\s)#[A-Za-z0-9_/-]+/g, ' ');
  }
  return text
    .replace(/\r?\n+/g, ' — ')
    .replace(/\s+/g, ' ')
    .trim();
}

function bulletLine(depth, text, format) {
  if (format === 'tiddlywiki') {
    return `${'*'.repeat(depth)} ${text}`;
  }
  return `${'  '.repeat(depth - 1)}- ${text}`;
}

function formatLink(title, url, format) {
  const safeTitle = String(title || url || '').trim();
  const safeUrl = String(url || '').trim();
  if (!safeUrl) return safeTitle;
  if (format === 'tiddlywiki') {
    return safeTitle && safeTitle !== safeUrl ? `[[${safeTitle}|${safeUrl}]]` : safeUrl;
  }
  return safeTitle && safeTitle !== safeUrl ? `[${safeTitle}](${safeUrl})` : safeUrl;
}

function formatEmptyBullet(placeholder, format) {
  return bulletLine(1, placeholder, format);
}

/* ==================== Built-in Templates ==================== */

export const BUILTIN_DIGEST_TEMPLATES = Object.freeze([
  Object.freeze({
    id: 'weekly_journal_md',
    name: 'Weekly Journal (Markdown)',
    format: 'markdown',
    extension: 'md',
    description: 'Modeled on the weekly digest screenshot: Mon start date (week: quarter/13), Topics by day, Chats, Reading/Media, Wins, TIL, Spending total & daily breakdown, and threaded Daily Logs with emoji trackers.',
    content: `# 📅 {{title}}
Tags: \`jrnl\` \`keep-note\` \`{{year_tag}}\`

**Topics of thought:**

{{topics_by_day}}

**Chats / Groupchat shares**

{{chats}}

**Reading / Media**

{{reading_media}}

**Wins**

{{wins}}

**TIL**

{{til}}

**Spending: =={{spending_total}}==**

{{spending_by_day}}

---

- → ! $ ☑ ✅ ❌ 🍔 🏃 🚶 🚴
- FAIL 🔥
- Distractions

{{daily_logs}}
`,
  }),
  Object.freeze({
    id: 'weekly_journal_tiddlywiki',
    name: 'Weekly Journal (TiddlyWiki .tid)',
    format: 'tiddlywiki',
    extension: 'tid',
    description: 'Ready-to-import TiddlyWiki tiddler matching the exact screenshot layout: title header, jrnl/keep-note/zYYYY tags, nested * / ** bullets, yellow-highlighted Spending total, and daily logs with emoji trackers.',
    content: `title: 📅 {{title}}
tags: jrnl keep-note {{year_tag}}
type: text/vnd.tiddlywiki

''Topics of thought:''

{{topics_by_day}}

''Chats / Groupchat shares''

{{chats}}

''Reading / Media''

{{reading_media}}

''Wins''

{{wins}}

''TIL''

{{til}}

''Spending: @@background-color:yellow;{{spending_total}}@@''

{{spending_by_day}}

---

* → ! $ ☑ ✅ ❌ 🍔 🏃 🚶 🚴
* FAIL 🔥
* Distractions

{{daily_logs}}
`,
  }),
  Object.freeze({
    id: 'compact_review_md',
    name: 'Compact Weekly Review (Markdown)',
    format: 'markdown',
    extension: 'md',
    description: 'Clean executive-style summary focusing on Wins, Open TODOs, Reading/Links, Spending total, Tag activity, and Daily Highlights.',
    content: `# 📅 {{title}}
_Period: {{date_range}} · {{entry_count}} notes · Quarter Q{{quarter}} ({{week_of_quarter}}/{{quarter_weeks}})_

## Highlights & Wins
{{wins}}

## Open TODOs
{{open_todos}}

## Reading & Bookmarks
{{reading_media}}

## Spending ({{spending_total}})
{{spending_by_day}}

## Top Tags
{{tags_summary}}

## Daily Log
{{daily_logs}}
`,
  }),
]);

export const DIGEST_PLACEHOLDER_REFERENCE = Object.freeze([
  { token: '{{title}}', desc: 'Week of YYYY-MM-DD (weekOfYear: weekOfQuarter/13)' },
  { token: '{{mon_date}}', desc: 'Monday start date (YYYY-MM-DD)' },
  { token: '{{sun_date}}', desc: 'Sunday end date (YYYY-MM-DD)' },
  { token: '{{date_range}}', desc: 'Monday – Sunday date span' },
  { token: '{{week_of_year}}', desc: 'ISO week number (1–53)' },
  { token: '{{week_of_quarter}}', desc: 'Week within quarter (1–13)' },
  { token: '{{quarter}}', desc: 'Quarter number (1–4)' },
  { token: '{{year}}', desc: 'ISO week-year (e.g. 2026)' },
  { token: '{{year_tag}}', desc: 'Year tag (e.g. z2026)' },
  { token: '{{entry_count}}', desc: 'Total notes logged in week' },
  { token: '{{topics_by_day}}', desc: 'Topics/thoughts grouped by day (sun..mon)' },
  { token: '{{chats}}', desc: 'Entries tagged #chats / #shares' },
  { token: '{{reading_media}}', desc: 'Reading/media notes + captured bookmarks' },
  { token: '{{wins}}', desc: 'Wins, completed TODOs & highlights with [Day]' },
  { token: '{{til}}', desc: 'Today I Learned (#til) entries' },
  { token: '{{spending_total}}', desc: 'Total weekly spending (e.g. $170.00)' },
  { token: '{{spending_by_day}}', desc: 'Per-day spending breakdown (sun..mon)' },
  { token: '{{open_todos}}', desc: 'Open TODOs logged during the week' },
  { token: '{{completed_todos}}', desc: 'Completed TODOs during the week' },
  { token: '{{highlights}}', desc: 'Starred/highlighted notes' },
  { token: '{{bookmarks}}', desc: 'All URLs/bookmarks captured in the week' },
  { token: '{{tags_summary}}', desc: 'Most used tags with counts' },
  { token: '{{emoji_summary}}', desc: 'Aggregated weekly emoji trackers' },
  { token: '{{daily_logs}}', desc: 'Daily logs with emoji trackers & threaded replies' },
  { token: '{{daily_logs_asc}}', desc: 'Daily logs in chronological Mon → Sun order' },
  { token: '{{tag:projects/threadlog}}', desc: 'Custom section for any tag path (comma-separated)' },
  { token: '{{tag_by_day:thoughts}}', desc: 'Entries for custom tag(s) grouped by day' },
  { token: '{{day:sun}}', desc: 'Entries for a single day (mon..sun)' },
  { token: '{{search:keyword}}', desc: 'Entries containing a specific keyword' },
]);

/* ==================== Core Digest Context Builder ==================== */

/**
 * Build a complete structured weekly digest dataset from ThreadLog entries.
 *
 * @param {Object[]} entries Hydrated ThreadLog entry objects
 * @param {Object} [options]
 * @param {string|Date} [options.anchorDate] Any date within the target week
 * @param {'markdown'|'tiddlywiki'} [options.format='markdown']
 * @param {'desc'|'asc'} [options.dayOrder='desc'] `'desc'` = Sun → Mon (screenshot default)
 * @param {'auto'|'tags_only'} [options.spendingMode='auto']
 * @param {Record<string, string[]>} [options.sectionTags] Custom tag mappings
 * @param {string[]} [options.trackerEmojis] Tracked emojis for day headers
 * @param {string} [options.emptyPlaceholder='(none)']
 */
export function buildWeeklyDigestContext(entries, options = {}) {
  const calendar = computeWeekCalendarMeta(options.anchorDate);
  const format = options.format === 'tiddlywiki' ? 'tiddlywiki' : 'markdown';
  const dayOrder = options.dayOrder === 'asc' ? 'asc' : 'desc';
  const spendingMode = options.spendingMode === 'tags_only' ? 'tags_only' : 'auto';
  const emptyPlaceholder = options.emptyPlaceholder ?? '(none)';

  const sectionTags = {
    topics: options.sectionTags?.topics || DEFAULT_SECTION_TAGS.topics,
    chats: options.sectionTags?.chats || DEFAULT_SECTION_TAGS.chats,
    reading: options.sectionTags?.reading || DEFAULT_SECTION_TAGS.reading,
    wins: options.sectionTags?.wins || DEFAULT_SECTION_TAGS.wins,
    til: options.sectionTags?.til || DEFAULT_SECTION_TAGS.til,
    spending: options.sectionTags?.spending || DEFAULT_SECTION_TAGS.spending,
  };

  const trackerSet = new Set(options.trackerEmojis || DEFAULT_TRACKER_EMOJIS);

  // Filter to active entries within [monDate, sunDate] inclusive, leaving out saved digests
  const weekEntries = (entries || [])
    .filter(
      (e) =>
        e &&
        !e.deleted &&
        e.localDate >= calendar.monDate &&
        e.localDate <= calendar.sunDate &&
        !isSavedDigest(e),
    )
    .sort((a, b) => Number(a.createdAtMs || 0) - Number(b.createdAtMs || 0) || String(a.id).localeCompare(String(b.id)));

  // Index by localDate
  const byDate = new Map();
  for (const day of calendar.daysAsc) {
    byDate.set(day.dateKey, []);
  }
  for (const entry of weekEntries) {
    const list = byDate.get(entry.localDate);
    if (list) list.push(entry);
  }

  const orderedDays = dayOrder === 'asc' ? calendar.daysAsc : calendar.daysDesc;
  const daySpecByDate = new Map(calendar.daysAsc.map((d) => [d.dateKey, d]));

  // 1. Spending extraction (weekly total + per-day breakdown)
  let spendingTotalNum = 0;
  const spendingByDate = new Map();
  for (const day of calendar.daysAsc) {
    const dayEntries = byDate.get(day.dateKey) || [];
    const dayItems = [];
    let daySum = 0;
    for (const entry of dayEntries) {
      const extracted = extractSpendingFromEntry(entry, {
        spendingTags: sectionTags.spending,
        mode: spendingMode,
      });
      for (const item of extracted) {
        daySum += item.amount;
        spendingTotalNum += item.amount;
        dayItems.push(item);
      }
    }
    spendingByDate.set(day.dateKey, { total: daySum, items: dayItems });
  }

  // 2. Per-day emoji trackers & weekly aggregate
  const weeklyEmojiCounts = new Map();
  const emojiByDate = new Map();
  for (const day of calendar.daysAsc) {
    const dayMap = new Map();
    for (const entry of byDate.get(day.dateKey) || []) {
      collectEntryEmojiCounts(entry, trackerSet, dayMap);
      collectEntryEmojiCounts(entry, trackerSet, weeklyEmojiCounts);
    }
    emojiByDate.set(day.dateKey, dayMap);
  }

  // 3. Section collectors
  const chatsEntries = weekEntries.filter((e) => entryMatchesAnyTag(e, sectionTags.chats));
  const tilEntries = weekEntries.filter((e) => entryMatchesAnyTag(e, sectionTags.til));
  const openTodos = weekEntries.filter((e) => e.taskStatus === 'TODO');
  const completedTodos = weekEntries.filter((e) => e.taskStatus === 'DONE');
  const highlightedEntries = weekEntries.filter((e) => Boolean(e.isHighlighted));

  // Wins = #wins tagged OR completed TODOs OR highlighted notes (deduplicated)
  const winsSeen = new Set();
  const winsEntries = [];
  for (const e of weekEntries) {
    if (
      entryMatchesAnyTag(e, sectionTags.wins) ||
      e.taskStatus === 'DONE' ||
      Boolean(e.isHighlighted)
    ) {
      if (!winsSeen.has(e.id)) {
        winsSeen.add(e.id);
        winsEntries.push(e);
      }
    }
  }

  // Reading / Media = tagged reading/media entries + all unique bookmarks in week
  const readingLines = [];
  const seenReadingUrls = new Set();
  const seenReadingTexts = new Set();
  for (const e of weekEntries) {
    const isReadingTag = entryMatchesAnyTag(e, sectionTags.reading);
    for (const bm of e.bookmarks || []) {
      if (!bm?.urlRaw || seenReadingUrls.has(bm.urlRaw)) continue;
      seenReadingUrls.add(bm.urlRaw);
      const label = bm.title || bm.domain || bm.urlRaw;
      readingLines.push(formatLink(label, bm.urlRaw, format));
    }
    if (isReadingTag && (e.bookmarks || []).length === 0) {
      const cleaned = cleanEntryLineText(e);
      if (cleaned && !seenReadingTexts.has(cleaned.toLowerCase())) {
        seenReadingTexts.add(cleaned.toLowerCase());
        readingLines.push(cleaned);
      }
    }
  }

  // All bookmarks
  const allBookmarkLines = [];
  const seenBmUrls = new Set();
  for (const e of weekEntries) {
    for (const bm of e.bookmarks || []) {
      if (!bm?.urlRaw || seenBmUrls.has(bm.urlRaw)) continue;
      seenBmUrls.add(bm.urlRaw);
      allBookmarkLines.push(formatLink(bm.title || bm.domain || bm.urlRaw, bm.urlRaw, format));
    }
  }

  // Tag counts summary
  const tagCounts = new Map();
  for (const e of weekEntries) {
    for (const t of e.tags || []) {
      const p = t.fullPath || t.leafName;
      if (!p) continue;
      tagCounts.set(p, (tagCounts.get(p) || 0) + 1);
    }
  }
  const sortedTagCounts = Array.from(tagCounts.entries()).sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]));

  return {
    calendar,
    format,
    dayOrder,
    emptyPlaceholder,
    sectionTags,
    weekEntries,
    byDate,
    orderedDays,
    daySpecByDate,
    spendingTotalNum,
    spendingByDate,
    emojiByDate,
    weeklyEmojiCounts,
    chatsEntries,
    tilEntries,
    openTodos,
    completedTodos,
    highlightedEntries,
    winsEntries,
    readingLines,
    allBookmarkLines,
    sortedTagCounts,
  };
}

/* ==================== Section Renderers ==================== */

function renderDayGroupedEntries(ctx, predicate, { showEmptyDays = true } = {}) {
  const lines = [];
  for (const day of ctx.orderedDays) {
    const dayEntries = (ctx.byDate.get(day.dateKey) || []).filter(predicate);
    if (dayEntries.length === 0 && !showEmptyDays) continue;
    lines.push(bulletLine(1, day.key, ctx.format));
    if (dayEntries.length === 0) {
      lines.push(bulletLine(2, '—', ctx.format));
    } else {
      for (const e of dayEntries) {
        const text = cleanEntryLineText(e);
        if (text) lines.push(bulletLine(2, text, ctx.format));
      }
    }
  }
  return lines.length > 0 ? lines.join('\n') : formatEmptyBullet(ctx.emptyPlaceholder, ctx.format);
}

function renderEntryBullets(ctx, list, { prefixDay = false, includePriority = false } = {}) {
  if (!list || list.length === 0) {
    return formatEmptyBullet(ctx.emptyPlaceholder, ctx.format);
  }
  return list
    .map((e) => {
      const daySpec = ctx.daySpecByDate.get(e.localDate);
      const prefixParts = [];
      if (prefixDay && daySpec) prefixParts.push(`[${daySpec.label}]`);
      if (includePriority && e.taskPriority && e.taskPriority !== 'NONE') {
        prefixParts.push(`[${e.taskPriority}]`);
      }
      const text = cleanEntryLineText(e);
      const line = [...prefixParts, text].filter(Boolean).join(' ');
      return bulletLine(1, line, ctx.format);
    })
    .join('\n');
}

function renderSpendingByDay(ctx) {
  return ctx.orderedDays
    .map((day) => {
      const info = ctx.spendingByDate.get(day.dateKey) || { total: 0, items: [] };
      const amtStr = formatCurrency(info.total, false);
      const notes = info.items.map((i) => i.note).filter(Boolean).join('; ');
      const text = notes ? `${day.key}: ${amtStr} ${notes}` : `${day.key}: ${amtStr}`;
      return bulletLine(1, text, ctx.format);
    })
    .join('\n');
}

function renderDailyLogs(ctx, daysList) {
  const blocks = [];
  for (const day of daysList) {
    const dayEntries = ctx.byDate.get(day.dateKey) || [];
    const emojiStr = formatEmojiTrackerRun(ctx.emojiByDate.get(day.dateKey));
    const headerCore = emojiStr ? `${day.headerLabel}: (${emojiStr})` : `${day.headerLabel}:`;
    const headerLine = ctx.format === 'tiddlywiki' ? `''${headerCore}''` : `**${headerCore}**`;

    // Build parent -> reply tree within the day
    const dayIds = new Set(dayEntries.map((e) => e.id));
    const childrenByParent = new Map();
    const topLevel = [];
    for (const e of dayEntries) {
      if (e.replyToId && dayIds.has(e.replyToId)) {
        const arr = childrenByParent.get(e.replyToId) || [];
        arr.push(e);
        childrenByParent.set(e.replyToId, arr);
      } else {
        topLevel.push(e);
      }
    }

    const lines = [headerLine, ''];
    if (topLevel.length === 0) {
      lines.push(bulletLine(1, '—', ctx.format));
    } else {
      const formatEntryText = (entry) => {
        const parts = [];
        if (entry.taskStatus === 'DONE') parts.push('✅');
        else if (entry.taskStatus === 'TODO') {
          parts.push(entry.taskPriority && entry.taskPriority !== 'NONE' ? `[TODO/${entry.taskPriority}]` : '☐');
        }
        if (entry.isHighlighted) parts.push('★');
        parts.push(cleanEntryLineText(entry));
        return parts.filter(Boolean).join(' ');
      };

      const visit = (entry, depth) => {
        const text = formatEntryText(entry);
        if (text) lines.push(bulletLine(depth, text, ctx.format));
        const replies = childrenByParent.get(entry.id) || [];
        for (const child of replies) {
          visit(child, Math.min(depth + 1, 4));
        }
      };

      for (const entry of topLevel) {
        visit(entry, 1);
      }
    }

    blocks.push(lines.join('\n'));
  }

  return blocks.join('\n\n');
}

/* ==================== Template Population Engine ==================== */

/**
 * Populate a digest template string with computed week metadata and journal entries.
 *
 * Supports built-in tokens (`{{title}}`, `{{mon_date}}`, `{{topics_by_day}}`,
 * `{{spending_total}}`, `{{daily_logs}}`, etc.) AND dynamic parameterized tokens:
 *  - `{{tag:tagA,tagB}}`
 *  - `{{tag_by_day:tagA,tagB}}`
 *  - `{{day:sun}}` (or `mon`, `tue`, `wed`, `thur`, `fri`, `sat`)
 *  - `{{search:keyword}}`
 *
 * @param {string} templateText
 * @param {Object[]} entries
 * @param {Object} [options]
 * @returns {{ output: string, calendar: Object, stats: Object }}
 */
export function populateDigestTemplate(templateText, entries, options = {}) {
  const ctx = buildWeeklyDigestContext(entries, options);
  const { calendar } = ctx;

  // Topics of thought: entries matching topics tags; if none explicitly tagged, fall back to non-spending notes
  const hasAnyTopicTag = ctx.weekEntries.some((e) => entryMatchesAnyTag(e, ctx.sectionTags.topics));
  const topicsPredicate = hasAnyTopicTag
    ? (e) => entryMatchesAnyTag(e, ctx.sectionTags.topics)
    : (e) => !entryMatchesAnyTag(e, ctx.sectionTags.spending);

  const staticTokens = {
    title: calendar.title,
    title_with_emoji: calendar.titleWithEmoji,
    mon_date: calendar.monDate,
    sun_date: calendar.sunDate,
    date_range: calendar.dateRange,
    year: String(calendar.year),
    year_tag: calendar.yearTag,
    week_of_year: String(calendar.weekOfYear),
    quarter: String(calendar.quarter),
    week_of_quarter: String(calendar.weekOfQuarter),
    quarter_weeks: String(calendar.quarterWeeks),
    entry_count: String(ctx.weekEntries.length),
    generated_at: new Date().toISOString().slice(0, 16).replace('T', ' '),

    topics_by_day: renderDayGroupedEntries(ctx, topicsPredicate, { showEmptyDays: true }),
    chats: renderEntryBullets(ctx, ctx.chatsEntries),
    reading_media:
      ctx.readingLines.length > 0
        ? ctx.readingLines.map((line) => bulletLine(1, line, ctx.format)).join('\n')
        : formatEmptyBullet(ctx.emptyPlaceholder, ctx.format),
    wins: renderEntryBullets(ctx, ctx.winsEntries, { prefixDay: true }),
    til: renderEntryBullets(ctx, ctx.tilEntries),
    spending_total: formatCurrency(ctx.spendingTotalNum, true),
    spending_by_day: renderSpendingByDay(ctx),
    open_todos: renderEntryBullets(ctx, ctx.openTodos, { includePriority: true }),
    completed_todos: renderEntryBullets(ctx, ctx.completedTodos, { prefixDay: true }),
    highlights: renderEntryBullets(ctx, ctx.highlightedEntries, { prefixDay: true }),
    bookmarks:
      ctx.allBookmarkLines.length > 0
        ? ctx.allBookmarkLines.map((line) => bulletLine(1, line, ctx.format)).join('\n')
        : formatEmptyBullet(ctx.emptyPlaceholder, ctx.format),
    tags_summary:
      ctx.sortedTagCounts.length > 0
        ? ctx.sortedTagCounts
            .slice(0, 12)
            .map(([tag, count]) => bulletLine(1, `#${tag} (${count})`, ctx.format))
            .join('\n')
        : formatEmptyBullet(ctx.emptyPlaceholder, ctx.format),
    emoji_summary: formatEmojiTrackerRun(ctx.weeklyEmojiCounts) || ctx.emptyPlaceholder,
    daily_logs: renderDailyLogs(ctx, ctx.orderedDays),
    daily_logs_asc: renderDailyLogs(ctx, calendar.daysAsc),
    daily_logs_desc: renderDailyLogs(ctx, calendar.daysDesc),
  };

  const output = String(templateText ?? '').replace(/\{\{\s*([^}]+?)\s*\}\}/g, (fullMatch, rawExpr) => {
    const expr = rawExpr.trim();
    const lower = expr.toLowerCase();

    if (Object.prototype.hasOwnProperty.call(staticTokens, lower)) {
      return staticTokens[lower];
    }

    // Dynamic {{tag:foo,bar}}
    if (lower.startsWith('tag:')) {
      const tags = expr
        .slice(4)
        .split(',')
        .map((s) => s.trim())
        .filter(Boolean);
      const matched = ctx.weekEntries.filter((e) => entryMatchesAnyTag(e, tags));
      return renderEntryBullets(ctx, matched);
    }

    // Dynamic {{tag_by_day:foo,bar}}
    if (lower.startsWith('tag_by_day:')) {
      const tags = expr
        .slice(11)
        .split(',')
        .map((s) => s.trim())
        .filter(Boolean);
      return renderDayGroupedEntries(ctx, (e) => entryMatchesAnyTag(e, tags), { showEmptyDays: true });
    }

    // Dynamic {{day:sun}} / {{day:thur}} / {{day:thu}}
    if (lower.startsWith('day:')) {
      const rawDay = expr.slice(4).trim().toLowerCase();
      const normalizedDay = rawDay === 'thu' ? 'thur' : rawDay.slice(0, 4) === 'thur' ? 'thur' : rawDay.slice(0, 3);
      const daySpec = calendar.daysAsc.find((d) => d.key === normalizedDay);
      if (!daySpec) return formatEmptyBullet(ctx.emptyPlaceholder, ctx.format);
      const list = ctx.byDate.get(daySpec.dateKey) || [];
      return renderEntryBullets(ctx, list);
    }

    // Dynamic {{search:term}}
    if (lower.startsWith('search:')) {
      const needle = expr.slice(7).trim().toLowerCase();
      if (!needle) return formatEmptyBullet(ctx.emptyPlaceholder, ctx.format);
      const matched = ctx.weekEntries.filter((e) =>
        String(e.bodyPlain || e.bodyRaw || '').toLowerCase().includes(needle),
      );
      return renderEntryBullets(ctx, matched, { prefixDay: true });
    }

    // Unknown token left intact so user sees typo clearly.
    return fullMatch;
  });

  return {
    output,
    calendar,
    stats: {
      entryCount: ctx.weekEntries.length,
      spendingTotal: ctx.spendingTotalNum,
      spendingTotalFormatted: formatCurrency(ctx.spendingTotalNum, true),
      winsCount: ctx.winsEntries.length,
      openTodosCount: ctx.openTodos.length,
      readingCount: ctx.readingLines.length,
    },
  };
}

/* ==================== Custom Template Persistence ==================== */

export function loadCustomDigestTemplates(storage = globalThis.localStorage) {
  try {
    const raw = storage?.getItem(DIGEST_CUSTOM_TEMPLATES_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

export function saveCustomDigestTemplate(template, storage = globalThis.localStorage) {
  const existing = loadCustomDigestTemplates(storage);
  const id = template.id || `custom_${Date.now()}`;
  const item = {
    id,
    name: String(template.name || 'Custom Template').trim(),
    format: template.format === 'tiddlywiki' ? 'tiddlywiki' : 'markdown',
    extension: template.format === 'tiddlywiki' ? 'tid' : 'md',
    content: String(template.content ?? ''),
    isCustom: true,
  };
  const next = existing.filter((t) => t.id !== id);
  next.push(item);
  try {
    storage?.setItem(DIGEST_CUSTOM_TEMPLATES_KEY, JSON.stringify(next));
  } catch {
    // Ignore storage quota errors.
  }
  return item;
}

export function deleteCustomDigestTemplate(templateId, storage = globalThis.localStorage) {
  const existing = loadCustomDigestTemplates(storage);
  const next = existing.filter((t) => t.id !== templateId);
  try {
    storage?.setItem(DIGEST_CUSTOM_TEMPLATES_KEY, JSON.stringify(next));
  } catch {
    // Ignore errors.
  }
  return next;
}
