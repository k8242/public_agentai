// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdtemp, rm, stat, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, beforeEach, describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

import { Client, InMemoryTransport } from '@modelcontextprotocol/client';
import { StdioClientTransport } from '@modelcontextprotocol/client/stdio';

import { GoogleSheetsDriveAdapter } from '../../companion_web/js/api/sheetsAdapter.js';
import { createTokenSource, readClientFile, saveCredentials, signIn } from '../src/googleAuth.js';
import { Journal } from '../src/journal.js';
import { createServer } from '../src/server.js';
import { ACCESS_TOKEN, startFakeGoogle } from './fakeGoogle.js';

const BODY = 3;
const DRIVE_SCOPE = 'https://www.googleapis.com/auth/drive.file';

describe('journal tools', () => {
  let google;
  let phone;
  let client;
  let ids;

  /** Another ThreadLog app syncing with the same sheet. */
  async function connectApp() {
    const stored = new Map();
    const app = new GoogleSheetsDriveAdapter({
      sheetsBaseUrl: google.baseUrl,
      driveBaseUrl: google.baseUrl,
      useIndexedDb: false,
      storage: { getItem: (k) => stored.get(k) ?? null, setItem: (k, v) => stored.set(k, v) },
      gisTokenRequester: async () => ({ accessToken: ACCESS_TOKEN }),
    });
    await app.connectCloud({ clientId: 'test-client' });
    app._scheduleCloudSync = () => {};
    return app;
  }

  async function call(name, args = {}) {
    const result = await client.callTool({ name, arguments: args });
    const text = result.content[0].text;
    return result.isError ? { error: text } : JSON.parse(text);
  }
  const texts = async (args) => (await call('search_notes', args)).notes.map((note) => note.text);

  beforeEach(async () => {
    google = await startFakeGoogle();
    phone = await connectApp();
    const add = async (day, bodyRaw, more = {}) =>
      (await phone.createEntry({ bodyRaw, zoneId: 'UTC', createdAtMs: Date.parse(`2026-12-${day}T12:00:00Z`), ...more })).entry.id;
    ids = {
      tomatoes: await add('01', 'Planted tomatoes #topics/garden/beds'),
      lunch: await add('02', 'Lunch with @lex about the garden'),
      water: await add('03', 'Water the beds +garden', { isTask: true, taskPriority: 'HIGH' }),
      old: await add('04', 'Old idea'),
    };
    ids.reply = await add('05', 'They sprouted', { replyToId: ids.tomatoes });
    await phone.updateEntry(ids.old, { archived: true });
    await phone.syncNow();
    google.writes = [];

    const journal = new Journal({
      getAccessToken: async () => ACCESS_TOKEN,
      sheetsBaseUrl: google.baseUrl,
      driveBaseUrl: google.baseUrl,
    });
    const [clientSide, serverSide] = InMemoryTransport.createLinkedPair();
    client = new Client({ name: 'test', version: '1' });
    await Promise.all([createServer(journal).connect(serverSide), client.connect(clientSide)]);
  });

  const closeAll = async () => {
    await client.close();
    await phone.disconnect();
    await google.close();
  };
  // Every test ends by releasing its own server, client and app.
  const test = (name, body) =>
    it(name, async () => {
      try {
        await body();
      } finally {
        await closeAll();
      }
    });

  test('search matches all words in any order, newest first, without archived notes', async () => {
    assert.deepEqual(await texts({ query: 'GARDEN lunch' }), ['Lunch with @lex about the garden']);
    assert.deepEqual(await texts({ query: 'beds' }), ['Water the beds +garden', 'Planted tomatoes #topics/garden/beds']);
    assert.deepEqual(await texts({ query: 'idea' }), []);
    assert.deepEqual(await texts({ query: 'idea', include_archived: true }), ['Old idea']);
  });

  test('search filters by tag, TODO state, priority and date, and pages through results', async () => {
    assert.deepEqual(await texts({ tag: 'topics/garden' }), ['Planted tomatoes #topics/garden/beds']);
    assert.deepEqual(await texts({ tag: '@Lex' }), ['Lunch with @lex about the garden']);
    assert.deepEqual(await texts({ todo: 'open', priority: 'high' }), ['Water the beds +garden']);
    assert.deepEqual(await texts({ todo: 'done' }), []);
    assert.deepEqual(await texts({ start_date: '2026-12-02', end_date: '2026-12-02' }), ['Lunch with @lex about the garden']);
    const page = await call('search_notes', { limit: 1, offset: 1 });
    assert.equal(page.total, 4);
    assert.deepEqual(page.notes.map((n) => n.id), [ids.water]);
  });

  test('get_note returns the thread around a note, and explains an unknown ID', async () => {
    const thread = await call('get_note', { id: ids.tomatoes });
    assert.deepEqual(thread.replies.map((n) => n.text), ['They sprouted']);
    assert.equal((await call('get_note', { id: ids.reply })).in_reply_to.id, ids.tomatoes);
    assert.match((await call('get_note', { id: 'nope' })).error, /no note with the ID nope/);
  });

  test('list_tags counts notes and open TODOs', async () => {
    const { tags, open_todo_count } = await call('list_tags');
    assert.equal(open_todo_count, 1);
    assert.deepEqual(tags.find((t) => t.path === 'projects/garden'), { path: 'projects/garden', notes: 1, open_todos: 1 });
  });

  test('reading never writes to the sheet', async () => {
    await call('search_notes');
    await call('list_tags');
    await call('get_note', { id: ids.lunch });
    assert.deepEqual(google.writes, []);
  });

  test('an added note reaches another app, alongside that app\'s own unsynced changes', async () => {
    await phone.createEntry({ bodyRaw: 'Written on the phone' });
    await phone.updateEntry(ids.lunch, { bodyRaw: 'Lunch, edited on the phone' });

    const added = await call('add_note', { text: 'Buy seeds #shopping', tags: ['lex'], priority: 'low', reply_to: ids.tomatoes });
    assert.deepEqual(added.saved.tags, ['people/lex', 'shopping']);
    assert.deepEqual(added.new_tags, ['shopping']);
    assert.equal(added.saved.todo, 'open');

    assert.equal((await phone.syncNow()).status, 'synced');
    for (const app of [phone, await connectApp()]) {
      const entries = await app.getAllEntries();
      const seeds = entries.find((e) => e.id === added.saved.id);
      assert.deepEqual([seeds.taskPriority, seeds.replyToId], ['LOW', ids.tomatoes]);
      assert.deepEqual(seeds.tags.map((t) => t.fullPath), ['people/lex', 'shopping']);
      const bodies = entries.map((e) => e.bodyRaw);
      assert.ok(bodies.includes('Written on the phone') && bodies.includes('Lunch, edited on the phone'));
      assert.equal(bodies.length, 6);
      app._clearTimers();
    }
  });

  test('adding only appends rows and changes the checksum older app versions rely on', async () => {
    const before = structuredClone(google.tabs);
    await call('add_note', { text: 'Plain' });
    assert.deepEqual(google.writes, ['/Entries!A1:append', '/SyncMeta!A2']);
    assert.deepEqual(google.tabs.Entries.slice(0, -1), before.Entries);
    assert.notEqual(google.tabs.SyncMeta[1][4], before.SyncMeta[1][4]);
  });

  test('notes added at the same time are all kept', async () => {
    await Promise.all(['one', 'two', 'three'].map((text) => call('add_note', { text, tags: ['new'] })));
    assert.deepEqual((await texts({ tag: 'new' })).sort(), ['one', 'three', 'two']);
    assert.equal((await call('list_tags')).tags.filter((t) => t.path === 'new').length, 1);
  });

  test('a note can be backdated', async () => {
    const { saved } = await call('add_note', { text: 'Yesterday', created_at: '2026-12-20T09:30:00-08:00' });
    assert.equal(saved.created_at, '2026-12-20T17:30:00.000Z');
  });

  test('refuses to add when columns were moved, the reply target is missing or the text is blank', async () => {
    assert.match((await call('add_note', { text: 'x', reply_to: 'nope' })).error, /Nothing was saved/);
    assert.ok((await call('add_note', { text: '  ' })).error);
    google.tabs.Entries.forEach((row) => row.reverse());
    assert.match((await call('add_note', { text: 'x' })).error, /not in ThreadLog's usual order/);
    assert.deepEqual(google.writes, []);
  });

  test('a row typed in by hand is readable, and can be replied to only once it has an ID', async () => {
    const row = Array(17).fill('');
    row[1] = '2026-12-06T12:00:00Z';
    row[BODY] = 'Typed by hand';
    google.tabs.Entries.push(row);
    const { id } = (await call('search_notes', { query: 'typed' })).notes[0];
    assert.equal((await call('get_note', { id })).note.text, 'Typed by hand');
    assert.match((await call('add_note', { text: 'x', reply_to: id })).error, /no ID yet/);
  });

  test('says when a save is unconfirmed, and when only the sync record failed', async () => {
    google.failWith = ({ path }) => path.includes('Entries!A1:append') && 503;
    assert.match((await call('add_note', { text: 'x' })).error, /Search for the note before trying again/);
    google.failWith = ({ path }) => path.includes('SyncMeta!A2') && 503;
    assert.match((await call('add_note', { text: 'y' })).warning, /The note is saved/);
  });

  test('explains a missing spreadsheet instead of creating one', async () => {
    google.files = [];
    assert.match((await call('list_tags')).error, /same Google Cloud project/);
    assert.deepEqual(google.writes, []);
  });
});

describe('Google sign-in', () => {
  let dir;
  before(async () => {
    dir = await mkdtemp(join(tmpdir(), 'threadlog-mcp-'));
  });
  after(() => rm(dir, { recursive: true }));

  const jsonResponse = (status, data) => new Response(JSON.stringify(data), { status });

  it('signs in with PKCE, ignores requests with the wrong state, and stores a private file', async () => {
    const clientFile = join(dir, 'client.json');
    await writeFile(clientFile, JSON.stringify({ installed: { client_id: 'id', client_secret: 'secret' } }));
    let challenge;
    const credentials = await signIn(await readClientFile(clientFile), {
      showUrl: async (address) => {
        const query = new URL(address).searchParams;
        challenge = query.get('code_challenge');
        assert.equal(query.get('scope'), DRIVE_SCOPE);
        const redirect = query.get('redirect_uri');
        assert.equal((await fetch(`${redirect}/?code=forged&state=wrong`)).status, 404);
        await fetch(`${redirect}/?code=real&state=${query.get('state')}`);
      },
      fetchImpl: async (_url, { body }) => {
        assert.equal(body.get('code'), 'real');
        assert.equal(createHash('sha256').update(body.get('code_verifier')).digest('base64url'), challenge);
        return jsonResponse(200, { refresh_token: 'refresh', scope: `openid ${DRIVE_SCOPE}` });
      },
    });
    assert.deepEqual(credentials, { clientId: 'id', clientSecret: 'secret', refreshToken: 'refresh' });

    const path = join(dir, 'config', 'credentials.json');
    await saveCredentials(credentials, path);
    if (process.platform !== 'win32') assert.equal((await stat(path)).mode & 0o777, 0o600);
  });

  it('reuses an access token until it expires, and explains missing or expired sign-ins', async () => {
    const credentialsPath = join(dir, 'token.json');
    await assert.rejects(createTokenSource({ credentialsPath })(), /not signed in/);
    await saveCredentials({ clientId: 'id', clientSecret: 'secret', refreshToken: 'refresh' }, credentialsPath);

    let requests = 0;
    const source = createTokenSource({
      credentialsPath,
      fetchImpl: async () => jsonResponse(200, { access_token: `token-${(requests += 1)}`, expires_in: 3600 }),
    });
    assert.deepEqual([await source(), await source()], ['token-1', 'token-1']);

    const expired = createTokenSource({ credentialsPath, fetchImpl: async () => jsonResponse(400, { error: 'invalid_grant' }) });
    await assert.rejects(expired(), /expired or was revoked/);
  });

  it('runs over stdio and offers its tools before sign-in', async () => {
    const client = new Client({ name: 'test', version: '1' });
    await client.connect(
      new StdioClientTransport({
        command: process.execPath,
        args: [fileURLToPath(new URL('../src/cli.js', import.meta.url))],
        env: { ...process.env, XDG_CONFIG_HOME: join(dir, 'empty') },
      }),
    );
    const { tools } = await client.listTools();
    assert.deepEqual(tools.map((t) => t.name).sort(), ['add_note', 'get_note', 'list_tags', 'search_notes']);
    const result = await client.callTool({ name: 'list_tags', arguments: {} });
    assert.ok(result.isError);
    assert.match(result.content[0].text, /login/);
    await client.close();
  });
});
