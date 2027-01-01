// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

/**
 * Pluggable DataAdapter contract for the ThreadLog Companion Web Client.
 *
 * This single interface powers both:
 *  - Stage 1: {@link LanDataAdapter} (local phone Wi-Fi HTTP/1.1 REST + SSE server)
 *  - Stage 3: GoogleSheetsDriveAdapter (standalone browser OAuth -> Sheets/Drive API)
 *
 * Zero build dependencies — pure ES2022 module.
 */

/**
 * Structured error thrown by DataAdapter implementations.
 */
export class AdapterError extends Error {
  /**
   * @param {string} message
   * @param {number} [status=0]
   * @param {string} [code='ADAPTER_ERROR']
   * @param {{ retryAfterSeconds?: number, details?: unknown }} [extra]
   */
  constructor(message, status = 0, code = 'ADAPTER_ERROR', extra = {}) {
    super(message);
    this.name = 'AdapterError';
    this.status = status;
    this.code = code;
    this.retryAfterSeconds = extra.retryAfterSeconds ?? null;
    this.details = extra.details ?? null;
  }
}

/**
 * @typedef {Object} ServerInfo
 * @property {string} appName
 * @property {string} version
 * @property {boolean} requiresPin
 */

/**
 * @typedef {Object} OverviewCounts
 * @property {number} allCount
 * @property {number} openTodoCount
 * @property {number} completedTodoCount
 * @property {number} archivedCount
 */

/**
 * @typedef {Object} TagRecord
 * @property {string} id
 * @property {string|null} [parentId]
 * @property {string} fullPath
 * @property {string} leafName
 * @property {string} rootCategory
 * @property {string} colorToken
 * @property {string[]} [aliases]
 * @property {string} [displayLabel]
 * @property {number} [entryCount]
 * @property {number} [openTodoCount]
 * @property {number|null} [latestCreatedAtMs]
 * @property {string|null} [latestPreview]
 */

/**
 * @typedef {Object} TagsResponse
 * @property {'RECENT'|'NAME_ASC'|'MOST_USED'|'COLOR'} tagSortOrder
 * @property {'MONDAY'|'SUNDAY'} [weekStart] The phone's setting; Monday when absent
 * @property {OverviewCounts} overview
 * @property {TagRecord[]} tags
 * @property {TagRecord[]} recentTags
 */

/**
 * @typedef {Object} EntriesQueryParams
 * @property {'all'|'todos'|'tag'|'archived'} [mode]
 * @property {string} [tagId]
 * @property {string} [tagPath]
 * @property {boolean} [untaggedOnly]
 * @property {boolean} [hideTodos]
 * @property {'OPEN'|'DONE'|'COMPLETED'|'ALL'} [todoMode]
 * @property {'NONE'|'LOW'|'MEDIUM'|'HIGH'} [priority]
 * @property {'NEWEST'|'PRIORITY'} [sort]
 * @property {string} [q]
 * @property {number} [limit]
 * @property {number} [offset]
 */

/**
 * @typedef {Object} EntriesResponse
 * @property {Object[]} entries
 * @property {boolean} hasMore
 * @property {{ openCount: number, completedCount: number }} [todoCounts]
 */

/**
 * @typedef {Object} CreateEntryPayload
 * @property {string} bodyRaw
 * @property {string[]} [tagIds]
 * @property {string|null} [replyToId]
 * @property {boolean} [isTask]
 * @property {'NONE'|'LOW'|'MEDIUM'|'HIGH'} [taskPriority]
 * @property {boolean} [isHighlighted]
 * @property {number|null} [createdAtMs]
 * @property {string} [zoneId]
 * @property {Object[]} [stagedAttachments]
 */

/**
 * @typedef {Object} UpdateEntryPatch
 * @property {string} [bodyRaw]
 * @property {'NONE'|'TODO'|'DONE'} [taskStatus]
 * @property {'NONE'|'LOW'|'MEDIUM'|'HIGH'} [taskPriority]
 * @property {boolean} [isHighlighted]
 * @property {boolean} [archived]
 * @property {string} [toggleReaction]
 * @property {string} [addTagId]
 * @property {string} [removeTagId]
 * @property {string} [bookmarkId]
 * @property {boolean} [bookmarkCollapsed]
 */

/**
 * Base class defining the pluggable ThreadLog DataAdapter contract.
 */
export class DataAdapter {
  /** @returns {Promise<ServerInfo>} */
  async getInfo() {
    throw new Error('DataAdapter.getInfo() not implemented');
  }

  /**
   * Authenticate / pair with the backend.
   * @param {string} pin
   * @returns {Promise<{ token: string }>}
   */
  async pair(pin) {
    void pin;
    throw new Error('DataAdapter.pair() not implemented');
  }

