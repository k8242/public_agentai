// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

/**
 * Pure date helpers for the Weekly and Calendar views. They follow the phone app's
 * DefaultDateWeekCalculator and CalendarGridBuilder. Dates are `YYYY-MM-DD` keys and
 * months are `YYYY-MM` keys, so no local time zone is involved.
 */

const DAY_MS = 86_400_000;

function toUtc(ymd) {
  const [y, m, d] = String(ymd).split('-').map(Number);
  return new Date(Date.UTC(y, m - 1, d, 12));
}

function toYmd(date) {
  return date.toISOString().slice(0, 10);
}

function addDays(ymd, days) {
  return toYmd(new Date(toUtc(ymd).getTime() + days * DAY_MS));
}

/** Days from the start of the week to `date`, 0..6. */
function dayOffset(date, weekStart) {
  return weekStart === 'SUNDAY' ? date.getUTCDay() : (date.getUTCDay() + 6) % 7;
}

/**
 * The week containing `ymd`, labelled as on the phone, e.g. `Week 48 · Nov 23–29`.
 * @param {string} ymd
 * @param {'MONDAY'|'SUNDAY'} [weekStart]
 * @returns {{ start: string, end: string, label: string }}
 */
export function weekContaining(ymd, weekStart = 'MONDAY') {
  const start = addDays(ymd, -dayOffset(toUtc(ymd), weekStart));
  const end = addDays(start, 6);

  // The week belongs to the year that holds its fourth day, and week 1 holds January 4.
  const weekYear = toUtc(addDays(start, 3)).getUTCFullYear();
  const jan4 = `${weekYear}-01-04`;
  const firstWeekStart = addDays(jan4, -dayOffset(toUtc(jan4), weekStart));
  const number = Math.round((toUtc(start) - toUtc(firstWeekStart)) / (7 * DAY_MS)) + 1;

  const month = (key) =>
    new Intl.DateTimeFormat('en-US', { month: 'short', timeZone: 'UTC' }).format(toUtc(key));
  const day = (key) => Number(key.slice(8));
  const endLabel = month(start) === month(end) ? day(end) : `${month(end)} ${day(end)}`;
  return { start, end, label: `Week ${number} · ${month(start)} ${day(start)}–${endLabel}` };
}

/** @param {string} month `YYYY-MM` */
export function shiftMonth(month, delta) {
  const [y, m] = month.split('-').map(Number);
  return toYmd(new Date(Date.UTC(y, m - 1 + delta, 1, 12))).slice(0, 7);
}

/** @param {string} month `YYYY-MM` */
export function formatMonthLabel(month) {
  return new Intl.DateTimeFormat('en-US', { month: 'long', year: 'numeric', timeZone: 'UTC' }).format(
    toUtc(`${month}-01`),
  );
}

export function weekdayHeaders(weekStart = 'MONDAY') {
  const fromMonday = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
  return weekStart === 'SUNDAY' ? ['Sun', ...fromMonday.slice(0, 6)] : fromMonday;
}

/**
 * Date keys for a 7-column month grid, with `null` for the blanks around the month.
 * @param {string} month `YYYY-MM`
 * @param {'MONDAY'|'SUNDAY'} [weekStart]
 * @returns {Array<string|null>}
 */
export function buildMonthGrid(month, weekStart = 'MONDAY') {
  const first = `${month}-01`;
  const cells = Array(dayOffset(toUtc(first), weekStart)).fill(null);
  for (let key = first; key.startsWith(month); key = addDays(key, 1)) cells.push(key);
  while (cells.length % 7 !== 0) cells.push(null);
  return cells;
}

/** How many dots a day shows: 0, 1, 2 (for 2-3 notes) or 3 (for 4 or more). */
export function densityDots(entryCount) {
  if (entryCount <= 0) return 0;
  if (entryCount === 1) return 1;
  return entryCount <= 3 ? 2 : 3;
}

/**
 * Group entries by day, newest day and newest entry first.
 * @template {{ id: string, localDate: string, createdAtMs: number }} T
 * @param {T[]} entries
 * @returns {Array<{ date: string, entries: T[] }>}
 */
export function groupByDayNewestFirst(entries) {
  const byDay = new Map();
  for (const entry of entries) {
    if (!byDay.has(entry.localDate)) byDay.set(entry.localDate, []);
    byDay.get(entry.localDate).push(entry);
  }
  return [...byDay]
    .sort(([a], [b]) => b.localeCompare(a))
    .map(([date, items]) => ({
      date,
      entries: items.sort((a, b) => b.createdAtMs - a.createdAtMs || b.id.localeCompare(a.id)),
    }));
}
