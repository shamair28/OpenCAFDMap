# The agent: how OpenLauncher works inside E-Sys

OpenLauncher 4's part inside E-Sys is compiled Java (`agent/`, built into `esys/openlauncher-agent.jar`, 229 KB), the same for E-Sys 3.x, 25.x and 26.x.
It replaced about 4,000 lines of JavaScript that ran on Nashorn, Java's old script engine: `bootstrap.js`, `agent.js`, `tools.js`, `cheatsheet.js`,
`fahelper.js`, `dtc.js`, `backup.js` and `decrypt.js` (for E-Sys 25.x and 26.x in 4.0.0-beta.3, for 3.x after that).

## What it changed
Same PC, same files, E-Sys 25.10 (Java 11), 26.10 (Java 17) and 3.35.3 (Java 8). "E-Sys alone" is E-Sys started without anything of ours.

| | E-Sys alone | with the scripts (before) | with the agent (now) |
|---|---|---|---|
| **E-Sys 25.10** | | | |
| Names after the first file is on screen | | 2.5-2.8 s later | with the file |
| ... after further files | | 0.7 s later | with the file |
| Full labels when a CAFD version is opened for the first time | | 1.1 s later (first file: 3.2-3.4 s) | 0.4 s later |
| E-Sys's window busy while the first file opens | 1.2 s | 3.6-4.4 s | 1.2-1.3 s |
| ... while further files open | 0.8 s | 1.4-1.7 s | 0.8-0.9 s |
| E-Sys's window is up after | 16-18 s | 20-21 s | 15-18 s |
| Memory with six files opened | 210 MB | 296 MB | 246 MB |
| **E-Sys 26.10** | | | |
| Names after the first file / further files | | 0.8-1.1 s / 0.6 s later | with the file |
| E-Sys's window busy, first file / further files | 1.1-1.3 s / 0.8 s | 2.0-2.6 s / 1.3-1.6 s | 1.2-1.4 s / 0.8 s |
| E-Sys's window is up after | 16-18 s | 17 s | 16 s |
| **E-Sys 3.35.3** | | | |
| Names after the first file / further files | | 0.8 s / 0.4-0.9 s later | with the file |
| Full labels when a CAFD version is opened for the first time | | 0.8-1.3 s later | 0.2-0.5 s later |
| E-Sys's window busy, first file / further files | 1.1 s / 0.7-1.1 s | 2.0 s / 1.1-1.9 s | 1.1 s / 0.6-1.1 s |
| Memory with six files opened | 226 MB | 311 MB | 270 MB |
| Compare NCD, Cheat Sheet, FA Helper, DTC, vehicle profile labels, FA backup | | not there | there |
| Build definitions | | failed | works, 2 min for the decryption |
| **Build definitions** (25.10): decrypting 7,179 CAFDs (8 at once on this PC; with 8 GB of memory, 4) | | 7 min 12 s | 1 min 57 s |

- **Names are there when the tree is.** Before, the scripts looked through all of E-Sys's windows every 0.9 s, and the tree stood there without names
  until the next look.
- **E-Sys's window stays responsive.** Reading a definition, matching names and refreshing the tree ran in the script engine on Swing's thread.
- **E-Sys 26.x needs no download.** Java 15 removed Nashorn, so the first start used to download a stand-alone copy (2.4 MB).
- **Vehicle profile labels of another main series** take about 0.6 s instead of a second PsdZ start (about 13 s): the agent uses the PsdZ of the E-Sys
  that's running.

Checked for the same results: 4,460 CAFDs (11.2 million names, comments and value labels) labelled by both agents, 0 differences; 7,179 PSdZData files
decrypted by both, 0 differences. Inside E-Sys 3.35.3: 4,404 CAFDs (11.2 million) against its old script, 0 differences, and the CAFDs it decrypts are byte
for byte those of 25.10.

## How it works
1. `OpenLauncher.exe` reads the launch recipe from the user's own `E-Sys.bat`, puts `openlauncher-agent.jar` in front of E-Sys's classpath and starts
   `openlauncher.agent.Main` with E-Sys's own Java (`crates/ocm-core/src/esys.rs`, `launch_command`). `Main` sets the agent up and calls E-Sys's main
   class. Nothing is written into the E-Sys folder, no class of E-Sys is changed, and there is no `-javaagent`.
2. The agent asks Swing to tell it about new parts of the window. When a `JTree` appears, it listens for a new document in it (`TreeWatch`). E-Sys shows
   a file by giving the tree a new model; Swing reports that at once, on the same thread, before anything is drawn.
3. `Names` finds the definition for the CAFD version, or the untrimmed packs, and `Labeller` puts the names on E-Sys's own objects (through `Caf`, because
   E-Sys 3.x keeps a CAFD in other classes). The rules are the
   ones in ocm-core (`untrimmed.rs`), and a change to them has to be made in both.
4. If there is no definition yet, `OnDemand` decrypts the CAFD with E-Sys's PsdZ and runs `OpenLauncher.exe runtime-defs`. When the file is there, the
   tree gets the full labels. A new version of a definition (**Update definitions**) reaches open files the same way, within a second.
