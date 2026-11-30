/* Arkham City: every lifted image (the unpacked BatmanAC.exe, the VC9 CRT from WinSxS and the game's DLLs as the
 * lift prepared them, generated/input found through the builder's -I<generated>) is linked into the library.
 * pe_images.c checks them like the UT3 port checked its files: a stale object of this file, whose cache key does
 * not cover the included bytes, fails that check. */
#include <stddef.h>
#include <stdint.h>
#include <string.h>

#define LINKED(symbol, file) \
    ".globl " #symbol "\n.hidden " #symbol "\n.balign 16\n" #symbol ":\n.incbin \"" file "\"\n" \
    ".globl " #symbol "_end\n.hidden " #symbol "_end\n" #symbol "_end:\n"
__asm__(".pushsection .rodata.arkham_images,\"a\"\n"
#define PE_TABLE_LINKED
#include "pe_tables.inc"
#undef PE_TABLE_LINKED
        ".popsection\n");

#define PE_TABLE_SYMBOLS
#define LINKED_SYMBOL(file, symbol) \
    extern __attribute__((visibility("hidden"))) const uint8_t symbol[], symbol##_end[];
#include "pe_tables.inc"
#undef LINKED_SYMBOL

/* The linked image of a lifted module (modules.inc's file name); NULL for any other. */
const uint8_t *void_pe_builtin(const char *file, size_t *size)
{
#define LINKED_SYMBOL(name, symbol) \
    if (!strcmp(file, name)) { *size = (size_t)(symbol##_end - symbol); return symbol; }
#include "pe_tables.inc"
#undef LINKED_SYMBOL
    return NULL;
}
#undef PE_TABLE_SYMBOLS
