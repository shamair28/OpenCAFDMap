//! Fill the gaps `untrimmed realign` leaves in `definitions/untrimmed/transferred`: follow every field from version to
//! version.
//!
//! Direct port of `ocm/untrimmed_chain.py` (v3-testing); for the same inputs both write byte-identical packs.
//!
//! E-Sys Plus names function #i of a group from one list per CAFD id, whatever version is loaded (discussion #9).
//! `realign` finds the layout such a list was made for and names other layouts only where a field, its value codes, its
//! coding rules and its neighbours are unchanged against that one layout. Between two neighbouring versions BMW changes
//! little, so a field can be followed step by step much further than it can be compared with a distant layout. This does
//! that, field by field (a whole layout never has to match):
//!
//! 1. **Seeds**: fields a list names for certain.
//!    - *realigned*: what `realign` decided.
//!    - *same*: function #i of the list's own layout, also where the list knows none of the version's values: the layout
//!      fits at least `REF_FIT` of the value codes, or it fits best and has exactly as many functions as the list
//!      (`LIST_MIN` or more: the same functions with other presets).
//!    - *local*: no layout fits, and the value codes of the `LOCAL_W` functions on each side match at one offset only.
//! 2. **Chain**: neighbouring versions are aligned function by function (size, mask, value codes and rules; [`pairs`]).
//!    Fields connected this way are one setting. It gets a name when every seed in it agrees, at most `MAX_HOPS` changes
//!    away from a seed, and BMW's own names (`bmw/`) don't contradict it.
//! 3. **Sister modules**: a setting no list names takes the name another CAFD id has for the same field of the same group
//!    layout (`SISTER_MIN` functions or more, half of them with the same rules, and the two ids agree on `SISTER_AGREE` of
//!    the names they both have). The chain carries these on like any other seed.
//! 4. **Only additions**: a name that ships today, or that BMW's own names by field, sheets, cheat sheets or contributed
//!    definitions show, stays. Exception: UNBELEGT and the like on a field that has a choice of values by now. No layout
//!    gets the same name twice.
//!
//! A `V` row named `?` ([`UNKNOWN_VALUE`]) is a value code the version has and no list names: launchers show a transferred
//! name only when every value code of the function is known to the package. All names stay unverified (?).

use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Mutex;

use anyhow::{Context, Result};
use rusqlite::{Connection, OpenFlags};

use crate::untrimmed::{
    byindex_dir, field_index, field_match, is_not_a_name, is_placeholder, layout_hash, load_index, load_pack, norm_mask,
    pack_dir, pick, rule_print, save_pack, transferred_dir, unmark, vkey, ByIndexData, ByIndexEntry, FieldKey, GroupKey,
    PackData, PackGroup, FLAG_CODES, REF_FIT, SYSTEM_NAMES, UNKNOWN_VALUE,
};

const MAX_HOPS: usize = 7;
const LIST_MIN: usize = 5;
const LOCAL_W: usize = 8;
const LOCAL_SHIFT: i64 = 40;
const LOCAL_MARGIN: i64 = 8;
const LOCAL_SUPPORT: i64 = 6;
/// Moved fields inside a rewritten stretch longer than this are not followed (82% right).
const MOVED_MAX: usize = 20;
const SISTER_MIN: usize = 10;
const SISTER_AGREE: f64 = 0.95;
const SISTER_SAMPLES: usize = 20;
/// Not `local`: `my_names.tsv` is one person's and wins on their machine anyway, so it must not decide what gets published.
const SHOWN_SOURCES: [&str; 5] = ["sheet", "cheatsheet", "contributed", "legacy", "community"];

/// How sure a seed is; the lowest kind present in a chain decides its name.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
enum Kind {
    Sure,
    Local,
    Sister,
}

/// One function of one version's group: field, value codes, rule print.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct Func {
    pub key: FieldKey,
    pub codes: BTreeSet<String>,
    pub print: String,
}

/// One distinct content of a group: layout hash and functions in E-Sys order.
#[derive(Debug, Clone)]
pub struct Content {
    pub hash: String,
    pub funcs: Vec<Func>,
}

/// `(content, function index)` within one address.
type Node = (usize, usize);
/// `(address, content, function index)`.
type Place = (String, usize, usize);
/// `(address, layout hash, field)`.
type FieldPlace = (String, String, FieldKey);
/// `{addr: {node: {NAME: (kind, name)}}}`.
type Seeds = BTreeMap<String, BTreeMap<Node, BTreeMap<String, (Kind, String)>>>;
/// `(name, {code: value name}, group name)` from another CAFD id.
type SisterName = (String, BTreeMap<String, String>, Option<String>);
type SisterNames = BTreeMap<FieldPlace, SisterName>;
type Counts = BTreeMap<&'static str, i64>;
/// `{(addr, hash): [(field, {rule print})]}`.
type Summary = BTreeMap<GroupKey, Vec<(FieldKey, BTreeSet<String>)>>;

fn upper(s: &str) -> String {
    s.to_uppercase()
}

fn some(s: &Option<String>) -> Option<&str> {
    s.as_deref().filter(|x| !x.is_empty())
}

fn of_field(k: &FieldKey, vk: &(i64, i64, String, String)) -> bool {
    vk.0 == k.0 && vk.1 == k.1 && vk.2 == k.2
}

fn value_key(k: &FieldKey, code: &str) -> (i64, i64, String, String) {
    (k.0, k.1, k.2.clone(), code.to_string())
}

/// The value codes a group has rows for at this field.
fn codes_of(e: &PackGroup, k: &FieldKey) -> BTreeSet<String> {
    e.values.keys().filter(|vk| of_field(k, vk)).map(|vk| vk.3.clone()).collect()
}

/// `difflib.SequenceMatcher(None, a, b).ratio()`, including its rule for very common characters in long strings.
fn ratio(a: &str, b: &str) -> f64 {
    let (a, b): (Vec<char>, Vec<char>) = (a.chars().collect(), b.chars().collect());
    if a.is_empty() && b.is_empty() {
        return 1.0;
    }
    let mut b2j: HashMap<char, Vec<usize>> = HashMap::new();
    for (j, c) in b.iter().enumerate() {
        b2j.entry(*c).or_default().push(j);
    }
    if b.len() >= 200 {
        let popular = b.len() / 100 + 1;
        b2j.retain(|_, l| l.len() <= popular);
    }
    let mut matched = 0;
    let mut todo = vec![(0, a.len(), 0, b.len())];
    while let Some((alo, ahi, blo, bhi)) = todo.pop() {
        let (mut bi, mut bj, mut size) = (alo, blo, 0);
        let mut j2len: HashMap<usize, usize> = HashMap::new();
        for (i, c) in a.iter().enumerate().take(ahi).skip(alo) {
            let mut next = HashMap::new();
            for &j in b2j.get(c).map(Vec::as_slice).unwrap_or(&[]) {
                if j < blo {
                    continue;
                }
                if j >= bhi {
                    break;
                }
                let k = if j == 0 { 1 } else { j2len.get(&(j - 1)).copied().unwrap_or(0) + 1 };
                next.insert(j, k);
                if k > size {
                    (bi, bj, size) = (i + 1 - k, j + 1 - k, k);
                }
            }
            j2len = next;
        }
        while bi > alo && bj > blo && a[bi - 1] == b[bj - 1] {
            (bi, bj, size) = (bi - 1, bj - 1, size + 1);
        }
        while bi + size < ahi && bj + size < bhi && a[bi + size] == b[bj + size] {
            size += 1;
        }
        if size > 0 {
            matched += size;
            if alo < bi && blo < bj {
                todo.push((alo, bi, blo, bj));
            }
            if bi + size < ahi && bj + size < bhi {
                todo.push((bi + size, ahi, bj + size, bhi));
            }
        }
    }
    2.0 * matched as f64 / (a.len() + b.len()) as f64
}

/// Two spellings of one setting (BMW renames settings between versions)?
fn renamed(a: &str, b: &str) -> bool {
    ratio(&upper(a), &upper(b)) >= 0.7
}

// ------------------------------------------------------------------ versions of one CAFD id

