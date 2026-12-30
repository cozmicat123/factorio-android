/*
 * Host ASan + UBSan unit & integration tests for native/gl_layer/:
 *   1. BC1/BC3/BC4/BC5 codec + halve/double (low-codec.h)
 *   2. GLSL textureSize/texelFetch shader rewriter (low-shader.h)
 *   3. GPU memory sizing & mip chains (gpu-memory.h)
 *   4. ARM astcenc 5.7.1 wrapper (low-astc.h / low-astc-encode.cpp)
 *   5. Live libfactorio_gl_layer.so against libmock_gl.so:
 *      - OpenGL 4.1 -> 3.3 clamp & version readback
 *      - ASTC 4x4 sprite encoding, disk cache hit, fast-start astc_mark header & FBO revert
 *      - Low-sprite halving, shader uniform injection, and compressed read-back
 */
#define _GNU_SOURCE
#define GL_GLEXT_PROTOTYPES
#include <SDL3/SDL_opengl.h>
#include <assert.h>
#include <dlfcn.h>
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include "gpu-memory.h"
#include "low-astc.h"
#include "low-codec.h"
#include "low-shader.h"

#define EGL_CONTEXT_MAJOR_VERSION 0x3098
#define EGL_CONTEXT_MINOR_VERSION 0x30FB
#define EGL_NONE 0x3038

typedef uint8_t Texels[16][4];

static void test_bc_codec(void) {
    /* BC1 4-color mode + swap check */
    static const uint8_t red[4] = {255, 0, 0, 255}, green[4] = {0, 255, 0, 255};
    Texels stripes, got;
    uint8_t block[16], half[16], full[16];
    for (int t = 0; t < 16; t++) memcpy(stripes[t], (t & 1) ? red : green, 4);
    encode_block(BC1, stripes, block);
    assert(block_bytes(BC1) == 8 && block_bytes(BC3) == 16 && block_bytes(BC4) == 8 && block_bytes(BC5) == 16);
    const uint16_t c0 = (uint16_t)(block[0] | (block[1] << 8));
    const uint16_t c1 = (uint16_t)(block[2] | (block[3] << 8));
    assert(c0 > c1);
    decode_block(BC1, block, got);
    for (int t = 0; t < 16; t++) {
        const uint8_t *want = (t & 1) ? red : green;
        assert(got[t][0] == want[0] && got[t][1] == want[1] && got[t][2] == want[2]);
    }

    /* BC4 ramp round-trip */
    uint8_t ramp[16], bc4_b[8], bc4_out[16];
    for (int t = 0; t < 16; t++) ramp[t] = (uint8_t)(t * 17);
    encode_bc4(ramp, bc4_b);
    decode_bc4(bc4_b, bc4_out);
    for (int t = 0; t < 16; t++) assert(abs((int)bc4_out[t] - (int)ramp[t]) <= 19);

    /* Halve and double across BC1/BC3/BC4/BC5 */
    static const uint8_t quarters[4][4] = {
        {0, 0, 0, 255}, {85, 85, 85, 170}, {170, 170, 170, 85}, {255, 255, 255, 0}
    };
    const enum codec codecs[4] = {BC1, BC3, BC4, BC5};
    static const int kept[4][4] = {{1, 1, 1, 0}, {1, 1, 1, 1}, {1, 0, 0, 0}, {1, 1, 0, 0}};
    for (int ci = 0; ci < 4; ci++) {
        uint8_t blocks[4][16];
        const uint8_t *four[4];
        for (int q = 0; q < 4; q++) {
            Texels solid;
            for (int t = 0; t < 16; t++) memcpy(solid[t], quarters[q], 4);
            encode_block(codecs[ci], solid, blocks[q]);
            four[q] = blocks[q];
        }
        halve_blocks(codecs[ci], four, half);
        for (int q = 0; q < 4; q++) {
            double_block(codecs[ci], half, q, full);
            decode_block(codecs[ci], full, got);
            for (int t = 0; t < 16; t++) {
                for (int k = 0; k < 4; k++) {
                    if (kept[ci][k]) assert(abs((int)got[t][k] - (int)quarters[q][k]) <= 19);
                }
            }
        }
    }
    printf("PASS: test_bc_codec\n");
}

