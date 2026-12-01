# Feature Plan: Stage 3 Standalone Cloud Web App & Template-Populated Weekly Digest

## Goals
1. **Complete Stage 3 Standalone Cloud Web App** in [`android_journal/companion_web/`](../../../companion_web/) reusing the shared zero-build ES2022 web frontend from Stage 1, with automatic environment detection (Stage 1 Android Wi-Fi LAN vs. Stage 3 Standalone Cloud / Offline).
2. **Add a Template-Populated Weekly Digest Summary Studio** exclusively for the Stage 3 web app interface (postponed for Android Compose and Stage 1 LAN frontends), modeled on the weekly journal digest format (`Week of YYYY-MM-DD (weekOfYear: weekOfQuarter/13)`).

---

## Architecture & Implementation

### 1. Pure-JS Workbook, Canonical Hashing & 3-Way Sync (`js/api/workbook.js`)
- Ports Android's `WorkbookMapper.kt`, `ContentHasher.kt`, `UuidV7.kt`, and `SyncDiffEngine.kt` to pure ES2022 + Web Crypto API (`crypto.subtle.digest('SHA-256', ...)`).
- Matches exact 3-tab Sheets schema (`Entries!A1:Q`, `TagTree!A1:F`, `SyncMeta!A1:G`), canonical entry hash (`v1\nbody=...`), and workbook checksum (`workbook:v1\n...`).
- Implements 3-way conflict detection (`computeSyncDiff`) and merge (`applySyncMerge`: `KEEP_LOCAL`, `KEEP_REMOTE`, `KEEP_BOTH`).

### 2. Zero-Dependency Offline Backup Codecs (`js/api/offlineCodecs.js`)
- RFC 4180 CSV (`encodeCsvWorkbook`, `decodeCsvWorkbook`).
- Pure-JS ZIP reader/writer (`CompressionStream`/`DecompressionStream` `deflate-raw` + Store fallback, CRC32, strict zip-slip validation, `<= 640 KiB` media cap) for ThreadLog `.zip` (`manifest.json` + `workbook.json` + `media/*`).
- Pure-JS OOXML `.xlsx` 3-sheet reader/writer (`Entries`, `TagTree`, `SyncMeta`, supporting both inline strings and `xl/sharedStrings.xml`).

### 3. `GoogleSheetsDriveAdapter` (`js/api/sheetsAdapter.js`)
- Implements the shared `DataAdapter` interface for both:
  - **Google Sheets + Drive Cloud mode (`cloud`)**: Dynamically loads Google Identity Services (`https://accounts.google.com/gsi/client`) Token Client (`drive.file` scope), discovers or creates `"ThreadLog Backup"` and `"ThreadLog_Media"`, performs pull-before-push safe 2-way sync with interactive conflict resolution modal, and compresses uploaded images to `<= 640 KiB` via `<canvas>`.
  - **Local / Offline mode (`offline`)**: Persists workspace & media blobs in IndexedDB, imports/exports `.zip`/`.xlsx`/`.csv`/`.json`, and includes a one-click sample week loader for immediate exploration and digest testing.

### 4. Template-Populated Weekly Digest Studio (`js/ui/digest.js` + `#digest-modal`)
- **Calendar & Title Calculation (`computeWeekCalendarMeta`)**:
  - Anchors any date to its Monday start date (`YYYY-MM-DD`), ISO week of the year (`1..53`), quarter (`1..4`), and week of quarter (`1..13`), formatting `Week of YYYY-MM-DD (weekOfYear: weekOfQuarter/13)` (e.g., `Week of 2026-11-23 (48: 9/13)`) and year tag (`z2026`).
- **Automatic Characteristics Extraction**:
  - **Topics of thought** grouped by day (`sun`, `sat`, `fri`, `thur`, `wed`, `tue`, `mon`).
  - **Chats / Groupchat shares**, **Reading / Media** (including week's captured bookmarks), **Wins** (tagged wins + completed TODOs + highlights prefixed with `[Day]`), **TIL**, **Open/Completed TODOs**.
  - **Spending**: Extracts `$amount` items (`$90 city, gas & tolls`), sums weekly total (`$170.00`), and generates per-day breakdown (`sun: $90 ...`, `sat: $0`, ...).
  - **Daily Logs**: Reverse-chronological (`Sun 11/29` → `Mon 11/23`, toggleable to Mon → Sun) with collapsed emoji tracker counts (`☕x4 🍷 🍶`, `☕ 🍺x5`) and nested sub-bullets for threaded replies (`replyToId`).
- **Template Engine**:
  - Built-in templates: **Weekly Journal (Markdown)**, **Weekly Journal (TiddlyWiki `.tid`)**, and **Compact Weekly Review (Markdown)**.
  - Accepts user-edited templates, uploaded `.md`/`.txt`/`.tid` template files, custom saved templates (`localStorage`), customizable section tag rules, and dynamic parameterized tokens (`{{tag:...}}`, `{{tag_by_day:...}}`, `{{day:...}}`, `{{search:...}}`).
  - Raw Text & Rendered HTML preview toggle, Copy to Clipboard, Download (`.md`/`.tid`), and Save as Note (`#digest/weekly`).

### 5. PWA & GitHub Pages Hosting
- Added `manifest.webmanifest`, `assets/icon.svg`, and cache-first shell `sw.js` (explicitly bypassing `/api/*` and Google API origins).
- Added `.github/workflows/companion-web-pages.yml` running `node --test` before publishing `android_journal/companion_web/` to GitHub Pages under `/android_journal/` (`https://k8242.github.io/public_agentai/android_journal/`).

## Verification
- `node --test android_journal/companion_web/test/companion_web.test.mjs` — 19 tests across 6 suites passing (format, LanDataAdapter, workbook parity, offline codecs, mock Google Sheets/Drive + conflict resolution, Weekly Digest calendar/spending/emoji/templates).
- `./gradlew checkLicenseHeaders :feature:companion:syncCompanionWebAssets` — verifies Android SPDX headers and Stage 1 asset packaging remain intact.
