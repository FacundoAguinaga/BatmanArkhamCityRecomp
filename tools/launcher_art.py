"""The launcher's backdrop, the loading splash and the app icon, composed at build time from the installed game.

    python tools/launcher_art.py backdrop|splash OUT.jpg     (build_apk.py calls them itself)
    python tools/launcher_art.py icon OUT.png

The title screen is a live scene (sky, moon, clouds, skyline layers, bats and a 3D Batman), so there is no
single picture to copy; this rebuilds its night sky from the same textures: Frontend.upk's moon and cloud
layers, Frontend_Enviro.upk's two skyline layers (red and green channels of FE_Skyline) and bat frames.
The repository holds none of the game's art.

Packages are Arkham City's (v805, licensee 101, LZO chunks). Only what the textures need is read: names,
imports, exports (Rocksteady adds one word after ObjectFlags), and the mip entries of a Texture2D's serial
data (24 bytes: bulk flags, size, packed size, offset, width, height). Mips inside the package have flags 0;
mips in Textures.tfc have flags 0x11 (separate file, LZO). Requires Pillow for DXT decoding.
"""
import io
import json
from pathlib import Path
import struct
import sys

from upk_reader import Reader, lzo1x
import local_paths

ROOT = Path(__file__).resolve().parents[1]
TAG = 0x9E2A83C1


def game_folder():
    return local_paths.game_dir()


def chunked(raw, pos):
    """One LZO chunk (package chunk or .tfc entry) starting at pos."""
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
        out += lzo1x(raw[at:at + packed], size); at += packed
    return bytes(out)


class Package:
    def __init__(self, path):
        raw = path.read_bytes()
        r = Reader(raw)
        if r.u32() != TAG:
            raise ValueError(f"{path.name}: no Unreal package")
        version = r.u32()
        if version & 0xFFFF != 805:
            raise ValueError(f"{path.name}: package version {version & 0xFFFF}, Arkham City's is 805")
        r.i32(); r.fstring(); r.u32()
        name_count, name_offset = r.i32(), r.i32()
        export_count, export_offset = r.i32(), r.i32()
        import_count, import_offset = r.i32(), r.i32()
        r.i32()           # DependsOffset
        r.p += 16 + 16    # import/export GUID table and thumbnail offsets; package GUID
        generations = r.i32(); r.p += 12 * generations
        r.i32(); r.i32()  # engine and cooker versions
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
        self.data = raw
        r = Reader(raw, name_offset)
        names = []
        for _ in range(name_count):
            names.append(r.fstring()); r.u64()
        r.p = import_offset
        imports = []
        for _ in range(import_count):
            r.p += 8; cls = r.i32(); r.p += 8; name = r.i32(); r.i32()
            imports.append((names[cls], names[name]))
        r.p = export_offset
        self.exports = {}
        for _ in range(export_count):
            cls = r.i32(); r.p += 8
            name, number = r.i32(), r.i32()
            r.i32(); r.u64(); r.i32()   # archetype, ObjectFlags, Rocksteady's extra word
            size, offset = r.i32(), r.i32()
            r.u32()
            count = r.i32(); r.p += 4 * count
            r.p += 16; r.u32()
            kind = imports[-cls - 1][1] if cls < 0 else "?"
            if kind == "Texture2D" and number == 0:
                self.exports[names[name]] = raw[offset:offset + size]


