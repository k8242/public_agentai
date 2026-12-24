# public_agentai

Personal projects, one per top-level directory. The active one is `android_journal/`: ThreadLog, a journaling app for Android plus a web client and an MCP server. **This repository is public.** Never commit credentials, signing keys, OAuth client IDs, or anyone's journal content, and keep them out of issues and pull requests too.

## Tracking work

- GitHub issues are the only backlog. Label them `bug` or `enhancement`.
- Work on a branch and open a pull request that says `Fixes #N`; don't push to `main`. A push to `main` also deploys the web app to GitHub Pages.
- Write a plan in `android_journal/docs/plans/` only for larger features, following the README there, and link it from the issue.
- A bug fix comes with a test that fails without it.

## Commands

Run from `android_journal/`:

```bash
node --test companion_web/test/companion_web.test.mjs   # web tests, no install needed
(cd mcp_server && npm install && npm test)              # MCP server; reuses companion_web/js/api
./gradlew checkLicenseHeaders
./gradlew :core:model:test :core:parser:test testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
```

Gradle needs JDK 17 and Android SDK 35, which download from `dl.google.com`. Where that host is blocked, as in a default Claude cloud session, let the pull request's "Android Journal CI" run do the Android checks and say that is where they ran. The web tests run only in the Pages workflow on `main`, and the MCP server tests run in no workflow, so always run both yourself.

## Rules that are easy to miss

- **Sync logic exists twice** and must stay identical: `WorkbookMapper.kt` and `SyncDiffEngine.kt` in `feature/backup`, and `companion_web/js/api/workbook.js`. Change both and test both.
- **Room schema changes** need a version bump, a migration in `ThreadLogDatabase.kt`, registration in `DataDiModule.kt`, a migration test, and the exported schema JSON. Never add a destructive fallback: the database is someone's journal.
- `:feature:*` modules never depend on each other. They use the interfaces in `:core:model`, and `:app` wires them together.
- Every Kotlin file starts with the two-line SPDX header, or CI fails.
- When a file in `companion_web/` changes, bump `CACHE_NAME` in `companion_web/sw.js`, or installed web apps keep the old version.

## Giving the owner an APK

- Every "Android Journal CI" run on a pull request or `main` uploads `threadlog-debug-apk`, kept for 14 days.
- There is no fixed signing key yet, so a new APK won't install over the old one. Each update means uninstalling, which **deletes the journal on the phone**. Always remind the owner to export a `.zip` from Backup & Restore, or check that Google sync has just succeeded, before uninstalling. Auto-tag rules are in neither backup.
