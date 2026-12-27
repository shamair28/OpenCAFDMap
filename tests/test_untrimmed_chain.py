"""ocm/untrimmed_chain.py: following a field from version to version, and never losing a name that ships."""
import os
import sqlite3
import sys
import tempfile
import unittest
from collections import defaultdict

sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "ocm"))
import untrimmed as U  # noqa: E402
import untrimmed_chain as C  # noqa: E402


def field(byte, mask="11111111b", codes=("00", "01"), rule="r"):
    cs = frozenset(codes)
    return (byte, byte, mask), cs, U.rule_print([(c, rule) for c in sorted(cs)])


def versions(*groups, addr="3000"):
    """a Versions object with one group per version, without a database"""
    v = C.Versions("0000TEST", [])
    for i, fs in enumerate(groups):
        v.groups.append((U.layout_hash([f[0] for f in fs]), fs))
        v.vers.append((f"{i + 1:03d}_000_000", {addr: i}))
        v.at[addr].add(i)
        v.by_hash[addr, v.groups[i][0]].add(i)
        v.first[addr, i] = v.vers[-1][0]
    return v


def listing(names, values):
    e = U.index_entry()
    e["H"], e["N"] = "Group", dict(enumerate(names))
    for i, vs in enumerate(values):
        e["P"][i] = dict(vs)
    return {("3000", "001_000_000"): e}


ONOFF = {"00": "nicht_aktiv", "01": "aktiv"}
OLD = [field(0, codes=("00", "01", "02"), rule="a"), field(1, rule="b"), field(2, rule="c"), field(3, rule="d"),
       field(4, codes=("05", "06", "07"), rule="e")]
# BMW inserts a function at byte 1: everything after it moves one byte up
NEW = [OLD[0], field(1, rule="new")] + [((k[0] + 1, k[1] + 1, k[2]), cs, p) for k, cs, p in OLD[1:]]
NAMES = ["A_MODE", "B_ENABLE", "C_ENABLE", "D_ENABLE", "E_LEVEL"]
VALUES = [{"00": "aus", "01": "ein", "02": "auto"}, ONOFF, ONOFF, ONOFF, {"05": "x", "06": "y", "07": "z"}]


class Pairs(unittest.TestCase):
    def test_inserted_function_moves_the_rest(self):
        self.assertEqual(C.pairs(OLD, NEW), [(0, 0), (1, 2), (2, 3), (3, 4), (4, 5)])

    def test_insertion_into_equal_neighbours_is_ambiguous(self):
        same = [field(i, rule="same") for i in range(5)]
        got = C.pairs([field(0, codes=("09",))] + same[1:4], [field(0, codes=("09",))] + same[1:5])
        self.assertEqual(got[0], (0, 0))
        self.assertFalse({(1, 1), (2, 2)} <= set(got))    # which of the equal flags is new can't be told

    def test_a_reused_reserved_bit_is_not_the_same_setting(self):
        a = [OLD[0], field(1, codes=("00",), rule="x"), OLD[4]]
        b = [OLD[0], field(1, codes=("00", "01"), rule="y"), OLD[4]]
        self.assertNotIn((1, 1), C.pairs(a, b))


