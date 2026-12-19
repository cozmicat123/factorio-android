/*
 * Minimal mock EGL + OpenGL backend for testing libfactorio_gl_layer.so
 * under host ASan + UBSan (OpenGL 3.3->4.1 version shim, ASTC 4x4 caching
 * + FBO revert, Low-sprite halving + shader rewrite + read-back).
 */
#define GL_GLEXT_PROTOTYPES
#include <SDL3/SDL_opengl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define EGL_CONTEXT_MAJOR_VERSION 0x3098
#define EGL_CONTEXT_MINOR_VERSION 0x30FB
#define EGL_NONE 0x3038

#define MOCK_MAX_TEX 64

struct mock_tex {
    GLenum internal;
    GLsizei w, h;
    GLsizei comp_size;
    int compressed;
    uint8_t *comp_data;
    uint8_t *rgba_data;
    int sub_uploads;
    int comp_sub_uploads;
};

static struct mock_tex g_tex[MOCK_MAX_TEX];
static GLuint g_bound_2d = 1;
static int g_ctx_major = 0;
static int g_ctx_minor = 0;
static int g_fail_astc = 0;
static GLenum g_last_error = GL_NO_ERROR;
static char g_last_shader[4096];
static GLint g_last_uniform_loc = -1;
static GLint g_last_uniform_val = -1;
static int g_draw_calls = 0;

__attribute__((visibility("default"))) void mock_gl_reset(void) {
    for (int i = 0; i < MOCK_MAX_TEX; i++) {
        free(g_tex[i].comp_data);
        free(g_tex[i].rgba_data);
    }
    memset(g_tex, 0, sizeof(g_tex));
    g_bound_2d = 1;
    g_ctx_major = 0;
    g_ctx_minor = 0;
    g_fail_astc = 0;
    g_last_error = GL_NO_ERROR;
    g_last_shader[0] = '\0';
    g_last_uniform_loc = -1;
    g_last_uniform_val = -1;
    g_draw_calls = 0;
}

__attribute__((visibility("default"))) void mock_gl_set_fail_astc(int fail) { g_fail_astc = fail; }
__attribute__((visibility("default"))) int mock_gl_ctx_major(void) { return g_ctx_major; }
__attribute__((visibility("default"))) int mock_gl_ctx_minor(void) { return g_ctx_minor; }
__attribute__((visibility("default"))) const char *mock_gl_last_shader(void) { return g_last_shader; }
__attribute__((visibility("default"))) GLint mock_gl_last_uniform_val(void) { return g_last_uniform_val; }
__attribute__((visibility("default"))) int mock_gl_draw_calls(void) { return g_draw_calls; }

__attribute__((visibility("default"))) int mock_gl_tex_info(
    GLuint id, GLenum *internal, GLsizei *w, GLsizei *h, int *compressed, int *comp_sub_uploads) {
    if (id >= MOCK_MAX_TEX) return 0;
    if (internal) *internal = g_tex[id].internal;
    if (w) *w = g_tex[id].w;
    if (h) *h = g_tex[id].h;
    if (compressed) *compressed = g_tex[id].compressed;
    if (comp_sub_uploads) *comp_sub_uploads = g_tex[id].comp_sub_uploads;
    return 1;
}

__attribute__((visibility("default")))
void *eglCreateContext(void *dpy, void *cfg, void *share, const int *attribs) {
    (void)dpy; (void)cfg; (void)share;
    g_ctx_major = 0;
    g_ctx_minor = 0;
    for (int i = 0; attribs && attribs[i] != EGL_NONE; i += 2) {
        if (attribs[i] == EGL_CONTEXT_MAJOR_VERSION) g_ctx_major = attribs[i + 1];
        if (attribs[i] == EGL_CONTEXT_MINOR_VERSION) g_ctx_minor = attribs[i + 1];
    }
    return (void *)(uintptr_t)0x1234;
}

static GLenum m_glGetError(void) {
    GLenum e = g_last_error;
    g_last_error = GL_NO_ERROR;
    return e;
}

static const GLubyte *m_glGetString(GLenum name) {
    if (name == GL_VERSION) return (const GLubyte *)"3.3 (Core Profile) MockDriver";
    if (name == GL_RENDERER) return (const GLubyte *)"MockGPU";
    return (const GLubyte *)"";
}

static void m_glGetIntegerv(GLenum pname, GLint *out) {
    if (!out) return;
    switch (pname) {
    case GL_MAJOR_VERSION: *out = 3; break;
    case GL_MINOR_VERSION: *out = 3; break;
    case GL_TEXTURE_BINDING_2D: *out = (GLint)g_bound_2d; break;
    case GL_PIXEL_UNPACK_BUFFER_BINDING: *out = 0; break;
    case GL_PIXEL_PACK_BUFFER_BINDING: *out = 0; break;
    case GL_RENDERBUFFER_BINDING: *out = 0; break;
    default: *out = 0; break;
    }
}

