/* Arkham City's UE3 object system, read from the host: the name table, the object array and the
 * reflection layout (header and property offsets), found at runtime from known objects instead of
 * hard-coded offsets. Read only on the game thread while it owns the machine.
 *
 * Diagnosis: userdata/acprobe.txt, one command per line, re-read when the file changes:
 *   props <Class>               the class's properties with offsets and types (once)
 *   find <Class>                live instances of the class or its subclasses (once)
 *   watch <Class> <prop> ...    the listed properties of every live instance, logged when they change
 */
#include "host.h"
#include "ac_objects.h"
#include "input.h"
#include <stdio.h>
#include <stdlib.h>
#include <sys/stat.h>
#include <time.h>

#define GNAMES 0x016019C8u   /* TArray<FNameEntry*>: FName::StaticInit's table (00478C8D) */
#define DATA_START 0x0156C000u
#define DATA_END 0x01AB51CCu

static struct {
    int state;                 /* 0 not yet, 1 ready, -1 failed for good */
    unsigned attempts;
    uint32_t objects, count;   /* GObjObjects data and count (refreshed on each use) */
    uint32_t array;            /* address of the GObjObjects TArray */
    uint32_t index, name, cls, outer;               /* UObject header */
    uint32_t next, super, children, offset, mask;   /* UField::Next, UStruct, UProperty, UBoolProperty */
    uint32_t class_class;
} ac;

static int rd32(uint32_t address, uint32_t *value)
{
    if (address < 0x10000u || address > UINT32_MAX - 3 || !void_vm_readable(address, 4)) return 0;
    *value = MEM32(address);
    return 1;
}

static uint32_t at(uint32_t address)
{
    uint32_t value = 0;
    (void)rd32(address, &value);
    return value;
}

/* The entry's characters: UTF-16 when flag bit 0 is set (00478A51), else ANSI, both at +0x10. */
int ac_name_text(uint32_t index, char *out, size_t size)
{
    uint32_t table, count, entry, flags;
    if (!size) return 0;
    out[0] = 0;
    if (!rd32(GNAMES, &table) || !rd32(GNAMES + 4, &count) || index >= count ||
        !rd32(table + index * 4, &entry) || !rd32(entry + 8, &flags)) return 0;
    size_t n = 0;
    for (; n + 1 < size && n < 128; ++n) {
        uint32_t address = entry + 16 + (uint32_t)n * ((flags & 1) ? 2u : 1u);
        if (!void_vm_readable(address, 2)) break;
        unsigned c = (flags & 1) ? MEM16(address) : MEM8(address);
        if (!c) break;
        out[n] = c < 128 ? (char)c : '?';
    }
    out[n] = 0;
    return n > 0;
}

static int name_is(uint32_t index, const char *expected)
{
    char text[130];
    return ac_name_text(index, text, sizeof text) && !strcmp(text, expected);
}

/* An object pointer: in the object array at its own index. */
static int is_object(uint32_t object)
{
    uint32_t index, slot;
    return object && rd32(object + ac.index, &index) && index < ac.count &&
        rd32(ac.objects + index * 4, &slot) && slot == object;
}

int ac_object_name(uint32_t object, char *out, size_t size)
{
    return ac.state == 1 && is_object(object) && ac_name_text(at(object + ac.name), out, size);
}

int ac_name_of(uint32_t object, const char *expected)
{
    return ac.state == 1 && is_object(object) && name_is(at(object + ac.name), expected);
}

uint32_t ac_class(uint32_t object) { return ac.state == 1 && is_object(object) ? at(object + ac.cls) : 0; }
uint32_t ac_outer(uint32_t object) { return ac.state == 1 && is_object(object) ? at(object + ac.outer) : 0; }

int ac_is_a(uint32_t cls, const char *expected)
{
    for (unsigned depth = 0; cls && depth < 64; ++depth) {
        if (ac_name_of(cls, expected)) return 1;
        uint32_t next = at(cls + ac.super);
        if (next == cls) return 0;
        cls = next;
    }
    return 0;
}

static int refresh(void)
{
    uint32_t data, count, max;
    if (!rd32(ac.array, &data) || !rd32(ac.array + 4, &count) || !rd32(ac.array + 8, &max) ||
        !count || count > max || max > 0x01000000u || !void_vm_readable(data, count * 4)) return 0;
    ac.objects = data; ac.count = count;
    return 1;
}

uint32_t ac_object_count(void) { return ac.state == 1 && refresh() ? ac.count : 0; }
uint32_t ac_object_at(uint32_t index) { return index < ac.count ? at(ac.objects + index * 4) : 0; }

/* The first object in the array with this name (and, when given, this class name). */
uint32_t ac_find(const char *name, const char *class_name)
{
    if (!ac_object_count()) return 0;
    for (uint32_t i = 0; i < ac.count; ++i) {
        uint32_t object = at(ac.objects + i * 4);
        if (!object || !name_is(at(object + ac.name), name)) continue;
        if (!class_name || ac_name_of(at(object + ac.cls), class_name)) return object;
    }
    return 0;
}

uint32_t ac_property(uint32_t cls, const char *name)
{
    if (ac.state != 1) return 0;
    for (unsigned depth = 0; cls && depth < 64; ++depth) {
        uint32_t field = at(cls + ac.children);
        for (unsigned budget = 0; field && budget < 4096; ++budget) {
            if (ac_name_of(field, name)) return field;
            field = at(field + ac.next);
        }
        uint32_t next = at(cls + ac.super);
        if (next == cls) break;
        cls = next;
    }
    return 0;
}

