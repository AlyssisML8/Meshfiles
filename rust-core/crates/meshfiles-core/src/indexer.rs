use std::collections::{HashMap, HashSet};
use std::fs::{self, File};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{Instant, UNIX_EPOCH};

use nucleo_matcher::pattern::{CaseMatching, Normalization, Pattern};
use nucleo_matcher::{Config, Matcher, Utf32Str};
use rayon::prelude::*;
use regex::RegexBuilder;
use serde::{Deserialize, Serialize};
use tokio::sync::RwLock;

use crate::error::{MeshError, Result};
use crate::security::{
    is_android_duplicate_mount, is_virtual_kernel_path, load_virtual_mount_points,
};
use crate::types::{
    classify_file_path, ExcludeRuleMode, FileEntry, FileKind, HighlightSpan, MediaCategory,
    ModifiedDatePreset, SearchHit, SearchMode, SearchQuery, SearchResponse, SearchScope, SharedRoot,
};

const DEFAULT_LIMIT: usize = 200;
const MAX_LIMIT: usize = 10_000;

/// Unified cap on how many entries the Rust index holds, however it was built:
/// scanning the shared roots locally or importing a peer's snapshot over the
/// mesh. Local and online indexes therefore stop at the same size.
pub const MAX_INDEX_ENTRIES: usize = 200_000;

/// Directory names never descended into or indexed, at any depth: generated
/// thumbnail caches and package/VCS internals only add stale, noisy entries.
const JUNK_DIR_NAMES: [&str; 4] = [".thumbnails", "node_modules", ".git", ".MeshFilesTrash"];

fn is_junk_dir_name(name: &str) -> bool {
    JUNK_DIR_NAMES.contains(&name)
}

#[derive(Debug, Serialize, Deserialize)]
struct IndexSnapshot {
    version: u64,
    built_at_epoch_ms: i64,
    entries: Vec<FileEntry>,
    /// Whether this snapshot was capped at the entry limit when built.
    #[serde(default)]
    truncated: bool,
}

/// Borrowed twin of `IndexSnapshot` so persisting/exporting never clones the whole index.
#[derive(Serialize)]
struct IndexSnapshotRef<'a> {
    version: u64,
    built_at_epoch_ms: i64,
    entries: &'a [FileEntry],
    truncated: bool,
}

/// Immutable index generation. `lower[i]` is the pre-lowercased name of `entries[i]`
/// so case-insensitive literal search and tie-break sorting never allocate per query.
struct Index {
    entries: Arc<Vec<FileEntry>>,
    lower: Arc<Vec<String>>,
    children: Arc<HashMap<String, Vec<usize>>>,
    child_counts: HashMap<String, (u64, u64)>,
    /// Precomputed `(etag with hidden entries, etag without)` per directory, so a
    /// conditional `/list` can answer `304` without cloning or hashing anything.
    etags: HashMap<String, (u64, u64)>,
    /// Recursive byte sum of indexed files under each directory virtual path.
    dir_sizes: HashMap<String, u64>,
    /// Tombstoned entry indices from fast O(subtree) removals (compacted on rebuild).
    removed: HashSet<usize>,
    /// Deterministic FNV-1a fingerprint of the sorted entry metadata (used to skip
    /// redundant index swaps and zstd snapshot rewrites on idle rebuilds).
    fingerprint: u64,
}

impl Index {
    fn new(mut entries: Vec<FileEntry>) -> Self {
        let mut dir_sizes: HashMap<String, u64> = HashMap::new();
        for entry in &entries {
            if entry.kind == FileKind::File && entry.size_bytes > 0 {
                let mut cur = entry.path.as_str();
                while let Some((parent, _)) = cur.rsplit_once('/') {
                    *dir_sizes.entry(parent.to_owned()).or_insert(0) += entry.size_bytes;
                    cur = parent;
                }
            }
        }
        for entry in &mut entries {
            if entry.kind == FileKind::Directory {
                if let Some(&bytes) = dir_sizes.get(&entry.path) {
                    entry.size_bytes = bytes;
                }
            }
        }
        // Precompute lowercase names once and sort by index so the comparator does zero heap allocations.
        let lower_tmp: Vec<String> = entries.iter().map(|e| e.name.to_lowercase()).collect();
        let mut order: Vec<usize> = (0..entries.len()).collect();
        order.sort_unstable_by(|&ia, &ib| {
            let a = &entries[ia];
            let b = &entries[ib];
            let parent_a = a.path.rsplit_once('/').map(|(p, _)| p).unwrap_or("");
            let parent_b = b.path.rsplit_once('/').map(|(p, _)| p).unwrap_or("");
            parent_a.cmp(parent_b).then_with(|| match (a.kind, b.kind) {
                (FileKind::Directory, FileKind::File) => std::cmp::Ordering::Less,
                (FileKind::File, FileKind::Directory) => std::cmp::Ordering::Greater,
                _ => lower_tmp[ia].cmp(&lower_tmp[ib]),
            })
        });
        let mut entry_slots: Vec<Option<FileEntry>> = entries.into_iter().map(Some).collect();
        let mut lower_slots: Vec<Option<String>> = lower_tmp.into_iter().map(Some).collect();
        let mut sorted_entries = Vec::with_capacity(order.len());
        let mut sorted_lower = Vec::with_capacity(order.len());
        for idx in order {
            sorted_entries.push(entry_slots[idx].take().expect("unique index"));
            sorted_lower.push(lower_slots[idx].take().expect("unique index"));
        }
        let entries = sorted_entries;
        let lower = sorted_lower;
        let mut children: HashMap<String, Vec<usize>> = HashMap::new();
        for (entry_id, entry) in entries.iter().enumerate() {
            let parent = entry.path.rsplit_once('/').map(|(p, _)| p).unwrap_or("");
            children.entry(parent.to_owned()).or_default().push(entry_id);
            if entry.kind == FileKind::Directory {
                children.entry(entry.path.clone()).or_default();
            }
        }
        let child_counts: HashMap<String, (u64, u64)> = children
            .iter()
            .map(|(dir, ids)| {
                let visible = ids.iter().filter(|&&id| !entries[id].hidden).count() as u64;
                (dir.clone(), (visible, ids.len() as u64))
            })
            .collect();
        let etags = children
            .iter()
            .map(|(dir, ids)| {
                let count_of = |e: &FileEntry, include_hidden: bool| {
                    if e.kind == FileKind::Directory {
                        child_counts.get(&e.path).map_or(0, |counts| {
                            if include_hidden { counts.1 } else { counts.0 }
                        })
                    } else {
                        0
                    }
                };
                let all = etag_of(ids.iter().map(|&i| &entries[i]).map(|e| (e, count_of(e, true))));
                let visible = etag_of(ids.iter().map(|&i| &entries[i]).filter(|e| !e.hidden).map(|e| (e, count_of(e, false))));
                (dir.clone(), (all, visible))
            })
            .collect();
        let fingerprint = entries_fingerprint(&entries);
        Self {
            entries: Arc::new(entries),
            lower: Arc::new(lower),
            children: Arc::new(children),
            child_counts,
            etags,
            dir_sizes,
            removed: HashSet::new(),
            fingerprint,
        }
    }

    fn alive_entries(&self) -> Vec<FileEntry> {
        if self.removed.is_empty() {
            (*self.entries).clone()
        } else {
            self.entries
                .iter()
                .enumerate()
                .filter(|(i, _)| !self.removed.contains(i))
                .map(|(_, e)| e.clone())
                .collect()
        }
    }

    fn find_alive_id(&self, virtual_path: &str) -> Option<usize> {
        let parent = virtual_path.rsplit_once('/').map(|(p, _)| p).unwrap_or("");
        self.children.get(parent)?.iter().copied().find(|&id| {
            !self.removed.contains(&id) && self.entries[id].path == virtual_path
        })
    }

