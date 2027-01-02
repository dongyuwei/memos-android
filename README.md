# memos-android

A small Android client for [memos](https://github.com/usememos/memos) notes. Kotlin + Jetpack Compose, no HTTP library, one screen at a time: connect, list, write.
**Supported server: memos 26.10 and newer** (tested with 26.11.3, commit
09a874553a767d0b627c430b896809cf4cf8c3e6, DB schema 26.11.1). Older servers are
not supported: 26.10 removed the `/api/v1` prefix (it now answers `410 Gone`) and
made comments memos with a `parent`.

## Features

- **Connect** with a server URL and a personal access token (`memos_pat_...`). Optionally configure a **fallback server**: if the primary is unreachable (5s connect timeout), requests automatically switch to the fallback (same backend, same token), and stick to it for the rest of the operation.
- **List & edit** notes in raw Markdown; existing notes open **rendered** (Markwon), tap *Edit* to go back to source.
- **Full CRUD** against the memos REST API (`/api`).
- **Comments**: read and write, on the note's own screen (a comment is a memo with a
  `parent` since 26.10). The list shows a 💬 count; deleting a comment is web-only.
- **Offline-first**: notes are cached in local SQLite; the app starts by pulling the 20 newest and works fine offline.
- **Offline drafts**: saving without a connection stores the note locally, marked *draft*; the next manual sync uploads it. A reverse proxy answering **502/503/504** (proxy up, memos backend down) counts as unreachable too and also saves a draft.
- **Drafts first**: unsent drafts always sit at the top of the list, newest edit first (by local edit time), each with a ✎ draft badge; a labelled divider separates them from the synced notes.
- **Voice input** (new note / edit): offline dictation with [tinyasr](https://github.com/dkaraush/tinyasr) — the audio never leaves the phone. Chinese model by default; switch to English in *Settings* and download the model on demand (~35 MB each, GitHub → HuggingFace → hf-mirror fallback). Tap 🎤 in the editor, speak, tap *Done*; the text is inserted at the cursor.
- **Sync** button: pushes pending drafts and refreshes the cache. The first sync (and after changing the server config) pulls everything and drops notes deleted on the server; later syncs are **incremental** — only notes updated since the last sync, so server-side deletions are not reconciled until the next full sync.
- **Search**: space-separated keywords, all must match (SQL `AND`, case-insensitive substring) over the local cache.
- **Sorting**: drafts first (by local edit time), then by update time, then create time.

## Build

```sh
cd android
./gradlew :app:assembleDebug        # app-debug.apk (arm64-v8a only)
./gradlew :app:testDebugUnitTest    # unit tests (JVM, no emulator)
```

Voice input needs the tinyasr static library, cross-compiled on the first build by `scripts/build-tinyasr.sh` (Rust + Android NDK; the script installs the `aarch64-linux-android` rustup target if missing). It expects the tinyasr source at `../inputmethod/tinyasr` next to this repo — override with `TINYASR_SRC=/path/to/tinyasr`. The `.a` is gitignored and rebuilt only when the Rust sources change. tinyasr is **GPL-3.0-or-later**; an APK that ships it inherits that licence.

CI (GitHub Actions, `.github/workflows/android.yml`) runs the unit tests and publishes a pre-release APK per commit on `master`. It checks out a pinned tinyasr commit and sets up Rust with the Android target. Optional signing via repo secrets `MEMOS_KEYSTORE_BASE64` / `MEMOS_KEYSTORE_PASSWORD` / `MEMOS_KEY_ALIAS` / `MEMOS_KEY_PASSWORD`; without them the APK is debug-signed with a fixed committed key, so updates install over each other.

## Notes

- Plaintext `http://` server URLs are allowed (with a warning) — fine over Tailscale, prefer `https://` otherwise (`tailscale serve` gives a real certificate).
- The token is stored in the app's private files dir; backups are disabled.
- Server-side deletions clear from the local cache on a full sync (the first sync, or after changing the server config; incremental sync and the startup 20-note pull don't prune). A note deleted on the web can still be deleted in the app: the server's 404 is treated as "already gone" and the local copy is removed. Draft conflicts are last-write-wins.

See [design.md](design.md) for the full design (Chinese).
