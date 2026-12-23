/*
 * Factorio-like batched sprite & tile GPU benchmark (offscreen Android EGL + mojoexec).
 * Adapted from JulioFerrero/pocket-foundry@7bb35b37d8240520589855b1b63e6124b3d1d6a3
 * (runtime/programs/pocketfoundry-speedtest.c), licensed under GPL-3.0.
 * Modified 2026-12-19 for factorio-android: Android EGL pbuffer + FBO render target (zero X11/GLX).
 */
#define _GNU_SOURCE
#include <math.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "fa_egl_host.h"

#define ATLAS 4096
#define CELL 64
#define CELLS (ATLAS / CELL)
#define TILES_X 40
#define TILES_Y 20
#define TILES (TILES_X * TILES_Y)
#define SPRITES 3000
#define BATCH 100
#define COVERAGE 4.0f
#define QUADS (TILES + SPRITES + 1)
#define WARM_UP_FRAMES 5
#define MEASURE_MS 1500
#define MIN_FRAMES 2
#define MOST_SIZES 8

static const char *VERTEX_SHADER =
    "#version 330 core\n"
    "layout(location = 0) in vec2 position;\n"
    "layout(location = 1) in vec2 coordinates;\n"
    "layout(location = 2) in vec4 tint;\n"
    "out vec2 uv;\n"
    "out vec4 colour;\n"
    "void main() { uv = coordinates; colour = tint; gl_Position = vec4(position * 2.0 - 1.0, 0.0, 1.0); }\n";

static const char *FRAGMENT_SHADER =
    "#version 330 core\n"
    "uniform sampler2D atlas;\n"
    "in vec2 uv;\n"
    "in vec4 colour;\n"
    "out vec4 fragment;\n"
    "void main() { fragment = texture(atlas, uv) * colour; }\n";

typedef struct {
    float x, y, u, v;
    unsigned char tint[4];
} Vertex;

static Vertex vertices[QUADS * 4];
static GLuint indices[QUADS * 6];

static double now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (double)t.tv_sec * 1e3 + (double)t.tv_nsec / 1e6;
}

static unsigned hash_u32(unsigned x) {
    x ^= x >> 16;
    x *= 0x7feb352du;
    x ^= x >> 15;
    x *= 0x846ca68bu;
    x ^= x >> 16;
    return x;
}

static float unit(unsigned x) { return (float)(hash_u32(x) & 0xffffffu) / (float)0x1000000; }

static const int INNER = (CELL / 2 - 4) * (CELL / 2 - 4), OUTER = (CELL / 2) * (CELL / 2);

static int distance_sq(int x, int y) {
    int dx = x % CELL - CELL / 2, dy = y % CELL - CELL / 2;
    return dx * dx + dy * dy;
}

static unsigned rgb565(int r, int g, int b) { return (unsigned)((r >> 3) << 11 | (g >> 2) << 5 | b >> 3); }

static void compressed_atlas(void) {
    unsigned char *blocks = (unsigned char *)must_alloc((size_t)(ATLAS / 4) * (size_t)(ATLAS / 4) * 16u);
    int level = 0;
    for (int size = ATLAS; size >= 4; size /= 2, level++) {
        int across = size / 4;
        for (int by = 0; by < across; by++) {
            for (int bx = 0; bx < across; bx++) {
                unsigned char *block = blocks + ((size_t)by * (size_t)across + (size_t)bx) * 16u;
                int x = (bx * 4) << level;
                int y = (by * 4) << level;
                uint64_t alpha = 0;
                for (int t = 0; t < 16; t++) {
                    int d = distance_sq((bx * 4 + t % 4) << level, (by * 4 + t / 4) << level);
                    alpha |= (uint64_t)(d < INNER ? 0 : d < OUTER ? 4 : 1) << (3 * t);
                }
                block[0] = 255;
                block[1] = 0;
                for (int i = 0; i < 6; i++) block[2 + i] = (unsigned char)(alpha >> (8 * i));
                unsigned colour = hash_u32((unsigned)(y / CELL * CELLS + x / CELL));
                unsigned noise = hash_u32(((unsigned)level << 26) ^ (unsigned)(by * across + bx));
                int r = (int)(colour & 0xffu) / 2;
                int g = (int)((colour >> 8) & 0xffu) / 2;
                int b = (int)((colour >> 16) & 0xffu) / 2;
                unsigned light = rgb565(r + 64, g + 64, b + 64);
                unsigned dark = rgb565(r, g, b);
                block[8] = (unsigned char)light;
                block[9] = (unsigned char)(light >> 8);
                block[10] = (unsigned char)dark;
                block[11] = (unsigned char)(dark >> 8);
                memcpy(block + 12, &noise, 4);
            }
        }
        glCompressedTexImage2D(GL_TEXTURE_2D, level, GL_COMPRESSED_RGBA_S3TC_DXT5_EXT,
                               size, size, 0, across * across * 16, blocks);
    }
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, level - 1);
    free(blocks);
}

