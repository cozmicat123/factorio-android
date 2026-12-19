#define _GNU_SOURCE
#include "loader.h"

#include <ctype.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <libgen.h>
#include <link.h>
#include <locale.h>
#include <netdb.h>
#include <pthread.h>
#include <signal.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/auxv.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>
#include <wchar.h>
#include <wctype.h>

static const fa_image *g_img;
static void *g_h_bionic_extras;
static void *g_h_libc;
static void *g_h_libm;
static void *g_h_libdl;

typedef int (*fn_cond_clockwait_t)(pthread_cond_t *, pthread_mutex_t *, clockid_t, const struct timespec *);
typedef int (*fn_cond_timedwait_mono_t)(pthread_cond_t *, pthread_mutex_t *, const struct timespec *);
typedef int (*fn_spawn_addchdir_t)(void *, const char *);

static fn_cond_clockwait_t g_real_cond_clockwait;
static fn_cond_timedwait_mono_t g_real_cond_timedwait_mono;
static fn_spawn_addchdir_t g_real_spawn_addchdir;

const fa_image *fa_active_image(void) {
    return g_img;
}

/* =========================================================================
 * 1. GNU libstdc++ locale + ctype model (glibc ABI)
 *    libstdc++ directly dereferences struct __locale_struct fields.
 * ========================================================================= */
enum {
    G_ISupper  = 1 << 8,
    G_ISlower  = 1 << 9,
    G_ISalpha  = 1 << 10,
    G_ISdigit  = 1 << 11,
    G_ISxdigit = 1 << 12,
    G_ISspace  = 1 << 13,
    G_ISprint  = 1 << 14,
    G_ISgraph  = 1 << 15,
    G_ISblank  = 1 << 0,
    G_IScntrl  = 1 << 1,
    G_ISpunct  = 1 << 2,
    G_ISalnum  = 1 << 3,
};

static unsigned short g_ctype_b[384];
static int32_t g_ctype_lower[384];
static int32_t g_ctype_upper[384];
static const unsigned short *g_ctype_b_ptr = g_ctype_b + 128;
static const int32_t *g_ctype_lower_ptr = g_ctype_lower + 128;

typedef struct fa_glibc_locale {
    void *locales[13];
    const unsigned short *ctype_b;
    const int32_t *ctype_tolower;
    const int32_t *ctype_toupper;
    const char *names[13];
} fa_glibc_locale;

#define G_LC_GLOBAL_LOCALE ((fa_glibc_locale *)-1L)

static fa_glibc_locale g_c_locale;
static _Alignas(64) _Thread_local fa_glibc_locale *g_cur_locale = G_LC_GLOBAL_LOCALE;

static void init_ctype_and_locale(void) {
    for (int i = -128; i < 256; i++) {
        int ch = (i >= 0 && i < 128) ? i : -1;
        unsigned short m = 0;
        if (ch >= 0) {
            if (isupper(ch)) m |= G_ISupper;
            if (islower(ch)) m |= G_ISlower;
            if (isalpha(ch)) m |= G_ISalpha;
            if (isdigit(ch)) m |= G_ISdigit;
            if (isxdigit(ch)) m |= G_ISxdigit;
            if (isspace(ch)) m |= G_ISspace;
            if (isprint(ch)) m |= G_ISprint;
            if (isgraph(ch)) m |= G_ISgraph;
            if (ch == ' ' || ch == '\t') m |= G_ISblank;
            if (iscntrl(ch)) m |= G_IScntrl;
            if (ispunct(ch)) m |= G_ISpunct;
            if (isalnum(ch)) m |= G_ISalnum;
        }
        g_ctype_b[i + 128] = m;
        g_ctype_lower[i + 128] = (ch >= 'A' && ch <= 'Z') ? (ch + 32) : i;
        g_ctype_upper[i + 128] = (ch >= 'a' && ch <= 'z') ? (ch - 32) : i;
    }
    memset(&g_c_locale, 0, sizeof(g_c_locale));
    g_c_locale.ctype_b = g_ctype_b + 128;
    g_c_locale.ctype_tolower = g_ctype_lower + 128;
    g_c_locale.ctype_toupper = g_ctype_upper + 128;
    for (int i = 0; i < 13; i++) {
        g_c_locale.names[i] = "C";
    }
}

