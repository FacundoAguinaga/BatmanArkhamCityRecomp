# Third-party notices

This port is based on phys-winner's Unreal Tournament 3 port
(<https://github.com/phys-winner/pc_decomp_ut3>, GPL-3.0-or-later). Its Win32/D3D9
compatibility host in `ext/android-win32-d3d9-host/host` and the private ARM64 runtime come from
phys-winner's Heroes V port, itself based on their The Void port. That project's
authored port code is GPL-3.0-or-later; its license
and original notices are retained in `ext/android-win32-d3d9-host/reference/homm5/`. Upstream-derived portions
retain the terms described below. Exact source and copied-file hashes are recorded
in `dependencies-host.json`; the lifter has its separate dependency records.

| Component | Revision/version | License | Retained notice |
| --- | --- | --- | --- |
| pcrecomp runtime and lifting components | `904ac3129d0c9d05efbeec19a1dce6abbe7f5d26` | MIT | `ext/x86-recomp-lifter/reference/pcrecomp/LICENSE` |
| MojoShader, including marked local shader-compatibility extensions | `cf2661bcb55d9a8732e86f79922592d7efdf5383` | Zlib | `ext/android-win32-d3d9-host/reference/mojoshader/LICENSE.txt` |
| dlmalloc | 2.8.6, relicensed 2023 | MIT-0 | Notice at the beginning of `ext/android-win32-d3d9-host/reference/dlmalloc/malloc.c` |
| Adapted x87 sliding-window algorithm by sistemas3cecasem | NFSU2 revision `62a1d3a17fc7619b9d32df182b4b47d1a4f2e959` | MIT | Original patch and attribution in `ext/android-win32-d3d9-host/reference/homm5/x87-attribution/` |

MojoShader's copied sources already contain the H5/The Void port's marked local
extensions, and this port adds marked changes for TEXKILL with a partial write
mask or a constant register, as vkd3d-shader writes it. They are an altered
source snapshot and must not be represented as an unmodified upstream release. The port (first
for Unreal Tournament 3, now for Batman: Arkham City) removes the H5-specific guest-address
overrides and uses the same general Win32 and graphics mechanisms.

The D3D9 fallback texture decoder is part of the copied compatibility host. Android system libraries,
the NDK, Java, Python and installed Python packages are separate development/runtime
dependencies with their own notices.

Batman: Arkham City Game of the Year Edition's executable files, DLLs and game data
remain the property of their respective rights holders (Warner Bros. Entertainment,
DC Comics, Rocksteady Studios and the makers of the middleware they include, among
them NVIDIA for PhysX, APEX and the CUDA runtime, Audiokinetic for Wwise, CRI
Middleware for CRI Movie and Scaleform for Scaleform GFx). These notices do not grant
rights to them. The repository and the APK carry none of the game's assets: the
builder reads the user's own Steam installation, `libarkham.so` holds native code
statically translated from BatmanAC.exe and the DLLs it loads, and the game data comes
from the player. The launcher's icon and backdrop are taken from that installation at
build time (`ext/android-port-build/tools/build_apk.py`, `tools/launcher_art.py`) and are not in the repository.

The launcher in `ext/android-port-launcher` is phys-winner's launcher base, shared with
their other ports and part of this port under its license.

## Microsoft Visual C++ 2008 runtime

The game imports the Visual C++ 2008 runtime. `msvcr90.dll` and `msvcp90.dll`,
version 9.0.30729.9635 from the build machine's `C:\Windows\WinSxS`, are statically
translated like the game's own modules, and their PE images are linked into
`libarkham.so` as data. They are Microsoft's redistributable runtime files,
© Microsoft Corporation, distributed under the terms of the Microsoft Visual C++ 2008
Redistributable Package.

## Native audio runtime

The ARM64 native audio dependency is OpenAL Soft 1.25.2, using Oboe 1.11.0 for physical AAudio output, with
OpenAL Soft's EAX extension enabled. `ext/android-port-native-libs/tools/fetch_sources.py` downloads the upstream release archives (pinned by
SHA-256 in `ext/android-port-native-libs/dependencies-sources.json`) into `ext/android-port-native-libs/build/src/`, and `ext/android-port-native-libs/tools/build_native_audio.py` builds them, unmodified,
with the Android NDK and the CMake options recorded in `ext/android-port-native-libs/dependencies-audio.json`. The NDK's own
`libc++_shared.so` is shipped next to it. The repository holds no audio binaries or sources.

| Component | Revision/version | License | Notice shipped in the APK |
| --- | --- | --- | --- |
| OpenAL Soft | 1.25.2, `b2c48f7718ef3fcf67921a8b6534c4914e328970` | LGPL-2.0-or-later | `OpenAL-COPYING.txt` (its `COPYING`) |
| Oboe | 1.11.0, `b115f47593969fd67a21e9f63640ffef749b5067` | Apache-2.0 | `Oboe-LICENSE.txt` |
| LLVM libc++ shared runtime | Android NDK 27.2.12479018 | Apache-2.0 with LLVM exceptions and included notices | `LLVM-NDK-NOTICE.txt` |
| fmt bundled with OpenAL Soft | 11.2.0 | MIT | `fmt-LICENSE.txt` |
| Microsoft GSL bundled with OpenAL Soft | Snapshot in the OpenAL source tree | MIT | `GSL-LICENSE.txt` |
| PFFFT bundled with OpenAL Soft | Snapshot in the OpenAL source tree | BSD-style terms, including FFTPACK attribution | `OpenAL-PFFFT-LICENSE.txt` |

