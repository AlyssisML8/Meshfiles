# MeshFiles

A fast Android file manager powered by a Rust core (`meshfiles-core`), built for both everyday local browsing and optional peer-to-peer file sharing over Tailscale.

## Features

- **Local & Removable Storage** — Browse Internal Storage, automatically detected SD cards and USB OTG drives (`StorageManager`), and optional root (`/`) access via persistent `su` (with guards for virtual `/proc`, `/sys`, `/dev`, and duplicate Android mounts).
- **Categories & Recent** — Quick views for **Images**, **Videos**, **Audio**, and **APKs**, a compact **Recent** strip on Home, and bookmarkable **Folder Shortcuts**.
- **Instant Search (Rust)** — Parallel fuzzy (`nucleo-matcher`), regex, and literal search with match highlighting, powered by an in-memory index persisted as a zstd snapshot. Filter by **scope**, **type/category**, **extension**, **modified date**, and **tree depth**, sort results, and jump straight to any item's folder with **Go to path**.
- **File & Archive Management** — Create, rename, copy, move, and delete files/folders; browse, extract, and create `.zip` archives (with zip-slip protection).
- **Media Gallery & Previews** — Swipeable image and video viewer with smooth animated double-tap and pinch zoom, a unified Compose video overlay (play/pause, ±10s, seek bar), cached video frames, embedded audio cover art, and first-page PDF thumbnails.
- **Optional Tailscale Sharing** — Access other paired phones or PCs under **Other storage**:
  - Pair via QR code (`meshfiles://pair?v=1&...`), link paste, or manual entry.
  - Connects via MagicDNS first with automatic fallback to the raw Tailscale IP.
  - HTTP `Range` streaming (206/416), conditional ETag/`304` listings, and server-side WebP thumbnails.
  - Two-tier offline disk cache (size-bounded LRU temp tier + protected pinned offline files/folders) with configurable sliding-window gallery prefetch (`±1` to `±5`).
- **Hierarchical Settings** — Organized into **Appearance & browsing**, **Storage & cache**, **Tailscale & sharing**, and **Advanced & root**.

## Architecture

| Path | Description |
|---|---|
| `app/` | Android app (Kotlin, Jetpack Compose, Material 3, OkHttp, Coil, Media3 ExoPlayer, ZXing / Google Code Scanner). |
| `rust-core/crates/meshfiles-core` | Core library and `libmeshfiles_core.so` (UniFFI facade, parallel search index, Axum HTTP server, archive ops, root `su` bridge, pairing link parser). |
| `rust-core/crates/meshfiles-server` | Standalone CLI daemon for Linux/PCs or rooted devices (`--config`, `--token`, `--print-pair`). |
| `rust-core/crates/uniffi-bindgen` | Workspace helper binary for generating Kotlin UniFFI bindings. |
| `magisk/service.d/` | Example config for running the standalone daemon on rooted devices. |

> Local serving, indexing, search, and file operations all go through the Rust core (`libmeshfiles_core.so`) as the single source of truth. See [`README_RUST.md`](README_RUST.md) for Rust-specific details and benchmarks.

## Building & Running

### 1. Rust core tests & Android native library

**Option A — GitHub Actions (no local NDK required):**  
Push to GitHub; `.github/workflows/rust-android.yml` runs the test suite, compiles `arm64-v8a` and `armeabi-v7a`, and uploads the `jniLibs` artifact. Extract it into `app/src/main/jniLibs/`.

**Option B — Local build:**  
Install Rust (`rustup`), `cargo install cargo-ndk`, and the Android NDK via Android Studio's SDK Manager, then:

```bash
scripts/build-rust-android.sh            # arm64-v8a only
scripts/build-rust-android.sh --all-abis # arm64-v8a + armeabi-v7a
```

Run Rust unit tests anytime with:

```bash
cd rust-core
cargo test --workspace
```

### 2. Android app

1. Open the repository root in **Android Studio**.
2. Sync Gradle and run on a physical device or emulator (`minSdk 24`, `targetSdk 37`).
3. Grant **All-files access** when prompted to browse, index, and serve local storage.

### 3. Standalone server (PC / Linux / rooted Android)

```bash
cd rust-core
cargo run --release -p meshfiles-server -- \
  --token YOUR_STRONG_TOKEN \
  --alias my-pc \
  --root main=Main=/path/to/share
```

Generate a pairing link and terminal QR code:

```bash
meshfiles-server \
  --token YOUR_STRONG_TOKEN \
  --alias my-pc \
  --address 100.x.y.z \
  --host my-pc.tailnet.ts.net \
  --print-pair
```

Scan it in the app under **Home → Other storage → `+` → Scan QR code**.

## Security Notes

- Every endpoint except `/ping` requires the shared auth token (`X-MeshFiles-Token` or `Authorization: Bearer`) checked in constant time.
- All paths are canonicalized and confined to configured shared roots to prevent traversal and symlink escapes. Destructive operations on shared roots, protected OS partitions, and virtual kernel filesystems are blocked.
- The pairing QR dialog sets `FLAG_SECURE` to block screenshots/screen recording, and copied pairing links are marked sensitive on Android 13+.
- Treat pairing links and auth tokens like passwords. You can regenerate the token anytime under **Settings → Tailscale & sharing → Security**.

## Note on External Providers

Android's Storage Access Framework (SAF) restricts Termux to its home directory (blocking `/usr/bin`) and does not provide POSIX paths for indexing or Range streaming, so Termux/Drive SAF browsing is intentionally omitted. Rooted devices can inspect `/data/data` directly via **Settings → Advanced & root**.
