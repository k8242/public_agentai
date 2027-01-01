// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

/**
 * Lightweight cache-first Service Worker for the ThreadLog Stage 3 Standalone PWA.
 * Caches only same-origin static app shell assets and explicitly bypasses
 * `/api/*` (Stage 1 LAN) and all external Google OAuth/Sheets/Drive API calls.
 */

const CACHE_NAME = 'threadlog-web-shell-v5';
const SHELL_ASSETS = [
  './',
  './index.html',
  './styles.css',
  './manifest.webmanifest',
  './assets/icon.svg',
  './js/app.js',
  './js/api/dataAdapter.js',
  './js/api/lanAdapter.js',
  './js/api/workbook.js',
  './js/api/offlineCodecs.js',
  './js/api/sheetsAdapter.js',
  './js/ui/format.js',
  './js/ui/digest.js',
  './js/ui/calendar.js',
];

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches
      .open(CACHE_NAME)
      .then((cache) => cache.addAll(SHELL_ASSETS))
      .then(() => self.skipWaiting()),
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((keys) =>
        Promise.all(keys.filter((k) => k !== CACHE_NAME).map((k) => caches.delete(k))),
      )
      .then(() => self.clients.claim()),
  );
});

self.addEventListener('fetch', (event) => {
  const req = event.request;
  if (req.method !== 'GET') return;

  const url = new URL(req.url);
  // Never intercept cross-origin requests (Google OAuth, Sheets, Drive) or Stage 1 LAN `/api/*`.
  if (url.origin !== self.location.origin) return;
  if (url.pathname.includes('/api/')) return;

  event.respondWith(
    caches.match(req).then((cached) => {
      const networkFetch = fetch(req)
        .then((resp) => {
          if (resp && resp.ok && resp.type === 'basic') {
            const copy = resp.clone();
            caches.open(CACHE_NAME).then((cache) => cache.put(req, copy)).catch(() => {});
          }
          return resp;
        })
        .catch(() => cached);
      return cached || networkFetch;
    }),
  );
});
