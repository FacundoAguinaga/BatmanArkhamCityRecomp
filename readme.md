# Batman: Arkham City for Android (Community Fork)

Native Android ARM64 port of **Batman: Arkham City GOTY** (PC, Steam), built by statically recompiling the
original 32-bit x86 executable and its DLLs to C, compiling that C for AArch64 with the Android NDK, and supplying
an Android Win32 / Direct3D 9 compatibility host. Direct3D 9 runs on Vulkan through DXVK (on Mesa Turnip, the
device's stock Vulkan driver, or experimental stock ARM Mali Vulkan) or on OpenGL ES 3.2. No x86 emulator runs on
the device.

> **Community fork.** This repository ([FacundoAguinaga/BatmanArkhamCityRecomp](https://github.com/FacundoAguinaga/BatmanArkhamCityRecomp))
> is a community fork based on the original Android port by
> [Plastiquewind/BatmanArkhamCityRecomp](https://github.com/Plastiquewind/BatmanArkhamCityRecomp).
> Releases from this fork are published on this repository's
> [Releases](https://github.com/FacundoAguinaga/BatmanArkhamCityRecomp/releases) page and are maintained
> independently from upstream.

> **Work in progress.** The port is under active development. Expect bugs, missing pieces and changes between
> builds.

**Bring your own game.** The port requires the files of the **Steam version** of Batman: Arkham City GOTY. This
repository contains only the port, its build tools and pinned dependencies. Original executables, DLLs, game assets,
the analysis of the game's code and the C generated from it are not part of it; every input is checked against
the SHA-256 of the Steam build recorded in `config/inputs.json` and `config/modules.json`.

This is an unofficial fan project, not affiliated with or endorsed by Warner Bros. Games, Rocksteady Studios, DC or
the other rights holders of Batman: Arkham City. The game and its content belong to their respective owners.

## What's new in this fork

### 1. Performance & engine optimizations (CPU, host, compiler & GPU)
- **Compiler & linker layout (`--hot-o3` and `--symbol-ordering-file`):** Added hot-function `-O3` compilation and
  linker symbol ordering in `ext/android-port-build`, with the top 400 DXVK-profiled lifted functions merged into
  `config/warm_functions.txt` and `config/hot_symbols.txt` for better instruction-cache locality and per-site inline
  caches.
- **Lock-free hot paths & asymmetric `SYS_membarrier` lock:** Lock-free D3D9 / COM / `SetEvent` paths in the Win32
  host and an asymmetric `SYS_membarrier`-based render-thread lock (zero atomics or memory barriers on the
  uncontended render thread, with automatic fallback to futex).
- **D3D9 state & bind filtering (~58–60% fewer native calls):** Guest-side redundant state and resource bind filter
  (`SetRenderState`, `SetSamplerState`, `SetTexture`, `SetVertexDeclaration`, `SetVertexShader`, `SetPixelShader`,
  `SetIndices`, `SetStreamSource`) plus O(1) `void_dxvk_unwrap_guest` class validation, active device caching and
  hot-slot fast paths in `d3d9_dxvk` and the DXVK bridge (`bridge.cpp`).
- **ARMv8.2-a LSE atomics:** DXVK is compiled with `-march=armv8.2-a`, removing out-of-line
  `__aarch64_ldadd*_acq_rel` atomic helper overhead.
- **ADPF v2 (Android Dynamic Performance Framework):** Reports real CPU + GPU frame durations and DXVK worker TIDs
  to Android's PowerHAL on `Present` for proper DVFS frequency scaling.
- **Cooperative query pacing & GLES improvements:** Cooperative `VOID_DXVK_QUERY_WAIT_US=50` default on `dxvk-mali`
  to avoid busy-wait spinning in GPU-bound scenes, optimized direct 32-bit fixed-point CPU DXT→RGBA8 fallback
  decoding, and OpenGL ES performance fixes.

### 2. Experimental Vulkan (DXVK) on stock ARM Mali / Immortalis GPUs (`dxvk-mali`)
- Runs **DXVK 2.4.1 (D3D9 → Vulkan)** directly on the **stock system Vulkan 1.3 driver** of ARM Mali and Immortalis
  GPUs (Valhall / 5th Gen: Mali-G57/G68/G77/G78/G610/G710/G615/G715/G720/G925, Immortalis-G715/G720/G925) without
  root or custom drivers.
- Runtime-gated compatibility for drivers lacking `VK_EXT_robustness2` / `nullDescriptor` (dummy descriptors and
  dummy vertex buffers), relaxed non-critical features, Mali-G615 attachmentless dynamic rendering fix, and
  DXT → ASTC texture virtualization via the pre-transcoded sidecar pack (`PortTextures/textures.aktx`).
- Opt-in only: never auto-selected as the default renderer so OpenGL ES remains the safe fallback on Mali devices
  without the ASTC sidecar. See [docs/DXVK_MALI.md](docs/DXVK_MALI.md) for technical details.

### 3. Spatial upscaling (SGSR 1.0 & FSR 1.0)
- Added **Qualcomm Snapdragon Game Super Resolution 1.0 (SGSR 1.0, BSD-3-Clause)** as a single-pass mobile spatial
  upscaler alongside **AMD FidelityFX Super Resolution 1.0 (FSR 1.0)** and optional **FXAA**.
- Unified into a single conflict-free **Spatial upscaler** selector (`Off` / `FSR 1.0` / `SGSR 1.0`) in the
  launcher.

### 4. Contextual two-thumb touch controls
- Added a phone-focused `contextual` touch layout alongside the classic `compact` and `complete` Xbox layouts:
  combat diamond with slide-between-buttons and 4 corner combo chords, Dive Bomb glide slide, 8-way radial gadget
  wheel, quickfire flicks, optional gyroscope tilt aiming, resolution-independent direct 1:1 or analog right-stick
  camera, native UE3 context awareness (combat dimming, crouch, glide, Detective Mode), and an on-screen layout
  editor (long-press the bottom pill `⌄⌄`).
- See [docs/TOUCH_CONTROLS.md](docs/TOUCH_CONTROLS.md) for the full gesture and architecture guide.

### 5. Improved launcher & granular graphics settings
- **Full Spanish (`es`) support** alongside English, Russian, German and Polish.
- **Organized & collapsible option groups** with live modified-setting counters (*Shadows & lighting*,
  *Post-processing & textures*, *Gyroscope*), plus compact horizontal segmented selectors for short choices.
- **Handheld & gamepad navigation:** Clear focus outlines across all controls, `L1` / `R1` tab switching, and `B`
  to return to the Game page.
- **Expanded graphics controls:** `480p`–`1080p` render resolutions, `Ultra` preset, up to `2048` shadow maps, and
  independent overrides for `MotionBlur`, `DepthOfField`, `Bloom`/`LightShafts`, `Distortion`, `DynamicLights`,
  `EffectsLevel` (particles), `DynamicDecals`, `Reflections`, `AmbientOcclusion`, `MaxAnisotropy` and texture
  streaming `PoolSize`.

## Measured benchmarks

| Device / GPU | Renderer | Resolution & Settings | Measured FPS | Notes |
| --- | --- | --- | --- | --- |
| **Mali-G615 MC2** (Dimensity 7300 Ultra, Android 16, r44p1) | `dxvk-mali` + ASTC sidecar | `1280×720`, Low (Wonder Tower) | **32–59 fps** (45–59 fps typical; 32 fps in 1,060-draw scene) | **+19% to +66% faster than OpenGL ES** (`20.8–46.8 fps` at 720p). Memory: ~1.86 GB PSS (~926 MB GPU) vs ~1.91 GB on GLES |
| **Mali-G615 MC2** (Dimensity 7300 Ultra) | `dxvk-mali` + ASTC sidecar | `1280×720`, Medium + FSR 1.0 | **~29 fps avg / 46 fps max** | Verified stable in gameplay and benchmark |
| **Adreno 650** (Retroid Pocket 5, Snapdragon 865, active cooling) | `dxvk-turnip` | `720p` / `1080p` (title scene) | **~60 fps** at `720p` · **~37 fps** at `1080p` | Upstream reference with bundled Mesa Turnip |

### Recommended starting settings
- **Adreno 6xx / 7xx:** `DXVK (Turnip)`, `720p`, `Medium` or `High`, `SGSR 1.0` or `FSR 1.0`.
- **ARM Mali / Immortalis (Vulkan 1.3 + ASTC sidecar):** `DXVK (Mali)`, `540p` or `720p`, `Low` or `Medium`,
  `SGSR 1.0` or `FSR 1.0`, with **Ambient Occlusion**, **Reflections**, **Distortion** and **FXAA** set to `Off`
  for smooth framerates.
- **Other GPUs (or Mali without ASTC sidecar):** `OpenGL ES`, `480p` or `540p`, `Low`.

*(Note: changing multiple shader-affecting graphics overrides on `dxvk-mali` triggers one-time Vulkan pipeline
compilation on the next level load; subsequent loads reuse the cached pipelines.)*

## Install and supply the game

1. Download and install the APK (Android 11+, `arm64-v8a`) from this repository's
   [Releases](https://github.com/FacundoAguinaga/BatmanArkhamCityRecomp/releases) page, or via ADB:
   `adb install -r --no-incremental build/apk/arkhamcity.apk`
   *(Incremental installs leave copies of earlier versions behind on some devices until a reboot.)*
2. Copy the `BmGame` and `Engine` folders from your **Steam** installation of Batman: Arkham City GOTY to the
   device (for example `/sdcard/ArkhamCity/game`), or pack them into an uncompressed ZIP. In the launcher, pick
   **Folder…** or **ZIP archive…** on the **Game** page.
3. *(Optional — for `dxvk-mali` on Mali / Immortalis GPUs)*: generate the ASTC texture sidecar on a PC from your
   Steam copy using `tools/extract_dxt.py` and `tools/transcode_astc.py`, and copy the resulting `textures.aktx`
   into `PortTextures/textures.aktx` inside your game folder (next to `BmGame/` and `Engine/`, e.g.
   `/sdcard/ArkhamCity/game/PortTextures/textures.aktx`).
4. **Play.** The launcher configures language, resolution, upscaler, graphics preset/overrides, frame rate limit,
   and touch controls. Settings, saves and logs live in
   `Android/data/com.arkhamrecomp.port/files/userdata` (`arkham.log`; an empty `verbose` file there enables
   verbose host logging).

## Building from source

### Requirements
- Windows 10 or 11 (x64) or Linux (x64) with the Steam version of Batman: Arkham City GOTY.
- [Steamless](https://github.com/atom0s/Steamless) to unpack your copy of `BatmanAC.exe` (SteamStub).
- The Microsoft Visual C++ 2008 SP1 runtime (x86) (`msvcr90.dll`, `msvcp90.dll` 9.0.30729.9635; hashes pinned in
  `config/modules.json`).
- Python 3.12 or newer with the packages in `requirements.txt`.
- Android SDK with build-tools 36.0.0, platform android-37.0, CMake and NDK 27.2.12479018; JDK 17 or newer.
- Git (clone with `--recursive` to fetch all submodules) and the [Vulkan SDK](https://vulkan.lunarg.com/) for
  `glslangValidator` (shader compiler for DXVK).

### Configure
The tools locate the game through Steam's library folders, the VC++ runtime in WinSxS, the SDK through
`ANDROID_SDK_ROOT` and the JDK through `JAVA_HOME`. When something lives elsewhere, copy `local.example.json` to
`local.json` (gitignored) and set it there, or use the environment variables in `tools/local_paths.py`.

```bash
python -m pip install -r requirements.txt
```

### Build the APK
1. **Analyse the game's code once** (about an hour): see [docs/ANALYSIS.md](docs/ANALYSIS.md). It writes
   `game_pc/` and `analysis/`, both derived from your copy of the game and gitignored.
2. **Lift and build:**

   ```bash
   python tools/make_catalogs.py                           # config/<module>.functions.json from analysis/
   python tools/lift_arkham.py                             # generated/: C for BatmanAC.exe and its DLLs
   python ext/android-port-build/tools/make_pe_tables.py   # PE tables after any lift
   python ext/android-port-build/tools/build_apk.py        # build/apk/arkhamcity.apk (builds libarkham.so first)
   ```

   A full build takes about 15 minutes; after host-only or Java-only changes, `build_apk.py` takes a minute or two
   (pass `--library build/android/libarkham.so` to repackage Java/launcher changes in seconds).

The native libraries the APK bundles (Mesa Turnip, DXVK, vkd3d-shader, OpenAL Soft, Oboe, libadrenotools) are built
from pinned upstream sources by `ext/android-port-native-libs/tools/`. The app icon, launcher backdrop and splash
are composed at build time from the installed game (`tools/launcher_art.py`), so the repository holds none of the
game's art.

## Releases and updates

The launcher checks this repository's GitHub releases for a newer version (at most every 6 hours, and on
**Check for updates**). It reads `update.json` from the latest release, shows the new version with its notes, and
opens the APK download link in the browser.

To publish a release:
1. **Tag the version**: `git tag v0.2.17` (`MAJOR.MINOR[.PATCH]`, optionally `-dev`, `-alpha`, `-beta` or `-rcN`).
   `build_apk.py` derives `versionCode` from the version name so every later release installs over an earlier one
   (`0.2.17-dev` → `21710`, `0.2.17` → `21799`).
2. **Build with your release keystore** (`keys/` is gitignored; keep a safe backup of both the keystore and its
   password outside the repository — losing it prevents in-place updates for existing installs):

   ```bash
   python ext/android-port-build/tools/build_apk.py --version 0.2.17
   ```

   (`build_apk.py` reads `keystore`, `key_alias` and `keystore_password_file` from `local.json`, or from
   `PORT_KEYSTORE`, `PORT_KEY_ALIAS`, `PORT_KEYSTORE_PASSWORD` / `PORT_KEYSTORE_PASSWORD_FILE`.)
3. **Publish a GitHub release** for the tag with the APK attached (without the pre-release flag). Ensure
   **Settings → Actions → General → Workflow permissions** is set to **Read and write** so
   `.github/workflows/update-manifest.yml` generates and attaches `update.json` automatically.

## Checks

```bash
python ext/android-port-launcher/tests/run_tests.py
python -m unittest tests.test_touch_controls tests.test_ui_touch_input tests.test_weapon_gestures tests.test_text_dialog tests.test_pause_hold tests.test_contextual_touch
python ext/android-win32-d3d9-host/tools/check_host_generic.py --dir ext/android-port-native-libs/dxvk --word arkham --word batman --word bmgame
```

## Repository layout

| Path | Contents |
| --- | --- |
| `android/game` | Arkham City host layer: `port_game.h`, `game.c`, UE3 object reader (`ac_objects.c`), function wraps (`build.json`) and generated PE tables |
| `android/app` | Game activity, contextual touch controls, `ArkhamConfig`, `GameSettings`, manifest and icons |
| `android/port.json` | Launcher specification (renderers, groups, options, languages, licenses, credits) |
| `android/steam` | Fake Steam shim (`tools/gen_steam.py`) |
| `ext/android-win32-d3d9-host` | Forked shared Win32 / D3D9 / DirectInput / DirectSound / postfx (FSR1, SGSR1) / ASTC sidecar host (git submodule) |
| `ext/android-port-native-libs` | Forked DXVK (Android WSI + Mali overlays + LSE atomics), Mesa Turnip, vkd3d-shader, OpenAL Soft and Oboe (git submodule) |
| `ext/android-port-launcher` | Forked launcher base with Spanish support, collapsible groups, gamepad focus and upstream credits (git submodule) |
| `ext/android-port-build` | Forked native & APK builder with `--hot-o3`, `--symbol-ordering-file` and license packaging (git submodule) |
| `ext/android-port-app` | Shared game activity helpers (crash journal, ZIP mount, FPS overlay, system info; git submodule) |
| `ext/x86-recomp-lifter` | x86-to-C lifter on pcrecomp and whole-program passes (git submodule) |
| `config` | Pinned original inputs, module list, `warm_functions.txt` and `hot_symbols.txt` |
| `docs` | Analysis guide (`ANALYSIS.md`), Mali DXVK notes (`DXVK_MALI.md`), touch controls (`TOUCH_CONTROLS.md`) |
| `tools` | Analysis helpers, lift driver (`lift_arkham.py`), ASTC sidecar tools (`extract_dxt.py`, `transcode_astc.py`), launcher art and Steam generators |
| `tests` | Host, touch-control and device tests |

## License and credits

This port is licensed under the GNU General Public License, version 3 or (at your option) any later version; see
[LICENSE](LICENSE).

- **Original Batman: Arkham City Android port:** Special thanks to
  [Plastiquewind](https://github.com/Plastiquewind/BatmanArkhamCityRecomp) for creating the original static
  recompilation and Android port that this fork is built upon.
- **Recompilation & launcher foundation:** Built on [phys-winner](https://github.com/phys-winner)'s
  [Unreal Tournament 3 port](https://github.com/phys-winner/pc_decomp_ut3) (GPL-3.0), whose compatibility host
  derives from their Heroes of Might and Magic V and The Void ports, and uses their launcher base. Many thanks to
  phys-winner (also author of the [BioShock port](https://github.com/phys-winner/pc_decomp_bs1)) for the architecture
  and inspiration.
- **Third-party components:** Keep their own licenses, listed with full notices in
  [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md), including pcrecomp (MIT), MojoShader (zlib), AMD FidelityFX
  FSR 1.0 (MIT), Qualcomm Snapdragon GSR 1.0 (BSD-3-Clause), dlmalloc, DXVK, vkd3d-shader, OpenAL Soft, Oboe,
  libadrenotools and Mesa Turnip.
