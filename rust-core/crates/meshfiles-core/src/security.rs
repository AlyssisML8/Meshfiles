use std::path::{Component, Path, PathBuf};

use subtle::ConstantTimeEq;

use crate::error::{MeshError, Result};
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
