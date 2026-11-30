"""Writes config/modules.json and config/inputs.json for Batman: Arkham City GOTY (Steam): the SteamStub-unpacked
BatmanAC.exe (local_paths.unpacked_exe()), the VC9 runtime from WinSxS, and the game's own DLLs the lifted
code runs: NVIDIA Texture Tools, PhysX 2.8 with APEX and the CUDA runtime PhysXCore imports. Each gets a base of its
own (several prefer 0x10000000); the hashes are of the original files. Steam is answered by the host, not lifted.

usage: python tools/make_config.py
"""
import hashlib
import json
from pathlib import Path

import pefile

import local_paths

ROOT = local_paths.ROOT
GAME = local_paths.game_dir()
WINSXS = local_paths.vc90_dir()
UNPACKED = local_paths.unpacked_exe()
MODULES = [
    # name, file, path below the game folder or absolute source, base, exe
    ("batman", "BatmanAC.exe", UNPACKED, 0x00400000, True),
    ("msvcr90", "msvcr90.dll", WINSXS / "msvcr90.dll", 0x78520000, False),
    ("msvcp90", "msvcp90.dll", WINSXS / "msvcp90.dll", 0x78480000, False),
    ("nvtt", "nvtt.dll", "Binaries/Win32/nvtt.dll", 0x10000000, False),
    ("physxloader", "PhysXLoader.dll", "Binaries/Win32/PhysXLoader.dll", 0x11000000, False),
    ("physxcore", "PhysXCore.dll", "Binaries/Win32/PhysXCore.dll", 0x11100000, False),
    ("physxcooking", "PhysXCooking.dll", "Binaries/Win32/PhysXCooking.dll", 0x11500000, False),
    ("physxdevice", "PhysXDevice.dll", "Binaries/Win32/PhysXDevice.dll", 0x11600000, False),
    ("physxextensions", "PhysXExtensions.dll", "Binaries/Win32/PhysXExtensions.dll", 0x11700000, False),
    ("cudart", "cudart32_30_9.dll", "Binaries/Win32/cudart32_30_9.dll", 0x11800000, False),
    ("apexframework", "ApexFramework_x86.dll", "Binaries/Win32/ApexFramework_x86.dll", 0x11900000, False),
    ("apexclothing", "APEX_Clothing_x86.dll", "Binaries/Win32/APEX_Clothing_x86.dll", 0x11B00000, False),
    ("apexdestructible", "APEX_Destructible_x86.dll", "Binaries/Win32/APEX_Destructible_x86.dll", 0x11D00000, False),
]

modules, inputs, spans = [], [], []
for name, file, where, base, exe in MODULES:
    source = where if isinstance(where, Path) else GAME / where
    raw = source.read_bytes()
    pe = pefile.PE(data=raw, fast_load=True)
    size = pe.OPTIONAL_HEADER.SizeOfImage
    spans.append((base, base + size, file))
    row = {"name": name, "file": file, "sha256": hashlib.sha256(raw).hexdigest(), "base": hex(base), "exe": exe}
    if isinstance(where, Path):
        row["path"] = file
        row["source"] = "unpacked" if where == UNPACKED else "vc90/" + file
    else:
        row["path"] = where
    modules.append(row)
    inputs.append({"path": row["path"], "size": len(raw), "sha256": row["sha256"], "machine": hex(pe.FILE_HEADER.Machine),
                   "image_base": hex(pe.OPTIONAL_HEADER.ImageBase),
                   "entry_point": hex(pe.OPTIONAL_HEADER.ImageBase + pe.OPTIONAL_HEADER.AddressOfEntryPoint),
                   "image_size": size})
    print(f"{name:18s} {file:28s} {base:#010x} {size:#9x}")
spans.sort()
for (a, b, f), (c, d, g) in zip(spans, spans[1:]):
    assert b <= c, f"{f} overlaps {g}"
(ROOT / "config/modules.json").write_text(json.dumps({"modules": modules}, indent=1) + "\n")
(ROOT / "config/inputs.json").write_text(json.dumps({"schema_version": 1,
                                                     "main_module": "Binaries/Win32/BatmanAC.exe",
                                                     "modules": inputs}, indent=1) + "\n")