static void plain_atlas(void) {
    unsigned char *pixels = (unsigned char *)must_alloc((size_t)ATLAS * (size_t)ATLAS * 4u);
    for (int y = 0; y < ATLAS; y++) {
        for (int x = 0; x < ATLAS; x++) {
            unsigned char *p = pixels + ((size_t)y * (size_t)ATLAS + (size_t)x) * 4u;
            unsigned noise = hash_u32((unsigned)(y * ATLAS + x));
            unsigned colour = hash_u32((unsigned)(y / CELL * CELLS + x / CELL));
            int d = distance_sq(x, y);
            p[0] = (unsigned char)((colour & 0xffu) / 2u + (noise & 63u));
            p[1] = (unsigned char)(((colour >> 8) & 0xffu) / 2u + ((noise >> 6) & 63u));
            p[2] = (unsigned char)(((colour >> 16) & 0xffu) / 2u + ((noise >> 12) & 63u));
            p[3] = (unsigned char)(d < INNER ? 255 : d < OUTER ? 128 : 0);
        }
    }
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, ATLAS, ATLAS, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
    glGenerateMipmap(GL_TEXTURE_2D);
    free(pixels);
}

static GLuint make_atlas(void) {
    GLuint tex;
    glGenTextures(1, &tex);
    glBindTexture(GL_TEXTURE_2D, tex);
    int s3tc = has_extension("GL_EXT_texture_compression_s3tc");
    say("sprites %s", s3tc ? "compressed as DXT5" : "uncompressed: no S3TC");
    if (s3tc) compressed_atlas();
    else plain_atlas();
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    return tex;
}

static void quad(int index, float x, float y, float w, float h, unsigned cell, unsigned char shade) {
    float u = (float)(cell % CELLS) / (float)CELLS;
    float v = (float)(cell / CELLS % CELLS) / (float)CELLS;
    float side = 1.0f / (float)CELLS;
    static const float corners[4][2] = { { 0, 0 }, { 1, 0 }, { 0, 1 }, { 1, 1 } };
    for (int c = 0; c < 4; c++) {
        Vertex *vertex = &vertices[index * 4 + c];
        vertex->x = x + w * corners[c][0];
        vertex->y = y + h * corners[c][1];
        vertex->u = u + side * corners[c][0];
        vertex->v = v + side * corners[c][1];
        memset(vertex->tint, shade, 4);
    }
}

static void scene(int frame) {
    int index = 0;
    for (int y = 0; y < TILES_Y; y++) {
        for (int x = 0; x < TILES_X; x++) {
            quad(index++, (float)x / TILES_X, (float)y / TILES_Y, 1.0f / TILES_X, 1.0f / TILES_Y,
                 hash_u32((unsigned)(y * TILES_X + x)) % 64u, 255);
        }
    }
    const float side = sqrtf(COVERAGE / SPRITES);
    for (int i = 0; i < SPRITES; i++) {
        float speed = unit((unsigned)(i * 3 + 2)) * 0.004f;
        float x = fmodf(unit((unsigned)(i * 3)) + (float)frame * speed, 1.0f);
        quad(index++, x - side / 2.0f, unit((unsigned)(i * 3 + 1)) - side / 2.0f, side, side,
             64u + hash_u32((unsigned)i) % (unsigned)(CELLS * CELLS - 64), (unsigned char)(160 + i % 96));
    }
    quad(index, 0, 0, 1, 1, (unsigned)(CELLS * CELLS - 1), 255);
}

static void draw(int frame) {
    scene(frame);
    glBufferData(GL_ARRAY_BUFFER, (GLsizeiptr)sizeof(vertices), NULL, GL_STREAM_DRAW);
    glBufferSubData(GL_ARRAY_BUFFER, 0, (GLsizeiptr)sizeof(vertices), vertices);
    glDisable(GL_BLEND);
    glDrawElements(GL_TRIANGLES, TILES * 6, GL_UNSIGNED_INT, NULL);
    glEnable(GL_BLEND);
    for (int first = 0; first < SPRITES; first += BATCH) {
        if ((first / BATCH) % 2) glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        else glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glDrawElements(GL_TRIANGLES, BATCH * 6, GL_UNSIGNED_INT,
                       (void *)(uintptr_t)((size_t)(TILES + first) * 6u * sizeof(GLuint)));
    }
    glBlendFunc(GL_DST_COLOR, GL_ZERO);
    glDrawElements(GL_TRIANGLES, 6, GL_UNSIGNED_INT,
                   (void *)(uintptr_t)((size_t)(TILES + SPRITES) * 6u * sizeof(GLuint)));
}

