use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum FileKind {
    File,
    Directory,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum MediaCategory {
    Images,
    Videos,
    Audio,
    Docs,
    Code,
    Archives,
    Apks,
    Other,
}

impl MediaCategory {
    /// Zero-allocation classification by extension first, then MIME fallback.
    pub fn from_name_and_mime(name: &str, mime: &str) -> Self {
        if !mime.is_empty() {
            if mime.starts_with("image/") { return MediaCategory::Images; }
            if mime.starts_with("video/") { return MediaCategory::Videos; }
            if mime.starts_with("audio/") { return MediaCategory::Audio; }
            if mime == "application/vnd.android.package-archive" { return MediaCategory::Apks; }
        }

        if let Some((_, raw_ext)) = name.rsplit_once('.') {
            if !raw_ext.is_empty() && raw_ext.len() <= 16 && raw_ext.is_ascii() {
                let mut buf = [0u8; 16];
                for (dst, &src) in buf.iter_mut().zip(raw_ext.as_bytes()) {
                    *dst = src.to_ascii_lowercase();
                }
                let ext = std::str::from_utf8(&buf[..raw_ext.len()]).unwrap_or("");
                match ext {
                    "jpg" | "jpeg" | "png" | "gif" | "webp" | "bmp" | "svg" | "ico"
                    | "heic" | "heif" | "avif" | "tif" | "tiff" | "dng" | "raw" | "jxl" => {
                        return MediaCategory::Images;
                    }
                    "mp4" | "mkv" | "webm" | "mov" | "avi" | "wmv" | "flv" | "m4v"
                    | "3gp" | "mpeg" | "mpg" | "m2ts" | "mts" | "vob" | "ogv" => {
                        return MediaCategory::Videos;
                    }
                    "apk" | "xapk" | "apks" | "aab" => return MediaCategory::Apks,
                    "mp3" | "flac" | "wav" | "ogg" | "opus" | "m4a" | "aac" | "wma"
                    | "alac" | "aiff" | "mid" | "midi" | "weba" => return MediaCategory::Audio,
                    "zip" | "tar" | "gz" | "tgz" | "bz2" | "xz" | "7z" | "rar" | "zst"
                    | "iso" | "jar" => return MediaCategory::Archives,
                    "rs" | "kt" | "kts" | "java" | "py" | "js" | "jsx" | "ts" | "tsx"
                    | "mjs" | "cjs" | "c" | "h" | "cpp" | "cc" | "cxx" | "hpp" | "cs"
                    | "go" | "rb" | "php" | "swift" | "dart" | "sh" | "bash" | "zsh"
                    | "fish" | "ps1" | "sql" | "html" | "htm" | "css" | "scss" | "sass"
                    | "less" | "vue" | "svelte" | "yaml" | "yml" | "json" | "toml"
                    | "xml" | "gradle" | "cmake" | "mk" | "lua" | "r" | "scala" | "pl"
                    | "ex" | "exs" | "erl" | "hs" | "clj" | "zig" | "nim" | "proto"
                    | "graphql" | "tf" | "ini" | "conf" | "env" | "properties"
                    | "dockerfile" => return MediaCategory::Code,
                    "pdf" | "txt" | "md" | "markdown" | "rst" | "org" | "doc" | "docx"
                    | "xls" | "xlsx" | "csv" | "tsv" | "ppt" | "pptx" | "rtf" | "odt"
                    | "ods" | "odp" | "epub" | "log" => return MediaCategory::Docs,
                    _ => {}
                }
            }
        }

        if name.eq_ignore_ascii_case("makefile")
            || name.eq_ignore_ascii_case("dockerfile")
            || name.eq_ignore_ascii_case("cmakelists.txt")
            || name.eq_ignore_ascii_case(".gitignore")
        {
            return MediaCategory::Code;
        }

        if !mime.is_empty() {
            if matches!(
                mime,
                "application/zip" | "application/x-7z-compressed" | "application/x-rar-compressed"
                    | "application/x-tar" | "application/gzip" | "application/zstd"
            ) {
                return MediaCategory::Archives;
            }
            if matches!(
                mime,
                "application/javascript" | "application/typescript" | "application/x-sh"
                    | "application/x-python" | "application/json" | "application/xml"
            ) || mime.starts_with("text/x-")
            {
                return MediaCategory::Code;
            }
        }
        MediaCategory::Other
    }
}

/// Checks whether bytes look like an MPEG-TS (188-byte packet, sync 0x47)
/// or M2TS (192-byte packet, 4-byte timestamp + sync 0x47) video stream.
pub fn is_mpeg_ts_bytes(buf: &[u8]) -> bool {
    if buf.len() >= 188 * 2 + 1 && buf[0] == 0x47 && buf[188] == 0x47 && buf[376] == 0x47 {
        return true;
    }
    if buf.len() >= 192 * 2 + 5 && buf[4] == 0x47 && buf[196] == 0x47 && buf[388] == 0x47 {
        return true;
    }
    if buf.len() >= 188 + 1 && buf.len() < 377 && buf[0] == 0x47 && buf[188] == 0x47 {
        return true;
    }
    false
}

/// Classifies a file while resolving the ambiguous `.ts` extension (MPEG-TS video vs TypeScript)
/// by sniffing up to 580 bytes of the file. Only reads the disk for `.ts` files.
pub fn classify_file_path(path: &std::path::Path, name: &str, mime: &str) -> (MediaCategory, String) {
    if name.to_ascii_lowercase().ends_with(".ts") {
        use std::io::Read;
        if let Ok(mut f) = std::fs::File::open(path) {
            let mut buf = [0u8; 580];
            if let Ok(n) = f.read(&mut buf) {
                let sample = &buf[..n];
                if is_mpeg_ts_bytes(sample) {
                    return (MediaCategory::Videos, "video/mp2t".to_string());
                }
                if n == 0 || (!sample.contains(&0) && std::str::from_utf8(sample).is_ok()) {
                    return (MediaCategory::Code, "text/typescript".to_string());
                }
            }
        }
        // Unreadable fallback: avoid blindly trusting `video/mp2t` on tiny/source-tree files.
        let path_low = path.to_string_lossy().to_ascii_lowercase();
        let code_hints = ["/src/", "/app/", "/lib/", "/components/", "/node_modules/", "/tests/", "/scripts/"];
        if code_hints.iter().any(|h| path_low.contains(h)) {
            return (MediaCategory::Code, "text/typescript".to_string());
        }
        if mime == "video/mp2t" {
            return (MediaCategory::Videos, mime.to_string());
        }
        return (MediaCategory::Code, "text/typescript".to_string());
    }
    (MediaCategory::from_name_and_mime(name, mime), mime.to_string())
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct FileEntry {
    pub name: String,
    pub path: String,
    pub kind: FileKind,
    pub size_bytes: u64,
    pub modified_epoch_ms: i64,
    pub mime_type: String,
    pub category: MediaCategory,
    pub hidden: bool,
    pub child_count: Option<u64>,
    /// Direct children excluding hidden entries; directories only, filled from the index.
    #[serde(default)]
    pub visible_child_count: Option<u64>,
    /// Direct children including hidden entries; directories only, filled from the index.
    #[serde(default)]
    pub total_child_count: Option<u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ListResponse {
    pub path: String,
    pub etag: String,
    pub entries: Vec<FileEntry>,
    pub total_items: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HighlightSpan {
    pub start: usize,
    pub end: usize,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum SearchMode {
    Fuzzy,
    Regex,
    Literal,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum SearchScope {
    All,
    Device,
    Folder,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum ModifiedDatePreset {
    #[serde(rename = "last_24_hours", alias = "last24_hours", alias = "last24hours", alias = "24h")]
    Last24Hours,
    #[serde(rename = "last_7_days", alias = "last7_days", alias = "last7days", alias = "7d")]
    Last7Days,
    #[serde(rename = "last_30_days", alias = "last30_days", alias = "last30days", alias = "30d")]
    Last30Days,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ExcludeRuleMode {
    Both,
    Extension,
    Name,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ExcludeRule {
    pub text: String,
    pub mode: ExcludeRuleMode,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SearchQuery {
    pub q: String,
    pub mode: SearchMode,
    pub case_sensitive: bool,
    pub scope: SearchScope,
    pub path_prefix: Option<String>,
    pub category: Option<MediaCategory>,
    #[serde(default)]
    pub kind: Option<FileKind>,
    #[serde(default, alias = "beforeEpochMs", alias = "before_epoch_ms")]
    pub modified_before_ms: Option<i64>,
    #[serde(default, alias = "afterEpochMs", alias = "after_epoch_ms")]
    pub modified_after_ms: Option<i64>,
    #[serde(default)]
    pub modified_preset: Option<ModifiedDatePreset>,
    #[serde(default)]
    pub extensions: Vec<String>,
    #[serde(default)]
    pub max_depth: Option<usize>,
    #[serde(default)]
    pub sort: Option<String>,
    #[serde(default)]
    pub exclude: Option<String>,
    #[serde(default)]
    pub exclude_extensions: Vec<String>,
    #[serde(default)]
    pub exclude_rules: Vec<ExcludeRule>,
    #[serde(default)]
    pub no_extension: bool,
    pub include_hidden: bool,
    pub limit: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SearchHit {
    pub entry: FileEntry,
    pub score: i64,
    pub highlight_spans: Vec<HighlightSpan>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SearchResponse {
    pub query: String,
    pub duration_ms: u64,
    pub total_matches: usize,
    #[serde(default)]
    pub total_size_bytes: u64,
    pub index_version: u64,
    /// True when the index behind this response was capped at the entry limit
    /// and some files were therefore not indexed.
    pub truncated: bool,
    pub hits: Vec<SearchHit>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HealthResponse {
    pub alias: String,
    pub address: String,
    pub storage_used_bytes: u64,
    pub storage_total_bytes: u64,
    pub index_count: usize,
    pub index_version: u64,
    /// True when the index was capped at the entry limit (see `SearchResponse`).
    pub truncated: bool,
    pub uptime_secs: u64,
    pub is_rooted: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SharedRoot {
    pub id: String,
    pub label: String,
    pub path: String,
    /// When true, paired HTTP peers may read/list/search this root but cannot mutate it.
    #[serde(default)]
    pub read_only: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CacheStats {
    pub temp_bytes: u64,
    pub pinned_bytes: u64,
    pub limit_bytes: u64,
    pub temp_count: usize,
    pub pinned_count: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PreloadProgress {
    pub task_id: String,
    pub folder_path: String,
    pub items_done: usize,
    pub items_total: usize,
    pub bytes_done: u64,
    pub bytes_total: u64,
    pub errors: usize,
    pub finished: bool,
    pub cancelled: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ServerConfig {
    pub bind_addr: String,
    pub port: u16,
    pub auth_token: String,
    pub device_alias: String,
    pub advertised_address: String,
    pub shared_roots: Vec<SharedRoot>,
    pub state_dir: String,
    pub is_rooted: bool,
    /// When true (Android app with root enabled), root paths fall back to a persistent `su` bridge.
    #[serde(default)]
    pub allow_root_su: bool,
    /// When true, explicitly allows the HTTP server to expose `/` and `su` to paired peers.
    /// Defaults to false so local root browsing never shares `/` over the network.
    #[serde(default)]
    pub share_root_with_peers: bool,
    /// When false (default), the HTTP server accepts only Tailscale (100.64.0.0/10,
    /// fd7a:115c:a1e0::/48) and loopback clients, rejecting other Wi-Fi/LAN hosts.
    #[serde(default)]
    pub allow_non_tailscale_lan: bool,
    /// Optional cap on indexed entries (defaults to `MAX_INDEX_ENTRIES` = 200,000 when omitted or 0).
    #[serde(default)]
    pub max_index_entries: Option<usize>,
    /// Virtual paths (e.g. `internal/Android/data`) or absolute paths excluded from indexing.
    #[serde(default)]
    pub excluded_paths: Vec<String>,
}