/// Every version of one CAFD id, and the names other sources show for its fields.
#[derive(Debug, Default)]
pub struct Versions {
    /// `(version, {addr: content})` in version order.
    pub vers: Vec<(String, BTreeMap<String, usize>)>,
    pub groups: Vec<Content>,
    /// Names from sheets, cheat sheets and contributed definitions in the DBs.
    pub shown: HashMap<FieldPlace, BTreeSet<String>>,
    by_hash: BTreeMap<GroupKey, BTreeSet<usize>>,
    first: HashMap<(String, usize), String>,
}

impl Versions {
    pub fn load(cid: &str, dbs: &[PathBuf]) -> Result<Self> {
        let mut v = Self::default();
        let mut index: HashMap<Vec<Func>, usize> = HashMap::new();
        let mut have: HashSet<String> = HashSet::new();
        for db in dbs {
            let con = open_db(db)?;
            let cafds: Vec<(i64, String)> = con
                .prepare("SELECT pk, version FROM cafd WHERE cafd_id=? ORDER BY pk")?
                .query_map([cid], |r| Ok((r.get(0)?, r.get(1)?)))?
                .collect::<rusqlite::Result<_>>()?;
            let mut vals_q = con.prepare(
                "SELECT v.func_pk, upper(v.hex), coalesce(r.raw, '') FROM func f JOIN val v ON v.func_pk=f.pk \
                 LEFT JOIN rule r ON r.id=v.rule_id WHERE f.cafd_pk=? AND v.hex IS NOT NULL",
            )?;
            let mut func_q = con.prepare(
                "SELECT pk, dg_pk, address, start, end, mask, name, name_source FROM func WHERE cafd_pk=? \
                 ORDER BY dg_pk, idx",
            )?;
            for (cpk, ver) in cafds {
                let first = have.insert(ver.clone());
                let mut vals: HashMap<i64, Vec<(String, String)>> = HashMap::new();
                if first {
                    let mut rows = vals_q.query([cpk])?;
                    while let Some(r) = rows.next()? {
                        vals.entry(r.get(0)?).or_default().push((r.get(1)?, r.get(2)?));
                    }
                }
                let mut dgs: Vec<(i64, String, Vec<Func>, Vec<(FieldKey, String)>)> = Vec::new();
                let mut rows = func_q.query([cpk])?;
                while let Some(r) = rows.next()? {
                    let (pk, dg): (i64, i64) = (r.get(0)?, r.get(1)?);
                    if dgs.last().is_none_or(|d| d.0 != dg) {
                        dgs.push((dg, String::new(), Vec::new(), Vec::new()));
                    }
                    let d = dgs.last_mut().expect("pushed above");
                    d.1 = upper(&r.get::<_, String>(2)?);
                    let mask: Option<String> = r.get(5)?;
                    let key: FieldKey = (r.get(3)?, r.get(4)?, norm_mask(mask.as_deref().unwrap_or("")));
                    let (name, source): (Option<String>, Option<String>) = (r.get(6)?, r.get(7)?);
                    if let (Some(n), Some(s)) = (some(&name), some(&source)) {
                        if SHOWN_SOURCES.contains(&s) {
                            d.3.push((key.clone(), unmark(n).to_string()));
                        }
                    }
                    let vs = vals.get(&pk).map(Vec::as_slice).unwrap_or(&[]);
                    d.2.push(Func { key, codes: vs.iter().map(|x| x.0.clone()).collect(), print: rule_print(vs) });
                }
                let mut x = BTreeMap::new();
                for (_dg, addr, funcs, extra) in dgs {
                    let hash = hash_of(&funcs);
                    for (k, n) in extra {
                        v.shown.entry((addr.clone(), hash.clone(), k)).or_default().insert(n);
                    }
                    if first {
                        let g = *index.entry(funcs).or_insert_with_key(|funcs| {
                            v.groups.push(Content { hash, funcs: funcs.clone() });
                            v.groups.len() - 1
                        });
                        x.insert(addr, g);
                    }
                }
                if first {
                    v.vers.push((ver, x));
                }
            }
        }
        v.finish();
        Ok(v)
    }

    /// Sort the versions and index their groups.
    fn finish(&mut self) {
        self.vers.sort_by_key(|x| vkey(&x.0));
        self.by_hash.clear();
        self.first.clear();
        for (ver, x) in &self.vers {
            for (a, &g) in x {
                self.by_hash.entry((a.clone(), self.groups[g].hash.clone())).or_default().insert(g);
                self.first.entry((a.clone(), g)).or_insert_with(|| ver.clone());
            }
        }
    }

    /// `{addr: {hash: content of the first version with it}}`
    fn layouts(&self) -> BTreeMap<&str, BTreeMap<&str, usize>> {
        let mut out: BTreeMap<&str, BTreeMap<&str, usize>> = BTreeMap::new();
        for (_ver, x) in &self.vers {
            for (a, &g) in x {
                out.entry(a).or_default().entry(&self.groups[g].hash).or_insert(g);
            }
        }
        out
    }

    /// `{addr: {(content, content)}}`: distinct contents of neighbouring versions.
    fn links(&self) -> HashMap<&str, BTreeSet<(usize, usize)>> {
        let (mut last, mut out) = (HashMap::<&str, usize>::new(), HashMap::<&str, BTreeSet<(usize, usize)>>::new());
        for (_ver, x) in &self.vers {
            for (a, &g) in x {
                if let Some(l) = last.insert(a, g).filter(|&l| l != g) {
                    out.entry(a).or_default().insert((l.min(g), l.max(g)));
                }
            }
        }
        out
    }
}

fn open_db(db: &Path) -> Result<Connection> {
    Connection::open_with_flags(db, OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_NO_MUTEX)
        .with_context(|| format!("failed to open DB {}", db.display()))
}

fn hash_of(funcs: &[Func]) -> String {
    let keys: Vec<(i64, i64, &str)> = funcs.iter().map(|f| (f.key.0, f.key.1, f.key.2.as_str())).collect();
    layout_hash(&keys)
}

// ------------------------------------------------------------------ aligning two neighbouring versions

/// Size, mask and rule print of each function as a number; the print covers the value codes too.
fn signatures<'a>(fs: &'a [Func], ids: &mut HashMap<(i64, &'a str, &'a str), u32>) -> Vec<u32> {
    fs.iter()
        .map(|f| {
            let next = ids.len() as u32;
            *ids.entry((f.key.1 - f.key.0, f.key.2.as_str(), f.print.as_str())).or_insert(next)
        })
        .collect()
}

fn lcs(a: &[u32], b: &[u32]) -> HashSet<(usize, usize)> {
    let (n, m) = (a.len(), b.len());
    let w = m + 1;
    let mut best = vec![0u32; (n + 1) * w];
    for i in (0..n).rev() {
        for j in (0..m).rev() {
            best[i * w + j] = if a[i] == b[j] {
                best[(i + 1) * w + j + 1] + 1
            } else {
                best[(i + 1) * w + j].max(best[i * w + j + 1])
            };
        }
    }
    let (mut out, mut i, mut j) = (HashSet::new(), 0, 0);
    while i < n && j < m {
        if a[i] == b[j] {
            out.insert((i, j));
            (i, j) = (i + 1, j + 1);
        } else if best[(i + 1) * w + j] >= best[i * w + j + 1] {
            i += 1;
        } else {
            j += 1;
        }
    }
    out
}

