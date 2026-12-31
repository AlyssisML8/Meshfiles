use std::collections::{HashMap, HashSet};
use std::fs;
use std::io::{BufRead, BufReader, Write};
use std::path::{Path, PathBuf};
use std::process::{Child, ChildStdin, ChildStdout, Command, Stdio};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;
use std::time::{Instant, UNIX_EPOCH};

use nucleo_matcher::pattern::{CaseMatching, Normalization, Pattern};
use nucleo_matcher::{Config, Matcher, Utf32Str};
use regex::RegexBuilder;
use sha2::{Digest, Sha256};

use crate::error::{MeshError, Result};
use crate::indexer::search_entries_with_size;
use crate::security::{is_virtual_kernel_path, load_virtual_mount_points};
use crate::types::{FileEntry, FileKind, MediaCategory, SearchMode, SearchQuery, SearchResponse};

const MAX_STAGE_BYTES: u64 = 256 * 1024 * 1024;
const STAGE_CACHE_LIMIT_BYTES: u64 = 384 * 1024 * 1024;

struct SuSession {
    child: Child,
    stdin: ChildStdin,
    stdout: BufReader<ChildStdout>,
}

/// Persistent `su` shell managed by Rust. Every argument is POSIX single-quoted
/// (`shell_quote`) so special characters can never escape into shell syntax.
pub struct RootSu {
    session: Mutex<Option<SuSession>>,
    seq: AtomicU64,
    stage_dir: PathBuf,
}

impl RootSu {
    pub fn new(state_dir: impl AsRef<Path>) -> Self {
        Self {
            session: Mutex::new(None),
            seq: AtomicU64::new(1),
            stage_dir: state_dir.as_ref().join("root_cache"),
        }
    }

    fn run_script(&self, body: &str) -> Result<Vec<String>> {
        let id = self.seq.fetch_add(1, Ordering::Relaxed);
        let ok_marker = format!("__MESH_OK_{id}__");
        let err_marker = format!("__MESH_ERR_{id}__");
        let payload = format!(
            "{body}\nif [ $? -eq 0 ]; then printf '%s\\n' '{ok_marker}'; else printf '%s\\n' '{err_marker}'; fi\n"
        );
        let mut guard = self.session.lock().map_err(|e| MeshError::Server(e.to_string()))?;
        if guard.is_none() {
            *guard = Some(spawn_su_session()?);
        }
        let res = {
            let sess = guard.as_mut().expect("session present");
            exec_on_session(sess, &payload, &ok_marker, &err_marker)
        };
        if res.is_err() {
            if let Some(mut dead) = guard.take() {
                let _ = dead.child.kill();
                let _ = dead.child.wait();
            }
        }
        res
    }

    pub fn canonicalize(&self, path: &Path, must_exist: bool) -> Result<PathBuf> {
        let raw = path.to_string_lossy();
        if must_exist {
            let q = shell_quote(&raw);
            let lines = self.run_script(&format!(
                "if [ -e {q} ] || [ -L {q} ]; then readlink -f {q}; else false; fi"
            ))?;
            let resolved = lines
                .into_iter()
                .next()
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
                .ok_or_else(|| MeshError::NotFound(raw.to_string()))?;
            return Ok(PathBuf::from(resolved));
        }

        let mut ancestor = path;
        let mut tail = Vec::new();
        while !ancestor.as_os_str().is_empty() {
            let q = shell_quote(&ancestor.to_string_lossy());
            if let Ok(lines) = self.run_script(&format!("if [ -e {q} ]; then readlink -f {q}; else false; fi")) {
                if let Some(base) = lines.into_iter().next().filter(|s| !s.is_empty()) {
                    let mut out = PathBuf::from(base.trim());
                    for seg in tail.into_iter().rev() {
                        out.push(seg);
                    }
                    return Ok(out);
                }
            }
            let Some(name) = ancestor.file_name() else { break };
            tail.push(name.to_os_string());
            ancestor = match ancestor.parent() {
                Some(p) => p,
                None => break,
            };
        }
        Err(MeshError::NotFound(raw.to_string()))
    }

