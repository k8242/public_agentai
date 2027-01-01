// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

import { describe, it, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { readFile, writeFile } from 'node:fs/promises';
import http from 'node:http';

import {
  TAG_COLOR_PRESETS,
  escapeHtml,
  formatSelectedEntriesForCopy,
  formatTimestamp,
  renderFormattedBody,
  resolveTagColors,
  sortTags,
} from '../js/ui/format.js';
import {
  buildMonthGrid,
  densityDots,
  groupByDayNewestFirst,
  shiftMonth,
  weekContaining,
  weekdayHeaders,
} from '../js/ui/calendar.js';
import { LAN_TOKEN_STORAGE_KEY, LanDataAdapter } from '../js/api/lanAdapter.js';
import { AdapterError } from '../js/api/dataAdapter.js';
import {
  applySyncMerge,
  computeCanonicalEntryHash,
  computeRemoteRowContentHash,
  computeSyncDiff,
  computeWorkbookChecksum,
  entriesToTableRows,
  generateUuidV7,
  metaToTableRows,
  sha256Hex,
  tableRowsToWorkbook,
  tagsToTableRows,
} from '../js/api/workbook.js';
import {
  createZipBytes,
  decodeCsvWorkbook,
  decodeXlsxWorkbook,
  decodeZipBackup,
  encodeCsvWorkbook,
  encodeXlsxWorkbook,
  encodeZipBackup,
  validateSafeZipEntryName,
} from '../js/api/offlineCodecs.js';
import { GoogleSheetsDriveAdapter } from '../js/api/sheetsAdapter.js';
import {
  BUILTIN_DIGEST_TEMPLATES,
  computeWeekCalendarMeta,
  deleteCustomDigestTemplate,
  extractSpendingFromEntry,
  formatEmojiTrackerRun,
  loadCustomDigestTemplates,
  populateDigestTemplate,
  saveCustomDigestTemplate,
  shiftDateYmd,
} from '../js/ui/digest.js';

describe('format.js', () => {
  it('escapeHtml strictly escapes all dangerous HTML characters', () => {
    assert.equal(
      escapeHtml(`<script>alert("x" & 'y')</script>`),
      '&lt;script&gt;alert(&quot;x&quot; &amp; &#39;y&#39;)&lt;/script&gt;',
    );
    assert.equal(escapeHtml(null), '');
    assert.equal(escapeHtml(undefined), '');
  });

  it('renderFormattedBody prevents XSS while rendering WhatsApp markdown and links', () => {
    const xssPayload = `<img src=x onerror="alert(1)"> *<script>evil()</script>* javascript:alert(1)`;
    const renderedXss = renderFormattedBody(xssPayload);
    assert.ok(!renderedXss.includes('<img'), 'must not emit raw <img> tag');
    assert.ok(!renderedXss.includes('<script>'), 'must not emit raw <script> tag');
    assert.ok(!renderedXss.includes('href="javascript:'), 'must never linkify javascript: URLs');
    assert.ok(renderedXss.includes('&lt;img src=x onerror=&quot;alert(1)&quot;&gt;'));

    const rich = [
      'Hello *bold* _italic_ ~strike~ and `const x = 1 < 2`!',
      'Visit https://example.com/path_with_underscores?a=1&b=2.',
      '```js',
      'const tag = "<b>hi</b>";',
      '```',
    ].join('\n');

    const html = renderFormattedBody(rich);
    assert.ok(html.includes('<strong>bold</strong>'));
    assert.ok(html.includes('<em>italic</em>'));
    assert.ok(html.includes('<del>strike</del>'));
    assert.ok(html.includes('<code class="inline-code">const x = 1 &lt; 2</code>'));
    assert.ok(
      html.includes(
        '<a href="https://example.com/path_with_underscores?a=1&amp;b=2" target="_blank" rel="noopener noreferrer" class="msg-link">https://example.com/path_with_underscores?a=1&amp;b=2</a>.',
      ),
      `Unexpected URL rendering: ${html}`,
    );
    assert.ok(
      !html.includes('<em>with</em>'),
      'underscores inside URLs must not be italicized',
    );
    assert.ok(
      html.includes('<pre class="code-block"><code>const tag = &quot;&lt;b&gt;hi&lt;/b&gt;&quot;;</code></pre>'),
    );
    assert.ok(html.includes('<br>'));
  });

  it('TAG_COLOR_PRESETS and resolveTagColors cover all 11 presets + category fallbacks in light and dark', () => {
    assert.equal(TAG_COLOR_PRESETS.length, 11);
    const tokens = TAG_COLOR_PRESETS.map((p) => p.token);
    assert.deepEqual(tokens, [
      'default',
      'coral',
      'amber',
      'emerald',
      'teal',
      'sky',
      'indigo',
      'violet',
      'pink',
      'rose',
      'slate',
    ]);

    const coralLight = resolveTagColors('coral', 'OTHER', false);
    assert.equal(coralLight.token, 'coral');
    assert.equal(coralLight.swatch, '#EA580C');
    assert.equal(coralLight.bg, '#FFEDD5');
    assert.equal(coralLight.fg, '#9A3412');

    const coralDark = resolveTagColors('CORAL', 'OTHER', true);
    assert.equal(coralDark.bg, '#7C2D12');
    assert.equal(coralDark.fg, '#FED7AA');

    const peopleFallbackLight = resolveTagColors('default', 'PEOPLE', false);
    const topicsFallbackLight = resolveTagColors('', 'TOPICS', false);
    const projectsFallbackDark = resolveTagColors(null, 'PROJECTS', true);
    const autoFallbackLight = resolveTagColors('default', 'AUTO', false);

    assert.equal(peopleFallbackLight.token, 'default');
    assert.notEqual(peopleFallbackLight.bg, topicsFallbackLight.bg);
    assert.notEqual(projectsFallbackDark.bg, peopleFallbackLight.bg);
    assert.equal(autoFallbackLight.bg, '#FEF3C7');
  });

  it('sortTags matches all 4 Android TagSortOrder modes without mutating input', () => {
    const tags = [
      {
        id: '1',
        leafName: 'zeta',
        fullPath: 'topics/zeta',
        rootCategory: 'TOPICS',
        colorToken: 'violet',
        entryCount: 3,
        latestCreatedAtMs: 1000,
      },
      {
        id: '2',
        leafName: 'alpha',
        fullPath: 'people/alpha',
        rootCategory: 'PEOPLE',
        colorToken: 'default',
        entryCount: 10,
        latestCreatedAtMs: 500,
      },
      {
        id: '3',
        leafName: 'beta',
        fullPath: 'projects/beta',
        rootCategory: 'PROJECTS',
        colorToken: 'coral',
        entryCount: 7,
        latestCreatedAtMs: 3000,
      },
      {
        id: '4',
        leafName: 'gamma',
        fullPath: 'other/gamma',
        rootCategory: 'OTHER',
        colorToken: 'default',
        entryCount: 1,
        latestCreatedAtMs: null,
      },
    ];

    const snapshot = tags.map((t) => t.id);

    assert.deepEqual(
      sortTags(tags, 'RECENT').map((t) => t.id),
      ['3', '1', '2', '4'],
    );
    assert.deepEqual(
      sortTags(tags, 'NAME_ASC').map((t) => t.id),
      ['2', '3', '4', '1'],
    );
    assert.deepEqual(
      sortTags(tags, 'MOST_USED').map((t) => t.id),
      ['2', '3', '1', '4'],
    );
    // COLOR: custom presets first in enum order (coral before violet), then default sorted by rootCategory (PEOPLE before OTHER)
    assert.deepEqual(
      sortTags(tags, 'COLOR').map((t) => t.id),
      ['3', '1', '2', '4'],
    );

    assert.deepEqual(
      tags.map((t) => t.id),
      snapshot,
      'sortTags must not mutate the input array',
    );
  });

  it('formatTimestamp renders time in zoneId with hex ordinal and safe timezone fallback', () => {
    // 2026-11-28T22:14:00Z -> 2:14 PM in America/Los_Angeles (PST = UTC-8)
    const ms = Date.UTC(2026, 10, 28, 22, 14, 0);
    assert.equal(formatTimestamp(ms, 'America/Los_Angeles', 1), '2:14 PM · 0x1');
    assert.equal(formatTimestamp(ms, 'America/Los_Angeles', 16), '2:14 PM · 0x10');
    assert.equal(formatTimestamp(ms, 'Invalid/Timezone', 2), '10:14 PM · 0x2');
  });

  it('formatSelectedEntriesForCopy sorts chronologically and includes TODO/DONE prefixes and #tags', () => {
    const entries = [
      {
        id: 'e-3',
        createdAtMs: 3000,
        bodyRaw: 'Ship Stage 1 companion web UI',
        taskStatus: 'DONE',
        taskPriority: 'MEDIUM',
        tags: [{ id: 't1', fullPath: 'projects/threadlog', leafName: 'threadlog' }],
      },
      {
        id: 'e-1',
        createdAtMs: 1000,
        bodyRaw: 'Fix SSE reconnect',
        taskStatus: 'TODO',
        taskPriority: 'HIGH',
        tags: [{ id: 't2', fullPath: 'topics/network', leafName: 'network' }],
      },
      {
        id: 'e-2',
        createdAtMs: 1000,
        bodyRaw: 'Plain journal note',
        taskStatus: 'NONE',
        taskPriority: 'NONE',
        tags: [],
      },
    ];

    const copied = formatSelectedEntriesForCopy(entries);
    assert.equal(
      copied,
      [
        '[TODO/HIGH] Fix SSE reconnect #topics/network',
        'Plain journal note',
        '[DONE] Ship Stage 1 companion web UI #projects/threadlog',
      ].join('\n\n'),
    );
  });
});

describe('LanDataAdapter HTTP + SSE contract', () => {
  /** @type {http.Server} */
  let server;
  let baseUrl = '';
  /** @type {Array<{ method: string, url: string, headers: http.IncomingHttpHeaders, body: Buffer }>} */
  let received = [];
  let forceUnauthorized = false;

  before(async () => {
    server = http.createServer((req, res) => {
      const chunks = [];
      req.on('data', (c) => chunks.push(c));
      req.on('end', () => {
        const bodyBuf = Buffer.concat(chunks);
        received.push({
          method: req.method,
          url: req.url,
          headers: req.headers,
          body: bodyBuf,
        });

        const parsedUrl = new URL(req.url, 'http://127.0.0.1');
        const pathname = parsedUrl.pathname;

        const sendJson = (status, obj) => {
          res.writeHead(status, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify(obj));
        };

        if (pathname === '/api/info' && req.method === 'GET') {
          return sendJson(200, { appName: 'ThreadLog', version: '1.4.0', requiresPin: true });
        }

        if (pathname === '/api/pair' && req.method === 'POST') {
          const body = JSON.parse(bodyBuf.toString('utf8'));
          if (body.pin === '123456') {
            return sendJson(200, { token: 'tok_secret_256bit' });
          }
          if (body.pin === '999999') {
            res.writeHead(429, {
              'Content-Type': 'application/json',
              'Retry-After': '45',
            });
            return res.end(JSON.stringify({ error: 'Too many attempts', retryAfterSeconds: 45 }));
          }
          return sendJson(401, { error: 'Invalid PIN' });
        }

        // Authenticated routes
        if (forceUnauthorized || req.headers.authorization !== 'Bearer tok_secret_256bit') {
          return sendJson(401, { error: 'Unauthorized' });
        }

        if (pathname === '/api/tags' && req.method === 'GET') {
          return sendJson(200, {
            tagSortOrder: 'RECENT',
            overview: { allCount: 5, openTodoCount: 2, completedTodoCount: 1, archivedCount: 0 },
            tags: [],
            recentTags: [],
          });
        }

        if (pathname === '/api/tags' && req.method === 'POST') {
          const body = JSON.parse(bodyBuf.toString('utf8'));
          return sendJson(201, { tag: { id: 'tag_new', fullPath: body.fullPath, colorToken: 'default' } });
        }

        if (pathname === '/api/tags/tag_new' && req.method === 'PATCH') {
          const body = JSON.parse(bodyBuf.toString('utf8'));
          return sendJson(200, { tag: { id: 'tag_new', colorToken: body.colorToken } });
        }

        if (pathname === '/api/tags/tag_new' && req.method === 'DELETE') {
          res.writeHead(204);
          return res.end();
        }

        if (pathname === '/api/settings' && req.method === 'PATCH') {
          const body = JSON.parse(bodyBuf.toString('utf8'));
          return sendJson(200, { tagSortOrder: body.tagSortOrder });
        }

        if (pathname === '/api/entries' && req.method === 'GET') {
          return sendJson(200, {
            entries: [{ id: 'e1', bodyRaw: 'hello' }],
            hasMore: true,
            todoCounts: { openCount: 2, completedCount: 1 },
          });
        }

        if (pathname === '/api/entries' && req.method === 'POST') {
          const payload = JSON.parse(bodyBuf.toString('utf8'));
          return sendJson(201, { entry: { id: 'e_new', ...payload } });
        }

        if (pathname === '/api/entries/e_new' && req.method === 'PATCH') {
          const patch = JSON.parse(bodyBuf.toString('utf8'));
          return sendJson(200, { entry: { id: 'e_new', ...patch } });
        }

        if (pathname === '/api/entries/e_new' && req.method === 'DELETE') {
          res.writeHead(204);
          return res.end();
        }

        if (pathname === '/api/entries/e_new/restore' && req.method === 'POST') {
          return sendJson(200, { entry: { id: 'e_new', restored: true } });
        }

        if (pathname === '/api/media' && req.method === 'POST') {
          return sendJson(200, {
            attachment: {
              id: 'att_1',
              mimeType: req.headers['content-type'],
              byteSize: bodyBuf.length,
            },
          });
        }

        if (pathname === '/api/disconnect' && req.method === 'POST') {
          return sendJson(200, { ok: true });
        }

        return sendJson(404, { error: 'Not found' });
      });
    });

    await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
    const addr = server.address();
    baseUrl = `http://127.0.0.1:${addr.port}`;
  });

  after(async () => {
    await new Promise((resolve) => server.close(resolve));
  });

  function createMockStorage() {
    const store = new Map();
    return {
      getItem: (k) => (store.has(k) ? store.get(k) : null),
      setItem: (k, v) => store.set(k, String(v)),
      removeItem: (k) => store.delete(k),
      _store: store,
    };
  }

  it('supports getInfo, pair, Bearer propagation, getEntries query encoding, CRUD, uploadMedia, and URL builders', async () => {
    received = [];
    forceUnauthorized = false;
    const storage = createMockStorage();
    const adapter = new LanDataAdapter({ baseUrl, storage });

    // 1. getInfo (public)
    const info = await adapter.getInfo();
    assert.deepEqual(info, { appName: 'ThreadLog', version: '1.4.0', requiresPin: true });
    assert.equal(received.at(-1).headers.authorization, undefined);

    // 2. pair stores token under threadlog_lan_token
    const pairRes = await adapter.pair('123456');
    assert.equal(pairRes.token, 'tok_secret_256bit');
    assert.equal(storage.getItem(LAN_TOKEN_STORAGE_KEY), 'tok_secret_256bit');
    assert.equal(adapter.isAuthenticated(), true);

    // 3. getTags sends Bearer header
    const tagsRes = await adapter.getTags();
    assert.equal(tagsRes.overview.openTodoCount, 2);
    assert.equal(received.at(-1).headers.authorization, 'Bearer tok_secret_256bit');

    // 4. getEntries encodes all query params cleanly
    const entriesRes = await adapter.getEntries({
      mode: 'todos',
      tagId: 'tag-1',
      tagPath: 'projects/app',
      untaggedOnly: false,
      hideTodos: true,
      todoMode: 'OPEN',
      priority: 'HIGH',
      sort: 'PRIORITY',
      q: 'hello world',
      limit: 25,
      offset: 50,
    });
    assert.equal(entriesRes.hasMore, true);
    const lastUrl = new URL(received.at(-1).url, baseUrl);
    assert.equal(lastUrl.pathname, '/api/entries');
    assert.equal(lastUrl.searchParams.get('mode'), 'todos');
    assert.equal(lastUrl.searchParams.get('tagId'), 'tag-1');
    assert.equal(lastUrl.searchParams.get('tagPath'), 'projects/app');
    assert.equal(lastUrl.searchParams.get('hideTodos'), 'true');
    assert.equal(lastUrl.searchParams.get('todoMode'), 'OPEN');
    assert.equal(lastUrl.searchParams.get('priority'), 'HIGH');
    assert.equal(lastUrl.searchParams.get('sort'), 'PRIORITY');
    assert.equal(lastUrl.searchParams.get('q'), 'hello world');
    assert.equal(lastUrl.searchParams.get('limit'), '25');
    assert.equal(lastUrl.searchParams.get('offset'), '50');

    // 5. createEntry / updateEntry / deleteEntry / restoreEntry
    const created = await adapter.createEntry({
      bodyRaw: 'Test note',
      tagIds: ['t1'],
      isTask: true,
      taskPriority: 'HIGH',
    });
    assert.equal(created.entry.id, 'e_new');

    const updated = await adapter.updateEntry('e_new', {
      taskStatus: 'DONE',
      toggleReaction: '🔥',
    });
    assert.equal(updated.entry.taskStatus, 'DONE');
    assert.equal(updated.entry.toggleReaction, '🔥');

    await adapter.deleteEntry('e_new');
    assert.equal(received.at(-1).method, 'DELETE');

    const restored = await adapter.restoreEntry('e_new');
    assert.equal(restored.entry.restored, true);

    // 6. uploadMedia sends raw bytes + Content-Type
    const fakeBytes = new Uint8Array([0x89, 0x50, 0x4e, 0x47]);
    const blob = new Blob([fakeBytes], { type: 'image/png' });
    const uploaded = await adapter.uploadMedia(blob);
    assert.equal(uploaded.attachment.id, 'att_1');
    assert.equal(uploaded.attachment.mimeType, 'image/png');
    assert.equal(uploaded.attachment.byteSize, 4);
    assert.deepEqual(new Uint8Array(received.at(-1).body), fakeBytes);

    // 7. mediaUrl & thumbnailUrl include token
    assert.equal(
      adapter.mediaUrl('att 1'),
      `${baseUrl}/api/media/att%201?token=tok_secret_256bit`,
    );
    assert.equal(
      adapter.thumbnailUrl('bm/1'),
      `${baseUrl}/api/thumbnails/bm%2F1?token=tok_secret_256bit`,
    );

    // 8. disconnect clears token
    await adapter.disconnect();
    assert.equal(adapter.isAuthenticated(), false);
    assert.equal(storage.getItem(LAN_TOKEN_STORAGE_KEY), null);
  });

  it('triggers onUnauthorized callback and clears token on 401', async () => {
    const storage = createMockStorage();
    storage.setItem(LAN_TOKEN_STORAGE_KEY, 'tok_secret_256bit');

    let unauthorizedCalls = 0;
    const adapter = new LanDataAdapter({
      baseUrl,
      storage,
      onUnauthorized: () => {
        unauthorizedCalls += 1;
      },
    });

    forceUnauthorized = true;
    await assert.rejects(
      () => adapter.getTags(),
      (err) => err instanceof AdapterError && err.status === 401 && err.code === 'UNAUTHORIZED',
    );
    forceUnauthorized = false;

    assert.equal(unauthorizedCalls, 1);
    assert.equal(storage.getItem(LAN_TOKEN_STORAGE_KEY), null);
    assert.equal(adapter.isAuthenticated(), false);
  });

  it('subscribeChanges wires EventSource events and reports live/reconnecting/disconnected statuses', () => {
    const storage = createMockStorage();
    storage.setItem(LAN_TOKEN_STORAGE_KEY, 'tok_abc');

    let createdUrl = '';
    const listeners = new Map();
    let closed = false;

    class FakeEventSource {
      constructor(url) {
        createdUrl = url;
        this.readyState = 1;
      }
      addEventListener(type, fn) {
        listeners.set(type, fn);
      }
      removeEventListener(type) {
        listeners.delete(type);
      }
      close() {
        closed = true;
        this.readyState = 2;
      }
    }

    const statuses = [];
    const changes = [];
    const adapter = new LanDataAdapter({
      baseUrl: 'http://phone.local:8765',
      storage,
      EventSourceImpl: FakeEventSource,
    });

    const unsub = adapter.subscribeChanges(
      (payload) => changes.push(payload),
      (status) => statuses.push(status),
    );

    assert.equal(createdUrl, 'http://phone.local:8765/api/events?token=tok_abc');
    listeners.get('connected')?.();
    listeners.get('change')?.({ data: '{"scope":"entries"}' });
    listeners.get('error')?.();
    unsub();

    assert.equal(closed, true);
    assert.deepEqual(changes, [{ scope: 'entries' }]);
    assert.deepEqual(statuses, ['live', 'reconnecting', 'disconnected']);
  });

  it('supports createTag, updateTagColor, deleteTag, updateTagSortOrder, and 429 rate-limit feedback', async () => {
    forceUnauthorized = false;
    const storage = createMockStorage();
    const adapter = new LanDataAdapter({ baseUrl, storage });

    await assert.rejects(
      () => adapter.pair('999999'),
      (err) =>
        err instanceof AdapterError &&
        err.status === 429 &&
        err.code === 'RATE_LIMITED' &&
        err.retryAfterSeconds === 45,
    );

    await adapter.pair('123456');

    const createdTag = await adapter.createTag('projects/companion');
    assert.equal(createdTag.tag.id, 'tag_new');
    assert.equal(createdTag.tag.fullPath, 'projects/companion');

    const colored = await adapter.updateTagColor('tag_new', 'teal');
    assert.equal(colored.tag.colorToken, 'teal');

    const settings = await adapter.updateTagSortOrder('MOST_USED');
    assert.equal(settings.tagSortOrder, 'MOST_USED');

    await adapter.deleteTag('tag_new');
    assert.equal(received.at(-1).method, 'DELETE');
    assert.equal(received.at(-1).url, '/api/tags/tag_new');
  });
});

function createStage3MockStorage() {
  const map = new Map();
  return {
    getItem: (k) => (map.has(k) ? map.get(k) : null),
    setItem: (k, v) => map.set(k, String(v)),
    removeItem: (k) => map.delete(k),
  };
}

describe('Stage 3 workbook.js (Android WorkbookMapper & SyncDiffEngine parity)', () => {
  it('computes canonical entry hash identically to Android WorkbookMapper.kt', async () => {
    const expectedCanonical = [
      'v1',
      'body=Ship Stage 3 web app',
      'reply=parent-1',
      'deleted=false',
      'visible=projects/threadlog,topics/web',
      'hidden=',
      'rejected=',
      'bookmarks=https://example.com|Example',
      'media=abc123',
      'task=TODO',
      'reactions=👍,🔥',
      'priority=HIGH',
      'highlighted=true',
    ].join('\n');

    const expectedSha = await sha256Hex(expectedCanonical);
    const directHash = await computeCanonicalEntryHash({
      bodyRaw: 'Ship Stage 3 web app',
      replyToId: 'parent-1',
      isDeleted: false,
      visibleTagPaths: ['topics/web', 'projects/threadlog'],
      bookmarkSignatures: ['https://example.com|Example'],
      attachmentSha256s: ['abc123'],
      taskStatus: 'TODO',
      reactions: ['👍', '🔥', '👍'],
      taskPriority: 'HIGH',
      isHighlighted: true,
      isArchived: false,
    });
    const rowHash = await computeRemoteRowContentHash({
      entryId: 'e1',
      createdAtIso: '2026-11-28T10:00:00-08:00',
      zoneId: 'America/Los_Angeles',
      bodyRaw: 'Ship Stage 3 web app',
      visibleTags: ['topics/web', 'projects/threadlog'],
      hiddenAutoTags: [],
      rejectedTags: [],
      bookmarksPipe: 'https://example.com|Example',
      mediaDriveIds: ['drv_99:ABC123:image/webp'],
      replyToId: 'parent-1',
      updatedAtIso: null,
      deleted: false,
      taskStatus: 'TODO',
      reactions: ['👍', '🔥'],
      taskPriority: 'HIGH',
      isHighlighted: true,
      archivedAtIso: null,
    });

    assert.equal(directHash, expectedSha);
    assert.equal(rowHash, expectedSha);
  });

  it('round-trips 3-tab tables, generates valid UUIDv7, and runs 3-way conflict detection & merge', async () => {
    const id1 = generateUuidV7(1_764_000_000_000);
    const id2 = generateUuidV7(1_764_000_001_000);
    assert.match(id1, /^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
    assert.ok(id1 < id2, 'UUIDv7 should be chronologically sortable');

    const entry1 = {
      entryId: id1,
      createdAtIso: '2026-11-24T10:00:00-08:00',
      zoneId: 'America/Los_Angeles',
      bodyRaw: 'Initial note',
      visibleTags: ['projects/threadlog'],
      hiddenAutoTags: [],
      rejectedTags: [],
      bookmarksPipe: 'https://example.com|Example',
      mediaDriveIds: [],
      replyToId: null,
      updatedAtIso: null,
      deleted: false,
      taskStatus: 'TODO',
      reactions: ['🔥'],
      taskPriority: 'MEDIUM',
      isHighlighted: false,
      archivedAtIso: null,
    };
    const tag1 = {
      tagId: 'tag-1',
      fullPath: 'projects/threadlog',
      leafName: 'threadlog',
      rootCategory: 'projects',
      colorToken: 'teal',
      aliases: ['tl'],
    };

    const checksum = await computeWorkbookChecksum([entry1], [tag1]);
    const meta = {
      schemaVersion: 1,
      lastExportIso: '2026-11-24T18:00:00Z',
      deviceId: 'web-test',
      entryCount: 1,
      checksum,
    };

    const restored = await tableRowsToWorkbook({
      entryRows: entriesToTableRows([entry1]),
      tagRows: tagsToTableRows([tag1]),
      metaRows: metaToTableRows(meta),
    });
    assert.equal(restored.entries.length, 1);
    assert.equal(restored.entries[0].bodyRaw, 'Initial note');
    assert.equal(restored.tags[0].colorToken, 'teal');
    assert.equal(restored.meta.checksum, checksum);

    // 3-way diff: base hash matches original; both local and remote edited -> CONFLICT
    const baseHash = await computeRemoteRowContentHash(entry1);
    const localEdited = { ...entry1, bodyRaw: 'Edited on Web' };
    const remoteEdited = { ...entry1, bodyRaw: 'Edited on Android' };
    const remoteNew = { ...entry1, entryId: id2, bodyRaw: 'Added on Android' };

    const diff = await computeSyncDiff({
      localEntries: [localEdited],
      localTags: [tag1],
      lastSyncedHashes: { [id1]: baseHash },
      remoteWorkbook: { entries: [remoteEdited, remoteNew], tags: [tag1], meta },
    });

    assert.equal(diff.newItems.length, 1);
    assert.equal(diff.conflicts.length, 1);
    assert.equal(diff.conflicts[0].diffKey, id1);

    const mergedBoth = applySyncMerge({
      localEntries: [localEdited],
      localTags: [tag1],
      diff,
      resolutions: { [id1]: 'KEEP_BOTH' },
    });
    assert.equal(mergedBoth.entries.length, 3);
    assert.ok(mergedBoth.entries.some((e) => e.bodyRaw === 'Edited on Web'));
    assert.ok(mergedBoth.entries.some((e) => e.bodyRaw === 'Edited on Android'));
    assert.ok(mergedBoth.entries.some((e) => e.bodyRaw === 'Added on Android'));
  });
});

describe('Stage 3 offlineCodecs.js (CSV, ZIP JSON+Media, XLSX)', () => {
  it('round-trips CSV with embedded commas, quotes, and newlines', async () => {
    const wb = {
      entries: [
        {
          entryId: 'e-csv-1',
          createdAtIso: '2026-11-25T09:00:00-08:00',
          zoneId: 'America/Los_Angeles',
          bodyRaw: 'Line 1, with "quotes"\nLine 2',
          visibleTags: ['thoughts', 'projects/threadlog'],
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
          isHighlighted: true,
          archivedAtIso: null,
        },
      ],
      tags: [],
      meta: { schemaVersion: 1, lastExportIso: '2026-11-25T17:00:00Z', deviceId: 'dev', entryCount: 1, checksum: 'x' },
    };

    const csv = encodeCsvWorkbook(wb);
    const decoded = await decodeCsvWorkbook(csv);
    assert.equal(decoded.entries.length, 1);
    assert.equal(decoded.entries[0].bodyRaw, 'Line 1, with "quotes"\nLine 2');
    assert.equal(decoded.entries[0].isHighlighted, true);
    assert.ok(decoded.tags.some((t) => t.fullPath === 'projects/threadlog'));
  });

  it('round-trips ZIP (manifest + workbook.json + media) and XLSX (3 sheets), and blocks zip-slip', async () => {
    assert.throws(() => validateSafeZipEntryName('../evil.txt'), /traversal/i);
    assert.throws(() => validateSafeZipEntryName('/etc/passwd'), /Unsafe/i);

    const mediaBytes = new Uint8Array([0xff, 0xd8, 0xff, 0xe0, 1, 2, 3, 4]);
    const mediaSha = await sha256Hex(mediaBytes);
    const wb = {
      entries: [
        {
          entryId: 'e-zip-1',
          createdAtIso: '2026-11-26T12:00:00-08:00',
          zoneId: 'America/Los_Angeles',
          bodyRaw: 'Thanksgiving photo & notes',
          visibleTags: ['family', 'wins'],
          hiddenAutoTags: [],
          rejectedTags: [],
          bookmarksPipe: 'https://example.org|Example Org',
          mediaDriveIds: [`media/${mediaSha}.jpg:${mediaSha}:image/jpeg`],
          replyToId: null,
          updatedAtIso: null,
          deleted: false,
          taskStatus: 'DONE',
          reactions: ['❤️'],
          taskPriority: 'HIGH',
          isHighlighted: false,
          archivedAtIso: null,
        },
      ],
      tags: [
        { tagId: 't-fam', fullPath: 'family', leafName: 'family', rootCategory: 'other', colorToken: 'amber', aliases: [] },
        { tagId: 't-win', fullPath: 'wins', leafName: 'wins', rootCategory: 'other', colorToken: 'emerald', aliases: [] },
      ],
      meta: { schemaVersion: 1, lastExportIso: '2026-11-26T20:00:00Z', deviceId: 'dev', entryCount: 1, checksum: 'abc' },
    };

    const mediaMap = new Map([[mediaSha, { bytes: mediaBytes, mimeType: 'image/jpeg', filename: `media/${mediaSha}.jpg` }]]);
    const zipBytes = await encodeZipBackup(wb, mediaMap);
    const decodedZip = await decodeZipBackup(zipBytes);
    assert.equal(decodedZip.workbook.entries.length, 1);
    assert.equal(decodedZip.workbook.entries[0].bodyRaw, 'Thanksgiving photo & notes');
    assert.equal(decodedZip.mediaBySha256.get(mediaSha)?.bytes.length, mediaBytes.length);

    const xlsxBytes = await encodeXlsxWorkbook(wb);
    const decodedXlsx = await decodeXlsxWorkbook(xlsxBytes);
    assert.equal(decodedXlsx.entries.length, 1);
    assert.equal(decodedXlsx.entries[0].bodyRaw, 'Thanksgiving photo & notes');
    assert.equal(decodedXlsx.entries[0].taskStatus, 'DONE');
    assert.equal(decodedXlsx.tags.length, 2);
    assert.equal(decodedXlsx.tags.find((t) => t.fullPath === 'family')?.colorToken, 'amber');

    // Ensure createZipBytes rejects traversal too
    await assert.rejects(() => createZipBytes([{ name: 'a/../../b', data: 'bad' }]), /traversal/i);
  });
});

describe('Stage 3 GoogleSheetsDriveAdapter (Mock Sheets v4 + Drive v3 + Offline)', () => {
  /** @type {http.Server} */
  let mockGoogle;
  let mockBaseUrl = '';
  let remoteTabs = { Entries: [], TagTree: [], SyncMeta: [] };
  let uploadedDriveFiles = new Map();

  before(async () => {
    mockGoogle = http.createServer((req, res) => {
      const chunks = [];
      req.on('data', (c) => chunks.push(c));
      req.on('end', () => {
        const bodyBuf = Buffer.concat(chunks);
        const url = new URL(req.url, 'http://127.0.0.1');
        const pathname = url.pathname;
        const sendJson = (status, obj) => {
          res.writeHead(status, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify(obj));
        };

        if (req.headers.authorization !== 'Bearer g_tok_stage3') {
          return sendJson(401, { error: { message: 'Unauthorized' } });
        }

        // Drive: list files (auto-discover ThreadLog Backup or ThreadLog_Media)
        if (pathname === '/drive/v3/files' && req.method === 'GET') {
          const q = url.searchParams.get('q') || '';
          if (q.includes('ThreadLog Backup')) {
            return sendJson(200, { files: [{ id: 'sheet_123', name: 'ThreadLog Backup' }] });
          }
          if (q.includes('ThreadLog_Media')) {
            return sendJson(200, { files: [{ id: 'folder_media_1', name: 'ThreadLog_Media' }] });
          }
          return sendJson(200, { files: [] });
        }

        // Drive: file active check or media download
        if (pathname.startsWith('/drive/v3/files/') && req.method === 'GET') {
          const fileId = decodeURIComponent(pathname.slice('/drive/v3/files/'.length));
          if (url.searchParams.get('alt') === 'media') {
            const bytes = uploadedDriveFiles.get(fileId);
            if (!bytes) return sendJson(404, { error: { message: 'Not found' } });
            res.writeHead(200, { 'Content-Type': 'image/jpeg' });
            return res.end(bytes);
          }
          return sendJson(200, { id: fileId, trashed: false });
        }

        // Drive: multipart upload
        if (pathname === '/upload/drive/v3/files' && req.method === 'POST') {
          const fileId = `drv_${uploadedDriveFiles.size + 1}`;
          uploadedDriveFiles.set(fileId, bodyBuf);
          return sendJson(200, { id: fileId });
        }

        // Sheets: batchGet
        if (pathname === '/v4/spreadsheets/sheet_123/values:batchGet' && req.method === 'GET') {
          return sendJson(200, {
            valueRanges: [
              { range: 'Entries!A1:Q100', values: remoteTabs.Entries },
              { range: 'TagTree!A1:F100', values: remoteTabs.TagTree },
              { range: 'SyncMeta!A1:G10', values: remoteTabs.SyncMeta },
            ],
          });
        }

        // Sheets: batchClear
        if (pathname === '/v4/spreadsheets/sheet_123/values:batchClear' && req.method === 'POST') {
          return sendJson(200, { clearedRanges: [] });
        }

        // Sheets: batchUpdate
        if (pathname === '/v4/spreadsheets/sheet_123/values:batchUpdate' && req.method === 'POST') {
          const payload = JSON.parse(bodyBuf.toString('utf8'));
          for (const vr of payload.data || []) {
            const tab = String(vr.range || '').split('!')[0];
            remoteTabs[tab] = vr.values || [];
          }
          return sendJson(200, { totalUpdatedCells: 10 });
        }

        sendJson(404, { error: { message: `Unhandled mock route: ${req.method} ${pathname}` } });
      });
    });

    await new Promise((resolve) => mockGoogle.listen(0, '127.0.0.1', resolve));
    const addr = mockGoogle.address();
    mockBaseUrl = `http://127.0.0.1:${addr.port}`;
  });

  after(async () => {
    await new Promise((resolve) => mockGoogle.close(resolve));
  });

  it('connects to Google Sheets, creates/edits entries with inline tags, syncs, detects conflicts, and resolves them', async () => {
    const initialRow = {
      entryId: 'e-remote-1',
      createdAtIso: '2026-11-24T12:00:00-08:00',
      zoneId: 'America/Los_Angeles',
      bodyRaw: 'Original note from Android',
      visibleTags: ['thoughts'],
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
    };
    const initialTags = [
      { tagId: 't-th', fullPath: 'thoughts', leafName: 'thoughts', rootCategory: 'other', colorToken: 'sky', aliases: [] },
    ];
    const initialChecksum = await computeWorkbookChecksum([initialRow], initialTags);
    remoteTabs = {
      Entries: entriesToTableRows([initialRow]),
      TagTree: tagsToTableRows(initialTags),
      SyncMeta: metaToTableRows({
        schemaVersion: 1,
        lastExportIso: '2026-11-24T20:00:00Z',
        deviceId: 'android-1',
        entryCount: 1,
        checksum: initialChecksum,
      }),
    };

    const conflictsReceived = [];
    const adapter = new GoogleSheetsDriveAdapter({
      sheetsBaseUrl: mockBaseUrl,
      driveBaseUrl: mockBaseUrl,
      storage: createStage3MockStorage(),
      useIndexedDb: false,
      gisTokenRequester: async () => ({ accessToken: 'g_tok_stage3', expiresIn: 3600 }),
      onSyncConflict: (diff) => conflictsReceived.push(diff),
    });

    const conn = await adapter.connectCloud({ clientId: 'test-client.apps.googleusercontent.com' });
    assert.equal(conn.spreadsheetId, 'sheet_123');
    assert.equal(conn.entryCount, 1);

    // Create entry with inline #tag, @person, +project and URL
    const created = await adapter.createEntry({
      bodyRaw: 'Meeting with @alice on +threadlog #wins https://example.com/spec',
      isTask: true,
      taskPriority: 'HIGH',
    });
    assert.equal(created.entry.taskStatus, 'TODO');
    assert.equal(created.entry.taskPriority, 'HIGH');
    const createdTagPaths = created.entry.tags.map((t) => t.fullPath).sort();
    assert.deepEqual(createdTagPaths, ['people/alice', 'projects/threadlog', 'wins']);
    assert.equal(created.entry.bookmarks[0].urlRaw, 'https://example.com/spec');

    // Sync pushes local creation cleanly
    const syncRes = await adapter.syncNow();
    assert.equal(syncRes.status, 'synced');
    assert.equal(remoteTabs.Entries.length, 3); // header + 2 rows

    // Upload media to Drive
    const uploaded = await adapter.uploadMedia(new Uint8Array([1, 2, 3, 4, 5]));
    assert.equal(uploaded.attachment.driveFileId, 'drv_1');

    // Simulate concurrent edit on both Web and Google Sheet -> triggers conflict!
    await adapter.updateEntry('e-remote-1', { bodyRaw: 'Edited on Web' });
    const remoteEditedRow = { ...initialRow, bodyRaw: 'Edited on Android concurrently' };
    const newRemoteChecksum = await computeWorkbookChecksum([remoteEditedRow], initialTags);
    remoteTabs.Entries = entriesToTableRows([remoteEditedRow]);
    remoteTabs.SyncMeta = metaToTableRows({
      schemaVersion: 1,
      lastExportIso: '2026-11-25T00:00:00Z',
      deviceId: 'android-1',
      entryCount: 1,
      checksum: newRemoteChecksum,
    });

    const conflictRes = await adapter.syncNow();
    assert.equal(conflictRes.status, 'conflict');
    assert.equal(conflictsReceived.length, 1);
    assert.equal(conflictsReceived[0].conflicts[0].diffKey, 'e-remote-1');

    // Resolve keeping both and push
    const resolved = await adapter.resolveSyncConflicts({ 'e-remote-1': 'KEEP_BOTH' });
    assert.equal(resolved.status, 'synced');
    const all = await adapter.getAllEntries();
    assert.ok(all.some((e) => e.bodyRaw === 'Edited on Web'));
    assert.ok(all.some((e) => e.bodyRaw === 'Edited on Android concurrently'));

    await adapter.disconnect();
  });

  describe('rows edited by hand in Google Sheets (SyncMeta checksum left unchanged)', () => {
    const BODY = 3;

    async function connectWithOneSyncedNote() {
      remoteTabs = { Entries: [], TagTree: [], SyncMeta: [] };
      const conflicts = [];
      const adapter = new GoogleSheetsDriveAdapter({
        sheetsBaseUrl: mockBaseUrl,
        driveBaseUrl: mockBaseUrl,
        storage: createStage3MockStorage(),
        useIndexedDb: false,
        gisTokenRequester: async () => ({ accessToken: 'g_tok_stage3', expiresIn: 3600 }),
        onSyncConflict: (diff) => conflicts.push(diff),
      });
      await adapter.connectCloud({ clientId: 'test-client.apps.googleusercontent.com' });
      const { entry } = await adapter.createEntry({ bodyRaw: 'Original' });
      await adapter.syncNow();
      return { adapter, entry, conflicts };
    }

    it('pulls the edit in and keeps it when a new local note is pushed', async () => {
      const { adapter } = await connectWithOneSyncedNote();
      remoteTabs.Entries[1][BODY] = 'Edited by hand';
      await adapter.createEntry({ bodyRaw: 'New local note' });

      assert.equal((await adapter.syncNow()).status, 'synced');

      const expected = ['Edited by hand', 'New local note'];
      assert.deepEqual((await adapter.getAllEntries()).map((e) => e.bodyRaw).sort(), expected);
      assert.deepEqual(remoteTabs.Entries.slice(1).map((r) => r[BODY]).sort(), expected);
      await adapter.disconnect();
    });

    it('reports a conflict and leaves the sheet alone when the same note changed locally', async () => {
      const { adapter, entry, conflicts } = await connectWithOneSyncedNote();
      remoteTabs.Entries[1][BODY] = 'Edited by hand';
      await adapter.updateEntry(entry.id, { bodyRaw: 'Edited on web' });

      assert.equal((await adapter.syncNow()).status, 'conflict');

      assert.equal(conflicts.length, 1);
      assert.equal(remoteTabs.Entries[1][BODY], 'Edited by hand');
      await adapter.disconnect();
    });

    it('sees no remote change after its own push, even when a tag name contains a comma', async () => {
      const { adapter } = await connectWithOneSyncedNote();
      adapter._entryRows[0].visibleTags = ['topics/salt, pepper'];
      adapter._hasPendingLocalChanges = true;
      await adapter.syncNow();
      const pushed = structuredClone(remoteTabs);

      assert.equal((await adapter.syncNow()).status, 'synced');

      assert.deepEqual(remoteTabs, pushed);
      await adapter.disconnect();
    });
  });

  it('supports offline sample workspace + full export/import cycle', async () => {
    const adapter = new GoogleSheetsDriveAdapter({
      storage: createStage3MockStorage(),
      useIndexedDb: false,
    });
    const sample = await adapter.loadSampleWorkspace();
    assert.ok(sample.entryCount >= 10);

    const exportedZip = await adapter.exportBackup('zip');
    assert.ok(exportedZip.filename.endsWith('.zip'));

    const freshAdapter = new GoogleSheetsDriveAdapter({
      storage: createStage3MockStorage(),
      useIndexedDb: false,
    });
    const imported = await freshAdapter.importBackupFile({
      name: exportedZip.filename,
      bytes: exportedZip.bytes,
    });
    assert.equal(imported.entryCount, sample.entryCount);
  });
});

describe('Weekly and Calendar views', () => {
  it('labels weeks as the phone does, for both week starts', () => {
    assert.deepEqual(weekContaining('2026-11-29', 'MONDAY'), {
      start: '2026-11-23',
      end: '2026-11-29',
      label: 'Week 48 · Nov 23–29',
    });
    assert.deepEqual(weekContaining('2026-11-29', 'SUNDAY'), {
      start: '2026-11-29',
      end: '2026-12-05',
      label: 'Week 48 · Nov 29–Dec 5',
    });
    assert.equal(weekContaining('2027-01-01').label, 'Week 53 · Dec 28–Jan 3');
    assert.equal(weekContaining('2025-12-31').label, 'Week 1 · Dec 29–Jan 4');
  });

  it('builds month grids aligned to the week start', () => {
    const monday = buildMonthGrid('2026-11', 'MONDAY');
    assert.equal(monday.length, 42);
    assert.equal(monday.indexOf('2026-11-01'), 6);
    assert.equal(monday.filter(Boolean).length, 30);
    const sunday = buildMonthGrid('2026-11', 'SUNDAY');
    assert.equal(sunday.length, 35);
    assert.equal(sunday[0], '2026-11-01');
    assert.equal(buildMonthGrid('2028-02').filter(Boolean).at(-1), '2028-02-29');
    assert.equal(weekdayHeaders('SUNDAY')[0], 'Sun');
    assert.equal(shiftMonth('2026-12', 1), '2027-01');
    assert.equal(shiftMonth('2026-01', -1), '2025-12');
    assert.deepEqual([0, 1, 3, 4].map(densityDots), [0, 1, 2, 3]);
  });

  it('groups entries by day, newest first', () => {
    const groups = groupByDayNewestFirst([
      { id: 'a', localDate: '2026-11-23', createdAtMs: 1 },
      { id: 'b', localDate: '2026-11-24', createdAtMs: 3 },
      { id: 'c', localDate: '2026-11-23', createdAtMs: 2 },
    ]);
    assert.deepEqual(
      groups.map((g) => [g.date, g.entries.map((e) => e.id)]),
      [
        ['2026-11-24', ['b']],
        ['2026-11-23', ['c', 'a']],
      ],
    );
  });

  it('asks the phone for dates and months with an optional tag', async () => {
    const urls = [];
    const adapter = new LanDataAdapter({
      storage: { getItem: () => 'tok', setItem() {}, removeItem() {} },
      fetchImpl: async (url) => {
        urls.push(url);
        return new Response('{"entries":[],"days":[]}', { headers: { 'Content-Type': 'application/json' } });
      },
    });
    await adapter.getEntriesByDate({ from: '2026-11-23', to: '2026-11-29' });
    await adapter.getCalendarMonth({ month: '2026-11', tagPath: 'projects/a b' });
    assert.deepEqual(urls, [
      '/api/entries/by-date?from=2026-11-23&to=2026-11-29',
      '/api/calendar?month=2026-11&tagPath=projects%2Fa+b',
    ]);
  });

  it('answers the same questions from the standalone workspace', async () => {
    const adapter = new GoogleSheetsDriveAdapter();
    await adapter.connectOffline({ resumeSaved: false });
    const { tag } = await adapter.createTag('projects/app');
    const { tag: sibling } = await adapter.createTag('projects/apple');
    const add = (bodyRaw, iso, extra = {}) =>
      adapter.createEntry({ bodyRaw, createdAtMs: Date.parse(iso), zoneId: 'UTC', ...extra });
    await add('before', '2026-11-22T12:00:00Z');
    await add('task', '2026-11-23T12:00:00Z', { tagIds: [tag.id], isTask: true });
    const { entry: archived } = await add('archived', '2026-11-23T13:00:00Z');
    await adapter.updateEntry(archived.id, { archived: true });
    await add('sibling', '2026-11-29T12:00:00Z', { tagIds: [sibling.id] });

    const week = { from: '2026-11-23', to: '2026-11-29' };
    const bodies = async (params) =>
      (await adapter.getEntriesByDate(params)).entries.map((e) => e.bodyRaw).sort();
    assert.deepEqual(await bodies(week), ['sibling', 'task']);
    assert.deepEqual(await bodies({ ...week, tagPath: 'projects/app' }), ['task']);
    assert.deepEqual(await bodies({ ...week, tagPath: 'projects' }), ['sibling', 'task']);

    const { days } = await adapter.getCalendarMonth({ month: '2026-11', tagPath: 'projects/app' });
    assert.deepEqual(days, [
      { localDate: '2026-11-23', entryCount: 1, openTodoCount: 1, completedTodoCount: 0 },
    ]);
  });
});

describe('Stage 3 Weekly Digest Engine (digest.js)', () => {
  it('computes exact Mon start date, week of year, and week of quarter/13 matching screenshot', () => {
    // Reference example from user screenshot: Mon 2026-11-23 -> Week of 2026-11-23 (48: 9/13)
    const metaMon = computeWeekCalendarMeta('2026-11-23');
    assert.equal(metaMon.monDate, '2026-11-23');
    assert.equal(metaMon.sunDate, '2026-11-29');
    assert.equal(metaMon.weekOfYear, 48);
    assert.equal(metaMon.quarter, 4);
    assert.equal(metaMon.weekOfQuarter, 9);
    assert.equal(metaMon.quarterWeeks, 13);
    assert.equal(metaMon.title, 'Week of 2026-11-23 (48: 9/13)');
    assert.equal(metaMon.yearTag, 'z2026');
    assert.equal(metaMon.daysDesc[0].headerLabel, 'Sun 11/29');
    assert.equal(metaMon.daysDesc[3].headerLabel, 'Thur 11/26');
    assert.equal(metaMon.daysDesc[6].headerLabel, 'Mon 11/23');

    // Any date within that same Mon..Sun week resolves to the exact same title
    const metaSun = computeWeekCalendarMeta('2026-11-29');
    assert.equal(metaSun.title, 'Week of 2026-11-23 (48: 9/13)');

    // Quarter boundaries
    const q1w1 = computeWeekCalendarMeta('2026-01-01');
    assert.equal(q1w1.monDate, '2025-12-29');
    assert.equal(q1w1.title, 'Week of 2025-12-29 (1: 1/13)');

    const q1w13 = computeWeekCalendarMeta('2026-03-25');
    assert.equal(q1w13.weekOfYear, 13);
    assert.equal(q1w13.quarter, 1);
    assert.equal(q1w13.weekOfQuarter, 13);
    assert.equal(q1w13.title, 'Week of 2026-03-23 (13: 13/13)');

    const q2w1 = computeWeekCalendarMeta('2026-04-01');
    assert.equal(q2w1.weekOfYear, 14);
    assert.equal(q2w1.quarter, 2);
    assert.equal(q2w1.weekOfQuarter, 1);
    assert.equal(q2w1.title, 'Week of 2026-03-30 (14: 1/13)');

    assert.equal(shiftDateYmd('2026-11-23', 7), '2026-11-30');
    assert.equal(shiftDateYmd('2026-11-23', -7), '2026-11-16');
  });

  it('extracts spending amounts and collapses emoji tracker counts accurately', () => {
    const items = extractSpendingFromEntry({
      id: 's1',
      localDate: '2026-11-29',
      bodyRaw: '$90 city, gas & tolls #spending',
      tags: [{ fullPath: 'spending' }],
    });
    assert.equal(items.length, 1);
    assert.equal(items[0].amount, 90);
    assert.equal(items[0].note, 'city, gas & tolls');

    const amounts = (bodyRaw) => extractSpendingFromEntry({ id: 's2', bodyRaw }).map((i) => i.amount);
    assert.deepEqual(amounts('Paid $1200 rent'), [1200]);
    assert.deepEqual(amounts('$12500.75 car, $1,200.00 rent, $999 bike'), [12500.75, 1200, 999]);

    assert.equal(
      formatEmojiTrackerRun([
        ['☕', 4],
        ['🍷', 1],
        ['🍶', 1],
      ]),
      '☕x4 🍷 🍶',
    );
    assert.equal(
      formatEmojiTrackerRun([
        ['☕', 1],
        ['🍺', 5],
      ]),
      '☕ 🍺x5',
    );
    assert.equal(
      formatEmojiTrackerRun([
        ['☕', 3],
        ['🍷', 2],
      ]),
      '☕☕☕ 🍷🍷',
    );
  });

  it('leaves saved digests out of later digests', () => {
    const lunch = { id: 'a', localDate: '2026-11-24', bodyRaw: '$15 lunch', tags: [] };
    const saved = {
      id: 'b',
      localDate: '2026-11-29',
      bodyRaw: '- tue: $15 lunch',
      tags: [{ fullPath: 'digest/weekly' }],
    };
    const { stats } = populateDigestTemplate('', [lunch, saved], { anchorDate: '2026-11-23' });
    assert.equal(stats.entryCount, 1);
    assert.equal(stats.spendingTotal, 15);
  });

  // The Android weekly summary is checked against the same files by WeeklySummaryParityTest.kt.
  // After an intended change, regenerate them with UPDATE_DIGEST_FIXTURES=1 and update the Kotlin port.
  it('matches the expected output shared with the Android weekly summary', async () => {
    const dir = new URL('./fixtures/weekly_digest/', import.meta.url);
    const rows = JSON.parse(await readFile(new URL('entries.json', dir), 'utf8'));
    const entries = rows.map((row) => ({
      id: row.id,
      createdAtMs: Date.parse(row.at),
      localDate: row.at.slice(0, 10),
      bodyRaw: row.body,
      bodyPlain: row.body,
      tags: (row.tags || []).map((fullPath) => ({ fullPath })),
      bookmarks: (row.bookmarks || []).map((b) => ({ urlRaw: b.url, domain: b.domain, title: b.title })),
      reactions: row.reactions || [],
      replyToId: row.replyToId || null,
      taskStatus: row.taskStatus || 'NONE',
      taskPriority: row.taskPriority || 'NONE',
      isHighlighted: Boolean(row.isHighlighted),
    }));

    for (const monday of ['2025-12-29', '2026-11-23']) {
      for (const template of BUILTIN_DIGEST_TEMPLATES) {
        const file = new URL(`${monday}.${template.id}.txt`, dir);
        const { output } = populateDigestTemplate(template.content, entries, {
          anchorDate: monday,
          format: template.format,
        });
        if (process.env.UPDATE_DIGEST_FIXTURES) await writeFile(file, output);
        assert.equal(output, await readFile(file, 'utf8'), `${monday} ${template.id}`);
      }
    }
  });

  it('populates Markdown, TiddlyWiki, and custom parameterized templates from sample week entries', async () => {
    const adapter = new GoogleSheetsDriveAdapter({
      storage: createStage3MockStorage(),
      useIndexedDb: false,
    });
    await adapter.loadSampleWorkspace();
    const weekEntries = await adapter.getAllEntries({
      startDate: '2026-11-23',
      endDate: '2026-11-29',
    });

    // 1. Built-in Markdown template
    const mdTemplate = BUILTIN_DIGEST_TEMPLATES.find((t) => t.id === 'weekly_journal_md');
    const mdRes = populateDigestTemplate(mdTemplate.content, weekEntries, {
      anchorDate: '2026-11-23',
      format: 'markdown',
    });
    assert.ok(mdRes.output.includes('# 📅 Week of 2026-11-23 (48: 9/13)'));
    assert.ok(mdRes.output.includes('`z2026`'));
    assert.ok(mdRes.output.includes('==$170.00=='), `Expected $170.00 spending total in:\n${mdRes.output}`);
    assert.ok(mdRes.output.includes('- sun: $90 city, gas & tolls'));
    assert.ok(mdRes.output.includes('- tue: $80'));
    assert.ok(mdRes.output.includes('[American Hagwon (book)](https://example.com/american-hagwon)'));
    assert.ok(mdRes.output.includes('**Sun 11/29: (☕x4 🍷 🍶 💡)**'));
    assert.ok(mdRes.output.includes('**Fri 11/27: (☕ 🍺x5)**'));
    // Threaded reply nested underneath parent flight note
    assert.ok(mdRes.output.includes('  - Sutong missed connecting flights'));

    // 2. Built-in TiddlyWiki template
    const twTemplate = BUILTIN_DIGEST_TEMPLATES.find((t) => t.id === 'weekly_journal_tiddlywiki');
    const twRes = populateDigestTemplate(twTemplate.content, weekEntries, {
      anchorDate: '2026-11-23',
      format: 'tiddlywiki',
    });
    assert.ok(twRes.output.includes('title: 📅 Week of 2026-11-23 (48: 9/13)'));
    assert.ok(twRes.output.includes('tags: jrnl keep-note z2026'));
    assert.ok(twRes.output.includes('@@background-color:yellow;$170.00@@'));
    assert.ok(twRes.output.includes('[[American Hagwon (book)|https://example.com/american-hagwon]]'));
    assert.ok(twRes.output.includes("** Sutong missed connecting flights"));

    // 3. Custom template with parameterized tokens ({{tag:...}}, {{day:...}}, {{search:...}})
    const customTemplate = [
      'Title: {{title}}',
      'ThreadLog notes:',
      '{{tag:projects/threadlog}}',
      'Thursday:',
      '{{day:thur}}',
      'Korea mentions:',
      '{{search:Korea}}',
    ].join('\n');

    const customRes = populateDigestTemplate(customTemplate, weekEntries, {
      anchorDate: '2026-11-23',
      format: 'markdown',
    });
    assert.ok(customRes.output.includes('Title: Week of 2026-11-23 (48: 9/13)'));
    assert.ok(customRes.output.includes('Publish Stage 3 Standalone Cloud Web App'));
    assert.ok(customRes.output.includes('Rainy Thanksgiving Day'));
    assert.ok(customRes.output.includes('Return flight from Korea'));

    // 4. Custom template storage helpers
    const mockStore = createStage3MockStorage();
    const saved = saveCustomDigestTemplate(
      { name: 'My Custom Digest', format: 'markdown', content: customTemplate },
      mockStore,
    );
    assert.equal(loadCustomDigestTemplates(mockStore).length, 1);
    deleteCustomDigestTemplate(saved.id, mockStore);
    assert.equal(loadCustomDigestTemplates(mockStore).length, 0);
  });
});

