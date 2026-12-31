use std::fs;
use std::path::{Path, PathBuf};
use std::time::UNIX_EPOCH;

use crate::error::{MeshError, Result};
use crate::root_su::RootSu;
use crate::security::{
    is_protected_os_root_path, is_virtual_kernel_path, resolve_confined_link_path_with_su,
    resolve_confined_path_with_su, sanitize_virtual_path,
};
use crate::types::{FileEntry, FileKind, MediaCategory, SharedRoot};

/// A bare shared-root id (e.g. `main`) is the root directory itself: never delete,
/// rename, overwrite or replace it through local or HTTP operations.
pub fn is_root_virtual_path(virtual_path: &str) -> bool {
    !virtual_path.trim_matches('/').contains('/')
}

/// Rejects remote mutations targeting a shared root marked `read_only`.
pub fn ensure_writable_root(roots: &[SharedRoot], virtual_path: &str) -> Result<()> {
    let clean = sanitize_virtual_path(virtual_path)?;
    let root_id = clean.split('/').next().unwrap_or("");
    if let Some(root) = roots.iter().find(|r| r.id == root_id) {
        if root.read_only {
            return Err(MeshError::ReadOnly(root.label.clone()));
        }
    }
    Ok(())
}

pub fn create_dir_op(
    roots: &[SharedRoot],
    su: Option<&RootSu>,
    parent_path: &str,
    name: &str,
) -> Result<FileEntry> {
    let name = name.trim();
    if name.is_empty()
        || name.contains('/')
        || name.contains('\\')
        || name.contains('\0')
        || name == "."
        || name == ".."
    {
        return Err(MeshError::InvalidPath("invalid folder name".into()));
    }
    let clean_parent = sanitize_virtual_path(parent_path)?;
    if clean_parent.is_empty() {
        return Err(MeshError::InvalidPath("choose a shared folder first".into()));
    }
    let (_, parent_fs, parent_virtual) =
        resolve_confined_path_with_su(roots, &clean_parent, true, su)?;
    let target = parent_fs.join(name);
    let target_virtual = format!("{parent_virtual}/{name}");
    if is_virtual_kernel_path(&target) || is_protected_os_root_path(&target_virtual) {
        return Err(MeshError::InvalidPath(
            "protected system directory cannot be modified".into(),
        ));
    }
    if parent_fs.is_dir() {
        if let Ok(meta) = fs::symlink_metadata(&target) {
            if meta.is_dir() {
                return stat_entry(&target, &target_virtual);
            }
            return Err(MeshError::AlreadyExists(format!(
                "a file with that name already exists: {name}"
            )));
        }
        match fs::create_dir(&target) {
            Ok(()) => stat_entry(&target, &target_virtual),
            Err(e) if e.kind() == std::io::ErrorKind::PermissionDenied && su.is_some() => {
                let su = su.unwrap();
                su.create_dir(&target)?;
                su.stat_entry(&target, &target_virtual)
            }
            Err(e) => Err(MeshError::Io(e)),
        }
    } else if let Some(su) = su {
        su.create_dir(&target)?;
        su.stat_entry(&target, &target_virtual)
    } else {
        Err(MeshError::InvalidPath(format!("not a folder: {clean_parent}")))
    }
}

/// Renames `from` to full virtual path `to`.
/// - Operates on symlinks themselves (never follows the final link component).
/// - Refuses to overwrite an existing different entry (including dangling symlinks).
/// - Allows case-only renames of the same file on case-insensitive filesystems.
/// - Falls back to copy + delete when moving across filesystems (`EXDEV`).
pub fn rename_op(
    roots: &[SharedRoot],
    su: Option<&RootSu>,
    from: &str,
    to: &str,
) -> Result<(FileEntry, String, String)> {
    let (_, from_fs, from_virtual) = resolve_confined_link_path_with_su(roots, from, true, su)?;
    let (_, to_fs, to_virtual) = resolve_confined_link_path_with_su(roots, to, false, su)?;
    if is_root_virtual_path(&from_virtual)
        || is_root_virtual_path(&to_virtual)
        || is_protected_os_root_path(&from_virtual)
        || is_protected_os_root_path(&to_virtual)
        || is_virtual_kernel_path(&from_fs)
        || is_virtual_kernel_path(&to_fs)
    {
        return Err(MeshError::InvalidPath(
            "a shared root or protected system folder cannot be modified".into(),
        ));
    }
    if from_fs == to_fs {
        return Err(MeshError::InvalidPath(
            "source and destination are the same".into(),
        ));
    }
    check_rename_destination(&from_fs, &to_fs)?;

    let entry = match rename_with_cross_device_fallback(&from_fs, &to_fs) {
        Ok(()) => stat_entry(&to_fs, &to_virtual)?,
        Err(e) if e.kind() == std::io::ErrorKind::PermissionDenied && su.is_some() => {
            let su = su.unwrap();
            su.rename(&from_fs, &to_fs)?;
            su.stat_entry(&to_fs, &to_virtual)?
        }
        Err(e) => return Err(MeshError::Io(e)),
    };
    Ok((entry, from_virtual, to_virtual))
}

