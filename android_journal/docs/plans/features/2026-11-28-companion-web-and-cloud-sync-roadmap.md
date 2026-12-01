# Feature Roadmap: Companion Web Client (Stages 1 & 3) & Client-Side Web OAuth Google Sheets/Drive Sync (Stage 2)

This roadmap documents all three stages of ThreadLog's multi-device web and cloud sync architecture:

1. **Stage 1 (Implemented — `7aca88d`):** Android-hosted **Wi-Fi Companion Server** + **Shared Companion Web UI** (`android_journal/companion_web/`).
2. **Stage 2 (Implemented):** **Client-Side Web OAuth 2.0 (PKCE)** + **Safe 2-Way Google Sheets & Drive Sync** + **Adaptive Smart Backup Cadence** (hourly while actively in use, daily while inactive) on Android (no Play Services, no backend server).
3. **Stage 3 (Implemented):** **Standalone Cloud Web App** hosted on **GitHub Pages** (or `http://localhost`) talking directly to Google Sheets & Drive via the exact same shared web frontend, plus offline IndexedDB/file mode and template-populated Weekly Digest Studio.

---

## Shared Web Frontend Architecture (Build Once for Stage 1 & Stage 3)

The Companion Web UI lives in [`android_journal/companion_web/`](../../../companion_web/) as clean, modular, **zero-build ES Modules** (HTML + CSS + ES2022 JS):
- **Single source of truth:** Gradle packages `android_journal/companion_web/` directly into `:feature:companion` Android assets (`assets/companion_web/`), requiring **zero Node/npm steps in Android CI** while keeping Stage 1 (served from phone) and Stage 3 (served from GitHub Pages / `localhost`) 100% identical.
- **Pluggable `DataAdapter` interface** (`js/api/dataAdapter.js`):
  - **Stage 1 (`js/api/lanAdapter.js`):** Talks to the phone's local HTTP/1.1 REST + Server-Sent Events (SSE) API (`/api/...`).
  - **Stage 3 (`js/api/sheetsAdapter.js`):** Talks directly from the browser to Google Sheets API v4 + Google Drive API v3 using client-side Google Identity Services (GIS) OAuth tokens (plus local ZIP/XLSX/CSV offline mode).
- **Web Hosting Model:**
  - **Stage 1:** Served directly from the Android phone over local Wi-Fi (`http://<phone-lan-ip>:8765`).
  - **Stage 3:** Hosted free over HTTPS on **GitHub Pages** (`https://k8242.github.io/public_agentai/android_journal/`) via a GitHub Actions static deploy workflow (PWA-installable, Google OAuth-compatible), or run locally via `python3 -m http.server` / `npx serve` on `http://localhost:<port>` (note: `file://` URLs are not permitted by Google OAuth).

---

## Stage 1: Android Wi-Fi Companion Server + Companion Web Client

### 1.1 New `:feature:companion` Module (Zero External Server Dependencies)
- Add `:feature:companion` to [`settings.gradle.kts`](../../../settings.gradle.kts) and wire into `:app` (`ThreadLogRoute.Companion` in left drawer + Settings).
- **Pure-Kotlin HTTP/1.1 + SSE Server (`CompanionHttpServer.kt`):**
  - Built on `java.net.ServerSocket` + Kotlin coroutines (`Dispatchers.IO`) — zero Netty/Ktor transitive bloat, tiny APK footprint, deterministic loopback unit testing with `OkHttpClient`.
  - Default port `8765` (configurable; falls back to an available port if busy).
  - Resolves non-loopback site-local IPv4 LAN addresses (`192.168.x.x`, `10.x.x.x`, `172.16-31.x.x`) via `LanNetworkResolver.kt`.
- **Foreground Service (`CompanionForegroundService.kt`):**
  - Keeps the LAN server responsive while the phone screen dims (`FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC`, `foregroundServiceType="dataSync"`).
  - Persistent notification showing LAN URL, connected client count, and one-tap **Stop Server** action.
