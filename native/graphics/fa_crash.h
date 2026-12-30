/*
 * Async-signal-safe crash handler for native Android Bionic (no vsnprintf, no dladdr,
 * no libhybris, no API-33 execinfo). Uses /proc/self/maps and raw write() only.
 * Adapted from JulioFerrero/pocket-foundry@7bb35b37d8240520589855b1b63e6124b3d1d6a3
 * (runtime/programs/crash.h), licensed under GPL-3.0.
 */
#ifndef FACTORIO_ANDROID_CRASH_H
#define FACTORIO_ANDROID_CRASH_H

#ifndef _GNU_SOURCE
#error "fa_crash.h needs _GNU_SOURCE defined before any include"
#endif

#include <fcntl.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#if defined(__aarch64__) && defined(__linux__)
#define FA_CRASH_REGISTERS
#include <ucontext.h>
#endif

#define FA_CRASH_GIVE_UP_S 5
#define FA_CRASH_PATH_MOST 399

static const char *fa_crash_program = "crash";
static char fa_crash_text[512];
static size_t fa_crash_used;
static char fa_crash_maps[1 << 20];
static size_t fa_crash_maps_length;
static char fa_crash_stack[64 * 1024];

static void fa_crash_flush(void) {
    const char *at = fa_crash_text;
    while (fa_crash_used > 0) {
        const ssize_t written = write(STDOUT_FILENO, at, fa_crash_used);
        if (written <= 0) break;
        at += written;
        fa_crash_used -= (size_t)written;
    }
    fa_crash_used = 0;
}

static void fa_crash_putn(const char *s, size_t n) {
    while (n > 0) {
        if (fa_crash_used >= sizeof(fa_crash_text)) fa_crash_flush();
        size_t avail = sizeof(fa_crash_text) - fa_crash_used;
        size_t chunk = n < avail ? n : avail;
        memcpy(fa_crash_text + fa_crash_used, s, chunk);
        fa_crash_used += chunk;
        s += chunk;
        n -= chunk;
    }
}

static void fa_crash_puts(const char *s) {
    if (!s) return;
    size_t n = 0;
    while (s[n]) n++;
    fa_crash_putn(s, n);
}

static void fa_crash_putc(char c) {
    fa_crash_putn(&c, 1);
    if (c == '\n') fa_crash_flush();
}

static void fa_crash_put_dec(long v) {
    char buf[32];
    size_t i = 0;
    unsigned long uv;
    if (v < 0) {
        fa_crash_putc('-');
        uv = (unsigned long)(-(v + 1)) + 1u;
    } else {
        uv = (unsigned long)v;
    }
    do {
        buf[i++] = (char)('0' + (uv % 10u));
        uv /= 10u;
    } while (uv > 0 && i < sizeof(buf));
    while (i > 0) fa_crash_putn(&buf[--i], 1);
}

static void fa_crash_put_hex(unsigned long v) {
    static const char digits[] = "0123456789abcdef";
    char buf[20];
    size_t i = 0;
    do {
        buf[i++] = digits[v & 0xfu];
        v >>= 4;
    } while (v > 0 && i < sizeof(buf));
    while (i > 0) fa_crash_putn(&buf[--i], 1);
}

static void fa_crash_put_hex32(uint32_t v) {
    static const char digits[] = "0123456789abcdef";
    char buf[8];
    for (int i = 7; i >= 0; i--) {
        buf[i] = digits[v & 0xfu];
        v >>= 4;
    }
    fa_crash_putn(buf, sizeof(buf));
}

static void fa_crash_read_maps(void) {
    const int maps = open("/proc/self/maps", O_RDONLY | O_CLOEXEC);
    if (maps < 0) return;
    ssize_t got;
    while (fa_crash_maps_length < sizeof(fa_crash_maps) &&
           (got = read(maps, fa_crash_maps + fa_crash_maps_length,
                       sizeof(fa_crash_maps) - fa_crash_maps_length)) > 0) {
        fa_crash_maps_length += (size_t)got;
    }
    close(maps);
    if (fa_crash_maps_length == sizeof(fa_crash_maps)) {
        while (fa_crash_maps_length && fa_crash_maps[fa_crash_maps_length - 1] != '\n') {
            fa_crash_maps_length--;
        }
    }
}

