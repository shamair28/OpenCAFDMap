r"""Coverage chart for the README (docs/images/coverage-light.svg / -dark.svg). Update GROUPS and rerun:
    python docs\make_coverage_chart.py

Per chassis family: a summary bar (unique CAFD ids across the family), then one bar per main series.
A CAFD id counts as BMW's own when definitions\\untrimmed\\bmw\\ names functions of it, as E-Sys Plus when
only definitions\\untrimmed\\transferred\\ does (shown with (?)); the rest is dynamically calculated. CAFD ids
per main series: the main series in each CAFD's vehicle profile (esys\\decrypt.js manifest.tsv)."""
import os
import sys
from xml.sax.saxutils import escape

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "ocm"))
from esys_targets import TARGET_CHASSIS, target_label  # noqa: E402

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "images")
DATA = "definitions 2026.12.09"
# (family, ids with BMW's own names, ids with only E-Sys Plus names, unique CAFD ids,
#  [(main series, BMW, E-Sys Plus, CAFD ids), ...])
GROUPS = [
    ("G-chassis", 52, 69, 143, [
        ("J029", 19, 29, 51),
        ("G038", 36, 43, 84),
        ("G030", 44, 49, 99),
        ("G008", 30, 46, 82),
        ("G015", 29, 44, 79),
        ("G011", 50, 49, 108),
        ("G001", 35, 51, 94),
        ("G042", 14, 35, 54),
        ("G029", 19, 33, 58),
        ("G007", 33, 46, 92),
        ("G005", 34, 50, 98),
        ("G020", 24, 55, 93),
        ("U006", 0, 6, 8),
        ("G070", 0, 4, 7),
        ("G060", 0, 3, 7),
    ]),
    ("F-chassis", 172, 72, 254, [
        ("F025", 68, 17, 87),
        ("F001", 108, 19, 130),
        ("F010", 102, 21, 127),
        ("F030", 53, 36, 94),
        ("F040", 18, 33, 54),
        ("F015", 62, 20, 87),
        ("F020", 41, 34, 80),
        ("F056", 38, 21, 64),
        ("F045", 36, 15, 56),
    ]),
]

THEMES = {
    "light": dict(surface="#fcfcfb", ink="#0b0b0b", ink2="#52514e", muted="#898781", grid="#e1e0d9",
                  axis="#c3c2b7", bar="#2a78d6", sum="#1b4f8f", esp="#7eaee8", sumesp="#5f8fcd", dyn="#d9e7f7", sumdyn="#cbdbef",
                  border="#e1e0d9", band="#f3f2ee"),
    "dark": dict(surface="#1a1a19", ink="#f0efec", ink2="#c3c2b7", muted="#898781", grid="#2c2c2a",
                 axis="#383835", bar="#3987e5", sum="#8bbcf5", esp="#2b5f9c", sumesp="#4b78ad", dyn="#253242", sumdyn="#2e3d50",
                 border="#2c2c2a", band="#232322"),
}

W, PAD = 760, 24
BAR_X = 192
BAR_W = 412            # 100 %
ROW_H, BAR_H = 26, 14
SUM_H, SUM_BAR = 34, 18
GAP = 18               # space before each family
TARGET_ROWS = []
for target, chassis in TARGET_CHASSIS.items():
    codes = list(chassis)
    TARGET_ROWS.extend((target if i == 0 else "", ", ".join(codes[i:i + 16]))
                       for i in range(0, len(codes), 16))
COVERAGE_Y = 80 + 21 * len(TARGET_ROWS)
TOP = COVERAGE_Y + 77
FONT = "system-ui, -apple-system, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif"


def bar_path(x, y, w, h, r=4, round_end=True):
    """Bar anchored square at the baseline (left); rounded at the right end unless another segment follows."""
    w = max(w, 2)
    r = min(r, w / 2, h / 2) if round_end else 0
    if not r:
        return f"M{x},{y} H{x + w} V{y + h} H{x} Z"
    return (f"M{x},{y} H{x + w - r} Q{x + w},{y} {x + w},{y + r} V{y + h - r} "
            f"Q{x + w},{y + h} {x + w - r},{y + h} H{x} Z")