- **Security & Pairing (`CompanionAuthManager.kt`):**
  - Ephemeral 6-digit numeric PIN generated via `SecureRandom` per session (one-tap **Rotate PIN** invalidates all active browser tokens immediately).
  - `POST /api/pair` exchanges the PIN for a 256-bit Bearer session token (rate-limited after 5 failed attempts with cooldown).
  - Every `/api/*` endpoint (except `GET /api/info` and `POST /api/pair`) requires `Authorization: Bearer <token>` (or `?token=` for browser `EventSource` SSE and `<img>` media/thumbnail requests).
  - Strict path-traversal protection on static asset serving.

### 1.2 LAN REST & Real-Time SSE API (`CompanionApiHandler.kt`)
- `GET /api/info` *(public)* — app version, server status, `requiresPin: true`.
- `POST /api/pair` — `{ "pin": "123456" }` → `{ "token": "..." }`.
- `GET /api/events?token=...` — SSE (`text/event-stream`) emitting `event: change` whenever Room entries/tags/bookmarks change (triggered by API writes and Room `InvalidationTracker`) + 20s heartbeat comments so the browser updates live.
- `GET /api/entries` — query params: `mode` (`all|todos|tag|archived`), `tagPath`, `untaggedOnly`, `hideTodos`, `todoMode` (`OPEN|COMPLETED|ALL`), `priority` (`NONE|LOW|MEDIUM|HIGH`), `sort` (`NEWEST|PRIORITY`), `q` (search), `limit`, `offset`; returns hydrated entries (tags, bookmarks + OpenGraph metadata, attachments, reply previews, reactions, priority, highlight, archive).
- `POST /api/entries` — creates a note/TODO (supports `bodyRaw`, `replyToId`, `tagIds`, `isTask`, `taskPriority`, `isHighlighted`, `createdAtMs`, `zoneId`, `attachmentIds`); triggers background bookmark OpenGraph fetch & auto-tagging.
- `PATCH /api/entries/{id}` — edits body, toggles/sets `taskStatus`, `taskPriority`, `isHighlighted`, `archived`, `reactions`, `addTagId` / `removeTagId`.
- `DELETE /api/entries/{id}` & `POST /api/entries/{id}/restore` — soft-delete and undo restore.
- `GET /api/tags` — returns all `TagSummary` items sorted by persisted `tagSortOrder`, recent tags, and scoped `TodoCounts`.
- `POST /api/tags` / `PATCH /api/tags/{id}` / `DELETE /api/tags/{id}` — create tag, update `colorToken` (`TagColorPreset`), update `tagSortOrder`, delete tag.
- `GET /api/media/{attachmentId}` & `GET /api/thumbnails/{bookmarkId}` — streams local compressed attachments and cached OpenGraph thumbnails directly from phone storage (zero external network traffic).
- `POST /api/media` — accepts raw image bytes (`image/jpeg`, `image/png`, `image/webp`, capped at 10 MiB upload), compresses to `<= 640 KiB` via `MediaCompressor` + `MediaStorage`, and returns staged attachment metadata ready for `POST /api/entries`.

### 1.3 Android UI (`CompanionScreen.kt`, `CompanionViewModel.kt`)
- Start/Stop toggle card, live LAN URL (`http://192.168.x.x:8765`) with **Copy URL** button, large 6-digit **Pairing PIN** with **Rotate PIN** button, active client count, port preference, and quick Wi-Fi troubleshooting hints.
- Accessible from the left drawer (**Wi-Fi Companion**) and Settings.

### 1.4 Companion Web UI (`android_journal/companion_web/`)
- **Pairing Gate:** Clean modal requesting the 6-digit PIN; stores session token in `sessionStorage` with a top-bar **Disconnect** button and live SSE status pill (`Live` / `Reconnecting`).
- **Sidebar:** `All Notes`, `TODOs` (open count badge), `Archived`, tag search, `TagSortOrder` dropdown (`Recent`, `A–Z`, `Most used`, `Color`), 11-color `TagColorPreset` dots + color picker, and tag deletion.
- **Filter Strips:**
  - `All Notes`: `Untagged only` + `Hide TODOs` toggles.
  - `TODOs`: `Open / Done / All`, Priority chips, `Newest / Priority` sort, and Tag cross-filter.
  - `Tag` view: Sub-tag tabs (`[All]` + direct child tags) + bidirectional TODO/Priority cross-filter.