static void m_glActiveTexture(GLenum unit) { (void)unit; }
static void m_glBindTexture(GLenum target, GLuint tex) {
    if (target == GL_TEXTURE_2D) g_bound_2d = tex;
}
static void m_glBindTextureUnit(GLuint unit, GLuint tex) { (void)unit; g_bound_2d = tex; }
static void m_glBindTextures(GLuint first, GLsizei count, const GLuint *list) {
    (void)first; (void)count; (void)list;
}
static void m_glDeleteTextures(GLsizei n, const GLuint *list) {
    for (GLsizei i = 0; list && i < n; i++) {
        if (list[i] < MOCK_MAX_TEX) {
            free(g_tex[list[i]].comp_data);
            free(g_tex[list[i]].rgba_data);
            memset(&g_tex[list[i]], 0, sizeof(g_tex[list[i]]));
        }
    }
}
static void m_glPixelStorei(GLenum pname, GLint param) { (void)pname; (void)param; }
static void m_glPixelStoref(GLenum pname, GLfloat param) { (void)pname; (void)param; }
static void m_glBindBuffer(GLenum target, GLuint buf) { (void)target; (void)buf; }
static void m_glBufferData(GLenum target, GLsizeiptr size, const void *data, GLenum usage) {
    (void)target; (void)size; (void)data; (void)usage;
}
static void m_glDeleteBuffers(GLsizei n, const GLuint *list) { (void)n; (void)list; }

static void m_glTexImage2D(GLenum target, GLint level, GLint internalformat, GLsizei width,
                           GLsizei height, GLint border, GLenum format, GLenum type, const void *data) {
    (void)border; (void)format; (void)type;
    if (target != GL_TEXTURE_2D || level != 0 || g_bound_2d >= MOCK_MAX_TEX) return;
    struct mock_tex *t = &g_tex[g_bound_2d];
    free(t->comp_data);
    free(t->rgba_data);
    t->comp_data = NULL;
    t->rgba_data = NULL;
    t->internal = (GLenum)internalformat;
    t->w = width;
    t->h = height;
    t->compressed = 0;
    t->comp_size = 0;
    size_t n = (size_t)width * (size_t)height * 4;
    if (n > 0 && n <= (16u << 20)) {
        t->rgba_data = calloc(1, n);
        if (t->rgba_data && data) memcpy(t->rgba_data, data, n);
    }
}

static void m_glTexSubImage2D(GLenum target, GLint level, GLint x, GLint y, GLsizei w, GLsizei h,
                              GLenum format, GLenum type, const void *data) {
    (void)format; (void)type;
    if (target != GL_TEXTURE_2D || level != 0 || g_bound_2d >= MOCK_MAX_TEX) return;
    struct mock_tex *t = &g_tex[g_bound_2d];
    t->sub_uploads++;
    if (t->rgba_data && data && x >= 0 && y >= 0 && x + w <= t->w && y + h <= t->h) {
        for (GLsizei r = 0; r < h; r++) {
            memcpy(t->rgba_data + ((size_t)(y + r) * (size_t)t->w + (size_t)x) * 4,
                   (const uint8_t *)data + (size_t)r * (size_t)w * 4, (size_t)w * 4);
        }
    }
}

static void m_glCompressedTexImage2D(GLenum target, GLint level, GLenum internalformat,
                                     GLsizei width, GLsizei height, GLint border,
                                     GLsizei imageSize, const void *data) {
    (void)border;
    if (target != GL_TEXTURE_2D || level != 0 || g_bound_2d >= MOCK_MAX_TEX) return;
    if (g_fail_astc && internalformat == GL_COMPRESSED_RGBA_ASTC_4x4_KHR) {
        g_last_error = GL_INVALID_ENUM;
        return;
    }
    struct mock_tex *t = &g_tex[g_bound_2d];
    free(t->comp_data);
    free(t->rgba_data);
    t->rgba_data = NULL;
    t->internal = internalformat;
    t->w = width;
    t->h = height;
    t->compressed = 1;
    t->comp_size = imageSize;
    t->comp_data = calloc(1, imageSize > 0 ? (size_t)imageSize : 1);
    if (t->comp_data && data && imageSize > 0) memcpy(t->comp_data, data, (size_t)imageSize);
}

static void m_glCompressedTexSubImage2D(GLenum target, GLint level, GLint x, GLint y,
                                        GLsizei width, GLsizei height, GLenum format,
                                        GLsizei imageSize, const void *data) {
    (void)x; (void)y; (void)width; (void)height; (void)format;
    if (target != GL_TEXTURE_2D || level != 0 || g_bound_2d >= MOCK_MAX_TEX) return;
    struct mock_tex *t = &g_tex[g_bound_2d];
    t->comp_sub_uploads++;
    if (t->comp_data && data && imageSize > 0 && x == 0 && y == 0 && imageSize <= t->comp_size) {
        memcpy(t->comp_data, data, (size_t)imageSize);
    }
}

