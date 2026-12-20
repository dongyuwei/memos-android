# memos-android

A small Android client for [memos](https://github.com/usememos/memos) notes. Kotlin + Jetpack Compose, no HTTP library, one screen at a time: connect, list, write.
API tested with memos version 0.29.1, commit 5f194da7d3f71a428b437898cdfd073c66a3df38.

## Features

- **Connect** with a server URL and a personal access token (`memos_pat_...`).
- **List & edit** notes in raw Markdown; existing notes open **rendered** (Markwon), tap *Edit* to go back to source.
- **Full CRUD** against the memos REST API (`/api/v1`, tested with 0.29).
- **Offline-first**: notes are cached in local SQLite; the app starts by pulling the 20 newest and works fine offline.
- **Offline drafts**: saving without a connection stores the note locally, marked *draft*; the next manual sync uploads it.
- **Sync** button: pushes pending drafts, pulls everything into the cache, and drops notes deleted on the server.
- **Search**: space-separated keywords, all must match (SQL `AND`, case-insensitive substring) over the local cache.
- **Sorting**: drafts first, then by update time, then create time.

## Build

```sh
cd android
./gradlew :app:assembleDebug        # app-debug.apk
./gradlew :app:testDebugUnitTest    # unit tests (JVM, no emulator)
```

CI (GitHub Actions, `.github/workflows/android.yml`) runs the unit tests and publishes a pre-release APK per commit on `master`. Optional signing via repo secrets `MEMOS_KEYSTORE_BASE64` / `MEMOS_KEYSTORE_PASSWORD` / `MEMOS_KEY_ALIAS` / `MEMOS_KEY_PASSWORD`; without them the APK is debug-signed with a fixed committed key, so updates install over each other.

## Notes

- Plaintext `http://` server URLs are allowed (with a warning) — fine over Tailscale, prefer `https://` otherwise (`tailscale serve` gives a real certificate).
- The token is stored in the app's private files dir; backups are disabled.
- Server-side deletions clear from the local cache on the next manual sync (the startup 20-note pull doesn't prune); draft conflicts are last-write-wins.

See [design.md](design.md) for the full design (Chinese).
