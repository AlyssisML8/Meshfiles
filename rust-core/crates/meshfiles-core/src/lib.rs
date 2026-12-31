pub mod cache;
pub mod client;
pub mod duplicates;
pub mod error;
pub mod fs_ops;
pub mod indexer;
pub mod pairing;
pub mod archive;
pub mod prefetch;
pub mod root_su;
pub mod security;
pub mod server;
pub mod types;

use std::net::SocketAddr;
use std::path::Path;
use std::sync::Arc;
use std::time::{Duration, Instant, UNIX_EPOCH};

use tokio::runtime::Runtime;
use tokio::sync::oneshot;

use crate::error::MeshError;
use crate::indexer::{directory_etag, FileIndexer};
use crate::root_su::RootSu;
use crate::security::{
    is_virtual_kernel_path, resolve_confined_path, resolve_confined_path_with_su,
    sanitize_virtual_path,
};
use crate::server::{build_router, disk_usage, AppState};
use crate::types::{classify_file_path, FileEntry, FileKind, ListResponse, MediaCategory, ServerConfig, SharedRoot};

uniffi::setup_scaffolding!();

/// Running embedded MeshFiles HTTP server handle managed from Kotlin via UniFFI
/// or by the standalone `meshfiles-server` daemon.
pub struct RunningServer {
    local_addr: SocketAddr,
    shutdown_tx: Option<oneshot::Sender<()>>,
    task: Option<tokio::task::JoinHandle<()>>,
    pub indexer: FileIndexer,
}

impl RunningServer {
    pub fn local_addr(&self) -> SocketAddr {
        self.local_addr
    }

    /// Signals graceful shutdown without waiting for it to complete.
    pub fn stop(&mut self) {
        if let Some(tx) = self.shutdown_tx.take() {
            let _ = tx.send(());
        }
    }

    /// Signals shutdown and waits (up to 3s, then aborts) until the listening socket is
    /// actually released, so the same port can be bound again immediately afterwards.
    pub async fn stop_and_wait(&mut self) {
        self.stop();
        if let Some(mut task) = self.task.take() {
            if tokio::time::timeout(Duration::from_secs(3), &mut task).await.is_err() {
                task.abort();
                let _ = task.await;
            }
        }
    }
}

fn effective_max_entries(cfg: &ServerConfig) -> usize {
    cfg.max_index_entries
        .filter(|&n| n > 0)
        .unwrap_or(crate::indexer::MAX_INDEX_ENTRIES)
}

pub async fn start_server(config: ServerConfig) -> error::Result<RunningServer> {
    let indexer = FileIndexer::with_options_and_excludes(
        config.shared_roots.clone(),
        &config.state_dir,
        effective_max_entries(&config),
        config.allow_root_su,
        config.excluded_paths.clone(),
    );
    let _ = indexer.load_snapshot().await;
    indexer.rebuild_in_background();
    let su = config.allow_root_su.then(|| Arc::new(RootSu::new(&config.state_dir)));
    start_server_with_indexer(config, indexer, su).await
}

async fn start_server_with_indexer(
    config: ServerConfig,
    indexer: FileIndexer,
    root_su: Option<Arc<RootSu>>,
) -> error::Result<RunningServer> {
    let addr: SocketAddr = format!("{}:{}", config.bind_addr, config.port)
        .parse()
        .map_err(|e| MeshError::Server(format!("invalid bind address: {e}")))?;
    let listener = tokio::net::TcpListener::bind(addr).await?;
    let local_addr = listener.local_addr()?;

    let state = AppState {
        config: Arc::new(config),
        indexer: indexer.clone(),
        root_su,
        started_at: Instant::now(),
    };
    let app = build_router(state);
    let (tx, rx) = oneshot::channel::<()>();

    let task = tokio::spawn(async move {
        let _ = axum::serve(listener, app.into_make_service_with_connect_info::<SocketAddr>())
            .with_graceful_shutdown(async move {
                let _ = rx.await;
            })
            .await;
    });

    Ok(RunningServer {
        local_addr,
        shutdown_tx: Some(tx),
        task: Some(task),
        indexer,
    })
}

/// Error type surfaced to Kotlin as `EngineException` (UniFFI cannot throw a bare `String`).
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum EngineError {
    #[error("invalid input: {reason}")]
    InvalidInput { reason: String },
    #[error("server is not running")]
    NotRunning,
    #[error("file index is not configured: call configure_indexer first")]
    IndexNotConfigured,
    #[error("{reason}")]
    Failed { reason: String },
}

impl From<MeshError> for EngineError {
    fn from(e: MeshError) -> Self {
        match e {
            MeshError::InvalidRegex(_) | MeshError::InvalidPath(_) => {
                EngineError::InvalidInput { reason: e.to_string() }
            }
            other => EngineError::Failed { reason: other.to_string() },
        }
    }
}

/// UniFFI-exposed facade accepting JSON payloads for clean cross-ABI stability.
#[derive(uniffi::Object)]
pub struct MeshFilesEngine {
    runtime: Runtime,
    server: std::sync::Mutex<Option<RunningServer>>,
    shared_indexer: std::sync::Mutex<Option<Arc<FileIndexer>>>,
    root_su: std::sync::Mutex<Option<Arc<RootSu>>>,
}

#[uniffi::export]
impl MeshFilesEngine {
    #[uniffi::constructor]
    pub fn new() -> Self {
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .expect("failed to build tokio runtime");
        Self {
            runtime,
            server: std::sync::Mutex::new(None),
            shared_indexer: std::sync::Mutex::new(None),
            root_su: std::sync::Mutex::new(None),
        }
    }

    pub fn version(&self) -> String {
        env!("CARGO_PKG_VERSION").to_string()
    }

    /// Configures the standalone file indexer from a serialized `ServerConfig`
    /// (only `shared_roots` and `state_dir` are used) without starting the HTTP
    /// server, so local search works while "Share this device" is stopped.
    /// Loading the persisted snapshot and a background rebuild start at once;
    /// reconfiguring with the same roots/state is a no-op, and starting the
    /// server later with the same config reuses this indexer.
    pub fn configure_indexer(&self, config_json: String) -> Result<(), EngineError> {
        let cfg: ServerConfig = serde_json::from_str(&config_json)
            .map_err(|e| EngineError::InvalidInput { reason: e.to_string() })?;
        self.ensure_shared_indexer(&cfg)?;
        Ok(())
    }

    /// Starts (or restarts) the embedded server. `config_json` is a serialized
    /// `ServerConfig`. Returns the bound `ip:port`. Any previous instance is fully
    /// stopped first so the same port can be reused. The server serves the
    /// shared indexer configured for this config; stopping it keeps that
    /// indexer alive for local search.
    pub fn start_local_server(&self, config_json: String) -> Result<String, EngineError> {
        let cfg: ServerConfig = serde_json::from_str(&config_json)
            .map_err(|e| EngineError::InvalidInput { reason: e.to_string() })?;
        let mut server_cfg = cfg;
        if !server_cfg.share_root_with_peers {
            server_cfg.shared_roots.retain(|r| r.id != "root" && r.path != "/");
            server_cfg.allow_root_su = false;
            server_cfg.is_rooted = false;
        }
        let mut guard = self.server.lock().map_err(|e| EngineError::Failed { reason: e.to_string() })?;
        if let Some(mut old) = guard.take() {
            self.runtime.block_on(old.stop_and_wait());
        }
        // Keep an already-configured local indexer (and its local `su` bridge) intact so
        // starting the server with a restricted config never breaks local root browsing.
        let existing_indexer = self
            .shared_indexer
            .lock()
            .ok()
            .and_then(|g| g.clone());
        let indexer = match existing_indexer {
            Some(idx) => idx,
            None => self.ensure_shared_indexer(&server_cfg)?,
        };
        let server_su = if server_cfg.share_root_with_peers && server_cfg.allow_root_su {
            self.current_root_su()
        } else {
            None
        };
        let srv = self.runtime.block_on(start_server_with_indexer(server_cfg, (*indexer).clone(), server_su))?;
        let addr = srv.local_addr().to_string();
        *guard = Some(srv);
        Ok(addr)
    }

    /// Stops the embedded server and blocks until its port has been released.
    pub fn stop_local_server(&self) {
        if let Ok(mut guard) = self.server.lock() {
            if let Some(mut srv) = guard.take() {
                self.runtime.block_on(srv.stop_and_wait());
            }
        }
    }

    pub fn is_server_running(&self) -> bool {
        self.server.lock().map(|g| g.is_some()).unwrap_or(false)
    }

    /// Number of entries in the shared file index.
    pub fn index_count(&self) -> Result<u64, EngineError> {
        let indexer = self.shared_indexer()?;
        Ok(self.runtime.block_on(indexer.count()) as u64)
    }

    /// Starts an index rebuild in the background (returns immediately).
    pub fn rebuild_index(&self) -> Result<(), EngineError> {
        let indexer = self.shared_indexer()?;
        let _guard = self.runtime.enter();
        indexer.rebuild_in_background();
        Ok(())
    }

    /// Returns serialized `IndexProgress` JSON for the shared local index.
    pub fn index_status(&self) -> Result<String, EngineError> {
        let indexer = self.shared_indexer()?;
        let progress = self.runtime.block_on(indexer.progress());
        serde_json::to_string(&progress).map_err(|e| EngineError::Failed { reason: e.to_string() })
    }

