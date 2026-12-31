use std::fs;
use std::io::SeekFrom;
use std::io::Cursor;
use std::path::Path;
use std::sync::Arc;
use std::time::{Instant, UNIX_EPOCH};

use std::net::{IpAddr, SocketAddr};

use axum::body::Body;
use axum::extract::{ConnectInfo, Query, Request, State};
use axum::http::{header, HeaderMap, HeaderValue, StatusCode};
use axum::middleware::{self, Next};
use axum::response::{IntoResponse, Response};
use axum::routing::{delete, get, post, put};
use futures_util::StreamExt;
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio_util::io::ReaderStream;
use axum::{Json, Router};
use serde::{Deserialize, Serialize};

use crate::error::MeshError;
use crate::indexer::FileIndexer;
use crate::list_live_directory;
use crate::archive::{archive_op_with_su, openable_archive_path, extract_single_entry, ArchiveRequest};
use crate::root_su::RootSu;
use crate::security::{
    is_protected_os_root_path, is_virtual_kernel_path, resolve_confined_path,
    resolve_confined_path_with_su, sanitize_virtual_path, verify_token,
};
use crate::types::{
    FileEntry, FileKind, HealthResponse, MediaCategory, ModifiedDatePreset,
    SearchMode, SearchQuery, SearchScope, ServerConfig,
};

#[derive(Clone)]
pub struct AppState {
    pub config: Arc<ServerConfig>,
    pub indexer: FileIndexer,
    pub root_su: Option<Arc<RootSu>>,
    pub started_at: Instant,
}

#[derive(Debug, Deserialize)]
struct PathQuery {
    path: String,
}

#[derive(Debug, Deserialize)]
struct ListQuery {
    path: Option<String>,
    etag: Option<String>,
    hidden: Option<bool>,
}

#[derive(Debug, Deserialize)]
struct SearchParams {
    q: Option<String>,
    mode: Option<String>,
    case: Option<bool>,
    scope: Option<String>,
    path: Option<String>,
    #[serde(rename = "type")]
    category: Option<String>,
    kind: Option<String>,
    #[serde(alias = "beforeEpochMs", alias = "before_epoch_ms", alias = "modified_before_ms")]
    before: Option<i64>,
    #[serde(alias = "afterEpochMs", alias = "after_epoch_ms", alias = "modified_after_ms")]
    after: Option<i64>,
    #[serde(alias = "modified_preset")]
    modified: Option<String>,
    ext: Option<String>,
    max_depth: Option<usize>,
    sort: Option<String>,
    exclude: Option<String>,
    exclude_ext: Option<String>,
    exclude_rules: Option<String>,
    no_ext: Option<bool>,
    hidden: Option<bool>,
    limit: Option<usize>,
}

#[derive(Debug, Deserialize)]
struct RenameBody {
    from: String,
    to: String,
}

#[derive(Debug, Serialize)]
struct ApiError {
    error: String,
    code: String,
}

pub fn build_router(state: AppState) -> Router {
    Router::new()
        .route("/ping", get(ping_handler))
        .route("/health", get(health_handler))
        .route("/list", get(list_handler))
        .route("/stat", get(stat_handler))
        .route("/file", get(file_handler))
        .route("/thumb", get(thumb_handler))
        .route("/search", get(search_handler))
        .route("/index/snapshot", get(snapshot_handler))
        .route("/index/rebuild", post(rebuild_handler))
        .route("/mkdir", post(mkdir_handler))
        .route("/rename", post(rename_handler))
        .route("/copy", post(copy_handler))
        .route("/move", post(move_handler))
        .route("/delete", delete(delete_handler))
        .route("/upload", put(upload_handler))
        .route("/archive", post(archive_handler))
        .route("/duplicates", post(duplicates_handler))
        .route("/archive/entry", get(archive_entry_handler))
        .layer(middleware::from_fn_with_state(state.clone(), tailscale_only_middleware))
        .with_state(state)
}

/// Returns true for loopback, Tailscale IPv4 CGNAT (100.64.0.0/10),
/// Tailscale IPv6 ULA (fd7a:115c:a1e0::/48), and IPv4-mapped forms of those.
pub fn is_allowed_client_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => {
            if v4.is_loopback() {
                return true;
            }
            let o = v4.octets();
            o[0] == 100 && (64..=127).contains(&o[1])
        }
        IpAddr::V6(v6) => {
            if v6.is_loopback() {
                return true;
            }
            if let Some(mapped) = v6.to_ipv4_mapped() {
                return is_allowed_client_ip(IpAddr::V4(mapped));
            }
            let s = v6.segments();
            s[0] == 0xfd7a && s[1] == 0x115c && s[2] == 0xa1e0
        }
    }
}