uint32_t ac_property_offset(uint32_t property)
{ return property && void_vm_readable(property + ac.offset, 2) ? MEM16(property + ac.offset) : 0xFFFFFFFFu; }
uint32_t ac_bool_mask(uint32_t property) { return property ? at(property + ac.mask) : 0; }

/* A bool property's value on an object: 1, 0, or -1 when unreadable. */
int ac_read_bool(uint32_t object, uint32_t property)
{
    uint32_t offset = ac_property_offset(property), mask = ac_bool_mask(property), value;
    if (!property || !mask || offset > 0x10000u || !rd32(object + offset, &value)) return -1;
    return (value & mask) != 0;
}

/* Discovery. The object array: a TArray in .data whose entries hold their own index at one header
 * offset. Then name/class/outer from the Core package's own objects, and the reflection layout from
 * class Object's properties, whose offsets are the header offsets just found. */
static int discover(void)
{
    uint32_t names, name_count;
    if (!rd32(GNAMES, &names) || !rd32(GNAMES + 4, &name_count) || name_count < 1000) return 0;
    for (uint32_t a = DATA_START; a + 12 <= DATA_END; a += 4) {
        uint32_t data = at(a), count = at(a + 4), max = at(a + 8);
        if (count < 20000 || count > max || max > 0x01000000u || !data || !void_vm_readable(data, count * 4)) continue;
        for (uint32_t off = 4; off <= 0x40; off += 4) {
            int good = 1;
            for (uint32_t i = 1; i <= 64 && good; ++i) {
                uint32_t object = at(data + i * 4), value;
                good = object && rd32(object + off, &value) && value == i;
            }
            if (!good) continue;
            ac.array = a; ac.objects = data; ac.count = count; ac.index = off;
            goto found_array;
        }
    }
    return 0;
found_array:
    /* Name: the offset at which some early object is named "Object" and another "Core". */
    for (uint32_t i = 0; i < 4; ++i) {
        uint32_t object = at(ac.objects + i * 4), w[20];
        for (int k = 0; k < 20; ++k) w[k] = at(object + 4 * k);
        void_log("[ac] object %u %08X: %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X",
                 i, object, w[0], w[1], w[2], w[3], w[4], w[5], w[6], w[7], w[8], w[9], w[10], w[11], w[12], w[13],
                 w[14], w[15], w[16], w[17], w[18], w[19]);
    }
    for (uint32_t off = 0; off <= 0x40; off += 4) {
        int object = 0, core = 0;
        if (off == ac.index) continue;
        for (uint32_t i = 0; i < 4096 && i < ac.count; ++i) {
            uint32_t index;
            if (!rd32(at(ac.objects + i * 4) + off, &index) || index >= name_count) continue;
            object |= name_is(index, "Object"); core |= name_is(index, "Core");
        }
        if (object && core) { ac.name = off; break; }
    }
    if (!ac.name) return -1;
    uint32_t object_class = 0;
    for (uint32_t i = 0; i < 4096 && i < ac.count && !object_class; ++i) {
        uint32_t object = at(ac.objects + i * 4);
        if (name_is(at(object + ac.name), "Object")) object_class = object;
    }
    /* Class: an offset whose value is an object named "Class" for class Object (its class is Class). */
    for (uint32_t off = 0; off <= 0x40 && !ac.cls; off += 4) {
        uint32_t cls = at(object_class + off);
        if (off != ac.index && off != ac.name && is_object(cls) && name_is(at(cls + ac.name), "Class") &&
            at(cls + off) == cls) ac.cls = off;
    }
    /* Outer: class Object's outer is the package Core. */
    for (uint32_t off = 0; off <= 0x40 && !ac.outer; off += 4) {
        uint32_t outer = at(object_class + off);
        if (off != ac.cls && is_object(outer) && name_is(at(outer + ac.name), "Core")) ac.outer = off;
    }
    if (!ac.cls || !ac.outer) return -1;
    ac.class_class = at(object_class + ac.cls);
    /* Children and Next: a chain of fields on class Object holding both "Outer" and "Class". */
    for (uint32_t ch = 0x30; ch <= 0x90 && !ac.children; ch += 4) {
        uint32_t first = at(object_class + ch);
        if (!is_object(first)) continue;
        for (uint32_t nx = 0x20; nx <= 0x50 && !ac.children; nx += 4) {
            if (nx == ac.index || nx == ac.name || nx == ac.cls || nx == ac.outer) continue;
            uint32_t field = first;
            int outer = 0, klass = 0;
            for (unsigned n = 0; field && n < 256 && is_object(field); ++n, field = at(field + nx)) {
                uint32_t type = at(at(field + ac.cls) + ac.name);
                outer |= name_is(at(field + ac.name), "Outer") && name_is(type, "ObjectProperty");
                klass |= name_is(at(field + ac.name), "Class") && (name_is(type, "ClassProperty") || name_is(type, "ObjectProperty"));
            }
            if (outer && klass) { ac.children = ch; ac.next = nx; }
        }
    }
    if (!ac.children) return -1;
    uint32_t outer_property = 0, class_property = 0, field = at(object_class + ac.children);
    for (unsigned n = 0; field && n < 256; ++n, field = at(field + ac.next)) {
        uint32_t type = at(at(field + ac.cls) + ac.name);
        if (name_is(at(field + ac.name), "Outer") && name_is(type, "ObjectProperty")) outer_property = field;
        if (name_is(at(field + ac.name), "Class") && !name_is(type, "Function")) class_property = field;
    }
    void_log("[ac] next+%X: Outer %08X Class %08X", ac.next, outer_property, class_property);
    for (uint32_t k = 0; k < 2; ++k) {
        uint32_t object = k ? class_property : outer_property, w[32];
        for (int j = 0; j < 32; ++j) w[j] = at(object + 4 * j);
        void_log("[ac] %s: %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X "
                 "%08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X", k ? "Class" : "Outer",
                 w[0], w[1], w[2], w[3], w[4], w[5], w[6], w[7], w[8], w[9], w[10], w[11], w[12], w[13], w[14], w[15],
                 w[16], w[17], w[18], w[19], w[20], w[21], w[22], w[23], w[24], w[25], w[26], w[27], w[28], w[29], w[30], w[31]);
    }
    /* UProperty::Offset is a 16-bit field here (the Outer property: 0x18 in the high half of +3C). */
    for (uint32_t off = ac.next + 4; off <= 0x90 && !ac.offset; off += 2)
        if (MEM16(outer_property + off) == ac.outer && MEM16(class_property + off) == ac.cls) ac.offset = off;
    if (!ac.offset) return -1;
    /* Super: class Class's super chain reaches class Object. */
    for (uint32_t off = ac.next + 4; off <= 0x90 && !ac.super; off += 4) {
        if (off == ac.children) continue;
        uint32_t cls = ac.class_class;
        for (unsigned depth = 0; depth < 4; ++depth) {
            cls = at(cls + off);
            if (cls == object_class) { ac.super = off; break; }
            if (!is_object(cls)) break;
        }
    }
    /* Bool mask: the first word after the offset that is a single bit on every BoolProperty sampled. */
    uint32_t bools[64], nbools = 0;
    for (uint32_t i = 0; i < ac.count && nbools < 64; ++i) {
        uint32_t property = at(ac.objects + i * 4);
        if (is_object(property) && name_is(at(at(property + ac.cls) + ac.name), "BoolProperty")) bools[nbools++] = property;
    }
    for (uint32_t off = (ac.offset + 4) & ~3u; nbools && off <= ac.offset + 0x80 && !ac.mask; off += 4) {
        uint32_t good = 0;
        for (uint32_t k = 0; k < nbools; ++k) { uint32_t m = at(bools[k] + off); good += m && !(m & (m - 1)); }
        if (good * 10 >= nbools * 9) ac.mask = off;
    }
    if (nbools) {
        uint32_t w[40];
        for (int j = 0; j < 40; ++j) w[j] = at(bools[0] + 4 * j);
        void_log("[ac] bool %u: %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X "
                 "%08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X", nbools,
                 w[0], w[1], w[2], w[3], w[4], w[5], w[6], w[7], w[8], w[9], w[10], w[11], w[12], w[13], w[14], w[15],
                 w[16], w[17], w[18], w[19], w[20], w[21], w[22], w[23], w[24], w[25], w[26], w[27], w[28], w[29], w[30], w[31],
                 w[32], w[33], w[34], w[35], w[36], w[37], w[38], w[39]);
    }
    void_log("[ac] objects %08X (%u) index+%X name+%X class+%X outer+%X next+%X super+%X children+%X offset+%X mask+%X",
             ac.array, ac.count, ac.index, ac.name, ac.cls, ac.outer, ac.next, ac.super, ac.children, ac.offset, ac.mask);
    return ac.super && ac.mask ? 1 : -1;
}

