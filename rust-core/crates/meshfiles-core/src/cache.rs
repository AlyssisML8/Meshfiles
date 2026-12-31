use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use tokio::sync::RwLock;

use crate::error::Result;
use crate::types::CacheStats;

#[derive(Debug, Clone, Serialize, Deserialize)]
struct CacheRecord {
    key: String,
    file_name: String,
    size_bytes: u64,
    last_access_ms: u64,
    pinned: bool,
}

#[derive(Debug, Default, Serialize, Deserialize)]
struct CacheManifest {
    records: HashMap<String, CacheRecord>,
}

/// Two-tier disk cache:
/// - Tier 1: Temporary LRU cache bounded by `limit_bytes`.
/// - Tier 2: Pinned offline items protected from LRU eviction.
///
/// Cache hits (`get_path`) take only a read lock on `manifest`, buffer LRU timestamps
/// in memory, and never rewrite `manifest.json` on disk.
#[derive(Clone)]
pub struct TwoTierCache {
    temp_dir: PathBuf,
    pinned_dir: PathBuf,
    manifest_path: PathBuf,
    limit_bytes: Arc<AtomicU64>,
    temp_total: Arc<AtomicU64>,
    manifest: Arc<RwLock<CacheManifest>>,
    access_times: Arc<std::sync::Mutex<HashMap<String, u64>>>,
    manifest_dirty: Arc<AtomicBool>,
}

impl TwoTierCache {
    pub fn new(base_dir: impl AsRef<Path>, limit_bytes: u64) -> Result<Self> {
        let base = base_dir.as_ref();
        let temp_dir = base.join("temp");
        let pinned_dir = base.join("pinned");
        fs::create_dir_all(&temp_dir)?;
        fs::create_dir_all(&pinned_dir)?;
        let manifest_path = base.join("manifest.json");

        let manifest: CacheManifest = if manifest_path.exists() {
            let raw = fs::read_to_string(&manifest_path).unwrap_or_default();
            serde_json::from_str(&raw).unwrap_or_default()
        } else {
            CacheManifest::default()
        };
        let initial_temp_total: u64 = manifest
            .records
            .values()
            .filter(|r| !r.pinned)
            .map(|r| r.size_bytes)
            .sum();

        Ok(Self {
            temp_dir,
            pinned_dir,
            manifest_path,
            limit_bytes: Arc::new(AtomicU64::new(limit_bytes)),
            temp_total: Arc::new(AtomicU64::new(initial_temp_total)),
            manifest: Arc::new(RwLock::new(manifest)),
            access_times: Arc::new(std::sync::Mutex::new(HashMap::new())),
            manifest_dirty: Arc::new(AtomicBool::new(false)),
        })
    }

    pub async fn set_limit_bytes(&self, limit_bytes: u64) -> Result<()> {
        self.limit_bytes.store(limit_bytes, Ordering::Relaxed);
        self.evict_temp_if_needed().await?;
        Ok(())
    }

    pub fn key_for(node_id: &str, remote_path: &str) -> String {
        format!("{node_id}::{remote_path}")
    }

    fn hashed_filename(key: &str) -> String {
        let mut hasher = Sha256::new();
        hasher.update(key.as_bytes());
        hex::encode(hasher.finalize())
    }

    pub async fn get_path(&self, key: &str) -> Option<(PathBuf, bool)> {
        let (path, pinned) = {
            let guard = self.manifest.read().await;
            let rec = guard.records.get(key)?;
            let dir = if rec.pinned { &self.pinned_dir } else { &self.temp_dir };
            (dir.join(&rec.file_name), rec.pinned)
        };
        if !path.exists() {
            let mut guard = self.manifest.write().await;
            if let Some(removed) = guard.records.remove(key) {
                if !removed.pinned {
                    self.sub_temp(removed.size_bytes);
                }
                self.manifest_dirty.store(true, Ordering::Release);
            }
            return None;
        }
        if let Ok(mut at) = self.access_times.lock() {
            at.insert(key.to_owned(), now_ms());
        }
        self.manifest_dirty.store(true, Ordering::Release);
        Some((path, pinned))
    }

    pub async fn put(&self, key: &str, bytes: &[u8], pinned: bool) -> Result<PathBuf> {
        let file_name = Self::hashed_filename(key);
        let dest_dir = if pinned { &self.pinned_dir } else { &self.temp_dir };
        let dest = dest_dir.join(&file_name);
        let tmp = dest_dir.join(format!("{file_name}.tmp"));
        fs::write(&tmp, bytes)?;
        fs::rename(&tmp, &dest)?;

        let other_path = if pinned {
            self.temp_dir.join(&file_name)
        } else {
            self.pinned_dir.join(&file_name)
        };
        let _ = fs::remove_file(other_path);

        let new_size = bytes.len() as u64;
        {
            let mut guard = self.manifest.write().await;
            if let Some(prev) = guard.records.insert(
                key.to_string(),
                CacheRecord {
                    key: key.to_string(),
                    file_name,
                    size_bytes: new_size,
                    last_access_ms: now_ms(),
                    pinned,
                },
            ) {
                if !prev.pinned {
                    self.sub_temp(prev.size_bytes);
                }
            }
            if !pinned {
                self.temp_total.fetch_add(new_size, Ordering::Relaxed);
            }
        }
        if let Ok(mut at) = self.access_times.lock() {
            at.remove(key);
        }

        if !pinned {
            self.evict_temp_if_needed().await?;
        }
        self.manifest_dirty.store(true, Ordering::Release);
        self.save_manifest().await?;
        Ok(dest)
    }

