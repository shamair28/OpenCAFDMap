r"""Vehicle chassis, CAFD/FP main series and E-Sys connection targets, from psdzdata's own tables.

Three different groupings, often mixed up (issue #15):
  chassis            what the car is: F82
  main series        the series code in the CAFDs' vehicle profile (FP), which OpenLauncher builds definitions for
                     (Settings > Main series): F030 for an F82
  E-Sys target       the I-step series E-Sys connects with (F020-23-07-550): F020 for an F82, shown as F20 in E-Sys

data\fa\typekeys.tsv.gz (ocm\fa_tables.py, from psdzdata's KIS and the ISTA database) gives every type key its
chassis, main series and KIS group; the KIS groups psdzdata ships (data\fa\SOURCES.txt, "KIS <group> <version>")
are the E-Sys targets. Older groups the ISTA database also knows (E060, R056, K024...) aren't E-Sys targets and are
left out, and so are targets your psdzdata doesn't ship (a Lite psdzdata has no S18T for the J29 Supra)."""
import csv
import gzip
import os
import re
import sys
from collections import Counter, defaultdict

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import config  # noqa: E402

FA_DIR = os.path.join(config.DATA, "fa")
TARGET_ALIASES = {"F010": "F10", "F020": "F20", "F025": "F25"}   # how E-Sys's target list shows these


def _natural(code):
    return [int(x) if x.isdigit() else x for x in re.split(r"(\d+)", code)]


def _targets_shipped(folder):
    p = os.path.join(folder, "SOURCES.txt")
    if not os.path.exists(p):
        return set()
    with open(p, encoding="utf-8") as f:
        return {m.group(1) for m in (re.match(r"KIS (\S+) ", line) for line in f) if m}


def load(folder=FA_DIR):
    """-> (target -> [chassis], chassis -> target, main series -> [chassis]), all sorted; empty when the tables
    are missing (Check for updates brings them)."""
    p = os.path.join(folder, "typekeys.tsv.gz")
    if not os.path.exists(p):
        return {}, {}, {}
    shipped = _targets_shipped(folder)
    groups, series = defaultdict(Counter), defaultdict(set)
    with gzip.open(p, "rt", encoding="utf-8") as f:
        for r in csv.DictReader(f, delimiter="\t"):
            ch = (r.get("series") or "").strip()
            if not ch:
                continue
            if r.get("kis_group") in shipped:
                groups[ch][r["kis_group"]] += 1
            if (r.get("main_series") or "").strip():
                series[r["main_series"].strip()].add(ch)
    chassis_target = {ch: c.most_common(1)[0][0] for ch, c in groups.items()}
    target_chassis = defaultdict(list)
    for ch, t in chassis_target.items():
        target_chassis[t].append(ch)
    order = lambda d: {k: sorted(v, key=_natural) for k, v in sorted(d.items())}  # noqa: E731
    return order(target_chassis), dict(sorted(chassis_target.items(), key=lambda x: _natural(x[0]))), order(series)


TARGET_CHASSIS, CHASSIS_TARGET, SERIES_CHASSIS = load()


def target_label(target):
    alias = TARGET_ALIASES.get(target)
    return f"{target} ({alias})" if alias else target