static const unsigned short **s_ctype_b_loc(void) { return &g_ctype_b_ptr; }
static const int32_t **s_ctype_tolower_loc(void) { return &g_ctype_lower_ptr; }

static fa_glibc_locale *s_newlocale(int mask, const char *name, fa_glibc_locale *base) {
    (void)mask;
    (void)name;
    fa_glibc_locale *l = (base && base != &g_c_locale && base != G_LC_GLOBAL_LOCALE)
                             ? base
                             : (fa_glibc_locale *)malloc(sizeof(*l));
    if (!l) return NULL;
    *l = g_c_locale;
    return l;
}

static fa_glibc_locale *s_duplocale(fa_glibc_locale *l) {
    fa_glibc_locale *copy = (fa_glibc_locale *)malloc(sizeof(*copy));
    if (!copy) return NULL;
    *copy = (!l || l == G_LC_GLOBAL_LOCALE) ? g_c_locale : *l;
    return copy;
}

static void s_freelocale(fa_glibc_locale *l) {
    if (l && l != &g_c_locale && l != G_LC_GLOBAL_LOCALE) {
        free(l);
    }
}

static fa_glibc_locale *s_uselocale(fa_glibc_locale *l) {
    fa_glibc_locale *old = g_cur_locale;
    if (l) {
        g_cur_locale = l;
    }
    return old;
}

static const char *glibc_langinfo(int item) {
    switch (item) {
        case 14:      return "UTF-8";                 /* CODESET */
        case 0x10000: return ".";                     /* RADIXCHAR */
        case 0x10001: /* THOUSEP */
        case 0x10002: return "";                      /* GROUPING */
        case 0x20026: return "AM";
        case 0x20027: return "PM";
        case 0x2002C: return "%a %b %e %H:%M:%S %Y";  /* D_T_FMT */
        case 0x2002D: return "%m/%d/%y";              /* D_FMT */
        case 0x2002E: return "%H:%M:%S";              /* T_FMT */
        case 0x2002F: return "%I:%M:%S %p";           /* T_FMT_AMPM */
        case 0x50000: return "^[yY]";                 /* YESEXPR */
        case 0x50001: return "^[nN]";                 /* NOEXPR */
        default: break;
    }
    if (item >= 0x20000 && item < 0x20007) {
        static const char *const abday[7] = {"Sun","Mon","Tue","Wed","Thu","Fri","Sat"};
        return abday[item - 0x20000];
    }
    if (item >= 0x20007 && item < 0x2000E) {
        static const char *const day[7] = {"Sunday","Monday","Tuesday","Wednesday","Thursday","Friday","Saturday"};
        return day[item - 0x20007];
    }
    if (item >= 0x2000E && item < 0x2001A) {
        static const char *const abmon[12] = {"Jan","Feb","Mar","Apr","May","Jun","Jul","Aug","Sep","Oct","Nov","Dec"};
        return abmon[item - 0x2000E];
    }
    if (item >= 0x2001A && item < 0x20026) {
        static const char *const mon[12] = {
            "January","February","March","April","May","June",
            "July","August","September","October","November","December"
        };
        return mon[item - 0x2001A];
    }
    if ((item & 0xffff) == 0xffff && (item >> 16) < 13) {
        return "C"; /* _NL_LOCALE_NAME */
    }
    return "";
}