    /// O(subtree) removal that shares `entries`, `lower`, and `children` via `Arc`
    /// without cloning or re-sorting the whole index.
    fn without_prefix(&self, virtual_path: &str) -> Option<Self> {
        let target = virtual_path.trim_matches('/');
        if target.is_empty() {
            return None;
        }
        let root_id = self.find_alive_id(target)?;
        let mut to_remove: Vec<usize> = Vec::new();
        let mut stack: Vec<usize> = vec![root_id];
        while let Some(id) = stack.pop() {
            to_remove.push(id);
            if self.entries[id].kind == FileKind::Directory {
                if let Some(sub_ids) = self.children.get(&self.entries[id].path) {
                    for &sub_id in sub_ids {
                        if !self.removed.contains(&sub_id) {
                            stack.push(sub_id);
                        }
                    }
                }
            }
        }
        let mut removed = self.removed.clone();
        let mut dir_sizes = self.dir_sizes.clone();
        let mut child_counts = self.child_counts.clone();
        let mut etags = self.etags.clone();
        for &id in &to_remove {
            removed.insert(id);
        }
        let mut dirty_etags: HashSet<&str> = HashSet::new();
        for &id in &to_remove {
            let entry = &self.entries[id];
            let p = entry.path.rsplit_once('/').map(|(par, _)| par).unwrap_or("");
            dirty_etags.insert(p);
            if entry.kind == FileKind::File && entry.size_bytes > 0 {
                let mut cur = entry.path.as_str();
                while let Some((anc, _)) = cur.rsplit_once('/') {
                    dirty_etags.insert(anc);
                    if let Some(sz) = dir_sizes.get_mut(anc) {
                        *sz = sz.saturating_sub(entry.size_bytes);
                    }
                    cur = anc;
                }
            }
            if let Some(counts) = child_counts.get_mut(p) {
                if !entry.hidden {
                    counts.0 = counts.0.saturating_sub(1);
                }
                counts.1 = counts.1.saturating_sub(1);
            }
        }
        for dir in dirty_etags {
            if let Some(ids) = self.children.get(dir) {
                let count_of = |e: &FileEntry, include_hidden: bool| {
                    if e.kind == FileKind::Directory {
                        child_counts.get(&e.path).map_or(0, |counts| {
                            if include_hidden { counts.1 } else { counts.0 }
                        })
                    } else {
                        0
                    }
                };
                let all = etag_of(
                    ids.iter()
                        .filter(|id| !removed.contains(id))
                        .map(|&i| &self.entries[i])
                        .map(|e| (e, count_of(e, true))),
                );
                let visible = etag_of(
                    ids.iter()
                        .filter(|id| !removed.contains(id))
                        .map(|&i| &self.entries[i])
                        .filter(|e| !e.hidden)
                        .map(|e| (e, count_of(e, false))),
                );
                etags.insert(dir.to_owned(), (all, visible));
            }
        }
        Some(Self {
            entries: Arc::clone(&self.entries),
            lower: Arc::clone(&self.lower),
            children: Arc::clone(&self.children),
            child_counts,
            etags,
            dir_sizes,
            removed,
            fingerprint: 0,
        })
    }

    /// O(1) ETag for a directory listing; identical to the ETag `list` would return.
    fn etag(&self, path: &str, include_hidden: bool) -> Option<String> {
        let (all, visible) = *self.etags.get(path)?;
        Some(format_etag(if include_hidden { all } else { visible }))
    }

    fn list(&self, path: &str, include_hidden: bool) -> Option<(Vec<FileEntry>, String)> {
        let child_ids = self.children.get(path)?;
        let entries = child_ids
            .iter()
            .filter(|id| !self.removed.contains(id))
            .map(|&id| &self.entries[id])
            .filter(|entry| include_hidden || !entry.hidden)
            .cloned()
            .map(|mut entry| {
                if entry.kind == FileKind::Directory {
                    let (visible, total) = self.child_counts(&entry.path);
                    entry.child_count = Some(if include_hidden { total } else { visible });
                    entry.visible_child_count = Some(visible);
                    entry.total_child_count = Some(total);
                }
                entry
            })
            .collect::<Vec<_>>();
        let etag = self.etag(path, include_hidden)?;
        Some((entries, etag))
    }

    fn child_count(&self, path: &str, include_hidden: bool) -> u64 {
        let (visible, total) = self.child_counts(path);
        if include_hidden { total } else { visible }
    }

    /// `(visible, total)` direct-child counts for `path` (hidden entries excluded/included).
    fn child_counts(&self, path: &str) -> (u64, u64) {
        self.child_counts.get(path).copied().unwrap_or((0, 0))
    }
}

fn entries_fingerprint(entries: &[FileEntry]) -> u64 {
    let mut hash = 0xcbf29ce484222325u64;
    for byte in (entries.len() as u64).to_le_bytes() {
        hash ^= u64::from(byte);
        hash = hash.wrapping_mul(0x100000001b3);
    }
    for entry in entries {
        for byte in entry
            .path
            .as_bytes()
            .iter()
            .copied()
            .chain(entry.size_bytes.to_le_bytes())
            .chain(entry.modified_epoch_ms.to_le_bytes())
            .chain([entry.kind as u8, entry.hidden as u8])
        {
            hash ^= u64::from(byte);
            hash = hash.wrapping_mul(0x100000001b3);
        }
    }
    hash
}

pub(crate) fn directory_etag(entries: &[FileEntry]) -> String {
    format_etag(etag_of(entries.iter().map(|e| (e, e.child_count.unwrap_or(0)))))
}

fn format_etag(hash: u64) -> String {
    format!("\"{hash:016x}\"")
}

/// Metadata-only FNV fingerprint (name, size, mtime, child count, kind): no filesystem
/// stats and no cryptographic hashing.
fn etag_of<'a>(items: impl Iterator<Item = (&'a FileEntry, u64)>) -> u64 {
    let mut hash = 0xcbf29ce484222325u64;
    for (entry, child_count) in items {
        for byte in entry.name.as_bytes()
            .iter()
            .copied()
            .chain(entry.size_bytes.to_le_bytes())
            .chain(entry.modified_epoch_ms.to_le_bytes())
            .chain(child_count.to_le_bytes())
            .chain([entry.kind as u8])
        {
            hash ^= u64::from(byte);
            hash = hash.wrapping_mul(0x100000001b3);
        }
    }
    hash
}

/// Deduplicates overlapping shared roots by canonical path so a subfolder of an
/// already-shared parent root is indexed and exposed once under the parent's
/// canonical path, regardless of root ordering.
pub(crate) fn deduplicate_roots(roots: &[SharedRoot]) -> Vec<SharedRoot> {
    let canonical: Vec<Option<PathBuf>> = roots
        .iter()
        .map(|root| fs::canonicalize(&root.path).ok())
        .collect();

    let mut kept = Vec::with_capacity(roots.len());
    let mut seen_canon: HashSet<PathBuf> = HashSet::new();

    for (idx, root) in roots.iter().enumerate() {
        let Some(canon) = &canonical[idx] else {
            kept.push(root.clone());
            continue;
        };
        let has_ancestor = canonical.iter().enumerate().any(|(other_idx, other)| {
            if other_idx == idx {
                return false;
            }
            let Some(other_canon) = other else {
                return false;
            };
            // Never let `/` swallow explicit user roots like `/storage/emulated/0`.
            *other_canon != Path::new("/") && canon != other_canon && canon.starts_with(other_canon)
        });
        if has_ancestor {
            continue;
        }
        if !seen_canon.insert(canon.clone()) {
            continue;
        }
        kept.push(root.clone());
    }
    kept
}

/// Read-optimized Everything-style in-memory index.
/// Readers clone an `Arc<Index>` generation, so searches never block on refreshes.
#[derive(Clone)]
pub struct FileIndexer {
    raw_roots: Arc<Vec<SharedRoot>>,
    roots: Arc<Vec<SharedRoot>>,
    snapshot_path: PathBuf,
    index: Arc<RwLock<Arc<Index>>>,
    version: Arc<AtomicU64>,
    rebuilding: Arc<AtomicBool>,
    max_entries: usize,
    skip_root_scan: bool,
    excluded_paths: Arc<Vec<String>>,
    /// Whether the current index generation was capped at `max_entries`.
    truncated: Arc<AtomicBool>,
}

impl FileIndexer {
    pub fn new(roots: Vec<SharedRoot>, state_dir: impl AsRef<Path>) -> Self {
        Self::with_options(roots, state_dir, MAX_INDEX_ENTRIES, false)
    }

    /// Like [`Self::new`] but with an explicit entry cap (tests use a small cap).
    pub fn with_max_entries(roots: Vec<SharedRoot>, state_dir: impl AsRef<Path>, max_entries: usize) -> Self {
        Self::with_options(roots, state_dir, max_entries, false)
    }

    pub fn with_options(
        roots: Vec<SharedRoot>,
        state_dir: impl AsRef<Path>,
        max_entries: usize,
        skip_root_scan: bool,
    ) -> Self {
        Self::with_options_and_excludes(roots, state_dir, max_entries, skip_root_scan, Vec::new())
    }

    pub fn with_options_and_excludes(
        roots: Vec<SharedRoot>,
        state_dir: impl AsRef<Path>,
        max_entries: usize,
        skip_root_scan: bool,
        excluded_paths: Vec<String>,
    ) -> Self {
        let snapshot_path = state_dir.as_ref().join("index.snapshot.zst");
        let deduped = deduplicate_roots(&roots);
        Self {
            raw_roots: Arc::new(roots),
            roots: Arc::new(deduped),
            snapshot_path,
            index: Arc::new(RwLock::new(Arc::new(Index::new(Vec::new())))),
            version: Arc::new(AtomicU64::new(0)),
            rebuilding: Arc::new(AtomicBool::new(false)),
            max_entries,
            skip_root_scan,
            excluded_paths: Arc::new(excluded_paths),
            truncated: Arc::new(AtomicBool::new(false)),
        }
    }

    pub fn skip_root_scan(&self) -> bool {
        self.skip_root_scan
    }

    pub fn excluded_paths(&self) -> Vec<String> {
        (*self.excluded_paths).clone()
    }

    pub fn roots(&self) -> Vec<SharedRoot> {
        (*self.raw_roots).clone()
    }

    pub(crate) fn canonical_roots(&self) -> Vec<SharedRoot> {
        (*self.roots).clone()
    }

    pub fn state_dir(&self) -> PathBuf {
        self.snapshot_path.parent().map(Path::to_path_buf).unwrap_or_default()
    }

    pub fn max_entries(&self) -> usize {
        self.max_entries
    }

    /// Whether the current index was capped at `max_entries` and files were skipped.
    pub fn is_truncated(&self) -> bool {
        self.truncated.load(Ordering::Relaxed)
    }