    pub fn list_dir(&self, abs_dir: &Path, virtual_dir: &str, include_hidden: bool) -> Result<Vec<FileEntry>> {
        let q_dir = shell_quote(&abs_dir.to_string_lossy());
        let virtual_kernel = is_virtual_kernel_path(abs_dir);
        let script = format!(
            "d=$(readlink -f {q_dir} 2>/dev/null) || false; \
             if [ -n \"$d\" ] && [ -d \"$d\" ]; then \
               find \"$d\" -maxdepth 1 ! -path \"$d\" -exec stat -c '%f|%s|%Y|%n' {{}} + 2>/dev/null; true; \
             else false; fi"
        );
        let lines = self.run_script(&script)?;
        let ancestor_hidden = virtual_dir.split('/').any(|s| s.starts_with('.'));
        let mut entries = Vec::with_capacity(lines.len());
        let mut symlink_indices: Vec<(usize, String)> = Vec::new();
        for line in lines {
            let Some((mut entry, full_path, is_symlink)) = parse_raw_stat_line(&line, virtual_dir, ancestor_hidden) else {
                continue;
            };
            if !include_hidden && entry.hidden { continue; }
            if virtual_kernel && entry.kind == FileKind::File {
                entry.size_bytes = 0;
            }
            if is_symlink && !virtual_kernel {
                symlink_indices.push((entries.len(), full_path));
            }
            entries.push(entry);
        }
        if !symlink_indices.is_empty() {
            self.resolve_symlink_kinds(&mut entries, &symlink_indices);
        }
        entries.sort_by(|a, b| match (a.kind, b.kind) {
            (FileKind::Directory, FileKind::File) => std::cmp::Ordering::Less,
            (FileKind::File, FileKind::Directory) => std::cmp::Ordering::Greater,
            _ => a.name.to_lowercase().cmp(&b.name.to_lowercase()),
        });
        Ok(entries)
    }

    fn resolve_symlink_kinds(&self, entries: &mut [FileEntry], symlinks: &[(usize, String)]) {
        let mut path_to_idx: HashMap<&str, Vec<usize>> = HashMap::new();
        for (idx, p) in symlinks {
            path_to_idx.entry(p.as_str()).or_default().push(*idx);
        }
        for chunk in symlinks.chunks(150) {
            let mut cmd = String::from("stat -L -c '%f|%n'");
            for (_, p) in chunk {
                cmd.push(' ');
                cmd.push_str(&shell_quote(p));
            }
            cmd.push_str(" 2>/dev/null; true");
            if let Ok(lines) = self.run_script(&cmd) {
                for line in lines {
                    let Some((mode_hex, full_path)) = line.split_once('|') else { continue };
                    let Ok(mode) = u32::from_str_radix(mode_hex.trim(), 16) else { continue };
                    if (mode & 0o170000) == 0o040000 {
                        if let Some(indices) = path_to_idx.get(full_path) {
                            for &idx in indices {
                                entries[idx].kind = FileKind::Directory;
                                entries[idx].mime_type = "inode/directory".to_string();
                                entries[idx].size_bytes = 0;
                            }
                        }
                    }
                }
            }
        }
    }