int ac_ready(void)
{
    if (ac.state) return ac.state == 1 && refresh();
    /* Before the engine has made its objects the scan finds nothing; retry for a while. */
    if (ac.attempts++ % 32) return 0;
    int result = discover();
    if (result == 1) ac.state = 1;
    else if (result < 0 || ac.attempts > 32u * 600u) {
        ac.state = -1;
        void_log("[ac] object layout not found (index+%X name+%X class+%X outer+%X children+%X offset+%X)",
                 ac.index, ac.name, ac.cls, ac.outer, ac.children, ac.offset);
    }
    return ac.state == 1;
}

/* ------------------------------------------------------------------ probe */
static char probe_lines[16][256];
static int probe_count;
static uint8_t probe_once[16];
static time_t probe_mtime;
static uint64_t probe_checked, probe_watched;
static char watch_last[16][64][96];
static uint32_t watch_object[16][64];

static void probe_reload(void)
{
    char path[1100];
    struct stat st;
    snprintf(path, sizeof path, "%s/acprobe.txt", void_data_dir());
    if (stat(path, &st) || st.st_mtime == probe_mtime) return;
    probe_mtime = st.st_mtime;
    FILE *file = fopen(path, "r");
    if (!file) return;
    probe_count = 0;
    while (probe_count < 16 && fgets(probe_lines[probe_count], sizeof probe_lines[0], file)) {
        char *line = probe_lines[probe_count];
        line[strcspn(line, "\r\n#")] = 0;
        if (*line) probe_once[probe_count++] = 0;
    }
    fclose(file);
    memset(watch_last, 0, sizeof watch_last);
    memset(watch_object, 0, sizeof watch_object);
    void_log("[ac] probe: %d commands", probe_count);
}

