#!/usr/bin/env python3
r"""Fill the gaps realign leaves in definitions\untrimmed\transferred: follow every field from version to version.

E-Sys Plus names function #i of a group from one list per CAFD id, whatever version is loaded (discussion #9).
untrimmed.realign finds the layout such a list was made for and names other layouts only where a field, its value
codes, its coding rules and its neighbours are unchanged against that one layout. Between two neighbouring versions
BMW changes little, so a field can be followed step by step much further than it can be compared with a distant
layout. This tool does that, field by field (a whole layout never has to match):

  1. Seeds: fields a list names for certain.
       realigned  what realign decided
       same       function #i of the list's own layout, also where the list knows none of the version's values: the
                  layout fits at least REF_FIT of the value codes, or it fits best and has exactly as many functions
                  as the list (LIST_MIN or more: the same functions with other presets)
       local      no layout fits: the value codes of the LOCAL_W functions on each side match at one offset only
  2. Chain: neighbouring versions are aligned function by function (size, mask, value codes and rules; pairs()).
     Fields connected this way are one setting. It gets a name when every seed in it agrees, at most MAX_HOPS
     changes away from a seed, and BMW's own names (bmw\) don't contradict it.
  3. Sister modules: a setting no list names takes the name another CAFD id has for the same field of the same
     group layout (SISTER_MIN functions or more, half of them with the same rules, and the two ids agree on
     SISTER_AGREE of the names they both have). The chain carries these on like any other seed.
  4. Only additions: a name that ships today, or that BMW's own names by field, sheets, cheat sheets or contributed
     definitions show, stays. Exception: UNBELEGT and the like on a field that has a choice of values by now.
     No layout gets the same name twice.

A V row named "?" is a value code the version has and no list names: launchers show a transferred name only when every
value code of the function is known to the package.

Scored against BMW's own names (2026-12-23, PSdZData up to 54.1), see `score`. All names stay UNVERIFIED (?).

    python ocm\untrimmed_chain.py run <shipped untrimmed folder> <db.sqlite>.. [--ids A,B]
        after `untrimmed.py realign`: rewrites transferred\ (then vet + compat). <shipped ..>: definitions\untrimmed as it
        ships today (e.g. from `git worktree`), so nothing in it gets lost. The DBs must hold every version.
    python ocm\untrimmed_chain.py score <db.sqlite>..   the chain's names against BMW's own (without using those)
"""
import difflib
import os
import sqlite3
import sys
from collections import Counter, defaultdict
from concurrent.futures import ProcessPoolExecutor

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import untrimmed as U  # noqa: E402

UNKNOWN_VALUE = U.UNKNOWN_VALUE
MAX_HOPS = 7
LIST_MIN = 5
LOCAL_W, LOCAL_SHIFT, LOCAL_MARGIN, LOCAL_SUPPORT = 8, 40, 8, 6
MOVED_MAX = 20            # moved fields inside a rewritten stretch longer than this are not followed (82% right)
SISTER_MIN, SISTER_AGREE, SISTER_SAMPLES = 10, 0.95, 20
# not "local": my_names.tsv is one person's and wins on their machine anyway, so it must not decide what gets published
SHOWN_SOURCES = ("sheet", "cheatsheet", "contributed", "legacy", "community")
SURE, LOCAL, SISTER = 0, 1, 2


def reserved(n):
    return bool(U.NOT_A_NAME.match(n))


def renamed(a, b):
    """Two spellings of one setting (BMW renames settings between versions)?"""
    return difflib.SequenceMatcher(None, a.upper(), b.upper()).ratio() >= 0.7