typedef struct {
    uintptr_t start, end, offset;
    char readable;
    const char *path;
    int path_length;
} FaCrashMapping;

static uintptr_t fa_crash_hex(const char **at, const char *stop) {
    uintptr_t value = 0;
    for (; *at < stop; (*at)++) {
        const char c = **at;
        const int digit = c >= '0' && c <= '9' ? c - '0'
                        : c >= 'a' && c <= 'f' ? c - 'a' + 10
                        : -1;
        if (digit < 0) break;
        value = (value << 4) | (uintptr_t)digit;
    }
    return value;
}

static const char *fa_crash_next_field(const char *at, const char *stop) {
    while (at < stop && *at != ' ') at++;
    while (at < stop && *at == ' ') at++;
    return at;
}

static int fa_crash_mapping_of(uintptr_t address, FaCrashMapping *region) {
    const char *line = fa_crash_maps;
    const char *maps_end = fa_crash_maps + fa_crash_maps_length;
    while (line < maps_end) {
        const char *stop = (const char *)memchr(line, '\n', (size_t)(maps_end - line));
        if (!stop) stop = maps_end;
        const char *at = line;
        region->start = fa_crash_hex(&at, stop);
        if (at < stop && *at == '-') at++;
        region->end = fa_crash_hex(&at, stop);
        if (address >= region->start && address < region->end) {
            at = fa_crash_next_field(at, stop);
            region->readable = (at < stop && *at == 'r');
            at = fa_crash_next_field(at, stop);
            region->offset = fa_crash_hex(&at, stop);
            at = fa_crash_next_field(fa_crash_next_field(fa_crash_next_field(at, stop), stop), stop);
            region->path = at;
            while (at < stop && *at != ' ' && at - region->path < FA_CRASH_PATH_MOST) at++;
            region->path_length = (int)(at - region->path);
            return 1;
        }
        line = stop + 1;
    }
    return 0;
}

static void fa_crash_where(const char *what, uintptr_t address) {
    FaCrashMapping region;
    fa_crash_puts(fa_crash_program);
    fa_crash_puts(": ");
    fa_crash_puts(what);
    fa_crash_putc(' ');
    if (!fa_crash_mapping_of(address, &region)) {
        fa_crash_puts("0x");
        fa_crash_put_hex((unsigned long)address);
        fa_crash_puts(", mapped nowhere");
        fa_crash_putc('\n');
        return;
    }
    static const char anonymous[] = "(anonymous)";
    if (!region.path_length) {
        region.path = anonymous;
        region.path_length = (int)(sizeof(anonymous) - 1);
    }
    fa_crash_putn(region.path, (size_t)region.path_length);
    fa_crash_puts("+0x");
    fa_crash_put_hex((unsigned long)(address - region.start + region.offset));
    fa_crash_putc('\n');
}

#ifdef FA_CRASH_REGISTERS
static int fa_crash_readable(uintptr_t address) {
    FaCrashMapping region;
    return fa_crash_mapping_of(address, &region) && region.readable && region.end - address >= 8;
}

static void fa_crash_last_call(const mcontext_t *state) {
    uintptr_t back = (uintptr_t)state->regs[30];
    if (back < 4 || !fa_crash_readable(back - 4)) return;
    uint32_t call = *(const uint32_t *)(back - 4);
    uintptr_t target = 0;
    if ((call & 0xFC000000u) == 0x94000000u) {
        target = back - 4 + (uintptr_t)((int64_t)((int32_t)(call << 6) >> 6) * 4);
    } else if ((call & 0xFFFFFC1Fu) == 0xD63F0000u && ((call >> 5) & 31u) < 31u) {
        target = (uintptr_t)state->regs[(call >> 5) & 31u];
    } else {
        return;
    }
    fa_crash_where("which called", target);
    if (!fa_crash_readable(target)) return;
    uint32_t adrp = ((const uint32_t *)target)[0];
    uint32_t ldr = ((const uint32_t *)target)[1];
    if ((adrp & 0x9F00001Fu) != 0x90000010u || (ldr & 0xFFC003FFu) != 0xF9400211u) return;
    uint64_t page = (((uint64_t)((adrp >> 5) & 0x7FFFFu)) << 2) | ((adrp >> 29) & 3u);
    uintptr_t slot = (target & ~(uintptr_t)0xFFFu) +
                     (uintptr_t)((int64_t)(page << 43) >> 31) +
                     (uintptr_t)(((ldr >> 10) & 0xFFFu) * 8u);
    if (!fa_crash_readable(slot)) return;
    uintptr_t real = *(const uintptr_t *)slot;
    fa_crash_where("through its PLT, to", real);
}

