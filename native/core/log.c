#include "loader.h"

#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

#ifdef __ANDROID__
#include <android/log.h>
#define FA_LOG_TAG "factorio-loader"
#endif

static int verbose_enabled(void) {
    static int cached = -1;
    if (cached < 0) {
        const char *v = getenv("FACTORIO_LOADER_LOG");
        cached = (v && v[0] == '1') ? 1 : 0;
    }
    return cached;
}

void fa_log(const char *fmt, ...) {
    if (!verbose_enabled()) {
        return;
    }
    va_list ap;
#ifdef __ANDROID__
    va_start(ap, fmt);
    __android_log_vprint(ANDROID_LOG_INFO, FA_LOG_TAG, fmt, ap);
    va_end(ap);
#endif
    va_start(ap, fmt);
    fputs("[factorio-loader] ", stderr);
    vfprintf(stderr, fmt, ap);
    fputc('\n', stderr);
    va_end(ap);
}

void fa_die(const char *fmt, ...) {
    va_list ap;
#ifdef __ANDROID__
    va_start(ap, fmt);
    __android_log_vprint(ANDROID_LOG_FATAL, FA_LOG_TAG, fmt, ap);
    va_end(ap);
#endif
    va_start(ap, fmt);
    fputs("[factorio-loader] FATAL: ", stderr);
    vfprintf(stderr, fmt, ap);
    fputc('\n', stderr);
    va_end(ap);
    fflush(stderr);
    _exit(127);
}