static void test_shader_rewriter(void) {
    struct names used = {0};
    char *got = rewrite_shader(
        "uniform sampler2D atlas;\nvoid main() { ivec2 s = textureSize(atlas, 0); vec4 c = texelFetch(atlas, s, 0); }\n",
        &used);
    assert(got != NULL);
    assert(used.count == 1 && strcmp(used.name[0], "atlas") == 0);
    assert(strstr(got, "uniform int fa_half_atlas;") != NULL);
    assert(strstr(got, "<< fa_half_atlas") != NULL);
    assert(strstr(got, ">> fa_half_atlas") != NULL);
    free(got);
    names_free(&used);

    got = rewrite_shader("uniform sampler2D atlas;\nvoid main() { vec4 c = texture(atlas, vec2(0.5)); }\n", &used);
    assert(got == NULL && used.count == 0);
    printf("PASS: test_shader_rewriter\n");
}

static void test_gpu_memory(void) {
    assert(level_size(4096, 0) == 4096);
    assert(level_size(4096, 12) == 1);
    assert(level_size(4096, 15) == 1);
    assert(texture_target(GL_TEXTURE_CUBE_MAP_POSITIVE_X) == GL_TEXTURE_CUBE_MAP);
    assert(texture_target(GL_TEXTURE_2D) == GL_TEXTURE_2D);
    printf("PASS: test_gpu_memory\n");
}

static void test_astc_roundtrip(void) {
    assert(low_astc_set_effort("invalid") == 0);
    assert(low_astc_set_effort("fastest") == 1);

    const int w = 16, h = 16;
    uint8_t src[16 * 16 * 4];
    for (int y = 0; y < h; y++) {
        for (int x = 0; x < w; x++) {
            size_t i = ((size_t)y * (size_t)w + (size_t)x) * 4;
            src[i + 0] = (uint8_t)(x * 16);
            src[i + 1] = (uint8_t)(y * 16);
            src[i + 2] = 128;
            src[i + 3] = 255;
        }
    }
    uint8_t blocks[4 * 4 * 16];
    uint8_t dst[16 * 16 * 4];
    memset(blocks, 0, sizeof(blocks));
    memset(dst, 0, sizeof(dst));
    assert(low_astc_encode(src, (size_t)w * 4, w, h, blocks) == 1);
    assert(low_astc_decode(blocks, w, h, dst) == 1);
    long max_err = 0;
    for (size_t i = 0; i < sizeof(src); i++) {
        long e = labs((long)src[i] - (long)dst[i]);
        if (e > max_err) max_err = e;
    }
    assert(max_err <= 24);
    printf("PASS: test_astc_roundtrip (max_channel_err=%ld)\n", max_err);
}

