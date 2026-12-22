//! Where updates come from: shared definitions, OpenLauncher releases, and git clones.
//!
//! The repository is fixed in code on purpose, so nothing in `config.json` can redirect updates to an untrusted one.
//! No branch name is: branches get merged and deleted while installs live on.
//! - Definitions come from the repository's default branch, whatever it is called.
//! - Releases are found by their tag. An install follows its own major version, which comes from the build.
//! - A git clone follows the branch it is on; if GitHub no longer has it, the default branch.
//!
//! Replacing the running install with a release is in [`crate::self_update`].

use std::collections::HashSet;
use std::env;
use std::fs;
use std::io::{Cursor, Read};
use std::path::{Component, Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::{Mutex, OnceLock};
use std::time::Duration;

use anyhow::{anyhow, bail, Context, Result};
use chrono::Local;
use regex::Regex;
use serde::Serialize;
use serde_json::Value;
use walkdir::WalkDir;
use zip::ZipArchive;

use crate::config::{self, Paths};
use crate::esys::NO_WINDOW;
use crate::manifest::{self, Manifest};

/// Repository that all definitions and launcher updates come from (fixed in code).
pub const UPDATE_REPO: &str = "shamair28/OpenCAFDMap";

/// What GitHub calls the newest commit of the default branch.
const DEFAULT_BRANCH: &str = "HEAD";

/// Major version whose releases this build follows: its own.
pub const CHANNEL: u32 = parse_major(env!("CARGO_PKG_VERSION_MAJOR"));

const fn parse_major(digits: &str) -> u32 {
    let digits = digits.as_bytes();
    let (mut i, mut n) = (0, 0);
    while i < digits.len() {
        n = n * 10 + (digits[i] - b'0') as u32;
        i += 1;
    }
    n
}

/// Everything OpenLauncher releases (v2 - v4) put in the install folder, lower-case. Replacing an install removes
/// these and nothing else: the folder can hold the user's own files too. `installer/build_release.py` refuses to
/// release a file or folder that isn't listed here.
const PROGRAM_ENTRIES: &[&str] = &[
    "__pycache__",
    "assets",
    "config.example.json",
    "contributing.md",
    "data",
    "definitions",
    "definitions.json",
    "docs",
    "esys",
    "lib",
    "license",
    "names",
    "ocm",
    "openlauncher.bat",
    "openlauncher.exe",
    "openlauncher.py",
    "readme.md",
    "start-esys-opencafdmap.bat",
    "tests",
    "third-party-licenses.txt",
    "version",
];

/// Is `name` (at the top of the install folder) a file or folder that comes with OpenLauncher?
pub(crate) fn is_program_entry(name: &str) -> bool {
    PROGRAM_ENTRIES.contains(&name.to_ascii_lowercase().as_str())
}

/// A file that only a source tree of this launcher has.
const LAUNCHER_SOURCE: &str = "crates/openlauncher/Cargo.toml";

/// Maximum accepted definitions zip archive size (300 MiB).
pub const MAX_ZIP: usize = 300 * 1024 * 1024;

/// HTTP User-Agent sent to GitHub.
pub const USER_AGENT: &str = "OpenCAFDMap-updater";

/// One dot-separated component of a pre-release version suffix.
///
/// Numeric parts sort before non-numeric strings (`PrePart::Num` < `PrePart::Str`),
/// matching `ocm/updater.py::vtuple`.
#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord)]
pub enum PrePart {
    Num(u64),
    Str(String),
}

/// Comparable version key matching `ocm/updater.py::vtuple`:
/// `'2.3.3' < '3.0.0-beta.1' < '3.0.0-beta.2' < '3.0.0'`.
/// Unreadable versions sort lowest (`core: [0], is_release: true, pre: []`).
#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord)]
pub struct VersionKey {
    pub core: Vec<u64>,
    /// `false` for pre-releases (`0`), `true` for final releases (`1`).
    pub is_release: bool,
    pub pre: Vec<PrePart>,
}

/// Parse a version string into a [`VersionKey`] with exact `ocm/updater.py::vtuple` ordering.
pub fn vtuple(v: &str) -> VersionKey {
    let trimmed = v.trim().trim_start_matches('v');
    let (core_str, pre_opt) = match trimmed.split_once('-') {
        Some((c, p)) => (c, Some(p)),
        None => (trimmed, None),
    };
    let mut core = Vec::new();
    for part in core_str.split('.') {
        match part.parse::<u64>() {
            Ok(n) => core.push(n),
            Err(_) => {
                return VersionKey {
                    core: vec![0],
                    is_release: true,
                    pre: Vec::new(),
                };
            }
        }
    }
    match pre_opt {
        None | Some("") => VersionKey {
            core,
            is_release: true,
            pre: Vec::new(),
        },
        Some(pre_str) => {
            let pre = pre_str
                .split('.')
                .map(|p| {
                    if !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit()) {
                        if let Ok(n) = p.parse::<u64>() {
                            return PrePart::Num(n);
                        }
                    }
                    PrePart::Str(p.to_string())
                })
                .collect();
            VersionKey {
                core,
                is_release: false,
                pre,
            }
        }
    }
}

/// Return `true` iff `tag` matches `^v\d+\.\d+\.\d+(-[0-9A-Za-z]+(\.[0-9A-Za-z]+)*)?$`.
///
/// Rejects 4-part side builds like `v3.0.1.1` and shell metacharacters.
pub fn is_valid_tag(tag: &str) -> bool {
    static TAG_RE: OnceLock<Regex> = OnceLock::new();
    let re = TAG_RE.get_or_init(|| {
        Regex::new(r"^v\d+\.\d+\.\d+(-[0-9A-Za-z]+(\.[0-9A-Za-z]+)*)?$").unwrap()
    });
    re.is_match(tag)
}

/// Test builds only (`--features test-update-server`): every download goes to `OCM_TEST_UPDATE_SERVER` instead, e.g.
/// `https://github.com/x` to `http://127.0.0.1:8000/github.com/x`. Release builds don't have this.
#[cfg(feature = "test-update-server")]
fn address(url: &str) -> String {
    match env::var("OCM_TEST_UPDATE_SERVER") {
        Ok(server) => url.replacen("https:/", &server, 1),
        Err(_) => url.to_string(),
    }
}

#[cfg(not(feature = "test-update-server"))]
fn address(url: &str) -> &str {
    url
}

/// HTTP GET with a hard size limit. Gives up when nothing arrives for `stall_secs`; a slow download may take longer.
pub(crate) fn http_get(url: &str, limit: usize, stall_secs: u64) -> Result<Vec<u8>> {
    let agent = ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(30))
        .timeout_read(Duration::from_secs(stall_secs))
        .timeout_write(Duration::from_secs(30))
        .build();
    let resp = match agent.get(&address(url)).set("User-Agent", USER_AGENT).call() {
        Ok(r) => r,
        Err(ureq::Error::Status(code, _)) => bail!("{url}: HTTP {code}"),
        Err(ureq::Error::Transport(e)) => bail!("can't reach GitHub ({e})"),
    };
    let mut buf = Vec::new();
    resp.into_reader()
        .take((limit as u64).saturating_add(1))
        .read_to_end(&mut buf)
        .map_err(|e| anyhow!("can't reach GitHub ({e})"))?;
    if buf.len() > limit {
        bail!("{url}: download larger than expected");
    }
    Ok(buf)
}

/// Find `git` on `PATH`, if available.
pub fn which_git() -> Option<PathBuf> {
    let path_var = env::var_os("PATH")?;
    let candidates: &[&str] = if cfg!(windows) {
        &["git.exe", "git.cmd", "git.bat"]
    } else {
        &["git"]
    };
    for dir in env::split_paths(&path_var) {
        for name in candidates {
            let p = dir.join(name);
            if p.is_file() {
                return Some(p);
            }
        }
    }
    None
}

// ------------------------------------------------------------------ definitions updater

/// Load the currently installed `definitions.json` from `root`.
pub fn installed_manifest(root: &Path) -> Manifest {
    manifest::load(&root.join("definitions.json"))
}

/// The published `definitions.json`: from the default branch, or for a git clone from the branch it follows.
pub fn fetch_latest_manifest(root: &Path) -> Result<Manifest> {
    if updates_with_git(root) {
        let s = git_state(root)?;
        let raw = git_cmd(root, &["show", &format!("origin/{}:definitions.json", s.target)])?;
        return parse_manifest_bytes(&raw.stdout);
    }
    let url = format!("https://raw.githubusercontent.com/{UPDATE_REPO}/{DEFAULT_BRANCH}/definitions.json");
    parse_manifest_bytes(&http_get(&url, 20 * 1024 * 1024, 30)?)
}