static char *s_nl_langinfo(int item) { return (char *)glibc_langinfo(item); }
static char *s_nl_langinfo_l(int item, fa_glibc_locale *l) { (void)l; return (char *)glibc_langinfo(item); }
static int s_strcoll_l(const char *a, const char *b, fa_glibc_locale *l) { (void)l; return strcmp(a, b); }
static size_t s_strxfrm_l(char *d, const char *s, size_t n, fa_glibc_locale *l) { (void)l; return strxfrm(d, s, n); }
static int s_wcscoll_l(const wchar_t *a, const wchar_t *b, fa_glibc_locale *l) { (void)l; return wcscmp(a, b); }
static size_t s_wcsxfrm_l(wchar_t *d, const wchar_t *s, size_t n, fa_glibc_locale *l) { (void)l; return wcsxfrm(d, s, n); }
static double s_strtod_l(const char *s, char **e, fa_glibc_locale *l) { (void)l; return strtod(s, e); }
static float s_strtof_l(const char *s, char **e, fa_glibc_locale *l) { (void)l; return strtof(s, e); }
static long double s_strtold_l(const char *s, char **e, fa_glibc_locale *l) { (void)l; return strtold(s, e); }
static size_t s_strftime_l(char *d, size_t n, const char *f, const struct tm *t, fa_glibc_locale *l) {
    (void)l;
    return strftime(d, n, f, t);
}
static size_t s_wcsftime_l(wchar_t *d, size_t n, const wchar_t *f, const struct tm *t, fa_glibc_locale *l) {
    (void)l;
    return wcsftime(d, n, f, t);
}
static wint_t s_towlower_l(wint_t c, fa_glibc_locale *l) { (void)l; return towlower(c); }
static wint_t s_towupper_l(wint_t c, fa_glibc_locale *l) { (void)l; return towupper(c); }
static wctype_t s_wctype_l(const char *n, fa_glibc_locale *l) { (void)l; return wctype(n); }
static int s_iswctype_l(wint_t c, wctype_t t, fa_glibc_locale *l) { (void)l; return iswctype(c, t); }

/* =========================================================================
 * 2. struct sigaction translation (glibc 128-byte sigset_t vs Bionic 8-byte)
 * ========================================================================= */
typedef struct fa_glibc_sigaction {
    void *handler;
    uint64_t mask[16];
    int flags;
    void (*restorer)(void);
} fa_glibc_sigaction;

static int s_sigaction(int sig, const fa_glibc_sigaction *act, fa_glibc_sigaction *old) {
    struct sigaction a, o;
    if (act) {
        memset(&a, 0, sizeof(a));
        a.sa_sigaction = (void (*)(int, siginfo_t *, void *))act->handler;
        memcpy(&a.sa_mask, act->mask, sizeof(a.sa_mask));
        /* Strip glibc SA_RESTORER (0x04000000); Bionic supplies its own signal trampoline */
        a.sa_flags = act->flags & ~0x04000000;
    }
    int r = sigaction(sig, act ? &a : NULL, old ? &o : NULL);
    if (r == 0 && old) {
        memset(old, 0, sizeof(*old));
        old->handler = (void *)o.sa_sigaction;
        memcpy(old->mask, &o.sa_mask, sizeof(o.sa_mask));
        old->flags = (int)o.sa_flags;
    }
    return r;
}

/* =========================================================================
 * 3. struct addrinfo + AI_* / EAI_* translation (glibc vs Bionic)
 * ========================================================================= */
typedef struct fa_glibc_addrinfo {
    int ai_flags;
    int ai_family;
    int ai_socktype;
    int ai_protocol;
    socklen_t ai_addrlen;
    struct sockaddr *ai_addr;
    char *ai_canonname;
    struct fa_glibc_addrinfo *ai_next;
} fa_glibc_addrinfo;

static int ai_flags_to_bionic(int f) {
    int r = 0;
    if (f & 0x0001) r |= AI_PASSIVE;
    if (f & 0x0002) r |= AI_CANONNAME;
    if (f & 0x0004) r |= AI_NUMERICHOST;
    if (f & 0x0008) r |= AI_V4MAPPED;
    if (f & 0x0010) r |= AI_ALL;
    if (f & 0x0020) r |= AI_ADDRCONFIG;
    if (f & 0x0400) r |= AI_NUMERICSERV;
    return r;
}

static int eai_to_glibc(int e) {
    switch (e) {
        case 0:            return 0;
        case EAI_BADFLAGS: return -1;
        case EAI_NONAME:   return -2;
        case EAI_AGAIN:    return -3;
        case EAI_FAIL:     return -4;
        case EAI_NODATA:   return -5;
        case EAI_FAMILY:   return -6;
        case EAI_SOCKTYPE: return -7;
        case EAI_SERVICE:  return -8;
        case EAI_ADDRFAMILY: return -9;
        case EAI_MEMORY:   return -10;
        case EAI_SYSTEM:   return -11;
        case EAI_OVERFLOW: return -12;
        default:           return -4;
    }
}

static int eai_to_bionic(int e) {
    static const int map[] = {
        0, EAI_BADFLAGS, EAI_NONAME, EAI_AGAIN, EAI_FAIL, EAI_NODATA,
        EAI_FAMILY, EAI_SOCKTYPE, EAI_SERVICE, EAI_ADDRFAMILY,
        EAI_MEMORY, EAI_SYSTEM, EAI_OVERFLOW
    };
    return (e <= 0 && e >= -12) ? map[-e] : EAI_FAIL;
}

