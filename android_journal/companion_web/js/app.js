// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

import { LanDataAdapter } from './api/lanAdapter.js';
import {
  TAG_COLOR_PRESETS,
  computeTagDisplayLabels,
  escapeHtml,
  formatDateHeading,
  formatSelectedEntriesForCopy,
  formatTimestamp,
  getLocalDateKey,
  renderFormattedBody,
  resolveTagColors,
  sortTags,
} from './ui/format.js';

const THEME_STORAGE_KEY = 'threadlog_theme';
const QUICK_REACTIONS = ['👍', '❤️', '🔥', '💡', '✅', '👀'];
const PAGE_LIMIT = 50;

/**
 * Safely allow only http:// or https:// URLs in anchor hrefs.
 * @param {string|null|undefined} raw
 * @returns {string}
 */
function safeHttpUrl(raw) {
  if (!raw || typeof raw !== 'string') return '#';
  const trimmed = raw.trim();
  return /^https?:\/\//i.test(trimmed) ? trimmed : '#';
}

/**
 * Normalize either flat or nested EntryWithDetails payloads from the server.
 * @param {Object} raw
 */
function normalizeEntry(raw) {
  const core = raw?.entry && typeof raw.entry === 'object' ? raw.entry : raw || {};
  const rawTags = Array.isArray(raw?.tags) ? raw.tags : Array.isArray(core?.tags) ? core.tags : [];
  const tags = rawTags
    .filter((t) => {
      const state = t?.state;
      return !state || state === 'USER' || state === 'AUTO_PROMOTED';
    })
    .map((t) => (t?.tag && typeof t.tag === 'object' ? { ...t.tag, state: t.state } : t))
    .filter((t) => t && t.id);

  const bookmarks = Array.isArray(raw?.bookmarks)
    ? raw.bookmarks
    : Array.isArray(core?.bookmarks)
      ? core.bookmarks
      : [];

  const attachments = Array.isArray(raw?.attachments)
    ? raw.attachments
    : Array.isArray(core?.attachments)
      ? core.attachments
      : [];

  const createdAtMs = Number(core.createdAtMs ?? Date.now());
  const updatedAtMs = core.updatedAtMs != null ? Number(core.updatedAtMs) : null;
  const archivedAtMs = core.archivedAtMs != null ? Number(core.archivedAtMs) : null;

  return {
    id: String(core.id ?? ''),
    createdAtMs,
    zoneId: core.zoneId || Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC',
    localDate: core.localDate || getLocalDateKey(createdAtMs, core.zoneId),
    bodyRaw: String(core.bodyRaw ?? ''),
    bodyPlain: String(core.bodyPlain ?? core.bodyRaw ?? ''),
    replyToId: core.replyToId ?? null,
    replyPreview: raw?.replyPreview ?? core?.replyPreview ?? null,
    updatedAtMs,
    isEdited: Boolean(core.isEdited || (updatedAtMs && updatedAtMs > createdAtMs)),
    archivedAtMs,
    isArchived: Boolean(core.isArchived || core.archived || archivedAtMs != null),
    taskStatus: String(core.taskStatus ?? 'NONE').toUpperCase(),
    taskPriority: String(core.taskPriority ?? 'NONE').toUpperCase(),
    isHighlighted: Boolean(core.isHighlighted),
    reactions: Array.isArray(core.reactions) ? core.reactions : [],
    dailyOrdinal: Number(raw?.dailyOrdinal ?? core?.dailyOrdinal ?? 0),
    tags,
    bookmarks,
    attachments,
  };
}

/**
 * Normalize either flat or nested DrawerTagSummary items.
 * @param {Object} raw
 */
function normalizeTag(raw) {
  const core = raw?.tag && typeof raw.tag === 'object' ? raw.tag : raw || {};
  const fullPath = String(core.fullPath ?? core.leafName ?? '');
  const leafName = String(core.leafName ?? (fullPath.split('/').pop() || fullPath));
  return {
    id: String(core.id ?? ''),
    parentId: core.parentId ?? null,
    fullPath,
    leafName,
    rootCategory: String(core.rootCategory ?? 'OTHER').toUpperCase(),
    colorToken: String(core.colorToken ?? 'default'),
    aliases: Array.isArray(core.aliases) ? core.aliases : [],
    displayLabel: raw?.displayLabel ?? core?.displayLabel ?? null,
    entryCount: Number(raw?.entryCount ?? core?.entryCount ?? 0),
    openTodoCount: Number(raw?.openTodoCount ?? core?.openTodoCount ?? 0),
    latestCreatedAtMs:
      raw?.latestCreatedAtMs !== undefined
        ? raw.latestCreatedAtMs
        : core?.latestCreatedAtMs !== undefined
          ? core.latestCreatedAtMs
          : null,
    latestPreview: raw?.latestPreview ?? core?.latestPreview ?? null,
  };
}

class ThreadLogCompanionApp {
  constructor() {
    this.adapter = new LanDataAdapter({
      onUnauthorized: () => this.handleUnauthorized(),
    });

    this.state = {
      isDark: false,
      serverInfo: null,
      sseStatus: 'disconnected',
      overview: {
        allCount: 0,
        openTodoCount: 0,
        completedTodoCount: 0,
        archivedCount: 0,
      },
      tagSortOrder: 'RECENT',
      tags: [],
      recentTags: [],
      tagLabels: new Map(),
      tagSearch: '',

      // Active navigation & filters
      mode: 'all', // 'all' | 'todos' | 'tag' | 'archived'
      searchQuery: '',
      // All Notes filters
      untaggedOnly: false,
      hideTodos: false,
      // TODOs filters
      todoMode: 'OPEN', // 'OPEN' | 'DONE' | 'ALL'
      todoPriority: null, // null | 'HIGH' | 'MEDIUM' | 'LOW' | 'NONE'
      todoSort: 'NEWEST', // 'NEWEST' | 'PRIORITY'
      todoTagId: '',
      // Tag view filters
      activeTagId: null,
      selectedSubTagId: null,
      tagTodoMode: null, // null (All notes) | 'OPEN' | 'DONE' | 'ALL'
      tagPriority: null,
      tagSort: 'NEWEST',

      // Feed state
      entries: [],
      hasMore: false,
      todoCounts: { openCount: 0, completedCount: 0 },
      isLoadingFeed: false,

      // Multi-select
      selectedIds: new Set(),

      // Composer state
      composerTagIds: [],
      composerIsTask: false,
      composerPriority: 'NONE',
      composerHighlighted: false,
      composerReplyTo: null, // entry object
      composerEditEntry: null, // entry object
      composerStagedAttachments: [],
      composerBackdateOpen: false,
      composerBackdateValue: '',

      // Active modals / menus
      contextMenuEntryId: null,
      colorPickerTagId: null,
      tagPickerMode: null, // 'composer' | 'entry' | 'batch'
      tagPickerEntryId: null,
      tagPickerSelectedIds: new Set(),
      tagPickerInitialIds: new Set(),
      tagPickerQuery: '',
    };

    this._unsubscribeSse = null;
    this._sseRefreshTimer = null;
    this._searchTimer = null;
    this._pinCooldownTimer = null;

    this.dom = this._bindDom();
    this._initTheme();
    this._attachListeners();
    this._bootstrap();
  }

  _bindDom() {
    const q = (id) => document.getElementById(id);
    return {
      app: q('app'),
      normalHeader: q('normal-header'),
      selectionHeader: q('selection-header'),
      selectionCloseBtn: q('selection-close-btn'),
      selectionCountLabel: q('selection-count-label'),
      selectionSelectVisibleBtn: q('selection-select-visible-btn'),
      selectionCopyTopBtn: q('selection-copy-top-btn'),

      sidebarToggleBtn: q('sidebar-toggle-btn'),
      sidebar: q('sidebar'),
      sidebarBackdrop: q('sidebar-backdrop'),
      viewTitle: q('view-title'),
      viewSubtitle: q('view-subtitle'),
      globalSearchInput: q('global-search-input'),
      globalSearchClear: q('global-search-clear'),
      sseStatusPill: q('sse-status-pill'),
      sseStatusLabel: q('sse-status-label'),
      themeToggleBtn: q('theme-toggle-btn'),
      themeIconSun: q('theme-icon-sun'),
      themeIconMoon: q('theme-icon-moon'),
      disconnectBtn: q('disconnect-btn'),

      navCountAll: q('nav-count-all'),
      navCountTodos: q('nav-count-todos'),
      navCountArchived: q('nav-count-archived'),
      toggleNewTagBtn: q('toggle-new-tag-btn'),
      newTagForm: q('new-tag-form'),
      newTagInput: q('new-tag-input'),
      tagSearchInput: q('tag-search-input'),
      tagSortSelect: q('tag-sort-select'),
      sidebarTagList: q('sidebar-tag-list'),

      filterStrip: q('filter-strip'),
      feedScroll: q('feed-scroll'),
      loadOlderWrap: q('load-older-wrap'),
      loadOlderBtn: q('load-older-btn'),
      feedList: q('feed-list'),
      feedEmpty: q('feed-empty'),
      feedEmptyTitle: q('feed-empty-title'),
      feedEmptySubtitle: q('feed-empty-subtitle'),

      batchActionBar: q('batch-action-bar'),
      batchCopyBtn: q('batch-copy-btn'),
      batchTagsBtn: q('batch-tags-btn'),
      batchTodoBtn: q('batch-todo-btn'),
      batchHighlightBtn: q('batch-highlight-btn'),
      batchArchiveBtn: q('batch-archive-btn'),
      batchArchiveLabel: q('batch-archive-label'),
      batchDeleteBtn: q('batch-delete-btn'),

      composerBar: q('composer-bar'),
      composerContextBanner: q('composer-context-banner'),
      composerContextKind: q('composer-context-kind'),
      composerContextText: q('composer-context-text'),
      composerContextCancel: q('composer-context-cancel'),
      composerAttachments: q('composer-attachments'),
      composerBackdateRow: q('composer-backdate-row'),
      composerBackdateInput: q('composer-backdate-input'),
      composerBackdateClear: q('composer-backdate-clear'),
      composerTags: q('composer-tags'),
      composerAddTagBtn: q('composer-add-tag-btn'),
      composerTodoBtn: q('composer-todo-btn'),
      composerPrioritySelect: q('composer-priority-select'),
      composerHighlightBtn: q('composer-highlight-btn'),
      composerFileInput: q('composer-file-input'),
      composerBackdateBtn: q('composer-backdate-btn'),
      composerTextarea: q('composer-textarea'),
      composerSendBtn: q('composer-send-btn'),
      composerSendLabel: q('composer-send-label'),
      composerUploadStatus: q('composer-upload-status'),

      contextMenu: q('context-menu'),
      pinModal: q('pin-modal'),
      pinServerMeta: q('pin-server-meta'),
      pinForm: q('pin-form'),
      pinInput: q('pin-input'),
      pinError: q('pin-error'),
      pinSubmitBtn: q('pin-submit-btn'),

      lightboxModal: q('lightbox-modal'),
      lightboxCloseBtn: q('lightbox-close-btn'),
      lightboxImg: q('lightbox-img'),
      lightboxCaption: q('lightbox-caption'),
      lightboxOpenLink: q('lightbox-open-link'),

      colorPickerModal: q('color-picker-modal'),
      colorPickerPreview: q('color-picker-preview'),
      colorPickerGrid: q('color-picker-grid'),

      tagPickerModal: q('tag-picker-modal'),
      tagPickerTitle: q('tag-picker-title'),
      tagPickerSearch: q('tag-picker-search'),
      tagPickerCreateBtn: q('tag-picker-create-btn'),
      tagPickerList: q('tag-picker-list'),
      tagPickerApplyBtn: q('tag-picker-apply-btn'),

      batchTodoModal: q('batch-todo-modal'),
      toastContainer: q('toast-container'),
    };
  }