fn parse_manifest_bytes(raw: &[u8]) -> Result<Manifest> {
    let val: Value = serde_json::from_slice(raw)
        .map_err(|_| anyhow!("the published definitions.json is not valid"))?;
    let obj = val
        .as_object()
        .ok_or_else(|| anyhow!("the published definitions.json is not valid"))?;
    if !obj.get("version").map(|v| v.is_string()).unwrap_or(false)
        || !obj.get("files").map(|v| v.is_object()).unwrap_or(false)
    {
        bail!("the published definitions.json is not valid");
    }
    serde_json::from_value(val)
        .map_err(|_| anyhow!("the published definitions.json is not valid"))
}

/// Check installed vs published definitions version.
/// Returns `(installed_version, available_version, update_available)`.
pub fn check_definitions(root: &Path) -> Result<(String, String, bool)> {
    let cur = installed_manifest(root);
    let new = fetch_latest_manifest(root)?;
    let avail = vtuple(&new.version) > vtuple(&cur.version);
    Ok((cur.version, new.version, avail))
}

/// Return shared files under `names/`, `definitions/`, `data/` modified or added locally
/// relative to the installed `definitions.json`.
pub fn local_changes(root: &Path) -> Result<Vec<String>> {
    let have = installed_manifest(root).files;
    let scanned = manifest::scan(root)?;
    let mut changed = Vec::new();
    for (p, h) in scanned {
        if have.get(&p) != Some(&h) {
            changed.push(p);
        }
    }
    Ok(changed)
}

/// Copy locally modified/added shared files into `<workspace>/backups/<kind>-<stamp>`.
pub fn backup_local_changes(
    root: &Path,
    workspace: &Path,
    changed: &[String],
    kind: &str,
    stamp: Option<&str>,
) -> Result<PathBuf> {
    let owned_stamp;
    let stamp = match stamp {
        Some(s) if !s.is_empty() => s,
        _ => {
            owned_stamp = Local::now().format("%Y%m%d-%H%M%S").to_string();
            &owned_stamp
        }
    };
    let bdir = workspace.join("backups").join(format!("{kind}-{stamp}"));
    for rel in changed {
        let mut src = root.to_path_buf();
        let mut dst = bdir.clone();
        for seg in rel.split('/') {
            src.push(seg);
            dst.push(seg);
        }
        if let Some(parent) = dst.parent() {
            fs::create_dir_all(parent)?;
        }
        fs::copy(&src, &dst)
            .with_context(|| format!("failed to back up {} to {}", src.display(), dst.display()))?;
    }
    Ok(bdir)
}

/// Return `true` iff `rel` is a safe manifest path under `names/`, `definitions/`, or `data/`.
pub fn is_safe_manifest_path(rel: &str) -> bool {
    if rel.is_empty() || rel.starts_with('/') || rel.contains(':') || rel.contains('\\') {
        return false;
    }
    let parts: Vec<&str> = rel.split('/').collect();
    parts
        .first()
        .map(|first| manifest::FOLDERS.contains(first))
        .unwrap_or(false)
        && !parts.contains(&"..")
        && !parts.contains(&"")
}

fn serialize_manifest_pretty(m: &Manifest) -> Result<String> {
    let mut buf = Vec::new();
    let formatter = serde_json::ser::PrettyFormatter::with_indent(b" ");
    let mut ser = serde_json::Serializer::with_formatter(&mut buf, formatter);
    m.serialize(&mut ser)?;
    buf.push(b'\n');
    Ok(String::from_utf8(buf)?)
}

fn move_dir(src: &Path, dst: &Path) -> Result<()> {
    if let Some(parent) = dst.parent() {
        fs::create_dir_all(parent)?;
    }
    if fs::rename(src, dst).is_ok() {
        return Ok(());
    }
    // Cross-volume fallback (e.g. workspace on D:\ and install root on C:\).
    for entry in WalkDir::new(src) {
        let entry = entry?;
        let rel = entry.path().strip_prefix(src)?;
        let target = dst.join(rel);
        if entry.file_type().is_dir() {
            fs::create_dir_all(&target)?;
        } else {
            if let Some(parent) = target.parent() {
                fs::create_dir_all(parent)?;
            }
            fs::copy(entry.path(), &target)?;
        }
    }
    fs::remove_dir_all(src)?;
    Ok(())
}

/// Verify and apply a downloaded definitions branch zip archive to `paths.root`.
///
/// Extracts and verifies every SHA-256 into `workspace/updates/stage-<stamp>` before touching
/// `root`, backs up local edits, swaps `names/`, `definitions/`, `data/` via `previous-<stamp>`,
/// and writes `definitions.json`.
pub(crate) fn apply_definitions_zip(
    paths: &Paths,
    zdata: &[u8],
    cur_v: &str,
    mut out: impl FnMut(&str),
) -> Result<String> {
    let mut z =
        ZipArchive::new(Cursor::new(zdata)).context("downloaded definitions archive is not a zip")?;
    let prefix = if !z.is_empty() {
        let first = z.by_index(0)?.name().to_string();
        first
            .split('/')
            .next()
            .map(|p| format!("{p}/"))
            .unwrap_or_default()
    } else {
        String::new()
    };

    let man_bytes = {
        let man_name = format!("{prefix}definitions.json");
        let mut entry = z
            .by_name(&man_name)
            .map_err(|_| anyhow!("downloaded archive has no definitions.json"))?;
        let mut buf = Vec::new();
        entry.read_to_end(&mut buf)?;
        buf
    };
    let man = parse_manifest_bytes(&man_bytes)?;

    for rel in man.files.keys() {
        if !is_safe_manifest_path(rel) {
            bail!("refusing unexpected path in manifest: {rel}");
        }
    }

    let stamp = Local::now().format("%Y%m%d-%H%M%S").to_string();
    let stage = paths
        .workspace
        .join("updates")
        .join(format!("stage-{stamp}"));
    let _ = fs::remove_dir_all(&stage);

    let stage_result: Result<()> = (|| {
        for (rel, expected_hash) in &man.files {
            let entry_name = format!("{prefix}{rel}");
            let mut data = Vec::new();
            {
                let mut entry = z.by_name(&entry_name).map_err(|_| {
                    anyhow!("{rel} listed in the manifest but missing from the download")
                })?;
                entry.read_to_end(&mut data)?;
            }
            let actual = manifest::sha256_bytes(&data);
            if actual != *expected_hash {
                bail!("{rel}: checksum mismatch - download corrupted, nothing was changed");
            }
            let mut dst = stage.clone();
            for seg in rel.split('/') {
                dst.push(seg);
            }
            if let Some(parent) = dst.parent() {
                fs::create_dir_all(parent)?;
            }
            fs::write(&dst, &data)?;
        }
        Ok(())
    })();

    if let Err(e) = stage_result {
        let _ = fs::remove_dir_all(&stage);
        return Err(e);
    }

    let changed = local_changes(&paths.root)?;
    if !changed.is_empty() {
        let bdir = backup_local_changes(
            &paths.root,
            &paths.workspace,
            &changed,
            "definitions",
            Some(&stamp),
        )?;
        out(&format!(
            "Your {} edited/added file(s) were backed up to {}",
            changed.len(),
            bdir.display()
        ));
    }

    let old = paths
        .workspace
        .join("updates")
        .join(format!("previous-{stamp}"));
    fs::create_dir_all(&old)?;
    for folder in manifest::FOLDERS {
        let cur_dir = paths.root.join(folder);
        let new_dir = stage.join(folder);
        if cur_dir.is_dir() {
            move_dir(&cur_dir, &old.join(folder))?;
        }
        if new_dir.is_dir() {
            move_dir(&new_dir, &cur_dir)?;
        } else {
            fs::create_dir_all(&cur_dir)?;
        }
    }

    let manifest_text = serialize_manifest_pretty(&man)?;
    fs::write(paths.root.join("definitions.json"), manifest_text)?;
    let _ = fs::remove_dir_all(&stage);
    out(&format!(
        "Definitions updated {cur_v} -> {} ({} files). Previous files kept in {}",
        man.version,
        man.files.len(),
        old.display()
    ));
    Ok(man.version)
}