static const char *type_of(uint32_t property, char *out, size_t size)
{
    if (!ac_object_name(ac_class(property), out, size)) snprintf(out, size, "?");
    return out;
}

static void value_text(uint32_t object, uint32_t property, char *out, size_t size)
{
    char type[64], name[96];
    uint32_t offset = ac_property_offset(property), value;
    type_of(property, type, sizeof type);
    if (offset > 0x10000u || !rd32(object + offset, &value)) { snprintf(out, size, "?"); return; }
    if (!strcmp(type, "BoolProperty")) snprintf(out, size, "%d", ac_read_bool(object, property));
    else if (!strcmp(type, "ByteProperty")) snprintf(out, size, "%u", value & 0xFF);
    else if (!strcmp(type, "FloatProperty")) { float f; memcpy(&f, &value, 4); snprintf(out, size, "%g", f); }
    else if (!strcmp(type, "NameProperty")) { ac_name_text(value, name, sizeof name); snprintf(out, size, "'%s'", name); }
    else if (!strcmp(type, "ObjectProperty") || !strcmp(type, "ClassProperty") || !strcmp(type, "ComponentProperty")) {
        if (!value) snprintf(out, size, "None");
        else if (ac_object_name(value, name, sizeof name)) snprintf(out, size, "%s", name);
        else snprintf(out, size, "%08X", value);
    } else if (!strcmp(type, "ArrayProperty")) snprintf(out, size, "[%u]", at(object + offset + 4));
    else snprintf(out, size, "%08X", value);
}

static int live(uint32_t object)
{
    char name[96];
    return ac_object_name(object, name, sizeof name) && strncmp(name, "Default__", 9);
}

static void probe_run(int line, int periodic)
{
    char copy[256], *words[12];
    int n = 0;
    snprintf(copy, sizeof copy, "%s", probe_lines[line]);
    for (char *word = strtok(copy, " \t"); word && n < 12; word = strtok(NULL, " \t")) words[n++] = word;
    if (n < 2) return;
    int watch = !strcmp(words[0], "watch");
    if (watch != periodic || (!watch && probe_once[line])) return;
    probe_once[line] = 1;
    uint32_t cls = ac_find(words[1], "Class");
    if (!cls) { if (!watch) void_log("[ac] %s: no class %s", words[0], words[1]); return; }
    char name[96], type[64], text[96], outer[96];
    if (!strcmp(words[0], "props")) {
        for (uint32_t c = cls; c; c = at(c + ac.super)) {
            ac_object_name(c, name, sizeof name);
            void_log("[ac] class %s", name);
            for (uint32_t f = at(c + ac.children); f; f = at(f + ac.next)) {
                ac_object_name(f, name, sizeof name); type_of(f, type, sizeof type);
                if (strcmp(type, "Function") && strcmp(type, "State") && strcmp(type, "Const") && strcmp(type, "Enum") &&
                    strcmp(type, "ScriptStruct"))
                    void_log("[ac]   +%04X %s %s mask %X", ac_property_offset(f), type, name,
                             !strcmp(type, "BoolProperty") ? ac_bool_mask(f) : 0);
            }
            if (at(c + ac.super) == c) break;
        }
        return;
    }
    uint32_t properties[10] = {0};
    for (int i = 2; i < n; ++i) properties[i - 2] = ac_property(cls, words[i]);
    int slot = 0;
    for (uint32_t i = 0; i < ac.count && slot < 64; ++i) {
        uint32_t object = at(ac.objects + i * 4);
        if (!live(object) || !ac_is_a(ac_class(object), words[1])) continue;
        ac_object_name(object, name, sizeof name);
        ac_object_name(ac_class(object), type, sizeof type);
        if (!ac_object_name(ac_outer(object), outer, sizeof outer)) snprintf(outer, sizeof outer, "-");
        if (!watch) { void_log("[ac] %s %s %08X class %s outer %s", words[1], name, object, type, outer); ++slot; continue; }
        char line_text[600];
        int length = snprintf(line_text, sizeof line_text, "%s", "");
        for (int p = 0; p < n - 2 && length < (int)sizeof line_text - 100; ++p) {
            if (!properties[p]) snprintf(text, sizeof text, "(none)");
            else value_text(object, properties[p], text, sizeof text);
            length += snprintf(line_text + length, sizeof line_text - length, " %s=%s", words[p + 2], text);
        }
        uint32_t hash = 2166136261u;
        for (const char *c = line_text; *c; ++c) hash = (hash ^ (uint8_t)*c) * 16777619u;
        char key[96];
        snprintf(key, sizeof key, "%08X", hash);
        if (watch_object[line][slot] != object || strcmp(watch_last[line][slot], key)) {
            watch_object[line][slot] = object;
            snprintf(watch_last[line][slot], sizeof watch_last[0][0], "%s", key);
            void_log("[ac] %s %s (%s):%s", words[1], name, type, line_text);
        }
        ++slot;
    }
}

void ac_probe_tick(void)
{
    uint64_t now = void_monotonic_ns();
    if (now - probe_checked > UINT64_C(1000000000)) { probe_checked = now; probe_reload(); }
    if (!probe_count || !ac_ready()) return;
    for (int i = 0; i < probe_count; ++i) probe_run(i, 0);
    if (now - probe_watched > UINT64_C(250000000)) {
        probe_watched = now;
        for (int i = 0; i < probe_count; ++i) probe_run(i, 1);
    }
}