    pub fn version(&self) -> u64 {
        self.version.load(Ordering::Relaxed)
    }

    pub async fn count(&self) -> usize {
        let idx = self.index.read().await;
        idx.entries.len().saturating_sub(idx.removed.len())
    }

    /// Returns one directory's indexed children and a metadata-only ETag.
    pub async fn list_directory(
        &self,
        path: &str,
        include_hidden: bool,
    ) -> Option<(Vec<FileEntry>, String)> {
        let index = self.index.read().await.clone();
        index.list(path.trim_matches('/'), include_hidden)
    }

    /// ETag of one directory's listing without materialising it (`None` if not indexed).
    pub async fn dir_etag(&self, path: &str, include_hidden: bool) -> Option<String> {
        let index = self.index.read().await.clone();
        index.etag(path.trim_matches('/'), include_hidden)
    }

    /// `(visible, total)` direct-child counts for `virtual_path` from this index,
    /// or `None` when the path is not in the index at all.
    pub async fn child_counts_for(&self, virtual_path: &str) -> Option<(u64, u64)> {
        let index = self.index.read().await.clone();
        let key = virtual_path.trim_matches('/');
        if index.children.contains_key(key) {
            Some(index.child_counts(key))
        } else {
            None
        }
    }

    /// Batch lookup of indexed recursive folder byte sizes for virtual paths.
    pub async fn dir_sizes_for(&self, paths: &[String]) -> HashMap<String, u64> {
        let index = self.index.read().await.clone();
        paths
            .iter()
            .filter_map(|p| {
                index
                    .dir_sizes
                    .get(p.trim_matches('/'))
                    .map(|&bytes| (p.clone(), bytes))
            })
            .collect()
    }

    /// Immediately removes `virtual_path` (and all descendants) from the live in-memory index
    /// using O(subtree) tombstones instead of cloning/re-sorting the entire index.
    pub async fn remove_prefix(&self, virtual_path: &str) {
        let target = virtual_path.trim_matches('/');
        if target.is_empty() {
            return;
        }
        let mut guard = self.index.write().await;
        if let Some(next) = guard.without_prefix(target) {
            *guard = Arc::new(next);
            self.version.fetch_add(1, Ordering::Relaxed);
        }
    }

    /// Immediately renames/moves `from_virtual` (and any descendants) to `to_virtual` in memory.
    pub async fn move_prefix(&self, from_virtual: &str, to_virtual: &str) {
        let from_clean = from_virtual.trim_matches('/');
        let to_clean = to_virtual.trim_matches('/');
        if from_clean.is_empty() || to_clean.is_empty() || from_clean == to_clean {
            return;
        }
        let from_slash = format!("{from_clean}/");
        let to_slash = format!("{to_clean}/");
        let new_name = to_clean.rsplit('/').next().unwrap_or(to_clean).to_string();
        let to_hidden = to_clean.split('/').any(|seg| seg.starts_with('.'));

        let current = self.index.read().await.clone();
        let mut next_entries = current.alive_entries();
        let mut changed = false;
        for entry in &mut next_entries {
            if entry.path == from_clean {
                entry.path = to_clean.to_string();
                entry.name = new_name.clone();
                entry.hidden = to_hidden;
                if entry.kind == FileKind::File {
                    entry.category = MediaCategory::from_name_and_mime(&entry.name, &entry.mime_type);
                }
                changed = true;
            } else if let Some(rest) = entry.path.strip_prefix(&from_slash) {
                entry.path = format!("{to_slash}{rest}");
                entry.hidden = entry.path.split('/').any(|seg| seg.starts_with('.'));
                changed = true;
            }
        }
        if !changed {
            return;
        }
        if let Ok(built) = tokio::task::spawn_blocking(move || Arc::new(Index::new(next_entries))).await {
            *self.index.write().await = built;
            self.version.fetch_add(1, Ordering::Relaxed);
        }
    }

    /// Immediately inserts or updates a single entry in memory (no-op if unchanged).
    pub async fn upsert_entry(&self, entry: FileEntry) {
        let current = self.index.read().await.clone();
        if let Some(id) = current.find_alive_id(&entry.path) {
            let ex = &current.entries[id];
            if ex.kind == entry.kind
                && ex.size_bytes == entry.size_bytes
                && ex.modified_epoch_ms == entry.modified_epoch_ms
            {
                return;
            }
        }
        let mut next_entries = current.alive_entries();
        if let Some(existing) = next_entries.iter_mut().find(|e| e.path == entry.path) {
            *existing = entry;
        } else {
            next_entries.push(entry);
        }
        if let Ok(built) = tokio::task::spawn_blocking(move || Arc::new(Index::new(next_entries))).await {
            *self.index.write().await = built;
            self.version.fetch_add(1, Ordering::Relaxed);
        }
    }

    pub async fn root_entries(&self, include_hidden: bool) -> (Vec<FileEntry>, String) {
        let index = self.index.read().await.clone();
        let mut entries = self
            .roots
            .iter()
            .filter(|root| include_hidden || !root.id.starts_with('.'))
            .map(|root| FileEntry {
                name: root.label.clone(),
                path: root.id.clone(),
                kind: FileKind::Directory,
                size_bytes: index.dir_sizes.get(&root.id).copied().unwrap_or(0),
                modified_epoch_ms: 0,
                mime_type: "inode/directory".into(),
                category: MediaCategory::Other,
                hidden: false,
                child_count: Some(index.child_count(&root.id, include_hidden)),
                visible_child_count: Some(index.child_counts(&root.id).0),
                total_child_count: Some(index.child_counts(&root.id).1),
            })
            .collect::<Vec<_>>();
        entries.sort_by(|a, b| a.name.to_lowercase().cmp(&b.name.to_lowercase()));
        let etag = directory_etag(&entries);
        (entries, etag)
    }

    /// Loads a persisted zstd-compressed index snapshot if available.
    pub async fn load_snapshot(&self) -> Result<bool> {
        if !self.snapshot_path.exists() {
            return Ok(false);
        }
        let path = self.snapshot_path.clone();
        let mut decoded: IndexSnapshot = tokio::task::spawn_blocking(move || -> Result<IndexSnapshot> {
            let file = File::open(&path)?;
            let mut decoder = zstd::stream::Decoder::new(file)?;
            let mut raw = Vec::new();
            decoder.read_to_end(&mut raw)?;
            Ok(serde_json::from_slice(&raw)?)
        })
        .await
        .map_err(|e| MeshError::Server(e.to_string()))??;

        let over_cap = decoded.entries.len() > self.max_entries;
        decoded.entries.truncate(self.max_entries);
        let truncated = decoded.truncated || over_cap;
        self.install_if_empty(decoded.entries, decoded.version, truncated).await;
        Ok(true)
    }

    async fn install_if_empty(&self, mut entries: Vec<FileEntry>, version: u64, truncated: bool) {
        if self.version() > 0 {
            return;
        }
        for entry in &mut entries {
            if entry.kind == FileKind::File && !entry.name.to_ascii_lowercase().ends_with(".ts") {
                entry.category = MediaCategory::from_name_and_mime(&entry.name, &entry.mime_type);
            }
        }
        let built = tokio::task::spawn_blocking(move || Arc::new(Index::new(entries)))
            .await
            .unwrap_or_else(|_| Arc::new(Index::new(Vec::new())));
        let mut guard = self.index.write().await;
        if self.version() > 0 {
            return;
        }
        *guard = built;
        self.truncated.store(truncated, Ordering::Relaxed);
        self.version.store(version, Ordering::Relaxed);
    }

    async fn install(&self, mut entries: Vec<FileEntry>, version: u64, truncated: bool) {
        for entry in &mut entries {
            if entry.kind == FileKind::File && !entry.name.to_ascii_lowercase().ends_with(".ts") {
                entry.category = MediaCategory::from_name_and_mime(&entry.name, &entry.mime_type);
            }
        }
        let built = tokio::task::spawn_blocking(move || Arc::new(Index::new(entries)))
            .await
            .unwrap_or_else(|_| Arc::new(Index::new(Vec::new())));
        *self.index.write().await = built;
        self.truncated.store(truncated, Ordering::Relaxed);
        self.version.store(version, Ordering::Relaxed);
    }

