use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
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
#[derive(Clone)]
pub struct TwoTierCache {
    temp_dir: PathBuf,
    pinned_dir: PathBuf,
    manifest_path: PathBuf,
    limit_bytes: Arc<RwLock<u64>>,
    manifest: Arc<RwLock<CacheManifest>>,
}

impl TwoTierCache {
    pub fn new(base_dir: impl AsRef<Path>, limit_bytes: u64) -> Result<Self> {
        let base = base_dir.as_ref();
        let temp_dir = base.join("temp");
        let pinned_dir = base.join("pinned");
        fs::create_dir_all(&temp_dir)?;
        fs::create_dir_all(&pinned_dir)?;
        let manifest_path = base.join("manifest.json");

        let manifest = if manifest_path.exists() {
            let raw = fs::read_to_string(&manifest_path).unwrap_or_default();
            serde_json::from_str(&raw).unwrap_or_default()
        } else {
            CacheManifest::default()
        };

        Ok(Self {
            temp_dir,
            pinned_dir,
            manifest_path,
            limit_bytes: Arc::new(RwLock::new(limit_bytes)),
            manifest: Arc::new(RwLock::new(manifest)),
        })
    }

    pub async fn set_limit_bytes(&self, limit_bytes: u64) -> Result<()> {
        *self.limit_bytes.write().await = limit_bytes;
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
        let mut guard = self.manifest.write().await;
        let rec = guard.records.get_mut(key)?;
        let dir = if rec.pinned { &self.pinned_dir } else { &self.temp_dir };
        let path = dir.join(&rec.file_name);
        if !path.exists() {
            guard.records.remove(key);
            return None;
        }
        rec.last_access_ms = now_ms();
        let pinned = rec.pinned;
        Some((path, pinned))
    }

    pub async fn put(&self, key: &str, bytes: &[u8], pinned: bool) -> Result<PathBuf> {
        let file_name = Self::hashed_filename(key);
        let dest_dir = if pinned { &self.pinned_dir } else { &self.temp_dir };
        let dest = dest_dir.join(&file_name);
        let tmp = dest_dir.join(format!("{file_name}.tmp"));
        fs::write(&tmp, bytes)?;
        fs::rename(&tmp, &dest)?;

        // If previously stored in the opposite tier, remove the old copy.
        let other_path = if pinned {
            self.temp_dir.join(&file_name)
        } else {
            self.pinned_dir.join(&file_name)
        };
        let _ = fs::remove_file(other_path);

        {
            let mut guard = self.manifest.write().await;
            guard.records.insert(
                key.to_string(),
                CacheRecord {
                    key: key.to_string(),
                    file_name,
                    size_bytes: bytes.len() as u64,
                    last_access_ms: now_ms(),
                    pinned,
                },
            );
        }

        if !pinned {
            self.evict_temp_if_needed().await?;
        }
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
        rec.pinned = pinned;
        rec.last_access_ms = now_ms();
        drop(guard);
        if !pinned {
            self.evict_temp_if_needed().await?;
        }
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
        drop(guard);
        self.save_manifest().await
    }

    pub async fn clear_all(&self) -> Result<()> {
        let mut guard = self.manifest.write().await;
        for (_, rec) in guard.records.drain() {
            let _ = fs::remove_file(self.temp_dir.join(&rec.file_name));
            let _ = fs::remove_file(self.pinned_dir.join(&rec.file_name));
        }
        drop(guard);
        self.save_manifest().await
    }

    pub async fn stats(&self) -> CacheStats {
        let limit_bytes = *self.limit_bytes.read().await;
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

    async fn evict_temp_if_needed(&self) -> Result<()> {
        let limit = *self.limit_bytes.read().await;
        let mut guard = self.manifest.write().await;

        let mut temp_total: u64 = guard
            .records
            .values()
            .filter(|r| !r.pinned)
            .map(|r| r.size_bytes)
            .sum();

        if temp_total <= limit {
            return Ok(());
        }

        let mut candidates: Vec<(String, u64, u64, String)> = guard
            .records
            .values()
            .filter(|r| !r.pinned)
            .map(|r| (r.key.clone(), r.last_access_ms, r.size_bytes, r.file_name.clone()))
            .collect();
        // Oldest access first (strict LRU eviction). Pinned records are never candidates.
        candidates.sort_by_key(|c| c.1);

        for (key, _, size, fname) in candidates {
            if temp_total <= limit {
                break;
            }
            guard.records.remove(&key);
            let _ = fs::remove_file(self.temp_dir.join(fname));
            temp_total = temp_total.saturating_sub(size);
        }
        Ok(())
    }

    async fn save_manifest(&self) -> Result<()> {
        let json = {
            let guard = self.manifest.read().await;
            serde_json::to_vec(&*guard)?
        };
        let manifest_path = self.manifest_path.clone();
        tokio::task::spawn_blocking(move || -> Result<()> {
            let tmp = manifest_path.with_extension("tmp");
            fs::write(&tmp, json)?;
            fs::rename(&tmp, &manifest_path)?;
            Ok(())
        })
        .await
        .map_err(|e| crate::error::MeshError::Server(e.to_string()))??;
        Ok(())
    }
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}