async fn tailscale_only_middleware(
    State(state): State<AppState>,
    req: Request,
    next: Next,
) -> Response {
    if !state.config.allow_non_tailscale_lan {
        if let Some(ConnectInfo(addr)) = req.extensions().get::<ConnectInfo<SocketAddr>>() {
            if !is_allowed_client_ip(addr.ip()) {
                return api_err(
                    StatusCode::FORBIDDEN,
                    "non_tailscale_client",
                    "only Tailscale or loopback clients are allowed",
                );
            }
        }
    }
    next.run(req).await
}

fn require_auth(state: &AppState, headers: &HeaderMap) -> Result<(), Response> {
    let x_token = headers.get("X-MeshFiles-Token").and_then(|v| v.to_str().ok());
    let auth = headers.get(header::AUTHORIZATION).and_then(|v| v.to_str().ok());
    if verify_token(&state.config.auth_token, x_token, auth) {
        Ok(())
    } else {
        Err(api_err(StatusCode::UNAUTHORIZED, "unauthorized", "invalid or missing auth token"))
    }
}

fn api_err(status: StatusCode, code: &str, message: impl Into<String>) -> Response {
    (
        status,
        Json(ApiError {
            code: code.to_string(),
            error: message.into(),
        }),
    )
        .into_response()
}

fn map_mesh_err(err: MeshError) -> Response {
    match err {
        MeshError::Unauthorized => api_err(StatusCode::UNAUTHORIZED, "unauthorized", err.to_string()),
        MeshError::InvalidPath(_) | MeshError::InvalidRegex(_) => {
            api_err(StatusCode::BAD_REQUEST, "bad_request", err.to_string())
        }
        MeshError::PathEscape => api_err(StatusCode::FORBIDDEN, "path_escape", err.to_string()),
        MeshError::NotFound(_) => api_err(StatusCode::NOT_FOUND, "not_found", err.to_string()),
        MeshError::AlreadyExists(_) => {
            api_err(StatusCode::CONFLICT, "destination_exists", err.to_string())
        }
        MeshError::ReadOnly(_) => api_err(StatusCode::FORBIDDEN, "read_only", err.to_string()),
        MeshError::RangeNotSatisfiable => {
            api_err(StatusCode::RANGE_NOT_SATISFIABLE, "range_error", err.to_string())
        }
        _ => api_err(StatusCode::INTERNAL_SERVER_ERROR, "internal_error", err.to_string()),
    }
}

async fn ping_handler() -> &'static str {
    "ok"
}

async fn health_handler(State(state): State<AppState>, headers: HeaderMap) -> Response {
    if let Err(resp) = require_auth(&state, &headers) {
        return resp;
    }
    let (used, total) = state
        .config
        .shared_roots
        .iter()
        .find(|r| r.id != "root" && r.path != "/")
        .or_else(|| state.config.shared_roots.first())
        .map(|r| disk_usage(Path::new(&r.path)))
        .unwrap_or((0, 0));
    Json(HealthResponse {
        alias: state.config.device_alias.clone(),
        address: state.config.advertised_address.clone(),
        storage_used_bytes: used,
        storage_total_bytes: total,
        index_count: state.indexer.count().await,
        index_version: state.indexer.version(),
        truncated: state.indexer.is_truncated(),
        uptime_secs: state.started_at.elapsed().as_secs(),
        is_rooted: state.config.is_rooted,
    })
    .into_response()
}

async fn list_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<ListQuery>,
) -> Response {
    let started = Instant::now();
    if let Err(resp) = require_auth(&state, &headers) {
        return resp;
    }
    let include_hidden = q.hidden.unwrap_or(false);
    let raw_path = match sanitize_virtual_path(q.path.as_deref().unwrap_or_default()) {
        Ok(path) => path,
        Err(e) => return map_mesh_err(e),
    };

    if !raw_path.is_empty() {
        let root_id = raw_path.split('/').next().unwrap_or(&raw_path);
        if !state.config.shared_roots.iter().any(|root| root.id == root_id) {
            return api_err(StatusCode::NOT_FOUND, "not_found", "unknown shared root");
        }
        if !include_hidden && raw_path.split('/').any(|segment| segment.starts_with('.')) {
            return api_err(StatusCode::NOT_FOUND, "not_found", "folder not found");
        }
    }

    let canonical_roots = state.indexer.canonical_roots();
    let resp = match list_live_directory(
        &state.config.shared_roots,
        &canonical_roots,
        Some(&state.indexer),
        state.root_su.as_deref(),
        &raw_path,
        include_hidden,
        true,
    )
    .await
    {
        Ok(r) => r,
        Err(e) => return map_mesh_err(e),
    };

    if !raw_path.is_empty() {
        if let Some((vis, tot)) = state.indexer.child_counts_for(&raw_path).await {
            let expected = if include_hidden { tot } else { vis };
            if expected != resp.entries.len() as u64 {
                state.indexer.rebuild_in_background();
            }
        }
    }

    if is_not_modified(q.etag.as_deref(), &headers, &resp.etag) {
        tracing::debug!(target: "meshfiles::browse", elapsed_ms = started.elapsed().as_millis(), outcome = "not_modified", path = %raw_path, "directory listing");
        return (StatusCode::NOT_MODIFIED, [(header::ETAG, resp.etag)]).into_response();
    }
    tracing::debug!(target: "meshfiles::browse", elapsed_ms = started.elapsed().as_millis(), outcome = "updated", entry_count = resp.entries.len(), path = %raw_path, "directory listing");

    ([(header::ETAG, resp.etag.clone())], Json(resp)).into_response()
}