    /// Traverses the filesystem (capped at `max_entries`) and atomically swaps the index.
    pub async fn rebuild(&self) -> Result<usize> {
        let roots = self.roots.clone();
        let max_entries = self.max_entries;
        let skip_root_scan = self.skip_root_scan;
        let excluded_paths = self.excluded_paths.clone();
        let (scanned, scanned_truncated) =
            tokio::task::spawn_blocking(move || scan_roots(&roots, max_entries, skip_root_scan, &excluded_paths))
                .await
                .map_err(|e| MeshError::Server(e.to_string()))?;
        let built = tokio::task::spawn_blocking(move || Arc::new(Index::new(scanned)))
            .await
            .map_err(|e| MeshError::Server(e.to_string()))?;

        let count = built.entries.len();
        {
            let current = self.index.read().await;
            if current.removed.is_empty()
                && current.fingerprint == built.fingerprint
                && current.entries.len() == count
                && self.is_truncated() == scanned_truncated
                && self.snapshot_path.exists()
            {
                return Ok(count);
            }
        }
        let next_ver = self.version.fetch_add(1, Ordering::Relaxed) + 1;
        *self.index.write().await = built.clone();
        self.truncated.store(scanned_truncated, Ordering::Relaxed);

        let snapshot_path = self.snapshot_path.clone();
        let _ = tokio::task::spawn_blocking(move || -> Result<()> {
            if let Some(parent) = snapshot_path.parent() {
                fs::create_dir_all(parent)?;
            }
            let bytes = serde_json::to_vec(&IndexSnapshotRef {
                version: next_ver,
                built_at_epoch_ms: now_epoch_ms(),
                entries: &built.entries,
                truncated: scanned_truncated,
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
        let truncated = self.is_truncated();
        tokio::task::spawn_blocking(move || -> Result<Vec<u8>> {
            let alive = if index.removed.is_empty() { None } else { Some(index.alive_entries()) };
            let slice = alive.as_deref().unwrap_or(&index.entries);
            let json = serde_json::to_vec(&IndexSnapshotRef {
                version,
                built_at_epoch_ms: now_epoch_ms(),
                entries: slice,
                truncated,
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
        let mut decoded: IndexSnapshot = tokio::task::spawn_blocking(move || -> Result<IndexSnapshot> {
            let mut decoder = zstd::stream::Decoder::new(&owned[..])?;
            let mut raw = Vec::new();
            decoder.read_to_end(&mut raw)?;
            Ok(serde_json::from_slice(&raw)?)
        })
        .await
        .map_err(|e| MeshError::Server(e.to_string()))??;
        let over_cap = decoded.entries.len() > self.max_entries;
        decoded.entries.truncate(self.max_entries);
        let truncated = decoded.truncated || over_cap;
        let len = decoded.entries.len();
        self.install(decoded.entries, decoded.version, truncated).await;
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
        let (q, total_matches, total_size_bytes, hits) =
            tokio::task::spawn_blocking(move || {
                search_entries_with_removed(
                    &index.entries,
                    &index.lower,
                    Some(&index.child_counts),
                    if index.removed.is_empty() { None } else { Some(&index.removed) },
                    &query,
                )
            })
            .await
            .map_err(|e| MeshError::Server(e.to_string()))??;
        Ok(SearchResponse {
            query: q,
            duration_ms: started.elapsed().as_millis() as u64,
            total_matches,
            total_size_bytes,
            index_version,
            truncated: self.is_truncated(),
            hits,
        })
    }
}

#[cfg(test)]
fn search_index(index: &Index, query: &SearchQuery) -> Result<(String, usize, Vec<SearchHit>)> {
    search_entries(&index.entries, &index.lower, Some(&index.child_counts), query)
}

#[cfg(test)]
pub(crate) fn search_entries(
    entries: &[FileEntry],
    lower: &[String],
    child_counts: Option<&HashMap<String, (u64, u64)>>,
    query: &SearchQuery,
) -> Result<(String, usize, Vec<SearchHit>)> {
    let (q, total_matches, _bytes, hits) = search_entries_with_size(entries, lower, child_counts, query)?;
    Ok((q, total_matches, hits))
}

pub(crate) fn search_entries_with_size(
    entries: &[FileEntry],
    lower: &[String],
    child_counts: Option<&HashMap<String, (u64, u64)>>,
    query: &SearchQuery,
) -> Result<(String, usize, u64, Vec<SearchHit>)> {
    search_entries_with_removed(entries, lower, child_counts, None, query)
}

pub(crate) fn search_entries_with_removed(
    entries: &[FileEntry],
    lower: &[String],
    child_counts: Option<&HashMap<String, (u64, u64)>>,
    removed: Option<&HashSet<usize>>,
    query: &SearchQuery,
) -> Result<(String, usize, u64, Vec<SearchHit>)> {
    let q = query.q.trim().to_string();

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

    let preset_after_ms = query.modified_preset.map(|preset| {
        let delta_ms = match preset {
            ModifiedDatePreset::Last24Hours => 24 * 60 * 60 * 1000i64,
            ModifiedDatePreset::Last7Days => 7 * 24 * 60 * 60 * 1000i64,
            ModifiedDatePreset::Last30Days => 30 * 24 * 60 * 60 * 1000i64,
        };
        now_epoch_ms().saturating_sub(delta_ms)
    });
    let effective_after_ms = match (query.modified_after_ms, preset_after_ms) {
        (Some(a), Some(b)) => Some(a.max(b)),
        (Some(a), None) => Some(a),
        (None, Some(b)) => Some(b),
        (None, None) => None,
    };
    let ext_suffixes: Vec<String> = query
        .extensions
        .iter()
        .map(|s| s.trim().trim_start_matches('.').to_ascii_lowercase())
        .filter(|s| !s.is_empty())
        .map(|s| format!(".{s}"))
        .collect();
    let prepared_exclude_rules: Vec<(String, String, ExcludeRuleMode)> = query
        .exclude_rules
        .iter()
        .filter_map(|r| {
            let t = r.text.trim().trim_matches('/');
            if t.is_empty() {
                return None;
            }
            let low = t.to_lowercase();
            let ext_suffix = if low.starts_with('.') { low.clone() } else { format!(".{low}") };
            Some((low, ext_suffix, r.mode))
        })
        .collect();
    let exclude_ext_suffixes: Vec<String> = query
        .exclude_extensions
        .iter()
        .map(|s| s.trim().trim_start_matches('.').to_ascii_lowercase())
        .filter(|s| !s.is_empty())
        .map(|s| format!(".{s}"))
        .collect();
    let exclude_raw = query.exclude.as_deref().map(str::trim).unwrap_or("");
    let exclude_regex = if query.mode == SearchMode::Regex && !exclude_raw.is_empty() {
        Some(
            RegexBuilder::new(exclude_raw)
                .case_insensitive(!query.case_sensitive)
                .build()
                .map_err(|e| MeshError::InvalidRegex(format!("exclude regex: {e}")))?,
        )
    } else {
        None
    };
    let exclude_terms: Vec<String> = if query.mode != SearchMode::Regex && !exclude_raw.is_empty() {
        exclude_raw
            .split([',', ' '])
            .map(|s| s.trim())
            .filter(|s| !s.is_empty())
            .map(|s| if query.case_sensitive { s.to_string() } else { s.to_lowercase() })
            .collect()
    } else {
        Vec::new()
    };

    let passes = |i: usize| -> bool {
        if removed.is_some_and(|r| r.contains(&i)) {
            return false;
        }
        let e = &entries[i];
        if !query.include_hidden && e.hidden {
            return false;
        }
        if let Some(kind) = query.kind {
            if e.kind != kind {
                return false;
            }
        }
        if let Some(before) = query.modified_before_ms {
            if e.modified_epoch_ms >= before {
                return false;
            }
        }
        if let Some(after) = effective_after_ms {
            if e.modified_epoch_ms <= after {
                return false;
            }
        }
        if let Some(cat) = query.category {
            if e.kind == FileKind::Directory || e.category != cat {
                return false;
            }
        }
        let has_ext_filter = !ext_suffixes.is_empty() || query.no_extension;
        if has_ext_filter {
            if e.kind == FileKind::Directory {
                return false;
            }
            let ext_ok = ext_suffixes.iter().any(|s| lower[i].ends_with(s.as_str()));
            let no_ext_ok = query.no_extension && has_no_extension(&e.name);
            if !ext_ok && !no_ext_ok {
                return false;
            }
        }
        if !exclude_ext_suffixes.is_empty()
            && e.kind == FileKind::File
            && exclude_ext_suffixes.iter().any(|s| lower[i].ends_with(s.as_str()))
        {
            return false;
        }
        if let Some(re) = &exclude_regex {
            if re.is_match(&e.name) {
                return false;
            }
        }
        if !exclude_terms.is_empty() {
            let hay = if query.case_sensitive { e.name.as_str() } else { lower[i].as_str() };
            if exclude_terms.iter().any(|t| hay.contains(t.as_str())) {
                return false;
            }
        }
        if !prepared_exclude_rules.is_empty() {
            let rel = if let Some(prefix_slash) = &folder_prefix_slash {
                e.path.strip_prefix(prefix_slash.as_str()).unwrap_or(e.path.as_str())
            } else {
                e.path.split_once('/').map(|(_, r)| r).unwrap_or(e.path.as_str())
            };
            for (text_low, ext_suffix, mode) in &prepared_exclude_rules {
                let name_hit = *mode != ExcludeRuleMode::Extension
                    && rel.split('/').any(|seg| seg.eq_ignore_ascii_case(text_low));
                let ext_hit = *mode != ExcludeRuleMode::Name
                    && e.kind == FileKind::File
                    && lower[i].len() > ext_suffix.len()
                    && lower[i].ends_with(ext_suffix.as_str());
                if name_hit || ext_hit {
                    return false;
                }
            }
        }
        if let (Some(prefix), Some(prefix_slash)) = (&folder_prefix, &folder_prefix_slash) {
            if e.path != *prefix && !e.path.starts_with(prefix_slash.as_str()) {
                return false;
            }
            if let Some(max_d) = query.max_depth {
                if e.path == *prefix {
                    return false;
                }
                let rel = &e.path[prefix_slash.len()..];
                let depth = rel.bytes().filter(|&b| b == b'/').count();
                if depth > max_d {
                    return false;
                }
            }
        } else if let Some(max_d) = query.max_depth {
            let rel = e.path.split_once('/').map(|(_, r)| r).unwrap_or("");
            let depth = rel.bytes().filter(|&b| b == b'/').count();
            if depth > max_d {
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
                let q_chars: Vec<char> = if query.case_sensitive {
                    q.chars().collect()
                } else {
                    needle_low.chars().collect()
                };
                let max_dist = max_levenshtein_distance(q_chars.len());
                (0..entries.len())
                    .into_par_iter()
                    .map_init(
                        || (Matcher::new(Config::DEFAULT), Vec::<char>::new(), Vec::<char>::new(), Vec::<usize>::new(), Vec::<usize>::new(), Vec::<usize>::new(), Vec::<usize>::new()),
                        |(matcher, utf_buf, hay_chars, prev, curr, prev_start, curr_start), i| {
                            if !passes(i) {
                                return None;
                            }
                            let hay_str = if query.case_sensitive {
                                entries[i].name.as_str()
                            } else {
                                lower[i].as_str()
                            };
                            if let Some((dist, _s, _e)) = best_levenshtein_substring(
                                &q_chars,
                                hay_str,
                                max_dist,
                                hay_chars,
                                prev,
                                curr,
                                prev_start,
                                curr_start,
                            ) {
                                let len_pen = (entries[i].name.len() as i64).min(300);
                                return Some((i, 2000 - (dist as i64) * 350 - len_pen));
                            }
                            // Fallback: initialism match via word/CamelCase initials (+ nucleo score sanity).
                            if q_chars.len() >= 2 && match_initialism(&entries[i].name, &q_chars, query.case_sensitive).is_some() {
                                let hay = Utf32Str::new(&entries[i].name, utf_buf);
                                let bonus = pattern.score(hay, matcher).unwrap_or(1) as i64;
                                return Some((i, 700 + bonus.min(200) - (entries[i].name.len() as i64).min(150)));
                            }
                            None
                        },
                    )
                    .flatten()
                    .collect()
            }
        }
    };

    // Phase 2: total count & byte size across all matches, then top `limit`.
    let total_matches = scored.len();
    let total_size_bytes: u64 = scored
        .iter()
        .map(|(i, _)| if entries[*i].kind == FileKind::File { entries[*i].size_bytes } else { 0 })
        .sum();
    let limit = if query.limit == 0 { DEFAULT_LIMIT } else { query.limit.min(MAX_LIMIT) };
    let sort_mode = query.sort.as_deref().unwrap_or("relevance");
    let cmp = |a: &(usize, i64), b: &(usize, i64)| match sort_mode {
        "modified_desc" => entries[b.0]
            .modified_epoch_ms
            .cmp(&entries[a.0].modified_epoch_ms)
            .then_with(|| lower[a.0].cmp(&lower[b.0])),
        "modified_asc" => entries[a.0]
            .modified_epoch_ms
            .cmp(&entries[b.0].modified_epoch_ms)
            .then_with(|| lower[a.0].cmp(&lower[b.0])),
        "size_desc" => entries[b.0]
            .size_bytes
            .cmp(&entries[a.0].size_bytes)
            .then_with(|| lower[a.0].cmp(&lower[b.0])),
        "size_asc" => entries[a.0]
            .size_bytes
            .cmp(&entries[b.0].size_bytes)
            .then_with(|| lower[a.0].cmp(&lower[b.0])),
        "name_asc" => lower[a.0].cmp(&lower[b.0]).then_with(|| a.0.cmp(&b.0)),
        "name_desc" => lower[b.0].cmp(&lower[a.0]).then_with(|| a.0.cmp(&b.0)),
        _ => b
            .1
            .cmp(&a.1)
            .then_with(|| lower[a.0].cmp(&lower[b.0]))
            .then_with(|| a.0.cmp(&b.0)),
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
                        let q_chars: Vec<char> = if query.case_sensitive {
                            q.chars().collect()
                        } else {
                            needle_low.chars().collect()
                        };
                        let hay_str = if query.case_sensitive {
                            entry.name.clone()
                        } else {
                            lower[i].clone()
                        };
                        let max_dist = max_levenshtein_distance(q_chars.len());
                        let (mut hc, mut p, mut c, mut ps, mut cs) = (Vec::new(), Vec::new(), Vec::new(), Vec::new(), Vec::new());
                        if let Some((_d, s, e)) = best_levenshtein_substring(&q_chars, &hay_str, max_dist, &mut hc, &mut p, &mut c, &mut ps, &mut cs) {
                            vec![HighlightSpan { start: s, end: e }]
                        } else if let Some(indices) = match_initialism(&entry.name, &q_chars, query.case_sensitive) {
                            collapse_indices_to_spans(&indices)
                        } else {
                            idx_buf.clear();
                            let hay = Utf32Str::new(&entry.name, &mut char_buf);
                            fuzzy_pattern
                                .as_ref()
                                .and_then(|pat| pat.indices(hay, &mut matcher, &mut idx_buf))
                                .map(|_| collapse_indices_to_spans(&idx_buf))
                                .unwrap_or_default()
                        }
                    }
                }
            };
            let mut entry = entry.clone();
            if entry.kind == FileKind::Directory {
                if let Some((visible, total)) = child_counts.and_then(|m| m.get(&entry.path).copied()) {
                    entry.child_count = Some(if query.include_hidden { total } else { visible });
                    entry.visible_child_count = Some(visible);
                    entry.total_child_count = Some(total);
                }
            }
            SearchHit { entry, score, highlight_spans }
        })
        .collect();

    Ok((q, total_matches, total_size_bytes, hits))
}

fn is_excluded_path(excluded: &[String], abs_path: &Path, virtual_path: &str) -> bool {
    if excluded.is_empty() {
        return false;
    }
    let abs_str = abs_path.to_string_lossy();
    excluded.iter().any(|raw| {
        let ex = raw.trim().trim_end_matches('/');
        if ex.is_empty() {
            return false;
        }
        if ex.starts_with('/') {
            abs_str == ex || abs_str.starts_with(&format!("{ex}/"))
        } else {
            let ex_clean = ex.trim_start_matches('/');
            virtual_path == ex_clean || virtual_path.starts_with(&format!("{ex_clean}/"))
        }
    })
}

fn scan_roots(
    roots: &[SharedRoot],
    max_entries: usize,
    skip_root_scan: bool,
    excluded_paths: &[String],
) -> (Vec<FileEntry>, bool) {
    let mut deduped = deduplicate_roots(roots);
    // Scan explicit user roots before `/` so user files are indexed first and bind mounts deduplicate cleanly.
    deduped.sort_by_key(|r| r.path == "/" || r.id == "root");
    let virtual_mounts: HashSet<PathBuf> = load_virtual_mount_points().into_iter().collect();
    let mut results = Vec::new();
    let mut truncated = false;
    let mut visited_dirs: HashSet<PathBuf> = HashSet::new();
    #[cfg(unix)]
    let mut visited_dev_ino: HashSet<(u64, u64)> = HashSet::new();

    'roots: for root in &deduped {
        if skip_root_scan && (root.path == "/" || root.id == "root") {
            continue;
        }
        let Ok(root_canon) = fs::canonicalize(&root.path) else {
            continue;
        };
        if is_excluded_path(excluded_paths, &root_canon, &root.id) {
            continue;
        }
        if !visited_dirs.insert(root_canon.clone()) {
            continue;
        }
        #[cfg(unix)]
        if let Ok(meta) = fs::symlink_metadata(&root_canon) {
            use std::os::unix::fs::MetadataExt;
            visited_dev_ino.insert((meta.dev(), meta.ino()));
        }
        let scanning_system_root = root_canon == Path::new("/");
        let mut stack: Vec<(PathBuf, Vec<String>)> = vec![(root_canon.clone(), Vec::new())];
        while let Some((dir, rel_components)) = stack.pop() {
            let Ok(read_dir) = fs::read_dir(&dir) else {
                continue;
            };
            for child in read_dir.flatten() {
                if results.len() >= max_entries {
                    truncated = true;
                    break 'roots;
                }
                let path = child.path();
                if is_virtual_kernel_path(&path) || virtual_mounts.contains(&path) {
                    continue;
                }
                if scanning_system_root && is_android_duplicate_mount(&path) {
                    continue;
                }
                // DirEntry metadata does not follow symlinks, like symlink_metadata.
                let Ok(meta) = child.metadata() else {
                    continue;
                };
                // Skip symlinks and non-regular special files (FIFOs, sockets, device nodes).
                if meta.file_type().is_symlink() {
                    continue;
                }
                let is_dir = meta.is_dir();
                if !is_dir && !meta.is_file() {
                    continue;
                }
                let name = child.file_name().to_string_lossy().to_string();
                if is_dir && is_junk_dir_name(&name) {
                    continue;
                }
                let mut descend = false;
                if is_dir {
                    if let Ok(canon) = fs::canonicalize(&path) {
                        if is_virtual_kernel_path(&canon) || virtual_mounts.contains(&canon) {
                            continue;
                        }
                        if scanning_system_root && is_android_duplicate_mount(&canon) {
                            continue;
                        }
                        #[cfg(unix)]
                        {
                            use std::os::unix::fs::MetadataExt;
                            if !visited_dev_ino.insert((meta.dev(), meta.ino())) {
                                continue;
                            }
                        }
                        if !visited_dirs.insert(canon) {
                            continue;
                        }
                        descend = true;
                    }
                }
                let hidden = name.starts_with('.') || rel_components.iter().any(|c| c.starts_with('.'));
                let mut child_rel = rel_components.clone();
                child_rel.push(name.clone());
                let rel_str = child_rel.join("/");
                let kind = if is_dir { FileKind::Directory } else { FileKind::File };
                let virtual_path = format!("{}/{rel_str}", root.id);
                if is_excluded_path(excluded_paths, &path, &virtual_path) {
                    continue;
                }
                let raw_mime = if kind == FileKind::Directory {
                    "inode/directory".to_string()
                } else {
                    mime_guess::from_path(&path).first_or_octet_stream().to_string()
                };
                let (category, mime) = if kind == FileKind::Directory {
                    (MediaCategory::Other, raw_mime)
                } else {
                    classify_file_path(&path, &name, &raw_mime)
                };
                let modified_epoch_ms = meta
                    .modified()
                    .ok()
                    .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                    .map(|d| d.as_millis() as i64)
                    .unwrap_or(0);
                results.push(FileEntry {
                    name,
                    path: virtual_path,
                    kind,
                    size_bytes: if kind == FileKind::File { meta.len() } else { 0 },
                    modified_epoch_ms,
                    mime_type: mime,
                    category,
                    hidden,
                    child_count: None,
                    visible_child_count: None,
                    total_child_count: None,
                });
                if descend {
                    stack.push((path, child_rel));
                }
            }
        }
    }
    (results, truncated)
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

pub(crate) fn has_no_extension(name: &str) -> bool {
    match name.rfind('.') {
        None => true,
        Some(0) => true,
        Some(idx) => idx + 1 >= name.len(),
    }
}

fn max_levenshtein_distance(query_len: usize) -> usize {
    match query_len {
        0..=1 => 0,
        2..=4 => 1,
        5..=8 => 2,
        _ => 3,
    }
}

/// Sellers' substring Levenshtein distance (start anywhere in haystack, end anywhere).
/// Returns `(distance, char_start, char_end)` when `distance <= max_dist`.
#[allow(clippy::too_many_arguments)]
fn best_levenshtein_substring(
    q: &[char],
    hay: &str,
    max_dist: usize,
    hay_chars: &mut Vec<char>,
    prev: &mut Vec<usize>,
    curr: &mut Vec<usize>,
    prev_start: &mut Vec<usize>,
    curr_start: &mut Vec<usize>,
) -> Option<(usize, usize, usize)> {
    let m = q.len();
    if m == 0 {
        return Some((0, 0, 0));
    }
    hay_chars.clear();
    hay_chars.extend(hay.chars());
    let n = hay_chars.len();
    if n == 0 {
        return None;
    }
    // Fast path: exact substring hit -> distance 0.
    if m <= n {
        for s in 0..=(n - m) {
            if &hay_chars[s..s + m] == q {
                return Some((0, s, s + m));
            }
        }
    }
    if max_dist == 0 {
        return None;
    }

    prev.clear();
    prev.resize(n + 1, 0);
    curr.clear();
    curr.resize(n + 1, 0);
    prev_start.clear();
    prev_start.extend(0..=n);
    curr_start.clear();
    curr_start.resize(n + 1, 0);

    for i in 1..=m {
        curr[0] = i;
        curr_start[0] = 0;
        let qi = q[i - 1];
        let mut row_min = curr[0];
        for j in 1..=n {
            let cost = usize::from(qi != hay_chars[j - 1]);
            let sub = prev[j - 1] + cost;
            let del = prev[j] + 1;
            let ins = curr[j - 1] + 1;
            if sub <= del && sub <= ins {
                curr[j] = sub;
                curr_start[j] = prev_start[j - 1];
            } else if del <= ins {
                curr[j] = del;
                curr_start[j] = prev_start[j];
            } else {
                curr[j] = ins;
                curr_start[j] = curr_start[j - 1];
            }
            if curr[j] < row_min {
                row_min = curr[j];
            }
        }
        std::mem::swap(prev, curr);
        std::mem::swap(prev_start, curr_start);
        if row_min > max_dist {
            return None;
        }
    }

    let mut best_dist = max_dist + 1;
    let mut best_span = (0usize, 0usize);
    for j in 1..=n {
        let d = prev[j];
        if d < best_dist {
            best_dist = d;
            best_span = (prev_start[j], j);
        }
    }
    if best_dist <= max_dist && best_span.1 > best_span.0 {
        Some((best_dist, best_span.0, best_span.1))
    } else {
        None
    }
}

/// Extracts word/CamelCase initials and matches `q` as a subsequence of those initials.
fn match_initialism(name: &str, q: &[char], case_sensitive: bool) -> Option<Vec<u32>> {
    let chars: Vec<char> = name.chars().collect();
    let mut initials: Vec<(usize, char)> = Vec::new();
    for (idx, &ch) in chars.iter().enumerate() {
        let is_start = idx == 0
            || matches!(chars[idx - 1], '_' | '-' | '.' | ' ' | '/')
            || (ch.is_uppercase() && chars[idx - 1].is_lowercase());
        if is_start && ch.is_alphanumeric() {
            let norm = if case_sensitive { ch } else { ch.to_lowercase().next().unwrap_or(ch) };
            initials.push((idx, norm));
        }
    }
    let mut matched = Vec::with_capacity(q.len());
    let mut pos = 0usize;
    for &qc in q {
        let mut found = false;
        while pos < initials.len() {
            if initials[pos].1 == qc {
                matched.push(initials[pos].0 as u32);
                pos += 1;
                found = true;
                break;
            }
            pos += 1;
        }
        if !found {
            return None;
        }
    }
    if matched.is_empty() { None } else { Some(matched) }
}

fn now_epoch_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entry(path: &str, name: &str, kind: FileKind, hidden: bool, modified: i64) -> FileEntry {
        FileEntry {
            name: name.into(),
            path: path.into(),
            kind,
            size_bytes: 12,
            modified_epoch_ms: modified,
            mime_type: "application/octet-stream".into(),
            category: MediaCategory::Other,
            hidden,
            child_count: None,
            visible_child_count: None,
            total_child_count: None,
        }
    }

    #[test]
    fn fuzzy_levenshtein_initialisms_exclude_and_no_extension() {
        let index = Index::new(vec![
            entry("main/MeshViewModel.kt", "MeshViewModel.kt", FileKind::File, false, 1),
            entry("main/vacation_photo.jpg", "vacation_photo.jpg", FileKind::File, false, 1),
            entry("main/Makefile", "Makefile", FileKind::File, false, 1),
            entry("main/.gitignore", ".gitignore", FileKind::File, true, 1),
            entry("main/drop_me.tmp", "drop_me.tmp", FileKind::File, false, 1),
        ]);
        let base = SearchQuery {
            q: String::new(), mode: SearchMode::Fuzzy, case_sensitive: false,
            scope: SearchScope::All, path_prefix: None, category: None, kind: None,
            modified_before_ms: None, modified_after_ms: None, modified_preset: None,
            extensions: Vec::new(), max_depth: None, sort: None,
            exclude: None, exclude_extensions: Vec::new(), exclude_rules: Vec::new(), no_extension: false,
            include_hidden: true, limit: 50,
        };
        // Typo tolerated by Levenshtein distance
        let mut q1 = base.clone(); q1.q = "vacaton".into();
        let h1 = search_index(&index, &q1).unwrap().2;
        assert_eq!(h1[0].entry.name, "vacation_photo.jpg");

        // Initialism match (mvm -> MeshViewModel.kt)
        let mut q2 = base.clone(); q2.q = "mvm".into();
        let h2 = search_index(&index, &q2).unwrap().2;
        assert_eq!(h2[0].entry.name, "MeshViewModel.kt");

        // No extension matches Makefile and .gitignore only
        let mut q3 = base.clone(); q3.no_extension = true;
        let h3 = search_index(&index, &q3).unwrap().2;
        let names: Vec<&str> = h3.iter().map(|h| h.entry.name.as_str()).collect();
        assert!(names.contains(&"Makefile") && names.contains(&".gitignore") && names.len() == 2, "{names:?}");

        // Exclude term & exclude extension
        let mut q4 = base; q4.exclude = Some("vacation".into()); q4.exclude_extensions = vec!["tmp".into()];
        let h4 = search_index(&index, &q4).unwrap().2;
        assert!(h4.iter().all(|h| !h.entry.name.contains("vacation") && !h.entry.name.ends_with(".tmp")));
    }

    #[test]
    fn directory_lookup_visits_only_immediate_child_ids() {
        let mut entries = (0..10_000)
            .map(|i| {
                let path = format!("main/unrelated-{i}/file-{i}");
                let name = format!("file-{i}");
                entry(&path, &name, FileKind::File, false, 0)
            })
            .collect::<Vec<_>>();
        entries.push(entry("main/photos", "photos", FileKind::Directory, false, 0));
        entries.push(entry("main/photos/a.jpg", "a.jpg", FileKind::File, false, 1));
        entries.push(entry("main/photos/b.jpg", "b.jpg", FileKind::File, false, 2));
        let index = Index::new(entries);

        assert_eq!(index.children["main/photos"].len(), 2);
        let (photos, _) = index.list("main/photos", false).unwrap();
        assert_eq!(photos.len(), 2);
        assert!(photos.iter().all(|item| item.path.starts_with("main/photos/")));
    }

    #[test]
    fn listing_and_search_apply_the_same_hidden_filter() {
        let index = Index::new(vec![
            entry("main/visible.txt", "visible.txt", FileKind::File, false, 0),
            entry("main/.hidden.txt", ".hidden.txt", FileKind::File, true, 0),
            entry("main/.private/secret.txt", "secret.txt", FileKind::File, true, 0),
        ]);
        let (listed, _) = index.list("main", false).unwrap();
        let query = SearchQuery {
            q: String::new(),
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
            limit: 100,
        };
        let (_, _, searched) = search_index(&index, &query).unwrap();
        assert_eq!(listed.iter().map(|item| item.path.as_str()).collect::<Vec<_>>(), ["main/visible.txt"]);
        assert!(searched.iter().all(|hit| !hit.entry.hidden));
    }

    #[test]
    fn directory_etag_is_stable_and_tracks_metadata_changes() {
        let entries = vec![entry("main/a", "a", FileKind::File, false, 1)];
        let same = entries.clone();
        let changed = vec![entry("main/a", "a", FileKind::File, false, 2)];
        assert_eq!(directory_etag(&entries), directory_etag(&same));
        assert_ne!(directory_etag(&entries), directory_etag(&changed));
    }

    #[test]
    fn precomputed_etag_matches_listing_etag_for_both_hidden_modes() {
        let index = Index::new(vec![
            entry("main/photos", "photos", FileKind::Directory, false, 5),
            entry("main/photos/a.jpg", "a.jpg", FileKind::File, false, 1),
            entry("main/photos/.thumb", ".thumb", FileKind::File, true, 2),
            entry("main/.cache", ".cache", FileKind::Directory, true, 3),
            entry("main/b.txt", "b.txt", FileKind::File, false, 4),
        ]);
        for dir in ["main", "main/photos", "main/.cache"] {
            for hidden in [false, true] {
                let (listed, etag) = index.list(dir, hidden).unwrap();
                assert_eq!(index.etag(dir, hidden).unwrap(), etag, "{dir} hidden={hidden}");
                assert_eq!(directory_etag(&listed), etag, "{dir} hidden={hidden}");
            }
        }
        // Hidden entries change the "all" etag but not the visible one.
        let visible_before = index.etag("main/photos", false).unwrap();
        let with_hidden = index.etag("main/photos", true).unwrap();
        assert_ne!(visible_before, with_hidden);
        assert!(index.etag("main/missing", false).is_none());
    }

    #[test]
    fn folder_counts_come_from_the_index_and_match_in_browse_and_search() {
        // These paths do not exist on disk, so a correct count can only come from the index.
        let index = Index::new(vec![
            entry("main/photos", "photos", FileKind::Directory, false, 1),
            entry("main/photos/a.jpg", "a.jpg", FileKind::File, false, 1),
            entry("main/photos/.thumb", ".thumb", FileKind::File, true, 1),
            entry("main/photos/empty", "empty", FileKind::Directory, false, 1),
        ]);
        let search = |text: &str| {
            let query = SearchQuery {
                q: text.into(),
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
                limit: 100,
            };
            search_index(&index, &query).unwrap().2
        };
        let (listed, _) = index.list("main", false).unwrap();
        assert_eq!(listed[0].child_count, Some(2));
        assert_eq!(listed[0].visible_child_count, Some(2));
        assert_eq!(listed[0].total_child_count, Some(3));
        let (listed_hidden, _) = index.list("main", true).unwrap();
        assert_eq!(listed_hidden[0].child_count, Some(3));
        let hits = search("photos");
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].entry.child_count, Some(2));
        assert_eq!(hits[0].entry.visible_child_count, Some(2));
        assert_eq!(hits[0].entry.total_child_count, Some(3));
        let hidden_query = SearchQuery {
            q: "photos".into(),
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
            exclude: None, exclude_extensions: Vec::new(), exclude_rules: Vec::new(), no_extension: false, include_hidden: true,
            limit: 100,
        };
        assert_eq!(search_index(&index, &hidden_query).unwrap().2[0].entry.child_count, Some(3));
        assert_eq!(search("empty")[0].entry.child_count, Some(0));
        assert_eq!(index.entries.len(), 4); // Files and folders are all indexed.
    }

    #[test]
    fn scan_skips_junk_dirs_symlink_cycles_and_reports_truncation() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().join("root");
        fs::create_dir_all(root.join("node_modules/pkg")).unwrap();
        fs::create_dir_all(root.join(".git")).unwrap();
        fs::create_dir_all(root.join(".thumbnails")).unwrap();
        fs::create_dir_all(root.join("sub")).unwrap();
        for f in ["keep1.txt", "keep2.txt", "keep3.txt", "keep4.txt"] {
            fs::write(root.join(f), b"x").unwrap();
        }
        fs::write(root.join("node_modules/pkg/index.js"), b"x").unwrap();
        fs::write(root.join(".git/config"), b"x").unwrap();
        fs::write(root.join(".thumbnails/thumb.jpg"), b"x").unwrap();
        fs::write(root.join("sub/real.txt"), b"x").unwrap();
        #[cfg(unix)]
        std::os::unix::fs::symlink(&root, root.join("sub/loop")).unwrap();
        let roots = vec![SharedRoot {
            id: "main".into(),
            label: "Main".into(),
            path: root.to_string_lossy().to_string(),
            read_only: false,
        }];

        let (entries, truncated) = scan_roots(&roots, MAX_INDEX_ENTRIES, false, &[]);
        assert!(!truncated);
        // 4 keepers + sub + sub/real.txt; junk dirs and the symlink are not indexed.
        assert_eq!(entries.len(), 6, "{entries:?}");
        assert!(entries.iter().all(|e| !e.path.contains("node_modules")
            && !e.path.contains(".git")
            && !e.path.contains(".thumbnails")
            && !e.path.contains("loop")));

        let (capped, truncated) = scan_roots(&roots, 3, false, &[]);
        assert!(truncated);
        assert_eq!(capped.len(), 3);
    }