/// Functions of two neighbouring versions' groups that are the same setting.
///
/// The common start and end, and between them what the leftmost and the rightmost longest common subsequence agree on
/// (size, mask, value codes and rules alike). Left out: the part of the common start a repeating inserted block could also
/// claim, and moved fields in a rewritten stretch longer than [`MOVED_MAX`]. Then gaps of equal length whose fields sit at
/// the same places: only rules or presets changed (single flags and small changes with other codes left out: BMW reuses
/// reserved bits that way).
pub fn pairs(f1: &[Func], f2: &[Func]) -> BTreeSet<(usize, usize)> {
    let mut ids = HashMap::new();
    let (s1, s2) = (signatures(f1, &mut ids), signatures(f2, &mut ids));
    let (n1, n2) = (s1.len(), s2.len());
    let short = n1.min(n2);
    let p = s1.iter().zip(&s2).take_while(|(x, y)| x == y).count();
    let tail = s1.iter().rev().zip(s2.iter().rev()).take_while(|(x, y)| x == y).count();
    let q = tail.min(short - p);
    let sure = if n1 != n2 { p - (p + tail).saturating_sub(short) } else { p };
    let mut out: BTreeSet<(usize, usize)> = (0..sure).map(|i| (i, i)).collect();
    out.extend((0..q).map(|i| (n1 - 1 - i, n2 - 1 - i)));
    let mut unsure: BTreeSet<(usize, usize)> = (sure..p).map(|i| (i, i)).collect();
    let (a, b) = (&s1[p..n1 - q], &s2[p..n2 - q]);
    if !a.is_empty() && !b.is_empty() {
        let rev = |x: &[u32]| x.iter().rev().copied().collect::<Vec<u32>>();
        let right = lcs(&rev(a), &rev(b));
        for (i, j) in lcs(a, b) {
            if right.contains(&(a.len() - 1 - i, b.len() - 1 - j)) {
                let (i, j) = (i + p, j + p);
                if f1[i].key == f2[j].key || a.len().max(b.len()) <= MOVED_MAX {
                    out.insert((i, j));
                } else {
                    unsure.insert((i, j));
                }
            }
        }
    }
    let mut steps = out.clone();
    steps.extend(unsure.into_iter().filter(|&(i, j)| f1[i].key == f2[j].key));
    let mut steps: Vec<(usize, usize)> = steps.into_iter().collect();
    steps.push((n1, n2));
    let (mut a, mut b) = (0usize, 0usize); // the first functions after the previous pair
    for (i, j) in steps {
        let run = i as i64 - a as i64;
        if run > 0 && run == j as i64 - b as i64 {
            let run = run as usize;
            if (0..run).all(|d| f1[a + d].key == f2[b + d].key) {
                for d in 0..run {
                    let (x, y) = (&f1[a + d].codes, &f2[b + d].codes);
                    let flag = x.len().max(y.len()) <= FLAG_CODES;
                    if (x == y && (!flag || run > 1)) || (x != y && !flag && run > 4) {
                        out.insert((a + d, b + d));
                    }
                }
            }
        }
        (a, b) = (i + 1, j + 1);
    }
    out
}

// ------------------------------------------------------------------ seeds

/// `[((fit, exactly as long as the list), hash)]`, best first: how well each layout matches the list's value codes.
fn fits<'a>(v: &Versions, layouts: &BTreeMap<&'a str, usize>, x: &ByIndexEntry) -> Vec<(f64, bool, &'a str)> {
    let size = x.func_names.keys().next_back().map_or(0, |i| i + 1);
    let mut out = Vec::new();
    for (&h, &g) in layouts {
        let fs = &v.groups[g].funcs;
        if fs.len() < size {
            continue;
        }
        let seen: Vec<usize> =
            (0..fs.len()).filter(|i| x.param_names.get(i).is_some_and(|p| !p.is_empty())).collect();
        if !seen.is_empty() {
            let good = seen.iter().filter(|&&i| agrees(x, i, &fs[i].codes) == 1).count();
            out.push((good as f64 / seen.len() as f64, fs.len() == size, h));
        } else if layouts.len() == 1 && fs.len() == size {
            out.push((1.0, true, h));
        }
    }
    out.sort_by(|a, b| b.0.total_cmp(&a.0).then(b.1.cmp(&a.1)).then(b.2.cmp(a.2)));
    out
}

/// 1: the list names values of #j and they are this field's codes; -1: they aren't; 0: it names none.
fn agrees(x: &ByIndexEntry, j: usize, codes: &BTreeSet<String>) -> i64 {
    match x.param_names.get(&j).filter(|p| !p.is_empty()) {
        None => 0,
        Some(p) => {
            let missing = x.absent.get(&j).is_some_and(|a| a.iter().any(|c| codes.contains(c)));
            if !missing && p.keys().all(|c| codes.contains(c)) {
                1
            } else {
                -1
            }
        }
    }
}

/// `[(function, list index)]` where only one offset between layout and list matches the value codes around it.
fn local(fs: &[Func], x: &ByIndexEntry) -> Vec<(usize, usize)> {
    let n = fs.len();
    let size = x.func_names.keys().next_back().map_or(0, |i| i + 1) as i64;
    let table: Vec<(i64, Vec<i64>)> = (-LOCAL_SHIFT..=LOCAL_SHIFT)
        .map(|c| {
            let row = (0..n as i64).map(|t| match t - c {
                j if (0..size).contains(&j) => agrees(x, j as usize, &fs[t as usize].codes),
                _ => -1,
            });
            (c, row.collect())
        })
        .collect();
    let mut out = Vec::new();
    for t in 0..n {
        let mut sc: Vec<(i64, i64, i64, i64, i64)> = Vec::new();
        for (c, row) in &table {
            let j = t as i64 - c;
            if j >= 0 && x.func_names.contains_key(&(j as usize)) {
                let seg = &row[t.saturating_sub(LOCAL_W)..(t + LOCAL_W + 1).min(n)];
                let bad = seg.iter().filter(|&&e| e == -1).count() as i64;
                let good = seg.iter().filter(|&&e| e == 1).count() as i64;
                sc.push((good - 3 * bad, -c.abs(), *c, good, bad));
            }
        }
        sc.sort_unstable_by(|a, b| b.cmp(a));
        let Some(&(score, _, c, good, bad)) = sc.first() else {
            continue;
        };
        let second = sc.get(1).map_or(-99, |s| s.0);
        if bad == 0 && good >= LOCAL_SUPPORT && score - second >= LOCAL_MARGIN {
            let j = (t as i64 - c) as usize;
            if agrees(x, j, &fs[t].codes) >= 0 {
                out.push((t, j));
            }
        }
    }
    out
}

fn usable(n: &str) -> bool {
    !is_placeholder(n) && !SYSTEM_NAMES.contains(&upper(n).as_str())
}

fn add_seed(out: &mut Seeds, a: &str, node: Node, name: &str, kind: Kind) {
    if usable(name) {
        let have = out.entry(a.to_string()).or_default().entry(node).or_default();
        let nu = upper(name);
        if have.get(&nu).is_none_or(|x| x.0 > kind) {
            have.insert(nu, (kind, name.to_string()));
        }
    }
}

fn seeds(v: &Versions, realigned: &PackData, byindex: &ByIndexData) -> Seeds {
    let mut out = Seeds::new();
    for (key, gs) in &v.by_hash {
        let Some(e) = realigned.groups.get(key) else {
            continue;
        };
        for &g in gs {
            let fs = &v.groups[g].funcs;
            for (t, f) in fs.iter().enumerate() {
                if let Some(n) = e.functions.get(&f.key) {
                    if fs.len() == 1 || f.codes.iter().all(|c| e.values.contains_key(&value_key(&f.key, c))) {
                        add_seed(&mut out, &key.0, (g, t), n, Kind::Sure);
                    }
                }
            }
        }
    }
    let layouts = v.layouts();
    for ((a, _ref), x) in byindex {
        let (Some(last), Some(lay)) = (x.func_names.keys().next_back(), layouts.get(a.as_str())) else {
            continue;
        };
        let fl = fits(v, lay, x);
        let fitting = fl.first().is_some_and(|f| f.0 >= REF_FIT);
        let ok = fitting || fl.first().is_some_and(|f| f.1 && last + 1 >= LIST_MIN);
        let best: Vec<&str> =
            if ok { fl.iter().filter(|f| (f.0, f.1) == (fl[0].0, fl[0].1)).map(|f| f.2).collect() } else { Vec::new() };
        // layouts that fit equally well must all put a name on the same field
        let places: Vec<HashMap<&FieldKey, usize>> = best
            .iter()
            .map(|h| v.groups[lay[h]].funcs.iter().enumerate().map(|(j, f)| (&f.key, j)).collect())
            .collect();
        for &h in lay.keys() {
            for &g in &v.by_hash[&(a.clone(), h.to_string())] {
                let fs = &v.groups[g].funcs;
                if best.contains(&h) {
                    for (t, f) in fs.iter().enumerate() {
                        if let Some(n) = x.func_names.get(&t) {
                            if places.iter().all(|w| w.get(&f.key).copied().unwrap_or(t) == t) {
                                add_seed(&mut out, a, (g, t), n, Kind::Sure);
                            }
                        }
                    }
                } else if !fitting {
                    for (t, j) in local(fs, x) {
                        add_seed(&mut out, a, (g, t), &x.func_names[&j], Kind::Local);
                    }
                }
            }
        }
    }
    out
}

