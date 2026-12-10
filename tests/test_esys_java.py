"""Regression tests for starting E-Sys on different Java versions (ocm/esys.py): Java 8-14 use the JRE's own Nashorn;
Java 15+ (E-Sys 26.x: Java 17) is experimental - only with the setting on, with the standalone Nashorn from lib\\nashorn
(git clone) or downloaded into the workspace (release installs) -
and E-Sys.bat's --add-opens is kept as one option.

    python -m unittest discover -s tests -v

No E-Sys needed: Java versions, jars and E-Sys.bat are faked."""
import os
import shutil
import sys
import tempfile
import unittest
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(os.path.dirname(HERE), "ocm"))
import esys  # noqa: E402

JARS = [r"x\nashorn-core-15.7.jar", r"x\asm-7.3.1.jar"]


class Gate(unittest.TestCase):
    def check(self, java, on, jars=JARS):
        with mock.patch.object(esys, "java_major", return_value=java), \
             mock.patch.object(esys, "nashorn_jars", return_value=jars), \
             mock.patch.object(esys, "esys_version", return_value="26.04.02"):
            return esys.check_java("E", {"experimental_java17": on})

    def test_java_8_to_14_always_start(self):
        for j in (8, 11, 14):
            self.assertEqual(self.check(j, False), j)

    def test_java_17_needs_the_setting(self):
        with self.assertRaises(SystemExit) as e:
            self.check(17, False)
        self.assertIn(esys.EXPERIMENTAL_LABEL, str(e.exception))
        self.assertEqual(self.check(17, True), 17)

    def test_java_17_gets_the_jars(self):
        """A release install has no lib\\nashorn: the first start of a Java 17 E-Sys downloads it."""
        with mock.patch.object(esys, "ensure_nashorn") as ensure:
            self.assertEqual(self.check(17, True, jars=[]), 17)
        ensure.assert_called_once()
        with mock.patch.object(esys, "ensure_nashorn") as ensure:
            self.check(11, True, jars=[])
            with self.assertRaises(SystemExit):
                self.check(17, False, jars=[])
        ensure.assert_not_called()      # only for an E-Sys on Java 15+, and only with the setting on

    def test_runner(self):
        with mock.patch.object(esys, "java_major", return_value=11):
            self.assertEqual(esys.script_runner("E"), ("jdk.nashorn.tools.Shell", []))
        with mock.patch.object(esys, "java_major", return_value=17), \
             mock.patch.object(esys, "nashorn_jars", return_value=JARS):
            self.assertEqual(esys.script_runner("E"), (esys.STANDALONE_SHELL, JARS))


class Jars(unittest.TestCase):
    def test_source_jars_never_on_the_classpath(self):
        tmp = tempfile.mkdtemp(prefix="ocm-jars-")
        try:
            for f in ("nashorn-core-15.7.jar", "asm-7.3.1.jar", "nashorn-core-15.7-sources.jar", "README.md"):
                open(os.path.join(tmp, f), "w").close()
            os.makedirs(os.path.join(tmp, "src"))
            open(os.path.join(tmp, "src", "nashorn-core-15.7-sources.jar"), "w").close()
            with mock.patch.object(esys, "NASHORN_DIR", tmp):
                self.assertEqual([os.path.basename(j) for j in esys.nashorn_jars()],
                                 ["asm-7.3.1.jar", "nashorn-core-15.7.jar"])
        finally:
            shutil.rmtree(tmp, ignore_errors=True)

    def test_shipped_jars(self):
        names = [os.path.basename(j) for j in esys.nashorn_jars()]
        self.assertIn("nashorn-core-15.7.jar", names)
        self.assertFalse(any(n.endswith("-sources.jar") for n in names))


REPO_NASHORN = os.path.join(os.path.dirname(HERE), "lib", "nashorn")