async fn stat_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<PathQuery>,
) -> Response {
    if let Err(resp) = require_auth(&state, &headers) {
        return resp;
    }
    let (_, fs_path, virtual_path) =
        match resolve_confined_path_with_su(&state.config.shared_roots, &q.path, true, state.root_su.as_deref()) {
            Ok(v) => v,
            Err(e) => return map_mesh_err(e),
        };
    if let Ok(meta) = fs::symlink_metadata(&fs_path) {
        let name = fs_path
            .file_name()
            .map(|n| n.to_string_lossy().to_string())
            .unwrap_or_else(|| virtual_path.clone());
        let hidden = name.starts_with('.');
        return Json(build_entry(&fs_path, &meta, name, virtual_path, hidden)).into_response();
    }
    if let Some(su) = &state.root_su {
        return match su.stat_entry(&fs_path, &virtual_path) {
            Ok(entry) => Json(entry).into_response(),
            Err(e) => map_mesh_err(e),
        };
    }
    api_err(StatusCode::NOT_FOUND, "not_found", "entry not found")
}

async fn file_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<PathQuery>,
) -> Response {
    if let Err(resp) = require_auth(&state, &headers) {
        return resp;
    }
    let (_, resolved_path, _) =
        match resolve_confined_path_with_su(&state.config.shared_roots, &q.path, true, state.root_su.as_deref()) {
            Ok(v) => v,
            Err(e) => return map_mesh_err(e),
        };
    if is_virtual_kernel_path(&resolved_path) {
        return api_err(StatusCode::BAD_REQUEST, "virtual_file", "virtual kernel files cannot be streamed");
    }
    let fs_path = match fs::metadata(&resolved_path) {
        Ok(meta) => {
            if !meta.is_file() {
                return api_err(StatusCode::BAD_REQUEST, "not_file", "path is not a file");
            }
            if tokio::fs::File::open(&resolved_path).await.is_ok() {
                resolved_path.clone()
            } else if let Some(su) = &state.root_su {
                match su.stage_regular_file(&resolved_path) {
                    Ok(p) => p,
                    Err(e) => return map_mesh_err(e),
                }
            } else {
                return api_err(StatusCode::FORBIDDEN, "permission_denied", "cannot open file");
            }
        }
        Err(_) => {
            if let Some(su) = &state.root_su {
                match su.stage_regular_file(&resolved_path) {
                    Ok(p) => p,
                    Err(e) => return map_mesh_err(e),
                }
            } else {
                return api_err(StatusCode::NOT_FOUND, "not_found", "file not found");
            }
        }
    };
    let Ok(meta) = fs::metadata(&fs_path) else {
        return api_err(StatusCode::NOT_FOUND, "not_found", "file not found");
    };
    let total_len = meta.len();
    let mime = mime_guess::from_path(&resolved_path)
        .first_or_octet_stream()
        .to_string();
    let content_type = HeaderValue::from_str(&mime)
        .unwrap_or_else(|_| HeaderValue::from_static("application/octet-stream"));

    stream_file_with_range(&fs_path, total_len, content_type, &headers).await
}