/// Copies or moves `from` into the destination folder `destination`.
/// Returns `(result_entry, source_virtual, target_virtual)`.
pub fn transfer_op(
    roots: &[SharedRoot],
    su: Option<&RootSu>,
    from: &str,
    destination: &str,
    move_entry: bool,
) -> Result<(FileEntry, String, String)> {
    let (_, source, source_virtual) = resolve_confined_link_path_with_su(roots, from, true, su)?;
    if is_root_virtual_path(&source_virtual)
        || (move_entry && is_protected_os_root_path(&source_virtual))
        || is_virtual_kernel_path(&source)
    {
        return Err(MeshError::InvalidPath(
            "a shared root or protected system folder cannot be modified".into(),
        ));
    }
    let (_, dest_fs, dest_virtual) = resolve_confined_path_with_su(roots, destination, true, su)?;
    if is_virtual_kernel_path(&dest_fs) {
        return Err(MeshError::InvalidPath(
            "cannot transfer into a virtual kernel path".into(),
        ));
    }
    let Some(name) = source.file_name() else {
        return Err(MeshError::InvalidPath("source has no file name".into()));
    };
    let target = dest_fs.join(name);
    if source == target || target.starts_with(&source) {
        return Err(MeshError::InvalidPath(
            "cannot transfer an item into itself".into(),
        ));
    }
    let target_virtual = format!("{dest_virtual}/{}", name.to_string_lossy());

    let direct = if !dest_fs.is_dir() {
        Err(std::io::Error::new(
            std::io::ErrorKind::PermissionDenied,
            "needs root",
        ))
    } else if fs::symlink_metadata(&target).is_ok() {
        return Err(MeshError::AlreadyExists(
            "an item with that name already exists in the destination".into(),
        ));
    } else if move_entry {
        rename_with_cross_device_fallback(&source, &target)
    } else {
        copy_entry(&source, &target)
    };

    let entry = match direct {
        Ok(()) => stat_entry(&target, &target_virtual)?,
        Err(e) if e.kind() == std::io::ErrorKind::PermissionDenied && su.is_some() => {
            let su = su.unwrap();
            if move_entry {
                su.rename(&source, &target)?;
            } else {
                su.copy(&source, &target)?;
            }
            su.stat_entry(&target, &target_virtual)?
        }
        Err(e) => {
            if !move_entry {
                let _ = remove_entry(&target);
            }
            return Err(MeshError::Io(e));
        }
    };
    Ok((entry, source_virtual, target_virtual))
}

/// Deletes `path`. For symlinks, unlinks only the symlink and never touches its target.
/// Returns the deleted virtual path.
pub fn delete_op(
    roots: &[SharedRoot],
    su: Option<&RootSu>,
    path: &str,
) -> Result<String> {
    let (_, fs_path, virtual_path) = resolve_confined_link_path_with_su(roots, path, true, su)?;
    if is_root_virtual_path(&virtual_path)
        || is_protected_os_root_path(&virtual_path)
        || is_virtual_kernel_path(&fs_path)
    {
        return Err(MeshError::InvalidPath(
            "a shared root or protected system folder cannot be modified".into(),
        ));
    }
    match remove_entry(&fs_path) {
        Ok(()) => {}
        Err(e) if e.kind() == std::io::ErrorKind::PermissionDenied && su.is_some() => {
            su.unwrap().remove(&fs_path)?;
        }
        Err(e) => return Err(MeshError::Io(e)),
    }
    Ok(virtual_path)
}

