/*
 * Minimal SDL3_DYNAMIC_API bridge (libSDL3_bridge.so).
 *
 * Factorio Linux arm64 ships with SDL3_DYNAMIC_API enabled and calls
 * SDL_DYNAPI_entry(apiver=2, table, tablesize) when SDL3_DYNAMIC_API points
 * to this library. Because MojoSDL disables SDL_DYNAMIC_API on Android
 * (SDL_dynapi.h:51), this bridge builds the exact jump-table order directly
 * from third_party/MojoSDL/src/dynapi/SDL_dynapi_procs.h and resolves each
 * symbol from libSDL3.so via dlsym.
 */
#include <dlfcn.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>

#define FA_SDL_DYNAPI_VERSION 2u

static const char *const k_sdl_proc_names[] = {
#define SDL_DYNAPI_PROC(rc, fn, params, args, ret) #fn,
#include "SDL_dynapi_procs.h"
#undef SDL_DYNAPI_PROC
};

static const size_t k_sdl_proc_count =
    sizeof(k_sdl_proc_names) / sizeof(k_sdl_proc_names[0]);

__attribute__((visibility("default")))
int32_t SDL_DYNAPI_entry(uint32_t apiver, void *table, uint32_t tablesize);

__attribute__((visibility("default")))
int32_t SDL_DYNAPI_entry(uint32_t apiver, void *table, uint32_t tablesize) {
    if (apiver != FA_SDL_DYNAPI_VERSION) {
        fprintf(stderr, "[sdl3-bridge] unsupported SDL_DYNAPI apiver=%u (expected %u)\n",
                apiver, FA_SDL_DYNAPI_VERSION);
        return -1;
    }
    if (!table || (tablesize % sizeof(void *)) != 0) {
        fprintf(stderr, "[sdl3-bridge] invalid jump table (%p, %u bytes)\n", table, tablesize);
        return -1;
    }

    const size_t wanted = tablesize / sizeof(void *);
    if (wanted > k_sdl_proc_count) {
        fprintf(stderr, "[sdl3-bridge] requested %zu entries > bridge capacity %zu\n",
                wanted, k_sdl_proc_count);
        return -1;
    }

    const char *sdl_lib = getenv("FACTORIO_SDL_LIBRARY");
    if (!sdl_lib || !sdl_lib[0]) {
        sdl_lib = "libSDL3.so";
    }
    void *handle = dlopen(sdl_lib, RTLD_NOW | RTLD_GLOBAL);
    if (!handle) {
        fprintf(stderr, "[sdl3-bridge] dlopen(%s) failed: %s\n", sdl_lib, dlerror());
        return -1;
    }

    void **dst = (void **)table;
    size_t missing = 0;
    for (size_t i = 0; i < wanted; i++) {
        void *sym = dlsym(handle, k_sdl_proc_names[i]);
        if (sym) {
            dst[i] = sym;
        } else {
            missing++;
        }
    }
    if (missing > 0) {
        fprintf(stderr, "[sdl3-bridge] populated %zu/%zu entries from %s (%zu unavailable)\n",
                wanted - missing, wanted, sdl_lib, missing);
    }
    return 0;
}
