// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

import http from 'node:http';

export const ACCESS_TOKEN = 'fake-access-token';

/** An in-memory stand-in for the Google Sheets and Drive endpoints ThreadLog uses. */
export async function startFakeGoogle() {
  const google = {
    files: [{ id: 'sheet_1', name: 'ThreadLog Backup' }],
    tabs: { Entries: [], TagTree: [], SyncMeta: [] },
    writes: [],
    /** Set to (request) => status to make matching requests fail. */
    failWith: () => null,
  };

  const server = http.createServer(async (req, res) => {
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const body = chunks.length > 0 ? JSON.parse(Buffer.concat(chunks).toString('utf8')) : null;
    const url = new URL(req.url, 'http://127.0.0.1');
    const path = decodeURIComponent(url.pathname);
    const send = (status, data) => {
      res.writeHead(status, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(data));
    };

    if (req.headers.authorization !== `Bearer ${ACCESS_TOKEN}`) return send(401, {});
    const failure = google.failWith({ method: req.method, path });
    if (failure) return send(failure, { error: { message: 'simulated failure' } });
    if (path === '/drive/v3/files') return send(200, { files: google.files });
    if (path.startsWith('/drive/v3/files/')) return send(200, { id: 'sheet_1', trashed: false });

    const values = path.replace('/v4/spreadsheets/sheet_1/values', '');
    if (values === ':batchGet') {
      const valueRanges = url.searchParams.getAll('ranges').map((range) => {
        const [tab, cells] = range.split('!');
        return { range, values: structuredClone(cells === '1:1' ? google.tabs[tab].slice(0, 1) : google.tabs[tab]) };
      });
      return send(200, { valueRanges });
    }
    google.writes.push(values);
    if (values === ':batchClear') {
      for (const range of body.ranges) google.tabs[range.split('!')[0]] = [];
      return send(200, {});
    }
    if (values === ':batchUpdate') {
      for (const { range, values: rows } of body.data) google.tabs[range.split('!')[0]] = rows;
      return send(200, {});
    }
    const append = values.match(/^\/(\w+)!A1:append$/);
    if (append && req.method === 'POST') {
      google.tabs[append[1]].push(...body.values);
      return send(200, {});
    }
    const update = values.match(/^\/(\w+)!A2$/);
    if (update && req.method === 'PUT') {
      google.tabs[update[1]].splice(1, body.values.length, ...body.values);
      return send(200, {});
    }
    return send(404, { error: { message: `Unhandled ${req.method} ${path}` } });
  });

  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  google.baseUrl = `http://127.0.0.1:${server.address().port}`;
  google.close = () => new Promise((resolve) => server.close(resolve));
  return google;
}