    /// Live folder search under `abs_dir` for `SearchScope::Folder` inside `root`.
    /// Symlinks are never followed, virtual/duplicate mounts (incl. /proc/mounts) are pruned,
    /// and depth + line counts are hard-capped so loops cannot happen.
    pub fn search_dir(
        &self,
        abs_dir: &Path,
        virtual_dir: &str,
        query: &SearchQuery,
    ) -> Result<SearchResponse> {
        let started = Instant::now();
        let q = query.q.trim().to_string();
        if is_virtual_kernel_path(abs_dir) {
            return Ok(SearchResponse {
                query: q,
                duration_ms: 0,
                total_matches: 0,
                total_size_bytes: 0,
                index_version: 0,
                truncated: false,
                hits: Vec::new(),
            });
        }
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
        let fuzzy = if query.mode == SearchMode::Fuzzy && !q.is_empty() {
            let cm = if query.case_sensitive { CaseMatching::Respect } else { CaseMatching::Ignore };
            Some(Pattern::parse(&q, cm, Normalization::Smart))
        } else {
            None
        };
        let needle_low = q.to_lowercase();
        let exts: Vec<String> = query
            .extensions
            .iter()
            .map(|s| s.trim().trim_start_matches('.').to_ascii_lowercase())
            .filter(|s| !s.is_empty())
            .map(|s| format!(".{s}"))
            .collect();

        let mut prune_paths: Vec<PathBuf> = [
            "/proc", "/sys", "/dev", "/acct", "/config", "/d",
            "/mnt/runtime", "/mnt/user", "/mnt/pass_through",
            "/mnt/androidwritable", "/mnt/installer", "/mnt/full",
            "/storage/self",
        ]
        .iter()
        .map(PathBuf::from)
        .collect();
        prune_paths.extend(load_virtual_mount_points());
        let mut prune_expr = String::from("-name .MeshFilesTrash");
        let mut seen_prune: HashSet<PathBuf> = HashSet::new();
        for p in prune_paths {
            if p != abs_dir && p.starts_with(abs_dir) && seen_prune.insert(p.clone()) {
                prune_expr.push_str(" -o -path ");
                prune_expr.push_str(&shell_quote(&p.to_string_lossy()));
            }
        }

        let q_dir = shell_quote(&abs_dir.to_string_lossy());
        let has_post_filters = query.kind.is_some()
            || query.category.is_some()
            || query.modified_before_ms.is_some()
            || query.modified_after_ms.is_some()
            || query.modified_preset.is_some();
        let fast_empty = q.is_empty() && exts.is_empty() && !has_post_filters;
        let max_depth = query
            .max_depth
            .map(|d| d.saturating_add(1).min(8))
            .unwrap_or_else(|| if abs_dir == Path::new("/") { 3 } else { 6 });
        let line_cap = if fast_empty { 300 } else { 20_000 };
        let find_script = if fast_empty {
            format!(
                "if [ -d {q_dir} ]; then \
                   find {q_dir} -maxdepth 1 ! -path {q_dir} -print 2>/dev/null | head -n {line_cap}; \
                   true; \
                 else false; fi"
            )
        } else {
            format!(
                "if [ -d {q_dir} ]; then \
                   find {q_dir} -maxdepth 1 ! -path {q_dir} -print 2>/dev/null; \
                   find {q_dir} -mindepth 2 -maxdepth {max_depth} \\( {prune_expr} \\) -prune -o -print 2>/dev/null | head -n {line_cap}; \
                   true; \
                 else false; fi"
            )
        };
        let raw_paths = self.run_script(&find_script)?;
        let truncated = !fast_empty && raw_paths.len() >= line_cap;

        let ancestor_hidden = virtual_dir.split('/').any(|s| s.starts_with('.'));
        let mut seen: HashSet<String> = HashSet::new();
        let mut matcher = Matcher::new(Config::DEFAULT);
        let mut char_buf: Vec<char> = Vec::new();
        let mut candidates: Vec<(String, String)> = Vec::new();

        for full in raw_paths {
            let full_trim = full.trim_end_matches(&['\r', '\n'][..]);
            if full_trim.is_empty() || !seen.insert(full_trim.to_string()) {
                continue;
            }
            let full_path = Path::new(full_trim);
            let Ok(rel) = full_path.strip_prefix(abs_dir) else { continue };
            let rel_str = rel.to_string_lossy();
            if rel_str.is_empty() { continue; }
            let hidden = ancestor_hidden || rel_str.split('/').any(|s| s.starts_with('.'));
            if !query.include_hidden && hidden { continue; }

            let name = full_path.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default();
            if name.is_empty() { continue; }
            let name_low = name.to_lowercase();
            if !exts.is_empty() && !exts.iter().any(|e| name_low.ends_with(e.as_str())) {
                continue;
            }
            let name_matches = if q.is_empty() {
                true
            } else {
                match query.mode {
                    SearchMode::Literal => {
                        if query.case_sensitive { name.contains(q.as_str()) } else { name_low.contains(&needle_low) }
                    }
                    SearchMode::Regex => regex.as_ref().expect("compiled").is_match(&name),
                    SearchMode::Fuzzy => {
                        let hay = Utf32Str::new(&name, &mut char_buf);
                        fuzzy.as_ref().expect("built").score(hay, &mut matcher).is_some()
                    }
                }
            };
            if name_matches {
                let vpath = if virtual_dir.is_empty() {
                    rel_str.to_string()
                } else {
                    format!("{virtual_dir}/{rel_str}")
                };
                candidates.push((full_trim.to_string(), vpath));
                let cap = if has_post_filters { 450 } else { query.limit.clamp(1, 200) };
                if candidates.len() >= cap { break; }
            }
        }

        let mut entries: Vec<FileEntry> = Vec::with_capacity(candidates.len());
        let mut vmap: HashMap<String, String> = candidates.iter().cloned().collect();
        let mut symlinks: Vec<(usize, String)> = Vec::new();
        for chunk in candidates.chunks(150) {
            let mut cmd = String::from("stat -c '%f|%s|%Y|%n'");
            for (abs, _) in chunk {
                cmd.push(' ');
                cmd.push_str(&shell_quote(abs));
            }
            cmd.push_str(" 2>/dev/null; true");
            if let Ok(lines) = self.run_script(&cmd) {
                for line in lines {
                    let Some((mut e, full_p, is_sym)) = parse_raw_stat_line(&line, virtual_dir, ancestor_hidden) else {
                        continue;
                    };
                    if let Some(vp) = vmap.remove(full_p.as_str()) {
                        e.path = vp;
                        e.hidden = ancestor_hidden || e.path.split('/').any(|s| s.starts_with('.'));
                    }
                    if is_virtual_kernel_path(Path::new(&full_p)) && e.kind == FileKind::File {
                        e.size_bytes = 0;
                    }
                    if is_sym {
                        symlinks.push((entries.len(), full_p));
                    }
                    entries.push(e);
                }
            }
        }
        if !symlinks.is_empty() {
            self.resolve_symlink_kinds(&mut entries, &symlinks);
        }

        let lower: Vec<String> = entries.iter().map(|e| e.name.to_lowercase()).collect();
        let (res_q, total_matches, total_size_bytes, hits) =
            search_entries_with_size(&entries, &lower, None, query)?;
        Ok(SearchResponse {
            query: res_q,
            duration_ms: started.elapsed().as_millis() as u64,
            total_matches,
            total_size_bytes,
            index_version: 0,
            truncated,
            hits,
        })
    }

