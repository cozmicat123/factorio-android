// Adapted from JulioFerrero/pocket-foundry@7bb35b37d8240520589855b1b63e6124b3d1d6a3
// (runtime/programs/pocketfoundry-low.c), licensed under GPL-3.0.
// Modified 2026-12-19 for factorio-android: SDL_opengl.h header, Android EGL defaults,
// FA_GL_LAYER_* env vars, and x86_64 host-test tail-jump trampoline.
//
// Factorio's trees take a pixel position from textureSize and turn it back into a place in the atlas with the size they
// know. The game's GPU compressor writes into the atlases itself.
#define _GNU_SOURCE
#define GL_GLEXT_PROTOTYPES
#include <SDL3/SDL_opengl.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <dirent.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#include "gpu-memory.h"
#include "low-astc.h"
#include "low-codec.h"
#include "low-shader.h"

#define MAX_UNITS 192

static void tell(const char* who, const char* format, va_list args) {
    char line[512];
    const int start = snprintf(line, sizeof line, "%s: ", who);
    vsnprintf(line + start, sizeof line - start - 1, format, args);
    strcat(line, "\n");
    fputs(line, stderr);
}

__attribute__((format(printf, 1, 2))) static void say(const char* format, ...) {
    va_list args;
    va_start(args, format);
    tell("Low sprites", format, args);
    va_end(args);
}

__attribute__((format(printf, 1, 2))) static void say_layer(const char* format, ...) {
    va_list args;
    va_start(args, format);
    tell("GL layer", format, args);
    va_end(args);
}

static int codec_of(GLenum format, enum codec* out) {
    switch (format) {
    case GL_COMPRESSED_RGB_S3TC_DXT1_EXT: case GL_COMPRESSED_SRGB_S3TC_DXT1_EXT: *out = BC1; return 1;
    case GL_COMPRESSED_RGBA_S3TC_DXT5_EXT: case GL_COMPRESSED_SRGB_ALPHA_S3TC_DXT5_EXT: *out = BC3; return 1;
    case GL_COMPRESSED_RED_RGTC1: *out = BC4; return 1;
    case GL_COMPRESSED_RG_RGTC2: *out = BC5; return 1;
    default: return 0;
    }
}

static void* gl_library;
static void* egl_library;
static void* (*real_eglGetProcAddress)(const char*);
static void* (*real_eglCreateContext)(void*, void*, void*, const int*);

void* eglCreateContext(void* display, void* config, void* share, const int* asked);
void* eglGetProcAddress(const char* name);

#define EGL_FORWARDS(X) X(eglChooseConfig) X(eglCopyBuffers) X(eglCreatePbufferSurface) \
    X(eglCreatePixmapSurface) X(eglCreateWindowSurface) X(eglDestroyContext) X(eglDestroySurface) \
    X(eglGetConfigAttrib) X(eglGetConfigs) X(eglGetCurrentDisplay) X(eglGetCurrentSurface) X(eglGetDisplay) \
    X(eglGetError) X(eglInitialize) X(eglMakeCurrent) X(eglQueryContext) X(eglQueryString) X(eglQuerySurface) \
    X(eglSwapBuffers) X(eglTerminate) X(eglWaitGL) X(eglWaitNative) X(eglBindTexImage) X(eglReleaseTexImage) \
    X(eglSurfaceAttrib) X(eglSwapInterval) X(eglBindAPI) X(eglQueryAPI) X(eglCreatePbufferFromClientBuffer) \
    X(eglReleaseThread) X(eglWaitClient) X(eglGetCurrentContext) X(eglCreateSync) X(eglDestroySync) \
    X(eglClientWaitSync) X(eglGetSyncAttrib) X(eglCreateImage) X(eglDestroyImage) X(eglGetPlatformDisplay) \
    X(eglCreatePlatformWindowSurface) X(eglCreatePlatformPixmapSurface) X(eglWaitSync)

