r"""OpenLauncher v4 next to this v3 install (OpenLauncher > Updates > Try OpenLauncher v4).

v4 is a program of its own (OpenLauncher.exe, no Python), not an update of v3. So it gets its own folder, and this
install stays exactly as it is: going back means opening v3 again. From then on v4 updates itself.

  - Which one: the newest v4 release, or the newest v4 preview while there is no release (by tag, updater.newest).
  - The zip is checked against its SHA-256 and unpacked next to the final folder. The new OpenLauncher.exe has to start
    and give its version before the folder gets its real name, so there is never half an install.
  - Settings and my_names.tsv are copied. The workspace is not shared: each version keeps its own.
"""
import hashlib
import io
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import config  # noqa: E402
import updater  # noqa: E402

MAJOR = 4
FOLDER = "OpenLauncher4"
EXE = "OpenLauncher.exe"
ZIP = "OpenCAFDMap.zip"
SHORTCUT = "OpenLauncher v4"
NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)
RENAME_PATIENCE = 10            # seconds a virus scanner may keep looking at the new files


def latest(rels=None):
    """'4.0.0', or '4.0.0-beta.5' while there is no v4 release; None if there's neither."""
    rels = updater.releases() if rels is None else rels
    return updater.newest(MAJOR, False, rels) or updater.newest(MAJOR, True, rels)


def places():
    """Where v4 can go: next to this install, else where setup installs by default."""
    dirs = [os.path.join(os.path.dirname(config.ROOT), FOLDER)]
    if os.environ.get("LOCALAPPDATA"):
        dirs.append(os.path.join(os.environ["LOCALAPPDATA"], FOLDER))
    return dirs


def version_in(folder):
    """The version of the v4 in this folder, or None."""
    try:
        with open(os.path.join(folder, "VERSION"), encoding="utf-8") as f:
            v = f.read().strip().lstrip("v")
    except (OSError, ValueError):
        return None
    return v if v.startswith(f"{MAJOR}.") and os.path.isfile(os.path.join(folder, EXE)) else None


def find():
    """The folder v4 is already installed in, or None."""
    return next((d for d in places() if version_in(d)), None)


def _stage():
    """(final folder, a new folder next to it to work in): the first place that is free and can be written to."""
    for dest in places():
        try:
            if os.path.exists(dest) and (not os.path.isdir(dest) or os.listdir(dest)):
                continue                              # something of yours: never touched
            return dest, tempfile.mkdtemp(prefix=f".{FOLDER}-", dir=os.path.dirname(dest))
        except OSError:
            continue
    raise updater.UpdateError("no free folder for it: " + " and ".join(places()) + " can't be used")


def target():
    """The folder an install would go to (for the question before it)."""
    dest, stage = _stage()
    os.rmdir(stage)
    return dest


def _download(version, out):
    tag = f"v{version}"
    if not updater.TAG_RE.match(tag) or not version.startswith(f"{MAJOR}."):
        raise updater.UpdateError(f"not an OpenLauncher v{MAJOR} release: {tag}")
    url = f"https://github.com/{updater.UPDATE_REPO}/releases/download/{tag}/{ZIP}"
    want = re.match(r"[0-9a-fA-F]{64}\b", updater._get(url + ".sha256", 4096).decode("ascii", "replace").strip())
    if not want:
        raise updater.UpdateError("the release's checksum file was not understood; nothing was installed")
    out(f"Downloading OpenLauncher {tag} from github.com/{updater.UPDATE_REPO} ...")
    data = updater._get(url, updater.MAX_ZIP, timeout=120)
    if hashlib.sha256(data).hexdigest() != want[0].lower():
        raise updater.UpdateError("checksum mismatch - download corrupted, nothing was installed")
    return data