static void fa_crash_registers_and_code(const mcontext_t *state) {
    for (int first = 0; first < 31; first += 4) {
        fa_crash_puts(fa_crash_program);
        fa_crash_putc(':');
        for (int r = first; r < first + 4 && r < 31; r++) {
            fa_crash_puts(" x");
            fa_crash_put_dec(r);
            fa_crash_putc('=');
            fa_crash_put_hex((unsigned long)state->regs[r]);
        }
        fa_crash_putc('\n');
    }
    fa_crash_puts(fa_crash_program);
    fa_crash_puts(": sp=");
    fa_crash_put_hex((unsigned long)state->sp);
    fa_crash_putc('\n');
    FaCrashMapping code;
    if (!fa_crash_mapping_of((uintptr_t)state->pc, &code) || !code.readable ||
        (uintptr_t)state->pc + 8 > code.end) {
        return;
    }
    uintptr_t pc = (uintptr_t)state->pc;
    uintptr_t from = (pc - code.start < 0x40u) ? code.start : pc - 0x40u;
    fa_crash_where("code from", from);
    fa_crash_puts(fa_crash_program);
    fa_crash_puts(": code");
    for (uintptr_t at = from; at <= pc + 4; at += 4) {
        fa_crash_putc(' ');
        fa_crash_put_hex32(*(const uint32_t *)at);
    }
    fa_crash_putc('\n');
}
#endif

static void fa_crashed(int sig, siginfo_t *info, void *context) {
    static int reporting;
    if (__atomic_exchange_n(&reporting, 1, __ATOMIC_ACQ_REL)) {
        for (;;) pause();
    }
    struct sigaction ending;
    memset(&ending, 0, sizeof(ending));
    ending.sa_handler = SIG_DFL;
    sigaction(SIGALRM, &ending, NULL);
    sigset_t alarm_only;
    sigemptyset(&alarm_only);
    sigaddset(&alarm_only, SIGALRM);
    pthread_sigmask(SIG_UNBLOCK, &alarm_only, NULL);
    alarm(FA_CRASH_GIVE_UP_S);

    fa_crash_puts(fa_crash_program);
    fa_crash_puts(": crashed with signal ");
    fa_crash_put_dec(sig);
    fa_crash_puts(", touching 0x");
    fa_crash_put_hex((unsigned long)(uintptr_t)(info ? info->si_addr : NULL));
    fa_crash_putc('\n');
    fa_crash_read_maps();
#ifdef FA_CRASH_REGISTERS
    const ucontext_t *state = (const ucontext_t *)context;
    fa_crash_where("in", (uintptr_t)state->uc_mcontext.pc);
    fa_crash_where("called from", (uintptr_t)state->uc_mcontext.regs[30]);
    fa_crash_last_call(&state->uc_mcontext);
    fa_crash_registers_and_code(&state->uc_mcontext);
#else
    (void)context;
#endif
    fa_crash_flush();
    _exit(128 + sig);
}

static void on_crash(const char *program) {
    fa_crash_program = program;
    setvbuf(stdout, NULL, _IOLBF, 0);
    stack_t stack;
    memset(&stack, 0, sizeof(stack));
    stack.ss_sp = fa_crash_stack;
    stack.ss_size = sizeof(fa_crash_stack);
    sigaltstack(&stack, NULL);
    static const int fatal[] = { SIGSEGV, SIGBUS, SIGILL, SIGABRT, SIGFPE };
    struct sigaction handler;
    memset(&handler, 0, sizeof(handler));
    handler.sa_sigaction = fa_crashed;
    handler.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigfillset(&handler.sa_mask);
    for (size_t i = 0; i < sizeof(fatal) / sizeof(fatal[0]); i++) {
        sigaction(fatal[i], &handler, NULL);
    }
}

#endif /* FACTORIO_ANDROID_CRASH_H */
