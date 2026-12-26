use std::path::{Component, Path, PathBuf};

use subtle::ConstantTimeEq;

use crate::error::{MeshError, Result};
use crate::root_su::RootSu;
use crate::types::SharedRoot;

/// Constant-time shared-token check supporting either `X-MeshFiles-Token`
/// or `Authorization: Bearer <token>`.
pub fn verify_token(expected: &str, x_token: Option<&str>, authorization: Option<&str>) -> bool {
    if expected.is_empty() {
        return false;
    }
    let provided = if let Some(val) = x_token {
        val.trim()
    } else if let Some(auth) = authorization {
        let auth = auth.trim();
        if let Some(stripped) = auth.strip_prefix("Bearer ").or_else(|| auth.strip_prefix("bearer ")) {
            stripped.trim()
        } else {
            return false;
        }
    } else {
        return false;
    };

    let a = expected.as_bytes();
    let b = provided.as_bytes();
    if a.len() != b.len() {
        return false;
    }
    a.ct_eq(b).into()
}

/// Validates and cleans a virtual relative path (e.g. `Camera/IMG_001.jpg`).
/// Rejects NUL bytes, parent directory traversals (`..`), and Windows-style backslashes.
pub fn sanitize_virtual_path(raw: &str) -> Result<String> {
    if raw.contains('\0') {
        return Err(MeshError::InvalidPath("path contains NUL byte".into()));
    }
    if raw.contains('\\') {
        return Err(MeshError::InvalidPath("backslashes are not permitted".into()));
    }
    let trimmed = raw.trim().trim_start_matches('/');
    if trimmed.is_empty() {
        return Ok(String::new());
    }
    let mut parts = Vec::new();
    for segment in trimmed.split('/') {
        if segment.is_empty() || segment == "." {
            continue;
        }
        if segment == ".." {
            return Err(MeshError::PathEscape);
        }
        parts.push(segment);
    }
    Ok(parts.join("/"))
}

/// Resolves a virtual path of form `<root_id>/<rel_path>` against configured shared roots.
/// Canonicalizes existing targets (or closest existing parent for new files) and verifies
/// strict confinement inside the root directory, blocking symlink escapes.
pub fn resolve_confined_path(
    roots: &[SharedRoot],
    virtual_path: &str,
    must_exist: bool,
) -> Result<(SharedRoot, PathBuf, String)> {
    let cleaned = sanitize_virtual_path(virtual_path)?;
    if cleaned.is_empty() {
        return Err(MeshError::InvalidPath("root id required".into()));
    }

    let (root_id, rel) = match cleaned.split_once('/') {
        Some((id, rest)) => (id, rest),
        None => (cleaned.as_str(), ""),
    };

    let root = roots
        .iter()
        .find(|r| r.id == root_id)
        .cloned()
        .ok_or_else(|| MeshError::NotFound(format!("unknown shared root: {root_id}")))?;

    let root_canon = std::fs::canonicalize(&root.path)
        .map_err(|e| MeshError::NotFound(format!("shared root unavailable: {e}")))?;

    let mut candidate = root_canon.clone();
    if !rel.is_empty() {
        let rel_path = Path::new(rel);
        for comp in rel_path.components() {
            match comp {
                Component::Normal(seg) => candidate.push(seg),
                Component::CurDir => {}
                Component::ParentDir | Component::RootDir | Component::Prefix(_) => {
                    return Err(MeshError::PathEscape);
                }
            }
        }
    }

    let verified = if candidate.exists() || must_exist {
        let canon = std::fs::canonicalize(&candidate).map_err(|e| {
            if e.kind() == std::io::ErrorKind::NotFound {
                MeshError::NotFound(cleaned.clone())
            } else {
                MeshError::Io(e)
            }
        })?;
        if !canon.starts_with(&root_canon) {
            return Err(MeshError::PathEscape);
        }
        canon
    } else {
        // Walk upward to the nearest existing ancestor to catch symlinked parent directories.
        let mut ancestor = candidate.as_path();
        let mut missing_tail = Vec::new();
        while !ancestor.exists() {
            let file_name = ancestor
                .file_name()
                .ok_or(MeshError::PathEscape)?;
            missing_tail.push(file_name.to_os_string());
            ancestor = ancestor.parent().ok_or(MeshError::PathEscape)?;
        }
        let canon_ancestor = std::fs::canonicalize(ancestor)?;
        if !canon_ancestor.starts_with(&root_canon) {
            return Err(MeshError::PathEscape);
        }
        let mut rebuilt = canon_ancestor;
        for seg in missing_tail.into_iter().rev() {
            rebuilt.push(seg);
        }
        if !rebuilt.starts_with(&root_canon) {
            return Err(MeshError::PathEscape);
        }
        rebuilt
    };

    let normalized_virtual = if rel.is_empty() {
        root.id.clone()
    } else {
        format!("{}/{rel}", root.id)
    };
    Ok((root, verified, normalized_virtual))
}