def _unpack(data, version, stage):
    try:
        z = zipfile.ZipFile(io.BytesIO(data))
        names = z.namelist()
        if any(n.startswith(("/", "\\")) or ":" in n or ".." in re.split(r"[/\\]", n) for n in names):
            raise updater.UpdateError("refusing unexpected path in the download; nothing was installed")
        z.extractall(stage)
    except zipfile.BadZipFile as e:
        raise updater.UpdateError("the download isn't a valid zip; nothing was installed") from e
    if version_in(stage) != version:
        raise updater.UpdateError(f"the download isn't OpenLauncher v{version}; nothing was installed")


def _starts(stage, version):
    """Run the new program once: it must be able to start on this PC."""
    try:
        r = subprocess.run([os.path.join(stage, EXE), "--version"], capture_output=True, text=True, timeout=60,
                           cwd=stage, creationflags=NO_WINDOW)
        said = r.stdout.strip()
    except (OSError, subprocess.SubprocessError) as e:
        raise updater.UpdateError(f"OpenLauncher v{version} doesn't start on this PC ({e}); nothing was installed") from e
    if r.returncode != 0 or not said.endswith(f" {version}"):
        raise updater.UpdateError(f"OpenLauncher v{version} doesn't start on this PC "
                                  f"({said or r.stderr.strip()[-200:] or 'no answer'}); nothing was installed")


def copy_settings(folder, out=print):
    """This install's settings and private names for the v4 in `folder`."""
    if os.path.exists(config.CONFIG_FILE):
        with open(config.CONFIG_FILE, encoding="utf-8") as f:
            cfg = json.load(f)
        keep = {k: cfg[k] for k in config.DEFAULTS if k in cfg}
        keep["workspace"] = ""                        # its own: v3's stays v3's
        with open(os.path.join(folder, "config.json"), "w", encoding="utf-8") as f:
            json.dump(keep, f, indent=2)
        out("Your settings were copied")
    mine = config.paths().my_names
    if os.path.exists(mine):
        os.makedirs(os.path.join(folder, "workspace"), exist_ok=True)
        shutil.copy2(mine, os.path.join(folder, "workspace", "my_names.tsv"))
        out("Your my_names.tsv was copied")
    changed = updater.local_changes()
    if changed:
        out(f"{len(changed)} file(s) you changed or added in names/definitions/data (e.g. {changed[0]}) were not copied")


def _rename(stage, dest):
    if os.path.isdir(dest):
        os.rmdir(dest)                                # _stage made sure it's empty
    end = time.monotonic() + RENAME_PATIENCE
    while True:
        try:
            return os.rename(stage, dest)
        except OSError:
            if time.monotonic() > end:
                raise
            time.sleep(0.5)


def install(version, out=print):
    """Install that v4 release into its own folder. Returns the folder."""
    data = _download(version, out)
    dest, stage = _stage()
    try:
        _unpack(data, version, stage)
        _starts(stage, version)
        copy_settings(stage, out)
        _rename(stage, dest)
    finally:
        shutil.rmtree(stage, ignore_errors=True)      # gone already if it became `dest`
    out(f"OpenLauncher v{version} is installed in {dest}")
    return dest


def start(folder):
    return subprocess.Popen([os.path.join(folder, EXE)], cwd=folder)


def shortcut(folder):
    """'OpenLauncher v4' on the desktop. Returns its path, or None if Windows didn't let us (v4 has a button for it)."""
    ps = ("$l=Join-Path ([Environment]::GetFolderPath('Desktop')) ($env:OCM_N+'.lnk'); "
          "$s=(New-Object -ComObject WScript.Shell).CreateShortcut($l); $s.TargetPath=$env:OCM_T; "
          "$s.WorkingDirectory=$env:OCM_W; $s.Description='OpenLauncher - Open CAFD Map'; $s.Save(); Write-Output $l")
    env = dict(os.environ, OCM_N=SHORTCUT, OCM_T=os.path.join(folder, EXE), OCM_W=folder)
    try:
        r = subprocess.run(["powershell", "-NoProfile", "-NonInteractive", "-Command", ps], env=env,
                           capture_output=True, text=True, timeout=60, creationflags=NO_WINDOW)
    except (OSError, subprocess.SubprocessError):
        return None
    return r.stdout.strip() if r.returncode == 0 else None
