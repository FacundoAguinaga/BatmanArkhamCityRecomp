/* The on-screen pad's JNI: GameActivity reads whether the player is in gameplay (ac_objects.c) and
 * sends the pad's state, which input.c merges into XInput controller 0. */
#include "host.h"
#include "ac_objects.h"
#include "input.h"

/* Button prompts. Scaleform's input entry (00B44610) stores each key's "from a gamepad" flag in a global
 * (0x16A547C) that the movies' tick turns into their glyphs ("_root.bUsingDPad"), so a mouse or key event
 * switches every prompt to the keyboard's. Touch in menus is mouse input, so the flag is set again after each
 * event: the event is still handled as a mouse's, but the prompts always stay the pad's. */
#define GFX_USING_GAMEPAD 0x016A547Cu
extern void __real_sub_00B44610(void);

void __wrap_sub_00B44610(void)
{
    __real_sub_00B44610();
    MEM32(GFX_USING_GAMEPAD) = 1;
}

#ifdef PORT_ANDROID_APP
#include <jni.h>

extern int void_input_touchpad_set(int active, uint32_t buttons, uint32_t left, uint32_t right,
                                   int lx, int ly, int rx, int ry);

/* AC_STATE_* bits; AC_STATE_GAMEPLAY when the player has control, -1 before the game is readable. */
JNIEXPORT jint JNICALL Java_com_arkhamrecomp_port_GameActivity_nativeTouchPadState(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    return ac_gameplay_state();
}

JNIEXPORT jboolean JNICALL Java_com_arkhamrecomp_port_GameActivity_nativeTouchPad(JNIEnv *env, jclass cls,
    jboolean active, jint buttons, jint left, jint right, jint lx, jint ly, jint rx, jint ry)
{
    (void)env; (void)cls;
    return void_input_touchpad_set(active != JNI_FALSE, (uint32_t)buttons, (uint32_t)left, (uint32_t)right,
                                   lx, ly, rx, ry) ? JNI_TRUE : JNI_FALSE;
}
/* A menu swipe: the mouse wheel, WHEEL_DELTA (120) a notch, positive away from the user. */
JNIEXPORT void JNICALL Java_com_arkhamrecomp_port_GameActivity_nativeMouseWheel(JNIEnv *env, jclass cls, jint delta)
{
    (void)env; (void)cls;
    if (delta >= -1200 && delta <= 1200 && delta) void_input_mouse_wheel(delta);
}
#endif
