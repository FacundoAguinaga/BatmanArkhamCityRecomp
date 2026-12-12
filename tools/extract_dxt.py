"""Extract every DXT mip of every Texture2D for offline ASTC transcoding.

    python3 tools/extract_dxt.py OUT_DIR [--limit N] [--only-pkg NAME]

Walks BmGame/CookedPCConsole/*.upk (plus the four .tfc), parses each
Texture2D export's full mip chain (inline and separate-file bulks), decodes
every DXT1/3/5 mip to PNG and writes manifest.jsonl with the content-key
inputs the host pack lookup uses.

Layout notes (analysis/staging/ASTC-UPK-SPEC.md, all verified against the
game): Texture2D serial = property stream, then largest-first mip records,
then a 20-byte trailer. Inline record = 16-byte bulk header, ElementCount
raw bytes, then SizeX/SizeY. Separate record (flags 0x11) = 24 bytes with
SizeX/SizeY at +16/+20 and the payload LZO-compressed in a .tfc.
"""
import io
import json
import struct
import sys
import zlib
from pathlib import Path

from upk_reader import Reader, lzo1x
import local_paths

TAG = 0x9E2A83C1
TFC_NAMES = ("Textures.tfc", "Normals.tfc", "CharTextures.tfc", "Lighting.tfc")

# CRC-32C (Castagnoli), reflected, table-driven.
_CRC32C_POLY = 0x82F63B78
_CRC32C_TABLE = []
for _i in range(256):
    _c = _i
    for _ in range(8):
        _c = (_c >> 1) ^ _CRC32C_POLY if _c & 1 else _c >> 1
    _CRC32C_TABLE.append(_c)


def crc32c(data, crc=0):
    c = crc ^ 0xFFFFFFFF
    for b in data:
        c = _CRC32C_TABLE[(c ^ b) & 0xFF] ^ (c >> 8)
    return c ^ 0xFFFFFFFF


def content_key(fourcc, w, h, raw):
    """64-bit sidecar key; the host C must compute this identically."""
    lo = zlib.crc32(raw) & 0xFFFFFFFF
    hi = crc32c(raw) & 0xFFFFFFFF
    meta = ((fourcc & 0xFFFFFFFF) << 32) ^ ((w & 0xFFFF) << 16) ^ (h & 0xFFFF)
    return ((lo | (hi << 32)) ^ ((meta * 0x9E3779B185EBCA87) & 0xFFFFFFFFFFFFFFFF)) & 0xFFFFFFFFFFFFFFFF


