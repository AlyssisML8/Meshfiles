# MeshFiles Rust core

Two crates in `rust-core/`:

| Crate | What it is |
|---|---|
| `meshfiles-core` | Library + `libmeshfiles_core.so`. Axum REST server, parallel fuzzy/regex/literal index, two-tier cache, prefetcher, UniFFI facade (`MeshFilesEngine`). |
| `meshfiles-server` | Standalone daemon for PCs / Linux boxes / rooted phones (`--config config.toml`, `--token` or `MESHFILES_TOKEN`). |
| `uniffi-bindgen` | Tiny helper binary that generates the Kotlin bindings (UniFFI 0.28 needs one in-workspace). |

## Run the tests / the daemon on your computer
```bash
cd rust-core
cargo test --workspace
cargo run --release -p meshfiles-server -- --token YOUR_TOKEN --root main=Main=/path/to/share
# 1M-file search benchmark:
cargo test -p meshfiles-core --release -- --ignored --nocapture bench_search
```

## Get the Android .so — two options

**A. GitHub Actions (no local NDK needed).** Push this repo to GitHub. The workflow
`.github/workflows/rust-android.yml` runs the tests, builds `arm64-v8a` + `armeabi-v7a`,
and uploads a `jniLibs` artifact. Unzip it into `app/src/main/jniLibs/`.

**B. Locally.** Install Rust (rustup), `cargo install cargo-ndk`, and the NDK via Android
Studio's SDK Manager, then:
```bash
scripts/build-rust-android.sh            # arm64-v8a only
scripts/build-rust-android.sh --all-abis
```
This writes `app/src/main/jniLibs/<abi>/libmeshfiles_core.so` and regenerates
`app/src/main/java/uniffi/meshfiles_core/meshfiles_core.kt`.

Then rebuild the app. In **Settings** (under **Local Server → More options**), "Core engine" should read **Rust Core (UniFFI)**.
The Rust `.so` is required for local serving, indexing, search, and file operations.

## If you change the Rust API
Any change to `#[uniffi::export]` items requires re-running the build script so the Kotlin
bindings stay in sync (UniFFI checks this at load time and will throw if they don't match).

## Pairing a phone with a standalone server
```bash
meshfiles-server --token YOUR_TOKEN --alias my-pc --address 100.x.y.z --host my-pc.tailnet.ts.net --print-pair
```
Prints a `meshfiles://pair?v=1&alias=…&host=…&ip=…&port=…&token=…` link and an ASCII QR code, then exits.
`--address` may be a Tailscale IP or a MagicDNS name; `--host` sets the MagicDNS name explicitly.
The link carries the auth token, so treat it like a password. Clients try `host` first, then fall back to `ip`.
The parser/validator lives in `meshfiles-core/src/pairing.rs`.
