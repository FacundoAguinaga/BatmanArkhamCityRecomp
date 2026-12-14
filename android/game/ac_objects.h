/* Arkham City's UE3 objects as the host reads them (ac_objects.c). Game thread, machine owned. */
#pragma once
#include <stddef.h>
#include <stdint.h>

int ac_ready(void);
int ac_name_text(uint32_t index, char *out, size_t size);
int ac_object_name(uint32_t object, char *out, size_t size);
int ac_name_of(uint32_t object, const char *expected);
uint32_t ac_class(uint32_t object);
uint32_t ac_outer(uint32_t object);
int ac_is_a(uint32_t cls, const char *expected);
uint32_t ac_object_count(void);
uint32_t ac_object_at(uint32_t index);
uint32_t ac_find(const char *name, const char *class_name);
uint32_t ac_property(uint32_t cls, const char *name);
uint32_t ac_property_offset(uint32_t property);
uint32_t ac_bool_mask(uint32_t property);
int ac_read_bool(uint32_t object, uint32_t property);
void ac_probe_tick(void);

/* The player's situation, polled on the game thread (ac_gameplay_tick) and read from any thread. */
enum {
    AC_STATE_UNKNOWN = -1,
    AC_STATE_GAMEPLAY = 1, AC_STATE_PROMPT = 2, AC_STATE_NO_PLAYER = 4, AC_STATE_MOVIE = 8,
    AC_STATE_CINEMATIC = 16, AC_STATE_MENU = 32, AC_STATE_PAUSED = 64, AC_STATE_MINIGAME = 128,
    AC_STATE_COMBAT = 256, AC_STATE_CROUCH = 512, AC_STATE_GLIDE = 1024, AC_STATE_DETECTIVE = 2048,
    AC_STATE_HAS_COMBAT = 4096, AC_STATE_HAS_DETECTIVE = 8192,
};
void ac_gameplay_tick(void);
int ac_gameplay_state(void);
