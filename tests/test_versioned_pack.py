"""pack-caf with CAFD versions (ocm/untrimmed.py): a field BMW named differently in versions with the same layout
keeps every name with its versions (W / X rows in definitions/untrimmed/bmw/), and check_names accepts them there.
OpenLauncher 3.0.0 reads the F / V rows only; the v3 previews pick the name per CAFD version.

    python -m unittest discover -s tests -v

Synthetic CAFDs only: no psdzdata, no decrypted CAFDs."""
import contextlib
import glob
import gzip
import io
import os
import shutil
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(os.path.dirname(HERE), "ocm"))
import untrimmed as U  # noqa: E402

CID = "00002458"


def quiet(fn, *a):
    with contextlib.redirect_stdout(io.StringIO()):
        return fn(*a)


def caf_xml(funcs, group="Applikation"):
    """A tiny decrypted psdzdata CAFD (<caf> XML) for pack-caf: funcs [(start, end, mask, name, {hex: value name})]."""
    out = ['<caf xmlns="http://bmw.com/2005/psdz.data.caf"><data>',
           f'<datagroup address="3000" name="{group}">']
    for st, en, mk, name, vals in funcs:
        out.append(f'<function name="{name}"><storageInfo><start>{st}</start><end>{en}</end><mask>{mk}</mask>'
                   '</storageInfo>')
        out += [f'<condParam><paramName>{vn}</paramName><values><unitVal position="0">{hx}</unitVal></values>'
                '</condParam>' for hx, vn in vals.items()]
        out.append('</function>')
    return "".join(out + ["</datagroup></data></caf>"])


