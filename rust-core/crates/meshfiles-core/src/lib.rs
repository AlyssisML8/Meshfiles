pub mod cache;
pub mod client;
pub mod error;
pub mod indexer;
pub mod pairing;
pub mod prefetch;
pub mod security;
pub mod server;
pub mod types;

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::{Duration, Instant};

use tokio::runtime::Runtime;
use tokio::sync::oneshot;

use crate::error::MeshError;
use crate::indexer::FileIndexer;
use crate::server::{build_router, AppState};
use crate::types::ServerConfig;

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

pub async fn start_server(config: ServerConfig) -> error::Result<RunningServer> {
    let indexer = FileIndexer::new(config.shared_roots.clone(), &config.state_dir);
    let _ = indexer.load_snapshot().await;
    let idx_bg = indexer.clone();
    tokio::spawn(async move {
        let _ = idx_bg.rebuild().await;
    });
    start_server_with_indexer(config, indexer).await
}

/// Starts serving `config` on an existing indexer without loading or rebuilding
/// it: the caller owns the indexer's lifecycle and may already be searching it.
async fn start_server_with_indexer(
    config: ServerConfig,
    indexer: FileIndexer,
) -> error::Result<RunningServer> {
    let addr: SocketAddr = format!("{}:{}", config.bind_addr, config.port)
        .parse()
        .map_err(|e| MeshError::Server(format!("invalid bind address: {e}")))?;
    let listener = tokio::net::TcpListener::bind(addr).await?;
    let local_addr = listener.local_addr()?;

    let state = AppState {
        config: Arc::new(config),
        indexer: indexer.clone(),
        started_at: Instant::now(),
    };
    let app = build_router(state);
    let (tx, rx) = oneshot::channel::<()>();

    let task = tokio::spawn(async move {
        let _ = axum::serve(listener, app)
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
    /// Indexer used by local search/index calls independently of the HTTP
    /// server. Clones of it share one index, and starting the server with the
    /// same config reuses this exact indexer instead of building a second one.
    shared_indexer: std::sync::Mutex<Option<Arc<FileIndexer>>>,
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
        let mut guard = self.server.lock().map_err(|e| EngineError::Failed { reason: e.to_string() })?;
        if let Some(mut old) = guard.take() {
            self.runtime.block_on(old.stop_and_wait());
        }
        let indexer = self.ensure_shared_indexer(&cfg)?;
        let srv = self.runtime.block_on(start_server_with_indexer(cfg, (*indexer).clone()))?;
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

    /// Runs a search against the shared local index. `query_json` is a serialized
    /// `SearchQuery`; the result is a serialized `SearchResponse`.
    pub fn search_local(&self, query_json: String) -> Result<String, EngineError> {
        let query: crate::types::SearchQuery = serde_json::from_str(&query_json)
            .map_err(|e| EngineError::InvalidInput { reason: e.to_string() })?;
        let indexer = self.shared_indexer()?;
        let res = self.runtime.block_on(indexer.search(&query))?;
        serde_json::to_string(&res).map_err(|e| EngineError::Failed { reason: e.to_string() })
    }
}

impl MeshFilesEngine {
    /// Returns the standalone indexer for `cfg`, creating it (and starting its
    /// snapshot load + background rebuild) when none exists or the configured
    /// roots/state directory changed.
    fn ensure_shared_indexer(&self, cfg: &ServerConfig) -> Result<Arc<FileIndexer>, EngineError> {
        let mut guard = self
            .shared_indexer
            .lock()
            .map_err(|e| EngineError::Failed { reason: e.to_string() })?;
        if let Some(existing) = &*guard {
            if existing.roots() == cfg.shared_roots
                && existing.state_dir() == std::path::PathBuf::from(&cfg.state_dir)
            {
                return Ok(existing.clone());
            }
        }
        let indexer = Arc::new(FileIndexer::new(cfg.shared_roots.clone(), &cfg.state_dir));
        *guard = Some(indexer.clone());
        let idx_bg = indexer.clone();
        self.runtime.spawn(async move {
            let _ = idx_bg.load_snapshot().await;
            let _ = idx_bg.rebuild().await;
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
            }),
            indexer: FileIndexer::new(roots, state_dir),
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
                include_hidden: false,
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
                include_hidden: false,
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
                include_hidden: true,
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
            vec![SharedRoot { id: "main".into(), label: "Main".into(), path: root.to_string_lossy().to_string() }],
            &state_dir,
        );
        indexer.rebuild().await.unwrap();

        let mk = |mode, q: &str, limit| SearchQuery {
            q: q.into(), mode, case_sensitive: false, scope: SearchScope::All,
            path_prefix: None, category: None, include_hidden: false, limit,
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
}
