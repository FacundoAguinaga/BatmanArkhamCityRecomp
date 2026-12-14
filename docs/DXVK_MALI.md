# Experimental Vulkan (DXVK) Support on Stock ARM Mali / Immortalis GPUs

## Overview

The `dxvk-mali` renderer mode enables **DXVK 2.4.1 (D3D9 → Vulkan)** directly on the **stock system Vulkan driver** of ARM Mali and Immortalis GPUs—without requiring root, custom Vulkan drivers (such as PanVK), or Adrenotools.

Rather than shipping a separate driver, this mode adds a **runtime-gated compatibility layer** inside DXVK and the D3D9 host bridge that emulates or relaxes the Vulkan features missing from ARM's stock Mali Vulkan driver while reusing the port's pre-transcoded **ASTC texture sidecar** (`PortTextures/textures.aktx`).

## Supported GPUs & Requirements

This implementation is **not** specific to a single SoC or GPU model. It applies to any ARM Mali / Immortalis device that meets the following criteria (verified automatically by the launcher's `Probe` and `Renderers` checks):

- **GPU:** ARM **Mali** or **Immortalis** (Valhall and 5th Gen architectures, e.g., Mali-G57, G68, G77, G78, G610, G710, G615, G715, G720, G925, and Immortalis-G715/G720/G925 across MediaTek Dimensity, Google Tensor, Exynos with Mali, etc.).
- **OS & Driver:** Android 11+ (`minSdk 30`) with a stock **Vulkan 1.3** driver.
- **ASTC Texture Sidecar:** `PortTextures/textures.aktx` (ASTC family) must be present in the game folder. If missing, the launcher disables `dxvk-mali` to avoid excessive RGBA8 VRAM usage.
- **Opt-in Experimental Mode:** `dxvk-mali` is never auto-selected as the default renderer; users choose it manually in the launcher so OpenGL ES remains the safe default.

### Where It Does Not Apply
- Older Mali GPUs or drivers stuck on **Vulkan 1.1** (e.g., older Bifrost devices such as Mali-G52/G71/G72): automatically blocked by the launcher, keeping OpenGL ES.
- If a newer Mali driver natively supports a relaxed feature (e.g., `VK_EXT_robustness2` or `fillModeNonSolid`), DXVK uses the native path automatically and only emulates what the driver lacks.

## Key Technical Changes

### 1. Stock Mali Vulkan Compatibility (DXVK Overlays)
- **Optional `VK_EXT_robustness2` / `nullDescriptor`:** When unavailable, DXVK binds zero-filled dummy buffers/images (`DxvkUnboundResources`) for unbound descriptors and unbound vertex buffer slots (`updateVertexBufferBindings`), preventing null-handle crashes on Mali stock drivers.
- **Optional non-critical features:** Runtime-gated relaxation of `fillModeNonSolid`, `shaderClipDistance`, `shaderCullDistance`, and `multiViewport`.
- **DXT → ASTC Virtualization:** On BC-less drivers, DXT1/3/5 textures start directly in `VK_FORMAT_ASTC_6x6_UNORM_BLOCK` and promote matching mip prefixes from `PortTextures/textures.aktx` via host callbacks (v3), clamping sample views to uploaded mip prefixes. Textures that miss the sidecar fall back to an optimized direct 32-bit fixed-point CPU DXT→RGBA8 decode (`virtual_dxt.inc`).

### 2. CPU, Memory & Scheduling Optimizations
- **ADPF v2 on DXVK Present:** Reports actual CPU + GPU work durations and DXVK worker thread TIDs to Android's Performance Hint API (PowerHAL) for proper DVFS scaling.
- **ARMv8.2-a LSE Atomics:** Compiled DXVK with `-march=armv8.2-a`, eliminating out-of-line `__aarch64_ldadd*_acq_rel` atomic helper overhead.
- **COM Bridge & Host Fast Paths:**
  - Direct hot-slot dispatch in `bridge.cpp` and `d3d9_dxvk.c` with active `IDirect3DDevice9` caching and O(1) `void_dxvk_unwrap_guest` class validation.
  - Guest-side redundant D3D9 state/resource bind filter (`SetRenderState`, `SetSamplerState`, `SetTexture`, `SetVertexDeclaration`, `SetVertexShader`, `SetPixelShader`, `SetIndices`, `SetStreamSource`), eliminating ~58–60% of native DXVK calls per frame.
  - Asymmetric `SYS_membarrier`-based render-thread lock (zero atomics/barriers on the uncontended render thread, automatic fallback to futex if unavailable).
  - Cooperative `VOID_DXVK_QUERY_WAIT_US=50` default for pending `FLUSH` queries on `dxvk-mali` to avoid busy-wait spinning during GPU-bound scenes.
  - Merged top 400 DXVK-profiled lifted functions into `config/warm_functions.txt` and `config/hot_symbols.txt` for per-site inline caches, code locality, and `--hot-o3` compilation.

## Measured Reference Results (Mali-G615 MC2, Dimensity 7300 Ultra, Android 16, r44p1)

- **1280×720 (Low preset, Wonder Tower benchmark):**
  - `dxvk-mali`: **32–59 fps** (45–59 fps in standard scenes; 32 fps in the heaviest 1,060-draw GPU-bound scene) — **+19% to +66% faster than OpenGL ES** (`20.8–46.8 fps` at the same 720p resolution).
  - Memory: **~1.86 GB PSS / ~926 MB Graphics** (lower total PSS than OpenGL ES's ~1.91 GB PSS).
- **1280×720 (Medium preset + FSR 1.0):** verified stable in real gameplay & benchmark (~29 fps avg, 46 fps max).
