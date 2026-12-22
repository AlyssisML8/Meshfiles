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
    Docs,
    Archives,
    Apks,
    Other,
}

impl MediaCategory {
    pub fn from_name_and_mime(name: &str, mime: &str) -> Self {
        if mime.starts_with("image/") {
            return MediaCategory::Images;
        }
        if mime.starts_with("video/") {
            return MediaCategory::Videos;
        }
        if mime == "application/vnd.android.package-archive" {
            return MediaCategory::Apks;
        }
        let lower = name.to_ascii_lowercase();
        for ext in [".apk", ".xapk", ".apks", ".aab"] {
            if lower.ends_with(ext) {
                return MediaCategory::Apks;
            }
        }
        if matches!(
            mime,
            "application/zip"
                | "application/x-7z-compressed"
                | "application/x-rar-compressed"
                | "application/x-tar"
                | "application/gzip"
                | "application/zstd"
        ) {
            return MediaCategory::Archives;
        }
        for ext in [".zip", ".tar", ".gz", ".tgz", ".bz2", ".xz", ".7z", ".rar", ".zst", ".iso", ".jar"] {
            if lower.ends_with(ext) {
                return MediaCategory::Archives;
            }
        }
        for ext in [".pdf", ".txt", ".md", ".doc", ".docx", ".xls", ".xlsx", ".csv", ".ppt", ".pptx", ".rtf", ".json", ".toml", ".xml"] {
            if lower.ends_with(ext) {
                return MediaCategory::Docs;
            }
        }
        MediaCategory::Other
    }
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
}
