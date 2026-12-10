"""definitions.json versions (ocm/defs_manifest.py): installs only download a higher version, so it never goes back."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ocm"))
import defs_manifest as D  # noqa: E402


class NextVersion(unittest.TestCase):
    def test_new_day_starts_at_1(self):
        self.assertEqual(D.next_version("2026.12.09.3", today="2026.12.10"), "2026.12.10.1")

    def test_same_day_counts_up(self):
        self.assertEqual(D.next_version("2026.12.10.1", today="2026.12.10"), "2026.12.10.2")

    def test_never_goes_back_when_the_clock_is_behind(self):
        # the bot (UTC) already used 2026.12.10; a local bump still on 2026-12-09 continues from there
        self.assertEqual(D.next_version("2026.12.10.1", today="2026.12.09"), "2026.12.10.2")

    def test_no_or_odd_version(self):
        self.assertEqual(D.next_version(None, today="2026.12.10"), "2026.12.10.1")
        self.assertEqual(D.next_version("dev", today="2026.12.10"), "2026.12.10.1")


if __name__ == "__main__":
    unittest.main()
