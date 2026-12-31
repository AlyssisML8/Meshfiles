use std::collections::{BTreeMap, HashSet};
use std::fs::{self, File};
use std::io::{self, BufReader, BufWriter};
use std::path::{Path, PathBuf};

use regex::Regex;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

use crate::error::{MeshError, Result};
use crate::indexer::directory_etag;
use crate::root_su::RootSu;
use crate::security::{
    is_protected_os_root_path, is_virtual_kernel_path, resolve_confined_path_with_su,
    sanitize_virtual_path,
};
use crate::types::{FileEntry, FileKind, ListResponse, MediaCategory, SharedRoot};

#[derive(Debug, Deserialize)]
#[serde(tag = "op", rename_all = "snake_case")]
pub enum ArchiveRequest {
    List {
        archive_path: String,
        #[serde(default)]
        inner_path: String,
        #[serde(default)]
        include_hidden: bool,
    },
    ExtractEntry {
        archive_path: String,
        inner_path: String,
    },
    Extract {
        archive_path: String,
        destination_dir: String,
        #[serde(default)]
        inner_paths: Option<Vec<String>>,
        /// Optional archive folder prefix to strip from extracted paths
        /// (used by "Extract selected" while browsing inside a subfolder).
        #[serde(default)]
        strip_prefix: Option<String>,
    },
    Compress {
        sources: Vec<String>,
        destination_zip: String,
        #[serde(default)]
        exclude_paths: Vec<String>,
        #[serde(default)]
        exclude_regex: Option<String>,
        #[serde(default)]
        overwrite: bool,
    },
}

#[derive(Debug, Serialize)]
struct ExtractEntryResult {
    path: String,
}

#[derive(Debug, Serialize)]
struct ExtractResult {
    extracted: usize,
}

pub fn archive_op_with_su(
    roots: &[SharedRoot],
    state_dir: &Path,
    su: Option<&RootSu>,
    req: ArchiveRequest,
) -> Result<String> {
    match req {
        ArchiveRequest::List { archive_path, inner_path, include_hidden } => {
            let file_fs = openable_archive_path(roots, &archive_path, su)?;
            let resp = list_archive(&file_fs, &inner_path, include_hidden)?;
            Ok(serde_json::to_string(&resp)?)
        }
        ArchiveRequest::ExtractEntry { archive_path, inner_path } => {
            let file_fs = openable_archive_path(roots, &archive_path, su)?;
            let out = extract_single_entry(&file_fs, &archive_path, &inner_path, state_dir)?;
            Ok(serde_json::to_string(&ExtractEntryResult {
                path: out.to_string_lossy().to_string(),
            })?)
        }
        ArchiveRequest::Extract { archive_path, destination_dir, inner_paths, strip_prefix } => {
            let file_fs = openable_archive_path(roots, &archive_path, su)?;
            let (_, dest_fs, dest_v) = resolve_confined_path_with_su(roots, &destination_dir, false, su)?;
            if is_virtual_kernel_path(&dest_fs) || is_protected_os_root_path(&dest_v) {
                return Err(MeshError::InvalidPath("cannot extract into protected system path".into()));
            }
            fs::create_dir_all(&dest_fs)?;
            let count = extract_archive(
                &file_fs,
                &dest_fs,
                inner_paths.as_deref(),
                strip_prefix.as_deref(),
            )?;
            Ok(serde_json::to_string(&ExtractResult { extracted: count })?)
        }
        ArchiveRequest::Compress { sources, destination_zip, exclude_paths, exclude_regex, overwrite } => {
            if sources.is_empty() {
                return Err(MeshError::InvalidPath("no source items selected".into()));
            }
            let (_, dest_fs, dest_v) = resolve_confined_path_with_su(roots, &destination_zip, false, su)?;
            if is_virtual_kernel_path(&dest_fs) || is_protected_os_root_path(&dest_v) {
                return Err(MeshError::InvalidPath("cannot write archive to protected path".into()));
            }
            if dest_fs.is_dir() {
                return Err(MeshError::InvalidPath("destination path is a directory".into()));
            }
            if dest_fs.exists() && !overwrite {
                return Err(MeshError::AlreadyExists("destination archive already exists".into()));
            }
            let compiled_exclude = match exclude_regex.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
                Some(pat) => Some(Regex::new(pat).map_err(|e| MeshError::InvalidRegex(e.to_string()))?),
                None => None,
            };
            let mut excluded_fs: HashSet<PathBuf> = HashSet::new();
            for ex in &exclude_paths {
                if let Ok((_, abs, _)) = resolve_confined_path_with_su(roots, ex, true, su) {
                    excluded_fs.insert(abs);
                }
            }
            let mut resolved_sources = Vec::with_capacity(sources.len());
            for src in &sources {
                let (_, abs, _) = resolve_confined_path_with_su(roots, src, true, su)?;
                if is_virtual_kernel_path(&abs) {
                    return Err(MeshError::InvalidPath("cannot compress virtual kernel paths".into()));
                }
                if !excluded_fs.contains(&abs) {
                    resolved_sources.push(abs);
                }
            }
            let entry = compress_to_zip_with_excludes(
                &resolved_sources,
                &dest_fs,
                &dest_v,
                &excluded_fs,
                compiled_exclude.as_ref(),
            )?;
            Ok(serde_json::to_string(&entry)?)
        }
    }
}