static int s_getaddrinfo(const char *node, const char *service,
                         const fa_glibc_addrinfo *hints, fa_glibc_addrinfo **res) {
    struct addrinfo bh, *bout = NULL;
    if (hints) {
        memset(&bh, 0, sizeof(bh));
        bh.ai_flags = ai_flags_to_bionic(hints->ai_flags);
        bh.ai_family = hints->ai_family;
        bh.ai_socktype = hints->ai_socktype;
        bh.ai_protocol = hints->ai_protocol;
    }
    int rc = getaddrinfo(node, service, hints ? &bh : NULL, &bout);
    if (rc != 0) {
        return eai_to_glibc(rc);
    }
    fa_glibc_addrinfo *head = NULL, **tail = &head;
    for (struct addrinfo *a = bout; a; a = a->ai_next) {
        size_t cn = a->ai_canonname ? (strlen(a->ai_canonname) + 1) : 0;
        fa_glibc_addrinfo *g = (fa_glibc_addrinfo *)calloc(1, sizeof(*g) + a->ai_addrlen + cn);
        if (!g) {
            while (head) {
                fa_glibc_addrinfo *n = head->ai_next;
                free(head);
                head = n;
            }
            freeaddrinfo(bout);
            return -10; /* EAI_MEMORY */
        }
        g->ai_flags = a->ai_flags;
        g->ai_family = a->ai_family;
        g->ai_socktype = a->ai_socktype;
        g->ai_protocol = a->ai_protocol;
        g->ai_addrlen = a->ai_addrlen;
        g->ai_addr = (struct sockaddr *)(g + 1);
        memcpy(g->ai_addr, a->ai_addr, a->ai_addrlen);
        if (cn) {
            g->ai_canonname = (char *)g->ai_addr + a->ai_addrlen;
            memcpy(g->ai_canonname, a->ai_canonname, cn);
        }
        *tail = g;
        tail = &g->ai_next;
    }
    freeaddrinfo(bout);
    *res = head;
    return head ? 0 : -10;
}

static void s_freeaddrinfo(fa_glibc_addrinfo *a) {
    while (a) {
        fa_glibc_addrinfo *n = a->ai_next;
        free(a);
        a = n;
    }
}

static const char *s_gai_strerror(int e) {
    return gai_strerror(eai_to_bionic(e));
}

static int s_getnameinfo(const struct sockaddr *sa, socklen_t sl,
                         char *host, socklen_t hl, char *serv, socklen_t svl, int flags) {
    int bf = 0;
    if (flags & 1)  bf |= NI_NUMERICHOST;
    if (flags & 2)  bf |= NI_NUMERICSERV;
    if (flags & 4)  bf |= NI_NOFQDN;
    if (flags & 8)  bf |= NI_NAMEREQD;
    if (flags & 16) bf |= NI_DGRAM;
    return eai_to_glibc(getnameinfo(sa, sl, host, hl, serv, svl, bf));
}

/* =========================================================================
 * 4. sysconf(_SC_*) translation (glibc _SC_* -> Bionic _SC_*)
 * ========================================================================= */
static long s_sysconf(int name) {
    switch (name) {
        case 0:   return sysconf(_SC_ARG_MAX);
        case 1:   return sysconf(_SC_CHILD_MAX);
        case 2:   return sysconf(_SC_CLK_TCK);
        case 3:   return sysconf(_SC_NGROUPS_MAX);
        case 4:   return sysconf(_SC_OPEN_MAX);
        case 30:  return sysconf(_SC_PAGESIZE);
        case 43:  return sysconf(_SC_LINE_MAX);
        case 60:  return sysconf(_SC_IOV_MAX);
        case 69:  return sysconf(_SC_GETGR_R_SIZE_MAX);
        case 70:  return sysconf(_SC_GETPW_R_SIZE_MAX);
        case 75:  return sysconf(_SC_THREAD_STACK_MIN);
        case 83:  return sysconf(_SC_NPROCESSORS_CONF);
        case 84:  return sysconf(_SC_NPROCESSORS_ONLN);
        case 85:  return sysconf(_SC_PHYS_PAGES);
        case 86:  return sysconf(_SC_AVPHYS_PAGES);
        case 180: return sysconf(_SC_HOST_NAME_MAX);
        case 188: return sysconf(_SC_LEVEL1_DCACHE_SIZE);
        case 189: return sysconf(_SC_LEVEL1_DCACHE_ASSOC);
        case 190: return sysconf(_SC_LEVEL1_DCACHE_LINESIZE);
        default:
            fa_log("sysconf: unmapped glibc _SC_* id %d", name);
            errno = EINVAL;
            return -1;
    }
}

