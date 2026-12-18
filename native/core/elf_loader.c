#define _GNU_SOURCE
#include "loader.h"

#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#define FA_TRAMP_SIZE (1u << 20)

static fa_image g_loaded_img;
static uint32_t *g_sym_hash;
static size_t g_sym_hash_mask;

static inline uintptr_t page_down(uintptr_t v, size_t pg) {
    return v & ~(uintptr_t)(pg - 1u);
}

static inline uintptr_t page_up(uintptr_t v, size_t pg) {
    return (v + pg - 1u) & ~(uintptr_t)(pg - 1u);
}

static int prot_from_pflags(uint32_t f) {
    return ((f & PF_R) ? PROT_READ : 0) |
           ((f & PF_W) ? PROT_WRITE : 0) |
           ((f & PF_X) ? PROT_EXEC : 0);
}

static const Elf64_Shdr *find_section(const fa_image *img, const char *name) {
    const Elf64_Ehdr *eh = (const Elf64_Ehdr *)img->file;
    if (eh->e_shoff == 0 || eh->e_shnum == 0 || eh->e_shstrndx >= eh->e_shnum) {
        return NULL;
    }
    const Elf64_Shdr *sh = (const Elf64_Shdr *)(img->file + eh->e_shoff);
    const char *names = (const char *)(img->file + sh[eh->e_shstrndx].sh_offset);
    for (uint16_t i = 0; i < eh->e_shnum; i++) {
        if (strcmp(names + sh[i].sh_name, name) == 0) {
            return &sh[i];
        }
    }
    return NULL;
}

static int cmp_sym_addr(const void *a, const void *b) {
    const Elf64_Sym *x = *(const Elf64_Sym *const *)a;
    const Elf64_Sym *y = *(const Elf64_Sym *const *)b;
    return (x->st_value < y->st_value) ? -1 : (x->st_value > y->st_value ? 1 : 0);
}

static uint32_t fnv1a(const char *s) {
    uint32_t h = 2166136261u;
    while (*s) {
        h = (h ^ (uint8_t)*s++) * 16777619u;
    }
    return h;
}

static void load_symtab(fa_image *img) {
    const Elf64_Shdr *st = find_section(img, ".symtab");
    if (!st) return;
    const Elf64_Ehdr *eh = (const Elf64_Ehdr *)img->file;
    const Elf64_Shdr *sh = (const Elf64_Shdr *)(img->file + eh->e_shoff);
    if (st->sh_link >= eh->e_shnum) return;

    img->symtab = (const Elf64_Sym *)(img->file + st->sh_offset);
    img->nsyms = st->sh_size / sizeof(Elf64_Sym);
    img->strtab = (const char *)(img->file + sh[st->sh_link].sh_offset);
    _Static_assert(sizeof(const Elf64_Sym *) == sizeof(void *), "pointer size mismatch");
    img->funcs = (const Elf64_Sym **)malloc(img->nsyms * sizeof(void *));
    if (!img->funcs) fa_die("OOM allocating func table");

    size_t cap = 1024;
    while (cap < img->nsyms * 2) cap <<= 1;
    g_sym_hash = (uint32_t *)calloc(cap, sizeof(*g_sym_hash));
    if (!g_sym_hash) fa_die("OOM allocating symbol hash");
    g_sym_hash_mask = cap - 1;

    for (size_t i = 0; i < img->nsyms; i++) {
        const Elf64_Sym *s = &img->symtab[i];
        if (!s->st_value) continue;
        if (ELF64_ST_TYPE(s->st_info) == STT_FUNC) {
            img->funcs[img->nfuncs++] = s;
        }
        const char *name = img->strtab + s->st_name;
        if (!name[0]) continue;
        for (size_t k = fnv1a(name) & g_sym_hash_mask;; k = (k + 1) & g_sym_hash_mask) {
            if (!g_sym_hash[k]) {
                g_sym_hash[k] = (uint32_t)i + 1u;
                break;
            }
            if (strcmp(img->strtab + img->symtab[g_sym_hash[k] - 1u].st_name, name) == 0) {
                break;
            }
        }
    }
    qsort(img->funcs, img->nfuncs, sizeof(void *), cmp_sym_addr);
}

const Elf64_Sym *fa_elf_find_sym(const fa_image *img, const char *name) {
    if (!img->nsyms || !g_sym_hash) return NULL;
    for (size_t k = fnv1a(name) & g_sym_hash_mask; g_sym_hash[k]; k = (k + 1) & g_sym_hash_mask) {
        const Elf64_Sym *s = &img->symtab[g_sym_hash[k] - 1u];
        if (strcmp(img->strtab + s->st_name, name) == 0) {
            return s;
        }
    }
    return NULL;
}

