//! Replace this install with another release from inside OpenLauncher.
//!
//! 1. The release zip is downloaded, checked against its SHA-256 and unpacked into `<install>\.openlauncher-update\new`.
//!    The new OpenLauncher.exe is run once with `--version`. Up to here nothing in the install has changed.
//! 2. Every program file and folder is renamed into `...\old` and the new one renamed into its place, OpenLauncher.exe
//!    last (Windows lets a running program be renamed, not overwritten). If anything fails, everything is put back.
//! 3. The new launcher is started and writes `...\started` once its window is up. If it exits before that, the old
//!    files are put back and the old launcher, which is still running, shows why.
//! 4. The new launcher deletes `.openlauncher-update` when the old one has closed.
//!
//! If the PC goes down during step 2, the `swapping` file is still there and [`recover`] puts the old files back on the
//! next start. `workspace\`, `config.json` and anything else that isn't OpenLauncher's are never touched.

use std::fs::{self, File, OpenOptions};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::thread;
use std::time::{Duration, Instant};

use anyhow::{anyhow, bail, Context, Result};

use crate::config::Paths;
use crate::esys;
use crate::manifest;
use crate::updater::{self, vtuple};

/// Folder in the install that an update works in.
pub const WORK_DIR: &str = ".openlauncher-update";

/// First version that is an OpenLauncher.exe. Older ones (Python) can only be downloaded to their own folder.
const FIRST_EXE_VERSION: u64 = 4;

const EXE: &str = "OpenLauncher.exe";
/// Names of the new version's files and folders, one per line. There while files are being swapped.
const SWAPPING: &str = "swapping";
/// Holds the process id of the new launcher once its window is up.
const STARTED: &str = "started";
/// Kept open by the launcher that is updating, until it closes.
const LOCK: &str = "lock";

/// How long a virus scanner or the search indexer may hold a file before the update gives up.
const RENAME_PATIENCE: Duration = Duration::from_millis(if cfg!(test) { 600 } else { 10_000 });
/// A new launcher that is still running after this long counts as started.
const START_PATIENCE: Duration = Duration::from_secs(60);

/// Can this release replace the running install?
pub fn can_install(tag: &str) -> bool {
    updater::is_valid_tag(tag) && vtuple(tag).core[0] >= FIRST_EXE_VERSION
}

/// Download release `tag` and put it in place of the install in `paths.root`. With `start`, the new launcher is started
/// and the caller should close right after this returns; without, the next start runs the new version.
pub fn install(paths: &Paths, tag: &str, start: bool, mut out: impl FnMut(&str)) -> Result<()> {
    if let Some(why) = updater::launcher_blocker(paths) {
        bail!("{why}");
    }
    if !can_install(tag) {
        bail!("{tag} can't replace this install: download it to its own folder instead");
    }
    if esys::is_esys_running() {
        bail!("Close E-Sys first: it runs Open CAFD Map's files from this install, and the update replaces them.");
    }
    let zdata = updater::download_release(tag, &mut out)?;
    out("Checking the new version ...");
    let update = Update::unpack(&paths.root, &zdata, tag, check_exe)?;
    drop(zdata);
    update.apply(paths, &mut out)?;
    if start {
        out(&format!("Starting OpenLauncher {tag} ..."));
        let started = Command::new(paths.root.join(EXE))
            .current_dir(&paths.root)
            .spawn()
            .map_err(anyhow::Error::from)
            .and_then(|child| update.wait_started(child, START_PATIENCE));
        if let Err(e) = started {
            update.put_back()?;
            bail!("OpenLauncher {tag} didn't start on this PC ({e}). The version you had was put back.");
        }
    }
    out(&format!("OpenLauncher {tag} is installed in {}", paths.root.display()));
    // Keeps the lock until this process ends: that's when the new launcher may delete the old files
    std::mem::forget(update);
    Ok(())
}