pub fn openable_archive_path(roots: &[SharedRoot], virtual_path: &str, su: Option<&RootSu>) -> Result<PathBuf> {
    let (_, abs, _) = resolve_confined_path_with_su(roots, virtual_path, true, su)?;
    if is_virtual_kernel_path(&abs) {
        return Err(MeshError::InvalidPath("virtual kernel files are not archives".into()));
    }
    if File::open(&abs).is_ok() {
        return Ok(abs);
    }
    if let Some(su) = su {
        return su.stage_regular_file(&abs);
    }
    Err(MeshError::NotFound(virtual_path.to_string()))
}

pub fn list_archive(archive_file: &Path, inner_path: &str, include_hidden: bool) -> Result<ListResponse> {
    let clean_dir = sanitize_virtual_path(inner_path)?;
    let prefix = if clean_dir.is_empty() { String::new() } else { format!("{clean_dir}/") };
    let file = File::open(archive_file)?;
    let mut zip = ZipArchive::new(BufReader::new(file)).map_err(zip_err)?;

    let mut items: BTreeMap<String, FileEntry> = BTreeMap::new();
    let mut dir_children: BTreeMap<String, HashSet<String>> = BTreeMap::new();

    for i in 0..zip.len() {
        let entry = zip.by_index(i).map_err(zip_err)?;
        let Some(rel) = entry.enclosed_name() else { continue };
        let rel_str = rel.to_string_lossy().replace('\\', "/");
        let trimmed = rel_str.trim_matches('/');
        if trimmed.is_empty() { continue; }
        let Some(rest) = trimmed.strip_prefix(&prefix) else { continue };
        if rest.is_empty() { continue; }

        let (child_name, is_nested) = match rest.split_once('/') {
            Some((dir, _)) => (dir, true),
            None => (rest, false),
        };
        if child_name.is_empty() { continue; }
        let hidden = child_name.starts_with('.');
        if !include_hidden && hidden { continue; }

        let child_vpath = if clean_dir.is_empty() {
            child_name.to_string()
        } else {
            format!("{clean_dir}/{child_name}")
        };
        let is_dir = is_nested || entry.is_dir();
        if is_nested {
            if let Some((_, sub)) = rest.split_once('/') {
                let first_sub = sub.split('/').next().unwrap_or("");
                if !first_sub.is_empty() && (include_hidden || !first_sub.starts_with('.')) {
                    dir_children.entry(child_vpath.clone()).or_default().insert(first_sub.to_string());
                }
            }
        }
        let mtime = entry.last_modified().map(zip_dt_to_epoch_ms).unwrap_or(0);
        let entry_bytes = if entry.is_dir() { 0 } else { entry.size() };
        let size = if is_dir { entry_bytes } else { entry.size() };

        items
            .entry(child_vpath.clone())
            .and_modify(|existing| {
                if is_dir {
                    existing.kind = FileKind::Directory;
                    existing.mime_type = "inode/directory".into();
                    if is_nested {
                        existing.size_bytes = existing.size_bytes.saturating_add(entry_bytes);
                    }
                } else {
                    existing.size_bytes = size;
                }
                if mtime > existing.modified_epoch_ms {
                    existing.modified_epoch_ms = mtime;
                }
            })
            .or_insert_with(|| {
                let mime = if is_dir {
                    "inode/directory".to_string()
                } else {
                    mime_guess::from_path(child_name).first_or_octet_stream().to_string()
                };
                FileEntry {
                    name: child_name.to_string(),
                    path: child_vpath,
                    kind: if is_dir { FileKind::Directory } else { FileKind::File },
                    size_bytes: size,
                    size_known: Some(true),
                    modified_epoch_ms: mtime,
                    mime_type: mime.clone(),
                    category: MediaCategory::from_name_and_mime(child_name, &mime),
                    hidden,
                    child_count: None,
                    visible_child_count: None,
                    total_child_count: None,
                }
            });
    }

    let mut entries: Vec<FileEntry> = items
        .into_values()
        .map(|mut e| {
            if e.kind == FileKind::Directory {
                let cnt = dir_children.get(&e.path).map(|s| s.len() as u64).unwrap_or(0);
                e.child_count = Some(cnt);
            }
            e
        })
        .collect();
    entries.sort_by(|a, b| match (a.kind, b.kind) {
        (FileKind::Directory, FileKind::File) => std::cmp::Ordering::Less,
        (FileKind::File, FileKind::Directory) => std::cmp::Ordering::Greater,
        _ => a.name.to_lowercase().cmp(&b.name.to_lowercase()),
    });
    let etag = directory_etag(&entries);
    Ok(ListResponse { path: clean_dir, etag, total_items: entries.len() as u64, entries })
}