def mip_size(width, height, size):
    blocks = max(1, width // 4) * max(1, height // 4)
    return {blocks * 8: "DXT1", blocks * 16: "DXT5", width * height * 4: "RGBA"}.get(size)


def texture(package, name, cache):
    """The largest mip of a Texture2D as an RGBA Pillow image."""
    from PIL import Image
    serial = package.exports[name]
    best = None
    for p in range(len(serial) - 24):
        flags, size, packed, offset, width, height = struct.unpack_from("<IIIIii", serial, p)
        if flags == 0 and packed == size and size >= 64:   # in the package: data, then width and height
            if p + 16 + size + 8 > len(serial):
                continue
            width, height = struct.unpack_from("<ii", serial, p + 16 + size)
            entry = (width * height, width, height, size, ("inline", p + 16))
        elif flags == 0x11 and 0 < packed <= size + 64:   # in the .tfc: width and height follow the header
            entry = (width * height, width, height, size, ("tfc", packed, offset))
        else:
            continue
        if not (4 <= width <= 8192 and 4 <= height <= 8192) or mip_size(width, height, size) is None:
            continue
        if best is None or entry[0] > best[0]:
            best = entry
    if best is None:
        raise ValueError(f"{name}: no mip found")
    _, width, height, size, where = best
    if where[0] == "inline":
        data = serial[where[1]:where[1] + size]
    else:
        with open(cache, "rb") as handle:
            handle.seek(where[2]); data = chunked(handle.read(where[1]), 0)
    kind = mip_size(width, height, size)
    if kind == "RGBA":
        return Image.frombytes("RGBA", (width, height), data, "raw", "BGRA")
    header = struct.pack("<4sIIIIIII44xII4sIIIII", b"DDS ", 124, 0x81007, height, width, size, 0, 1,
                         32, 4, kind.encode(), 0, 0, 0, 0, 0) + struct.pack("<IIIII", 0x1000, 0, 0, 0, 0)
    return Image.open(io.BytesIO(header + data)).convert("RGBA")


def backdrop(target, width=1920, height=1080):
    from PIL import Image, ImageChops, ImageFilter, ImageOps
    cooked = game_folder() / "BmGame/CookedPCConsole"
    for name in ("Frontend.upk", "Frontend_Enviro.upk", "Textures.tfc"):
        if not (cooked / name).is_file():
            raise SystemExit(f"The game's file for the launcher backdrop is missing: {cooked / name}")
    cache = cooked / "Textures.tfc"
    frontend, enviro = Package(cooked / "Frontend.upk"), Package(cooked / "Frontend_Enviro.upk")

    def scaled(image, w, h):
        return image.resize((max(1, round(w)), max(1, round(h))), Image.LANCZOS)

    def tint(gray, colour):
        return ImageOps.colorize(gray, (0, 0, 0), colour)

    def lighten(base, layer, opacity, at=(0, 0)):
        canvas = Image.new("RGB", base.size)
        canvas.paste(layer, at)
        return Image.blend(base, ImageChops.screen(base, canvas), opacity)

    # Night sky: dark above, a misty glow over the city at the horizon.
    sky = Image.linear_gradient("L").resize((width, height)).point(lambda v: min(255, round((v / 255) ** 1.6 * 300)))
    top, horizon = (12, 16, 24), (58, 68, 86)
    picture = Image.composite(Image.new("RGB", (width, height), horizon), Image.new("RGB", (width, height), top), sky)

    # High clouds across the sky.
    clouds = texture(frontend, "Overworld_Distance_SkyDomeClouds1", cache).convert("L")
    clouds = scaled(ImageOps.autocontrast(clouds, cutoff=1), width, height * 0.75)
    picture = lighten(picture, tint(clouds, (120, 132, 150)), 0.55)

    # The moon with its glow, upper right, clear of the launcher's header.
    moon = texture(frontend, "Frontend_Moon", cache).convert("RGB")
    size = height * 0.62
    moon = scaled(moon, size, size)
    cx, cy = width * 0.74, height * 0.30
    glow = Image.new("L", (width, height))
    glow.paste(255, (round(cx - size * 0.36), round(cy - size * 0.36), round(cx + size * 0.36), round(cy + size * 0.36)))
    glow = glow.filter(ImageFilter.GaussianBlur(size * 0.28))
    picture = lighten(picture, tint(glow, (120, 130, 148)), 0.7)
    picture = lighten(picture, moon, 0.8, (round(cx - size / 2), round(cy - size / 2)))

    # A cloud drifting over the moon's lower edge.
    puff = texture(enviro, "FX_DW_cloud01d_Ripped3", cache).convert("L")
    puff = scaled(puff, size * 1.1, size * 1.1)
    picture = lighten(picture, tint(puff, (95, 104, 118)), 0.7, (round(cx - size * 0.95), round(cy + size * 0.02)))

    # Skyline: the far layer (green channel) grey-blue, the near one (red channel) almost black. Buildings
    # are dark on white, so the inverted channel is the coverage.
    skyline = texture(enviro, "FE_Skyline", cache)
    red, green = skyline.getchannel("R"), skyline.getchannel("G")
    for channel, colour, w, band, mirror in ((green, (30, 36, 48), 1.3, 0.62, True), (red, (6, 7, 10), 1.1, 0.52, False)):
        w, band = width * w, height * band
        coverage = ImageOps.invert(channel)
        if mirror:
            coverage = ImageOps.mirror(coverage)
        coverage = scaled(coverage, w, band)
        mask = Image.new("L", (width, height))
        mask.paste(coverage, (round((width - w) / 2), round(height - band)))
        picture = Image.composite(Image.new("RGB", (width, height), colour), picture, mask)

    # A few bats against the sky (each channel of FE_Bats1 is one wing frame).
    bats = texture(enviro, "FE_Bats1", cache)
    for channel, x, y, s, angle in (("R", 0.58, 0.14, 0.11, -12), ("G", 0.86, 0.08, 0.07, 18),
                                    ("B", 0.64, 0.44, 0.05, 6), ("R", 0.93, 0.36, 0.045, -25)):
        frame = bats.getchannel(channel).rotate(angle, resample=Image.BICUBIC)
        side = round(height * s)
        frame = scaled(frame, side, side)
        mask = Image.new("L", (width, height))
        mask.paste(frame, (round(width * x - side / 2), round(height * y - side / 2)))
        picture = Image.composite(Image.new("RGB", (width, height), (8, 10, 14)), picture, mask)

    target.parent.mkdir(parents=True, exist_ok=True)
    picture.save(target, quality=88, optimize=True, progressive=False)


def splash(target, width=1920, height=1080):
    """The game's loading screen on Android: the PC splash (BmGame/Splash/PC/Splash.bmp, Batman and the title,
    500x365) scaled to the full height, its sides filled with a blurred stretch of itself and blended in."""
    from PIL import Image, ImageFilter
    source = game_folder() / "BmGame/Splash/PC/Splash.bmp"
    if not source.is_file():
        raise SystemExit(f"The game's splash for the loading screen is missing: {source}")
    image = Image.open(source).convert("RGB")
    picture = image.resize((width, height), Image.LANCZOS).filter(ImageFilter.GaussianBlur(height * 0.04))
    w = round(image.width * height / image.height)
    sharp = image.resize((w, height), Image.LANCZOS)
    mask = Image.new("L", (w, height), 255)
    edge = round(w * 0.06)
    for x in range(edge):   # feather the sides into the blurred fill
        level = round(255 * x / edge)
        mask.paste(level, (x, 0, x + 1, height))
        mask.paste(level, (w - 1 - x, 0, w - x, height))
    picture.paste(sharp, ((width - w) // 2, 0), mask)
    target.parent.mkdir(parents=True, exist_ok=True)
    picture.save(target, quality=90, optimize=True)


def icon(target, size=432):
    """The app icon's picture over the whole 108 dp adaptive canvas (432 px, xxxhdpi): Batman's head cropped from
    the PC splash, with sky above his ears and the title painted out. The executable's own icon has his ears on its
    top edge and his chin near the bottom, so any mask either crops them or shows the picture's edge (GitHub #47);
    here the head sits inside the 72 dp every mask shows and sky fills the rest."""
    from PIL import Image, ImageDraw, ImageFilter
    source = game_folder() / "BmGame/Splash/PC/Splash.bmp"
    if not source.is_file():
        raise SystemExit(f"The game's splash for the app icon is missing: {source}")
    image = Image.open(source).convert("RGB")   # 500x365
    # Paint out the title (logo from x 228, text further right): every column from x 225 becomes the sky, the
    # lightest pixel of each row just there (the logo's letters and shadow are darker), blurred, faded in over
    # 10 pixels that end before the logo's wing tip.
    cut, fade = 225, 10
    light = image.crop((cut - 6, 0, cut + 20, image.height)).filter(ImageFilter.MaxFilter(5))
    sky = Image.new("RGB", (1, image.height))
    for y in range(image.height):
        sky.putpixel((0, y), max((light.getpixel((x, y)) for x in range(light.width)), key=sum))
    width = image.width - cut + fade
    sky = sky.resize((width, image.height)).filter(ImageFilter.GaussianBlur(14))
    ramp = Image.new("L", (width, image.height), 255)
    for x in range(fade):
        ImageDraw.Draw(ramp).line([(x, 0), (x, image.height)], fill=round(255 * x / fade))
    image.paste(sky, (cut - fade, 0), ramp)
    # The square x 45-305, y -50-210: his ears are 8 pixels below the top, so 50 rows of sky go above them (the top
    # row stretched and blurred); his fist on the left stays outside what any launcher shows.
    left, top, right, bottom = 45, -50, 305, 210
    canvas = Image.new("RGB", (image.width, image.height - top))
    canvas.paste(image, (0, -top))
    canvas.paste(image.crop((0, 0, image.width, 1)).resize((image.width, -top)).filter(ImageFilter.GaussianBlur(4)), (0, 0))
    picture = canvas.crop((left, 0, right, bottom - top)).resize((size, size), Image.LANCZOS)
    target.parent.mkdir(parents=True, exist_ok=True)
    picture.save(target, optimize=True)


if __name__ == "__main__":
    {"backdrop": backdrop, "splash": splash, "icon": icon}[sys.argv[1]](Path(sys.argv[2]))