def layout():
    """[(kind, y, label, n, tot)] and the bottom y of the plot area."""
    items, y = [], TOP
    for gi, (fam, b, t, tot, rows) in enumerate(GROUPS):
        if gi:
            y += GAP
        items.append(("sum", y, fam, (b, t), tot))
        y += SUM_H
        for s, rb, rt, rtot in rows:
            items.append(("row", y, s, (rb, rt), rtot))
            y += ROW_H
    return items, y


def svg(t):
    c = THEMES[t]
    items, bottom = layout()
    H = bottom + 94
    targets = "; ".join(f"{target}: {', '.join(codes)}" for target, codes in TARGET_CHASSIS.items())
    desc = "; ".join(f"{fam}: of {tot} CAFD ids, {b} with BMW's own names, {t} with E-Sys Plus names, the rest "
                     "dynamically calculated (" + ", ".join(f"{s} {rb}+{rt} of {rtot}" for s, rb, rt, rtot in rows)
                     + ")" for fam, b, t, tot, rows in GROUPS)
    o = [f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" viewBox="0 0 {W} {H}" '
         f'font-family="{FONT}" role="img" aria-labelledby="t d">',
         '<title id="t">E-Sys connection targets and CAFD name coverage</title>',
         f'<desc id="d">E-Sys connection targets by chassis: {escape(targets)}. Separate CAFD ID counts by '
         f'main series, not E-Sys target: {escape(desc)}. Counts do not guarantee individual ECU coverage.</desc>',
         f'<rect x="0.5" y="0.5" width="{W - 1}" height="{H - 1}" rx="10" fill="{c["surface"]}" stroke="{c["border"]}"/>',
         f'<text x="{PAD}" y="34" font-size="17" font-weight="600" fill="{c["ink"]}">E-Sys connection targets</text>',
         f'<text x="{PAD}" y="55" font-size="13" fill="{c["ink2"]}">Target code (left) and vehicle chassis codes (right)</text>']
    for i, (target, chassis) in enumerate(TARGET_ROWS):
        y = 76 + 21 * i
        if target:
            o.append(f'<text x="{PAD}" y="{y}" font-size="13" font-weight="600" '
                     f'fill="{c["ink"]}">{target_label(target)}</text>')
        o.append(f'<text x="{PAD + 97}" y="{y}" font-size="12" fill="{c["ink2"]}">{escape(chassis)}</text>')
    o.append(f'<text x="{PAD}" y="{COVERAGE_Y}" font-size="17" font-weight="600" fill="{c["ink"]}">'
             f'CAFD name coverage by main series</text>')
    o.append(f'<text x="{PAD}" y="{COVERAGE_Y + 20}" font-size="13" fill="{c["ink2"]}">'
             f'These counts use CAFD/FP series codes, not the E-Sys connection targets above.</text>')
    # legend
    lx, ly = PAD, COVERAGE_Y + 35
    for text, colour, dx in (("BMW's own names", c["bar"], 0), ("E-Sys Plus names, shown with (?)", c["esp"], 140),
                             ("Dynamically calculated by OpenLauncher", c["dyn"], 362)):
        o.append(f'<rect x="{lx + dx}" y="{ly}" width="12" height="12" rx="2" fill="{colour}"/>')
        o.append(f'<text x="{lx + dx + 18}" y="{ly + 10.5}" font-size="12" fill="{c["ink2"]}">{escape(text)}</text>')
    # family bands behind the summary rows
    for kind, y, *_ in items:
        if kind == "sum":
            o.append(f'<rect x="{PAD - 8}" y="{y - 7}" width="{W - 2 * PAD + 16}" height="{SUM_BAR + 14}" rx="6" '
                     f'fill="{c["band"]}"/>')
    y0, y1 = TOP - 10, bottom - 4
    for p in (0, 25, 50, 75, 100):
        x = BAR_X + BAR_W * p / 100
        o.append(f'<line x1="{x}" y1="{y0}" x2="{x}" y2="{y1}" stroke="{c["axis"] if p == 0 else c["grid"]}" '
                 f'stroke-width="1"/>')
        o.append(f'<text x="{x}" y="{y1 + 16}" font-size="11" fill="{c["muted"]}" text-anchor="middle">{p}%</text>')
    for kind, y, label, bt, tot in items:
        h = SUM_BAR if kind == "sum" else BAR_H
        cy = y + h / 2 + 4.5
        nb, nt = bt
        pb, pt = round(100 * nb / tot), round(100 * nt / tot)
        wb, wt = BAR_W * nb / tot, BAR_W * (nb + nt) / tot
        if kind == "sum":
            o.append(f'<text x="{PAD}" y="{cy}" font-size="14.5" font-weight="700" fill="{c["ink"]}">{label}</text>')
            o.append(f'<text x="{PAD + 92}" y="{cy}" font-size="12.5" fill="{c["ink2"]}">all CAFD ids</text>')
            fill, esp, dyn, size, weight = c["sum"], c["sumesp"], c["sumdyn"], 13.5, "700"
        else:
            o.append(f'<text x="{PAD}" y="{cy}" font-size="13" font-weight="600" fill="{c["ink"]}">{label}</text>')
            fill, esp, dyn, size, weight = c["bar"], c["esp"], c["dyn"], 12, "400"
        # remainder first (full width, rounded end), then E-Sys Plus, then BMW's own on top (square end where more follows)
        o.append(f'<path d="{bar_path(BAR_X + 1, y, BAR_W - 1, h)}" fill="{dyn}"><title>{label}: '
                 f'{tot - nb - nt} of {tot} CAFD ids dynamically calculated</title></path>')
        if nt:
            o.append(f'<path d="{bar_path(BAR_X + 1, y, wt - 1, h, round_end=(nb + nt == tot))}" fill="{esp}"><title>'
                     f'{label}: {nt} of {tot} CAFD ids with E-Sys Plus names only, shown with (?)</title></path>')
        if nb:
            o.append(f'<path d="{bar_path(BAR_X + 1, y, wb - 1, h, round_end=(nb == tot))}" fill="{fill}"><title>'
                     f'{label}: {nb} of {tot} CAFD ids with BMW\'s own names</title></path>')
        o.append(f'<text x="{BAR_X + BAR_W + 10}" y="{cy}" font-size="{size}" font-weight="{weight}" fill="{c["ink"]}">'
                 f'{pb}%<tspan font-weight="400" fill="{c["muted"]}"> + {pt}% (?)</tspan></text>')
    fy = y1 + 38
    o.append(f'<text x="{PAD}" y="{fy}" font-size="11.5" fill="{c["ink2"]}">Bars count CAFD ids per main series, '
             f'not individual cars or all functions.</text>')
    o.append(f'<text x="{PAD}" y="{fy + 16}" font-size="11.5" fill="{c["ink2"]}">Family totals count each CAFD id once. '
             f'G060, G070 and U006 list only 7-8 CAFD ids; G045 and F070 (2-4 ids) are left out.</text>')
    o.append(f'<text x="{PAD}" y="{fy + 32}" font-size="11.5" fill="{c["muted"]}">Percentages: CAFD ids with BMW\'s own names + with E-Sys Plus names only (?). '
             f'Data: {DATA}.</text>')
    o.append('</svg>')
    return "\n".join(o) + "\n"


os.makedirs(OUT, exist_ok=True)
for t in THEMES:
    with open(os.path.join(OUT, f"coverage-{t}.svg"), "w", encoding="utf-8", newline="\n") as f:
        f.write(svg(t))
print("ok")
