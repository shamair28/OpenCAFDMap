"""Definitions made on demand are relabelled after a definitions update, with or without a definition DB (issue #7)."""
import os
import sys
import tempfile
import types
import unittest
from unittest import mock

sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "ocm"))
import pipeline  # noqa: E402


class Workspace(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.P = types.SimpleNamespace(workspace=self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def _cafd(self, series, name="cafd_00002660_007_003_075.xml.gz"):
        d = os.path.join(self.tmp.name, "runtime_cafd", series)
        os.makedirs(d, exist_ok=True)
        if name:
            open(os.path.join(d, name), "wb").close()

    def _P(self):
        return types.SimpleNamespace(workspace=self.tmp.name, db=os.path.join(self.tmp.name, "cafd_defs_G020.sqlite"),
                                     cfg={"series": "G020", "cheat_sheets_dir": ""},
                                     contributed_xmls=lambda _kind: [])

    def _run(self, fn):
        lines = []
        with mock.patch.object(pipeline.config, "paths", return_value=self._P()), \
                mock.patch.object(pipeline, "_py") as py:
            fn(lines.append)
        return [c.args[:2] for c in py.call_args_list], lines


class OnDemandRelabel(Workspace):
    def test_no_runtime_folder(self):
        self.assertEqual(pipeline.on_demand_series(self.P), [])

    def test_only_series_with_cafds(self):
        self._cafd("G020")
        self._cafd("G001")
        self._cafd("F030", name=None)          # empty folder
        self._cafd("F056", name="notes.txt")   # nothing E-Sys saved
        self.assertEqual(pipeline.on_demand_series(self.P), ["G001", "G020"])

    def test_relabel_runs_runtime_defs_per_series(self):
        with mock.patch.object(pipeline, "_py") as py:
            pipeline.relabel_on_demand(lambda _l: None, ["G001", "G020"])
        self.assertEqual([c.args[:2] for c in py.call_args_list],
                         [("runtime_defs.py", ["--all", "--series", "G001"]),
                          ("runtime_defs.py", ["--all", "--series", "G020"])])

    def _apply_names(self):
        return self._run(lambda out: pipeline.build(out, full=False))

    def test_apply_names_without_db_relabels_on_demand(self):
        self._cafd("G001")
        calls, _ = self._apply_names()
        self.assertEqual(calls, [("runtime_defs.py", ["--all", "--series", "G001"])])

    def test_apply_names_without_db_or_on_demand_cafds(self):
        calls, lines = self._apply_names()
        self.assertEqual(calls, [])
        self.assertTrue(any(ln.startswith("Nothing to apply names to yet") for ln in lines))

    def test_apply_names_with_db_relabels_every_on_demand_series(self):
        open(self._P().db, "wb").close()
        self._cafd("G001")
        self._cafd("G020")
        calls, _ = self._apply_names()
        self.assertEqual(calls, [("build_defdb.py", ["--relabel"]), ("export_defs.py", []),
                                 ("runtime_defs.py", ["--all", "--series", "G001"]),
                                 ("runtime_defs.py", ["--all", "--series", "G020"])])


class RefreshAfterUpdate(Workspace):
    """The launcher applies the installed names by itself on the first start after a launcher or definitions update."""

    def _stamp(self, launcher="3.0.1", definitions="2026.12.10.4"):
        return mock.patch.object(pipeline, "current_stamp",
                                 return_value={"launcher": launcher, "definitions": definitions})

    def test_nothing_to_refresh_without_definitions(self):
        with self._stamp():
            self.assertFalse(pipeline.needs_refresh(self._P()))
            calls, _ = self._run(pipeline.refresh)
        self.assertEqual(calls, [])
        self.assertFalse(pipeline.needs_refresh(self._P()))

    def test_definitions_from_before_the_stamp_are_refreshed_once(self):
        self._cafd("G001")
        with self._stamp():
            self.assertTrue(pipeline.needs_refresh(self._P()))      # made by 3.0.0: no stamp yet
            calls, _ = self._run(pipeline.refresh)
            self.assertEqual(calls, [("runtime_defs.py", ["--all", "--series", "G001"])])
            self.assertFalse(pipeline.needs_refresh(self._P()))

    def test_launcher_or_definitions_update_needs_refresh(self):
        self._cafd("G001")
        with self._stamp():
            pipeline.save_stamp(self._P())
        with self._stamp(launcher="3.0.2"):
            self.assertTrue(pipeline.needs_refresh(self._P()))
        with self._stamp(definitions="2026.12.11.1"):
            self.assertTrue(pipeline.needs_refresh(self._P()))

if __name__ == "__main__":
    unittest.main()