    pub async fn set_pinned(&self, key: &str, pinned: bool) -> Result<bool> {
        let mut guard = self.manifest.write().await;
        let Some(rec) = guard.records.get_mut(key) else {
            return Ok(false);
        };
        if rec.pinned == pinned {
            return Ok(true);
        }
        let src = if rec.pinned {
            self.pinned_dir.join(&rec.file_name)
        } else {
            self.temp_dir.join(&rec.file_name)
        };
        let dst = if pinned {
            self.pinned_dir.join(&rec.file_name)
        } else {
            self.temp_dir.join(&rec.file_name)
        };
        if src.exists() {
            fs::rename(&src, &dst)?;
        }
        let size = rec.size_bytes;
        rec.pinned = pinned;
        rec.last_access_ms = now_ms();
        if pinned {
            self.sub_temp(size);
        } else {
            self.temp_total.fetch_add(size, Ordering::Relaxed);
        }
        drop(guard);
        if !pinned {
            self.evict_temp_if_needed().await?;
        }
        self.manifest_dirty.store(true, Ordering::Release);
        self.save_manifest().await?;
        Ok(true)
    }

    pub async fn clear_temp(&self) -> Result<()> {
        let mut guard = self.manifest.write().await;
        let to_remove: Vec<String> = guard
            .records
            .iter()
            .filter(|(_, r)| !r.pinned)
            .map(|(k, _)| k.clone())
            .collect();
        for key in to_remove {
            if let Some(rec) = guard.records.remove(&key) {
                let _ = fs::remove_file(self.temp_dir.join(&rec.file_name));
            }
        }
        self.temp_total.store(0, Ordering::Relaxed);
        drop(guard);
        if let Ok(mut at) = self.access_times.lock() {
            at.clear();
        }
        self.manifest_dirty.store(true, Ordering::Release);
        self.save_manifest().await
    }

    pub async fn clear_all(&self) -> Result<()> {
        let mut guard = self.manifest.write().await;
        for (_, rec) in guard.records.drain() {
            let _ = fs::remove_file(self.temp_dir.join(&rec.file_name));
            let _ = fs::remove_file(self.pinned_dir.join(&rec.file_name));
        }
        self.temp_total.store(0, Ordering::Relaxed);
        drop(guard);
        if let Ok(mut at) = self.access_times.lock() {
            at.clear();
        }
        self.manifest_dirty.store(true, Ordering::Release);
        self.save_manifest().await
    }

    /// Flushes buffered LRU timestamps to disk if dirty.
    pub async fn flush_manifest(&self) -> Result<()> {
        if !self.manifest_dirty.load(Ordering::Acquire) {
            return Ok(());
        }
        self.save_manifest().await
    }

    pub async fn stats(&self) -> CacheStats {
        let limit_bytes = self.limit_bytes.load(Ordering::Relaxed);
        let guard = self.manifest.read().await;
        let mut temp_bytes = 0u64;
        let mut pinned_bytes = 0u64;
        let mut temp_count = 0usize;
        let mut pinned_count = 0usize;
        for rec in guard.records.values() {
            if rec.pinned {
                pinned_bytes += rec.size_bytes;
                pinned_count += 1;
            } else {
                temp_bytes += rec.size_bytes;
                temp_count += 1;
            }
        }
        CacheStats {
            temp_bytes,
            pinned_bytes,
            limit_bytes,
            temp_count,
            pinned_count,
        }
    }

    fn sub_temp(&self, bytes: u64) {
        let _ = self.temp_total.fetch_update(Ordering::Relaxed, Ordering::Relaxed, |cur| {
            Some(cur.saturating_sub(bytes))
        });
    }

    fn merge_access_times(&self, manifest: &mut CacheManifest) {
        let pending: Vec<(String, u64)> = self
            .access_times
            .lock()
            .map(|mut at| at.drain().collect())
            .unwrap_or_default();
        for (key, ts) in pending {
            if let Some(rec) = manifest.records.get_mut(&key) {
                if ts > rec.last_access_ms {
                    rec.last_access_ms = ts;
                }
            }
        }
    }

    async fn evict_temp_if_needed(&self) -> Result<()> {
        let limit = self.limit_bytes.load(Ordering::Relaxed);
        if self.temp_total.load(Ordering::Relaxed) <= limit {
            return Ok(());
        }

        let mut guard = self.manifest.write().await;
        self.merge_access_times(&mut guard);

        let mut temp_total: u64 = guard
            .records
            .values()
            .filter(|r| !r.pinned)
            .map(|r| r.size_bytes)
            .sum();
        if temp_total <= limit {
            self.temp_total.store(temp_total, Ordering::Relaxed);
            return Ok(());
        }

        let mut candidates: Vec<(String, u64, u64, String)> = guard
            .records
            .values()
            .filter(|r| !r.pinned)
            .map(|r| (r.key.clone(), r.last_access_ms, r.size_bytes, r.file_name.clone()))
            .collect();
        candidates.sort_by_key(|c| c.1);

        for (key, _, size, fname) in candidates {
            if temp_total <= limit {
                break;
            }
            guard.records.remove(&key);
            let _ = fs::remove_file(self.temp_dir.join(fname));
            temp_total = temp_total.saturating_sub(size);
        }
        self.temp_total.store(temp_total, Ordering::Relaxed);
        self.manifest_dirty.store(true, Ordering::Release);
        Ok(())
    }

    async fn save_manifest(&self) -> Result<()> {
        let mut guard = self.manifest.write().await;
        self.merge_access_times(&mut guard);
        let json = serde_json::to_vec(&*guard)?;
        self.manifest_dirty.store(false, Ordering::Release);
        drop(guard);
        let tmp = self.manifest_path.with_extension("tmp");
        fs::write(&tmp, json)?;
        fs::rename(&tmp, &self.manifest_path)?;
        Ok(())
    }
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}
