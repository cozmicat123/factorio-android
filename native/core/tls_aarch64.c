#include "loader.h"

#include <pthread.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

extern void fa_tls_slow(void);

static pthread_key_t g_tls_key;
static size_t g_block_size;
static size_t g_tcb_off;
static const uint8_t *g_tdata;
static size_t g_tdata_size;

static inline void **bionic_tp(void) {
    void **tp;
    __asm__ volatile("mrs %0, tpidr_el0" : "=r"(tp));
    return tp;
}

static void free_tls_block(void *block) {
    void **tp = bionic_tp();
    if (tp[FA_TLS_SLOT] == block) {
        tp[FA_TLS_SLOT] = NULL;
    }
    if (block) {
        munmap(block, g_block_size);
    }
}

void *fa_tls_alloc(void) {
    void **tp = bionic_tp();
    if (tp[FA_TLS_SLOT]) {
        return tp[FA_TLS_SLOT];
    }
    uint8_t *block = mmap(NULL, g_block_size, PROT_READ | PROT_WRITE,
                          MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (block == MAP_FAILED) {
        fa_die("TLS block mmap (%zu bytes) failed", g_block_size);
    }
    if (g_tdata_size > 0) {
        memcpy(block + g_tcb_off, g_tdata, g_tdata_size);
    }
    tp[FA_TLS_SLOT] = block;
    pthread_setspecific(g_tls_key, block);
    return block;
}

void fa_tls_setup(const fa_image *img) {
    size_t pg = (size_t)sysconf(_SC_PAGESIZE);
    size_t align = img->tls_align < 16 ? 16 : img->tls_align;
    /* AArch64 Variant I TLS: 16-byte TCB followed by aligned static TLS block */
    g_tcb_off = (16 + align - 1) & ~(align - 1);
    g_block_size = (g_tcb_off + img->tls_memsz + pg - 1) & ~(pg - 1);
    g_tdata = img->tls_filesz ? (img->base + img->tls_vaddr) : NULL;
    g_tdata_size = img->tls_filesz;

    void **tp = bionic_tp();
    if (tp[FA_TLS_SLOT] != NULL) {
        fa_die("Bionic TLS_SLOT_APP (%d) is already occupied (%p)", FA_TLS_SLOT, tp[FA_TLS_SLOT]);
    }
    if (pthread_key_create(&g_tls_key, free_tls_block) != 0) {
        fa_die("pthread_key_create for TLS cleanup failed");
    }
}

static uint32_t encode_b(uintptr_t from, uintptr_t to) {
    intptr_t diff = (intptr_t)(to - from);
    if (diff >= (1LL << 27) || diff < -(1LL << 27) || (diff & 3) != 0) {
        fa_die("AArch64 branch out of range: 0x%lx -> 0x%lx",
               (unsigned long)from, (unsigned long)to);
    }
    return 0x14000000u | (((uint32_t)(diff >> 2)) & 0x03ffffffu);
}

int fa_tls_patch(fa_image *img, uint8_t *base, uintptr_t lo, uintptr_t hi) {
    /* Store shared 64-bit pointer to fa_tls_slow at start of trampoline region */
    size_t lit_off = (img->tramp_used + 7u) & ~(size_t)7u;
    if (lit_off + 8u > img->tramp_size) {
        fa_die("trampoline area too small for literal");
    }
    *(uint64_t *)(img->tramp + lit_off) = (uint64_t)(uintptr_t)&fa_tls_slow;
    img->tramp_used = lit_off + 8u;
    uintptr_t lit_addr = (uintptr_t)(img->tramp + lit_off);

    int count = 0;
    for (uintptr_t v = lo & ~(uintptr_t)3u; v + 4u <= hi; v += 4u) {
        uint32_t *site = (uint32_t *)(base + v);
        uint32_t insn = *site;
        /* Match `mrs Xt, tpidr_el0` (0xd53bd040 | Rt, Rt = 0..30) */
        if ((insn & 0xffffffe0u) != 0xd53bd040u) {
            continue;
        }
        uint32_t r = insn & 0x1fu;
        if (r == 31u) {
            continue; /* xzr */
        }

        if (img->tramp_used + 64u > img->tramp_size) {
            fa_die("trampoline area exhausted at %d TLS sites", count);
        }
        uint32_t *t = (uint32_t *)(img->tramp + img->tramp_used);
        uintptr_t back = (uintptr_t)site + 4u;
        int k = 0;

        /* Fast path: read Bionic tpidr_el0, load slot FA_TLS_SLOT, return if non-NULL */
        t[k++] = 0xd53bd040u | r;                                      /* mrs xR, tpidr_el0 */
        t[k++] = 0xf9400000u | ((uint32_t)FA_TLS_SLOT << 10) | (r << 5) | r; /* ldr xR, [xR, #8*slot] */
        t[k++] = 0xb4000000u | (2u << 5) | r;                          /* cbz xR, slow (+8) */
        t[k] = encode_b((uintptr_t)&t[k], back);
        k++;

        /* Slow path: call fa_tls_slow(), place returned pointer in xR, preserve all other regs */
        if (r == 0u) {
            t[k++] = 0xf81f0ffeu; /* str x30, [sp, #-16]! */
        } else if (r == 30u) {
            t[k++] = 0xf81f0fe0u; /* str x0, [sp, #-16]! */
        } else {
            /* stp x30, x0, [sp, #-16]! */
            t[k++] = 0xa9800000u | (0x7eu << 15) | (0u << 10) | (31u << 5) | 30u;
        }

        intptr_t ldiff = (intptr_t)lit_addr - (intptr_t)&t[k];
        if (ldiff >= (1LL << 20) || ldiff < -(1LL << 20) || (ldiff & 3) != 0) {
            fa_die("TLS literal pool out of range");
        }
        t[k++] = 0x58000000u | (((uint32_t)(ldiff >> 2) & 0x7ffffu) << 5) | 30u; /* ldr x30, =fa_tls_slow */
        t[k++] = 0xd63f03c0u; /* blr x30 */

        if (r == 0u) {
            t[k++] = 0xf84107feu; /* ldr x30, [sp], #16 */
        } else if (r == 30u) {
            t[k++] = 0xaa0003feu; /* mov x30, x0 */
            t[k++] = 0xf84107e0u; /* ldr x0, [sp], #16 */
        } else {
            t[k++] = 0xaa0003e0u | r; /* mov xR, x0 */
            /* ldp x30, x0, [sp], #16 */
            t[k++] = 0xa8c00000u | (2u << 15) | (0u << 10) | (31u << 5) | 30u;
        }

        t[k] = encode_b((uintptr_t)&t[k], back);
        k++;

        *site = encode_b((uintptr_t)site, (uintptr_t)t);
        img->tramp_used = (img->tramp_used + (size_t)k * 4u + 7u) & ~(size_t)7u;
        count++;
    }
    return count;
}
