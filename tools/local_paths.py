"""Where this machine keeps the things the tools need, so the repository holds no absolute paths.

Each lookup takes, in order: an environment variable, then local.json at the repository root (gitignored; see
local.example.json), then a search of the usual places. Nothing here is required at import time; a lookup that
finds nothing raises SystemExit with what to set.

- game_dir():      Batman: Arkham City GOTY (Steam). ARKHAM_GAME_DIR / "game_dir"; else Steam's library folders.
- unpacked_exe():  the SteamStub-unpacked BatmanAC.exe (Steamless output). ARKHAM_UNPACKED_EXE / "unpacked_exe";
                   else game_pc/BatmanAC.unpacked.exe in the repository (gitignored).
- vc90_dir():      the Visual C++ 2008 SP1 runtime (msvcr90.dll, msvcp90.dll) from WinSxS. VC90_CRT_DIR / "vc90_dir".
- analysis_dir():  the game's function analysis (derived from the game, gitignored): analysis/ in the repository.
- java_bin():      a JDK's bin folder. JAVA_HOME / "java_home"; else java on PATH.
- steam_headers(): Steamworks SDK headers of the versions the game uses (tools/gen_steam.py only).
                   STEAM_HEADERS / "steam_headers" (local only: the SDK headers are not redistributable).
"""
import json
import os
import re
import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
GAME_FOLDER = "Batman Arkham City GOTY"


def _local():
    path = ROOT / "local.json"
    if not path.is_file():
        return {}
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except ValueError as error:
        raise SystemExit(f"{path}: {error}")


def local():
    """local.json's settings (empty without the file)."""
    return _local()


def setting(env, key):
    """A path from the environment variable env, else local.json's key (relative to the repository); None if unset."""
    return _setting(env, key)


def _setting(env, key):
    value = os.environ.get(env) or _local().get(key)
    if not value:
        return None
    path = Path(value).expanduser()
    return path if path.is_absolute() else ROOT / path


def steam_libraries():
    """Steam's library folders: the install from the registry and those listed in libraryfolders.vdf."""
    roots = []
    try:
        import winreg
        for hive, key, name in ((winreg.HKEY_CURRENT_USER, r"Software\Valve\Steam", "SteamPath"),
                                (winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\WOW6432Node\Valve\Steam", "InstallPath"),
                                (winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\Valve\Steam", "InstallPath")):
            try:
                with winreg.OpenKey(hive, key) as handle:
                    roots.append(Path(winreg.QueryValueEx(handle, name)[0]))
            except OSError:
                pass
    except ImportError:
        roots += [Path.home() / ".steam/steam", Path.home() / ".local/share/Steam"]
    libraries = []
    for root in roots:
        libraries.append(root)
        vdf = root / "steamapps" / "libraryfolders.vdf"
        if vdf.is_file():
            for match in re.finditer(r'"path"\s+"([^"]+)"', vdf.read_text(encoding="utf-8", errors="replace")):
                libraries.append(Path(match.group(1).replace("\\\\", "\\")))
    seen, out = set(), []
    for library in libraries:
        key = str(library).lower()
        if key not in seen:
            seen.add(key)
            out.append(library)
    return out


def game_dir():
    path = _setting("ARKHAM_GAME_DIR", "game_dir")
    if path:
        return path
    for library in steam_libraries():
        candidate = library / "steamapps" / "common" / GAME_FOLDER
        if (candidate / "Binaries" / "Win32" / "BatmanAC.exe").is_file():
            return candidate
    raise SystemExit(f"{GAME_FOLDER} not found in Steam's libraries: set ARKHAM_GAME_DIR or game_dir in local.json")


def unpacked_exe():
    return _setting("ARKHAM_UNPACKED_EXE", "unpacked_exe") or ROOT / "game_pc" / "BatmanAC.unpacked.exe"


def vc90_dir():
    path = _setting("VC90_CRT_DIR", "vc90_dir")
    if path:
        return path
    winsxs = Path(os.environ.get("SystemRoot", r"C:\Windows")) / "WinSxS"
    found = sorted(winsxs.glob("x86_microsoft.vc90.crt_1fc8b3b9a1e18e3b_9.0.*_none_*"),
                   key=lambda p: [int(x) for x in re.findall(r"_9\.0\.(\d+)\.(\d+)_", p.name)[0]] if
                   re.search(r"_9\.0\.(\d+)\.(\d+)_", p.name) else [0, 0])
    found = [p for p in found if (p / "msvcr90.dll").is_file() and (p / "msvcp90.dll").is_file()]
    if found:
        return found[-1]
    raise SystemExit("The Visual C++ 2008 runtime (x86) is not in WinSxS: set VC90_CRT_DIR or vc90_dir in local.json")


def analysis_dir():
    return _setting("ARKHAM_ANALYSIS_DIR", "analysis_dir") or ROOT / "analysis"


def steam_headers():
    path = _setting("STEAM_HEADERS", "steam_headers")
    if path:
        return path
    raise SystemExit("The Steamworks SDK headers are not set: set STEAM_HEADERS or steam_headers in local.json")


def module_source(row):
    """A config/modules.json row's original file: "source" names where it comes from when it is not below the game
    folder ("unpacked": the Steamless output; "vc90/<file>": the VC++ 2008 runtime), else game_dir()/path."""
    source = row.get("source")
    if source == "unpacked":
        return unpacked_exe()
    if source and source.startswith("vc90/"):
        return vc90_dir() / source[len("vc90/"):]
    if source:
        raise SystemExit(f"config/modules.json: unknown source {source!r} for {row.get('file')}")
    return game_dir() / row["path"]


def git_usr_bin():
    """Git for Windows' usr/bin (sh, sed and the other POSIX tools meson's scripts call); empty when not found."""
    git = shutil.which("git")
    if not git:
        return ""
    for parent in Path(git).resolve().parents:
        if (parent / "usr" / "bin").is_dir():
            return str(parent / "usr" / "bin")
    return ""


def android_sdk():
    for key in ("ANDROID_SDK_ROOT", "ANDROID_HOME"):
        if os.environ.get(key):
            return Path(os.environ[key])
    return _setting("ANDROID_SDK", "android_sdk") or Path(os.environ.get("LOCALAPPDATA", Path.home())) / "Android" / "Sdk"


def ninja():
    """A ninja executable: NINJA / "ninja", else ninja on PATH, else the newest one of the SDK's CMake packages."""
    path = _setting("NINJA", "ninja")
    if path:
        return path
    found = shutil.which("ninja")
    if found:
        return Path(found)
    versions = sorted((android_sdk() / "cmake").glob("*/bin/ninja.exe"),
                      key=lambda p: [int(x) for x in re.findall(r"\d+", p.parent.parent.name)])
    if versions:
        return versions[-1]
    raise SystemExit("No ninja: install the SDK's CMake package, or set NINJA or ninja in local.json")


def java_bin():
    home = _setting("JAVA_HOME", "java_home")
    if home:
        return home / "bin"
    java = shutil.which("java")
    if java:
        return Path(java).resolve().parent
    raise SystemExit("No JDK: set JAVA_HOME or java_home in local.json")