/* ------------------------------------------------------------- gameplay state
 * Whether the player is in control of Batman (or another playable character), for the touch pad
 * (GameActivity.nativeTouchPadState). Gameplay: a player controller with a pawn, no focusable
 * Scaleform menu open, the world not paused, no Bink movie, and either not in cinematic mode or a
 * Kismet help prompt asking for input (tutorials run inside cinematic mode and wait for buttons). */
static struct {
    int resolved;
    uint32_t pc_class, gfx_class, world_class, front_class, kismet_class, back_class, pawn_class;
    uint32_t pawn, cinematic, cinematic_mask, bink, bink_mask, hud_prompt, from_kismet, minigame;
    uint32_t open, open_mask, focus, focus_mask, pauser;
    /* Optional contextual gameplay properties (Phase 4): 0 when absent. */
    uint32_t crouch, crouch_mask;
    uint32_t glide, glide_mask;
    uint32_t combat_bool, combat_bool_mask;   /* RPawnPlayer.bIsCurrentCombatant */
    uint32_t combat_move;                     /* RPawnPlayer.CombatMove (ObjectProperty) */
    uint32_t combat_score;                    /* RPlayerController.CombatCameraScore (FloatProperty) */
    uint32_t forensic_device;                 /* RPlayerController.CurrentForensicsDevice (ObjectProperty) */
    uint32_t forensic_bloom;                  /* RPlayerController.ForensicsBloomValue (FloatProperty) */
    uint32_t pc, movies[48], worlds[16];
    int movie_count, world_count;
    uint64_t polled, scanned;
} gp;
static int gameplay_state = AC_STATE_UNKNOWN;

static int class_chain_has(uint32_t cls, uint32_t wanted)
{
    for (unsigned depth = 0; cls && depth < 64; ++depth) {
        if (cls == wanted) return 1;
        uint32_t next = at(cls + ac.super);
        if (next == cls) return 0;
        cls = next;
    }
    return 0;
}

static int instance_of(uint32_t object, uint32_t cls)
{
    char name[16];
    return cls && is_object(object) && class_chain_has(at(object + ac.cls), cls) &&
        ac_name_text(at(object + ac.name), name, sizeof name) && strncmp(name, "Default__", 9);
}

static int float_gt(uint32_t object, uint32_t offset, float threshold)
{
    uint32_t raw;
    if (!offset || !rd32(object + offset, &raw)) return 0;
    float value;
    memcpy(&value, &raw, sizeof value);
    return value > threshold;
}

static int gp_resolve(void)
{
    uint32_t pc = ac_find("RPlayerController", "Class"), gfx = ac_find("GFxMoviePlayer", "Class");
    uint32_t world = ac_find("WorldInfo", "Class"), prompt = ac_find("RHUDPrompt", "Class");
    if (!pc || !gfx || !world || !prompt) return 0;   /* not loaded yet */
    uint32_t p_pawn = ac_property(pc, "Pawn"), p_cine = ac_property(pc, "bCinematicMode"),
        p_bink = ac_property(pc, "bInBink"), p_prompt = ac_property(pc, "HUDPrompt"),
        p_kismet = ac_property(prompt, "FromKismet"), p_open = ac_property(gfx, "bMovieIsOpen"),
        p_focus = ac_property(gfx, "bAllowFocus"), p_pauser = ac_property(world, "Pauser");
    if (!p_pawn || !p_cine || !p_bink || !p_prompt || !p_kismet || !p_open || !p_focus || !p_pauser) {
        void_log("[ac] gameplay: missing properties %X %X %X %X %X %X %X %X", p_pawn, p_cine, p_bink, p_prompt,
                 p_kismet, p_open, p_focus, p_pauser);
        return -1;
    }
    gp.pc_class = pc; gp.gfx_class = gfx; gp.world_class = world;
    gp.front_class = ac_find("RGFxMovieFrontMost", "Class");   /* the prompt bar, the saving icon, fades */
    gp.kismet_class = ac_find("RGFxMovieKismetBase", "Class");   /* screens a level opens (a new gadget) */
    gp.back_class = ac_find("RGFxMovieBackScreen", "Class");   /* map, Enigma, WayneTech... (Back in play) */
    gp.pawn_class = ac_find("RPawnPlayer", "Class");
    if (!gp.pawn_class) gp.pawn_class = ac_find("Pawn", "Class");
    gp.pawn = ac_property_offset(p_pawn);
    gp.cinematic = ac_property_offset(p_cine); gp.cinematic_mask = ac_bool_mask(p_cine);
    gp.bink = ac_property_offset(p_bink); gp.bink_mask = ac_bool_mask(p_bink);
    gp.hud_prompt = ac_property_offset(p_prompt); gp.from_kismet = ac_property_offset(p_kismet);
    gp.open = ac_property_offset(p_open); gp.open_mask = ac_bool_mask(p_open);
    gp.focus = ac_property_offset(p_focus); gp.focus_mask = ac_bool_mask(p_focus);
    gp.pauser = ac_property_offset(p_pauser);
    uint32_t p_minigame = ac_property(pc, "MinigameMovie");   /* optional: the sequencer's movie while it runs */
    gp.minigame = p_minigame ? ac_property_offset(p_minigame) : 0;
    /* Optional contextual gameplay signals (Phase 4). */
    uint32_t p_crouch = gp.pawn_class ? ac_property(gp.pawn_class, "bIsCrouched") : 0;
    if (p_crouch) { gp.crouch = ac_property_offset(p_crouch); gp.crouch_mask = ac_bool_mask(p_crouch); }
    uint32_t p_glide = gp.pawn_class ? ac_property(gp.pawn_class, "bGliding") : 0;
    if (p_glide) { gp.glide = ac_property_offset(p_glide); gp.glide_mask = ac_bool_mask(p_glide); }
    uint32_t p_cbool = gp.pawn_class ? ac_property(gp.pawn_class, "bIsCurrentCombatant") : 0;
    if (p_cbool) { gp.combat_bool = ac_property_offset(p_cbool); gp.combat_bool_mask = ac_bool_mask(p_cbool); }
    uint32_t p_cmove = gp.pawn_class ? ac_property(gp.pawn_class, "CombatMove") : 0;
    if (p_cmove) gp.combat_move = ac_property_offset(p_cmove);
    uint32_t p_cscore = ac_property(pc, "CombatCameraScore");
    if (p_cscore) gp.combat_score = ac_property_offset(p_cscore);
    uint32_t p_fdev = ac_property(pc, "CurrentForensicsDevice");
    if (p_fdev) gp.forensic_device = ac_property_offset(p_fdev);
    uint32_t p_fbloom = ac_property(pc, "ForensicsBloomValue");
    if (p_fbloom) gp.forensic_bloom = ac_property_offset(p_fbloom);
    void_log("[ac] gameplay: Pawn+%X bCinematicMode+%X/%X bInBink+%X/%X HUDPrompt+%X FromKismet+%X "
             "bMovieIsOpen+%X/%X bAllowFocus+%X/%X Pauser+%X", gp.pawn, gp.cinematic, gp.cinematic_mask, gp.bink,
             gp.bink_mask, gp.hud_prompt, gp.from_kismet, gp.open, gp.open_mask, gp.focus, gp.focus_mask, gp.pauser);
    void_log("[ac] context: crouch+%X/%X glide+%X/%X combat(%X/%X move+%X score+%X) det(dev+%X bloom+%X)",
             gp.crouch, gp.crouch_mask, gp.glide, gp.glide_mask, gp.combat_bool, gp.combat_bool_mask,
             gp.combat_move, gp.combat_score, gp.forensic_device, gp.forensic_bloom);
    return 1;
}