/* =========================================================================
 * 5. __cxa_thread_atexit_impl (Bionic aborts on unknown dso_handle)
 * ========================================================================= */
extern void *__dso_handle;
extern int __cxa_thread_atexit_impl(void (*)(void *), void *, void *);

static int s_cxa_thread_atexit_impl(void (*fn)(void *), void *obj, void *dso) {
    (void)dso;
    return __cxa_thread_atexit_impl(fn, obj, &__dso_handle);
}

/* =========================================================================
 * 6. In-process ELF image awareness for unwinder & dl*
 * ========================================================================= */
typedef struct fa_glibc_dl_find_object {
    unsigned long long flags;
    void *map_start;
    void *map_end;
    void *link_map;
    void *eh_frame;
    unsigned long long reserved[7];
} fa_glibc_dl_find_object;

typedef struct {
    uintptr_t pc;
    fa_glibc_dl_find_object *out;
    int found;
} dlfo_ctx;

static int dlfo_cb(struct dl_phdr_info *info, size_t size, void *data) {
    (void)size;
    if (!info || !info->dlpi_phdr) return 0;
    dlfo_ctx *ctx = (dlfo_ctx *)data;
    uintptr_t lo = UINTPTR_MAX, hi = 0, eh = 0;
    int hit = 0;
    for (int i = 0; i < info->dlpi_phnum; i++) {
        const ElfW(Phdr) *p = &info->dlpi_phdr[i];
        uintptr_t start = info->dlpi_addr + p->p_vaddr;
        if (p->p_type == PT_LOAD) {
            if (start < lo) lo = start;
            if (start + p->p_memsz > hi) hi = start + p->p_memsz;
            if (ctx->pc >= start && ctx->pc < start + p->p_memsz) hit = 1;
        } else if (p->p_type == PT_GNU_EH_FRAME) {
            eh = start;
        }
    }
    if (!hit) return 0;
    ctx->out->map_start = (void *)lo;
    ctx->out->map_end = (void *)hi;
    ctx->out->eh_frame = (void *)eh;
    ctx->found = 1;
    return 1;
}

static int s_dl_find_object(void *pc, fa_glibc_dl_find_object *out) {
    if (!out) return -1;
    memset(out, 0, sizeof(*out));
    uintptr_t addr = (uintptr_t)pc;
    if (g_img && addr >= (uintptr_t)g_img->base && addr < (uintptr_t)g_img->base + g_img->span) {
        out->map_start = g_img->base;
        out->map_end = g_img->base + g_img->span;
        out->link_map = (void *)g_img;
        out->eh_frame = g_img->eh_frame_hdr ? (g_img->base + g_img->eh_frame_hdr) : NULL;
        return 0;
    }
    dlfo_ctx ctx = { addr, out, 0 };
    dl_iterate_phdr(dlfo_cb, &ctx);
    return ctx.found ? 0 : -1;
}

static int s_dl_iterate_phdr(int (*cb)(struct dl_phdr_info *, size_t, void *), void *data) {
    if (g_img) {
        struct dl_phdr_info info;
        memset(&info, 0, sizeof(info));
        info.dlpi_addr = (ElfW(Addr))g_img->base;
        info.dlpi_name = g_img->path;
        info.dlpi_phdr = g_img->phdr;
        info.dlpi_phnum = g_img->phnum;
        int rc = cb(&info, sizeof(info), data);
        if (rc != 0) return rc;
    }
    return dl_iterate_phdr(cb, data);
}

