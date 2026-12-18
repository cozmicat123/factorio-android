#define _GNU_SOURCE
#include "loader.h"

#include <dlfcn.h>
#include <libgen.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

static void resolve_sibling_lib(const char *argv0, const char *libname, char *out, size_t out_sz) {
    char self[PATH_MAX];
    ssize_t n = readlink("/proc/self/exe", self, sizeof(self) - 1);
    if (n > 0) {
        self[n] = '\0';
    } else if (!realpath(argv0, self)) {
        snprintf(out, out_sz, "%s", libname);
        return;
    }
    char *dir = dirname(self);
    snprintf(out, out_sz, "%s/%s", dir, libname);
}

int main(int argc, char **argv) {
    if (argc < 2) {
        fprintf(stderr, "Usage: %s <factorio-arm64-binary> [factorio-args...]\n", argv[0]);
        return 2;
    }

    char be_path[PATH_MAX];
    const char *env_be = getenv("FACTORIO_BIONIC_EXTRAS");
    if (env_be && env_be[0]) {
        snprintf(be_path, sizeof(be_path), "%s", env_be);
    } else {
        resolve_sibling_lib(argv[0], "libbionicextras.so", be_path, sizeof(be_path));
    }

    int rc = fa_elf_run(argv[1], be_path, argc - 1, argv + 1);
    fflush(NULL);
    _exit(rc);
}