static void m_glGetCompressedTexImage(GLenum target, GLint level, void *out) {
    if (target != GL_TEXTURE_2D || level != 0 || g_bound_2d >= MOCK_MAX_TEX) return;
    struct mock_tex *t = &g_tex[g_bound_2d];
    if (t->comp_data && out && t->comp_size > 0) memcpy(out, t->comp_data, (size_t)t->comp_size);
}

static void m_glGetTexImage(GLenum target, GLint level, GLenum format, GLenum type, void *out) {
    (void)format; (void)type;
    if (target != GL_TEXTURE_2D || level != 0 || g_bound_2d >= MOCK_MAX_TEX) return;
    struct mock_tex *t = &g_tex[g_bound_2d];
    if (t->rgba_data && out) memcpy(out, t->rgba_data, (size_t)t->w * (size_t)t->h * 4);
}

static void m_glGetTexLevelParameteriv(GLenum target, GLint level, GLenum pname, GLint *out) {
    if (target != GL_TEXTURE_2D || level != 0 || g_bound_2d >= MOCK_MAX_TEX || !out) return;
    struct mock_tex *t = &g_tex[g_bound_2d];
    if (pname == GL_TEXTURE_WIDTH) *out = t->w;
    else if (pname == GL_TEXTURE_HEIGHT) *out = t->h;
    else if (pname == GL_TEXTURE_COMPRESSED) *out = t->compressed;
    else if (pname == GL_TEXTURE_COMPRESSED_IMAGE_SIZE) *out = t->comp_size;
    else *out = 0;
}

static void m_glFramebufferTexture2D(GLenum target, GLenum att, GLenum tt, GLuint tex, GLint level) {
    (void)target; (void)att; (void)tt; (void)tex; (void)level;
}
static void m_glShaderSource(GLuint shader, GLsizei count, const GLchar *const *strings, const GLint *lengths) {
    (void)shader;
    size_t pos = 0;
    for (GLsizei i = 0; i < count; i++) {
        size_t len = (lengths && lengths[i] >= 0) ? (size_t)lengths[i] : strlen(strings[i]);
        if (pos + len >= sizeof(g_last_shader)) len = sizeof(g_last_shader) - 1 - pos;
        memcpy(g_last_shader + pos, strings[i], len);
        pos += len;
    }
    g_last_shader[pos] = '\0';
}
static void m_glAttachShader(GLuint prog, GLuint shader) { (void)prog; (void)shader; }
static void m_glLinkProgram(GLuint prog) { (void)prog; }
static void m_glUseProgram(GLuint prog) { (void)prog; }
static GLint m_glGetUniformLocation(GLuint prog, const GLchar *name) {
    (void)prog;
    if (!strcmp(name, "atlas")) return 10;
    if (!strcmp(name, "pocketfoundry_half_atlas")) return 11;
    return -1;
}
static void m_glGetUniformiv(GLuint prog, GLint loc, GLint *out) {
    (void)prog;
    if (out) *out = (loc == 10) ? 0 : -1;
}
static void m_glUniform1i(GLint loc, GLint val) {
    g_last_uniform_loc = loc;
    g_last_uniform_val = val;
}
static void m_glDrawArrays(GLenum mode, GLint first, GLsizei count) {
    (void)mode; (void)first; (void)count;
    g_draw_calls++;
}

__attribute__((visibility("default")))
void *eglGetProcAddress(const char *name) {
    if (!name) return NULL;
#define M(fn) if (!strcmp(name, #fn)) return (void *)m_##fn;
    M(glGetError)
    M(glGetString)
    M(glGetIntegerv)
    M(glActiveTexture)
    M(glBindTexture)
    M(glBindTextureUnit)
    M(glBindTextures)
    M(glDeleteTextures)
    M(glPixelStorei)
    M(glPixelStoref)
    M(glBindBuffer)
    M(glBufferData)
    M(glDeleteBuffers)
    M(glTexImage2D)
    M(glTexSubImage2D)
    M(glCompressedTexImage2D)
    M(glCompressedTexSubImage2D)
    M(glGetCompressedTexImage)
    M(glGetTexImage)
    M(glGetTexLevelParameteriv)
    M(glFramebufferTexture2D)
    M(glShaderSource)
    M(glAttachShader)
    M(glLinkProgram)
    M(glUseProgram)
    M(glGetUniformLocation)
    M(glGetUniformiv)
    M(glUniform1i)
    M(glDrawArrays)
#undef M
    if (!strcmp(name, "eglCreateContext")) return (void *)eglCreateContext;
    return NULL;
}
