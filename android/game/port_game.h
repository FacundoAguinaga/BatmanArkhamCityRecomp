/* What the generic host (ext/android-win32-d3d9-host/host) needs to know about the game it runs: Batman: Arkham City GOTY (Steam).
 *
 * Every port supplies this header and the definitions it declares (the C files of android/game). The host includes it as
 * "port_game.h"; nothing in ext/android-win32-d3d9-host/host names the game, its paths or its code addresses. */
#ifndef PORT_GAME_H
#define PORT_GAME_H
#include <stddef.h>
#include <stdint.h>

/* ------------------------------------------------------------ identity */
#define PORT_GAME_NAME "Arkham City"
/* Android log tag (logcat) and the files the host writes into userdata. */
#define PORT_LOG_TAG "Arkham"
#define PORT_LOG_FILE "arkham.log"
#define PORT_CRASH_FILE "arkham-crash.txt"
/* The Java package of the game's activity (android/app), for JNI names and FindClass. */
#define PORT_JAVA_PACKAGE "com/arkhamrecomp/port"
#define PORT_JNI(cls, method) Java_com_arkhamrecomp_port_##cls##_##method

/* ------------------------------------------------------- guest layout */
/* The installation directory as the guest sees it, the executable's folder below it and its name. */
#define PORT_GAME_ROOT "C:\\Games\\ArkhamCity"
#define PORT_GAME_BIN "Binaries\\Win32"
#define PORT_GAME_EXE "BatmanAC.exe"
#define PORT_GAME_EXE_PATH PORT_GAME_ROOT "\\" PORT_GAME_BIN "\\" PORT_GAME_EXE
/* The arguments after the executable when nothing else gives a command line (the launcher builds its own,
 * android_main.c). No map argument: the game opens its front end. */
#define PORT_GAME_ARGS "-forcelogflush"
/* The benchmark's travel URL (FE_Benchmark in DefaultGame.ini): starting the
 * game with it runs the benchmark map directly instead of the front end.
 * PORT_BENCHMARK_URL (Java intent extra / launcher) selects it. */
#define PORT_BENCHMARK_URL \
    "batentry?Area=benchmark_01,Steel,Steel_A1,Museum,Court,OW?DisableFrameSmoothing?Benchmark?NoFadeIn?Causeevent=PlayCam?Flags=Challenge"
/* The game's data and userdata when no launcher passes folders (the command-line build). */
#define PORT_GAME_STORAGE "/sdcard/ArkhamCity"

/* ---------------------------------------------------------- platform */
#define PORT_STEAM_APP_ID 200260u   /* Batman: Arkham City GOTY */
/* Stack of guest threads: -O0 bodies of oversized files (build_android.OPT_LIMITS) have large frames and
 * recurse. */
#define PORT_HOST_STACK_SIZE (256u << 20)
/* Turnip renders in sysmem unless the player's turnip-flags.txt says "gmem": a submission of the title scene
 * fails in Turnip's GMEM (tiled) path on the Adreno 650 and DXVK then deadlocks in finishCmdLists ->
 * waitForIdle (nolrz and noubwc alone do not help). */
#define PORT_TURNIP_SYSMEM 1

/* ------------------------------------------------------------- tables */
/* System DLLs the host answers itself besides its own list (pe.c): no file is looked for. */
extern const char *const port_game_pseudo_dlls[];
extern const size_t port_game_pseudo_dll_count;

/* An import of one DLL that another lifted or host DLL answers (pe.c find_by_name). */
typedef struct { const char *from, *to; } port_dll_alias;
extern const port_dll_alias port_game_dll_aliases[];
extern const size_t port_game_dll_alias_count;

/* Registry values the guest reads (system.c), and the keys that exist without values. */
typedef struct { const char *key, *name; uint32_t type, dword; const char *text; } port_reg_value;
extern const port_reg_value port_game_registry[];
extern const size_t port_game_registry_count;
extern const char *const port_game_registry_keys[];
extern const size_t port_game_registry_key_count;

/* Lines of the installation's UTF-16 text files (with a BOM) the port serves changed, from the overlay
 * (files.c void_files_port_texts): "key=" lines of `path` (below PORT_GAME_ROOT, '\\' separated) get `text`
 * (UTF-8, BMP only). Entries of one file are adjacent. */
typedef struct { const char *path, *key, *text; } port_text;
extern const port_text port_game_texts[];
extern const size_t port_game_text_count;

/* -------------------------------------------------------------- hooks */
/* The game thread, once a frame (XInputGetState of controller 0). */
void port_game_frame(void);
/* PORT_STATE_* bits from any thread; PORT_STATE_UNKNOWN before the game can tell. The touch pad shows in
 * PORT_STATE_GAMEPLAY. PORT_STATE_MINIGAME: a minigame that wants the sticks held (the cryptographic
 * sequencer), where the touch camera becomes a stick. */
enum {
    PORT_STATE_UNKNOWN = -1,
    PORT_STATE_GAMEPLAY = 1, PORT_STATE_PROMPT = 2, PORT_STATE_NO_PLAYER = 4, PORT_STATE_MOVIE = 8,
    PORT_STATE_CINEMATIC = 16, PORT_STATE_MENU = 32, PORT_STATE_PAUSED = 64, PORT_STATE_MINIGAME = 128,
};
int port_game_state(void);
/* Whether CreateFile of an existing file (leaf name) reports it missing, e.g. startup movies. */
int port_game_hidden_file(const char *leaf);

#endif