async fn stream_file_with_range(
    fs_path: &Path,
    total_len: u64,
    content_type: HeaderValue,
    headers: &HeaderMap,
) -> Response {
    let range = match headers.get(header::RANGE).and_then(|v| v.to_str().ok()) {
        Some(h) => match parse_byte_range(h, total_len) {
            Some(r) => Some(r),
            None => {
                return (
                    StatusCode::RANGE_NOT_SATISFIABLE,
                    [
                        (header::ACCEPT_RANGES, "bytes".to_string()),
                        (header::CONTENT_RANGE, format!("bytes */{total_len}")),
                    ],
                    Body::empty(),
                )
                    .into_response();
            }
        },
        None => None,
    };

    let Ok(mut file) = tokio::fs::File::open(fs_path).await else {
        return api_err(StatusCode::INTERNAL_SERVER_ERROR, "open_error", "cannot open file");
    };
    let (start, len) = match range {
        Some((s, e)) => (s, e - s + 1),
        None => (0, total_len),
    };
    if start > 0 && file.seek(SeekFrom::Start(start)).await.is_err() {
        return api_err(StatusCode::INTERNAL_SERVER_ERROR, "seek_error", "cannot seek file");
    }

    // Stream from disk in 64 KiB chunks so memory use stays flat regardless of file size.
    let body = Body::from_stream(ReaderStream::with_capacity(file.take(len), 64 * 1024));
    let mut resp = Response::new(body);
    let h = resp.headers_mut();
    h.insert(header::ACCEPT_RANGES, HeaderValue::from_static("bytes"));
    h.insert(header::CONTENT_TYPE, content_type);
    h.insert(header::CONTENT_LENGTH, HeaderValue::from(len));
    if let Some((s, e)) = range {
        *resp.status_mut() = StatusCode::PARTIAL_CONTENT;
        resp.headers_mut().insert(
            header::CONTENT_RANGE,
            HeaderValue::from_str(&format!("bytes {s}-{e}/{total_len}")).unwrap(),
        );
    }
    resp
}

async fn thumb_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<PathQuery>,
) -> Response {
    if let Err(resp) = require_auth(&state, &headers) {
        return resp;
    }
    let (_, resolved_path, _) =
        match resolve_confined_path_with_su(&state.config.shared_roots, &q.path, true, state.root_su.as_deref()) {
            Ok(v) => v,
            Err(e) => return map_mesh_err(e),
        };
    if is_virtual_kernel_path(&resolved_path) {
        return api_err(StatusCode::BAD_REQUEST, "virtual_file", "virtual kernel files have no thumbnail");
    }
    let fs_path = if fs::File::open(&resolved_path).is_ok() {
        resolved_path
    } else if let Some(su) = &state.root_su {
        match su.stage_regular_file(&resolved_path) {
            Ok(p) => p,
            Err(e) => return map_mesh_err(e),
        }
    } else {
        resolved_path
    };
    let Ok(meta) = fs::metadata(&fs_path) else {
        return api_err(StatusCode::NOT_FOUND, "not_found", "file not found");
    };
    if !meta.is_file() {
        return api_err(StatusCode::BAD_REQUEST, "not_file", "path is not a file");
    }

    let mut key_hash = 0xcbf29ce484222325u64;
    for byte in q.path.as_bytes()
        .iter()
        .copied()
        .chain(meta.len().to_le_bytes())
        .chain(meta.modified().ok().and_then(|m| m.duration_since(UNIX_EPOCH).ok()).map_or(0u64, |d| d.as_millis() as u64).to_le_bytes())
    {
        key_hash ^= u64::from(byte);
        key_hash = key_hash.wrapping_mul(0x100000001b3);
    }
    let cache_dir = Path::new(&state.config.state_dir).join("thumbnails");
    let cache_path = cache_dir.join(format!("{key_hash:016x}.webp"));
    let bytes = if let Ok(bytes) = tokio::fs::read(&cache_path).await {
        bytes
    } else {
        let source = fs_path.clone();
        let generated = tokio::task::spawn_blocking(move || -> std::io::Result<Vec<u8>> {
            let image = image::ImageReader::open(source)?
                .with_guessed_format()?
                .decode()
                .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e))?;
            let thumbnail = image.thumbnail(320, 320);
            let mut encoded = Vec::new();
            thumbnail
                .write_to(&mut Cursor::new(&mut encoded), image::ImageFormat::WebP)
                .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e))?;
            Ok(encoded)
        })
        .await;
        let Ok(Ok(bytes)) = generated else {
            return api_err(StatusCode::UNPROCESSABLE_ENTITY, "thumbnail_error", "thumbnail could not be generated");
        };
        let bytes_for_disk = bytes.clone();
        tokio::task::spawn_blocking(move || {
            use std::sync::atomic::{AtomicU64, Ordering};
            static THUMB_WRITES: AtomicU64 = AtomicU64::new(0);
            let _ = fs::create_dir_all(&cache_dir);
            let tmp = cache_path.with_extension("tmp");
            let _ = fs::write(&tmp, &bytes_for_disk).and_then(|_| fs::rename(&tmp, &cache_path));
            if THUMB_WRITES.fetch_add(1, Ordering::Relaxed) % 32 == 0 {
                trim_thumbnail_cache(&cache_dir, 48 * 1024 * 1024);
            }
        });
        bytes
    };
    let mut resp = Response::new(Body::from(bytes));
    resp.headers_mut().insert(
        header::CONTENT_TYPE,
        HeaderValue::from_static("image/webp"),
    );
    resp.headers_mut().insert(
        header::CACHE_CONTROL,
        HeaderValue::from_static("private, max-age=86400"),
    );
    resp
}