/// Call first when OpenLauncher starts from `root`: undoes an update that was cut off halfway.
/// Returns a line for the log if there was one.
pub fn recover(root: &Path) -> Result<Option<String>> {
    let work = root.join(WORK_DIR);
    let swapping = work.join(SWAPPING);
    // Another OpenLauncher may be swapping right now: that takes a moment, not minutes
    let until = Instant::now() + RENAME_PATIENCE;
    let _lock = loop {
        if !swapping.exists() {
            return Ok(None);
        }
        match lock(&work) {
            Ok(l) => break l,
            Err(_) if Instant::now() < until => thread::sleep(Duration::from_millis(250)),
            Err(e) => return Err(e),
        }
    };
    if !swapping.exists() {
        return Ok(None); // finished while this waited
    }
    let names = read_names(&swapping)?;
    if names.iter().all(|n| !work.join("new").join(n).exists()) {
        fs::remove_file(&swapping)?;
        return Ok(Some("The last OpenLauncher update was cut off right at the end; it is complete.".into()));
    }
    put_back(root, &names)?;
    Ok(Some("The last OpenLauncher update was cut off, so the version you had was put back.".into()))
}

/// Call once the launcher's window is up: tells the launcher that did the update, then deletes what the update left
/// behind (in the background, as that one still has to close).
pub fn report_started(root: &Path) {
    let work = root.join(WORK_DIR);
    if !work.is_dir() {
        return;
    }
    let _ = fs::write(work.join(STARTED), std::process::id().to_string());
    thread::spawn(move || {
        for _ in 0..120 {
            if clean_up(&work) {
                return;
            }
            thread::sleep(Duration::from_secs(1));
        }
    });
}

/// Delete the update folder if no launcher is using it. `true` when there's nothing left to do.
fn clean_up(work: &Path) -> bool {
    let Ok(guard) = lock(work) else {
        return !work.is_dir();
    };
    if work.join(SWAPPING).exists() {
        return true; // recover() needs the files
    }
    let cleared = clear(work);
    drop(guard);
    cleared.is_ok() && fs::remove_dir_all(work).is_ok()
}

/// A release unpacked next to the install it will replace.
pub(crate) struct Update {
    root: PathBuf,
    work: PathBuf,
    version: String,
    /// Top-level files and folders of the new version.
    names: Vec<String>,
    _lock: File,
}

impl Update {
    /// Unpack a release zip and check it. Changes nothing in the install.
    pub(crate) fn unpack(
        root: &Path,
        zdata: &[u8],
        tag: &str,
        check_exe: impl FnOnce(&Path, &str) -> Result<()>,
    ) -> Result<Self> {
        let work = root.join(WORK_DIR);
        fs::create_dir_all(&work)
            .with_context(|| format!("OpenLauncher can't write to its own folder {}", root.display()))?;
        let guard = lock(&work)?;
        if work.join(SWAPPING).exists() {
            bail!("the last update was cut off: restart OpenLauncher, then update again");
        }
        clear(&work).context(
            "files of an earlier update are still in use: close every OpenLauncher window, start it again and retry",
        )?;
        let version = tag.trim_start_matches('v').to_string();
        let new = work.join("new");
        let checked = (|| {
            updater::unzip_release(zdata, &new)?;
            let found = crate::config::app_version(&new);
            if found != version {
                bail!("the download says it is version '{found}', not {version}");
            }
            if !new.join(EXE).is_file() {
                bail!("the download has no {EXE}");
            }
            manifest::check(&new).context("the download is incomplete")?;
            let mut names = Vec::new();
            for entry in fs::read_dir(&new)? {
                let name = entry?.file_name().to_string_lossy().into_owned();
                if root.join(&name).exists() && !updater::is_program_entry(&name) {
                    bail!(
                        "{} isn't part of OpenLauncher, but the new version needs that name: move it somewhere else first",
                        root.join(&name).display()
                    );
                }
                names.push(name);
            }
            check_exe(&new.join(EXE), &version)?;
            Ok(names)
        })();
        match checked {
            Ok(names) => Ok(Self { root: root.to_path_buf(), work, version, names, _lock: guard }),
            Err(e) => {
                let _ = clear(&work);
                drop(guard);
                let _ = fs::remove_dir_all(&work);
                Err(e.context("nothing was changed"))
            }
        }
    }

