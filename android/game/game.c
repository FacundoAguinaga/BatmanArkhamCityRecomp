/* Batman: Arkham City's answers to the generic host (port_game.h): its tables and hooks. */
#include <string.h>
#include <strings.h>
#include <stdlib.h>
#include "port_game.h"
#include "ac_objects.h"

_Static_assert(AC_STATE_GAMEPLAY == PORT_STATE_GAMEPLAY && AC_STATE_MENU == PORT_STATE_MENU &&
               AC_STATE_PAUSED == PORT_STATE_PAUSED && AC_STATE_MINIGAME == PORT_STATE_MINIGAME &&
               AC_STATE_UNKNOWN == PORT_STATE_UNKNOWN,
               "ac_gameplay_state reports PORT_STATE_* bits");

/* ---------------------------------------------------------- DLLs (pe.c) */
const char *const port_game_pseudo_dlls[] = {
    "steam_api.dll", "d3dx9_43.dll", "d3dcompiler_43.dll", "d3dx11_43.dll", "wtsapi32.dll", "faultrep.dll",
};
const size_t port_game_pseudo_dll_count = sizeof port_game_pseudo_dlls / sizeof port_game_pseudo_dlls[0];

/* PhysX and APEX import the VC80 CRT; the lifted VC90 one answers them (as on the PC port). */
const port_dll_alias port_game_dll_aliases[] = {
    {"msvcr80.dll", "msvcr90.dll"}, {"msvcr80", "msvcr90.dll"},
    {"msvcp80.dll", "msvcp90.dll"}, {"msvcp80", "msvcp90.dll"},
};
const size_t port_game_dll_alias_count = sizeof port_game_dll_aliases / sizeof port_game_dll_aliases[0];

/* ---------------------------------------------------- registry (system.c) */
/* Kept from the UT3 base the host came from: the installation directory under Epic's key. */
const port_reg_value port_game_registry[] = {
    {"HKLM\\Software\\Epic Games\\Unreal Tournament 3", "InstalledDirectory", 1u /* REG_SZ */, 0, PORT_GAME_ROOT},
};
const size_t port_game_registry_count = sizeof port_game_registry / sizeof port_game_registry[0];
const char *const port_game_registry_keys[] = {
    "HKLM\\Software\\Epic Games\\Unreal Tournament 3",
    "HKLM\\Software\\Epic Games",
};
const size_t port_game_registry_key_count = sizeof port_game_registry_keys / sizeof port_game_registry_keys[0];

/* ------------------------------------------------------------ files.c */
/* The startup movies, which the game plays whatever its command line says (-nostartupmovies does nothing):
 * Startup.swf (the WB Games, DC Comics and Rocksteady logos, bac_logo.usm) and, since the port reports an NVIDIA
 * adapter, StartupNV.swf (NVIDIA_TWIMTBP_Bats.usm). The NVIDIA one never plays; the logos are skipped with the
 * launcher's "skip intro" (PORT_SKIP_INTRO, skipping when absent). A missing movie is one the game passes
 * over. */
int port_game_hidden_file(const char *leaf)
{
    if (!strcasecmp(leaf, "StartupNV.swf")) return 1;
    if (strcasecmp(leaf, "Startup.swf")) return 0;
    const char *value = getenv("PORT_SKIP_INTRO");
    return !value || !*value || (strcmp(value, "0") && strcmp(value, "false"));
}

/* PC texts that do not fit a handheld: the title's "Click to Start" ([UI] PressStart, shown alternating with the
 * consoles' "Press START" while a pad is connected) and the quit confirmations that mention the desktop ([UI] Exit
 * from the pause menu, ExitToDesktopMsg from the main menu), all in BmGame/Localization/<LANG>/PC.<LANG>. */
const port_text port_game_texts[] = {
#include "texts.inc"
};
const size_t port_game_text_count = sizeof port_game_texts / sizeof port_game_texts[0];

/* -------------------------------------------------------------- hooks */
void port_game_frame(void)
{
    ac_probe_tick();
    ac_gameplay_tick();
}

int port_game_state(void) { return ac_gameplay_state(); }