    /// Runs a search against the shared local index. `query_json` is a serialized
    /// `SearchQuery`; the result is a serialized `SearchResponse`.
    pub fn search_local(&self, query_json: String) -> Result<String, EngineError> {
        let query: crate::types::SearchQuery = serde_json::from_str(&query_json)
            .map_err(|e| EngineError::InvalidInput { reason: e.to_string() })?;
        let indexer = self.shared_indexer()?;
        if query.scope == crate::types::SearchScope::Folder {
            if let Some(prefix) = query.path_prefix.as_deref() {
                let clean = sanitize_virtual_path(prefix)?;
                if clean == "root" || clean.starts_with("root/") {
                    if let Some(su) = self.current_root_su() {
                        let roots = indexer.roots();
                        let (_, abs_dir, vdir) = resolve_confined_path_with_su(&roots, &clean, true, Some(&su))?;
                        let res = su.search_dir(&abs_dir, &vdir, &query)?;
                        return serde_json::to_string(&res)
                            .map_err(|e| EngineError::Failed { reason: e.to_string() });
                    }
                }
            }
        }
        let res = self.runtime.block_on(indexer.search(&query))?;
        serde_json::to_string(&res).map_err(|e| EngineError::Failed { reason: e.to_string() })
    }

    /// Lists one local folder directly from the filesystem (so externally added
    /// files appear at once, unlike the search index) and returns a serialized
    /// `ListResponse`. Empty `path` lists the shared roots. With
    /// `with_child_counts` false, directory entries carry no counts (the caller
    /// fills them via [`Self::folder_child_counts`]), mirroring the old Kotlin
    /// browse flow. All paths are confined to the configured shared roots.
    pub fn list_local(
        &self,
        path: String,
        include_hidden: bool,
        with_child_counts: bool,
    ) -> Result<String, EngineError> {
        let indexer = self.shared_indexer()?;
        let roots = indexer.roots();
        let canonical = indexer.canonical_roots();
        let clean = sanitize_virtual_path(&path)?;
        let su = self.current_root_su();
        let resp = self.runtime.block_on(list_live_directory(
            &roots,
            &canonical,
            Some(&indexer),
            su.as_deref(),
            &clean,
            include_hidden,
            with_child_counts,
        ))?;
        serde_json::to_string(&resp).map_err(|e| EngineError::Failed { reason: e.to_string() })
    }

    /// Direct-child counts for a batch of virtual folder paths. `paths_json` is
    /// a JSON array of strings; the result is a JSON object `path -> count`
    /// (paths that cannot be read are omitted). Counts come from the shared
    /// index when available, otherwise from a bare `read_dir` (no stats).
    pub fn folder_child_counts(
        &self,
        paths_json: String,
        include_hidden: bool,
    ) -> Result<String, EngineError> {
        let roots = self.shared_indexer()?.roots();
        let value: serde_json::Value = serde_json::from_str(&paths_json)
            .map_err(|e| EngineError::InvalidInput { reason: e.to_string() })?;
        let arr = value.as_array().ok_or_else(|| EngineError::InvalidInput {
            reason: "expected a JSON array of paths".into(),
        })?;
        let mut map = serde_json::Map::new();
        for item in arr {
            let Some(p) = item.as_str() else { continue };
            if let Some((visible, total)) = self.local_child_counts(&roots, p) {
                let count = if include_hidden { total } else { visible };
                map.insert(p.to_string(), serde_json::json!(count));
            }
        }
        Ok(serde_json::Value::Object(map).to_string())
    }

    /// Creates a folder `name` inside `parent_path`; returns its serialized
    /// `FileEntry`. An already-existing directory is returned as-is.
    pub fn create_local_folder(&self, parent_path: String, name: String) -> Result<String, EngineError> {
        let roots = self.shared_indexer()?.roots();
        let su = self.current_root_su();
        let entry = crate::fs_ops::create_dir_op(&roots, su.as_deref(), &parent_path, &name)?;
        if !entry.path.split('/').any(|s| s == ".MeshFilesTrash") {
            if let Ok(indexer) = self.shared_indexer() {
                self.runtime.block_on(indexer.upsert_entry(entry.clone()));
            }
        }
        serde_json::to_string(&entry).map_err(|e| EngineError::Failed { reason: e.to_string() })
    }

    /// Renames/moves `from` to the full virtual path `to`; returns the entry.
    pub fn rename_local(&self, from: String, to: String) -> Result<String, EngineError> {
        let roots = self.shared_indexer()?.roots();
        let su = self.current_root_su();
        let (renamed_entry, from_virtual, to_virtual) =
            crate::fs_ops::rename_op(&roots, su.as_deref(), &from, &to)?;
        if let Ok(indexer) = self.shared_indexer() {
            let from_trash = from_virtual.split('/').any(|s| s == ".MeshFilesTrash");
            let to_trash = to_virtual.split('/').any(|s| s == ".MeshFilesTrash");
            if to_trash {
                self.runtime.block_on(indexer.remove_prefix(&from_virtual));
            } else if from_trash {
                if renamed_entry.kind == FileKind::File {
                    self.runtime.block_on(indexer.upsert_entry(renamed_entry.clone()));
                } else {
                    self.trigger_rebuild();
                }
            } else {
                self.runtime.block_on(indexer.move_prefix(&from_virtual, &to_virtual));
            }
        }
        serde_json::to_string(&renamed_entry).map_err(|e| EngineError::Failed { reason: e.to_string() })
    }

    /// Copies `from` into the folder `destination`; returns the new entry.
    pub fn copy_local(&self, from: String, destination: String) -> Result<String, EngineError> {
        self.transfer_local(&from, &destination, false)
    }

    /// Moves `from` into the folder `destination`; returns the moved entry.
    pub fn move_local(&self, from: String, destination: String) -> Result<String, EngineError> {
        self.transfer_local(&from, &destination, true)
    }

    /// Deletes `path` (recursively for folders; symlinks are unlinked without touching targets).
    pub fn delete_local(&self, path: String) -> Result<(), EngineError> {
        let roots = self.shared_indexer()?.roots();
        let su = self.current_root_su();
        let virtual_path = crate::fs_ops::delete_op(&roots, su.as_deref(), &path)?;
        if !virtual_path.split('/').any(|s| s == ".MeshFilesTrash") {
            if let Ok(indexer) = self.shared_indexer() {
                self.runtime.block_on(indexer.remove_prefix(&virtual_path));
            }
        }
        Ok(())
    }

    /// Resolves a virtual path to a readable local filesystem path (staging root-only files safely).
    pub fn resolve_local_path(&self, path: String) -> Result<String, EngineError> {
        let roots = self.shared_indexer()?.roots();
        let su = self.current_root_su();
        let (_, fs_path, _) = resolve_confined_path_with_su(&roots, &path, true, su.as_deref())?;
        if is_virtual_kernel_path(&fs_path) {
            return Err(EngineError::InvalidInput {
                reason: "virtual kernel files in /proc, /sys, or /dev cannot be opened".into(),
            });
        }
        if std::fs::File::open(&fs_path).is_ok() {
            return Ok(fs_path.to_string_lossy().to_string());
        }
        if let Some(su) = su {
            let staged = su.stage_regular_file(&fs_path)?;
            return Ok(staged.to_string_lossy().to_string());
        }
        Ok(fs_path.to_string_lossy().to_string())
    }

    /// `(used, total)` disk bytes for the primary storage root (excluding `/` when user roots exist).
    pub fn storage_stats(&self) -> Result<String, EngineError> {
        let indexer = self.shared_indexer()?;
        let canonical = indexer.canonical_roots();
        let fallback = indexer.roots();
        fn pick(list: &[SharedRoot]) -> Option<&SharedRoot> {
            list.iter().find(|r| r.id != "root" && r.path != "/").or_else(|| list.first())
        }
        let (used, total) = pick(&canonical)
            .or_else(|| pick(&fallback))
            .map(|r| disk_usage(Path::new(&r.path)))
            .unwrap_or((0, 0));
        Ok(serde_json::json!({ "used": used, "total": total }).to_string())
    }

    /// Finds exact duplicate files using size buckets -> partial SHA-256 -> full SHA-256.
    pub fn find_duplicates(&self, request_json: String) -> Result<String, EngineError> {
        let req: duplicates::DuplicatesRequest = serde_json::from_str(&request_json)
            .map_err(|e| EngineError::InvalidInput { reason: e.to_string() })?;
        let indexer = self.shared_indexer()?;
        let roots = indexer.roots();
        let res = self.runtime.block_on(duplicates::find_duplicates(&indexer, &roots, &req))?;
        serde_json::to_string(&res).map_err(|e| EngineError::Failed { reason: e.to_string() })
    }

    /// Runs an archive operation (`list`, `extract_entry`, `extract`, `compress`) from JSON.
    pub fn archive_op(&self, request_json: String) -> Result<String, EngineError> {
        let req: archive::ArchiveRequest = serde_json::from_str(&request_json)
            .map_err(|e| EngineError::InvalidInput { reason: e.to_string() })?;
        let indexer = self.shared_indexer()?;
        let roots = indexer.roots();
        let state_dir = indexer.state_dir();
        let su = self.current_root_su();
        let is_mut = matches!(
            &req,
            archive::ArchiveRequest::Extract { .. } | archive::ArchiveRequest::Compress { .. }
        );
        let out = archive::archive_op_with_su(&roots, &state_dir, su.as_deref(), req)?;
        if is_mut {
            self.trigger_rebuild();
        }
        Ok(out)
    }
}

impl MeshFilesEngine {
    /// Returns the standalone indexer for `cfg`, creating it (and starting its
    /// snapshot load + background rebuild) when none exists or the configured
    /// roots/state directory changed.
    fn current_root_su(&self) -> Option<Arc<RootSu>> {
        self.root_su.lock().ok().and_then(|g| g.clone())
    }

