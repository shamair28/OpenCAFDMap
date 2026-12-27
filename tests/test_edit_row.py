"""A value with long labels can be chosen in E-Sys's editor (issue 40): agent.js makes room for the drop-down list.
Runs tests/edit_row.js with Java's script engine; skipped where there's no Java 8 or newer."""
import glob
import os
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def script_runner():
    """java, its options and Nashorn's main class: Java 8 to 14 has its own, newer ones get lib/nashorn"""
    exe = "java.exe" if os.name == "nt" else "java"
    home = os.environ.get("JAVA_HOME")
    java = next((j for j in ([os.path.join(home, "bin", exe)] if home else []) + [shutil.which("java")] if j and os.path.exists(j)), None)
    if not java:
        return None
    env = {k: v for k, v in os.environ.items() if k not in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS")}
    m = re.search(r'version "(?:1\.)?(\d+)', subprocess.run([java, "-version"], capture_output=True, text=True, env=env).stderr)
    major = int(m[1]) if m else 0
    if 8 <= major <= 14:
        return [java, "-Djava.awt.headless=true", "jdk.nashorn.tools.Shell"], env
    jars = glob.glob(os.path.join(ROOT, "lib", "nashorn", "*.jar"))
    if major < 15 or not jars:
        return None
    return [java, "-Djava.awt.headless=true", "-cp", os.pathsep.join(jars), "org.openjdk.nashorn.tools.Shell"], env


class EditRow(unittest.TestCase):
    def test_the_list_of_long_value_labels_is_in_its_row(self):
        runner = script_runner()
        if not runner:
            self.skipTest("no Java 8 or newer")
        cmd, env = runner
        with tempfile.TemporaryDirectory() as d:
            r = subprocess.run(cmd + [os.path.join(ROOT, "tests", "edit_row.js"), "--", os.path.join(ROOT, "esys"), os.path.join(d, "agent.log")],
                               capture_output=True, text=True, env=env, timeout=120)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(r.stdout.count("ok   "), 6, r.stdout + r.stderr)


if __name__ == "__main__":
    unittest.main()