static void test_live_astc_and_version_shim(const char *layer_path, const char *mock_path, const char *tmp_dir) {
    char cache_dir[512], pins_path[512];
    snprintf(cache_dir, sizeof(cache_dir), "%s/astc-cache", tmp_dir);
    snprintf(pins_path, sizeof(pins_path), "%s/astc-pins.txt", tmp_dir);

    assert(setenv("FA_GL_LAYER_EGL", mock_path, 1) == 0);
    assert(setenv("FA_GL_LAYER_GL", mock_path, 1) == 0);
    assert(setenv("FA_GL_LAYER_ASTC", cache_dir, 1) == 0);
    assert(setenv("FA_GL_LAYER_ASTC_PINS", pins_path, 1) == 0);
    assert(unsetenv("FA_GL_LAYER_HALF") == 0);

    void *mock = dlopen(mock_path, RTLD_NOW | RTLD_LOCAL);
    assert(mock != NULL);
    void (*mock_reset)(void) = (void (*)(void))dlsym(mock, "mock_gl_reset");
    int (*mock_ctx_major)(void) = (int (*)(void))dlsym(mock, "mock_gl_ctx_major");
    int (*mock_ctx_minor)(void) = (int (*)(void))dlsym(mock, "mock_gl_ctx_minor");
    int (*mock_tex_info)(GLuint, GLenum *, GLsizei *, GLsizei *, int *, int *) =
        (int (*)(GLuint, GLenum *, GLsizei *, GLsizei *, int *, int *))dlsym(mock, "mock_gl_tex_info");
    assert(mock_reset && mock_ctx_major && mock_ctx_minor && mock_tex_info);
    mock_reset();

    void *layer = dlopen(layer_path, RTLD_NOW | RTLD_LOCAL);
    if (!layer) {
        fprintf(stderr, "dlopen(%s) failed: %s\n", layer_path, dlerror());
        abort();
    }

    typedef void *(*egl_proc_fn)(const char *);
    typedef void *(*egl_ctx_fn)(void *, void *, void *, const int *);
    egl_proc_fn get_proc = (egl_proc_fn)dlsym(layer, "eglGetProcAddress");
    egl_ctx_fn create_ctx = (egl_ctx_fn)dlsym(layer, "eglCreateContext");
    assert(get_proc && create_ctx);

    /* 1. OpenGL 4.0 (no minor) & 4.1 -> 3.3 context clamp & 4.1 readback */
    const int req4_no_minor[] = {EGL_CONTEXT_MAJOR_VERSION, 4, EGL_NONE};
    assert(create_ctx((void *)1, (void *)1, NULL, req4_no_minor) != NULL);
    assert(mock_ctx_major() == 3 && mock_ctx_minor() == 3);
    const int req41[] = {EGL_CONTEXT_MAJOR_VERSION, 4, EGL_CONTEXT_MINOR_VERSION, 1, EGL_NONE};
    assert(create_ctx((void *)1, (void *)1, NULL, req41) != NULL);
    assert(mock_ctx_major() == 3 && mock_ctx_minor() == 3);

    const GLubyte *(*p_glGetString)(GLenum) = (const GLubyte *(*)(GLenum))get_proc("glGetString");
    void (*p_glGetIntegerv)(GLenum, GLint *) = (void (*)(GLenum, GLint *))get_proc("glGetIntegerv");
    assert(p_glGetString && p_glGetIntegerv);
    const char *ver = (const char *)p_glGetString(GL_VERSION);
    assert(ver && strncmp(ver, "4.1 ", 4) == 0);
    GLint maj = 0, min = 0;
    p_glGetIntegerv(GL_MAJOR_VERSION, &maj);
    p_glGetIntegerv(GL_MINOR_VERSION, &min);
    assert(maj == 4 && min == 1);

    /* 2. ASTC 4x4 standalone sprite (64x64 RGBA8 -> GL_COMPRESSED_RGBA_ASTC_4x4_KHR + disk cache) */
    void (*p_glBindTexture)(GLenum, GLuint) = (void (*)(GLenum, GLuint))get_proc("glBindTexture");
    void (*p_glTexImage2D)(GLenum, GLint, GLint, GLsizei, GLsizei, GLint, GLenum, GLenum, const void *) =
        (void (*)(GLenum, GLint, GLint, GLsizei, GLsizei, GLint, GLenum, GLenum, const void *))get_proc("glTexImage2D");
    void (*p_glTexSubImage2D)(GLenum, GLint, GLint, GLint, GLsizei, GLsizei, GLenum, GLenum, const void *) =
        (void (*)(GLenum, GLint, GLint, GLint, GLsizei, GLsizei, GLenum, GLenum, const void *))get_proc("glTexSubImage2D");
    void (*p_glGetTexImage)(GLenum, GLint, GLenum, GLenum, void *) =
        (void (*)(GLenum, GLint, GLenum, GLenum, void *))get_proc("glGetTexImage");
    void (*p_glFramebufferTexture2D)(GLenum, GLenum, GLenum, GLuint, GLint) =
        (void (*)(GLenum, GLenum, GLenum, GLuint, GLint))get_proc("glFramebufferTexture2D");
    void (*p_glDeleteTextures)(GLsizei, const GLuint *) = (void (*)(GLsizei, const GLuint *))get_proc("glDeleteTextures");
    assert(p_glBindTexture && p_glTexImage2D && p_glTexSubImage2D && p_glGetTexImage && p_glFramebufferTexture2D && p_glDeleteTextures);

    uint8_t sprite[64 * 64 * 4];
    for (size_t i = 0; i < sizeof(sprite); i += 4) {
        sprite[i + 0] = (uint8_t)((i / 4) & 0xff);
        sprite[i + 1] = 64;
        sprite[i + 2] = 192;
        sprite[i + 3] = 255;
    }
    p_glBindTexture(GL_TEXTURE_2D, 2);
    p_glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 64, 64, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    p_glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 64, 64, GL_RGBA, GL_UNSIGNED_BYTE, sprite);

    GLenum internal = 0;
    GLsizei tw = 0, th = 0;
    int compressed = 0, comp_subs = 0;
    assert(mock_tex_info(2, &internal, &tw, &th, &compressed, &comp_subs));
    assert(compressed == 1 && internal == GL_COMPRESSED_RGBA_ASTC_4x4_KHR && tw == 64 && th == 64);

    /* 3. Fast-start astc_mark header write & FBO revert on 4096x4 atlas */
    const GLsizei aw = 4096, ah = 4;
    uint8_t *atlas = malloc((size_t)aw * (size_t)ah * 4);
    uint8_t *readback = calloc((size_t)aw * (size_t)ah, 4);
    assert(atlas && readback);
    for (size_t i = 0; i < (size_t)aw * (size_t)ah * 4; i++) atlas[i] = (uint8_t)((i * 37u) & 0xffu);

    p_glBindTexture(GL_TEXTURE_2D, 3);
    p_glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, aw, ah, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    p_glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, aw, ah, GL_RGBA, GL_UNSIGNED_BYTE, atlas);
    assert(mock_tex_info(3, &internal, &tw, &th, &compressed, &comp_subs));
    assert(compressed == 1 && internal == GL_COMPRESSED_RGBA_ASTC_4x4_KHR);

    /* Read back for Factorio fast-start cache -> must emit FactorioAndA4 marker & pin file */
    p_glGetTexImage(GL_TEXTURE_2D, 0, GL_RGBA, GL_UNSIGNED_BYTE, readback);
    assert(memcmp(readback, "FactorioAndA4", 13) == 0);
    struct stat st;
    assert(stat(pins_path, &st) == 0 && st.st_size > 0);

    /* Re-upload marker into fresh atlas -> must load from ASTC disk cache by name */
    p_glBindTexture(GL_TEXTURE_2D, 4);
    p_glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, aw, ah, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    p_glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, aw, ah, GL_RGBA, GL_UNSIGNED_BYTE, readback);
    assert(mock_tex_info(4, &internal, &tw, &th, &compressed, &comp_subs));
    assert(compressed == 1 && internal == GL_COMPRESSED_RGBA_ASTC_4x4_KHR && comp_subs >= 1);

    /* Attaching ASTC texture to framebuffer must revert cleanly to RGBA8 */
    p_glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, 4, 0);
    assert(mock_tex_info(4, &internal, &tw, &th, &compressed, &comp_subs));
    assert(compressed == 0 && internal == GL_RGBA8);

    /* 4. High sparse GL texture ID must use O(1) hash table without OOM */
    const GLuint high_id = 0x40000001u;
    p_glBindTexture(GL_TEXTURE_2D, high_id);
    p_glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 64, 64, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    p_glDeleteTextures(1, &high_id);

    const GLuint del_ids[3] = {2, 3, 4};
    p_glDeleteTextures(3, del_ids);
    free(atlas);
    free(readback);
    (void)layer;
    (void)mock;
    printf("PASS: test_live_astc_and_version_shim\n");
}

