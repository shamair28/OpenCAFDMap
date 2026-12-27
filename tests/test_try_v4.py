"""Updates > Try OpenLauncher v4 (ocm/try_v4.py): v4 lands in its own folder, complete or not at all, and nothing of this
v3 install changes.

GitHub is never contacted and no OpenLauncher.exe is started: the release and its answer are synthetic."""
import hashlib
import io
import json
import os
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(os.path.dirname(HERE), "ocm"))
import config  # noqa: E402
import try_v4 as T  # noqa: E402
import ui_language  # noqa: E402
import updater as U  # noqa: E402

VER = "4.0.0-beta.9"


def release(version=VER, **more):
    b = io.BytesIO()
    with zipfile.ZipFile(b, "w") as z:
        for n, t in {"OpenLauncher.exe": "exe", "VERSION": version + "\n", "names/a.tsv": "x", **more}.items():
            z.writestr(n, t)
    return b.getvalue()


def files(folder):
    return {p.relative_to(folder).as_posix(): p.read_bytes() for p in Path(folder).rglob("*") if p.is_file()}


class Which(unittest.TestCase):
    def test_a_release_before_any_preview_and_never_v3(self):
        rels = [("v3.1.0", False), ("v4.0.0-beta.10", True), ("v4.0.0-beta.9", True), ("v3.2.0-rc.1", True)]
        self.assertEqual(T.latest(rels), "4.0.0-beta.10")
        self.assertEqual(T.latest(rels + [("v4.0.0", False), ("v4.1.0-beta.1", True)]), "4.0.0")
        self.assertIsNone(T.latest([("v3.1.0", False)]))

    def test_v3_itself_is_never_offered_v4(self):
        answer = json.dumps([{"tag_name": t, "prerelease": p} for t, p in
                             (("v4.0.0", False), ("v4.1.0-beta.1", True), ("v3.1.0", False))]).encode()
        for cur in ("3.1.0", "3.1.0-rc.1"):
            with mock.patch.object(U, "_get", return_value=answer), \
                 mock.patch.object(U, "launcher_installed", return_value=cur), \
                 mock.patch.object(U, "is_git_clone", return_value=False):
                self.assertEqual(U.launcher_check()[1], "3.1.0")


