use std::fs::{self, File};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{Instant, UNIX_EPOCH};

use jwalk::WalkDir;
use nucleo_matcher::pattern::{CaseMatching, Normalization, Pattern};
use nucleo_matcher::{Config, Matcher, Utf32Str};
use rayon::prelude::*;
use regex::RegexBuilder;
use serde::{Deserialize, Serialize};
use tokio::sync::RwLock;

use crate::error::{MeshError, Result};
use crate::types::{
    FileEntry, FileKind, HighlightSpan, MediaCategory, SearchHit, SearchMode, SearchQuery,
    SearchResponse, SearchScope, SharedRoot,
};

const DEFAULT_LIMIT: usize = 200;
const MAX_LIMIT: usize = 10_000;

#[derive(Debug, Serialize, Deserialize)]
struct IndexSnapshot {
    version: u64,
    built_at_epoch_ms: i64,
    entries: Vec<FileEntry>,
}

/// Borrowed twin of `IndexSnapshot` so persisting/exporting never clones the whole index.
#[derive(Serialize)]
struct IndexSnapshotRef<'a> {
    version: u64,
    built_at_epoch_ms: i64,
    entries: &'a [FileEntry],
}

/// Immutable index generation. `lower[i]` is the pre-lowercased name of `entries[i]`
/// so case-insensitive literal search and tie-break sorting never allocate per query.
struct Index {
    entries: Vec<FileEntry>,
    lower: Vec<String>,
}

impl Index {
    fn new(entries: Vec<FileEntry>) -> Self {
        let lower = entries.iter().map(|e| e.name.to_lowercase()).collect();
        Self { entries, lower }
    }
}

/// Read-optimized Everything-style in-memory index.
/// Readers clone an `Arc<Index>` generation, so searches never block on refreshes.
#[derive(Clone)]
pub struct FileIndexer {
    roots: Arc<Vec<SharedRoot>>,
    snapshot_path: PathBuf,
    index: Arc<RwLock<Arc<Index>>>,
    version: Arc<AtomicU64>,
    rebuilding: Arc<AtomicBool>,
}

impl FileIndexer {
    pub fn new(roots: Vec<SharedRoot>, state_dir: impl AsRef<Path>) -> Self {
        let snapshot_path = state_dir.as_ref().join("index.snapshot.zst");
        Self {
            roots: Arc::new(roots),
            snapshot_path,
            index: Arc::new(RwLock::new(Arc::new(Index::new(Vec::new())))),
            version: Arc::new(AtomicU64::new(0)),
            rebuilding: Arc::new(AtomicBool::new(false)),
        }
    }

    pub fn version(&self) -> u64 {
        self.version.load(Ordering::Relaxed)
    }

    pub async fn count(&self) -> usize {
        self.index.read().await.entries.len()
    }

    /// Loads a persisted zstd-compressed index snapshot if available.
    pub async fn load_snapshot(&self) -> Result<bool> {
        if !self.snapshot_path.exists() {
            return Ok(false);
        }
        let path = self.snapshot_path.clone();
        let decoded: IndexSnapshot = tokio::task::spawn_blocking(move || -> Result<IndexSnapshot> {
            let file = File::open(&path)?;
            let mut decoder = zstd::stream::Decoder::new(file)?;
            let mut raw = Vec::new();
            decoder.read_to_end(&mut raw)?;
            Ok(serde_json::from_slice(&raw)?)
        })
        .await
        .map_err(|e| MeshError::Server(e.to_string()))??;

        self.install(decoded.entries, decoded.version).await;
        Ok(true)
    }

    async fn install(&self, entries: Vec<FileEntry>, version: u64) {
        let built = tokio::task::spawn_blocking(move || Arc::new(Index::new(entries)))
            .await
            .unwrap_or_else(|_| Arc::new(Index::new(Vec::new())));
        *self.index.write().await = built;
        self.version.store(version, Ordering::Relaxed);
    }