    pub fn stat_entry(&self, abs_path: &Path, virtual_path: &str) -> Result<FileEntry> {
        let q = shell_quote(&abs_path.to_string_lossy());
        let follow = !is_virtual_kernel_path(abs_path);
        let script = if follow {
            format!(
                "if [ -e {q} ] || [ -L {q} ]; then \
                   m=$(stat -c '%f|%s|%Y|%n' {q} 2>/dev/null) && \
                   if [ -L {q} ]; then \
                     if [ -d {q} ]; then t='ld'; elif [ -f {q} ]; then t='lf'; else t='lo'; fi; \
                   else t='n'; fi && \
                   printf '%s|%s\\n' \"$t\" \"$m\"; \
                 else false; fi"
            )
        } else {
            format!("stat -c 'n|%f|%s|%Y|%n' {q} 2>/dev/null")
        };
        let lines = self.run_script(&script)?;
        let line = lines.into_iter().next().ok_or_else(|| MeshError::NotFound(virtual_path.into()))?;
        let parent_virtual = virtual_path.rsplit_once('/').map(|(p, _)| p).unwrap_or("");
        let ancestor_hidden = parent_virtual.split('/').any(|s| s.starts_with('.'));
        parse_stat_line(&line, parent_virtual, ancestor_hidden)
            .ok_or_else(|| MeshError::NotFound(virtual_path.into()))
    }

