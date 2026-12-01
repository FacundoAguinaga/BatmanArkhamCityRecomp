/* Button prompts. Scaleform's input entry (00B44610) stores each key's "from a gamepad" flag in a global
 * (0x16A547C) that the movies' tick turns into their glyphs ("_root.bUsingDPad"), so a mouse or key event
 * switches every prompt to the keyboard's. Touch in menus is mouse input, so the flag is set again after each
 * event: the event is still handled as a mouse's, but the prompts always stay the pad's.
 * Linked with --wrap=sub_00B44610 (android/game/build.json). */
#include "host.h"

#define GFX_USING_GAMEPAD 0x016A547Cu
extern void __real_sub_00B44610(void);

void __wrap_sub_00B44610(void)
{
    __real_sub_00B44610();
    MEM32(GFX_USING_GAMEPAD) = 1;
}