static int s_dladdr(const void *addr, Dl_info *info) {
    uintptr_t a = (uintptr_t)addr;
    if (g_img && a >= (uintptr_t)g_img->base && a < (uintptr_t)g_img->base + g_img->span) {
        const Elf64_Sym *s = fa_elf_symbol_at(g_img, a);
        info->dli_fname = g_img->path;
        info->dli_fbase = g_img->base;
        info->dli_sname = s ? (g_img->strtab + s->st_name) : NULL;
        info->dli_saddr = s ? (g_img->base + s->st_value) : NULL;
        return 1;
    }
    return dladdr(addr, info);
}

static void *s_dlopen(const char *name, int flags) {
    void *h = dlopen(name, flags & ~0x8 /* strip glibc RTLD_DEEPBIND */);
    if (!h && name) {
        /* Never call dlerror() here: it clears thread-local state before Factorio reads it. */
        fa_log("dlopen(%s) failed", name);
    }
    return h;
}

/* =========================================================================
 * 7. /proc/self/exe redirection & glibc ABI glue
 * ========================================================================= */
static int is_self_exe(const char *p) {
    return p && strcmp(p, "/proc/self/exe") == 0;
}

static ssize_t s_readlink(const char *p, char *buf, size_t n) {
    if (g_img && is_self_exe(p)) {
        size_t len = strlen(g_img->path);
        if (len > n) len = n;
        memcpy(buf, g_img->path, len);
        return (ssize_t)len;
    }
    return readlink(p, buf, n);
}

static int s_open(const char *p, int flags, ...) {
    mode_t mode = 0;
    int need_mode = (flags & O_CREAT) != 0;
#ifdef O_TMPFILE
    if ((flags & O_TMPFILE) == O_TMPFILE) {
        need_mode = 1;
    }
#endif
    if (need_mode) {
        va_list ap;
        va_start(ap, flags);
        mode = (mode_t)va_arg(ap, int);
        va_end(ap);
    }
    return open((g_img && is_self_exe(p)) ? g_img->path : p, flags, mode);
}

static FILE *s_fopen(const char *p, const char *mode) {
    return fopen((g_img && is_self_exe(p)) ? g_img->path : p, mode);
}

static char *s_realpath(const char *p, char *out) {
    return realpath((g_img && is_self_exe(p)) ? g_img->path : p, out);
}

/* GNU gettext ABI: return char* (upstream libintl-lite returns int for bindtextdomain) */
static char *s_gettext(const char *m) { return (char *)m; }
static char *s_dgettext(const char *d, const char *m) { (void)d; return (char *)m; }
static char *s_bindtextdomain(const char *d, const char *dir) { (void)d; return (char *)dir; }
static char *s_bind_textdomain_codeset(const char *d, const char *c) { (void)d; return (char *)c; }

/* Safe no-ops for glibc struct __res_state init/close (BionicExtras res_nquery uses android_res_nquery) */
static int s_res_ninit(void *st) { (void)st; return 0; }
static void s_res_nclose(void *st) { (void)st; }

/* Missing SHIM_PUBLIC in upstream BionicExtras isoc23_stuff.c */
static int s_isoc23_vsscanf(const char *restrict s, const char *restrict fmt, va_list ap) {
    return vsscanf(s, fmt, ap);
}

/* GNU strerror_r returns char* (Bionic strerror_r is XSI int; __gnu_strerror_r is GNU char*) */
extern char *__gnu_strerror_r(int, char *, size_t);

/* Fallback entry when _start invokes __libc_start_main on a stripped binary */
static int s_libc_start_main(int (*main_fn)(int, char **, char **),
                             int argc, char **argv,
                             void (*init_fn)(void), void (*fini_fn)(void),
                             void (*rtld_fini)(void), void *stack_end) {
    (void)init_fn;
    (void)fini_fn;
    (void)rtld_fini;
    (void)stack_end;
    extern char **environ;
    if (g_img) {
        fa_elf_run_init(g_img, argc, argv, environ);
    }
    int rc = main_fn(argc, argv, environ);
    fflush(NULL);
    _exit(rc);
}

/* =========================================================================
 * 8. Android API 29 (minSdk 29) fallbacks for API 30+/34+ Bionic symbols
 * ========================================================================= */
static int s_pthread_cond_clockwait(pthread_cond_t *cond, pthread_mutex_t *mutex,
                                    clockid_t clock_id, const struct timespec *abstime) {
    if (g_real_cond_clockwait) {
        return g_real_cond_clockwait(cond, mutex, clock_id, abstime);
    }
    if (clock_id == CLOCK_REALTIME) {
        return pthread_cond_timedwait(cond, mutex, abstime);
    }
    if (clock_id == CLOCK_MONOTONIC && g_real_cond_timedwait_mono) {
        return g_real_cond_timedwait_mono(cond, mutex, abstime);
    }
    return EINVAL;
}