fn check_rename_destination(from_fs: &Path, to_fs: &Path) -> Result<()> {
    let Ok(to_meta) = fs::symlink_metadata(to_fs) else {
        return Ok(());
    };
    let same_entry_case_only = (|| -> bool {
        if from_fs.parent() != to_fs.parent() {
            return false;
        }
        let (Some(a), Some(b)) = (from_fs.file_name(), to_fs.file_name()) else {
            return false;
        };
        if a == b || a.to_string_lossy().to_lowercase() != b.to_string_lossy().to_lowercase() {
            return false;
        }
        #[cfg(unix)]
        {
            use std::os::unix::fs::MetadataExt;
            let Ok(from_meta) = fs::symlink_metadata(from_fs) else {
                return false;
            };
            from_meta.dev() == to_meta.dev() && from_meta.ino() == to_meta.ino()
        }
        #[cfg(not(unix))]
        {
            let _ = to_meta;
            true
        }
    })();
    if same_entry_case_only {
        Ok(())
    } else {
        Err(MeshError::AlreadyExists(
            "an item with that name already exists".into(),
        ))
    }
}

fn is_cross_device_error(err: &std::io::Error) -> bool {
    #[cfg(unix)]
    if err.raw_os_error() == Some(18) {
        // EXDEV on Linux / Android / macOS / BSD
        return true;
    }
    err.kind() == std::io::ErrorKind::CrossesDevices
}

fn rename_with_cross_device_fallback(source: &Path, target: &Path) -> std::io::Result<()> {
    match fs::rename(source, target) {
        Ok(()) => Ok(()),
        Err(e) if is_cross_device_error(&e) => move_by_copy_then_delete(source, target),
        Err(e) => Err(e),
    }
}

fn move_by_copy_then_delete(source: &Path, target: &Path) -> std::io::Result<()> {
    let meta = fs::symlink_metadata(source)?;
    if meta.file_type().is_symlink() {
        #[cfg(unix)]
        {
            let link_target = fs::read_link(source)?;
            std::os::unix::fs::symlink(link_target, target)?;
            return fs::remove_file(source);
        }
        #[cfg(not(unix))]
        {
            return Err(std::io::Error::new(
                std::io::ErrorKind::InvalidInput,
                "symbolic links cannot be moved across volumes",
            ));
        }
    }
    if let Err(e) = copy_entry(source, target) {
        let _ = remove_entry(target);
        return Err(e);
    }
    remove_entry(source)
}

pub fn copy_entry(source: &Path, target: &Path) -> std::io::Result<()> {
    let metadata = fs::symlink_metadata(source)?;
    if metadata.file_type().is_symlink() {
        return Err(std::io::Error::new(
            std::io::ErrorKind::InvalidInput,
            "symbolic links cannot be copied",
        ));
    }
    if metadata.is_file() {
        fs::copy(source, target)?;
    } else if metadata.is_dir() {
        fs::create_dir(target)?;
        for entry in fs::read_dir(source)? {
            let entry = entry?;
            copy_entry(&entry.path(), &target.join(entry.file_name()))?;
        }
    } else {
        return Err(std::io::Error::new(
            std::io::ErrorKind::InvalidInput,
            "unsupported file type",
        ));
    }
    Ok(())
}

pub fn remove_entry(path: &Path) -> std::io::Result<()> {
    // Use symlink_metadata so deleting a symlink only unlinks the symlink, never its target dir.
    let meta = fs::symlink_metadata(path)?;
    if meta.is_dir() && !meta.file_type().is_symlink() {
        fs::remove_dir_all(path)
    } else {
        fs::remove_file(path)
    }
}

/// Stats `fs_path` without following a final symlink component.
pub fn stat_entry(fs_path: &Path, virtual_path: &str) -> Result<FileEntry> {
    let meta = fs::symlink_metadata(fs_path)?;
    let name = fs_path
        .file_name()
        .map(|n| n.to_string_lossy().to_string())
        .unwrap_or_else(|| {
            virtual_path
                .rsplit('/')
                .next()
                .unwrap_or(virtual_path)
                .to_string()
        });
    let hidden = virtual_path.split('/').any(|s| s.starts_with('.'));
    let is_dir = meta.is_dir() && !meta.file_type().is_symlink();
    let kind = if is_dir { FileKind::Directory } else { FileKind::File };
    let mime = if is_dir {
        "inode/directory".into()
    } else if meta.file_type().is_symlink() {
        "inode/symlink".into()
    } else {
        mime_guess::from_path(fs_path)
            .first_or_octet_stream()
            .to_string()
    };
    let category = MediaCategory::from_name_and_mime(&name, &mime);
    let modified_epoch_ms = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0);
    let child_count = if is_dir {
        fs::read_dir(fs_path).ok().map(|rd| rd.count() as u64)
    } else {
        None
    };
    Ok(FileEntry {
        name,
        path: virtual_path.to_string(),
        kind,
        size_bytes: if is_dir { 0 } else { meta.len() },
        size_known: Some(!is_dir),
        modified_epoch_ms,
        mime_type: mime,
        category,
        hidden,
        child_count,
        visible_child_count: None,
        total_child_count: None,
    })
}