    /// Performs a parallel filesystem traversal and atomically swaps the in-memory index.
    pub async fn rebuild(&self) -> Result<usize> {
        let roots = self.roots.clone();
        let built = tokio::task::spawn_blocking(move || Arc::new(Index::new(scan_roots(&roots))))
            .await
            .map_err(|e| MeshError::Server(e.to_string()))?;

        let count = built.entries.len();
        let next_ver = self.version.fetch_add(1, Ordering::Relaxed) + 1;
        *self.index.write().await = built.clone();

        let snapshot_path = self.snapshot_path.clone();
        let _ = tokio::task::spawn_blocking(move || -> Result<()> {
            if let Some(parent) = snapshot_path.parent() {
                fs::create_dir_all(parent)?;
            }
            let bytes = serde_json::to_vec(&IndexSnapshotRef {
                version: next_ver,
                built_at_epoch_ms: now_epoch_ms(),
                entries: &built.entries,
            })?;
            let tmp_path = snapshot_path.with_extension("tmp");
            let file = File::create(&tmp_path)?;
            let mut encoder = zstd::stream::Encoder::new(file, 3)?;
            encoder.write_all(&bytes)?;
            encoder.finish()?;
            fs::rename(&tmp_path, &snapshot_path)?;
            Ok(())
        })
        .await;

        Ok(count)
    }

    /// Kicks off a rebuild unless one is already running. Used after file mutations
    /// and by the `/index/rebuild` endpoint. Must be called from within a Tokio runtime.
    pub fn rebuild_in_background(&self) {
        if self.rebuilding.swap(true, Ordering::AcqRel) {
            return;
        }
        let me = self.clone();
        tokio::spawn(async move {
            let _ = me.rebuild().await;
            me.rebuilding.store(false, Ordering::Release);
        });
    }

    /// Returns zstd-compressed bytes of the current index snapshot for peer sync.
    pub async fn export_zstd_snapshot(&self) -> Result<Vec<u8>> {
        let index = self.index.read().await.clone();
        let version = self.version();
        tokio::task::spawn_blocking(move || -> Result<Vec<u8>> {
            let json = serde_json::to_vec(&IndexSnapshotRef {
                version,
                built_at_epoch_ms: now_epoch_ms(),
                entries: &index.entries,
            })?;
            let mut out = Vec::new();
            let mut encoder = zstd::stream::Encoder::new(&mut out, 3)?;
            encoder.write_all(&json)?;
            encoder.finish()?;
            Ok(out)
        })
        .await
        .map_err(|e| MeshError::Server(e.to_string()))?
    }

    /// Replaces the index from a remote zstd snapshot.
    pub async fn import_zstd_snapshot(&self, compressed: &[u8]) -> Result<usize> {
        let owned = compressed.to_vec();
        let decoded: IndexSnapshot = tokio::task::spawn_blocking(move || -> Result<IndexSnapshot> {
            let mut decoder = zstd::stream::Decoder::new(&owned[..])?;
            let mut raw = Vec::new();
            decoder.read_to_end(&mut raw)?;
            Ok(serde_json::from_slice(&raw)?)
        })
        .await
        .map_err(|e| MeshError::Server(e.to_string()))??;
        let len = decoded.entries.len();
        self.install(decoded.entries, decoded.version).await;
        Ok(len)
    }

    /// Searches the in-memory index with fuzzy, regex, or literal matching and exact
    /// character highlight spans. Runs data-parallel on the rayon pool, only clones the
    /// top `limit` entries, and never panics on invalid regex.
    pub async fn search(&self, query: &SearchQuery) -> Result<SearchResponse> {
        let started = Instant::now();
        let index = self.index.read().await.clone();
        let index_version = self.version();
        let query = query.clone();
        let (q, total_matches, hits) =
            tokio::task::spawn_blocking(move || search_index(&index, &query))
                .await
                .map_err(|e| MeshError::Server(e.to_string()))??;
        Ok(SearchResponse {
            query: q,
            duration_ms: started.elapsed().as_millis() as u64,
            total_matches,
            index_version,
            hits,
        })
    }
}

