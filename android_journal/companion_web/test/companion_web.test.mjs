// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

import { describe, it, before, after } from 'node:test';
import assert from 'node:assert/strict';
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
import { LAN_TOKEN_STORAGE_KEY, LanDataAdapter } from '../js/api/lanAdapter.js';
import { AdapterError } from '../js/api/dataAdapter.js';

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