/// Virtual kernel filesystems that must never be indexed or streamed as regular files.
pub fn is_virtual_kernel_path(abs_path: &Path) -> bool {
    const PREFIXES: [&str; 6] = ["/proc", "/sys", "/dev", "/acct", "/config", "/d"];
    PREFIXES.iter().any(|p| abs_path == Path::new(p) || abs_path.starts_with(p))
}

/// Duplicate Android storage mount mirrors that cause recursive loops or double indexing under `/`.
pub fn is_android_duplicate_mount(abs_path: &Path) -> bool {
    const PREFIXES: [&str; 7] = [
        "/mnt/runtime",
        "/mnt/user",
        "/mnt/pass_through",
        "/mnt/androidwritable",
        "/mnt/installer",
        "/mnt/full",
        "/storage/self",
    ];
    PREFIXES.iter().any(|p| abs_path == Path::new(p) || abs_path.starts_with(p))
}

/// Reads `/proc/mounts` (pure std) to collect kernel pseudo-filesystem mount points.
pub fn load_virtual_mount_points() -> Vec<PathBuf> {
    let Ok(raw) = std::fs::read_to_string("/proc/mounts") else {
        return Vec::new();
    };
    const PSEUDO_FS: [&str; 19] = [
        "proc", "sysfs", "devtmpfs", "devpts", "debugfs", "tracefs", "securityfs", "selinuxfs",
        "pstore", "bpf", "cgroup", "cgroup2", "configfs", "fusectl", "binder", "mqueue",
        "hugetlbfs", "autofs", "efivarfs",
    ];
    raw.lines()
        .filter_map(|line| {
            let mut cols = line.split_whitespace();
            let _src = cols.next()?;
            let target = cols.next()?;
            let fstype = cols.next()?;
            if PSEUDO_FS.contains(&fstype) {
                Some(PathBuf::from(target.replace("\\040", " ")))
            } else {
                None
            }
        })
        .collect()
}

/// Blocks destructive mutations on virtual kernel paths, OS partitions (recursively),
/// and top-level Android storage mount roots under `root`.
pub fn is_protected_os_root_path(virtual_path: &str) -> bool {
    let clean = virtual_path.trim_matches('/');
    if clean == "root" {
        return true;
    }
    let Some(rel) = clean.strip_prefix("root/") else {
        return false;
    };
    if rel.is_empty() {
        return true;
    }
    let first = rel.split('/').next().unwrap_or(rel);
    if matches!(
        first,
        "proc" | "sys" | "dev" | "acct" | "config" | "d"
            | "system" | "vendor" | "product" | "system_ext" | "odm" | "apex"
            | "etc" | "bin" | "lib" | "lib64" | "linkerconfig"
    ) {
        return true;
    }
    !rel.contains('/') && matches!(rel, "data" | "storage" | "mnt" | "sdcard")
}

/// Like `resolve_confined_path`, falling back to `RootSu::canonicalize` on `PermissionDenied`
/// while preserving strict `starts_with(&root_canon)` confinement.
pub fn resolve_confined_path_with_su(
    roots: &[SharedRoot],
    virtual_path: &str,
    must_exist: bool,
    root_su: Option<&RootSu>,
) -> Result<(SharedRoot, PathBuf, String)> {
    match resolve_confined_path(roots, virtual_path, must_exist) {
        Ok(ok) => Ok(ok),
        Err(orig_err) => {
            let Some(su) = root_su else {
                return Err(orig_err);
            };
            let cleaned = sanitize_virtual_path(virtual_path)?;
            if cleaned.is_empty() {
                return Err(MeshError::InvalidPath("root id required".into()));
            }
            let (root_id, rel) = cleaned.split_once('/').unwrap_or((cleaned.as_str(), ""));
            let root = roots
                .iter()
                .find(|r| r.id == root_id)
                .cloned()
                .ok_or_else(|| MeshError::NotFound(format!("unknown shared root: {root_id}")))?;
            if root.path != "/" && root.id != "root" {
                return Err(orig_err);
            }
            let root_canon = std::fs::canonicalize(&root.path)
                .map_err(|e| MeshError::NotFound(format!("shared root unavailable: {e}")))?;
            let mut candidate = root_canon.clone();
            if !rel.is_empty() {
                for comp in Path::new(rel).components() {
                    match comp {
                        Component::Normal(seg) => candidate.push(seg),
                        Component::CurDir => {}
                        _ => return Err(MeshError::PathEscape),
                    }
                }
            }
            let verified = su.canonicalize(&candidate, must_exist)?;
            if !verified.starts_with(&root_canon) {
                return Err(MeshError::PathEscape);
            }
            let norm = if rel.is_empty() { root.id.clone() } else { format!("{}/{rel}", root.id) };
            Ok((root, verified, norm))
        }
    }
}