pub fn extract_single_entry(
    archive_file: &Path,
    archive_key: &str,
    inner_path: &str,
    state_dir: &Path,
) -> Result<PathBuf> {
    let target = sanitize_virtual_path(inner_path)?;
    if target.is_empty() {
        return Err(MeshError::InvalidPath("inner entry path required".into()));
    }
    let meta = fs::metadata(archive_file)?;
    let mtime_nanos = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let mut hasher = Sha256::new();
    hasher.update(b"v2");
    hasher.update(archive_key.as_bytes());
    hasher.update(target.as_bytes());
    hasher.update(meta.len().to_le_bytes());
    hasher.update(mtime_nanos.to_le_bytes());
    let key = hex::encode(hasher.finalize());

    let dir = state_dir.join("archive_cache");
    fs::create_dir_all(&dir)?;
    let base_name = Path::new(&target)
        .file_name()
        .map(|n| n.to_string_lossy().replace('/', "_"))
        .unwrap_or_else(|| "entry".into());
    let out = dir.join(format!("{}_{}", &key[..16], base_name));
    if out.is_file() {
        return Ok(out);
    }

    let file = File::open(archive_file)?;
    let mut zip = ZipArchive::new(BufReader::new(file)).map_err(zip_err)?;
    let resolved_name: Option<String> = {
        let direct_ok = zip.by_name(&target).is_ok();
        if direct_ok {
            Some(target.to_string())
        } else {
            let mut found = None;
            for i in 0..zip.len() {
                let Ok(entry) = zip.by_index(i) else { continue };
                let Some(rel) = entry.enclosed_name() else { continue };
                let rel_str = rel.to_string_lossy().replace('\\', "/");
                if rel_str.trim_matches('/') == target {
                    found = entry.name().ok().map(|n| n.into_owned());
                    break;
                }
            }
            found
        }
    };
    let Some(zip_name) = resolved_name else {
        return Err(MeshError::NotFound(target));
    };
    let mut zf = zip.by_name(&zip_name).map_err(zip_err)?;
    if zf.is_dir() {
        return Err(MeshError::InvalidPath("cannot open directory entry as file".into()));
    }
    let unique_tmp = tempfile::NamedTempFile::new_in(&dir)?;
    {
        let mut w = BufWriter::new(unique_tmp.as_file());
        io::copy(&mut zf, &mut w)?;
        io::Write::flush(&mut w)?;
    }
    unique_tmp.as_file().sync_all()?;
    unique_tmp.persist(&out).map_err(|e| MeshError::Io(e.error))?;
    trim_cache(&dir, 128 * 1024 * 1024);
    Ok(out)
}