uintptr_t fa_elf_find_symbol(const fa_image *img, const char *name) {
    const Elf64_Sym *s = fa_elf_find_sym(img, name);
    return s ? ((uintptr_t)img->base + s->st_value) : 0;
}

const Elf64_Sym *fa_elf_symbol_at(const fa_image *img, uintptr_t addr) {
    if (addr < (uintptr_t)img->base || addr >= (uintptr_t)img->base + img->span || !img->nfuncs) {
        return NULL;
    }
    uintptr_t v = addr - (uintptr_t)img->base;
    size_t lo = 0, hi = img->nfuncs;
    while (hi - lo > 1) {
        size_t mid = (lo + hi) / 2;
        if (img->funcs[mid]->st_value <= v) lo = mid;
        else hi = mid;
    }
    const Elf64_Sym *s = img->funcs[lo];
    return (s->st_value <= v) ? s : NULL;
}

static void unresolved_trap(const char *name) {
    fa_die("called unresolved symbol: %s", name);
}

static void *make_unresolved_stub(fa_image *img, const char *name) {
    size_t off = (img->tramp_used + 7u) & ~(size_t)7u;
    if (off + 32u > img->tramp_size) {
        fa_die("trampoline area exhausted creating unresolved stub for %s", name);
    }
    uint32_t *p = (uint32_t *)(img->tramp + off);
    uint64_t *lit = (uint64_t *)(p + 4);
    img->tramp_used = off + 32u;
    p[0] = 0x58000090u; /* ldr x16, #16 -> lit[0] */
    p[1] = 0x580000a0u; /* ldr x0,  #20 -> lit[1] */
    p[2] = 0xd61f0200u; /* br  x16 */
    p[3] = 0xd503201fu; /* nop */
    lit[0] = (uint64_t)(uintptr_t)&unresolved_trap;
    lit[1] = (uint64_t)(uintptr_t)name;
    return p;
}

static void *resolve_symbol(fa_image *img, const Elf64_Sym *sym, const char *name) {
    void *p = fa_alloc_lookup(name);
    if (!p) p = fa_shim_lookup(name);
    if (!p) p = fa_bionic_lookup(name);
    if (p) return p;
    if (ELF64_ST_BIND(sym->st_info) == STB_WEAK) {
        return NULL;
    }
    fprintf(stderr, "[factorio-loader] UNRESOLVED import: %s\n", name);
    img->unresolved_count++;
    return make_unresolved_stub(img, name);
}

static void apply_relocations(fa_image *img) {
    Elf64_Rela *rela = NULL, *jmprel = NULL;
    size_t relasz = 0, jmprelsz = 0;
    const Elf64_Sym *dynsym = NULL;
    const char *dynstr = NULL;

    for (Elf64_Dyn *d = img->dyn; d->d_tag != DT_NULL; d++) {
        switch (d->d_tag) {
            case DT_RELA:     rela = (Elf64_Rela *)(img->base + d->d_un.d_ptr); break;
            case DT_RELASZ:   relasz = d->d_un.d_val; break;
            case DT_JMPREL:   jmprel = (Elf64_Rela *)(img->base + d->d_un.d_ptr); break;
            case DT_PLTRELSZ: jmprelsz = d->d_un.d_val; break;
            case DT_SYMTAB:   dynsym = (const Elf64_Sym *)(img->base + d->d_un.d_ptr); break;
            case DT_STRTAB:   dynstr = (const char *)(img->base + d->d_un.d_ptr); break;
            default: break;
        }
    }

    size_t counts[2] = {0, 0};
    for (int pass = 0; pass < 2; pass++) {
        Elf64_Rela *table = pass ? jmprel : rela;
        size_t n = table ? ((pass ? jmprelsz : relasz) / sizeof(Elf64_Rela)) : 0;
        for (size_t i = 0; i < n; i++) {
            uint64_t *where = (uint64_t *)(img->base + table[i].r_offset);
            uint32_t type = ELF64_R_TYPE(table[i].r_info);
            uint32_t si = ELF64_R_SYM(table[i].r_info);
            const Elf64_Sym *sym = (si && dynsym) ? &dynsym[si] : NULL;
            switch (type) {
                case R_AARCH64_NONE:
                    break;
                case R_AARCH64_RELATIVE:
                    *where = (uint64_t)(img->base + table[i].r_addend);
                    break;
                case R_AARCH64_GLOB_DAT:
                case R_AARCH64_JUMP_SLOT:
                case R_AARCH64_ABS64: {
                    if (!sym || !dynsym || !dynstr) {
                        fa_die("relocation %zu (type %u) missing symbol", i, type);
                    }
                    uint64_t val = (sym->st_shndx != SHN_UNDEF)
                                       ? (uint64_t)(img->base + sym->st_value)
                                       : (uint64_t)(uintptr_t)resolve_symbol(img, sym, dynstr + sym->st_name);
                    *where = val + (type == R_AARCH64_ABS64 ? (uint64_t)table[i].r_addend : 0u);
                    break;
                }
                default:
                    fa_die("unsupported relocation type %u at 0x%llx",
                           type, (unsigned long long)table[i].r_offset);
            }
            counts[pass]++;
        }
    }
    fa_log("relocations applied: %zu rela, %zu jmprel, %d unresolved",
           counts[0], counts[1], img->unresolved_count);
}