/* What each class is to the scan (1 controller, 2 movie, 3 world info, 4 none), by class pointer:
 * a few thousand classes against ~115k objects keeps the pass to one hash lookup per object. */
static struct { uint32_t cls; uint8_t kind; } gp_kinds[8192];

static int gp_kind(uint32_t cls)
{
    uint32_t slot = (cls >> 2) * 2654435761u >> 19;
    for (unsigned probe = 0; probe < 8192; ++probe, slot = (slot + 1) & 8191) {
        if (gp_kinds[slot].cls == cls) return gp_kinds[slot].kind;
        if (gp_kinds[slot].cls) continue;
        int kind = class_chain_has(cls, gp.pc_class) ? 1 : class_chain_has(cls, gp.gfx_class) ? 2 :
            class_chain_has(cls, gp.world_class) ? 3 : 4;
        gp_kinds[slot].cls = cls; gp_kinds[slot].kind = (uint8_t)kind;
        return kind;
    }
    memset(gp_kinds, 0, sizeof gp_kinds);   /* full: start over */
    return 4;
}

/* The player controller, the Scaleform movies and the world infos, found by one pass over the objects. */
static void gp_scan(void)
{
    gp.pc = 0; gp.movie_count = gp.world_count = 0;
    uint32_t count = ac_object_count();
    for (uint32_t i = 0; i < count; ++i) {
        uint32_t object = at(ac.objects + i * 4), cls;
        if (!object || !rd32(object + ac.cls, &cls) || !cls) continue;
        int kind = gp_kind(cls), pc = kind == 1, movie = kind == 2, world = kind == 3;
        if ((!pc && !movie && !world) || !instance_of(object, cls)) continue;
        if (pc && !gp.pc) gp.pc = object;
        else if (movie && gp.movie_count < 48) gp.movies[gp.movie_count++] = object;
        else if (world && gp.world_count < 16) gp.worlds[gp.world_count++] = object;
    }
}

static int flag(uint32_t object, uint32_t offset, uint32_t mask)
{
    uint32_t value;
    return rd32(object + offset, &value) && (value & mask);
}

int ac_gameplay_state(void) { return __atomic_load_n(&gameplay_state, __ATOMIC_ACQUIRE); }

/* Button bar. The game's button prompts (B Back, A Select...) are small for a finger on a handheld. They are
 * drawn by the front-most overlay (RGFxMovieFrontMost, which also has the saving icon and the fades), whose
 * Flash root is scaled by the launcher's "button_bar_scale" percent (100-120) about the middle of its bottom edge, so the
 * bar grows up and stays whole on the screen: _root._xscale/_yscale and _root._x/_y through the movie player's
 * SetVariableNumber (virtual +0x17C, (const FString&, float)), the stage from Scaleform's GetVisibleFrameRect
 * (movie view virtual +0x7C, GRectF in stage units). The overlay is made once at startup and stays, so it is
 * scaled again on each tick (100 ms) for its first 2 s only (a screen may set its root once after it opens;
 * setting it later, even to the same values, can lose a click in progress). The menus themselves keep their
 * size (the user's choice). (Scaling the menus too, about the bar's top edge, worked but showed each new
 * screen at its own size for a moment first; a viewport larger than the screen drew nothing.) */