# ------------------------------------------------------------------ versions of one CAFD id
class Versions:
    """vers [(version, {addr: content})] in version order; content index -> (layout hash, [(field, codes, print)]);
    shown {(addr, hash, field): {name}}: names from sheets, cheat sheets and contributed definitions in the DBs."""

    def __init__(self, cid, dbs):
        self.cid, self.vers, self.groups, self.shown = cid, [], [], defaultdict(set)
        index, have, masks = {}, set(), {}
        for db in dbs:
            con = sqlite3.connect(f"file:{db}?mode=ro", uri=True)
            for cpk, ver in con.execute("SELECT pk, version FROM cafd WHERE cafd_id=? ORDER BY pk", (cid,)).fetchall():
                first = ver not in have
                have.add(ver)
                vals = defaultdict(list)
                if first:
                    for f, hx, raw in con.execute(
                            "SELECT v.func_pk, upper(v.hex), coalesce(r.raw, '') FROM func f JOIN val v ON v.func_pk=f.pk "
                            "LEFT JOIN rule r ON r.id=v.rule_id WHERE f.cafd_pk=? AND v.hex IS NOT NULL", (cpk,)):
                        vals[f].append((hx, raw))
                dgs, addr, extra = {}, {}, defaultdict(list)
                for f, d, a, st, en, mk, name, src in con.execute(
                        "SELECT pk, dg_pk, address, start, end, mask, name, name_source FROM func WHERE cafd_pk=? "
                        "ORDER BY dg_pk, idx", (cpk,)):
                    k = (st, en, masks.setdefault(mk, U.norm_mask(mk)))
                    dgs.setdefault(d, []).append((k, frozenset(h for h, _ in vals[f]), U.rule_print(vals[f])))
                    addr[d] = a.upper()
                    if src in SHOWN_SOURCES and name:
                        extra[d].append((k, U.unmark(name)))
                x = {}
                for d, fs in dgs.items():
                    h = U.layout_hash([f[0] for f in fs])
                    for k, n in extra[d]:
                        self.shown[addr[d], h, k].add(n)
                    if first:
                        key = tuple(fs)
                        if key not in index:
                            index[key] = len(self.groups)
                            self.groups.append((h, fs))
                        x[addr[d]] = index[key]
                if first:
                    self.vers.append((ver, x))
            con.close()
        self.vers.sort(key=lambda v: U.vkey(v[0]))
        self.at, self.by_hash, self.first = defaultdict(set), defaultdict(set), {}
        for ver, x in self.vers:
            for a, g in x.items():
                self.at[a].add(g)
                self.by_hash[a, self.groups[g][0]].add(g)
                self.first.setdefault((a, g), ver)

    def layouts(self):
        """Like untrimmed.cache_layouts: {addr: {hash: [(field, value codes of the first version)]}} in version order."""
        out = defaultdict(dict)
        for _ver, x in self.vers:
            for a, g in x.items():
                h, fs = self.groups[g]
                out[a].setdefault(h, fs)
        return out

    def links(self):
        """{addr: sorted [(content, content)]}: distinct contents of neighbouring versions"""
        last, out = {}, defaultdict(set)
        for _ver, x in self.vers:
            for a, g in x.items():
                if a in last and last[a] != g:
                    out[a].add((min(last[a], g), max(last[a], g)))
                last[a] = g
        return {a: sorted(v) for a, v in out.items()}


# ------------------------------------------------------------------ aligning two neighbouring versions
def _lcs(a, b):
    n, m = len(a), len(b)
    best = [[0] * (m + 1) for _ in range(n + 1)]
    for i in range(n - 1, -1, -1):
        row, below, ai = best[i], best[i + 1], a[i]
        for j in range(m - 1, -1, -1):
            row[j] = below[j + 1] + 1 if ai == b[j] else max(below[j], row[j + 1])
    out, i, j = set(), 0, 0
    while i < n and j < m:
        if a[i] == b[j]:
            out.add((i, j))
            i, j = i + 1, j + 1
        elif best[i + 1][j] >= best[i][j + 1]:
            i += 1
        else:
            j += 1
    return out