/// Resolves a virtual path while preserving confinement on all *parent* directories,
/// WITHOUT following a final symbolic link component. Use for delete, rename, move,
/// and copy sources so operations act on the symlink itself rather than its target.
pub fn resolve_confined_link_path(
    roots: &[SharedRoot],
    virtual_path: &str,
    must_exist: bool,
) -> Result<(SharedRoot, PathBuf, String)> {
    let cleaned = sanitize_virtual_path(virtual_path)?;
    if cleaned.is_empty() {
        return Err(MeshError::InvalidPath("root id required".into()));
    }
    let (root_id, rel) = match cleaned.split_once('/') {
        Some((id, rest)) => (id, rest),
        None => (cleaned.as_str(), ""),
    };
    let root = roots
        .iter()
        .find(|r| r.id == root_id)
        .cloned()
        .ok_or_else(|| MeshError::NotFound(format!("unknown shared root: {root_id}")))?;
    let root_canon = std::fs::canonicalize(&root.path)
        .map_err(|e| MeshError::NotFound(format!("shared root unavailable: {e}")))?;

    if rel.is_empty() {
        return Ok((root.clone(), root_canon, root.id));
    }

    let (parent_rel, leaf) = match rel.rsplit_once('/') {
        Some((p, l)) => (p, l),
        None => ("", rel),
    };
    if leaf.is_empty() || leaf == "." || leaf == ".." {
        return Err(MeshError::PathEscape);
    }

    let parent_canon = if parent_rel.is_empty() {
        root_canon.clone()
    } else {
        let mut candidate = root_canon.clone();
        for comp in Path::new(parent_rel).components() {
            match comp {
                Component::Normal(seg) => candidate.push(seg),
                Component::CurDir => {}
                Component::ParentDir | Component::RootDir | Component::Prefix(_) => {
                    return Err(MeshError::PathEscape);
                }
            }
        }
        let canon = std::fs::canonicalize(&candidate).map_err(|e| {
            if e.kind() == std::io::ErrorKind::NotFound {
                MeshError::NotFound(cleaned.clone())
            } else {
                MeshError::Io(e)
            }
        })?;
        if !canon.starts_with(&root_canon) {
            return Err(MeshError::PathEscape);
        }
        canon
    };

    let target = parent_canon.join(leaf);
    if !target.starts_with(&root_canon) {
        return Err(MeshError::PathEscape);
    }
    if must_exist {
        std::fs::symlink_metadata(&target).map_err(|e| {
            if e.kind() == std::io::ErrorKind::NotFound {
                MeshError::NotFound(cleaned.clone())
            } else {
                MeshError::Io(e)
            }
        })?;
    }
    let normalized_virtual = format!("{}/{rel}", root.id);
    Ok((root, target, normalized_virtual))
}

/// Like `resolve_confined_link_path`, falling back to `RootSu::canonicalize` on the
/// parent directory when `root` hits `PermissionDenied`, without following the final leaf.
pub fn resolve_confined_link_path_with_su(
    roots: &[SharedRoot],
    virtual_path: &str,
    must_exist: bool,
    root_su: Option<&RootSu>,
) -> Result<(SharedRoot, PathBuf, String)> {
    match resolve_confined_link_path(roots, virtual_path, must_exist) {
        Ok(ok) => Ok(ok),
        Err(orig_err) => {
            if matches!(orig_err, MeshError::PathEscape) {
                return Err(orig_err);
            }
            let Some(su) = root_su else {
                return Err(orig_err);
            };
            let cleaned = sanitize_virtual_path(virtual_path)?;
            if cleaned.is_empty() {
                return Err(MeshError::InvalidPath("root id required".into()));
            }
            let (root_id, rel) = cleaned.split_once('/').unwrap_or((cleaned.as_str(), ""));
            let root = roots
                .iter()
                .find(|r| r.id == root_id)
                .cloned()
                .ok_or_else(|| MeshError::NotFound(format!("unknown shared root: {root_id}")))?;
            if root.path != "/" && root.id != "root" {
                return Err(orig_err);
            }
            let root_canon = std::fs::canonicalize(&root.path)
                .map_err(|e| MeshError::NotFound(format!("shared root unavailable: {e}")))?;
            if rel.is_empty() {
                return Ok((root.clone(), root_canon, root.id));
            }
            let (parent_rel, leaf) = rel.rsplit_once('/').unwrap_or(("", rel));
            if leaf.is_empty() || leaf == "." || leaf == ".." {
                return Err(MeshError::PathEscape);
            }
            let parent_canon = if parent_rel.is_empty() {
                root_canon.clone()
            } else {
                let mut candidate = root_canon.clone();
                for comp in Path::new(parent_rel).components() {
                    match comp {
                        Component::Normal(seg) => candidate.push(seg),
                        Component::CurDir => {}
                        _ => return Err(MeshError::PathEscape),
                    }
                }
                su.canonicalize(&candidate, true)?
            };
            if !parent_canon.starts_with(&root_canon) {
                return Err(MeshError::PathEscape);
            }
            let target = parent_canon.join(leaf);
            let norm = format!("{}/{rel}", root.id);
            Ok((root, target, norm))
        }
    }
}
