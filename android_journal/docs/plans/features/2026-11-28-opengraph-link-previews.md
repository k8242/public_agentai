# Feature Plan: Rich OpenGraph Metadata & Cached External Link Preview Thumbnails (`:feature:chat`)

## Goal
Upgrade ThreadLog's existing `<title>`-only bookmark fetcher into a rich OpenGraph / Twitter Card preview pipeline with bounded, offline-respecting local thumbnail caching and polished chat preview cards.

---

## 1. Domain Model & Repository Contracts (`:core:model`)
- Extend [`Bookmark`](../../../core/model/src/main/kotlin/io/github/k8242/threadlog/core/model/DomainModels.kt) with optional nullable rich metadata fields (all default `null`, preserving backwards compatibility with JSON/backup codecs and canonical entry sync hashes):
  - `description: String? = null`
  - `siteName: String? = null`
  - `twitterCard: String? = null` (`"summary_large_image"`, `"summary"`, etc.)
  - `imageUrl: String? = null` (resolved external `og:image` / `twitter:image` URL)
  - `cachedThumbnailPath: String? = null` (local file path under `<cacheDir>/link_previews/`)
  - `metadataFetchedAtMs: Long? = null`
- Add `LinkPreviewMetadata` value class in [`DomainModels.kt`](../../../core/model/src/main/kotlin/io/github/k8242/threadlog/core/model/DomainModels.kt).
- Extend [`BookmarkRepository`](../../../core/model/src/main/kotlin/io/github/k8242/threadlog/core/model/contract/RepositoryContracts.kt) with:
  - `getBookmarksNeedingMetadata(entryId: String): List<Bookmark>` (returns bookmarks where `metadata_fetched_at_ms IS NULL`)
  - `updateBookmarkMetadata(bookmarkId: String, metadata: LinkPreviewMetadata)`

---

## 2. Room Schema v4 → v5 & Paging Invalidation (`:core:data`)
- Add the 6 nullable columns (`description`, `site_name`, `twitter_card`, `image_url`, `cached_thumbnail_path`, `metadata_fetched_at_ms`) to [`BookmarkEntity`](../../../core/data/src/main/kotlin/io/github/k8242/threadlog/core/data/local/entity/Entities.kt).
- Bump [`ThreadLogDatabase`](../../../core/data/src/main/kotlin/io/github/k8242/threadlog/core/data/local/ThreadLogDatabase.kt) from version `4` to `5` with `MIGRATION_4_5` (`ALTER TABLE bookmarks ADD COLUMN ...`), registered in both [`DataDiModule.kt`](../../../core/data/src/main/kotlin/io/github/k8242/threadlog/core/data/di/DataDiModule.kt) and [`TestDatabaseFactory.kt`](../../../core/data/src/test/kotlin/io/github/k8242/threadlog/core/data/TestDatabaseFactory.kt), and export `5.json`.
- Keep canonical entry sync hashes (`EntryContentHasher`) unchanged (`url|title` only) so local thumbnail cache paths and ephemeral OG metadata never trigger spurious cloud sync conflicts.
- Preserve existing rich metadata fields on unchanged URLs during [`DefaultEntryRepository.editEntry`](../../../core/data/src/main/kotlin/io/github/k8242/threadlog/core/data/repository/DefaultEntryRepository.kt).
- Observe `"bookmarks"` table invalidation inside `BatchHydratingPagingSource` so `setCollapsed(...)` and `updateBookmarkMetadata(...)` immediately refresh visible chat bubbles without mutating `entries.content_hash`.
- Auto-expand `is_collapsed = 0` on the first rich metadata arrival (when `metadata_fetched_at_ms` was previously `NULL` and either `description` or `cachedThumbnailPath` is present), while honoring manual user collapse toggles afterward.

---

## 3. OpenGraph / Twitter Card Parser & Thumbnail Disk Cache (`:feature:chat`)
- Extend [`BookmarkTitleFetcher`](../../../feature/chat/src/main/kotlin/io/github/k8242/threadlog/feature/chat/bookmark/BookmarkTitleFetcher.kt) with `fetchMetadata(url: String): LinkPreviewMetadata?`:
  - Bounded HTML read up to `128 KiB`, stopping early once `</head>` is encountered.
  - Zero-dependency `<meta>` tag parser supporting arbitrary attribute ordering, single/double/unquoted values, `property=` and `name=`, and HTML entity decoding:
    - Title precedence: `og:title` → `twitter:title` → `<title>` (max 160 chars)
    - Description precedence: `og:description` → `twitter:description` → `meta[name=description]` (max 320 chars)
    - Image precedence: `og:image:secure_url` → `og:image` → `og:image:url` → `twitter:image` → `twitter:image:src`, resolved against the final redirected response URL (`http`/`https` only)
    - Site name: `og:site_name` (max 80 chars)
    - Card type: `twitter:card` (lowercased)
  - Retain `fetchTitle(url)` delegating to `fetchMetadata(url)?.title` for backwards compatibility.
- Add `LinkPreviewThumbnailCache` in `:feature:chat`:
  - Stores cached thumbnails under `<context.cacheDir>/link_previews/<sha256(imageUrl)>.<ext>`.
  - Strict safety & size limits: `http`/`https` only, raster `image/*` MIME types only (blocks SVG), `2 MiB` max download cap via bounded Okio streaming, optional downscaling to max `960px` edge (WebP/JPEG), atomic temp-file write + rename, and `32 MiB` LRU eviction.
- Update [`BookmarkTitleWorker`](../../../feature/chat/src/main/kotlin/io/github/k8242/threadlog/feature/chat/bookmark/BookmarkTitleWorker.kt) to fetch full metadata + cache thumbnail via `LinkPreviewThumbnailCache`, strictly gated by `settingsRepository.getSettings().offlineOnlyLinks` (zero network requests when enabled).

---

## 4. Rich Link Preview Cards in Chat UI (`:feature:chat`)
- Upgrade `BookmarkList` in [`ChatMessageComponents.kt`](../../../feature/chat/src/main/kotlin/io/github/k8242/threadlog/feature/chat/ui/ChatMessageComponents.kt):
  - **Collapsed**: Compact domain chip (with tiny cached thumbnail indicator when available) + expand chevron.
  - **Expanded**:
    - Renders cached local thumbnail strictly from disk (`File(cachedThumbnailPath)` if it exists) — never makes live network image fetches from the UI layer.
    - Uses a full-width rounded banner layout (`140.dp`) for `summary_large_image` (or default when thumbnail is cached) and a compact `72.dp` side-thumbnail layout for `summary` cards.
    - Displays site name / domain eyebrow, bold title (max 2 lines), muted description (max 3 lines), open-in-browser action, and collapse toggle.
    - Respects multi-select mode (taps toggle selection instead of opening links).
- Update `"Offline-only links"` description in [`SettingsScreen.kt`](../../../app/src/main/kotlin/io/github/k8242/threadlog/app/ui/settings/SettingsScreen.kt) to note OpenGraph metadata & thumbnail caching.

---

## Verification
- `:core:data`: Room v4 → v5 migration test, bookmark metadata persistence, edit preservation, and Paging invalidation on `setCollapsed`/`updateBookmarkMetadata`.
- `:feature:chat`: OpenGraph / Twitter Card / relative URL / entity-decoding unit tests in `BookmarkTitleFetcherTest`, bounded download + LRU eviction tests in `LinkPreviewThumbnailCacheTest`, offline-only & metadata worker tests in `BookmarkTitleWorkerTest`.
- Full Gradle verification: `checkLicenseHeaders`, `:core:model:test`, `:core:parser:test`, `testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug`.