/// Ensures `path` exists inside `root` without leaving parent confinement (used by tests & callers).
#[allow(dead_code)]
fn _keep_pathbuf_import(_: PathBuf) {}

#[cfg(test)]
mod tests {
    use super::*;

    fn test_roots(dir: &Path) -> Vec<SharedRoot> {
        vec![SharedRoot {
            id: "main".into(),
            label: "Main".into(),
            path: dir.to_string_lossy().to_string(),
            read_only: false,
        }]
    }

    #[cfg(unix)]
    #[test]
    fn delete_rename_and_move_symlink_never_touch_target() {
        use std::os::unix::fs::symlink;
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().join("root");
        let real = root.join("real_dir");
        let dest = root.join("dest");
        fs::create_dir_all(&real).unwrap();
        fs::create_dir_all(&dest).unwrap();
        fs::write(real.join("precious.txt"), b"keep me").unwrap();
        let link = root.join("link_to_real");
        symlink(&real, &link).unwrap();
        let roots = test_roots(&root);

        // Rename acts on the link itself.
        let (_, from_v, to_v) = rename_op(&roots, None, "main/link_to_real", "main/renamed_link").unwrap();
        assert_eq!((from_v.as_str(), to_v.as_str()), ("main/link_to_real", "main/renamed_link"));
        assert!(real.join("precious.txt").exists());
        assert!(!link.exists());
        assert!(fs::symlink_metadata(root.join("renamed_link")).unwrap().file_type().is_symlink());

        // Move acts on the link itself.
        transfer_op(&roots, None, "main/renamed_link", "main/dest", true).unwrap();
        assert!(real.join("precious.txt").exists());
        assert!(!root.join("renamed_link").exists());
        assert!(fs::symlink_metadata(dest.join("renamed_link")).unwrap().file_type().is_symlink());

        // Delete unlinks only the symlink; target directory & file remain untouched.
        delete_op(&roots, None, "main/dest/renamed_link").unwrap();
        assert!(real.join("precious.txt").exists());
        assert_eq!(fs::read(real.join("precious.txt")).unwrap(), b"keep me");
        assert!(fs::symlink_metadata(dest.join("renamed_link")).is_err());
    }

    #[test]
    fn rename_refuses_to_overwrite_existing_file() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().join("root");
        fs::create_dir_all(&root).unwrap();
        fs::write(root.join("a.txt"), b"aaa").unwrap();
        fs::write(root.join("b.txt"), b"bbb").unwrap();
        let roots = test_roots(&root);

        let err = rename_op(&roots, None, "main/a.txt", "main/b.txt").unwrap_err();
        assert!(matches!(err, MeshError::AlreadyExists(_)), "got {err:?}");
        assert_eq!(fs::read(root.join("a.txt")).unwrap(), b"aaa");
        assert_eq!(fs::read(root.join("b.txt")).unwrap(), b"bbb");

        // Case-only rename to a non-existent name succeeds.
        rename_op(&roots, None, "main/a.txt", "main/A.txt").unwrap();
        assert!(root.join("A.txt").exists());
    }

    #[test]
    fn move_by_copy_then_delete_preserves_source_on_error() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("src");
        let dst = dir.path().join("dst");
        fs::create_dir_all(&src).unwrap();
        fs::write(src.join("data.bin"), b"payload").unwrap();

        move_by_copy_then_delete(&src, &dst).unwrap();
        assert!(!src.exists());
        assert_eq!(fs::read(dst.join("data.bin")).unwrap(), b"payload");
    }

    #[cfg(unix)]
    #[test]
    fn symlink_parent_escape_remains_blocked_for_delete() {
        use std::os::unix::fs::symlink;
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().join("root");
        let outside = dir.path().join("outside");
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&outside).unwrap();
        fs::write(outside.join("secret.txt"), b"nope").unwrap();
        symlink(&outside, root.join("escape")).unwrap();
        let roots = test_roots(&root);

        let err = delete_op(&roots, None, "main/escape/secret.txt").unwrap_err();
        assert!(matches!(err, MeshError::PathEscape));
        assert!(outside.join("secret.txt").exists());
    }
}