`libopenal.so` is LGPL: its complete corresponding source is the upstream release named above, and the exact build
recipe is `ext/android-port-native-libs/tools/build_native_audio.py` with `ext/android-port-native-libs/dependencies-audio.json`. The notices are staged in
`ext/android-port-native-libs/build/native-audio/licenses/` and packaged into the APK.

## Alternative native DXVK renderer

DXVK Native 2.4.1, revision `0cf05780abd7250c2cd713b7749cf32180157cf5`
(<https://github.com/doitsujin/dxvk>), is built by `ext/android-port-native-libs/tools/build_dxvk.py` from that revision (fetched by
`ext/android-port-native-libs/tools/fetch_sources.py`; every upstream source file is checked against `ext/android-port-native-libs/dependencies-dxvk.json`) with the overlays
in that tool. The repository keeps DXVK's zlib/libpng license `ext/android-port-native-libs/reference/dxvk/LICENSE` and the headers the port's
bridge compiles against (`ext/android-port-native-libs/reference/dxvk/include/native`, the Vulkan C headers); bundled native DirectX headers
retain their LGPL and MinGW-w64 notices, including `ext/android-port-native-libs/reference/dxvk/include/native/directx/COPYING.MinGW-w64.txt`.
The Android WSI derives from phys-winner's Frostpunk port. The game-specific x86 COM boundary and Android build
overlays are in `ext/android-port-native-libs/dxvk/`, `ext/android-win32-d3d9-host/host/d3d9_dxvk.c`, and `ext/android-port-native-libs/tools/build_dxvk.py`. The native D3D9 DSO is
loaded dynamically and shares the NDK libc++ runtime. The APK includes these license notices.

## Turnip and adrenotools

| Component | Revision/version | License | Notice |
| --- | --- | --- | --- |
| Mesa Turnip Vulkan driver (freedreno), built from source | Mesa 27.0.0-devel, `c5ef4bdfabf2e1a76d5e41ab8e5d75ddbc121275` | MIT for Mesa's core; other licenses for some files, see Mesa's `docs/license.rst` | Mesa's `docs/license.rst`, shipped in the APK |
| libadrenotools | `8fae8ce254dfc1344527e05301e43f37dea2df80` | BSD-2-Clause | `ext/android-port-native-libs/reference/adrenotools/LICENSE` |
| linkernsbypass (bundled with libadrenotools) | `aa3975893d83ef1bc84c321ec60c65fbf1287887` | BSD-2-Clause | `ext/android-port-native-libs/reference/adrenotools/lib/linkernsbypass/LICENSE` |

`ext/android-port-native-libs/tools/fetch_sources.py` checks Mesa out at the commit above into `ext/android-port-native-libs/build/src/mesa`; `ext/android-port-native-libs/tools/build_turnip.py` builds
Turnip from it, unmodified, with meson and the NDK (the options are in that tool), builds libadrenotools and its
hooks from the sources above, and packages the driver as `libport_turnip.so`. A Turnip driver the player chooses
in the launcher is the player's own file and is not distributed with the port.

## AMD FidelityFX

FSR1 EASU/RCAS use AMD's scalar kernels, adapted to Shader Model 3 with individual texture
samples and float constants. Source: <https://github.com/GPUOpen-Effects/FidelityFX-FSR> at
`a21ffb8f6c13233ba336352bdff293894c706575`, MIT licence in `ext/android-win32-d3d9-host/reference/fsr1/FSR1-MIT.txt`,
included in the APK.

## Qualcomm Snapdragon Game Super Resolution

The optional SGSR1 upscaler uses Qualcomm's spatial kernel (12-tap Lanczos-like scaling with
adaptive sharpening), reworked in neighbor-explicit form as Shader Model 3 assembly by
tools/build_sgsr1_shader.py in the host. Source: https://github.com/SnapdragonGameStudios/snapdragon-gsr
sgsr/v1, BSD 3-clause licence in ext/android-win32-d3d9-host/reference/sgsr1/SGSR1-BSD3.txt,
included in the APK.

## HLSL compiler (vkd3d-shader)

Shaders that no cache holds, such as the materials of mods, are compiled on the device by
vkd3d-shader 2.1 (https://gitlab.winehq.org/wine/vkd3d, release tarball
https://dl.winehq.org/vkd3d/source/vkd3d-2.1.tar.xz), LGPL-2.1-or-later, copyright the
authors listed in `ext/android-port-native-libs/reference/vkd3d/AUTHORS`; the licence is `ext/android-port-native-libs/reference/vkd3d/COPYING`.
`libarkham.so` links it statically. `ext/android-port-native-libs/reference/vkd3d` holds the complete source it is built
from: the release's shader-compiler subset, parsers generated with GNU Bison 3.8.2 and
flex 2.6.4, a hand-written `config.h` and a stub for the unused SPIR-V backend.
`hlsl_codegen.c` and `hlsl.c` carry dated modifications marked "UT3 port" (bounded
folding loops, one walk for the expression folds, no unconditional trace). Every file is
hash-pinned in `ext/android-port-native-libs/dependencies-vkd3d.json`, and `ext/android-port-native-libs/tools/build_vkd3d.py` rebuilds the library
from it, so a changed vkd3d-shader can be built and linked in its place. The licence and
the authors list are included in the APK's third-party components page.
