use std::collections::{HashMap, HashSet};
use std::fs::{self, File};
use std::io::{BufReader, BufWriter, Read, Write};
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

const SNAPSHOT_MAGIC: &[u8; 4] = b"MFI2";
const NO_ID: u32 = u32::MAX;

const FLAG_IS_DIR: u8 = 1 << 0;
const FLAG_HIDDEN: u8 = 1 << 1;
const FLAG_HAS_UPPER: u8 = 1 << 2;
const FLAG_NON_ASCII_UPPER: u8 = 1 << 3;
const FLAG_CATEGORY_SHIFT: u8 = 4;
const FLAG_CATEGORY_MASK: u8 = 0b0111_0000;

fn is_junk_dir_name(name: &str) -> bool {
    JUNK_DIR_NAMES.contains(&name)
}

#[inline]
fn cat_to_u8(cat: MediaCategory) -> u8 {
    match cat {
        MediaCategory::Images => 0,
        MediaCategory::Videos => 1,
        MediaCategory::Audio => 2,
        MediaCategory::Docs => 3,
        MediaCategory::Code => 4,
        MediaCategory::Archives => 5,
        MediaCategory::Apks => 6,
        MediaCategory::Other => 7,
    }
}

#[inline]
fn u8_to_cat(v: u8) -> MediaCategory {
    match v & 0b111 {
        0 => MediaCategory::Images,
        1 => MediaCategory::Videos,
        2 => MediaCategory::Audio,
        3 => MediaCategory::Docs,
        4 => MediaCategory::Code,
        5 => MediaCategory::Archives,
        6 => MediaCategory::Apks,
        _ => MediaCategory::Other,
    }
}

#[inline]
fn pack_flags(is_dir: bool, hidden: bool, has_upper: bool, non_ascii_upper: bool, cat: MediaCategory) -> u8 {
    let mut f = (cat_to_u8(cat) << FLAG_CATEGORY_SHIFT) & FLAG_CATEGORY_MASK;
    if is_dir {
        f |= FLAG_IS_DIR;
    }
    if hidden {
        f |= FLAG_HIDDEN;
    }
    if has_upper {
        f |= FLAG_HAS_UPPER;
    }
    if non_ascii_upper {
        f |= FLAG_NON_ASCII_UPPER;
    }
    f
}

/// 40 bytes flat, zero heap allocations per entry.
#[derive(Clone, Copy)]
struct CompactEntry {
    size_bytes: u64,
    modified_epoch_ms: i64,
    name_off: u32,
    parent_dir: u32,
    dir_id: u32,
    lower_off: u32,
    name_len: u16,
    flags: u8,
    _pad: u8,
}

impl CompactEntry {
    #[inline]
    fn is_dir(self) -> bool {
        self.flags & FLAG_IS_DIR != 0
    }
    #[inline]
    fn kind(self) -> FileKind {
        if self.is_dir() { FileKind::Directory } else { FileKind::File }
    }
    #[inline]
    fn is_hidden(self) -> bool {
        self.flags & FLAG_HIDDEN != 0
    }
    #[inline]
    fn category(self) -> MediaCategory {
        u8_to_cat((self.flags & FLAG_CATEGORY_MASK) >> FLAG_CATEGORY_SHIFT)
    }
}

/// 56 bytes per directory (including synthetic roots like "internal" or "main").
/// Consolidates the old `children`, `child_counts`, `etags`, and `dir_sizes` HashMaps.
#[derive(Clone, Copy)]
struct DirMeta {
    entry_id: u32,
    parent_dir: u32,
    root_name_off: u32,
    children_start: u32,
    children_len: u32,
    visible_count: u32,
    total_count: u32,
    root_name_len: u16,
    _pad: u16,
    dir_size: u64,
    etag_all: u64,
    etag_visible: u64,
}

#[derive(Debug, Serialize, Deserialize)]
struct IndexSnapshot {
    version: u64,
    built_at_epoch_ms: i64,
    entries: Vec<FileEntry>,
    #[serde(default)]
    truncated: bool,
}

#[derive(Serialize)]
struct IndexSnapshotRef<'a> {
    version: u64,
    built_at_epoch_ms: i64,
    entries: &'a [FileEntry],
    truncated: bool,
}

/// Immutable, arena-backed index generation.
/// Readers clone an `Arc<Index>` generation, so searches never block on refreshes.
struct Index {
    entries: Arc<[CompactEntry]>,
    names: Arc<str>,
    lowers: Arc<str>,
    non_ascii_lower: Arc<HashMap<u32, Box<str>>>,
    child_ids: Arc<[u32]>,
    roots: Arc<[(u32, u16, u32)]>, // (name_off into names, name_len, dir_id)
    dirs: Box<[DirMeta]>,
    /// Lazy packed bitset of tombstoned entry IDs (None until first delete).
    removed: Option<Arc<[u64]>>,
    removed_count: usize,
    fingerprint: u64,
}

/// Incremental builder used by both `scan_roots` (single-pass, zero FileEntry allocs)
/// and `Index::from_entries` (used by tests, peer snapshot import, and rare mutations).
struct IndexBuilder {
    entries: Vec<CompactEntry>,
    names: String,
    lowers: String,
    non_ascii_lower: HashMap<u32, Box<str>>,
    dirs: Vec<DirMeta>,
    root_ids: HashMap<String, u32>,
    roots: Vec<(u32, u16, u32)>,
}

impl IndexBuilder {
    fn new() -> Self {
        Self {
            entries: Vec::new(),
            names: String::new(),
            lowers: String::new(),
            non_ascii_lower: HashMap::new(),
            dirs: Vec::new(),
            root_ids: HashMap::new(),
            roots: Vec::new(),
        }
    }

    fn intern_name(&mut self, name: &str) -> (u32, u16) {
        let max_len = u16::MAX as usize;
        let clipped = if name.len() <= max_len {
            name
        } else {
            let mut end = max_len;
            while !name.is_char_boundary(end) {
                end -= 1;
            }
            &name[..end]
        };
        let off = self.names.len() as u32;
        self.names.push_str(clipped);
        (off, clipped.len() as u16)
    }

    fn ensure_root_dir(&mut self, root_id: &str) -> u32 {
        if let Some(&id) = self.root_ids.get(root_id) {
            return id;
        }
        let (off, len) = self.intern_name(root_id);
        let dir_id = self.dirs.len() as u32;
        self.dirs.push(DirMeta {
            entry_id: NO_ID,
            parent_dir: NO_ID,
            root_name_off: off,
            children_start: 0,
            children_len: 0,
            visible_count: 0,
            total_count: 0,
            root_name_len: len,
            _pad: 0,
            dir_size: 0,
            etag_all: 0,
            etag_visible: 0,
        });
        self.root_ids.insert(root_id.to_owned(), dir_id);
        self.roots.push((off, len, dir_id));
        dir_id
    }

    fn push_synthetic_dir(&mut self, parent_dir: u32, seg: &str) -> u32 {
        let (off, len) = self.intern_name(seg);
        let dir_id = self.dirs.len() as u32;
        self.dirs.push(DirMeta {
            entry_id: NO_ID,
            parent_dir,
            root_name_off: off,
            children_start: 0,
            children_len: 0,
            visible_count: 0,
            total_count: 0,
            root_name_len: len,
            _pad: 0,
            dir_size: 0,
            etag_all: 0,
            etag_visible: 0,
        });
        dir_id
    }

    fn push_entry(
        &mut self,
        parent_dir: u32,
        name: &str,
        is_dir: bool,
        hidden: bool,
        size_bytes: u64,
        modified_epoch_ms: i64,
        category: MediaCategory,
    ) -> (u32, u32) {
        let entry_id = self.entries.len() as u32;
        let (name_off, name_len) = self.intern_name(name);
        let stored_name = &self.names[name_off as usize..name_off as usize + name_len as usize];

        let mut has_upper = false;
        let mut non_ascii_upper = false;
        let mut lower_off = NO_ID;

        if stored_name.is_ascii() {
            if stored_name.bytes().any(|b| b.is_ascii_uppercase()) {
                has_upper = true;
                lower_off = self.lowers.len() as u32;
                for b in stored_name.bytes() {
                    self.lowers.push(b.to_ascii_lowercase() as char);
                }
            }
        } else if stored_name.chars().any(|c| c.is_uppercase()) {
            has_upper = true;
            non_ascii_upper = true;
            self.non_ascii_lower.insert(entry_id, stored_name.to_lowercase().into_boxed_str());
        }

        let dir_id = if is_dir {
            let id = self.dirs.len() as u32;
            self.dirs.push(DirMeta {
                entry_id,
                parent_dir,
                root_name_off: 0,
                children_start: 0,
                children_len: 0,
                visible_count: 0,
                total_count: 0,
                root_name_len: 0,
                _pad: 0,
                dir_size: 0,
                etag_all: 0,
                etag_visible: 0,
            });
            id
        } else {
            if size_bytes > 0 {
                let mut cur = parent_dir;
                while cur != NO_ID {
                    self.dirs[cur as usize].dir_size =
                        self.dirs[cur as usize].dir_size.saturating_add(size_bytes);
                    cur = self.dirs[cur as usize].parent_dir;
                }
            }
            NO_ID
        };

        self.entries.push(CompactEntry {
            size_bytes: if is_dir { 0 } else { size_bytes },
            modified_epoch_ms,
            name_off,
            parent_dir,
            dir_id,
            lower_off,
            name_len,
            flags: pack_flags(is_dir, hidden, has_upper, non_ascii_upper, category),
            _pad: 0,
        });
        (entry_id, dir_id)
    }