def pairs(F1, F2):
    """Functions of two neighbouring versions' groups that are the same setting: sorted [(i, j)].
    The common start and end, and between them what the leftmost and the rightmost longest common subsequence agree on
    (size, mask, value codes and rules alike). Left out: the part of the common start a repeating inserted block could
    also claim, and moved fields in a rewritten stretch longer than MOVED_MAX. Then gaps of equal length whose fields
    sit at the same places: only rules or presets changed (single flags and small changes with other codes left out:
    BMW reuses reserved bits that way)."""
    s1, s2 = ([(f[0][1] - f[0][0], f[0][2], f[2]) for f in F] for F in (F1, F2))
    n1, n2 = len(s1), len(s2)
    short = min(n1, n2)
    p = 0
    while p < short and s1[p] == s2[p]:
        p += 1
    tail = 0
    while tail < short and s1[-1 - tail] == s2[-1 - tail]:
        tail += 1
    q = min(tail, short - p)
    sure = p - max(0, p + tail - short) if n1 != n2 else p
    out = {(i, i) for i in range(sure)} | {(n1 - 1 - i, n2 - 1 - i) for i in range(q)}
    unsure = {(i, i) for i in range(sure, p)}
    A, B = s1[p:n1 - q], s2[p:n2 - q]
    if A and B:
        right = {(len(A) - 1 - i, len(B) - 1 - j) for i, j in _lcs(A[::-1], B[::-1])}
        for i, j in _lcs(A, B) & right:
            i, j = i + p, j + p
            (out if F1[i][0] == F2[j][0] or max(len(A), len(B)) <= MOVED_MAX else unsure).add((i, j))
    gaps, prev = [], (-1, -1)
    for i, j in sorted(out | {x for x in unsure if F1[x[0]][0] == F2[x[1]][0]}) + [(n1, n2)]:
        a, b, run = prev[0] + 1, prev[1] + 1, i - prev[0] - 1
        if run == j - b > 0 and all(F1[a + d][0] == F2[b + d][0] for d in range(run)):
            for d in range(run):
                x, y = F1[a + d][1], F2[b + d][1]
                flag = max(len(x), len(y)) <= U.FLAG_CODES
                if (x == y and (not flag or run > 1)) or (x != y and not flag and run > 4):
                    gaps.append((a + d, b + d))
        prev = (i, j)
    return sorted(out | set(gaps))


# ------------------------------------------------------------------ seeds
def fits(layouts, x):
    """[((fit, exactly as long as the list), hash)], best first: how well each layout matches the list's value codes"""
    size, out = max(x["N"]) + 1, []
    for h, fs in layouts.items():
        if len(fs) < size:
            continue
        seen = [i for i in range(len(fs)) if x["P"].get(i)]
        if seen:
            fit = sum(set(x["P"][i]) <= fs[i][1] and not (x["A"].get(i, set()) & fs[i][1]) for i in seen) / len(seen)
            out.append(((fit, len(fs) == size), h))
        elif len(layouts) == 1 and len(fs) == size:
            out.append(((1.0, True), h))
    return sorted(out, reverse=True)


def _agrees(x, j, codes):
    """1: the list names values of #j and they are this field's codes; -1: they aren't; 0: it names none"""
    named = x["P"].get(j)
    return 0 if not named else 1 if set(named) <= codes and not (x["A"].get(j, set()) & codes) else -1


def local(fs, x):
    """{function: list index} where only one offset between layout and list matches the value codes around it"""
    n, size, out = len(fs), max(x["N"]) + 1, {}
    table = {c: [_agrees(x, t - c, fs[t][1]) if 0 <= t - c < size else -1 for t in range(n)]
             for c in range(-LOCAL_SHIFT, LOCAL_SHIFT + 1)}
    for t in range(n):
        sc = []
        for c, row in table.items():
            if t - c in x["N"]:
                seg = row[max(0, t - LOCAL_W):t + LOCAL_W + 1]
                bad, good = seg.count(-1), seg.count(1)
                sc.append((good - 3 * bad, -abs(c), c, good, bad))
        sc.sort(reverse=True)
        if sc and sc[0][4] == 0 and sc[0][3] >= LOCAL_SUPPORT and (
                sc[0][0] - (sc[1][0] if len(sc) > 1 else -99) >= LOCAL_MARGIN):
            j = t - sc[0][2]
            if _agrees(x, j, fs[t][1]) >= 0:
                out[t] = j
    return out


def usable(n):
    return not U.placeholder(n) and n.upper() not in U.SYSTEM_NAMES