pub fn extract_archive(
    archive_file: &Path,
    dest_dir: &Path,
    filter_prefixes: Option<&[String]>,
    strip_prefix: Option<&str>,
) -> Result<usize> {
    let file = File::open(archive_file)?;
    let mut zip = ZipArchive::new(BufReader::new(file)).map_err(zip_err)?;
    let clean_filters: Vec<String> = filter_prefixes
        .unwrap_or(&[])
        .iter()
        .filter_map(|p| sanitize_virtual_path(p).ok())
        .filter(|p| !p.is_empty())
        .collect();
    let clean_strip: Option<String> = strip_prefix
        .and_then(|p| sanitize_virtual_path(p).ok())
        .filter(|p| !p.is_empty())
        .map(|p| format!("{p}/"));

    let mut count = 0usize;
    for i in 0..zip.len() {
        let mut entry = zip.by_index(i).map_err(zip_err)?;
        let Some(rel) = entry.enclosed_name() else { continue };
        let rel_norm = rel.to_string_lossy().replace('\\', "/");
        let rel_clean = rel_norm.trim_matches('/');
        if !clean_filters.is_empty() {
            let matched = clean_filters.iter().any(|f| {
                rel_clean == f || rel_clean.starts_with(&format!("{f}/"))
            });
            if !matched { continue; }
        }
        let out_path = if let Some(prefix) = clean_strip.as_deref() {
            if let Some(stripped) = rel_clean.strip_prefix(prefix) {
                if stripped.is_empty() { continue; }
                dest_dir.join(stripped)
            } else {
                dest_dir.join(&rel)
            }
        } else {
            dest_dir.join(&rel)
        };
        if entry.is_dir() {
            fs::create_dir_all(&out_path)?;
        } else {
            if let Some(parent) = out_path.parent() {
                fs::create_dir_all(parent)?;
            }
            let mut out = BufWriter::new(File::create(&out_path)?);
            io::copy(&mut entry, &mut out)?;
            count += 1;
        }
    }
    Ok(count)
}

pub fn compress_to_zip(sources: &[PathBuf], dest_zip: &Path, dest_virtual: &str) -> Result<FileEntry> {
    let empty = HashSet::new();
    compress_to_zip_with_excludes(sources, dest_zip, dest_virtual, &empty, None)
}

pub fn compress_to_zip_with_excludes(
    sources: &[PathBuf],
    dest_zip: &Path,
    dest_virtual: &str,
    excluded_paths: &HashSet<PathBuf>,
    exclude_regex: Option<&Regex>,
) -> Result<FileEntry> {
    if let Some(parent) = dest_zip.parent() {
        fs::create_dir_all(parent)?;
    }
    let tmp = dest_zip.with_file_name(format!(
        "{}.meshfiles_tmp",
        dest_zip.file_name().unwrap_or_default().to_string_lossy()
    ));
    // Never include the archive being created or its sibling temp file (prevents
    // infinite self-read/write loops when dest_zip lies inside a source folder).
    let mut skip_paths = excluded_paths.clone();
    skip_paths.insert(dest_zip.to_path_buf());
    skip_paths.insert(tmp.clone());
    if let Ok(c) = fs::canonicalize(dest_zip) {
        skip_paths.insert(c);
    }
    let res: Result<()> = (|| {
        let file = File::create(&tmp)?;
        if let Ok(c) = fs::canonicalize(&tmp) {
            skip_paths.insert(c);
        }
        let mut writer = ZipWriter::new(BufWriter::new(file));
        let base_opts = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
        for src in sources {
            let base = src
                .file_name()
                .map(|n| n.to_string_lossy().to_string())
                .unwrap_or_else(|| "item".into());
            add_path_to_zip(&mut writer, src, &base, base_opts, &skip_paths, exclude_regex)?;
        }
        writer.finish().map_err(zip_err)?;
        Ok(())
    })();
    if let Err(e) = res {
        let _ = fs::remove_file(&tmp);
        return Err(e);
    }
    fs::rename(&tmp, dest_zip)?;
    let meta = fs::metadata(dest_zip)?;
    let name = dest_zip
        .file_name()
        .map(|n| n.to_string_lossy().to_string())
        .unwrap_or_else(|| "archive.zip".into());
    let mime = "application/zip".to_string();
    Ok(FileEntry {
        name: name.clone(),
        path: dest_virtual.to_string(),
        kind: FileKind::File,
        size_bytes: meta.len(),
        size_known: Some(true),
        modified_epoch_ms: meta
            .modified()
            .ok()
            .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
            .map(|d| d.as_millis() as i64)
            .unwrap_or(0),
        mime_type: mime.clone(),
        category: MediaCategory::from_name_and_mime(&name, &mime),
        hidden: name.starts_with('.'),
        child_count: None,
        visible_child_count: None,
        total_child_count: None,
    })
}