    /// Put the new version in place, keeping the installed definitions if they are newer than the ones it brings.
    pub(crate) fn apply(&self, paths: &Paths, mut out: impl FnMut(&str)) -> Result<()> {
        let have = updater::installed_manifest(&self.root);
        let brings = updater::installed_manifest(&self.work.join("new"));
        let keep_definitions = vtuple(&have.version) > vtuple(&brings.version)
            && have.files.keys().all(|f| self.root.join(f).is_file());
        if keep_definitions {
            out(&format!(
                "Keeping your definitions {}: they are newer than the {} in OpenLauncher {}",
                have.version, brings.version, self.version
            ));
        } else {
            let changed = updater::local_changes(&self.root)?;
            if !changed.is_empty() {
                let to =
                    updater::backup_local_changes(&self.root, &paths.workspace, &changed, "launcher-update", None)?;
                out(&format!("Backed up {} edited file(s) to {}", changed.len(), to.display()));
            }
        }
        out("Replacing the program files ...");
        self.swap(keep_definitions)
    }

    fn swap(&self, keep_definitions: bool) -> Result<()> {
        let stays = |name: &str| {
            keep_definitions
                && (name.eq_ignore_ascii_case("definitions.json")
                    || manifest::FOLDERS.iter().any(|f| name.eq_ignore_ascii_case(f)))
        };
        let is_exe = |name: &String| name.eq_ignore_ascii_case(EXE);
        let mut outgoing = Vec::new();
        for entry in fs::read_dir(&self.root)? {
            let name = entry?.file_name().to_string_lossy().into_owned();
            if updater::is_program_entry(&name) && !stays(&name) {
                outgoing.push(name);
            }
        }
        let (exe_out, rest_out): (Vec<_>, Vec<_>) = outgoing.into_iter().partition(is_exe);
        let (exe_in, rest_in): (Vec<_>, Vec<_>) =
            self.names.iter().filter(|n| !stays(n)).cloned().partition(is_exe);
        let (old, new) = (self.work.join("old"), self.work.join("new"));
        fs::create_dir_all(&old)?;

        let names: Vec<String> = rest_in.iter().chain(&exe_in).cloned().collect();
        let mut marker = File::create(self.work.join(SWAPPING))?;
        marker.write_all(names.join("\n").as_bytes())?;
        marker.sync_all()?;
        drop(marker);

        let swapped = (|| {
            for (out_names, in_names) in [(&rest_out, &rest_in), (&exe_out, &exe_in)] {
                for name in out_names {
                    rename(&self.root.join(name), &old.join(name))?;
                }
                for name in in_names {
                    rename(&new.join(name), &self.root.join(name))?;
                }
            }
            fs::remove_file(self.work.join(SWAPPING))?;
            Ok(())
        })();
        swapped.or_else(|e: anyhow::Error| {
            put_back(&self.root, &names)?;
            Err(e.context("the update couldn't replace the program files, so the version you had was put back"))
        })
    }

    /// Undo a finished [`apply`](Self::apply).
    pub(crate) fn put_back(&self) -> Result<()> {
        // Definitions that were kept were never moved: they are still in `new`
        let names: Vec<String> =
            self.names.iter().filter(|n| !self.work.join("new").join(n).exists()).cloned().collect();
        fs::write(self.work.join(SWAPPING), names.join("\n"))?;
        put_back(&self.root, &names)
    }

    /// Wait until the new launcher's window is up.
    pub(crate) fn wait_started(&self, mut child: Child, patience: Duration) -> Result<()> {
        let until = Instant::now() + patience;
        let pid = child.id().to_string();
        loop {
            if fs::read_to_string(self.work.join(STARTED)).is_ok_and(|s| s == pid) {
                return Ok(());
            }
            if let Some(status) = child.try_wait()? {
                bail!("it closed again: {status}");
            }
            if Instant::now() > until {
                return Ok(()); // slow, but running
            }
            thread::sleep(Duration::from_millis(200));
        }
    }
}