#define GFX_SET_VARIABLE_NUMBER 0x17Cu
#define GFX_VIEW_VISIBLE_FRAME_RECT 0x7Cu
static int bar_scale = -1;   /* percent */
static uint32_t scaled_view[8];   /* FGFxMovie of each overlay scaled, a ring, with when it was first scaled */
static uint64_t scaled_since[8];
static unsigned scaled_next;
static uint32_t path_xscale, path_yscale, path_x, path_y, frame_rect;

/* An FString for a constant path, in guest memory for the game's lifetime. */
static uint32_t guest_fstring(const char *text)
{
    uint32_t length = (uint32_t)strlen(text) + 1, data = void_galloc(length * 2), fstring = void_galloc(12);
    if (!data || !fstring) return 0;
    for (uint32_t i = 0; i < length; ++i) MEM16(data + 2 * i) = (uint8_t)text[i];
    MEM32(fstring) = data; MEM32(fstring + 4) = length; MEM32(fstring + 8) = length;
    return fstring;
}

static void set_number(uint32_t movie, uint32_t path, float value)
{
    uint32_t args[2] = {path, 0};
    memcpy(&args[1], &value, 4);
    (void)void_call_guest_this(at(at(movie) + GFX_SET_VARIABLE_NUMBER), movie, 2, args);
}

static void bar_zoom(void)
{
    if (bar_scale < 0) {
        const char *option = getenv("PORT_OPTION_BUTTON_BAR_SCALE");
        int value = option && *option ? atoi(option) : 120;
        bar_scale = value >= 100 && value <= 120 ? value : 120;
        void_log("[ac] button bar scale %d%%", bar_scale);
        if (bar_scale != 100) {
            path_xscale = guest_fstring("_root._xscale"); path_yscale = guest_fstring("_root._yscale");
            path_x = guest_fstring("_root._x"); path_y = guest_fstring("_root._y"); frame_rect = void_galloc(16);
        }
    }
    if (bar_scale == 100 || !gp.front_class || !path_xscale || !path_yscale || !path_x || !path_y || !frame_rect) return;
    for (int i = 0; i < gp.movie_count; ++i) {
        uint32_t movie = gp.movies[i];
        if (!instance_of(movie, gp.gfx_class) || at(movie + ac.cls) != gp.front_class) continue;
        uint32_t movie_data = at(movie + 0x2C), view = movie_data ? at(movie_data + 0x34) : 0;
        if (!view || !at(view)) continue;
        int seen = -1;
        for (unsigned k = 0; k < 8; ++k) if (scaled_view[k] == movie_data) seen = (int)k;
        if (seen >= 0 && void_monotonic_ns() - scaled_since[seen] > UINT64_C(2000000000)) continue;
        memset(GPTR(frame_rect), 0, 16);
        (void)void_call_guest_this(at(at(view) + GFX_VIEW_VISIBLE_FRAME_RECT), view, 1, &frame_rect);
        float frame[4];
        memcpy(frame, GPTR(frame_rect), 16);
        if (!(frame[2] > frame[0]) || !(frame[3] > frame[1]) || frame[2] - frame[0] > 10000) continue;   /* not ready */
        float scale = bar_scale / 100.0f, cx = (frame[0] + frame[2]) / 2, cy = frame[3];
        set_number(movie, path_xscale, 100 * scale);
        set_number(movie, path_yscale, 100 * scale);
        set_number(movie, path_x, cx * (1 - scale));
        set_number(movie, path_y, cy * (1 - scale));
        if (seen >= 0) continue;
        scaled_since[scaled_next % 8] = void_monotonic_ns();
        scaled_view[scaled_next++ % 8] = movie_data;
        void_log("[ac] button bar %d%% about %.0f,%.0f (frame %.0f,%.0f-%.0f,%.0f)", bar_scale, cx, cy,
                 frame[0], frame[1], frame[2], frame[3]);
    }
}

