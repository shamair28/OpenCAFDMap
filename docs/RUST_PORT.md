# OpenLauncher Rust Port (`rust-test` / v4)

This branch hosts the native Rust rewrite of OpenLauncher (replacing the Python application in `openlauncher.py` and `ocm/` with a single self-contained Windows binary `OpenLauncher.exe` backed by `ocm-core`).

## Workspace Structure

- `crates/ocm-core` — Pure-Rust core library (no GUI dependencies): config, version ranges, chassis/target lookup, XPath 1.0 coding-rule parser + Quine-McCluskey minimizer, bundled SQLite definition DB build/relabel/export, untrimmed packing/realign/chain/vet/compat, contribution checker, E-Sys launcher + standalone Nashorn 15.7 manager, BimmerCode iOS `.cod` & Android `.dat` byte-exact editor, and definitions/launcher updater.
- `crates/openlauncher` — Unified native Windows executable (`OpenLauncher.exe`):
  - No arguments → OpenLauncher `eframe`/`egui` dark-theme GUI (`Home`, `Settings`, `Activity`, and the interactive **OpenLauncher Updater** window with **Stable**, **Pre-Release**, and **Source (git)** tabs).
  - `backup-editor` → BimmerCode Backup Editor 3-pane `eframe`/`egui` GUI.
  - `runtime-defs <cafd.xml.gz>... | --all | --prepare` → On-demand definition builder invoked by `esys/agent.js` and `esys/tools.js`.
  - Full CLI subcommands: `pipeline`, `esys`, `build-defdb`, `export-defs`, `cheat-import`, `check-names`, `defs-manifest`, `updater`, `untrimmed`, `bc-tool`, `cod-import`, `defdb`.
- `ocm/fa_tables.py` & `ocm/dtc_tables.py` — Standalone maintainer-only ISTA/KIS table generators (retained in Python for now; guarded by `tests/test_dtc_tables.py`).

## Building & Running from the Root Directory

No `.bat` launcher wrapper is required — use `build.ps1` (supports `-Test`, `-Run`, `-DebugBuild`, `-Clean`):

```powershell
.\build.ps1          # builds target\release\OpenLauncher.exe and copies it to .\OpenLauncher.exe
.\build.ps1 -Test    # runs cargo test --workspace before building
.\build.ps1 -Run     # builds and launches .\OpenLauncher.exe
```

Or run Cargo directly:

```powershell
cargo build --release
Copy-Item target\release\OpenLauncher.exe .\OpenLauncher.exe
.\OpenLauncher.exe
```

`OpenLauncher.exe` automatically detects the repository/install root from its own executable path (both when run directly from `<root>\OpenLauncher.exe` and when run from `target\release\OpenLauncher.exe`).

## E-Sys Agent Integration

All JVM-side Nashorn scripts (`esys/*.js`) remain JavaScript. OpenLauncher passes two additional JVM properties alongside the existing `-Docm.*` set:

- `-Docm.exe=<path\to\OpenLauncher.exe>` — Used by `esys/agent.js` and `esys/tools.js` to invoke `OpenLauncher.exe runtime-defs ...` (falling back to `-Docm.python` + `-Docm.tools` when absent).
- `-Docm.root=<install root>` — Used by `esys/tools.js` to locate `data\fa\` and `data\dtc\`.

## Branch & Updater Notes

- **Release:** set the version in `Cargo.toml` (`[workspace.package]`), then push the tag `v4.x.y-beta.N`. `.github/workflows/release.yml` tests, builds and publishes a pre-release. It runs from the commit the tag is on, so the branch doesn't matter. `build_release.py` refuses a release that installed launchers couldn't update to: tag and program version differ, or a new top-level file or folder isn't in `PROGRAM_ENTRIES` (`updater.rs`).
- **No branch name is in the updater** (`crates/ocm-core/src/updater.rs`), so installs keep working when branches are merged, renamed or deleted:
  - definitions come from the repository's default branch (`HEAD`);
  - launcher updates are found by release tag, for the major version the program was built as;
  - a git clone follows the branch it is on, and the default branch once that one is gone from GitHub.
- **In-app update** (`crates/ocm-core/src/self_update.rs`): described at the top of the file. To try it without publishing anything, build with `--features openlauncher/test-update-server` and point `OCM_TEST_UPDATE_SERVER` at a local web server that has the files under `/github.com/...`, `/api.github.com/...` and so on. Release builds don't have this switch.
- Definitions changes go to the default branch first. A file that only the v4 branch has under `names\`, `definitions\` or `data\` is gone from an install after its next definitions update.

### When v4 becomes the main version
Installed v4 launchers and v4 clones need nothing. This does:
1. **Keep the branch name `main`** and the folders `names\`, `definitions\`, `data\` and `definitions.json` in it: v2 and v3 installs read them from there by name.
2. **`OpenLauncher-Setup.bat` must be on GitHub's *latest* release:** v2 and v3 download it from there to update themselves. A stable v4 release becomes *latest*, so attach the script to it, or publish v4 with `--latest=false`. `release.yml` only accepts v4 previews until this is settled.
3. **Teach `OpenLauncher-Setup.bat` about v4** before a v4 release is *latest*: run by hand, it installs the latest release and stops if that has no `openlauncher.py`.
4. v3 git clones on `main` would get the Rust source with their next update. Move them to a `v3` branch first, as was done for `v2`.
5. The bot that bumps `definitions.json` after each merge (`definitions-version.yml`) must keep running, or name updates stop for every version. This branch's copy already uses `OpenLauncher.exe` instead of v3's Python scripts: run it once by hand (*Run workflow*) after the merge.
6. Let `rust-test` go whenever you like.

## Regression status

The Rust build must produce byte-identical definitions to the Python launcher on `v3-testing`. Status log, findings,
fixes (with commits) and open decisions: [RUST_PORT_REGRESSION.md](RUST_PORT_REGRESSION.md). Add an entry there when
you change the definition build, the packs or the refresh stamps.
