"""Copies the game's PhysX / APEX / CUDA runtime DLLs from Binaries/Win32 into game_pc/physx/, each rebased to a
base of its own (game_pc/physx/ in this repository, gitignored): they all prefer 0x10000000 (as nvtt.dll does), and a lifted DLL has to sit where it was lifted.
The relocations are applied to the file's bytes (see below) and the new ImageBase written.

usage: python tools/rebase_dlls.py
"""
import os
import struct

import pefile

import local_paths

SRC = str(local_paths.game_dir() / 'Binaries' / 'Win32')
OUT = str(local_paths.unpacked_exe().parent / 'physx')
BASES = {                      # in the order they are loaded (the loader first)
    'PhysXLoader.dll': 0x11000000,
    'PhysXCore.dll': 0x11100000,
    'PhysXCooking.dll': 0x11500000,
    'PhysXDevice.dll': 0x11600000,
    'PhysXExtensions.dll': 0x11700000,
    'cudart32_30_9.dll': 0x11800000,
    'ApexFramework_x86.dll': 0x11900000,
    'APEX_Clothing_x86.dll': 0x11B00000,
    'APEX_Destructible_x86.dll': 0x11D00000,
}
os.makedirs(OUT, exist_ok=True)
prev_end = 0
for name, base in BASES.items():
    # pefile's relocate_image also rewrote the import name table (cudart's first entry became a VA), so the
    # relocations are applied here on the file's bytes: each HIGHLOW target + delta, then ImageBase.
    raw = bytearray(open(os.path.join(SRC, name), 'rb').read())
    pe = pefile.PE(data=bytes(raw), fast_load=True)
    size = pe.OPTIONAL_HEADER.SizeOfImage
    assert base >= prev_end, f'{name} overlaps the one before it'
    prev_end = base + size
    delta = (base - pe.OPTIONAL_HEADER.ImageBase) & 0xFFFFFFFF
    rd = pe.OPTIONAL_HEADER.DATA_DIRECTORY[5]
    pos, end, count = rd.VirtualAddress, rd.VirtualAddress + rd.Size, 0
    while pos < end:
        page, block = struct.unpack_from('<II', raw, pe.get_offset_from_rva(pos))
        if not block:
            break
        for k in range(8, block, 2):
            (e,) = struct.unpack_from('<H', raw, pe.get_offset_from_rva(pos + k))
            if e >> 12 == 3:                           # IMAGE_REL_BASED_HIGHLOW
                off = pe.get_offset_from_rva(page + (e & 0xFFF))
                (v,) = struct.unpack_from('<I', raw, off)
                struct.pack_into('<I', raw, off, (v + delta) & 0xFFFFFFFF)
                count += 1
            elif e >> 12 not in (0,):
                raise SystemExit(f'{name}: relocation type {e >> 12}')
        pos += block
    struct.pack_into('<I', raw, pe.OPTIONAL_HEADER.get_file_offset() + 28, base)   # OptionalHeader.ImageBase
    open(os.path.join(OUT, name), 'wb').write(raw)
    print(f'{name}: 0x{base:08X}-0x{base + size:08X}, {count} relocations')