// ------------------------------------------------------------------ the chain

/// `-> (names {place: (name, hops)}, conflicts)`
fn chain(v: &Versions, seed: &Seeds, bmw: Option<&PackData>) -> (HashMap<Place, (String, usize)>, HashSet<Place>) {
    let (mut names, mut conflicts) = (HashMap::new(), HashSet::new());
    let links = v.links();
    for (a, sd) in seed {
        let sd: BTreeMap<Node, &BTreeMap<String, (Kind, String)>> =
            sd.iter().filter(|(_, s)| !s.is_empty()).map(|(n, s)| (*n, s)).collect();
        let mut near: HashMap<Node, Vec<Node>> = HashMap::new();
        for &(g1, g2) in links.get(a.as_str()).into_iter().flatten() {
            for (i, j) in pairs(&v.groups[g1].funcs, &v.groups[g2].funcs) {
                near.entry((g1, i)).or_default().push((g2, j));
                near.entry((g2, j)).or_default().push((g1, i));
            }
        }
        let around = |n: &Node| near.get(n).map(Vec::as_slice).unwrap_or(&[]);
        let mut done: HashSet<Node> = HashSet::new();
        for &start in sd.keys() {
            if !done.insert(start) {
                continue;
            }
            let (mut comp, mut todo) = (vec![start], vec![start]);
            while let Some(n) = todo.pop() {
                for &m in around(&n) {
                    if done.insert(m) {
                        comp.push(m);
                        todo.push(m);
                    }
                }
            }
            let src: Vec<Node> = comp.iter().filter(|n| sd.contains_key(n)).copied().collect();
            let kind = src.iter().flat_map(|n| sd[n].values()).map(|s| s.0).min().expect("a seed started this");
            let mut votes: BTreeMap<&str, BTreeMap<&str, usize>> = BTreeMap::new();
            let mut other: BTreeSet<&str> = BTreeSet::new();
            for (nu, (k, name)) in src.iter().flat_map(|n| sd[n].iter()) {
                if *k == kind {
                    *votes.entry(nu).or_default().entry(name).or_insert(0) += 1;
                } else if kind == Kind::Sure && *k == Kind::Local {
                    other.insert(nu);
                }
            }
            let mut win = votes.keys().next().copied().filter(|w| votes.len() == 1 && other.iter().all(|o| o == w));
            if let (Some(w), Some(bmw)) = (win, bmw) {
                if !is_not_a_name(w) {
                    let mut real: BTreeSet<&str> = BTreeSet::new();
                    for &(g, t) in &comp {
                        if let Some(e) = bmw.groups.get(&(a.clone(), v.groups[g].hash.clone())) {
                            let k = &v.groups[g].funcs[t].key;
                            real.extend(e.versioned_functions.get(k).into_iter().flat_map(|w| w.keys()).map(String::as_str));
                            real.extend(e.functions.get(k).map(String::as_str));
                        }
                    }
                    real.retain(|x| !is_not_a_name(x));
                    if !real.is_empty() && !real.iter().any(|x| upper(x) == w || renamed(x, w)) {
                        win = None;
                    }
                }
            }
            let Some(win) = win else {
                conflicts.extend(comp.iter().map(|&(g, t)| (a.clone(), g, t)));
                continue;
            };
            let name = votes[win].iter().min_by_key(|(n, c)| (std::cmp::Reverse(**c), **n)).expect("win has votes").0;
            let mut front: Vec<Node> = src.into_iter().filter(|n| sd[n].contains_key(win)).collect();
            let mut seen: HashSet<Node> = front.iter().copied().collect();
            for hops in 0..=MAX_HOPS {
                let mut ahead = Vec::new();
                for n in &front {
                    names.insert((a.clone(), n.0, n.1), (name.to_string(), hops));
                    ahead.extend(around(n).iter().filter(|m| seen.insert(**m)));
                }
                front = ahead;
            }
        }
    }
    (names, conflicts)
}

/// `{(addr, FUNCTION NAME): {code: {VALUE NAME: value name}}}`: E-Sys Plus names values by value, so they go with the
/// function wherever it sits.
fn value_names(byindex: &ByIndexData) -> HashMap<(String, String), BTreeMap<String, BTreeMap<String, String>>> {
    let mut out: HashMap<(String, String), BTreeMap<String, BTreeMap<String, String>>> = HashMap::new();
    for ((a, _ref), x) in byindex {
        for (j, vs) in &x.param_names {
            if let Some(f) = x.func_names.get(j) {
                for (c, n) in vs.iter().filter(|(_, n)| !is_placeholder(n)) {
                    out.entry((a.clone(), upper(f)))
                        .or_default()
                        .entry(c.clone())
                        .or_default()
                        .entry(upper(n))
                        .or_insert_with(|| n.clone());
                }
            }
        }
    }
    out
}

// ------------------------------------------------------------------ writing

fn drop_field(e: &mut PackGroup, k: &FieldKey, keep: Option<&PackGroup>) {
    e.functions.remove(k);
    e.values.retain(|vk, _| !of_field(k, vk) || keep.is_some_and(|o| o.values.contains_key(vk)));
}

