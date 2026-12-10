"""realign with E-Sys Plus references read by index (ocm/untrimmed.py pack-esysplus + realign_cid, discussion #9).

E-Sys Plus shows '.' for a value its reference has no name for. Where it names some values of a function, the '.'
ones are codes the reference lacks, which tells realign which layout the reference was made for. Where it names no
value of a function at all, the '.' says nothing: counting those as missing codes made whole references fall under
REF_FIT and lose every name (issue #7: 00002660 DKOMBI2 group 3000, ALPINA_ENABLE).

    python -m unittest discover -s tests -v

Synthetic data only."""
import contextlib
import io
import os
import shutil
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(os.path.dirname(HERE), "ocm"))
import untrimmed as U  # noqa: E402

CID = "00002660"
# the reference's layout: an on/off switch, three fields E-Sys Plus names no values for, a multi-value field
REF = [((0, 0, "00000001b"), ["00", "01"], "ALPINA_ENABLE", {"00": "nicht_aktiv", "01": "aktiv"}),
       ((1, 1, "11111111b"), ["00", "0A"], "TIMEOUT_A", {}),
       ((2, 2, "11111111b"), ["00", "14"], "TIMEOUT_B", {}),
       ((3, 3, "11111111b"), ["06"], "DELAY_C", {}),
       ((4, 4, "00000111b"), ["00", "01", "02"], "ECO_MODE", {"00": "aus", "01": "eco", "02": "spa"})]


def quiet(fn, *a):
    with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
        return fn(*a)


class ByIndexWithoutValueNames(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="ocm-realign-byindex-")
        self.saved = {n: getattr(U, n) for n in ("COMPAT_DIR", "PACK_DIR", "TRANSFERRED_DIR", "REJECTED_DIR",
                                                 "RAW_DIR", "BYINDEX_DIR")}
        U.COMPAT_DIR = self.tmp
        U.PACK_DIR = os.path.join(self.tmp, "bmw")
        U.TRANSFERRED_DIR = os.path.join(self.tmp, "transferred")
        U.REJECTED_DIR = os.path.join(U.TRANSFERRED_DIR, "rejected")
        U.RAW_DIR = os.path.join(U.TRANSFERRED_DIR, "raw")
        U.BYINDEX_DIR = os.path.join(U.RAW_DIR, "byindex")
        src = os.path.join(self.tmp, "esysplus", CID)
        os.makedirs(src)
        rows = ["GROUP_ADDR_HEX\tGROUP_NAME\tFUNC_INDEX\tFUNC_NAME\tPARAM_INDEX\tPARAM_NAME\tPARAM_VALUE"]
        for i, (_k, codes, name, vals) in enumerate(REF):
            for pi, x in enumerate(codes):
                rows.append(f"3000\tAnzeige_Konfiguration\t{i}\t{name}\t{pi}\t{vals.get(x, '.')}\t{x}")
        with open(os.path.join(src, f"DKOMBI2 (Reference_CAF_{CID}_116_117_000)_{CID}_006_007_006.tsv"), "w",
                  encoding="utf-8") as f:
            f.write("\n".join(rows) + "\n")
        quiet(U.pack_esysplus, os.path.join(self.tmp, "esysplus"))
        pr = lambda codes: U.rule_print([(x, "") for x in codes])  # noqa: E731
        self.h = U.layout_hash([k for k, *_r in REF])
        self.layouts = {"3000": {self.h: [(k, frozenset(c), {pr(c)}) for k, c, *_r in REF]}}

    def tearDown(self):
        for n, v in self.saved.items():
            setattr(U, n, v)
        shutil.rmtree(self.tmp, ignore_errors=True)

    def test_functions_without_value_names_dont_count_as_missing_codes(self):
        x = U.load_index(CID)[("3000", "116_117_000")]
        self.assertEqual(x["A"][1], {"00", "0A"})            # still packed as shown: '.' for every value
        n = quiet(U.realign_cid, CID, self.layouts)
        self.assertEqual(n["groups realigned"], 1)
        g, _ = U.load(CID, U.TRANSFERRED_DIR)
        e = g[("3000", self.h)]
        self.assertEqual(e["S"], "116_117_000")
        self.assertEqual(e["F"][(0, 0, "00000001b")], "ALPINA_ENABLE")   # an on/off switch, on its own layout
        self.assertEqual(e["V"][(0, 0, "00000001b", "01")], "aktiv")
        self.assertEqual(e["F"][(4, 4, "00000111b")], "ECO_MODE")
        self.assertNotIn((1, 1, "11111111b"), e["F"])          # no value names there: nothing to check it by

    def test_named_values_still_rule_out_a_layout(self):
        # the reference names 00/01 of ECO_MODE's field and shows 02 as '.': a layout with 02 there isn't its own
        p = os.path.join(self.tmp, "esysplus", CID)
        f = os.path.join(p, os.listdir(p)[0])
        with open(f, encoding="utf-8") as fh:
            text = fh.read().replace("\tspa\t02", "\t.\t02")
        with open(f, "w", encoding="utf-8") as fh:
            fh.write(text)
        for q in os.listdir(U.BYINDEX_DIR):
            os.remove(os.path.join(U.BYINDEX_DIR, q))
        quiet(U.pack_esysplus, os.path.join(self.tmp, "esysplus"))
        self.assertEqual(U.load_index(CID)[("3000", "116_117_000")]["A"][4], {"02"})
        n = quiet(U.realign_cid, CID, self.layouts)
        self.assertEqual(n["groups realigned"], 0)             # 1 of 2 functions with value names fits: 0.5


if __name__ == "__main__":
    unittest.main()