def seeds(v, realigned, byindex):
    """{addr: {(content, function): {NAME: (kind, name)}}}"""
    out = defaultdict(lambda: defaultdict(dict))

    def add(a, node, name, kind):
        if usable(name):
            have = out[a][node]
            if name.upper() not in have or have[name.upper()][0] > kind:
                have[name.upper()] = (kind, name)
    for (a, h), gs in sorted(v.by_hash.items()):
        e = realigned.get((a, h))
        for g in sorted(gs) if e else ():
            fs = v.groups[g][1]
            for t, (k, cs, _p) in enumerate(fs):
                if k in e["F"] and (len(fs) == 1 or all(k + (c,) in e["V"] for c in cs)):
                    add(a, (g, t), e["F"][k], SURE)
    layouts = v.layouts()
    for (a, _ref), x in sorted(byindex.items()):
        if not x["N"] or a not in layouts:
            continue
        fl = fits(layouts[a], x)
        ok = bool(fl) and (fl[0][0][0] >= U.REF_FIT or (fl[0][0][1] and max(x["N"]) + 1 >= LIST_MIN))
        best = [h for s, h in fl if s == fl[0][0]] if ok else []
        where = [{f[0]: j for j, f in enumerate(layouts[a][h])} for h in best]     # layouts that fit equally well
        for h in layouts[a]:
            for g in sorted(v.by_hash[a, h]):
                fs = v.groups[g][1]
                if h in best:
                    for t, f in enumerate(fs):
                        if t in x["N"] and all(w.get(f[0], t) == t for w in where):
                            add(a, (g, t), x["N"][t], SURE)
                elif not (fl and fl[0][0][0] >= U.REF_FIT):
                    for t, j in local(fs, x).items():
                        add(a, (g, t), x["N"][j], LOCAL)
    return out


# ------------------------------------------------------------------ the chain
def chain(v, seed, bmw):
    """-> names {(addr, content, function): (name, hops)}, conflicts {(addr, content, function)}"""
    names, conflicts, links = {}, set(), v.links()
    for a in sorted(seed):
        sd = {n: s for n, s in seed[a].items() if s}
        near = defaultdict(list)
        for g1, g2 in links.get(a, ()):
            for i, j in pairs(v.groups[g1][1], v.groups[g2][1]):
                near[g1, i].append((g2, j))
                near[g2, j].append((g1, i))
        done = set()
        for start in sorted(sd):
            if start in done:
                continue
            comp, todo = [start], [start]
            done.add(start)
            while todo:
                for m in near[todo.pop()]:
                    if m not in done:
                        done.add(m)
                        comp.append(m)
                        todo.append(m)
            src = [n for n in comp if n in sd]
            votes, kind = defaultdict(Counter), min(k for n in src for k, _ in sd[n].values())
            own = {name.upper() for n in src for k, name in sd[n].values() if k == kind}
            other = {name.upper() for n in src for k, name in sd[n].values() if k == LOCAL} if kind == SURE else set()
            for n in src:
                for k, name in sd[n].values():
                    if k == kind:
                        votes[name.upper()][name] += 1
            win = next(iter(own)) if len(own) == 1 and other <= own else None
            if win and bmw and not reserved(win):
                real = set()
                for g, t in comp:
                    e = bmw.get((a, v.groups[g][0]))
                    if e:
                        k = v.groups[g][1][t][0]
                        real |= {x for x in list(e["W"].get(k, ())) + ([e["F"][k]] if k in e["F"] else [])
                                 if not reserved(x)}
                if real and not any(x.upper() == win or renamed(x, win) for x in real):
                    win = None
            if not win:
                conflicts |= {(a, *n) for n in comp}
                continue
            name = min(votes[win].items(), key=lambda x: (-x[1], x[0]))[0]
            src = [n for n in src if win in sd[n]]
            hops, front = {n: 0 for n in src}, src
            while front:
                ahead = []
                for n in front:
                    for m in near[n]:
                        if m not in hops:
                            hops[m] = hops[n] + 1
                            ahead.append(m)
                front = ahead
            for n, d in hops.items():
                if d <= MAX_HOPS:
                    names[(a, *n)] = (name, d)
    return names, conflicts


def value_names(byindex):
    """{(addr, FUNCTION NAME): {code: {VALUE NAME: value name}}}: E-Sys Plus names values by value, so they go with the
    function wherever it sits"""
    out = defaultdict(lambda: defaultdict(dict))
    for (a, _ref), x in sorted(byindex.items()):
        for j, vs in x["P"].items():
            if j in x["N"]:
                for c, n in vs.items():
                    if not U.placeholder(n):
                        out[a, x["N"][j].upper()][c].setdefault(n.upper(), n)
    return out