    /// Stages a root-only regular file into app-private `root_cache` (owned by app UID, mode 0600)
    /// so ExoPlayer, Coil, PdfRenderer, HTTP Range streaming, and FileProvider can read it safely.
    pub fn stage_regular_file(&self, abs_path: &Path) -> Result<PathBuf> {
        if is_virtual_kernel_path(abs_path) {
            return Err(MeshError::InvalidPath("virtual kernel files (/proc, /sys, /dev) cannot be opened".into()));
        }
        let q = shell_quote(&abs_path.to_string_lossy());
        let lines = self.run_script(&format!("if [ -f {q} ]; then stat -L -c '%s|%Y' {q}; else false; fi"))?;
        let meta = lines.into_iter().next().ok_or_else(|| MeshError::InvalidPath("not a regular file".into()))?;
        let mut parts = meta.splitn(2, '|');
        let size: u64 = parts.next().and_then(|s| s.trim().parse().ok()).unwrap_or(0);
        let mtime: u64 = parts.next().and_then(|s| s.trim().parse().ok()).unwrap_or(0);
        if size > MAX_STAGE_BYTES {
            return Err(MeshError::InvalidPath("root file exceeds 256 MB staging cap".into()));
        }
        fs::create_dir_all(&self.stage_dir)?;
        let mut hasher = Sha256::new();
        hasher.update(abs_path.to_string_lossy().as_bytes());
        hasher.update(size.to_le_bytes());
        hasher.update(mtime.to_le_bytes());
        let hash = hex::encode(hasher.finalize());
        let ext = abs_path
            .extension()
            .and_then(|e| e.to_str())
            .filter(|e| e.len() <= 10 && e.chars().all(|c| c.is_ascii_alphanumeric()))
            .map(|e| format!(".{e}"))
            .unwrap_or_default();
        let staged = self.stage_dir.join(format!("{hash}{ext}"));
        if staged.is_file() {
            return Ok(staged);
        }
        let tmp = self.stage_dir.join(format!("{hash}.tmp"));
        let q_state = shell_quote(&self.stage_dir.to_string_lossy());
        let q_tmp = shell_quote(&tmp.to_string_lossy());
        let q_dst = shell_quote(&staged.to_string_lossy());
        let cmd = format!(
            "__owner=$(stat -c '%u:%g' {q_state}) && cp -L {q} {q_tmp} && chown \"$__owner\" {q_tmp} && chmod 600 {q_tmp} && mv -f {q_tmp} {q_dst}"
        );
        if let Err(e) = self.run_script(&cmd) {
            let _ = self.run_script(&format!("rm -f {q_tmp}"));
            return Err(e);
        }
        trim_stage_cache(&self.stage_dir, STAGE_CACHE_LIMIT_BYTES);
        Ok(staged)
    }

    pub fn create_dir(&self, abs_path: &Path) -> Result<()> {
        self.run_script(&format!("mkdir -p {}", shell_quote(&abs_path.to_string_lossy()))).map(|_| ())
    }

    pub fn rename(&self, from: &Path, to: &Path) -> Result<()> {
        let qf = shell_quote(&from.to_string_lossy());
        let qt = shell_quote(&to.to_string_lossy());
        let script = format!(
            "if [ -e {qt} ] || [ -L {qt} ]; then a=$(stat -c '%d:%i' {qf} 2>/dev/null); b=$(stat -c '%d:%i' {qt} 2>/dev/null); if [ -n \"$a\" ] && [ \"$a\" = \"$b\" ]; then printf 'same\\n'; else printf 'exists\\n'; fi; else printf 'free\\n'; fi"
        );
        let conflict = self.run_script(&script)?;
        if conflict.first().map(|s| s.as_str()) == Some("exists") {
            return Err(MeshError::AlreadyExists("an item with that name already exists".into()));
        }
        self.run_script(&format!("mv -n {qf} {qt}")).map(|_| ())
    }

    pub fn copy(&self, from: &Path, to: &Path) -> Result<()> {
        self.run_script(&format!(
            "cp -a {} {}",
            shell_quote(&from.to_string_lossy()),
            shell_quote(&to.to_string_lossy())
        ))
        .map(|_| ())
    }

    pub fn remove(&self, abs_path: &Path) -> Result<()> {
        let q = shell_quote(&abs_path.to_string_lossy());
        self.run_script(&format!(
            "if [ -L {q} ] || [ ! -d {q} ]; then rm -f {q}; else rm -rf {q}; fi"
        ))
        .map(|_| ())
    }
}