static int s_posix_spawn_file_actions_addchdir_np(void *actions, const char *path) {
    if (g_real_spawn_addchdir) {
        return g_real_spawn_addchdir(actions, path);
    }
    (void)actions;
    (void)path;
    return ENOSYS;
}

/* =========================================================================
 * 9. Offline Steamworks stubs (allows Steam linux-arm64 builds to fall back
 *    cleanly to standard non-Steam mode alongside factorio.com builds)
 * ========================================================================= */
static int s_steam_restart_app_if_necessary(uint32_t app_id) {
    (void)app_id;
    return 0; /* false: do not relaunch via Steam */
}

static int s_steam_internal_init(const char *versions, char *out_err) {
    (void)versions;
    if (out_err) {
        static const char msg[] = "Steam client is not running on Android";
        memcpy(out_err, msg, sizeof(msg));
    }
    return 2; /* k_ESteamAPIInitResult_NoSteamClient */
}

static void s_steam_shutdown(void) {}
static void s_steam_run_callbacks(void) {}

static void s_steam_register_callback(void *cb, int id) {
    (void)cb;
    (void)id;
}

static void s_steam_unregister_callback(void *cb) {
    (void)cb;
}

static void s_steam_register_call_result(void *cb, uint64_t call) {
    (void)cb;
    (void)call;
}

static void s_steam_unregister_call_result(void *cb, uint64_t call) {
    (void)cb;
    (void)call;
}

static int32_t s_steam_get_hsteam_user(void) {
    return 0;
}

static void *s_steam_find_or_create_user_interface(int32_t huser, const char *ver) {
    (void)huser;
    (void)ver;
    return NULL;
}

/* SteamInternal_ContextInit layout: { void (*pFn)(void*); uintptr_t counter; CSteamAPIContext ctx; } */
static void *s_steam_internal_context_init(void *ctx_init_data) {
    if (!ctx_init_data) return NULL;
    return (void *)((void **)ctx_init_data + 2);
}

/* =========================================================================
 * Layer 2 Override Table -> Layer 1 BionicExtras -> Bionic
 * ========================================================================= */