    #[test]
    fn rebuild_with_small_cap_override_sets_truncated() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().join("root");
        fs::create_dir_all(&root).unwrap();
        for i in 0..5 {
            fs::write(root.join(format!("f{i}.txt")), b"x").unwrap();
        }
        let state = dir.path().join("state");
        fs::create_dir_all(&state).unwrap();
        let roots = vec![SharedRoot {
            id: "main".into(),
            label: "Main".into(),
            path: root.to_string_lossy().to_string(),
            read_only: false,
        }];
        let indexer = FileIndexer::with_max_entries(roots, &state, 2);
        let runtime = tokio::runtime::Runtime::new().unwrap();
        let count = runtime.block_on(indexer.rebuild()).unwrap();
        assert_eq!(count, 2);
        assert!(indexer.is_truncated());
        let query = SearchQuery {
            q: "f".into(),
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
            limit: 10,
        };
        let res = runtime.block_on(indexer.search(&query)).unwrap();
        assert!(res.truncated);
    }

    #[tokio::test]
    async fn overlapping_shared_roots_deduplicate_and_produce_zero_duplicate_search_entries() {
        let dir = tempfile::tempdir().unwrap();
        let internal = dir.path().join("internal");
        let dcim = internal.join("DCIM");
        let camera = dcim.join("Camera");
        let downloads = internal.join("Download");
        let sd = dir.path().join("sd");
        let similar_prefix = dir.path().join("internal_extra");
        let state = dir.path().join("state");
        fs::create_dir_all(&camera).unwrap();
        fs::create_dir_all(&downloads).unwrap();
        fs::create_dir_all(&sd).unwrap();
        fs::create_dir_all(&similar_prefix).unwrap();
        fs::create_dir_all(&state).unwrap();

        fs::write(camera.join("holiday.jpg"), b"img").unwrap();
        fs::write(downloads.join("invoice.pdf"), b"pdf").unwrap();
        fs::write(sd.join("track.mp3"), b"mp3").unwrap();
        fs::write(similar_prefix.join("extra.txt"), b"txt").unwrap();

        let roots = vec![
            SharedRoot { id: "dcim".into(), label: "DCIM".into(), path: dcim.to_string_lossy().to_string(), read_only: false },
            SharedRoot { id: "downloads".into(), label: "Downloads".into(), path: downloads.to_string_lossy().to_string(), read_only: false },
            SharedRoot { id: "internal".into(), label: "Internal Storage".into(), path: internal.to_string_lossy().to_string(), read_only: false },
            SharedRoot { id: "internal_dup".into(), label: "Internal Dup".into(), path: internal.to_string_lossy().to_string(), read_only: false },
            SharedRoot { id: "sd".into(), label: "SD Card".into(), path: sd.to_string_lossy().to_string(), read_only: false },
            SharedRoot { id: "extra".into(), label: "Extra".into(), path: similar_prefix.to_string_lossy().to_string(), read_only: false },
        ];

        let indexer = FileIndexer::new(roots, &state);
        let canonical_ids: Vec<String> = indexer.canonical_roots().into_iter().map(|r| r.id).collect();
        assert_eq!(canonical_ids, vec!["internal", "sd", "extra"]);

        let (root_list, _) = indexer.root_entries(false).await;
        assert_eq!(
            root_list.iter().map(|e| e.path.as_str()).collect::<Vec<_>>(),
            vec!["extra", "internal", "sd"]
        );

        indexer.rebuild().await.unwrap();
        let res = indexer
            .search(&SearchQuery {
                q: String::new(),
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
                limit: 100,
            })
            .await
            .unwrap();

        let paths: Vec<&str> = res.hits.iter().map(|h| h.entry.path.as_str()).collect();
        let unique: HashSet<&str> = paths.iter().copied().collect();
        assert_eq!(paths.len(), unique.len(), "duplicate paths found: {paths:?}");
        assert!(paths.contains(&"internal/DCIM/Camera/holiday.jpg"));
        assert!(paths.contains(&"internal/Download/invoice.pdf"));
        assert!(paths.contains(&"sd/track.mp3"));
        assert!(paths.contains(&"extra/extra.txt"));
        assert!(paths.iter().all(|p| !p.starts_with("dcim/") && !p.starts_with("downloads/") && !p.starts_with("internal_dup/")));
    }

    #[test]
    fn search_filters_by_kind_and_modified_date() {
        let now = now_epoch_ms();
        let two_days_ago = now - 2 * 24 * 60 * 60 * 1000;
        let ten_days_ago = now - 10 * 24 * 60 * 60 * 1000;
        let one_hour_ago = now - 60 * 60 * 1000;

        let mut zip_entry = entry("main/archive.zip", "archive.zip", FileKind::File, false, two_days_ago);
        zip_entry.category = MediaCategory::Archives;
        let mut apk_entry = entry("main/app.apk", "app.apk", FileKind::File, false, one_hour_ago);
        apk_entry.category = MediaCategory::Apks;

        let index = Index::new(vec![
            entry("main/docs", "docs", FileKind::Directory, false, ten_days_ago),
            entry("main/docs/old.txt", "old.txt", FileKind::File, false, ten_days_ago),
            zip_entry,
            apk_entry,
        ]);

        let base = SearchQuery {
            q: String::new(),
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
            limit: 100,
        };

        let mut folders_q = base.clone();
        folders_q.kind = Some(FileKind::Directory);
        let folders = search_index(&index, &folders_q).unwrap().2;
        assert_eq!(folders.iter().map(|h| h.entry.path.as_str()).collect::<Vec<_>>(), vec!["main/docs"]);

        let mut files_q = base.clone();
        files_q.kind = Some(FileKind::File);
        let files = search_index(&index, &files_q).unwrap().2;
        assert_eq!(files.len(), 3);
        assert!(files.iter().all(|h| h.entry.kind == FileKind::File));

        let mut before_q = base.clone();
        before_q.modified_before_ms = Some(two_days_ago);
        let before_hits = search_index(&index, &before_q).unwrap().2;
        assert_eq!(before_hits.len(), 2);
        assert!(before_hits.iter().all(|h| h.entry.modified_epoch_ms < two_days_ago));

        let mut after_q = base.clone();
        after_q.modified_after_ms = Some(two_days_ago);
        let after_hits = search_index(&index, &after_q).unwrap().2;
        assert_eq!(after_hits.iter().map(|h| h.entry.name.as_str()).collect::<Vec<_>>(), vec!["app.apk"]);

        let mut preset_q = base.clone();
        preset_q.modified_preset = Some(ModifiedDatePreset::Last24Hours);
        let preset_hits = search_index(&index, &preset_q).unwrap().2;
        assert_eq!(preset_hits.iter().map(|h| h.entry.name.as_str()).collect::<Vec<_>>(), vec!["app.apk"]);

        let mut ext_q = base;
        ext_q.extensions = vec![".ZIP".into(), "apk".into()];
        let ext_hits = search_index(&index, &ext_q).unwrap().2;
        assert_eq!(ext_hits.len(), 2);
        assert!(ext_hits.iter().all(|h| h.entry.kind == FileKind::File));
    }

    #[test]
    fn directory_diff_reports_only_insert_remove_and_metadata_changes() {
        let previous = vec![
            entry("main/a.txt", "a.txt", FileKind::File, false, 1),
            entry("main/b.txt", "b.txt", FileKind::File, false, 1),
        ];
        let updated = vec![
            entry("main/a.txt", "a.txt", FileKind::File, false, 2),
            entry("main/c.txt", "c.txt", FileKind::File, false, 1),
        ];
        let diff = directory_diff(&previous, &updated);
        assert_eq!(diff.added, vec!["main/c.txt"]);
        assert_eq!(diff.removed, vec!["main/b.txt"]);
        assert_eq!(diff.changed, vec!["main/a.txt"]);
        assert_eq!(diff.added.len() + diff.removed.len() + diff.changed.len(), 3);
    }

    #[tokio::test]
    async fn rebuild_skips_version_bump_and_snapshot_write_when_unchanged() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().join("root");
        let state = dir.path().join("state");
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&state).unwrap();
        fs::write(root.join("alpha.txt"), b"hello").unwrap();

        let indexer = FileIndexer::new(
            vec![SharedRoot {
                id: "main".into(),
                label: "Main".into(),
                path: root.to_string_lossy().to_string(),
                read_only: false,
            }],
            &state,
        );
        assert_eq!(indexer.rebuild().await.unwrap(), 1);
        let ver1 = indexer.version();
        let snap = state.join("index.snapshot.zst");
        let mtime1 = fs::metadata(&snap).unwrap().modified().unwrap();

        tokio::time::sleep(std::time::Duration::from_millis(20)).await;
        assert_eq!(indexer.rebuild().await.unwrap(), 1);
        assert_eq!(indexer.version(), ver1, "unchanged rebuild must not bump version");
        assert_eq!(
            fs::metadata(&snap).unwrap().modified().unwrap(),
            mtime1,
            "unchanged rebuild must not rewrite snapshot"
        );

        fs::write(root.join("beta.txt"), b"world").unwrap();
        assert_eq!(indexer.rebuild().await.unwrap(), 2);
        assert!(indexer.version() > ver1);
    }
}