# ------------------------------------------------------------------ writing
def fill(v, realigned, shipped, bmw, byindex, sister=None):
    """realign's groups + the chain's names -> (groups for transferred\\, counters). sister: {(addr, hash, field):
    (name, {code: value name}, group name)} from other CAFD ids."""
    st, out = Counter(), defaultdict(U.entry)
    for key, e in sorted(realigned.items()):
        o = out[key]
        o["G"], o["S"], o["F"], o["V"], o["R"] = e["G"], e["S"], dict(e["F"]), dict(e["V"]), dict(e["R"])
    sd = seeds(v, realigned, byindex)
    vnames = value_names(byindex)
    for (a, h, k), (name, _vals, _g) in sorted((sister or {}).items()):
        for g in sorted(v.by_hash.get((a, h), ())):
            t = next(i for i, f in enumerate(v.groups[g][1]) if f[0] == k)
            if usable(name) and not reserved(name) and not sd[a][g, t]:
                sd[a][g, t][name.upper()] = (SISTER, name)
    names, conflicts = chain(v, sd, bmw)
    by_field = U.field_index(bmw)
    unused_only = lambda x, n, codes: reserved(x) and len(codes) > 1 and not reserved(n)  # noqa: E731

    def drop(e, k, keep_values=()):
        del e["F"][k]
        for vk in [x for x in e["V"] if x[:3] == k and x not in keep_values]:
            del e["V"][vk]

    def protected(a, h, k, codes, n):
        """is another source's name shown for this field that must stay?"""
        m = U.field_match(by_field, a, *k, codes) if by_field else None
        return any(not unused_only(x, n, codes) for x in v.shown.get((a, h, k), set()) | ({m[0]} if m else set()))
    for key, e in sorted(out.items()):                   # realign's own additions follow the same rules
        old = shipped.get(key)
        for k in sorted(e["F"]):
            if old and k in old["F"]:
                continue
            codes = {x[3] for x in e["V"] if x[:3] == k}
            index = {f[0]: t for t, f in enumerate(v.groups[min(v.by_hash[key])][1])} if v.by_hash.get(key) else {}
            if protected(*key, k, codes, e["F"][k]):
                st["realigned, not used: a name is shown already"] += 1
            elif k in index and any((key[0], g, index[k]) in conflicts for g in v.by_hash[key]):
                st["realigned, not used: the lists disagree along the chain"] += 1
            else:
                continue
            drop(e, k, old["V"] if old else ())
    for key, old in sorted(shipped.items()):             # nothing that ships gets lost or reworded
        e = out[key]
        for k, n in sorted(old["F"].items()):
            if e["F"].get(k, "").upper() != n.upper():
                if k in e["F"]:
                    drop(e, k)
                for k2 in [x for x, m in e["F"].items() if m.upper() == n.upper() and x not in old["F"] and not reserved(m)]:
                    drop(e, k2)
                    st["realigned, not used: a shipped name's double"] += 1
                st["shipped names kept"] += 1
            e["F"][k] = n
            for vk, vn in old["V"].items():
                if vk[:3] == k:
                    e["V"][vk] = vn
        if old["G"] and (e["G"] or "").upper() != old["G"].upper():
            own = {b["G"].upper() for (a, _h), b in bmw.items() if a == key[0] and b["G"]}
            if e["G"] and e["G"].upper() in own and old["G"].upper() not in own:
                st["group names corrected by BMW's own"] += 1
            else:
                e["G"] = old["G"]
        e["S"] = e["S"] or old["S"]
        for k, ps in old["R"].items():
            e["R"].setdefault(k, set()).update(ps)
    for (a, h), gs in sorted(v.by_hash.items()):
        gs, own, add = sorted(gs), bmw.get((a, h)), {}
        e = out[a, h] if (a, h) in out else U.entry()
        for t, (k, _cs, _p) in enumerate(v.groups[gs[0]][1]):
            if own and k in own["F"]:
                continue
            got = {g: names[a, g, t][0] for g in gs if (a, g, t) in names}
            cur = e["F"].get(k)
            if not got:
                continue
            if len({n.upper() for n in got.values()}) > 1 or (cur and cur.upper() != next(iter(got.values())).upper()):
                st["not used: versions of one layout disagree"] += 1
                continue
            n = cur or got[min(got)]
            codes = set().union(*(v.groups[g][1][t][1] for g in got))
            have = {x[3] for x in e["V"] if x[:3] == k}
            if cur and codes <= have:
                continue
            if not cur and reserved(n) and any(len(v.groups[g][1][t][1]) > 1 for g in got):
                st["not used: 'unused' on a field with a choice of values"] += 1
                continue
            keep = [v.groups[g][1][t][1] for g in gs if protected(a, h, k, v.groups[g][1][t][1], n)]
            if any(c <= codes | have and not (cur and c <= have) for c in keep):
                st["not used: a name is shown already"] += 1
                continue
            add[k] = (n, codes - have, cur is None)
        twice = Counter(n.upper() for n in e["F"].values()) + Counter(n.upper() for n, _c, new in add.values() if new)
        if own:
            twice += Counter(n.upper() for n in own["F"].values())
        for k, (n, codes, new) in sorted(add.items()):
            if new and twice[n.upper()] > 1 and not reserved(n):
                st["not used: the layout would have the name twice"] += 1
                continue
            if new:
                e["F"][k] = n
                st["function names added"] += 1
            sis = (sister or {}).get((a, h, k))
            for c in sorted(codes):
                x = vnames.get((a, n.upper()), {}).get(c, {})
                w = (own or {"V": {}})["V"].get(k + (c,)) or (next(iter(x.values())) if len(x) == 1 else None)
                if not w and sis and sis[0].upper() == n.upper():
                    w = sis[1].get(c)
                e["V"][k + (c,)] = w or UNKNOWN_VALUE
                st["value names added" if w else "values without a name"] += 1
            if not e["G"] and sis and sis[2] and not (own and own["G"]):
                e["G"] = sis[2]
            out[a, h] = e
    for key, e in out.items():                           # BMW's own wording of a value wins, except where one ships already
        own, old = bmw.get(key), shipped.get(key)
        for vk in own["V"] if own else ():
            if vk in e["V"] and not (old and vk in old["V"]):
                e["V"][vk] = own["V"][vk]
    return {k: e for k, e in out.items() if e["G"] or e["F"]}, st


