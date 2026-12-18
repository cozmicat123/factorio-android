#define _POSIX_C_SOURCE 200809L
#include <assert.h>
#include <dlfcn.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef int32_t (*dynapi_entry_fn)(uint32_t apiver, void *table, uint32_t tablesize);

static const char *const k_expected_procs[] = {
#define SDL_DYNAPI_PROC(rc, fn, params, args, ret) #fn,
#include "SDL_dynapi_procs.h"
#undef SDL_DYNAPI_PROC
};

static size_t find_proc_index(const char *name) {
    size_t n = sizeof(k_expected_procs) / sizeof(k_expected_procs[0]);
    for (size_t i = 0; i < n; i++) {
        if (strcmp(k_expected_procs[i], name) == 0) {
            return i;
        }
    }
    fprintf(stderr, "Symbol %s not found in SDL_dynapi_procs.h\n", name);
    abort();
}

int main(int argc, char **argv) {
    if (argc < 3) {
        fprintf(stderr, "Usage: %s <libSDL3_bridge.so> <libmock_sdl3.so>\n", argv[0]);
        return 2;
    }

    void *bridge = dlopen(argv[1], RTLD_NOW);
    if (!bridge) {
        fprintf(stderr, "dlopen(%s) failed: %s\n", argv[1], dlerror());
        return 1;
    }
    dynapi_entry_fn entry = (dynapi_entry_fn)dlsym(bridge, "SDL_DYNAPI_entry");
    assert(entry != NULL);

    const size_t total = sizeof(k_expected_procs) / sizeof(k_expected_procs[0]);
    assert(total >= 1270);

    void **table = (void **)calloc(total, sizeof(void *));
    assert(table != NULL);

    /* Reject bad API version, NULL table, unaligned size, oversized table */
    assert(entry(1u, table, (uint32_t)(total * sizeof(void *))) == -1);
    assert(entry(3u, table, (uint32_t)(total * sizeof(void *))) == -1);
    assert(entry(2u, NULL, (uint32_t)(total * sizeof(void *))) == -1);
    assert(entry(2u, table, (uint32_t)(sizeof(void *) + 1u)) == -1);
    assert(entry(2u, table, (uint32_t)((total + 1u) * sizeof(void *))) == -1);

    /* Reject missing target library */
    assert(setenv("FACTORIO_SDL_LIBRARY", "/nonexistent/libSDL3_missing.so", 1) == 0);
    assert(entry(2u, table, (uint32_t)(total * sizeof(void *))) == -1);

    /* Valid target library resolves exact jump-table slots */
    assert(setenv("FACTORIO_SDL_LIBRARY", argv[2], 1) == 0);
    assert(entry(2u, table, (uint32_t)(total * sizeof(void *))) == 0);

    size_t idx_init = find_proc_index("SDL_Init");
    size_t idx_quit = find_proc_index("SDL_Quit");
    size_t idx_ver = find_proc_index("SDL_GetVersion");

    assert(table[idx_init] != NULL);
    assert(table[idx_quit] != NULL);
    assert(table[idx_ver] != NULL);

    typedef int (*init_fn)(uint32_t);
    typedef int (*ver_fn)(void);
    assert(((init_fn)table[idx_init])(0x20u) == 42);
    assert(((ver_fn)table[idx_ver])() == 3004000);

    free(table);
    dlclose(bridge);
    printf("PASS: test_sdl3_bridge (%zu DYNAPI slots verified)\n", total);
    return 0;
}