/// Download, verify, and install the latest definitions.
/// Returns `Ok(Some(new_version))` if updated, or `Ok(None)` if already up to date.
pub fn update_definitions(paths: &Paths, mut out: impl FnMut(&str)) -> Result<Option<String>> {
    let (cur_v, new_v, avail) = check_definitions(&paths.root)?;
    if !avail {
        out(&format!("Definitions {cur_v} are up to date."));
        return Ok(None);
    }
    if updates_with_git(&paths.root) {
        let target = git_target(&paths.root)?;
        out(&format!("This install is a git clone: git pull --ff-only origin {target}"));
        let output = git_cmd(&paths.root, &["pull", "--ff-only", "origin", &target])?;
        let combined = format!(
            "{}{}",
            String::from_utf8_lossy(&output.stdout),
            String::from_utf8_lossy(&output.stderr)
        );
        out(combined.trim());
        if !output.status.success() {
            bail!("git pull failed (local commits or changes?) - resolve it in git, then retry");
        }
        return Ok(Some(installed_manifest(&paths.root).version));
    }

    out(&format!("Downloading definitions {new_v} from github.com/{UPDATE_REPO} ..."));
    let url = format!("https://codeload.github.com/{UPDATE_REPO}/zip/{DEFAULT_BRANCH}");
    let zdata = http_get(&url, MAX_ZIP, 60)?;
    let ver = apply_definitions_zip(paths, &zdata, &cur_v, out)?;
    Ok(Some(ver))
}

// ------------------------------------------------------------------ launcher (code) updates

/// Return `true` if `root` is a git clone (contains a `.git` directory).
pub fn is_git_clone(root: &Path) -> bool {
    root.join(".git").is_dir()
}

/// Is this a git clone that git can update?
fn updates_with_git(root: &Path) -> bool {
    is_git_clone(root) && which_git().is_some()
}

/// Return the installed release version from `<root>/VERSION`, or `None` for a source checkout.
pub fn launcher_installed(root: &Path) -> Option<String> {
    let v = config::app_version(root);
    if v.is_empty() {
        None
    } else {
        Some(v)
    }
}

fn norm_path_case_folded(p: &Path) -> String {
    let abs = if p.is_absolute() {
        p.to_path_buf()
    } else if let Ok(cwd) = env::current_dir() {
        cwd.join(p)
    } else {
        p.to_path_buf()
    };
    let mut parts: Vec<String> = Vec::new();
    let mut prefix_part = String::new();
    let mut has_root = false;
    for comp in abs.components() {
        match comp {
            Component::Prefix(pr) => {
                prefix_part = pr.as_os_str().to_string_lossy().to_ascii_lowercase();
            }
            Component::RootDir => has_root = true,
            Component::CurDir => {}
            Component::ParentDir => {
                parts.pop();
            }
            Component::Normal(s) => {
                parts.push(s.to_string_lossy().to_ascii_lowercase());
            }
        }
    }
    let mut out = prefix_part;
    if has_root {
        out.push(std::path::MAIN_SEPARATOR);
    }
    out.push_str(&parts.join(&std::path::MAIN_SEPARATOR.to_string()));
    out
}

/// Return a human-readable reason why this install cannot be updated from inside OpenLauncher,
/// or `None` if it can be updated.
pub fn launcher_blocker(paths: &Paths) -> Option<String> {
    if is_git_clone(&paths.root) {
        return if which_git().is_some() {
            None
        } else {
            Some("this is a git clone, but git isn't on PATH".to_string())
        };
    }
    if launcher_installed(&paths.root).is_none() {
        return Some(
            "source checkout without a VERSION file: install a release to get launcher updates"
                .to_string(),
        );
    }
    if let Ok(exe) = env::current_exe() {
        let name = exe.file_name().unwrap_or_default().to_string_lossy();
        if exe.parent().is_some_and(|p| norm_path_case_folded(p) == norm_path_case_folded(&paths.root))
            && !name.eq_ignore_ascii_case("OpenLauncher.exe")
        {
            return Some(format!("this program was renamed to {name}: name it OpenLauncher.exe again first"));
        }
    }
    let ws = norm_path_case_folded(&paths.workspace);
    let root = norm_path_case_folded(&paths.root);
    let inside = ws.strip_prefix(root.trim_end_matches(std::path::MAIN_SEPARATOR));
    if let Some(inside) = inside.and_then(|r| r.strip_prefix(std::path::MAIN_SEPARATOR)) {
        let top = inside.split(std::path::MAIN_SEPARATOR).next().unwrap_or("");
        if is_program_entry(top) || top == crate::self_update::WORK_DIR {
            return Some(format!(
                "your workspace ({ws}) is inside OpenLauncher's own '{top}' folder, which an update replaces. Move it (Workspace setting) first"
            ));
        }
    }
    None
}

/// Release channel selectable in the interactive Updater window.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ReleaseChannel {
    Stable,
    PreRelease,
    Source,
}

/// One downloadable asset attached to a GitHub release.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReleaseAsset {
    pub name: String,
    pub download_url: String,
    pub size: u64,
}

/// Rich GitHub release metadata displayed in the Updater window.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReleaseInfo {
    pub tag_name: String,
    pub name: String,
    pub prerelease: bool,
    pub published_at: String,
    pub html_url: String,
    pub body: String,
    pub assets: Vec<ReleaseAsset>,
}

impl ReleaseInfo {
    /// Short `YYYY-MM-DD` date extracted from `published_at`.
    pub fn published_date(&self) -> &str {
        self.published_at.get(..10).unwrap_or(&self.published_at)
    }

    /// Find an attached asset by exact filename (case-insensitive).
    pub fn find_asset(&self, name: &str) -> Option<&ReleaseAsset> {
        self.assets
            .iter()
            .find(|a| a.name.eq_ignore_ascii_case(name))
    }
}

/// Parse GitHub's `/releases` JSON payload into rich [`ReleaseInfo`] records (skipping drafts,
/// keeping valid release tags, sorted newest first by [`vtuple`]).
pub fn parse_release_infos(json: &Value) -> Result<Vec<ReleaseInfo>> {
    let arr = json
        .as_array()
        .ok_or_else(|| anyhow!("GitHub's release list was not understood"))?;
    let mut out = Vec::new();
    for item in arr {
        let obj = item
            .as_object()
            .ok_or_else(|| anyhow!("GitHub's release list was not understood"))?;
        if obj.get("draft").and_then(Value::as_bool).unwrap_or(false) {
            continue;
        }
        let tag = obj
            .get("tag_name")
            .and_then(Value::as_str)
            .ok_or_else(|| anyhow!("GitHub's release list was not understood"))?;
        if !is_valid_tag(tag) {
            continue;
        }
        let prerelease = obj
            .get("prerelease")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        let name = obj
            .get("name")
            .and_then(Value::as_str)
            .filter(|s| !s.trim().is_empty())
            .unwrap_or(tag)
            .to_string();
        let published_at = obj
            .get("published_at")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string();
        let html_url = obj
            .get("html_url")
            .and_then(Value::as_str)
            .map(String::from)
            .unwrap_or_else(|| {
                format!("https://github.com/{UPDATE_REPO}/releases/tag/{tag}")
            });
        let body = obj
            .get("body")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string();
        let mut assets = Vec::new();
        if let Some(a_arr) = obj.get("assets").and_then(Value::as_array) {
            for a in a_arr {
                if let Some(a_obj) = a.as_object() {
                    if let (Some(aname), Some(url)) = (
                        a_obj.get("name").and_then(Value::as_str),
                        a_obj.get("browser_download_url").and_then(Value::as_str),
                    ) {
                        let size = a_obj.get("size").and_then(Value::as_u64).unwrap_or(0);
                        assets.push(ReleaseAsset {
                            name: aname.to_string(),
                            download_url: url.to_string(),
                            size,
                        });
                    }
                }
            }
        }
        out.push(ReleaseInfo {
            tag_name: tag.to_string(),
            name,
            prerelease,
            published_at,
            html_url,
            body,
            assets,
        });
    }
    out.sort_by(|a, b| vtuple(&b.tag_name).cmp(&vtuple(&a.tag_name)));
    Ok(out)
}

/// Fetch the newest 100 published releases from GitHub as rich [`ReleaseInfo`] records.
pub fn fetch_release_infos() -> Result<Vec<ReleaseInfo>> {
    let url = format!("https://api.github.com/repos/{UPDATE_REPO}/releases?per_page=100");
    let raw = http_get(&url, 8 * 1024 * 1024, 30)?;
    let val: Value = serde_json::from_slice(&raw)
        .map_err(|_| anyhow!("GitHub's release list was not understood"))?;
    parse_release_infos(&val)
}