    fn ensure_shared_indexer(&self, cfg: &ServerConfig) -> Result<Arc<FileIndexer>, EngineError> {
        if let Ok(mut su_guard) = self.root_su.lock() {
            if cfg.allow_root_su {
                if su_guard.is_none() {
                    *su_guard = Some(Arc::new(RootSu::new(&cfg.state_dir)));
                }
            } else {
                *su_guard = None;
            }
        }
        let mut guard = self
            .shared_indexer
            .lock()
            .map_err(|e| EngineError::Failed { reason: e.to_string() })?;
        let max_entries = effective_max_entries(cfg);
        if let Some(existing) = &*guard {
            if existing.roots() == cfg.shared_roots
                && existing.state_dir() == std::path::PathBuf::from(&cfg.state_dir)
                && existing.skip_root_scan() == cfg.allow_root_su
                && existing.max_entries() == max_entries
                && existing.excluded_paths() == cfg.excluded_paths
            {
                return Ok(existing.clone());
            }
        }
        let indexer = Arc::new(FileIndexer::with_options_and_excludes(
            cfg.shared_roots.clone(),
            &cfg.state_dir,
            max_entries,
            cfg.allow_root_su,
            cfg.excluded_paths.clone(),
        ));
        *guard = Some(indexer.clone());
        let idx_bg = indexer.clone();
        self.runtime.spawn(async move {
            let _ = idx_bg.load_snapshot().await;
            idx_bg.rebuild_in_background();
        });
        Ok(indexer)
    }

    /// The indexer behind local index/search calls: the standalone one when
    /// configured, otherwise a running server's. Errors when neither exists.
    fn shared_indexer(&self) -> Result<FileIndexer, EngineError> {
        if let Ok(guard) = self.shared_indexer.lock() {
            if let Some(indexer) = &*guard {
                return Ok((**indexer).clone());
            }
        }
        let guard = self.server.lock().map_err(|e| EngineError::Failed { reason: e.to_string() })?;
        guard
            .as_ref()
            .map(|s| s.indexer.clone())
            .ok_or(EngineError::IndexNotConfigured)
    }

    /// Kicks the shared index rebuild after a local mutation (no-op when no
    /// indexer is configured). Must run inside the engine runtime: UniFFI
    /// calls arrive on foreign threads without one.
    fn trigger_rebuild(&self) {
        if let Ok(indexer) = self.shared_indexer() {
            let _guard = self.runtime.enter();
            indexer.rebuild_in_background();
        }
    }

    /// `(visible, total)` direct-child counts for a virtual path: the shared
    /// index when it knows the path, otherwise a bare live `read_dir`.
    fn local_child_counts(&self, roots: &[SharedRoot], virtual_path: &str) -> Option<(u64, u64)> {
        if let Ok(indexer) = self.shared_indexer() {
            if let Some(counts) = self.runtime.block_on(indexer.child_counts_for(virtual_path)) {
                return Some(counts);
            }
        }
        live_child_counts_fs(roots, virtual_path)
    }

    /// Single-entry copy/move into a destination folder, sharing `fs_ops::transfer_op`.
    fn transfer_local(
        &self,
        from: &str,
        destination: &str,
        move_entry: bool,
    ) -> Result<String, EngineError> {
        let roots = self.shared_indexer()?.roots();
        let su = self.current_root_su();
        let (entry, source_virtual, target_virtual) =
            crate::fs_ops::transfer_op(&roots, su.as_deref(), from, destination, move_entry)?;
        if let Ok(indexer) = self.shared_indexer() {
            if move_entry {
                self.runtime.block_on(indexer.move_prefix(&source_virtual, &target_virtual));
            } else if entry.kind == FileKind::File {
                self.runtime.block_on(indexer.upsert_entry(entry.clone()));
            } else {
                // Recursive folder copy created unknown nested entries; rescan asynchronously.
                self.trigger_rebuild();
            }
        }
        serde_json::to_string(&entry).map_err(|e| EngineError::Failed { reason: e.to_string() })
    }
}

fn live_child_counts_fs(roots: &[SharedRoot], virtual_path: &str) -> Option<(u64, u64)> {
    let (_, fs_path, _) = resolve_confined_path(roots, virtual_path, true).ok()?;
    let read_dir = std::fs::read_dir(fs_path).ok()?;
    let (mut visible, mut total) = (0u64, 0u64);
    for entry in read_dir.flatten() {
        total += 1;
        if !entry.file_name().to_string_lossy().starts_with('.') {
            visible += 1;
        }
    }
    Some((visible, total))
}

async fn resolve_child_counts(
    roots: &[SharedRoot],
    indexer: Option<&FileIndexer>,
    virtual_path: &str,
) -> Option<(u64, u64)> {
    if let Some(idx) = indexer {
        if let Some(counts) = idx.child_counts_for(virtual_path).await {
            return Some(counts);
        }
    }
    live_child_counts_fs(roots, virtual_path)
}

/// Live directory listing shared by local `list_local` and remote `GET /list` so newly added
/// external files appear immediately on both local and remote browsing, while enriching folder
/// sizes and child counts from `indexer` when available.
pub(crate) async fn list_live_directory(
    roots: &[SharedRoot],
    canonical_roots: &[SharedRoot],
    indexer: Option<&FileIndexer>,
    root_su: Option<&RootSu>,
    clean_path: &str,
    include_hidden: bool,
    with_child_counts: bool,
) -> Result<ListResponse, MeshError> {
    if clean_path.is_empty() {
        let root_ids: Vec<String> = canonical_roots.iter().map(|r| r.id.clone()).collect();
        let dir_sizes = match indexer {
            Some(idx) if !root_ids.is_empty() => idx.dir_sizes_for(&root_ids).await,
            _ => std::collections::HashMap::new(),
        };
        let mut entries = Vec::with_capacity(canonical_roots.len());
        for root in canonical_roots {
            if !include_hidden && root.id.starts_with('.') {
                continue;
            }
            let modified_epoch_ms = std::fs::metadata(&root.path)
                .map(|m| modified_ms(&m))
                .unwrap_or(0);
            let (child_count, visible_child_count, total_child_count) = if with_child_counts {
                match resolve_child_counts(roots, indexer, &root.id).await {
                    Some((visible, total)) => (
                        Some(if include_hidden { total } else { visible }),
                        Some(visible),
                        Some(total),
                    ),
                    None => (None, None, None),
                }
            } else {
                (None, None, None)
            };
            let known_size = dir_sizes.get(&root.id).copied();
            entries.push(FileEntry {
                name: root.label.clone(),
                path: root.id.clone(),
                kind: FileKind::Directory,
                size_bytes: known_size.unwrap_or(0),
                size_known: Some(known_size.is_some()),
                modified_epoch_ms,
                mime_type: "inode/directory".into(),
                category: MediaCategory::Other,
                hidden: false,
                child_count,
                visible_child_count,
                total_child_count,
            });
        }
        entries.sort_by(|a, b| a.name.to_lowercase().cmp(&b.name.to_lowercase()));
        let etag = directory_etag(&entries);
        return Ok(ListResponse {
            path: String::new(),
            etag,
            total_items: entries.len() as u64,
            entries,
        });
    }

    if let Some(su) = root_su {
        if (clean_path == "root" || clean_path.starts_with("root/"))
            && roots.iter().any(|r| r.id == "root" && r.path == "/")
        {
            let rel = clean_path.strip_prefix("root/").unwrap_or("");
            let candidate = if rel.is_empty() {
                std::path::PathBuf::from("/")
            } else {
                std::path::Path::new("/").join(rel)
            };
            let entries = su.list_dir(&candidate, clean_path, include_hidden)?;
            let etag = directory_etag(&entries);
            return Ok(ListResponse {
                path: clean_path.to_string(),
                etag,
                total_items: entries.len() as u64,
                entries,
            });
        }
    }
    let (_, fs_path, virtual_path) = resolve_confined_path_with_su(roots, clean_path, true, root_su)?;
    if !fs_path.is_dir() {
        if let Some(su) = root_su {
            let entries = su.list_dir(&fs_path, &virtual_path, include_hidden)?;
            let etag = directory_etag(&entries);
            return Ok(ListResponse {
                path: virtual_path,
                etag,
                total_items: entries.len() as u64,
                entries,
            });
        }
    }
    if !fs_path.is_dir() {
        return Err(MeshError::InvalidPath(format!("not a folder: {clean_path}")));
    }
    let ancestor_hidden = clean_path.split('/').any(|segment| segment.starts_with('.'));
    let read_dir = std::fs::read_dir(&fs_path)?;
    let mut entries: Vec<FileEntry> = Vec::new();
    let mut dir_paths: Vec<String> = Vec::new();
    for child in read_dir.flatten() {
        let name = child.file_name().to_string_lossy().to_string();
        if name == ".MeshFilesTrash" {
            continue;
        }
        if !include_hidden && name.starts_with('.') {
            continue;
        }
        let path = child.path();
        let (meta, is_dir) = match child.file_type() {
            Ok(ft) if ft.is_symlink() => {
                let Ok(m) = std::fs::metadata(&path).or_else(|_| std::fs::symlink_metadata(&path)) else {
                    continue;
                };
                let d = m.is_dir();
                (m, d)
            }
            Ok(ft) => {
                let d = ft.is_dir();
                let Ok(m) = child.metadata() else {
                    continue;
                };
                (m, d)
            }
            Err(_) => {
                let Ok(m) = std::fs::symlink_metadata(&path) else {
                    continue;
                };
                let d = m.is_dir();
                (m, d)
            }
        };
        let is_virtual = is_virtual_kernel_path(&path);
        let kind = if is_dir { FileKind::Directory } else { FileKind::File };
        let (category, mime) = if is_dir {
            (MediaCategory::Other, "inode/directory".to_string())
        } else {
            let raw_mime = mime_guess::from_path(&name).first_or_octet_stream().to_string();
            classify_file_path(&path, &name, &raw_mime)
        };
        let child_virtual = format!("{virtual_path}/{name}");
        if is_dir {
            dir_paths.push(child_virtual.clone());
        }
        let hidden = name.starts_with('.') || ancestor_hidden;
        entries.push(FileEntry {
            name,
            path: child_virtual,
            kind,
            size_bytes: if is_dir || is_virtual { 0 } else { meta.len() },
            size_known: Some(!is_dir && !is_virtual),
            modified_epoch_ms: modified_ms(&meta),
            mime_type: mime,
            category,
            hidden,
            child_count: None,
            visible_child_count: None,
            total_child_count: None,
        });
    }

    let dir_sizes = match indexer {
        Some(idx) if !dir_paths.is_empty() => idx.dir_sizes_for(&dir_paths).await,
        _ => std::collections::HashMap::new(),
    };
    for entry in &mut entries {
        if entry.kind == FileKind::Directory {
            if let Some(&bytes) = dir_sizes.get(&entry.path) {
                entry.size_bytes = bytes;
                entry.size_known = Some(true);
            } else {
                entry.size_known = Some(false);
            }
            if with_child_counts {
                if let Some((visible, total)) = resolve_child_counts(roots, indexer, &entry.path).await {
                    entry.child_count = Some(if include_hidden { total } else { visible });
                    entry.visible_child_count = Some(visible);
                    entry.total_child_count = Some(total);
                }
            }
        }
    }

    entries.sort_by(|a, b| match (a.kind, b.kind) {
        (FileKind::Directory, FileKind::File) => std::cmp::Ordering::Less,
        (FileKind::File, FileKind::Directory) => std::cmp::Ordering::Greater,
        _ => a.name.to_lowercase().cmp(&b.name.to_lowercase()),
    });
    let etag = directory_etag(&entries);
    Ok(ListResponse {
        path: virtual_path,
        etag,
        total_items: entries.len() as u64,
        entries,
    })
}