/// `realign`'s groups + the chain's names -> (groups for `transferred/`, counters).
fn fill(
    v: &Versions,
    realigned: &PackData,
    shipped: &PackData,
    bmw: &PackData,
    byindex: &ByIndexData,
    sister: &SisterNames,
) -> (BTreeMap<GroupKey, PackGroup>, Counts) {
    let mut st = Counts::new();
    let mut count = |what: &'static str| *st.entry(what).or_insert(0) += 1;
    let mut out: BTreeMap<GroupKey, PackGroup> = realigned
        .groups
        .iter()
        .map(|(key, e)| {
            let e = PackGroup {
                group_name: e.group_name.clone(),
                reference: e.reference.clone(),
                functions: e.functions.clone(),
                values: e.values.clone(),
                rules: e.rules.clone(),
                ..Default::default()
            };
            (key.clone(), e)
        })
        .collect();
    let mut sd = seeds(v, realigned, byindex);
    let vnames = value_names(byindex);
    for ((a, h, k), (name, _vals, _group)) in sister {
        for &g in v.by_hash.get(&(a.clone(), h.clone())).into_iter().flatten() {
            let t = v.groups[g].funcs.iter().position(|f| f.key == *k).expect("same layout, same fields");
            if usable(name) && !is_not_a_name(name) {
                let have = sd.entry(a.clone()).or_default().entry((g, t)).or_default();
                if have.is_empty() {
                    have.insert(upper(name), (Kind::Sister, name.clone()));
                }
            }
        }
    }
    let (names, conflicts) = chain(v, &sd, Some(bmw));
    let by_field = field_index(bmw);
    // is another source's name shown for this field that must stay? "unused" gives way to a choice of values
    let protected = |a: &str, h: &str, k: &FieldKey, codes: &BTreeSet<String>, n: &str| -> bool {
        let stays = |x: &str| !(is_not_a_name(x) && codes.len() > 1 && !is_not_a_name(n));
        let own = field_match(&by_field, a, k.0, k.1, &k.2, &codes.iter().cloned().collect());
        own.is_some_and(|m| stays(&m.0))
            || v.shown
                .get(&(a.to_string(), h.to_string(), k.clone()))
                .is_some_and(|s| s.iter().any(|x| stays(x)))
    };
    for (key, e) in out.iter_mut() {
        // realign's own additions follow the same rules
        let old = shipped.groups.get(key);
        let gs = v.by_hash.get(key);
        let index: HashMap<&FieldKey, usize> = gs
            .and_then(|gs| gs.first())
            .map(|&g| v.groups[g].funcs.iter().enumerate().map(|(t, f)| (&f.key, t)).collect())
            .unwrap_or_default();
        for k in e.functions.keys().cloned().collect::<Vec<_>>() {
            if old.is_some_and(|o| o.functions.contains_key(&k)) {
                continue;
            }
            if protected(&key.0, &key.1, &k, &codes_of(e, &k), &e.functions[&k]) {
                count("realigned, not used: a name is shown already");
            } else if index.get(&k).is_some_and(|&t| {
                gs.into_iter().flatten().any(|&g| conflicts.contains(&(key.0.clone(), g, t)))
            }) {
                count("realigned, not used: the lists disagree along the chain");
            } else {
                continue;
            }
            drop_field(e, &k, old);
        }
    }
    for (key, old) in &shipped.groups {
        // nothing that ships gets lost or reworded
        let e = out.entry(key.clone()).or_default();
        for (k, n) in &old.functions {
            let nu = upper(n);
            if e.functions.get(k).map(|x| upper(x)).unwrap_or_default() != nu {
                if e.functions.contains_key(k) {
                    drop_field(e, k, None);
                }
                let doubles: Vec<FieldKey> = e
                    .functions
                    .iter()
                    .filter(|(x, m)| upper(m) == nu && !old.functions.contains_key(*x) && !is_not_a_name(m))
                    .map(|(x, _)| x.clone())
                    .collect();
                for k2 in doubles {
                    drop_field(e, &k2, None);
                    count("realigned, not used: a shipped name's double");
                }
                count("shipped names kept");
            }
            e.functions.insert(k.clone(), n.clone());
            for (vk, vn) in old.values.iter().filter(|(vk, _)| of_field(k, vk)) {
                e.values.insert(vk.clone(), vn.clone());
            }
        }
        if let Some(og) = some(&old.group_name) {
            let now = some(&e.group_name).map(upper).unwrap_or_default();
            if now != upper(og) {
                let own: BTreeSet<String> = bmw
                    .groups
                    .iter()
                    .filter(|((a, _), _)| *a == key.0)
                    .filter_map(|(_, b)| some(&b.group_name).map(upper))
                    .collect();
                if !now.is_empty() && own.contains(&now) && !own.contains(&upper(og)) {
                    count("group names corrected by BMW's own");
                } else {
                    e.group_name = Some(og.to_string());
                }
            }
        }
        if some(&e.reference).is_none() {
            e.reference = old.reference.clone();
        }
        for (k, ps) in &old.rules {
            e.rules.entry(k.clone()).or_default().extend(ps.iter().cloned());
        }
    }
    for (key, gs) in &v.by_hash {
        let (a, h) = key;
        let own = bmw.groups.get(key);
        let mut e = out.get(key).cloned().unwrap_or_default();
        let mut add: BTreeMap<FieldKey, (String, BTreeSet<String>, bool)> = BTreeMap::new();
        let first = *gs.first().expect("a layout has a content");
        for (t, f) in v.groups[first].funcs.iter().enumerate() {
            let k = &f.key;
            if own.is_some_and(|o| o.functions.contains_key(k)) {
                continue;
            }
            let got: Vec<(usize, &str)> =
                gs.iter().filter_map(|&g| names.get(&(a.clone(), g, t)).map(|n| (g, n.0.as_str()))).collect();
            let Some(&(_, name)) = got.first() else {
                continue;
            };
            let cur = e.functions.get(k);
            let nu = upper(name);
            if got.iter().any(|x| upper(x.1) != nu) || cur.is_some_and(|c| upper(c) != nu) {
                count("not used: versions of one layout disagree");
                continue;
            }
            let n = cur.map_or(name, String::as_str).to_string();
            let codes: BTreeSet<String> =
                got.iter().flat_map(|x| v.groups[x.0].funcs[t].codes.iter().cloned()).collect();
            let have = codes_of(&e, k);
            if cur.is_some() && codes.is_subset(&have) {
                continue;
            }
            if cur.is_none() && is_not_a_name(&n) && got.iter().any(|x| v.groups[x.0].funcs[t].codes.len() > 1) {
                count("not used: 'unused' on a field with a choice of values");
                continue;
            }
            let clash = gs.iter().map(|&g| &v.groups[g].funcs[t].codes).any(|c| {
                protected(a, h, k, c, &n)
                    && c.iter().all(|x| codes.contains(x) || have.contains(x))
                    && !(cur.is_some() && c.is_subset(&have))
            });
            if clash {
                count("not used: a name is shown already");
                continue;
            }
            add.insert(k.clone(), (n, codes.difference(&have).cloned().collect(), cur.is_none()));
        }
        let mut twice: HashMap<String, usize> = HashMap::new();
        for n in e
            .functions
            .values()
            .chain(add.values().filter(|x| x.2).map(|x| &x.0))
            .chain(own.into_iter().flat_map(|o| o.functions.values()))
        {
            *twice.entry(upper(n)).or_insert(0) += 1;
        }
        let mut changed = false;
        for (k, (n, codes, new)) in add {
            let nu = upper(&n);
            if new && twice[&nu] > 1 && !is_not_a_name(&n) {
                count("not used: the layout would have the name twice");
                continue;
            }
            if new {
                e.functions.insert(k.clone(), n.clone());
                count("function names added");
            }
            let sis = sister.get(&(a.clone(), h.clone(), k.clone()));
            let from_lists = vnames.get(&(a.clone(), nu.clone()));
            for c in codes {
                let vk = value_key(&k, &c);
                let w = own
                    .and_then(|o| o.values.get(&vk))
                    .filter(|w| !w.is_empty())
                    .or_else(|| from_lists.and_then(|x| x.get(&c)).filter(|x| x.len() == 1).and_then(|x| x.values().next()))
                    .or_else(|| sis.filter(|s| upper(&s.0) == nu).and_then(|s| s.1.get(&c)))
                    .cloned();
                count(if w.is_some() { "value names added" } else { "values without a name" });
                e.values.insert(vk, w.unwrap_or_else(|| UNKNOWN_VALUE.to_string()));
            }
            if some(&e.group_name).is_none() && own.and_then(|o| some(&o.group_name)).is_none() {
                if let Some(g) = sis.and_then(|s| some(&s.2)) {
                    e.group_name = Some(g.to_string());
                }
            }
            changed = true;
        }
        if changed {
            out.insert(key.clone(), e);
        }
    }
    for (key, e) in out.iter_mut() {
        // BMW's own wording of a value wins, except where one ships already
        if let Some(own) = bmw.groups.get(key) {
            let old = shipped.groups.get(key);
            for (vk, w) in e.values.iter_mut() {
                if let Some(o) = own.values.get(vk).filter(|_| !old.is_some_and(|o| o.values.contains_key(vk))) {
                    *w = o.clone();
                }
            }
        }
    }
    out.retain(|_, e| some(&e.group_name).is_some() || !e.functions.is_empty());
    (out, st)
}

// ------------------------------------------------------------------ sister modules

/// The groups big enough to compare with other CAFD ids.
fn summary(v: &Versions) -> Summary {
    let mut out = Summary::new();
    for (key, gs) in &v.by_hash {
        let fs = &v.groups[*gs.first().expect("a layout has a content")].funcs;
        if fs.len() >= SISTER_MIN {
            let prints = |t: usize| gs.iter().map(|&g| v.groups[g].funcs[t].print.clone()).collect();
            out.insert(key.clone(), fs.iter().enumerate().map(|(t, f)| (f.key.clone(), prints(t))).collect());
        }
    }
    out
}

/// One CAFD id's part in [`sisters`]: its groups, its transferred names so far and BMW's own.
struct Module {
    sum: Summary,
    pack: BTreeMap<GroupKey, PackGroup>,
    bmw: PackData,
}

impl Module {
    fn named(&self, key: &GroupKey) -> BTreeMap<&FieldKey, &String> {
        let mut out: BTreeMap<&FieldKey, &String> = BTreeMap::new();
        for e in [self.pack.get(key), self.bmw.groups.get(key)].into_iter().flatten() {
            out.extend(&e.functions);
        }
        out
    }
}