#define O(n, f) { (n), (void *)(f) }
static const struct {
    const char *name;
    void *fn;
} k_overrides[] = {
    /* 1. GNU locale & ctype */
    O("__ctype_b_loc", s_ctype_b_loc),
    O("__ctype_tolower_loc", s_ctype_tolower_loc),
    O("__newlocale", s_newlocale),
    O("__duplocale", s_duplocale),
    O("__freelocale", s_freelocale),
    O("__uselocale", s_uselocale),
    O("nl_langinfo", s_nl_langinfo),
    O("__nl_langinfo_l", s_nl_langinfo_l),
    O("__strcoll_l", s_strcoll_l),
    O("__strxfrm_l", s_strxfrm_l),
    O("__wcscoll_l", s_wcscoll_l),
    O("__wcsxfrm_l", s_wcsxfrm_l),
    O("__strtod_l", s_strtod_l),
    O("__strtof_l", s_strtof_l),
    O("strtold_l", s_strtold_l),
    O("__strftime_l", s_strftime_l),
    O("__wcsftime_l", s_wcsftime_l),
    O("__towlower_l", s_towlower_l),
    O("__towupper_l", s_towupper_l),
    O("__wctype_l", s_wctype_l),
    O("__iswctype_l", s_iswctype_l),
    /* 2. Signals */
    O("sigaction", s_sigaction),
    /* 3. netdb */
    O("getaddrinfo", s_getaddrinfo),
    O("freeaddrinfo", s_freeaddrinfo),
    O("gai_strerror", s_gai_strerror),
    O("getnameinfo", s_getnameinfo),
    O("__res_ninit", s_res_ninit),
    O("__res_nclose", s_res_nclose),
    /* 4. sysconf */
    O("sysconf", s_sysconf),
    /* 5. C++ TLS atexit */
    O("__cxa_thread_atexit_impl", s_cxa_thread_atexit_impl),
    /* 6. Image-aware dynamic linking */
    O("_dl_find_object", s_dl_find_object),
    O("dl_iterate_phdr", s_dl_iterate_phdr),
    O("dladdr", s_dladdr),
    O("dlopen", s_dlopen),
    /* 7. /proc/self/exe & minor glibc ABI glue */
    O("readlink", s_readlink),
    O("open", s_open),
    O("fopen", s_fopen),
    O("fopen64", s_fopen),
    O("realpath", s_realpath),
    O("gettext", s_gettext),
    O("dgettext", s_dgettext),
    O("bindtextdomain", s_bindtextdomain),
    O("bind_textdomain_codeset", s_bind_textdomain_codeset),
    O("__isoc23_vsscanf", s_isoc23_vsscanf),
    O("strerror_r", __gnu_strerror_r),
    O("__libc_start_main", s_libc_start_main),
    /* 8. Android API 29 fallbacks */
    O("pthread_cond_clockwait", s_pthread_cond_clockwait),
    O("posix_spawn_file_actions_addchdir_np", s_posix_spawn_file_actions_addchdir_np),
    /* 9. Offline Steamworks stubs */
    O("SteamAPI_RestartAppIfNecessary", s_steam_restart_app_if_necessary),
    O("SteamInternal_SteamAPI_Init", s_steam_internal_init),
    O("SteamAPI_Shutdown", s_steam_shutdown),
    O("SteamAPI_RunCallbacks", s_steam_run_callbacks),
    O("SteamAPI_RegisterCallback", s_steam_register_callback),
    O("SteamAPI_UnregisterCallback", s_steam_unregister_callback),
    O("SteamAPI_RegisterCallResult", s_steam_register_call_result),
    O("SteamAPI_UnregisterCallResult", s_steam_unregister_call_result),
    O("SteamAPI_GetHSteamUser", s_steam_get_hsteam_user),
    O("SteamInternal_FindOrCreateUserInterface", s_steam_find_or_create_user_interface),
    O("SteamInternal_ContextInit", s_steam_internal_context_init),
};
#undef O

void fa_shim_init(const fa_image *img, const char *bionic_extras_path) {
    g_img = img;
    init_ctype_and_locale();

    g_h_libc = dlopen("libc.so", RTLD_NOW | RTLD_NOLOAD);
    g_h_libm = dlopen("libm.so", RTLD_NOW);
    g_h_libdl = dlopen("libdl.so", RTLD_NOW);
    if (!g_h_libc) {
        fa_die("dlopen libc.so failed: %s", dlerror());
    }
    g_real_cond_clockwait = (fn_cond_clockwait_t)dlsym(g_h_libc, "pthread_cond_clockwait");
    g_real_cond_timedwait_mono = (fn_cond_timedwait_mono_t)dlsym(g_h_libc, "pthread_cond_timedwait_monotonic_np");
    g_real_spawn_addchdir = (fn_spawn_addchdir_t)dlsym(g_h_libc, "posix_spawn_file_actions_addchdir_np");

    const char *be = (bionic_extras_path && bionic_extras_path[0])
                         ? bionic_extras_path
                         : "libbionicextras.so";
    g_h_bionic_extras = dlopen(be, RTLD_NOW | RTLD_LOCAL);
    if (!g_h_bionic_extras) {
        fa_die("dlopen %s failed: %s", be, dlerror());
    }
    fa_log("loaded Layer 1 BionicExtras from %s", be);
}

void *fa_shim_lookup(const char *name) {
    /* Layer 2: isolated glibc->Bionic ABI overrides */
    for (size_t i = 0; i < sizeof(k_overrides) / sizeof(k_overrides[0]); i++) {
        if (strcmp(k_overrides[i].name, name) == 0) {
            return k_overrides[i].fn;
        }
    }
    /* Layer 1: pinned upstream BionicExtras submodule */
    if (g_h_bionic_extras) {
        void *p = dlsym(g_h_bionic_extras, name);
        if (p) return p;
    }
    return NULL;
}

void *fa_bionic_lookup(const char *name) {
    void *p = NULL;
    if (g_h_libc)  p = dlsym(g_h_libc, name);
    if (!p && g_h_libm)  p = dlsym(g_h_libm, name);
    if (!p && g_h_libdl) p = dlsym(g_h_libdl, name);
    return p;
}
