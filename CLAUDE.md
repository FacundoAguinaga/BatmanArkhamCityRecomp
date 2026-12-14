# Batman: Arkham City Android port: notes for agents

A native Android ARM64 port of Batman: Arkham City GOTY (Steam PC build): the 32-bit x86 executable and DLLs are
statically recompiled to C, compiled for ARM64 with a Win32 / Direct3D 9 host, and rendered through DXVK on a bundled
Mesa Turnip driver. Start with [readme.md](readme.md), then the architecture and pitfalls shared by every port in
[android-port-devkit](https://github.com/Plastiquewind/android-port-devkit), and the game-specific notes at the end of
this file. Read its `docs/ARCHITECTURE.md` and `docs/PITFALLS.md` from a clone next to this repository
(`../android-port-devkit/docs/`), or on GitHub where there is none.

`NOTES.md` at the repository root (untracked, private) is the running log of findings: read it before starting, and
add a dated entry for anything learned that the code and git history do not record.

## Layout in one breath

`android/game` is the game layer (`port_game.h`, `game.c`, wraps, `build.json`), `android/app` the game's Java,
`android/port.json` the launcher spec, `config/` the pinned inputs, `tools/` this game's tools (`lift_arkham.py`,
`make_catalogs.py`, `game_build.py`, `launcher_art.py`, Steam generators), `tests/` this game's tests. `ext/` holds
the shared repositories as git submodules (clone with `--recursive`), each with its own `CLAUDE.md`:

| Folder | Repository |
| --- | --- |
| `ext/android-win32-d3d9-host` | Plastiquewind/android-win32-d3d9-host |
| `ext/android-port-native-libs` | Plastiquewind/android-port-native-libs |
| `ext/x86-recomp-lifter` | Plastiquewind/x86-recomp-lifter (pcrecomp fork: Plastiquewind/pcrecomp, branch android-port-fixes) |
| `ext/android-port-launcher` | Plastiquewind/android-port-launcher |
| `ext/android-port-app` | Plastiquewind/android-port-app |
| `ext/android-port-build` | Plastiquewind/android-port-build |

The android-port-devkit plugin has procedures for this work: `device-loop`, `triage-crash`, `relift-function`,
`implement-win32-api`, `perf-profile`, `release`, `analyze-and-lift`, `new-port`. `.claude/settings.json` enables it
for this repository, so Claude Code offers to install it on the first session here; by hand it is
`/plugin marketplace add Plastiquewind/android-port-devkit` and `/plugin install android-port-devkit@android-port-devkit`.

## Build

```powershell
python tools/make_catalogs.py                          # after a new analysis only
python tools/lift_arkham.py [--module <name>] [--function 0x...]
python ext/android-port-build/tools/make_pe_tables.py   # after any lift
python ext/android-port-build/tools/build_apk.py        # build/apk/arkhamcity.apk, build/android/libarkham.so
```

A full build takes about 15 minutes and a host-only change a minute or two; run long builds in the background. The
first build on a machine also fetches and compiles the native libraries (about 15 more minutes). The analysis inputs
and `generated/` come from the user's own game files (`docs/ANALYSIS.md`); they never go into git.

## Test

```powershell
python ext/android-port-launcher/tests/run_tests.py
python -m unittest tests.test_touch_controls tests.test_ui_touch_input tests.test_weapon_gestures tests.test_text_dialog tests.test_pause_hold
python ext/android-win32-d3d9-host/tools/check_host_generic.py --dir ext/android-port-native-libs/dxvk --word arkham --word batman --word bmgame
```

Each shared repository's README lists its own tests. Device tests take the serial from `PORT_TEST_ANDROID`.

## Device

Package `com.arkhamrecomp.port`; userdata in `/sdcard/Android/data/com.arkhamrecomp.port/files/userdata` (log
`arkham.log`, crash journal `arkham-crash.txt`, logcat tag `Arkham`); game data in `/sdcard/ArkhamCity/game`. The test
device is a Retroid Pocket 5 (Snapdragon 865, Adreno 650) that the user plays on.

- `adb shell df -h /data` before every install; stop when space is short.
- `adb install -r --no-incremental build/apk/arkhamcity.apk`. Never uninstall and never lower the versionCode: both
  delete the user's saves and configuration.
- Start through the launcher (`am start -n com.arkhamrecomp.port/com.arkhamrecomp.port.launcher.LauncherActivity`).
- Do not delete or change anything on the device beyond the install without asking, and remove diagnosis files you
  leave in userdata.

## Rules

- **Names are the user's call.** Ask before naming a new repository, package, tag or release, and before creating or
  publishing anything on GitHub. Commit locally; push only when asked.
- **Shared repositories stay game-neutral.** Code, comments, tests and docs under `ext/` must not name this game or
  other ports (Arkham City, Batman, UT3, Heroes V, The Void, Frostpunk, ...) except the existing credits in READMEs and
  `THIRD_PARTY_NOTICES.md`. Arkham-specific code goes into `android/game`, `android/app`, `tools/` or `tests/` here.
- **Submodule workflow.** `ext/<name>/` is a checkout of its repository. A change to shared code is committed inside
  it (`git -C ext/<name> switch main` first; a submodule starts on a detached HEAD), then the new pin is committed
  here on its own. Pushing the shared repository is the user's decision and comes before pushing a pin that names it.
  Move a pin to the latest main with `git submodule update --remote ext/<name>` and commit it.
- **`generated/` is output.** Fix the lifter, the inputs or the game layer, then lift again; never edit lifted C.
- **`.gitignore` is an allowlist.** New top-level files and new file types under `android/`, `tools/` or `tests/` are
  ignored until listed. Check `git status` after adding files.
- **No game content in git**: no executables, DLLs, assets, analysis output or lifted C, and no keys (`keys/`,
  `local.json`).
- Documentation in plain English prose.

## Arkham City specifics

- **ScreenPercentage below 100 breaks the picture**: the upscale samples the whole buffer and the frame nests inside
  itself. Leave it at 100 and lower the resolution instead (the launcher writes it into `BmEngine.ini`).
- **`Fullscreen=False` crashes at startup** (a null guest read in `sub_00BA8580` via `sub_00655770`); keep fullscreen.
- **First start without settings quits by itself.** With no `UserEngine.ini` the game builds its ini files, runs a
  one-time PhysX step, writes `bPhysXPatched=True` and exits with code 0 after creating its window. The Java side
  seeds `UserEngine.ini` (UTF-16) when the Config folder is empty.
- **`-nostartupmovies` does nothing.** The game plays `Startup.swf` and, because the port reports an NVIDIA adapter,
  `StartupNV.swf`; `port_game_hidden_file` reports them missing.
- **The language comes from the ini files** (`[Engine.Engine] Language`), never from `ISteamApps`.
- **Scaleform menus** follow the cursor only on mouse motion, and the button prompts follow a "from a gamepad" flag
  that `scaleform_prompts.c` keeps set (wrap of `sub_00B44610`).
- **The render command ring** is lock-free and needed acquire/release fences on ARM (`render_ring_native.c`).
- **Turnip GMEM** hung on the title scene with the first bundled Turnip; `PORT_TURNIP_SYSMEM` is 1 here.