/// `{cid: names}` for fields only other CAFD ids name.
fn sisters(modules: &BTreeMap<String, Module>) -> BTreeMap<String, SisterNames> {
    let mut place: BTreeMap<&GroupKey, Vec<&str>> = BTreeMap::new();
    for (cid, m) in modules {
        for key in m.sum.keys() {
            place.entry(key).or_default().push(cid);
        }
    }
    let mut agree: HashMap<(&str, &str), (usize, usize)> = HashMap::new(); // (same, all)
    let mut share: BTreeMap<&GroupKey, Vec<(&str, &str)>> = BTreeMap::new();
    for (&key, cids) in &place {
        for (i, &c) in cids.iter().enumerate() {
            for &d in &cids[i + 1..] {
                let (x, y) = (&modules[c].sum[key], &modules[d].sum[key]);
                let alike = x.iter().zip(y).filter(|(x, y)| !x.1.is_disjoint(&y.1)).count();
                if alike * 2 < x.len() {
                    continue;
                }
                share.entry(key).or_default().push((c, d));
                let (p, q) = (modules[c].named(key), modules[d].named(key));
                for (k, m) in &p {
                    if let Some(n) = q.get(k) {
                        let same =
                            upper(m) == upper(n) || (is_not_a_name(m) && is_not_a_name(n)) || renamed(m, n);
                        let a = agree.entry((c, d)).or_default();
                        *a = (a.0 + same as usize, a.1 + 1);
                    }
                }
            }
        }
    }
    let good = |x: &(&str, &str)| {
        agree.get(x).is_some_and(|&(same, all)| all >= SISTER_SAMPLES && same as f64 >= SISTER_AGREE * all as f64)
    };
    let mut out: BTreeMap<String, SisterNames> = BTreeMap::new();
    for (key, prs) in &share {
        for &c in &place[key] {
            let others: BTreeSet<&str> = prs
                .iter()
                .filter(|p| (p.0 == c || p.1 == c) && good(p))
                .map(|p| if p.0 == c { p.1 } else { p.0 })
                .collect();
            let mine = modules[c].named(key);
            let mut found: BTreeMap<&FieldKey, Vec<(&str, &String)>> = BTreeMap::new();
            for &d in &others {
                for (k, n) in modules[d].named(key) {
                    if !mine.contains_key(k) && !is_not_a_name(n) {
                        found.entry(k).or_default().push((d, n));
                    }
                }
            }
            for (k, ns) in found {
                if ns.iter().any(|x| upper(x.1) != upper(ns[0].1)) {
                    continue;
                }
                let (d, n) = ns[0];
                let (mut vals, mut group) = (BTreeMap::new(), None);
                for e in [modules[d].pack.get(*key), modules[d].bmw.groups.get(*key)].into_iter().flatten() {
                    let named = e.values.iter().filter(|(vk, m)| of_field(k, vk) && *m != UNKNOWN_VALUE);
                    vals.extend(named.map(|(vk, m)| (vk.3.clone(), m.clone())));
                    group = some(&e.group_name).map(str::to_string).or(group);
                }
                out.entry(c.to_string())
                    .or_default()
                    .insert((key.0.clone(), key.1.clone(), k.clone()), (n.clone(), vals, group));
            }
        }
    }
    out
}

// ------------------------------------------------------------------ running it

/// Run `job` for every item on all cores; results in the order of `items`.
fn parallel<T: Sync, R: Send>(items: &[T], job: impl Fn(&T) -> Result<R> + Sync) -> Result<Vec<R>> {
    let next = AtomicUsize::new(0);
    let done: Mutex<Vec<(usize, Result<R>)>> = Mutex::new(Vec::with_capacity(items.len()));
    let cores = std::thread::available_parallelism().map_or(4, |n| n.get()).min(items.len().max(1));
    std::thread::scope(|s| {
        for _ in 0..cores {
            s.spawn(|| loop {
                let i = next.fetch_add(1, Ordering::Relaxed);
                let Some(item) = items.get(i) else { break };
                let r = job(item);
                done.lock().expect("no job panics while holding it").push((i, r));
            });
        }
    });
    let mut done = done.into_inner().expect("all threads joined");
    done.sort_by_key(|x| x.0);
    done.into_iter().map(|x| x.1).collect()
}

fn cafd_ids(dbs: &[PathBuf]) -> Result<Vec<String>> {
    let mut ids = BTreeSet::new();
    for db in dbs {
        let con = open_db(db)?;
        let mut q = con.prepare("SELECT DISTINCT cafd_id FROM cafd")?;
        for id in q.query_map([], |r| r.get::<_, String>(0))? {
            ids.insert(id?);
        }
    }
    Ok(ids.into_iter().collect())
}

fn pack_file(folder: &Path, cid: &str) -> PathBuf {
    folder.join(format!("{}.tsv.gz", cid.to_uppercase()))
}

/// Everything [`fill`] needs from disk for one CAFD id.
struct Inputs {
    versions: Versions,
    realigned: PackData,
    shipped: PackData,
    bmw: PackData,
    byindex: ByIndexData,
}

fn inputs(root: &Path, shipped: &Path, dbs: &[PathBuf], cid: &str) -> Result<Inputs> {
    Ok(Inputs {
        versions: Versions::load(cid, dbs)?,
        realigned: load_pack(&pack_file(&transferred_dir(root), cid))?,
        shipped: load_pack(&pack_file(&shipped.join("transferred"), cid))?,
        bmw: load_pack(&pack_file(&pack_dir(root), cid))?,
        byindex: load_index(&pack_file(&byindex_dir(root), cid))?,
    })
}

/// After `realign`: rewrite `transferred/` with the names the chain adds (run `vet` afterwards).
///
/// `shipped` is `definitions/untrimmed` as it ships today (e.g. from `git worktree`), so nothing in it gets lost. The DBs
/// must hold every version of the CAFD ids.
pub fn run(
    root: &Path,
    shipped: &Path,
    dbs: &[PathBuf],
    ids: Option<&HashSet<String>>,
    mut out: impl FnMut(&str),
) -> Result<()> {
    anyhow::ensure!(
        shipped.join("transferred").is_dir(),
        "{} has no transferred folder: give the definitions/untrimmed folder that ships today",
        shipped.display()
    );
    let ids: Vec<String> = match ids {
        Some(set) => set.iter().map(|s| s.to_uppercase()).collect::<BTreeSet<_>>().into_iter().collect(),
        None => cafd_ids(dbs)?,
    };
    let none = SisterNames::new();
    let first = parallel(&ids, |cid| {
        let i = inputs(root, shipped, dbs, cid)?;
        let (groups, st) = fill(&i.versions, &i.realigned, &i.shipped, &i.bmw, &i.byindex, &none);
        Ok((Module { sum: summary(&i.versions), pack: groups, bmw: i.bmw }, i.realigned.fallback, st))
    })?;
    let (mut modules, mut rest) = (BTreeMap::new(), BTreeMap::new());
    for (cid, (m, fallback, st)) in ids.iter().zip(first) {
        modules.insert(cid.clone(), m);
        rest.insert(cid.clone(), (fallback, st));
    }
    let sis: Vec<(String, SisterNames)> = sisters(&modules).into_iter().collect();
    let again = parallel(&sis, |(cid, names)| {
        let i = inputs(root, shipped, dbs, cid)?;
        Ok(fill(&i.versions, &i.realigned, &i.shipped, &i.bmw, &i.byindex, names))
    })?;
    let mut total = Counts::new();
    const ADDED: &str = "function names added";
    for ((cid, _), (groups, st)) in sis.iter().zip(again) {
        let before = rest[cid].1.get(ADDED).copied().unwrap_or(0);
        *total.entry("function names added thanks to a sister module").or_insert(0) +=
            st.get(ADDED).copied().unwrap_or(0) - before;
        modules.get_mut(cid).expect("a sister is one of the ids").pack = groups;
        rest.get_mut(cid).expect("a sister is one of the ids").1 = st;
    }
    for (cid, (fallback, st)) in rest {
        for (k, n) in st {
            *total.entry(k).or_insert(0) += n;
        }
        let groups = modules.remove(&cid).expect("every id has a module").pack;
        if !groups.is_empty() || !fallback.is_empty() {
            save_pack(&pack_file(&transferred_dir(root), &cid), &PackData { groups, fallback })?;
        }
    }
    let mut total: Vec<_> = total.into_iter().collect();
    total.sort_by_key(|x| std::cmp::Reverse(x.1));
    let text: Vec<String> = total.iter().map(|(k, n)| format!("{n} {k}")).collect();
    out(&format!("{} CAFD ids: {}", ids.len(), text.join(", ")));
    Ok(())
}