void ac_gameplay_tick(void)
{
    uint64_t now = void_monotonic_ns();
    if (now - gp.polled < UINT64_C(100000000)) return;
    gp.polled = now;
    int state = AC_STATE_UNKNOWN;
    uint32_t menu_movie = 0;   /* the focused movie that makes this a menu, named in the log */
    int back_screen = 0;   /* the back screen holds the focus: it pauses the world but is not a menu */
    if (gp.resolved >= 0 && ac_ready()) {
        if (!gp.resolved) gp.resolved = gp_resolve();
        if (gp.resolved == 1) {
            /* Objects come and go with map loads: rescan every 2 s (0.5 s outside play, where menus open and
             * close), or at once when the controller is gone. */
            int playing = gameplay_state > 0 && (gameplay_state & AC_STATE_GAMEPLAY);
            if (now - gp.scanned > (playing ? UINT64_C(2000000000) : UINT64_C(500000000)) ||
                !instance_of(gp.pc, gp.pc_class)) {
                gp.scanned = now; gp_scan();
            }
            state = 0;
            if (!instance_of(gp.pc, gp.pc_class)) state |= AC_STATE_NO_PLAYER;
            else {
                uint32_t pawn = at(gp.pc + gp.pawn);
                int has_combat = gp.combat_bool_mask || gp.combat_move || gp.combat_score;
                int in_combat = 0;
                if (!pawn) state |= AC_STATE_NO_PLAYER;
                else if (is_object(pawn)) {
                    if (gp.crouch_mask && flag(pawn, gp.crouch, gp.crouch_mask)) state |= AC_STATE_CROUCH;
                    if (gp.glide_mask && flag(pawn, gp.glide, gp.glide_mask)) state |= AC_STATE_GLIDE;
                    if (gp.combat_bool_mask && flag(pawn, gp.combat_bool, gp.combat_bool_mask)) in_combat = 1;
                    if (gp.combat_move && is_object(at(pawn + gp.combat_move))) in_combat = 1;
                }
                if (gp.combat_score && float_gt(gp.pc, gp.combat_score, 0.01f)) in_combat = 1;
                if (has_combat) {
                    state |= AC_STATE_HAS_COMBAT;
                    if (in_combat) state |= AC_STATE_COMBAT;
                }
                if (gp.forensic_device || gp.forensic_bloom) {
                    state |= AC_STATE_HAS_DETECTIVE;
                    int det = (gp.forensic_bloom && float_gt(gp.pc, gp.forensic_bloom, 0.01f)) ||
                        (gp.forensic_device && is_object(at(gp.pc + gp.forensic_device)));
                    if (det) state |= AC_STATE_DETECTIVE;
                }
                if (flag(gp.pc, gp.bink, gp.bink_mask)) state |= AC_STATE_MOVIE;
                /* The cryptographic sequencer (RGFxMovieResonatorMinigame): the controller holds its movie
                 * while it runs and drops it after. The movie never takes the focus, so it is play. */
                uint32_t minigame = gp.minigame ? at(gp.pc + gp.minigame) : 0;
                if (minigame && instance_of(minigame, gp.gfx_class) && flag(minigame, gp.open, gp.open_mask))
                    state |= AC_STATE_MINIGAME;
                if (flag(gp.pc, gp.cinematic, gp.cinematic_mask)) {
                    uint32_t prompt = at(gp.pc + gp.hud_prompt);
                    state |= is_object(prompt) && at(prompt + gp.from_kismet) ? AC_STATE_PROMPT : AC_STATE_CINEMATIC;
                }
            }
            for (int i = 0; i < gp.movie_count; ++i)
                if (instance_of(gp.movies[i], gp.gfx_class) && flag(gp.movies[i], gp.open, gp.open_mask) &&
                    flag(gp.movies[i], gp.focus, gp.focus_mask)) {
                    menu_movie = gp.movies[i];
                    /* A screen a level opens (a new gadget: "Continue (A)") waits for the pad's buttons, not
                     * the mouse: it is play, so the touch pad stays. The front end's screens are RGFxMovieUI_*
                     * and the pause menu also pauses the world. */
                    if (gp.kismet_class && class_chain_has(at(menu_movie + ac.cls), gp.kismet_class)) continue;
                    /* The back screen (map, Enigma, WayneTech, Riddler wheel puzzles) is driven by the pad's
                     * buttons, some of which the mouse cannot reach (stick clicks turn the wheels, the triggers
                     * zoom the map): the touch pad stays there. Only the front end and the pause menu hide it. */
                    if (gp.back_class && class_chain_has(at(menu_movie + ac.cls), gp.back_class)) { back_screen = 1; continue; }
                    state |= AC_STATE_MENU;
                    break;
                }
            for (int i = 0; i < gp.world_count && !back_screen; ++i)
                if (instance_of(gp.worlds[i], gp.world_class) && at(gp.worlds[i] + gp.pauser)) { state |= AC_STATE_PAUSED; break; }
            /* The back screen has no camera: its right stick turns the Riddler wheels (Enigma) and scrolls, held
             * like a stick, so the touch pad's right side becomes a floating stick there, as in the sequencer. */
            if (back_screen) state |= AC_STATE_MINIGAME;
            bar_zoom();
        }
    }
    int gameplay_ok = AC_STATE_PROMPT | AC_STATE_MINIGAME | AC_STATE_COMBAT | AC_STATE_CROUCH |
        AC_STATE_GLIDE | AC_STATE_DETECTIVE | AC_STATE_HAS_COMBAT | AC_STATE_HAS_DETECTIVE;
    if (state >= 0 && !(state & ~gameplay_ok)) state |= AC_STATE_GAMEPLAY;
    /* Which movie holds the focus, by class and name: in-game screens (a new gadget) are told apart from the
     * front end and the pause menu by it. */
    static uint32_t logged_movie;
    if (menu_movie != logged_movie) {
        logged_movie = menu_movie;
        char movie[64] = "", movie_class[64] = "";
        if (menu_movie) {
            ac_object_name(menu_movie, movie, sizeof movie);
            ac_object_name(ac_class(menu_movie), movie_class, sizeof movie_class);
            void_log("[ac] focused movie %s %s", movie_class, movie);
        }
    }
    int before = __atomic_exchange_n(&gameplay_state, state, __ATOMIC_ACQ_REL);
    if (before != state) {
        static const char *const names[] = {"gameplay", "prompt", "no-player", "movie", "cinematic", "menu", "paused",
                                              "minigame", "combat", "crouch", "glide", "detective"};
        char text[160] = "unknown";
        if (state >= 0) {
            int length = 0;
            text[0] = 0;
            for (int bit = 0; bit < 12; ++bit)
                if (state & (1 << bit)) length += snprintf(text + length, sizeof text - length, " %s", names[bit]);
        }
        void_log("[ac] state%s%s", state >= 0 ? "" : " ", text);
    }
}