// SDL loads this layer as its OpenGL and its EGL library and looks their functions up in it. On arm64 a tail jump hands
// any function its arguments.
#if defined(__aarch64__)
#define FORWARD(name) \
    __attribute__((visibility("hidden"))) void* forward_##name; \
    __asm__(".text\n.globl " #name "\n.type " #name ", %function\n" #name ":\n" \
            "  adrp x16, forward_" #name "\n  ldr x16, [x16, #:lo12:forward_" #name "]\n  br x16\n" \
            ".size " #name ", .-" #name "\n");
#elif defined(__x86_64__)
#define FORWARD(name) \
    __attribute__((visibility("hidden"))) void* forward_##name; \
    __asm__(".text\n.globl " #name "\n.type " #name ", @function\n" #name ":\n" \
            "  jmp *forward_" #name "(%rip)\n" \
            ".size " #name ", .-" #name "\n");
#else
#error "Unsupported architecture for GL/EGL forward trampoline"
#endif
EGL_FORWARDS(FORWARD)

static void* real_gl(const char* name) {
    void* found = gl_library ? dlsym(gl_library, name) : NULL;
    if (!found && real_eglGetProcAddress) found = real_eglGetProcAddress(name);
    return found;
}

static int halving;
static int astc_on;
static void astc_start(const char* dir);

__attribute__((constructor)) static void open_real(void) {
    const char* egl = getenv("FA_GL_LAYER_EGL");
    const char* gl = getenv("FA_GL_LAYER_GL");
#ifdef __ANDROID__
    const char* egl_name = egl && *egl ? egl : "libEGL.so";
    const char* gl_name = gl && *gl ? gl : egl_name;
#else
    const char* egl_name = egl && *egl ? egl : "libEGL.so.1";
    const char* gl_name = gl && *gl ? gl : egl_name;
#endif
    egl_library = dlopen(egl_name, RTLD_NOW | RTLD_LOCAL);
    gl_library = !strcmp(gl_name, egl_name) ? egl_library : dlopen(gl_name, RTLD_NOW | RTLD_LOCAL);
    if (!gl_library) say_layer("no OpenGL library (%s): %s", gl_name, dlerror());
    if (egl_library) real_eglGetProcAddress = dlsym(egl_library, "eglGetProcAddress");
#define RESOLVE_EGL(name) forward_##name = egl_library ? dlsym(egl_library, #name) : NULL; \
    if (!forward_##name && real_eglGetProcAddress) forward_##name = real_eglGetProcAddress(#name);
    EGL_FORWARDS(RESOLVE_EGL)
    real_eglCreateContext = egl_library ? dlsym(egl_library, "eglCreateContext") : NULL;
    if (!real_eglCreateContext && real_eglGetProcAddress)
        real_eglCreateContext = (__typeof__(real_eglCreateContext))real_eglGetProcAddress("eglCreateContext");
    const char* half = getenv("FA_GL_LAYER_HALF");
    halving = half && !strcmp(half, "1");
    astc_start(getenv("FA_GL_LAYER_ASTC"));
    if (astc_on && halving) {
        halving = 0;
        say("off, as the atlases are kept as ASTC");
    }
    say_layer("in front of %s and %s", gl_name, egl_name);
    if (halving) say("on");
}

#define HOOKS(X) \
    X(glActiveTexture) X(glBindTexture) X(glBindTextureUnit) X(glBindTextures) X(glCompressedTexSubImage2D) \
    X(glCompressedTextureSubImage2D) X(glGetTexLevelParameteriv) X(glGetTexLevelParameterfv) \
    X(glGetTextureLevelParameteriv) X(glGetTextureLevelParameterfv) X(glCopyImageSubData) X(glGetCompressedTexImage) \
    X(glGetCompressedTextureImage) X(glShaderSource) X(glAttachShader) X(glLinkProgram) X(glUseProgram) X(glUniform1i) \
    X(glUniform1iv) X(glProgramUniform1i) X(glProgramUniform1iv)
#define HALVED(X) X(glDeleteTextures) X(glTexStorage2D) X(glTextureStorage2D) X(glTexImage2D) X(glCompressedTexImage2D)
#define DRAWS(X) \
    X(glDrawArrays, (GLenum m, GLint f, GLsizei c), (m, f, c)) \
    X(glDrawArraysInstanced, (GLenum m, GLint f, GLsizei c, GLsizei n), (m, f, c, n)) \
    X(glDrawArraysInstancedBaseInstance, (GLenum m, GLint f, GLsizei c, GLsizei n, GLuint b), (m, f, c, n, b)) \
    X(glDrawArraysIndirect, (GLenum m, const void* i), (m, i)) \
    X(glMultiDrawArrays, (GLenum m, const GLint* f, const GLsizei* c, GLsizei n), (m, f, c, n)) \
    X(glMultiDrawArraysIndirect, (GLenum m, const void* i, GLsizei n, GLsizei s), (m, i, n, s)) \
    X(glDrawElements, (GLenum m, GLsizei c, GLenum t, const void* i), (m, c, t, i)) \
    X(glDrawElementsInstanced, (GLenum m, GLsizei c, GLenum t, const void* i, GLsizei n), (m, c, t, i, n)) \
    X(glDrawElementsBaseVertex, (GLenum m, GLsizei c, GLenum t, const void* i, GLint v), (m, c, t, i, v)) \
    X(glDrawElementsInstancedBaseVertex, (GLenum m, GLsizei c, GLenum t, const void* i, GLsizei n, GLint v), \
      (m, c, t, i, n, v)) \
    X(glDrawElementsInstancedBaseInstance, (GLenum m, GLsizei c, GLenum t, const void* i, GLsizei n, GLuint b), \
      (m, c, t, i, n, b)) \
    X(glDrawElementsInstancedBaseVertexBaseInstance, \
      (GLenum m, GLsizei c, GLenum t, const void* i, GLsizei n, GLint v, GLuint b), (m, c, t, i, n, v, b)) \
    X(glDrawRangeElements, (GLenum m, GLuint s, GLuint e, GLsizei c, GLenum t, const void* i), (m, s, e, c, t, i)) \
    X(glDrawRangeElementsBaseVertex, (GLenum m, GLuint s, GLuint e, GLsizei c, GLenum t, const void* i, GLint v), \
      (m, s, e, c, t, i, v)) \
    X(glDrawElementsIndirect, (GLenum m, GLenum t, const void* i), (m, t, i)) \
    X(glMultiDrawElements, (GLenum m, const GLsizei* c, GLenum t, const void* const* i, GLsizei n), (m, c, t, i, n)) \
    X(glMultiDrawElementsBaseVertex, \
      (GLenum m, const GLsizei* c, GLenum t, const void* const* i, GLsizei n, const GLint* v), (m, c, t, i, n, v)) \
    X(glMultiDrawElementsIndirect, (GLenum m, GLenum t, const void* i, GLsizei n, GLsizei s), (m, t, i, n, s))
#define OWN(X) X(glGetIntegerv) X(glMapBufferRange) X(glUnmapBuffer) X(glGetUniformLocation) X(glGetUniformiv) \
    X(glBufferSubData) X(glReadPixels) X(glPixelStorei) X(glGetError) X(glBindBuffer)
#define ASTC_HOOKED(X) X(glTexSubImage2D) X(glTextureSubImage2D) X(glCopyTexSubImage2D) X(glGetTexImage) \
    X(glGetTextureImage) X(glFramebufferTexture2D) X(glFramebufferTexture) X(glNamedFramebufferTexture) \
    X(glPixelStoref) X(glGenerateMipmap) X(glGenerateTextureMipmap)
#define ASTC_SHARED(X) X(glDeleteTextures) X(glTexImage2D) X(glTexStorage2D) X(glTextureStorage2D) \
    X(glCompressedTexImage2D) X(glCopyImageSubData) \
    X(glGetTexLevelParameteriv) X(glGetTexLevelParameterfv) X(glGetTextureLevelParameteriv) \
    X(glGetTextureLevelParameterfv) X(glPixelStorei)

#define REAL(name) static __typeof__(name)* real_##name;
#define DRAW_REAL(name, params, args) REAL(name)
HOOKS(REAL)
HALVED(REAL)
DRAWS(DRAW_REAL)
OWN(REAL)
ASTC_HOOKED(REAL)
#define HOOK(name) static __typeof__(name) hook_##name;
HOOKS(HOOK)
HALVED(HOOK)

static pthread_once_t own_loaded = PTHREAD_ONCE_INIT;

static void resolve_own(void) {
#define RESOLVE(name) if (!real_##name) real_##name = real_gl(#name);
    OWN(RESOLVE)
    HOOKS(RESOLVE)
    HALVED(RESOLVE)
    ASTC_HOOKED(RESOLVE)
}

static void load_own(void) { pthread_once(&own_loaded, resolve_own); }

#define HALF_FROM 1024

struct texture {
    int half;
    enum codec codec;
    GLenum format;
    GLsizei width, height;
    int levels;              // the game's last can be one too many at half
};

enum { ID_EMPTY = 0, ID_OCCUPIED = 1, ID_TOMBSTONE = 2 };

struct id_slot {
    GLuint id;
    uint8_t state;
    void* val;
};

struct id_map {
    struct id_slot* slots;
    size_t cap;
    size_t count;
    size_t used;
};

static size_t id_hash(GLuint id, size_t cap) { return (size_t)(id * 2654435761u) & (cap - 1); }

static int id_map_rehash(struct id_map* m, size_t new_cap) {
    struct id_slot* ns = calloc(new_cap, sizeof *ns);
    if (!ns) return 0;
    for (size_t i = 0; i < m->cap; i++) {
        if (m->slots[i].state != ID_OCCUPIED) continue;
        size_t j = id_hash(m->slots[i].id, new_cap);
        while (ns[j].state == ID_OCCUPIED) j = (j + 1) & (new_cap - 1);
        ns[j] = m->slots[i];
    }
    free(m->slots);
    m->slots = ns;
    m->cap = new_cap;
    m->used = m->count;
    return 1;
}

static void* id_map_get(const struct id_map* m, GLuint id) {
    if (!id || !m->cap) return NULL;
    for (size_t i = id_hash(id, m->cap);; i = (i + 1) & (m->cap - 1)) {
        const struct id_slot* s = &m->slots[i];
        if (s->state == ID_EMPTY) return NULL;
        if (s->state == ID_OCCUPIED && s->id == id) return s->val;
    }
}

static int id_map_put(struct id_map* m, GLuint id, void* val) {
    if (!id) return 0;
    if (!m->cap) {
        if (!id_map_rehash(m, 64)) return 0;
    } else if ((m->used + 1) * 2 > m->cap) {
        size_t next = (m->count * 4 < m->cap) ? m->cap : m->cap * 2;
        if (!id_map_rehash(m, next)) return 0;
    }
    size_t tomb = m->cap;
    for (size_t i = id_hash(id, m->cap);; i = (i + 1) & (m->cap - 1)) {
        struct id_slot* s = &m->slots[i];
        if (s->state == ID_OCCUPIED && s->id == id) {
            s->val = val;
            return 1;
        }
        if (s->state == ID_TOMBSTONE && tomb == m->cap) tomb = i;
        if (s->state == ID_EMPTY) {
            size_t dst = tomb < m->cap ? tomb : i;
            if (m->slots[dst].state == ID_EMPTY) m->used++;
            m->slots[dst] = (struct id_slot){id, ID_OCCUPIED, val};
            m->count++;
            return 1;
        }
    }
}

static void* id_map_remove(struct id_map* m, GLuint id) {
    if (!id || !m->cap) return NULL;
    for (size_t i = id_hash(id, m->cap);; i = (i + 1) & (m->cap - 1)) {
        struct id_slot* s = &m->slots[i];
        if (s->state == ID_EMPTY) return NULL;
        if (s->state == ID_OCCUPIED && s->id == id) {
            void* old = s->val;
            s->state = ID_TOMBSTONE;
            s->val = NULL;
            m->count--;
            return old;
        }
    }
}

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static struct id_map texture_map;
static long full_bytes, half_bytes;
static int halved_count;

static struct texture* texture_of(GLuint id, int make) {
    if (!id) return NULL;
    struct texture* t = id_map_get(&texture_map, id);
    if (!t && make) {
        t = calloc(1, sizeof *t);
        if (!t) return NULL;
        if (!id_map_put(&texture_map, id, t)) {
            free(t);
            return NULL;
        }
    }
    return t;
}

static struct texture texture_copy(GLuint id) {
    pthread_mutex_lock(&lock);
    const struct texture* found = texture_of(id, 0);
    const struct texture t = found ? *found : (struct texture){0};
    pthread_mutex_unlock(&lock);
    return t;
}

static int is_half(GLuint id) { return texture_copy(id).half; }

static GLsizei blocks(GLsizei size) { return (size + 3) / 4; }

static GLenum texture_binding(GLenum target) {
    switch (texture_target(target)) {
    case GL_TEXTURE_1D: return GL_TEXTURE_BINDING_1D;
    case GL_TEXTURE_2D: return GL_TEXTURE_BINDING_2D;
    case GL_TEXTURE_3D: return GL_TEXTURE_BINDING_3D;
    case GL_TEXTURE_1D_ARRAY: return GL_TEXTURE_BINDING_1D_ARRAY;
    case GL_TEXTURE_2D_ARRAY: return GL_TEXTURE_BINDING_2D_ARRAY;
    case GL_TEXTURE_RECTANGLE: return GL_TEXTURE_BINDING_RECTANGLE;
    case GL_TEXTURE_CUBE_MAP: return GL_TEXTURE_BINDING_CUBE_MAP;
    case GL_TEXTURE_CUBE_MAP_ARRAY: return GL_TEXTURE_BINDING_CUBE_MAP_ARRAY;
    case GL_TEXTURE_2D_MULTISAMPLE: return GL_TEXTURE_BINDING_2D_MULTISAMPLE;
    case GL_TEXTURE_2D_MULTISAMPLE_ARRAY: return GL_TEXTURE_BINDING_2D_MULTISAMPLE_ARRAY;
    default: return 0;
    }
}

static GLuint bound_texture(GLenum target) {
    const GLenum binding = texture_binding(target);
    if (!binding) return 0;
    load_own();
    GLint id = 0;
    real_glGetIntegerv(binding, &id);
    return (GLuint)id;
}

static GLuint bound_2d(void) { return bound_texture(GL_TEXTURE_2D); }

struct group {
    GLuint texture;
    int level, x, y;
    uint8_t mask;
    uint8_t block[4][16];
    struct group* next;
};

#define GROUP_BUCKETS 65536
static struct group* groups[GROUP_BUCKETS];
static long uploads, halved_blocks, split_groups, buffer_uploads;
static double halving_seconds, buffer_seconds, write_seconds;

static unsigned group_hash(GLuint texture, int level, int x, int y) {
    return (texture * 2654435761u ^ (unsigned)level * 40503u ^ (unsigned)x * 73856093u ^ (unsigned)y * 19349663u) %
           GROUP_BUCKETS;
}

static void forget_groups(GLuint texture) {
    for (int b = 0; b < GROUP_BUCKETS; b++)
        for (struct group** g = &groups[b]; *g;) {
            if ((*g)->texture == texture) {
                struct group* gone = *g;
                *g = gone->next;
                free(gone);
                split_groups--;
            } else
                g = &(*g)->next;
        }
}

/*
 * Adreno's OpenGL ES takes a compressed upload that ends in part of a block only when it reaches both the right and the
 * bottom edge, in any format, its own BC too (a vivo X200 Ultra's Adreno 830). An atlas 4092 tall is 2046 at half, and
 * the game's pieces along its bottom went missing. The last row and column of blocks are kept here, and go up from the
 * piece to the corner.
 */
struct edges {
    GLuint texture;
    int level;
    uint8_t* row;
    uint8_t* column;
    struct edges* next;
};

static struct edges* edge_list;

static struct edges* edges_of(GLuint texture, int level, int across, int down, int size, int row, int column) {
    for (struct edges* e = edge_list; e; e = e->next)
        if (e->texture == texture && e->level == level) return e;
    struct edges* e = calloc(1, sizeof *e);
    if (!e) return NULL;
    e->row = row ? calloc((size_t)across, (size_t)size) : NULL;
    e->column = column ? calloc((size_t)down, (size_t)size) : NULL;
    if ((row && !e->row) || (column && !e->column)) {
        free(e->row);
        free(e->column);
        free(e);
        return NULL;
    }
    e->texture = texture, e->level = level, e->next = edge_list;
    edge_list = e;
    return e;
}

static void forget_edges(GLuint texture) {
    for (struct edges** e = &edge_list; *e;) {
        if ((*e)->texture == texture) {
            struct edges* gone = *e;
            *e = gone->next;
            free(gone->row);
            free(gone->column);
            free(gone);
        } else
            e = &(*e)->next;
    }
}

static void forget(GLuint id) {
    pthread_mutex_lock(&lock);
    struct texture* t = id_map_remove(&texture_map, id);
    if (t && t->half) forget_groups(id), forget_edges(id);
    free(t);
    pthread_mutex_unlock(&lock);
}

static void* report(void* unused) {
    (void)unused;
    long last = -1;
    int still = 0;
    for (;;) {
        struct timespec ten = {10, 0};
        nanosleep(&ten, NULL);
        pthread_mutex_lock(&lock);
        // After 30 s without an upload the atlases are loaded, and 2x2s still waiting for the rest won't get it.
        still = uploads == last ? still + 1 : 0;
        if (still == 3)
            say("%d atlases kept at half: %ld MB of the game's -> %ld MB", halved_count, full_bytes >> 20,
                half_bytes >> 20);
        if (still == 3 && split_groups) {
            say("loading done: %ld 2x2s with nothing more to come let go", split_groups);
            for (int b = 0; b < GROUP_BUCKETS; b++)
                while (groups[b]) {
                    struct group* gone = groups[b];
                    groups[b] = gone->next;
                    free(gone);
                }
            split_groups = 0;
        }
        if (uploads != last)
            say("%ld uploads (%ld from a buffer, %.1f s reading them), %ld MB written at half; %.1f s halving, "
                "%.1f s of it writing; %ld 2x2s waiting for the rest", uploads, buffer_uploads, buffer_seconds,
                halved_blocks * 16 >> 20, halving_seconds, write_seconds, split_groups);
        last = uploads;
        pthread_mutex_unlock(&lock);
    }
    return NULL;
}

static int start_texture(GLuint id, GLenum format, GLsizei width, GLsizei height, int levels) {
    enum codec codec;
    const int half = id && codec_of(format, &codec) && width >= HALF_FROM && height >= 8;
    pthread_mutex_lock(&lock);
    struct texture* t = texture_of(id, 1);
    if (!t) {
        pthread_mutex_unlock(&lock);
        return 0;
    }
    if (t->half) forget_groups(id), forget_edges(id);
    memset(t, 0, sizeof *t);
    if (half) {
        t->half = 1, t->codec = codec, t->format = format, t->width = width, t->height = height;
        int most = 1;
        while ((width / 2) >> most || (height / 2) >> most) most++;
        t->levels = levels < most ? levels : most;
        long full = 0;
        for (int l = 0; l < levels && l < MAX_LEVELS; l++)
            full += (long)blocks(level_size(width, l)) * blocks(level_size(height, l)) * block_bytes(codec);
        full_bytes += full;
        half_bytes += full / 4;
        if (!halved_count++) {
            say("atlases from %d wide kept at half their width and height", HALF_FROM);
            pthread_t reporter;
            if (!pthread_create(&reporter, NULL, report, NULL)) pthread_detach(reporter);
        }
    }
    const int kept = half ? t->levels : 0;
    pthread_mutex_unlock(&lock);
    return kept;
}

static void send_blocks(const struct texture* t, int level, int x, int y, int width, int height, const uint8_t* data) {
    const GLsizei w = level_size(t->width / 2, level), h = level_size(t->height / 2, level);
    const GLsizei px = x * 4, py = y * 4;
    const GLsizei pw = (x + width) * 4 > w ? w - px : width * 4, ph = (y + height) * 4 > h ? h - py : height * 4;
    if (pw <= 0 || ph <= 0) return;
    real_glCompressedTexSubImage2D(GL_TEXTURE_2D, level, px, py, pw, ph, t->format,
                                   width * height * block_bytes(t->codec), data);
}

static void write_blocks(GLuint id, const struct texture* t, int level, int x, int y, int width, int height,
                         const uint8_t* data) {
    const GLsizei w = level_size(t->width / 2, level), h = level_size(t->height / 2, level);
    const int across = blocks(w), down = blocks(h), size = block_bytes(t->codec);
    const int row = (h & 3) && y + height == down, column = (w & 3) && x + width == across;
    if (!row && !column) {
        send_blocks(t, level, x, y, width, height, data);
        return;
    }
    const int corner = x + width == across && y + height == down;
    uint8_t* rest = malloc((size_t)(row ? across - x : down - y) * size);
    pthread_mutex_lock(&lock);
    struct edges* e = rest ? edges_of(id, level, across, down, size, h & 3, w & 3) : NULL;
    if (e && row) memcpy(e->row + (size_t)x * size, data + (size_t)(height - 1) * width * size, (size_t)width * size);
    if (e && column)
        for (int r = 0; r < height; r++)
            memcpy(e->column + (size_t)(y + r) * size, data + ((size_t)r * width + width - 1) * size, size);
    if (e && !corner) {
        if (row) memcpy(rest, e->row + (size_t)x * size, (size_t)(across - x) * size);
        else memcpy(rest, e->column + (size_t)y * size, (size_t)(down - y) * size);
    }
    pthread_mutex_unlock(&lock);
    if (!e || corner) {
        send_blocks(t, level, x, y, width, height, data);
    } else if (row) {
        if (height > 1) send_blocks(t, level, x, y, width, height - 1, data);
        send_blocks(t, level, x, down - 1, across - x, 1, rest);
    } else {
        uint8_t* left = width > 1 ? malloc((size_t)(width - 1) * height * size) : NULL;
        if (left) {
            for (int r = 0; r < height; r++)
                memcpy(left + (size_t)r * (width - 1) * size, data + (size_t)r * width * size, (size_t)(width - 1) * size);
            send_blocks(t, level, x, y, width - 1, height, left);
            free(left);
        } else if (width > 1) {
            send_blocks(t, level, x, y, width, height, data);
        }
        send_blocks(t, level, across - 1, y, 1, down - y, rest);
    }
    free(rest);
}

struct upload {
    const uint8_t* src;
    int x, y, width, height, size;
};

static const uint8_t* game_block(const struct upload* u, int bx, int by) {
    return u->src + ((size_t)(by - u->y) * u->width + (bx - u->x)) * u->size;
}

static double now(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec + t.tv_nsec / 1e9;
}

// The game uploads some 2x2s in parts: each part is halved with what came before, which is kept until the rest comes.
static int merge_group(GLuint id, int level, int gx, int gy, uint8_t here, uint8_t whole, const struct upload* u,
                       struct group* kept) {
    pthread_mutex_lock(&lock);
    const unsigned hash = group_hash(id, level, gx, gy);
    struct group** link = &groups[hash];
    while (*link && ((*link)->texture != id || (*link)->level != level || (*link)->x != gx || (*link)->y != gy))
        link = &(*link)->next;
    struct group* g = *link;
    if (!g) {
        g = calloc(1, sizeof *g);
        if (!g) {
            pthread_mutex_unlock(&lock);
            return 0;
        }
        g->texture = id, g->level = level, g->x = gx, g->y = gy;
        g->next = groups[hash];
        groups[hash] = g;
        link = &groups[hash];
        split_groups++;
    }
    for (int q = 0; q < 4; q++)
        if (here >> q & 1) memcpy(g->block[q], game_block(u, 2 * gx + (q & 1), 2 * gy + (q >> 1)), u->size);
    g->mask |= here;
    *kept = *g;
    if ((g->mask & whole) == whole) {
        *link = g->next;
        free(g);
        split_groups--;
    }
    pthread_mutex_unlock(&lock);
    return 1;
}

static int upload_half(GLuint id, const struct texture* t, int level, const struct upload* u) {
    if (level >= t->levels) return 1;
    const double started = now();
    const int game_w = blocks(level_size(t->width, level)), game_h = blocks(level_size(t->height, level));
    const int half_w = blocks(level_size(t->width / 2, level)), half_h = blocks(level_size(t->height / 2, level));
    int gx0 = u->x / 2, gy0 = u->y / 2, gx1 = (u->x + u->width + 1) / 2, gy1 = (u->y + u->height + 1) / 2;
    if (gx1 > half_w) gx1 = half_w;
    if (gy1 > half_h) gy1 = half_h;
    if (gx1 <= gx0 || gy1 <= gy0) return 1;
    const int w = gx1 - gx0, h = gy1 - gy0;
    uint8_t* out = malloc((size_t)w * h * u->size);
    if (!out) return 0;
    static const uint8_t clear[16] = {0};
    for (int gy = gy0; gy < gy1; gy++)
        for (int gx = gx0; gx < gx1; gx++) {
            uint8_t whole = 0, here = 0;
            for (int q = 0; q < 4; q++) {
                const int bx = 2 * gx + (q & 1), by = 2 * gy + (q >> 1);
                if (bx >= game_w || by >= game_h) continue;
                whole |= 1 << q;
                if (bx >= u->x && bx < u->x + u->width && by >= u->y && by < u->y + u->height) here |= 1 << q;
            }
            struct group kept;
            kept.mask = 0;
            if (here != whole && !merge_group(id, level, gx, gy, here, whole, u, &kept)) {
                free(out);
                return 0;
            }
            const uint8_t* four[4];
            for (int q = 0; q < 4; q++) {
                const int cx = 2 * gx + (q & 1) < game_w ? q & 1 : 0, cy = 2 * gy + (q >> 1) < game_h ? q >> 1 : 0;
                const int c = cy * 2 + cx;
                if (here >> c & 1) four[q] = game_block(u, 2 * gx + cx, 2 * gy + cy);
                else if (kept.mask >> c & 1) four[q] = kept.block[c];
                else four[q] = clear;
            }
            halve_blocks(t->codec, four, out + ((size_t)(gy - gy0) * w + (gx - gx0)) * u->size);
        }
    const double written = now();
    write_blocks(id, t, level, gx0, gy0, w, h, out);
    free(out);
    pthread_mutex_lock(&lock);
    write_seconds += now() - written;
    uploads++;
    halved_blocks += (long)w * h;
    halving_seconds += now() - started;
    pthread_mutex_unlock(&lock);
    return 1;
}

static int sub_image(GLuint id, GLint level, GLint x, GLint y, GLsizei width, GLsizei height, GLenum format,
                     GLsizei size, const void* data) {
    const struct texture t = texture_copy(id);
    if (!t.half) return 0;
    if (format != t.format || (x & 3) || (y & 3)) {
        say("an upload to atlas %u at %d,%d in format 0x%x left out", id, x, y, format);
        return 1;
    }
    struct upload u = {data, x / 4, y / 4, blocks(width), blocks(height), block_bytes(t.codec)};
    if (size < u.width * u.height * u.size) {
        static int told;
        if (!told++) say("an upload to atlas %u at %d,%d left out: %d bytes for %dx%d", id, x, y, size, width, height);
        return 1;
    }
    load_own();
    GLint unpack = 0;
    real_glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &unpack);
    if (!unpack) return upload_half(id, &t, level, &u);
    const double started = now();
    const uint8_t* mapped = real_glMapBufferRange(GL_PIXEL_UNPACK_BUFFER, (GLintptr)data, size, GL_MAP_READ_BIT);
    if (!mapped) {
        say("atlas %u: its unpack buffer can't be read", id);
        return 1;
    }
    // The layer's own uploads read client memory, not the unpack buffer.
    uint8_t* copy = malloc(size);
    if (!copy) {
        real_glUnmapBuffer(GL_PIXEL_UNPACK_BUFFER);
        return 0;
    }
    memcpy(copy, mapped, size);
    real_glUnmapBuffer(GL_PIXEL_UNPACK_BUFFER);
    real_glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
    pthread_mutex_lock(&lock);
    buffer_uploads++;
    buffer_seconds += now() - started;
    pthread_mutex_unlock(&lock);
    u.src = copy;
    const int done = upload_half(id, &t, level, &u);
    real_glBindBuffer(GL_PIXEL_UNPACK_BUFFER, (GLuint)unpack);
    free(copy);
    return done;
}

static __thread GLenum active_unit;
static __thread GLuint bound_units[MAX_UNITS];
static __thread GLuint current_program;

static void hook_glActiveTexture(GLenum unit) {
    active_unit = unit - GL_TEXTURE0;
    real_glActiveTexture(unit);
}

static void hook_glBindTexture(GLenum target, GLuint texture) {
    if (target == GL_TEXTURE_2D && active_unit < MAX_UNITS) bound_units[active_unit] = texture;
    real_glBindTexture(target, texture);
}

static void hook_glBindTextureUnit(GLuint unit, GLuint texture) {
    if (unit < MAX_UNITS) bound_units[unit] = texture;
    real_glBindTextureUnit(unit, texture);
}

static void hook_glBindTextures(GLuint first, GLsizei count, const GLuint* list) {
    for (GLsizei i = 0; i < count && first + i < MAX_UNITS; i++) bound_units[first + i] = list ? list[i] : 0;
    real_glBindTextures(first, count, list);
}

static void hook_glDeleteTextures(GLsizei count, const GLuint* list) {
    for (GLsizei i = 0; list && i < count; i++) forget(list[i]);
    real_glDeleteTextures(count, list);
}

static void hook_glTexStorage2D(GLenum target, GLsizei levels, GLenum format, GLsizei width, GLsizei height) {
    const GLuint id = bound_texture(target);
    const int kept = target == GL_TEXTURE_2D && id ? start_texture(id, format, width, height, levels) : 0;
    if (kept) levels = kept, width /= 2, height /= 2;
    real_glTexStorage2D(target, levels, format, width, height);
}

static void hook_glTextureStorage2D(GLuint id, GLsizei levels, GLenum format, GLsizei width, GLsizei height) {
    const int kept = id ? start_texture(id, format, width, height, levels) : 0;
    if (kept) levels = kept, width /= 2, height /= 2;
    real_glTextureStorage2D(id, levels, format, width, height);
}

static void hook_glTexImage2D(GLenum target, GLint level, GLint format, GLsizei width, GLsizei height, GLint border,
                              GLenum data_format, GLenum type, const void* data) {
    if (target != GL_TEXTURE_2D) {
        real_glTexImage2D(target, level, format, width, height, border, data_format, type, data);
        return;
    }
    const GLuint id = bound_2d();
    enum codec codec;
    if (level == 0) {
        // The game makes an atlas in a BC format with no data and fills it later.
        const int bc = !data && codec_of((GLenum)format, &codec);
        if (start_texture(id, bc ? (GLenum)format : 0, width, height, MAX_LEVELS)) {
            real_glTexImage2D(target, 0, format, width / 2, height / 2, border, data_format, type, NULL);
            return;
        }
    } else {
        const struct texture t = texture_copy(id);
        if (t.half) {
            if (level < t.levels) {
                const GLsizei w = level_size(t.width / 2, level), h = level_size(t.height / 2, level);
                real_glTexImage2D(target, level, format, w, h, border, data_format, type, NULL);
            }
            return;
        }
    }
    real_glTexImage2D(target, level, format, width, height, border, data_format, type, data);
}

static void hook_glCompressedTexImage2D(GLenum target, GLint level, GLenum format, GLsizei width, GLsizei height,
                                        GLint border, GLsizei size, const void* data) {
    if (target != GL_TEXTURE_2D) {
        real_glCompressedTexImage2D(target, level, format, width, height, border, size, data);
        return;
    }
    const GLuint id = bound_2d();
    if (level == 0) start_texture(id, format, width, height, MAX_LEVELS);
    const struct texture t = texture_copy(id);
    if (t.half) {
        if (level >= t.levels) return;
        const GLsizei w = level_size(t.width / 2, level), h = level_size(t.height / 2, level);
        const GLsizei kept = blocks(w) * blocks(h) * block_bytes(t.codec);
        real_glCompressedTexImage2D(target, level, format, w, h, border, kept, NULL);
        load_own();
        GLint unpack = 0;
        real_glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &unpack);
        // With an unpack buffer bound, data is an offset into it, and NULL is offset 0.
        if (data || unpack) sub_image(id, level, 0, 0, width, height, format, size, data);
        return;
    }
    real_glCompressedTexImage2D(target, level, format, width, height, border, size, data);
}

static void hook_glCompressedTexSubImage2D(GLenum target, GLint level, GLint x, GLint y, GLsizei width,
                                           GLsizei height, GLenum format, GLsizei size, const void* data) {
    if (target == GL_TEXTURE_2D && sub_image(bound_2d(), level, x, y, width, height, format, size, data)) return;
    real_glCompressedTexSubImage2D(target, level, x, y, width, height, format, size, data);
}

static void hook_glCompressedTextureSubImage2D(GLuint id, GLint level, GLint x, GLint y, GLsizei width,
                                               GLsizei height, GLenum format, GLsizei size, const void* data) {
    if (is_half(id)) {
        const GLuint was = bound_2d();
        real_glBindTexture(GL_TEXTURE_2D, id);
        const int done = sub_image(id, level, x, y, width, height, format, size, data);
        real_glBindTexture(GL_TEXTURE_2D, was);
        if (done) return;
    }
    real_glCompressedTextureSubImage2D(id, level, x, y, width, height, format, size, data);
}

static int game_size(GLuint id, GLint level, GLenum name, GLint* out) {
    const struct texture t = texture_copy(id);
    if (!t.half) return 0;
    const GLsizei w = level_size(t.width, level), h = level_size(t.height, level);
    switch (name) {
    case GL_TEXTURE_WIDTH: *out = w; return 1;
    case GL_TEXTURE_HEIGHT: *out = h; return 1;
    case GL_TEXTURE_COMPRESSED_IMAGE_SIZE: *out = blocks(w) * blocks(h) * block_bytes(t.codec); return 1;
    default: return 0;
    }
}

static void hook_glGetTexLevelParameteriv(GLenum target, GLint level, GLenum name, GLint* out) {
    if (target == GL_TEXTURE_2D && game_size(bound_2d(), level, name, out)) return;
    real_glGetTexLevelParameteriv(target, level, name, out);
}

static void hook_glGetTexLevelParameterfv(GLenum target, GLint level, GLenum name, GLfloat* out) {
    GLint size;
    if (target == GL_TEXTURE_2D && game_size(bound_2d(), level, name, &size)) {
        *out = (GLfloat)size;
        return;
    }
    real_glGetTexLevelParameterfv(target, level, name, out);
}

static void hook_glGetTextureLevelParameteriv(GLuint id, GLint level, GLenum name, GLint* out) {
    if (game_size(id, level, name, out)) return;
    real_glGetTextureLevelParameteriv(id, level, name, out);
}

static void hook_glGetTextureLevelParameterfv(GLuint id, GLint level, GLenum name, GLfloat* out) {
    GLint size;
    if (game_size(id, level, name, &size)) {
        *out = (GLfloat)size;
        return;
    }
    real_glGetTextureLevelParameterfv(id, level, name, out);
}

static void hook_glCopyImageSubData(GLuint src, GLenum src_target, GLint src_level, GLint sx, GLint sy, GLint sz,
                                    GLuint dst, GLenum dst_target, GLint dst_level, GLint dx, GLint dy, GLint dz,
                                    GLsizei width, GLsizei height, GLsizei depth) {
    if (is_half(src) || is_half(dst)) {
        static int told;
        if (!told++) say("a copy to or from an atlas kept at half left out (the game's GPU compressor is on?)");
        return;
    }
    real_glCopyImageSubData(src, src_target, src_level, sx, sy, sz, dst, dst_target, dst_level, dx, dy, dz, width,
                            height, depth);
}

// Factorio's fast start keeps the atlases on disk.
static int read_back(GLuint id, GLint level, void* out, GLsizei room) {
    const struct texture t = texture_copy(id);
    if (!t.half || level < 0 || t.levels < 1) return 0;
    load_own();
    const int size = block_bytes(t.codec);
    const int game_w = blocks(level_size(t.width, level)), game_h = blocks(level_size(t.height, level));
    const GLint kept = level < t.levels ? level : t.levels - 1;
    const int half_w = blocks(level_size(t.width / 2, kept)), half_h = blocks(level_size(t.height / 2, kept));
    const size_t want = (size_t)game_w * game_h * size;
    if (room >= 0 && (size_t)room < want) return 1;
    GLint pack = 0;
    real_glGetIntegerv(GL_PIXEL_PACK_BUFFER_BINDING, &pack);
    // The driver's read fails without a word, and the game would keep what was in the buffer as its atlas.
    uint8_t* half = calloc((size_t)half_w * half_h, size);
    uint8_t* full = pack && half ? malloc(want) : out;
    if (!half || (pack && !full)) {
        free(half);
        return 0;
    }
    if (pack) real_glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    // MobileGlues has no DSA one, and the app's driver check finds this call right.
    if (real_glGetCompressedTexImage) {
        const GLuint was = bound_2d();
        if (was != id) real_glBindTexture(GL_TEXTURE_2D, id);
        real_glGetCompressedTexImage(GL_TEXTURE_2D, kept, half);
        if (was != id) real_glBindTexture(GL_TEXTURE_2D, was);
    } else
        real_glGetCompressedTextureImage(id, kept, half_w * half_h * size, half);
    for (int by = 0; by < game_h; by++)
        for (int bx = 0; bx < game_w; bx++) {
            int hx = bx / 2, hy = by / 2;
            if (hx >= half_w) hx = half_w - 1;
            if (hy >= half_h) hy = half_h - 1;
            double_block(t.codec, half + ((size_t)hy * half_w + hx) * size, (bx & 1) + 2 * (by & 1),
                         full + ((size_t)by * game_w + bx) * size);
        }
    free(half);
    if (pack) {
        real_glBindBuffer(GL_PIXEL_PACK_BUFFER, (GLuint)pack);
        real_glBufferSubData(GL_PIXEL_PACK_BUFFER, (GLintptr)out, want, full);
        free(full);
    }
    static int told;
    if (!told++) say("the game reads its atlases back (fast start): given at its own size");
    return 1;
}

static void hook_glGetCompressedTexImage(GLenum target, GLint level, void* out) {
    if (target == GL_TEXTURE_2D && read_back(bound_2d(), level, out, -1)) return;
    real_glGetCompressedTexImage(target, level, out);
}

static void hook_glGetCompressedTextureImage(GLuint id, GLint level, GLsizei size, void* out) {
    if (size >= 0 && read_back(id, level, out, size)) return;
    real_glGetCompressedTextureImage(id, level, size, out);
}

struct uniform {
    GLint sampler, shift, unit, last;
};

struct program {
    struct names samplers;
    int count;
    struct uniform* uniforms;
    int dirty;
};

static struct id_map shader_map;
static struct id_map program_map;

static void hook_glShaderSource(GLuint shader, GLsizei count, const GLchar* const* strings, const GLint* lengths) {
    struct text src = {0};
    for (GLsizei i = 0; i < count; i++)
        text_add(&src, strings[i], lengths && lengths[i] >= 0 ? (size_t)lengths[i] : strlen(strings[i]));
    struct names used = {0};
    char* changed = src.s && !src.failed ? rewrite_shader(src.s, &used) : NULL;
    pthread_mutex_lock(&lock);
    struct names* old = id_map_remove(&shader_map, shader);
    if (old) {
        names_free(old);
        free(old);
    }
    if (used.count > 0) {
        struct names* stored = calloc(1, sizeof *stored);
        if (stored && id_map_put(&shader_map, shader, stored)) {
            *stored = used;
        } else {
            free(stored);
            names_free(&used);
            free(changed);
            changed = NULL;
        }
    } else {
        names_free(&used);
    }
    pthread_mutex_unlock(&lock);
    if (changed) {
        const GLchar* one[1] = {changed};
        real_glShaderSource(shader, 1, one, NULL);
        free(changed);
    } else
        real_glShaderSource(shader, count, strings, lengths);
    free(src.s);
}

static void hook_glAttachShader(GLuint program, GLuint shader) {
    pthread_mutex_lock(&lock);
    const struct names* sn = id_map_get(&shader_map, shader);
    if (sn && sn->count > 0) {
        struct program* p = id_map_get(&program_map, program);
        if (!p) {
            p = calloc(1, sizeof *p);
            if (p && !id_map_put(&program_map, program, p)) {
                free(p);
                p = NULL;
            }
        }
        if (p) {
            for (int i = 0; i < sn->count; i++)
                names_add(&p->samplers, sn->name[i], strlen(sn->name[i]));
        }
    }
    pthread_mutex_unlock(&lock);
    real_glAttachShader(program, shader);
}

static void hook_glLinkProgram(GLuint program) {
    real_glLinkProgram(program);
    pthread_mutex_lock(&lock);
    struct program* p = id_map_get(&program_map, program);
    if (p && p->samplers.count) {
        load_own();
        free(p->uniforms);
        p->uniforms = calloc(p->samplers.count, sizeof *p->uniforms);
        p->count = 0;
        for (int i = 0; p->uniforms && i < p->samplers.count; i++) {
            char shift[160];
            snprintf(shift, sizeof shift, HALF_PREFIX "%s", p->samplers.name[i]);
            const GLint sampler = real_glGetUniformLocation(program, p->samplers.name[i]);
            const GLint location = real_glGetUniformLocation(program, shift);
            if (sampler >= 0 && location >= 0) p->uniforms[p->count++] = (struct uniform){sampler, location, -1, -1};
        }
        p->dirty = 1;
    }
    pthread_mutex_unlock(&lock);
}

static void hook_glUseProgram(GLuint program) {
    current_program = program;
    real_glUseProgram(program);
}

static void mark_units(GLuint program) {
    pthread_mutex_lock(&lock);
    struct program* p = id_map_get(&program_map, program);
    if (p) p->dirty = 1;
    pthread_mutex_unlock(&lock);
}

static void hook_glUniform1i(GLint location, GLint value) {
    mark_units(current_program);
    real_glUniform1i(location, value);
}

static void hook_glUniform1iv(GLint location, GLsizei count, const GLint* values) {
    mark_units(current_program);
    real_glUniform1iv(location, count, values);
}

static void hook_glProgramUniform1i(GLuint program, GLint location, GLint value) {
    mark_units(program);
    real_glProgramUniform1i(program, location, value);
}

static void hook_glProgramUniform1iv(GLuint program, GLint location, GLsizei count, const GLint* values) {
    mark_units(program);
    real_glProgramUniform1iv(program, location, count, values);
}

static void before_draw(void) {
    const GLuint program = current_program;
    if (!program) return;
    pthread_mutex_lock(&lock);
    struct program* p = id_map_get(&program_map, program);
    if (p && p->count) {
        if (p->dirty) {
            load_own();
            for (int i = 0; i < p->count; i++)
                real_glGetUniformiv(program, p->uniforms[i].sampler, &p->uniforms[i].unit);
            p->dirty = 0;
        }
        for (int i = 0; i < p->count; i++) {
            struct uniform* u = &p->uniforms[i];
            const struct texture* t = u->unit >= 0 && u->unit < MAX_UNITS ? texture_of(bound_units[u->unit], 0) : NULL;
            const GLint shift = t && t->half ? 1 : 0;
            if (shift != u->last) {
                real_glUniform1i(u->shift, shift);
                u->last = shift;
            }
        }
    }
    pthread_mutex_unlock(&lock);
}

// ASTC 4x4 from the game's own texels is as sharp as BC7 at BC3's size, where BC made into ASTC has the loss of both.
// The game makes its RGBA atlases empty and fills them a sprite at a time on a first start, a whole level at once
// from its fast start, and their mipmaps by copying from a framebuffer. It also makes an empty RGBA texture 4096x4096
// that it only draws into.

#ifndef GL_COMPRESSED_RGBA_ASTC_4x4_KHR
#define GL_COMPRESSED_RGBA_ASTC_4x4_KHR 0x93B0
#endif
#define ASTC_FROM 4096
#define ASTC_SPRITE 4096
#define ASTC_STRIP 16
#define ASTC_HERE_PX (256 * 256)
#define ASTC_SETTLE 60.0

#define ASTC_CHUNK (512 << 10)

enum { ASTC_NONE, ASTC_PENDING, ASTC_KEPT, ASTC_PLAIN };

// A block only part of whose texels have come: the rest come with the sprite next to it.
struct astc_part {
    uint32_t block, stamp;
    uint16_t mask;
    uint8_t texels[64];
};

// The blocks of a level the game fills a piece at a time go to a file as they're made, and the file becomes the
// level's cache: a copy of its texels until it's whole took 1.4 GB on a Mali-G610 with Medium sprites.
struct astc_level {
    GLsizei w, h;
    int making, fd, lost, clear_due, queued;
    char* blocks_path;
    struct astc_part* parts;
    size_t part_room, part_count;
    double last_upload;
    int keyed;
    uint64_t key[2];
};

// Uncompressed, sprites too big for the atlases come in a texture each, made empty and filled by one upload: 420 MB
// of RGBA with High sprites. Those of less than 64x64 add up to 5 MB.
struct astc_texture {
    int state, sprite;
    GLint internal;
    GLsizei width, height;
    struct astc_level level[MAX_LEVELS];
};

static const char* astc_dir;
static const char* astc_pins_path;
static const char* astc_effort = "fastest";
static int astc_failed;
static pthread_mutex_t astc_lock = PTHREAD_MUTEX_INITIALIZER;
static struct id_map astc_map;
static int astc_making, astc_clears_due;
static long astc_hits, astc_made, astc_temp_count, astc_by_name, astc_named, astc_sprites, astc_parts, astc_parts_most;
static long astc_parts_again;
static uint32_t astc_stamp;
static int astc_works;
static double astc_encode_seconds, astc_hash_seconds, astc_px, astc_hashed, astc_direct_seconds, astc_copy_seconds;
static long astc_directs, astc_copies, astc_pool_runs;
static int astc_report_due;
static double astc_last_work, astc_last_scan;

static struct astc_texture* astc_of(GLuint id, int make) {
    if (!id) return NULL;
    struct astc_texture* t = id_map_get(&astc_map, id);
    if (!t && make) {
        t = calloc(1, sizeof *t);
        if (!t) return NULL;
        if (!id_map_put(&astc_map, id, t)) {
            free(t);
            return NULL;
        }
    }
    return t;
}

static size_t astc_size(GLsizei w, GLsizei h) { return (size_t)blocks(w) * blocks(h) * 16; }

struct astc_job {
    const uint8_t* src;
    size_t stride;
    int w, h;
    uint8_t* out;
};

// Blocks made for a level, where they go in it, and for the blocks along an edge, which those are.
struct astc_item {
    struct astc_job job;
    GLsizei x, y, w, h;
    int edge, down;
    GLsizei line, b0, b1;
};

#define ASTC_ITEMS 5

// Without a level, the blocks are the caller's, who waits for them.
struct astc_task {
    struct astc_level* l;
    GLuint id;
    GLint level;
    uint32_t stamp;
    int count, done, ok;
    int* failed;
    double seconds;
    size_t bytes;
    uint8_t* memory;
    struct astc_item item[ASTC_ITEMS];
};

// Uploads are encoded by the workers while the game goes on, and their blocks put in place in the order they came:
// encoding each on the game's thread made a Medium start on a Mali-G610 take 616 s instead of 215.
#define ASTC_RING 4096
#define ASTC_QUEUE_BYTES (8 << 20)

static pthread_mutex_t pool_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t pool_wake = PTHREAD_COND_INITIALIZER, pool_finished = PTHREAD_COND_INITIALIZER;
static struct astc_task* pool_ring[ASTC_RING];
static unsigned long pool_head, pool_next, pool_tail;
static size_t pool_bytes;
static int pool_threads = -1, pool_idle, pool_waiting;
static long astc_queued;

static void astc_encode_task(struct astc_task* task) {
    const double started = now();
    int ok = 1;
    for (int i = 0; i < task->count; i++) {
        const struct astc_job* j = &task->item[i].job;
        ok &= low_astc_encode(j->src, j->stride, j->w, j->h, j->out);
    }
    task->seconds = now() - started;
    task->ok = ok;
}

static void* pool_worker(void* unused) {
    (void)unused;
    pthread_mutex_lock(&pool_lock);
    for (;;) {
        while (pool_next == pool_tail) {
            pool_idle++;
            pthread_cond_wait(&pool_wake, &pool_lock);
            pool_idle--;
        }
        struct astc_task* task = pool_ring[pool_next++ % ASTC_RING];
        pthread_mutex_unlock(&pool_lock);
        astc_encode_task(task);
        pthread_mutex_lock(&pool_lock);
        task->done = 1;
        if (pool_waiting) pthread_cond_signal(&pool_finished);
    }
    return NULL;
}

static void pool_start(void) {
    if (pool_threads >= 0) return;
    pool_threads = 0;
    const long cores = sysconf(_SC_NPROCESSORS_ONLN);
    for (long i = 1; i < cores && i < 16; i++) {
        pthread_t thread;
        if (!pthread_create(&thread, NULL, pool_worker, NULL)) {
            pthread_detach(thread);
            pool_threads++;
        }
    }
}

static void astc_apply(struct astc_task* task);

// With pool_lock held: the oldest task put in place if it's done, else one that waits encoded here, else a wait.
static void astc_step(void) {
    struct astc_task* head = pool_ring[pool_head % ASTC_RING];
    if (head->done) {
        pool_head++;
        pool_bytes -= head->bytes;
        pthread_mutex_unlock(&pool_lock);
        astc_apply(head);
        pthread_mutex_lock(&pool_lock);
    } else if (pool_next != pool_tail) {
        struct astc_task* task = pool_ring[pool_next++ % ASTC_RING];
        pthread_mutex_unlock(&pool_lock);
        astc_encode_task(task);
        pthread_mutex_lock(&pool_lock);
        task->done = 1;
    } else {
        pool_waiting++;
        pthread_cond_wait(&pool_finished, &pool_lock);
        pool_waiting--;
    }
}

// The tasks done so far put in place; with all, every task.
static void astc_catch_up(int all) {
    if (!astc_queued) return;
    pthread_mutex_lock(&pool_lock);
    while (pool_head != pool_tail && (all || pool_ring[pool_head % ASTC_RING]->done)) astc_step();
    pthread_mutex_unlock(&pool_lock);
}

static void astc_push(struct astc_task* task) {
    pthread_mutex_lock(&pool_lock);
    pool_start();
    while (pool_tail - pool_head == ASTC_RING ||
           (pool_tail != pool_head && pool_bytes + task->bytes > ASTC_QUEUE_BYTES))
        astc_step();
    task->done = 0;
    pool_ring[pool_tail++ % ASTC_RING] = task;
    pool_bytes += task->bytes;
    astc_queued++;
    if (task->l) task->l->queued++;
    if (pool_idle) pthread_cond_signal(&pool_wake);
    while (!pool_threads && pool_head != pool_tail) astc_step();
    pthread_mutex_unlock(&pool_lock);
}

static uint32_t astc_oldest_stamp(void) {
    pthread_mutex_lock(&pool_lock);
    const uint32_t stamp = pool_head != pool_tail ? pool_ring[pool_head % ASTC_RING]->stamp : astc_stamp + 1;
    pthread_mutex_unlock(&pool_lock);
    return stamp;
}

static int astc_run(struct astc_job* jobs, int count) {
    if (count <= 0) return 1;
    double px = 0;
    for (int i = 0; i < count; i++) px += (double)jobs[i].w * jobs[i].h;
    struct astc_task* tasks = count == 1 || px <= ASTC_HERE_PX ? NULL : calloc((size_t)count, sizeof *tasks);
    if (!tasks) {
        const double started = now();
        int ok = 1;
        for (int i = 0; i < count; i++)
            ok &= low_astc_encode(jobs[i].src, jobs[i].stride, jobs[i].w, jobs[i].h, jobs[i].out);
        astc_encode_seconds += now() - started;
        return ok;
    }
    astc_pool_runs++;
    int failed = 0;
    for (int i = 0; i < count; i++) {
        tasks[i].count = 1;
        tasks[i].item[0].job = jobs[i];
        tasks[i].failed = &failed;
        tasks[i].stamp = astc_stamp;
        astc_push(&tasks[i]);
    }
    astc_catch_up(1);
    free(tasks);
    return !failed;
}

static int astc_encode_rows(const uint8_t* src, size_t stride, GLsizei w, GLsizei y0, GLsizei y1, uint8_t* out) {
    const int count = (y1 - y0 + ASTC_STRIP - 1) / ASTC_STRIP;
    struct astc_job* jobs = malloc(sizeof *jobs * count);
    if (!jobs) return 0;
    for (int i = 0; i < count; i++) {
        const GLsizei y = y0 + i * ASTC_STRIP;
        jobs[i] = (struct astc_job){src + (size_t)y * stride, stride, w, y + ASTC_STRIP < y1 ? ASTC_STRIP : y1 - y,
                                    out + (size_t)(y / 4) * blocks(w) * 16};
    }
    const int ok = astc_run(jobs, count);
    astc_px += (double)w * (y1 - y0);
    free(jobs);
    return ok;
}

static inline uint64_t rotl64(uint64_t v, int s) { return (v << s) | (v >> (64 - s)); }

static inline uint64_t mix64(uint64_t v) {
    v ^= v >> 33;
    v *= 0xff51afd7ed558ccdULL;
    v ^= v >> 33;
    v *= 0xc4ceb9fe1a85ec53ULL;
    return v ^ (v >> 33);
}

struct astc_hasher {
    uint64_t a, b, c, d;
    GLsizei y;
};

static const uint64_t hash_p1 = 0x9E3779B185EBCA87ULL, hash_p2 = 0xC2B2AE3D27D4EB4FULL;

static void astc_hash_begin(struct astc_hasher* hs) {
    *hs = (struct astc_hasher){hash_p1 + hash_p2, hash_p2, 0, 0 - hash_p1, 0};
}

static void astc_hash_rows(struct astc_hasher* hs, const uint8_t* src, size_t stride, GLsizei w, GLsizei h) {
    const uint64_t p1 = hash_p1, p2 = hash_p2;
    uint64_t a = hs->a, b = hs->b, c = hs->c, d = hs->d;
    const size_t row = (size_t)w * 4;
    const double started = now();
    for (GLsizei r = 0; r < h; r++) {
        const uint8_t* s = src + (size_t)r * stride;
        size_t i = 0;
        for (; i + 32 <= row; i += 32) {
            uint64_t v[4];
            memcpy(v, s + i, 32);
            a = rotl64(a + v[0] * p2, 31) * p1;
            b = rotl64(b + v[1] * p2, 31) * p1;
            c = rotl64(c + v[2] * p2, 31) * p1;
            d = rotl64(d + v[3] * p2, 31) * p1;
        }
        for (; i + 4 <= row; i += 4) {
            uint32_t v;
            memcpy(&v, s + i, 4);
            a = rotl64(a + v * p2, 31) * p1;
        }
        d ^= (uint64_t)hs->y++;
    }
    astc_hash_seconds += now() - started;
    astc_hashed += (double)row * h;
    hs->a = a, hs->b = b, hs->c = c, hs->d = d;
}

static void astc_hash_end(const struct astc_hasher* hs, GLsizei w, GLsizei h, uint64_t key[2]) {
    const uint64_t a = hs->a, b = hs->b, c = hs->c, d = hs->d;
    const uint64_t size = (uint64_t)w << 32 | (uint32_t)h;
    key[0] = mix64(rotl64(a, 1) + rotl64(b, 7) + rotl64(c, 12) + rotl64(d, 18) + size);
    key[1] = mix64((a ^ rotl64(c, 29)) + hash_p1 * (b ^ rotl64(d, 37)) + mix64(size));
}

static void astc_hash(const uint8_t* src, size_t stride, GLsizei w, GLsizei h, uint64_t key[2]) {
    struct astc_hasher hs;
    astc_hash_begin(&hs);
    astc_hash_rows(&hs, src, stride, w, h);
    astc_hash_end(&hs, w, h, key);
}

#define ASTC_NAME 128

static void astc_name(char* name, size_t room, const struct astc_level* l) {
    snprintf(name, room, "%016llx%016llx-%dx%d-%s.astc", (unsigned long long)l->key[0], (unsigned long long)l->key[1],
             l->w, l->h, astc_effort);
}

static void astc_path(char* path, size_t room, const struct astc_level* l) {
    char name[ASTC_NAME];
    astc_name(name, sizeof name, l);
    snprintf(path, room, "%s/%s", astc_dir, name);
}

static int astc_have(const struct astc_level* l) {
    char path[PATH_MAX];
    astc_path(path, sizeof path, l);
    struct stat st;
    return !stat(path, &st) && (size_t)st.st_size == astc_size(l->w, l->h);
}

static uint8_t* astc_cached(const struct astc_level* l, size_t* size) {
    char path[PATH_MAX];
    astc_path(path, sizeof path, l);
    const int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return NULL;
    struct stat st;
    uint8_t* map = NULL;
    *size = astc_size(l->w, l->h);
    if (!fstat(fd, &st) && (size_t)st.st_size == *size) {
        map = mmap(NULL, *size, PROT_READ, MAP_PRIVATE, fd, 0);
        if (map == MAP_FAILED) map = NULL;
        futimens(fd, NULL);
    }
    close(fd);
    return map;
}

static void astc_store(const struct astc_level* l, const uint8_t* data, size_t size) {
    char path[PATH_MAX], temp[PATH_MAX];
    astc_path(path, sizeof path, l);
    snprintf(temp, sizeof temp, "%s/tmp-%d-%ld", astc_dir, (int)getpid(), __atomic_fetch_add(&astc_temp_count, 1, 0));
    const int fd = open(temp, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    if (fd < 0) return;
    size_t done = 0;
    while (done < size) {
        const ssize_t n = write(fd, data + done, size - done);
        if (n <= 0) break;
        done += (size_t)n;
    }
    close(fd);
    if (done != size || rename(temp, path)) unlink(temp);
}

static const uint32_t astc_empty[4] = {0xfffffdfcu, 0xffffffffu, 0, 0};

// All zeros is ASTC's error block, which decodes magenta.
static void astc_clear(uint8_t* out, size_t size) {
    for (size_t i = 0; i + 16 <= size; i += 16) memcpy(out + i, astc_empty, 16);
}

// A level's file has zeros where no block was ever written.
static int astc_blank(const uint8_t* block) {
    uint64_t v[2];
    memcpy(v, block, 16);
    return (!v[0] && !v[1]) || !memcmp(block, astc_empty, 16);
}

static void astc_unblank(uint8_t* data, size_t size) {
    for (size_t i = 0; i + 16 <= size; i += 16) {
        uint64_t v[2];
        memcpy(v, data + i, 16);
        if (!v[0] && !v[1]) memcpy(data + i, astc_empty, 16);
    }
}

static const uint8_t* astc_empty_chunk(void) {
    static uint8_t* chunk;
    if (!chunk && (chunk = malloc(ASTC_CHUNK))) astc_clear(chunk, ASTC_CHUNK);
    return chunk;
}

static GLsizei astc_chunk_rows(GLsizei w) {
    const size_t row = (size_t)blocks(w) * 16;
    return (GLsizei)(row < ASTC_CHUNK ? ASTC_CHUNK / row : 1) * 4;
}

// Pages of the game's buffer it never wrote read as zeros without taking memory, until something writes them.
static void astc_zero(uint8_t* dst, size_t size) {
    static const uint8_t zeros[65536];
    static size_t page;
    if (!page) page = (size_t)sysconf(_SC_PAGESIZE);
    if (page > sizeof zeros) page = sizeof zeros;
    for (uint8_t *p = dst, *end = dst + size; p < end;) {
        uint8_t* next = (uint8_t*)(((uintptr_t)p + page) & ~(uintptr_t)(page - 1));
        if (next > end) next = end;
        if (memcmp(p, zeros, (size_t)(next - p)) != 0) memset(p, 0, (size_t)(next - p));
        p = next;
    }
}

// The game's fast start keeps only the names of the blocks, which are in Android's cache folder, and Android may empty
// it: the app has the game make its fast start again when one is gone.
static char (*astc_pins)[ASTC_NAME];
static size_t astc_pin_count, astc_pin_room;

static int astc_pin(const struct astc_level* l) {
    if (!astc_pins_path) return 0;
    char name[ASTC_NAME];
    astc_name(name, sizeof name, l);
    for (size_t i = 0; i < astc_pin_count; i++)
        if (!strcmp(astc_pins[i], name)) return 1;
    if (astc_pin_count == astc_pin_room) {
        const size_t room = astc_pin_room ? astc_pin_room * 2 : 32;
        char (*grown)[ASTC_NAME] = realloc(astc_pins, room * sizeof *astc_pins);
        if (!grown) return 0;
        astc_pins = grown, astc_pin_room = room;
    }
    memcpy(astc_pins[astc_pin_count++], name, sizeof name);
    char temp[PATH_MAX];
    snprintf(temp, sizeof temp, "%s.tmp", astc_pins_path);
    FILE* f = fopen(temp, "we");
    if (!f) return 0;
    for (size_t i = 0; i < astc_pin_count; i++) fprintf(f, "%s\n", astc_pins[i]);
    if (fclose(f) || rename(temp, astc_pins_path)) {
        unlink(temp);
        return 0;
    }
    return 1;
}

struct astc_mark {
    char magic[16];
    uint64_t key[2];
    uint32_t w, h;
    uint64_t check;
};

static const char astc_magic[16] = "FactorioAndA4";

static uint64_t astc_mark_check(const uint64_t key[2], uint32_t w, uint32_t h) {
    return mix64(key[0] ^ rotl64(key[1], 23) ^ ((uint64_t)w << 32 | h) ^ 0x5bd1e9955bd1e995ULL);
}

static int astc_marked(const uint8_t* src, const struct astc_level* l, uint64_t key[2]) {
    struct astc_mark m;
    if ((size_t)l->w * 4 < sizeof m) return 0;
    memcpy(&m, src, sizeof m);
    if (memcmp(m.magic, astc_magic, sizeof m.magic) != 0 || m.w != (uint32_t)l->w || m.h != (uint32_t)l->h ||
        m.check != astc_mark_check(m.key, m.w, m.h))
        return 0;
    key[0] = m.key[0], key[1] = m.key[1];
    return 1;
}

// A level that already has a cache starts its file as a copy of it.
static int astc_open(struct astc_level* l) {
    if (l->making) return 1;
    char path[PATH_MAX];
    snprintf(path, sizeof path, "%s/tmp-%d-%ld", astc_dir, (int)getpid(), __atomic_fetch_add(&astc_temp_count, 1, 0));
    const int fd = open(path, O_RDWR | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    if (fd < 0) return 0;
    const off_t size = (off_t)astc_size(l->w, l->h);
    // Room for the whole level at once: a full storage found halfway leaves blocks out of the file, and the fast start
    // then keeps empty texels for them.
    char* kept = posix_fallocate(fd, 0, size) ? NULL : strdup(path);
    if (!kept) {
        close(fd);
        unlink(path);
        return 0;
    }
    int lost = 0;
    if (l->keyed) {
        char from[PATH_MAX];
        astc_path(from, sizeof from, l);
        const int in = open(from, O_RDONLY | O_CLOEXEC);
        uint8_t* chunk = in >= 0 ? malloc(ASTC_CHUNK) : NULL;
        off_t at = 0;
        while (chunk && at < size) {
            const size_t want = size - at < ASTC_CHUNK ? (size_t)(size - at) : ASTC_CHUNK;
            if (pread(in, chunk, want, at) != (ssize_t)want || pwrite(fd, chunk, want, at) != (ssize_t)want) break;
            at += (off_t)want;
        }
        lost = at < size;
        free(chunk);
        if (in >= 0) close(in);
    }
    l->fd = fd, l->blocks_path = kept, l->making = 1, l->lost = lost, l->keyed = 0;
    astc_making++;
    return 1;
}

static void astc_close(struct astc_level* l, int keep) {
    if (l->queued) astc_catch_up(1);
    if (l->clear_due) l->clear_due = 0, astc_clears_due--;
    if (l->making) {
        close(l->fd);
        if (!keep) unlink(l->blocks_path);
        free(l->blocks_path);
        l->blocks_path = NULL;
        l->making = 0;
        astc_making--;
    }
    astc_parts -= (long)l->part_count;
    free(l->parts);
    l->parts = NULL;
    l->part_room = l->part_count = 0;
}

static void astc_write(struct astc_level* l, const uint8_t* data, size_t size, off_t at) {
    while (size && l->making && !l->lost) {
        const ssize_t n = pwrite(l->fd, data, size, at);
        if (n <= 0) l->lost = 1;
        else data += n, size -= (size_t)n, at += n;
    }
}

static void astc_forget(GLuint id) {
    struct astc_texture* t = id_map_remove(&astc_map, id);
    if (!t) return;
    for (int i = 0; i < MAX_LEVELS; i++) astc_close(&t->level[i], 0);
    free(t);
}

static size_t astc_slot(uint32_t block, size_t room) { return (size_t)(block * 2654435761u) & (room - 1); }

static struct astc_part* astc_part_of(struct astc_level* l, uint32_t index, int make) {
    const uint32_t block = index + 1;
    if (make && (l->part_count + 1) * 2 > l->part_room) {
        const size_t room = l->part_room ? l->part_room * 2 : 64;
        struct astc_part* grown = calloc(room, sizeof *grown);
        if (!grown) return NULL;
        for (size_t i = 0; i < l->part_room; i++) {
            if (!l->parts[i].block) continue;
            size_t j = astc_slot(l->parts[i].block, room);
            while (grown[j].block) j = (j + 1) & (room - 1);
            grown[j] = l->parts[i];
        }
        free(l->parts);
        l->parts = grown, l->part_room = room;
    }
    if (!l->part_room) return NULL;
    for (size_t i = astc_slot(block, l->part_room);; i = (i + 1) & (l->part_room - 1)) {
        struct astc_part* p = &l->parts[i];
        if (p->block == block) return p;
        if (p->block) continue;
        if (!make) return NULL;
        memset(p, 0, sizeof *p);
        p->block = block;
        l->part_count++;
        if (++astc_parts > astc_parts_most) astc_parts_most = astc_parts;
        // A block of the file that a sprite before already made: its texels from it.
        uint8_t made[16];
        if (pread(l->fd, made, 16, (off_t)index * 16) == 16 && !astc_blank(made) &&
            low_astc_decode(made, 4, 4, p->texels)) {
            p->mask = 0xffff;
            astc_parts_again++;
        }
        return p;
    }
}

static void astc_part_drop(struct astc_level* l, struct astc_part* p) {
    const size_t m = l->part_room - 1;
    size_t i = (size_t)(p - l->parts);
    for (size_t j = (i + 1) & m; l->parts[j].block; j = (j + 1) & m) {
        const size_t k = astc_slot(l->parts[j].block, l->part_room);
        if (i <= j ? (k <= i || k > j) : (k <= i && k > j)) {
            l->parts[i] = l->parts[j];
            i = j;
        }
    }
    l->parts[i].block = 0;
    l->part_count--;
    astc_parts--;
}

struct astc_bound {
    GLuint id, was;
    GLint unpack;
};

static void astc_enter(GLuint id, struct astc_bound* b) {
    b->id = id;
    b->was = bound_2d();
    if (b->was != id) real_glBindTexture(GL_TEXTURE_2D, id);
    real_glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &b->unpack);
    if (b->unpack) real_glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
}

static void astc_leave(const struct astc_bound* b) {
    if (b->unpack) real_glBindBuffer(GL_PIXEL_UNPACK_BUFFER, (GLuint)b->unpack);
    if (b->was != b->id) real_glBindTexture(GL_TEXTURE_2D, b->was);
}

// LTW answers glGetIntegerv for the pixel store with a value from an earlier upload: a row length of 208 for a sprite
// 272 wide.
struct pixel_store {
    GLint row_length, skip_rows, skip_pixels, alignment;
};

static __thread struct pixel_store unpack_store = {0, 0, 0, 4}, pack_store = {0, 0, 0, 4};

static void astc_unpack_plain(int plain) {
    const GLint values[4] = {unpack_store.row_length, unpack_store.skip_rows, unpack_store.skip_pixels,
                             unpack_store.alignment};
    const GLenum names[4] = {GL_UNPACK_ROW_LENGTH, GL_UNPACK_SKIP_ROWS, GL_UNPACK_SKIP_PIXELS, GL_UNPACK_ALIGNMENT};
    const GLint usual[4] = {0, 0, 0, 4};
    for (int i = 0; i < 4; i++)
        if (values[i] != usual[i]) real_glPixelStorei(names[i], plain ? usual[i] : values[i]);
}

static void astc_upload_at(GLint level, GLsizei x, GLsizei y, GLsizei w, GLsizei h, const uint8_t* data) {
    real_glCompressedTexSubImage2D(GL_TEXTURE_2D, level, x, y, w, h, GL_COMPRESSED_RGBA_ASTC_4x4_KHR,
                                   (GLsizei)astc_size(w, h), data);
}

static void astc_upload(GLint level, GLsizei y, GLsizei w, GLsizei h, const uint8_t* data) {
    astc_upload_at(level, 0, y, w, h, data);
}

static void astc_put(struct astc_level* l, GLint level, GLsizei x, GLsizei y, GLsizei w, GLsizei h,
                     const uint8_t* data) {
    astc_upload_at(level, x, y, w, h, data);
    const size_t row = (size_t)blocks(w) * 16, across = (size_t)blocks(l->w) * 16;
    if (w == l->w) {
        astc_write(l, data, row * blocks(h), (off_t)((size_t)(y / 4) * across));
        return;
    }
    for (GLsizei r = 0; r < blocks(h); r++)
        astc_write(l, data + r * row, row, (off_t)((size_t)(y / 4 + r) * across + (size_t)(x / 4) * 16));
}

static void astc_fill_empty(struct astc_level* l, GLint level) {
    if (!l->clear_due) return;
    l->clear_due = 0;
    astc_clears_due--;
    const uint8_t* chunk = astc_empty_chunk();
    const GLsizei rows = astc_chunk_rows(l->w);
    for (GLsizei y = 0; chunk && y < l->h; y += rows)
        astc_upload(level, y, l->w, y + rows < l->h ? rows : l->h - y, chunk);
}

// Made without its blocks, a level is filled with empty ones when it's first drawn or partly uploaded: one the game
// uploads whole from its fast start isn't filled twice. Some drivers want the blocks.
static int astc_empty_levels = -1;

static int astc_define(struct astc_level* l, GLint level, GLsizei w, GLsizei h) {
    const size_t size = astc_size(w, h);
    if (l->clear_due) l->clear_due = 0, astc_clears_due--;
    l->w = w, l->h = h;
    if (astc_empty_levels) {
        if (astc_empty_levels < 0)
            for (int e = 0; e < 16 && real_glGetError() != GL_NO_ERROR; e++) {}
        real_glCompressedTexImage2D(GL_TEXTURE_2D, level, GL_COMPRESSED_RGBA_ASTC_4x4_KHR, w, h, 0, (GLsizei)size, NULL);
        if (astc_empty_levels < 0) astc_empty_levels = real_glGetError() == GL_NO_ERROR;
        if (astc_empty_levels) {
            l->clear_due = 1;
            astc_clears_due++;
            return 1;
        }
    }
    uint8_t* empty = malloc(size);
    if (!empty) return 0;
    astc_clear(empty, size);
    real_glCompressedTexImage2D(GL_TEXTURE_2D, level, GL_COMPRESSED_RGBA_ASTC_4x4_KHR, w, h, 0, (GLsizei)size, empty);
    free(empty);
    return 1;
}

// Rows [y0, y1) of a level as RGBA into [dst], y0 a multiple of 4: from the file being made, else the level's cache;
// transparent where there's neither.
static void astc_decode_rows(const struct astc_level* l, GLsizei y0, GLsizei y1, uint8_t* dst, size_t stride) {
    int fd = l->making ? l->fd : -1, opened = -1;
    if (fd < 0 && l->keyed) {
        char path[PATH_MAX];
        astc_path(path, sizeof path, l);
        fd = opened = open(path, O_RDONLY | O_CLOEXEC);
    }
    const size_t row = (size_t)blocks(l->w) * 16, width = (size_t)blocks(l->w) * 4;
    uint8_t* blocks_row = fd >= 0 ? malloc(row) : NULL;
    uint8_t* texels = blocks_row ? malloc(width * 16) : NULL;
    for (GLsizei y = y0; y < y1; y += 4) {
        int ok = texels && pread(fd, blocks_row, row, (off_t)((size_t)(y / 4) * row)) == (ssize_t)row;
        if (ok) astc_unblank(blocks_row, row);
        ok = ok && low_astc_decode(blocks_row, (int)width, 4, texels);
        for (GLsizei j = 0; j < 4 && y + j < y1; j++) {
            uint8_t* d = dst + (size_t)(y + j - y0) * stride;
            if (ok) memcpy(d, texels + (size_t)j * width * 4, (size_t)l->w * 4);
            else astc_zero(d, (size_t)l->w * 4);
        }
    }
    free(texels);
    free(blocks_row);
    if (opened >= 0) close(opened);
}

static void astc_make_plain(GLuint id, struct astc_texture* t) {
    if (t->sprite) {
        t->state = ASTC_PLAIN;
        return;
    }
    struct astc_bound b;
    astc_enter(id, &b);
    for (int i = 0; i < MAX_LEVELS; i++) {
        const struct astc_level* l = &t->level[i];
        if (!l->w) continue;
        real_glTexImage2D(GL_TEXTURE_2D, i, t->internal, l->w, l->h, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    }
    astc_leave(&b);
    t->state = ASTC_PLAIN;
}

static void astc_revert(GLuint id, struct astc_texture* t, const char* why) {
    static int told;
    if (!told++) say_layer("ASTC: texture %u back to RGBA (%s)", id, why);
    astc_catch_up(1);
    struct astc_bound b;
    astc_enter(id, &b);
    astc_unpack_plain(1);
    for (int i = 0; i < MAX_LEVELS; i++) {
        struct astc_level* l = &t->level[i];
        if (!l->w) continue;
        real_glTexImage2D(GL_TEXTURE_2D, i, t->internal, l->w, l->h, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
        const GLsizei rows = astc_chunk_rows(l->w);
        uint8_t* band = l->making || l->keyed ? malloc((size_t)l->w * 4 * rows) : NULL;
        for (GLsizei y = 0; band && y < l->h; y += rows) {
            const GLsizei h = y + rows < l->h ? rows : l->h - y;
            astc_decode_rows(l, y, y + h, band, (size_t)l->w * 4);
            real_glTexSubImage2D(GL_TEXTURE_2D, i, 0, y, l->w, h, GL_RGBA, GL_UNSIGNED_BYTE, band);
        }
        free(band);
        astc_close(l, 0);
    }
    astc_unpack_plain(0);
    astc_leave(&b);
    t->state = ASTC_PLAIN;
}

static void astc_keep(GLuint id, struct astc_texture* t) {
    struct astc_bound b;
    astc_enter(id, &b);
    int ok = 1;
    for (int i = 0; i < MAX_LEVELS && ok; i++) {
        if (!t->level[i].w) continue;
        for (int e = 0; e < 16 && real_glGetError() != GL_NO_ERROR; e++) {}
        ok = astc_define(&t->level[i], i, t->level[i].w, t->level[i].h) && real_glGetError() == GL_NO_ERROR;
    }
    astc_leave(&b);
    if (!ok) {
        astc_failed = 1;
        say_layer("ASTC: the driver doesn't take ASTC 4x4: textures left RGBA");
        astc_make_plain(id, t);
        return;
    }
    astc_works = 1;
    t->state = ASTC_KEPT;
    say_layer("ASTC: atlas %u (%dx%d) kept as ASTC 4x4", id, t->width, t->height);
}

// Made once with its blocks: an empty level first would upload each twice. glGetError for each of thousands would wait
// on the driver every time.
static int astc_sprite(GLuint id, struct astc_texture* t, const uint8_t* src, size_t stride) {
    struct astc_level* l = &t->level[0];
    astc_hash(src, stride, l->w, l->h, l->key);
    const size_t size = astc_size(l->w, l->h);
    size_t mapped = 0;
    uint8_t* cached = astc_cached(l, &mapped);
    uint8_t* made = cached ? NULL : malloc(size);
    if (!cached && (!made || !astc_encode_rows(src, stride, l->w, 0, l->h, made))) {
        free(made);
        t->state = ASTC_PLAIN;
        return 0;
    }
    struct astc_bound b;
    astc_enter(id, &b);
    if (!astc_works)
        for (int e = 0; e < 16 && real_glGetError() != GL_NO_ERROR; e++) {}
    real_glCompressedTexImage2D(GL_TEXTURE_2D, 0, GL_COMPRESSED_RGBA_ASTC_4x4_KHR, l->w, l->h, 0, (GLsizei)size,
                                cached ? cached : made);
    const int ok = astc_works || real_glGetError() == GL_NO_ERROR;
    astc_leave(&b);
    if (cached) munmap(cached, mapped);
    if (ok && made) astc_store(l, made, size);
    free(made);
    if (!ok) {
        astc_failed = 1;
        say_layer("ASTC: the driver doesn't take ASTC 4x4: textures left RGBA");
        t->state = ASTC_PLAIN;
        return 0;
    }
    astc_works = 1;
    l->keyed = 1;
    t->state = ASTC_KEPT;
    if (cached) astc_hits++;
    else astc_made++;
    astc_sprites++;
    astc_report_due = 1;
    astc_last_work = now();
    return 1;
}

static uint16_t astc_full(const struct astc_level* l, GLsizei bx, GLsizei by) {
    const int vw = l->w - bx * 4 < 4 ? l->w - bx * 4 : 4, vh = l->h - by * 4 < 4 ? l->h - by * 4 : 4;
    uint16_t mask = 0;
    for (int j = 0; j < vh; j++)
        for (int i = 0; i < vw; i++) mask |= (uint16_t)(1u << (j * 4 + i));
    return mask;
}

static void astc_part_take(struct astc_part* p, GLsizei bx, GLsizei by, GLint x, GLint y, GLsizei w, GLsizei h,
                           const uint8_t* src, size_t stride) {
    p->stamp = astc_stamp;
    for (int j = 0; j < 4; j++) {
        const GLint ty = by * 4 + j;
        if (ty < y || ty >= y + h) continue;
        for (int i = 0; i < 4; i++) {
            const GLint tx = bx * 4 + i;
            if (tx < x || tx >= x + w) continue;
            memcpy(p->texels + (j * 4 + i) * 4, src + (size_t)(ty - y) * stride + (size_t)(tx - x) * 4, 4);
            p->mask |= (uint16_t)(1u << (j * 4 + i));
        }
    }
}

// Sprites at Medium don't start on a block, so the blocks along an edge wait for the sprite next to them: 860,000 at
// once on a Mali-G610, the most of them beside space nothing fills. Those waiting longest give their texels up, and
// one whose neighbour still comes is made again from its blocks, once those are in the file.
#define ASTC_PARTS_MOST 16384

static void astc_parts_trim(void) {
    if (astc_parts <= ASTC_PARTS_MOST) return;
    const uint32_t written = astc_oldest_stamp();
    long by_age[33] = {0};
    for (int pass = 0; pass < 2; pass++) {
        uint32_t oldest = 0;
        if (pass) {
            long kept = 0;
            int bits = 0;
            while (bits < 32 && kept + by_age[bits] <= ASTC_PARTS_MOST / 2) kept += by_age[bits++];
            oldest = bits ? (1u << (bits - 1)) : 0;
        }
        for (size_t idx = 0; idx < astc_map.cap; idx++) {
            if (astc_map.slots[idx].state != ID_OCCUPIED) continue;
            struct astc_texture* t = astc_map.slots[idx].val;
            for (int i = 0; t && i < MAX_LEVELS; i++) {
                struct astc_level* l = &t->level[i];
                for (size_t s = 0; s < l->part_room;) {
                    struct astc_part* p = &l->parts[s];
                    const uint32_t age = astc_stamp - p->stamp;
                    if (p->block && !pass) by_age[age ? 32 - __builtin_clz(age) : 0]++;
                    if (p->block && pass && age >= oldest && (int32_t)(written - p->stamp) > 0) {
                        astc_part_drop(l, p);
                        continue;
                    }
                    s++;
                }
            }
        }
    }
}

static void astc_apply(struct astc_task* task) {
    astc_queued--;
    astc_encode_seconds += task->seconds;
    if (!task->l) {
        if (!task->ok) (*task->failed)++;
        return;
    }
    struct astc_level* l = task->l;
    l->queued--;
    if (!task->ok) astc_encode_task(task);
    if (task->ok) {
        struct astc_bound b;
        astc_enter(task->id, &b);
        for (int i = 0; i < task->count; i++) {
            const struct astc_item* it = &task->item[i];
            astc_put(l, task->level, it->x, it->y, it->w, it->h, it->job.out);
        }
        astc_leave(&b);
    } else {
        static int told;
        if (!told++) say_layer("ASTC: the encoder failed: blocks of texture %u left empty", task->id);
        l->lost = 1;
    }
    const GLsizei across = blocks(l->w);
    for (int i = 0; i < task->count; i++) {
        const struct astc_item* it = &task->item[i];
        for (GLsizei k = it->b0; it->edge && k <= it->b1; k++) {
            const GLsizei bx = it->down ? it->line : k, by = it->down ? k : it->line;
            struct astc_part* p = astc_part_of(l, (uint32_t)(by * across + bx), 0);
            const uint16_t full = astc_full(l, bx, by);
            if (p && p->stamp == task->stamp && (p->mask & full) == full) astc_part_drop(l, p);
        }
    }
    free(task->memory);
    free(task);
}

// Blocks an upload covers whole: what texels they waited with are older than its own.
static void astc_parts_under(struct astc_level* l, GLsizei bx0, GLsizei bx1, GLsizei by0, GLsizei by1) {
    const GLsizei across = blocks(l->w);
    if ((size_t)(bx1 - bx0 + 1) * (size_t)(by1 - by0 + 1) <= l->part_room) {
        for (GLsizei by = by0; l->part_count && by <= by1; by++)
            for (GLsizei bx = bx0; l->part_count && bx <= bx1; bx++) {
                struct astc_part* p = astc_part_of(l, (uint32_t)(by * across + bx), 0);
                if (p) astc_part_drop(l, p);
            }
        return;
    }
    for (size_t s = 0; l->part_count && s < l->part_room;) {
        struct astc_part* p = &l->parts[s];
        const GLsizei bx = p->block ? (GLsizei)((p->block - 1) % (uint32_t)across) : -1;
        const GLsizei by = p->block ? (GLsizei)((p->block - 1) / (uint32_t)across) : -1;
        if (p->block && bx >= bx0 && bx <= bx1 && by >= by0 && by <= by1) {
            astc_part_drop(l, p);
            continue;
        }
        s++;
    }
}

// A block an upload before this one covered whole, still to be written, would be made again from the file without it.
static int astc_overlaps_waiting(const struct astc_level* l, GLint x, GLint y, GLsizei w, GLsizei h) {
    if (!l->queued) return 0;
    int found = 0;
    pthread_mutex_lock(&pool_lock);
    for (unsigned long i = pool_head; !found && i != pool_tail; i++) {
        const struct astc_task* task = pool_ring[i % ASTC_RING];
        for (int k = 0; task->l == l && !found && k < task->count; k++) {
            const struct astc_item* it = &task->item[k];
            found = !it->edge && x < it->x + it->w && it->x < x + w && y < it->y + it->h && it->y < y + h;
        }
    }
    pthread_mutex_unlock(&pool_lock);
    return found;
}

// Blocks [b0, b1] along a row of blocks, or down a column, that the upload covers in part, with what they had: 4 rows
// of texels at [image], their blocks after.
static int astc_edge(struct astc_level* l, struct astc_item* it, uint8_t* image, GLint x, GLint y, GLsizei w,
                     GLsizei h, const uint8_t* src, size_t stride) {
    const int n = it->b1 - it->b0 + 1;
    const GLsizei across = blocks(l->w);
    for (int k = 0; k < n; k++) {
        const GLsizei bx = it->down ? it->line : it->b0 + k, by = it->down ? it->b0 + k : it->line;
        struct astc_part* p = astc_part_of(l, (uint32_t)(by * across + bx), 1);
        if (!p) return 0;
        astc_part_take(p, bx, by, x, y, w, h, src, stride);
        for (int j = 0; j < 4; j++) memcpy(image + ((size_t)j * n + k) * 16, p->texels + j * 16, 16);
    }
    it->job = (struct astc_job){image, (size_t)n * 16, n * 4, 4, image + (size_t)n * 64};
    const GLsizei x0 = (it->down ? it->line : it->b0) * 4, y0 = (it->down ? it->b0 : it->line) * 4;
    const GLsizei x1 = (it->down ? it->line : it->b1) * 4 + 4, y1 = (it->down ? it->b1 : it->line) * 4 + 4;
    it->x = x0, it->y = y0, it->w = (x1 < l->w ? x1 : l->w) - x0, it->h = (y1 < l->h ? y1 : l->h) - y0;
    return 1;
}

// The blocks wholly inside the upload are made from a copy of its texels; a row of blocks above and below it and a
// column either side that it covers in part wait in astc_part for the rest of their texels.
static int astc_direct(GLuint id, struct astc_level* l, GLint level, GLint x, GLint y, GLsizei w, GLsizei h,
                       const uint8_t* src, size_t stride) {
    const int fresh = !l->making && !l->keyed;
    const double began = now();
    if (!astc_open(l)) return 0;
    if (fresh) astc_made++;
    astc_fill_empty(l, level);
    if (astc_overlaps_waiting(l, x, y, w, h)) astc_catch_up(1);
    astc_stamp++;
    const GLsizei bx0 = x / 4, bx1 = (x + w - 1) / 4, by0 = y / 4, by1 = (y + h - 1) / 4;
    const GLsizei ix0 = (x + 3) / 4, ix1 = x + w == l->w ? bx1 : (x + w) / 4 - 1;
    const GLsizei iy0 = (y + 3) / 4, iy1 = y + h == l->h ? by1 : (y + h) / 4 - 1;
    const int across = ix0 <= ix1, down = iy0 <= iy1, inside = across && down;
    struct astc_item edges[4];
    int edge_count = 0;
    size_t edge_bytes = 0;
    for (GLsizei by = by0; by <= by1 && edge_count < 4; by++)
        if (!down || by < iy0 || by > iy1) edges[edge_count++] = (struct astc_item){.edge = 1, .line = by, .b0 = bx0, .b1 = bx1};
    for (GLsizei bx = bx0; down && bx <= bx1 && edge_count < 4; bx++)
        if (!across || bx < ix0 || bx > ix1) edges[edge_count++] = (struct astc_item){.edge = 1, .down = 1, .line = bx, .b0 = iy0, .b1 = iy1};
    for (int i = 0; i < edge_count; i++) edge_bytes += (size_t)(edges[i].b1 - edges[i].b0 + 1) * 80;
    const GLsizei x0 = ix0 * 4, x1 = ix1 * 4 + 4 < l->w ? ix1 * 4 + 4 : l->w;
    const GLsizei y0 = iy0 * 4, y1 = iy1 * 4 + 4 < l->h ? iy1 * 4 + 4 : l->h;
    const GLsizei iw = inside ? x1 - x0 : 0;
    GLsizei rows = inside ? (GLsizei)(((size_t)256 << 10) / ((size_t)iw * 4)) / 4 * 4 : 0;
    if (inside && rows < 4) rows = 4;
    if (inside && l->part_count) astc_parts_under(l, ix0, ix1, iy0, iy1);
    for (GLsizei top = y0;; top += rows) {
        const int first = top == y0;
        const GLsizei sh = inside ? (top + rows < y1 ? rows : y1 - top) : 0;
        const size_t texels = (size_t)iw * sh * 4, made = inside ? astc_size(iw, sh) : 0;
        const size_t bytes = texels + made + (first ? edge_bytes : 0);
        struct astc_task* task = calloc(1, sizeof *task);
        uint8_t* memory = task ? malloc(bytes ? bytes : 1) : NULL;
        if (!memory) {
            free(task);
            return 0;
        }
        *task = (struct astc_task){.l = l, .id = id, .level = level, .stamp = astc_stamp, .bytes = bytes,
                                   .memory = memory};
        if (inside) {
            for (GLsizei r = 0; r < sh; r++)
                memcpy(memory + (size_t)r * iw * 4, src + (size_t)(top + r - y) * stride + (size_t)(x0 - x) * 4,
                       (size_t)iw * 4);
            task->item[task->count++] = (struct astc_item){{memory, (size_t)iw * 4, iw, sh, memory + texels},
                                                           x0, top, iw, sh, 0, 0, 0, 0, 0};
        }
        uint8_t* image = memory + texels + made;
        for (int i = 0; first && i < edge_count; i++) {
            struct astc_item* it = &task->item[task->count];
            *it = edges[i];
            if (!astc_edge(l, it, image, x, y, w, h, src, stride)) {
                free(memory);
                free(task);
                return 0;
            }
            image += (size_t)(it->b1 - it->b0 + 1) * 80;
            task->count++;
        }
        astc_push(task);
        if (!inside || top + rows >= y1) break;
    }
    astc_px += (double)w * h;
    astc_catch_up(0);
    astc_parts_trim();
    l->last_upload = astc_last_work = now();
    astc_direct_seconds += l->last_upload - began;
    astc_directs++;
    astc_report_due = 1;
    return 1;
}

static int astc_hash_file(int fd, size_t size, uint64_t key[2]) {
    uint8_t* chunk = malloc(ASTC_CHUNK);
    uint64_t k[2] = {0x243f6a8885a308d3ULL, 0x13198a2e03707344ULL};
    int ok = chunk != NULL;
    for (size_t at = 0; ok && at < size; at += ASTC_CHUNK) {
        const size_t n = size - at < ASTC_CHUNK ? size - at : ASTC_CHUNK;
        ok = pread(fd, chunk, n, (off_t)at) == (ssize_t)n;
        uint64_t c[2];
        if (ok) astc_hash(chunk, n, (GLsizei)(n / 4), 1, c);
        if (ok) k[0] = mix64(k[0] ^ c[0]) + c[1], k[1] = mix64(k[1] + c[1]) ^ c[0];
    }
    free(chunk);
    key[0] = k[0], key[1] = k[1];
    return ok;
}

// Named by a hash of its blocks, which the game's fast start keeps.
static int astc_settle(struct astc_level* l) {
    if (l->queued) astc_catch_up(1);
    if (!l->making || l->lost) return 0;
    uint64_t key[2];
    if (!astc_hash_file(l->fd, astc_size(l->w, l->h), key)) return 0;
    l->key[0] = key[0], l->key[1] = key[1];
    char path[PATH_MAX];
    astc_path(path, sizeof path, l);
    if (rename(l->blocks_path, path)) return 0;
    astc_close(l, 1);
    l->keyed = 1;
    return 1;
}

static int astc_load(const struct astc_level* l, GLint level) {
    char path[PATH_MAX];
    astc_path(path, sizeof path, l);
    const int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return 0;
    struct stat st;
    uint8_t* chunk = NULL;
    int ok = !fstat(fd, &st) && (size_t)st.st_size == astc_size(l->w, l->h) && (chunk = malloc(ASTC_CHUNK));
    if (ok) futimens(fd, NULL);
    const GLsizei rows = astc_chunk_rows(l->w);
    const size_t row = (size_t)blocks(l->w) * 16;
    for (GLsizei y = 0; ok && y < l->h; y += rows) {
        const GLsizei h = y + rows < l->h ? rows : l->h - y;
        const size_t n = (size_t)blocks(h) * row;
        ok = pread(fd, chunk, n, (off_t)((size_t)(y / 4) * row)) == (ssize_t)n;
        if (ok) astc_unblank(chunk, n);
        if (ok) astc_upload(level, y, l->w, h, chunk);
    }
    free(chunk);
    close(fd);
    return ok;
}

static void astc_from_name(struct astc_level* l, GLint level, const uint64_t key[2]) {
    l->key[0] = key[0], l->key[1] = key[1];
    l->keyed = 1;
    if (astc_load(l, level)) {
        astc_hits++;
        astc_by_name++;
    } else {
        l->clear_due = 1;
        astc_clears_due++;
        astc_fill_empty(l, level);
        say_layer("ASTC: the blocks of an atlas (%dx%d) the fast start names are gone: the app has the next start make "
                  "the fast start again", l->w, l->h);
    }
    astc_pin(l);
    astc_report_due = 1;
    astc_last_work = now();
}

static void astc_whole(struct astc_level* l, GLint level, const uint8_t* src, size_t stride) {
    uint64_t key[2];
    astc_hash(src, stride, l->w, l->h, key);
    l->key[0] = key[0], l->key[1] = key[1];
    l->keyed = 1;
    if (astc_load(l, level)) {
        astc_hits++;
    } else {
        l->keyed = 0;
        const int filed = astc_open(l);
        const GLsizei rows = astc_chunk_rows(l->w);
        uint8_t* out = malloc(astc_size(l->w, rows < l->h ? rows : l->h));
        int ok = out != NULL;
        for (GLsizei y = 0; ok && y < l->h; y += rows) {
            const GLsizei h = y + rows < l->h ? rows : l->h - y;
            ok = astc_encode_rows(src + (size_t)y * stride, stride, l->w, 0, h, out);
            if (ok) astc_put(l, level, 0, y, l->w, h, out);
        }
        free(out);
        char path[PATH_MAX];
        astc_path(path, sizeof path, l);
        const int kept = filed && ok && !l->lost && !rename(l->blocks_path, path);
        astc_close(l, kept);
        l->keyed = kept;
        astc_made++;
    }
    astc_report_due = 1;
    astc_last_work = now();
}

static int astc_texels_in(GLuint id, struct astc_texture* t, GLint level, GLint x, GLint y, GLsizei w, GLsizei h,
                          const uint8_t* src, size_t stride) {
    if (level < 0 || level >= MAX_LEVELS) return 1;
    struct astc_level* l = &t->level[level];
    if (t->sprite) {
        astc_revert(id, t, "a sprite's texture changed after its upload");
        return 0;
    }
    struct astc_bound b;
    astc_enter(id, &b);
    if (!l->w) astc_define(l, level, level_size(t->width, level), level_size(t->height, level));
    int taken = 1;
    uint64_t key[2];
    const int whole = !x && !y && w == l->w && h == l->h;
    if (x < 0 || y < 0 || w <= 0 || h <= 0 || x + w > l->w || y + h > l->h) {
        taken = 1;
    } else if (whole && astc_marked(src, l, key)) {
        astc_close(l, 0);
        astc_from_name(l, level, key);
    } else if (whole) {
        astc_close(l, 0);
        astc_whole(l, level, src, stride);
    } else {
        taken = astc_direct(id, l, level, x, y, w, h, src, stride);
    }
    astc_leave(&b);
    if (!taken) astc_revert(id, t, "no room on storage for its blocks");
    return taken;
}

static void astc_store_set(GLenum name, GLint value) {
    switch (name) {
    case GL_UNPACK_ROW_LENGTH: unpack_store.row_length = value; break;
    case GL_UNPACK_SKIP_ROWS: unpack_store.skip_rows = value; break;
    case GL_UNPACK_SKIP_PIXELS: unpack_store.skip_pixels = value; break;
    case GL_UNPACK_ALIGNMENT: unpack_store.alignment = value; break;
    case GL_PACK_ROW_LENGTH: pack_store.row_length = value; break;
    case GL_PACK_SKIP_ROWS: pack_store.skip_rows = value; break;
    case GL_PACK_SKIP_PIXELS: pack_store.skip_pixels = value; break;
    case GL_PACK_ALIGNMENT: pack_store.alignment = value; break;
    default: break;
    }
}

static void astc_glPixelStorei(GLenum name, GLint value) {
    astc_store_set(name, value);
    real_glPixelStorei(name, value);
}

static void astc_glPixelStoref(GLenum name, GLfloat value) {
    astc_store_set(name, (GLint)value);
    real_glPixelStoref(name, value);
}

struct astc_source {
    const uint8_t* src;
    size_t stride;
    GLint buffer;
};

static int astc_source_open(const void* data, GLsizei w, GLsizei h, struct astc_source* s) {
    const GLint row_length = unpack_store.row_length, skip_rows = unpack_store.skip_rows;
    const GLint skip_pixels = unpack_store.skip_pixels, alignment = unpack_store.alignment;
    real_glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &s->buffer);
    size_t stride = (size_t)(row_length > 0 ? row_length : w) * 4;
    if (alignment > 4) stride = (stride + alignment - 1) / alignment * alignment;
    s->stride = stride;
    const size_t start = (size_t)skip_rows * stride + (size_t)skip_pixels * 4;
    if (!s->buffer) {
        if (!data) return 0;
        s->src = (const uint8_t*)data + start;
        return 1;
    }
    const size_t length = (size_t)(h - 1) * stride + (size_t)w * 4;
    s->src = real_glMapBufferRange(GL_PIXEL_UNPACK_BUFFER, (GLintptr)data + (GLintptr)start, (GLsizeiptr)length,
                                   GL_MAP_READ_BIT);
    return s->src != NULL;
}

static void astc_source_close(const struct astc_source* s) {
    if (s->buffer) real_glUnmapBuffer(GL_PIXEL_UNPACK_BUFFER);
}

static int astc_candidate(GLint internal, GLenum format, GLenum type, GLsizei w, GLsizei h, const void* data) {
    return !astc_failed && !data && (internal == GL_RGBA8 || internal == GL_RGBA) && format == GL_RGBA &&
           type == GL_UNSIGNED_BYTE && h >= 4 && (w >= ASTC_FROM || (w >= 4 && (long)w * h >= ASTC_SPRITE));
}

static void* astc_tidy(void* unused);

static void astc_tidy_once(void) {
    pthread_t tidy;
    if (!pthread_create(&tidy, NULL, astc_tidy, NULL)) pthread_detach(tidy);
}

static void astc_glTexImage2D(GLenum target, GLint level, GLint internal, GLsizei w, GLsizei h, GLint border,
                              GLenum format, GLenum type, const void* data) {
    static pthread_once_t tidied = PTHREAD_ONCE_INIT;
    pthread_once(&tidied, astc_tidy_once);
    if (target != GL_TEXTURE_2D || level < 0 || level >= MAX_LEVELS) {
        real_glTexImage2D(target, level, internal, w, h, border, format, type, data);
        return;
    }
    load_own();
    const GLuint id = bound_2d();
    pthread_mutex_lock(&astc_lock);
    struct astc_texture* t = astc_of(id, 0);
    if (level == 0) {
        if (t) astc_forget(id);
        if (id && astc_candidate(internal, format, type, w, h, data) && (t = astc_of(id, 1))) {
            t->state = ASTC_PENDING, t->internal = internal, t->width = w, t->height = h;
            t->sprite = w < ASTC_FROM;
            t->level[0].w = w, t->level[0].h = h;
            if (!t->sprite) {
                pthread_mutex_unlock(&astc_lock);
                return;
            }
        }
    } else if (t && t->state == ASTC_PENDING && !t->sprite && !data && internal == t->internal &&
               w == level_size(t->width, level) && h == level_size(t->height, level)) {
        t->level[level].w = w, t->level[level].h = h;
        pthread_mutex_unlock(&astc_lock);
        return;
    } else if (t && t->state == ASTC_PENDING) {
        astc_make_plain(id, t);
    } else if (t && t->state == ASTC_KEPT && t->sprite) {
        astc_revert(id, t, "a sprite's texture made again");
    } else if (t && t->state == ASTC_KEPT && internal == t->internal && w == level_size(t->width, level) &&
               h == level_size(t->height, level) && format == GL_RGBA && type == GL_UNSIGNED_BYTE) {
        struct astc_level* l = &t->level[level];
        astc_close(l, 0);
        l->keyed = 0;
        struct astc_bound b;
        astc_enter(id, &b);
        astc_define(l, level, w, h);
        astc_leave(&b);
        int taken = 1;
        if (data) {
            struct astc_source s;
            if (astc_source_open(data, w, h, &s)) {
                taken = astc_texels_in(id, t, level, 0, 0, w, h, s.src, s.stride);
                astc_source_close(&s);
            }
        }
        if (taken) {
            pthread_mutex_unlock(&astc_lock);
            return;
        }
    } else if (t && t->state == ASTC_KEPT) {
        astc_revert(id, t, "a level of another kind");
    }
    pthread_mutex_unlock(&astc_lock);
    real_glTexImage2D(target, level, internal, w, h, border, format, type, data);
}

static void astc_sub_image(GLuint id, GLint level, GLint x, GLint y, GLsizei w, GLsizei h, GLenum format, GLenum type,
                           const void* data, int* done) {
    *done = 0;
    struct astc_texture* t = astc_of(id, 0);
    if (!t || t->state == ASTC_PLAIN || t->state == ASTC_NONE) return;
    GLint buffer = 0;
    real_glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &buffer);
    const int texels = format == GL_RGBA && type == GL_UNSIGNED_BYTE;
    if (t->state == ASTC_PENDING && t->sprite) {
        struct astc_source s;
        if (texels && !buffer && !level && !x && !y && w == t->width && h == t->height &&
            astc_source_open(data, w, h, &s)) {
            *done = astc_sprite(id, t, s.src, s.stride);
            astc_source_close(&s);
        } else {
            t->state = ASTC_PLAIN;
        }
        return;
    }
    if (t->state == ASTC_PENDING) {
        if (texels && !buffer) astc_keep(id, t);
        else astc_make_plain(id, t);
        if (t->state != ASTC_KEPT) return;
    }
    if (!texels) {
        astc_revert(id, t, "an upload of another kind");
        return;
    }
    struct astc_source s;
    if (!astc_source_open(data, w, h, &s)) return;
    *done = astc_texels_in(id, t, level, x, y, w, h, s.src, s.stride);
    astc_source_close(&s);
}

static void astc_glTexSubImage2D(GLenum target, GLint level, GLint x, GLint y, GLsizei w, GLsizei h, GLenum format,
                                 GLenum type, const void* data) {
    int done = 0;
    if (target == GL_TEXTURE_2D) {
        load_own();
        const GLuint id = bound_2d();
        pthread_mutex_lock(&astc_lock);
        astc_sub_image(id, level, x, y, w, h, format, type, data, &done);
        pthread_mutex_unlock(&astc_lock);
    }
    if (!done) real_glTexSubImage2D(target, level, x, y, w, h, format, type, data);
}

static void astc_glTextureSubImage2D(GLuint id, GLint level, GLint x, GLint y, GLsizei w, GLsizei h, GLenum format,
                                     GLenum type, const void* data) {
    load_own();
    int done = 0;
    pthread_mutex_lock(&astc_lock);
    struct astc_texture* t = astc_of(id, 0);
    if (t && (t->state == ASTC_PENDING || t->state == ASTC_KEPT)) {
        const GLuint was = bound_2d();
        if (was != id) real_glBindTexture(GL_TEXTURE_2D, id);
        astc_sub_image(id, level, x, y, w, h, format, type, data, &done);
        if (was != id) real_glBindTexture(GL_TEXTURE_2D, was);
    }
    pthread_mutex_unlock(&astc_lock);
    if (!done) real_glTextureSubImage2D(id, level, x, y, w, h, format, type, data);
}

// How the game makes the atlases' mipmaps: drawn smaller, then copied from the framebuffer into the next level.
static void astc_glCopyTexSubImage2D(GLenum target, GLint level, GLint dx, GLint dy, GLint x, GLint y, GLsizei w,
                                     GLsizei h) {
    if (target == GL_TEXTURE_2D) {
        load_own();
        const GLuint id = bound_2d();
        pthread_mutex_lock(&astc_lock);
        struct astc_texture* t = astc_of(id, 0);
        if (t && t->state == ASTC_PENDING) astc_make_plain(id, t);
        const GLsizei band = w > 0 ? astc_chunk_rows(w) : 0;
        uint8_t* texels =
            t && t->state == ASTC_KEPT && w > 0 && h > 0 && dx >= 0 && dy >= 0 ? malloc((size_t)w * 4 * band) : NULL;
        const double began = now();
        if (texels) {
            GLint pack = 0;
            const GLint row_length = pack_store.row_length, skip_rows = pack_store.skip_rows;
            const GLint skip_pixels = pack_store.skip_pixels, alignment = pack_store.alignment;
            real_glGetIntegerv(GL_PIXEL_PACK_BUFFER_BINDING, &pack);
            if (pack) real_glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
            if (row_length) real_glPixelStorei(GL_PACK_ROW_LENGTH, 0);
            if (skip_rows) real_glPixelStorei(GL_PACK_SKIP_ROWS, 0);
            if (skip_pixels) real_glPixelStorei(GL_PACK_SKIP_PIXELS, 0);
            if (alignment != 4) real_glPixelStorei(GL_PACK_ALIGNMENT, 4);
            int taken = 1, found = 0;
            struct astc_level* l = level >= 0 && level < MAX_LEVELS ? &t->level[level] : NULL;
            const int whole = l && l->w && !dx && !dy && w == l->w && h == l->h;
            uint64_t key[2] = {0, 0};
            if (whole) {
                struct astc_hasher hs;
                astc_hash_begin(&hs);
                for (GLsizei r = 0; r < h; r += band) {
                    const GLsizei rows = r + band < h ? band : h - r;
                    real_glReadPixels(x, y + r, w, rows, GL_RGBA, GL_UNSIGNED_BYTE, texels);
                    astc_hash_rows(&hs, texels, (size_t)w * 4, w, rows);
                }
                astc_hash_end(&hs, w, h, key);
                astc_close(l, 0);
                l->key[0] = key[0], l->key[1] = key[1];
                l->keyed = 1;
                struct astc_bound b;
                astc_enter(id, &b);
                found = astc_load(l, level);
                astc_leave(&b);
                if (found) astc_hits++, astc_report_due = 1, astc_last_work = now();
                l->keyed = found;
            }
            for (GLsizei r = 0; !found && taken && r < h;) {
                GLsizei rows = band - (dy + r) % 4;
                if (rows > h - r) rows = h - r;
                real_glReadPixels(x, y + r, w, rows, GL_RGBA, GL_UNSIGNED_BYTE, texels);
                taken = astc_texels_in(id, t, level, dx, dy + r, w, rows, texels, (size_t)w * 4);
                r += rows;
            }
            if (whole && l->queued) astc_catch_up(1);
            // A whole level copied is named by its texels, as the game makes its mipmaps again each start.
            if (whole && !found && taken && l->making && !l->lost) {
                l->key[0] = key[0], l->key[1] = key[1];
                char path[PATH_MAX];
                astc_path(path, sizeof path, l);
                if (!rename(l->blocks_path, path)) {
                    astc_close(l, 1);
                    l->keyed = 1;
                }
            }
            if (alignment != 4) real_glPixelStorei(GL_PACK_ALIGNMENT, alignment);
            if (skip_pixels) real_glPixelStorei(GL_PACK_SKIP_PIXELS, skip_pixels);
            if (skip_rows) real_glPixelStorei(GL_PACK_SKIP_ROWS, skip_rows);
            if (row_length) real_glPixelStorei(GL_PACK_ROW_LENGTH, row_length);
            if (pack) real_glBindBuffer(GL_PIXEL_PACK_BUFFER, (GLuint)pack);
            free(texels);
            astc_copy_seconds += now() - began;
            astc_copies++;
            pthread_mutex_unlock(&astc_lock);
            if (!taken) real_glCopyTexSubImage2D(target, level, dx, dy, x, y, w, h);
            return;
        }
        pthread_mutex_unlock(&astc_lock);
    }
    real_glCopyTexSubImage2D(target, level, dx, dy, x, y, w, h);
}

// The game keeps what it reads back as its fast start's cache: the texels took 679 MB with High sprites, and decoded
// blocks would lose detail each start.
static int astc_read_back(GLuint id, GLint level, GLenum format, GLenum type, void* out) {
    struct astc_texture* t = astc_of(id, 0);
    if (!t || level < 0 || level >= MAX_LEVELS) return 0;
    if (t->state == ASTC_PENDING) astc_make_plain(id, t);
    if (t->state != ASTC_KEPT) return 0;
    if (format != GL_RGBA || type != GL_UNSIGNED_BYTE) {
        astc_revert(id, t, "read back in another format");
        return 0;
    }
    struct astc_level* l = &t->level[level];
    if (!l->w) return 0;
    if (l->queued) astc_catch_up(1);
    GLint pack = 0;
    const GLint row_length = pack_store.row_length, skip_rows = pack_store.skip_rows;
    const GLint skip_pixels = pack_store.skip_pixels, alignment = pack_store.alignment;
    real_glGetIntegerv(GL_PIXEL_PACK_BUFFER_BINDING, &pack);
    size_t stride = (size_t)(row_length > 0 ? row_length : l->w) * 4;
    if (alignment > 4) stride = (stride + alignment - 1) / alignment * alignment;
    const size_t start = (size_t)skip_rows * stride + (size_t)skip_pixels * 4;
    const size_t length = (size_t)(l->h - 1) * stride + (size_t)l->w * 4;
    // Read too: the texels written are hashed, and pages already zero are left alone.
    uint8_t* dst = pack ? real_glMapBufferRange(GL_PIXEL_PACK_BUFFER, (GLintptr)out + (GLintptr)start,
                                                (GLsizeiptr)length, GL_MAP_READ_BIT | GL_MAP_WRITE_BIT)
                        : (uint8_t*)out + start;
    if (!dst) return 1;
    if (astc_pins_path) astc_settle(l);
    if (astc_pins_path && !l->making && l->keyed && astc_have(l) && astc_pin(l)) {
        struct astc_mark m;
        memcpy(m.magic, astc_magic, sizeof m.magic);
        m.key[0] = l->key[0], m.key[1] = l->key[1];
        m.w = (uint32_t)l->w, m.h = (uint32_t)l->h;
        m.check = astc_mark_check(m.key, m.w, m.h);
        if (stride == (size_t)l->w * 4) astc_zero(dst, length);
        else
            for (GLsizei r = 0; r < l->h; r++) astc_zero(dst + (size_t)r * stride, (size_t)l->w * 4);
        memcpy(dst, &m, sizeof m);
        astc_named++;
        astc_report_due = 1;
    } else {
        astc_decode_rows(l, 0, l->h, dst, stride);
        // Named by the texels the game keeps, which it uploads whole on the next start.
        char path[PATH_MAX];
        if (l->making && !l->lost) {
            astc_hash(dst, stride, l->w, l->h, l->key);
            astc_path(path, sizeof path, l);
        }
        const int kept = l->making && !l->lost && !rename(l->blocks_path, path);
        if (l->making) {
            astc_close(l, kept);
            l->keyed = kept;
        }
    }
    if (pack) real_glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
    return 1;
}

static void astc_glGetTexImage(GLenum target, GLint level, GLenum format, GLenum type, void* out) {
    if (target == GL_TEXTURE_2D) {
        load_own();
        const GLuint id = bound_2d();
        pthread_mutex_lock(&astc_lock);
        const int done = astc_read_back(id, level, format, type, out);
        pthread_mutex_unlock(&astc_lock);
        if (done) return;
    }
    real_glGetTexImage(target, level, format, type, out);
}

static void astc_glGetTextureImage(GLuint id, GLint level, GLenum format, GLenum type, GLsizei size, void* out) {
    load_own();
    pthread_mutex_lock(&astc_lock);
    struct astc_texture* t = astc_of(id, 0);
    int done = 0;
    if (t && (t->state == ASTC_PENDING || t->state == ASTC_KEPT)) {
        const GLuint was = bound_2d();
        if (was != id) real_glBindTexture(GL_TEXTURE_2D, id);
        done = astc_read_back(id, level, format, type, out);
        if (was != id) real_glBindTexture(GL_TEXTURE_2D, was);
    }
    pthread_mutex_unlock(&astc_lock);
    if (!done) real_glGetTextureImage(id, level, format, type, size, out);
}

// Drivers can't draw into ASTC or make its mipmaps.
static void astc_plain_for(GLuint id, const char* why) {
    if (!id) return;
    load_own();
    pthread_mutex_lock(&astc_lock);
    struct astc_texture* t = astc_of(id, 0);
    if (t && t->state == ASTC_PENDING) astc_make_plain(id, t);
    else if (t && t->state == ASTC_KEPT) astc_revert(id, t, why);
    pthread_mutex_unlock(&astc_lock);
}

static void astc_glFramebufferTexture2D(GLenum target, GLenum attachment, GLenum tt, GLuint id, GLint level) {
    astc_plain_for(id, "drawn into");
    real_glFramebufferTexture2D(target, attachment, tt, id, level);
}

static void astc_glFramebufferTexture(GLenum target, GLenum attachment, GLuint id, GLint level) {
    astc_plain_for(id, "drawn into");
    real_glFramebufferTexture(target, attachment, id, level);
}

static void astc_glNamedFramebufferTexture(GLuint fb, GLenum attachment, GLuint id, GLint level) {
    astc_plain_for(id, "drawn into");
    real_glNamedFramebufferTexture(fb, attachment, id, level);
}

static void astc_glGenerateMipmap(GLenum target) {
    if (target == GL_TEXTURE_2D) {
        load_own();
        astc_plain_for(bound_2d(), "mipmaps made by the driver");
    }
    real_glGenerateMipmap(target);
}

static void astc_glGenerateTextureMipmap(GLuint id) {
    astc_plain_for(id, "mipmaps made by the driver");
    real_glGenerateTextureMipmap(id);
}

static void astc_glCopyImageSubData(GLuint src, GLenum src_target, GLint src_level, GLint sx, GLint sy, GLint sz,
                                    GLuint dst, GLenum dst_target, GLint dst_level, GLint dx, GLint dy, GLint dz,
                                    GLsizei width, GLsizei height, GLsizei depth) {
    astc_plain_for(src, "copied");
    astc_plain_for(dst, "copied into");
    real_glCopyImageSubData(src, src_target, src_level, sx, sy, sz, dst, dst_target, dst_level, dx, dy, dz, width,
                            height, depth);
}

static void astc_respecified(GLuint id) {
    pthread_mutex_lock(&astc_lock);
    if (astc_of(id, 0)) astc_forget(id);
    pthread_mutex_unlock(&astc_lock);
}

static void astc_glTexStorage2D(GLenum target, GLsizei levels, GLenum format, GLsizei w, GLsizei h) {
    if (target == GL_TEXTURE_2D) {
        load_own();
        astc_respecified(bound_2d());
    }
    real_glTexStorage2D(target, levels, format, w, h);
}

static void astc_glTextureStorage2D(GLuint id, GLsizei levels, GLenum format, GLsizei w, GLsizei h) {
    astc_respecified(id);
    real_glTextureStorage2D(id, levels, format, w, h);
}

static void astc_glCompressedTexImage2D(GLenum target, GLint level, GLenum format, GLsizei w, GLsizei h, GLint border,
                                        GLsizei size, const void* data) {
    if (target == GL_TEXTURE_2D && level == 0) {
        load_own();
        astc_respecified(bound_2d());
    } else if (target == GL_TEXTURE_2D) {
        load_own();
        astc_plain_for(bound_2d(), "a compressed level");
    }
    real_glCompressedTexImage2D(target, level, format, w, h, border, size, data);
}

static void astc_glDeleteTextures(GLsizei count, const GLuint* list) {
    pthread_mutex_lock(&astc_lock);
    for (GLsizei i = 0; list && i < count; i++) astc_forget(list[i]);
    pthread_mutex_unlock(&astc_lock);
    real_glDeleteTextures(count, list);
}

static int astc_parameter(GLuint id, GLint level, GLenum name, GLint* out) {
    pthread_mutex_lock(&astc_lock);
    const struct astc_texture* t = astc_of(id, 0);
    int known = t && (t->state == ASTC_PENDING || t->state == ASTC_KEPT) && level >= 0 && level < MAX_LEVELS;
    if (known) {
        const struct astc_level* l = &t->level[level];
        switch (name) {
        case GL_TEXTURE_WIDTH: *out = l->w; break;
        case GL_TEXTURE_HEIGHT: *out = l->h; break;
        case GL_TEXTURE_DEPTH: *out = l->w ? 1 : 0; break;
        case GL_TEXTURE_INTERNAL_FORMAT: *out = l->w ? t->internal : GL_RGBA; break;
        case GL_TEXTURE_COMPRESSED: *out = 0; break;
        case GL_TEXTURE_RED_SIZE: case GL_TEXTURE_GREEN_SIZE: case GL_TEXTURE_BLUE_SIZE: case GL_TEXTURE_ALPHA_SIZE:
            *out = l->w ? 8 : 0;
            break;
        default: known = 0;
        }
    }
    pthread_mutex_unlock(&astc_lock);
    return known;
}

static void astc_glGetTexLevelParameteriv(GLenum target, GLint level, GLenum name, GLint* out) {
    if (target == GL_TEXTURE_2D) {
        load_own();
        if (astc_parameter(bound_2d(), level, name, out)) return;
    }
    real_glGetTexLevelParameteriv(target, level, name, out);
}

static void astc_glGetTexLevelParameterfv(GLenum target, GLint level, GLenum name, GLfloat* out) {
    GLint value;
    if (target == GL_TEXTURE_2D) {
        load_own();
        if (astc_parameter(bound_2d(), level, name, &value)) {
            *out = (GLfloat)value;
            return;
        }
    }
    real_glGetTexLevelParameterfv(target, level, name, out);
}

static void astc_glGetTextureLevelParameteriv(GLuint id, GLint level, GLenum name, GLint* out) {
    if (astc_parameter(id, level, name, out)) return;
    real_glGetTextureLevelParameteriv(id, level, name, out);
}

static void astc_glGetTextureLevelParameterfv(GLuint id, GLint level, GLenum name, GLfloat* out) {
    GLint value;
    if (astc_parameter(id, level, name, &value)) {
        *out = (GLfloat)value;
        return;
    }
    real_glGetTextureLevelParameterfv(id, level, name, out);
}

static void astc_before_draw(void) {
    if (!astc_making && !astc_report_due && !astc_clears_due && !astc_queued) return;
    pthread_mutex_lock(&astc_lock);
    astc_catch_up(0);
    for (int u = 0; astc_queued && u < MAX_UNITS; u++) {
        const struct astc_texture* t = bound_units[u] ? astc_of(bound_units[u], 0) : NULL;
        for (int i = 0; t && t->state == ASTC_KEPT && i < MAX_LEVELS; i++)
            if (t->level[i].queued) {
                astc_catch_up(1);
                break;
            }
    }
    const double t_now = now();
    for (int u = 0; astc_clears_due && u < MAX_UNITS; u++) {
        struct astc_texture* t = bound_units[u] ? astc_of(bound_units[u], 0) : NULL;
        if (!t || t->state != ASTC_KEPT) continue;
        struct astc_bound b;
        int entered = 0;
        for (int i = 0; i < MAX_LEVELS; i++) {
            if (!t->level[i].clear_due) continue;
            if (!entered++) astc_enter(bound_units[u], &b);
            astc_fill_empty(&t->level[i], i);
        }
        if (entered) astc_leave(&b);
    }
    if (astc_making && t_now - astc_last_scan > 1) {
        astc_last_scan = t_now;
        for (size_t idx = 0; idx < astc_map.cap && astc_making; idx++) {
            if (astc_map.slots[idx].state != ID_OCCUPIED) continue;
            struct astc_texture* t = astc_map.slots[idx].val;
            if (!t || t->state != ASTC_KEPT) continue;
            for (int i = 0; i < MAX_LEVELS; i++) {
                struct astc_level* l = &t->level[i];
                if (l->making && t_now - l->last_upload > ASTC_SETTLE) astc_settle(l);
            }
        }
    }
    if (astc_report_due && !astc_making && t_now - astc_last_work > 3) {
        astc_report_due = 0;
        say_layer("ASTC: %ld levels from the cache (%ld by the name the fast start kept), %ld encoded (%.0f Mpixels in %.1f "
            "s, %s); %.0f MB of texels looked up in %.2f s; %ld levels named in the fast start; %ld sprites' textures "
            "kept as ASTC; at most %ld blocks waited for the rest of their texels, %ld made again from their blocks; "
            "%ld uploads in %.1f s, %ld copies in %.1f s, %ld times on every core",
            astc_hits, astc_by_name, astc_made, astc_px / 1e6, astc_encode_seconds, astc_effort, astc_hashed / 1e6,
            astc_hash_seconds, astc_named, astc_sprites, astc_parts_most, astc_parts_again, astc_directs,
            astc_direct_seconds, astc_copies, astc_copy_seconds, astc_pool_runs);
    }
    pthread_mutex_unlock(&astc_lock);
}

struct astc_entry {
    char name[256];
    off_t size;
    time_t used;
};

static int astc_older(const void* a, const void* b) {
    const time_t x = ((const struct astc_entry*)a)->used, y = ((const struct astc_entry*)b)->used;
    return x < y ? -1 : x > y;
}

static void* astc_tidy(void* unused) {
    (void)unused;
    const char* keep = getenv("FA_GL_LAYER_ASTC_KEEP");
    const off_t room = (off_t)(keep && atol(keep) > 0 ? atol(keep) : 2048) << 20;
    char* pinned = NULL;
    size_t pinned_size = 0;
    FILE* pins = astc_pins_path ? fopen(astc_pins_path, "re") : NULL;
    if (pins) {
        FILE* text = open_memstream(&pinned, &pinned_size);
        for (int c; text && (c = fgetc(pins)) != EOF;) fputc(c, text);
        if (text) fclose(text);
        fclose(pins);
    }
    DIR* dir = opendir(astc_dir);
    if (!dir) {
        free(pinned);
        return NULL;
    }
    struct astc_entry* entries = NULL;
    size_t count = 0, entry_room = 0;
    off_t total = 0;
    const time_t started = time(NULL);
    for (struct dirent* e; (e = readdir(dir));) {
        char path[PATH_MAX];
        struct stat st;
        snprintf(path, sizeof path, "%s/%s", astc_dir, e->d_name);
        if (e->d_name[0] == '.' || stat(path, &st) || !S_ISREG(st.st_mode)) continue;
        if (!strncmp(e->d_name, "tmp-", 4)) {
            if (started - st.st_mtime > 3600) unlink(path);
            continue;
        }
        const size_t length = strlen(e->d_name);
        if (length < 5 || strcmp(e->d_name + length - 5, ".astc") != 0) continue;
        total += st.st_size;
        if (pinned && strstr(pinned, e->d_name)) continue;
        if (count == entry_room) {
            entry_room = entry_room ? entry_room * 2 : 64;
            struct astc_entry* grown = realloc(entries, entry_room * sizeof *entries);
            if (!grown) break;
            entries = grown;
        }
        snprintf(entries[count].name, sizeof entries[count].name, "%s", e->d_name);
        entries[count].size = st.st_size, entries[count].used = st.st_mtime;
        count++;
    }
    closedir(dir);
    if (count > 1) qsort(entries, count, sizeof *entries, astc_older);
    for (size_t i = 0; i < count && total > room; i++) {
        char path[PATH_MAX];
        snprintf(path, sizeof path, "%s/%s", astc_dir, entries[i].name);
        if (!unlink(path)) total -= entries[i].size;
    }
    free(entries);
    free(pinned);
    return NULL;
}

static void astc_start(const char* dir) {
    if (!dir || !*dir) return;
    if (mkdir(dir, 0700) && errno != EEXIST) {
        say_layer("ASTC: no cache folder %s (%s)", dir, strerror(errno));
        return;
    }
    astc_dir = strdup(dir);
    const char* pins = getenv("FA_GL_LAYER_ASTC_PINS");
    astc_pins_path = pins && *pins ? strdup(pins) : NULL;
    const char* effort = getenv("FA_GL_LAYER_ASTC_EFFORT");
    if (effort && *effort && low_astc_set_effort(effort)) astc_effort = effort;
    else low_astc_set_effort(astc_effort);
    astc_on = 1;
    say_layer("ASTC: atlases from %d wide and sprites' own textures kept as ASTC 4x4 (%s), cached in %s", ASTC_FROM,
              astc_effort, astc_dir);
}

#define DRAW(name, params, args) \
    static __typeof__(name) hook_##name; \
    static void hook_##name params { \
        if (halving) before_draw(); \
        if (astc_on) astc_before_draw(); \
        real_##name args; \
    }
DRAWS(DRAW)

struct hook {
    const char* name;
    void* hook;
    void** real;
};

#define ENTRY(name) {#name, (void*)hook_##name, (void**)&real_##name},
#define DRAW_ENTRY(name, params, args) ENTRY(name)
static struct hook halving_hooks[] = {HOOKS(ENTRY) HALVED(ENTRY) DRAWS(DRAW_ENTRY)};
#define ASTC_ENTRY(name) {#name, (void*)astc_##name, (void**)&real_##name},
static struct hook astc_hooks[] = {ASTC_HOOKED(ASTC_ENTRY) ASTC_SHARED(ASTC_ENTRY) ENTRY(glActiveTexture)
                                   ENTRY(glBindTexture) ENTRY(glBindTextureUnit) ENTRY(glBindTextures)
                                   DRAWS(DRAW_ENTRY)};

static struct hook* hook_named(struct hook* hooks, size_t count, const char* name) {
    for (size_t i = 0; i < count; i++)
        if (!strcmp(hooks[i].name, name)) return &hooks[i];
    return NULL;
}

// at_most_33 asks for less than the game did, and the demo reads the version back and stops below 4.1 (#112). A game
// that asked for no more than the driver has, as the full game does with 3.3, sees the driver's own.
static int game_asked;

static void told_version(int major, int minor) {
    static int told;
    if (!__atomic_fetch_add(&told, 1, __ATOMIC_RELAXED))
        say_layer("the game reads OpenGL %d.%d back, as it asked; the driver has %d.%d", game_asked / 10,
                  game_asked % 10, major, minor);
}

static void hook_glGetIntegerv(GLenum name, GLint* out) {
    real_glGetIntegerv(name, out);
    const int game = __atomic_load_n(&game_asked, __ATOMIC_RELAXED);
    if (!game || (name != GL_MAJOR_VERSION && name != GL_MINOR_VERSION)) return;
    GLint major = 0, minor = 0;
    real_glGetIntegerv(GL_MAJOR_VERSION, &major);
    real_glGetIntegerv(GL_MINOR_VERSION, &minor);
    if (major * 10 + minor >= game) return;
    *out = name == GL_MAJOR_VERSION ? game / 10 : game % 10;
    told_version(major, minor);
}

static __typeof__(glGetString)* real_glGetString;

static const GLubyte* hook_glGetString(GLenum name) {
    const GLubyte* driver = real_glGetString(name);
    const int game = __atomic_load_n(&game_asked, __ATOMIC_RELAXED);
    int major, minor, length = 0;
    if (!game || name != GL_VERSION || !driver ||
        sscanf((const char*)driver, "%d.%d%n", &major, &minor, &length) != 2 || major * 10 + minor >= game)
        return driver;
    static pthread_mutex_t writing = PTHREAD_MUTEX_INITIALIZER;
    static char version[256];
    pthread_mutex_lock(&writing);
    if (!version[0]) snprintf(version, sizeof version, "%d.%d%s", game / 10, game % 10, (const char*)driver + length);
    pthread_mutex_unlock(&writing);
    told_version(major, minor);
    return (const GLubyte*)version;
}

static struct hook version_hooks[] = {{"glGetString", (void*)hook_glGetString, (void**)&real_glGetString},
                                      {"glGetIntegerv", (void*)hook_glGetIntegerv, (void**)&real_glGetIntegerv}};

static void* lookup(const char* name) {
    if (!name) return NULL;
    struct hook* hook = hook_named(version_hooks, sizeof version_hooks / sizeof *version_hooks, name);
    if (!hook && astc_on) hook = hook_named(astc_hooks, sizeof astc_hooks / sizeof *astc_hooks, name);
    if (!hook && halving) hook = hook_named(halving_hooks, sizeof halving_hooks / sizeof *halving_hooks, name);
    if (!hook) return real_gl(name);
    if (!*hook->real) *hook->real = real_gl(name);
    return *hook->real ? hook->hook : NULL;
}

// Factorio's demo asks for OpenGL 4.1 and loads nothing past 3.3. Zink on a phone's Vulkan has 3.3 at most, so Mesa
// refuses the context (GLXBadFBConfig, #112), and so did MobileGlues at 4.0; asked for 3.3, a driver still gives the
// newest version it has.
#define EGL_CONTEXT_MAJOR_VERSION 0x3098
#define EGL_CONTEXT_MINOR_VERSION 0x30FB
#define EGL_NONE 0x3038
#define MAX_CONTEXT_ATTRIBUTES 32

static const int* at_most_33(const int* asked, int major_key, int minor_key, int end, int* attributes) {
    int count = 0, major = 0, minor = 0, has_minor = 0;
    for (; asked && asked[count * 2] != end && count < MAX_CONTEXT_ATTRIBUTES; count++) {
        if (asked[count * 2] == major_key) major = asked[count * 2 + 1];
        if (asked[count * 2] == minor_key) {
            minor = asked[count * 2 + 1];
            has_minor = 1;
        }
    }
    if (!asked || major * 10 + minor <= 33 || asked[count * 2] != end) return asked;
    if (major * 10 + minor > __atomic_load_n(&game_asked, __ATOMIC_RELAXED))
        __atomic_store_n(&game_asked, major * 10 + minor, __ATOMIC_RELAXED);
    int out = 0;
    for (int i = 0; i < count * 2; i += 2) {
        attributes[out++] = asked[i];
        attributes[out++] = (asked[i] == major_key || asked[i] == minor_key) ? 3 : asked[i + 1];
    }
    if (!has_minor) {
        attributes[out++] = minor_key;
        attributes[out++] = 3;
    }
    attributes[out] = end;
    static int told;
    if (!told++) say_layer("the game asks for OpenGL %d.%d, the driver for 3.3", major, minor);
    return attributes;
}

void* eglCreateContext(void* display, void* config, void* share, const int* asked) {
    if (!real_eglCreateContext) return NULL;
    int attributes[(MAX_CONTEXT_ATTRIBUTES + 1) * 2 + 1];
    return real_eglCreateContext(display, config, share,
        at_most_33(asked, EGL_CONTEXT_MAJOR_VERSION, EGL_CONTEXT_MINOR_VERSION, EGL_NONE, attributes));
}

void* eglGetProcAddress(const char* name) {
    if (name && !strcmp(name, "eglCreateContext")) return real_eglCreateContext ? (void*)eglCreateContext : NULL;
    if (name && !strncmp(name, "egl", 3)) {
        void* fn = real_eglGetProcAddress ? real_eglGetProcAddress(name) : NULL;
        return fn ? fn : (egl_library ? dlsym(egl_library, name) : NULL);
    }
    return lookup(name);
}
