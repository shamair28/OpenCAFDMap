#!/usr/bin/env python3
r"""Build the CAFD definition database from decrypted psdzdata CAFDs.

    python build_defdb.py              # full build from the decrypted cache
    python build_defdb.py --relabel    # only recompute labels (after improving crit labels / names)

Inputs (defaults come from config.json via ocm\config.py)
  --cache     cafd_<ID>_<main>_<sub>_<patch>.xml.gz from decrypt_cafds.js
  --fafp      decrypted FA->FP mapping for the series (crit -> SA / HO / E-word / date)
  --ista      decrypted ISTA DiagDocDb (SA option-code titles; without it data\sa_titles.tsv)
  --verified  fp_crits_verified.tsv  (crits confirmed via E-Sys FP generation)
  --typekey   fp_crits_typekey.tsv   (crits derived from all type keys, label_typekey_crits.py)
  --fpdef     curated FP_<series>.xml (fallback labels; shown with a trailing '?')
  names\*.tsv           community names (version independent; legacy_*.tsv rank lowest)
  names\cheatsheet\*.tsv names taken from cheat sheets that can't be shipped (below contributed definitions)
  workspace\my_names.tsv your private names (highest priority)

Why derived labels: current psdzdata strips every FDL name ("." in E-Sys) and ISTA does not
carry them. Each value's coding rule (XPath over FP criteria) survives, so we decode it into
option codes / vehicle attributes. Real names are layered on from the names files.
"""
import argparse
import glob
import gzip
import html
import os
import re
import sqlite3
import sys
import xml.etree.ElementTree as ET
from collections import Counter, defaultdict

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import config  # noqa: E402
import versions  # noqa: E402
from rules import FIXED, context_from_fp, crit_refs, readable, simplified  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
NS = {"c": "http://bmw.com/2005/psdz.data.caf"}
FILE_RE = re.compile(r"cafd_([0-9A-F]{8})_(\d{3})_(\d{3})_(\d{3})\.xml\.gz$", re.I)
SEL_KIND = {"W": "SA", "H": "HO", "K": "E-word", "A": "date", "T": "typekey"}

SCHEMA = """
CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT);
CREATE TABLE cafd(
  pk INTEGER PRIMARY KEY, cafd_id TEXT NOT NULL, main INT, sub INT, patch INT, version TEXT,
  series TEXT, ecu TEXT, src TEXT, UNIQUE(cafd_id, version));
-- every distinct coding rule once; readable/crits are recomputed by --relabel
CREATE TABLE rule(id INTEGER PRIMARY KEY, raw TEXT UNIQUE, readable TEXT, crits TEXT);
CREATE TABLE datagroup(
  pk INTEGER PRIMARY KEY, cafd_pk INT NOT NULL, address TEXT, dg_class TEXT, units TEXT,
  active_rule INT, name TEXT, name_source TEXT);
CREATE TABLE func(
  pk INTEGER PRIMARY KEY, cafd_pk INT NOT NULL, dg_pk INT NOT NULL, address TEXT, idx INT,
  start INT, end INT, size TEXT, mask TEXT, mask_hex TEXT,
  name TEXT, name_source TEXT, hint TEXT, comment TEXT, default_hex TEXT);
CREATE TABLE val(
  pk INTEGER PRIMARY KEY, func_pk INT NOT NULL, idx INT, hex TEXT,
  is_default INT, rule_id INT, label TEXT, label_source TEXT, used INT);
CREATE TABLE crit(val INT PRIMARY KEY, cat INT, fa_codes TEXT, selector TEXT, label TEXT, short TEXT, source TEXT);
CREATE TABLE ecu_cafd(ecu TEXT, cafd_id TEXT, source TEXT, PRIMARY KEY(ecu, cafd_id));
-- ver_min / ver_max: the CAFD versions a row applies to (versions.key(), NULL = open end); both NULL = every version
CREATE TABLE name_override(
  cafd_id TEXT NOT NULL, address TEXT NOT NULL, start INT, end INT, mask TEXT, value_hex TEXT,
  name TEXT NOT NULL, comment TEXT, source TEXT NOT NULL, ver_min INT, ver_max INT);
"""
OVERRIDE_INSERT = "INSERT INTO name_override VALUES(?,?,?,?,?,?,?,?,?,?,?)"


def ensure_override_columns(con):
    """A DB built before version-scoped names has a name_override table without ver_min / ver_max: add them."""
    cols = {r[1] for r in con.execute("PRAGMA table_info(name_override)")}
    for c in ("ver_min", "ver_max"):
        if c not in cols:
            con.execute(f"ALTER TABLE name_override ADD COLUMN {c} INT")


def with_versions(row, spec, where=""):
    """One 9-field name row -> 11-field rows, one per range in spec (versions.ranges); bad spec -> no rows."""
    try:
        return [tuple(row) + r for r in versions.ranges(spec)]
    except ValueError as e:
        print(f"  {where}: versions: {e} (row skipped)", file=sys.stderr)
        return []

INDEXES = """
CREATE INDEX ix_cafd_id ON cafd(cafd_id);
CREATE INDEX ix_dg_cafd ON datagroup(cafd_pk, address);
CREATE INDEX ix_func_cafd ON func(cafd_pk, address, start, end, mask);
CREATE INDEX ix_func_dg ON func(dg_pk);
CREATE INDEX ix_val_func ON val(func_pk);
CREATE INDEX ix_override ON name_override(cafd_id, address, start, end, mask, value_hex);
CREATE VIEW v_values AS
  SELECT c.cafd_id, c.version, c.ecu, f.address, d.name AS group_name, f.start, f.end, f.mask,
         f.name AS func_name, f.name_source, f.hint, f.comment, v.idx, v.hex, v.is_default, v.used,
         v.label, v.label_source, r.readable AS rule, r.raw AS rule_raw, f.pk AS func_pk, v.pk AS val_pk
    FROM val v JOIN func f ON f.pk = v.func_pk JOIN datagroup d ON d.pk = f.dg_pk
    JOIN cafd c ON c.pk = f.cafd_pk LEFT JOIN rule r ON r.id = v.rule_id;
"""


