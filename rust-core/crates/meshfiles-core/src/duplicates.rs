use std::collections::HashMap;
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::time::Instant;

use rayon::prelude::*;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use crate::error::{MeshError, Result};
use crate::fs_ops::stat_entry;
use crate::indexer::FileIndexer;
use crate::security::{is_virtual_kernel_path, resolve_confined_path};
use crate::types::{FileEntry, SharedRoot};

const PARTIAL_WINDOW: usize = 4 * 1024;
const FULL_BUF_SIZE: usize = 64 * 1024;

#[derive(Debug, Clone, Deserialize)]
pub struct DuplicatesRequest {
    #[serde(default)]
    pub path_prefix: Option<String>,
    /// Minimum file size in bytes (defaults to 1 so empty 0-byte marker files are ignored).
    #[serde(default = "default_min_size")]
    pub min_size_bytes: u64,
    #[serde(default)]
    pub include_hidden: bool,
    #[serde(default = "default_max_groups")]
    pub max_groups: usize,
}

fn default_min_size() -> u64 {
    1
}

fn default_max_groups() -> usize {
    200
}

#[derive(Debug, Clone, Serialize)]
pub struct DuplicateGroup {
    pub hash: String,
    pub size_bytes: u64,
    pub wasted_bytes: u64,
    pub files: Vec<FileEntry>,
}

#[derive(Debug, Clone, Serialize)]
pub struct DuplicatesResponse {
    pub groups: Vec<DuplicateGroup>,
    pub total_groups: usize,
    pub total_wasted_bytes: u64,
    pub files_hashed: usize,
    pub duration_ms: u64,
}

fn partial_sha256(path: &Path, size: u64) -> std::io::Result<[u8; 32]> {
    let mut file = File::open(path)?;
    let mut hasher = Sha256::new();
    let mut buf = [0u8; PARTIAL_WINDOW];
    if size <= (PARTIAL_WINDOW * 2) as u64 {
        loop {
            let n = file.read(&mut buf)?;
            if n == 0 {
                break;
            }
            hasher.update(&buf[..n]);
        }
    } else {
        let mut head = 0usize;
        while head < PARTIAL_WINDOW {
            let n = file.read(&mut buf[head..])?;
            if n == 0 {
                break;
            }
            head += n;
        }
        hasher.update(&buf[..head]);
        file.seek(SeekFrom::End(-(PARTIAL_WINDOW as i64)))?;
        let mut tail = 0usize;
        while tail < PARTIAL_WINDOW {
            let n = file.read(&mut buf[tail..])?;
            if n == 0 {
                break;
            }
            tail += n;
        }
        hasher.update(&buf[..tail]);
    }
    Ok(hasher.finalize().into())
}