fn search_index(index: &Index, query: &SearchQuery) -> Result<(String, usize, Vec<SearchHit>)> {
    let q = query.q.trim().to_string();
    let entries = &index.entries;
    let lower = &index.lower;

    // Pre-validate regex so errors return cleanly before any scanning.
    let regex = if query.mode == SearchMode::Regex && !q.is_empty() {
        Some(
            RegexBuilder::new(&q)
                .case_insensitive(!query.case_sensitive)
                .build()
                .map_err(|e| MeshError::InvalidRegex(e.to_string()))?,
        )
    } else {
        None
    };

    let folder_prefix = if query.scope == SearchScope::Folder {
        query
            .path_prefix
            .as_deref()
            .map(|p| p.trim_matches('/').to_string())
            .filter(|p| !p.is_empty())
    } else {
        None
    };
    let folder_prefix_slash = folder_prefix.as_ref().map(|p| format!("{p}/"));

    let fuzzy_pattern = if query.mode == SearchMode::Fuzzy && !q.is_empty() {
        let case_mode = if query.case_sensitive { CaseMatching::Respect } else { CaseMatching::Ignore };
        Some(Pattern::parse(&q, case_mode, Normalization::Smart))
    } else {
        None
    };
    let needle_low = q.to_lowercase();

    let passes = |i: usize| -> bool {
        let e = &entries[i];
        if !query.include_hidden && e.hidden {
            return false;
        }
        if let Some(cat) = query.category {
            if e.kind == FileKind::Directory || e.category != cat {
                return false;
            }
        }
        if let (Some(prefix), Some(prefix_slash)) = (&folder_prefix, &folder_prefix_slash) {
            if e.path != *prefix && !e.path.starts_with(prefix_slash.as_str()) {
                return false;
            }
        }
        true
    };

    // Phase 1: filter + score in parallel. Only (index, score) pairs are materialised.
    let mut scored: Vec<(usize, i64)> = if q.is_empty() {
        (0..entries.len()).into_par_iter().filter(|&i| passes(i)).map(|i| (i, 0)).collect()
    } else {
        match query.mode {
            SearchMode::Literal => (0..entries.len())
                .into_par_iter()
                .filter(|&i| passes(i))
                .filter(|&i| {
                    if query.case_sensitive {
                        entries[i].name.contains(q.as_str())
                    } else {
                        lower[i].contains(needle_low.as_str())
                    }
                })
                .map(|i| (i, 1000 - (entries[i].name.len() as i64).min(900)))
                .collect(),
            SearchMode::Regex => {
                let re = regex.as_ref().expect("regex compiled above");
                (0..entries.len())
                    .into_par_iter()
                    .filter(|&i| passes(i))
                    .filter(|&i| re.is_match(&entries[i].name))
                    .map(|i| (i, 900 - (entries[i].name.len() as i64).min(800)))
                    .collect()
            }
            SearchMode::Fuzzy => {
                let pattern = fuzzy_pattern.as_ref().expect("pattern built above");
                (0..entries.len())
                    .into_par_iter()
                    .map_init(
                        || (Matcher::new(Config::DEFAULT), Vec::<char>::new()),
                        |(matcher, buf), i| {
                            if !passes(i) {
                                return None;
                            }
                            let hay = Utf32Str::new(&entries[i].name, buf);
                            pattern.score(hay, matcher).map(|s| (i, s as i64))
                        },
                    )
                    .flatten()
                    .collect()
            }
        }
    };

    // Phase 2: partial-select the top `limit`, then fully order only those.
    let total_matches = scored.len();
    let limit = if query.limit == 0 { DEFAULT_LIMIT } else { query.limit.min(MAX_LIMIT) };
    let cmp = |a: &(usize, i64), b: &(usize, i64)| {
        b.1.cmp(&a.1)
            .then_with(|| lower[a.0].cmp(&lower[b.0]))
            .then_with(|| a.0.cmp(&b.0))
    };
    if scored.len() > limit {
        scored.select_nth_unstable_by(limit, cmp);
        scored.truncate(limit);
    }
    scored.sort_unstable_by(cmp);

    // Phase 3: highlight spans + entry clones for the survivors only.
    let mut matcher = Matcher::new(Config::DEFAULT);
    let mut char_buf: Vec<char> = Vec::new();
    let mut idx_buf: Vec<u32> = Vec::new();
    let hits = scored
        .into_iter()
        .map(|(i, score)| {
            let entry = &entries[i];
            let highlight_spans = if q.is_empty() {
                Vec::new()
            } else {
                match query.mode {
                    SearchMode::Literal => {
                        find_literal_spans(&entry.name, &q, query.case_sensitive).unwrap_or_default()
                    }
                    SearchMode::Regex => regex
                        .as_ref()
                        .map(|re| {
                            re.find_iter(&entry.name)
                                .map(|m| byte_range_to_char_span(&entry.name, m.start(), m.end()))
                                .collect()
                        })
                        .unwrap_or_default(),
                    SearchMode::Fuzzy => {
                        idx_buf.clear();
                        let hay = Utf32Str::new(&entry.name, &mut char_buf);
                        fuzzy_pattern
                            .as_ref()
                            .and_then(|p| p.indices(hay, &mut matcher, &mut idx_buf))
                            .map(|_| collapse_indices_to_spans(&idx_buf))
                            .unwrap_or_default()
                    }
                }
            };
            SearchHit { entry: entry.clone(), score, highlight_spans }
        })
        .collect();

    Ok((q, total_matches, hits))
}