fn trim_thumbnail_cache(cache_dir: &Path, limit_bytes: u64) {
    let Ok(entries) = fs::read_dir(cache_dir) else { return };
    let mut files = entries
        .flatten()
        .filter_map(|entry| {
            let meta = entry.metadata().ok()?;
            let modified = meta.modified().ok()?;
            Some((entry.path(), meta.len(), modified))
        })
        .collect::<Vec<_>>();
    let mut total = files.iter().map(|(_, len, _)| *len).sum::<u64>();
    if total <= limit_bytes {
        return;
    }
    files.sort_by_key(|(_, _, modified)| *modified);
    for (path, len, _) in files {
        if total <= limit_bytes {
            break;
        }
        if fs::remove_file(path).is_ok() {
            total = total.saturating_sub(len);
        }
    }
}

async fn search_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(p): Query<SearchParams>,
) -> Response {
    if let Err(resp) = require_auth(&state, &headers) {
        return resp;
    }
    let mode = match p.mode.as_deref() {
        Some("fuzzy") => SearchMode::Fuzzy,
        Some("literal") => SearchMode::Literal,
        _ => SearchMode::Regex,
    };
    let scope = match p.scope.as_deref() {
        Some("folder") => SearchScope::Folder,
        Some("device") => SearchScope::Device,
        _ => SearchScope::All,
    };
    let (mut kind, category) = match p.category.as_deref() {
        Some("folders") | Some("folder") | Some("directory") => (Some(FileKind::Directory), None),
        Some("files") | Some("file") => (Some(FileKind::File), None),
        Some("images") => (None, Some(MediaCategory::Images)),
        Some("videos") => (None, Some(MediaCategory::Videos)),
        Some("audio") => (None, Some(MediaCategory::Audio)),
        Some("docs") => (None, Some(MediaCategory::Docs)),
        Some("code") => (None, Some(MediaCategory::Code)),
        Some("archives") => (None, Some(MediaCategory::Archives)),
        Some("apks") => (None, Some(MediaCategory::Apks)),
        Some("other") => (None, Some(MediaCategory::Other)),
        _ => (None, None),
    };
    if let Some(k) = p.kind.as_deref() {
        kind = match k {
            "folders" | "folder" | "directory" => Some(FileKind::Directory),
            "files" | "file" => Some(FileKind::File),
            _ => kind,
        };
    }
    let modified_preset = match p.modified.as_deref() {
        Some("24h") | Some("last_24_hours") | Some("last24_hours") | Some("last24hours") => {
            Some(ModifiedDatePreset::Last24Hours)
        }
        Some("7d") | Some("last_7_days") | Some("last7_days") | Some("last7days") => {
            Some(ModifiedDatePreset::Last7Days)
        }
        Some("30d") | Some("last_30_days") | Some("last30_days") | Some("last30days") => {
            Some(ModifiedDatePreset::Last30Days)
        }
        _ => None,
    };
    let extensions = p
        .ext
        .unwrap_or_default()
        .split([',', ' '])
        .map(|s| s.trim().trim_start_matches('.').to_ascii_lowercase())
        .filter(|s| !s.is_empty())
        .collect();
    let query = SearchQuery {
        q: p.q.unwrap_or_default(),
        mode,
        case_sensitive: p.case.unwrap_or(false),
        scope,
        path_prefix: p.path,
        category,
        kind,
        modified_before_ms: p.before,
        modified_after_ms: p.after,
        modified_preset,
        extensions,
        max_depth: p.max_depth,
        sort: p.sort,
        exclude: p.exclude,
        exclude_extensions: p
            .exclude_ext
            .unwrap_or_default()
            .split([',', ' '])
            .map(|s| s.trim().trim_start_matches('.').to_ascii_lowercase())
            .filter(|s| !s.is_empty())
            .collect(),
        exclude_rules: p
            .exclude_rules
            .as_deref()
            .and_then(|raw| serde_json::from_str(raw).ok())
            .unwrap_or_default(),
        no_extension: p.no_ext.unwrap_or(false),
        include_hidden: p.hidden.unwrap_or(false),
        limit: p.limit.unwrap_or(200),
    };
    if query.scope == SearchScope::Folder {
        if let Some(prefix) = query.path_prefix.as_deref() {
            if let Ok(clean) = sanitize_virtual_path(prefix) {
                if clean == "root" || clean.starts_with("root/") {
                    if let Some(su) = state.root_su.clone() {
                        let roots = state.config.shared_roots.clone();
                        let q_clone = query.clone();
                        let res = tokio::task::spawn_blocking(move || {
                            let (_, abs_dir, vdir) =
                                resolve_confined_path_with_su(&roots, &clean, true, Some(&su))?;
                            su.search_dir(&abs_dir, &vdir, &q_clone)
                        })
                        .await;
                        return match res {
                            Ok(Ok(r)) => Json(r).into_response(),
                            Ok(Err(e)) => map_mesh_err(e),
                            Err(e) => api_err(StatusCode::INTERNAL_SERVER_ERROR, "search_error", e.to_string()),
                        };
                    }
                }
            }
        }
    }
    match state.indexer.search(&query).await {
        Ok(mut res) => {
            let before = res.hits.len();
            res.hits.retain(|hit| {
                let root_id = hit.entry.path.split('/').next().unwrap_or("");
                state.config.shared_roots.iter().any(|r| r.id == root_id)
            });
            if res.hits.len() != before {
                res.total_matches = res.hits.len();
                res.total_size_bytes = res
                    .hits
                    .iter()
                    .filter(|h| h.entry.kind == FileKind::File)
                    .map(|h| h.entry.size_bytes)
                    .sum();
            }
            Json(res).into_response()
        }
        Err(e) => map_mesh_err(e),
    }
}