# ------------------------------------------------------------------ sister modules
def summary(v):
    """{(addr, hash): [(field, {rule print})]} of the groups big enough to compare with other CAFD ids"""
    out = {}
    for (a, h), gs in v.by_hash.items():
        fs = v.groups[min(gs)][1]
        if len(fs) >= SISTER_MIN:
            out[a, h] = [(f[0], frozenset(v.groups[g][1][t][2] for g in gs)) for t, f in enumerate(fs)]
    return out


def sisters(sums, packs, bmws):
    """{cid: {(addr, hash, field): (name, {code: value name}, group name)}} for fields only other CAFD ids name"""
    where = defaultdict(list)
    for cid in sorted(sums):
        for key in sums[cid]:
            where[key].append(cid)

    def named(cid, key):
        t, b = packs.get(cid, {}).get(key), bmws.get(cid, {}).get(key)
        return {**(t["F"] if t else {}), **(b["F"] if b else {})}
    agree, share = defaultdict(Counter), defaultdict(list)
    for key, cids in sorted(where.items()):
        for i, c in enumerate(cids):
            for d in cids[i + 1:]:
                A, B = sums[c][key], sums[d][key]
                if sum(bool(x[1] & y[1]) for x, y in zip(A, B)) * 2 < len(A):
                    continue
                share[key].append((c, d))
                p, q = named(c, key), named(d, key)
                for k in p.keys() & q.keys():
                    same = p[k].upper() == q[k].upper() or (reserved(p[k]) and reserved(q[k])) or renamed(p[k], q[k])
                    agree[c, d][same] += 1
    good = {x for x, c in agree.items() if sum(c.values()) >= SISTER_SAMPLES and c[True] >= SISTER_AGREE * sum(c.values())}
    out = defaultdict(dict)
    for key, prs in sorted(share.items()):
        for c in where[key]:
            others = sorted({y if x == c else x for x, y in prs if (x, y) in good and c in (x, y)})
            mine, found = named(c, key), defaultdict(list)
            for d in others:
                for k, n in named(d, key).items():
                    if k not in mine and not reserved(n):
                        found[k].append((d, n))
            for k, ns in found.items():
                if len({n.upper() for _d, n in ns}) == 1:
                    d, n = ns[0]
                    vals, group = {}, None
                    for src in (packs.get(d, {}).get(key), bmws.get(d, {}).get(key)):
                        if src:
                            vals.update({x[3]: m for x, m in src["V"].items() if x[:3] == k and m != UNKNOWN_VALUE})
                            group = src["G"] or group
                    out[c][(*key, k)] = (n, vals, group)
    return out