    fn finish(mut self) -> Index {
        let dir_count = self.dirs.len();
        let entry_count = self.entries.len();

        // Pass 1: count direct children per directory.
        let mut counts = vec![0u32; dir_count];
        for e in &self.entries {
            if (e.parent_dir as usize) < dir_count {
                counts[e.parent_dir as usize] += 1;
            }
        }

        // Pass 2: prefix sum into CSR offsets.
        let mut cursor = 0u32;
        for (d, &c) in counts.iter().enumerate() {
            self.dirs[d].children_start = cursor;
            self.dirs[d].children_len = c;
            self.dirs[d].total_count = c;
            cursor += c;
        }
        let mut child_ids = vec![0u32; cursor as usize];
        let mut write_pos: Vec<u32> = self.dirs.iter().map(|d| d.children_start).collect();

        // Pass 3: fill CSR adjacency list.
        for (eid, e) in self.entries.iter().enumerate() {
            let p = e.parent_dir as usize;
            if p < dir_count {
                let slot = write_pos[p] as usize;
                child_ids[slot] = eid as u32;
                write_pos[p] += 1;
                if !e.is_hidden() {
                    self.dirs[p].visible_count += 1;
                }
            }
        }

        self.names.shrink_to_fit();
        self.lowers.shrink_to_fit();
        self.non_ascii_lower.shrink_to_fit();
        self.entries.shrink_to_fit();
        self.dirs.shrink_to_fit();
        self.roots.shrink_to_fit();

        let names: Arc<str> = Arc::from(self.names.into_boxed_str());
        let lowers: Arc<str> = Arc::from(self.lowers.into_boxed_str());
        let non_ascii_lower: Arc<HashMap<u32, Box<str>>> = Arc::new(self.non_ascii_lower);
        let entries_ref = &self.entries;
        let dirs_ref = &mut self.dirs;

        // Pass 4: sort each directory's direct children slice by (is_dir DESC, lower_name ASC)
        // and compute precomputed ETags in place.
        for d in 0..dir_count {
            let start = dirs_ref[d].children_start as usize;
            let len = dirs_ref[d].children_len as usize;
            if len > 1 {
                child_ids[start..start + len].sort_unstable_by(|&ia, &ib| {
                    let a = entries_ref[ia as usize];
                    let b = entries_ref[ib as usize];
                    match (a.is_dir(), b.is_dir()) {
                        (true, false) => std::cmp::Ordering::Less,
                        (false, true) => std::cmp::Ordering::Greater,
                        _ => {
                            let la = entry_lower_ref(ia, a, &names, &lowers, &non_ascii_lower);
                            let lb = entry_lower_ref(ib, b, &names, &lowers, &non_ascii_lower);
                            la.cmp(lb)
                        }
                    }
                });
            }
        }
        // Compute ETags in a separate pass so we can read child dirs' counts cleanly.
        for d in 0..dir_count {
            let start = dirs_ref[d].children_start as usize;
            let len = dirs_ref[d].children_len as usize;
            let (mut h_all, mut h_vis) = (FNV_OFFSET, FNV_OFFSET);
            for &eid in &child_ids[start..start + len] {
                let e = entries_ref[eid as usize];
                let name = entry_name_ref(e, &names);
                let sz = if e.is_dir() { dirs_ref[e.dir_id as usize].dir_size } else { e.size_bytes };
                let cnt_all = if e.is_dir() { u64::from(dirs_ref[e.dir_id as usize].total_count) } else { 0 };
                let kind_b = if e.is_dir() { FileKind::Directory as u8 } else { FileKind::File as u8 };
                h_all = fnv_entry(h_all, name.as_bytes(), sz, e.modified_epoch_ms, cnt_all, kind_b);
                if !e.is_hidden() {
                    let cnt_vis = if e.is_dir() { u64::from(dirs_ref[e.dir_id as usize].visible_count) } else { 0 };
                    h_vis = fnv_entry(h_vis, name.as_bytes(), sz, e.modified_epoch_ms, cnt_vis, kind_b);
                }
            }
            dirs_ref[d].etag_all = h_all;
            dirs_ref[d].etag_visible = h_vis;
        }

        self.roots.sort_unstable_by(|a, b| {
            let sa = &names[a.0 as usize..a.0 as usize + a.1 as usize];
            let sb = &names[b.0 as usize..b.0 as usize + b.1 as usize];
            sa.cmp(sb)
        });

        let mut idx = Index {
            entries: Arc::from(self.entries.into_boxed_slice()),
            names,
            lowers,
            non_ascii_lower,
            child_ids: Arc::from(child_ids.into_boxed_slice()),
            roots: Arc::from(self.roots.into_boxed_slice()),
            dirs: self.dirs.into_boxed_slice(),
            removed: None,
            removed_count: 0,
            fingerprint: 0,
        };
        idx.fingerprint = compute_index_fingerprint(&idx, entry_count);
        idx
    }
}

#[inline]
fn entry_name_ref<'a>(e: CompactEntry, names: &'a str) -> &'a str {
    let s = e.name_off as usize;
    &names[s..s + e.name_len as usize]
}

#[inline]
fn entry_lower_ref<'a>(
    eid: u32,
    e: CompactEntry,
    names: &'a str,
    lowers: &'a str,
    non_ascii: &'a HashMap<u32, Box<str>>,
) -> &'a str {
    if e.flags & FLAG_HAS_UPPER == 0 {
        entry_name_ref(e, names)
    } else if e.flags & FLAG_NON_ASCII_UPPER == 0 {
        let s = e.lower_off as usize;
        &lowers[s..s + e.name_len as usize]
    } else {
        non_ascii
            .get(&eid)
            .map(|b| b.as_ref())
            .unwrap_or_else(|| entry_name_ref(e, names))
    }
}

const FNV_OFFSET: u64 = 0xcbf29ce484222325u64;
const FNV_PRIME: u64 = 0x100000001b3u64;

#[inline]
fn fnv_bytes(mut hash: u64, bytes: &[u8]) -> u64 {
    for &b in bytes {
        hash ^= u64::from(b);
        hash = hash.wrapping_mul(FNV_PRIME);
    }
    hash
}

#[inline]
fn fnv_entry(
    mut hash: u64,
    name: &[u8],
    size: u64,
    mtime_ms: i64,
    child_count: u64,
    kind_b: u8,
) -> u64 {
    hash = fnv_bytes(hash, name);
    hash = fnv_bytes(hash, &size.to_le_bytes());
    hash = fnv_bytes(hash, &mtime_ms.to_le_bytes());
    hash = fnv_bytes(hash, &child_count.to_le_bytes());
    hash = fnv_bytes(hash, &[kind_b]);
    hash
}

fn compute_index_fingerprint(idx: &Index, entry_count: usize) -> u64 {
    let mut hash = fnv_bytes(FNV_OFFSET, &(entry_count as u64).to_le_bytes());
    let mut stack: Vec<u32> = idx.roots.iter().map(|r| r.2).collect();
    while let Some(dir_id) = stack.pop() {
        let d = idx.dirs[dir_id as usize];
        let start = d.children_start as usize;
        let len = d.children_len as usize;
        for &eid in &idx.child_ids[start..start + len] {
            let e = idx.entries[eid as usize];
            let name = entry_name_ref(e, &idx.names);
            let sz = if e.is_dir() { idx.dirs[e.dir_id as usize].dir_size } else { e.size_bytes };
            hash = fnv_bytes(hash, name.as_bytes());
            hash = fnv_bytes(hash, &sz.to_le_bytes());
            hash = fnv_bytes(hash, &e.modified_epoch_ms.to_le_bytes());
            hash = fnv_bytes(hash, &[e.kind() as u8, e.is_hidden() as u8]);
            if e.is_dir() {
                stack.push(e.dir_id);
            }
        }
    }
    hash
}

impl Index {
    #[cfg(test)]
    fn new(entries: Vec<FileEntry>) -> Self {
        Self::from_entries(entries)
    }

    fn from_entries(mut entries: Vec<FileEntry>) -> Self {
        // Put directories first so parent directories get real entry_ids before children attach.
        entries.sort_by(|a, b| match (a.kind, b.kind) {
            (FileKind::Directory, FileKind::File) => std::cmp::Ordering::Less,
            (FileKind::File, FileKind::Directory) => std::cmp::Ordering::Greater,
            _ => {
                let da = a.path.bytes().filter(|&c| c == b'/').count();
                let db = b.path.bytes().filter(|&c| c == b'/').count();
                da.cmp(&db).then_with(|| a.path.cmp(&b.path))
            }
        });
        let mut builder = IndexBuilder::new();
        let mut dir_map: HashMap<String, u32> = HashMap::new();

        let ensure_parent = |path: &str, builder: &mut IndexBuilder, dir_map: &mut HashMap<String, u32>| -> u32 {
            let parent_path = path.rsplit_once('/').map(|(p, _)| p).unwrap_or("");
            if parent_path.is_empty() {
                return NO_ID;
            }
            if let Some(&id) = dir_map.get(parent_path) {
                return id;
            }
            let mut segs = parent_path.split('/');
            let root_id = segs.next().unwrap_or(parent_path);
            let mut cur_id = builder.ensure_root_dir(root_id);
            let mut acc = root_id.to_owned();
            dir_map.entry(acc.clone()).or_insert(cur_id);
            for seg in segs {
                acc.push('/');
                acc.push_str(seg);
                if let Some(&existing) = dir_map.get(&acc) {
                    cur_id = existing;
                } else {
                    let next_id = builder.push_synthetic_dir(cur_id, seg);
                    dir_map.insert(acc.clone(), next_id);
                    cur_id = next_id;
                }
            }
            cur_id
        };

        for entry in entries {
            let clean = entry.path.trim_matches('/');
            if clean.is_empty() {
                continue;
            }
            let parent_dir = ensure_parent(clean, &mut builder, &mut dir_map);
            let is_dir = entry.kind == FileKind::Directory;
            let cat = if is_dir {
                MediaCategory::Other
            } else if !entry.name.to_ascii_lowercase().ends_with(".ts") {
                MediaCategory::from_name_and_mime(&entry.name, &entry.mime_type)
            } else {
                entry.category
            };
            let (_eid, dir_id) = builder.push_entry(
                parent_dir,
                &entry.name,
                is_dir,
                entry.hidden,
                entry.size_bytes,
                entry.modified_epoch_ms,
                cat,
            );
            if is_dir {
                dir_map.insert(clean.to_owned(), dir_id);
            }
        }
        builder.finish()
    }

    #[inline]
    fn is_removed(&self, eid: usize) -> bool {
        self.removed
            .as_deref()
            .is_some_and(|bits| ((bits[eid >> 6] >> (eid & 63)) & 1) != 0)
    }

    #[inline]
    fn entry_name(&self, e: CompactEntry) -> &str {
        entry_name_ref(e, &self.names)
    }

    #[inline]
    fn entry_lower(&self, eid: u32, e: CompactEntry) -> &str {
        entry_lower_ref(eid, e, &self.names, &self.lowers, &self.non_ascii_lower)
    }

    #[inline]
    fn entry_size(&self, e: CompactEntry) -> u64 {
        if e.is_dir() { self.dirs[e.dir_id as usize].dir_size } else { e.size_bytes }
    }

    fn dir_name(&self, dir_id: u32) -> &str {
        let d = self.dirs[dir_id as usize];
        if d.entry_id != NO_ID {
            self.entry_name(self.entries[d.entry_id as usize])
        } else {
            let s = d.root_name_off as usize;
            &self.names[s..s + d.root_name_len as usize]
        }
    }

    #[allow(dead_code)]
    fn reconstruct_dir_path(&self, dir_id: u32) -> String {
        let mut parts: Vec<&str> = Vec::with_capacity(8);
        let mut cur = dir_id;
        while cur != NO_ID {
            parts.push(self.dir_name(cur));
            cur = self.dirs[cur as usize].parent_dir;
        }
        parts.reverse();
        parts.join("/")
    }

    fn reconstruct_entry_path(&self, e: CompactEntry) -> String {
        let mut parts: Vec<&str> = Vec::with_capacity(8);
        parts.push(self.entry_name(e));
        let mut cur = e.parent_dir;
        while cur != NO_ID {
            parts.push(self.dir_name(cur));
            cur = self.dirs[cur as usize].parent_dir;
        }
        parts.reverse();
        parts.join("/")
    }

    fn materialize_entry(&self, eid: u32) -> FileEntry {
        let e = self.entries[eid as usize];
        let name = self.entry_name(e).to_owned();
        let path = self.reconstruct_entry_path(e);
        let is_dir = e.is_dir();
        let category = e.category();
        let mime_type = if is_dir {
            "inode/directory".to_owned()
        } else if name.to_ascii_lowercase().ends_with(".ts") {
            if category == MediaCategory::Videos {
                "video/mp2t".to_owned()
            } else {
                "text/typescript".to_owned()
            }
        } else {
            mime_guess::from_path(&name).first_or_octet_stream().to_string()
        };
        let (size_bytes, visible_child_count, total_child_count) = if is_dir {
            let d = self.dirs[e.dir_id as usize];
            (d.dir_size, Some(u64::from(d.visible_count)), Some(u64::from(d.total_count)))
        } else {
            (e.size_bytes, None, None)
        };
        FileEntry {
            name,
            path,
            kind: e.kind(),
            size_bytes,
            modified_epoch_ms: e.modified_epoch_ms,
            mime_type,
            category,
            hidden: e.is_hidden(),
            child_count: None,
            visible_child_count,
            total_child_count,
        }
    }

