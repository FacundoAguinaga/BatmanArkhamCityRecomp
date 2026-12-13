"""Batman: Arkham City's hooks of the shared APK build (ext/android-port-build/tools/build_apk.py).

resources(res): the app icon (the largest image of BatmanAC.exe's icon, and a blurred copy of it filling the adaptive
icon's background) and the launcher's backdrop and splash, all taken from the player's installed game at build time,
so the repository holds none of the game's art.
"""
import json
from pathlib import Path

import local_paths
import launcher_art

ROOT = Path(__file__).resolve().parents[1]


def resources(res):
    from build_apk import icon_from_exe   # the shared build tool running this hook
    inputs = json.loads((ROOT / "config/inputs.json").read_text(encoding="utf-8"))
    icon = res / "drawable-nodpi/ic_game.png"
    icon_from_exe(local_paths.game_dir() / inputs["main_module"], icon)
    icon_background(icon, res / "drawable-nodpi/ic_game_background.png")
    launcher_art.backdrop(res / "drawable-nodpi/launcher_backdrop.jpg")
    launcher_art.splash(res / "drawable-nodpi/game_splash.jpg")


def icon_background(icon, target):
    """The adaptive icon's background: the game's icon over the whole 108 dp canvas, blurred. Launchers that show
    more than the 72 dp the mask guarantees (some OEM launchers, round masks) see it continue past the sharp
    foreground instead of a grey frame (GitHub #47)."""
    from PIL import Image, ImageFilter
    image = Image.open(icon).convert("RGB")
    size = image.width
    image.filter(ImageFilter.GaussianBlur(size * 0.03)).save(target, optimize=True)