def mip_slot(w, h, size):
    blocks = max(1, w // 4) * max(1, h // 4)
    return {blocks * 8: "DXT1", blocks * 16: "DXT5",
            w * h * 4: "RGBA"}.get(size)


class Package:
    """A decompressed package exposing names and Texture2D export slices."""

    def __init__(self, path, raw):
        self.path = path
        r = Reader(raw, 0)
        if r.u32() != TAG:
            raise ValueError(f"{path.name}: no Unreal package")
        if r.u32() & 0xFFFF != 805:
            raise ValueError(f"{path.name}: not Arkham City v805")
        r.i32(); r.fstring(); r.u32()
        name_count, name_offset = r.i32(), r.i32()
        export_count, export_offset = r.i32(), r.i32()
        import_count, import_offset = r.i32(), r.i32()
        r.i32()
        r.p += 16 + 16
        generations = r.i32(); r.p += 12 * generations
        r.i32(); r.i32()
        flags = r.u32()
        chunks = [(r.i32(), r.i32(), r.i32(), r.i32()) for _ in range(r.i32())]
        if chunks:
            if not flags & 2:
                raise ValueError(f"{path.name}: compression {flags:#x}, expected LZO")
            data = bytearray(max(u + s for u, s, _, _ in chunks))
            data[:chunks[0][0]] = raw[:chunks[0][0]]
            for offset, size, packed_offset, _ in chunks:
                data[offset:offset + size] = chunked(raw, packed_offset)
            raw = bytes(data)
        r = Reader(raw, name_offset)
        self.names = []
        for _ in range(name_count):
            self.names.append(r.fstring()); r.u64()
        r.p = import_offset
        imports = []
        for _ in range(import_count):
            r.p += 8; cls = r.i32(); r.p += 8; name = r.i32(); r.i32()
            imports.append((self.names[cls], self.names[name]))
        self.textures = []  # (export_name, serial_offset, serial_bytes)
        r.p = export_offset
        for _ in range(export_count):
            cls = r.i32(); r.p += 8
            name, number = r.i32(), r.i32()
            r.i32(); r.u64(); r.i32()
            size, offset = r.i32(), r.i32()
            r.u32()
            count = r.i32(); r.p += 4 * count
            r.p += 16; r.u32()
            kind = imports[-cls - 1][1] if cls < 0 else "?"
            if kind == "Texture2D" and number == 0:
                self.textures.append((self.names[name], offset, raw[offset:offset + size]))
        try:
            self.fmt_idx = self.names.index("Format")
            self.tc_idx = self.names.index("CompressionSettings")
            self.lod_idx = self.names.index("LODGroup")
        except ValueError:
            self.fmt_idx = self.tc_idx = self.lod_idx = -1


def chunked(raw, pos):
    c = Reader(raw, pos)
    if c.u32() != TAG:
        raise ValueError("compressed chunk without its tag")
    c.i32(); c.i32(); total = c.i32()
    blocks, remaining = [], total
    while remaining > 0:
        packed, size = c.i32(), c.i32()
        blocks.append((packed, size)); remaining -= size
    out, at = bytearray(), c.p
    for packed, size in blocks:
        try:
            out += lzo1x(raw[at:at + packed], size)
        except (ValueError, IndexError):
            raise ValueError("truncated LZO stream")
        at += packed
    return bytes(out)


def prop_fname(serial, names, prop_idx, limit=512):
    """FName value of a property: name index at q, 8-byte FName at q+16.

    Step 1: the property stream is not 4-aligned in absolute terms, so a
    step-4 scan misses most records (only Format at +40 happened to align).
    """
    if prop_idx < 0:
        return None
    for q in range(0, min(limit, len(serial) - 24)):
        if struct.unpack_from("<I", serial, q)[0] != prop_idx:
            continue
        idx = struct.unpack_from("<I", serial, q + 16)[0]
        if 0 <= idx < len(names):
            return names[idx]
    return None


def parse_chain(names, serial, serial_offset, tfcs):
    """All mip records of one Texture2D serial; None when unparseable.

    Headers are contiguous from an arbitrary (unaligned) start, so scan
    with step 1 and keep the best parse (most mips, then largest first
    mip): a suffix of the true chain also parses, and must not win.
    Two passes: strict (inline offsets must match) then relaxed.
    Returns (mips, normal_tfc) where normal_tfc is True when the largest
    mip came from Normals.tfc (the cooker's authoritative normal signal).
    """
    end = len(serial) - 20
    if end <= 0:
        return None
    best = None
    for strict in (True, False):
        for start in range(0, min(2048, end - 24)):
            flags, elem = struct.unpack_from("<II", serial, start)
            if flags not in (0, 0x11) or not (8 <= elem <= 16 * 1024 * 1024):
                continue
            mips, p, level, ok = [], start, 0, True
            while p < end:
                if p + 24 > len(serial):
                    ok = False; break
                flags, elem, packed, off = struct.unpack_from("<IIII", serial, p)
                if elem > 16 * 1024 * 1024 or level > 16:
                    ok = False; break
                from_normals = False
                if flags == 0:
                    if packed != elem or p + 16 + elem + 8 > len(serial):
                        ok = False; break
                    w, h = struct.unpack_from("<ii", serial, p + 16 + elem)
                    data = serial[p + 16:p + 16 + elem]
                    # Inline offset validation (decompressed-image coordinates).
                    if strict and off != serial_offset + p + 16:
                        ok = False; break
                    p += 16 + elem + 8
                elif flags == 0x11:
                    if not (0 < packed <= elem + 64):
                        ok = False; break
                    w, h = struct.unpack_from("<ii", serial, p + 16)
                    data, from_normals = read_tfc(tfcs, off, packed, elem)
                    if data is None:
                        ok = False; break
                    p += 24
                else:
                    ok = False; break
                if not (4 <= w <= 8192 and 4 <= h <= 8192):
                    ok = False; break
                if mip_slot(w, h, elem) is None:
                    ok = False; break
                if mips and (w > mips[-1][0] or h > mips[-1][1]):
                    ok = False; break
                mips.append((w, h, elem, data))
                if level == 0:
                    first_from_normals = from_normals
                level += 1
            if ok and p == end and mips:
                score = (len(mips), mips[0][0] * mips[0][1])
                if best is None or score > best[0]:
                    best = (score, mips, first_from_normals if mips else False)
        if best is not None:
            return best[1], best[2]
    return None


def read_tfc(tfcs, off, packed, elem):
    """Decompressed bulk, plus whether it came from Normals.tfc."""
    for name, size, handle in tfcs:
        if off + packed > size:
            continue
        try:
            handle.seek(off)
            data = chunked(handle.read(packed), 0)
        except (ValueError, OSError):
            continue
        if len(data) == elem:
            return data, name == "Normals.tfc"
    return None, False


def dds_wrap(kind, w, h, size, data):
    header = struct.pack("<4sIIIIIII44xII4sIIIII", b"DDS ", 124, 0x81007,
                         h, w, size, 0, 1, 32, 4, kind.encode(),
                         0, 0, 0, 0, 0) + struct.pack("<IIIII", 0x1000, 0, 0, 0, 0)
    return header + data


def main():
    from PIL import Image
    out = Path(sys.argv[1])
    limit = int(sys.argv[sys.argv.index("--limit") + 1]) if "--limit" in sys.argv else 0
    only = sys.argv[sys.argv.index("--only-pkg") + 1] if "--only-pkg" in sys.argv else None
    shard = sys.argv[sys.argv.index("--shard") + 1] if "--shard" in sys.argv else None
    if shard:
        si, sn = (int(v) for v in shard.split("/"))
    cooked = local_paths.game_dir() / "BmGame/CookedPCConsole"
    tfcs = []
    for name in TFC_NAMES:
        p = cooked / name
        if p.is_file():
            tfcs.append((name, p.stat().st_size, open(p, "rb")))
    (out / "png").mkdir(parents=True, exist_ok=True)
    manifest_path = out / "manifest.jsonl"
    done_pkgs, seen = set(), {}
    if manifest_path.is_file():
        # Resume: keep finished packages and the dedup table.
        with open(manifest_path) as f:
            for line in f:
                try:
                    m = json.loads(line)
                except ValueError:
                    continue
                done_pkgs.add(m["pkg"])
                seen.setdefault(m["sha"], (m["png"], m["trans"]))
    manifest = open(manifest_path, "a")
    stats = {"pkgs": 0, "tex": 0, "mips": 0, "pngs": 0,
             "skipped_fmt": 0, "skipped_ui": 0, "skipped_chain": 0, "skipped_small": 0}
    n = 0
    paths = sorted(cooked.glob("*.upk"))
    if shard:
        paths = paths[si::sn]
    for path in paths:
        if only and path.name != only:
            continue
        if path.name in done_pkgs:
            continue
        try:
            pkg = Package(path, path.read_bytes())
        except ValueError as e:
            print(f"skip {path.name}: {e}", flush=True)
            continue
        stats["pkgs"] += 1
        for tex_name, serial_offset, serial in pkg.textures:
            fmt = prop_fname(serial, pkg.names, pkg.fmt_idx)
            if fmt not in ("PF_DXT1", "PF_DXT3", "PF_DXT5"):
                stats["skipped_fmt"] += 1
                continue
            if prop_fname(serial, pkg.names, pkg.lod_idx) == "TEXTUREGROUP_UI":
                stats["skipped_ui"] += 1
                continue
            tc = prop_fname(serial, pkg.names, pkg.tc_idx) or ""
            normal = tc in ("TC_Normalmap", "TC_NormalmapAlpha")
            chain = parse_chain(pkg.names, serial, serial_offset, tfcs)
            if not chain:
                stats["skipped_chain"] += 1
                continue
            mips, from_normals = chain
            if from_normals or tex_name.endswith("_N"):
                normal = True
            stats["tex"] += 1
            fourcc = struct.unpack("<I", fmt[3:].encode())[0]
            for level, (w, h, elem, data) in enumerate(mips):
                stats["mips"] += 1
                if w < 8 or h < 8:
                    stats["skipped_small"] += 1
                    continue
                digest = __import__("hashlib").sha256(data).hexdigest()
                key = content_key(fourcc, w, h, data)
                if digest in seen:
                    png_id, trans = seen[digest]
                else:
                    kind = mip_slot(w, h, elem)
                    try:
                        img = Image.open(io.BytesIO(dds_wrap(kind, w, h, elem, data))).convert("RGBA")
                    except Exception:
                        stats["decode_fail"] = stats.get("decode_fail", 0) + 1
                        continue
                    png_id = f"{digest}.png"
                    img.save(out / "png" / png_id, compress_level=1)
                    trans = "astc4x4" if normal else "astc6x6"
                    seen[digest] = (png_id, trans)
                    stats["pngs"] += 1
                manifest.write(json.dumps({"tex": tex_name, "pkg": path.name,
                                           "fmt": fmt, "normal": normal,
                                           "level": level, "w": w, "h": h,
                                           "key": f"{key:016x}", "sha": digest,
                                           "png": png_id, "trans": trans}) + "\n")
        n += 1
        if limit and n >= limit:
            break
    manifest.close()
    (out / "stats.json").write_text(json.dumps(stats, indent=1))
    print(json.dumps(stats, indent=1))


if __name__ == "__main__":
    main()
