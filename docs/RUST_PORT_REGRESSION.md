# Rust port: regression status (rust-test vs v3-testing)

This file tracks how the Rust port (`crates/`) compares with the Python launcher on `v3-testing`, which is the
reference. Anyone changing the definition build, the untrimmed packs or the stamps: read the status log first and add
an entry (date, time, commit, what changed, how it was checked).

Rule: **the Rust build must produce byte-identical definitions to the Python build for the same inputs.**
`crates/ocm-core/tests/parity_harness.rs` enforces this strictly (no tolerated differences). Behaviour changes go into
Python and Rust together, or not at all, because v3 and v4 installs read the same names and packs from `main`.

## Status log (newest first)

| When (EST) | Commit | What |
|---|---|---|
| 2026-12-24 19:50 | rust-test: this commit | **Version 4.0.0-beta.4. Windows open without OpenGL 2.0** (reported from a Hyper-V VM: `egui_glow requires opengl 2.0+`): `window.rs` falls back to Direct3D 12, first with Windows' software renderer (WARP), then on the graphics card (last, because AMD's driver keeps a CPU core busy with it, seen on a Radeon RX 6700 XT). Reproduced with a stand-in `opengl32.dll` that only offers Windows' OpenGL 1.1: same message before, window opens now, launcher and Backup Editor. Also handled: the OpenGL library panicking when no pixel format fits. If nothing works a message box says why (before: nothing visible at all), except during an update, where the old version has to be put back. **Alignment**: the cards, fields, lists and buttons on the home and settings pages line up now, checked by `layout_tests`; the Backup Editor's by eye. Not checked: a real VM. |
| 2026-12-24 17:02 | rust-test: this commit | **The Java agent also runs in E-Sys 3.x (Java 8)**; `esys/legacy` is gone. E-Sys 3.x's CAFDs, vehicle orders, profiles and PsdZ are other classes: `Caf`, `Orders`, `Profile` and `Psdz` stand in front of both kinds. New on E-Sys 3.35.3: the OpenLauncher section (Compare NCD, Cheat Sheet with Apply, FA Helper, DTC), profile labels, FA backup, and **Build definitions**, which failed there before (`decrypt.js` called a method 3.35 doesn't have). Checked: labels of 4,404 CAFDs (11.2 million names, comments, value labels) inside 3.35.3 against the old script and 399 inside 25.10, 0 different; 2,394 decrypted CAFDs, manifest and FA->FP mapping byte-identical to 25.10's; definitions built on demand identical; 36,495 lines read back from the open trees equal in old, new and 25.10. 24 live checks each on 3.35.3, 25.10.03, 26.04.02 and 26.10.01 pass (the entries below say 25: they counted the closing line). The naming tests run with both kinds of classes. `check-agent` now also finds members that aren't public; 24.04 has everything too (not tried out). **"Try anyway" is gone** (setting `try_untested_esys`): Apply works on every E-Sys version. **Not checked:** anything with a car connected; E-Sys 3.x other than 3.35.3. |
| 2026-12-24 12:06 | rust-test: this commit | **Version 4.0.0-beta.3** with the Java agent. An install of beta 2 updated itself to the beta 3 package (from a local stand-in for GitHub): settings, workspace and the user's own files untouched, the old scripts and `lib` gone, window opens. The live check also covers the SVT backup now: 25 checks each on E-Sys 25.10.03, 26.04.02 and 26.10.01 pass. |
| 2026-12-24 05:51 | rust-test: this commit | **The scripts inside E-Sys are now a compiled Java agent** (`agent/` -> `esys/openlauncher-agent.jar`, [AGENT.md](AGENT.md)); Nashorn and its download are gone for E-Sys 25.x and 26.x, E-Sys 3.x keeps its scripts (`esys/legacy`). Same results as the scripts: labels of 4,460 CAFDs with and without definitions (11.2 million names, comments, value labels), definitions built on demand, 7,179 decrypted PSdZData files with manifest and FA->FP mapping, FaDump. In E-Sys 25.10.03, 26.04.02 and 26.10.01: 22 live checks each (all tools through their buttons, DTC against a pretend gateway, backup), 291,960 names read back from E-Sys, 0 different. One deliberate difference: when better names arrive while a file is open, labelling starts again from E-Sys's own names, so notes of the first pass no longer stay behind. **Not checked:** DTC, backup and coding with a car connected. The labelling rules now live in `Pack.java` / `Labeller.java` next to `untrimmed.rs`: change them together, and in v3-testing's `agent.js`. |
| 2026-12-23 18:32 | packs: main d673b2e (bot ed14b52, definitions 2026.12.23.2); v3-testing 8e25169; rust-test: this commit | **`Lmm1_Data` (000043AF group 3003) also shows in v3.0.1.** 235 of its presets had no row in the pack, and v3.0.1 needs them all. Cause: a personal name in the databases the packs were made from; the chain protected it like a shared one. Personal names (source `local`) no longer count, in Python and Rust, with a test each. Regenerated from databases without personal names: only that file changes, Rust = Python. **Make packs only from databases without a `my_names.tsv`.** Checked in E-Sys 25.10.03 with v3.0.1. |
| 2026-12-23 17:13 | rust-test: this commit | **`untrimmed_chain.py` ported to Rust** (`crates/ocm-core/src/untrimmed_chain.rs`): `OpenLauncher.exe untrimmed chain <definitions/untrimmed as it ships today> <DBs>` and `untrimmed chain-score <DBs>`. Same input as Python: packs byte-identical (337 CAFD ids), same counters, same score against BMW's own names. With v4 alone, `pack-esysplus` -> `realign` -> `chain` -> `vet` turns the previous packs and the new extract into exactly the published ones (definitions 2026.12.23.1). `realign` now says that `chain` has to follow. 12 unit tests, one checks the name comparison against Python's difflib. Also checked in a running E-Sys 25.10.03 with this build: six CAFDs show the same names as their definition files (9,654 settings), and values can be picked by their new labels, also the ones named `?`. |
| 2026-12-23 16:24 | packs: main 6b6638e (bot 522fa63, definitions 2026.12.23.1); v3-testing a666a22; rust-test: this commit | **Names from a new E-Sys Plus extract, followed from version to version.** Settings without a name: G020 40.7% -> 10.2%, F030 9.0% -> 0.9%, all 6,690 versions 21.5% -> 5.9%. Full builds before and after: 0 names lost, 1,417 changed (all UNBELEGT -> a real setting). The new step is `ocm/untrimmed_chain.py` on v3-testing (Rust: see the entry above); **`untrimmed realign` alone (Python or Rust) rewrites `transferred/` without its names: always run the chain after it.** Packs now have `?` value rows (a value no list names); `compat` leaves them out in both builds. Checked: Rust `vet` + `compat` reproduce the published packs byte for byte; relabelled definitions identical to v3-testing (7 CAFD ids, 127,608 functions). |
| 2026-12-22 12:05 | rust-test: this commit | **v4 updates itself, and its updater no longer names a branch.** New `self_update.rs`: download, checksum, trial start, swap by renaming, restart; undone if anything fails, if the new version doesn't start, or after a power cut. Definitions come from the default branch (were from `rust-test`), releases by tag and the build's own major version, git clones follow the branch they're on, then the default branch. `OpenLauncher-Setup.bat` is no longer used by v4: it refused folders without `openlauncher.py`, so "Install v3 in place" never worked. Checked: a simulated power cut after every rename, real beta.1 -> beta.2 update through the GUI against a local stand-in for GitHub (path with a space), a new version that crashes, damaged download, E-Sys open, clone whose branch was merged and deleted; the release build's definitions update from GitHub gives `main`'s files. What to do when v4 moves to `main`: [RUST_PORT.md](RUST_PORT.md#when-v4-becomes-the-main-version). |
| 2026-12-22 11:35 | rust-test: this commit | **Ready to release v4 previews.** `release.yml` / `build_release.py` build `OpenCAFDMap.zip` with OpenLauncher.exe and third-party licences (tags `v4.x.y-beta.N`). The C runtime is linked in (no VCRUNTIME140.dll). Update checks follow v4. **Download to folder** no longer deletes the user's own files from a folder that has OpenLauncher in it, and refuses the folder it runs from. Tested from the zip in a path with a space and no Python: definitions, E-Sys 26.10 start. |
| 2026-12-22 01:24 | v3-testing 2c88680 (PR #25), rust-test: this commit | **`check-names --db` brought up to date with PR #25.** Version-scoped rows are checked against every version of their range that the DB has; versions the DB lacks are reported separately. Messages come in file order like Python's (they were sorted by key), comment-only rows count but can't conflict, and `--db` works without a path. Output is identical to Python's on the G020, F030 and E-Sys Plus DBs (up to 2,085 lines). 3 new tests. |
| 2026-12-22 01:05 | v3-testing 624af9a (PR #26), rust-test c9d861d | **`defdb compare` brought up to date with PR #26.** `--strict` (exact SVT versions only), byte range and mask per field, full values, and rules looked up by function instead of by name. The Rust build had the same bug: on an F30 module list it showed another field's rule on 13 of 792 lines. Output is byte-identical to Python's in 10 cases (G020 and F030 DBs, 3 SVTs, error cases). 5 new tests. |
| 2026-12-21 17:33 | v3-testing d697f81, rust-test 62f5bd2 | **E-Sys 26.x is no longer behind an experimental setting** (both builds). Checked on 26.04.02 and 26.10.01: Nashorn is downloaded on the first start, the FA->FP mapping matches 25.10's, and E-Sys starts with the OpenLauncher section. |
| 2026-12-14 14:22 | code: v3-testing 130f63f, rust-test 9d2413f; packs: main c16bf8c, rust-test 6f2d694 | One-function data tables are also named by the reference's **shape** (its single function names values of exactly the field's length; 59 layouts, 0 wrong vs BMW's own). References that agree on the name merge their presets. `parity_harness.rs` gives Python this repo's names and packs, so it compares code on identical inputs. Packs: +74 function, +1,426 value, +207 group names in 51 CAFD ids. |
| 2026-12-14 03:26 | code: v3-testing b9f8a2a, rust-test 12c1ca7; packs: main 511c497, rust-test edaec38 | **One-function data tables named from E-Sys Plus with value evidence** (Python and Rust together). realign names a one-function layout when every version of it shows a value the reference names (fields longer than one byte only, never SYSTEM names). Apply and the agent accept the name in a one-function group when the version at hand shows a named value. Checked against BMW's own names: 779 layouts, 0 wrong. Packs: +43 function, +1,051 value, +145 group names in 42 CAFD ids, nothing removed. Python and Rust give identical realign output (apart from Python's random value choice) and byte-identical definitions. |
| 2026-12-14 02:29 | v3-testing 945b664, rust-test c5b213c | **Stale definitions fixed in both.** New `workspace\definitions_by_series.json` records, per main series, what its DB and its on-demand definitions were made with (launcher, definitions version, whether the FA->FP mapping existed). `needs_refresh()` also checks it. Cause: Apply names relabels only the configured series' DB while `definitions_made_with.json` covers the whole workspace, so a DB of another series could keep old names for good. `definitions_made_with.json` keeps its two keys (3.0.1 compares it as a whole). When a series' FA->FP mapping appears, `FP_<series>.xml` and its on-demand definitions are remade. The export re-exports every definition already in its folder. Python 120 tests, Rust 132 tests pass. |
| 2026-12-14 02:02 | v3-testing 4fb2422, rust-test 26a2750 | `esys/decrypt.js` couldn't save `fafp_<series>.xml` in an install path containing a space (`StreamResult(File)` makes Xalan open a `file:` URI without decoding `%20`). Every launch spent ~19 s decrypting the mappings, and labels had no option codes. Now writes through a `FileOutputStream`. Not on `main` / `v2` yet. |
| 2026-12-14 01:52 | main 0dde7d2 (+ bot 2dc50f5), rust-test 7b31b3a | Removed 16 leaked test-fixture rows from `definitions/untrimmed/transferred/raw/byindex/00002458.tsv.gz` (reference `116_064_000`: `A_FLAG`, `SPEED_MIN`, ...). No shipped name changed. |
| 2026-12-14 01:47 | rust-test e67a464 | **Parity restored** (details below). Verified: G020 2,395/2,395 and F030 2,067/2,067 definition files (incl. FP) byte-identical, on-demand definitions identical, packs written by `vet`/`compat` byte-identical. |
| 2026-12-14 ~00:20 | rust-test 174a894 / 8b4048f vs v3-testing 137d912 | First regression run: findings H1, H2, M1, L1-L4 below. |

## Findings fixed in e67a464

| | Finding | Fix |
|---|---|---|
| H1 | 8b4048f let one-function groups take E-Sys Plus names without the "every value code named" check (realign, `apply_transferred`, `agent.js`) and re-packed 18 CAFD ids. Example: 000026F7 group 3004 is `0:0:11111111b` in every version, but holds 00/01 (049_008_008), 29 (049_009_007) and 2B/2D/2E (051); it got `MAX_MUX (?)` on all of them, and the compat pack for v2 / v3.0.0 got it unmarked. | Reverted. The 18 ids were restored byte for byte from 137d912. |
| H2 | `realign` kept each address's layouts in a hash-ordered `BTreeMap`; Python takes the first equally good layout in DB order. That dropped or moved names in 000017BC 3131, 0000570F 3091 and 000040F8 3001. | `IndexMap` (first-seen order). |
| M1 | XML attribute values weren't normalised (XML 1.0 §3.3.3: literal tab/CR/LF become spaces). A cheat sheet with tabs in `description` split rows of `names_cheats.tsv` and lost the `[source]` tag. | `xmlattr::value` everywhere attributes are read. |
| L1 | Function hints (`driven by ...`) broke ties in another order than Python (`Counter.update(set(...))` follows CPython's set order). | `cpython_set_order` emulates CPython's set table; checked against CPython 3.13 on 200,000 random lists. |
| L2 | Packs were compressed with another deflate implementation and without the gzip FNAME header, so a Rust re-pack changed every hash in `definitions.json`. | flate2 on zlib + FNAME: byte-identical to Python's `gzip`. |
| L3 | `cheat-import ""` was rejected; Python treats it as "no local folder". | Same as Python. |
| L4 | `parity_harness.rs` excused hint and transferred-name differences, so it couldn't catch H1. | Strict. |

Known, not a port bug: Python's `realign` chooses value names at random when two references agree on a function name
but not on its value names (`next(iter(set))`, depends on `PYTHONHASHSEED`). Rust takes the smallest in sorted order.

## Open decisions

- **One-function data tables**: done for fields longer than one byte whose versions all show a value the reference
  names (see the status log). Since then also by the reference's shape (000043AF 016_020_000 Lmm1 -> `Lmm1_Data`). Per-version evidence for flags and multi-value fields was
  measured and is worse than realign (91% / 97% vs 99.66%), so it isn't used.
- **Keep cheat-sheet comments when a transferred name replaces a placeholder** (8b4048f did this; reverted with H1 for
  parity). If wanted, change both implementations.
- **Placeholders use legacy group names** when the group name only comes from the untrimmed packs (e.g.
  `GeneralParameter_0_0_128` in group `LWR`). Same in v3.
- `decrypt.js` and the stale-definition fixes aren't on `main` (next v3 release) or `v2`.
- **Function shifts** (BMW inserting functions in the middle of a group): realign can't carry names past them;
  `untrimmed_chain.py` / `untrimmed chain` do since 2026-12-23. Reported for
  000017BE group 3070 from v083 (5 inserted functions) and 3072 from v071 in discussion #1.

## Would another E-Sys Plus scrape help?

Measured on the reads in `transferred/raw/byindex/` (320 CAFD ids, 6,688 loaded versions) and the Agent3353 dumps in
`transferred/raw/`. Background in [discussion #9](https://github.com/shamair28/OpenCAFDMap/discussions/9): E-Sys Plus
names functions by index, and its reference labels aren't real CAFD versions.

- **More loaded versions add nothing.** E-Sys Plus serves one list per CAFD id (sometimes one per layout era) whatever
  version is loaded, and the reads already cover every version in PSdZData 4.62.21 Lite.
- Lists per CAFD id: 314 ids have 1, 3 have 2, 2 have 3, 1 has 5. Where there are several, the loaded main version
  picks the list (17BE: main 005 -> 032_120_000, 042/052 -> 053_120_000, 062 -> 070_120_000, 071 -> 076_102_000,
  080-085 -> 088_022_000).
- Reference labels differ between machines for all 99 CAFD ids where both sources have one. Still, 2,006 of 2,125
  groups (94%) carry the same names under the other label, so another machine mostly yields the same list.
- **What the packing lost.** `raw/byindex` merges all loaded versions of a reference into one set of named and unnamed
  values; the loaded version isn't kept. Re-packing the original per-version reads with the version would let realign
  decide per version from what E-Sys Plus showed for that version. For example, 000026F7 3004 shows 00/01 unnamed in
  049_x but names 2B/2D in 051_x. That needs no new scrape.
- Only BMW's own data (untrimmed PSdZData up to 54.1) or tests on a car (`names/versioned/`) prove a name. G-series
  CAFDs postdate the trim.

## How the comparison is run

Build the same inputs with both implementations from clean roots (`git archive <rev> names definitions data`, plus
`ocm/` from v3-testing for Python or `OpenLauncher.exe` for Rust, and a `config.json`). Then:
`build_defdb` -> `cheat_import` -> `build_defdb --relabel` -> `export_defs --all`, and compare every exported
`CAFD_*.xml` / `FP_*.xml` byte for byte. Compare packs after decompression, then for byte identity. Run `realign` with the
same DBs on both sides. Classify each differing line (name, comment, value label, hint) rather than tolerating it.
