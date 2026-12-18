#ifndef FACTORIO_ANDROID_LOADER_H
#define FACTORIO_ANDROID_LOADER_H

#include <elf.h>
#include <limits.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* AArch64 Bionic TLS_SLOT_APP (official app slot since API 29, AOSP tls_defines.h) */
#define FA_TLS_SLOT 2

typedef struct fa_image {
    char path[PATH_MAX];
    uint8_t *file;
    size_t file_size;

    uint8_t *base;
    size_t span;

    uint8_t *tramp;
    size_t tramp_size;
    size_t tramp_used;

    const Elf64_Phdr *phdr;
    uint16_t phnum;
    Elf64_Dyn *dyn;
    uintptr_t entry;
    uintptr_t eh_frame_hdr;

    uintptr_t exec_lo;
    uintptr_t exec_hi;

    uintptr_t tls_vaddr;
    size_t tls_filesz;
    size_t tls_memsz;
    size_t tls_align;
    int tls_sites;

    const Elf64_Sym *symtab;
    size_t nsyms;
    const char *strtab;
    const Elf64_Sym **funcs;
    size_t nfuncs;

    int unresolved_count;
} fa_image;

/* Logging */
void fa_log(const char *fmt, ...) __attribute__((format(printf, 1, 2)));
void fa_die(const char *fmt, ...) __attribute__((noreturn, format(printf, 1, 2)));

/* Allocator bridge (mimalloc v3.7.2 + Bionic fallback guard) */
void fa_alloc_init(void);
void *fa_alloc_lookup(const char *name);

/* 2-layer Bionic ABI shim (Layer 2 overrides -> Layer 1 BionicExtras -> Bionic) */
void fa_shim_init(const fa_image *img, const char *bionic_extras_path);
void *fa_shim_lookup(const char *name);
void *fa_bionic_lookup(const char *name);
const fa_image *fa_active_image(void);

/* AArch64 local-exec TLS redirection */
void fa_tls_setup(const fa_image *img);
int fa_tls_patch(fa_image *img, uint8_t *base, uintptr_t lo, uintptr_t hi);
void *fa_tls_alloc(void);

/* In-process ELF loader & runner */
int fa_elf_load(fa_image *img, const char *path, const char *bionic_extras_path);
const Elf64_Sym *fa_elf_find_sym(const fa_image *img, const char *name);
uintptr_t fa_elf_find_symbol(const fa_image *img, const char *name);
const Elf64_Sym *fa_elf_symbol_at(const fa_image *img, uintptr_t addr);
void fa_elf_run_init(const fa_image *img, int argc, char **argv, char **envp);
int fa_elf_run(const char *binary_path, const char *bionic_extras_path, int argc, char **argv);

#ifdef __cplusplus
}
#endif

#endif /* FACTORIO_ANDROID_LOADER_H */