class Fill(unittest.TestCase):
    def fill(self, v, shipped=None, bmw=None, sister=None, names=NAMES):
        e = defaultdict(U.entry)
        return C.fill(v, defaultdict(U.entry), shipped or {}, bmw or {}, listing(names, VALUES) if names else {}, sister)

    def test_names_follow_the_fields_across_an_insertion(self):
        v = versions(OLD, NEW)
        out, _st = self.fill(v)
        new = out["3000", v.groups[1][0]]["F"]
        self.assertEqual([new.get(f[0]) for f in NEW], ["A_MODE", None, "B_ENABLE", "C_ENABLE", "D_ENABLE", "E_LEVEL"])

    def test_a_value_no_list_names_gets_a_question_mark(self):
        other = OLD[:4] + [field(4, codes=("05", "06", "07", "08"), rule="e")]
        v = versions(OLD, other)
        out, _st = self.fill(v)
        k = (4, 4, "11111111b")
        vals = out["3000", v.groups[1][0]]["V"]
        self.assertEqual((vals[k + ("05",)], vals[k + ("08",)]), ("x", C.UNKNOWN_VALUE))

    def test_a_list_as_long_as_the_group_names_it_with_other_presets(self):
        presets = [(k, frozenset({"77"}), U.rule_print([("77", "p")])) if i in (1, 2) else (k, cs, p)
                   for i, (k, cs, p) in enumerate(OLD)]
        v = versions(presets)
        out, _st = self.fill(v)
        self.assertEqual([out["3000", v.groups[0][0]]["F"].get(f[0]) for f in OLD], NAMES)

    def test_shipped_names_stay(self):
        v = versions(OLD)
        e = U.entry()
        e["F"], e["V"] = {OLD[1][0]: "SHIPPED"}, {OLD[1][0] + (c,): n for c, n in ONOFF.items()}
        out, _st = self.fill(v, shipped={("3000", v.groups[0][0]): e})
        self.assertEqual(out["3000", v.groups[0][0]]["F"][OLD[1][0]], "SHIPPED")

    def test_names_from_sheets_stay_but_unused_gives_way_to_a_choice(self):
        v = versions(OLD)
        h = v.groups[0][0]
        v.shown["3000", h, OLD[1][0]].add("SHEET_NAME")
        v.shown["3000", h, OLD[2][0]].add("UNBELEGT")
        out, st = self.fill(v)
        self.assertNotIn(OLD[1][0], out["3000", h]["F"])
        self.assertEqual(out["3000", h]["F"][OLD[2][0]], "C_ENABLE")
        self.assertEqual(st["not used: a name is shown already"], 1)

    def test_only_shared_names_count_as_shown(self):
        # MY_LMM1 in the maintainer's own my_names.tsv once kept Lmm1_Data's presets out of the published pack
        with tempfile.TemporaryDirectory() as d:
            db = os.path.join(d, "defs.sqlite")
            con = sqlite3.connect(db)
            con.executescript("""
                CREATE TABLE cafd(pk INTEGER, cafd_id TEXT, version TEXT);
                CREATE TABLE func(pk INTEGER, cafd_pk INTEGER, dg_pk INTEGER, address TEXT, idx INTEGER, start INTEGER,
                                  end INTEGER, mask TEXT, name TEXT, name_source TEXT);
                CREATE TABLE val(func_pk INTEGER, hex TEXT, rule_id INTEGER);
                CREATE TABLE rule(id INTEGER, raw TEXT);
                INSERT INTO cafd VALUES(1, '000043AF', '016_020_000');
                INSERT INTO func VALUES(1, 1, 1, '3003', 0, 0, 0, '11111111b', 'MY_LMM1', 'local');
                INSERT INTO func VALUES(2, 1, 1, '3003', 1, 1, 1, '11111111b', 'SHEET_NAME (?)', 'sheet');
                INSERT INTO val VALUES(1, '0a', NULL);""")
            con.close()
            v = C.Versions("000043AF", [db])
        self.assertEqual(list(v.shown.values()), [{"SHEET_NAME"}])

    def test_bmw_contradicts(self):
        v = versions(OLD, NEW)
        b = U.entry()
        b["F"] = {OLD[1][0]: "SOMETHING_ELSE_ENTIRELY"}
        out, _st = self.fill(v, bmw={("3000", v.groups[0][0]): b})
        self.assertNotIn(NEW[2][0], out["3000", v.groups[1][0]]["F"])
        self.assertIn(NEW[3][0], out["3000", v.groups[1][0]]["F"])

    def test_system_names_never_spread(self):
        v = versions(OLD)
        out, _st = self.fill(v, names=["CAF_ID"] + NAMES[1:])
        self.assertNotIn(OLD[0][0], out["3000", v.groups[0][0]]["F"])

    def test_sister_module_only_where_nothing_else_names_the_field(self):
        v = versions(OLD)
        h = v.groups[0][0]
        sis = {("3000", h, OLD[1][0]): ("SISTER_NAME", {"00": "off"}, "SisterGroup")}
        out, _st = self.fill(v, sister=sis, names=None)
        e = out["3000", h]
        self.assertEqual((e["F"], e["G"]), ({OLD[1][0]: "SISTER_NAME"}, "SisterGroup"))
        self.assertEqual((e["V"][OLD[1][0] + ("00",)], e["V"][OLD[1][0] + ("01",)]), ("off", "?"))
        out, _st = self.fill(v, sister=sis)
        self.assertEqual(out["3000", h]["F"][OLD[1][0]], "B_ENABLE")


if __name__ == "__main__":
    unittest.main()