  /**
   * Disconnect current session and close any live subscriptions.
   * @returns {Promise<void>}
   */
  async disconnect() {
    throw new Error('DataAdapter.disconnect() not implemented');
  }

  /**
   * Whether the adapter currently holds a session credential.
   * @returns {boolean}
   */
  isAuthenticated() {
    return false;
  }

  /**
   * Subscribe to real-time change events.
   * @param {(event: unknown) => void} onChange
   * @param {(status: 'live'|'reconnecting'|'disconnected') => void} [onStatusChange]
   * @returns {() => void} unsubscribe callback
   */
  subscribeChanges(onChange, onStatusChange) {
    void onChange;
    onStatusChange?.('disconnected');
    return () => {};
  }

  /** @returns {Promise<TagsResponse>} */
  async getTags() {
    throw new Error('DataAdapter.getTags() not implemented');
  }

  /**
   * @param {EntriesQueryParams} [params]
   * @returns {Promise<EntriesResponse>}
   */
  async getEntries(params = {}) {
    void params;
    throw new Error('DataAdapter.getEntries() not implemented');
  }

  /**
   * Every unarchived entry from `from` to `to`, both included, as `YYYY-MM-DD` dates.
   * @param {{ from: string, to: string, tagPath?: string }} params
   * @returns {Promise<{ entries: Object[] }>}
   */
  async getEntriesByDate(params) {
    void params;
    throw new Error('DataAdapter.getEntriesByDate() not implemented');
  }

  /**
   * Counts for each day of a `YYYY-MM` month that has unarchived entries.
   * @param {{ month: string, tagPath?: string }} params
   * @returns {Promise<{ days: Array<{ localDate: string, entryCount: number, openTodoCount: number, completedTodoCount: number }> }>}
   */
  async getCalendarMonth(params) {
    void params;
    throw new Error('DataAdapter.getCalendarMonth() not implemented');
  }

  /**
   * @param {CreateEntryPayload} payload
   * @returns {Promise<{ entry: Object }>}
   */
  async createEntry(payload) {
    void payload;
    throw new Error('DataAdapter.createEntry() not implemented');
  }

  /**
   * @param {string} id
   * @param {UpdateEntryPatch} patch
   * @returns {Promise<{ entry: Object }>}
   */
  async updateEntry(id, patch) {
    void id;
    void patch;
    throw new Error('DataAdapter.updateEntry() not implemented');
  }

  /**
   * @param {string} id
   * @returns {Promise<void>}
   */
  async deleteEntry(id) {
    void id;
    throw new Error('DataAdapter.deleteEntry() not implemented');
  }

  /**
   * @param {string} id
   * @returns {Promise<{ entry?: Object }|void>}
   */
  async restoreEntry(id) {
    void id;
    throw new Error('DataAdapter.restoreEntry() not implemented');
  }

  /**
   * @param {string} fullPath
   * @returns {Promise<{ tag: TagRecord }>}
   */
  async createTag(fullPath) {
    void fullPath;
    throw new Error('DataAdapter.createTag() not implemented');
  }

  /**
   * @param {string} tagId
   * @param {string} colorToken
   * @returns {Promise<{ tag?: TagRecord }|void>}
   */
  async updateTagColor(tagId, colorToken) {
    void tagId;
    void colorToken;
    throw new Error('DataAdapter.updateTagColor() not implemented');
  }

  /**
   * @param {string} tagId
   * @returns {Promise<void>}
   */
  async deleteTag(tagId) {
    void tagId;
    throw new Error('DataAdapter.deleteTag() not implemented');
  }

  /**
   * @param {'RECENT'|'NAME_ASC'|'MOST_USED'|'COLOR'} tagSortOrder
   * @returns {Promise<void>}
   */
  async updateTagSortOrder(tagSortOrder) {
    void tagSortOrder;
    throw new Error('DataAdapter.updateTagSortOrder() not implemented');
  }

  /**
   * @param {File|Blob|Uint8Array} file
   * @returns {Promise<{ attachment: Object }>}
   */
  async uploadMedia(file) {
    void file;
    throw new Error('DataAdapter.uploadMedia() not implemented');
  }

  /**
   * @param {string} attachmentId
   * @returns {string}
   */
  mediaUrl(attachmentId) {
    void attachmentId;
    throw new Error('DataAdapter.mediaUrl() not implemented');
  }

  /**
   * @param {string} bookmarkId
   * @returns {string}
   */
  thumbnailUrl(bookmarkId) {
    void bookmarkId;
    throw new Error('DataAdapter.thumbnailUrl() not implemented');
  }
}