  /* ==================== Theme ==================== */

  _initTheme() {
    let saved = null;
    try {
      saved = localStorage.getItem(THEME_STORAGE_KEY);
    } catch {
      saved = null;
    }
    const prefersDark =
      typeof window.matchMedia === 'function' &&
      window.matchMedia('(prefers-color-scheme: dark)').matches;
    const isDark = saved ? saved === 'dark' : prefersDark;
    this._applyTheme(isDark, false);

    if (typeof window.matchMedia === 'function') {
      window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', (e) => {
        try {
          if (!localStorage.getItem(THEME_STORAGE_KEY)) {
            this._applyTheme(e.matches, false);
            this._renderAll();
          }
        } catch {
          // Ignore storage error.
        }
      });
    }
  }

  _applyTheme(isDark, persist = true) {
    this.state.isDark = Boolean(isDark);
    document.documentElement.setAttribute('data-theme', this.state.isDark ? 'dark' : 'light');
    this.dom.themeIconSun.classList.toggle('hidden', !this.state.isDark);
    this.dom.themeIconMoon.classList.toggle('hidden', this.state.isDark);
    if (persist) {
      try {
        localStorage.setItem(THEME_STORAGE_KEY, this.state.isDark ? 'dark' : 'light');
      } catch {
        // Ignore storage error.
      }
    }
  }

  /* ==================== Bootstrap & Auth ==================== */

  async _bootstrap() {
    try {
      const info = await this.adapter.getInfo();
      this.state.serverInfo = info;
      const appLabel = info.appName || 'ThreadLog';
      const version = info.version ? ` v${info.version}` : '';
      this.dom.viewSubtitle.textContent = `${appLabel}${version} · Wi-Fi Companion`;
      this.dom.pinServerMeta.textContent = `Connected to ${appLabel}${version}. Enter the 6-digit Pairing PIN shown on your phone.`;
    } catch {
      this.dom.pinServerMeta.textContent =
        'Enter the 6-digit Pairing PIN shown on your phone in ThreadLog → Wi-Fi Companion.';
    }

    if (this.adapter.isAuthenticated() || this.state.serverInfo?.requiresPin === false) {
      try {
        await this._loadInitialData();
        this._connectSse();
        return;
      } catch (err) {
        if (err?.status !== 401) {
          this.showToast(err?.message || 'Unable to connect to ThreadLog server');
        }
      }
    }

    this._openPinModal();
  }

  _openPinModal(errorMessage = '') {
    this.dom.pinModal.classList.remove('hidden');
    this.dom.pinInput.value = '';
    if (errorMessage) {
      this.dom.pinError.textContent = errorMessage;
      this.dom.pinError.classList.remove('hidden');
    } else {
      this.dom.pinError.classList.add('hidden');
    }
    setTimeout(() => this.dom.pinInput.focus(), 50);
  }

  _closePinModal() {
    this.dom.pinModal.classList.add('hidden');
    this.dom.pinError.classList.add('hidden');
    if (this._pinCooldownTimer) {
      clearInterval(this._pinCooldownTimer);
      this._pinCooldownTimer = null;
    }
    this.dom.pinSubmitBtn.disabled = false;
  }

  handleUnauthorized() {
    this._stopSse();
    this._setSseStatus('disconnected');
    this.state.entries = [];
    this.state.selectedIds.clear();
    this._renderAll();
    this._openPinModal('Session expired or PIN rotated on your phone. Please enter the new PIN.');
  }

  async _handlePinSubmit(e) {
    e.preventDefault();
    const pin = this.dom.pinInput.value.replace(/\D/g, '');
    if (pin.length !== 6) {
      this.dom.pinError.textContent = 'Please enter all 6 digits of the Pairing PIN.';
      this.dom.pinError.classList.remove('hidden');
      this.dom.pinInput.focus();
      return;
    }

    this.dom.pinSubmitBtn.disabled = true;
    this.dom.pinError.classList.add('hidden');
    try {
      await this.adapter.pair(pin);
      this._closePinModal();
      await this._loadInitialData();
      this._connectSse();
      this.showToast('Connected to ThreadLog');
    } catch (err) {
      this.dom.pinSubmitBtn.disabled = false;
      if (err?.status === 429) {
        const seconds = Math.max(1, Number(err.retryAfterSeconds || 30));
        this._startPinCooldown(seconds, err.message);
      } else {
        this.dom.pinError.textContent = err?.message || 'Invalid Pairing PIN. Please try again.';
        this.dom.pinError.classList.remove('hidden');
        this.dom.pinInput.select();
      }
    }
  }

  _startPinCooldown(seconds, baseMsg) {
    if (this._pinCooldownTimer) clearInterval(this._pinCooldownTimer);
    let remaining = seconds;
    const render = () => {
      this.dom.pinError.textContent = `${baseMsg || 'Too many failed attempts.'} Try again in ${remaining}s.`;
      this.dom.pinError.classList.remove('hidden');
      this.dom.pinSubmitBtn.disabled = true;
    };
    render();
    this._pinCooldownTimer = setInterval(() => {
      remaining -= 1;
      if (remaining <= 0) {
        clearInterval(this._pinCooldownTimer);
        this._pinCooldownTimer = null;
        this.dom.pinSubmitBtn.disabled = false;
        this.dom.pinError.classList.add('hidden');
      } else {
        render();
      }
    }, 1000);
  }

  async _handleDisconnect() {
    this._stopSse();
    await this.adapter.disconnect();
    this.state.entries = [];
    this.state.tags = [];
    this.state.recentTags = [];
    this.state.selectedIds.clear();
    this._setSseStatus('disconnected');
    this._renderAll();
    this._openPinModal('Disconnected. Enter the Pairing PIN to reconnect.');
  }

  /* ==================== SSE Live Sync ==================== */

  _connectSse() {
    this._stopSse();
    this._unsubscribeSse = this.adapter.subscribeChanges(
      () => {
        if (this._sseRefreshTimer) clearTimeout(this._sseRefreshTimer);
        this._sseRefreshTimer = setTimeout(() => {
          this._refreshSilent();
        }, 220);
      },
      (status) => this._setSseStatus(status),
    );
  }

  _stopSse() {
    if (this._sseRefreshTimer) {
      clearTimeout(this._sseRefreshTimer);
      this._sseRefreshTimer = null;
    }
    if (this._unsubscribeSse) {
      this._unsubscribeSse();
      this._unsubscribeSse = null;
    }
  }

  _setSseStatus(status) {
    this.state.sseStatus = status;
    const pill = this.dom.sseStatusPill;
    pill.classList.remove('status-live', 'status-reconnecting', 'status-disconnected');
    if (status === 'live') {
      pill.classList.add('status-live');
      this.dom.sseStatusLabel.textContent = 'Live';
    } else if (status === 'reconnecting') {
      pill.classList.add('status-reconnecting');
      this.dom.sseStatusLabel.textContent = 'Reconnecting';
    } else {
      pill.classList.add('status-disconnected');
      this.dom.sseStatusLabel.textContent = 'Offline';
    }
  }

  /* ==================== Data Fetching ==================== */

  async _loadInitialData() {
    await this._loadTags();
    await this._loadEntries({ reset: true, scrollToBottom: true });
  }

  async _refreshSilent() {
    if (!this.adapter.isAuthenticated() && this.state.serverInfo?.requiresPin !== false) return;
    const el = this.dom.feedScroll;
    const nearBottom = el.scrollHeight - el.scrollTop - el.clientHeight < 110;
    try {
      await this._loadTags();
      await this._loadEntries({
        reset: true,
        limit: Math.max(PAGE_LIMIT, this.state.entries.length),
        scrollToBottom: nearBottom && !this._isPrioritySortActive(),
      });
    } catch {
      // Unauthorized is already handled by LanDataAdapter.
    }
  }

  async _loadTags() {
    const data = await this.adapter.getTags();
    const overview = data?.overview || {};
    this.state.overview = {
      allCount: Number(overview.allCount ?? overview.totalEntryCount ?? 0),
      openTodoCount: Number(overview.openTodoCount ?? 0),
      completedTodoCount: Number(overview.completedTodoCount ?? 0),
      archivedCount: Number(overview.archivedCount ?? 0),
    };
    if (data?.tagSortOrder) {
      this.state.tagSortOrder = data.tagSortOrder;
    }
    this.state.tags = (Array.isArray(data?.tags) ? data.tags : []).map(normalizeTag);
    this.state.recentTags = (Array.isArray(data?.recentTags) ? data.recentTags : []).map(normalizeTag);
    this.state.tagLabels = computeTagDisplayLabels(this.state.tags);

    // If active tag was deleted remotely, fall back to All Notes.
    if (this.state.mode === 'tag' && !this._getTagById(this.state.activeTagId)) {
      this.state.mode = 'all';
      this.state.activeTagId = null;
      this.state.selectedSubTagId = null;
    }

    this._renderSidebar();
    this._renderHeaderTitle();
    this._renderComposerMeta();
  }

  _buildEntriesQuery({ offset = 0, limit = PAGE_LIMIT } = {}) {
    const s = this.state;
    const params = {
      mode: s.mode,
      limit,
      offset,
    };

    if (s.searchQuery.trim()) {
      params.q = s.searchQuery.trim();
    }

    if (s.mode === 'all') {
      if (s.untaggedOnly) params.untaggedOnly = true;
      if (s.hideTodos) params.hideTodos = true;
    } else if (s.mode === 'todos') {
      params.todoMode = s.todoMode;
      if (s.todoPriority) params.priority = s.todoPriority;
      params.sort = s.todoSort;
      if (s.todoTagId) {
        const tag = this._getTagById(s.todoTagId);
        params.tagId = s.todoTagId;
        if (tag) params.tagPath = tag.fullPath;
      }
    } else if (s.mode === 'tag') {
      const effectiveTag = this._getEffectiveActiveTag();
      if (effectiveTag) {
        params.tagId = effectiveTag.id;
        params.tagPath = effectiveTag.fullPath;
      }
      if (s.tagTodoMode) {
        params.todoMode = s.tagTodoMode;
        if (s.tagPriority) params.priority = s.tagPriority;
        params.sort = s.tagSort;
      }
    }

    return params;
  }

  _isPrioritySortActive() {
    return (
      (this.state.mode === 'todos' && this.state.todoSort === 'PRIORITY') ||
      (this.state.mode === 'tag' && Boolean(this.state.tagTodoMode) && this.state.tagSort === 'PRIORITY')
    );
  }

  async _loadEntries({ reset = true, limit = PAGE_LIMIT, scrollToBottom = false } = {}) {
    if (this.state.isLoadingFeed) return;
    this.state.isLoadingFeed = true;
    const offset = reset ? 0 : this.state.entries.length;
    const prevScrollHeight = this.dom.feedScroll.scrollHeight;
    const prevScrollTop = this.dom.feedScroll.scrollTop;

    try {
      const data = await this.adapter.getEntries(this._buildEntriesQuery({ offset, limit }));
      const incoming = (Array.isArray(data?.entries) ? data.entries : []).map(normalizeEntry);

      if (reset) {
        this.state.entries = incoming;
      } else {
        const seen = new Set(this.state.entries.map((e) => e.id));
        const merged = [...this.state.entries];
        for (const item of incoming) {
          if (!seen.has(item.id)) {
            merged.push(item);
            seen.add(item.id);
          }
        }
        this.state.entries = merged;
      }

      this.state.hasMore = Boolean(data?.hasMore);
      if (data?.todoCounts) {
        this.state.todoCounts = {
          openCount: Number(data.todoCounts.openCount ?? 0),
          completedCount: Number(data.todoCounts.completedCount ?? 0),
        };
      }

      this._renderFilterStrip();
      this._renderFeed();

      if (scrollToBottom) {
        requestAnimationFrame(() => {
          if (this._isPrioritySortActive()) {
            this.dom.feedScroll.scrollTop = 0;
          } else {
            this.dom.feedScroll.scrollTop = this.dom.feedScroll.scrollHeight;
          }
        });
      } else if (!reset) {
        requestAnimationFrame(() => {
          const delta = this.dom.feedScroll.scrollHeight - prevScrollHeight;
          this.dom.feedScroll.scrollTop = prevScrollTop + Math.max(0, delta);
        });
      }
    } finally {
      this.state.isLoadingFeed = false;
    }
  }

  /* ==================== Navigation & Context Defaults ==================== */

  _getTagById(id) {
    return this.state.tags.find((t) => t.id === id) || null;
  }

  _getEffectiveActiveTag() {
    if (this.state.mode !== 'tag') return null;
    return this._getTagById(this.state.selectedSubTagId) || this._getTagById(this.state.activeTagId);
  }

  _syncComposerDefaultsToActiveView() {
    if (this.state.composerEditEntry) return;
    if (this.state.mode === 'tag') {
      const eff = this._getEffectiveActiveTag();
      this.state.composerTagIds = eff ? [eff.id] : [];
      this.state.composerIsTask = Boolean(this.state.tagTodoMode);
    } else if (this.state.mode === 'todos') {
      this.state.composerTagIds = this.state.todoTagId ? [this.state.todoTagId] : [];
      this.state.composerIsTask = true;
    } else {
      this.state.composerTagIds = [];
      this.state.composerIsTask = false;
    }
    if (!this.state.composerIsTask) {
      this.state.composerPriority = 'NONE';
    }
    this._renderComposerMeta();
  }

  async navigateToMode(mode) {
    this.state.mode = mode;
    if (mode !== 'tag') {
      this.state.activeTagId = null;
      this.state.selectedSubTagId = null;
    }
    this.clearSelection();
    this._closeMobileSidebar();
    this._syncComposerDefaultsToActiveView();
    this._renderSidebar();
    this._renderHeaderTitle();
    await this._loadEntries({ reset: true, scrollToBottom: true });
  }

  async navigateToTag(tagId) {
    const tag = this._getTagById(tagId);
    if (!tag) return;
    this.state.mode = 'tag';
    this.state.activeTagId = tag.id;
    this.state.selectedSubTagId = null;
    this.state.tagTodoMode = null;
    this.state.tagPriority = null;
    this.state.tagSort = 'NEWEST';
    this.clearSelection();
    this._closeMobileSidebar();
    this._syncComposerDefaultsToActiveView();
    this._renderSidebar();
    this._renderHeaderTitle();
    await this._loadEntries({ reset: true, scrollToBottom: true });
  }

  /* ==================== Rendering ==================== */

  _renderAll() {
    this._renderHeaderTitle();
    this._renderSelectionChrome();
    this._renderSidebar();
    this._renderFilterStrip();
    this._renderFeed();
    this._renderComposerMeta();
  }

  _renderHeaderTitle() {
    const s = this.state;
    if (s.mode === 'all') {
      this.dom.viewTitle.textContent = 'All Notes';
    } else if (s.mode === 'todos') {
      this.dom.viewTitle.textContent = 'TODOs';
    } else if (s.mode === 'archived') {
      this.dom.viewTitle.textContent = 'Archived';
    } else if (s.mode === 'tag') {
      const eff = this._getEffectiveActiveTag();
      this.dom.viewTitle.textContent = eff ? `#${eff.fullPath}` : 'Tag';
    }
  }

  _renderSelectionChrome() {
    const count = this.state.selectedIds.size;
    const active = count > 0;
    this.dom.normalHeader.classList.toggle('hidden', active);
    this.dom.selectionHeader.classList.toggle('hidden', !active);
    this.dom.batchActionBar.classList.toggle('hidden', !active);
    this.dom.composerBar.classList.toggle('hidden', active);
    this.dom.feedList.classList.toggle('selection-active', active);

    if (active) {
      this.dom.selectionCountLabel.textContent = `${count} selected`;
      const selectedEntries = this._getSelectedEntries();
      const allArchived =
        this.state.mode === 'archived' ||
        (selectedEntries.length > 0 && selectedEntries.every((e) => e.isArchived));
      this.dom.batchArchiveLabel.textContent = allArchived ? 'Unarchive' : 'Archive';
    }
  }

  _renderSidebar() {
    const s = this.state;
    this.dom.navCountAll.textContent = String(s.overview.allCount);
    this.dom.navCountTodos.textContent = String(s.overview.openTodoCount);
    this.dom.navCountArchived.textContent = String(s.overview.archivedCount);

    document.querySelectorAll('.nav-item[data-nav]').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.nav === s.mode);
    });

    this.dom.tagSortSelect.value = s.tagSortOrder;

    const query = s.tagSearch.trim().toLowerCase();
    const filtered = s.tags.filter((tag) => {
      if (!query) return true;
      const label = (s.tagLabels.get(tag.id) || tag.leafName).toLowerCase();
      return (
        label.includes(query) ||
        tag.fullPath.toLowerCase().includes(query) ||
        tag.aliases.some((a) => a.toLowerCase().includes(query))
      );
    });
    const sorted = sortTags(filtered, s.tagSortOrder);

    if (sorted.length === 0) {
      this.dom.sidebarTagList.innerHTML = `<div class="sidebar-empty">${
        query ? 'No matching tags' : 'No tags yet'
      }</div>`;
      return;
    }

    this.dom.sidebarTagList.innerHTML = sorted
      .map((tag) => {
        const colors = resolveTagColors(tag.colorToken, tag.rootCategory, s.isDark);
        const label = s.tagLabels.get(tag.id) || tag.leafName;
        const showPathHint = tag.fullPath.toLowerCase() !== label.toLowerCase();
        const isActive = s.mode === 'tag' && s.activeTagId === tag.id;
        return `
          <div class="tag-row ${isActive ? 'active' : ''}" role="listitem" data-tag-id="${escapeHtml(tag.id)}" title="${escapeHtml(tag.fullPath)}">
            <span class="tag-dot" style="background:${colors.swatch}"></span>
            <div class="tag-row-text">
              <span class="tag-row-name">${escapeHtml(label)}</span>
              ${showPathHint ? `<span class="tag-row-path">${escapeHtml(tag.fullPath)}</span>` : ''}
            </div>
            <div class="tag-row-meta">
              <span class="tag-count">${tag.entryCount}</span>
              <span class="tag-row-actions">
                <button class="tag-action-btn" data-tag-color="${escapeHtml(tag.id)}" type="button" title="Change color" aria-label="Change tag color">🎨</button>
                <button class="tag-action-btn danger" data-tag-delete="${escapeHtml(tag.id)}" type="button" title="Delete tag" aria-label="Delete tag">🗑</button>
              </span>
            </div>
          </div>
        `;
      })
      .join('');
  }

  _renderFilterStrip() {
    const s = this.state;
    const strip = this.dom.filterStrip;

    if (s.mode === 'all') {
      strip.innerHTML = `
        <div class="filter-row">
          <button class="filter-pill ${s.untaggedOnly ? 'active' : ''}" data-filter="untaggedOnly" type="button">Untagged only</button>
          <button class="filter-pill ${s.hideTodos ? 'active' : ''}" data-filter="hideTodos" type="button">Hide TODOs</button>
        </div>
      `;
      return;
    }

    if (s.mode === 'archived') {
      strip.innerHTML = `
        <div class="filter-row">
          <span class="filter-info-text">Archived notes are hidden from All Notes and TODOs. Right-click or select notes to unarchive.</span>
        </div>
      `;
      return;
    }

    if (s.mode === 'todos') {
      const openCount = s.todoCounts.openCount || s.overview.openTodoCount;
      const doneCount = s.todoCounts.completedCount || s.overview.completedTodoCount;
      const tagOptions = sortTags(s.tags, 'NAME_ASC')
        .map(
          (t) =>
            `<option value="${escapeHtml(t.id)}" ${s.todoTagId === t.id ? 'selected' : ''}>#${escapeHtml(t.fullPath)}</option>`,
        )
        .join('');

      strip.innerHTML = `
        <div class="filter-row">
          <button class="filter-pill ${s.todoMode === 'OPEN' ? 'active' : ''}" data-todo-mode="OPEN" type="button">Open (${openCount})</button>
          <button class="filter-pill ${s.todoMode === 'DONE' ? 'active' : ''}" data-todo-mode="DONE" type="button">Done (${doneCount})</button>
          <button class="filter-pill ${s.todoMode === 'ALL' ? 'active' : ''}" data-todo-mode="ALL" type="button">All</button>
          <span class="filter-divider"></span>
          ${this._renderPriorityPillsHtml(s.todoPriority, 'todo-priority')}
          <span class="filter-divider"></span>
          <select class="filter-select" id="todos-sort-select" aria-label="Sort TODOs">
            <option value="NEWEST" ${s.todoSort === 'NEWEST' ? 'selected' : ''}>Sort: Newest</option>
            <option value="PRIORITY" ${s.todoSort === 'PRIORITY' ? 'selected' : ''}>Sort: Priority</option>
          </select>
          <select class="filter-select" id="todos-tag-filter" aria-label="Filter TODOs by tag">
            <option value="">All tags</option>
            ${tagOptions}
          </select>
        </div>
      `;
      return;
    }

    if (s.mode === 'tag') {
      const activeTag = this._getTagById(s.activeTagId);
      const childTags = activeTag
        ? sortTags(
            s.tags.filter((t) => t.parentId === activeTag.id),
            'NAME_ASC',
          )
        : [];

      const subTabsHtml =
        childTags.length > 0
          ? `
          <div class="subtag-tabs" role="tablist" aria-label="Sub-tags">
            <button class="subtag-tab ${!s.selectedSubTagId ? 'active' : ''}" data-subtag="" type="button">All</button>
            ${childTags
              .map(
                (c) => `
              <button class="subtag-tab ${s.selectedSubTagId === c.id ? 'active' : ''}" data-subtag="${escapeHtml(c.id)}" type="button">${escapeHtml(c.leafName)} (${c.entryCount})</button>
            `,
              )
              .join('')}
          </div>
        `
          : '';

      const openCount = s.todoCounts.openCount;
      const doneCount = s.todoCounts.completedCount;

      strip.innerHTML = `
        ${subTabsHtml}
        <div class="filter-row">
          <button class="filter-pill ${s.tagTodoMode === null ? 'active' : ''}" data-tag-todo-mode="" type="button">All notes</button>
          <button class="filter-pill ${s.tagTodoMode === 'OPEN' ? 'active' : ''}" data-tag-todo-mode="OPEN" type="button">Open (${openCount})</button>
          <button class="filter-pill ${s.tagTodoMode === 'DONE' ? 'active' : ''}" data-tag-todo-mode="DONE" type="button">Done (${doneCount})</button>
          <button class="filter-pill ${s.tagTodoMode === 'ALL' ? 'active' : ''}" data-tag-todo-mode="ALL" type="button">All TODOs</button>
          ${
            s.tagTodoMode
              ? `
            <span class="filter-divider"></span>
            ${this._renderPriorityPillsHtml(s.tagPriority, 'tag-priority')}
            <span class="filter-divider"></span>
            <select class="filter-select" id="tag-sort-select-feed" aria-label="Sort tag TODOs">
              <option value="NEWEST" ${s.tagSort === 'NEWEST' ? 'selected' : ''}>Sort: Newest</option>
              <option value="PRIORITY" ${s.tagSort === 'PRIORITY' ? 'selected' : ''}>Sort: Priority</option>
            </select>
          `
              : ''
          }
        </div>
      `;
    }
  }

  _renderPriorityPillsHtml(activePriority, attrName) {
    const items = [
      { value: '', label: 'All', dot: null },
      { value: 'HIGH', label: 'High', dot: '#EF6C00' },
      { value: 'MEDIUM', label: 'Med', dot: '#1565C0' },
      { value: 'LOW', label: 'Low', dot: '#4FC3F7' },
      { value: 'NONE', label: 'None', dot: '#94A3B8' },
    ];
    return items
      .map((item) => {
        const isActive = (activePriority || '') === item.value;
        const dot = item.dot ? `<span class="pill-dot" style="background:${item.dot}"></span>` : '';
        return `<button class="filter-pill ${isActive ? 'active' : ''}" data-${attrName}="${item.value}" type="button">${dot}${item.label}</button>`;
      })
      .join('');
  }

  _getDisplayEntries() {
    if (this._isPrioritySortActive()) {
      return [...this.state.entries];
    }
    // Natural chat order: oldest at top, newest at bottom.
    return [...this.state.entries].sort((a, b) => {
      if (a.createdAtMs !== b.createdAtMs) return a.createdAtMs - b.createdAtMs;
      return a.id.localeCompare(b.id);
    });
  }

  _renderFeed() {
    const s = this.state;
    const displayEntries = this._getDisplayEntries();

    this.dom.loadOlderWrap.classList.toggle('hidden', !s.hasMore);

    if (displayEntries.length === 0) {
      this.dom.feedList.innerHTML = '';
      this.dom.feedEmpty.classList.remove('hidden');
      if (s.searchQuery.trim()) {
        this.dom.feedEmptyTitle.textContent = 'No matching notes';
        this.dom.feedEmptySubtitle.textContent = `Nothing matched "${s.searchQuery.trim()}".`;
      } else if (s.mode === 'todos') {
        this.dom.feedEmptyTitle.textContent = 'All caught up';
        this.dom.feedEmptySubtitle.textContent = 'No TODOs match the current filter.';
      } else if (s.mode === 'archived') {
        this.dom.feedEmptyTitle.textContent = 'No archived notes';
        this.dom.feedEmptySubtitle.textContent = 'Notes you archive will appear here.';
      } else {
        this.dom.feedEmptyTitle.textContent = 'No notes yet';
        this.dom.feedEmptySubtitle.textContent = 'Write a note below and press Shift+Enter to send.';
      }
      return;
    }

    this.dom.feedEmpty.classList.add('hidden');
    const showDateDividers = !this._isPrioritySortActive();
    let lastDateKey = '';
    const htmlParts = [];

    for (const entry of displayEntries) {
      if (showDateDividers) {
        const dateKey = entry.localDate || getLocalDateKey(entry.createdAtMs, entry.zoneId);
        if (dateKey && dateKey !== lastDateKey) {
          lastDateKey = dateKey;
          htmlParts.push(
            `<div class="date-divider"><span>${escapeHtml(formatDateHeading(dateKey, entry.createdAtMs, entry.zoneId))}</span></div>`,
          );
        }
      }
      htmlParts.push(this._renderEntryRowHtml(entry));
    }

    this.dom.feedList.innerHTML = htmlParts.join('');
    this._renderSelectionChrome();
  }

  _renderEntryRowHtml(entry) {
    const s = this.state;
    const isSelected = s.selectedIds.has(entry.id);
    const isTask = entry.taskStatus === 'TODO' || entry.taskStatus === 'DONE';
    const isDone = entry.taskStatus === 'DONE';

    let priorityClass = 'no-priority-trim';
    if (entry.taskPriority && entry.taskPriority !== 'NONE') {
      priorityClass = `priority-${entry.taskPriority}`;
    } else if (isTask) {
      priorityClass = 'priority-NONE-task';
    }

    const bubbleClasses = [
      'entry-bubble',
      priorityClass,
      entry.isHighlighted ? 'is-highlighted' : '',
      isDone ? 'is-done' : '',
    ]
      .filter(Boolean)
      .join(' ');

    // Reply quote
    let replyHtml = '';
    if (entry.replyPreview) {
      const snippet = entry.replyPreview.isDeleted
        ? 'Deleted note'
        : entry.replyPreview.snippet || 'Quoted note';
      replyHtml = `
        <div class="reply-quote" data-jump-entry="${escapeHtml(entry.replyPreview.entryId || entry.replyToId || '')}">
          <span class="reply-quote-label">Replying to</span>
          <span class="reply-quote-snippet">${escapeHtml(snippet)}</span>
        </div>
      `;
    }

    // Task header row
    let taskHtml = '';
    if (isTask || entry.isHighlighted) {
      const priorityBadge =
        entry.taskPriority && entry.taskPriority !== 'NONE'
          ? `<span class="priority-badge ${escapeHtml(entry.taskPriority)}">${escapeHtml(entry.taskPriority)}</span>`
          : '';
      taskHtml = `
        <div class="entry-task-row">
          ${
            isTask
              ? `<button class="task-toggle-btn ${isDone ? 'done' : ''}" data-toggle-task="${escapeHtml(entry.id)}" type="button">${isDone ? '☑ Done' : '☐ TODO'}</button>`
              : ''
          }
          ${priorityBadge}
          ${entry.isHighlighted ? '<span class="highlight-star" title="Highlighted">★</span>' : ''}
        </div>
      `;
    }

    // Attachments
    let attachmentsHtml = '';
    if (entry.attachments.length > 0) {
      const singleCls = entry.attachments.length === 1 ? 'single' : '';
      attachmentsHtml = `
        <div class="attachment-grid ${singleCls}">
          ${entry.attachments
            .map((att) => {
              const url = this.adapter.mediaUrl(att.id);
              const dims = att.width && att.height ? `${att.width}×${att.height}` : '';
              return `
                <button class="attachment-thumb-btn" type="button" data-lightbox-url="${escapeHtml(url)}" data-lightbox-caption="${escapeHtml(dims)}">
                  <img src="${escapeHtml(url)}" alt="Image attachment" loading="lazy">
                </button>
              `;
            })
            .join('')}
        </div>
      `;
    }

    // Rich OpenGraph Bookmarks
    let bookmarksHtml = '';
    if (entry.bookmarks.length > 0) {
      bookmarksHtml = `
        <div class="bookmarks-list">
          ${entry.bookmarks.map((b) => this._renderBookmarkCardHtml(entry.id, b)).join('')}
        </div>
      `;
    }

    // Tag chips
    let tagsHtml = '';
    if (entry.tags.length > 0) {
      tagsHtml = `
        <div class="entry-tags-row">
          ${entry.tags
            .map((tag) => {
              const colors = resolveTagColors(tag.colorToken, tag.rootCategory, s.isDark);
              const label = s.tagLabels.get(tag.id) || tag.leafName || tag.fullPath;
              return `
                <button
                  class="tag-chip"
                  type="button"
                  data-open-tag="${escapeHtml(tag.id)}"
                  style="background:${colors.bg};color:${colors.fg};"
                  title="${escapeHtml(tag.fullPath || label)}"
                >#${escapeHtml(label)}</button>
              `;
            })
            .join('')}
        </div>
      `;
    }

    // Reactions
    const reactionsHtml =
      entry.reactions.length > 0
        ? `
        <div class="reactions-row">
          ${entry.reactions
            .map(
              (emoji) =>
                `<button class="reaction-pill" type="button" data-entry-reaction="${escapeHtml(entry.id)}" data-emoji="${escapeHtml(emoji)}">${escapeHtml(emoji)}</button>`,
            )
            .join('')}
        </div>
      `
        : '';

    const timestamp = formatTimestamp(entry.createdAtMs, entry.zoneId, entry.dailyOrdinal);

    return `
      <article class="entry-row ${isSelected ? 'selected' : ''}" data-entry-id="${escapeHtml(entry.id)}">
        <div class="entry-select-gutter">
          <input
            type="checkbox"
            class="entry-checkbox"
            data-select-entry="${escapeHtml(entry.id)}"
            ${isSelected ? 'checked' : ''}
            aria-label="Select note"
          >
        </div>
        <div class="${bubbleClasses}" data-bubble-entry="${escapeHtml(entry.id)}">
          ${replyHtml}
          ${taskHtml}
          ${entry.bodyRaw ? `<div class="entry-body">${renderFormattedBody(entry.bodyRaw)}</div>` : ''}
          ${attachmentsHtml}
          ${bookmarksHtml}
          ${tagsHtml}
          <div class="entry-footer">
            ${reactionsHtml}
            <div class="entry-meta-right">
              <span>${escapeHtml(timestamp)}</span>
              ${entry.isEdited ? '<span>(edited)</span>' : ''}
              <button class="entry-more-btn" type="button" data-open-menu="${escapeHtml(entry.id)}" aria-label="Note actions" title="Note actions">⋯</button>
            </div>
          </div>
        </div>
      </article>
    `;
  }

  _renderBookmarkCardHtml(entryId, b) {
    const href = safeHttpUrl(b.urlRaw);
    const domain = b.domain || b.siteName || 'link';
    const title = b.title || b.urlRaw || domain;
    const isCollapsed = Boolean(b.isCollapsed);

    if (isCollapsed) {
      return `
        <div class="og-card">
          <div class="og-card-collapsed">
            <a class="og-collapsed-link" href="${escapeHtml(href)}" target="_blank" rel="noopener noreferrer">
              <span class="og-domain-pill">🔗 ${escapeHtml(domain)}</span>
              <span class="og-collapsed-title">${escapeHtml(title)}</span>
            </a>
            <button class="og-toggle-btn" type="button" data-bookmark-toggle="${escapeHtml(entryId)}" data-bookmark-id="${escapeHtml(b.id)}" data-bookmark-collapsed="false">Expand</button>
          </div>
        </div>
      `;
    }

    const hasThumb = Boolean(b.hasThumbnail || b.cachedThumbnailPath);
    const thumbSrc = hasThumb ? this.adapter.thumbnailUrl(b.id) : '';
    const isCompact = String(b.twitterCard || '').toLowerCase() === 'summary';
    const siteLabel = b.siteName || b.domain || '';

    const bannerHtml =
      hasThumb && !isCompact
        ? `<img class="og-banner-img" src="${escapeHtml(thumbSrc)}" alt="" loading="lazy" onerror="this.remove()">`
        : '';

    const compactThumbHtml =
      hasThumb && isCompact
        ? `<img class="og-compact-thumb" src="${escapeHtml(thumbSrc)}" alt="" loading="lazy" onerror="this.remove()">`
        : '';

    return `
      <div class="og-card">
        ${bannerHtml}
        <div class="og-card-body">
          <a class="og-card-text" href="${escapeHtml(href)}" target="_blank" rel="noopener noreferrer">
            <div class="og-site-row">
              <span class="og-site-name">${escapeHtml(siteLabel)}</span>
            </div>
            <span class="og-title">${escapeHtml(title)}</span>
            ${b.description ? `<span class="og-desc">${escapeHtml(b.description)}</span>` : ''}
            <span class="og-url">${escapeHtml(b.urlRaw || '')}</span>
          </a>
          ${compactThumbHtml}
          <button class="og-toggle-btn" type="button" data-bookmark-toggle="${escapeHtml(entryId)}" data-bookmark-id="${escapeHtml(b.id)}" data-bookmark-collapsed="true" title="Collapse preview">Hide</button>
        </div>
      </div>
    `;
  }

  _renderComposerMeta() {
    const s = this.state;

    // Reply / Edit banner
    if (s.composerEditEntry) {
      this.dom.composerContextBanner.classList.remove('hidden');
      this.dom.composerContextKind.textContent = 'Editing note';
      this.dom.composerContextText.textContent = s.composerEditEntry.bodyPlain || s.composerEditEntry.bodyRaw;
      this.dom.composerSendLabel.textContent = 'Save';
    } else if (s.composerReplyTo) {
      this.dom.composerContextBanner.classList.remove('hidden');
      this.dom.composerContextKind.textContent = 'Replying to';
      this.dom.composerContextText.textContent = s.composerReplyTo.bodyPlain || s.composerReplyTo.bodyRaw;
      this.dom.composerSendLabel.textContent = 'Send';
    } else {
      this.dom.composerContextBanner.classList.add('hidden');
      this.dom.composerSendLabel.textContent = 'Send';
    }

    // Staged attachments
    if (s.composerStagedAttachments.length > 0) {
      this.dom.composerAttachments.classList.remove('hidden');
      this.dom.composerAttachments.innerHTML = s.composerStagedAttachments
        .map((att, idx) => {
          const url = att.previewUrl || this.adapter.mediaUrl(att.id);
          return `
            <div class="staged-attachment">
              <img src="${escapeHtml(url)}" alt="Staged image">
              <button class="staged-attachment-remove" type="button" data-remove-staged="${idx}" aria-label="Remove attachment">&times;</button>
            </div>
          `;
        })
        .join('');
    } else {
      this.dom.composerAttachments.classList.add('hidden');
      this.dom.composerAttachments.innerHTML = '';
    }

    // Backdate row
    this.dom.composerBackdateRow.classList.toggle('hidden', !s.composerBackdateOpen);
    this.dom.composerBackdateBtn.classList.toggle('active', s.composerBackdateOpen);
    this.dom.composerBackdateBtn.setAttribute('aria-pressed', String(s.composerBackdateOpen));

    // Tag chips
    this.dom.composerTags.innerHTML = s.composerTagIds
      .map((id) => this._getTagById(id))
      .filter(Boolean)
      .map((tag) => {
        const colors = resolveTagColors(tag.colorToken, tag.rootCategory, s.isDark);
        const label = s.tagLabels.get(tag.id) || tag.leafName;
        return `
          <span class="tag-chip" style="background:${colors.bg};color:${colors.fg};">
            #${escapeHtml(label)}
            <button class="tag-chip-remove" type="button" data-remove-composer-tag="${escapeHtml(tag.id)}" aria-label="Remove tag">&times;</button>
          </span>
        `;
      })
      .join('');

    // TODO / Priority / Highlight toggles
    this.dom.composerTodoBtn.classList.toggle('active', s.composerIsTask);
    this.dom.composerTodoBtn.setAttribute('aria-pressed', String(s.composerIsTask));
    this.dom.composerPrioritySelect.classList.toggle('hidden', !s.composerIsTask);
    this.dom.composerPrioritySelect.value = s.composerPriority;

    this.dom.composerHighlightBtn.classList.toggle('active', s.composerHighlighted);
    this.dom.composerHighlightBtn.setAttribute('aria-pressed', String(s.composerHighlighted));
  }

  /* ==================== Context Menu ==================== */

  _openContextMenu(entryId, clientX, clientY) {
    const entry = this.state.entries.find((e) => e.id === entryId);
    if (!entry) return;
    this.state.contextMenuEntryId = entryId;

    const attachedTagIds = new Set(entry.tags.map((t) => t.id));
    const recent = (this.state.recentTags.length > 0 ? this.state.recentTags : this.state.tags).slice(0, 6);

    const recentTagsHtml =
      recent.length > 0
        ? `
        <div class="ctx-strip-label">Recent tags</div>
        <div class="ctx-recent-tags">
          ${recent
            .map((t) => {
              const attached = attachedTagIds.has(t.id);
              const colors = resolveTagColors(t.colorToken, t.rootCategory, this.state.isDark);
              const label = this.state.tagLabels.get(t.id) || t.leafName;
              return `
                <button
                  class="ctx-tag-pill"
                  type="button"
                  data-ctx-toggle-tag="${escapeHtml(t.id)}"
                  data-ctx-attached="${attached}"
                  style="background:${colors.bg};color:${colors.fg};border-color:${attached ? colors.fg : 'transparent'};"
                >${attached ? '✓ ' : ''}${escapeHtml(label)}</button>
              `;
            })
            .join('')}
        </div>
        <div class="ctx-divider"></div>
      `
        : '';

    const isTask = entry.taskStatus === 'TODO' || entry.taskStatus === 'DONE';
    const isDone = entry.taskStatus === 'DONE';
    const todoLabel = !isTask ? '☐ Mark as TODO' : isDone ? '☐ Reopen TODO' : '☑ Mark Done';

    const menu = this.dom.contextMenu;
    menu.innerHTML = `
      <div class="ctx-reactions">
        ${QUICK_REACTIONS.map(
          (emoji) =>
            `<button class="ctx-emoji-btn" type="button" data-ctx-react="${escapeHtml(emoji)}">${emoji}</button>`,
        ).join('')}
      </div>
      <div class="ctx-divider"></div>
      ${recentTagsHtml}
      <div class="ctx-strip-label">Priority</div>
      <div class="ctx-priority-strip">
        ${['HIGH', 'MEDIUM', 'LOW', 'NONE']
          .map((p) => {
            const label = p === 'MEDIUM' ? 'Med' : p[0] + p.slice(1).toLowerCase();
            return `<button class="ctx-priority-btn ${entry.taskPriority === p ? 'active' : ''}" type="button" data-ctx-priority="${p}">${label}</button>`;
          })
          .join('')}
      </div>
      <div class="ctx-divider"></div>
      <button class="ctx-item" type="button" data-ctx-action="reply"><span>Reply</span></button>
      <button class="ctx-item" type="button" data-ctx-action="edit"><span>Edit</span></button>
      <button class="ctx-item" type="button" data-ctx-action="toggleTodo"><span>${todoLabel}</span></button>
      <button class="ctx-item" type="button" data-ctx-action="highlight"><span>${entry.isHighlighted ? '★ Remove highlight' : '☆ Highlight'}</span></button>
      <button class="ctx-item" type="button" data-ctx-action="tags"><span>Tags…</span></button>
      <button class="ctx-item" type="button" data-ctx-action="select"><span>Select</span></button>
      <button class="ctx-item" type="button" data-ctx-action="archive"><span>${entry.isArchived ? 'Unarchive' : 'Archive'}</span></button>
      <div class="ctx-divider"></div>
      <button class="ctx-item danger" type="button" data-ctx-action="delete"><span>Delete</span></button>
    `;

    menu.classList.remove('hidden');
    // Position near cursor, clamped within viewport bounds.
    const rect = menu.getBoundingClientRect();
    const pad = 10;
    const left = Math.min(Math.max(pad, clientX), window.innerWidth - rect.width - pad);
    const top = Math.min(Math.max(pad, clientY), window.innerHeight - rect.height - pad);
    menu.style.left = `${left}px`;
    menu.style.top = `${top}px`;
  }

  _closeContextMenu() {
    this.dom.contextMenu.classList.add('hidden');
    this.state.contextMenuEntryId = null;
  }

  /* ==================== Modals: Color Picker, Tag Picker, Lightbox ==================== */

  _openColorPicker(tagId) {
    const tag = this._getTagById(tagId);
    if (!tag) return;
    this.state.colorPickerTagId = tagId;

    const currentColors = resolveTagColors(tag.colorToken, tag.rootCategory, this.state.isDark);
    const label = this.state.tagLabels.get(tag.id) || tag.leafName;
    this.dom.colorPickerPreview.innerHTML = `
      <span class="tag-chip" style="background:${currentColors.bg};color:${currentColors.fg};font-size:13px;padding:4px 12px;">#${escapeHtml(label)}</span>
    `;

    const normalizedCurrent = (tag.colorToken || 'default').toLowerCase();
    this.dom.colorPickerGrid.innerHTML = TAG_COLOR_PRESETS.map((preset) => {
      const isCurrent =
        preset.token === normalizedCurrent ||
        (preset.token === 'default' && !TAG_COLOR_PRESETS.some((p) => p.token !== 'default' && p.token === normalizedCurrent));
      return `
        <button class="swatch-btn ${isCurrent ? 'active' : ''}" type="button" data-pick-color="${escapeHtml(preset.token)}">
          <span class="swatch-circle" style="background:${preset.swatch}"></span>
          <span>${escapeHtml(preset.label)}</span>
        </button>
      `;
    }).join('');

    this.dom.colorPickerModal.classList.remove('hidden');
  }

  _openTagPicker(mode, entryId = null) {
    this.state.tagPickerMode = mode;
    this.state.tagPickerEntryId = entryId;
    this.state.tagPickerQuery = '';
    this.dom.tagPickerSearch.value = '';

    const initial = new Set();
    if (mode === 'composer') {
      this.dom.tagPickerTitle.textContent = 'Attach Tags to Note';
      this.state.composerTagIds.forEach((id) => initial.add(id));
    } else if (mode === 'entry') {
      this.dom.tagPickerTitle.textContent = 'Edit Note Tags';
      const entry = this.state.entries.find((e) => e.id === entryId);
      entry?.tags.forEach((t) => initial.add(t.id));
    } else if (mode === 'batch') {
      const selected = this._getSelectedEntries();
      this.dom.tagPickerTitle.textContent = `Batch Tags (${selected.length} notes)`;
      // Pre-check tags present on all selected entries.
      if (selected.length > 0) {
        const firstIds = new Set(selected[0].tags.map((t) => t.id));
        for (const id of firstIds) {
          if (selected.every((e) => e.tags.some((t) => t.id === id))) {
            initial.add(id);
          }
        }
      }
    }

    this.state.tagPickerInitialIds = new Set(initial);
    this.state.tagPickerSelectedIds = new Set(initial);
    this._renderTagPickerList();
    this.dom.tagPickerModal.classList.remove('hidden');
    setTimeout(() => this.dom.tagPickerSearch.focus(), 40);
  }

  _renderTagPickerList() {
    const q = this.state.tagPickerQuery.trim();
    const qLower = q.toLowerCase();
    const sorted = sortTags(this.state.tags, this.state.tagSortOrder);
    const filtered = sorted.filter(
      (t) =>
        !qLower ||
        t.fullPath.toLowerCase().includes(qLower) ||
        t.leafName.toLowerCase().includes(qLower),
    );

    const exactExists = this.state.tags.some((t) => t.fullPath.toLowerCase() === qLower);
    this.dom.tagPickerCreateBtn.classList.toggle('hidden', !q || exactExists);
    this.dom.tagPickerCreateBtn.textContent = `+ Create "${q}"`;

    if (filtered.length === 0) {
      this.dom.tagPickerList.innerHTML = `<div class="sidebar-empty">No matching tags</div>`;
      return;
    }

    this.dom.tagPickerList.innerHTML = filtered
      .map((tag) => {
        const checked = this.state.tagPickerSelectedIds.has(tag.id);
        const colors = resolveTagColors(tag.colorToken, tag.rootCategory, this.state.isDark);
        return `
          <label class="tag-picker-row">
            <input type="checkbox" data-picker-tag="${escapeHtml(tag.id)}" ${checked ? 'checked' : ''}>
            <span class="tag-dot" style="background:${colors.swatch}"></span>
            <span>#${escapeHtml(tag.fullPath)}</span>
          </label>
        `;
      })
      .join('');
  }

  async _applyTagPicker() {
    const mode = this.state.tagPickerMode;
    const chosen = this.state.tagPickerSelectedIds;
    const initial = this.state.tagPickerInitialIds;

    if (mode === 'composer') {
      this.state.composerTagIds = [...chosen];
      this._renderComposerMeta();
      this.dom.tagPickerModal.classList.add('hidden');
      return;
    }

    const toAdd = [...chosen].filter((id) => !initial.has(id));
    const toRemove = [...initial].filter((id) => !chosen.has(id));
    this.dom.tagPickerModal.classList.add('hidden');

    if (toAdd.length === 0 && toRemove.length === 0) return;

    try {
      if (mode === 'entry' && this.state.tagPickerEntryId) {
        const id = this.state.tagPickerEntryId;
        for (const tagId of toAdd) await this.adapter.updateEntry(id, { addTagId: tagId });
        for (const tagId of toRemove) await this.adapter.updateEntry(id, { removeTagId: tagId });
      } else if (mode === 'batch') {
        const ids = [...this.state.selectedIds];
        for (const entryId of ids) {
          for (const tagId of toAdd) await this.adapter.updateEntry(entryId, { addTagId: tagId });
          for (const tagId of toRemove) await this.adapter.updateEntry(entryId, { removeTagId: tagId });
        }
        this.clearSelection();
      }
      await this._refreshSilent();
      this.showToast('Tags updated');
    } catch (err) {
      this.showToast(err?.message || 'Failed to update tags');
    }
  }

  _openLightbox(url, caption = '') {
    this.dom.lightboxImg.src = url;
    this.dom.lightboxCaption.textContent = caption;
    this.dom.lightboxOpenLink.href = url;
    this.dom.lightboxModal.classList.remove('hidden');
  }

  /* ==================== Mutations ==================== */

  async _handleSend() {
    const bodyRaw = this.dom.composerTextarea.value.trim();
    const s = this.state;

    if (!bodyRaw && s.composerStagedAttachments.length === 0) return;

    this.dom.composerSendBtn.disabled = true;
    try {
      if (s.composerEditEntry) {
        await this.adapter.updateEntry(s.composerEditEntry.id, { bodyRaw });
        s.composerEditEntry = null;
        this.dom.composerTextarea.value = '';
        this._autoResizeTextarea();
        this._renderComposerMeta();
        await this._refreshSilent();
        this.showToast('Note updated');
      } else {
        let createdAtMs = null;
        if (s.composerBackdateOpen && s.composerBackdateValue) {
          const parsed = Date.parse(s.composerBackdateValue);
          if (Number.isFinite(parsed)) createdAtMs = parsed;
        }
        const zoneId = Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
        const stagedAttachments = s.composerStagedAttachments.map(({ previewUrl, ...rest }) => {
          void previewUrl;
          return rest;
        });

        await this.adapter.createEntry({
          bodyRaw,
          tagIds: [...s.composerTagIds],
          replyToId: s.composerReplyTo?.id ?? null,
          isTask: s.composerIsTask,
          taskPriority: s.composerIsTask ? s.composerPriority : 'NONE',
          isHighlighted: s.composerHighlighted,
          ...(createdAtMs != null ? { createdAtMs } : {}),
          zoneId,
          stagedAttachments,
        });

        // Reset transient composer state, preserving view defaults.
        this.dom.composerTextarea.value = '';
        this._autoResizeTextarea();
        s.composerReplyTo = null;
        s.composerHighlighted = false;
        s.composerStagedAttachments.forEach((a) => {
          if (a.previewUrl) URL.revokeObjectURL(a.previewUrl);
        });
        s.composerStagedAttachments = [];
        s.composerBackdateOpen = false;
        s.composerBackdateValue = '';
        this.dom.composerBackdateInput.value = '';
        this._syncComposerDefaultsToActiveView();

        await this._loadTags();
        await this._loadEntries({ reset: true, scrollToBottom: true });
      }
    } catch (err) {
      this.showToast(err?.message || 'Failed to save note');
    } finally {
      this.dom.composerSendBtn.disabled = false;
      this.dom.composerTextarea.focus();
    }
  }

  async _handleFileUpload(files) {
    if (!files || files.length === 0) return;
    const list = Array.from(files);
    this.dom.composerUploadStatus.textContent = `Uploading ${list.length} image(s)...`;
    try {
      for (const file of list) {
        const res = await this.adapter.uploadMedia(file);
        if (res?.attachment) {
          const previewUrl = URL.createObjectURL(file);
          this.state.composerStagedAttachments.push({ ...res.attachment, previewUrl });
        }
      }
      this._renderComposerMeta();
    } catch (err) {
      this.showToast(err?.message || 'Image upload failed');
    } finally {
      this.dom.composerUploadStatus.textContent = '';
      this.dom.composerFileInput.value = '';
    }
  }

  async _patchEntry(entryId, patch, toastMsg = '') {
    try {
      await this.adapter.updateEntry(entryId, patch);
      await this._refreshSilent();
      if (toastMsg) this.showToast(toastMsg);
    } catch (err) {
      this.showToast(err?.message || 'Action failed');
    }
  }

  async _deleteEntriesWithUndo(ids) {
    if (!ids.length) return;
    try {
      for (const id of ids) {
        await this.adapter.deleteEntry(id);
      }
      this.clearSelection();
      await this._refreshSilent();
      const label = ids.length === 1 ? 'Note deleted' : `${ids.length} notes deleted`;
      this.showToast(label, {
        actionLabel: 'Undo',
        onAction: async () => {
          for (const id of ids) {
            await this.adapter.restoreEntry(id);
          }
          await this._refreshSilent();
          this.showToast(ids.length === 1 ? 'Note restored' : `${ids.length} notes restored`);
        },
      });
    } catch (err) {
      this.showToast(err?.message || 'Failed to delete');
    }
  }

  /* ==================== Selection & Batch Actions ==================== */

  _getSelectedEntries() {
    return this.state.entries.filter((e) => this.state.selectedIds.has(e.id));
  }

  toggleSelectEntry(entryId) {
    if (this.state.selectedIds.has(entryId)) {
      this.state.selectedIds.delete(entryId);
    } else {
      this.state.selectedIds.add(entryId);
    }
    this._renderFeed();
  }

  clearSelection() {
    if (this.state.selectedIds.size === 0) return;
    this.state.selectedIds.clear();
    this._renderFeed();
  }

  async _copySelectedEntries() {
    const selected = this._getSelectedEntries();
    if (selected.length === 0) return;
    const text = formatSelectedEntriesForCopy(selected);
    if (!text) return;

    try {
      if (navigator.clipboard?.writeText) {
        await navigator.clipboard.writeText(text);
      } else {
        const ta = document.createElement('textarea');
        ta.value = text;
        ta.style.position = 'fixed';
        ta.style.opacity = '0';
        document.body.appendChild(ta);
        ta.select();
        document.execCommand('copy');
        ta.remove();
      }
      this.showToast(selected.length === 1 ? 'Copied 1 note' : `Copied ${selected.length} notes`);
    } catch {
      this.showToast('Unable to copy to clipboard');
    }
  }

  async _batchPatch(patch, toastMsg) {
    const ids = [...this.state.selectedIds];
    if (!ids.length) return;
    try {
      for (const id of ids) {
        await this.adapter.updateEntry(id, patch);
      }
      this.clearSelection();
      await this._refreshSilent();
      this.showToast(toastMsg);
    } catch (err) {
      this.showToast(err?.message || 'Batch action failed');
    }
  }

  /* ==================== Toast ==================== */

  showToast(message, { actionLabel = null, onAction = null, durationMs = 5000 } = {}) {
    const el = document.createElement('div');
    el.className = 'toast';
    const span = document.createElement('span');
    span.textContent = message;
    el.appendChild(span);

    if (actionLabel && typeof onAction === 'function') {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'toast-action';
      btn.textContent = actionLabel;
      btn.addEventListener('click', () => {
        el.remove();
        onAction();
      });
      el.appendChild(btn);
    }

    this.dom.toastContainer.appendChild(el);
    setTimeout(() => el.remove(), durationMs);
  }

  /* ==================== Responsive Sidebar ==================== */

  _toggleSidebar() {
    if (window.innerWidth <= 900) {
      const opening = !this.dom.sidebar.classList.contains('mobile-open');
      this.dom.sidebar.classList.toggle('mobile-open', opening);
      this.dom.sidebarBackdrop.classList.toggle('hidden', !opening);
    } else {
      this.dom.sidebar.classList.toggle('collapsed');
    }
  }

  _closeMobileSidebar() {
    this.dom.sidebar.classList.remove('mobile-open');
    this.dom.sidebarBackdrop.classList.add('hidden');
  }

  _autoResizeTextarea() {
    const ta = this.dom.composerTextarea;
    ta.style.height = 'auto';
    ta.style.height = `${Math.min(ta.scrollHeight, 180)}px`;
  }

  /* ==================== Event Listeners ==================== */

  _attachListeners() {
    const d = this.dom;

    // Theme toggle
    d.themeToggleBtn.addEventListener('click', () => {
      this._applyTheme(!this.state.isDark, true);
      this._renderSidebar();
      this._renderFeed();
      this._renderComposerMeta();
    });

    // Sidebar toggle & mobile backdrop
    d.sidebarToggleBtn.addEventListener('click', () => this._toggleSidebar());
    d.sidebarBackdrop.addEventListener('click', () => this._closeMobileSidebar());

    // Disconnect
    d.disconnectBtn.addEventListener('click', () => this._handleDisconnect());

    // PIN modal
    d.pinForm.addEventListener('submit', (e) => this._handlePinSubmit(e));
    d.pinInput.addEventListener('input', () => {
      d.pinInput.value = d.pinInput.value.replace(/\D/g, '').slice(0, 6);
    });

    // Global search (debounced)
    d.globalSearchInput.addEventListener('input', () => {
      const val = d.globalSearchInput.value;
      d.globalSearchClear.classList.toggle('hidden', !val);
      if (this._searchTimer) clearTimeout(this._searchTimer);
      this._searchTimer = setTimeout(() => {
        this.state.searchQuery = val;
        this._loadEntries({ reset: true, scrollToBottom: false });
      }, 240);
    });
    d.globalSearchClear.addEventListener('click', () => {
      d.globalSearchInput.value = '';
      d.globalSearchClear.classList.add('hidden');
      this.state.searchQuery = '';
      this._loadEntries({ reset: true, scrollToBottom: true });
    });

    // Sidebar primary nav
    document.querySelectorAll('.nav-item[data-nav]').forEach((btn) => {
      btn.addEventListener('click', () => this.navigateToMode(btn.dataset.nav));
    });

    // Sidebar New Tag inline creator
    d.toggleNewTagBtn.addEventListener('click', () => {
      d.newTagForm.classList.toggle('hidden');
      if (!d.newTagForm.classList.contains('hidden')) d.newTagInput.focus();
    });
    d.newTagForm.addEventListener('submit', async (e) => {
      e.preventDefault();
      const fullPath = d.newTagInput.value.trim().replace(/^#+/, '');
      if (!fullPath) return;
      try {
        await this.adapter.createTag(fullPath);
        d.newTagInput.value = '';
        d.newTagForm.classList.add('hidden');
        await this._loadTags();
        this.showToast(`Tag #${fullPath} created`);
      } catch (err) {
        this.showToast(err?.message || 'Could not create tag');
      }
    });

    // Sidebar tag search & sort order
    d.tagSearchInput.addEventListener('input', () => {
      this.state.tagSearch = d.tagSearchInput.value;
      this._renderSidebar();
    });
    d.tagSortSelect.addEventListener('change', async () => {
      const order = d.tagSortSelect.value;
      this.state.tagSortOrder = order;
      this._renderSidebar();
      try {
        await this.adapter.updateTagSortOrder(order);
      } catch (err) {
        this.showToast(err?.message || 'Failed to save tag sort order');
      }
    });

    // Sidebar tag clicks, color picker, delete, right-click
    d.sidebarTagList.addEventListener('click', async (e) => {
      const colorBtn = e.target.closest('[data-tag-color]');
      if (colorBtn) {
        e.stopPropagation();
        this._openColorPicker(colorBtn.dataset.tagColor);
        return;
      }
      const delBtn = e.target.closest('[data-tag-delete]');
      if (delBtn) {
        e.stopPropagation();
        const tagId = delBtn.dataset.tagDelete;
        const tag = this._getTagById(tagId);
        if (!tag) return;
        if (window.confirm(`Delete tag "#${tag.fullPath}"? Notes will remain untouched.`)) {
          try {
            await this.adapter.deleteTag(tagId);
            await this._loadTags();
            await this._loadEntries({ reset: true });
            this.showToast(`Deleted #${tag.fullPath}`);
          } catch (err) {
            this.showToast(err?.message || 'Failed to delete tag');
          }
        }
        return;
      }
      const row = e.target.closest('[data-tag-id]');
      if (row) {
        this.navigateToTag(row.dataset.tagId);
      }
    });
    d.sidebarTagList.addEventListener('contextmenu', (e) => {
      const row = e.target.closest('[data-tag-id]');
      if (!row) return;
      e.preventDefault();
      this._openColorPicker(row.dataset.tagId);
    });

    // Filter strip delegated clicks & selects
    d.filterStrip.addEventListener('click', (e) => {
      const btn = e.target.closest('button');
      if (!btn) return;

      if (btn.dataset.filter === 'untaggedOnly') {
        this.state.untaggedOnly = !this.state.untaggedOnly;
        this._loadEntries({ reset: true, scrollToBottom: true });
      } else if (btn.dataset.filter === 'hideTodos') {
        this.state.hideTodos = !this.state.hideTodos;
        this._loadEntries({ reset: true, scrollToBottom: true });
      } else if (btn.dataset.todoMode) {
        this.state.todoMode = btn.dataset.todoMode;
        this._loadEntries({ reset: true, scrollToBottom: true });
      } else if ('todoPriority' in btn.dataset) {
        this.state.todoPriority = btn.dataset.todoPriority || null;
        this._loadEntries({ reset: true, scrollToBottom: true });
      } else if ('subtag' in btn.dataset) {
        this.state.selectedSubTagId = btn.dataset.subtag || null;
        this._syncComposerDefaultsToActiveView();
        this._renderHeaderTitle();
        this._loadEntries({ reset: true, scrollToBottom: true });
      } else if ('tagTodoMode' in btn.dataset) {
        this.state.tagTodoMode = btn.dataset.tagTodoMode || null;
        this._syncComposerDefaultsToActiveView();
        this._loadEntries({ reset: true, scrollToBottom: true });
      } else if ('tagPriority' in btn.dataset) {
        this.state.tagPriority = btn.dataset.tagPriority || null;
        this._loadEntries({ reset: true, scrollToBottom: true });
      }
    });

    d.filterStrip.addEventListener('change', (e) => {
      if (e.target.id === 'todos-sort-select') {
        this.state.todoSort = e.target.value;
        this._loadEntries({ reset: true, scrollToBottom: true });
      } else if (e.target.id === 'todos-tag-filter') {
        this.state.todoTagId = e.target.value;
        this._syncComposerDefaultsToActiveView();
        this._loadEntries({ reset: true, scrollToBottom: true });
      } else if (e.target.id === 'tag-sort-select-feed') {
        this.state.tagSort = e.target.value;
        this._loadEntries({ reset: true, scrollToBottom: true });
      }
    });

    // Load older button
    d.loadOlderBtn.addEventListener('click', () => {
      this._loadEntries({ reset: false, scrollToBottom: false });
    });

    // Feed delegated interactions
    d.feedList.addEventListener('click', (e) => {
      // Checkbox toggle
      const checkbox = e.target.closest('[data-select-entry]');
      if (checkbox) {
        this.toggleSelectEntry(checkbox.dataset.selectEntry);
        return;
      }

      // If in selection mode and clicking bubble (not a link), toggle selection
      if (this.state.selectedIds.size > 0 && !e.target.closest('a')) {
        const row = e.target.closest('[data-entry-id]');
        if (row) {
          this.toggleSelectEntry(row.dataset.entryId);
          return;
        }
      }

      // Lightbox
      const imgBtn = e.target.closest('[data-lightbox-url]');
      if (imgBtn) {
        this._openLightbox(imgBtn.dataset.lightboxUrl, imgBtn.dataset.lightboxCaption || '');
        return;
      }

      // OpenGraph collapse/expand
      const bmToggle = e.target.closest('[data-bookmark-toggle]');
      if (bmToggle) {
        const entryId = bmToggle.dataset.bookmarkToggle;
        const bookmarkId = bmToggle.dataset.bookmarkId;
        const collapsed = bmToggle.dataset.bookmarkCollapsed === 'true';
        this._patchEntry(entryId, { bookmarkId, bookmarkCollapsed: collapsed });
        return;
      }

      // Toggle TODO done inline
      const taskBtn = e.target.closest('[data-toggle-task]');
      if (taskBtn) {
        const entryId = taskBtn.dataset.toggleTask;
        const entry = this.state.entries.find((item) => item.id === entryId);
        if (entry) {
          const next = entry.taskStatus === 'DONE' ? 'TODO' : 'DONE';
          this._patchEntry(entryId, { taskStatus: next });
        }
        return;
      }

      // Tag chip -> jump to tag view
      const tagChip = e.target.closest('[data-open-tag]');
      if (tagChip) {
        this.navigateToTag(tagChip.dataset.openTag);
        return;
      }

      // Reaction pill toggle
      const reactBtn = e.target.closest('[data-entry-reaction]');
      if (reactBtn) {
        this._patchEntry(reactBtn.dataset.entryReaction, { toggleReaction: reactBtn.dataset.emoji });
        return;
      }

      // Jump to quoted reply
      const replyQuote = e.target.closest('[data-jump-entry]');
      if (replyQuote && replyQuote.dataset.jumpEntry) {
        const target = d.feedList.querySelector(
          `[data-entry-id="${CSS.escape(replyQuote.dataset.jumpEntry)}"]`,
        );
        if (target) {
          target.scrollIntoView({ behavior: 'smooth', block: 'center' });
          target.classList.add('flash-target');
          setTimeout(() => target.classList.remove('flash-target'), 1400);
        }
        return;
      }

      // More actions button -> context menu
      const moreBtn = e.target.closest('[data-open-menu]');
      if (moreBtn) {
        e.stopPropagation();
        const rect = moreBtn.getBoundingClientRect();
        this._openContextMenu(moreBtn.dataset.openMenu, rect.left - 220, rect.bottom + 6);
      }
    });

    // Right-click on message bubble opens context menu near cursor
    d.feedList.addEventListener('contextmenu', (e) => {
      const bubble = e.target.closest('[data-bubble-entry]');
      if (!bubble) return;
      e.preventDefault();
      this._openContextMenu(bubble.dataset.bubbleEntry, e.clientX, e.clientY);
    });

    // Context Menu clicks
    d.contextMenu.addEventListener('click', async (e) => {
      const entryId = this.state.contextMenuEntryId;
      const entry = this.state.entries.find((item) => item.id === entryId);
      if (!entry) {
        this._closeContextMenu();
        return;
      }

      const reactBtn = e.target.closest('[data-ctx-react]');
      if (reactBtn) {
        this._closeContextMenu();
        await this._patchEntry(entryId, { toggleReaction: reactBtn.dataset.ctxReact });
        return;
      }

      const tagBtn = e.target.closest('[data-ctx-toggle-tag]');
      if (tagBtn) {
        const tagId = tagBtn.dataset.ctxToggleTag;
        const attached = tagBtn.dataset.ctxAttached === 'true';
        this._closeContextMenu();
        await this._patchEntry(entryId, attached ? { removeTagId: tagId } : { addTagId: tagId });
        return;
      }

      const prioBtn = e.target.closest('[data-ctx-priority]');
      if (prioBtn) {
        const taskPriority = prioBtn.dataset.ctxPriority;
        this._closeContextMenu();
        await this._patchEntry(entryId, { taskPriority });
        return;
      }

      const actionBtn = e.target.closest('[data-ctx-action]');
      if (!actionBtn) return;
      const action = actionBtn.dataset.ctxAction;
      this._closeContextMenu();

      if (action === 'reply') {
        this.state.composerEditEntry = null;
        this.state.composerReplyTo = entry;
        this._renderComposerMeta();
        d.composerTextarea.focus();
      } else if (action === 'edit') {
        this.state.composerReplyTo = null;
        this.state.composerEditEntry = entry;
        d.composerTextarea.value = entry.bodyRaw;
        this._autoResizeTextarea();
        this._renderComposerMeta();
        d.composerTextarea.focus();
      } else if (action === 'toggleTodo') {
        const nextStatus =
          entry.taskStatus === 'NONE' ? 'TODO' : entry.taskStatus === 'TODO' ? 'DONE' : 'TODO';
        await this._patchEntry(entryId, { taskStatus: nextStatus });
      } else if (action === 'highlight') {
        await this._patchEntry(entryId, { isHighlighted: !entry.isHighlighted });
      } else if (action === 'tags') {
        this._openTagPicker('entry', entryId);
      } else if (action === 'select') {
        this.toggleSelectEntry(entryId);
      } else if (action === 'archive') {
        await this._patchEntry(
          entryId,
          { archived: !entry.isArchived },
          entry.isArchived ? 'Note unarchived' : 'Note archived',
        );
      } else if (action === 'delete') {
        await this._deleteEntriesWithUndo([entryId]);
      }
    });

    // Multi-Select Header & Batch Bar
    d.selectionCloseBtn.addEventListener('click', () => this.clearSelection());
    d.selectionSelectVisibleBtn.addEventListener('click', () => {
      this.state.entries.forEach((e) => this.state.selectedIds.add(e.id));
      this._renderFeed();
    });
    d.selectionCopyTopBtn.addEventListener('click', () => this._copySelectedEntries());
    d.batchCopyBtn.addEventListener('click', () => this._copySelectedEntries());
    d.batchTagsBtn.addEventListener('click', () => this._openTagPicker('batch'));
    d.batchTodoBtn.addEventListener('click', () => d.batchTodoModal.classList.remove('hidden'));
    d.batchHighlightBtn.addEventListener('click', () => {
      const selected = this._getSelectedEntries();
      const allHighlighted = selected.length > 0 && selected.every((e) => e.isHighlighted);
      this._batchPatch(
        { isHighlighted: !allHighlighted },
        allHighlighted ? 'Highlight removed' : 'Highlighted selected notes',
      );
    });
    d.batchArchiveBtn.addEventListener('click', () => {
      const selected = this._getSelectedEntries();
      const allArchived =
        this.state.mode === 'archived' ||
        (selected.length > 0 && selected.every((e) => e.isArchived));
      this._batchPatch(
        { archived: !allArchived },
        allArchived ? 'Unarchived selected notes' : 'Archived selected notes',
      );
    });
    d.batchDeleteBtn.addEventListener('click', () => {
      this._deleteEntriesWithUndo([...this.state.selectedIds]);
    });

    // Batch TODO/Priority modal buttons
    d.batchTodoModal.addEventListener('click', (e) => {
      const statusBtn = e.target.closest('[data-batch-status]');
      if (statusBtn) {
        d.batchTodoModal.classList.add('hidden');
        this._batchPatch({ taskStatus: statusBtn.dataset.batchStatus }, 'Task status updated');
        return;
      }
      const prioBtn = e.target.closest('[data-batch-priority]');
      if (prioBtn) {
        d.batchTodoModal.classList.add('hidden');
        this._batchPatch({ taskPriority: prioBtn.dataset.batchPriority }, 'Priority updated');
      }
    });

    // Composer controls
    d.composerContextCancel.addEventListener('click', () => {
      if (this.state.composerEditEntry) {
        d.composerTextarea.value = '';
        this._autoResizeTextarea();
      }
      this.state.composerEditEntry = null;
      this.state.composerReplyTo = null;
      this._renderComposerMeta();
    });

    d.composerTags.addEventListener('click', (e) => {
      const btn = e.target.closest('[data-remove-composer-tag]');
      if (!btn) return;
      const id = btn.dataset.removeComposerTag;
      this.state.composerTagIds = this.state.composerTagIds.filter((t) => t !== id);
      this._renderComposerMeta();
    });

    d.composerAddTagBtn.addEventListener('click', () => this._openTagPicker('composer'));

    d.composerTodoBtn.addEventListener('click', () => {
      this.state.composerIsTask = !this.state.composerIsTask;
      if (!this.state.composerIsTask) this.state.composerPriority = 'NONE';
      this._renderComposerMeta();
    });
    d.composerPrioritySelect.addEventListener('change', () => {
      this.state.composerPriority = d.composerPrioritySelect.value;
    });
    d.composerHighlightBtn.addEventListener('click', () => {
      this.state.composerHighlighted = !this.state.composerHighlighted;
      this._renderComposerMeta();
    });

    d.composerFileInput.addEventListener('change', () => {
      this._handleFileUpload(d.composerFileInput.files);
    });
    d.composerAttachments.addEventListener('click', (e) => {
      const btn = e.target.closest('[data-remove-staged]');
      if (!btn) return;
      const idx = Number(btn.dataset.removeStaged);
      const removed = this.state.composerStagedAttachments.splice(idx, 1)[0];
      if (removed?.previewUrl) URL.revokeObjectURL(removed.previewUrl);
      this._renderComposerMeta();
    });

    d.composerBackdateBtn.addEventListener('click', () => {
      this.state.composerBackdateOpen = !this.state.composerBackdateOpen;
      this._renderComposerMeta();
    });
    d.composerBackdateInput.addEventListener('input', () => {
      this.state.composerBackdateValue = d.composerBackdateInput.value;
    });
    d.composerBackdateClear.addEventListener('click', () => {
      this.state.composerBackdateValue = '';
      d.composerBackdateInput.value = '';
      this.state.composerBackdateOpen = false;
      this._renderComposerMeta();
    });

    // Shift+Enter sends immediately; Enter inserts newline (matching ThreadLog Android!)
    d.composerTextarea.addEventListener('keydown', (e) => {
      if (e.key === 'Enter' && e.shiftKey) {
        e.preventDefault();
        this._handleSend();
      }
    });
    d.composerTextarea.addEventListener('input', () => this._autoResizeTextarea());
    d.composerTextarea.addEventListener('paste', (e) => {
      const items = e.clipboardData?.items;
      if (!items) return;
      const imageFiles = [];
      for (const item of items) {
        if (item.type?.startsWith('image/')) {
          const f = item.getAsFile();
          if (f) imageFiles.push(f);
        }
      }
      if (imageFiles.length > 0) {
        e.preventDefault();
        this._handleFileUpload(imageFiles);
      }
    });
    d.composerSendBtn.addEventListener('click', () => this._handleSend());

    // Color picker modal
    d.colorPickerGrid.addEventListener('click', async (e) => {
      const btn = e.target.closest('[data-pick-color]');
      if (!btn || !this.state.colorPickerTagId) return;
      const tagId = this.state.colorPickerTagId;
      const colorToken = btn.dataset.pickColor;
      d.colorPickerModal.classList.add('hidden');
      try {
        await this.adapter.updateTagColor(tagId, colorToken);
        await this._refreshSilent();
        this.showToast('Tag color updated');
      } catch (err) {
        this.showToast(err?.message || 'Failed to update color');
      }
    });

    // Tag picker modal
    d.tagPickerSearch.addEventListener('input', () => {
      this.state.tagPickerQuery = d.tagPickerSearch.value;
      this._renderTagPickerList();
    });
    d.tagPickerCreateBtn.addEventListener('click', async () => {
      const path = this.state.tagPickerQuery.trim().replace(/^#+/, '');
      if (!path) return;
      try {
        const res = await this.adapter.createTag(path);
        await this._loadTags();
        if (res?.tag?.id) {
          this.state.tagPickerSelectedIds.add(res.tag.id);
        }
        this.state.tagPickerQuery = '';
        d.tagPickerSearch.value = '';
        this._renderTagPickerList();
      } catch (err) {
        this.showToast(err?.message || 'Failed to create tag');
      }
    });
    d.tagPickerList.addEventListener('change', (e) => {
      const cb = e.target.closest('[data-picker-tag]');
      if (!cb) return;
      const id = cb.dataset.pickerTag;
      if (cb.checked) {
        this.state.tagPickerSelectedIds.add(id);
      } else {
        this.state.tagPickerSelectedIds.delete(id);
      }
    });
    d.tagPickerApplyBtn.addEventListener('click', () => this._applyTagPicker());

    // Lightbox & generic modal close
    d.lightboxCloseBtn.addEventListener('click', () => d.lightboxModal.classList.add('hidden'));
    d.lightboxModal.addEventListener('click', (e) => {
      if (e.target === d.lightboxModal) d.lightboxModal.classList.add('hidden');
    });

    document.querySelectorAll('[data-close-modal]').forEach((btn) => {
      btn.addEventListener('click', () => {
        document.getElementById(btn.dataset.closeModal)?.classList.add('hidden');
      });
    });

    [d.colorPickerModal, d.tagPickerModal, d.batchTodoModal].forEach((modal) => {
      modal.addEventListener('click', (e) => {
        if (e.target === modal) modal.classList.add('hidden');
      });
    });

    // Dismiss context menu & modals on global click / Esc
    document.addEventListener('click', (e) => {
      if (!d.contextMenu.classList.contains('hidden') && !d.contextMenu.contains(e.target)) {
        this._closeContextMenu();
      }
    });
    document.addEventListener('keydown', (e) => {
      if (e.key === 'Escape') {
        this._closeContextMenu();
        d.lightboxModal.classList.add('hidden');
        d.colorPickerModal.classList.add('hidden');
        d.tagPickerModal.classList.add('hidden');
        d.batchTodoModal.classList.add('hidden');
        if (this.state.selectedIds.size > 0) {
          this.clearSelection();
        }
      }
    });
  }
}

// Initialize when DOM is ready.
if (document.readyState === 'loading') {
  document.addEventListener('DOMContentLoaded', () => new ThreadLogCompanionApp());
} else {
  new ThreadLogCompanionApp();
}
