// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

/**
 * Pure helpers that let the feed show a saved note from the save response itself, instead of
 * waiting for the whole tag list and feed to be fetched again.
 */

/** Views whose contents can be worked out here. In any other view the next refresh decides. */
const KNOWN_MODES = new Set(['all', 'todos', 'tag', 'archived']);

function hasTagInSubtree(entry, tagPath) {
  const target = String(tagPath).toLowerCase();
  return (entry.tags || []).some((t) => {
    const path = String(t.fullPath ?? '').toLowerCase();
    return path === target || path.startsWith(`${target}/`);
  });
}

function matchesTodoFilter(entry, query) {
  const wanted = query.todoMode || 'OPEN';
  const statusOk =
    wanted === 'ALL'
      ? entry.taskStatus === 'TODO' || entry.taskStatus === 'DONE'
      : entry.taskStatus === (wanted === 'OPEN' ? 'TODO' : 'DONE');
  return statusOk && (!query.priority || entry.taskPriority === query.priority);
}

/**
 * Whether a normalized entry belongs in the feed described by `query`, using the same rules as
 * `GET /api/entries`. Search text is not evaluated here: only the server can match it.
 * @param {Object} entry
 * @param {import('../api/dataAdapter.js').EntriesQueryParams} query
 */
export function entryMatchesQuery(entry, query) {
  if (query.mode === 'archived') return entry.isArchived;
  if (entry.isArchived) return false;
  if (query.mode === 'todos') {
    return matchesTodoFilter(entry, query) && (!query.tagPath || hasTagInSubtree(entry, query.tagPath));
  }
  if (query.mode === 'tag') {
    return (
      (!query.tagPath || hasTagInSubtree(entry, query.tagPath)) &&
      (!query.todoMode || matchesTodoFilter(entry, query))
    );
  }
  return (
    (!query.untaggedOnly || (entry.tags || []).length === 0) &&
    (!query.hideTodos || entry.taskStatus === 'NONE')
  );
}

/**
 * Put a newly created entry into the loaded (newest first) page.
 * @returns {Object[]|null} the new list, or null when only the server can place the entry.
 */
export function insertCreatedEntry(entries, entry, query, hasMore) {
  if (!entry?.id || !KNOWN_MODES.has(query.mode) || query.q || query.sort === 'PRIORITY') return null;
  if (!entryMatchesQuery(entry, query)) return null;
  const rest = entries.filter((e) => e.id !== entry.id);
  const index = rest.findIndex(
    (e) =>
      e.createdAtMs < entry.createdAtMs || (e.createdAtMs === entry.createdAtMs && e.id < entry.id),
  );
  // Older than everything loaded: it belongs on a page that has not been fetched yet.
  if (index === -1 && hasMore) return null;
  rest.splice(index === -1 ? rest.length : index, 0, entry);
  return rest;
}

/**
 * Replace an edited entry in the loaded page, or drop it when it no longer matches the view.
 * @returns {Object[]}
 */
export function applyUpdatedEntry(entries, entry, query) {
  if (!entry?.id) return entries;
  if (KNOWN_MODES.has(query.mode) && !entryMatchesQuery(entry, query)) {
    return entries.filter((e) => e.id !== entry.id);
  }
  return entries.map((e) => (e.id === entry.id ? entry : e));
}

/**
 * Wrap an async task so that it never overlaps itself. Calls made while it runs share one more
 * run afterwards, so a burst of change events costs two runs at most.
 * @param {() => Promise<void>} task
 */
export function createSingleFlight(task) {
  let running = null;
  let again = false;
  return () => {
    if (running) {
      again = true;
      return running;
    }
    running = (async () => {
      try {
        do {
          again = false;
          await task();
        } while (again);
      } finally {
        running = null;
      }
    })();
    return running;
  };
}