fn spawn_su_session() -> Result<SuSession> {
    // Enter PID 1's global mount namespace so /data/data shows all apps, not just our isolated view.
    if let Ok(mut sess) = spawn_su_with_args(&["--mount-master"]) {
        if verify_su_ready(&mut sess).is_ok() {
            return Ok(sess);
        }
        let _ = sess.child.kill();
        let _ = sess.child.wait();
    }
    let mut sess = spawn_su_with_args(&[])?;
    let _ = sess
        .stdin
        .write_all(b"if nsenter -t 1 -m true 2>/dev/null; then exec nsenter -t 1 -m sh; fi\n");
    let _ = sess.stdin.flush();
    verify_su_ready(&mut sess)?;
    Ok(sess)
}

fn verify_su_ready(sess: &mut SuSession) -> Result<()> {
    let marker = "__MESH_SU_READY__";
    let script = format!("printf '%s\\n' '{marker}'\n");
    exec_on_session(sess, &script, marker, "__MESH_SU_ERR__").map(|_| ())
}

fn spawn_su_with_args(args: &[&str]) -> Result<SuSession> {
    let mut child = Command::new("su")
        .args(args)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|e| MeshError::Server(format!("Root (su) unavailable: {e}")))?;
    let stdin = child.stdin.take().ok_or_else(|| MeshError::Server("su stdin missing".into()))?;
    let stdout = child.stdout.take().ok_or_else(|| MeshError::Server("su stdout missing".into()))?;
    if let Some(stderr) = child.stderr.take() {
        std::thread::spawn(move || {
            let mut r = BufReader::new(stderr);
            let mut sink = String::new();
            while r.read_line(&mut sink).unwrap_or(0) > 0 { sink.clear(); }
        });
    }
    Ok(SuSession { child, stdin, stdout: BufReader::new(stdout) })
}

fn exec_on_session(sess: &mut SuSession, script: &str, ok_marker: &str, err_marker: &str) -> Result<Vec<String>> {
    sess.stdin.write_all(script.as_bytes()).map_err(|e| MeshError::Server(format!("su write: {e}")))?;
    sess.stdin.flush().map_err(|e| MeshError::Server(format!("su flush: {e}")))?;
    let mut out = Vec::new();
    let mut line = String::new();
    loop {
        line.clear();
        if sess.stdout.read_line(&mut line).map_err(|e| MeshError::Server(format!("su read: {e}")))? == 0 {
            return Err(MeshError::Unauthorized);
        }
        let trimmed = line.trim_end_matches(&['\r', '\n'][..]);
        if trimmed == ok_marker { return Ok(out); }
        if trimmed == err_marker { return Err(MeshError::Server("Root operation failed".into())); }
        out.push(trimmed.to_string());
    }
}

pub(crate) fn shell_quote(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 2);
    out.push('\'');
    for ch in s.chars() {
        if ch == '\'' { out.push_str("'\\''"); } else { out.push(ch); }
    }
    out.push('\'');
    out
}

pub(crate) fn parse_raw_stat_line(
    line: &str,
    virtual_dir: &str,
    ancestor_hidden: bool,
) -> Option<(FileEntry, String, bool)> {
    let mut parts = line.splitn(4, '|');
    let mode_hex = parts.next()?;
    let size_bytes: u64 = parts.next()?.trim().parse().ok()?;
    let mtime_secs: i64 = parts.next()?.trim().parse().ok()?;
    let full_path = parts.next()?;
    let name = Path::new(full_path).file_name()?.to_string_lossy().to_string();
    if name.is_empty() || name == "." || name == ".." {
        return None;
    }
    let mode = u32::from_str_radix(mode_hex.trim(), 16).ok()?;
    let fmt = mode & 0o170000;
    let is_symlink = fmt == 0o120000;
    let is_dir = fmt == 0o040000;
    let kind = if is_dir { FileKind::Directory } else { FileKind::File };
    let mime = if is_dir {
        "inode/directory".to_string()
    } else if fmt == 0o020000 {
        "inode/chardevice".to_string()
    } else if fmt == 0o060000 {
        "inode/blockdevice".to_string()
    } else if fmt == 0o010000 {
        "inode/fifo".to_string()
    } else if fmt == 0o140000 {
        "inode/socket".to_string()
    } else {
        mime_guess::from_path(&name).first_or_octet_stream().to_string()
    };
    let category = MediaCategory::from_name_and_mime(&name, &mime);
    let hidden = name.starts_with('.') || ancestor_hidden;
    let vpath = if virtual_dir.is_empty() {
        name.clone()
    } else {
        format!("{virtual_dir}/{name}")
    };
    let entry = FileEntry {
        name,
        path: vpath,
        kind,
        size_bytes: if is_dir { 0 } else { size_bytes },
        size_known: Some(!is_dir),
        modified_epoch_ms: mtime_secs.saturating_mul(1000),
        mime_type: mime,
        category,
        hidden,
        child_count: None,
        visible_child_count: None,
        total_child_count: None,
    };
    Some((entry, full_path.to_string(), is_symlink))
}

