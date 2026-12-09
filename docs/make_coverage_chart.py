r"""Coverage chart for the README (docs/images/coverage-light.svg / -dark.svg). Update GROUPS and rerun:
    python docs\make_coverage_chart.py

Per chassis family: a summary bar (unique CAFD ids across the family), then one bar per main series.
A CAFD id counts as BMW's own when definitions\\untrimmed\\bmw\\ names functions of it, as E-Sys Plus when
only definitions\\untrimmed\\transferred\\ does (shown with (?)); the rest is dynamically calculated. CAFD ids
per main series: the main series in each CAFD's vehicle profile (esys\\decrypt.js manifest.tsv)."""
import os
from xml.sax.saxutils import escape

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "images")
DATA = "definitions 2026.12.09"
# (family, ids with BMW's own names, ids with only E-Sys Plus names, unique CAFD ids,
#  [(main series, cars, BMW, E-Sys Plus, CAFD ids), ...])
GROUPS = [
    ("G-chassis", 52, 69, 143, [
        ("J029", "Supra", 19, 29, 51),
        ("G038", "5 Series long (China)", 36, 43, 84),
        ("G030", "5/6 Series, M5", 44, 49, 99),
        ("G008", "iX3", 30, 46, 82),
        ("G015", "8 Series", 29, 44, 79),
        ("G011", "7 Series (G11/G12)", 50, 49, 108),
        ("G001", "X3, X4", 35, 51, 94),
        ("G042", "2 Series Coupé, M2", 14, 35, 54),
        ("G029", "Z4", 19, 33, 58),
        ("G007", "X7", 33, 46, 92),
        ("G005", "X5, X6, X5 M", 34, 50, 98),
        ("G020", "3/4 Series, i4, M3/M4", 24, 55, 93),
        ("U006", "2 Series Active Tourer (U06)", 0, 6, 8),
        ("G070", "7 Series (G70)", 0, 4, 7),
        ("G060", "5 Series (G60)", 0, 3, 7),
    ]),
    ("F-chassis", 172, 72, 254, [
        ("F025", "X3/X4 F25/F26", 68, 17, 87),
        ("F001", "7 Series F01/F02", 108, 19, 130),
        ("F010", "5/6 Series F10-F13, M5/M6", 102, 21, 127),
        ("F030", "3/4 Series F30-F36, M3/M4", 53, 36, 94),
        ("F040", "1 Series F40, 2 Gran Coupé", 18, 33, 54),
        ("F015", "X5/X6 F15/F16, X5 M/X6 M", 62, 20, 87),
        ("F020", "1/2 Series F20-F23, M2", 41, 34, 80),
        ("F056", "MINI F54-F60", 38, 21, 64),
        ("F045", "2 Active/Gran Tourer", 36, 15, 56),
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
LABEL_W = 250          # series code + cars
BAR_X = PAD + LABEL_W
BAR_W = 330            # 100 %
ROW_H, BAR_H = 26, 14
SUM_H, SUM_BAR = 34, 18
GAP = 18               # space before each family
TOP = 104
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
    """[(kind, y, label, sub, n, tot)] and the bottom y of the plot area."""
    items, y = [], TOP
    for gi, (fam, b, t, tot, rows) in enumerate(GROUPS):
        if gi:
            y += GAP
        items.append(("sum", y, fam, "all CAFD ids", (b, t), tot))
        y += SUM_H
        for s, cars, rb, rt, rtot in rows:
            items.append(("row", y, s, cars, (rb, rt), rtot))
            y += ROW_H
    return items, y


def svg(t):
    c = THEMES[t]
    items, bottom = layout()
    H = bottom + 94
    desc = "; ".join(f"{fam}: of {tot} CAFD ids, {b} with BMW's own names, {t} with E-Sys Plus names, the rest "
                     "dynamically calculated (" + ", ".join(f"{s} {rb}+{rt} of {rtot}" for s, _, rb, rt, rtot in rows)
                     + ")" for fam, b, t, tot, rows in GROUPS)
    o = [f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" viewBox="0 0 {W} {H}" '
         f'font-family="{FONT}" role="img" aria-labelledby="t d">',
         '<title id="t">Coding names by chassis</title>',
         f'<desc id="d">Every CAFD is named in OpenLauncher: share of CAFD ids with BMW\'s own names, with E-Sys '
         f'Plus names only (shown with (?)), the rest dynamically calculated. {escape(desc)}</desc>',
         f'<rect x="0.5" y="0.5" width="{W - 1}" height="{H - 1}" rx="10" fill="{c["surface"]}" stroke="{c["border"]}"/>',
         f'<text x="{PAD}" y="34" font-size="17" font-weight="600" fill="{c["ink"]}">Coding names by chassis</text>',
         f'<text x="{PAD}" y="56" font-size="13" fill="{c["ink2"]}">Every CAFD is named: BMW\'s own names, E-Sys Plus '
         f'names marked (?), the rest calculated by OpenLauncher</text>']
    # legend
    lx, ly = PAD, 72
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
    for kind, y, label, sub, bt, tot in items:
        h = SUM_BAR if kind == "sum" else BAR_H
        cy = y + h / 2 + 4.5
        nb, nt = bt
        pb, pt = round(100 * nb / tot), round(100 * nt / tot)
        wb, wt = BAR_W * nb / tot, BAR_W * (nb + nt) / tot
        if kind == "sum":
            o.append(f'<text x="{PAD}" y="{cy}" font-size="14.5" font-weight="700" fill="{c["ink"]}">{label}</text>')
            o.append(f'<text x="{PAD + 92}" y="{cy}" font-size="12.5" fill="{c["ink2"]}">{sub}</text>')
            fill, esp, dyn, size, weight = c["sum"], c["sumesp"], c["sumdyn"], 13.5, "700"
        else:
            o.append(f'<text x="{PAD}" y="{cy}" font-size="13" font-weight="600" fill="{c["ink"]}">{label}</text>')
            o.append(f'<text x="{PAD + 46}" y="{cy}" font-size="13" fill="{c["ink2"]}">{escape(sub)}</text>')
            fill, esp, dyn, size, weight = c["bar"], c["esp"], c["dyn"], 12, "400"
        # remainder first (full width, rounded end), then E-Sys Plus, then BMW's own on top (square end where more follows)
        o.append(f'<path d="{bar_path(BAR_X + 1, y, BAR_W - 1, h)}" fill="{dyn}"><title>{label} {escape(sub)}: '
                 f'{tot - nb - nt} of {tot} CAFD ids dynamically calculated</title></path>')
        if nt:
            o.append(f'<path d="{bar_path(BAR_X + 1, y, wt - 1, h, round_end=(nb + nt == tot))}" fill="{esp}"><title>'
                     f'{label} {escape(sub)}: {nt} of {tot} CAFD ids with E-Sys Plus names only, shown with (?)</title></path>')
        if nb:
            o.append(f'<path d="{bar_path(BAR_X + 1, y, wb - 1, h, round_end=(nb == tot))}" fill="{fill}"><title>'
                     f'{label} {escape(sub)}: {nb} of {tot} CAFD ids with BMW\'s own names</title></path>')
        o.append(f'<text x="{BAR_X + BAR_W + 10}" y="{cy}" font-size="{size}" font-weight="{weight}" fill="{c["ink"]}">'
                 f'{pb}%<tspan font-weight="400" fill="{c["muted"]}"> + {pt}% (?)</tspan></text>')
    fy = y1 + 38
    o.append(f'<text x="{PAD}" y="{fy}" font-size="11.5" fill="{c["ink2"]}">Bars count CAFD ids per main series, not '
             f'individual cars or all functions.</text>')
    o.append(f'<text x="{PAD}" y="{fy + 16}" font-size="11.5" fill="{c["ink2"]}">Family totals count each CAFD id once. '
             f'G60, G70 and U06 list only 7-8 CAFD ids in psdzdata; G045 and F070 (2-4 ids) are left out.</text>')
    o.append(f'<text x="{PAD}" y="{fy + 32}" font-size="11.5" fill="{c["muted"]}">Percentages: CAFD ids with BMW\'s own names + with E-Sys Plus names only (?). '
             f'Data: {DATA}.</text>')
    o.append('</svg>')
    return "\n".join(o) + "\n"


os.makedirs(OUT, exist_ok=True)
for t in THEMES:
    with open(os.path.join(OUT, f"coverage-{t}.svg"), "w", encoding="utf-8", newline="\n") as f:
        f.write(svg(t))
print("ok")