async fn snapshot_handler(State(state): State<AppState>, headers: HeaderMap) -> Response {
    if let Err(resp) = require_auth(&state, &headers) {
        return resp;
    }
    match state.indexer.export_zstd_snapshot().await {
        Ok(bytes) => (
            [(header::CONTENT_TYPE, "application/zstd")],
            Body::from(bytes),
        )
            .into_response(),
        Err(e) => map_mesh_err(e),
    }
}

async fn mkdir_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<PathQuery>,
) -> Response {
    if let Err(resp) = require_auth(&state, &headers) {
        return resp;
    }
    if let Err(e) = crate::fs_ops::ensure_writable_root(&state.config.shared_roots, &q.path) {
        return map_mesh_err(e);
    }
    let (_, fs_path, virtual_path) =
        match resolve_confined_path_with_su(&state.config.shared_roots, &q.path, false, state.root_su.as_deref()) {
            Ok(v) => v,
            Err(e) => return map_mesh_err(e),
        };
    if is_virtual_kernel_path(&fs_path) || is_protected_os_root_path(&virtual_path) {
        return api_err(StatusCode::FORBIDDEN, "protected", "protected system directory cannot be modified");
    }
    if let Err(e) = fs::create_dir_all(&fs_path) {
        if e.kind() == std::io::ErrorKind::PermissionDenied {
            if let Some(su) = &state.root_su {
                if let Err(se) = su.create_dir(&fs_path) { return map_mesh_err(se); }
            } else { return map_mesh_err(MeshError::Io(e)); }
        } else {
            return map_mesh_err(MeshError::Io(e));
        }
    }
    state.indexer.rebuild_in_background();
    StatusCode::CREATED.into_response()
}

async fn rename_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(body): Json<RenameBody>,
) -> Response {
    if let Err(resp) = require_auth(&state, &headers) {
        return resp;
    }
    if let Err(e) = crate::fs_ops::ensure_writable_root(&state.config.shared_roots, &body.from)
        .and_then(|_| crate::fs_ops::ensure_writable_root(&state.config.shared_roots, &body.to))
    {
        return map_mesh_err(e);
    }
    match crate::fs_ops::rename_op(
        &state.config.shared_roots,
        state.root_su.as_deref(),
        &body.from,
        &body.to,
    ) {
        Ok((_entry, from_virtual, to_virtual)) => {
            state.indexer.move_prefix(&from_virtual, &to_virtual).await;
            StatusCode::OK.into_response()
        }
        Err(e) => map_mesh_err(e),
    }
}

async fn copy_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(body): Json<RenameBody>,
) -> Response {
    transfer_handler(state, headers, body, false).await
}

async fn move_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(body): Json<RenameBody>,
) -> Response {
    transfer_handler(state, headers, body, true).await
}

async fn transfer_handler(state: AppState, headers: HeaderMap, body: RenameBody, move_entry: bool) -> Response {
    if let Err(resp) = require_auth(&state, &headers) {
        return resp;
    }
    let check = if move_entry {
        crate::fs_ops::ensure_writable_root(&state.config.shared_roots, &body.from)
            .and_then(|_| crate::fs_ops::ensure_writable_root(&state.config.shared_roots, &body.to))
    } else {
        crate::fs_ops::ensure_writable_root(&state.config.shared_roots, &body.to)
    };
    if let Err(e) = check {
        return map_mesh_err(e);
    }
    match crate::fs_ops::transfer_op(
        &state.config.shared_roots,
        state.root_su.as_deref(),
        &body.from,
        &body.to,
        move_entry,
    ) {
        Ok((entry, source_virtual, target_virtual)) => {
            if move_entry {
                state.indexer.move_prefix(&source_virtual, &target_virtual).await;
            } else if entry.kind == FileKind::File {
                state.indexer.upsert_entry(entry).await;
            } else {
                // Recursive folder copy created unknown nested entries; rescan asynchronously.
                state.indexer.rebuild_in_background();
            }
            StatusCode::OK.into_response()
        }
        Err(e) => map_mesh_err(e),
    }
}