static void test_live_low_sprite_halving(const char *layer_path, const char *mock_path) {
    assert(setenv("FA_GL_LAYER_EGL", mock_path, 1) == 0);
    assert(setenv("FA_GL_LAYER_GL", mock_path, 1) == 0);
    assert(setenv("FA_GL_LAYER_HALF", "1", 1) == 0);
    assert(unsetenv("FA_GL_LAYER_ASTC") == 0);
    assert(unsetenv("FA_GL_LAYER_ASTC_PINS") == 0);

    void *mock = dlopen(mock_path, RTLD_NOW | RTLD_LOCAL);
    assert(mock != NULL);
    void (*mock_reset)(void) = (void (*)(void))dlsym(mock, "mock_gl_reset");
    int (*mock_tex_info)(GLuint, GLenum *, GLsizei *, GLsizei *, int *, int *) =
        (int (*)(GLuint, GLenum *, GLsizei *, GLsizei *, int *, int *))dlsym(mock, "mock_gl_tex_info");
    const char *(*mock_last_shader)(void) = (const char *(*)(void))dlsym(mock, "mock_gl_last_shader");
    GLint (*mock_last_uval)(void) = (GLint (*)(void))dlsym(mock, "mock_gl_last_uniform_val");
    int (*mock_draws)(void) = (int (*)(void))dlsym(mock, "mock_gl_draw_calls");
    assert(mock_reset && mock_tex_info && mock_last_shader && mock_last_uval && mock_draws);
    mock_reset();

    void *layer = dlopen(layer_path, RTLD_NOW | RTLD_LOCAL);
    assert(layer != NULL);
    typedef void *(*egl_proc_fn)(const char *);
    egl_proc_fn get_proc = (egl_proc_fn)dlsym(layer, "eglGetProcAddress");
    assert(get_proc != NULL);

    void (*p_glActiveTexture)(GLenum) = (void (*)(GLenum))get_proc("glActiveTexture");
    void (*p_glBindTexture)(GLenum, GLuint) = (void (*)(GLenum, GLuint))get_proc("glBindTexture");
    void (*p_glTexImage2D)(GLenum, GLint, GLint, GLsizei, GLsizei, GLint, GLenum, GLenum, const void *) =
        (void (*)(GLenum, GLint, GLint, GLsizei, GLsizei, GLint, GLenum, GLenum, const void *))get_proc("glTexImage2D");
    void (*p_glGetTexLevelParameteriv)(GLenum, GLint, GLenum, GLint *) =
        (void (*)(GLenum, GLint, GLenum, GLint *))get_proc("glGetTexLevelParameteriv");
    void (*p_glShaderSource)(GLuint, GLsizei, const GLchar *const *, const GLint *) =
        (void (*)(GLuint, GLsizei, const GLchar *const *, const GLint *))get_proc("glShaderSource");
    void (*p_glAttachShader)(GLuint, GLuint) = (void (*)(GLuint, GLuint))get_proc("glAttachShader");
    void (*p_glLinkProgram)(GLuint) = (void (*)(GLuint))get_proc("glLinkProgram");
    void (*p_glUseProgram)(GLuint) = (void (*)(GLuint))get_proc("glUseProgram");
    void (*p_glDrawArrays)(GLenum, GLint, GLsizei) = (void (*)(GLenum, GLint, GLsizei))get_proc("glDrawArrays");
    void (*p_glDeleteTextures)(GLsizei, const GLuint *) = (void (*)(GLsizei, const GLuint *))get_proc("glDeleteTextures");

    /* 1024x16 BC3 atlas must allocate at half (512x8) in backend, while reporting 1024x16 to game */
    p_glActiveTexture(GL_TEXTURE0);
    p_glBindTexture(GL_TEXTURE_2D, 5);
    p_glTexImage2D(GL_TEXTURE_2D, 0, GL_COMPRESSED_RGBA_S3TC_DXT5_EXT, 1024, 16, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);

    GLenum internal = 0;
    GLsizei tw = 0, th = 0;
    assert(mock_tex_info(5, &internal, &tw, &th, NULL, NULL));
    assert(tw == 512 && th == 8);

    GLint gw = 0, gh = 0;
    p_glGetTexLevelParameteriv(GL_TEXTURE_2D, 0, GL_TEXTURE_WIDTH, &gw);
    p_glGetTexLevelParameteriv(GL_TEXTURE_2D, 0, GL_TEXTURE_HEIGHT, &gh);
    assert(gw == 1024 && gh == 16);

    /* Shader rewrite + uniform shift=1 on draw */
    const char *src = "uniform sampler2D atlas;\nvoid main(){ ivec2 s = textureSize(atlas, 0); }\n";
    p_glShaderSource(1, 1, &src, NULL);
    assert(strstr(mock_last_shader(), "fa_half_atlas") != NULL);
    p_glAttachShader(1, 1);
    p_glLinkProgram(1);
    p_glUseProgram(1);
    p_glDrawArrays(GL_TRIANGLES, 0, 3);
    assert(mock_draws() == 1 && mock_last_uval() == 1);

    const GLuint id5 = 5;
    p_glDeleteTextures(1, &id5);
    (void)layer;
    (void)mock;
    printf("PASS: test_live_low_sprite_halving\n");
}

int main(int argc, char **argv) {
    if (argc < 4) {
        fprintf(stderr, "Usage: %s <libfactorio_gl_layer.so> <libmock_gl.so> <tmp_dir>\n", argv[0]);
        return 2;
    }
    test_bc_codec();
    test_shader_rewriter();
    test_gpu_memory();
    test_astc_roundtrip();
    if (argc >= 5 && strcmp(argv[4], "--half") == 0) {
        test_live_low_sprite_halving(argv[1], argv[2]);
    } else {
        test_live_astc_and_version_shim(argv[1], argv[2], argv[3]);
    }
    return 0;
}
