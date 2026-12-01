"""Batman: Arkham City's hooks of the shared APK build (ext/android-port-build/tools/build_apk.py).

resources(res): the app icon (the largest image of BatmanAC.exe's icon) and the launcher's backdrop and splash, all
taken from the player's installed game at build time, so the repository holds none of the game's art.
"""
import json
from pathlib import Path

import local_paths
import launcher_art

ROOT = Path(__file__).resolve().parents[1]


def resources(res):
    from build_apk import icon_from_exe   # the shared build tool running this hook
    inputs = json.loads((ROOT / "config/inputs.json").read_text(encoding="utf-8"))
    icon_from_exe(local_paths.game_dir() / inputs["main_module"], res / "drawable-nodpi/ic_game.png")
    launcher_art.backdrop(res / "drawable-nodpi/launcher_backdrop.jpg")
    launcher_art.splash(res / "drawable-nodpi/game_splash.jpg")