async fn delete_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<PathQuery>,
) -> Response {
    if let Err(resp) = require_auth(&state, &headers) {
        return resp;
    }
    if let Err(e) = crate::fs_ops::ensure_writable_root(&state.config.shared_roots, &q.path) {
        return map_mesh_err(e);
    }
    match crate::fs_ops::delete_op(
        &state.config.shared_roots,
        state.root_su.as_deref(),
        &q.path,
    ) {
        Ok(virtual_path) => {
            state.indexer.remove_prefix(&virtual_path).await;
            StatusCode::NO_CONTENT.into_response()
        }
        Err(e) => map_mesh_err(e),
    }
}

async fn upload_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<PathQuery>,
    body: Body,
) -> Response {
    if let Err(resp) = require_auth(&state, &headers) {
        return resp;
    }
    if let Err(e) = crate::fs_ops::ensure_writable_root(&state.config.shared_roots, &q.path) {
        return map_mesh_err(e);
    }
    let (_, fs_path, virtual_path) =
        match resolve_confined_path(&state.config.shared_roots, &q.path, false) {
            Ok(v) => v,
            Err(e) => return map_mesh_err(e),
        };
    if let Some(resp) = reject_root_mutation(&virtual_path) {
        return resp;
    }
    if let Some(parent) = fs_path.parent() {
        if let Err(e) = tokio::fs::create_dir_all(parent).await {
            return map_mesh_err(MeshError::Io(e));
        }
    }
    // Stream the body to a sibling temp file, then atomically rename into place.
    // (The temp name appends to the full file name so `a.txt` and `a.png` never collide.)
    let mut tmp_name = fs_path.file_name().unwrap_or_default().to_os_string();
    tmp_name.push(".meshfiles_tmp");
    let tmp = fs_path.with_file_name(tmp_name);

    let write_result: Result<(), MeshError> = async {
        let mut file = tokio::fs::File::create(&tmp).await?;
        let mut stream = body.into_data_stream();
        while let Some(chunk) = stream.next().await {
            let chunk = chunk.map_err(|e| MeshError::Network(e.to_string()))?;
            file.write_all(&chunk).await?;
        }
        file.flush().await?;
        Ok(())
    }
    .await;
    if let Err(e) = write_result {
        let _ = tokio::fs::remove_file(&tmp).await;
        return map_mesh_err(e);
    }
    if let Err(e) = tokio::fs::rename(&tmp, &fs_path).await {
        let _ = tokio::fs::remove_file(&tmp).await;
        return map_mesh_err(MeshError::Io(e));
    }
    state.indexer.rebuild_in_background();
    StatusCode::CREATED.into_response()
}

async fn rebuild_handler(State(state): State<AppState>, headers: HeaderMap) -> Response {
    if let Err(resp) = require_auth(&state, &headers) {
        return resp;
    }
    state.indexer.rebuild_in_background();
    StatusCode::ACCEPTED.into_response()
}

#[derive(Debug, Deserialize)]
struct ArchiveEntryQuery {
    archive: String,
    inner: String,
}

async fn duplicates_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<crate::duplicates::DuplicatesRequest>,
) -> Response {
    if let Err(resp) = require_auth(&state, &headers) {
        return resp;
    }
    match crate::duplicates::find_duplicates(&state.indexer, &state.config.shared_roots, &req).await {
        Ok(res) => Json(res).into_response(),
        Err(e) => map_mesh_err(e),
    }
}

async fn archive_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<ArchiveRequest>,
) -> Response {
    if let Err(resp) = require_auth(&state, &headers) {
        return resp;
    }
    let write_target = match &req {
        ArchiveRequest::Extract { destination_dir, .. } => Some(destination_dir.as_str()),
        ArchiveRequest::Compress { destination_zip, .. } => Some(destination_zip.as_str()),
        _ => None,
    };
    if let Some(target) = write_target {
        if let Err(e) = crate::fs_ops::ensure_writable_root(&state.config.shared_roots, target) {
            return map_mesh_err(e);
        }
    }
    let is_mut = write_target.is_some();
    let roots = state.config.shared_roots.clone();
    let state_dir = std::path::PathBuf::from(&state.config.state_dir);
    let su = state.root_su.clone();
    let res = tokio::task::spawn_blocking(move || {
        archive_op_with_su(&roots, &state_dir, su.as_deref(), req)
    })
    .await;
    match res {
        Ok(Ok(json_str)) => {
            if is_mut {
                state.indexer.rebuild_in_background();
            }
            ([(header::CONTENT_TYPE, "application/json")], json_str).into_response()
        }
        Ok(Err(e)) => map_mesh_err(e),
        Err(e) => api_err(StatusCode::INTERNAL_SERVER_ERROR, "archive_error", e.to_string()),
    }
}