fn full_sha256(path: &Path) -> std::io::Result<[u8; 32]> {
    let mut file = File::open(path)?;
    let mut hasher = Sha256::new();
    let mut buf = vec![0u8; FULL_BUF_SIZE];
    loop {
        let n = file.read(&mut buf)?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Ok(hasher.finalize().into())
}

pub async fn find_duplicates(
    indexer: &FileIndexer,
    roots: &[SharedRoot],
    req: &DuplicatesRequest,
) -> Result<DuplicatesResponse> {
    let started = Instant::now();
    let min_size = req.min_size_bytes;
    let max_groups = if req.max_groups == 0 { default_max_groups() } else { req.max_groups.min(2000) };

    // Stage 1: in-memory size buckets (zero disk I/O).
    let size_buckets = indexer
        .duplicate_size_candidates(req.path_prefix.as_deref(), min_size, req.include_hidden)
        .await;

    let roots_owned = roots.to_vec();
    let (groups, total_groups, total_wasted_bytes, files_hashed) =
        tokio::task::spawn_blocking(move || -> (Vec<DuplicateGroup>, usize, u64, usize) {
            let mut candidates: Vec<(u64, String, PathBuf)> = Vec::new();
            for (size, vpaths) in size_buckets {
                for vp in vpaths {
                    let Ok((_, abs, norm_v)) = resolve_confined_path(&roots_owned, &vp, true) else {
                        continue;
                    };
                    if is_virtual_kernel_path(&abs) {
                        continue;
                    }
                    let Ok(meta) = std::fs::symlink_metadata(&abs) else {
                        continue;
                    };
                    if meta.file_type().is_symlink() || !meta.is_file() || meta.len() != size {
                        continue;
                    }
                    candidates.push((size, norm_v, abs));
                }
            }

            // Re-filter by size after resolving symlinks/stale entries.
            let mut by_size: HashMap<u64, Vec<(String, PathBuf)>> = HashMap::new();
            for (size, vp, abs) in candidates {
                by_size.entry(size).or_default().push((vp, abs));
            }
            let stage1: Vec<(u64, String, PathBuf)> = by_size
                .into_iter()
                .filter(|(_, list)| list.len() >= 2)
                .flat_map(|(size, list)| list.into_iter().map(move |(vp, abs)| (size, vp, abs)))
                .collect();

            // Stage 2: partial head+tail SHA-256 in parallel.
            let partial_hashed: Vec<(u64, [u8; 32], String, PathBuf)> = stage1
                .into_par_iter()
                .filter_map(|(size, vp, abs)| {
                    let h = partial_sha256(&abs, size).ok()?;
                    Some((size, h, vp, abs))
                })
                .collect();
            let mut by_partial: HashMap<(u64, [u8; 32]), Vec<(String, PathBuf)>> = HashMap::new();
            for (size, h, vp, abs) in partial_hashed {
                by_partial.entry((size, h)).or_default().push((vp, abs));
            }

            // Stage 3: full streaming SHA-256 only for partial-hash collisions.
            let stage2: Vec<(u64, String, PathBuf)> = by_partial
                .into_iter()
                .filter(|(_, list)| list.len() >= 2)
                .flat_map(|((size, _), list)| list.into_iter().map(move |(vp, abs)| (size, vp, abs)))
                .collect();
            let files_hashed = stage2.len();

            let full_hashed: Vec<(u64, [u8; 32], String, PathBuf)> = stage2
                .into_par_iter()
                .filter_map(|(size, vp, abs)| {
                    let h = full_sha256(&abs).ok()?;
                    Some((size, h, vp, abs))
                })
                .collect();

            let mut by_full: HashMap<(u64, [u8; 32]), Vec<(String, PathBuf)>> = HashMap::new();
            for (size, h, vp, abs) in full_hashed {
                by_full.entry((size, h)).or_default().push((vp, abs));
            }

            let mut groups: Vec<DuplicateGroup> = by_full
                .into_iter()
                .filter(|(_, list)| list.len() >= 2)
                .filter_map(|((size, hash), list)| {
                    let mut files: Vec<FileEntry> = list
                        .into_iter()
                        .filter_map(|(vp, abs)| stat_entry(&abs, &vp).ok())
                        .collect();
                    if files.len() < 2 {
                        return None;
                    }
                    files.sort_by(|a, b| b.modified_epoch_ms.cmp(&a.modified_epoch_ms));
                    let wasted_bytes = size.saturating_mul((files.len() - 1) as u64);
                    Some(DuplicateGroup {
                        hash: hex::encode(hash),
                        size_bytes: size,
                        wasted_bytes,
                        files,
                    })
                })
                .collect();

            groups.sort_by(|a, b| {
                b.wasted_bytes
                    .cmp(&a.wasted_bytes)
                    .then_with(|| b.size_bytes.cmp(&a.size_bytes))
            });
            let total_groups = groups.len();
            let total_wasted_bytes: u64 = groups.iter().map(|g| g.wasted_bytes).sum();
            groups.truncate(max_groups);
            (groups, total_groups, total_wasted_bytes, files_hashed)
        })
        .await
        .map_err(|e| MeshError::Server(e.to_string()))?;

    Ok(DuplicatesResponse {
        groups,
        total_groups,
        total_wasted_bytes,
        files_hashed,
        duration_ms: started.elapsed().as_millis() as u64,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;

    #[tokio::test]
    async fn detects_exact_duplicates_and_rejects_same_size_different_tail() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().join("shared");
        let state = dir.path().join("state");
        fs::create_dir_all(root.join("a")).unwrap();
        fs::create_dir_all(root.join("b")).unwrap();
        fs::create_dir_all(&state).unwrap();

        let mut dup = vec![b'X'; 12_000];
        dup[11_999] = b'1';
        let mut diff_tail = vec![b'X'; 12_000];
        diff_tail[11_999] = b'2';

        fs::write(root.join("a/copy1.bin"), &dup).unwrap();
        fs::write(root.join("b/copy2.bin"), &dup).unwrap();
        fs::write(root.join("a/diff_tail.bin"), &diff_tail).unwrap();
        fs::write(root.join("b/unique.bin"), b"short").unwrap();

        let roots = vec![SharedRoot {
            id: "main".into(),
            label: "Main".into(),
            path: root.to_string_lossy().to_string(),
            read_only: false,
        }];
        let indexer = FileIndexer::new(roots.clone(), &state);
        indexer.rebuild().await.unwrap();

        let resp = find_duplicates(
            &indexer,
            &roots,
            &DuplicatesRequest {
                path_prefix: None,
                min_size_bytes: 1,
                include_hidden: false,
                max_groups: 50,
            },
        )
        .await
        .unwrap();

        assert_eq!(resp.total_groups, 1);
        assert_eq!(resp.groups[0].files.len(), 2);
        assert_eq!(resp.total_wasted_bytes, 12_000);
        let names: Vec<&str> = resp.groups[0].files.iter().map(|f| f.name.as_str()).collect();
        assert!(names.contains(&"copy1.bin") && names.contains(&"copy2.bin"));
    }
}