fn modified_ms(meta: &std::fs::Metadata) -> i64 {
    meta.modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::time::Duration;

    use axum::body::Body;
    use axum::http::{Request, StatusCode};
    use http_body_util::BodyExt;
    use tempfile::tempdir;
    use tower::ServiceExt;

    use crate::cache::TwoTierCache;
    use crate::prefetch::{window_order, PrefetchCoordinator};
    use crate::security::resolve_confined_path;
    use crate::types::{SearchMode, SearchQuery, SearchScope, SharedRoot};

    fn test_state(root_dir: &std::path::Path, state_dir: &std::path::Path) -> AppState {
        let roots = vec![SharedRoot {
            id: "main".into(),
            label: "Main".into(),
            path: root_dir.to_string_lossy().to_string(),
            read_only: false,
        }];
        AppState {
            config: Arc::new(ServerConfig {
                bind_addr: "127.0.0.1".into(),
                port: 0,
                auth_token: "secret-mesh-token".into(),
                device_alias: "test-node".into(),
                advertised_address: "100.64.0.10".into(),
                shared_roots: roots.clone(),
                state_dir: state_dir.to_string_lossy().to_string(),
                is_rooted: false,
                allow_root_su: false,
                share_root_with_peers: false,
                allow_non_tailscale_lan: false,
                max_index_entries: None,
                excluded_paths: Vec::new(),
            }),
            indexer: FileIndexer::new(roots, state_dir),
            root_su: None,
            started_at: Instant::now(),
        }
    }

    #[test]
    fn rejects_path_traversal_and_nul_bytes() {
        let dir = tempdir().unwrap();
        let root = dir.path().join("root");
        fs::create_dir_all(&root).unwrap();
        let roots = vec![SharedRoot {
            id: "main".into(),
            label: "Main".into(),
            path: root.to_string_lossy().to_string(),
            read_only: false,
        }];

        assert!(resolve_confined_path(&roots, "main/../secret", false).is_err());
        assert!(resolve_confined_path(&roots, "main/sub/../../etc/passwd", false).is_err());
        assert!(resolve_confined_path(&roots, "main/file\0.txt", false).is_err());
        assert!(resolve_confined_path(&roots, "main\\escape", false).is_err());
    }

    #[cfg(unix)]
    #[test]
    fn rejects_symlink_escape() {
        use std::os::unix::fs::symlink;
        let dir = tempdir().unwrap();
        let root = dir.path().join("root");
        let outside = dir.path().join("outside.txt");
        fs::create_dir_all(&root).unwrap();
        fs::write(&outside, b"top secret").unwrap();
        let link = root.join("escape_link");
        symlink(&outside, &link).unwrap();

        let roots = vec![SharedRoot {
            id: "main".into(),
            label: "Main".into(),
            path: root.to_string_lossy().to_string(),
            read_only: false,
        }];
        let res = resolve_confined_path(&roots, "main/escape_link", true);
        assert!(matches!(res, Err(MeshError::PathEscape)));
    }

    #[tokio::test]
    async fn enforces_auth_and_allows_ping() {
        let dir = tempdir().unwrap();
        let state = test_state(dir.path(), dir.path());
        let app = build_router(state);

        let ping_resp = app
            .clone()
            .oneshot(Request::builder().uri("/ping").body(Body::empty()).unwrap())
            .await
            .unwrap();
        assert_eq!(ping_resp.status(), StatusCode::OK);

        let unauth_resp = app
            .clone()
            .oneshot(Request::builder().uri("/health").body(Body::empty()).unwrap())
            .await
            .unwrap();
        assert_eq!(unauth_resp.status(), StatusCode::UNAUTHORIZED);

        let auth_resp = app
            .oneshot(
                Request::builder()
                    .uri("/health")
                    .header("X-MeshFiles-Token", "secret-mesh-token")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(auth_resp.status(), StatusCode::OK);
    }

    #[tokio::test]
    async fn supports_http_range_206_and_416() {
        let dir = tempdir().unwrap();
        let root = dir.path().join("shared");
        let state_dir = dir.path().join("state");
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&state_dir).unwrap();
        fs::write(root.join("sample.bin"), b"0123456789abcdef").unwrap();

        let app = build_router(test_state(&root, &state_dir));

        let resp_206 = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri("/file?path=main/sample.bin")
                    .header("X-MeshFiles-Token", "secret-mesh-token")
                    .header("Range", "bytes=2-5")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp_206.status(), StatusCode::PARTIAL_CONTENT);
        assert_eq!(
            resp_206.headers().get("content-range").unwrap(),
            "bytes 2-5/16"
        );
        let bytes = resp_206.into_body().collect().await.unwrap().to_bytes();
        assert_eq!(&bytes[..], b"2345");

        let resp_416 = app
            .oneshot(
                Request::builder()
                    .uri("/file?path=main/sample.bin")
                    .header("X-MeshFiles-Token", "secret-mesh-token")
                    .header("Range", "bytes=100-200")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp_416.status(), StatusCode::RANGE_NOT_SATISFIABLE);
    }

    #[tokio::test]
    async fn indexer_handles_invalid_regex_spans_and_hidden_filter() {
        let dir = tempdir().unwrap();
        let root = dir.path().join("shared");
        let state_dir = dir.path().join("state");
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&state_dir).unwrap();
        fs::write(root.join("Vacation_2026.jpg"), b"img").unwrap();
        fs::write(root.join(".hidden_secret.jpg"), b"hid").unwrap();

        let indexer = FileIndexer::new(
            vec![SharedRoot {
                id: "main".into(),
                label: "Main".into(),
                path: root.to_string_lossy().to_string(),
                read_only: false,
            }],
            &state_dir,
        );
        indexer.rebuild().await.unwrap();

        // Invalid regex must return structured Err instead of panicking.
        let bad = indexer
            .search(&SearchQuery {
                q: "[unclosed".into(),
                mode: SearchMode::Regex,
                case_sensitive: false,
                scope: SearchScope::All,
                path_prefix: None,
                category: None,
                kind: None,
                modified_before_ms: None,
                modified_after_ms: None,
                modified_preset: None,
                extensions: Vec::new(), max_depth: None, sort: None,
                exclude: None, exclude_extensions: Vec::new(), exclude_rules: Vec::new(), no_extension: false, include_hidden: false,
                limit: 50,
            })
            .await;
        assert!(matches!(bad, Err(MeshError::InvalidRegex(_))));

        // Hidden file excluded by default.
        let hidden_off = indexer
            .search(&SearchQuery {
                q: "jpg".into(),
                mode: SearchMode::Literal,
                case_sensitive: false,
                scope: SearchScope::All,
                path_prefix: None,
                category: None,
                kind: None,
                modified_before_ms: None,
                modified_after_ms: None,
                modified_preset: None,
                extensions: Vec::new(), max_depth: None, sort: None,
                exclude: None, exclude_extensions: Vec::new(), exclude_rules: Vec::new(), no_extension: false, include_hidden: false,
                limit: 50,
            })
            .await
            .unwrap();
        assert_eq!(hidden_off.total_matches, 1);
        assert!(!hidden_off.hits[0].highlight_spans.is_empty());

        // Included when include_hidden = true.
        let hidden_on = indexer
            .search(&SearchQuery {
                q: "jpg".into(),
                mode: SearchMode::Fuzzy,
                case_sensitive: false,
                scope: SearchScope::All,
                path_prefix: None,
                category: None,
                kind: None,
                modified_before_ms: None,
                modified_after_ms: None,
                modified_preset: None,
                extensions: Vec::new(), max_depth: None, sort: None,
                exclude: None, exclude_extensions: Vec::new(), exclude_rules: Vec::new(), no_extension: false, include_hidden: true,
                limit: 50,
            })
            .await
            .unwrap();
        assert_eq!(hidden_on.total_matches, 2);
        assert!(!hidden_on.hits[0].highlight_spans.is_empty());
    }

    #[tokio::test]
    async fn cache_evicts_lru_temp_while_protecting_pinned() {
        let dir = tempdir().unwrap();
        let cache = TwoTierCache::new(dir.path(), 10).unwrap();

        cache.put("pin::a", b"123456789012", true).await.unwrap();
        cache.put("tmp::1", b"123456", false).await.unwrap();
        tokio::time::sleep(Duration::from_millis(5)).await;
        cache.put("tmp::2", b"123456", false).await.unwrap();

        // tmp::1 should be evicted to fit limit 10, pinned item stays untouched.
        assert!(cache.get_path("tmp::1").await.is_none());
        assert!(cache.get_path("tmp::2").await.is_some());
        assert!(cache.get_path("pin::a").await.is_some());

        cache.clear_temp().await.unwrap();
        assert!(cache.get_path("tmp::2").await.is_none());
        assert!(cache.get_path("pin::a").await.is_some());
    }

    #[tokio::test]
    async fn prefetcher_orders_closest_first_and_cancels_on_new_swipe() {
        assert_eq!(window_order(2, 6, 2), vec![3, 1, 4, 0]);

        let coordinator = PrefetchCoordinator::new();
        let items: Vec<String> = (0..10).map(|i| format!("img_{i}.jpg")).collect();
        let fetched = Arc::new(AtomicUsize::new(0));
        let fetched_clone = fetched.clone();
        let c1 = coordinator.clone();
        let task = tokio::spawn(async move {
            c1.run_window(0, items, 5, move |_name, token| {
                let f = fetched_clone.clone();
                async move {
                    tokio::select! {
                        _ = token.cancelled() => false,
                        _ = tokio::time::sleep(Duration::from_millis(40)) => {
                            f.fetch_add(1, Ordering::Relaxed);
                            true
                        }
                    }
                }
            })
            .await
        });

        tokio::time::sleep(Duration::from_millis(15)).await;
        let _new_tok = coordinator.begin_window().await;
        let done = task.await.unwrap();
        assert_eq!(done, 0);
        assert_eq!(fetched.load(Ordering::Relaxed), 0);
    }

    #[tokio::test]
    async fn upload_accepts_bodies_over_2mib_and_streams_to_disk() {
        let dir = tempdir().unwrap();
        let root = dir.path().join("shared");
        let state_dir = dir.path().join("state");
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&state_dir).unwrap();
        let app = build_router(test_state(&root, &state_dir));

        let payload = vec![7u8; 3_000_000];
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("PUT")
                    .uri("/upload?path=main/sub/big.bin")
                    .header("X-MeshFiles-Token", "secret-mesh-token")
                    .body(Body::from(payload.clone()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::CREATED);
        assert_eq!(fs::read(root.join("sub/big.bin")).unwrap(), payload);
        // No temp file left behind.
        assert!(!root.join("sub/big.bin.meshfiles_tmp").exists());
    }

    #[tokio::test]
    async fn shared_root_itself_cannot_be_deleted_or_overwritten() {
        let dir = tempdir().unwrap();
        let root = dir.path().join("shared");
        let state_dir = dir.path().join("state");
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&state_dir).unwrap();
        fs::write(root.join("keep.txt"), b"x").unwrap();
        let app = build_router(test_state(&root, &state_dir));

        let del_root = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("DELETE")
                    .uri("/delete?path=main")
                    .header("X-MeshFiles-Token", "secret-mesh-token")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(del_root.status(), StatusCode::BAD_REQUEST);
        assert!(root.join("keep.txt").exists());

        let del_file = app
            .oneshot(
                Request::builder()
                    .method("DELETE")
                    .uri("/delete?path=main/keep.txt")
                    .header("X-MeshFiles-Token", "secret-mesh-token")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(del_file.status(), StatusCode::NO_CONTENT);
        assert!(!root.join("keep.txt").exists());
    }

    #[tokio::test]
    async fn copies_and_moves_entries_into_destination_folders() {
        let dir = tempdir().unwrap();
        let root = dir.path().join("shared");
        let state_dir = dir.path().join("state");
        fs::create_dir_all(root.join("dest")).unwrap();
        fs::create_dir_all(&state_dir).unwrap();
        fs::write(root.join("copy.txt"), b"copy data").unwrap();
        fs::write(root.join("move.txt"), b"move data").unwrap();
        let app = build_router(test_state(&root, &state_dir));

        let copy = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/copy")
                    .header("X-MeshFiles-Token", "secret-mesh-token")
                    .header("content-type", "application/json")
                    .body(Body::from(r#"{"from":"main/copy.txt","to":"main/dest"}"#))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(copy.status(), StatusCode::OK);
        assert_eq!(fs::read(root.join("dest/copy.txt")).unwrap(), b"copy data");

        let conflict = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/copy")
                    .header("X-MeshFiles-Token", "secret-mesh-token")
                    .header("content-type", "application/json")
                    .body(Body::from(r#"{"from":"main/copy.txt","to":"main/dest"}"#))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(conflict.status(), StatusCode::CONFLICT);
        assert_eq!(fs::read(root.join("copy.txt")).unwrap(), b"copy data");

        let moved = app
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/move")
                    .header("X-MeshFiles-Token", "secret-mesh-token")
                    .header("content-type", "application/json")
                    .body(Body::from(r#"{"from":"main/move.txt","to":"main/dest"}"#))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(moved.status(), StatusCode::OK);
        assert!(!root.join("move.txt").exists());
        assert_eq!(fs::read(root.join("dest/move.txt")).unwrap(), b"move data");
    }

    #[tokio::test]
    async fn indexed_list_supports_conditional_304_responses() {
        let dir = tempdir().unwrap();
        let root = dir.path().join("shared");
        let state_dir = dir.path().join("state");
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&state_dir).unwrap();
        fs::write(root.join("photo.jpg"), b"not decoded during listing").unwrap();
        let state = test_state(&root, &state_dir);
        state.indexer.rebuild().await.unwrap();
        let app = build_router(state);
        let first = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri("/list?path=main")
                    .header("X-MeshFiles-Token", "secret-mesh-token")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(first.status(), StatusCode::OK);
        let etag = first.headers().get("etag").unwrap().clone();

        let second = app
            .oneshot(
                Request::builder()
                    .uri("/list?path=main")
                    .header("X-MeshFiles-Token", "secret-mesh-token")
                    .header("If-None-Match", etag)
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(second.status(), StatusCode::NOT_MODIFIED);
    }

    #[tokio::test]
    async fn stale_etag_gets_fresh_listing_and_current_etag_gets_304() {
        let dir = tempdir().unwrap();
        let root = dir.path().join("shared");
        let state_dir = dir.path().join("state");
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&state_dir).unwrap();
        fs::write(root.join("a.jpg"), b"a").unwrap();
        let state = test_state(&root, &state_dir);
        state.indexer.rebuild().await.unwrap();
        let indexer = state.indexer.clone();
        let app = build_router(state);
        let get = |uri: String| {
            let app = app.clone();
            async move {
                app.oneshot(
                    Request::builder()
                        .uri(uri)
                        .header("X-MeshFiles-Token", "secret-mesh-token")
                        .body(Body::empty())
                        .unwrap(),
                )
                .await
                .unwrap()
            }
        };

        let first = get("/list?path=main".into()).await;
        assert_eq!(first.status(), StatusCode::OK);
        let etag = first.headers()["etag"].to_str().unwrap().to_string();

        // `etag=` query parameter (what the Android client sends) also yields 304 with the ETag header.
        let unchanged = get(format!("/list?path=main&etag={}", etag.replace('"', "%22"))).await;
        assert_eq!(unchanged.status(), StatusCode::NOT_MODIFIED);
        assert_eq!(unchanged.headers()["etag"].to_str().unwrap(), etag);

        // Hidden-mode listings have their own ETag, so a visible-only ETag never validates them.
        fs::write(root.join(".secret"), b"s").unwrap();
        indexer.rebuild().await.unwrap();
        let visible = get(format!("/list?path=main&etag={}", etag.replace('"', "%22"))).await;
        assert_eq!(visible.status(), StatusCode::NOT_MODIFIED, "hidden file must not change the visible listing");
        let hidden = get(format!("/list?path=main&hidden=true&etag={}", etag.replace('"', "%22"))).await;
        assert_eq!(hidden.status(), StatusCode::OK);

        // A visible change invalidates the old ETag and returns a new one.
        fs::write(root.join("b.jpg"), b"b").unwrap();
        indexer.rebuild().await.unwrap();
        let changed = get(format!("/list?path=main&etag={}", etag.replace('"', "%22"))).await;
        assert_eq!(changed.status(), StatusCode::OK);
        assert_ne!(changed.headers()["etag"].to_str().unwrap(), etag);
        let body: serde_json::Value =
            serde_json::from_slice(&changed.into_body().collect().await.unwrap().to_bytes()).unwrap();
        assert_eq!(body["total_items"], 2);
    }

    #[tokio::test]
    async fn open_ended_and_suffix_ranges_stream_correct_bytes() {
        let dir = tempdir().unwrap();
        let root = dir.path().join("shared");
        let state_dir = dir.path().join("state");
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&state_dir).unwrap();
        fs::write(root.join("s.bin"), b"0123456789abcdef").unwrap();
        let app = build_router(test_state(&root, &state_dir));

        for (range, expect_hdr, expect_body) in [
            ("bytes=10-", "bytes 10-15/16", &b"abcdef"[..]),
            ("bytes=-4", "bytes 12-15/16", &b"cdef"[..]),
            ("bytes=0-0", "bytes 0-0/16", &b"0"[..]),
        ] {
            let resp = app
                .clone()
                .oneshot(
                    Request::builder()
                        .uri("/file?path=main/s.bin")
                        .header("X-MeshFiles-Token", "secret-mesh-token")
                        .header("Range", range)
                        .body(Body::empty())
                        .unwrap(),
                )
                .await
                .unwrap();
            assert_eq!(resp.status(), StatusCode::PARTIAL_CONTENT, "{range}");
            assert_eq!(resp.headers().get("content-range").unwrap(), expect_hdr);
            let body = resp.into_body().collect().await.unwrap().to_bytes();
            assert_eq!(&body[..], expect_body, "{range}");
        }

        // No Range header: full 200 body with correct length.
        let full = app
            .oneshot(
                Request::builder()
                    .uri("/file?path=main/s.bin")
                    .header("X-MeshFiles-Token", "secret-mesh-token")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(full.status(), StatusCode::OK);
        assert_eq!(full.headers().get("content-length").unwrap(), "16");
        assert_eq!(&full.into_body().collect().await.unwrap().to_bytes()[..], b"0123456789abcdef");
    }

    #[tokio::test]
    async fn search_top_n_is_ordered_and_reports_full_total() {
        let dir = tempdir().unwrap();
        let root = dir.path().join("shared");
        let state_dir = dir.path().join("state");
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&state_dir).unwrap();
        for i in 0..50 {
            fs::write(root.join(format!("report_{i:02}.txt")), b"x").unwrap();
        }
        fs::write(root.join("Report.txt"), b"x").unwrap();
        fs::write(root.join("unrelated.png"), b"x").unwrap();
        let indexer = FileIndexer::new(
            vec![SharedRoot { id: "main".into(), label: "Main".into(), path: root.to_string_lossy().to_string(), read_only: false }],
            &state_dir,
        );
        indexer.rebuild().await.unwrap();

        let mk = |mode, q: &str, limit| SearchQuery {
            q: q.into(), mode, case_sensitive: false, scope: SearchScope::All,
            path_prefix: None, category: None, kind: None, modified_before_ms: None, modified_after_ms: None, modified_preset: None, extensions: Vec::new(), max_depth: None, sort: None, exclude: None, exclude_extensions: Vec::new(), exclude_rules: Vec::new(), no_extension: false, include_hidden: false, limit,
        };

        // Literal, case-insensitive: matches all 51 report files, returns only 5, shortest name first.
        let lit = indexer.search(&mk(SearchMode::Literal, "REPORT", 5)).await.unwrap();
        assert_eq!(lit.total_matches, 51);
        assert_eq!(lit.hits.len(), 5);
        assert_eq!(lit.hits[0].entry.name, "Report.txt");
        assert!(lit.hits.windows(2).all(|w| w[0].score >= w[1].score));
        assert_eq!(lit.hits[0].highlight_spans[0].start, 0);
        assert_eq!(lit.hits[0].highlight_spans[0].end, 6);

        // Regex with anchors.
        let re = indexer.search(&mk(SearchMode::Regex, r"^report_0\d\.txt$", 100)).await.unwrap();
        assert_eq!(re.total_matches, 10);

        // Fuzzy: subsequence match with spans, and non-matches excluded.
        let fz = indexer.search(&mk(SearchMode::Fuzzy, "rpt07", 10)).await.unwrap();
        assert_eq!(fz.hits[0].entry.name, "report_07.txt");
        assert!(!fz.hits[0].highlight_spans.is_empty());
        assert!(fz.hits.iter().all(|h| h.entry.name != "unrelated.png"));

        // Category filter.
        let mut img = mk(SearchMode::Fuzzy, "", 100);
        img.category = Some(crate::types::MediaCategory::Images);
        let imgs = indexer.search(&img).await.unwrap();
        assert_eq!(imgs.total_matches, 1);
    }

    #[test]
    fn engine_start_search_stop_and_restart_on_same_port() {
        let dir = tempdir().unwrap();
        let root = dir.path().join("shared");
        let state = dir.path().join("state");
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&state).unwrap();
        fs::write(root.join("holiday_photo.jpg"), b"x").unwrap();

        // Pick a free port, release it, then reuse it across a restart.
        let port = {
            let l = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
            l.local_addr().unwrap().port()
        };
        let cfg = serde_json::json!({
            "bind_addr": "127.0.0.1", "port": port, "auth_token": "t",
            "device_alias": "phone", "advertised_address": "100.64.0.1",
            "shared_roots": [{"id":"main","label":"Main","path": root}],
            "state_dir": state, "is_rooted": false
        })
        .to_string();

        let engine = MeshFilesEngine::new();
        assert!(!engine.is_server_running());
        assert!(matches!(engine.index_count(), Err(EngineError::IndexNotConfigured)));
        assert!(matches!(
            engine.start_local_server("{not json".into()),
            Err(EngineError::InvalidInput { .. })
        ));

        let addr = engine.start_local_server(cfg.clone()).unwrap();
        assert_eq!(addr, format!("127.0.0.1:{port}"));
        assert!(engine.is_server_running());

        // Wait for the background index build, then search through the engine API.
        let mut found = 0;
        for _ in 0..100 {
            found = engine.index_count().unwrap();
            if found > 0 { break; }
            std::thread::sleep(Duration::from_millis(20));
        }
        assert_eq!(found, 1);
        let q = serde_json::json!({"q":"holiday","mode":"fuzzy","case_sensitive":false,"scope":"all",
            "path_prefix":null,"category":null,"include_hidden":false,"limit":10}).to_string();
        let res: serde_json::Value = serde_json::from_str(&engine.search_local(q).unwrap()).unwrap();
        assert_eq!(res["hits"][0]["entry"]["name"], "holiday_photo.jpg");
        assert!(matches!(
            engine.search_local(r#"{"q":"[","mode":"regex","case_sensitive":false,"scope":"all","path_prefix":null,"category":null,"include_hidden":false,"limit":5}"#.into()),
            Err(EngineError::InvalidInput { .. })
        ));

        // Real HTTP over loopback.
        let ping = std::net::TcpStream::connect(&addr).unwrap();
        drop(ping);

        // Restart on the exact same port must succeed (old socket released first).
        let addr2 = engine.start_local_server(cfg).unwrap();
        assert_eq!(addr2, addr);
        engine.stop_local_server();
        assert!(!engine.is_server_running());
        // Port is free again after stop.
        std::net::TcpListener::bind(&addr).expect("port should be released after stop");
    }

    #[test]
    fn standalone_index_searches_while_server_is_stopped() {
        let dir = tempdir().unwrap();
        let root = dir.path().join("root");
        let state = dir.path().join("state");
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&state).unwrap();
        fs::write(root.join("vacation_photo.jpg"), b"x").unwrap();
        fs::write(root.join("notes.txt"), b"x").unwrap();

        let cfg = serde_json::json!({
            "bind_addr": "127.0.0.1", "port": 0, "auth_token": "t",
            "device_alias": "phone", "advertised_address": "100.64.0.1",
            "shared_roots": [{"id": "main", "label": "Main", "path": root}],
            "state_dir": state, "is_rooted": false
        })
        .to_string();

        let engine = MeshFilesEngine::new();
        assert!(!engine.is_server_running());
        assert!(matches!(engine.index_count(), Err(EngineError::IndexNotConfigured)));

        // Configure + rebuild the standalone indexer; no server is ever started.
        engine.configure_indexer(cfg).unwrap();
        engine.rebuild_index().unwrap();
        let mut found = 0;
        for _ in 0..200 {
            found = engine.index_count().unwrap();
            if found == 2 {
                break;
            }
            std::thread::sleep(Duration::from_millis(20));
        }
        assert_eq!(found, 2);
        assert!(!engine.is_server_running());

        let q = serde_json::json!({"q": "vacation", "mode": "literal", "case_sensitive": false,
            "scope": "all", "path_prefix": null, "category": null,
            "include_hidden": false, "limit": 10})
        .to_string();
        let res: serde_json::Value = serde_json::from_str(&engine.search_local(q).unwrap()).unwrap();
        assert_eq!(res["hits"][0]["entry"]["name"], "vacation_photo.jpg");
        assert_eq!(res["truncated"], false);
    }

    #[test]
    fn engine_local_list_counts_and_mutations() {
        let dir = tempdir().unwrap();
        let root = dir.path().join("root");
        let state = dir.path().join("state");
        fs::create_dir_all(root.join("sub")).unwrap();
        fs::create_dir_all(&state).unwrap();
        fs::write(root.join("photo.jpg"), b"img").unwrap();
        fs::write(root.join("sub/inner.txt"), b"in").unwrap();
        fs::write(root.join(".hidden.txt"), b"hid").unwrap();

        let cfg = serde_json::json!({
            "bind_addr": "127.0.0.1", "port": 0, "auth_token": "t",
            "device_alias": "phone", "advertised_address": "100.64.0.1",
            "shared_roots": [{"id": "main", "label": "Main", "path": root}],
            "state_dir": state, "is_rooted": false
        })
        .to_string();

        let engine = MeshFilesEngine::new();
        engine.configure_indexer(cfg).unwrap();
        // Wait for the background index build (photo, sub, inner, hidden = 4).
        let mut found = 0;
        for _ in 0..100 {
            found = engine.index_count().unwrap();
            if found == 4 {
                break;
            }
            std::thread::sleep(Duration::from_millis(20));
        }
        assert_eq!(found, 4);

        let list = |path: &str, hidden: bool, counts: bool| {
            serde_json::from_str::<serde_json::Value>(
                &engine.list_local(path.into(), hidden, counts).unwrap(),
            )
            .unwrap()
        };
        let names = |v: &serde_json::Value| -> Vec<String> {
            v["entries"].as_array().unwrap().iter().map(|e| e["name"].as_str().unwrap().to_string()).collect()
        };

        // Roots listing, with counts: visible = photo + sub, total adds .hidden.txt.
        let roots = list("", false, true);
        assert_eq!(names(&roots), vec!["Main".to_string()]);
        assert_eq!(roots["entries"][0]["child_count"], 2);
        assert_eq!(roots["entries"][0]["total_child_count"], 3);

        // Folder listing without hidden entries; sub carries its count.
        let main = list("main", false, true);
        assert_eq!(names(&main), vec!["sub".to_string(), "photo.jpg".to_string()]);
        assert_eq!(main["entries"][0]["child_count"], 1);

        // Hidden included on request; without counts, child_count is null.
        let with_hidden = list("main", true, false);
        assert!(names(&with_hidden).iter().any(|n| n == ".hidden.txt"));
        assert!(with_hidden["entries"][0]["child_count"].is_null());

        // Batch folder counts.
        let counts: serde_json::Value = serde_json::from_str(
            &engine.folder_child_counts(r#"["main","main/sub"]"#.into(), false).unwrap(),
        )
        .unwrap();
        assert_eq!(counts["main"], 2);
        assert_eq!(counts["main/sub"], 1);

        // Mutations are live on disk and in subsequent listings.
        let created: serde_json::Value =
            serde_json::from_str(&engine.create_local_folder("main".into(), "newdir".into()).unwrap()).unwrap();
        assert_eq!(created["path"], "main/newdir");
        assert!(root.join("newdir").is_dir());

        let renamed: serde_json::Value = serde_json::from_str(
            &engine.rename_local("main/photo.jpg".into(), "main/photo2.jpg".into()).unwrap(),
        )
        .unwrap();
        assert_eq!(renamed["path"], "main/photo2.jpg");
        assert!(root.join("photo2.jpg").exists() && !root.join("photo.jpg").exists());

        let copied: serde_json::Value =
            serde_json::from_str(&engine.copy_local("main/photo2.jpg".into(), "main/sub".into()).unwrap()).unwrap();
        assert_eq!(copied["path"], "main/sub/photo2.jpg");
        assert_eq!(fs::read(root.join("sub/photo2.jpg")).unwrap(), b"img");

        let moved: serde_json::Value =
            serde_json::from_str(&engine.move_local("main/sub/photo2.jpg".into(), "main/newdir".into()).unwrap()).unwrap();
        assert_eq!(moved["path"], "main/newdir/photo2.jpg");
        assert!(root.join("newdir/photo2.jpg").exists() && !root.join("sub/photo2.jpg").exists());

        engine.delete_local("main/.hidden.txt".into()).unwrap();
        assert!(!root.join(".hidden.txt").exists());
        // The shared root itself is immutable.
        assert!(engine.delete_local("main".into()).is_err());
        assert!(engine.rename_local("main".into(), "other".into()).is_err());

        // Live listing reflects every mutation immediately (no index wait).
        let after = list("main", false, false);
        let mut got = names(&after);
        got.sort();
        assert_eq!(got, vec!["newdir", "photo2.jpg", "sub"]);

        // Resolve + storage stats.
        let resolved = engine.resolve_local_path("main/photo2.jpg".into()).unwrap();
        assert!(resolved.ends_with("photo2.jpg"), "{resolved}");
        assert!(engine.resolve_local_path("main/missing.jpg".into()).is_err());
        assert!(engine.resolve_local_path("main/../secret".into()).is_err());

        let stats: serde_json::Value =
            serde_json::from_str(&engine.storage_stats().unwrap()).unwrap();
        assert!(stats["total"].as_u64().unwrap() > 0);
        assert!(stats["used"].as_u64().unwrap() <= stats["total"].as_u64().unwrap());
    }

    #[test]
    fn engine_list_local_deduplicates_overlapping_roots() {
        let dir = tempdir().unwrap();
        let internal = dir.path().join("internal");
        let dcim = internal.join("DCIM");
        let downloads = internal.join("Download");
        let state = dir.path().join("state");
        fs::create_dir_all(&dcim).unwrap();
        fs::create_dir_all(&downloads).unwrap();
        fs::create_dir_all(&state).unwrap();

        let cfg = serde_json::json!({
            "bind_addr": "127.0.0.1", "port": 0, "auth_token": "t",
            "device_alias": "phone", "advertised_address": "100.64.0.1",
            "shared_roots": [
                {"id": "dcim", "label": "DCIM", "path": dcim},
                {"id": "internal", "label": "Internal Storage", "path": internal},
                {"id": "downloads", "label": "Downloads", "path": downloads}
            ],
            "state_dir": state, "is_rooted": false
        })
        .to_string();

        let engine = MeshFilesEngine::new();
        engine.configure_indexer(cfg).unwrap();
        let root_json: serde_json::Value =
            serde_json::from_str(&engine.list_local("".into(), false, false).unwrap()).unwrap();
        let ids: Vec<&str> = root_json["entries"]
            .as_array()
            .unwrap()
            .iter()
            .map(|e| e["path"].as_str().unwrap())
            .collect();
        assert_eq!(ids, vec!["internal"]);
    }

    #[tokio::test]
    async fn search_endpoint_filters_by_entry_type_and_modified_date() {
        let dir = tempdir().unwrap();
        let root = dir.path().join("shared");
        let state_dir = dir.path().join("state");
        fs::create_dir_all(root.join("folder_a")).unwrap();
        fs::create_dir_all(&state_dir).unwrap();
        fs::write(root.join("folder_a/bundle.zip"), b"zip").unwrap();
        fs::write(root.join("installer.apk"), b"apk").unwrap();

        let state = test_state(&root, &state_dir);
        state.indexer.rebuild().await.unwrap();
        let app = build_router(state);

        let run_get = |uri: &str| {
            let app = app.clone();
            let uri = uri.to_string();
            async move {
                let resp = app
                    .oneshot(
                        Request::builder()
                            .uri(&uri)
                            .header("X-MeshFiles-Token", "secret-mesh-token")
                            .body(Body::empty())
                            .unwrap(),
                    )
                    .await
                    .unwrap();
                assert_eq!(resp.status(), StatusCode::OK, "{uri}");
                serde_json::from_slice::<serde_json::Value>(
                    &resp.into_body().collect().await.unwrap().to_bytes(),
                )
                .unwrap()
            }
        };

        let folders = run_get("/search?type=folders").await;
        assert_eq!(folders["total_matches"], 1);
        assert_eq!(folders["hits"][0]["entry"]["name"], "folder_a");

        let files = run_get("/search?type=files").await;
        assert_eq!(files["total_matches"], 2);

        let archives = run_get("/search?type=archives").await;
        assert_eq!(archives["total_matches"], 1);
        assert_eq!(archives["hits"][0]["entry"]["name"], "bundle.zip");

        let apks = run_get("/search?type=apks").await;
        assert_eq!(apks["total_matches"], 1);
        assert_eq!(apks["hits"][0]["entry"]["name"], "installer.apk");

        let future_after = run_get("/search?after=4102444800000").await;
        assert_eq!(future_after["total_matches"], 0);

        let future_before = run_get("/search?before=4102444800000").await;
        assert_eq!(future_before["total_matches"], 3);

        let recent = run_get("/search?modified=last_24_hours").await;
        assert_eq!(recent["total_matches"], 3);
    }

    #[test]
    fn search_local_accepts_last_24_hours_and_reflects_moves_deletes_and_dir_sizes() {
        let dir = tempdir().unwrap();
        let root = dir.path().join("root");
        let state = dir.path().join("state");
        fs::create_dir_all(root.join("src_dir")).unwrap();
        fs::create_dir_all(root.join("dest_dir")).unwrap();
        fs::create_dir_all(&state).unwrap();
        fs::write(root.join("src_dir/big.bin"), vec![1u8; 4096]).unwrap();
        fs::write(root.join("dest_dir/small.bin"), vec![2u8; 16]).unwrap();

        let cfg = serde_json::json!({
            "bind_addr": "127.0.0.1", "port": 0, "auth_token": "t",
            "device_alias": "phone", "advertised_address": "100.64.0.1",
            "shared_roots": [{"id": "main", "label": "Main", "path": root}],
            "state_dir": state, "is_rooted": false
        })
        .to_string();

        let engine = MeshFilesEngine::new();
        engine.configure_indexer(cfg).unwrap();
        for _ in 0..100 {
            if engine.index_count().unwrap_or(0) >= 4 {
                break;
            }
            std::thread::sleep(Duration::from_millis(20));
        }

        // Folder sizes are populated for sorting folders by size.
        let listed: serde_json::Value =
            serde_json::from_str(&engine.list_local("main".into(), false, false).unwrap()).unwrap();
        let entries = listed["entries"].as_array().unwrap();
        let src_sz = entries.iter().find(|e| e["name"] == "src_dir").unwrap()["size_bytes"].as_u64().unwrap();
        let dst_sz = entries.iter().find(|e| e["name"] == "dest_dir").unwrap()["size_bytes"].as_u64().unwrap();
        assert_eq!(src_sz, 4096);
        assert_eq!(dst_sz, 16);

        // `last_24_hours` / `last_7_days` / `last_30_days` deserialize cleanly.
        for preset in ["last_24_hours", "last_7_days", "last_30_days"] {
            let q = serde_json::json!({
                "q": "big", "mode": "regex", "case_sensitive": false, "scope": "all",
                "path_prefix": null, "category": null, "kind": null,
                "modified_before_ms": null, "modified_after_ms": null,
                "modified_preset": preset, "include_hidden": false, "limit": 20
            })
            .to_string();
            let res: serde_json::Value = serde_json::from_str(&engine.search_local(q).unwrap()).unwrap();
            assert_eq!(res["total_matches"], 1, "preset={preset}");
        }

        // Moving and deleting immediately update the in-memory search index.
        engine.move_local("main/src_dir/big.bin".into(), "main/dest_dir".into()).unwrap();
        let moved_q = serde_json::json!({
            "q": "big", "mode": "literal", "case_sensitive": false, "scope": "all",
            "path_prefix": null, "category": null, "kind": null,
            "modified_before_ms": null, "modified_after_ms": null,
            "modified_preset": null, "include_hidden": false, "limit": 20
        })
        .to_string();
        let after_move: serde_json::Value =
            serde_json::from_str(&engine.search_local(moved_q.clone()).unwrap()).unwrap();
        assert_eq!(after_move["hits"][0]["entry"]["path"], "main/dest_dir/big.bin");

        engine.delete_local("main/dest_dir/big.bin".into()).unwrap();
        let after_del: serde_json::Value =
            serde_json::from_str(&engine.search_local(moved_q).unwrap()).unwrap();
        assert_eq!(after_del["total_matches"], 0);
    }

    #[test]
    fn protected_os_paths_block_subfolders_recursively() {
        use crate::security::is_protected_os_root_path;
        assert!(is_protected_os_root_path("root"));
        assert!(is_protected_os_root_path("root/system"));
        assert!(is_protected_os_root_path("root/system/bin"));
        assert!(is_protected_os_root_path("root/system/build.prop"));
        assert!(is_protected_os_root_path("root/vendor/lib/libfoo.so"));
        assert!(is_protected_os_root_path("root/etc/hosts"));
        assert!(is_protected_os_root_path("root/proc/1/mem"));
        assert!(is_protected_os_root_path("root/data"));
        assert!(is_protected_os_root_path("root/sdcard"));
        assert!(!is_protected_os_root_path("root/data/local/tmp/test.txt"));
        assert!(!is_protected_os_root_path("internal/Download/test.txt"));
    }

    #[test]
    fn start_local_server_strips_root_and_su_without_explicit_opt_in() {
        let dir = tempdir().unwrap();
        let shared = dir.path().join("shared");
        let state = dir.path().join("state");
        fs::create_dir_all(&shared).unwrap();
        fs::create_dir_all(&state).unwrap();
        fs::write(shared.join("ok.txt"), b"hello").unwrap();

        let port = {
            let l = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
            l.local_addr().unwrap().port()
        };
        let cfg = serde_json::json!({
            "bind_addr": "127.0.0.1", "port": port, "auth_token": "tok",
            "device_alias": "phone", "advertised_address": "100.64.0.1",
            "shared_roots": [
                {"id": "main", "label": "Main", "path": shared},
                {"id": "root", "label": "/", "path": "/"}
            ],
            "state_dir": state, "is_rooted": true, "allow_root_su": true
        })
        .to_string();

        let engine = MeshFilesEngine::new();
        let addr = engine.start_local_server(cfg).unwrap();
        engine.runtime.block_on(async {
            let client = reqwest::Client::new();
            let list_root = client
                .get(format!("http://{addr}/list?path=root"))
                .header("X-MeshFiles-Token", "tok")
                .send()
                .await
                .unwrap();
            assert_eq!(list_root.status(), StatusCode::NOT_FOUND);
            let list_top: serde_json::Value = client
                .get(format!("http://{addr}/list"))
                .header("X-MeshFiles-Token", "tok")
                .send()
                .await
                .unwrap()
                .json()
                .await
                .unwrap();
            let ids: Vec<&str> = list_top["entries"]
                .as_array()
                .unwrap()
                .iter()
                .map(|e| e["path"].as_str().unwrap())
                .collect();
            assert_eq!(ids, vec!["main"]);
        });
        engine.stop_local_server();
    }

    #[tokio::test]
    async fn server_search_filters_out_unshared_roots() {
        let dir = tempdir().unwrap();
        let shared = dir.path().join("shared");
        let secret = dir.path().join("secret");
        let state_dir = dir.path().join("state");
        fs::create_dir_all(&shared).unwrap();
        fs::create_dir_all(&secret).unwrap();
        fs::create_dir_all(&state_dir).unwrap();
        fs::write(shared.join("findme_ok.txt"), b"ok").unwrap();
        fs::write(secret.join("findme_no.txt"), b"no").unwrap();

        let all_roots = vec![
            SharedRoot { id: "main".into(), label: "Main".into(), path: shared.to_string_lossy().to_string(), read_only: false },
            SharedRoot { id: "private".into(), label: "Private".into(), path: secret.to_string_lossy().to_string(), read_only: false },
        ];
        let indexer = FileIndexer::new(all_roots, &state_dir);
        indexer.rebuild().await.unwrap();

        let public_roots = vec![
            SharedRoot { id: "main".into(), label: "Main".into(), path: shared.to_string_lossy().to_string(), read_only: false },
        ];
        let state = AppState {
            config: Arc::new(ServerConfig {
                bind_addr: "127.0.0.1".into(),
                port: 0,
                auth_token: "tok".into(),
                device_alias: "phone".into(),
                advertised_address: "100.64.0.1".into(),
                shared_roots: public_roots,
                state_dir: state_dir.to_string_lossy().to_string(),
                is_rooted: false,
                allow_root_su: false,
                share_root_with_peers: false,
                allow_non_tailscale_lan: false,
                max_index_entries: None,
                excluded_paths: Vec::new(),
            }),
            indexer,
            root_su: None,
            started_at: Instant::now(),
        };
        let app = build_router(state);
        let resp = app
            .oneshot(
                Request::builder()
                    .uri("/search?q=findme&mode=literal")
                    .header("X-MeshFiles-Token", "tok")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);
        let body: serde_json::Value =
            serde_json::from_slice(&resp.into_body().collect().await.unwrap().to_bytes()).unwrap();
        assert_eq!(body["total_matches"], 1);
        assert_eq!(body["hits"][0]["entry"]["path"], "main/findme_ok.txt");
    }

    #[tokio::test]
    async fn tailscale_middleware_rejects_lan_clients_and_allows_tailscale_and_loopback() {
        use axum::extract::ConnectInfo;
        use std::net::IpAddr;
        use crate::server::is_allowed_client_ip;

        for ok in ["127.0.0.1", "100.64.0.1", "100.127.255.254", "::1", "fd7a:115c:a1e0::1", "::ffff:100.100.100.100"] {
            assert!(is_allowed_client_ip(ok.parse::<IpAddr>().unwrap()), "expected allowed: {ok}");
        }
        for bad in ["192.168.1.50", "10.0.0.5", "100.63.255.255", "100.128.0.1", "8.8.8.8", "::ffff:192.168.1.5"] {
            assert!(!is_allowed_client_ip(bad.parse::<IpAddr>().unwrap()), "expected rejected: {bad}");
        }

        let dir = tempdir().unwrap();
        let app = build_router(test_state(dir.path(), dir.path()));

        let mut lan_req = Request::builder().uri("/ping").body(Body::empty()).unwrap();
        lan_req.extensions_mut().insert(ConnectInfo("192.168.1.50:55555".parse::<SocketAddr>().unwrap()));
        let lan_resp = app.clone().oneshot(lan_req).await.unwrap();
        assert_eq!(lan_resp.status(), StatusCode::FORBIDDEN);

        let mut ts_req = Request::builder().uri("/ping").body(Body::empty()).unwrap();
        ts_req.extensions_mut().insert(ConnectInfo("100.101.102.103:55555".parse::<SocketAddr>().unwrap()));
        let ts_resp = app.oneshot(ts_req).await.unwrap();
        assert_eq!(ts_resp.status(), StatusCode::OK);
    }

    #[tokio::test]
    async fn read_only_root_allows_reads_and_blocks_remote_mutations() {
        let dir = tempdir().unwrap();
        let ro_dir = dir.path().join("ro");
        let rw_dir = dir.path().join("rw");
        let state_dir = dir.path().join("state");
        fs::create_dir_all(&ro_dir).unwrap();
        fs::create_dir_all(&rw_dir).unwrap();
        fs::create_dir_all(&state_dir).unwrap();
        fs::write(ro_dir.join("note.txt"), b"immutable").unwrap();

        let roots = vec![
            SharedRoot { id: "ro".into(), label: "Archive".into(), path: ro_dir.to_string_lossy().to_string(), read_only: true },
            SharedRoot { id: "rw".into(), label: "Work".into(), path: rw_dir.to_string_lossy().to_string(), read_only: false },
        ];
        let state = AppState {
            config: Arc::new(ServerConfig {
                bind_addr: "127.0.0.1".into(),
                port: 0,
                auth_token: "tok".into(),
                device_alias: "node".into(),
                advertised_address: "100.64.0.1".into(),
                shared_roots: roots.clone(),
                state_dir: state_dir.to_string_lossy().to_string(),
                is_rooted: false,
                allow_root_su: false,
                share_root_with_peers: false,
                allow_non_tailscale_lan: false,
                max_index_entries: None,
                excluded_paths: Vec::new(),
            }),
            indexer: FileIndexer::new(roots, &state_dir),
            root_su: None,
            started_at: Instant::now(),
        };
        let app = build_router(state);

        // Reads succeed.
        let read = app
            .clone()
            .oneshot(Request::builder().uri("/file?path=ro/note.txt").header("X-MeshFiles-Token", "tok").body(Body::empty()).unwrap())
            .await
            .unwrap();
        assert_eq!(read.status(), StatusCode::OK);

        // Copying FROM read-only INTO writable succeeds.
        let copy_out = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/copy")
                    .header("X-MeshFiles-Token", "tok")
                    .header("content-type", "application/json")
                    .body(Body::from(r#"{"from":"ro/note.txt","to":"rw"}"#))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(copy_out.status(), StatusCode::OK);
        assert_eq!(fs::read(rw_dir.join("note.txt")).unwrap(), b"immutable");

        // All mutations targeting the read-only root return 403.
        for req in [
            Request::builder().method("POST").uri("/mkdir?path=ro/new").header("X-MeshFiles-Token", "tok").body(Body::empty()).unwrap(),
            Request::builder().method("DELETE").uri("/delete?path=ro/note.txt").header("X-MeshFiles-Token", "tok").body(Body::empty()).unwrap(),
            Request::builder().method("PUT").uri("/upload?path=ro/up.txt").header("X-MeshFiles-Token", "tok").body(Body::from("x")).unwrap(),
            Request::builder().method("POST").uri("/rename").header("X-MeshFiles-Token", "tok").header("content-type", "application/json").body(Body::from(r#"{"from":"ro/note.txt","to":"ro/renamed.txt"}"#)).unwrap(),
            Request::builder().method("POST").uri("/move").header("X-MeshFiles-Token", "tok").header("content-type", "application/json").body(Body::from(r#"{"from":"ro/note.txt","to":"rw"}"#)).unwrap(),
        ] {
            let resp = app.clone().oneshot(req).await.unwrap();
            assert_eq!(resp.status(), StatusCode::FORBIDDEN);
        }
        assert!(ro_dir.join("note.txt").exists());
    }
}