    fn find_root_dir(&self, root_id: &str) -> Option<u32> {
        self.roots
            .binary_search_by(|r| {
                let name = &self.names[r.0 as usize..r.0 as usize + r.1 as usize];
                name.cmp(root_id)
            })
            .ok()
            .map(|i| self.roots[i].2)
    }

    fn find_child_dir(&self, parent_dir: u32, seg: &str) -> Option<u32> {
        let d = self.dirs[parent_dir as usize];
        let start = d.children_start as usize;
        let len = d.children_len as usize;
        for &eid in &self.child_ids[start..start + len] {
            let e = self.entries[eid as usize];
            if !e.is_dir() {
                break; // directories are sorted before files
            }
            if !self.is_removed(eid as usize) && self.entry_name(e) == seg {
                return Some(e.dir_id);
            }
        }
        None
    }

    fn resolve_dir_id(&self, virtual_path: &str) -> Option<u32> {
        let clean = virtual_path.trim_matches('/');
        if clean.is_empty() {
            return None;
        }
        let mut segs = clean.split('/');
        let root_id = segs.next()?;
        let mut cur = self.find_root_dir(root_id)?;
        for seg in segs {
            cur = self.find_child_dir(cur, seg)?;
        }
        Some(cur)
    }

    fn find_alive_id(&self, virtual_path: &str) -> Option<u32> {
        let clean = virtual_path.trim_matches('/');
        if clean.is_empty() {
            return None;
        }
        let (parent_path, leaf) = clean.rsplit_once('/')?;
        let parent_dir = self.resolve_dir_id(parent_path)?;
        let d = self.dirs[parent_dir as usize];
        let start = d.children_start as usize;
        let len = d.children_len as usize;
        for &eid in &self.child_ids[start..start + len] {
            if !self.is_removed(eid as usize) && self.entry_name(self.entries[eid as usize]) == leaf {
                return Some(eid);
            }
        }
        None
    }

    fn alive_entries(&self) -> Vec<FileEntry> {
        let mut out = Vec::with_capacity(self.entries.len().saturating_sub(self.removed_count));
        for eid in 0..self.entries.len() {
            if !self.is_removed(eid) {
                out.push(self.materialize_entry(eid as u32));
            }
        }
        out
    }

    fn without_prefix(&self, virtual_path: &str) -> Option<Self> {
        let target = virtual_path.trim_matches('/');
        if target.is_empty() {
            return None;
        }
        let root_eid = self.find_alive_id(target)?;
        let mut bits = match &self.removed {
            Some(existing) => existing.to_vec(),
            None => vec![0u64; (self.entries.len() + 63) / 64],
        };
        let mut dirs = self.dirs.clone();
        let mut dirty_dirs: HashSet<u32> = HashSet::new();
        let mut removed_count = self.removed_count;

        let mut stack = vec![root_eid];
        while let Some(eid) = stack.pop() {
            let idx = eid as usize;
            let mask = 1u64 << (idx & 63);
            if bits[idx >> 6] & mask != 0 {
                continue;
            }
            bits[idx >> 6] |= mask;
            removed_count += 1;

            let e = self.entries[idx];
            if e.parent_dir != NO_ID {
                let p = e.parent_dir as usize;
                dirs[p].total_count = dirs[p].total_count.saturating_sub(1);
                if !e.is_hidden() {
                    dirs[p].visible_count = dirs[p].visible_count.saturating_sub(1);
                }
                dirty_dirs.insert(e.parent_dir);
            }
            if !e.is_dir() && e.size_bytes > 0 {
                let mut cur = e.parent_dir;
                while cur != NO_ID {
                    dirs[cur as usize].dir_size = dirs[cur as usize].dir_size.saturating_sub(e.size_bytes);
                    dirty_dirs.insert(cur);
                    cur = dirs[cur as usize].parent_dir;
                }
            } else if e.is_dir() {
                let d = self.dirs[e.dir_id as usize];
                let start = d.children_start as usize;
                let len = d.children_len as usize;
                for &sub_eid in &self.child_ids[start..start + len] {
                    let sidx = sub_eid as usize;
                    if (bits[sidx >> 6] >> (sidx & 63)) & 1 == 0 {
                        stack.push(sub_eid);
                    }
                }
            }
        }

        for dir_id in dirty_dirs {
            let d = dirs[dir_id as usize];
            let start = d.children_start as usize;
            let len = d.children_len as usize;
            let (mut h_all, mut h_vis) = (FNV_OFFSET, FNV_OFFSET);
            for &eid in &self.child_ids[start..start + len] {
                let idx = eid as usize;
                if (bits[idx >> 6] >> (idx & 63)) & 1 != 0 {
                    continue;
                }
                let e = self.entries[idx];
                let name = self.entry_name(e);
                let sz = if e.is_dir() { dirs[e.dir_id as usize].dir_size } else { e.size_bytes };
                let cnt_all = if e.is_dir() { u64::from(dirs[e.dir_id as usize].total_count) } else { 0 };
                let kind_b = if e.is_dir() { FileKind::Directory as u8 } else { FileKind::File as u8 };
                h_all = fnv_entry(h_all, name.as_bytes(), sz, e.modified_epoch_ms, cnt_all, kind_b);
                if !e.is_hidden() {
                    let cnt_vis = if e.is_dir() { u64::from(dirs[e.dir_id as usize].visible_count) } else { 0 };
                    h_vis = fnv_entry(h_vis, name.as_bytes(), sz, e.modified_epoch_ms, cnt_vis, kind_b);
                }
            }
            dirs[dir_id as usize].etag_all = h_all;
            dirs[dir_id as usize].etag_visible = h_vis;
        }

        Some(Self {
            entries: Arc::clone(&self.entries),
            names: Arc::clone(&self.names),
            lowers: Arc::clone(&self.lowers),
            non_ascii_lower: Arc::clone(&self.non_ascii_lower),
            child_ids: Arc::clone(&self.child_ids),
            roots: Arc::clone(&self.roots),
            dirs,
            removed: Some(Arc::from(bits.into_boxed_slice())),
            removed_count,
            fingerprint: 0,
        })
    }

    fn etag(&self, path: &str, include_hidden: bool) -> Option<String> {
        let dir_id = self.resolve_dir_id(path)?;
        let d = self.dirs[dir_id as usize];
        Some(format_etag(if include_hidden { d.etag_all } else { d.etag_visible }))
    }

    fn list(&self, path: &str, include_hidden: bool) -> Option<(Vec<FileEntry>, String)> {
        let dir_id = self.resolve_dir_id(path)?;
        let d = self.dirs[dir_id as usize];
        let start = d.children_start as usize;
        let len = d.children_len as usize;
        let mut out = Vec::with_capacity(len);
        for &eid in &self.child_ids[start..start + len] {
            if self.is_removed(eid as usize) {
                continue;
            }
            let e = self.entries[eid as usize];
            if !include_hidden && e.is_hidden() {
                continue;
            }
            let mut fe = self.materialize_entry(eid);
            if fe.kind == FileKind::Directory {
                let cd = self.dirs[e.dir_id as usize];
                let vis = u64::from(cd.visible_count);
                let tot = u64::from(cd.total_count);
                fe.child_count = Some(if include_hidden { tot } else { vis });
                fe.visible_child_count = Some(vis);
                fe.total_child_count = Some(tot);
            }
            out.push(fe);
        }
        let etag = format_etag(if include_hidden { d.etag_all } else { d.etag_visible });
        Some((out, etag))
    }

    fn child_counts(&self, path: &str) -> Option<(u64, u64)> {
        let dir_id = self.resolve_dir_id(path)?;
        let d = self.dirs[dir_id as usize];
        Some((u64::from(d.visible_count), u64::from(d.total_count)))
    }

    #[allow(dead_code)]
    fn child_count(&self, path: &str, include_hidden: bool) -> u64 {
        let Some((vis, tot)) = self.child_counts(path) else { return 0 };
        if include_hidden { tot } else { vis }
    }

    fn dir_size(&self, path: &str) -> Option<u64> {
        let dir_id = self.resolve_dir_id(path)?;
        Some(self.dirs[dir_id as usize].dir_size)
    }

    fn subtree_entry_ids(&self, root_dir: u32, max_depth: Option<usize>) -> Vec<u32> {
        let mut out = Vec::new();
        let mut stack: Vec<(u32, usize)> = vec![(root_dir, 0)];
        while let Some((dir_id, depth)) = stack.pop() {
            let d = self.dirs[dir_id as usize];
            let start = d.children_start as usize;
            let len = d.children_len as usize;
            for &eid in &self.child_ids[start..start + len] {
                if self.is_removed(eid as usize) {
                    continue;
                }
                out.push(eid);
                let e = self.entries[eid as usize];
                if e.is_dir() && max_depth.map_or(true, |md| depth < md) {
                    stack.push((e.dir_id, depth + 1));
                }
            }
        }
        out
    }

    fn depth_from_root(&self, e: CompactEntry) -> usize {
        let mut depth = 0usize;
        let mut cur = e.parent_dir;
        while cur != NO_ID {
            let p = self.dirs[cur as usize].parent_dir;
            if p == NO_ID {
                break;
            }
            depth += 1;
            cur = p;
        }
        depth
    }

    fn any_rel_segment_matches(&self, e: CompactEntry, stop_dir: u32, text_low: &str) -> bool {
        if self.entry_name(e).eq_ignore_ascii_case(text_low) {
            return true;
        }
        let mut cur = e.parent_dir;
        while cur != NO_ID && cur != stop_dir {
            if self.dirs[cur as usize].parent_dir == NO_ID {
                break;
            }
            if self.dir_name(cur).eq_ignore_ascii_case(text_low) {
                return true;
            }
            cur = self.dirs[cur as usize].parent_dir;
        }
        false
    }

