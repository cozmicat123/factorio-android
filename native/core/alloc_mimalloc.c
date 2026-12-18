#include "loader.h"

#include <errno.h>
#include <malloc.h>
#include <mimalloc.h>
#include <stdlib.h>
#include <string.h>

static void *s_malloc(size_t sz) {
    return mi_malloc(sz);
}

static void *s_calloc(size_t n, size_t sz) {
    return mi_calloc(n, sz);
}

static void *s_realloc(void *ptr, size_t sz) {
    if (!ptr) {
        return mi_malloc(sz);
    }
    if (mi_any_heap_contains(ptr)) {
        return mi_realloc(ptr, sz);
    }
    /* Pointer allocated by Bionic libc (e.g., realpath/strdup/getcwd) */
    if (sz == 0) {
        free(ptr);
        return NULL;
    }
    size_t old_sz = malloc_usable_size(ptr);
    void *dst = mi_malloc(sz);
    if (!dst) {
        return NULL;
    }
    memcpy(dst, ptr, old_sz < sz ? old_sz : sz);
    free(ptr);
    return dst;
}

static void s_free(void *ptr) {
    if (!ptr) {
        return;
    }
    if (mi_any_heap_contains(ptr)) {
        mi_free(ptr);
    } else {
        free(ptr);
    }
}

static int s_posix_memalign(void **memptr, size_t alignment, size_t size) {
    return mi_posix_memalign(memptr, alignment, size);
}

static void *s_aligned_alloc(size_t alignment, size_t size) {
    return mi_aligned_alloc(alignment, size);
}

static void *s_memalign(size_t alignment, size_t size) {
    return mi_malloc_aligned(size, alignment);
}

static size_t s_malloc_usable_size(void *ptr) {
    if (!ptr) {
        return 0;
    }
    if (mi_any_heap_contains(ptr)) {
        return mi_usable_size(ptr);
    }
    return malloc_usable_size(ptr);
}

static int s_malloc_trim(size_t pad) {
    (void)pad;
    mi_collect(true);
    return 1;
}

void fa_alloc_init(void) {
    mi_option_set(mi_option_purge_delay, 250);
}

#define A(n, f) { (n), (void *)(f) }
static const struct {
    const char *name;
    void *fn;
} k_alloc_syms[] = {
    A("malloc", s_malloc),
    A("calloc", s_calloc),
    A("realloc", s_realloc),
    A("free", s_free),
    A("posix_memalign", s_posix_memalign),
    A("aligned_alloc", s_aligned_alloc),
    A("memalign", s_memalign),
    A("malloc_usable_size", s_malloc_usable_size),
    A("malloc_trim", s_malloc_trim),
};
#undef A

void *fa_alloc_lookup(const char *name) {
    for (size_t i = 0; i < sizeof(k_alloc_syms) / sizeof(k_alloc_syms[0]); i++) {
        if (strcmp(k_alloc_syms[i].name, name) == 0) {
            return k_alloc_syms[i].fn;
        }
    }
    return NULL;
}