class Install(unittest.TestCase):
    def setUp(self):
        t = tempfile.TemporaryDirectory()
        self.addCleanup(t.cleanup)
        self.base = t.name
        self.root, self.local = os.path.join(t.name, "apps", "OpenCAFDMap"), os.path.join(t.name, "local")
        os.makedirs(os.path.join(self.root, "workspace"))
        os.makedirs(self.local)
        self.cfg = os.path.join(self.root, "config.json")
        self.write(self.cfg, json.dumps({"esys_dir": "C:\\E-Sys", "series": "F025", "workspace": self.root + "\\workspace",
                                         "try_untested_esys": True, "something_else": 1}))
        self.write(os.path.join(self.root, "workspace", "my_names.tsv"), "mine")
        self.dest = os.path.join(self.base, "apps", "OpenLauncher4")
        self.answer = subprocess.CompletedProcess([], 0, f"OpenLauncher {VER}\n", "")
        self.data, self.sum = release(), None
        for p in (mock.patch.object(config, "ROOT", self.root), mock.patch.object(config, "CONFIG_FILE", self.cfg),
                  mock.patch.dict(os.environ, {"LOCALAPPDATA": self.local}), mock.patch.object(U, "_get", self.get),
                  mock.patch.object(U, "local_changes", return_value=[]), mock.patch.object(T, "RENAME_PATIENCE", 0),
                  mock.patch.object(T.subprocess, "run", side_effect=lambda *a, **k: self.answer)):
            p.start()
            self.addCleanup(p.stop)
        self.before = files(self.root)

    def write(self, path, text):
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w", encoding="utf-8") as f:
            f.write(text)

    def get(self, url, *_a, **_k):
        self.assertTrue(url.startswith(f"https://github.com/{U.UPDATE_REPO}/releases/download/v{VER}/OpenCAFDMap.zip"), url)
        return ((self.sum or hashlib.sha256(self.data).hexdigest()) + "  OpenCAFDMap.zip\n").encode() if url.endswith(".sha256") else self.data

    def fails(self, words):
        """The install stops with this message and leaves nothing behind."""
        with self.assertRaisesRegex(U.UpdateError, words):
            T.install(VER, lambda *_: None)
        self.assertEqual(os.listdir(os.path.join(self.base, "apps")), ["OpenCAFDMap"])
        self.assertEqual(os.listdir(self.local), [])
        self.assertEqual(files(self.root), self.before)

    def test_own_folder_with_settings_and_v3_unchanged(self):
        said = []
        self.assertEqual(T.target(), self.dest)
        self.assertEqual(T.install(VER, said.append), self.dest)
        with open(os.path.join(self.dest, "config.json"), encoding="utf-8") as f:
            cfg = json.load(f)
        self.assertEqual((cfg["esys_dir"], cfg["series"], cfg["workspace"]), ("C:\\E-Sys", "F025", ""))
        self.assertNotIn("something_else", cfg)
        self.assertEqual(files(self.dest)["workspace/my_names.tsv"], b"mine")
        self.assertEqual(files(self.root), self.before)
        self.assertEqual(sorted(os.listdir(os.path.join(self.base, "apps"))), ["OpenCAFDMap", "OpenLauncher4"])
        self.assertEqual((T.find(), T.version_in(self.dest)), (self.dest, VER))
        self.assertIn(self.dest, said[-1])

    def test_without_settings_yet(self):
        os.remove(self.cfg)
        os.remove(os.path.join(self.root, "workspace", "my_names.tsv"))
        T.install(VER, lambda *_: None)
        self.assertEqual(sorted(files(self.dest)), ["OpenLauncher.exe", "VERSION", "names/a.tsv"])

    def test_edited_shared_files_are_mentioned(self):
        said = []
        with mock.patch.object(U, "local_changes", return_value=["names/mine.tsv"]):
            T.install(VER, said.append)
        self.assertTrue(any("names/mine.tsv" in s and "not copied" in s for s in said))

    def test_a_folder_in_use_is_never_touched(self):
        self.write(os.path.join(self.dest, "photo.jpg"), "holiday")
        other = os.path.join(self.local, "OpenLauncher4")
        self.assertEqual(T.install(VER, lambda *_: None), other)
        self.assertEqual(files(self.dest), {"photo.jpg": b"holiday"})
        self.assertEqual(T.find(), other)

    def test_no_free_folder(self):
        for d in T.places():
            self.write(os.path.join(d, "photo.jpg"), "holiday")
        with self.assertRaisesRegex(U.UpdateError, "no free folder"):
            T.target()

    def test_a_folder_that_cant_be_written_to(self):
        real = tempfile.mkdtemp

        def mkdtemp(prefix, dir):
            if dir == os.path.dirname(self.dest):
                raise PermissionError(13, "denied")
            return real(prefix=prefix, dir=dir)
        with mock.patch.object(T.tempfile, "mkdtemp", side_effect=mkdtemp):
            self.assertEqual(T.install(VER, lambda *_: None), os.path.join(self.local, "OpenLauncher4"))

    def test_damaged_download(self):
        self.sum = "0" * 64
        self.fails("checksum mismatch")
        self.sum = "<html>not found</html>"
        self.fails("checksum file was not understood")
        self.sum, self.data = None, b"not a zip"
        self.fails("isn't a valid zip")

    def test_not_the_release_it_says(self):
        self.data = release("4.0.0-beta.8")
        self.fails("isn't OpenLauncher v" + VER)
        self.data = release(**{"../evil.txt": "x"})
        self.fails("unexpected path")

    def test_a_program_that_doesnt_start_here(self):
        self.answer = subprocess.CompletedProcess([], 1, "", "The application was unable to start")
        self.fails("doesn't start on this PC")
        self.answer = subprocess.CompletedProcess([], 0, "OpenLauncher 4.0.0-beta.8\n", "")
        self.fails("doesn't start on this PC")
        with mock.patch.object(T.subprocess, "run", side_effect=OSError(193, "not a valid Win32 application")):
            self.fails("doesn't start on this PC")

    def test_only_v4_tags(self):
        for v in ("3.1.0", "5.0.0", "4.0.0/../../x"):
            with self.assertRaisesRegex(U.UpdateError, "not an OpenLauncher v4 release"):
                T.install(v, lambda *_: None)


class Chinese(unittest.TestCase):
    def test_every_text_of_the_question_is_translated(self):
        for t in ("Try OpenLauncher v4", "Start OpenLauncher v4", "NEW: OPENLAUNCHER V4", "Install it now?", "Start it now?", "v4 is still in beta.",
                  f"OpenLauncher v{VER} gets a folder of its own:\nC:\\My Apps\\OpenLauncher4", f"OpenLauncher v{VER} is installed.",
                  "Your settings and my_names.tsv are copied, and a shortcut goes on your desktop.",
                  "This v3 stays as it is. To go back, just open it again.",
                  "Faster, and without Python. v3 stays installed",
                  "There's no OpenLauncher v4 to install yet. Check again later."):
            self.assertNotEqual(ui_language.chinese(t), t)


if __name__ == "__main__":
    unittest.main()
