# Batman: Arkham City for Android

Native Android ARM64 port of **Batman: Arkham City GOTY** (PC, Steam), built by statically recompiling the
original 32-bit x86 executable and its DLLs to C, compiling that C for AArch64 with the Android NDK, and supplying
an Android Win32 / Direct3D 9 compatibility host. Direct3D 9 runs on Vulkan through DXVK, on the device's driver
or a bundled Mesa Turnip. No x86 emulator runs on the phone.

> **The original port.** This repository is the original Batman: Arkham City Android port, and its official builds
> are published only on its [Releases](https://github.com/Plastiquewind/BatmanArkhamCityRecomp/releases) page.
> Builds from forks are made and supported by their authors, not by this project.

> **Work in progress.** The port is under active development. Expect bugs, missing pieces and changes between
> builds.

**Bring your own game.** The port needs the files of the **Steam version** of Batman: Arkham City GOTY. This
repository contains the port, its build tools and pinned dependencies. Original executables, DLLs, game assets,
the analysis of the game's code and the C generated from it are not part of it; every input is checked against
the SHA-256 of the Steam build recorded in `config/inputs.json` and `config/modules.json`.

This is an unofficial fan project, not affiliated with or endorsed by Warner Bros. Games, Rocksteady Studios, DC or
the other rights holders of Batman: Arkham City. The game and its content belong to their respective owners.

## Status and priorities

The port is under development. Its priorities are:

1. **Turnip.** DXVK on Mesa's Turnip driver (Adreno GPUs) is the renderer the port is built and tuned for.
2. **A physical controller.** The game is played with a gamepad: a handheld's built-in controls or a connected
   controller.
3. **Android devices with active cooling.** The game needs sustained CPU and GPU performance; handhelds with a fan
   hold it, passively cooled phones throttle.

Everything else is secondary: other GPUs and drivers (the system Vulkan driver, OpenGL ES), touch controls, and
phones without active cooling. These may work, but get less attention and testing.

Tested on a Retroid Pocket 5 (Snapdragon 865, Adreno 650, active cooling). Menus, a new game, cutscenes (CRI
movies), gameplay, saves (the game's Steam Remote Storage, kept as files), sound (Wwise through DirectSound) and the
gamepad work. Touch: an on-screen pad shows during play when no controller is connected, and menus take taps,
drags and swipes. Performance is the main open front.

## Requirements

- Windows 10 or 11 (x64) with the Steam version of Batman: Arkham City GOTY installed.
- [Steamless](https://github.com/atom0s/Steamless) to unpack your copy of `BatmanAC.exe` (SteamStub).
- The Microsoft Visual C++ 2008 SP1 runtime (x86) in `C:\Windows\WinSxS` (`msvcr90.dll`, `msvcp90.dll`
  9.0.30729.9635; their hashes are pinned in `config/modules.json`). The recompiler reads them there.
- Python 3.12 or newer with the packages of `requirements.txt`.
- Android SDK with build-tools 36.0.0, platform android-37.0, CMake and NDK 27.2.12479018; a JDK 17 or newer.
- Git, and the [Vulkan SDK](https://vulkan.lunarg.com/) for `glslangValidator` (shader compiler for DXVK).

## Configure

The tools find the game through Steam's library folders, the VC++ runtime in WinSxS, the SDK through
`ANDROID_SDK_ROOT` and the JDK through `JAVA_HOME`. When something lives elsewhere, copy `local.example.json` to
`local.json` (gitignored) and set it there, or use the environment variables named in `tools/local_paths.py`.

```powershell
python -m pip install -r requirements.txt
$env:ANDROID_SDK_ROOT = Join-Path $env:LOCALAPPDATA "Android\Sdk"
$env:JAVA_HOME = "C:\Path\To\JDK"
```

## Build the APK

1. **Analyse the game's code once** (about an hour): see [docs/ANALYSIS.md](docs/ANALYSIS.md). It writes
   `game_pc/` and `analysis/`, both derived from your copy of the game and gitignored.
2. **Lift and build:**

   ```powershell
   python tools/make_catalogs.py     # config/<module>.functions.json from analysis/
   python tools/lift_arkham.py       # generated/: C for BatmanAC.exe and its DLLs
   python ext/android-port-build/tools/build_apk.py         # build/apk/arkhamcity.apk (builds build/android/libarkham.so first)
   ```

   A full build takes about 15 minutes; after host-only changes, `build_apk.py` takes a minute or two.
   `lift_arkham.py --module <name>` lifts one module again, `--function 0x...` single functions.

The native libraries the APK bundles are built from upstream sources; the repository holds no prebuilt binaries.
`ext/android-port-build/tools/build_android.py` (run by `build_apk.py`) first runs
`ext/android-port-native-libs/tools/fetch_sources.py`, which downloads the pinned sources
(`ext/android-port-native-libs/dependencies-sources.json`: Mesa, DXVK, OpenAL Soft, Oboe) into
`ext/android-port-native-libs/build/src/` and the host tools (meson, mako, win_flex_bison) into
`ext/android-port-native-libs/build/host-tools/`. It then builds OpenAL Soft with Oboe (`build_native_audio.py`),
DXVK (`build_dxvk.py`, with the port's bridge from `ext/android-port-native-libs/dxvk`), Mesa's Turnip driver with
libadrenotools (`build_turnip.py`) and vkd3d-shader for shaders compiled on the device; these tools are in
`ext/android-port-native-libs/tools/`. The first build downloads a few hundred MB and compiles Mesa, which adds about
15 minutes; later builds reuse both.

The app icon and the launcher's backdrop and splash are composed at build time from the installed game
(`tools/launcher_art.py`), so the repository holds none of the game's art.

`build_apk.py` signs with a local debug key (`build/android/debug.keystore`) unless a release key is configured
(see below). An APK installs as an update only over one signed with the same key.

## Releases and updates

The launcher checks this repository's GitHub releases for a newer version (at most every 6 hours, and on
**Check for updates**). It reads `update.json` from the latest release, shows the new version with its notes, and
opens the APK's link in the browser; the player installs it from there.

To publish a release:

1. **Tag the version**: `git tag v0.2.0-dev` (MAJOR.MINOR[.PATCH], optionally `-dev`, `-alpha`, `-beta` or `-rc`
   with a digit). `build_apk.py` takes the version from a `v*` tag on the checked-out commit (or `--version`), and
   derives the versionCode from it, so every later version installs over an earlier one: 0.2.0-dev is 20010,
   0.2.0-rc1 20071, 0.2.0 20099.
2. **Build with the release key**. Updates install only over an APK signed with the same key, so every release must
   use the same keystore; keep it, and its password, outside the repository:

   ```powershell
   $env:PORT_KEYSTORE = "keys\arkham-release.jks"                     # or "keystore" in local.json
   $env:PORT_KEY_ALIAS = "release"                                   # or "key_alias" in local.json
   $env:PORT_KEYSTORE_PASSWORD_FILE = "keys\arkham-release.password"  # or "keystore_password_file";
   python ext/android-port-build/tools/build_apk.py                                           # or PORT_KEYSTORE_PASSWORD
   ```

   `keys/` is gitignored; back the keystore and its password up elsewhere too.

   A new keystore: `keytool -genkeypair -keystore arkham-release.jks -alias release -keyalg RSA -keysize 4096
   -validity 10000`. Losing it means no further updates for existing installs.
3. **Publish a GitHub release** for the tag with the APK attached, not marked as a pre-release (pre-releases are
   not offered to players). The workflow `.github/workflows/update-manifest.yml` then builds `update.json` from the
   APKs of all releases and attaches it to the latest one. It needs **Settings → Actions → General → Workflow
   permissions: Read and write**; the first time, run it by hand (**Actions → Update manifest → Run workflow**).

## Install and supply the game

1. Install the APK (Android 11+, arm64-v8a): `adb install -r --no-incremental build/apk/arkhamcity.apk`.
   (Incremental installs leave copies of earlier versions behind on some devices until a reboot.)
2. Copy the `BmGame` and `Engine` folders of the Steam installation to the device, for example to
   `/sdcard/ArkhamCity/game`, or pack them into a ZIP. In the launcher choose **Folder…** or **ZIP archive…**
   on the **Game** page.
3. **Play**. The launcher's pages set the game language, resolution and graphics preset, the frame rate limit, the
   touch camera sensitivity and the size of the game's button bar. The game's settings, saves and logs are in
   `Android/data/com.arkhamrecomp.port/files/userdata` (`arkham.log`; an empty `verbose` file there turns on the
   host's verbose log).

## Checks

```powershell
python ext/android-port-launcher/tests/run_tests.py   # the launcher base
python -m unittest tests.test_touch_controls tests.test_ui_touch_input tests.test_weapon_gestures tests.test_text_dialog tests.test_pause_hold
python ext/android-win32-d3d9-host/tools/check_host_generic.py --dir ext/android-port-native-libs/dxvk --word arkham --word batman --word bmgame   # the host and the DXVK bridge name no game
python ext/android-port-build/tools/test_openal.py --run --serial DEVICE_SERIAL  # actual EAX and AAudio output on a device
```

The other tests in `tests/` compile fixtures with the NDK or Visual Studio's clang, or run them on a device over adb
(the device's serial in `PORT_TEST_ANDROID`). The shared code's tests (the native bundle, the x87 and call-protocol
passes, DXVK's query and pipeline-cache changes, the crash report, the FPS counter, frame measuring) live with it
under `ext/`; each shared repository's README says how to run them.

## Repository layout

| Path | Contents |
| --- | --- |
| `ext/android-win32-d3d9-host` | The Win32 / Direct3D 9 host, its runtime headers, tests and tools: a shared repository held here as a git submodule (clone with `--recursive`) |
| `ext/android-win32-d3d9-host/host` | The Win32, Direct3D 9, DirectInput, DirectSound, Winsock and file host in C; names no game |
| `android/game` | What the host needs to know about Arkham City: `port_game.h` (paths, executable, log names, Java package, Steam app id), tables and hooks (`game.c`), the UE3 object reader, the wraps of game functions (`build.json`) and the generated PE tables |
| `ext/android-win32-d3d9-host/runtime` | Runtime headers of the recompiled code |
| `ext/x86-recomp-lifter` | The x86-to-C lift on pcrecomp and the whole-program passes over the lifted code (call protocol, x87 locals, coverage): a shared repository held here as a git submodule |
| `ext/android-port-native-libs` | DXVK with the Android WSI and the port's bridge, Mesa Turnip, vkd3d-shader and OpenAL Soft, built from pinned sources: a shared repository held here as a git submodule |
| `android/steam` | The fake Steam the game talks to (generated by `tools/gen_steam.py`, answers by hand) |
| `android/app` | The game activity, touch controls and settings in Java; manifest and icons |
| `ext/android-port-launcher` | The launcher, from phys-winner's launcher base: a shared repository held here as a git submodule |
| `ext/android-port-app` | Shared Java of the game activity (crash journal, game files in a folder or ZIP, FPS overlay, system info): a shared repository held here as a git submodule |
| `ext/android-port-build` | The native and APK builders, PE tables, profiling and device tools: a shared repository held here as a git submodule |
| `android/port.json` | The launcher's description of the port |
| `config` | The pinned original inputs and the recompiler's module list |
| `docs` | How to analyse the game's code |
| `tools` | This game's tools: analysis helpers, the lift driver (`lift_arkham.py`), the APK build hook (`game_build.py`), launcher art, Steam generators |
| `tests` | This game's host and device tests |
| `reference` | Vendored third-party sources and headers |
| `CLAUDE.md`, `.claude/settings.json` | Notes for AI agents, and the settings that enable the [android-port-devkit](https://github.com/Plastiquewind/android-port-devkit) plugin (skills for the device loop, crash triage, re-lifting, Win32 shims, profiling, releases) |

## License and credits

The port is licensed under the GNU General Public License, version 3 or (at your option) any later version; see
`LICENSE`. It is built on [phys-winner](https://github.com/phys-winner)'s
[Unreal Tournament 3 port](https://github.com/phys-winner/pc_decomp_ut3) (GPL-3.0), whose compatibility host derives
from their Heroes of Might and Magic V and The Void ports, and uses their launcher base. Third-party components keep
their own licenses, listed with their notices in `THIRD_PARTY_NOTICES.md`: pcrecomp, MojoShader, dlmalloc, DXVK,
vkd3d-shader, OpenAL Soft, Oboe, libadrenotools and Mesa Turnip, among others.

Many thanks to phys-winner, the author of the [BioShock port](https://github.com/phys-winner/pc_decomp_bs1),
for the references and the inspiration.