fn scan_roots(roots: &[SharedRoot]) -> Vec<FileEntry> {
    let mut results = Vec::new();
    for root in roots {
        let Ok(root_canon) = fs::canonicalize(&root.path) else {
            continue;
        };
        for item in WalkDir::new(&root_canon)
            .skip_hidden(false)
            .follow_links(false)
            .into_iter()
            .flatten()
        {
            let path = item.path();
            if path == root_canon {
                continue;
            }
            let Ok(rel) = path.strip_prefix(&root_canon) else {
                continue;
            };
            let rel_str = rel
                .components()
                .map(|c| c.as_os_str().to_string_lossy())
                .collect::<Vec<_>>()
                .join("/");
            let Ok(meta) = fs::symlink_metadata(&path) else {
                continue;
            };
            // Skip symlinks to prevent escaping shared roots.
            if meta.file_type().is_symlink() {
                continue;
            }
            let name = path
                .file_name()
                .map(|n| n.to_string_lossy().to_string())
                .unwrap_or_default();
            let hidden = rel
                .components()
                .any(|c| c.as_os_str().to_string_lossy().starts_with('.'));
            let kind = if meta.is_dir() {
                FileKind::Directory
            } else {
                FileKind::File
            };
            let mime = if kind == FileKind::Directory {
                "inode/directory".to_string()
            } else {
                mime_guess::from_path(&path).first_or_octet_stream().to_string()
            };
            let category = MediaCategory::from_name_and_mime(&name, &mime);
            let modified_epoch_ms = meta
                .modified()
                .ok()
                .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                .map(|d| d.as_millis() as i64)
                .unwrap_or(0);
            results.push(FileEntry {
                name,
                path: format!("{}/{rel_str}", root.id),
                kind,
                size_bytes: if kind == FileKind::File { meta.len() } else { 0 },
                modified_epoch_ms,
                mime_type: mime,
                category,
                hidden,
                child_count: None,
            });
        }
    }
    results
}