5. `SwNames` shows BMW's names of hardware, software and bootloaders in the SVT and TAL trees. A tree draws all its rows with one label, and Swing tells a
   listener whenever that label gets another row's text; the listener adds ` [name]` there. So it's in every editor, rows are measured with it, and E-Sys's
   data never has it. The names come from `data\sw_names.tsv.gz`, by SGBM number (no two process classes share one, and versions don't matter). No KIS on
   the user's PC is opened. Without the file nothing is added.
6. `Tools` adds the OpenLauncher section when E-Sys's navigation bar shows up; `Backup` listens to E-Sys's FA and SVT documents.

`agent/src/openlauncher/agent/`:

| File | What |
|---|---|
| `Main`, `Props`, `Log` | start, settings from OpenLauncher (`-Docm.*`), `agent.log` |
| `Esys` | **what differs between the windows of E-Sys versions**, and the private parts of E-Sys we need |
| `Caf`, `Profile`, `Orders`, `Psdz` | **what differs between their documents**: CAFDs, vehicle profiles, vehicle orders, PsdZ. Everything else uses these. The classes ending in `25` are for E-Sys 25.x and 26.x, those ending in `3` for 3.x; only the ones that fit are ever loaded |
| `TreeWatch`, `Names`, `Def`, `Pack`, `Labeller`, `OnDemand` | names |
| `SwNames` | BMW's names of hardware and software in SVT and TAL trees |
| `EditRow` | makes room for E-Sys's drop-down list when a value with a long label is edited |
| `Tools`, `CompareNcd`, `CheatSheet`, `FaHelper` + `FaTables`, `Dtc` + `Hsfz` | the OpenLauncher section |
| `Backup` | FA / SVT auto-backup |
| `Decrypt`, `Jaxb` | decryption (also headless), E-Sys's model objects as XML |
| `LinkCheck` | does an E-Sys version have everything we use? |
| `FaDump` | maintainer tool for the `data\fa` tables |
| `SwDump` | maintainer tool for `data\sw_names.tsv.gz`: `OpenLauncher.exe esys run SwDump <file>` reads the names from every KIS in the psdzdata (Lite is enough), about a minute. Run it for a new psdzdata and put the file on the default branch |

### E-Sys versions
| E-Sys | Java | |
|---|---|---|
| 25.x | 11 | agent, `Esys.V25` |
| 26.x | 17 | agent, `Esys.V26` (its GUI controllers and tree nodes moved, its model classes use `jakarta.xml.bind`) |
| 3.x | 8 | agent, `Esys.V3` (CAFDs, orders and profiles are JAXB 1 classes, PsdZ has one class for everything, the navigation bar has another name). Tested with 3.35.3 |

The agent uses about 200 classes and members of E-Sys. All of them are in 3.35.3, 24.04, 25.10.03, 26.04.02 and 26.10.01; 24.04 was only checked for that,
not tried out. No setting holds a tool back on other versions: what a version lacks switches itself off.

**E-Sys 3.35 and current PSdZData:** the FA Helper's **Check CAFDs** needs PsdZ's target SVT. PSdZData brings its own calculation for it (KIS), and the one in
current PSdZData (checked: 62.21) calls parts that E-Sys 3.35 doesn't have. E-Sys itself makes the same call, so it's no use there either; the FA Helper says
so. With PSdZData of its time (checked: 54.1) it works.

**A new E-Sys version:** set it in OpenLauncher and run

```
OpenLauncher.exe esys check-agent
```

It lists what the agent needs and that E-Sys doesn't have, or doesn't let others use. Then add a subclass of `Esys` with what moved, choose it in
`Esys.detect()`, and run the live check below. A part that finds something missing switches itself off and says so in `agent.log`; E-Sys starts either way.

## Building and testing
```powershell
.\agent\build.ps1     # needs a JDK 17 or newer, no E-Sys
```
It compiles for Java 8, runs the agent's tests and writes `esys\openlauncher-agent.jar`. **Commit the jar with the sources**: building OpenLauncher itself
then needs no Java, and `cargo test` fails when the two don't match. The same sources and JDK give the same jar, byte for byte.

`agent/stubs` has the names and signatures of the E-Sys classes we call, written for this purpose, so the compiler knows them. They are never in the jar, and
nothing of BMW's is in the repository.

Checks that need an E-Sys (maintainers; the classes are in `agent/test`):
- `Parity`: labels a folder of decrypted CAFDs with the old script and with the agent and compares everything. Needs an E-Sys whose Java still has
  Nashorn (3.x or 25.x), and the old script from git history (`git show f33e755:esys/legacy/agent.js`).
- `Live`: starts E-Sys with `-Docm.main=openlauncher.agent.Live` and works all the tools through their buttons: Apply, Compare NCD, FA Helper, PsdZ,
  auto-backup, and DTC against a pretend gateway. 24 checks; nothing is saved and no car is needed.

## What else was considered
| Option | Why not |
|---|---|
| Another script engine (GraalJS, Rhino) | the same slow start and work at every call, more to ship |
| `-javaagent` that rewrites E-Sys's classes | not needed: Swing reports what we need. It would also break the promise that E-Sys isn't changed |
| Rust inside E-Sys through JNI | E-Sys's objects and windows are Java, so every step would cross the border. A crash in native code would take E-Sys down, possibly while it codes a car |
| Working on E-Sys from outside | it has no interface for that; names have to get into its memory |
| Java's class-data sharing for a faster E-Sys start | one of E-Sys's own jars puts a folder on the classpath, which Java doesn't accept for this |
| Decrypting without starting PsdZ's vehicle data (it takes about 12 of the 13 s) | PsdZ sets up its XML security in the same step. We use E-Sys's own way in, or an E-Sys that's already running |

The heavy work that isn't tied to E-Sys (building definitions, packs, the database) stays in Rust.
