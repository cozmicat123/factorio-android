/*
 * Signal-safe crash handler for native Android Bionic (no libhybris, no API-33 execinfo).
 * Adapted from JulioFerrero/pocket-foundry@7bb35b37d8240520589855b1b63e6124b3d1d6a3
 * (runtime/programs/crash.h), licensed under GPL-3.0.
 */
#ifndef FACTORIO_ANDROID_CRASH_H
#define FACTORIO_ANDROID_CRASH_H

#ifndef _GNU_SOURCE
#error "fa_crash.h needs _GNU_SOURCE defined before any include"
#endif

#include <dlfcn.h>
#include <fcntl.h>
#include <signal.h>
#include <stdarg.h>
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

__attribute__((format(printf, 1, 2))) static void fa_crash_print(const char *format, ...) {
    va_list args;
    va_start(args, format);
    const int length = vsnprintf(fa_crash_text + fa_crash_used,
                                 sizeof(fa_crash_text) - fa_crash_used, format, args);
    va_end(args);
    if (length > 0) fa_crash_used += (size_t)length;
    if (fa_crash_used > sizeof(fa_crash_text) - 1) fa_crash_used = sizeof(fa_crash_text) - 1;
    if (fa_crash_used < sizeof(fa_crash_text) - 1 &&
        (!fa_crash_used || fa_crash_text[fa_crash_used - 1] != '\n')) {
        return;
    }
    for (const char *at = fa_crash_text; fa_crash_used > 0;) {
        const ssize_t written = write(STDOUT_FILENO, at, fa_crash_used);
        if (written <= 0) break;
        at += written;
        fa_crash_used -= (size_t)written;
    }
    fa_crash_used = 0;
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
    if (!fa_crash_mapping_of(address, &region)) {
        fa_crash_print("%s: %s 0x%lx, mapped nowhere\n", fa_crash_program, what, (unsigned long)address);
        return;
    }
    static const char anonymous[] = "(anonymous)";
    if (!region.path_length) {
        region.path = anonymous;
        region.path_length = (int)(sizeof(anonymous) - 1);
    }
    fa_crash_print("%s: %s %.*s+0x%lx\n", fa_crash_program, what,
                   region.path_length, region.path,
                   (unsigned long)(address - region.start + region.offset));
}

#ifdef FA_CRASH_REGISTERS
static int fa_crash_readable(uintptr_t address) {
    FaCrashMapping region;
    return fa_crash_mapping_of(address, &region) && region.readable && region.end - address >= 8;
}

static void fa_crash_name(const char *what, uintptr_t address) {
    Dl_info info;
    memset(&info, 0, sizeof(info));
    if (dladdr((const void *)address, &info) && info.dli_sname) {
        fa_crash_print("%s: %s %s+0x%lx\n", fa_crash_program, what, info.dli_sname,
                       (unsigned long)(address - (uintptr_t)info.dli_saddr));
    }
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
    fa_crash_name("which is", target);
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
    fa_crash_name("which is", real);
}

static void fa_crash_registers_and_code(const mcontext_t *state) {
    for (int first = 0; first < 31; first += 4) {
        fa_crash_print("%s:", fa_crash_program);
        for (int r = first; r < first + 4 && r < 31; r++) {
            fa_crash_print(" x%d=%lx", r, (unsigned long)state->regs[r]);
        }
        fa_crash_print("\n");
    }
    fa_crash_print("%s: sp=%lx\n", fa_crash_program, (unsigned long)state->sp);
    FaCrashMapping code;
    if (!fa_crash_mapping_of((uintptr_t)state->pc, &code) || !code.readable ||
        (uintptr_t)state->pc + 8 > code.end) {
        return;
    }
    uintptr_t pc = (uintptr_t)state->pc;
    uintptr_t from = (pc - code.start < 0x40u) ? code.start : pc - 0x40u;
    fa_crash_where("code from", from);
    fa_crash_print("%s: code", fa_crash_program);
    for (uintptr_t at = from; at <= pc + 4; at += 4) {
        fa_crash_print(" %08x", *(const uint32_t *)at);
    }
    fa_crash_print("\n");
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

    fa_crash_print("%s: crashed with signal %d, touching 0x%lx\n",
                   fa_crash_program, sig, (unsigned long)(uintptr_t)(info ? info->si_addr : NULL));
    fa_crash_read_maps();
#ifdef FA_CRASH_REGISTERS
    const ucontext_t *state = (const ucontext_t *)context;
    fa_crash_where("in", (uintptr_t)state->uc_mcontext.pc);
    fa_crash_name("which is", (uintptr_t)state->uc_mcontext.pc);
    fa_crash_where("called from", (uintptr_t)state->uc_mcontext.regs[30]);
    fa_crash_last_call(&state->uc_mcontext);
    fa_crash_registers_and_code(&state->uc_mcontext);
#else
    (void)context;
#endif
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