int fa_elf_load(fa_image *img, const char *path, const char *bionic_extras_path) {
    memset(img, 0, sizeof(*img));
    size_t pg = (size_t)sysconf(_SC_PAGESIZE);

    if (!realpath(path, img->path)) {
        fa_die("realpath(%s): %s", path, strerror(errno));
    }
    int fd = open(img->path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        fa_die("open(%s): %s", img->path, strerror(errno));
    }
    struct stat st;
    if (fstat(fd, &st) != 0) {
        fa_die("fstat(%s): %s", img->path, strerror(errno));
    }
    img->file_size = (size_t)st.st_size;
    img->file = (uint8_t *)mmap(NULL, img->file_size, PROT_READ, MAP_PRIVATE, fd, 0);
    if (img->file == MAP_FAILED) {
        fa_die("mmap(%s): %s", img->path, strerror(errno));
    }

    const Elf64_Ehdr *eh = (const Elf64_Ehdr *)img->file;
    if (memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0 ||
        eh->e_ident[EI_CLASS] != ELFCLASS64 ||
        eh->e_machine != EM_AARCH64 ||
        eh->e_type != ET_DYN) {
        fa_die("%s: expected AArch64 ELF64 PIE (ET_DYN)", img->path);
    }

    const Elf64_Phdr *ph = (const Elf64_Phdr *)(img->file + eh->e_phoff);
    uintptr_t lo = UINTPTR_MAX, hi = 0;
    for (uint16_t i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type != PT_LOAD) continue;
        if (ph[i].p_vaddr < lo) lo = ph[i].p_vaddr;
        if (ph[i].p_vaddr + ph[i].p_memsz > hi) hi = ph[i].p_vaddr + ph[i].p_memsz;
    }
    lo = page_down(lo, pg);
    hi = page_up(hi, pg);
    img->span = hi - lo;
    img->tramp_size = FA_TRAMP_SIZE;

    uint8_t *region = (uint8_t *)mmap(NULL, img->span + img->tramp_size, PROT_NONE,
                                      MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0);
    if (region == MAP_FAILED) {
        fa_die("mmap reserve %zu bytes: %s", img->span + img->tramp_size, strerror(errno));
    }
    img->base = region - lo;
    img->tramp = region + img->span;
    if (mprotect(img->tramp, img->tramp_size, PROT_READ | PROT_WRITE) != 0) {
        fa_die("mprotect tramp rw: %s", strerror(errno));
    }

    /* Load PT_LOAD segments into anonymous RW memory (works even on noexec filesystems) */
    for (uint16_t i = 0; i < eh->e_phnum; i++) {
        const Elf64_Phdr *p = &ph[i];
        if (p->p_type != PT_LOAD) continue;
        uintptr_t seg_start = page_down(p->p_vaddr, pg);
        uintptr_t seg_end = page_up(p->p_vaddr + p->p_memsz, pg);
        void *m = mmap(img->base + seg_start, seg_end - seg_start,
                       PROT_READ | PROT_WRITE,
                       MAP_PRIVATE | MAP_FIXED | MAP_ANONYMOUS, -1, 0);
        if (m == MAP_FAILED) {
            fa_die("mmap PT_LOAD[%u]: %s", i, strerror(errno));
        }
        size_t done = 0;
        while (done < p->p_filesz) {
            ssize_t r = pread(fd, img->base + p->p_vaddr + done,
                              p->p_filesz - done, (off_t)(p->p_offset + done));
            if (r <= 0) {
                fa_die("pread PT_LOAD[%u]: %s", i, r < 0 ? strerror(errno) : "unexpected EOF");
            }
            done += (size_t)r;
        }
    }
    close(fd);

    img->entry = eh->e_entry;
    for (uint16_t i = 0; i < eh->e_phnum; i++) {
        const Elf64_Phdr *p = &ph[i];
        switch (p->p_type) {
            case PT_PHDR:
                img->phdr = (const Elf64_Phdr *)(img->base + p->p_vaddr);
                break;
            case PT_DYNAMIC:
                img->dyn = (Elf64_Dyn *)(img->base + p->p_vaddr);
                break;
            case PT_GNU_EH_FRAME:
                img->eh_frame_hdr = p->p_vaddr;
                break;
            case PT_TLS:
                img->tls_vaddr = p->p_vaddr;
                img->tls_filesz = p->p_filesz;
                img->tls_memsz = p->p_memsz;
                img->tls_align = p->p_align;
                break;
            case PT_LOAD:
                if (p->p_flags & PF_X) {
                    img->exec_lo = p->p_vaddr;
                    img->exec_hi = p->p_vaddr + p->p_memsz;
                }
                break;
            default:
                break;
        }
    }
    if (!img->phdr) img->phdr = (const Elf64_Phdr *)(img->base + eh->e_phoff);
    img->phnum = eh->e_phnum;
    if (!img->dyn) fa_die("%s: missing PT_DYNAMIC", img->path);

    load_symtab(img);
    fa_tls_setup(img);
    fa_alloc_init();
    fa_shim_init(img, bionic_extras_path);
    apply_relocations(img);
    img->tls_sites = fa_tls_patch(img, img->base, img->exec_lo, img->exec_hi);

    /* Apply final memory protections & flush instruction caches */
    for (uint16_t i = 0; i < eh->e_phnum; i++) {
        const Elf64_Phdr *p = &ph[i];
        if (p->p_type != PT_LOAD) continue;
        uintptr_t s = page_down(p->p_vaddr, pg);
        uintptr_t e = page_up(p->p_vaddr + p->p_memsz, pg);
        if (p->p_flags & PF_X) {
            __builtin___clear_cache((char *)img->base + s, (char *)img->base + e);
        }
        if (mprotect(img->base + s, e - s, prot_from_pflags(p->p_flags)) != 0) {
            fa_die("mprotect PT_LOAD[%u]: %s", i, strerror(errno));
        }
    }
    for (uint16_t i = 0; i < eh->e_phnum; i++) {
        const Elf64_Phdr *p = &ph[i];
        if (p->p_type != PT_GNU_RELRO) continue;
        uintptr_t s = page_down(p->p_vaddr, pg);
        uintptr_t e = page_down(p->p_vaddr + p->p_memsz, pg);
        if (e > s && mprotect(img->base + s, e - s, PROT_READ) != 0) {
            fa_die("mprotect PT_GNU_RELRO: %s", strerror(errno));
        }
    }
    __builtin___clear_cache((char *)img->tramp, (char *)img->tramp + img->tramp_used);
    if (mprotect(img->tramp, img->tramp_size, PROT_READ | PROT_EXEC) != 0) {
        fa_die("mprotect tramp rx: %s", strerror(errno));
    }

    fa_log("loaded %s at %p (span=0x%zx, tls_sites=%d, funcs=%zu, unresolved=%d)",
           img->path, (void *)img->base, img->span, img->tls_sites,
           img->nfuncs, img->unresolved_count);
    return 0;
}

