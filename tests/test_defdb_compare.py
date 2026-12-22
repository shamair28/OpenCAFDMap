"""defdb.py compare: what the factory would code differently for two vehicles, and --strict (exact SVT versions only).
Run through the command line, so arguments, messages and exit codes are covered too. The CAFD, vehicles and SVTs are
made up; no BMW or vehicle data is needed.

    python -m unittest discover -s tests -v"""
import os
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import unittest

OCM = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "ocm")
sys.path.insert(0, OCM)
import build_defdb as B  # noqa: E402

CID, OLD, NEW = "00000ABC", "001_000_000", "002_000_000"
LONG = "0123456789ABCDEF" * 3                       # 24 bytes: longer than compare used to show


def rule(crit):
    return f'boolean(//cat[@val<"128"][crit[@val={crit}]])'


def make_db(path):
    con = sqlite3.connect(path)
    con.executescript(B.SCHEMA)
    con.executemany("INSERT INTO rule VALUES(?,?,?,NULL)", [(1, rule(10), "SA111"), (2, rule(20), "SA222")])
    for pk, ver in ((1, OLD), (2, NEW)):
        con.execute("INSERT INTO cafd VALUES(?,?,?,?,?,?,'F030','TEST',NULL)", (pk, CID, *map(int, ver.split("_")), ver))
        con.execute("INSERT INTO datagroup(pk,cafd_pk,address,name) VALUES(?,?,'3000','Group')", (pk, pk))
        # two fields with the same name but different rules, and a long data field
        fields = [("MODE", 0, 0, "00000001b", "01", 1), ("MODE", 1, 1, "11110000b", "02", 2),
                  ("TABLE", 2, 25, "11111111b", LONG, 2)]
        for i, (name, start, end, mask, value, rule_id) in enumerate(fields):
            f = pk * 10 + i
            con.execute("INSERT INTO func(pk,cafd_pk,dg_pk,address,idx,start,end,mask,name) VALUES(?,?,?,'3000',?,?,?,?,?)",
                        (f, pk, pk, i, start, end, mask, name))
            con.executemany("INSERT INTO val(func_pk,idx,hex,is_default,rule_id) VALUES(?,?,?,?,?)",
                            [(f, 0, value, 0, rule_id), (f, 1, "00" * (end - start + 1), 1, None)])
    con.commit()
    con.close()


def fp(*crits):
    return '<fp><cat val="1">' + "".join(f'<crit val="{c}"/>' for c in crits) + "</cat></fp>"


def svt(*cafds):
    parts = "".join(
        f"<partIdentification><processClass>CAFD</processClass><id>{cid}</id><mainVersion>{int(m)}</mainVersion>"
        f"<subVersion>{int(s)}</subVersion><patchVersion>{int(p)}</patchVersion></partIdentification>"
        for cid, ver in cafds for m, s, p in [ver.split("_")])
    return f'<svt xmlns="http://bmw.com/2005/psdz.data.svt"><ecu baseVariant="TEST">{parts}</ecu></svt>'


class Compare(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="ocm-compare-")
        make_db(self.path("defs.sqlite"))
        self.write("a.xml", fp(20))                 # vehicle A has the option behind rule 2, vehicle B has neither
        self.write("b.xml", fp())

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def path(self, name):
        return os.path.join(self.tmp, name)

    def write(self, name, text):
        with open(self.path(name), "w", encoding="utf-8") as f:
            f.write(text)

    def compare(self, *args, cafds=None):
        """(exit code, stdout, stderr) of `defdb.py compare`; cafds: [(id, version)] of an SVT to pass along."""
        if cafds is not None:
            self.write("svt.xml", svt(*cafds))
            args = ("--svt", self.path("svt.xml"), *args)
        r = subprocess.run([sys.executable, os.path.join(OCM, "defdb.py"), "--db", self.path("defs.sqlite"), "compare",
                            "--fp", self.path("a.xml"), "--fp2", self.path("b.xml"), *args],
                           capture_output=True, encoding="utf-8", stdin=subprocess.DEVNULL, timeout=60,
                           env=dict(os.environ, PYTHONIOENCODING="utf-8"))
        return r.returncode, r.stdout, r.stderr

    # ---------------------------------------------------------------- the report
    def test_fields_sharing_a_name_show_their_own_rule(self):
        """The rule used to be looked up by field name, so the second MODE showed the first one's rule (SA111)."""
        rc, out, err = self.compare(cafds=[(CID, NEW)])
        self.assertEqual(rc, 0, err)
        lines = [x.strip() for x in out.splitlines()]
        i = lines.index("3000[1:1] mask 11110000b  MODE")
        self.assertEqual(lines[i + 1:i + 3], ["A=02 wert_01 (rule) :: SA222", "B=00 wert_02 (default)"])
        self.assertNotIn("SA111", out)
        self.assertNotIn("3000[0:0]", out)          # the first MODE is coded the same in both vehicles
        self.assertIn("2 functions differ between A", out)

    def test_values_are_shown_in_full(self):
        _rc, out, _err = self.compare(cafds=[(CID, NEW)])
        self.assertIn(f"A={LONG} wert_01 (rule) :: SA222", out)

    # ---------------------------------------------------------------- without --strict
    def test_a_missing_version_falls_back_to_the_latest_and_says_so(self):
        rc, out, _err = self.compare(cafds=[(CID, "001_000_005")])
        self.assertEqual(rc, 0)
        self.assertIn(f"CAFD_{CID}_{NEW} (SVT version 001_000_005 not in DB, using latest)", out)

    def test_cafd_alone_uses_the_latest_version(self):
        rc, out, _err = self.compare("--cafd", "abc")
        self.assertEqual(rc, 0)
        self.assertIn(f"CAFD_{CID}_{NEW}: 2 functions differ", out)

    # ---------------------------------------------------------------- --strict
    def test_strict_compares_the_exact_svt_version(self):
        rc, out, err = self.compare("--strict", cafds=[(CID, OLD)])
        self.assertEqual(rc, 0, err)
        self.assertIn(f"CAFD_{CID}_{OLD}: 2 functions differ", out)
        self.assertNotIn(NEW, out)

    def test_strict_refuses_a_missing_version_before_reporting(self):
        rc, out, err = self.compare("--strict", cafds=[(CID, NEW), (CID, "001_000_005"), ("00000DEF", OLD)])
        self.assertEqual(rc, 1)
        self.assertEqual(out, "")                   # no partial report from the version that is there
        self.assertIn(f"not in DB: {CID}_001_000_005, 00000DEF_{OLD}", err)
        self.assertNotIn(NEW, err)

    def test_strict_only_checks_the_requested_cafds(self):
        rc, out, err = self.compare("--strict", "--cafd", CID, cafds=[(CID, NEW), ("00000DEF", OLD)])
        self.assertEqual(rc, 0, err)
        self.assertIn("2 functions differ between A", out)

    def test_strict_refuses_a_cafd_the_svt_does_not_have(self):
        rc, out, err = self.compare("--strict", "--cafd", f"{CID},DEF", cafds=[(CID, NEW)])
        self.assertEqual((rc, out), (1, ""))
        self.assertIn("not in SVT: 00000DEF", err)

    def test_strict_needs_an_svt(self):
        rc, _out, err = self.compare("--strict", "--cafd", CID)
        self.assertEqual(rc, 2)
        self.assertIn("--strict requires --svt", err)

    def test_an_svt_without_cafds_says_so(self):
        rc, _out, err = self.compare(cafds=[])
        self.assertEqual(rc, 1)
        self.assertIn("No CAFD targets in SVT", err)


if __name__ == "__main__":
    unittest.main()