class Download(unittest.TestCase):
    """Release installs download the standalone Nashorn from the repository, checked against NASHORN_FILES."""

    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="ocm-dl-")
        self.cfg = dict(esys.config.load(), workspace=os.path.join(self.tmp, "ws"))
        self.no_repo_copy = mock.patch.object(esys, "NASHORN_DIR", os.path.join(self.tmp, "release-install-has-none"))
        self.no_repo_copy.start()

    def tearDown(self):
        self.no_repo_copy.stop()
        shutil.rmtree(self.tmp, ignore_errors=True)

    @staticmethod
    def served(url, limit, timeout=30):
        with open(os.path.join(REPO_NASHORN, url.rsplit("/", 1)[1]), "rb") as f:
            return f.read()

    def test_table_matches_the_repository(self):
        import hashlib
        for name, (size, sha) in esys.NASHORN_FILES.items():
            with open(os.path.join(REPO_NASHORN, name), "rb") as f:
                data = f.read()
            self.assertEqual((len(data), hashlib.sha256(data).hexdigest()), (size, sha), name)
        self.assertIn(esys.NASHORN_COMMIT, esys.NASHORN_URL)

    def test_downloads_once_into_the_workspace(self):
        import updater
        self.assertEqual(esys.nashorn_jars(self.cfg), [])
        with mock.patch.object(updater, "_get", side_effect=self.served) as get:
            esys.ensure_nashorn(self.cfg, out=lambda _l: None)
            self.assertEqual(get.call_count, len(esys.NASHORN_FILES))
            esys.ensure_nashorn(self.cfg, out=lambda _l: None)
            self.assertEqual(get.call_count, len(esys.NASHORN_FILES))      # already there: no second download
        jars = esys.nashorn_jars(self.cfg)
        self.assertIn("nashorn-core-15.7.jar", [os.path.basename(j) for j in jars])
        self.assertTrue(all(os.path.dirname(j) == esys.nashorn_download_dir(self.cfg) for j in jars))

    def test_a_bad_download_installs_nothing(self):
        import updater
        with mock.patch.object(updater, "_get", return_value=b"not a jar"), self.assertRaises(SystemExit):
            esys.ensure_nashorn(self.cfg, out=lambda _l: None)
        self.assertEqual(esys.nashorn_jars(self.cfg), [])
        self.assertFalse(os.path.exists(esys.nashorn_download_dir(self.cfg)))

    def test_no_connection_says_so(self):
        import updater
        with mock.patch.object(updater, "_get", side_effect=updater.UpdateError("can't reach GitHub")), \
                self.assertRaises(SystemExit) as e:
            esys.ensure_nashorn(self.cfg, out=lambda _l: None)
        self.assertIn("can't reach GitHub", str(e.exception))

    def test_release_zip_leaves_it_out(self):
        sys.path.insert(0, os.path.join(os.path.dirname(HERE), "installer"))
        import build_release
        self.assertTrue("lib/nashorn/nashorn-core-15.7.jar".startswith(build_release.SKIP))


class Bat(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="ocm-bat-")
        os.makedirs(os.path.join(self.tmp, "lib", "environment"))

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def test_add_opens_is_one_option(self):
        with open(os.path.join(self.tmp, "E-Sys.bat"), "w", encoding="latin-1") as f:
            f.write("@echo off\r\nset OPTION_ADD_OPENS=--add-opens java.base/java.lang=ALL-UNNAMED\r\n"
                    "set OPTION_MEMORY=-Xmx1024m\r\nset SP=%~dp0lib\r\nset CLASSPATH=%SP%\\*\r\n"
                    "cd /D %~dp0lib\\environment\r\n"
                    "start javaw %OPTION_ADD_OPENS% %OPTION_MEMORY% -splash:../splash.gif com.bmw.esys.gui.control.Framework\r\n")
        with mock.patch.object(esys.config, "esys_properties", return_value={}):
            spec = esys.parse_bat(self.tmp)
        self.assertEqual(spec["main"], "com.bmw.esys.gui.control.Framework")
        self.assertEqual(spec["vm_options"], ["--add-opens", "java.base/java.lang=ALL-UNNAMED", "-Xmx1024m"])
        self.assertEqual(esys.module_options(spec), ["--add-opens", "java.base/java.lang=ALL-UNNAMED"])


if __name__ == "__main__":
    unittest.main()