/// Move the new version's `names` out of the install again and everything in `old` back into it.
fn put_back(root: &Path, names: &[String]) -> Result<()> {
    let work = root.join(WORK_DIR);
    let (old, new) = (work.join("old"), work.join("new"));
    fs::create_dir_all(&new)?;
    let mut failed = Vec::new();
    for name in names {
        if !new.join(name).exists() && root.join(name).exists() {
            if let Err(e) = rename(&root.join(name), &new.join(name)) {
                failed.push(e.to_string());
            }
        }
    }
    for entry in fs::read_dir(&old)? {
        let name = entry?.file_name();
        if let Err(e) = rename(&old.join(&name), &root.join(&name)) {
            failed.push(e.to_string());
        }
    }
    if !failed.is_empty() {
        bail!(
            "the version you had couldn't be put back completely ({}). Close every OpenLauncher and E-Sys window and \
             start OpenLauncher again to retry; the files are in {}",
            failed.join("; "),
            old.display()
        );
    }
    fs::remove_file(work.join(SWAPPING))?;
    Ok(())
}

fn read_names(marker: &Path) -> Result<Vec<String>> {
    Ok(fs::read_to_string(marker)?.lines().filter(|l| !l.is_empty()).map(String::from).collect())
}

/// Rename, waiting for a virus scanner or indexer to let go of the file. Never replaces an existing `to`.
fn rename(from: &Path, to: &Path) -> Result<()> {
    if to.exists() {
        bail!("{} already exists", to.display());
    }
    #[cfg(test)]
    tests::power_cut();
    let until = Instant::now() + RENAME_PATIENCE;
    loop {
        match fs::rename(from, to) {
            Ok(()) => return Ok(()),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound || Instant::now() > until => {
                return Err(anyhow!("{}: {e}", from.display()));
            }
            Err(_) => thread::sleep(Duration::from_millis(250)),
        }
    }
}

/// Only one OpenLauncher can work in the update folder at a time.
fn lock(work: &Path) -> Result<File> {
    let mut opts = OpenOptions::new();
    opts.write(true).create(true).truncate(false);
    #[cfg(windows)]
    {
        use std::os::windows::fs::OpenOptionsExt;
        opts.share_mode(0);
    }
    opts.open(work.join(LOCK)).map_err(|_| {
        anyhow!("another OpenLauncher window is updating this install, or was just updated: close it and try again")
    })
}

/// Empty the update folder, except for the lock.
fn clear(work: &Path) -> Result<()> {
    for entry in fs::read_dir(work)? {
        let entry = entry?;
        if entry.file_name() == LOCK {
            continue;
        }
        let path = entry.path();
        if entry.file_type()?.is_dir() {
            fs::remove_dir_all(&path)
        } else {
            fs::remove_file(&path)
        }
        .with_context(|| path.display().to_string())?;
    }
    Ok(())
}