/// Filter fetched releases to either Stable (`prerelease == false`) or Pre-Release (`prerelease == true`),
/// sorted newest first by [`vtuple`].
pub fn filter_releases_by_channel(rels: &[ReleaseInfo], prerelease: bool) -> Vec<ReleaseInfo> {
    let mut out: Vec<ReleaseInfo> = rels
        .iter()
        .filter(|r| r.prerelease == prerelease)
        .cloned()
        .collect();
    out.sort_by(|a, b| vtuple(&b.tag_name).cmp(&vtuple(&a.tag_name)));
    out
}

/// Open a release zip, refusing any path that would end up outside the folder it is extracted to.
fn open_release_zip(zdata: &[u8]) -> Result<ZipArchive<Cursor<&[u8]>>> {
    let mut z = ZipArchive::new(Cursor::new(zdata)).context("downloaded release archive is not a valid zip")?;
    for i in 0..z.len() {
        let entry = z.by_index(i)?;
        let raw_name = entry.name();
        let escapes = Path::new(raw_name)
            .components()
            .any(|c| matches!(c, Component::ParentDir | Component::Prefix(_) | Component::RootDir));
        if escapes || raw_name.starts_with(['/', '\\']) || raw_name.contains(':') {
            bail!("refusing unsafe path in release archive: {raw_name}");
        }
    }
    Ok(z)
}

/// Extract a release zip into `target_dir`, leaving out `workspace/` and `config.json`: those are the user's.
/// Returns the number of files.
pub(crate) fn unzip_release(zdata: &[u8], target_dir: &Path) -> Result<usize> {
    let mut z = open_release_zip(zdata)?;
    fs::create_dir_all(target_dir)?;
    let mut extracted = 0usize;
    for i in 0..z.len() {
        let mut entry = z.by_index(i)?;
        let rel = entry.name().replace('\\', "/");
        let top = rel.split('/').next().unwrap_or("").to_ascii_lowercase();
        if top == "workspace" || top == "config.json" {
            continue;
        }
        let mut dst = target_dir.to_path_buf();
        for seg in rel.split('/').filter(|s| !s.is_empty()) {
            dst.push(seg);
        }
        if entry.is_dir() || rel.ends_with('/') {
            fs::create_dir_all(&dst)?;
        } else {
            if let Some(parent) = dst.parent() {
                fs::create_dir_all(parent)?;
            }
            let mut data = Vec::new();
            entry.read_to_end(&mut data)?;
            fs::write(&dst, &data)?;
            extracted += 1;
        }
    }
    Ok(extracted)
}

/// Extract a release zip into a folder the user chose.
///
/// Refuses a git clone, and keeps any `workspace/` folder and `config.json` already there. In a folder that already has
/// OpenLauncher, the old program files ([`PROGRAM_ENTRIES`]) are removed first; anything else in there is left alone.
pub fn extract_release_zip_to_dir(zdata: &[u8], target_dir: &Path, mut out: impl FnMut(&str)) -> Result<()> {
    refuse_git_clone(target_dir)?;
    open_release_zip(zdata)?; // before anything is removed
    let is_upgrade = target_dir.join("openlauncher.py").exists() || target_dir.join("OpenLauncher.exe").exists();
    if is_upgrade {
        for entry in fs::read_dir(target_dir)? {
            let entry = entry?;
            if !is_program_entry(&entry.file_name().to_string_lossy()) {
                continue;
            }
            let p = entry.path();
            if p.is_dir() {
                fs::remove_dir_all(&p)?;
            } else {
                fs::remove_file(&p)?;
            }
        }
    }
    let extracted = unzip_release(zdata, target_dir)?;
    out(&format!("Extracted {extracted} file(s) to {}", target_dir.display()));
    Ok(())
}

fn refuse_git_clone(dir: &Path) -> Result<()> {
    if dir.join(".git").exists() {
        bail!("{} is a git clone - pick a separate folder, or update the clone with git.", dir.display());
    }
    Ok(())
}

/// Compare a download with the contents of its `.sha256` file.
fn verify_sha256(data: &[u8], sha256_file: &str) -> Result<()> {
    let want = sha256_file.split_whitespace().next().unwrap_or("").to_ascii_lowercase();
    let got = manifest::sha256_bytes(data);
    if got != want {
        bail!("the download is damaged (checksum {got}, expected {want}) - nothing was changed");
    }
    Ok(())
}

/// Download the `OpenCAFDMap.zip` of a release and check it against the checksum published with it.
pub(crate) fn download_release(tag: &str, mut out: impl FnMut(&str)) -> Result<Vec<u8>> {
    if !is_valid_tag(tag) {
        bail!("not a release tag: {tag}");
    }
    let url = format!("https://github.com/{UPDATE_REPO}/releases/download/{tag}/OpenCAFDMap.zip");
    let sha = http_get(&format!("{url}.sha256"), 16 * 1024, 30)?;
    out(&format!("Downloading OpenLauncher {tag} from github.com/{UPDATE_REPO} ..."));
    let zdata = http_get(&url, MAX_ZIP, 60)?;
    verify_sha256(&zdata, &String::from_utf8_lossy(&sha))?;
    out(&format!("Checksum OK ({:.1} MB)", zdata.len() as f64 / (1024.0 * 1024.0)));
    Ok(zdata)
}

/// Download a release and extract it into `target_dir`, which can't be the folder this OpenLauncher runs from
/// (`running_root`): its files are in use, so [`crate::self_update`] has to do that.
pub fn download_and_extract_release(
    tag: &str,
    target_dir: &Path,
    running_root: &Path,
    mut out: impl FnMut(&str),
) -> Result<()> {
    if norm_path_case_folded(target_dir) == norm_path_case_folded(running_root) {
        bail!("{} is the folder this OpenLauncher runs from - pick another one.", target_dir.display());
    }
    refuse_git_clone(target_dir)?;
    let zdata = download_release(tag, &mut out)?;
    extract_release_zip_to_dir(&zdata, target_dir, &mut out)
}

/// Parse GitHub's `/releases` JSON payload into `Vec<(tag_name, prerelease)>`, skipping drafts
/// and rejecting non-array payloads or invalid tags (including 4-part side builds).
pub fn parse_releases(json: &Value) -> Result<Vec<(String, bool)>> {
    let arr = json
        .as_array()
        .ok_or_else(|| anyhow!("GitHub's release list was not understood"))?;
    let mut out = Vec::new();
    for item in arr {
        let obj = item
            .as_object()
            .ok_or_else(|| anyhow!("GitHub's release list was not understood"))?;
        if obj.get("draft").and_then(Value::as_bool).unwrap_or(false) {
            continue;
        }
        let tag = obj
            .get("tag_name")
            .and_then(Value::as_str)
            .ok_or_else(|| anyhow!("GitHub's release list was not understood"))?;
        let prerelease = obj
            .get("prerelease")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        if is_valid_tag(tag) {
            out.push((tag.to_string(), prerelease));
        }
    }
    Ok(out)
}

/// Fetch the newest 100 published releases from GitHub and parse them via [`parse_releases`].
pub fn fetch_releases() -> Result<Vec<(String, bool)>> {
    let url = format!("https://api.github.com/repos/{UPDATE_REPO}/releases?per_page=100");
    let raw = http_get(&url, 8 * 1024 * 1024, 30)?;
    let val: Value = serde_json::from_slice(&raw)
        .map_err(|_| anyhow!("GitHub's release list was not understood"))?;
    parse_releases(&val)
}

/// Newest release of a major version as `'3.0.1'`, or with `prerelease == true` its newest
/// pre-release (`'3.1.0-rc.1'`); `None` if there is none.
pub fn newest(major: u32, prerelease: bool, rels: &[(String, bool)]) -> Option<String> {
    let prefix = format!("v{major}.");
    rels.iter()
        .filter(|(t, p)| *p == prerelease && t.starts_with(&prefix))
        .map(|(t, _)| t.as_str())
        .max_by_key(|t| vtuple(t))
        .map(|t| t.trim_start_matches('v').to_string())
}

/// Newest stable release for `channel` (e.g. `3`), or `None` before the first one.
pub fn launcher_latest_for(channel: u32, rels: &[(String, bool)]) -> Option<String> {
    newest(channel, false, rels)
}

/// Newest preview (GitHub pre-release) for `channel`, or `None` if there is none.
pub fn preview_latest_for(channel: u32, rels: &[(String, bool)]) -> Option<String> {
    newest(channel, true, rels)
}