static void make_buffers(void) {
    GLuint vao, vbo, ibo;
    glGenVertexArrays(1, &vao);
    glBindVertexArray(vao);
    glGenBuffers(1, &vbo);
    glBindBuffer(GL_ARRAY_BUFFER, vbo);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, sizeof(Vertex), (void *)offsetof(Vertex, x));
    glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, sizeof(Vertex), (void *)offsetof(Vertex, u));
    glVertexAttribPointer(2, 4, GL_UNSIGNED_BYTE, GL_TRUE, sizeof(Vertex), (void *)offsetof(Vertex, tint));
    for (GLuint a = 0; a < 3; a++) glEnableVertexAttribArray(a);
    for (int q = 0; q < QUADS; q++) {
        static const GLuint corners[6] = { 0, 1, 2, 2, 1, 3 };
        for (int c = 0; c < 6; c++) indices[q * 6 + c] = (GLuint)(q * 4) + corners[c];
    }
    glGenBuffers(1, &ibo);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ibo);
    glBufferData(GL_ELEMENT_ARRAY_BUFFER, (GLsizeiptr)sizeof(indices), indices, GL_STATIC_DRAW);
}

static int bind_fbo_target(GLuint *fbo, GLuint *color_tex, int width, int height) {
    if (!*fbo) {
        glGenFramebuffers(1, fbo);
        glGenTextures(1, color_tex);
    }
    glBindTexture(GL_TEXTURE_2D, *color_tex);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    glBindFramebuffer(GL_FRAMEBUFFER, *fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, *color_tex, 0);
    return glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
}

#define FENCE_CHUNK_MAX_FRAMES 64
#define FENCE_CHUNK_MIN_FRAMES 3
#define FENCE_CHUNK_TARGET_MS 50.0

static void submit_frame_work(GLuint fbo, GLuint sink_fbo, int w, int h, int frame_idx) {
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    /* Clear triggers TBDR LOAD_OP_CLEAR (avoiding bogus DRAM unresolve on Mali/Adreno). */
    glClear(GL_COLOR_BUFFER_BIT);
    draw(frame_idx);
    /* Full-rect 2x2 blit forces full-frame resolve without a per-frame CPU-GPU readback stall. */
    if (glBlitFramebuffer && sink_fbo) {
        glBindFramebuffer(GL_READ_FRAMEBUFFER, fbo);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, sink_fbo);
        glBlitFramebuffer(0, 0, w, h, 0, 0, 2, 2, GL_COLOR_BUFFER_BIT, GL_LINEAR);
    }
}

static void drain_fences(GLsync fences[2]) {
    for (int i = 0; i < 2; i++) {
        if (fences[i]) {
            if (glClientWaitSync) {
                glClientWaitSync(fences[i], GL_SYNC_FLUSH_COMMANDS_BIT, (GLuint64)2000000000ULL);
            }
            if (glDeleteSync) {
                glDeleteSync(fences[i]);
            }
            fences[i] = NULL;
        }
    }
}