fn add_path_to_zip<W: io::Write + io::Seek>(
    writer: &mut ZipWriter<W>,
    src: &Path,
    zip_name: &str,
    base_opts: SimpleFileOptions,
    excluded_paths: &HashSet<PathBuf>,
    exclude_regex: Option<&Regex>,
) -> Result<()> {
    let fname = src.file_name().map(|n| n.to_string_lossy()).unwrap_or_default();
    if fname.ends_with(".meshfiles_tmp") || excluded_paths.contains(src) {
        return Ok(());
    }
    if let Some(re) = exclude_regex {
        if re.is_match(zip_name) || re.is_match(&fname) {
            return Ok(());
        }
    }
    let meta = fs::symlink_metadata(src)?;
    if meta.file_type().is_symlink() {
        return Ok(());
    }
    if let Ok(canon) = fs::canonicalize(src) {
        if excluded_paths.contains(&canon) {
            return Ok(());
        }
    }
    let opts = base_opts.last_modified_time(zip_datetime_from_meta(&meta));
    if meta.is_dir() {
        writer.add_directory(format!("{zip_name}/"), opts).map_err(zip_err)?;
        for child in fs::read_dir(src)?.flatten() {
            let child_name = child.file_name().to_string_lossy().to_string();
            add_path_to_zip(
                writer,
                &child.path(),
                &format!("{zip_name}/{child_name}"),
                base_opts,
                excluded_paths,
                exclude_regex,
            )?;
        }
    } else if meta.is_file() {
        let ext = src
            .extension()
            .and_then(|e| e.to_str())
            .unwrap_or("")
            .to_ascii_lowercase();
        let file_opts = if is_already_compressed_ext(&ext) {
            opts.compression_method(CompressionMethod::Stored)
        } else {
            opts
        };
        writer.start_file(zip_name, file_opts).map_err(zip_err)?;
        let mut f = BufReader::new(File::open(src)?);
        io::copy(&mut f, writer)?;
    }
    Ok(())
}

/// Converts filesystem metadata mtime into a valid DOS/ZIP timestamp (1980..=2107),
/// preventing the `DateTime::DEFAULT` (1980-01-01 UTC -> Dec 31, 1979 in negative timezones) bug.
fn zip_datetime_from_meta(meta: &fs::Metadata) -> zip::DateTime {
    let secs = meta
        .modified()
        .ok()
        .or_else(|| Some(std::time::SystemTime::now()))
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0);
    let days = secs.div_euclid(86_400);
    let sod = secs.rem_euclid(86_400);
    let (y, m, d) = civil_from_days(days);
    let hour = (sod / 3_600) as u8;
    let minute = ((sod % 3_600) / 60) as u8;
    let second = ((sod % 60) & !1) as u8;
    if !(1980..=2107).contains(&y) {
        return zip::DateTime::from_date_and_time(1980, 1, 1, 0, 0, 0).unwrap_or_default();
    }
    zip::DateTime::from_date_and_time(y as u16, m as u8, d as u8, hour, minute, second)
        .unwrap_or_default()
}