def mask_to_hex(mask):
    m = (mask or "").strip()
    if m.endswith("b") and m[:-1] and set(m[:-1]) <= {"0", "1"}:
        bits = m[:-1]
        return "%0*X" % ((len(bits) + 3) // 4, int(bits, 2))
    return m


# ------------------------------------------------------------------ crit labels
def load_tsv_crits(path, source, crits):
    if not path or not os.path.exists(path):
        return
    for line in open(path, encoding="utf-8"):
        if line.startswith("#") or not line.strip():
            continue
        f = line.rstrip("\r\n").split("\t")
        cv, cat, label = int(f[0]), int(f[1]), f[2]
        short = f[3] if source == "curated_unverified" and len(f) > 3 and f[3] else label
        if cat < 128 and cv not in crits:
            crits[cv] = dict(cat=cat, fa_codes="", selector="", label=label, short=short, source=source)


# Type-key criteria (drive, body, dev series, engine, ...): named from the ISTA vehicle attribute whose values match
# exactly the type keys that carry the criterion in this series' FA->FP mapping (same rule as fp_crits_typekey.tsv).
TK_SHORT = {"Engine": "eng", "Engine 8-character": "eng8", "Transmission": "gearbox", "Development code": "",
            "Country of assembly": "plant", "Product line": "PL", "Engine performance class": "power",
            "Engine displacement": "disp", "Engine upgrade": "engRev", "Engine fuel type": "fuel",
            "Hybrid identifier": "hyb", "Electrical range": "eRange", "National-market version": "mkt",
            "Power train": "", "Body": "", "Steering": "", "Lebenszyklus": "", "Sales designation": "model",
            "Model series": "series", "Series group": "group", "Doors": "doors", "Basic version": "base",
            "Sportausführung": "sport", "Control type": "ctrl", "Grundtyp": "basetype"}
TK_PREFER = ["Development code", "Body", "Steering", "Power train", "National-market version", "Lebenszyklus",
             "Engine", "Engine 8-character", "Transmission", "Engine fuel type", "Hybrid identifier",
             "Engine performance class", "Engine displacement", "Engine upgrade", "Country of assembly",
             "Product line", "Electrical range", "Sportausführung", "Doors", "Model series", "Basic version",
             "Grundtyp", "Control type", "Sales designation"]


def ista_typekey_attrs(ista, codes):
    """{type key: {ISTA attribute: value}} from ISTA's DiagDocDb (XEP_VEHICLES), for these type keys."""
    out = {}
    if not ista or not os.path.exists(ista) or not codes:
        return out
    con = sqlite3.connect(f"file:{ista}?mode=ro", uri=True)
    try:
        root = con.execute("SELECT ID FROM XEP_CHARACTERISTICROOTS WHERE TITLE_ENGB='Model code'").fetchone()
        if not root:
            return out
        codes = sorted(codes)
        for i in range(0, len(codes), 400):
            part = codes[i:i + 400]
            q = ("SELECT k.NAME, r.TITLE_ENGB, c.NAME FROM XEP_CHARACTERISTICS k "
                 "JOIN XEP_VEHICLES v ON v.TYPEKEYID = k.ID JOIN XEP_CHARACTERISTICS c ON c.ID = v.CHARACTERISTICID "
                 "JOIN XEP_CHARACTERISTICROOTS r ON r.ID = c.PARENTID "
                 f"WHERE k.PARENTID = ? AND k.NAME IN ({','.join('?' * len(part))})")
            for tk, attr, val in con.execute(q, (root[0], *part)):
                out.setdefault(tk, {})[attr] = val
    except sqlite3.Error:
        return {}
    finally:
        con.close()
    return out


def name_typekey_crit(T, U, attrs):
    """Label for the type keys T (of all type keys U in this mapping), or None if no attribute separates them."""
    if T == U:
        return None
    best = None
    for attr in TK_PREFER + sorted({k for tk in U for k in attrs.get(tk, {})} - set(TK_PREFER)):
        inside = {attrs.get(tk, {}).get(attr) for tk in T}
        if None in inside:
            continue
        outside = {attrs.get(tk, {}).get(attr) for tk in U - T}
        if inside & outside:
            continue
        cand = (len(inside), TK_PREFER.index(attr) if attr in TK_PREFER else 99, attr, inside)
        if best is None or cand < best:
            best = cand
    if not best or best[0] > 6:
        return None
    attr, vals = best[2], best[3]
    if attr == "Engine" and vals == {"-"}:
        return "BEV"
    s = TK_SHORT.get(attr, attr)
    v = "|".join(sorted(vals))
    return f"{s}={v}" if s else v


def load_crits(a):
    """Priority: fafp (SA/HO/E-word/date) > E-Sys verified > type keys named from ISTA (any series) > type-key table
    > curated > generic type-key group labels."""
    crits, generic, tk_named = {}, {}, {}
    if a.fafp and os.path.exists(a.fafp):
        s = open(a.fafp, encoding="utf-8").read()
        # One <fa2fpMapping> = one FA element and EVERY FP criterion it sets: a type key, for example, sets drive,
        # body style, dev series (EBR) and more at once, so each mapping's fpElements are all read.
        by = defaultdict(list)
        for block in re.findall(r"<fa2fpMapping>(.*?)</fa2fpMapping>", s, re.S):
            fe = re.search(r'<faElement code="([^"]*)" selector="([^"]*)"', block)
            if not fe:
                continue
            for cat, cv in re.findall(r'<fpElement categoryVal="(\d+)" criteriaVal="(\d+)"', block):
                by[int(cv)].append((fe.group(1), fe.group(2), int(cat)))
        sa_titles = {}
        # The ISTA DiagDocDb is optional: when it can't be used (most often ISTA's own, encrypted file), say so and
        # take the option titles that ship with Open CAFD Map instead of failing the build.
        bad = config.ista_db_problem(a.ista) if a.ista else ""
        if bad:
            print(f"WARNING: ISTA DiagDocDb {a.ista}: {bad}. Using the shipped option titles "
                  f"(data\\sa_titles.tsv) instead; clear Settings > ISTA DiagDocDb to stop this warning.", flush=True)
            a.ista = None
        if a.ista:
            try:
                con = sqlite3.connect(f"file:{a.ista}?mode=ro", uri=True)
                try:
                    # One code can have a car title (PRODUCT_TYPE P) and a motorcycle title (M), e.g. 255 =
                    # sport leather steering wheel / special model Dark White: take the car title first.
                    for name, en, de in con.execute("SELECT NAME, TITLE_ENGB, TITLE_DEDE FROM XEP_SALAPAS "
                                                    "ORDER BY PRODUCT_TYPE <> 'P', ID"):
                        if name and name not in sa_titles:
                            sa_titles[name] = en or de
                finally:
                    con.close()
            except sqlite3.Error as e:
                print(f"WARNING: ISTA DiagDocDb {a.ista} couldn't be read ({e}). Using the shipped option titles "
                      f"instead.", flush=True)
                sa_titles, a.ista = {}, None
        if not sa_titles and a.sa_titles and os.path.exists(a.sa_titles):
            for line in open(a.sa_titles, encoding="utf-8"):
                f = line.rstrip("\r\n").split("\t")
                if not line.startswith("#") and len(f) >= 2 and f[0] != "code":
                    sa_titles[f[0]] = f[1]
        # all type keys of this series' mapping, with their ISTA attributes (if an ISTA database is set)
        all_tk = {x[0] for lst in by.values() for x in lst if x[1] == "T" and x[2] < 128}
        tk_attrs = ista_typekey_attrs(a.ista, all_tk)
        tk_universe = {tk for tk in all_tk if tk in tk_attrs}
        for cv, lst in by.items():
            # Rules reference crits as //cat[@val<"128"]; cat>=128 entries (build dates, cat 255) reuse
            # the same numbers (2103 = date 03/21 AND engine B58 in cat 13), so they must not label them.
            lst = [x for x in lst if x[2] < 128]
            if not lst:
                continue
            cat = lst[0][2]
            sels = sorted({x[1] for x in lst})
            codes = [x[0] for x in lst]
            if sels == ["T"]:
                named = name_typekey_crit(set(codes) & tk_universe, tk_universe, tk_attrs) if tk_universe else None
                if not named:            # generic label: only if the verified / type-key tables have nothing
                    generic[cv] = dict(cat=cat, fa_codes=",".join(codes), selector="T",
                                       label=f"typekey group ({len(codes)} keys e.g. {','.join(sorted(codes)[:4])})",
                                       short=f"TK#{cv}", source="fafp")
                    continue
                # ISTA-derived name: after the hand-verified table (e.g. "LCI" beats ISTA's "LZI1")
                tk_named[cv] = dict(cat=cat, fa_codes=",".join(codes), selector="T", label=named, short=named,
                                    source="fafp+ista")
                continue
            else:
                parts, shorts = [], []
                for code, sel, _ in lst:
                    if sel == "W":
                        t = sa_titles.get(code)
                        parts.append(f"SA{code}" + (f" {t}" if t else ""))
                        shorts.append(f"SA{code}")
                    elif sel == "A":
                        d = f"built>={code[2:]}-{code[:2]}" if len(code) == 4 else f"date {code}"
                        parts.append(d)
                        shorts.append(d)
                    else:
                        parts.append(f"{SEL_KIND.get(sel, sel)} {code}")
                        shorts.append(code)
                label, short = " / ".join(parts), "/".join(shorts)
            crits[cv] = dict(cat=cat, fa_codes=",".join(codes), selector=",".join(sels), label=label,
                             short=short, source="fafp")
    load_tsv_crits(a.verified, "esys_verified", crits)
    for cv, g in tk_named.items():
        crits.setdefault(cv, g)
    load_tsv_crits(a.typekey, "esys_typekey", crits)
    load_tsv_crits(a.curated, "curated_unverified", crits)
    if a.fpdef and os.path.exists(a.fpdef):
        root = ET.parse(a.fpdef).getroot()
        for cat in root.iter("Category"):
            if int(cat.get("val")) >= 128:
                continue  # rules only reference cat<128 by number; numbers collide across >=128
            for cr in cat.iter("Crit"):
                cv = int(cr.get("val"))
                if cv not in crits and cr.get("name"):
                    lab = cr.get("name")
                    crits[cv] = dict(cat=int(cat.get("val")), fa_codes="", selector="", label=lab,
                                     short=lab.split(" - ")[0].split(" ")[0] + "?", source="curated_unverified")
    for cv, g in generic.items():          # type-key groups nothing above could name
        crits.setdefault(cv, g)
    return crits


def trim(s, n=60):
    return s if len(s) <= n else s[: n - 1] + "\u2026"


def value_label(idx, is_default, rd, series):
    tag = f"wert_{idx + 1:02d}"
    if rd == "fixed":
        return f"{tag} [fixed]"
    if is_default and rd in ("always", "never", None, ""):
        return f"{tag} [default]"
    if is_default:
        return f"{tag} [default; {trim(rd)}]"
    if rd in ("never", None, ""):
        return f"{tag} [n/a {series}]"
    if rd == "always":
        return f"{tag} [always]"
    return f"{tag} [{trim(rd)}]"


# ------------------------------------------------------------------ CAFD parse
def unit_hex(values_el):
    if values_el is None:
        return ""
    uvs = sorted(values_el.findall("c:unitVal", NS), key=lambda e: int(e.get("position", "0")))
    return "".join((u.text or "").strip().upper() for u in uvs)


def series_rule(el, series, tag="c:bool"):
    bs = el.findall(tag, NS)
    if not bs:
        return FIXED, False
    for b in bs:
        if b.get("mainSeries") == series:
            return html.unescape(b.text or "").strip(), b.get("isDefault") == "true"
    return None, False


def parse_cafd(path, series):
    root = ET.parse(gzip.open(path)).getroot()
    data = root.find("c:data", NS)
    out = []
    if data is None:
        return out
    for dg in data.findall("c:datagroup", NS):
        act = dg.find("c:activatingCondition", NS)
        act_raw = None
        if act is not None:
            act_raw, _ = series_rule(act, series, "c:boolExpression")
            if act_raw == FIXED:
                act_raw = "true()"
        rec = dict(address=(dg.get("address") or "").upper(), dg_class=dg.get("datagroupClass"),
                   units=dg.get("units"), active_raw=act_raw, funcs=[])
        for fi, fn in enumerate(dg.findall("c:function", NS)):
            si = fn.find("c:storageInfo", NS)
            start = int(si.findtext("c:start", "0", NS))
            vals = []
            for vi, cp in enumerate(fn.findall("c:condParam", NS)):
                raw, is_def = series_rule(cp, series)
                vals.append((vi, unit_hex(cp.find("c:values", NS)), is_def, raw))
            mask = (si.findtext("c:mask", "", NS) or "").strip()
            rec["funcs"].append(dict(idx=fi, start=start, end=int(si.findtext("c:end", str(start), NS)),
                                     size=si.findtext("c:size", "", NS), mask=mask, mask_hex=mask_to_hex(mask),
                                     vals=vals, default_hex=next((v[1] for v in vals if v[2]), None)))
        out.append(rec)
    return out


# ------------------------------------------------------------------ side inputs
def load_svt_ecus(paths):
    m = {}
    ns = "{http://bmw.com/2005/psdz.data.svt}"
    for p in paths:
        try:
            root = ET.parse(p).getroot()
        except Exception:
            continue
        for e in root.iter(ns + "ecu"):
            for pi in e.iter(ns + "partIdentification"):
                if pi.findtext(ns + "processClass") == "CAFD":
                    m.setdefault(pi.findtext(ns + "id").upper(), set()).add(e.get("baseVariant"))
    return m


def load_mapping_ecus(mapping_dir):
    m = {}
    for p in glob.glob(os.path.join(mapping_dir, "*_CAFD.xml")):
        ecu = os.path.basename(p)[: -len("_CAFD.xml")].replace("__", "_").strip("_")
        try:
            s = open(p, encoding="utf-8").read()
        except Exception:
            continue
        for cid in set(re.findall(r"<processClass>CAFD</processClass>\s*<id>([0-9A-Fa-f]+)</id>", s)):
            m.setdefault(cid.upper().zfill(8), set()).add(ecu)
    return m


def load_ecu_tsv(path, default_source):
    rows = []
    if os.path.exists(path):
        for line in open(path, encoding="utf-8"):
            f = line.rstrip("\r\n").split("\t")
            if line.startswith("#") or len(f) < 2:
                continue
            rows.append((f[0], f[1].upper().zfill(8), default_source))
    return rows


def refresh_ecus(con, a):
    r"""ECU names per CAFD id: data\ecu_cafd.tsv (from KIS target SVTs) + data\ecu_extra.tsv +
    psdzdata\mapping on this machine + any SVT XMLs passed with --svt."""
    con.execute("DELETE FROM ecu_cafd")
    rows = load_ecu_tsv(os.path.join(config.DATA, "ecu_cafd.tsv"), "svt")
    for cid, ecus in load_svt_ecus(a.svt or []).items():
        rows += [(e, cid, "svt") for e in ecus]
    if a.mapping and os.path.isdir(a.mapping):
        for cid, ecus in load_mapping_ecus(a.mapping).items():
            rows += [(e, cid, "psdz_mapping") for e in ecus]
    rows += load_ecu_tsv(os.path.join(config.DATA, "ecu_extra.tsv"), "manual")
    con.executemany("INSERT OR IGNORE INTO ecu_cafd VALUES(?,?,?)", rows)
    con.execute("UPDATE cafd SET ecu=(SELECT group_concat(ecu, ',') FROM (SELECT DISTINCT ecu FROM ecu_cafd e "
                "WHERE e.cafd_id=cafd.cafd_id ORDER BY ecu))")
    print(f"  ECU names for {con.execute('SELECT count(DISTINCT cafd_id) FROM cafd WHERE ecu IS NOT NULL').fetchone()[0]}"
          f"/{con.execute('SELECT count(DISTINCT cafd_id) FROM cafd').fetchone()[0]} CAFD ids")


def load_user_names(path, source="community", scoped=False):
    """names TSV: cafd_id address start end mask value_hex name comment [versions]
    (start/end/mask empty -> group name; value_hex empty -> function name). The versions column (ocm\\versions.py)
    is read only from version-scoped files (names\\versioned\\*.tsv, scoped=True), where it's required; rows are
    (... source, ver_min, ver_max)."""
    rows = []
    if not path or not os.path.exists(path):
        return rows
    for ln, line in enumerate(open(path, encoding="utf-8"), 1):
        if line.startswith("#") or not line.strip():
            continue
        f = [x.strip() for x in (line.rstrip("\r\n").split("\t") + [""] * 9)[:9]]
        if f[0].lower() in ("cafd_id", "cafd"):
            continue
        cid, addr, start, end, mask, vhex, name, comment, vers = f
        where = f"{os.path.basename(path)}:{ln}"
        if not (cid and addr and (name or comment)):
            print(f"  {where}: need cafd_id, address and a name or comment", file=sys.stderr)
            continue
        if not name and (vhex or not start):
            print(f"  {where}: comment-only rows must be function rows", file=sys.stderr)
            continue
        if scoped and not vers:
            print(f"  {where}: version-scoped file without versions (row skipped; every-version names go in "
                  "names\\*.tsv)", file=sys.stderr)
            continue
        rows += with_versions((cid.upper().zfill(8), addr.upper(), int(start) if start else None,
                               int(end) if end else (int(start) if start else None), mask or None,
                               vhex.upper() or None, name, comment or None, source),
                              vers if scoped else "", where)
    return rows


# ------------------------------------------------------------------ labelling pass
def load_fp(path):
    root = ET.parse(path).getroot()
    fp = {}
    for cat in root.iter():
        if cat.tag.split("}")[-1] in ("cat", "Category") and cat.get("val") is not None:
            s = fp.setdefault(int(cat.get("val")), set())
            for cr in cat:
                if cr.tag.split("}")[-1] in ("crit", "Crit") and cr.get("val") is not None:
                    s.add(int(cr.get("val")))
    return fp


def relabel(con, crits, series, context=None, cache=None):
    """context: FP dict of a reference vehicle. Its vehicle-class criteria (series, body, market,
    lifecycle, engine, build date...) are substituted into every rule so labels only show the
    option codes that matter for that class. rule.readable always keeps the full rule."""
    con.execute("DELETE FROM crit")
    con.executemany("INSERT INTO crit VALUES(?,?,?,?,?,?,?)",
                    [(k, v["cat"], v["fa_codes"], v["selector"], v["label"], v["short"], v["source"])
                     for k, v in crits.items()])
    known = context_from_fp(context, crits) if context else None
    rules, full = {}, []
    for rid, raw in con.execute("SELECT id, raw FROM rule").fetchall():
        rd = readable(raw, crits)
        full.append((rd, ",".join(map(str, crit_refs(raw))), rid))
        rules[rid] = simplified(raw, crits, known) if known else (rd, crit_refs(raw))
    con.executemany("UPDATE rule SET readable=?, crits=? WHERE id=?", full)
    print(f"  {len(rules)} rules rendered")

    # value labels + function hints (top option codes driving the function)
    upd_val, upd_func = [], []
    cur_f, cnt = None, Counter()

    def flush():
        if cur_f is not None:
            tops = [crits[c]["short"] if c in crits else f"#{c}" for c, _ in cnt.most_common(4)]
            upd_func.append((",".join(tops), cur_f))

    for vpk, fpk, idx, is_def, rid in con.execute(
            "SELECT pk, func_pk, idx, is_default, rule_id FROM val ORDER BY func_pk, idx"):
        if fpk != cur_f:
            flush()
            cur_f, cnt = fpk, Counter()
        rd, cl = rules.get(rid, (None, []))
        cnt.update(set(cl))
        upd_val.append((value_label(idx, is_def, rd, series if not known else "here"),
                        int(bool(is_def) or rd not in (None, "never", "")), vpk))
        if len(upd_val) >= 200000:
            con.executemany("UPDATE val SET label=?, label_source='derived', used=? WHERE pk=?", upd_val)
            upd_val.clear()
    flush()
    con.executemany("UPDATE val SET label=?, label_source='derived', used=? WHERE pk=?", upd_val)
    con.execute("UPDATE func SET name = address || '_B' || start || CASE WHEN end != start THEN '-' || end ELSE '' END"
                " || '_' || mask_hex, name_source='derived', comment=NULL")
    con.execute("UPDATE datagroup SET name=NULL, name_source=NULL")
    con.executemany("UPDATE func SET hint=? WHERE pk=?", upd_func)
    print(f"  {len(upd_func)} functions hinted")
    apply_overrides(con)
    apply_untrimmed(con, UNTRIMMED_DIR)
    native_names(con, cache)
    protect_system(con)


PRIO = ("CASE o.source WHEN 'local' THEN 0 WHEN 'community' THEN 1 WHEN 'contributed' THEN 2 "
        "WHEN 'sheet' THEN 3 WHEN 'cheatsheet' THEN 4 ELSE 5 END")
PLACEHOLDER_FN = re.compile(r"^(\.|Group_[0-9A-F]+|[0-9A-F]{4}_B\d.*|.*_Byte_\d+(_\d+)?|.+_\d+_\d+_\d+)$")
WERT = re.compile(r"^wert_\d+(?:\s+(.*?))?(?:\s*\[[^\]]*\])?$")


def norm_mask(m):
    m = (m or "").strip()
    if re.fullmatch(r"[01]+b", m, re.I):
        return m.lower()
    if re.fullmatch(r"[0-9A-Fa-f]{1,2}", m):
        return format(int(m, 16), "08b") + "b"
    return m


def load_definition_xmls(paths):
    """Names from contributed CafdDefinition XMLs (definitions\\**\\*.xml): group, function and value
    names keyed like the names files: for every version, or for the CAFD versions in versions="..." on
    <CafdDefinition> (ocm\\versions.py). Placeholders and derived labels
    (Group_3000, PfFesMaster_9_9_255, 'wert_02 [SA5AC]') are skipped; 'wert_02 aktiv [SA5AC]' -> 'aktiv'."""
    out = []
    for p in paths:
        try:
            root = ET.parse(p).getroot()
        except ET.ParseError as e:
            print(f"  skip {p}: {e}", file=sys.stderr)
            continue
        try:
            scope = versions.ranges(root.get("versions") or "")
        except ValueError as e:
            print(f"  skip {p}: versions: {e}", file=sys.stderr)
            continue
        own = [root.get(k) for k in ("mainVersion", "subVersion", "patchVersion")]
        if not root.get("versions") and all(x and x.isdigit() for x in own):
            # made from one CAFD version: still applies to every version, but counts as verified only on its own
            # (a scoped row of the same name wins there, see mark_unverified)
            scope = scope + [(versions.key(*own), versions.key(*own))]
        rows = []
        cid = (root.get("cafdId") or "").upper().zfill(8)
        src_note = root.get("source") or root.get("author") or os.path.basename(p)
        for g in root.iter("Group"):
            gid = (g.get("id") or "").upper()
            gname = (g.get("name") or "").strip()
            if gname and not PLACEHOLDER_FN.match(gname):
                rows.append((cid, gid, None, None, None, None, gname, f"[{src_note}]", "contributed"))
            for f in g.iter("Function"):
                try:
                    st = int(f.get("start"))
                    en = int(f.get("end", st))
                except (TypeError, ValueError):
                    continue
                mask = norm_mask(f.get("mask") or "FF")
                fname = (f.get("name") or "").strip()
                cmt = " | ".join(x for x in (f.get("comment") or "").split(" | ")
                                 if x and not x.startswith("driven by")).strip()
                if fname and not PLACEHOLDER_FN.match(fname):
                    rows.append((cid, gid, st, en, mask, None, fname,
                                 f"{cmt} [{src_note}]" if cmt else f"[{src_note}]", "contributed"))
                elif cmt:
                    rows.append((cid, gid, st, en, mask, None, "", f"{cmt} [{src_note}]", "contributed"))
                for v in f.iter("Value"):
                    code = (v.get("code") or "").upper()
                    lab = (v.get("label") or "").strip().lstrip("* ").strip()
                    if not code or not lab or lab in ("Stock NCD Value", "custom_wert", "."):
                        continue
                    m = WERT.match(lab)
                    if m:
                        lab = (m.group(1) or "").strip()
                    if lab:
                        rows.append((cid, gid, st, en, mask, code, lab, f"[{src_note}]", "contributed"))
        out += [r + rg for r in rows for rg in scope]
    return out


def load_all_names(a):
    rows = []
    for p in a.names:
        src = "legacy" if os.path.basename(p).lower().startswith("legacy_") else "community"
        rows += load_user_names(p, src)
    for p in getattr(a, "versioned_names", None) or []:
        rows += load_user_names(p, "community", scoped=True)
    rows += load_definition_xmls(a.definitions)
    for p in a.sheet_names:
        rows += load_user_names(p, "sheet")
    return rows + load_user_names(a.cheat_names, "cheatsheet") + load_user_names(a.my_names, "local")


NATIVE_DG = re.compile(r'<(?:\w+:)?datagroup\b[^>]*>')   # attribute order differs: decrypt.js vs the agent's saves
DG_ATTR = lambda tag, a: (re.search(r'\s%s="([^"]*)"' % a, tag) or [None, None])[1]  # noqa: E731
SYSTEM_NAMES = ("TL_ID", "CAF_ID", "SIGNATURE")   # PSdZ finds these by name: never a label (C326 / PSdZ 1935)


def native_names(con, cache):
    """psdzdata keeps only the SYSTEM datagroup names (TL_ID, CAF_ID, SIGNATURE, each holding one function of the
    same name); every other name is trimmed to '.'. They're read once from the decrypted cache into native_name and
    re-applied after every relabel, so E-Sys shows them instead of Group_37EF."""
    con.execute("CREATE TABLE IF NOT EXISTS native_name(cafd_pk INT, address TEXT, name TEXT)")
    if not con.execute("SELECT 1 FROM native_name LIMIT 1").fetchone() and cache and os.path.isdir(cache):
        rows = []
        for cpk, src in con.execute("SELECT pk, src FROM cafd").fetchall():
            p = os.path.join(cache, src or "")
            if src and os.path.exists(p):
                s = gzip.open(p, "rt", encoding="utf-8", errors="replace").read()
                for tag in NATIVE_DG.findall(s):
                    a, n = DG_ATTR(tag, "address"), DG_ATTR(tag, "name")
                    if a and n not in (None, ".", ""):
                        rows.append((cpk, a.upper(), n))
        con.executemany("INSERT INTO native_name VALUES(?,?,?)", rows)
        print(f"  {len(rows)} native datagroup names read from the cache")
    con.execute("""UPDATE datagroup SET (name, name_source) = (SELECT n.name, 'native' FROM native_name n
                     WHERE n.cafd_pk=datagroup.cafd_pk AND n.address=datagroup.address)
                   WHERE name IS NULL AND EXISTS (SELECT 1 FROM native_name n
                     WHERE n.cafd_pk=datagroup.cafd_pk AND n.address=datagroup.address)""")
    con.execute("""UPDATE func SET (name, name_source) = (SELECT d.name, 'native' FROM datagroup d WHERE d.pk=func.dg_pk)
                   WHERE name_source='derived' AND dg_pk IN (SELECT pk FROM datagroup WHERE name_source='native')""")


def protect_system(con):
    r"""SYSTEM datagroups (TL_ID, CAF_ID, SIGNATURE) keep the names the CAF gives them, and so do their functions:
    PSdZ checks them when E-Sys saves an FDL, and any other name fails with C326 / PSdZ 1935 "not a valid CAF".
    Names keyed by address alone (names\*.tsv group rows, untrimmed '*' group fallbacks) come from versions where
    another group sat at that address: 00007083 025_068_176 has TL_ID at 3453, which newer versions use for RSRS
    (TL_ID moved to 3454). Likewise a SYSTEM name never labels a USER group."""
    sysg = "(SELECT pk FROM datagroup WHERE upper(coalesce(dg_class, ''))='SYSTEM')"
    known = "EXISTS (SELECT 1 FROM native_name n WHERE n.cafd_pk=datagroup.cafd_pk AND n.address=datagroup.address)"
    n = con.execute(f"""SELECT count(*) FROM datagroup WHERE pk IN {sysg} AND {known} AND coalesce(name, '') !=
                          (SELECT n.name FROM native_name n WHERE n.cafd_pk=datagroup.cafd_pk
                           AND n.address=datagroup.address)""").fetchone()[0]
    con.execute(f"""UPDATE datagroup SET (name, name_source) = (SELECT n.name, 'native' FROM native_name n
                          WHERE n.cafd_pk=datagroup.cafd_pk AND n.address=datagroup.address)
                        WHERE pk IN {sysg} AND {known} AND coalesce(name_source, '') != 'native'""")
    n += con.execute(f"""UPDATE datagroup SET name=NULL, name_source=NULL
                         WHERE pk IN {sysg} AND NOT {known} AND name IS NOT NULL""").rowcount
    con.execute(f"""UPDATE func SET (name, name_source, comment) = (SELECT d.name, 'native', NULL FROM datagroup d
                      WHERE d.pk=func.dg_pk)
                    WHERE dg_pk IN {sysg} AND dg_pk IN (SELECT pk FROM datagroup WHERE name_source='native')
                      AND coalesce(name_source, '') != 'native'""")
    con.execute(f"""UPDATE func SET name = address || '_B' || start || CASE WHEN end != start THEN '-' || end ELSE ''
                      END || '_' || mask_hex, name_source='derived', comment=NULL
                    WHERE dg_pk IN {sysg} AND dg_pk NOT IN (SELECT pk FROM datagroup WHERE name_source='native')
                      AND name_source != 'derived'""")
    reserved = ",".join(f"'{x}'" for x in SYSTEM_NAMES)
    n += con.execute(f"""UPDATE datagroup SET name=NULL, name_source=NULL
                         WHERE pk NOT IN {sysg} AND upper(name) IN ({reserved})
                           AND coalesce(name_source, '') != 'native'""").rowcount
    if n:
        print(f"  {n} SYSTEM / USER datagroup names put back to the CAF's own")


UNTRIMMED_DIR = os.path.join(config.CONTRIB, "untrimmed")


def apply_untrimmed(con, folder):
    r"""definitions\untrimmed\ (ocm\untrimmed.py), keyed by datagroup layout:
    (the top-level <id>.tsv.gz is the compatibility pack for v2 / v3.0.0 and isn't read here)
    - bmw\<id>.tsv.gz: BMW's own names (psdzdata that still carried them). Every datagroup whose layout hash matches
      gets them (group names also by address as a fallback). Beats contributed definitions, cheat sheets and
      placeholders; my_names.tsv and names\*.tsv still win. A function with value codes that layout doesn't name
      (a reserved bit reused) keeps the name but marked unverified (VALUES_NOTE). Where BMW named a field differently
      in versions with the same layout (W / X rows), each version gets its own name, and a version not packaged the
      nearest packaged version's, marked unverified (apply_untrimmed_versions).
    - transferred\<id>.tsv.gz: names from E-Sys Plus's reference CAFDs, realigned onto the layouts they were made
      for (untrimmed.realign). Matched by field (apply_transferred, untrimmed.transfer_match), only for functions
      that are still placeholders or carry an unverified name, always marked unverified (TRANSFER_NOTE).
    Functions still unnamed after that fall back to an exact field match of BMW's own names, marked as unverified
    (apply_untrimmed_fields, issue #8). Set-based: a few joins, not one UPDATE per name."""
    import untrimmed as U
    tdir = os.path.join(folder, "transferred") if folder else None
    gdir = os.path.join(folder, "bmw") if folder else None   # the top folder is the pack for v2 / v3.0.0: not read
    files = glob.glob(os.path.join(gdir, "*.tsv.gz")) if gdir and os.path.isdir(gdir) else []
    tfiles = glob.glob(os.path.join(tdir, "*.tsv.gz")) if tdir and os.path.isdir(tdir) else []
    if not files and not tfiles:
        return
    con.executescript("""
        DROP TABLE IF EXISTS temp.dg_hash; DROP TABLE IF EXISTS temp.u_g; DROP TABLE IF EXISTS temp.u_f;
        DROP TABLE IF EXISTS temp.u_v;
        CREATE TEMP TABLE dg_hash(dg_pk INTEGER PRIMARY KEY, hash TEXT);
        -- t: 0 = BMW's own name, 1 = transferred
        CREATE TEMP TABLE u_g(cafd_id TEXT, address TEXT, hash TEXT, name TEXT, t INT);
        CREATE TEMP TABLE u_f(cafd_id TEXT, address TEXT, hash TEXT, start INT, end INT, mask TEXT, name TEXT, t INT);
        CREATE TEMP TABLE u_v(cafd_id TEXT, address TEXT, hash TEXT, start INT, end INT, mask TEXT, hex TEXT, name TEXT,
                              t INT);
    """)
    present = {r[0] for r in con.execute("SELECT DISTINCT cafd_id FROM cafd")}
    ids = sorted({os.path.basename(p)[:8].upper() for p in files + tfiles} & present)
    fidx, tidx, vidx, ridx = {}, {}, {}, {}
    for cid in ids:
        if tdir:
            ridx[cid] = U.rejected_names(cid, os.path.join(tdir, "rejected"))
        for t, d in ((0, gdir), (1, tdir)):
            groups, fallback = U.load(cid, d)
            con.executemany("INSERT INTO u_g VALUES(?,?,?,?,?)", [(cid, a, "*", n, t) for a, n in fallback.items()]
                            + [(cid, a, h, g["G"], t) for (a, h), g in groups.items() if g["G"]])
            if t == 1:
                tidx[cid] = groups                      # applied in Python (apply_transferred)
                continue
            fidx[cid] = U.field_index(groups)           # the field fallback borrows BMW's own names only
            vidx[cid] = {key: g for key, g in groups.items() if g["W"] or g["X"]}
            con.executemany("INSERT INTO u_f VALUES(?,?,?,?,?,?,?,?)",
                            [(cid, a, h, *k, n, t) for (a, h), g in groups.items() for k, n in g["F"].items()])
            con.executemany("INSERT INTO u_v VALUES(?,?,?,?,?,?,?,?,?)",
                            [(cid, a, h, *k, n, t) for (a, h), g in groups.items() for k, n in g["V"].items()])
        rows = defaultdict(list)
        for dpk, st, en, mk in con.execute(
                "SELECT f.dg_pk, f.start, f.end, f.mask FROM func f JOIN cafd c ON c.pk=f.cafd_pk "
                "WHERE c.cafd_id=? ORDER BY f.dg_pk, f.idx", (cid,)):
            rows[dpk].append((st, en, mk))
        con.executemany("INSERT INTO dg_hash VALUES(?,?)", [(d, U.layout_hash(l)) for d, l in rows.items()])
    sql_text = lambda s: s.replace("'", "''")  # noqa: E731
    con.executescript("""
        CREATE INDEX temp.ix_ug ON u_g(cafd_id, address, hash);
        CREATE INDEX temp.ix_uf ON u_f(cafd_id, address, hash, start, end, mask);
        CREATE INDEX temp.ix_uv ON u_v(cafd_id, address, hash, start, end, mask, hex);
        UPDATE datagroup SET name = coalesce(
              (SELECT u.name FROM u_g u JOIN cafd c ON c.cafd_id=u.cafd_id JOIN dg_hash h ON h.dg_pk=datagroup.pk
               WHERE c.pk=datagroup.cafd_pk AND u.address=datagroup.address AND u.hash=h.hash ORDER BY u.t),
              (SELECT u.name FROM u_g u JOIN cafd c ON c.cafd_id=u.cafd_id
               WHERE c.pk=datagroup.cafd_pk AND u.address=datagroup.address AND u.hash='*' ORDER BY u.t)),
            name_source='untrimmed'
         WHERE coalesce(name_source, '') NOT IN ('local', 'community')
           AND EXISTS (SELECT 1 FROM u_g u JOIN cafd c ON c.cafd_id=u.cafd_id
                       WHERE c.pk=datagroup.cafd_pk AND u.address=datagroup.address);
        -- BMW's own names
        UPDATE func SET name = u.name, name_source = 'untrimmed', comment = @KEEP@
          FROM dg_hash h, cafd c, u_f u
         WHERE h.dg_pk = func.dg_pk AND c.pk = func.cafd_pk AND u.cafd_id = c.cafd_id AND u.address = func.address
           AND u.hash = h.hash AND u.start = func.start AND u.end = func.end AND u.mask = lower(func.mask) AND u.t = 0
           AND func.name_source NOT IN ('local', 'community');
        -- ... where that layout names some of this function's value codes, but not all: the field may be reused
        UPDATE func SET name = name || '@MARK@', comment = coalesce(comment || ' | ', '') || '@VALUES_NOTE@'
         WHERE name_source = 'untrimmed' AND EXISTS (
               SELECT 1 FROM val v, dg_hash h, cafd c, u_f u WHERE v.func_pk = func.pk AND h.dg_pk = func.dg_pk
                  AND c.pk = func.cafd_pk AND u.cafd_id = c.cafd_id AND u.address = func.address AND u.hash = h.hash
                  AND u.start = func.start AND u.end = func.end AND u.mask = lower(func.mask) AND u.t = 0
                  AND EXISTS (SELECT 1 FROM u_v w WHERE w.cafd_id = u.cafd_id AND w.address = u.address
                              AND w.hash = u.hash AND w.start = u.start AND w.end = u.end AND w.mask = u.mask
                              AND w.t = 0)
                  AND NOT EXISTS (SELECT 1 FROM u_v w WHERE w.cafd_id = u.cafd_id AND w.address = u.address
                              AND w.hash = u.hash AND w.start = u.start AND w.end = u.end AND w.mask = u.mask
                              AND w.hex = upper(v.hex) AND w.t = 0));
        -- value names keep the value number and rule hint: "wert_02 nicht_aktiv [SA5AC]"
        UPDATE val SET label = 'wert_' || printf('%02d', val.idx + 1) || ' ' || u.name ||
                 CASE WHEN instr(val.label, '[') > 0 THEN ' ' || substr(val.label, instr(val.label, '[')) ELSE '' END,
               label_source = 'untrimmed\'
          FROM func f, dg_hash h, cafd c, u_v u
         WHERE f.pk = val.func_pk AND h.dg_pk = f.dg_pk AND c.pk = f.cafd_pk AND u.cafd_id = c.cafd_id
           AND u.address = f.address AND u.hash = h.hash AND u.start = f.start AND u.end = f.end
           AND u.mask = lower(f.mask) AND u.hex = val.hex AND val.label_source NOT IN ('local', 'community')
           AND u.t = 0;
    """.replace("@KEEP@", KEEP_COMMENT).replace("@MARK@", sql_text(U.UNVERIFIED)).replace("@VALUES_NOTE@", sql_text(U.VALUES_NOTE))
       .replace("@TRANSFER_NOTE@", sql_text(U.TRANSFER_NOTE)))
    nv = apply_untrimmed_versions(con, vidx)
    apply_transferred(con, tidx)
    apply_untrimmed_fields(con, fidx)
    apply_esysplus_notes(con, ridx)                  # after the field fallback: borrowed BMW names get it too
    mark = sql_text(U.UNVERIFIED)
    n = [con.execute(f"SELECT count(*) FROM {t} WHERE {c}='untrimmed'").fetchone()[0]
         for t, c in (("datagroup", "name_source"), ("func", "name_source"), ("val", "label_source"))]
    nm = con.execute(f"SELECT count(*) FROM func WHERE name_source='untrimmed' AND name LIKE '%{mark}'").fetchone()[0]
    tr = [con.execute(f"SELECT count(*) FROM {t} WHERE {c}='transferred'").fetchone()[0]
          for t, c in (("func", "name_source"), ("val", "label_source"))]
    p = [con.execute(f"SELECT count(*) FROM {t} WHERE {c}='untrimmed-pos'").fetchone()[0]
         for t, c in (("func", "name_source"), ("val", "label_source"))]
    print(f"  BMW untrimmed names ({len(ids)} CAFD ids): {n[0]} groups, {n[1]} functions"
          + (f" ({nm} marked{U.UNVERIFIED}: value codes that layout doesn't name)" if nm else "")
          + f", {n[2]} values named"
          + (f"; named by CAFD version: {nv[0]} functions ({nv[1]} from the nearest packaged version, marked)"
             if nv[0] else "")
          + (f"; by field position (marked{U.POS_MARK}): {p[0]} functions, {p[1]} values" if any(p) else "")
          + (f"; transferred by E-Sys Plus (marked{U.UNVERIFIED}): {tr[0]} functions, {tr[1]} values" if any(tr) else ""))


def apply_untrimmed_versions(con, vidx):
    r"""BMW's own names for fields that versions with the same layout name differently (bmw\ W / X rows,
    untrimmed.pick): the layout match gave every version the F / V name; here a packaged version gets its own name,
    and any other version the nearest packaged version's, marked unverified with VERSIONS_NOTE.
    -> (functions renamed or marked, of those from the nearest version)"""
    import untrimmed as U
    fupd, vupd, near_n = [], [], 0
    for cid, groups in vidx.items():
        if not groups:
            continue
        rows = con.execute(
            "SELECT f.pk, f.address, h.hash, f.start, f.end, f.mask, f.name, f.comment, "
            "CASE WHEN c.version GLOB '[0-9][0-9][0-9]_[0-9][0-9][0-9]_[0-9][0-9][0-9]' THEN c.version "
            "ELSE printf('%03d_%03d_%03d', c.main, c.sub, c.patch) END FROM func f JOIN cafd c ON c.pk=f.cafd_pk "
            "JOIN dg_hash h ON h.dg_pk=f.dg_pk WHERE c.cafd_id=? AND f.name_source='untrimmed'", (cid,)).fetchall()
        for fpk, addr, h, st, en, mk, name, cmt, ver in rows:
            g = groups.get((addr, h))
            k = (st, en, U.norm_mask(mk))
            if g is None or not (g["W"].get(k) or any(x[:3] == k for x in g["X"])):
                continue
            if g["W"].get(k):
                n, proven, near = U.pick(g["W"][k], g["F"].get(k), ver)
                marked = (name or "").endswith(U.UNVERIFIED.strip())
                if not proven:
                    near_n += 1
                    note = U.versions_note(near)
                    fupd.append((U.mark(n), " | ".join(x for x in (cmt, note) if x), fpk))
                elif n != U.unmark(name):
                    fupd.append((U.mark(n) if marked else n, cmt, fpk))
            for vpk, vi, hx, label in con.execute(
                    "SELECT pk, idx, upper(hex), label FROM val WHERE func_pk=? AND label_source='untrimmed'", (fpk,)):
                kv = k + (hx,)
                if not g["X"].get(kv):
                    continue
                vn, _p, _n = U.pick(g["X"][kv], g["V"].get(kv), ver)
                hint = label[label.index("["):] if label and "[" in label else ""
                vupd.append((f"wert_{vi + 1:02d} {vn}" + (f" {hint}" if hint else ""), vpk))
    con.executemany("UPDATE func SET name=?, comment=? WHERE pk=?", fupd)
    con.executemany("UPDATE val SET label=? WHERE pk=?", vupd)
    return len(fupd), near_n


def apply_esysplus_notes(con, ridx):
    """Where BMW's own name for a field won over E-Sys Plus's realigned one (vet rejected it), say what E-Sys Plus
    calls it in the comment (untrimmed.ESYSPLUS_NAME_NOTE): usually the same setting under another BMW name, which
    helps finding it from a cheat sheet or another tool. -> functions noted"""
    import untrimmed as U
    upd = []
    for cid, rej in ridx.items():
        if not rej:
            continue
        for fpk, addr, name, st, en, mk, cmt in con.execute(
                "SELECT f.pk, f.address, f.name, f.start, f.end, f.mask, f.comment FROM func f "
                "JOIN cafd c ON c.pk=f.cafd_pk WHERE c.cafd_id=? AND f.name_source IN ('untrimmed', 'untrimmed-pos')",
                (cid,)).fetchall():
            other = U.esysplus_name(rej, addr, st, en, mk, name)
            if other:
                note = U.ESYSPLUS_NAME_NOTE.format(other)
                if note not in (cmt or ""):
                    upd.append((" | ".join(x for x in (cmt, note) if x), fpk))
    con.executemany("UPDATE func SET comment=? WHERE pk=?", upd)
    return len(upd)


def strip_unverified_note(comment):
    """comment without the note mark_unverified appended (when another source replaces that name)."""
    c = comment or ""
    if " | Name from " in c:
        return c[:c.index(" | Name from ")]
    return "" if c.startswith("Name from ") else c


def apply_transferred(con, tidx):
    r"""Names from E-Sys Plus's reference CAFDs (definitions\untrimmed\transferred, realigned): a function that is
    still a placeholder or carries an unverified name gets the one untrimmed.realign decided for its own layout (every
    layout in the maintainer's definition DBs), when every value code has a value name there. A layout that isn't
    packaged (a newer version) borrows only for multi-value fields, by the same field in the packaged layouts
    (untrimmed.transfer_match; on/off flags need realign's neighbourhood check). Always marked unverified, with
    TRANSFER_NOTE."""
    import untrimmed as U
    fupd, vupd = [], []
    for cid, groups in tidx.items():
        if not groups:
            continue
        idx = U.transfer_index(groups)
        hashes = dict(con.execute("SELECT f.pk, h.hash FROM func f JOIN cafd c ON c.pk=f.cafd_pk "
                                  "JOIN dg_hash h ON h.dg_pk=f.dg_pk WHERE c.cafd_id=?", (cid,)))
        vals = defaultdict(list)
        for fpk, vpk, vi, hx, label, lsrc, raw in con.execute(
                "SELECT v.func_pk, v.pk, v.idx, upper(v.hex), v.label, v.label_source, coalesce(r.raw, '') FROM val v "
                "JOIN func f ON f.pk=v.func_pk JOIN cafd c ON c.pk=f.cafd_pk LEFT JOIN rule r ON r.id=v.rule_id "
                "WHERE c.cafd_id=? AND v.hex IS NOT NULL", (cid,)):
            vals[fpk].append((vpk, vi, hx, label, lsrc, raw))
        for fpk, addr, st, en, mk, name, src, cmt in con.execute(
                "SELECT f.pk, f.address, f.start, f.end, f.mask, f.name, f.name_source, f.comment FROM func f "
                "JOIN cafd c ON c.pk=f.cafd_pk WHERE c.cafd_id=? AND (f.name_source='derived' OR "
                "(f.name_source IN ('contributed', 'sheet', 'cheatsheet', 'legacy') AND f.name LIKE ?))",
                (cid, "%" + U.UNVERIFIED)).fetchall():
            k = (st, en, U.norm_mask(mk))
            v = vals.get(fpk, [])
            hexes = {x[2] for x in v}
            g = groups.get((addr, hashes.get(fpk)))
            if g is not None:                            # a packaged layout: realign's decision for it, or nothing
                if k not in g["F"] or not all(k + (x,) in g["V"] for x in hexes):
                    continue
                m = (g["F"][k], {x: g["V"][k + (x,)] for x in hexes})
            elif (addr,) + k in idx:
                m = U.transfer_match(idx, addr, st, en, mk, hexes)   # flags need a rule print: never here
            else:
                continue
            if not m:
                continue
            n, vnames = m
            keep = strip_unverified_note(cmt) if src != "derived" else ""
            fupd.append((U.mark(n), " | ".join(x for x in (keep, U.TRANSFER_NOTE) if x), fpk))
            for vpk, vi, hx, label, lsrc, _raw in v:
                if lsrc not in ("local", "community") and hx in vnames:
                    hint = label[label.index("["):] if label and "[" in label else ""
                    vupd.append((f"wert_{vi + 1:02d} {vnames[hx]}" + (f" {hint}" if hint else ""), vpk))
    con.executemany("UPDATE func SET name=?, name_source='transferred', comment=? WHERE pk=?", fupd)
    con.executemany("UPDATE val SET label=?, label_source='transferred' WHERE pk=?", vupd)


def apply_untrimmed_fields(con, fidx):
    r"""Field fallback (issue #8) for functions the layout match left as placeholders: a group whose layout isn't
    packaged (e.g. one field split in two) borrows names by exact address/start/end/mask (untrimmed.field_match).
    Fills only 'derived' placeholders, so contributed definitions, cheat sheets and names files keep priority
    (a function they named the same way still gets the value names). Borrowed names end in untrimmed.POS_MARK
    and use source 'untrimmed-pos', which pack-db never reads back."""
    import untrimmed as U
    fupd, vupd = [], []
    for cid, idx in fidx.items():
        if not idx:
            continue
        for fpk, addr, st, en, mk, fname, src, cmt in con.execute(
                "SELECT f.pk, f.address, f.start, f.end, f.mask, f.name, f.name_source, f.comment FROM func f "
                "JOIN cafd c ON c.pk=f.cafd_pk WHERE c.cafd_id=? AND f.name_source != 'untrimmed'", (cid,)).fetchall():
            if (addr, st, en, U.norm_mask(mk)) not in idx:
                continue
            vals = con.execute("SELECT pk, idx, upper(hex), label, label_source FROM val WHERE func_pk=?",
                               (fpk,)).fetchall()
            m = U.field_match(idx, addr, st, en, mk, {v[2] for v in vals if v[2]})
            if not m:
                continue
            name, vnames = m
            if src == "derived":
                fupd.append((name + U.POS_MARK, " | ".join(x for x in (cmt, U.POS_NOTE) if x), fpk))
            elif U.unmark(fname).lower() != name.strip().lower():
                continue
            for vpk, vi, hx, label, src in vals:
                if src == "derived" and hx in vnames:
                    hint = label[label.index("["):] if label and "[" in label else ""
                    vupd.append((f"wert_{vi + 1:02d} {vnames[hx]}" + (f" {hint}" if hint else ""), vpk))
    con.executemany("UPDATE func SET name=?, name_source='untrimmed-pos', comment=? WHERE pk=?", fupd)
    con.executemany("UPDATE val SET label=?, label_source='untrimmed-pos' WHERE pk=?", vupd)


VER_MATCH = ("(o.ver_min IS NULL OR c.main * 1000000 + c.sub * 1000 + c.patch >= o.ver_min) AND "
             "(o.ver_max IS NULL OR c.main * 1000000 + c.sub * 1000 + c.patch <= o.ver_max)")
SCOPED_FIRST = "(o.ver_min IS NULL AND o.ver_max IS NULL)"     # 0 for a version-scoped row: it sorts first


def apply_overrides(con):
    r"""Resolve name_override rows. A row applies to every version of its CAFD, or only to the versions in its
    range (ver_min / ver_max: names\versioned\*.tsv, versions="..." on contributed definitions).
    Priority: local (my_names.tsv) > community (names\*.tsv, names\versioned\*.tsv) > contributed (definition
    XMLs) > sheet (names\cheatsheet\*.tsv) > cheatsheet (imported sheets) > legacy (names\legacy_*.tsv); within a
    source, a version-scoped row beats an every-version one."""
    ensure_override_columns(con)
    sql = ("""
    UPDATE datagroup SET (name, name_source) = (SELECT o.name, o.source FROM name_override o JOIN cafd c ON c.cafd_id=o.cafd_id
         WHERE c.pk=datagroup.cafd_pk AND o.address=datagroup.address AND o.start IS NULL
         ORDER BY PRIO LIMIT 1)
     WHERE EXISTS (SELECT 1 FROM name_override o JOIN cafd c ON c.cafd_id=o.cafd_id
         WHERE c.pk=datagroup.cafd_pk AND o.address=datagroup.address AND o.start IS NULL);
    -- names and comments resolve separately: a comment-only row (name '') never hides a real name
    UPDATE func SET (name, name_source) = (SELECT o.name, o.source
         FROM name_override o JOIN cafd c ON c.cafd_id=o.cafd_id
         WHERE c.pk=func.cafd_pk AND o.address=func.address AND o.start=func.start AND o.end=func.end
           AND o.mask=func.mask AND o.value_hex IS NULL AND o.name != ''
         ORDER BY PRIO LIMIT 1)
     WHERE EXISTS (SELECT 1 FROM name_override o JOIN cafd c ON c.cafd_id=o.cafd_id
         WHERE c.pk=func.cafd_pk AND o.address=func.address AND o.start=func.start AND o.end=func.end
           AND o.mask=func.mask AND o.value_hex IS NULL AND o.name != '');
    UPDATE func SET comment = (SELECT o.comment
         FROM name_override o JOIN cafd c ON c.cafd_id=o.cafd_id
         WHERE c.pk=func.cafd_pk AND o.address=func.address AND o.start=func.start AND o.end=func.end
           AND o.mask=func.mask AND o.value_hex IS NULL AND coalesce(o.comment, '') != ''
         ORDER BY PRIO LIMIT 1)
     WHERE EXISTS (SELECT 1 FROM name_override o JOIN cafd c ON c.cafd_id=o.cafd_id
         WHERE c.pk=func.cafd_pk AND o.address=func.address AND o.start=func.start AND o.end=func.end
           AND o.mask=func.mask AND o.value_hex IS NULL AND coalesce(o.comment, '') != '');
    UPDATE val SET (label, label_source) = (SELECT
           -- cheat-sheet value names keep the derived rule hint: "wert_02 aktiv [SA5AC]"
           CASE WHEN o.source IN ('cheatsheet', 'sheet') OR (o.source IN ('local', 'community', 'contributed') AND o.name NOT LIKE 'wert%') THEN 'wert_' || printf('%02d', val.idx + 1) || ' ' || o.name ||
                CASE WHEN instr(val.label, '[') > 0 THEN ' ' || substr(val.label, instr(val.label, '[')) ELSE '' END
                ELSE o.name END, o.source FROM name_override o
         JOIN func f ON f.pk=val.func_pk JOIN cafd c ON c.pk=f.cafd_pk
         WHERE c.cafd_id=o.cafd_id AND o.address=f.address AND o.start=f.start AND o.end=f.end
           AND o.mask=f.mask AND o.value_hex=val.hex ORDER BY PRIO LIMIT 1)
     WHERE func_pk IN (SELECT f.pk FROM func f JOIN cafd c ON c.pk=f.cafd_pk JOIN name_override o
         ON o.cafd_id=c.cafd_id AND o.address=f.address AND o.start=f.start AND o.end=f.end AND o.mask=f.mask
         AND o.value_hex IS NOT NULL)
       AND EXISTS (SELECT 1 FROM name_override o JOIN func f ON f.pk=val.func_pk JOIN cafd c ON c.pk=f.cafd_pk
         WHERE c.cafd_id=o.cafd_id AND o.address=f.address AND o.start=f.start AND o.end=f.end
           AND o.mask=f.mask AND o.value_hex=val.hex);
    """)
    sql = (sql.replace("c.cafd_id=o.cafd_id", "c.cafd_id=o.cafd_id AND VER_MATCH")
              .replace("o.cafd_id=c.cafd_id", "o.cafd_id=c.cafd_id AND VER_MATCH")
              .replace("ORDER BY PRIO", "ORDER BY PRIO, SCOPED_FIRST"))
    con.executescript(sql.replace("VER_MATCH", VER_MATCH).replace("SCOPED_FIRST", SCOPED_FIRST)
                         .replace("PRIO", PRIO))
    n = con.execute("SELECT count(*) FROM name_override").fetchone()[0]
    print(f"  {n} name overrides applied")
    mark_unverified(con)
    bmw_placeholders(con)


UNVERIFIED_NOTE = "Name from {} for any version of this CAFD, not checked for this version: unverified"
# func.comment without the note mark_unverified appended (when another source replaces that name)
KEEP_COMMENT = ("CASE WHEN instr(func.comment, ' | Name from ') > 0 THEN substr(func.comment, 1, "
                "instr(func.comment, ' | Name from ') - 1) WHEN func.comment LIKE 'Name from %' THEN NULL "
                "ELSE func.comment END")
SOURCE_LABEL = {"community": "a names file", "contributed": "a contributed definition", "sheet": "a cheat sheet",
                "cheatsheet": "a cheat sheet", "legacy": "a legacy names file"}


def mark_unverified(con):
    r"""A function name counts as verified for a CAFD version only when its row says it holds for that version:
    my_names.tsv (your own), names\versioned\*.tsv, versions="..." on a contributed definition, or the version a
    contributed definition was made from. Every other override name (names\*.tsv, cheat sheets, legacy names,
    other versions of a definition) is a guess by field position for this version, like a transferred untrimmed
    name: it gets untrimmed.UNVERIFIED and a note saying where it came from."""
    import untrimmed as U
    proven = ("EXISTS (SELECT 1 FROM name_override o JOIN cafd c ON c.cafd_id=o.cafd_id AND " + VER_MATCH +
              " WHERE c.pk=func.cafd_pk AND o.address=func.address AND o.start=func.start AND o.end=func.end"
              " AND o.mask=func.mask AND o.value_hex IS NULL AND o.name=func.name AND o.source=func.name_source"
              " AND NOT " + SCOPED_FIRST + ")")
    rows = con.execute("SELECT pk, name, name_source, comment FROM func WHERE name_source IN "
                       "('community', 'contributed', 'sheet', 'cheatsheet', 'legacy') AND NOT " + proven).fetchall()
    con.executemany("UPDATE func SET name=?, comment=? WHERE pk=?",
                    [(U.mark(n), " | ".join(x for x in (c, UNVERIFIED_NOTE.format(SOURCE_LABEL[s])) if x), pk)
                     for pk, n, s, c in rows])
    print(f"  {len(rows)} names from names files, definitions and cheat sheets marked unverified{U.UNVERIFIED}")


def bmw_placeholders(con):
    """Functions without a known name get BMW's trimmed-function convention:
    <GroupName>_<start>_<end>_<mask as decimal>, e.g. PfFesMaster_9_9_255 (address if the group is unnamed)."""
    upd = []
    for fpk, addr, gname, st, en, mask in con.execute(
            "SELECT f.pk, f.address, d.name, f.start, f.end, f.mask FROM func f JOIN datagroup d ON d.pk=f.dg_pk "
            "WHERE f.name_source='derived'"):
        m = mask or ""
        md = str(int(m[:-1], 2)) if m.endswith("b") and set(m[:-1]) <= {"0", "1"} and m[:-1] else m
        upd.append((f"{gname or addr}_{st}_{en}_{md}", fpk))
    con.executemany("UPDATE func SET name=? WHERE pk=?", upd)
    print(f"  {len(upd)} functions named <group>_<start>_<end>_<mask>")


# ------------------------------------------------------------------ main
def cache_files(folder):
    """(cafd_id, main, sub, patch, path) of every decrypted CAFD in folder, sorted."""
    files = []
    for p in glob.glob(os.path.join(folder, "cafd_*.xml.gz")):
        m = FILE_RE.search(os.path.basename(p))
        if m:
            files.append((m.group(1).upper(), int(m.group(2)), int(m.group(3)), int(m.group(4)), p))
    return sorted(files)


def ingest(con, files, series, progress=True):
    """Insert parsed CAFDs (cache_files rows) into a DB created with SCHEMA."""
    rule_ids = dict(con.execute("SELECT raw, id FROM rule").fetchall())

    def rid(raw):
        if raw is None:
            return None
        i = rule_ids.get(raw)
        if i is None:
            i = rule_ids[raw] = len(rule_ids) + 1
            con.execute("INSERT INTO rule(id, raw) VALUES(?,?)", (i, raw))
        return i

    for n, (cid, mv, sv, pv, path) in enumerate(files, 1):
        ver = f"{mv:03d}_{sv:03d}_{pv:03d}"
        cpk = con.execute("INSERT INTO cafd(cafd_id,main,sub,patch,version,series,ecu,src) VALUES(?,?,?,?,?,?,?,?)",
                          (cid, mv, sv, pv, ver, series, None, os.path.basename(path))).lastrowid
        try:
            dgs = parse_cafd(path, series)
        except Exception as e:
            print(f"  parse error {path}: {e}", file=sys.stderr)
            continue
        for dg in dgs:
            dpk = con.execute("INSERT INTO datagroup(cafd_pk,address,dg_class,units,active_rule) VALUES(?,?,?,?,?)",
                              (cpk, dg["address"], dg["dg_class"], dg["units"], rid(dg["active_raw"]))).lastrowid
            for f in dg["funcs"]:
                fpk = con.execute(
                    "INSERT INTO func(cafd_pk,dg_pk,address,idx,start,end,size,mask,mask_hex,default_hex) "
                    "VALUES(?,?,?,?,?,?,?,?,?,?)",
                    (cpk, dpk, dg["address"], f["idx"], f["start"], f["end"], f["size"], f["mask"],
                     f["mask_hex"], f["default_hex"])).lastrowid
                con.executemany("INSERT INTO val(func_pk,idx,hex,is_default,rule_id) VALUES(?,?,?,?,?)",
                                [(fpk, vi, hx, int(d), rid(raw)) for vi, hx, d, raw in f["vals"]])
        if progress and n % 200 == 0:
            con.commit()
            print(f"  {n}/{len(files)}")
    con.commit()


def parse_args(argv=None):
    P = config.paths()
    ap = argparse.ArgumentParser()
    ap.add_argument("--cache", default=P.cache)
    ap.add_argument("--out", default=P.db)
    ap.add_argument("--series", default=P.cfg["series"])
    ap.add_argument("--fafp", default=P.fafp)
    ap.add_argument("--ista", default=P.cfg.get("ista_db") or None)
    ap.add_argument("--verified", default=os.path.join(config.DATA, "fp_crits_verified.tsv"))
    ap.add_argument("--typekey", default=os.path.join(config.DATA, "fp_crits_typekey.tsv"))
    ap.add_argument("--curated", default=os.path.join(config.DATA, "fp_crits_curated.tsv"))
    ap.add_argument("--fpdef", default=None, help="optional curated FP definition XML (fallback crit labels)")
    ap.add_argument("--names", nargs="*", default=P.name_files(), help="community name files (names\\*.tsv)")
    ap.add_argument("--versioned-names", nargs="*", default=P.versioned_name_files(),
                    help="version-scoped community name files (names\\versioned\\*.tsv)")
    ap.add_argument("--definitions", nargs="*", default=P.contributed_xmls("definition"),
                    help="contributed CafdDefinition XMLs (definitions/**/*.xml)")
    ap.add_argument("--sheet-names", nargs="*", default=P.sheet_name_files(),
                    help="names taken from cheat sheets that can't be shipped (names\\cheatsheet\\*.tsv)")
    ap.add_argument("--sa-titles", default=os.path.join(config.DATA, "sa_titles.tsv"),
                    help="SA code -> title, used when no ISTA database is set")
    ap.add_argument("--my-names", default=P.my_names)
    ap.add_argument("--cheat-names", default=P.cheat_names,
                    help="from cheat_import.py (local cheat sheets); names files win")
    ap.add_argument("--svt", nargs="*", default=[], help="extra SVT XMLs for ECU names")
    ap.add_argument("--mapping", default=os.path.join(P.psdzdata, "mapping") if P.psdzdata else None)
    ap.add_argument("--relabel", action="store_true", help="recompute labels/names in an existing DB")
    ap.add_argument("--context", default=P.context or "none",
                    help="FP xml of a reference vehicle: simplify labels for its vehicle class "
                         "(series/body/market/LCI/engine/date); 'none' for full rules")
    return ap.parse_args(argv)


def main():
    a = parse_args()
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

    crits = load_crits(a)
    print(f"{len(crits)} FP criteria labelled: " +
          ", ".join(f"{k}={v}" for k, v in Counter(c['source'] for c in crits.values()).items()))
    overrides = load_all_names(a)
    print(f"{len(overrides)} name rows from {len(a.names)} names files, {len(a.sheet_names)} sheet-name files, "
          f"{len(a.definitions)} definition XMLs"
          + (", cheat sheets" if os.path.exists(a.cheat_names or "") else "")
          + (", my_names.tsv" if os.path.exists(a.my_names or "") else ""))

    if a.relabel:
        if not os.path.exists(a.out):
            sys.exit(f"no DB at {a.out}: run a full build first")
        con = sqlite3.connect(a.out)
        ensure_override_columns(con)
        con.execute("DELETE FROM name_override")
        con.executemany(OVERRIDE_INSERT, overrides)
        ctx = load_fp(a.context) if a.context and a.context != "none" else None
        con.execute("INSERT OR REPLACE INTO meta VALUES('context', ?)", (a.context or "none",))
        refresh_ecus(con, a)
        relabel(con, crits, a.series, ctx, a.cache)
        con.commit()
        con.close()
        print("relabelled", a.out, "context:", a.context or "none")
        return

    files = cache_files(a.cache)
    if not files:
        sys.exit(f"no decrypted CAFDs in {a.cache}: run the decrypt step first")
    os.makedirs(os.path.dirname(os.path.abspath(a.out)), exist_ok=True)
    print(f"{len(files)} CAFD files, {len({f[0] for f in files})} ids")

    tmp = a.out + ".tmp"
    if os.path.exists(tmp):
        os.remove(tmp)
    con = sqlite3.connect(tmp)
    con.execute("PRAGMA journal_mode=OFF")
    con.execute("PRAGMA synchronous=OFF")
    con.executescript(SCHEMA)
    con.executemany("INSERT INTO meta VALUES(?,?)", [("series", a.series), ("cache", a.cache), ("fafp", a.fafp)])

    ingest(con, files, a.series)
    con.executescript(INDEXES)
    con.executemany(OVERRIDE_INSERT, overrides)
    ctx = load_fp(a.context) if a.context and a.context != "none" else None
    con.execute("INSERT OR REPLACE INTO meta VALUES('context', ?)", (a.context or "none",))
    refresh_ecus(con, a)
    relabel(con, crits, a.series, ctx, a.cache)
    con.commit()
    con.execute("VACUUM")
    con.close()
    if os.path.exists(a.out):
        os.remove(a.out)
    os.replace(tmp, a.out)
    print("wrote", a.out)


if __name__ == "__main__":
    main()