    fn save_binary_snapshot(&self, path: &Path, version: u64, truncated: bool) -> Result<()> {
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent)?;
        }
        let tmp_path = path.with_extension("tmp");
        let file = File::create(&tmp_path)?;
        let enc = zstd::stream::Encoder::new(BufWriter::with_capacity(64 * 1024, file), 3)?;
        let mut w = BufWriter::with_capacity(64 * 1024, enc);

        w.write_all(SNAPSHOT_MAGIC)?;
        write_u64(&mut w, version)?;
        write_i64(&mut w, now_epoch_ms())?;
        w.write_all(&[u8::from(truncated)])?;
        write_u32(&mut w, self.roots.len() as u32)?;
        write_u32(&mut w, self.dirs.len() as u32)?;
        write_u32(&mut w, self.entries.len() as u32)?;
        write_u32(&mut w, self.names.len() as u32)?;
        write_u32(&mut w, self.lowers.len() as u32)?;
        write_u32(&mut w, self.child_ids.len() as u32)?;
        write_u32(&mut w, self.non_ascii_lower.len() as u32)?;

        for &(off, len, dir_id) in self.roots.iter() {
            write_u32(&mut w, off)?;
            write_u16(&mut w, len)?;
            write_u32(&mut w, dir_id)?;
        }
        w.write_all(self.names.as_bytes())?;
        w.write_all(self.lowers.as_bytes())?;
        for (&eid, s) in self.non_ascii_lower.iter() {
            write_u32(&mut w, eid)?;
            write_u32(&mut w, s.len() as u32)?;
            w.write_all(s.as_bytes())?;
        }
        for d in self.dirs.iter() {
            write_u32(&mut w, d.entry_id)?;
            write_u32(&mut w, d.parent_dir)?;
            write_u32(&mut w, d.root_name_off)?;
            write_u32(&mut w, d.children_start)?;
            write_u32(&mut w, d.children_len)?;
            write_u32(&mut w, d.visible_count)?;
            write_u32(&mut w, d.total_count)?;
            write_u16(&mut w, d.root_name_len)?;
            write_u64(&mut w, d.dir_size)?;
            write_u64(&mut w, d.etag_all)?;
            write_u64(&mut w, d.etag_visible)?;
        }
        for &cid in self.child_ids.iter() {
            write_u32(&mut w, cid)?;
        }
        for e in self.entries.iter() {
            write_u64(&mut w, e.size_bytes)?;
            write_i64(&mut w, e.modified_epoch_ms)?;
            write_u32(&mut w, e.name_off)?;
            write_u32(&mut w, e.parent_dir)?;
            write_u32(&mut w, e.dir_id)?;
            write_u32(&mut w, e.lower_off)?;
            write_u16(&mut w, e.name_len)?;
            w.write_all(&[e.flags])?;
        }
        let enc = w.into_inner().map_err(|e| MeshError::Io(e.into_error()))?;
        let mut bw = enc.finish()?;
        bw.flush()?;
        fs::rename(&tmp_path, path)?;
        Ok(())
    }

    fn load_binary_snapshot(path: &Path, max_entries: usize) -> Result<(Self, u64, bool)> {
        let file = File::open(path)?;
        let dec = zstd::stream::Decoder::new(BufReader::with_capacity(64 * 1024, file))?;
        let mut r = BufReader::with_capacity(64 * 1024, dec);

        let mut magic = [0u8; 4];
        r.read_exact(&mut magic)?;
        if &magic != SNAPSHOT_MAGIC {
            return Err(MeshError::Serialization("not an MFI2 snapshot".into()));
        }
        let version = read_u64(&mut r)?;
        let _built_at = read_i64(&mut r)?;
        let mut trunc_b = [0u8; 1];
        r.read_exact(&mut trunc_b)?;
        let truncated = trunc_b[0] != 0;

        let root_len = read_u32(&mut r)? as usize;
        let dir_len = read_u32(&mut r)? as usize;
        let entry_len = read_u32(&mut r)? as usize;
        let names_len = read_u32(&mut r)? as usize;
        let lowers_len = read_u32(&mut r)? as usize;
        let child_ids_len = read_u32(&mut r)? as usize;
        let non_ascii_len = read_u32(&mut r)? as usize;

        if entry_len > max_entries {
            return Err(MeshError::Serialization("snapshot exceeds max_entries cap".into()));
        }

        let mut roots = Vec::with_capacity(root_len);
        for _ in 0..root_len {
            roots.push((read_u32(&mut r)?, read_u16(&mut r)?, read_u32(&mut r)?));
        }

        let mut names_bytes = vec![0u8; names_len];
        r.read_exact(&mut names_bytes)?;
        let names_str = String::from_utf8(names_bytes)
            .map_err(|e| MeshError::Serialization(e.to_string()))?;

        let mut lowers_bytes = vec![0u8; lowers_len];
        r.read_exact(&mut lowers_bytes)?;
        let lowers_str = String::from_utf8(lowers_bytes)
            .map_err(|e| MeshError::Serialization(e.to_string()))?;

        let mut non_ascii_lower = HashMap::with_capacity(non_ascii_len);
        for _ in 0..non_ascii_len {
            let eid = read_u32(&mut r)?;
            let slen = read_u32(&mut r)? as usize;
            let mut sb = vec![0u8; slen];
            r.read_exact(&mut sb)?;
            let s = String::from_utf8(sb)
                .map_err(|e| MeshError::Serialization(e.to_string()))?;
            non_ascii_lower.insert(eid, s.into_boxed_str());
        }

        let mut dirs = Vec::with_capacity(dir_len);
        for _ in 0..dir_len {
            dirs.push(DirMeta {
                entry_id: read_u32(&mut r)?,
                parent_dir: read_u32(&mut r)?,
                root_name_off: read_u32(&mut r)?,
                children_start: read_u32(&mut r)?,
                children_len: read_u32(&mut r)?,
                visible_count: read_u32(&mut r)?,
                total_count: read_u32(&mut r)?,
                root_name_len: read_u16(&mut r)?,
                _pad: 0,
                dir_size: read_u64(&mut r)?,
                etag_all: read_u64(&mut r)?,
                etag_visible: read_u64(&mut r)?,
            });
        }

        let mut child_ids = Vec::with_capacity(child_ids_len);
        for _ in 0..child_ids_len {
            child_ids.push(read_u32(&mut r)?);
        }

        let mut entries = Vec::with_capacity(entry_len);
        for _ in 0..entry_len {
            let size_bytes = read_u64(&mut r)?;
            let modified_epoch_ms = read_i64(&mut r)?;
            let name_off = read_u32(&mut r)?;
            let parent_dir = read_u32(&mut r)?;
            let dir_id = read_u32(&mut r)?;
            let lower_off = read_u32(&mut r)?;
            let name_len = read_u16(&mut r)?;
            let mut fb = [0u8; 1];
            r.read_exact(&mut fb)?;
            entries.push(CompactEntry {
                size_bytes,
                modified_epoch_ms,
                name_off,
                parent_dir,
                dir_id,
                lower_off,
                name_len,
                flags: fb[0],
                _pad: 0,
            });
        }

        let mut idx = Index {
            entries: Arc::from(entries.into_boxed_slice()),
            names: Arc::from(names_str.into_boxed_str()),
            lowers: Arc::from(lowers_str.into_boxed_str()),
            non_ascii_lower: Arc::new(non_ascii_lower),
            child_ids: Arc::from(child_ids.into_boxed_slice()),
            roots: Arc::from(roots.into_boxed_slice()),
            dirs: dirs.into_boxed_slice(),
            removed: None,
            removed_count: 0,
            fingerprint: 0,
        };
        idx.fingerprint = compute_index_fingerprint(&idx, entry_len);
        Ok((idx, version, truncated))
    }
}

#[inline]
fn write_u16(w: &mut impl Write, v: u16) -> std::io::Result<()> {
    w.write_all(&v.to_le_bytes())
}
#[inline]
fn write_u32(w: &mut impl Write, v: u32) -> std::io::Result<()> {
    w.write_all(&v.to_le_bytes())
}
#[inline]
fn write_u64(w: &mut impl Write, v: u64) -> std::io::Result<()> {
    w.write_all(&v.to_le_bytes())
}
#[inline]
fn write_i64(w: &mut impl Write, v: i64) -> std::io::Result<()> {
    w.write_all(&v.to_le_bytes())
}
#[inline]
fn read_u16(r: &mut impl Read) -> std::io::Result<u16> {
    let mut b = [0u8; 2];
    r.read_exact(&mut b)?;
    Ok(u16::from_le_bytes(b))
}
#[inline]
fn read_u32(r: &mut impl Read) -> std::io::Result<u32> {
    let mut b = [0u8; 4];
    r.read_exact(&mut b)?;
    Ok(u32::from_le_bytes(b))
}
#[inline]
fn read_u64(r: &mut impl Read) -> std::io::Result<u64> {
    let mut b = [0u8; 8];
    r.read_exact(&mut b)?;
    Ok(u64::from_le_bytes(b))
}
#[inline]
fn read_i64(r: &mut impl Read) -> std::io::Result<i64> {
    let mut b = [0u8; 8];
    r.read_exact(&mut b)?;
    Ok(i64::from_le_bytes(b))
}

pub(crate) fn directory_etag(entries: &[FileEntry]) -> String {
    let mut hash = FNV_OFFSET;
    for entry in entries {
        hash = fnv_entry(
            hash,
            entry.name.as_bytes(),
            entry.size_bytes,
            entry.modified_epoch_ms,
            entry.child_count.unwrap_or(0),
            entry.kind as u8,
        );
    }
    format_etag(hash)
}

#[inline]
fn format_etag(hash: u64) -> String {
    format!("\"{hash:016x}\"")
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

/// Read-optimized compact in-memory index.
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
    truncated: Arc<AtomicBool>,
}

impl FileIndexer {
    pub fn new(roots: Vec<SharedRoot>, state_dir: impl AsRef<Path>) -> Self {
        Self::with_options(roots, state_dir, MAX_INDEX_ENTRIES, false)
    }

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
            index: Arc::new(RwLock::new(Arc::new(IndexBuilder::new().finish()))),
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

    pub fn is_truncated(&self) -> bool {
        self.truncated.load(Ordering::Relaxed)
    }

    pub fn version(&self) -> u64 {
        self.version.load(Ordering::Relaxed)
    }

    pub async fn count(&self) -> usize {
        let idx = self.index.read().await;
        idx.entries.len().saturating_sub(idx.removed_count)
    }

    pub async fn list_directory(
        &self,
        path: &str,
        include_hidden: bool,
    ) -> Option<(Vec<FileEntry>, String)> {
        let index = self.index.read().await.clone();
        index.list(path.trim_matches('/'), include_hidden)
    }

    pub async fn dir_etag(&self, path: &str, include_hidden: bool) -> Option<String> {
        let index = self.index.read().await.clone();
        index.etag(path.trim_matches('/'), include_hidden)
    }

    pub async fn child_counts_for(&self, virtual_path: &str) -> Option<(u64, u64)> {
        let index = self.index.read().await.clone();
        index.child_counts(virtual_path.trim_matches('/'))
    }

    pub async fn dir_sizes_for(&self, paths: &[String]) -> HashMap<String, u64> {
        let index = self.index.read().await.clone();
        paths
            .iter()
            .filter_map(|p| index.dir_size(p.trim_matches('/')).map(|bytes| (p.clone(), bytes)))
            .collect()
    }