/// Inverse of Howard Hinnant's `days_from_civil` (days since 1970-01-01 -> (year, month, day)).
fn civil_from_days(z: i64) -> (i64, i64, i64) {
    let z = z + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = mp + if mp < 10 { 3 } else { -9 };
    (y + if m <= 2 { 1 } else { 0 }, m, d)
}

fn is_already_compressed_ext(ext: &str) -> bool {
    matches!(
        ext,
        "zip" | "gz" | "tgz" | "bz2" | "xz" | "zst" | "7z" | "rar"
            | "jpg" | "jpeg" | "png" | "webp" | "gif" | "avif" | "heic"
            | "mp4" | "mkv" | "webm" | "mov" | "mp3" | "m4a" | "aac" | "opus" | "flac"
            | "apk" | "xapk" | "apks" | "jar" | "cbz"
    )
}

fn zip_err(e: zip::result::ZipError) -> MeshError {
    MeshError::InvalidPath(format!("archive error: {e}"))
}

fn zip_dt_to_epoch_ms(dt: zip::DateTime) -> i64 {
    let y = dt.year() as i64;
    let m = dt.month() as i64;
    let d = dt.day() as i64;
    let days = days_from_civil(y, m, d);
    let secs = days * 86_400
        + dt.hour() as i64 * 3_600
        + dt.minute() as i64 * 60
        + dt.second() as i64;
    secs * 1000
}

fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
    let y = y - if m <= 2 { 1 } else { 0 };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400;
    let doy = (153 * (m + if m > 2 { -3 } else { 9 }) + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

fn trim_cache(dir: &Path, limit: u64) {
    let Ok(rd) = fs::read_dir(dir) else { return };
    let mut files: Vec<_> = rd
        .flatten()
        .filter_map(|e| {
            let m = e.metadata().ok()?;
            if !m.is_file() { return None; }
            let t = m.modified().ok().and_then(|x| x.duration_since(std::time::UNIX_EPOCH).ok()).map_or(0, |d| d.as_nanos());
            Some((e.path(), m.len(), t))
        })
        .collect();
    let mut total: u64 = files.iter().map(|(_, len, _)| *len).sum();
    if total <= limit { return; }
    files.sort_by_key(|(_, _, t)| *t);
    for (p, len, _) in files {
        if total <= limit { break; }
        if fs::remove_file(p).is_ok() { total = total.saturating_sub(len); }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compress_list_extract_and_zip_slip_safe() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("folder");
        fs::create_dir_all(src.join("nested")).unwrap();
        fs::write(src.join("nested/hello.txt"), b"hello mesh").unwrap();
        let zip_path = dir.path().join("out.zip");

        compress_to_zip(&[src.clone()], &zip_path, "main/out.zip").unwrap();
        let top = list_archive(&zip_path, "", false).unwrap();
        assert_eq!(top.entries.len(), 1);
        assert_eq!(top.entries[0].name, "folder");
        assert_eq!(top.entries[0].kind, FileKind::Directory);
        assert_eq!(top.entries[0].size_bytes, b"hello mesh".len() as u64);
        assert!(top.entries[0].modified_epoch_ms > 1_577_836_800_000, "zip entry timestamp should not default to 1980-01-01 / Dec 31 1979");

        // Exclude by path and regex during compress.
        fs::write(src.join("nested/skip.log"), b"log").unwrap();
        fs::write(src.join("nested/drop.tmp"), b"tmp").unwrap();
        let ex_zip = dir.path().join("filtered.zip");
        let mut ex_set = HashSet::new();
        ex_set.insert(src.join("nested/drop.tmp"));
        let ex_re = Regex::new(r"\.log$").unwrap();
        compress_to_zip_with_excludes(&[src.clone()], &ex_zip, "main/filtered.zip", &ex_set, Some(&ex_re)).unwrap();
        let filtered_sub = list_archive(&ex_zip, "folder/nested", false).unwrap();
        assert_eq!(filtered_sub.entries.len(), 1);
        assert_eq!(filtered_sub.entries[0].name, "hello.txt");

        let single = extract_single_entry(&zip_path, "main/out.zip", "folder/nested/hello.txt", dir.path()).unwrap();
        assert_eq!(fs::read(single).unwrap(), b"hello mesh");

        let sub = list_archive(&zip_path, "folder/nested", false).unwrap();
        assert_eq!(sub.entries[0].name, "hello.txt");

        let ext_dir = dir.path().join("extracted");
        fs::create_dir_all(&ext_dir).unwrap();
        let n = extract_archive(&zip_path, &ext_dir, None, None).unwrap();
        assert_eq!(n, 1);
        assert_eq!(fs::read(ext_dir.join("folder/nested/hello.txt")).unwrap(), b"hello mesh");

        // Selected file extracted from inside folder/nested/ lands flat in flat_dir/.
        let flat_dir = dir.path().join("flat");
        fs::create_dir_all(&flat_dir).unwrap();
        let n_flat = extract_archive(
            &zip_path,
            &flat_dir,
            Some(&["folder/nested/hello.txt".into()]),
            Some("folder/nested"),
        )
        .unwrap();
        assert_eq!(n_flat, 1);
        assert_eq!(fs::read(flat_dir.join("hello.txt")).unwrap(), b"hello mesh");
        assert!(!flat_dir.join("folder").exists());

        // Selected subfolder extracted from inside folder/ keeps only the subfolder itself.
        let sub_dir = dir.path().join("sub_only");
        fs::create_dir_all(&sub_dir).unwrap();
        let n_sub = extract_archive(
            &zip_path,
            &sub_dir,
            Some(&["folder/nested".into()]),
            Some("folder"),
        )
        .unwrap();
        assert_eq!(n_sub, 1);
        assert_eq!(fs::read(sub_dir.join("nested/hello.txt")).unwrap(), b"hello mesh");
        assert!(!sub_dir.join("folder").exists());
    }

    #[test]
    fn compress_inside_source_never_self_includes_and_respects_overwrite() {
        let dir = tempfile::tempdir().unwrap();
        let proj = dir.path().join("project");
        fs::create_dir_all(proj.join("src")).unwrap();
        fs::write(proj.join("src/main.rs"), b"fn main() {}").unwrap();
        let inside_zip = proj.join("bundle.zip");

        let roots = vec![SharedRoot {
            id: "main".into(),
            label: "Main".into(),
            path: dir.path().to_string_lossy().to_string(),
            read_only: false,
        }];

        // First compress directly inside the source folder must finish cleanly without self-inclusion.
        archive_op_with_su(
            &roots,
            dir.path(),
            None,
            ArchiveRequest::Compress {
                sources: vec!["main/project".into()],
                destination_zip: "main/project/bundle.zip".into(),
                exclude_paths: Vec::new(),
                exclude_regex: None,
                overwrite: false,
            },
        )
        .unwrap();
        let listed = list_archive(&inside_zip, "project", false).unwrap();
        assert_eq!(listed.entries.len(), 1);
        assert_eq!(listed.entries[0].name, "src");

        // Second compress with overwrite=false must return AlreadyExists (HTTP 409).
        let err = archive_op_with_su(
            &roots,
            dir.path(),
            None,
            ArchiveRequest::Compress {
                sources: vec!["main/project".into()],
                destination_zip: "main/project/bundle.zip".into(),
                exclude_paths: Vec::new(),
                exclude_regex: None,
                overwrite: false,
            },
        )
        .unwrap_err();
        assert!(matches!(err, MeshError::AlreadyExists(_)), "got {err:?}");

        // Second compress with overwrite=true replaces atomically.
        archive_op_with_su(
            &roots,
            dir.path(),
            None,
            ArchiveRequest::Compress {
                sources: vec!["main/project".into()],
                destination_zip: "main/project/bundle.zip".into(),
                exclude_paths: Vec::new(),
                exclude_regex: None,
                overwrite: true,
            },
        )
        .unwrap();
        assert!(inside_zip.is_file());
        assert!(!proj.join("bundle.zip.meshfiles_tmp").exists());
    }
}