# ------------------------------------------------------------------ command line
def _job(args):
    cid, dbs, shipped_dir, sister = args
    v = Versions(cid, dbs)
    realigned, fallback = U.load(cid, U.TRANSFERRED_DIR)
    shipped, bmw = U.load(cid, os.path.join(shipped_dir, "transferred"))[0], U.load(cid)[0]
    out, st = fill(v, realigned, shipped, bmw, U.load_index(cid), sister)
    return cid, out, fallback, st, summary(v) if sister is None else None


def _ids(dbs):
    ids = set()
    for db in dbs:
        con = sqlite3.connect(f"file:{db}?mode=ro", uri=True)
        ids |= {r[0] for r in con.execute("SELECT DISTINCT cafd_id FROM cafd")}
        con.close()
    return sorted(ids)


def run(shipped_dir, dbs, ids=None):
    ids = ids or _ids(dbs)
    with ProcessPoolExecutor() as ex:
        first = {r[0]: r for r in ex.map(_job, [(c, dbs, shipped_dir, None) for c in ids])}
        sis = sisters({c: r[4] for c, r in first.items()}, {c: r[1] for c, r in first.items()}, {c: U.load(c)[0] for c in ids})
        again = {r[0]: r for r in ex.map(_job, [(c, dbs, shipped_dir, sis[c]) for c in sorted(sis)])}
    total = Counter()
    for cid in ids:
        _c, out, fallback, st, _s = again.get(cid) or first[cid]
        total += st
        if cid in again:
            total["function names added thanks to a sister module"] += st["function names added"] - first[cid][3]["function names added"]
        if out or fallback:
            U.save(cid, out, fallback, U.TRANSFERRED_DIR)
    print(f"{len(ids)} CAFD ids: " + ", ".join(f"{n} {k}" for k, n in sorted(total.items(), key=lambda x: -x[1])))


def _score(args):
    cid, dbs = args
    v, bmw = Versions(cid, dbs), U.load(cid)[0]
    names, _c = chain(v, seeds(v, {}, U.load_index(cid)), None)
    out = {}
    for (a, g, t), (n, hops) in names.items():
        h, fs = v.groups[g]
        e = bmw.get((a, h))
        own = U.pick(e["W"].get(fs[t][0]), e["F"].get(fs[t][0]), v.first[a, g])[0] if e else None
        if own:
            r1, r2 = reserved(n), reserved(own)
            out[a, fs[t][0], n.upper(), own.upper(), "from the list" if not hops else "carried"] = (
                "right" if n.upper() == own.upper() or (r1 and r2) else "right, renamed" if not r1 and not r2 and renamed(n, own)
                else "BMW: unused" if r2 else "list: unused" if r1 else "wrong")
    return Counter((k[4], o) for k, o in out.items())


def score(dbs):
    with ProcessPoolExecutor() as ex:
        total = sum(ex.map(_score, [(c, dbs) for c in _ids(dbs) if os.path.exists(os.path.join(U.PACK_DIR, f"{c}.tsv.gz"))]),
                    Counter())
    for how in ("from the list", "carried"):
        c = {o: n for (x, o), n in total.items() if x == how}
        n = sum(c.values()) or 1
        print(f"{how}: {n} fields BMW names itself, {100 * c.get('right', 0) / n:.2f}% the same name, "
              f"{100 * (c.get('right', 0) + c.get('right, renamed', 0)) / n:.2f}% with respellings; {c}")


if __name__ == "__main__":
    args = sys.argv[1:]
    only = args[args.index("--ids") + 1].upper().split(",") if "--ids" in args else None
    paths = [x for x in args[1:] if x.lower().endswith(".sqlite")]
    if args[:1] == ["run"] and len(args) > 2 and paths:
        run(args[1], paths, only)
    elif args[:1] == ["score"] and paths:
        score(paths)
    else:
        sys.exit(__doc__)