pub(crate) fn parse_stat_line(line: &str, virtual_dir: &str, ancestor_hidden: bool) -> Option<FileEntry> {
    let mut parts = line.splitn(5, '|');
    let link_kind = parts.next()?;
    let mode_hex = parts.next()?;
    let size_bytes: u64 = parts.next()?.trim().parse().ok()?;
    let mtime_secs: i64 = parts.next()?.trim().parse().ok()?;
    let full_path = parts.next()?;
    let name = Path::new(full_path).file_name()?.to_string_lossy().to_string();
    if name.is_empty() || name == "." || name == ".." {
        return None;
    }
    let mode = u32::from_str_radix(mode_hex.trim(), 16).ok()?;
    let fmt = mode & 0o170000;
    let is_dir = match link_kind {
        "ld" => true,
        "lf" | "lo" => false,
        _ => fmt == 0o040000,
    };
    let kind = if is_dir { FileKind::Directory } else { FileKind::File };
    let mime = if is_dir {
        "inode/directory".to_string()
    } else if fmt == 0o020000 {
        "inode/chardevice".to_string()
    } else if fmt == 0o060000 {
        "inode/blockdevice".to_string()
    } else if fmt == 0o010000 {
        "inode/fifo".to_string()
    } else if fmt == 0o140000 {
        "inode/socket".to_string()
    } else {
        mime_guess::from_path(&name).first_or_octet_stream().to_string()
    };
    let category = MediaCategory::from_name_and_mime(&name, &mime);
    let hidden = name.starts_with('.') || ancestor_hidden;
    let vpath = if virtual_dir.is_empty() {
        name.clone()
    } else {
        format!("{virtual_dir}/{name}")
    };
    Some(FileEntry {
        name,
        path: vpath,
        kind,
        size_bytes: if is_dir { 0 } else { size_bytes },
        size_known: Some(!is_dir),
        modified_epoch_ms: mtime_secs.saturating_mul(1000),
        mime_type: mime,
        category,
        hidden,
        child_count: None,
        visible_child_count: None,
        total_child_count: None,
    })
}

fn trim_stage_cache(dir: &Path, limit: u64) {
    let Ok(rd) = fs::read_dir(dir) else { return };
    let mut files: Vec<_> = rd
        .flatten()
        .filter_map(|e| {
            let m = e.metadata().ok()?;
            if !m.is_file() { return None; }
            let t = m.modified().ok().and_then(|x| x.duration_since(UNIX_EPOCH).ok()).map_or(0, |d| d.as_nanos());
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
    fn shell_quote_escapes_single_quotes_and_specials() {
        assert_eq!(shell_quote("/data/a b/c'd$e;rm -rf /"), "'/data/a b/c'\\''d$e;rm -rf /'");
    }

    #[test]
    fn parse_stat_line_handles_dirs_symlinks_and_pipes() {
        let dir = parse_stat_line("ld|a1ff|4|1700000000|/sdcard", "root", false).unwrap();
        assert_eq!(dir.kind, FileKind::Directory);
        assert_eq!(dir.path, "root/sdcard");
        let pipe_name = parse_stat_line("n|81a4|42|1700000000|/data/a|b.txt", "root/data", false).unwrap();
        assert_eq!(pipe_name.name, "a|b.txt");
        assert_eq!(pipe_name.size_bytes, 42);
    }
}