class VersionedBmwNames(unittest.TestCase):
    """A field BMW named differently in versions with the same layout: every name is kept with its versions (W / X
    rows in bmw\\); a packaged version gets its own name, any other the nearest packaged version's, marked."""
    LAYOUT = [(0, 0, "00000001b"), (0, 0, "00000010b")]
    ONOFF = {"00": "nicht_aktiv", "01": "aktiv"}

    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="ocm-untrimmed-")
        self.saved = {n: getattr(U, n) for n in ("COMPAT_DIR", "PACK_DIR", "TRANSFERRED_DIR", "REJECTED_DIR")}
        U.COMPAT_DIR, U.PACK_DIR = self.tmp, os.path.join(self.tmp, "bmw")
        U.TRANSFERRED_DIR = os.path.join(self.tmp, "transferred")
        U.REJECTED_DIR = os.path.join(U.TRANSFERRED_DIR, "rejected")
        self.src = tempfile.mkdtemp(prefix="ocm-caf-")
        self.key = ("3000", U.layout_hash(self.LAYOUT))

    def tearDown(self):
        for n, v in self.saved.items():
            setattr(U, n, v)
        shutil.rmtree(self.src, ignore_errors=True)
        shutil.rmtree(self.tmp, ignore_errors=True)

    def dump(self, version, flag_name, off="nicht_aktiv"):
        p = os.path.join(self.src, f"cafd_{CID.lower()}.caf.{version}.xml")
        with open(p, "w", encoding="utf-8") as f:
            f.write(caf_xml([(0, 0, "00000001b", "SAME_NAME", self.ONOFF),
                             (0, 0, "00000010b", flag_name, {"00": off, "01": "aktiv"})]))

    def pack(self, *dumps):
        for d in dumps:
            self.dump(*d)
        quiet(U.pack_caf, self.src)
        for p in glob.glob(os.path.join(self.src, "*.xml")):
            os.remove(p)
        groups, _ = U.load(CID)
        return groups[self.key]

    def test_pick(self):
        ch = {"OLD": {"001_000_001", "001_000_002"}, "NEW": {"001_000_005"}}
        self.assertEqual(U.pick(ch, "NEW", "001_000_002"), ("OLD", "001_000_002", None))
        self.assertEqual(U.pick(ch, "NEW", "001_000_004"), ("NEW", None, "001_000_005"))
        self.assertEqual(U.pick(ch, "NEW", "001_000_003"), ("OLD", None, "001_000_002"))   # tie: the older
        self.assertEqual(U.pick(ch, "LEGACY", "001_000_003"), ("LEGACY", None, None))      # packed without versions
        self.assertEqual(U.pick({}, "NEW", "001_000_003"), ("NEW", "001_000_003", None))

    def test_pack_keeps_every_name_with_its_versions(self):
        g = self.pack(("001_000_001", "OLD_NAME", "aus"), ("001_000_002", "OLD_NAME", "aus"),
                      ("001_000_005", "NEW_NAME"))
        k = (0, 0, "00000010b")
        self.assertEqual(g["D"], {"001_000_001", "001_000_002", "001_000_005"})
        self.assertEqual(g["F"][k], "NEW_NAME")                   # the newest version's, for launchers without W
        self.assertEqual(g["W"][k], {"OLD_NAME": {"001_000_001", "001_000_002"}, "NEW_NAME": {"001_000_005"}})
        self.assertEqual(g["X"][k + ("00",)], {"aus": {"001_000_001", "001_000_002"},
                                               "nicht_aktiv": {"001_000_005"}})
        self.assertNotIn((0, 0, "00000001b"), g["W"])           # the same name in every version: no W rows
        # a later pack adds its versions; the packaged F name stays
        g = self.pack(("001_000_009", "OLD_NAME", "aus"))
        self.assertEqual(g["F"][k], "NEW_NAME")
        self.assertEqual(g["W"][k]["OLD_NAME"], {"001_000_001", "001_000_002", "001_000_009"})
        # the compatibility pack for v2 / v3.0.0 has one name per field and no versions
        raw = gzip.open(os.path.join(self.tmp, f"{CID}.tsv.gz"), "rt", encoding="utf-8").read()
        self.assertFalse(any(l[:2] in ("D\t", "W\t", "X\t") for l in raw.splitlines()))
        self.assertIn("NEW_NAME", raw)

    def test_a_name_packed_before_versions_were_kept(self):
        old = U.entry()
        old["F"] = {(0, 0, "00000001b"): "SAME_NAME", (0, 0, "00000010b"): "LEGACY_NAME"}
        quiet(U.save, CID, {self.key: old}, {}, U.PACK_DIR)
        g = self.pack(("001_000_005", "NEW_NAME"))
        k = (0, 0, "00000010b")
        self.assertEqual(g["F"][k], "LEGACY_NAME")
        self.assertEqual(g["W"][k], {"NEW_NAME": {"001_000_005"}})   # the legacy name's versions are unknown
        self.assertEqual(U.pick(g["W"][k], g["F"][k], "001_000_005"), ("NEW_NAME", "001_000_005", None))
        self.assertEqual(U.pick(g["W"][k], g["F"][k], "001_000_001"), ("LEGACY_NAME", None, None))

    def test_conflicting_layout_lends_no_name_by_field(self):
        g = self.pack(("001_000_001", "OLD_NAME"), ("001_000_005", "NEW_NAME"))
        idx = U.field_index({self.key: g})
        self.assertIsNone(U.field_match(idx, "3000", 0, 0, "00000010b", {"00", "01"}))
        self.assertEqual(U.field_match(idx, "3000", 0, 0, "00000001b", {"00", "01"})[0], "SAME_NAME")

    def test_vet_accepts_any_of_bmws_names(self):
        g = self.pack(("001_000_001", "OLD_NAME"), ("001_000_005", "NEW_NAME"))
        t = U.entry()
        t["F"] = {(0, 0, "00000010b"): "OLD_NAME"}
        bad, same = U.vet_rows({self.key: g}, {self.key: t})
        self.assertEqual(bad, {})
        self.assertIn(self.key + ((0, 0, "00000010b"),), same)
        t["F"] = {(0, 0, "00000010b"): "THIRD_NAME"}
        bad, _ = U.vet_rows({self.key: g}, {self.key: t})
        self.assertIn("NEW_NAME / OLD_NAME", bad[self.key + ((0, 0, "00000010b"),)])

    def test_check_names_accepts_versions_in_bmw_only(self):
        import check_names as C
        self.pack(("001_000_001", "OLD_NAME"), ("001_000_005", "NEW_NAME"))
        errors = []
        C.check_untrimmed(os.path.join(U.PACK_DIR, f"{CID}.tsv.gz"), errors, [])
        self.assertEqual(errors, [])
        other = os.path.join(self.tmp, "elsewhere")
        os.makedirs(other)
        shutil.copy(os.path.join(U.PACK_DIR, f"{CID}.tsv.gz"), other)
        C.check_untrimmed(os.path.join(other, f"{CID}.tsv.gz"), errors, [])
        self.assertTrue(errors)


if __name__ == "__main__":
    unittest.main()