#[cfg(test)]
#[derive(Debug, PartialEq, Eq)]
struct DirectoryDiff {
    added: Vec<String>,
    removed: Vec<String>,
    changed: Vec<String>,
}

#[cfg(test)]
fn directory_diff(previous: &[FileEntry], updated: &[FileEntry]) -> DirectoryDiff {
    use std::collections::HashMap;
    let previous_by_path = previous
        .iter()
        .map(|entry| (entry.path.as_str(), entry))
        .collect::<HashMap<_, _>>();
    let updated_by_path = updated
        .iter()
        .map(|entry| (entry.path.as_str(), entry))
        .collect::<HashMap<_, _>>();
    DirectoryDiff {
        added: {
            let mut values = updated_by_path
            .keys()
            .filter(|path| !previous_by_path.contains_key(*path))
            .map(|path| (*path).to_owned())
            .collect::<Vec<_>>();
            values.sort();
            values
        },
        removed: {
            let mut values = previous_by_path
            .keys()
            .filter(|path| !updated_by_path.contains_key(*path))
            .map(|path| (*path).to_owned())
            .collect::<Vec<_>>();
            values.sort();
            values
        },
        changed: {
            let mut values = updated
            .iter()
            .filter_map(|entry| {
                previous_by_path
                    .get(entry.path.as_str())
                    .filter(|previous_entry| {
                        previous_entry.size_bytes != entry.size_bytes
                            || previous_entry.modified_epoch_ms != entry.modified_epoch_ms
                            || previous_entry.kind != entry.kind
                            || previous_entry.name != entry.name
                    })
                    .map(|_| entry.path.clone())
            })
            .collect::<Vec<_>>();
            values.sort();
            values
        },
    }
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
                    visible_child_count: None,
                    total_child_count: None,
                }
            })
            .collect();
        Index::new(entries)
    }

    fn q(mode: SearchMode, text: &str) -> SearchQuery {
        SearchQuery { q: text.into(), mode, case_sensitive: false, scope: SearchScope::All,
            path_prefix: None, category: None, kind: None, modified_before_ms: None, modified_after_ms: None, modified_preset: None, extensions: Vec::new(), max_depth: None, sort: None, exclude: None, exclude_extensions: Vec::new(), exclude_rules: Vec::new(), no_extension: false, include_hidden: false, limit: 100 }
    }

    /// Run with: cargo test -p meshfiles-core --release -- --ignored --nocapture bench_browse
    #[test]
    #[ignore]
    fn bench_browse_304_vs_full_listing() {
        let idx = synthetic(1_000_000); // 500 dirs x 2000 files
        let dir = "main/dir7";
        let n = idx.children[dir].len();
        let runs = 200;
        let t = Instant::now();
        for _ in 0..runs { std::hint::black_box(idx.list(dir, false)); }
        let full = t.elapsed().as_secs_f64() * 1000.0 / runs as f64;
        let t = Instant::now();
        for _ in 0..runs { std::hint::black_box(idx.etag(dir, false)); }
        let fast = t.elapsed().as_secs_f64() * 1000.0 / runs as f64;
        println!("{n} entries in folder: full list+etag {full:.3} ms, precomputed etag (304 path) {fast:.5} ms");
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