- **Chat Feed & Multi-Select:** WhatsApp markdown rendering, rich OpenGraph link preview cards (served from `/api/thumbnails/{bookmarkId}`), image attachment lightbox, priority trim colors, yellow highlight, reply preview quotes, emoji reactions, context menu with 1-tap recent tags, and multi-select mode with chronological copy & batch actions (Tags, TODO/Priority, Highlight, Archive, Delete).
- **Composer:** `Shift+Enter` to send (`Enter` inserts newline), inline `@`/`#`/`+` tags, TODO & priority toggles, reply/edit banner, image upload, and optional backdate picker.

---

## Stage 2: Client-Side Web OAuth 2.0 (PKCE) & Safe 2-Way Google Sheets / Drive Sync

### 2.1 Pure Client-Side Web OAuth 2.0 on Android (No Play Services, No Backend)
- Replace deprecated [`PlayServicesGoogleAuthProvider`](../../../feature/backup/src/main/kotlin/io/github/k8242/threadlog/feature/backup/cloud/PlayServicesGoogleAuthProvider.kt) (`play-services-auth`) with a pure **OAuth 2.0 Authorization Code + PKCE** flow:
  - Add `androidx.browser:browser` (Chrome Custom Tabs) to launch `https://accounts.google.com/o/oauth2/v2/auth` with `scope=https://www.googleapis.com/auth/drive.file openid email`, `access_type=offline`, `prompt=consent`, `code_challenge_method=S256`.
  - Support redirect handling via an Android OAuth redirect scheme (registered in [`AndroidManifest.xml`](../../../app/src/main/AndroidManifest.xml)) or ephemeral loopback callback (`http://127.0.0.1:<port>/oauth2callback`).
  - Exchange authorization code directly at `https://oauth2.googleapis.com/token` using the PKCE `code_verifier` via `@BackupOkHttpClient` to obtain `access_token` + `refresh_token`.
  - Persist tokens encrypted using **Android Keystore (`AES/GCM/NoPadding`)** in a dedicated preferences file excluded from `android:allowBackup` via `android:dataExtractionRules` / `android:fullBackupContent`.
  - Automatically refresh expired `access_token`s via `grant_type=refresh_token` and retry once on HTTP `401 Unauthorized` across `GoogleSheetsClient` and `GoogleDriveClient`.
- **Flexible Client ID Configuration:**
  - Allow configuring the Google OAuth Client ID at runtime inside **Backup & Sync Settings** (stored in DataStore), falling back to `BuildConfig.GOOGLE_WEB_CLIENT_ID` if present at build time — zero hard-coded secrets in the repo.
- **Interactive UI in [`BackupScreen.kt`](../../../feature/backup/src/main/kotlin/io/github/k8242/threadlog/feature/backup/ui/BackupScreen.kt):**
  - Wire a real **"Connect Google Account"** button in `GoogleAuthState.SignedOut` launching Custom Tabs OAuth, display connected account email, and support clean token revocation on Sign Out.

### 2.2 Cross-Device Sheet Discovery & Safe 2-Way Sync
- **Drive Discovery & Manual Linking:**
  - Extend [`GoogleDriveClient`](../../../feature/backup/src/main/kotlin/io/github/k8242/threadlog/feature/backup/cloud/GoogleDriveClient.kt) with `findExistingSpreadsheet(title = "ThreadLog Backup")` and `findExistingMediaFolder(name = "ThreadLog_Media")` (`GET /drive/v3/files?q=...` under `drive.file` scope) so a fresh install or second device automatically reconnects to the existing workbook without creating duplicates.
  - Add **Link / Unlink Spreadsheet ID** controls in `BackupScreen` and handle deleted/trashed spreadsheets gracefully.
- **Pull-Before-Push Safe 2-Way Sync (`BackupCoordinator.syncWithGoogleSheets`):**
  - Persist `lastRemoteChecksum` (`SyncMeta.checksum`) in `UserSettings`.
  - On **"Sync Now"** (and scheduled background sync):
    1. Fetch remote workbook (`readWorkbook`) first.
    2. If `remote.meta.checksum != lastRemoteChecksum`, run [`SyncDiffEngine.computeDiff`](../../../feature/backup/src/main/kotlin/io/github/k8242/threadlog/feature/backup/sync/SyncDiffEngine.kt):
       - **Zero conflicts:** automatically download missing media from `ThreadLog_Media/`, apply remote additions/edits/deletions into Room (`applyMergeRestore`), then push the merged snapshot back up and record the new `lastRemoteChecksum`.
       - **Conflicts detected:** halt push immediately (never overwrite remote edits!) and surface the existing conflict-resolution diff UI (`KEEP_PHONE` / `KEEP_SHEET` / `KEEP_BOTH`).
    3. If `remote.meta.checksum == lastRemoteChecksum` and local changes exist, push directly.
