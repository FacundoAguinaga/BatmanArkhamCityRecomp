"""Transcode extracted DXT PNGs to ASTC and build the host sidecar pack.

    python3 tools/transcode_astc.py EXTRACT_DIR [--jobs N] [--pack-only]

Phase 1: every unique PNG in EXTRACT_DIR/png -> EXTRACT_DIR/astc/<sha>.astc
via astcenc (-cl linear, -medium; 4x4 for normals, 6x6 otherwise, from the
manifest's trans field). Skips outputs that already exist (resume-safe).

Phase 2: EXTRACT_DIR/textures.aktx, a sorted key->native-block pack the host
mmaps and binary-searches (see host/texture_cache.c, same layout both
sides):

    header (32 B): magic 'AKTX', version u32=1, family u32 (2=ASTC),
                   count u32, entries_off u64, payload_off u64
    entry (40 B):  key u64, payload_off u64, raw_bytes u32, data_bytes u32,
                   gl_fourcc u32 ('H5A4'/'H5A6' little-endian),
                   width u16, height u16, reserved u32, reserved u32
    payloads: raw ASTC blocks back to back (.astc body after its 16 B file
    header), in entry order; payload_off is absolute from pack start.

One payload per 64-bit content key. On the rare key collision between a
normal and a non-normal source with identical bytes, the 4x4 payload wins
(safe for both uses).
"""
import json
import struct
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ASTCENC = Path("/tmp/opencode/astcenc-avx2")
MAGIC = b"AKTX"
VERSION, FAMILY = 1, 2
HEADER_FMT = "<4sIIIQQ"
ENTRY_FMT = "<QQIIIHHII"
HEADER_SIZE = struct.calcsize(HEADER_FMT)
ENTRY_SIZE = struct.calcsize(ENTRY_FMT)
assert HEADER_SIZE == 32 and ENTRY_SIZE == 40

FOURCC = {"astc4x4": struct.unpack("<I", b"H5A4")[0],
          "astc6x6": struct.unpack("<I", b"H5A6")[0]}
BLOCK = {"astc4x4": "4x4", "astc6x6": "6x6"}


def transcode_one(args):
    sha, trans, png, astc_dir = args
    out = astc_dir / f"{sha}.astc"
    if out.is_file() and out.stat().st_size > 16:
        return (sha, True, "cached")
    cmd = [str(ASTCENC), "-cl", str(png), str(out), BLOCK[trans],
           "-medium", "-j", "1", "-silent"]
    try:
        r = subprocess.run(cmd, capture_output=True, timeout=600)
    except subprocess.TimeoutExpired:
        return (sha, False, "timeout")
    if r.returncode != 0 or not out.is_file():
        return (sha, False, r.stderr.decode()[-200:])
    return (sha, True, "ok")


def astc_blocks(path, w, h, trans):
    """Raw block payload of an .astc file, validated against dimensions."""
    raw = path.read_bytes()
    if len(raw) <= 16 or raw[:4] != b"\x13\xab\xa1\x5c":
        return None
    bw, bh = (4, 4) if trans == "astc4x4" else (6, 6)
    blocks = ((w + bw - 1) // bw) * ((h + bh - 1) // bh) * 16
    if len(raw) != 16 + blocks:
        return None
    return raw[16:]


def main():
    ext = Path(sys.argv[1])
    jobs = int(sys.argv[sys.argv.index("--jobs") + 1]) if "--jobs" in sys.argv else 8
    pack_only = "--pack-only" in sys.argv
    manifest_path = sys.argv[sys.argv.index("--manifest") + 1] if "--manifest" in sys.argv else ext / "manifest.jsonl"
    pack_path = Path(sys.argv[sys.argv.index("--out") + 1]) if "--out" in sys.argv else ext / "textures.aktx"
    manifest = [json.loads(l) for l in open(manifest_path)]
    astc_dir = ext / "astc"
    astc_dir.mkdir(exist_ok=True)

    uniq = {}
    for m in manifest:
        if m["sha"] not in uniq:
            uniq[m["sha"]] = (m["trans"], ext / "png" / m["png"])

    if not pack_only:
        print(f"transcoding {len(uniq)} unique textures, {jobs} jobs", flush=True)
        todo = [(sha, trans, png, astc_dir) for sha, (trans, png) in uniq.items()]
        fails = 0
        with ThreadPoolExecutor(max_workers=jobs) as pool:
            for i, (sha, ok, msg) in enumerate(pool.map(transcode_one, todo)):
                if not ok:
                    fails += 1
                    print(f"FAIL {sha[:12]} {msg}", flush=True)
                if (i + 1) % 500 == 0:
                    print(f"  {i + 1}/{len(todo)}", flush=True)
        print(f"done, {fails} failures", flush=True)
        if fails:
            sys.exit(1)

    # Pack: one payload per content key (dedup identical levels).
    by_key = {}
    conflicts = 0
    for m in manifest:
        key = int(m["key"], 16)
        payload = astc_blocks(astc_dir / f"{m['sha']}.astc", m["w"], m["h"], m["trans"])
        if payload is None:
            print(f"SKIP {m['tex']} L{m['level']}: bad astc", flush=True)
            continue
        gl = FOURCC[m["trans"]]
        entry = (key, m["w"], m["h"], payload, gl)
        if key in by_key:
            prev = by_key[key]
            if prev[3] != payload:
                conflicts += 1
                # 4x4 wins: safe for normal and albedo uses alike.
                if gl == FOURCC["astc4x4"]:
                    by_key[key] = entry
            continue
        by_key[key] = entry
    print(f"pack keys: {len(by_key)}, conflicts: {conflicts}", flush=True)

    keys = sorted(by_key)
    entries_off = HEADER_SIZE
    payload_off = entries_off + len(keys) * ENTRY_SIZE
    blobs, entries, at = [], [], payload_off
    for key in keys:
        _, w, h, payload, gl = by_key[key]
        raw_blocks = max(1, w // 4) * max(1, h // 4)
        blobs.append(payload)
        # raw_bytes is informational (DXT slot is implicit in w/h/fmt);
        # store the ASTC payload size for bounds checks.
        entries.append((key, at, len(payload), len(payload), gl, w, h, 0, 0))
        at += len(payload)
    pack = pack_path
    with open(pack, "wb") as f:
        f.write(struct.pack(HEADER_FMT, MAGIC, VERSION, FAMILY,
                            len(keys), entries_off, payload_off))
        for e in entries:
            f.write(struct.pack(ENTRY_FMT, *e))
        for b in blobs:
            f.write(b)
    print(f"wrote {pack} ({pack.stat().st_size} bytes)", flush=True)


if __name__ == "__main__":
    main()