async fn archive_entry_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<ArchiveEntryQuery>,
) -> Response {
    if let Err(resp) = require_auth(&state, &headers) {
        return resp;
    }
    let roots = state.config.shared_roots.clone();
    let state_dir = std::path::PathBuf::from(&state.config.state_dir);
    let su = state.root_su.clone();
    let archive_v = q.archive.clone();
    let inner_v = q.inner.clone();
    let res = tokio::task::spawn_blocking(move || {
        let abs = openable_archive_path(&roots, &archive_v, su.as_deref())?;
        extract_single_entry(&abs, &archive_v, &inner_v, &state_dir)
    })
    .await;
    let extracted = match res {
        Ok(Ok(p)) => p,
        Ok(Err(e)) => return map_mesh_err(e),
        Err(e) => return api_err(StatusCode::INTERNAL_SERVER_ERROR, "archive_error", e.to_string()),
    };
    let Ok(meta) = fs::metadata(&extracted) else {
        return api_err(StatusCode::NOT_FOUND, "not_found", "extracted entry missing");
    };
    let mime = mime_guess::from_path(&q.inner).first_or_octet_stream().to_string();
    let ct = HeaderValue::from_str(&mime).unwrap_or_else(|_| HeaderValue::from_static("application/octet-stream"));
    stream_file_with_range(&extracted, meta.len(), ct, &headers).await
}

fn reject_root_mutation(virtual_path: &str) -> Option<Response> {
    if crate::fs_ops::is_root_virtual_path(virtual_path) {
        Some(api_err(StatusCode::BAD_REQUEST, "root_immutable", "a shared root itself cannot be modified"))
    } else if is_protected_os_root_path(virtual_path) {
        Some(api_err(StatusCode::FORBIDDEN, "protected", "protected system directory cannot be modified"))
    } else {
        None
    }
}

/// Parses an HTTP `Range: bytes=start-end` header safely against `total_len`.
pub fn parse_byte_range(header_val: &str, total_len: u64) -> Option<(u64, u64)> {
    if total_len == 0 {
        return None;
    }
    let spec = header_val.trim().strip_prefix("bytes=")?;
    if spec.contains(',') {
        return None;
    }
    let (start_s, end_s) = spec.split_once('-')?;
    if start_s.is_empty() {
        let suffix: u64 = end_s.parse().ok()?;
        if suffix == 0 {
            return None;
        }
        let start = total_len.saturating_sub(suffix);
        Some((start, total_len - 1))
    } else {
        let start: u64 = start_s.parse().ok()?;
        if start >= total_len {
            return None;
        }
        let end = if end_s.is_empty() {
            total_len - 1
        } else {
            end_s.parse::<u64>().ok()?.min(total_len - 1)
        };
        if end < start {
            return None;
        }
        Some((start, end))
    }
}

pub(crate) fn build_entry(path: &Path, meta: &fs::Metadata, name: String, virtual_path: String, hidden: bool) -> FileEntry {
    let kind = if meta.is_dir() {
        FileKind::Directory
    } else {
        FileKind::File
    };
    let mime = if kind == FileKind::Directory {
        "inode/directory".into()
    } else {
        mime_guess::from_path(path).first_or_octet_stream().to_string()
    };
    let category = MediaCategory::from_name_and_mime(&name, &mime);
    let modified_epoch_ms = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0);
    let child_count = if kind == FileKind::Directory {
        fs::read_dir(path).ok().map(|rd| rd.count() as u64)
    } else {
        None
    };
    FileEntry {
        name,
        path: virtual_path,
        kind,
        size_bytes: if kind == FileKind::File { meta.len() } else { 0 },
        modified_epoch_ms,
        mime_type: mime,
        category,
        hidden,
        child_count,
        // On-demand entries (mkdir/rename results): no index counts available.
        visible_child_count: None,
        total_child_count: None,
    }
}

fn is_not_modified(query_etag: Option<&str>, headers: &HeaderMap, current: &str) -> bool {
    let hdr_etag = headers.get(header::IF_NONE_MATCH).and_then(|v| v.to_str().ok());
    query_etag == Some(current) || hdr_etag == Some(current)
}

pub(crate) fn disk_usage(path: &Path) -> (u64, u64) {
    let total = fs2::total_space(path).unwrap_or(0);
    let avail = fs2::available_space(path).unwrap_or(0);
    (total.saturating_sub(avail), total)
}