    /// Stage 1 duplicate candidate grouping in memory (returns only size buckets with >= 2 files).
    pub(crate) async fn duplicate_size_candidates(
        &self,
        path_prefix: Option<&str>,
        min_size_bytes: u64,
        include_hidden: bool,
    ) -> Vec<(u64, Vec<String>)> {
        let index = self.index.read().await.clone();
        let ids: Vec<u32> = match path_prefix.map(|p| p.trim_matches('/')).filter(|p| !p.is_empty()) {
            Some(prefix) => match index.resolve_dir_id(prefix) {
                Some(dir_id) => index.subtree_entry_ids(dir_id, None),
                None => return Vec::new(),
            },
            None => (0..index.entries.len() as u32).collect(),
        };
        let mut buckets: HashMap<u64, Vec<u32>> = HashMap::new();
        for eid in ids {
            let idx = eid as usize;
            if index.is_removed(idx) {
                continue;
            }
            let e = index.entries[idx];
            if e.is_dir() || (!include_hidden && e.is_hidden()) || e.size_bytes < min_size_bytes {
                continue;
            }
            buckets.entry(e.size_bytes).or_default().push(eid);
        }
        buckets
            .into_iter()
            .filter(|(_, list)| list.len() >= 2)
            .map(|(size, list)| {
                let paths = list
                    .into_iter()
                    .map(|eid| index.reconstruct_entry_path(index.entries[eid as usize]))
                    .collect();
                (size, paths)
            })
            .collect()
    }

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
        if let Ok(built) = tokio::task::spawn_blocking(move || Arc::new(Index::from_entries(next_entries))).await {
            *self.index.write().await = built;
            self.version.fetch_add(1, Ordering::Relaxed);
        }
    }

    pub async fn upsert_entry(&self, entry: FileEntry) {
        let current = self.index.read().await.clone();
        if let Some(id) = current.find_alive_id(&entry.path) {
            let ex = current.entries[id as usize];
            let ex_size = current.entry_size(ex);
            if ex.kind() == entry.kind
                && ex_size == entry.size_bytes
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
        if let Ok(built) = tokio::task::spawn_blocking(move || Arc::new(Index::from_entries(next_entries))).await {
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
            .map(|root| {
                let (vis, tot) = index.child_counts(&root.id).unwrap_or((0, 0));
                FileEntry {
                    name: root.label.clone(),
                    path: root.id.clone(),
                    kind: FileKind::Directory,
                    size_bytes: index.dir_size(&root.id).unwrap_or(0),
                    modified_epoch_ms: 0,
                    mime_type: "inode/directory".into(),
                    category: MediaCategory::Other,
                    hidden: false,
                    child_count: Some(if include_hidden { tot } else { vis }),
                    visible_child_count: Some(vis),
                    total_child_count: Some(tot),
                }
            })
            .collect::<Vec<_>>();
        entries.sort_by(|a, b| a.name.to_lowercase().cmp(&b.name.to_lowercase()));
        let etag = directory_etag(&entries);
        (entries, etag)
    }

    /// Loads a persisted zstd-compressed snapshot (compact `MFI2` binary format,
    /// with seamless fallback to legacy JSON snapshots).
    pub async fn load_snapshot(&self) -> Result<bool> {
        if !self.snapshot_path.exists() {
            return Ok(false);
        }
        let path = self.snapshot_path.clone();
        let max_entries = self.max_entries;
        let loaded = tokio::task::spawn_blocking(move || -> Result<(Index, u64, bool)> {
            match Index::load_binary_snapshot(&path, max_entries) {
                Ok(v) => Ok(v),
                Err(_) => {
                    // Legacy JSON-in-zstd fallback.
                    let file = File::open(&path)?;
                    let mut decoder = zstd::stream::Decoder::new(BufReader::new(file))?;
                    let mut raw = Vec::new();
                    decoder.read_to_end(&mut raw)?;
                    let mut decoded: IndexSnapshot = serde_json::from_slice(&raw)?;
                    let over_cap = decoded.entries.len() > max_entries;
                    decoded.entries.truncate(max_entries);
                    let truncated = decoded.truncated || over_cap;
                    Ok((Index::from_entries(decoded.entries), decoded.version, truncated))
                }
            }
        })
        .await
        .map_err(|e| MeshError::Server(e.to_string()))??;

        let (idx, ver, truncated) = loaded;
        if self.version() == 0 {
            let mut guard = self.index.write().await;
            if self.version() == 0 {
                *guard = Arc::new(idx);
                self.truncated.store(truncated, Ordering::Relaxed);
                self.version.store(ver, Ordering::Relaxed);
            }
        }
        Ok(true)
    }

    /// Traverses the filesystem directly into a compact `Index` and atomically swaps it in.
    pub async fn rebuild(&self) -> Result<usize> {
        let roots = self.roots.clone();
        let max_entries = self.max_entries;
        let skip_root_scan = self.skip_root_scan;
        let excluded_paths = self.excluded_paths.clone();
        let (built_idx, scanned_truncated) = tokio::task::spawn_blocking(move || {
            scan_roots_compact(&roots, max_entries, skip_root_scan, &excluded_paths)
        })
        .await
        .map_err(|e| MeshError::Server(e.to_string()))?;

        let count = built_idx.entries.len();
        {
            let current = self.index.read().await;
            if current.removed.is_none()
                && current.fingerprint == built_idx.fingerprint
                && current.entries.len() == count
                && self.is_truncated() == scanned_truncated
                && self.snapshot_path.exists()
            {
                return Ok(count);
            }
        }
        let next_ver = self.version.fetch_add(1, Ordering::Relaxed) + 1;
        let built = Arc::new(built_idx);
        *self.index.write().await = built.clone();
        self.truncated.store(scanned_truncated, Ordering::Relaxed);

        let snapshot_path = self.snapshot_path.clone();
        let _ = tokio::task::spawn_blocking(move || {
            let _ = built.save_binary_snapshot(&snapshot_path, next_ver, scanned_truncated);
        })
        .await;

        Ok(count)
    }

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

    /// Exports JSON-in-zstd snapshot for wire compatibility with remote peers.
    pub async fn export_zstd_snapshot(&self) -> Result<Vec<u8>> {
        let index = self.index.read().await.clone();
        let version = self.version();
        let truncated = self.is_truncated();
        tokio::task::spawn_blocking(move || -> Result<Vec<u8>> {
            let alive = index.alive_entries();
            let json = serde_json::to_vec(&IndexSnapshotRef {
                version,
                built_at_epoch_ms: now_epoch_ms(),
                entries: &alive,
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

    pub async fn import_zstd_snapshot(&self, compressed: &[u8]) -> Result<usize> {
        let owned = compressed.to_vec();
        let max_entries = self.max_entries;
        let (built, ver, truncated) = tokio::task::spawn_blocking(move || -> Result<(Index, u64, bool)> {
            let mut decoder = zstd::stream::Decoder::new(&owned[..])?;
            let mut raw = Vec::new();
            decoder.read_to_end(&mut raw)?;
            let mut decoded: IndexSnapshot = serde_json::from_slice(&raw)?;
            let over_cap = decoded.entries.len() > max_entries;
            decoded.entries.truncate(max_entries);
            let truncated = decoded.truncated || over_cap;
            Ok((Index::from_entries(decoded.entries), decoded.version, truncated))
        })
        .await
        .map_err(|e| MeshError::Server(e.to_string()))??;
        let len = built.entries.len();
        *self.index.write().await = Arc::new(built);
        self.truncated.store(truncated, Ordering::Relaxed);
        self.version.store(ver, Ordering::Relaxed);
        Ok(len)
    }

    pub async fn search(&self, query: &SearchQuery) -> Result<SearchResponse> {
        let started = Instant::now();
        let index = self.index.read().await.clone();
        let index_version = self.version();
        let query = query.clone();
        let (q, total_matches, total_size_bytes, hits) =
            tokio::task::spawn_blocking(move || search_compact_index(&index, &query))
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

struct CompiledFilters {
    q: String,
    regex: Option<regex::Regex>,
    fuzzy_pattern: Option<Pattern>,
    q_chars: Vec<char>,
    max_dist: usize,
    needle_low: String,
    effective_after_ms: Option<i64>,
    ext_suffixes: Vec<String>,
    prepared_exclude_rules: Vec<(String, String, ExcludeRuleMode)>,
    exclude_ext_suffixes: Vec<String>,
    exclude_regex: Option<regex::Regex>,
    exclude_terms: Vec<String>,
}

fn compile_filters(query: &SearchQuery) -> Result<CompiledFilters> {
    let q = query.q.trim().to_string();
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
    let fuzzy_pattern = if query.mode == SearchMode::Fuzzy && !q.is_empty() {
        let case_mode = if query.case_sensitive { CaseMatching::Respect } else { CaseMatching::Ignore };
        Some(Pattern::parse(&q, case_mode, Normalization::Smart))
    } else {
        None
    };
    let needle_low = q.to_lowercase();
    let q_chars: Vec<char> = if query.case_sensitive { q.chars().collect() } else { needle_low.chars().collect() };
    let max_dist = max_levenshtein_distance(q_chars.len());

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
    let ext_suffixes = query
        .extensions
        .iter()
        .map(|s| s.trim().trim_start_matches('.').to_ascii_lowercase())
        .filter(|s| !s.is_empty())
        .map(|s| format!(".{s}"))
        .collect();
    let prepared_exclude_rules = query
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
    let exclude_ext_suffixes = query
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
    let exclude_terms = if query.mode != SearchMode::Regex && !exclude_raw.is_empty() {
        exclude_raw
            .split([',', ' '])
            .map(|s| s.trim())
            .filter(|s| !s.is_empty())
            .map(|s| if query.case_sensitive { s.to_string() } else { s.to_lowercase() })
            .collect()
    } else {
        Vec::new()
    };

    Ok(CompiledFilters {
        q,
        regex,
        fuzzy_pattern,
        q_chars,
        max_dist,
        needle_low,
        effective_after_ms,
        ext_suffixes,
        prepared_exclude_rules,
        exclude_ext_suffixes,
        exclude_regex,
        exclude_terms,
    })
}

fn highlight_name(
    name: &str,
    lower: &str,
    query: &SearchQuery,
    f: &CompiledFilters,
    matcher: &mut Matcher,
    char_buf: &mut Vec<char>,
    idx_buf: &mut Vec<u32>,
) -> Vec<HighlightSpan> {
    if f.q.is_empty() {
        return Vec::new();
    }
    match query.mode {
        SearchMode::Literal => find_literal_spans(name, &f.q, query.case_sensitive).unwrap_or_default(),
        SearchMode::Regex => f
            .regex
            .as_ref()
            .map(|re| {
                re.find_iter(name)
                    .map(|m| byte_range_to_char_span(name, m.start(), m.end()))
                    .collect()
            })
            .unwrap_or_default(),
        SearchMode::Fuzzy => {
            let hay_str = if query.case_sensitive { name } else { lower };
            let (mut hc, mut p, mut c, mut ps, mut cs) = (Vec::new(), Vec::new(), Vec::new(), Vec::new(), Vec::new());
            if let Some((_d, s, e)) = best_levenshtein_substring(
                &f.q_chars,
                hay_str,
                f.max_dist,
                &mut hc,
                &mut p,
                &mut c,
                &mut ps,
                &mut cs,
            ) {
                vec![HighlightSpan { start: s, end: e }]
            } else if let Some(indices) = match_initialism(name, &f.q_chars, query.case_sensitive) {
                collapse_indices_to_spans(&indices)
            } else {
                idx_buf.clear();
                let hay = Utf32Str::new(name, char_buf);
                f.fuzzy_pattern
                    .as_ref()
                    .and_then(|pat| pat.indices(hay, matcher, idx_buf))
                    .map(|_| collapse_indices_to_spans(idx_buf))
                    .unwrap_or_default()
            }
        }
    }
}

fn search_compact_index(index: &Index, query: &SearchQuery) -> Result<(String, usize, u64, Vec<SearchHit>)> {
    let f = compile_filters(query)?;
    let folder_prefix = if query.scope == SearchScope::Folder {
        query
            .path_prefix
            .as_deref()
            .map(|p| p.trim_matches('/').to_string())
            .filter(|p| !p.is_empty())
    } else {
        None
    };

    let (scope_dir_id, candidates_opt) = if let Some(prefix) = &folder_prefix {
        let Some(dir_id) = index.resolve_dir_id(prefix) else {
            return Ok((f.q, 0, 0, Vec::new()));
        };
        (dir_id, Some(index.subtree_entry_ids(dir_id, query.max_depth)))
    } else {
        (NO_ID, None)
    };

    let passes = |eid: usize| -> bool {
        if index.is_removed(eid) {
            return false;
        }
        let e = index.entries[eid];
        if !query.include_hidden && e.is_hidden() {
            return false;
        }
        if let Some(kind) = query.kind {
            if e.kind() != kind {
                return false;
            }
        }
        if let Some(before) = query.modified_before_ms {
            if e.modified_epoch_ms >= before {
                return false;
            }
        }
        if let Some(after) = f.effective_after_ms {
            if e.modified_epoch_ms <= after {
                return false;
            }
        }
        if let Some(cat) = query.category {
            if e.is_dir() || e.category() != cat {
                return false;
            }
        }
        let name = index.entry_name(e);
        let lower = index.entry_lower(eid as u32, e);
        let has_ext_filter = !f.ext_suffixes.is_empty() || query.no_extension;
        if has_ext_filter {
            if e.is_dir() {
                return false;
            }
            let ext_ok = f.ext_suffixes.iter().any(|s| lower.ends_with(s.as_str()));
            let no_ext_ok = query.no_extension && has_no_extension(name);
            if !ext_ok && !no_ext_ok {
                return false;
            }
        }
        if !f.exclude_ext_suffixes.is_empty()
            && !e.is_dir()
            && f.exclude_ext_suffixes.iter().any(|s| lower.ends_with(s.as_str()))
        {
            return false;
        }
        if let Some(re) = &f.exclude_regex {
            if re.is_match(name) {
                return false;
            }
        }
        if !f.exclude_terms.is_empty() {
            let hay = if query.case_sensitive { name } else { lower };
            if f.exclude_terms.iter().any(|t| hay.contains(t.as_str())) {
                return false;
            }
        }
        if !f.prepared_exclude_rules.is_empty() {
            for (text_low, ext_suffix, mode) in &f.prepared_exclude_rules {
                let name_hit = *mode != ExcludeRuleMode::Extension
                    && index.any_rel_segment_matches(e, scope_dir_id, text_low);
                let ext_hit = *mode != ExcludeRuleMode::Name
                    && !e.is_dir()
                    && lower.len() > ext_suffix.len()
                    && lower.ends_with(ext_suffix.as_str());
                if name_hit || ext_hit {
                    return false;
                }
            }
        }
        if scope_dir_id == NO_ID {
            if let Some(max_d) = query.max_depth {
                if index.depth_from_root(e) > max_d {
                    return false;
                }
            }
        }
        true
    };

    let score_one = |eid: usize| -> Option<(usize, i64)> {
        if !passes(eid) {
            return None;
        }
        if f.q.is_empty() {
            return Some((eid, 0));
        }
        let e = index.entries[eid];
        let name = index.entry_name(e);
        let lower = index.entry_lower(eid as u32, e);
        match query.mode {
            SearchMode::Literal => {
                let ok = if query.case_sensitive {
                    name.contains(f.q.as_str())
                } else {
                    lower.contains(f.needle_low.as_str())
                };
                ok.then(|| (eid, 1000 - (name.len() as i64).min(900)))
            }
            SearchMode::Regex => f
                .regex
                .as_ref()
                .expect("regex compiled")
                .is_match(name)
                .then(|| (eid, 900 - (name.len() as i64).min(800))),
            SearchMode::Fuzzy => unreachable!("fuzzy uses map_init path"),
        }
    };

    let mut scored: Vec<(usize, i64)> = if query.mode == SearchMode::Fuzzy && !f.q.is_empty() {
        let pattern = f.fuzzy_pattern.as_ref().expect("fuzzy pattern built");
        let work = |eid: usize,
                    state: &mut (Matcher, Vec<char>, Vec<char>, Vec<usize>, Vec<usize>, Vec<usize>, Vec<usize>)|
         -> Option<(usize, i64)> {
            if !passes(eid) {
                return None;
            }
            let e = index.entries[eid];
            let name = index.entry_name(e);
            let lower = index.entry_lower(eid as u32, e);
            let hay_str = if query.case_sensitive { name } else { lower };
            let (matcher, utf_buf, hay_chars, prev, curr, prev_start, curr_start) = state;
            if let Some((dist, _s, _e)) = best_levenshtein_substring(
                &f.q_chars,
                hay_str,
                f.max_dist,
                hay_chars,
                prev,
                curr,
                prev_start,
                curr_start,
            ) {
                let len_pen = (name.len() as i64).min(300);
                return Some((eid, 2000 - (dist as i64) * 350 - len_pen));
            }
            if f.q_chars.len() >= 2 && matches_initialism(name, &f.q_chars, query.case_sensitive) {
                let hay = Utf32Str::new(name, utf_buf);
                let bonus = pattern.score(hay, matcher).unwrap_or(1) as i64;
                return Some((eid, 700 + bonus.min(200) - (name.len() as i64).min(150)));
            }
            None
        };
        let init = || (Matcher::new(Config::DEFAULT), Vec::new(), Vec::new(), Vec::new(), Vec::new(), Vec::new(), Vec::new());
        match &candidates_opt {
            Some(ids) => ids.par_iter().map_init(init, |st, &id| work(id as usize, st)).flatten().collect(),
            None => (0..index.entries.len()).into_par_iter().map_init(init, |st, id| work(id, st)).flatten().collect(),
        }
    } else {
        match &candidates_opt {
            Some(ids) => ids.par_iter().filter_map(|&id| score_one(id as usize)).collect(),
            None => (0..index.entries.len()).into_par_iter().filter_map(score_one).collect(),
        }
    };

    let total_matches = scored.len();
    let total_size_bytes: u64 = scored
        .iter()
        .map(|&(eid, _)| {
            let e = index.entries[eid];
            if e.is_dir() { 0 } else { e.size_bytes }
        })
        .sum();
    let limit = if query.limit == 0 { DEFAULT_LIMIT } else { query.limit.min(MAX_LIMIT) };
    let sort_mode = query.sort.as_deref().unwrap_or("relevance");

    let cmp = |a: &(usize, i64), b: &(usize, i64)| {
        let ea = index.entries[a.0];
        let eb = index.entries[b.0];
        let la = index.entry_lower(a.0 as u32, ea);
        let lb = index.entry_lower(b.0 as u32, eb);
        match sort_mode {
            "modified_desc" => eb.modified_epoch_ms.cmp(&ea.modified_epoch_ms).then_with(|| la.cmp(lb)),
            "modified_asc" => ea.modified_epoch_ms.cmp(&eb.modified_epoch_ms).then_with(|| la.cmp(lb)),
            "size_desc" => index.entry_size(eb).cmp(&index.entry_size(ea)).then_with(|| la.cmp(lb)),
            "size_asc" => index.entry_size(ea).cmp(&index.entry_size(eb)).then_with(|| la.cmp(lb)),
            "name_asc" => la.cmp(lb).then_with(|| a.0.cmp(&b.0)),
            "name_desc" => lb.cmp(la).then_with(|| a.0.cmp(&b.0)),
            _ => b.1.cmp(&a.1).then_with(|| la.cmp(lb)).then_with(|| a.0.cmp(&b.0)),
        }
    };
    if scored.len() > limit {
        scored.select_nth_unstable_by(limit, cmp);
        scored.truncate(limit);
    }
    scored.sort_unstable_by(cmp);

    let mut matcher = Matcher::new(Config::DEFAULT);
    let mut char_buf = Vec::new();
    let mut idx_buf = Vec::new();
    let hits = scored
        .into_iter()
        .map(|(eid, score)| {
            let e = index.entries[eid];
            let name = index.entry_name(e);
            let lower = index.entry_lower(eid as u32, e);
            let highlight_spans = highlight_name(name, lower, query, &f, &mut matcher, &mut char_buf, &mut idx_buf);
            let mut entry = index.materialize_entry(eid as u32);
            if entry.kind == FileKind::Directory {
                let d = index.dirs[e.dir_id as usize];
                let vis = u64::from(d.visible_count);
                let tot = u64::from(d.total_count);
                entry.child_count = Some(if query.include_hidden { tot } else { vis });
                entry.visible_child_count = Some(vis);
                entry.total_child_count = Some(tot);
            }
            SearchHit { entry, score, highlight_spans }
        })
        .collect();

    Ok((f.q, total_matches, total_size_bytes, hits))
}

/// Shared by `root_su.rs` for live root-folder searches.
pub(crate) fn search_entries_with_size(
    entries: &[FileEntry],
    lower: &[String],
    child_counts: Option<&HashMap<String, (u64, u64)>>,
    query: &SearchQuery,
) -> Result<(String, usize, u64, Vec<SearchHit>)> {
    let f = compile_filters(query)?;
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

    let passes = |i: usize| -> bool {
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
        if let Some(after) = f.effective_after_ms {
            if e.modified_epoch_ms <= after {
                return false;
            }
        }
        if let Some(cat) = query.category {
            if e.kind == FileKind::Directory || e.category != cat {
                return false;
            }
        }
        let has_ext_filter = !f.ext_suffixes.is_empty() || query.no_extension;
        if has_ext_filter {
            if e.kind == FileKind::Directory {
                return false;
            }
            let ext_ok = f.ext_suffixes.iter().any(|s| lower[i].ends_with(s.as_str()));
            let no_ext_ok = query.no_extension && has_no_extension(&e.name);
            if !ext_ok && !no_ext_ok {
                return false;
            }
        }
        if !f.exclude_ext_suffixes.is_empty()
            && e.kind == FileKind::File
            && f.exclude_ext_suffixes.iter().any(|s| lower[i].ends_with(s.as_str()))
        {
            return false;
        }
        if let Some(re) = &f.exclude_regex {
            if re.is_match(&e.name) {
                return false;
            }
        }
        if !f.exclude_terms.is_empty() {
            let hay = if query.case_sensitive { e.name.as_str() } else { lower[i].as_str() };
            if f.exclude_terms.iter().any(|t| hay.contains(t.as_str())) {
                return false;
            }
        }
        if !f.prepared_exclude_rules.is_empty() {
            let rel = if let Some(prefix_slash) = &folder_prefix_slash {
                e.path.strip_prefix(prefix_slash.as_str()).unwrap_or(e.path.as_str())
            } else {
                e.path.split_once('/').map(|(_, r)| r).unwrap_or(e.path.as_str())
            };
            for (text_low, ext_suffix, mode) in &f.prepared_exclude_rules {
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
                if rel.bytes().filter(|&b| b == b'/').count() > max_d {
                    return false;
                }
            }
        } else if let Some(max_d) = query.max_depth {
            let rel = e.path.split_once('/').map(|(_, r)| r).unwrap_or("");
            if rel.bytes().filter(|&b| b == b'/').count() > max_d {
                return false;
            }
        }
        true
    };

    let mut scored: Vec<(usize, i64)> = if f.q.is_empty() {
        (0..entries.len()).into_par_iter().filter(|&i| passes(i)).map(|i| (i, 0)).collect()
    } else {
        match query.mode {
            SearchMode::Literal => (0..entries.len())
                .into_par_iter()
                .filter(|&i| passes(i))
                .filter(|&i| {
                    if query.case_sensitive {
                        entries[i].name.contains(f.q.as_str())
                    } else {
                        lower[i].contains(f.needle_low.as_str())
                    }
                })
                .map(|i| (i, 1000 - (entries[i].name.len() as i64).min(900)))
                .collect(),
            SearchMode::Regex => {
                let re = f.regex.as_ref().expect("regex compiled");
                (0..entries.len())
                    .into_par_iter()
                    .filter(|&i| passes(i))
                    .filter(|&i| re.is_match(&entries[i].name))
                    .map(|i| (i, 900 - (entries[i].name.len() as i64).min(800)))
                    .collect()
            }
            SearchMode::Fuzzy => {
                let pattern = f.fuzzy_pattern.as_ref().expect("fuzzy pattern");
                (0..entries.len())
                    .into_par_iter()
                    .map_init(
                        || (Matcher::new(Config::DEFAULT), Vec::new(), Vec::new(), Vec::new(), Vec::new(), Vec::new(), Vec::new()),
                        |(matcher, utf_buf, hay_chars, prev, curr, prev_start, curr_start), i| {
                            if !passes(i) {
                                return None;
                            }
                            let hay_str = if query.case_sensitive { entries[i].name.as_str() } else { lower[i].as_str() };
                            if let Some((dist, _s, _e)) = best_levenshtein_substring(
                                &f.q_chars,
                                hay_str,
                                f.max_dist,
                                hay_chars,
                                prev,
                                curr,
                                prev_start,
                                curr_start,
                            ) {
                                let len_pen = (entries[i].name.len() as i64).min(300);
                                return Some((i, 2000 - (dist as i64) * 350 - len_pen));
                            }
                            if f.q_chars.len() >= 2 && matches_initialism(&entries[i].name, &f.q_chars, query.case_sensitive) {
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

    let total_matches = scored.len();
    let total_size_bytes: u64 = scored
        .iter()
        .map(|(i, _)| if entries[*i].kind == FileKind::File { entries[*i].size_bytes } else { 0 })
        .sum();
    let limit = if query.limit == 0 { DEFAULT_LIMIT } else { query.limit.min(MAX_LIMIT) };
    let sort_mode = query.sort.as_deref().unwrap_or("relevance");
    let cmp = |a: &(usize, i64), b: &(usize, i64)| match sort_mode {
        "modified_desc" => entries[b.0].modified_epoch_ms.cmp(&entries[a.0].modified_epoch_ms).then_with(|| lower[a.0].cmp(&lower[b.0])),
        "modified_asc" => entries[a.0].modified_epoch_ms.cmp(&entries[b.0].modified_epoch_ms).then_with(|| lower[a.0].cmp(&lower[b.0])),
        "size_desc" => entries[b.0].size_bytes.cmp(&entries[a.0].size_bytes).then_with(|| lower[a.0].cmp(&lower[b.0])),
        "size_asc" => entries[a.0].size_bytes.cmp(&entries[b.0].size_bytes).then_with(|| lower[a.0].cmp(&lower[b.0])),
        "name_asc" => lower[a.0].cmp(&lower[b.0]).then_with(|| a.0.cmp(&b.0)),
        "name_desc" => lower[b.0].cmp(&lower[a.0]).then_with(|| a.0.cmp(&b.0)),
        _ => b.1.cmp(&a.1).then_with(|| lower[a.0].cmp(&lower[b.0])).then_with(|| a.0.cmp(&b.0)),
    };
    if scored.len() > limit {
        scored.select_nth_unstable_by(limit, cmp);
        scored.truncate(limit);
    }
    scored.sort_unstable_by(cmp);

    let mut matcher = Matcher::new(Config::DEFAULT);
    let mut char_buf = Vec::new();
    let mut idx_buf = Vec::new();
    let hits = scored
        .into_iter()
        .map(|(i, score)| {
            let mut entry = entries[i].clone();
            let highlight_spans = highlight_name(&entry.name, &lower[i], query, &f, &mut matcher, &mut char_buf, &mut idx_buf);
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

    Ok((f.q, total_matches, total_size_bytes, hits))
}

fn is_excluded_path(excluded: &[String], abs_path: &Path, virtual_path: Option<&str>) -> bool {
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
        } else if let Some(vp) = virtual_path {
            let ex_clean = ex.trim_start_matches('/');
            vp == ex_clean || vp.starts_with(&format!("{ex_clean}/"))
        } else {
            false
        }
    })
}

fn scan_roots_compact(
    roots: &[SharedRoot],
    max_entries: usize,
    skip_root_scan: bool,
    excluded_paths: &[String],
) -> (Index, bool) {
    let mut deduped = deduplicate_roots(roots);
    deduped.sort_by_key(|r| r.path == "/" || r.id == "root");
    let virtual_mounts: HashSet<PathBuf> = load_virtual_mount_points().into_iter().collect();
    let has_virtual_excludes = excluded_paths.iter().any(|raw| {
        let ex = raw.trim();
        !ex.is_empty() && !ex.starts_with('/')
    });

    let mut builder = IndexBuilder::new();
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
        if is_excluded_path(excluded_paths, &root_canon, Some(&root.id)) {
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
        let root_dir_id = builder.ensure_root_dir(&root.id);
        let scanning_system_root = root_canon == Path::new("/");
        let mut stack: Vec<(PathBuf, u32, bool)> = vec![(root_canon.clone(), root_dir_id, false)];

        while let Some((dir, parent_dir_id, ancestor_hidden)) = stack.pop() {
            let Ok(read_dir) = fs::read_dir(&dir) else {
                continue;
            };
            for child in read_dir.flatten() {
                if builder.entries.len() >= max_entries {
                    truncated = true;
                    break 'roots;
                }
                // Use d_type first (zero syscalls on Linux/Android) to skip symlinks & special files.
                let Ok(ft) = child.file_type() else {
                    continue;
                };
                if ft.is_symlink() {
                    continue;
                }
                let is_dir = ft.is_dir();
                if !is_dir && !ft.is_file() {
                    continue;
                }
                let name_os = child.file_name();
                let name = name_os.to_string_lossy();
                if is_dir && is_junk_dir_name(&name) {
                    continue;
                }
                let path = child.path();
                if is_virtual_kernel_path(&path) || virtual_mounts.contains(&path) {
                    continue;
                }
                if scanning_system_root && is_android_duplicate_mount(&path) {
                    continue;
                }
                let Ok(meta) = child.metadata() else {
                    continue;
                };
                let mut descend = false;
                if is_dir {
                    // Since root_canon is canonical and symlinks are skipped, `path` is already
                    // canonical; deduplicating by (dev, ino) prevents bind-mount cycles with 0 extra syscalls.
                    #[cfg(unix)]
                    {
                        use std::os::unix::fs::MetadataExt;
                        if !visited_dev_ino.insert((meta.dev(), meta.ino())) {
                            continue;
                        }
                    }
                    #[cfg(not(unix))]
                    {
                        if !visited_dirs.insert(path.clone()) {
                            continue;
                        }
                    }
                    descend = true;
                }
                if !excluded_paths.is_empty() {
                    let vp_opt = if has_virtual_excludes {
                        let mut parts = vec![name.as_ref()];
                        let mut cur = parent_dir_id;
                        while cur != NO_ID {
                            let d = builder.dirs[cur as usize];
                            if d.entry_id != NO_ID {
                                parts.push(entry_name_ref(builder.entries[d.entry_id as usize], &builder.names));
                            } else {
                                let s = d.root_name_off as usize;
                                parts.push(&builder.names[s..s + d.root_name_len as usize]);
                            }
                            cur = d.parent_dir;
                        }
                        parts.reverse();
                        Some(parts.join("/"))
                    } else {
                        None
                    };
                    if is_excluded_path(excluded_paths, &path, vp_opt.as_deref()) {
                        continue;
                    }
                }
                let hidden = ancestor_hidden || name.starts_with('.');
                let cat = if is_dir {
                    MediaCategory::Other
                } else if name.len() >= 3 && name.as_bytes()[name.len() - 3..].eq_ignore_ascii_case(b".ts") {
                    classify_file_path(&path, &name, "application/octet-stream").0
                } else {
                    MediaCategory::from_name_and_mime(&name, "")
                };
                let modified_epoch_ms = meta
                    .modified()
                    .ok()
                    .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                    .map(|d| d.as_millis() as i64)
                    .unwrap_or(0);
                let (_eid, child_dir_id) = builder.push_entry(
                    parent_dir_id,
                    &name,
                    is_dir,
                    hidden,
                    if is_dir { 0 } else { meta.len() },
                    modified_epoch_ms,
                    cat,
                );
                if descend && child_dir_id != NO_ID {
                    stack.push((path, child_dir_id, hidden));
                }
            }
        }
    }
    (builder.finish(), truncated)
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
    if hay.is_empty() {
        return None;
    }

    // Fast ASCII path: zero Vec<char> copy, 64-bit char-presence pre-filter, byte-level DP.
    if hay.is_ascii() && q.iter().all(|c| c.is_ascii()) {
        let hb = hay.as_bytes();
        let n = hb.len();
        let mut hay_mask = 0u64;
        for &b in hb {
            hay_mask |= 1u64 << (b & 63);
        }
        let mut missing = 0usize;
        for &qc in q {
            if (hay_mask & (1u64 << ((qc as u8) & 63))) == 0 {
                missing += 1;
                if missing > max_dist {
                    return None;
                }
            }
        }
        if m <= n && missing == 0 {
            let first = q[0] as u8;
            let mut s = 0usize;
            while s + m <= n {
                if hb[s] == first && hb[s..s + m].iter().zip(q.iter()).all(|(&b, &qc)| b == qc as u8) {
                    return Some((0, s, s + m));
                }
                s += 1;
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
            let qi = q[i - 1] as u8;
            let mut row_min = curr[0];
            for j in 1..=n {
                let cost = usize::from(qi != hb[j - 1]);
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
        return if best_dist <= max_dist && best_span.1 > best_span.0 {
            Some((best_dist, best_span.0, best_span.1))
        } else {
            None
        };
    }

    hay_chars.clear();
    hay_chars.extend(hay.chars());
    let n = hay_chars.len();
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

/// Zero-allocation initialism check for the hot search loop.
fn matches_initialism(name: &str, q: &[char], case_sensitive: bool) -> bool {
    if q.is_empty() {
        return false;
    }
    let mut qi = 0usize;
    let mut prev_ch: Option<char> = None;
    for ch in name.chars() {
        let is_start = match prev_ch {
            None => true,
            Some(p) => matches!(p, '_' | '-' | '.' | ' ' | '/') || (ch.is_uppercase() && p.is_lowercase()),
        };
        prev_ch = Some(ch);
        if is_start && ch.is_alphanumeric() {
            let norm = if case_sensitive { ch } else { ch.to_lowercase().next().unwrap_or(ch) };
            if norm == q[qi] {
                qi += 1;
                if qi == q.len() {
                    return true;
                }
            }
        }
    }
    false
}

fn match_initialism(name: &str, q: &[char], case_sensitive: bool) -> Option<Vec<u32>> {
    if q.is_empty() {
        return None;
    }
    let mut matched = Vec::with_capacity(q.len());
    let mut prev_ch: Option<char> = None;
    for (idx, ch) in name.chars().enumerate() {
        let is_start = match prev_ch {
            None => true,
            Some(p) => matches!(p, '_' | '-' | '.' | ' ' | '/') || (ch.is_uppercase() && p.is_lowercase()),
        };
        prev_ch = Some(ch);
        if is_start && ch.is_alphanumeric() {
            let norm = if case_sensitive { ch } else { ch.to_lowercase().next().unwrap_or(ch) };
            if norm == q[matched.len()] {
                matched.push(idx as u32);
                if matched.len() == q.len() {
                    return Some(matched);
                }
            }
        }
    }
    None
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

    fn search_index(index: &Index, query: &SearchQuery) -> Result<(String, usize, Vec<SearchHit>)> {
        let (q, total, _bytes, hits) = search_compact_index(index, query)?;
        Ok((q, total, hits))
    }

    #[test]
    fn compact_entry_is_40_bytes_and_binary_snapshot_roundtrips() {
        assert_eq!(std::mem::size_of::<CompactEntry>(), 40);
        let dir = tempfile::tempdir().unwrap();
        let snap = dir.path().join("index.snapshot.zst");
        let idx = Index::new(vec![
            entry("main/Photos", "Photos", FileKind::Directory, false, 10),
            entry("main/Photos/Café.JPG", "Café.JPG", FileKind::File, false, 20),
            entry("main/Photos/plain.txt", "plain.txt", FileKind::File, false, 30),
        ]);
        idx.save_binary_snapshot(&snap, 7, false).unwrap();
        let (loaded, ver, truncated) = Index::load_binary_snapshot(&snap, 1000).unwrap();
        assert_eq!(ver, 7);
        assert!(!truncated);
        assert_eq!(loaded.entries.len(), 3);
        let (listed, etag) = loaded.list("main/Photos", false).unwrap();
        assert_eq!(listed.len(), 2);
        assert_eq!(loaded.etag("main/Photos", false).unwrap(), etag);
        let (_, orig_etag) = idx.list("main/Photos", false).unwrap();
        assert_eq!(etag, orig_etag);

        // Verify case-insensitive Unicode search survives roundtrip.
        let q = SearchQuery {
            q: "café".into(), mode: SearchMode::Literal, case_sensitive: false,
            scope: SearchScope::Folder, path_prefix: Some("main/Photos".into()),
            category: None, kind: None, modified_before_ms: None, modified_after_ms: None,
            modified_preset: None, extensions: Vec::new(), max_depth: None, sort: None,
            exclude: None, exclude_extensions: Vec::new(), exclude_rules: Vec::new(),
            no_extension: false, include_hidden: false, limit: 10,
        };
        let hits = search_index(&loaded, &q).unwrap().2;
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].entry.path, "main/Photos/Café.JPG");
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
        let mut q1 = base.clone(); q1.q = "vacaton".into();
        let h1 = search_index(&index, &q1).unwrap().2;
        assert_eq!(h1[0].entry.name, "vacation_photo.jpg");

        let mut q2 = base.clone(); q2.q = "mvm".into();
        let h2 = search_index(&index, &q2).unwrap().2;
        assert_eq!(h2[0].entry.name, "MeshViewModel.kt");

        let mut q3 = base.clone(); q3.no_extension = true;
        let h3 = search_index(&index, &q3).unwrap().2;
        let names: Vec<&str> = h3.iter().map(|h| h.entry.name.as_str()).collect();
        assert!(names.contains(&"Makefile") && names.contains(&".gitignore") && names.len() == 2, "{names:?}");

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

        assert_eq!(index.child_counts("main/photos"), Some((2, 2)));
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
            q: String::new(), mode: SearchMode::Literal, case_sensitive: false,
            scope: SearchScope::All, path_prefix: None, category: None, kind: None,
            modified_before_ms: None, modified_after_ms: None, modified_preset: None,
            extensions: Vec::new(), max_depth: None, sort: None,
            exclude: None, exclude_extensions: Vec::new(), exclude_rules: Vec::new(),
            no_extension: false, include_hidden: false, limit: 100,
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
        let visible_before = index.etag("main/photos", false).unwrap();
        let with_hidden = index.etag("main/photos", true).unwrap();
        assert_ne!(visible_before, with_hidden);
        assert!(index.etag("main/missing", false).is_none());
    }

    #[test]
    fn folder_counts_come_from_the_index_and_match_in_browse_and_search() {
        let index = Index::new(vec![
            entry("main/photos", "photos", FileKind::Directory, false, 1),
            entry("main/photos/a.jpg", "a.jpg", FileKind::File, false, 1),
            entry("main/photos/.thumb", ".thumb", FileKind::File, true, 1),
            entry("main/photos/empty", "empty", FileKind::Directory, false, 1),
        ]);
        let search = |text: &str, hidden: bool| {
            let query = SearchQuery {
                q: text.into(), mode: SearchMode::Literal, case_sensitive: false,
                scope: SearchScope::All, path_prefix: None, category: None, kind: None,
                modified_before_ms: None, modified_after_ms: None, modified_preset: None,
                extensions: Vec::new(), max_depth: None, sort: None,
                exclude: None, exclude_extensions: Vec::new(), exclude_rules: Vec::new(),
                no_extension: false, include_hidden: hidden, limit: 100,
            };
            search_index(&index, &query).unwrap().2
        };
        let (listed, _) = index.list("main", false).unwrap();
        assert_eq!(listed[0].child_count, Some(2));
        assert_eq!(listed[0].visible_child_count, Some(2));
        assert_eq!(listed[0].total_child_count, Some(3));
        let (listed_hidden, _) = index.list("main", true).unwrap();
        assert_eq!(listed_hidden[0].child_count, Some(3));
        let hits = search("photos", false);
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].entry.child_count, Some(2));
        assert_eq!(hits[0].entry.visible_child_count, Some(2));
        assert_eq!(hits[0].entry.total_child_count, Some(3));
        assert_eq!(search("photos", true)[0].entry.child_count, Some(3));
        assert_eq!(search("empty", false)[0].entry.child_count, Some(0));
        assert_eq!(index.entries.len(), 4);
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

        let (idx, truncated) = scan_roots_compact(&roots, MAX_INDEX_ENTRIES, false, &[]);
        assert!(!truncated);
        assert_eq!(idx.entries.len(), 6);
        let paths: Vec<String> = idx.alive_entries().into_iter().map(|e| e.path).collect();
        assert!(paths.iter().all(|p| !p.contains("node_modules")
            && !p.contains(".git")
            && !p.contains(".thumbnails")
            && !p.contains("loop")));

        let (capped, truncated) = scan_roots_compact(&roots, 3, false, &[]);
        assert!(truncated);
        assert_eq!(capped.entries.len(), 3);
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
            q: "f".into(), mode: SearchMode::Literal, case_sensitive: false,
            scope: SearchScope::All, path_prefix: None, category: None, kind: None,
            modified_before_ms: None, modified_after_ms: None, modified_preset: None,
            extensions: Vec::new(), max_depth: None, sort: None,
            exclude: None, exclude_extensions: Vec::new(), exclude_rules: Vec::new(),
            no_extension: false, include_hidden: false, limit: 10,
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
                q: String::new(), mode: SearchMode::Regex, case_sensitive: false,
                scope: SearchScope::All, path_prefix: None, category: None, kind: None,
                modified_before_ms: None, modified_after_ms: None, modified_preset: None,
                extensions: Vec::new(), max_depth: None, sort: None,
                exclude: None, exclude_extensions: Vec::new(), exclude_rules: Vec::new(),
                no_extension: false, include_hidden: false, limit: 100,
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
            q: String::new(), mode: SearchMode::Regex, case_sensitive: false,
            scope: SearchScope::All, path_prefix: None, category: None, kind: None,
            modified_before_ms: None, modified_after_ms: None, modified_preset: None,
            extensions: Vec::new(), max_depth: None, sort: None,
            exclude: None, exclude_extensions: Vec::new(), exclude_rules: Vec::new(),
            no_extension: false, include_hidden: false, limit: 100,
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

    #[tokio::test]
    async fn remove_prefix_updates_counts_sizes_and_etags() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().join("root");
        let state = dir.path().join("state");
        fs::create_dir_all(root.join("keep")).unwrap();
        fs::create_dir_all(root.join("drop/nested")).unwrap();
        fs::create_dir_all(&state).unwrap();
        fs::write(root.join("keep/a.txt"), vec![1u8; 100]).unwrap();
        fs::write(root.join("drop/nested/b.bin"), vec![2u8; 500]).unwrap();

        let indexer = FileIndexer::new(
            vec![SharedRoot {
                id: "main".into(),
                label: "Main".into(),
                path: root.to_string_lossy().to_string(),
                read_only: false,
            }],
            &state,
        );
        indexer.rebuild().await.unwrap();
        assert_eq!(indexer.count().await, 5);
        assert_eq!(indexer.dir_sizes_for(&["main".into()]).await["main"], 600);

        indexer.remove_prefix("main/drop").await;
        assert_eq!(indexer.count().await, 2);
        assert_eq!(indexer.child_counts_for("main").await, Some((1, 1)));
        assert_eq!(indexer.dir_sizes_for(&["main".into()]).await["main"], 100);
        let (listed, etag) = indexer.list_directory("main", false).await.unwrap();
        assert_eq!(listed.len(), 1);
        assert_eq!(directory_etag(&listed), etag);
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
        Index::from_entries(entries)
    }

    fn q(mode: SearchMode, text: &str) -> SearchQuery {
        SearchQuery {
            q: text.into(), mode, case_sensitive: false, scope: SearchScope::All,
            path_prefix: None, category: None, kind: None,
            modified_before_ms: None, modified_after_ms: None, modified_preset: None,
            extensions: Vec::new(), max_depth: None, sort: None,
            exclude: None, exclude_extensions: Vec::new(), exclude_rules: Vec::new(),
            no_extension: false, include_hidden: false, limit: 100,
        }
    }

    #[test]
    #[ignore]
    fn bench_browse_304_vs_full_listing() {
        let idx = synthetic(1_000_000);
        let dir = "main/dir7";
        let n = idx.child_counts(dir).unwrap().1;
        let runs = 200;
        let t = Instant::now();
        for _ in 0..runs { std::hint::black_box(idx.list(dir, false)); }
        let full = t.elapsed().as_secs_f64() * 1000.0 / runs as f64;
        let t = Instant::now();
        for _ in 0..runs { std::hint::black_box(idx.etag(dir, false)); }
        let fast = t.elapsed().as_secs_f64() * 1000.0 / runs as f64;
        println!("{n} entries in folder: full list+etag {full:.3} ms, precomputed etag (304 path) {fast:.5} ms");
    }

    #[test]
    #[ignore]
    fn bench_search_1m_entries() {
        let t = Instant::now();
        let idx = synthetic(1_000_000);
        let data_bytes = idx.entries.len() * std::mem::size_of::<CompactEntry>()
            + idx.names.len()
            + idx.lowers.len()
            + idx.child_ids.len() * std::mem::size_of::<u32>()
            + idx.dirs.len() * std::mem::size_of::<DirMeta>();
        println!(
            "build 1,000,000-entry compact index: {:?} (data: {:.1} MB, threads: {})",
            t.elapsed(),
            data_bytes as f64 / (1024.0 * 1024.0),
            rayon::current_num_threads()
        );
        for (label, query) in [
            ("fuzzy   'vcatn rpt'", q(SearchMode::Fuzzy, "vcatn rpt")),
            ("fuzzy   'inv 0042'", q(SearchMode::Fuzzy, "inv 0042")),
            ("literal 'screenshot'", q(SearchMode::Literal, "screenshot")),
            ("regex   '^final_.*\\.pdf$'", q(SearchMode::Regex, r"^final_.*\.pdf$")),
            ("empty query (list all)", q(SearchMode::Fuzzy, "")),
        ] {
            search_compact_index(&idx, &query).unwrap();
            let runs = 5;
            let t = Instant::now();
            let mut total = 0;
            for _ in 0..runs {
                total = search_compact_index(&idx, &query).unwrap().1;
            }
            println!("{label:<28} {:>7.1} ms/query   ({total} matches)", t.elapsed().as_secs_f64() * 1000.0 / runs as f64);
        }
    }
}