void fa_elf_run_init(const fa_image *img, int argc, char **argv, char **envp) {
    typedef void (*init_fn)(int, char **, char **);
    init_fn init = NULL;
    init_fn *arr = NULL;
    size_t n = 0;

    for (Elf64_Dyn *d = img->dyn; d->d_tag != DT_NULL; d++) {
        if (d->d_tag == DT_INIT) {
            init = (init_fn)(img->base + d->d_un.d_ptr);
        } else if (d->d_tag == DT_INIT_ARRAY) {
            arr = (init_fn *)(img->base + d->d_un.d_ptr);
        } else if (d->d_tag == DT_INIT_ARRAYSZ) {
            n = d->d_un.d_val / sizeof(void *);
        }
    }
    if (init) {
        init(argc, argv, envp);
    }
    for (size_t i = 0; arr && i < n; i++) {
        if (arr[i] && arr[i] != (init_fn)-1) {
            arr[i](argc, argv, envp);
        }
    }
}

int fa_elf_run(const char *binary_path, const char *bionic_extras_path, int argc, char **argv) {
    extern char **environ;
    fa_elf_load(&g_loaded_img, binary_path, bionic_extras_path);
    if (g_loaded_img.unresolved_count > 0) {
        fa_die("refusing to launch with %d unresolved imports", g_loaded_img.unresolved_count);
    }

    typedef int (*main_fn_t)(int, char **, char **);
    uintptr_t main_addr = fa_elf_find_symbol(&g_loaded_img, "main");
    if (!main_addr) {
        fa_die("main symbol not found in %s", g_loaded_img.path);
    }

    fa_elf_run_init(&g_loaded_img, argc, argv, environ);
    main_fn_t game_main = (main_fn_t)main_addr;
    return game_main(argc, argv, environ);
}