int main(int argc, char **argv) {
    on_crash("speedtest");
    int widths[MOST_SIZES], heights[MOST_SIZES], sizes = 0;
    for (int i = 1; i < argc && sizes < MOST_SIZES; i++, sizes++) {
        if (sscanf(argv[i], "%dx%d", &widths[sizes], &heights[sizes]) != 2 ||
            widths[sizes] < 1 || heights[sizes] < 1) {
            say("%s isn't a size", argv[i]);
            return 1;
        }
    }
    if (!sizes) {
        widths[0] = 1920; heights[0] = 1080;
        widths[1] = 960;  heights[1] = 540;
        sizes = 2;
    }

    FaEglHost host;
    if (!fa_egl_open(&host, 16, 16)) return fa_exit_clean(2);
    if (host.swap_interval) host.swap_interval(host.display, 0);
    const GLubyte *renderer = glGetString(GL_RENDERER);
    say("%s", renderer ? (const char *)renderer : "(null)");

    GLuint drawing = program(VERTEX_SHADER, FRAGMENT_SHADER);
    if (!drawing) {
        say("the shaders didn't compile");
        fa_egl_close(&host);
        return fa_exit_clean(2);
    }
    glUseProgram(drawing);
    GLuint atlas_tex = make_atlas();
    make_buffers();

    static volatile unsigned speedtest_sink = 0;
    GLuint fbos[3] = {0, 0, 0}, color_texs[3] = {0, 0, 0};
    GLuint sink_fbo = 0, sink_tex = 0;
    GLsync fences[2] = {NULL, NULL};
    if (!bind_fbo_target(&sink_fbo, &sink_tex, 2, 2)) {
        say("no sink offscreen target");
        fa_egl_close(&host);
        return fa_exit_clean(2);
    }
    glClearColor(0.0f, 0.0f, 0.0f, 1.0f);

    int frame = 0;
    for (int s = 0; s < sizes; s++) {
        if (!bind_fbo_target(&fbos[0], &color_texs[0], widths[s], heights[s]) ||
            !bind_fbo_target(&fbos[1], &color_texs[1], widths[s], heights[s]) ||
            !bind_fbo_target(&fbos[2], &color_texs[2], widths[s], heights[s])) {
            say("no offscreen target at %dx%d", widths[s], heights[s]);
            drain_fences(fences);
            fa_egl_close(&host);
            return fa_exit_clean(2);
        }
        glBindTexture(GL_TEXTURE_2D, atlas_tex);
        glViewport(0, 0, widths[s], heights[s]);

        for (int i = 0; i < WARM_UP_FRAMES; i++, frame++) {
            submit_frame_work(fbos[i % 3], sink_fbo, widths[s], heights[s], frame);
            glFlush();
        }
        glFinish();

        /*
         * Fence in adaptive chunks (up to 64 frames on fast GPUs or ~50ms on slow GPUs)
         * using two alternating fences: prevents unbounded GPU queue buildup while avoiding
         * per-frame offscreen submit-batching stalls on Freedreno KGSL.
         */
        double start = now_ms(), elapsed = 0, last_fence_ms = start;
        int frames = 0, since_fence = 0, fslot = 0;
        while (elapsed < MEASURE_MS || frames < MIN_FRAMES) {
            int cur = frames % 3;
            submit_frame_work(fbos[cur], sink_fbo, widths[s], heights[s], frame++);
            frames++;
            since_fence++;
            double now = now_ms();
            elapsed = now - start;
            if (since_fence >= FENCE_CHUNK_MAX_FRAMES ||
                (since_fence >= FENCE_CHUNK_MIN_FRAMES && (now - last_fence_ms) >= FENCE_CHUNK_TARGET_MS)) {
                if (glFenceSync) {
                    fences[fslot] = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
                }
                glFlush();
                fslot ^= 1;
                if (glClientWaitSync && glDeleteSync && fences[fslot]) {
                    glClientWaitSync(fences[fslot], GL_SYNC_FLUSH_COMMANDS_BIT, (GLuint64)2000000000ULL);
                    glDeleteSync(fences[fslot]);
                    fences[fslot] = NULL;
                }
                since_fence = 0;
                last_fence_ms = now_ms();
                elapsed = last_fence_ms - start;
            }
        }
        drain_fences(fences);
        unsigned char px[16] = {0};
        if (glBlitFramebuffer) {
            glBindFramebuffer(GL_FRAMEBUFFER, sink_fbo);
            glReadPixels(0, 0, 2, 2, GL_RGBA, GL_UNSIGNED_BYTE, px);
        } else {
            glBindFramebuffer(GL_FRAMEBUFFER, fbos[(frames - 1) % 3]);
            glReadPixels(widths[s] / 2, heights[s] / 2, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, px);
        }
        glFinish();
        elapsed = now_ms() - start;
        speedtest_sink ^= (unsigned)px[0] ^ ((unsigned)px[4] << 8) ^ ((unsigned)px[8] << 16);
        say("%dx%d %d frames in %.0f ms", widths[s], heights[s], frames, elapsed);
    }

    drain_fences(fences);
    for (int i = 0; i < 3; i++) {
        if (fbos[i]) glDeleteFramebuffers(1, &fbos[i]);
        if (color_texs[i]) glDeleteTextures(1, &color_texs[i]);
    }
    if (sink_fbo) glDeleteFramebuffers(1, &sink_fbo);
    if (sink_tex) glDeleteTextures(1, &sink_tex);
    fa_egl_close(&host);
    return fa_exit_clean(0);
}