/// Return `true` if `root` runs a preview: a pre-release version such as `4.0.0-beta.1`.
pub fn is_preview(root: &Path) -> bool {
    launcher_installed(root)
        .unwrap_or_else(|| env!("CARGO_PKG_VERSION").to_string())
        .contains('-')
}

/// Pure channel check helper: `(installed, newest_for_this_install, update_available)`.
pub fn launcher_check_core(
    cur: Option<String>,
    preview: bool,
    channel: u32,
    rels: &[(String, bool)],
) -> (Option<String>, Option<String>, bool) {
    let mut found = Vec::new();
    if let Some(v) = launcher_latest_for(channel, rels) {
        found.push(v);
    }
    if preview {
        if let Some(v) = preview_latest_for(channel, rels) {
            found.push(v);
        }
    }
    let new = found.into_iter().max_by_key(|v| vtuple(v));
    let avail = match (&cur, &new) {
        (Some(c), Some(n)) => vtuple(n) > vtuple(c),
        _ => false,
    };
    let chosen = new.or_else(|| cur.clone());
    (cur, chosen, avail)
}

/// Check launcher updates against a pre-fetched release list for `channel`.
pub fn launcher_check_with_rels(
    root: &Path,
    channel: u32,
    rels: &[(String, bool)],
) -> (Option<String>, Option<String>, bool) {
    launcher_check_core(launcher_installed(root), is_preview(root), channel, rels)
}

/// Fetch releases from GitHub and check for a launcher update on `CHANNEL`.
pub fn launcher_check(root: &Path) -> Result<(Option<String>, Option<String>, bool)> {
    let rels = fetch_releases()?;
    Ok(launcher_check_with_rels(root, CHANNEL, &rels))
}

// ------------------------------------------------------------------ git clone updates

/// Status of a git clone relative to `origin/<target>`, the branch it follows.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct GitState {
    pub branch: String,
    pub target: String,
    pub head: String,
    pub latest: String,
    pub behind: usize,
    pub ahead: usize,
    pub dirty: usize,
}

fn git_cmd(root: &Path, args: &[&str]) -> Result<std::process::Output> {
    let mut cmd = Command::new("git");
    cmd.arg("-C")
        .arg(root)
        .args(args)
        .env("GIT_TERMINAL_PROMPT", "0")
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(NO_WINDOW);
    }
    cmd.output()
        .with_context(|| format!("failed to run git {}", args.join(" ")))
}

fn git_run(root: &Path, args: &[&str], check: bool) -> Result<String> {
    let out = git_cmd(root, args)?;
    if check && !out.status.success() {
        let stderr = String::from_utf8_lossy(&out.stderr);
        let stdout = String::from_utf8_lossy(&out.stdout);
        let msg = if !stderr.trim().is_empty() {
            stderr.trim()
        } else {
            stdout.trim()
        };
        let tail: String = msg
            .chars()
            .rev()
            .take(400)
            .collect::<String>()
            .chars()
            .rev()
            .collect();
        bail!("git {} failed: {tail}", args.join(" "));
    }
    Ok(String::from_utf8_lossy(&out.stdout).trim().to_string())
}

/// The branches in the output of `git ls-remote --symref origin HEAD refs/heads/*`: `(default branch, all branches)`.
fn parse_ls_remote(text: &str) -> (Option<String>, Vec<String>) {
    let mut default = None;
    let mut heads = Vec::new();
    for (what, name) in text.lines().filter_map(|l| l.split_once('\t')) {
        if let (Some(head), "HEAD") = (what.strip_prefix("ref: refs/heads/"), name) {
            default = Some(head.to_string());
        } else if let Some(head) = name.strip_prefix("refs/heads/") {
            heads.push(head.to_string());
        }
    }
    (default, heads)
}

/// The branch of `origin` this git clone follows: the one its branch tracks, or else the one with the same name. When
/// GitHub has neither (a testing branch that was merged and deleted), the default branch.
pub fn git_target(root: &Path) -> Result<String> {
    let listing = git_run(root, &["ls-remote", "--symref", "origin", "HEAD", "refs/heads/*"], true)?;
    let (default, heads) = parse_ls_remote(&listing);
    let branch = git_run(root, &["rev-parse", "--abbrev-ref", "HEAD"], true)?;
    let setting = |key: &str| git_run(root, &["config", &format!("branch.{branch}.{key}")], false).unwrap_or_default();
    if setting("remote") == "origin" {
        if let Some(tracked) = setting("merge").strip_prefix("refs/heads/") {
            if heads.iter().any(|h| h == tracked) {
                return Ok(tracked.to_string());
            }
        }
    }
    if heads.contains(&branch) {
        return Ok(branch);
    }
    default.ok_or_else(|| anyhow!("branch '{branch}' isn't on GitHub: switch to one that is, then retry"))
}

fn git_fetch_branch(root: &Path, branch: &str) -> Result<()> {
    // The definitions and launcher checks run at the same time, and two fetches of one branch get in each other's way
    static FETCHING: Mutex<()> = Mutex::new(());
    let _one_at_a_time = FETCHING.lock().unwrap_or_else(|e| e.into_inner());
    let refspec = format!("+refs/heads/{branch}:refs/remotes/origin/{branch}");
    git_run(root, &["fetch", "--quiet", "origin", &refspec], true)?;
    Ok(())
}

/// Fetch the branch this git clone follows and compare the clone with it.
pub fn git_state(root: &Path) -> Result<GitState> {
    let target = git_target(root)?;
    git_fetch_branch(root, &target)?;
    let up = format!("origin/{target}");
    if git_run(root, &["cat-file", "-e", &format!("{up}:{LAUNCHER_SOURCE}")], true).is_err() {
        bail!("this clone's branch isn't on GitHub, and {up} has another OpenLauncher version: switch branches in git");
    }
    let porcelain = git_run(root, &["status", "--porcelain", "--untracked-files=no"], true)?;
    let dirty = porcelain.lines().filter(|l| !l.trim().is_empty()).count();
    let branch = git_run(root, &["rev-parse", "--abbrev-ref", "HEAD"], true)?;
    let head = git_run(root, &["rev-parse", "--short", "HEAD"], true)?;
    let latest = git_run(root, &["rev-parse", "--short", &up], true)?;
    let behind_s = git_run(root, &["rev-list", "--count", &format!("HEAD..{up}")], true)?;
    let ahead_s = git_run(root, &["rev-list", "--count", &format!("{up}..HEAD")], true)?;
    Ok(GitState {
        branch,
        target,
        head,
        latest,
        behind: behind_s.parse().unwrap_or(0),
        ahead: ahead_s.parse().unwrap_or(0),
        dirty,
    })
}

/// What [`git_update`] did.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GitUpdate {
    UpToDate,
    /// Moved to newer commits. With `rebuild`, they change the program itself, which has to be built again.
    Updated { rebuild: bool },
}