/// Does the new OpenLauncher.exe run on this PC, and is it the version it should be?
fn check_exe(exe: &Path, version: &str) -> Result<()> {
    let mut cmd = Command::new(exe);
    cmd.arg("--version").stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::null());
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(esys::NO_WINDOW);
    }
    let mut child = cmd.spawn().context("the new OpenLauncher.exe can't be started on this PC")?;
    let until = Instant::now() + START_PATIENCE;
    let status = loop {
        if let Some(status) = child.try_wait()? {
            break status;
        }
        if Instant::now() > until {
            let _ = child.kill();
            let _ = child.wait();
            bail!("the new OpenLauncher.exe doesn't respond");
        }
        thread::sleep(Duration::from_millis(100));
    };
    let mut said = String::new();
    if let Some(mut stdout) = child.stdout.take() {
        stdout.read_to_string(&mut said)?;
    }
    if !status.success() || said.split_whitespace().last() != Some(version) {
        bail!("the new OpenLauncher.exe doesn't work on this PC ({status}, it says '{}')", said.trim());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::Config;
    use std::cell::Cell;
    use std::collections::BTreeMap;
    use std::io::Cursor;
    use std::panic::{catch_unwind, AssertUnwindSafe};
    use tempfile::TempDir;
    use walkdir::WalkDir;
    use zip::write::SimpleFileOptions;
    use zip::ZipWriter;

    thread_local! {
        /// Renames left before the PC "goes down".
        static RENAMES_LEFT: Cell<Option<usize>> = const { Cell::new(None) };
    }

    pub(super) fn power_cut() {
        RENAMES_LEFT.with(|left| match left.get() {
            Some(0) => {
                left.set(None);
                panic!("power cut");
            }
            Some(n) => left.set(Some(n - 1)),
            None => {}
        });
    }

    type Files = BTreeMap<String, String>;

    /// Everything in the install, except for the update folder.
    fn files(root: &Path) -> Files {
        WalkDir::new(root)
            .into_iter()
            .filter_entry(|e| e.file_name() != WORK_DIR)
            .map(|e| e.unwrap())
            .filter(|e| e.file_type().is_file())
            .map(|e| {
                let rel = e.path().strip_prefix(root).unwrap().to_string_lossy().replace('\\', "/");
                (rel, fs::read_to_string(e.path()).unwrap())
            })
            .collect()
    }

    fn write(root: &Path, files: &[(&str, &str)]) {
        for (rel, text) in files {
            let path = root.join(rel);
            fs::create_dir_all(path.parent().unwrap()).unwrap();
            fs::write(path, text).unwrap();
        }
    }

    fn set_definitions_version(root: &Path, version: &str) {
        manifest::bump(root).unwrap();
        let path = root.join("definitions.json");
        let text = fs::read_to_string(&path).unwrap();
        let now = manifest::load(&path).version;
        fs::write(&path, text.replace(&now, version)).unwrap();
    }

    /// An installed 4.0.0-beta.1 with the user's own files next to it.
    fn installed() -> (TempDir, Paths) {
        let tmp = TempDir::new().unwrap();
        let root = tmp.path().join("My OpenLauncher");
        write(
            &root,
            &[
                ("OpenLauncher.exe", "old exe"),
                ("VERSION", "4.0.0-beta.1\n"),
                ("README.md", "old readme"),
                ("names/a.tsv", "old names"),
                ("names/gone.tsv", "removed later"),
                ("data/fa/codes.tsv", "old codes"),
                ("definitions/x.xml", "old xml"),
                ("esys/agent.js", "old agent"),
                ("config.json", "my settings"),
                ("workspace/my_names.tsv", "my names"),
                ("Photos/car.jpg", "my photo"),
            ],
        );
        set_definitions_version(&root, "2026.12.10.1");
        let paths = Paths::new(&root, Config::default());
        (tmp, paths)
    }

    fn new_version_files() -> Vec<(&'static str, &'static str)> {
        vec![
            ("OpenLauncher.exe", "new exe"),
            ("VERSION", "4.0.0-beta.2\n"),
            ("README.md", "new readme"),
            ("names/a.tsv", "new names"),
            ("data/fa/codes.tsv", "new codes"),
            ("definitions/x.xml", "new xml"),
            ("esys/agent.js", "new agent"),
            ("plugins/new.js", "a folder older versions don't have"),
            ("config.json", "never in a release"),
        ]
    }

    fn release_zip(files: &[(&str, &str)], definitions: &str) -> Vec<u8> {
        let tmp = TempDir::new().unwrap();
        write(tmp.path(), files);
        set_definitions_version(tmp.path(), definitions);
        let mut zw = ZipWriter::new(Cursor::new(Vec::new()));
        for (rel, text) in self::files(tmp.path()) {
            zw.start_file(rel, SimpleFileOptions::default()).unwrap();
            zw.write_all(text.as_bytes()).unwrap();
        }
        zw.finish().unwrap().into_inner()
    }

    const TAG: &str = "v4.0.0-beta.2";

    fn unpack(paths: &Paths, zip: &[u8]) -> Result<Update> {
        Update::unpack(&paths.root, zip, TAG, |exe, version| {
            assert_eq!((fs::read_to_string(exe)?.as_str(), version), ("new exe", "4.0.0-beta.2"));
            Ok(())
        })
    }

    fn expected_after_update() -> Files {
        let mut want: Files =
            new_version_files().iter().map(|(p, t)| (p.to_string(), t.to_string())).collect();
        want.insert("config.json".into(), "my settings".into());
        want.insert("workspace/my_names.tsv".into(), "my names".into());
        want.insert("Photos/car.jpg".into(), "my photo".into());
        want
    }

    fn without_manifest(mut files: Files) -> Files {
        files.remove("definitions.json").unwrap();
        files
    }

    #[test]
    fn replaces_the_program_and_nothing_else() {
        let (_tmp, paths) = installed();
        let update = unpack(&paths, &release_zip(&new_version_files(), "2026.12.20.1")).unwrap();
        update.apply(&paths, |_| {}).unwrap();
        assert_eq!(without_manifest(files(&paths.root)), expected_after_update());
        assert_eq!(updater::installed_manifest(&paths.root).version, "2026.12.20.1");
        manifest::check(&paths.root).unwrap();

        // The new launcher can't delete the old files while the old one is open, but can afterwards
        let work = paths.root.join(WORK_DIR);
        assert!(!clean_up(&work));
        assert!(unpack(&paths, b"").err().unwrap().to_string().contains("another OpenLauncher window"));
        drop(update);
        assert!(recover(&paths.root).unwrap().is_none());
        assert!(clean_up(&work) && !work.exists());
    }

    #[test]
    fn edited_definitions_are_backed_up_and_newer_ones_kept() {
        let (_tmp, paths) = installed();
        write(&paths.root, &[("names/a.tsv", "my edit")]);
        let update = unpack(&paths, &release_zip(&new_version_files(), "2026.12.20.1")).unwrap();
        update.apply(&paths, |_| {}).unwrap();
        let after = files(&paths.root);
        assert_eq!(after["names/a.tsv"], "new names");
        assert!(after.iter().any(|(p, t)| p.starts_with("workspace/backups/launcher-update-") && t == "my edit"));

        // The release is older than the last definitions update: those stay, edits included
        let (_tmp, paths) = installed();
        write(&paths.root, &[("names/a.tsv", "my edit")]);
        let update = unpack(&paths, &release_zip(&new_version_files(), "2026.12.01.1")).unwrap();
        update.apply(&paths, |_| {}).unwrap();
        let after = files(&paths.root);
        assert_eq!((after["names/a.tsv"].as_str(), after["esys/agent.js"].as_str()), ("my edit", "new agent"));
        assert_eq!(updater::installed_manifest(&paths.root).version, "2026.12.10.1");
        update.put_back().unwrap();
        let after = files(&paths.root);
        assert_eq!((after["names/a.tsv"].as_str(), after["esys/agent.js"].as_str()), ("my edit", "old agent"));

        // ... unless some of them are missing
        let (_tmp, paths) = installed();
        fs::remove_file(paths.root.join("names/gone.tsv")).unwrap();
        let update = unpack(&paths, &release_zip(&new_version_files(), "2026.12.01.1")).unwrap();
        update.apply(&paths, |_| {}).unwrap();
        manifest::check(&paths.root).unwrap();
    }

    #[test]
    fn a_bad_download_changes_nothing() {
        let (_tmp, paths) = installed();
        let before = files(&paths.root);
        let zip_with = |change: &dyn Fn(&mut Vec<(&'static str, &'static str)>)| {
            let mut files = new_version_files();
            change(&mut files);
            release_zip(&files, "2026.12.20.1")
        };
        let refused = |zip: &[u8], why: &str| {
            let err = format!("{:#}", unpack(&paths, zip).err().unwrap());
            assert!(err.contains(why) && err.contains("nothing was changed"), "{err}");
            assert_eq!(files(&paths.root), before);
            assert!(!paths.root.join(WORK_DIR).exists());
        };
        refused(b"<html>not found</html>", "not a valid zip");
        refused(&zip_with(&|f| f[1].1 = "4.0.0-beta.3"), "version '4.0.0-beta.3'");
        refused(&zip_with(&|f| {
            f.remove(0);
        }), "no OpenLauncher.exe");
        refused(&zip_with(&|f| f.push(("Photos/theirs.jpg", "x"))), "isn't part of OpenLauncher");
        // A file that isn't in its definitions.json
        let mut zw = ZipWriter::new_append(Cursor::new(zip_with(&|_| {}))).unwrap();
        zw.start_file("names/extra.tsv", SimpleFileOptions::default()).unwrap();
        refused(&zw.finish().unwrap().into_inner(), "incomplete");

        let good = zip_with(&|_| {});
        let err = Update::unpack(&paths.root, &good, TAG, |_, _| bail!("blocked by policy")).err().unwrap();
        assert!(format!("{err:#}").contains("blocked by policy"));
        assert_eq!(files(&paths.root), before);
        assert!(!can_install("v3.1.0") && can_install("v4.0.0") && can_install("v5.0.0-beta.1"));
        assert!(!can_install("v4.0.0;calc"));
    }

    #[cfg(windows)]
    #[test]
    fn a_file_in_use_puts_everything_back() {
        use std::os::windows::fs::OpenOptionsExt;
        let (_tmp, paths) = installed();
        let before = files(&paths.root);
        let update = unpack(&paths, &release_zip(&new_version_files(), "2026.12.20.1")).unwrap();
        let in_use = OpenOptions::new().read(true).share_mode(1).open(paths.root.join("names/a.tsv")).unwrap();
        let err = format!("{:#}", update.apply(&paths, |_| {}).unwrap_err());
        assert!(err.contains("was put back") && err.contains("names"), "{err}");
        assert_eq!(files(&paths.root), before);
        drop(in_use);
        update.apply(&paths, |_| {}).unwrap(); // and it can simply be tried again
        assert_eq!(without_manifest(files(&paths.root)), expected_after_update());
    }

    /// Cut the power after every single step: the next start has the old version or the new one, never a mix.
    #[test]
    fn a_power_cut_never_leaves_a_mix() {
        let zip = release_zip(&new_version_files(), "2026.12.20.1");
        let (mut old, mut new) = (0, 0);
        for step in 0.. {
            let (_tmp, paths) = installed();
            let before = files(&paths.root);
            let update = unpack(&paths, &zip).unwrap();
            RENAMES_LEFT.set(Some(step));
            let finished = catch_unwind(AssertUnwindSafe(|| update.apply(&paths, |_| {}).unwrap())).is_ok();
            RENAMES_LEFT.set(None);
            drop(update); // the process is gone, and its lock with it
            if finished {
                break;
            }
            assert!(recover(&paths.root).unwrap().is_some());
            let after = files(&paths.root);
            if after == before {
                old += 1;
            } else {
                assert_eq!(without_manifest(after), expected_after_update(), "step {step}");
                new += 1;
            }
            // Nothing in the way of the next try
            assert!(recover(&paths.root).unwrap().is_none());
            unpack(&paths, &zip).unwrap().apply(&paths, |_| {}).unwrap();
            assert_eq!(without_manifest(files(&paths.root)), expected_after_update());
        }
        assert!(old >= 15 && new == 0, "{old} {new}");

        // Cut between the last rename and deleting the marker: the update is complete
        let (_tmp, paths) = installed();
        let update = unpack(&paths, &zip).unwrap();
        update.apply(&paths, |_| {}).unwrap();
        fs::write(paths.root.join(WORK_DIR).join(SWAPPING), update.names.join("\n")).unwrap();
        drop(update);
        assert!(recover(&paths.root).unwrap().unwrap().contains("complete"));
        assert_eq!(without_manifest(files(&paths.root)), expected_after_update());
    }

    #[cfg(windows)]
    #[test]
    fn a_new_version_that_does_not_start_is_undone() {
        let (_tmp, paths) = installed();
        let before = files(&paths.root);
        let update = unpack(&paths, &release_zip(&new_version_files(), "2026.12.20.1")).unwrap();
        update.apply(&paths, |_| {}).unwrap();
        let run = |command: &str| Command::new("cmd").args(["/d", "/c", command]).stdout(Stdio::null()).spawn().unwrap();
        let err = update.wait_started(run("exit 3"), START_PATIENCE).unwrap_err();
        assert!(err.to_string().contains('3'), "{err}");
        update.put_back().unwrap();
        assert_eq!(files(&paths.root), before);

        update.apply(&paths, |_| {}).unwrap();
        let child = run("ping -n 4 127.0.0.1");
        fs::write(update.work.join(STARTED), child.id().to_string()).unwrap();
        let asked = Instant::now();
        update.wait_started(child, START_PATIENCE).unwrap();
        assert!(asked.elapsed() < Duration::from_secs(2));
        // Slow, but running
        update.wait_started(run("ping -n 4 127.0.0.1"), Duration::from_millis(300)).unwrap();
    }
}
