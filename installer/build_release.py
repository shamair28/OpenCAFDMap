#!/usr/bin/env python3
"""Build the release assets: dist/OpenCAFDMap.zip (OpenLauncher.exe, the tracked files an install needs, VERSION and
THIRD-PARTY-LICENSES.txt) and its SHA-256.

    cargo build --release
    python installer/build_release.py v4.0.0-beta.1

Run by .github/workflows/release.yml when a v4 tag is pushed.
"""
import glob
import hashlib
import json
import os
import re
import subprocess
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DIST = os.path.join(ROOT, "dist")
EXE = os.path.join(ROOT, "target", "release", "OpenLauncher.exe")
SKIP = (".github/", ".cargo/", "installer/", ".gitattributes", ".gitignore", "build.ps1",   # not needed in an install
        "crates/", "Cargo.", "ocm/", "tests/", "assets/make_icon.py",
        "lib/nashorn/")   # only E-Sys on Java 15+ needs it: downloaded on first use (ocm-core esys.rs ensure_nashorn)
LICENCE_FILES = ("LICENSE*", "LICENCE*", "COPYING*", "NOTICE*", "UNLICENSE*", "license*", "licence*", "*/LICENSE*",
                 "*/OFL*", "*/UFL*")


def third_party():
    """The licences of every crate that ends up in OpenLauncher.exe, from their own source folders."""
    def cargo(*args):
        return subprocess.run(["cargo", *args], cwd=ROOT, capture_output=True, check=True).stdout.decode("utf-8")
    meta = json.loads(cargo("metadata", "--format-version", "1", "--locked", "--filter-platform", "x86_64-pc-windows-msvc"))
    linked = set(cargo("tree", "-p", "openlauncher", "-e", "normal", "--target", "x86_64-pc-windows-msvc", "--prefix",
                       "none", "--format", "{p}", "--locked").split("\n"))
    linked = {tuple(x.split()[:2]) for x in linked if x.strip()}
    texts, listing, missing = {}, [], []
    for p in sorted(meta["packages"], key=lambda p: (p["name"], p["version"])):
        if p["source"] is None or (p["name"], "v" + p["version"]) not in linked:
            continue
        name = f"{p['name']} {p['version']}"
        listing.append(f"{name}: {p['license'] or 'see its licence file'}  {p['repository'] or ''}".rstrip())
        folder, found = os.path.dirname(p["manifest_path"]), set()
        for pat in LICENCE_FILES:
            for f in glob.glob(os.path.join(glob.escape(folder), pat)):
                if os.path.isfile(f) and not f.lower().endswith((".rs", ".py", ".toml")):
                    found.add(os.path.normcase(os.path.realpath(f)))
        for f in sorted(found):
            with open(f, encoding="utf-8", errors="replace") as fh:
                texts.setdefault(fh.read().replace("\r\n", "\n").strip(), []).append(name)
        if not found:
            missing.append(name)
    out = ["OpenLauncher.exe is built from the open source packages below. Their licences follow the list.", ""] + listing
    if missing:
        out += ["", "No licence file in the package itself (the licence named above applies): " + ", ".join(missing)]
    for text, names in sorted(texts.items(), key=lambda x: x[1]):
        out += ["", "=" * 100, "Applies to: " + ", ".join(sorted(set(names))), "", text]
    return "\n".join(out) + "\n", len(listing), missing


def check_updatable(version, names):
    """An installed OpenLauncher refuses to update to a release that breaks these rules, so don't build one."""
    said = subprocess.run([EXE, "--version"], capture_output=True, check=True, timeout=60).stdout.decode().split()
    if version != "dev" and said[-1] != version:
        sys.exit(f"OpenLauncher.exe is version {said[-1]}, not {version}: set it in Cargo.toml and build again")
    with open(os.path.join(ROOT, "crates", "ocm-core", "src", "updater.rs"), encoding="utf-8") as f:
        listed = re.search(r"const PROGRAM_ENTRIES: &\[&str\] = &\[(.*?)\];", f.read(), re.S).group(1)
    unknown = {n.split("/")[0].lower() for n in names} - set(re.findall(r'"([^"]+)"', listed))
    if unknown:
        sys.exit(f"add to PROGRAM_ENTRIES in updater.rs, or the next update won't replace it: {', '.join(sorted(unknown))}")


def main():
    version = (sys.argv[1] if len(sys.argv) > 1 else "dev").lstrip("v")
    if not os.path.isfile(EXE):
        sys.exit(f"{EXE} not found: run cargo build --release first")
    files = subprocess.run(["git", "-C", ROOT, "ls-files", "-z"], capture_output=True, check=True).stdout
    files = [f for f in files.decode("utf-8").split("\0") if f and not f.startswith(SKIP)]
    licences, n, missing = third_party()
    os.makedirs(DIST, exist_ok=True)
    out = os.path.join(DIST, "OpenCAFDMap.zip")
    check_updatable(version, [*files, "OpenLauncher.exe", "VERSION", "THIRD-PARTY-LICENSES.txt"])
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        z.write(EXE, "OpenLauncher.exe")
        for f in sorted(files):
            z.write(os.path.join(ROOT, f), f)   # bytes as checked out (definitions stay byte-exact)
        z.writestr("VERSION", version + "\n")
        z.writestr("THIRD-PARTY-LICENSES.txt", licences)
    digest = hashlib.sha256(open(out, "rb").read()).hexdigest()
    with open(out + ".sha256", "w", newline="\n") as f:
        f.write(f"{digest}  OpenCAFDMap.zip\n")
    print(f"OpenLauncher {version}: {len(files) + 3} files -> {out} ({os.path.getsize(out) // 1024} KB) sha256 {digest}")
    print(f"licences of {n} packages" + (f"; no licence file in: {', '.join(missing)}" if missing else ""))


if __name__ == "__main__":
    main()