/// Update a git clone to the branch it follows. `force` also works with local edits and commits, and saves them first.
pub fn git_update(root: &Path, force: bool, mut out: impl FnMut(&str)) -> Result<GitUpdate> {
    let s = git_state(root)?;
    let t = s.target.clone();
    let before = git_run(root, &["rev-parse", "HEAD"], true)?;
    let updated = |root: &Path| -> Result<GitUpdate> {
        let changed = git_run(
            root,
            &["diff", "--name-only", &before, "HEAD", "--", "crates", "Cargo.toml", "Cargo.lock", ".cargo"],
            true,
        )?;
        Ok(GitUpdate::Updated { rebuild: !changed.is_empty() })
    };
    if !force {
        if s.behind == 0 {
            out(&format!("Launcher is up to date ({}).", s.head));
            return Ok(GitUpdate::UpToDate);
        }
        let msg = git_run(root, &["pull", "--ff-only", "origin", &t], true)?;
        out(if msg.is_empty() { "git pull done" } else { &msg });
        return updated(root);
    }

    let stamp = Local::now().format("%Y%m%d-%H%M%S").to_string();
    let any_dirty = s.dirty > 0 || !git_run(root, &["status", "--porcelain"], true)?.is_empty();
    if any_dirty {
        let stash_msg = format!("OpenLauncher force update {stamp}");
        git_run(root, &["stash", "push", "--include-untracked", "-m", &stash_msg], true)?;
        out(&format!(
            "Your uncommitted changes were saved: git stash list (\"{stash_msg}\")"
        ));
    }

    let mut saved: HashSet<String> = HashSet::new();
    for (ref_name, label) in [("HEAD", s.branch.as_str()), (t.as_str(), t.as_str())] {
        let sha = git_run(root, &["rev-parse", "--verify", "--quiet", ref_name], false)?;
        if sha.is_empty() || saved.contains(&sha) {
            continue;
        }
        let count_s = git_run(
            root,
            &[
                "rev-list",
                "--count",
                &sha,
                "--not",
                "--remotes=origin",
                "--branches=openlauncher-backup-*",
            ],
            true,
        )?;
        let count: usize = count_s.parse().unwrap_or(0);
        if count == 0 {
            continue;
        }
        let first_backup = saved.is_empty();
        saved.insert(sha.clone());
        let name = if first_backup {
            format!("openlauncher-backup-{stamp}")
        } else {
            format!("openlauncher-backup-{stamp}-{label}")
        };
        git_run(root, &["branch", &name, &sha], true)?;
        out(&format!("Your local commits on {label} were saved to branch {name}"));
    }

    let origin_t = format!("origin/{t}");
    git_run(root, &["checkout", "-B", &t, &origin_t], true)?;
    let _ = git_run(
        root,
        &["branch", &format!("--set-upstream-to={origin_t}"), &t],
        false,
    );
    let new_head = git_run(root, &["rev-parse", "--short", "HEAD"], true)?;
    out(&format!("Launcher moved to {origin_t} ({new_head})"));
    updated(root)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::Config;
    use serde_json::json;
    use std::collections::BTreeMap;
    use std::io::Write;
    use tempfile::TempDir;
    use zip::write::SimpleFileOptions;
    use zip::ZipWriter;

    fn gh_releases(items: &[(&str, bool, bool)]) -> Value {
        Value::Array(
            items
                .iter()
                .map(|(tag, pre, draft)| {
                    json!({
                        "tag_name": tag,
                        "prerelease": pre,
                        "draft": draft,
                    })
                })
                .collect(),
        )
    }

    fn before_v3_rels() -> Vec<(String, bool)> {
        parse_releases(&gh_releases(&[
            ("v3.0.0-rc.6", true, false),
            ("v2.3.11", false, false),
            ("v3.0.0-rc.5", true, false),
            ("v2.3.10", false, false),
        ]))
        .unwrap()
    }

    fn after_v3_rels() -> Vec<(String, bool)> {
        parse_releases(&gh_releases(&[
            ("v2.3.12", false, false),
            ("v3.0.0", false, false),
            ("v3.0.0-rc.6", true, false),
            ("v2.3.11", false, false),
            ("v3.0.1", false, true), // draft
            ("v3.1.0-rc.1", true, false),
            ("not-a-tag", false, false),
            ("v3.0.1.1", true, false), // 4-part side build
        ]))
        .unwrap()
    }

    #[test]
    fn vtuple_ordering_exact() {
        assert!(vtuple("2.3.3") < vtuple("3.0.0-beta.1"));
        assert!(vtuple("3.0.0-beta.1") < vtuple("3.0.0-beta.2"));
        assert!(vtuple("3.0.0-beta.2") < vtuple("3.0.0-beta.10"));
        assert!(vtuple("3.0.0-beta.10") < vtuple("3.0.0"));
        assert!(vtuple("3.0.0-1") < vtuple("3.0.0-alpha"));
        assert!(vtuple("v3.0.0-rc.6") < vtuple("v3.0.0"));
        assert!(vtuple("unreadable") < vtuple("0.0.1"));
        assert_eq!(vtuple("bad"), vtuple("0"));
        assert!(vtuple("2026.12.09.3") < vtuple("2026.12.10.1"));
    }

    #[test]
    fn tag_validation_rejects_side_builds_and_injection() {
        assert!(is_valid_tag("v3.0.0"));
        assert!(is_valid_tag("v3.0.0-rc.6"));
        assert!(is_valid_tag("v3.0.1-beta.1"));
        assert!(is_valid_tag("v2.3.12"));
        // 4-part side builds must never match
        assert!(!is_valid_tag("v3.0.1.1"));
        assert!(!is_valid_tag("v3.0.1.2"));
        // Missing v prefix, bad chars, injection
        assert!(!is_valid_tag("3.0.0"));
        assert!(!is_valid_tag("v3.0.0;calc"));
        assert!(!is_valid_tag("not-a-tag"));
    }

    // Ported from tests/test_updater_channels.py :: Channels
    #[test]
    fn test_stable_v3_follows_v3_only() {
        let after = after_v3_rels();
        assert_eq!(
            launcher_check_core(Some("3.0.0".into()), false, 3, &after),
            (Some("3.0.0".into()), Some("3.0.0".into()), false)
        );
        let newer = parse_releases(&gh_releases(&[
            ("v3.0.1", false, false),
            ("v2.9.9", false, false),
            ("v3.2.0-rc.1", true, false),
        ]))
        .unwrap();
        assert_eq!(
            launcher_check_core(Some("3.0.0".into()), false, 3, &newer),
            (Some("3.0.0".into()), Some("3.0.1".into()), true)
        );
    }

    #[test]
    fn test_preview_follows_previews_and_then_stable() {
        let before = before_v3_rels();
        let after = after_v3_rels();
        assert_eq!(
            launcher_check_core(Some("3.0.0-rc.5".into()), true, 3, &before),
            (Some("3.0.0-rc.5".into()), Some("3.0.0-rc.6".into()), true)
        );
        assert_eq!(
            launcher_check_core(Some("3.0.0-rc.6".into()), true, 3, &after),
            (Some("3.0.0-rc.6".into()), Some("3.1.0-rc.1".into()), true)
        );
        let only_stable = parse_releases(&gh_releases(&[
            ("v3.0.0", false, false),
            ("v3.0.0-rc.6", true, false),
        ]))
        .unwrap();
        assert_eq!(
            launcher_check_core(Some("3.0.0-rc.6".into()), true, 3, &only_stable),
            (Some("3.0.0-rc.6".into()), Some("3.0.0".into()), true)
        );
    }

    /// v4 installs follow v4 previews, never v3 ones, and move on to the stable v4 when it comes.
    #[test]
    fn test_v4_preview_follows_v4() {
        let rels = parse_releases(&gh_releases(&[
            ("v3.1.0", false, false),
            ("v3.2.0-beta.1", true, false),
            ("v4.0.0-beta.1", true, false),
        ]))
        .unwrap();
        let cur = || Some("4.0.0-beta.1".to_string());
        assert_eq!(CHANNEL.to_string(), env!("CARGO_PKG_VERSION_MAJOR"));
        assert_eq!((parse_major("4"), parse_major("12")), (4, 12));
        assert_eq!(launcher_check_core(cur(), true, 4, &rels), (cur(), cur(), false));

        let mut newer = rels.clone();
        newer.push(("v4.0.0-beta.2".into(), true));
        assert_eq!(
            launcher_check_core(cur(), true, 4, &newer),
            (cur(), Some("4.0.0-beta.2".into()), true)
        );
        // v3 installs aren't offered v4
        assert_eq!(
            launcher_check_core(Some("3.1.0".into()), true, 3, &newer).1.as_deref(),
            Some("3.2.0-beta.1")
        );
        newer.push(("v4.0.0".into(), false));
        newer.push(("v5.0.0".into(), false));
        assert_eq!(
            launcher_check_core(cur(), true, 4, &newer),
            (cur(), Some("4.0.0".into()), true)
        );
    }

    #[test]
    fn test_no_v3_release_yet_means_no_update() {
        let only_v2 = parse_releases(&gh_releases(&[("v2.3.11", false, false)])).unwrap();
        assert_eq!(
            launcher_check_core(Some("3.0.0".into()), false, 3, &only_v2),
            (Some("3.0.0".into()), Some("3.0.0".into()), false)
        );
    }

    #[test]
    fn test_preview_latest_and_newest() {
        let rels = after_v3_rels();
        assert!(!rels.iter().any(|(t, _)| t == "v3.0.1")); // draft excluded
        assert!(!rels.iter().any(|(t, _)| t == "not-a-tag"));
        assert!(!rels.iter().any(|(t, _)| t == "v3.0.1.1")); // 4-part side build excluded
        assert_eq!(newest(2, false, &rels).as_deref(), Some("2.3.12"));
        assert_eq!(
            preview_latest_for(3, &rels).as_deref(),
            Some("3.1.0-rc.1")
        );
    }

    #[test]
    fn test_unreadable_answer_is_an_update_error() {
        assert!(parse_releases(&json!({"message": "API rate limit exceeded"})).is_err());
        assert!(parse_releases(&json!({})).is_err());
    }

    fn git(dir: &Path, args: &[&str]) -> String {
        git_run(dir, args, true).unwrap()
    }

    fn commit(dir: &Path, file: &str, text: &str) {
        let path = dir.join(file);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(path, text).unwrap();
        git(dir, &["add", "-A"]);
        git(dir, &["commit", "-q", "-m", file]);
    }

    fn identity(dir: &Path) {
        for (key, value) in [("user.name", "t"), ("user.email", "t@example.invalid"), ("core.autocrlf", "false")] {
            git(dir, &["config", key, value]);
        }
    }

    /// GitHub as it is today: `main` has the Python launcher, `v4-dev` this one. Returns (folder, GitHub, clone of v4-dev).
    fn github_and_clone() -> (TempDir, PathBuf, PathBuf) {
        let tmp = TempDir::new().unwrap();
        let (hub, clone) = (tmp.path().join("hub"), tmp.path().join("clone"));
        fs::create_dir_all(&hub).unwrap();
        git(&hub, &["init", "-q", "-b", "main"]);
        identity(&hub);
        commit(&hub, "openlauncher.py", "v3");
        commit(&hub, "definitions.json", r#"{"version": "2026.12.01.1", "date": "", "files": {}}"#);
        git(&hub, &["checkout", "-q", "-b", "v4-dev"]);
        commit(&hub, LAUNCHER_SOURCE, "v4");
        git(tmp.path(), &["clone", "-q", "-b", "v4-dev", "hub", "clone"]);
        identity(&clone);
        (tmp, hub, clone)
    }

    #[test]
    fn git_clone_follows_the_branch_it_is_on() {
        let (_tmp, hub, clone) = github_and_clone();
        assert_eq!(git_target(&clone).unwrap(), "v4-dev");
        assert_eq!(git_update(&clone, false, |_| {}).unwrap(), GitUpdate::UpToDate);

        // New names: nothing to build. New code: OpenLauncher.exe has to be built again
        commit(&hub, "definitions.json", r#"{"version": "2026.12.02.1", "date": "", "files": {}}"#);
        assert_eq!(
            check_definitions(&clone).unwrap(),
            ("2026.12.01.1".into(), "2026.12.02.1".into(), true)
        );
        assert_eq!(git_update(&clone, false, |_| {}).unwrap(), GitUpdate::Updated { rebuild: false });
        commit(&hub, "crates/openlauncher/src/main.rs", "new");
        assert_eq!(git_update(&clone, false, |_| {}).unwrap(), GitUpdate::Updated { rebuild: true });

        // A local branch made from it still follows what it tracks
        git(&clone, &["checkout", "-q", "-b", "my-fix", "--track", "origin/v4-dev"]);
        assert_eq!(git_target(&clone).unwrap(), "v4-dev");
        // One that tracks nothing would follow the default branch, but that holds another OpenLauncher version
        git(&hub, &["checkout", "-q", "main"]); // what HEAD is on is GitHub's default branch
        git(&clone, &["checkout", "-q", "-b", "local-only", "--no-track"]);
        let err = git_update(&clone, true, |_| {}).unwrap_err().to_string();
        assert!(err.contains("another OpenLauncher version"), "{err}");
        assert_eq!(git(&clone, &["rev-parse", "--abbrev-ref", "HEAD"]), "local-only");
    }

    /// The day v4 becomes the main version: its branch is merged into the default branch and deleted.
    #[test]
    fn git_clone_moves_on_when_its_branch_was_merged() {
        let (_tmp, hub, clone) = github_and_clone();
        commit(&clone, "my_notes.txt", "local commit");
        fs::write(clone.join("openlauncher.py"), "local edit").unwrap();
        git(&hub, &["checkout", "-q", "main"]);
        git(&hub, &["merge", "-q", "--no-ff", "-m", "v4 is the main version", "v4-dev"]);
        git(&hub, &["branch", "-q", "-D", "v4-dev"]);
        git(&hub, &["branch", "-q", "-m", "main", "trunk"]); // whatever it is called
        commit(&hub, "after.txt", "new");

        let s = git_state(&clone).unwrap();
        assert_eq!((s.branch.as_str(), s.target.as_str(), s.ahead, s.dirty), ("v4-dev", "trunk", 1, 1));
        // The local commit is in the way of a plain pull; Force update saves it
        assert!(git_update(&clone, false, |_| {}).is_err());
        let mut said = Vec::new();
        git_update(&clone, true, |l| said.push(l.to_string())).unwrap();
        assert_eq!(git(&clone, &["rev-parse", "--abbrev-ref", "HEAD"]), "trunk");
        assert!(clone.join("after.txt").exists());
        assert!(git(&clone, &["branch", "--list", "openlauncher-backup-*"]).contains("openlauncher-backup-"));
        assert!(git(&clone, &["stash", "list"]).contains("force update"));
        assert_eq!(git_target(&clone).unwrap(), "trunk");
    }

    #[test]
    fn ls_remote_names_the_default_branch() {
        let text = "ref: refs/heads/main\tHEAD\nabc\tHEAD\nabc\trefs/heads/main\ndef\trefs/heads/feature/x\n";
        assert_eq!(parse_ls_remote(text), (Some("main".into()), vec!["main".into(), "feature/x".into()]));
        assert_eq!(parse_ls_remote(""), (None, vec![]));
    }

    #[test]
    fn parse_and_filter_release_infos_by_channel() {
        let payload = json!([
            {
                "tag_name": "v3.0.1",
                "name": "OpenLauncher v3.0.1",
                "prerelease": false,
                "draft": false,
                "published_at": "2026-12-10T18:00:00Z",
                "html_url": "https://github.com/shamair28/OpenCAFDMap/releases/tag/v3.0.1",
                "body": "Stable release notes",
                "assets": [
                    { "name": "OpenCAFDMap.zip", "browser_download_url": "https://example.invalid/zip", "size": 12345 },
                    { "name": "OpenCAFDMap.zip.sha256", "browser_download_url": "https://example.invalid/sha", "size": 80 }
                ]
            },
            {
                "tag_name": "v4.0.0-alpha.1",
                "name": "OpenLauncher v4.0.0-alpha.1 (Rust preview)",
                "prerelease": true,
                "draft": false,
                "published_at": "2026-12-14T00:00:00Z",
                "body": "Rust preview notes",
                "assets": []
            },
            {
                "tag_name": "v3.0.1-beta.3",
                "name": "OpenLauncher v3.0.1-beta.3",
                "prerelease": true,
                "draft": false,
                "published_at": "2026-12-09T00:00:00Z",
                "body": "Beta 3",
                "assets": []
            },
            {
                "tag_name": "v3.0.1.2",
                "name": "Side build",
                "prerelease": true,
                "draft": false
            },
            {
                "tag_name": "v4.0.0",
                "name": "Draft v4",
                "prerelease": false,
                "draft": true
            }
        ]);
        let infos = parse_release_infos(&payload).unwrap();
        assert_eq!(infos.len(), 3);
        let stable = filter_releases_by_channel(&infos, false);
        assert_eq!(stable.len(), 1);
        assert_eq!(stable[0].tag_name, "v3.0.1");
        assert_eq!(stable[0].published_date(), "2026-12-10");
        assert!(stable[0].find_asset("OpenCAFDMap.zip").is_some());

        let pre = filter_releases_by_channel(&infos, true);
        assert_eq!(pre.len(), 2);
        assert_eq!(pre[0].tag_name, "v4.0.0-alpha.1");
        assert_eq!(pre[1].tag_name, "v3.0.1-beta.3");
    }

    #[test]
    fn extract_release_zip_preserves_workspace() {
        let mut buf = Cursor::new(Vec::new());
        {
            let mut zw = ZipWriter::new(&mut buf);
            let opts = SimpleFileOptions::default();
            zw.start_file("OpenLauncher.exe", opts).unwrap();
            zw.write_all(b"fake-exe").unwrap();
            zw.start_file("VERSION", opts).unwrap();
            zw.write_all(b"4.0.0-alpha.1\n").unwrap();
            zw.start_file("config.json", opts).unwrap();
            zw.write_all(b"{\"overwrite\":true}").unwrap();
            zw.finish().unwrap();
        }
        let zdata = buf.into_inner();
        let sha = manifest::sha256_bytes(&zdata);
        verify_sha256(&zdata, &format!("{sha}  OpenCAFDMap.zip\n")).unwrap();
        verify_sha256(&zdata, &sha.to_uppercase()).unwrap();
        assert!(verify_sha256(&zdata, "deadbeef  OpenCAFDMap.zip").is_err());
        assert!(verify_sha256(&zdata, "").is_err());

        let tmp = TempDir::new().unwrap();
        let dst = tmp.path().join("install");
        fs::create_dir_all(dst.join("workspace")).unwrap();
        fs::write(dst.join("workspace/keep.txt"), b"keep").unwrap();
        fs::write(dst.join("config.json"), b"{\"mine\":true}").unwrap();
        fs::write(dst.join("openlauncher.py"), b"old").unwrap();

        // Not a zip: nothing is touched
        assert!(extract_release_zip_to_dir(b"<html>", &dst, |_| {}).is_err());
        assert!(dst.join("openlauncher.py").exists());

        // Upgrades program files while preserving workspace and config.json
        extract_release_zip_to_dir(&zdata, &dst, |_| {}).unwrap();
        assert!(dst.join("OpenLauncher.exe").exists());
        assert!(!dst.join("openlauncher.py").exists());
        assert_eq!(fs::read(dst.join("workspace/keep.txt")).unwrap(), b"keep");
        assert_eq!(fs::read(dst.join("config.json")).unwrap(), b"{\"mine\":true}");

        // A folder that also holds the user's own files (OpenLauncher.exe put on the Desktop): only ours are replaced
        fs::create_dir_all(dst.join("Photos")).unwrap();
        fs::write(dst.join("Photos/car.jpg"), b"jpg").unwrap();
        fs::write(dst.join("notes.txt"), b"mine").unwrap();
        fs::create_dir_all(dst.join("Names")).unwrap();
        fs::write(dst.join("Names/old.tsv"), b"old").unwrap();
        extract_release_zip_to_dir(&zdata, &dst, |_| {}).unwrap();
        assert_eq!(fs::read(dst.join("Photos/car.jpg")).unwrap(), b"jpg");
        assert_eq!(fs::read(dst.join("notes.txt")).unwrap(), b"mine");
        assert!(!dst.join("Names").exists());

        // Refuses the folder this OpenLauncher runs from, before downloading anything
        let same = PathBuf::from(dst.to_string_lossy().to_uppercase());
        let err = download_and_extract_release("v4.0.0-beta.2", &same, &dst, |_| {}).unwrap_err();
        assert!(err.to_string().contains("runs from"), "{err}");
        assert!(dst.join("OpenLauncher.exe").exists());

        // Refuses a git clone directory
        let git_dir = tmp.path().join("clone");
        fs::create_dir_all(git_dir.join(".git")).unwrap();
        assert!(extract_release_zip_to_dir(&zdata, &git_dir, |_| {}).is_err());
    }

    #[test]
    fn test_launcher_check_with_rels_reads_version_file() {
        let tmp = TempDir::new().unwrap();
        let root = tmp.path();
        let after = after_v3_rels();

        // Stable install ignores previews
        fs::write(root.join("VERSION"), "v3.0.0\n").unwrap();
        assert!(!is_preview(root));
        assert_eq!(
            launcher_check_with_rels(root, 3, &after),
            (Some("3.0.0".into()), Some("3.0.0".into()), false)
        );

        // Preview install follows previews
        fs::write(root.join("VERSION"), "3.0.0-rc.6\n").unwrap();
        assert!(is_preview(root));
        assert_eq!(
            launcher_check_with_rels(root, 3, &after),
            (Some("3.0.0-rc.6".into()), Some("3.1.0-rc.1".into()), true)
        );
    }

    #[test]
    fn launcher_blocker_checks_version_and_workspace_name() {
        let tmp = TempDir::new().unwrap();
        let root = tmp.path();

        // Source checkout without VERSION -> blocked
        let paths = Paths::new(root, Config::default());
        assert!(launcher_blocker(&paths).is_some());

        // Release install with default workspace -> allowed
        fs::write(root.join("VERSION"), "3.0.0\n").unwrap();
        assert!(launcher_blocker(&paths).is_none());

        // A workspace inside one of the folders an update replaces -> blocked; anywhere else is fine
        for (workspace, ok) in [("my_ws", true), ("workspace", true), ("Data/ws", false), ("names", false)] {
            let mut cfg = Config::default();
            cfg.workspace = root.join(workspace).to_string_lossy().into_owned();
            let why = launcher_blocker(&Paths::new(root, cfg));
            assert_eq!(why.is_none(), ok, "{workspace}: {why:?}");
        }
    }

    #[test]
    fn safe_manifest_path_checks() {
        assert!(is_safe_manifest_path("names/a.tsv"));
        assert!(is_safe_manifest_path("definitions/untrimmed/bmw/000017BE.tsv.gz"));
        assert!(is_safe_manifest_path("data/sa_titles.tsv"));
        assert!(!is_safe_manifest_path("ocm/esys.py"));
        assert!(!is_safe_manifest_path("names/../evil.txt"));
        assert!(!is_safe_manifest_path("/names/a.tsv"));
        assert!(!is_safe_manifest_path("names/C:/evil"));
        assert!(!is_safe_manifest_path(r"names\evil.tsv"));
    }

    fn make_defs_zip(version: &str, files: &[(&str, &[u8])], override_hash: Option<(&str, &str)>) -> Vec<u8> {
        let mut buf = Cursor::new(Vec::new());
        {
            let mut zw = ZipWriter::new(&mut buf);
            let opts = SimpleFileOptions::default();
            let mut man_files = BTreeMap::new();
            for (rel, data) in files {
                let h = match override_hash {
                    Some((target, bad)) if target == *rel => bad.to_string(),
                    _ => manifest::sha256_bytes(data),
                };
                man_files.insert((*rel).to_string(), h);
                zw.start_file(format!("OpenCAFDMap-main/{rel}"), opts).unwrap();
                zw.write_all(data).unwrap();
            }
            let man = Manifest {
                version: version.to_string(),
                date: "2026-12-13T00:00:00Z".to_string(),
                files: man_files,
            };
            zw.start_file("OpenCAFDMap-main/definitions.json", opts).unwrap();
            zw.write_all(serde_json::to_string(&man).unwrap().as_bytes()).unwrap();
            zw.finish().unwrap();
        }
        buf.into_inner()
    }

    #[test]
    fn definitions_zip_verifies_backs_up_and_swaps() {
        let tmp = TempDir::new().unwrap();
        let root = tmp.path();
        fs::create_dir_all(root.join("names")).unwrap();
        fs::create_dir_all(root.join("definitions")).unwrap();
        fs::create_dir_all(root.join("data")).unwrap();
        fs::write(root.join("names/orig.tsv"), b"orig\n").unwrap();
        manifest::bump(root).unwrap();
        // User edits a file locally
        fs::write(root.join("names/orig.tsv"), b"edited-by-user\n").unwrap();

        let paths = Paths::new(root, Config::default());

        // 1. Corrupt hash installs nothing and leaves user file intact
        let bad_zip = make_defs_zip(
            "2026.12.14.1",
            &[("names/new.tsv", b"new\n")],
            Some(("names/new.tsv", "0000000000000000")),
        );
        assert!(apply_definitions_zip(&paths, &bad_zip, "2026.12.13.1", |_| {}).is_err());
        assert_eq!(fs::read(root.join("names/orig.tsv")).unwrap(), b"edited-by-user\n");
        assert!(!root.join("names/new.tsv").exists());

        // 2. Unsafe path refused
        let unsafe_zip = make_defs_zip("2026.12.14.1", &[("ocm/pwn.py", b"bad")], None);
        assert!(apply_definitions_zip(&paths, &unsafe_zip, "2026.12.13.1", |_| {}).is_err());

        // 3. Valid zip backs up local edit and swaps folders
        let good_zip = make_defs_zip(
            "2026.12.14.1",
            &[
                ("names/new.tsv", b"new-names\n"),
                ("data/sa.tsv", b"sa-data\n"),
            ],
            None,
        );
        let mut logs = Vec::new();
        let ver = apply_definitions_zip(&paths, &good_zip, "2026.12.13.1", |l| logs.push(l.to_string())).unwrap();
        assert_eq!(ver, "2026.12.14.1");
        assert_eq!(fs::read(root.join("names/new.tsv")).unwrap(), b"new-names\n");
        assert_eq!(fs::read(root.join("data/sa.tsv")).unwrap(), b"sa-data\n");
        assert!(!root.join("names/orig.tsv").exists());
        assert!(logs.iter().any(|l| l.contains("backed up")));
        assert_eq!(installed_manifest(root).version, "2026.12.14.1");
    }
}