fn find_literal_spans(haystack: &str, needle: &str, case_sensitive: bool) -> Option<Vec<HighlightSpan>> {
    if case_sensitive {
        let mut spans = Vec::new();
        let mut offset = 0;
        while let Some(pos) = haystack[offset..].find(needle) {
            let start = offset + pos;
            let end = start + needle.len();
            spans.push(byte_range_to_char_span(haystack, start, end));
            offset = end;
        }
        if spans.is_empty() { None } else { Some(spans) }
    } else {
        let hay_low = haystack.to_lowercase();
        let needle_low = needle.to_lowercase();
        let mut spans = Vec::new();
        let mut offset = 0;
        while let Some(pos) = hay_low[offset..].find(&needle_low) {
            let start = offset + pos;
            let end = start + needle_low.len();
            spans.push(byte_range_to_char_span(&hay_low, start, end));
            offset = end;
        }
        if spans.is_empty() { None } else { Some(spans) }
    }
}

fn byte_range_to_char_span(s: &str, byte_start: usize, byte_end: usize) -> HighlightSpan {
    let start = s[..byte_start.min(s.len())].chars().count();
    let end = s[..byte_end.min(s.len())].chars().count();
    HighlightSpan { start, end }
}

fn collapse_indices_to_spans(indices: &[u32]) -> Vec<HighlightSpan> {
    if indices.is_empty() {
        return Vec::new();
    }
    let mut sorted = indices.to_vec();
    sorted.sort_unstable();
    sorted.dedup();
    let mut spans = Vec::new();
    let mut start = sorted[0] as usize;
    let mut end = start + 1;
    for idx in sorted.into_iter().skip(1) {
        let i = idx as usize;
        if i == end {
            end += 1;
        } else {
            spans.push(HighlightSpan { start, end });
            start = i;
            end = i + 1;
        }
    }
    spans.push(HighlightSpan { start, end });
    spans
}

fn now_epoch_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

#[cfg(test)]
mod bench {
    use super::*;

    fn synthetic(n: usize) -> Index {
        let words = ["vacation", "report", "invoice", "holiday", "screenshot", "backup", "photo", "movie", "notes", "draft", "final", "scan"];
        let exts = ["jpg", "png", "pdf", "mp4", "txt", "docx", "zip", "md"];
        let entries = (0..n)
            .map(|i| {
                let name = format!("{}_{}_{:06}.{}", words[i % words.len()], words[(i / 7) % words.len()], i, exts[i % exts.len()]);
                FileEntry {
                    path: format!("main/dir{}/{}", i % 500, name),
                    name,
                    kind: FileKind::File,
                    size_bytes: i as u64,
                    modified_epoch_ms: 0,
                    mime_type: "application/octet-stream".into(),
                    category: MediaCategory::Other,
                    hidden: i % 97 == 0,
                    child_count: None,
                }
            })
            .collect();
        Index::new(entries)
    }

    fn q(mode: SearchMode, text: &str) -> SearchQuery {
        SearchQuery { q: text.into(), mode, case_sensitive: false, scope: SearchScope::All,
            path_prefix: None, category: None, include_hidden: false, limit: 100 }
    }

    /// Run with: cargo test -p meshfiles-core --release -- --ignored --nocapture bench_search
    #[test]
    #[ignore]
    fn bench_search_1m_entries() {
        let t = Instant::now();
        let idx = synthetic(1_000_000);
        println!("build 1,000,000-entry index: {:?} (threads: {})", t.elapsed(), rayon::current_num_threads());
        for (label, query) in [
            ("fuzzy   'vcatn rpt'", q(SearchMode::Fuzzy, "vcatn rpt")),
            ("fuzzy   'inv 0042'", q(SearchMode::Fuzzy, "inv 0042")),
            ("literal 'screenshot'", q(SearchMode::Literal, "screenshot")),
            ("regex   '^final_.*\\.pdf$'", q(SearchMode::Regex, r"^final_.*\.pdf$")),
            ("empty query (list all)", q(SearchMode::Fuzzy, "")),
        ] {
            search_index(&idx, &query).unwrap(); // warm-up
            let runs = 5;
            let t = Instant::now();
            let mut total = 0;
            for _ in 0..runs {
                total = search_index(&idx, &query).unwrap().1;
            }
            println!("{label:<28} {:>7.1} ms/query   ({total} matches)", t.elapsed().as_secs_f64() * 1000.0 / runs as f64);
        }
    }
}