- **Sync Triggers & Adaptive Smart Backup Cadence (`BackupCadence.SMART` — Default):**
  - **Hourly when actively in use, Daily when inactive:**
    - `WorkManagerBackupScheduler` schedules `ScheduledBackupWorker` on a 1-hour periodic interval (`NetworkType.CONNECTED`) when `BackupCadence.SMART` is active (the default whenever a Google account is connected).
    - `ScheduledBackupWorker` checks `lastUserActivityAtMs` (updated on foreground resume and entry edits) and `lastBackupSuccessAtMs`:
      - **Active window** (app in foreground or active within the last 2 hours): runs safe 2-way `syncWithGoogleSheets()` every ~1 hour (`>= 55 min` since last success).
      - **Inactive / idle** (no app activity for > 2 hours): skips hourly ticks until `>= 23 hours` have elapsed since last backup, guaranteeing reliable **daily** backups when idle with minimal battery/quota use.
    - **Foreground catch-up:** Resuming the app records activity and triggers an immediate network-constrained catch-up sync if `>= 1 hour` has elapsed under `SMART` (or `>= 24 hours` under `DAILY`), guarding against Android Doze delays.
  - Manual **"Sync Now (2-Way)"** in `BackupScreen` + configurable `Smart`, `Daily`, `Weekly`, `Off` cadence chips in both `BackupScreen` and `SettingsScreen`.
  - Fix `DefaultBackupDataGateway` edge case so local `media/...` paths with 3 colon-separated parts are never misclassified as Drive file IDs during offline restore.

---

## Stage 3: Standalone Cloud Web App (Google Sheets & Drive Without Phone Server) *(Implemented)*

### 3.1 `GoogleSheetsDriveAdapter` (`android_journal/companion_web/js/api/sheetsAdapter.js`)
- Implement the same `DataAdapter` contract used by Stage 1's `LanDataAdapter`:
  - **Auth:** Load Google Identity Services (`https://accounts.google.com/gsi/client`) Token Client in the browser with `scope=https://www.googleapis.com/auth/drive.file`, using the user's OAuth Web Client ID from the **same Google Cloud Project** as the Android app (so both apps share access to `ThreadLog Backup` and `ThreadLog_Media/` under `drive.file`), plus optional Google Picker / manual Spreadsheet ID selection.
  - **Read/Write:** Direct browser `fetch` calls to Sheets API v4 (`Entries!A1:Q`, `TagTree!A1:F`, `SyncMeta!A1:G`) and Drive API v3 (`ThreadLog_Media/` upload/download with client-side `<canvas>` WebP/JPEG compression `<= 640 KiB` + Web Crypto SHA-256 hashing).
  - **Conflict Safety:** Uses the exact same canonical SHA-256 entry hash (`v1\nbody=...`) and `SyncMeta.checksum` pull-before-push 3-way merge check as the Android app, with an interactive conflict-resolution modal (`Keep Web` / `Keep Sheet` / `Keep Both`).
  - **Offline Mode:** Local browser import/export of ThreadLog `.zip` (`workbook.json` + `media/`), `.xlsx`, and `.csv` backups (persisted optionally in browser IndexedDB for offline drafting).

### 3.2 Hosting & Deployment
- Add a GitHub Actions Pages workflow (`.github/workflows/companion-web-pages.yml`) publishing `android_journal/companion_web/` to **GitHub Pages** (`https://k8242.github.io/public_agentai/android_journal/`) on pushes to `main`.
- Add `manifest.webmanifest` + lightweight cache-first service worker (`sw.js`) so the static web app can be installed as a desktop/Chromebook PWA.
- Document local-origin setup (`http://localhost:5173` / `python3 -m http.server`) and Google Cloud Console authorized JavaScript origins in `android_journal/README.md`.