/// The chain's names against BMW's own (without using those).
pub fn score(root: &Path, dbs: &[PathBuf], mut out: impl FnMut(&str)) -> Result<()> {
    let ids: Vec<String> =
        cafd_ids(dbs)?.into_iter().filter(|c| pack_file(&pack_dir(root), c).exists()).collect();
    let empty = BTreeMap::new();
    let parts = parallel(&ids, |cid| {
        let v = Versions::load(cid, dbs)?;
        let bmw = load_pack(&pack_file(&pack_dir(root), cid))?;
        let byindex = load_index(&pack_file(&byindex_dir(root), cid))?;
        let (names, _) = chain(&v, &seeds(&v, &PackData::default(), &byindex), None);
        let mut seen: BTreeMap<(String, FieldKey, String, String, bool), &'static str> = BTreeMap::new();
        for ((a, g, t), (n, hops)) in names {
            let c = &v.groups[g];
            let k = &c.funcs[t].key;
            let Some(e) = bmw.groups.get(&(a.clone(), c.hash.clone())) else {
                continue;
            };
            let own = pick(
                e.versioned_functions.get(k).unwrap_or(&empty),
                e.functions.get(k).map(String::as_str),
                &v.first[&(a.clone(), g)],
            )
            .0;
            if own.is_empty() {
                continue;
            }
            let (r1, r2) = (is_not_a_name(&n), is_not_a_name(&own));
            let verdict = if upper(&n) == upper(&own) || (r1 && r2) {
                "right"
            } else if !r1 && !r2 && renamed(&n, &own) {
                "right, renamed"
            } else if r2 {
                "BMW: unused"
            } else if r1 {
                "list: unused"
            } else {
                "wrong"
            };
            seen.insert((a, k.clone(), upper(&n), upper(&own), hops > 0), verdict);
        }
        let mut c: BTreeMap<(bool, &'static str), usize> = BTreeMap::new();
        for ((.., carried), verdict) in seen {
            *c.entry((carried, verdict)).or_insert(0) += 1;
        }
        Ok(c)
    })?;
    for (carried, how) in [(false, "from the list"), (true, "carried")] {
        let mut c: BTreeMap<&str, usize> = BTreeMap::new();
        for ((x, verdict), n) in parts.iter().flatten() {
            if *x == carried {
                *c.entry(verdict).or_insert(0) += n;
            }
        }
        let n = c.values().sum::<usize>().max(1) as f64;
        let right = c.get("right").copied().unwrap_or(0) as f64;
        let respelled = c.get("right, renamed").copied().unwrap_or(0) as f64;
        let rest: Vec<String> = c.iter().map(|(k, n)| format!("{k}: {n}")).collect();
        out(&format!(
            "{how}: {n} fields BMW names itself, {:.2}% the same name, {:.2}% with respellings; {}",
            100.0 * right / n,
            100.0 * (right + respelled) / n,
            rest.join(", ")
        ));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn field(byte: i64, codes: &[&str], rule: &str) -> Func {
        let mut cs: Vec<(String, String)> = codes.iter().map(|c| (c.to_string(), rule.to_string())).collect();
        cs.sort();
        Func {
            key: (byte, byte, "11111111b".to_string()),
            codes: cs.iter().map(|c| c.0.clone()).collect(),
            print: rule_print(&cs),
        }
    }

    const FLAG: &[&str] = &["00", "01"];

    fn old() -> Vec<Func> {
        vec![
            field(0, &["00", "01", "02"], "a"),
            field(1, FLAG, "b"),
            field(2, FLAG, "c"),
            field(3, FLAG, "d"),
            field(4, &["05", "06", "07"], "e"),
        ]
    }

    /// BMW inserts a function at byte 1: everything after it moves one byte up.
    fn new() -> Vec<Func> {
        let mut out = vec![old()[0].clone(), field(1, FLAG, "new")];
        out.extend(old().into_iter().skip(1).map(|mut f| {
            f.key = (f.key.0 + 1, f.key.1 + 1, f.key.2);
            f
        }));
        out
    }

    /// One group (address 3000) per version.
    fn versions(groups: Vec<Vec<Func>>) -> Versions {
        let mut v = Versions::default();
        for (i, funcs) in groups.into_iter().enumerate() {
            v.groups.push(Content { hash: hash_of(&funcs), funcs });
            v.vers.push((format!("{:03}_000_000", i + 1), BTreeMap::from([("3000".to_string(), i)])));
        }
        v.finish();
        v
    }

    const NAMES: [&str; 5] = ["A_MODE", "B_ENABLE", "C_ENABLE", "D_ENABLE", "E_LEVEL"];

    fn listing(names: &[&str]) -> ByIndexData {
        let mut e = ByIndexEntry { group_name: Some("Group".to_string()), ..Default::default() };
        let flag: &[(&str, &str)] = &[("00", "nicht_aktiv"), ("01", "aktiv")];
        let values: [&[(&str, &str)]; 5] = [
            &[("00", "aus"), ("01", "ein"), ("02", "auto")],
            flag,
            flag,
            flag,
            &[("05", "x"), ("06", "y"), ("07", "z")],
        ];
        for (i, (n, vs)) in names.iter().zip(values).enumerate() {
            e.func_names.insert(i, n.to_string());
            e.param_names.insert(i, vs.iter().map(|(c, m)| (c.to_string(), m.to_string())).collect());
        }
        BTreeMap::from([(("3000".to_string(), "001_000_000".to_string()), e)])
    }

    fn key(v: &Versions, g: usize) -> GroupKey {
        ("3000".to_string(), v.groups[g].hash.clone())
    }

    fn one(key: GroupKey, e: PackGroup) -> PackData {
        PackData { groups: BTreeMap::from([(key, e)]), ..Default::default() }
    }

    fn run_fill(
        v: &Versions,
        shipped: &PackData,
        bmw: &PackData,
        lists: &ByIndexData,
        sister: &SisterNames,
    ) -> (BTreeMap<GroupKey, PackGroup>, Counts) {
        fill(v, &PackData::default(), shipped, bmw, lists, sister)
    }

    fn plain(v: &Versions) -> (BTreeMap<GroupKey, PackGroup>, Counts) {
        run_fill(v, &PackData::default(), &PackData::default(), &listing(&NAMES), &SisterNames::new())
    }

    #[test]
    fn ratio_matches_difflib() {
        for (a, b, want) in [
            ("NRM_SLV_NB_PLAUSIBILISIERUNG_GEGENANSCHLAG_NB", "NRM_SLV_NB_PLAUSIBILISIERUNG_GEGENANSCHLAG_REFB", 0.9565217391304348),
            ("FZG_CHECK_EINHEIT", "CBS_EINHEIT_FZGCHK_DEPEND", 0.42857142857142855),
            ("C_SLD_AUSPRAEGUNG", "C_SLD_BEDIENUNG", 0.625),
            ("SPORTSCHALTER", "SPORTSCHALTER_ALT", 0.8666666666666667),
            ("THRESHOLD_1", "TEMP_HYST_THRESHOLD_1", 0.6875),
            ("", "X", 0.0),
            ("ABCD", "BCDE", 0.75),
            ("ÜBER_MAß", "UEBER_MASS", 0.6666666666666666),
            (
                "D_E_EEEDACBEABA_CBCDADBAEBC_BCBABDDCBBAABBBB__BDEEBBEBC_A_CBB_A__DDADEE_A___CE_BCCEBA_AE_CADC_CDACAEBDBABC_D_D_CADE__ACAB_DD_B__EDA_E__BAEBEE_CBEAADDCABED__CECBAEAC_BBEDBECABC_BAC_BCDBDCCEE_C__CCBACDBEC_BAC_DDD_A_EDEA__DEE_C_EE__E",
                "BDFACDF__E_C_FDEEF___E_EFC_FBFFEC__DBDBBF_FC_EAEEECBDFDDEC_DDFFE_EABBDCDEBBFEBEEACBBABA_BCBDACC_CEDADBBE_A_C_FCFAEFD_ADD_A_DD_D__FBCCFDED_CBBDCDCBBDA_FEACA_DDDB_EDCCCBC_CECCFBDD_E_C_CA__C_BCAAEDCB_AFBFCACDD_BCFABC_FBE__CDCDEFDEAAFB__DE_D_ED",
                0.0,
            ),
        ] {
            assert_eq!(ratio(a, b), want, "{a} / {b}");
        }
    }

    #[test]
    fn inserted_function_moves_the_rest() {
        let want: BTreeSet<_> = [(0, 0), (1, 2), (2, 3), (3, 4), (4, 5)].into();
        assert_eq!(pairs(&old(), &new()), want);
    }

    #[test]
    fn insertion_into_equal_neighbours_is_ambiguous() {
        let same = |n: i64| (1..n).map(|i| field(i, FLAG, "same"));
        let with = |n| std::iter::once(field(0, &["09"], "r")).chain(same(n)).collect::<Vec<_>>();
        let got = pairs(&with(4), &with(5));
        assert!(got.contains(&(0, 0)));
        assert!(!(got.contains(&(1, 1)) && got.contains(&(2, 2)))); // which of the equal flags is new can't be told
    }

    #[test]
    fn a_reused_reserved_bit_is_not_the_same_setting() {
        let a = vec![old()[0].clone(), field(1, &["00"], "x"), old()[4].clone()];
        let b = vec![old()[0].clone(), field(1, FLAG, "y"), old()[4].clone()];
        assert!(!pairs(&a, &b).contains(&(1, 1)));
    }

    #[test]
    fn names_follow_the_fields_across_an_insertion() {
        let v = versions(vec![old(), new()]);
        let (out, _) = plain(&v);
        let got: Vec<Option<&str>> =
            new().iter().map(|f| out[&key(&v, 1)].functions.get(&f.key).map(String::as_str)).collect();
        assert_eq!(
            got,
            [Some("A_MODE"), None, Some("B_ENABLE"), Some("C_ENABLE"), Some("D_ENABLE"), Some("E_LEVEL")]
        );
    }

    #[test]
    fn a_value_no_list_names_gets_a_question_mark() {
        let mut other = old();
        other[4] = field(4, &["05", "06", "07", "08"], "e");
        let v = versions(vec![old(), other.clone()]);
        let (out, _) = plain(&v);
        let vals = &out[&key(&v, 1)].values;
        assert_eq!(vals[&value_key(&other[4].key, "05")], "x");
        assert_eq!(vals[&value_key(&other[4].key, "08")], UNKNOWN_VALUE);
    }

    #[test]
    fn a_list_as_long_as_the_group_names_it_with_other_presets() {
        let mut presets = old();
        presets[1] = field(1, &["77"], "p");
        presets[2] = field(2, &["77"], "p");
        let v = versions(vec![presets]);
        let (out, _) = plain(&v);
        let got: Vec<&str> = old().iter().map(|f| out[&key(&v, 0)].functions[&f.key].as_str()).collect();
        assert_eq!(got, NAMES);
    }

    #[test]
    fn shipped_names_stay() {
        let v = versions(vec![old()]);
        let k = old()[1].key.clone();
        let mut e = PackGroup::default();
        e.functions.insert(k.clone(), "SHIPPED".to_string());
        for (c, n) in [("00", "nicht_aktiv"), ("01", "aktiv")] {
            e.values.insert(value_key(&k, c), n.to_string());
        }
        let shipped = one(key(&v, 0), e);
        let (out, _) = run_fill(&v, &shipped, &PackData::default(), &listing(&NAMES), &SisterNames::new());
        assert_eq!(out[&key(&v, 0)].functions[&k], "SHIPPED");
    }

    #[test]
    fn names_from_sheets_stay_but_unused_gives_way_to_a_choice() {
        let mut v = versions(vec![old()]);
        let h = v.groups[0].hash.clone();
        for (i, n) in [(1, "SHEET_NAME"), (2, "UNBELEGT")] {
            v.shown.insert(("3000".to_string(), h.clone(), old()[i].key.clone()), [n.to_string()].into());
        }
        let (out, st) = plain(&v);
        let e = &out[&key(&v, 0)];
        assert!(!e.functions.contains_key(&old()[1].key));
        assert_eq!(e.functions[&old()[2].key], "C_ENABLE");
        assert_eq!(st["not used: a name is shown already"], 1);
    }

    #[test]
    fn only_shared_names_count_as_shown() {
        // MY_LMM1 in the maintainer's own my_names.tsv once kept Lmm1_Data's presets out of the published pack
        let dir = std::env::temp_dir().join(format!("ocm_chain_shown_{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let db = dir.join("defs.sqlite");
        let _ = std::fs::remove_file(&db);
        let con = Connection::open(&db).unwrap();
        con.execute_batch(
            "CREATE TABLE cafd(pk INTEGER, cafd_id TEXT, version TEXT);
             CREATE TABLE func(pk INTEGER, cafd_pk INTEGER, dg_pk INTEGER, address TEXT, idx INTEGER, start INTEGER,
                               end INTEGER, mask TEXT, name TEXT, name_source TEXT);
             CREATE TABLE val(func_pk INTEGER, hex TEXT, rule_id INTEGER);
             CREATE TABLE rule(id INTEGER, raw TEXT);
             INSERT INTO cafd VALUES(1, '000043AF', '016_020_000');
             INSERT INTO func VALUES(1, 1, 1, '3003', 0, 0, 0, '11111111b', 'MY_LMM1', 'local');
             INSERT INTO func VALUES(2, 1, 1, '3003', 1, 1, 1, '11111111b', 'SHEET_NAME (?)', 'sheet');
             INSERT INTO val VALUES(1, '0a', NULL);",
        )
        .unwrap();
        drop(con);
        let v = Versions::load("000043AF", &[db]).unwrap();
        let shown: Vec<&BTreeSet<String>> = v.shown.values().collect();
        assert_eq!(shown, [&BTreeSet::from(["SHEET_NAME".to_string()])]);
        assert!(v.groups[0].funcs[0].codes.contains("0A"));
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn bmw_contradicts() {
        let v = versions(vec![old(), new()]);
        let mut b = PackGroup::default();
        b.functions.insert(old()[1].key.clone(), "SOMETHING_ELSE_ENTIRELY".to_string());
        let bmw = one(key(&v, 0), b);
        let (out, _) = run_fill(&v, &PackData::default(), &bmw, &listing(&NAMES), &SisterNames::new());
        let e = &out[&key(&v, 1)];
        assert!(!e.functions.contains_key(&new()[2].key));
        assert!(e.functions.contains_key(&new()[3].key));
    }

    #[test]
    fn system_names_never_spread() {
        let v = versions(vec![old()]);
        let names = ["CAF_ID", NAMES[1], NAMES[2], NAMES[3], NAMES[4]];
        let none = PackData::default();
        let (out, _) = run_fill(&v, &none, &none, &listing(&names), &SisterNames::new());
        assert!(!out[&key(&v, 0)].functions.contains_key(&old()[0].key));
    }

    #[test]
    fn sister_module_only_where_nothing_else_names_the_field() {
        let v = versions(vec![old()]);
        let (h, k) = (v.groups[0].hash.clone(), old()[1].key.clone());
        let vals = BTreeMap::from([("00".to_string(), "off".to_string())]);
        let name = ("SISTER_NAME".to_string(), vals, Some("SisterGroup".to_string()));
        let sister = SisterNames::from([(("3000".to_string(), h, k.clone()), name)]);
        let none = PackData::default();
        let (out, _) = run_fill(&v, &none, &none, &ByIndexData::new(), &sister);
        let e = &out[&key(&v, 0)];
        assert_eq!(e.functions, BTreeMap::from([(k.clone(), "SISTER_NAME".to_string())]));
        assert_eq!(e.group_name.as_deref(), Some("SisterGroup"));
        assert_eq!((e.values[&value_key(&k, "00")].as_str(), e.values[&value_key(&k, "01")].as_str()), ("off", "?"));
        let (out, _) = run_fill(&v, &none, &none, &listing(&NAMES), &sister);
        assert_eq!(out[&key(&v, 0)].functions[&k], "B_ENABLE");
    }
}
