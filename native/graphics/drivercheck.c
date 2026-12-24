/*
 * Automated OpenGL 3.3 / BCn / instancing / atlas / icon-upload driver self-check.
 * Adapted from JulioFerrero/pocket-foundry@7bb35b37d8240520589855b1b63e6124b3d1d6a3
 * (runtime/programs/pocketfoundry-drivercheck.c), licensed under GPL-3.0.
 * Modified 2026-12-19 for factorio-android: Android EGL + mojoexec host (zero X11/GLX/libhybris)
 * and Android libmjlvlk.so / libvulkan.so Vulkan format probe.
 */
#define _GNU_SOURCE
#define VK_NO_PROTOTYPES
#include <dlfcn.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <vulkan/vulkan.h>

#include "fa_egl_host.h"
#include "gpu_gating.h"

#define CELL 32
#define WIDTH (5 * CELL)
#define HEIGHT (3 * CELL)

typedef unsigned char Rgb[3];
typedef Rgb Texels[16];

static const Rgb RED = { 255, 0, 0 }, GREEN = { 0, 255, 0 }, BLUE = { 0, 0, 255 }, YELLOW = { 255, 255, 0 },
                 MAGENTA = { 255, 0, 255 }, CYAN = { 0, 255, 255 }, WHITE = { 255, 255, 255 }, BLACK = { 0 };
static const int GREY = 64;

static const char *VERTEX_SHADER =
    "#version 330 core\n"
    "layout(location = 0) in vec2 position;\n"
    "out vec2 uv;\n"
    "void main() { uv = position * 0.5 + 0.5; gl_Position = vec4(position, 0.0, 1.0); }\n";

static const char *INSTANCED_VERTEX_SHADER =
    "#version 330 core\n"
    "layout(location = 0) in vec2 position;\n"
    "layout(location = 1) in float offset;\n"
    "layout(location = 2) in vec3 tint;\n"
    "out vec3 colour;\n"
    "void main() { colour = tint; gl_Position = vec4(position.x * 0.5 + offset, position.y, 0.0, 1.0); }\n";

static const char *INSTANCED_FRAGMENT_SHADER =
    "#version 330 core\n"
    "in vec3 colour;\n"
    "out vec4 fragment;\n"
    "void main() { fragment = vec4(colour, 1.0); }\n";

static const char *FRAGMENT_SHADER =
    "#version 330 core\n"
    "uniform vec4 color;\n"
    "uniform sampler2D sprite;\n"
    "uniform float textured;\n"
    "in vec2 uv;\n"
    "out vec4 fragment;\n"
    "void main() { fragment = mix(color, texture(sprite, uv), textured); }\n";

static unsigned char picture[HEIGHT][WIDTH][4];

static GLuint square(const float *corners, int count, int stride) {
    GLuint vao, vbo;
    glGenVertexArrays(1, &vao);
    glBindVertexArray(vao);
    glGenBuffers(1, &vbo);
    glBindBuffer(GL_ARRAY_BUFFER, vbo);
    glBufferData(GL_ARRAY_BUFFER, (GLsizeiptr)(count * stride) * (GLsizeiptr)sizeof(float), corners, GL_STATIC_DRAW);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, stride * (GLsizei)sizeof(float), NULL);
    glEnableVertexAttribArray(0);
    return vao;
}

static GLuint texture(void) {
    GLuint t;
    glGenTextures(1, &t);
    glBindTexture(GL_TEXTURE_2D, t);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    return t;
}

static int pattern(int x, int y) { return (x + 3 * y) % 4; }
static int reversed(int x, int y) { return 3 - pattern(x, y); }
static int checkered(int x, int y) { return (x + y) % 2; }

static int on_line(int a, int b, int index, int parts) {
    int part = index == 0 ? 0 : index == 1 ? parts : index - 1;
    return (a * (parts - part) + b * part + parts / 2) / parts;
}

static void indices(unsigned char *out, int bits, int (*index)(int, int)) {
    uint64_t packed = 0;
    for (int t = 0; t < 16; t++) packed |= (uint64_t)index(t % 4, t / 4) << (bits * t);
    for (int i = 0; i < 2 * bits; i++) out[i] = (unsigned char)(packed >> (8 * i));
}

static unsigned rgb565(const Rgb c) { return (unsigned)((c[0] >> 3) << 11 | (c[1] >> 2) << 5 | c[2] >> 3); }

static void bc1_block(unsigned char *block, const Rgb a, const Rgb b, int (*index)(int, int)) {
    unsigned first = rgb565(a), second = rgb565(b);
    block[0] = (unsigned char)first;
    block[1] = (unsigned char)(first >> 8);
    block[2] = (unsigned char)second;
    block[3] = (unsigned char)(second >> 8);
    indices(block + 4, 2, index);
}

static void bc4_block(unsigned char *block, int a, int b, int (*index)(int, int)) {
    block[0] = (unsigned char)a;
    block[1] = (unsigned char)b;
    indices(block + 2, 3, index);
}

static void channel(Texels out, int c, int a, int b, int parts, int (*index)(int, int)) {
    for (int t = 0; t < 16; t++) out[t][c] = (unsigned char)on_line(a, b, index(t % 4, t / 4), parts);
}

static Rgb *plain(Texels out, const Rgb colour) {
    for (int t = 0; t < 16; t++) memcpy(out[t], colour, 3);
    return out;
}

static Rgb *bc1_texels(Texels out, const Rgb a, const Rgb b, int (*index)(int, int)) {
    for (int c = 0; c < 3; c++) channel(out, c, a[c], b[c], 3, index);
    return out;
}

static GLuint compressed(GLenum format, const unsigned char *block, GLsizei size) {
    GLuint t = texture();
    glTexImage2D(GL_TEXTURE_2D, 0, (GLint)format, 4, 4, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    glCompressedTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 4, 4, format, size, block);
    return t;
}

static GLuint mipmapped(const unsigned char *corner, const unsigned char *opposite, const unsigned char *small) {
    GLuint t = texture();
    GLenum bc1 = GL_COMPRESSED_RGB_S3TC_DXT1_EXT;
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 1);
    glTexImage2D(GL_TEXTURE_2D, 0, (GLint)bc1, 8, 8, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    glTexImage2D(GL_TEXTURE_2D, 1, (GLint)bc1, 4, 4, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    glCompressedTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 4, 4, bc1, 8, corner);
    glCompressedTexSubImage2D(GL_TEXTURE_2D, 0, 4, 4, 4, 4, bc1, 8, opposite);
    glCompressedTexSubImage2D(GL_TEXTURE_2D, 1, 0, 0, 4, 4, bc1, 8, small);
    return t;
}

static void viewport(int column, int row) {
    glViewport(column * CELL, row * CELL, CELL, CELL);
}

#define CLOSE_ENOUGH 8

static int wrong_texel(const unsigned char *const got[16], const Texels want) {
    for (int t = 0; t < 16; t++) {
        for (int c = 0; c < 3; c++) {
            if (abs((int)got[t][c] - (int)want[t][c]) > CLOSE_ENOUGH) return t;
        }
    }
    return -1;
}

static int expect(const char *name, int x, int y, int size, Rgb *want) {
    const unsigned char *got[16];
    for (int t = 0; t < 16; t++) got[t] = picture[y + t / 4 * size + size / 2][x + t % 4 * size + size / 2];
    const int t = wrong_texel(got, want);
    if (t < 0) return 1;
    say("%s square is %d,%d,%d instead of %d,%d,%d at texel %d,%d", name,
        got[t][0], got[t][1], got[t][2], want[t][0], want[t][1], want[t][2], t % 4, t / 4);
    return 0;
}

static int expect_cell(const char *name, int column, int row, Rgb *want) {
    return expect(name, column * CELL, row * CELL, CELL / 4, want);
}

#define GPU_MEMORY_TOTAL 0x9048
#define GPU_MEMORY_AVAILABLE 0x9049

static long available_kb(void) {
    if (!has_extension("GL_NVX_gpu_memory_info")) return -1;
    GLint available = 0;
    glGetIntegerv(GPU_MEMORY_AVAILABLE, &available);
    return available > 0 ? (long)available : -1;
}

static void memory(void) {
    if (!has_extension("GL_NVX_gpu_memory_info")) {
        say("memory unknown: no GL_NVX_gpu_memory_info");
        return;
    }
    GLint total = 0, available = 0;
    glGetIntegerv(GPU_MEMORY_TOTAL, &total);
    glGetIntegerv(GPU_MEMORY_AVAILABLE, &available);
    if (available > total) available = total;
    if (total > 0 && available > 0) {
        say("memory %d MB, %d MB available", total / 1024, available / 1024);
    } else {
        say("memory unknown: %d KB, %d KB available", total, available);
    }
}

#define ATLAS 8192
#define PIECE 1024
#define MIPMAPPED 2048

static const Rgb *const PALETTE[] = { &RED, &GREEN, &BLUE, &YELLOW, &MAGENTA, &CYAN, &WHITE, &BLACK };

typedef struct { const Rgb *a, *b; int (*index)(int, int); } Block;

static Block atlas_block(int bx, int by, int level) {
    int p = (bx * 7 + by * 13 + level * 5) % 8;
    Block block = { PALETTE[p], PALETTE[(p + 3) % 8], (bx + by) % 2 ? reversed : pattern };
    if (rgb565(*block.a) < rgb565(*block.b)) {
        const Rgb *greater = block.b;
        block.b = block.a;
        block.a = greater;
    }
    return block;
}

static void encode(unsigned char *out, int bytes, int bx, int by, int level) {
    Block block = atlas_block(bx, by, level);
    if (bytes == 16) bc4_block(out, 255, 96, checkered);
    bc1_block(out + bytes - 8, *block.a, *block.b, block.index);
}

static Rgb *atlas_texels(Texels out, int bx, int by, int level) {
    Block block = atlas_block(bx, by, level);
    return bc1_texels(out, *block.a, *block.b, block.index);
}

static long taken_mb(long before, long after) {
    return before > 0 && after > 0 && before > after ? (before - after) / 1024 : -1;
}

static GLuint atlas(GLenum format, int bytes, int size, int levels, long *made, long *filled) {
    glFinish();
    long before = available_kb();
    GLuint t = texture();
    if (levels > 1) glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, levels - 1);
    for (int level = 0; level < levels; level++) {
        glTexImage2D(GL_TEXTURE_2D, level, (GLint)format, size >> level, size >> level, 0,
                     GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    }
    glFinish();
    *made = taken_mb(before, available_kb());
    int piece = PIECE < size ? PIECE : size;
    unsigned char *data = (unsigned char *)must_alloc((size_t)(piece / 4) * (size_t)(piece / 4) * (size_t)bytes);
    for (int level = 0; level < levels; level++) {
        int edge = size >> level;
        int part = piece < edge ? piece : edge;
        for (int py = 0; py < edge; py += part) {
            for (int px = 0; px < edge; px += part) {
                for (int by = 0; by < part / 4; by++) {
                    for (int bx = 0; bx < part / 4; bx++) {
                        encode(data + ((size_t)by * (size_t)(part / 4) + (size_t)bx) * (size_t)bytes,
                               bytes, px / 4 + bx, py / 4 + by, level);
                    }
                }
                glCompressedTexSubImage2D(GL_TEXTURE_2D, level, px, py, part, part, format,
                                          (part / 4) * (part / 4) * bytes, data);
            }
        }
    }
    free(data);
    glFinish();
    *filled = taken_mb(before, available_kb());
    return t;
}

static const char *FETCH_SHADER =
    "#version 330 core\n"
    "uniform sampler2D sprite;\n"
    "uniform ivec2 at;\n"
    "uniform int level;\n"
    "out vec4 fragment;\n"
    "void main() { fragment = vec4(texelFetch(sprite, at + ivec2(gl_FragCoord.xy), level).rgb, 1.0); }\n";

#define ATLASES "atlases draws=%d comesBack=%d copies=%d takes=%ld of=%ld"

static const int SPOTS[][2] = { { 0, 0 }, { 1, 0 }, { 0, 1 }, { 1023, 1023 }, { 2047, 0 }, { 0, 2047 },
                                { 2047, 2047 }, { 512, 1536 }, { 1789, 333 } };
#define SPOT_COUNT (int)(sizeof(SPOTS) / sizeof(SPOTS[0]))

static int same(const char *name, const char *how, const unsigned char *texels, int stride, Texels want, int bx,
                int by, int level) {
    const unsigned char *got[16];
    for (int t = 0; t < 16; t++) got[t] = texels + (size_t)t * (size_t)stride;
    const int t = wrong_texel(got, want);
    if (t < 0) return 1;
    say("the %s atlas %s %d,%d,%d instead of %d,%d,%d at block %d,%d of level %d", name, how,
        got[t][0], got[t][1], got[t][2], want[t][0], want[t][1], want[t][2], bx, by, level);
    return 0;
}

static int read_block(GLint at, GLint level_uniform, const char *name, int bx, int by, int level) {
    unsigned char got[16][4];
    glUniform2i(at, bx * 4, by * 4);
    glUniform1i(level_uniform, level);
    glViewport(0, 0, 4, 4);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glReadPixels(0, 0, 4, 4, GL_RGBA, GL_UNSIGNED_BYTE, got);
    Texels want;
    return same(name, "reads", got[0], 4, atlas_texels(want, bx, by, level), bx, by, level);
}

static void decode_bc1(const unsigned char *block, Texels out) {
    unsigned ends[2] = { (unsigned)(block[0] | block[1] << 8), (unsigned)(block[2] | block[3] << 8) };
    int colour[4][3];
    for (int e = 0; e < 2; e++) {
        colour[e][0] = (int)((ends[e] >> 11 & 31u) * 255u / 31u);
        colour[e][1] = (int)((ends[e] >> 5 & 63u) * 255u / 63u);
        colour[e][2] = (int)((ends[e] & 31u) * 255u / 31u);
    }
    for (int c = 0; c < 3; c++) {
        colour[2][c] = (2 * colour[0][c] + colour[1][c] + 1) / 3;
        colour[3][c] = (colour[0][c] + 2 * colour[1][c] + 1) / 3;
    }
    uint32_t idx = (uint32_t)block[4] | ((uint32_t)block[5] << 8) |
                   ((uint32_t)block[6] << 16) | ((uint32_t)block[7] << 24);
    for (int t = 0; t < 16; t++) {
        for (int c = 0; c < 3; c++) out[t][c] = (unsigned char)colour[(idx >> (2 * t)) & 3u][c];
    }
}

static int read_back(const char *name, int bytes, int size, int level) {
    if (!glGetTexLevelParameteriv || !glGetCompressedTexImage) {
        say("the %s atlas couldn't be read back (no glGetCompressedTexImage)", name);
        return 0;
    }
    int edge = size >> level;
    int blks = edge / 4;
    GLint length = 0;
    glGetTexLevelParameteriv(GL_TEXTURE_2D, level, GL_TEXTURE_COMPRESSED_IMAGE_SIZE, &length);
    if (length != blks * blks * bytes) {
        say("the %s atlas comes back as %d bytes, not %d", name, length, blks * blks * bytes);
        return 0;
    }
    unsigned char *data = (unsigned char *)must_alloc((size_t)length);
    glGetCompressedTexImage(GL_TEXTURE_2D, level, data);
    int right = (glGetError() == GL_NO_ERROR);
    if (!right) say("the %s atlas couldn't be read back", name);
    for (int s = 0; right && s < SPOT_COUNT; s++) {
        int bx = SPOTS[s][0] % blks;
        int by = SPOTS[s][1] % blks;
        Texels got, want;
        decode_bc1(data + ((size_t)by * (size_t)blks + (size_t)bx) * (size_t)bytes + (size_t)(bytes - 8), got);
        right = same(name, "comes back", got[0], 3, atlas_texels(want, bx, by, level), bx, by, level);
    }
    free(data);
    return right;
}

#define FORMATS "formats Vulkan %u.%u (%s): BC %s, ETC2 %s, EAC %s, ASTC %s"

static const char *samples(PFN_vkGetPhysicalDeviceFormatProperties get, VkPhysicalDevice physical,
                           const VkFormat *fmts, int count) {
    int sampled = 0;
    for (int i = 0; i < count; i++) {
        VkFormatProperties properties;
        memset(&properties, 0, sizeof(properties));
        get(physical, fmts[i], &properties);
        sampled += (properties.optimalTilingFeatures & VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT) != 0;
    }
    return sampled == count ? "yes" : sampled ? "some" : "no";
}

static void formats(void) {
    void *loader = dlopen("libmjlvlk.so", RTLD_NOLOAD | RTLD_NOW);
#ifdef FA_HAS_MOJOEXEC
    if (!loader) loader = mojoexec_acq_vulkan_handle();
#endif
    if (!loader) loader = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!loader) loader = dlopen("libvulkan.so.1", RTLD_NOW | RTLD_LOCAL);
    PFN_vkGetInstanceProcAddr proc =
        loader ? (PFN_vkGetInstanceProcAddr)dlsym(loader, "vkGetInstanceProcAddr") : NULL;
    PFN_vkCreateInstance create = proc ? (PFN_vkCreateInstance)proc(NULL, "vkCreateInstance") : NULL;
    const VkApplicationInfo application = {
        .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO,
        .pApplicationName = "fa-drivercheck",
        .applicationVersion = 1,
        .apiVersion = VK_API_VERSION_1_1,
    };
    const VkInstanceCreateInfo info = {
        .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
        .pApplicationInfo = &application,
    };
    VkInstance instance = VK_NULL_HANDLE;
    VkPhysicalDevice physical = VK_NULL_HANDLE;
    uint32_t count = 1;
    if (!create || create(&info, NULL, &instance) != VK_SUCCESS || !instance) {
        say("formats unknown: no Vulkan instance");
        return;
    }
    PFN_vkEnumeratePhysicalDevices enumerate =
        (PFN_vkEnumeratePhysicalDevices)proc(instance, "vkEnumeratePhysicalDevices");
    PFN_vkGetPhysicalDeviceProperties properties =
        (PFN_vkGetPhysicalDeviceProperties)proc(instance, "vkGetPhysicalDeviceProperties");
    PFN_vkGetPhysicalDeviceFormatProperties format =
        (PFN_vkGetPhysicalDeviceFormatProperties)proc(instance, "vkGetPhysicalDeviceFormatProperties");
    PFN_vkDestroyInstance destroy = (PFN_vkDestroyInstance)proc(instance, "vkDestroyInstance");
    VkResult result = enumerate ? enumerate(instance, &count, &physical) : VK_ERROR_INITIALIZATION_FAILED;
    if ((result != VK_SUCCESS && result != VK_INCOMPLETE) || !physical || !properties || !format) {
        say("formats unknown: no Vulkan device");
    } else {
        VkPhysicalDeviceProperties device;
        properties(physical, &device);
        static const VkFormat bc[] = { VK_FORMAT_BC1_RGBA_UNORM_BLOCK, VK_FORMAT_BC3_UNORM_BLOCK,
                                       VK_FORMAT_BC4_UNORM_BLOCK, VK_FORMAT_BC5_UNORM_BLOCK },
                              etc2[] = { VK_FORMAT_ETC2_R8G8B8A8_UNORM_BLOCK },
                              eac[] = { VK_FORMAT_EAC_R11_UNORM_BLOCK, VK_FORMAT_EAC_R11G11_UNORM_BLOCK },
                              astc[] = { VK_FORMAT_ASTC_4x4_UNORM_BLOCK };
        say(FORMATS, VK_API_VERSION_MAJOR(device.apiVersion), VK_API_VERSION_MINOR(device.apiVersion),
            device.deviceName, samples(format, physical, bc, 4), samples(format, physical, etc2, 1),
            samples(format, physical, eac, 2), samples(format, physical, astc, 1));
    }
    if (destroy) destroy(instance, NULL);
}

static int copies(GLint at, GLint level) {
    if (!has_extension("GL_ARB_copy_image") || !glCopyImageSubData) {
        say("no ARB_copy_image: blocks can't be copied in");
        return 0;
    }
    struct { const char *name; GLenum format, integers, layout; int bytes; } kinds[] = {
        { "copied BC3", GL_COMPRESSED_RGBA_S3TC_DXT5_EXT, GL_RGBA32UI, GL_RGBA_INTEGER, 16 },
        { "copied BC1", GL_COMPRESSED_RGB_S3TC_DXT1_EXT, GL_RG32UI, GL_RG_INTEGER, 8 },
    };
    int right = 1;
    for (size_t k = 0; k < sizeof(kinds) / sizeof(kinds[0]); k++) {
        unsigned char blocks[16 * 16];
        for (int b = 0; b < 16; b++) encode(blocks + b * kinds[k].bytes, kinds[k].bytes, b % 4, b / 4, 0);
        while (glGetError() != GL_NO_ERROR) {}
        GLuint source = texture();
        glTexImage2D(GL_TEXTURE_2D, 0, (GLint)kinds[k].integers, 4, 4, 0, kinds[k].layout, GL_UNSIGNED_INT, blocks);
        GLuint target = texture();
        glTexImage2D(GL_TEXTURE_2D, 0, (GLint)kinds[k].format, 16, 16, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
        glCopyImageSubData(source, GL_TEXTURE_2D, 0, 0, 0, 0, target, GL_TEXTURE_2D, 0, 0, 0, 0, 4, 4, 1);
        GLenum error = glGetError();
        if (error != GL_NO_ERROR) {
            say("copying %s blocks in failed with 0x%x", kinds[k].name, error);
            right = 0;
        }
        for (int b = 0; right && b < 16; b++) right = read_block(at, level, kinds[k].name, b % 4, b / 4, 0);
        glDeleteTextures(1, &source);
        glDeleteTextures(1, &target);
    }
    return right;
}

static int textures(void) {
    if (!has_extension("GL_EXT_texture_compression_s3tc")) {
        say("no S3TC: the game's atlases can't be made");
        return 1;
    }
    GLuint fetch = program(VERTEX_SHADER, FETCH_SHADER);
    if (!fetch) {
        say("the shaders didn't compile");
        return 2;
    }
    glUseProgram(fetch);
    GLint at = glGetUniformLocation(fetch, "at");
    GLint level = glGetUniformLocation(fetch, "level");
    static const float strip[] = { -1, -1, 1, -1, -1, 1, 1, 1 };
    glBindVertexArray(square(strip, 4, 2));

    struct { const char *name; GLenum format; int bytes, size, levels; } atlases[] = {
        { "BC3", GL_COMPRESSED_RGBA_S3TC_DXT5_EXT, 16, ATLAS, 1 },
        { "BC1", GL_COMPRESSED_RGB_S3TC_DXT1_EXT, 8, ATLAS, 1 },
        { "mipmapped BC3", GL_COMPRESSED_RGBA_S3TC_DXT5_EXT, 16, MIPMAPPED, 2 },
    };
    int draws = 1, comes_back = 1;
    long takes = -1;
    for (size_t i = 0; i < sizeof(atlases) / sizeof(atlases[0]); i++) {
        long made = -1, filled = -1;
        GLuint t = atlas(atlases[i].format, atlases[i].bytes, atlases[i].size, atlases[i].levels, &made, &filled);
        if (glGetError() == GL_OUT_OF_MEMORY) {
            say("no memory for the %s atlas", atlases[i].name);
            glDeleteTextures(1, &t);
            draws = 0;
            break;
        }
        long compressed_mb = ((long)(atlases[i].size / 4) * (atlases[i].size / 4) * atlases[i].bytes) >> 20;
        say("the %s atlas takes %ld MB made, %ld MB filled; %ld MB compressed",
            atlases[i].name, made, filled, compressed_mb);
        if (i == 0) takes = made > 0 ? made : filled;
        for (int l = 0; l < atlases[i].levels; l++) {
            int blks = (atlases[i].size >> l) / 4;
            for (int s = 0; s < SPOT_COUNT; s++) {
                draws &= read_block(at, level, atlases[i].name, SPOTS[s][0] % blks, SPOTS[s][1] % blks, l);
            }
            comes_back &= read_back(atlases[i].name, atlases[i].bytes, atlases[i].size, l);
        }
        glDeleteTextures(1, &t);
        glFinish();
    }
    int copied = copies(at, level);
    say("the atlases %s, %s; blocks copied in read %s",
        draws ? "read right" : "read wrong",
        comes_back ? "come back right" : "come back wrong",
        copied ? "right" : "wrong");
    say(ATLASES, draws, comes_back, copied, takes, ((long)ATLAS / 4 * (ATLAS / 4) * 16) >> 20);
    return 0;
}

static int make_target(void) {
    GLuint target = texture(), depth, framebuffer;
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, WIDTH, HEIGHT, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    glGenRenderbuffers(1, &depth);
    glBindRenderbuffer(GL_RENDERBUFFER, depth);
    glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH24_STENCIL8, WIDTH, HEIGHT);
    glGenFramebuffers(1, &framebuffer);
    glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, target, 0);
    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_RENDERBUFFER, depth);
    return glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
}

typedef struct { int s3tc, rgtc, instanced; } Drawn;

static int draw_instanced(GLuint packed) {
    GLuint instanced = program(INSTANCED_VERTEX_SHADER, INSTANCED_FRAGMENT_SHADER);
    if (!instanced) return 0;
    static const float per_instance[] = { -0.5f, 1, 1, 0, 0.5f, 0, 1, 1 };
    glUseProgram(instanced);
    glBindVertexArray(packed);
    GLuint instances;
    glGenBuffers(1, &instances);
    glBindBuffer(GL_ARRAY_BUFFER, instances);
    glBufferData(GL_ARRAY_BUFFER, (GLsizeiptr)sizeof(per_instance), per_instance, GL_STATIC_DRAW);
    glVertexAttribPointer(1, 1, GL_FLOAT, GL_FALSE, 4 * (GLsizei)sizeof(float), NULL);
    glVertexAttribPointer(2, 3, GL_FLOAT, GL_FALSE, 4 * (GLsizei)sizeof(float), (void *)sizeof(float));
    glVertexAttribDivisor(1, 1);
    glVertexAttribDivisor(2, 1);
    glEnableVertexAttribArray(1);
    glEnableVertexAttribArray(2);
    glDrawArraysInstanced(GL_TRIANGLES, 0, 6, 2);
    return 1;
}

static int draw_cells(Drawn *drawn, int gles_mode) {
    GLuint cells = program(VERTEX_SHADER, FRAGMENT_SHADER);
    if (!cells) return 0;
    glUseProgram(cells);
    GLint color = glGetUniformLocation(cells, "color");
    GLint textured = glGetUniformLocation(cells, "textured");

    static const float strip[] = { -1, -1, 0, 0, 1, -1, 0, 0, -1, 1, 0, 0, 1, 1, 0, 0 };
    static const float triangles[] = { -1, -1, 1, -1, -1, 1, -1, 1, 1, -1, 1, 1 };
    GLuint padded = square(strip, 4, 4);
    GLuint packed = square(triangles, 6, 2);

    static const unsigned char blue_texels[] = { 0, 0, 255, 255, 0, 0, 255, 255, 0, 0, 255, 255, 0, 0, 255, 255 };
    GLuint sprite = texture();
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE, blue_texels);

    unsigned char bc1[8], bc3[16], bc4[8], bc5[16], corner[8], opposite[8], small[8];
    bc1_block(bc1, YELLOW, BLUE, pattern);
    bc4_block(bc3, 255, 96, checkered);
    bc1_block(bc3 + 8, MAGENTA, GREEN, pattern);
    bc4_block(bc4, 192, 64, pattern);
    bc4_block(bc5, 192, 64, pattern);
    bc4_block(bc5 + 8, 64, 192, reversed);
    bc1_block(corner, WHITE, BLACK, pattern);
    bc1_block(opposite, RED, CYAN, reversed);
    bc1_block(small, RED, GREEN, pattern);
    const char *gl_ver = (const char *)glGetString(GL_VERSION);
    int is_ltw = gl_ver && strstr(gl_ver, "OpenLTW") != NULL;
    int s3tc = has_extension("GL_EXT_texture_compression_s3tc");
    int rgtc = (!gles_mode && !is_ltw) ||
               has_extension("GL_EXT_texture_compression_rgtc") ||
               has_extension("GL_ARB_texture_compression_rgtc");
    GLuint mipmapped_texture = s3tc ? mipmapped(corner, opposite, small) : 0;
    GLuint bc1_texture = s3tc ? compressed(GL_COMPRESSED_RGB_S3TC_DXT1_EXT, bc1, sizeof(bc1)) : 0;
    GLuint bc3_texture = s3tc ? compressed(GL_COMPRESSED_RGBA_S3TC_DXT5_EXT, bc3, sizeof(bc3)) : 0;
    GLuint bc4_texture = rgtc ? compressed(GL_COMPRESSED_RED_RGTC1, bc4, sizeof(bc4)) : 0;
    GLuint bc5_texture = rgtc ? compressed(GL_COMPRESSED_RG_RGTC2, bc5, sizeof(bc5)) : 0;
    if (!s3tc) say("no S3TC, so no BC1, BC3 and mipmapped squares");
    if (!rgtc) say("no RGTC, so no BC4 and BC5 squares");

    glViewport(0, 0, WIDTH, HEIGHT);
    glClearColor(GREY / 255.0f, GREY / 255.0f, GREY / 255.0f, 1);
    if (glClearDepth) glClearDepth(1.0);
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);

    viewport(0, 0);
    glBindVertexArray(padded);
    glUniform1f(textured, 0);
    glUniform4f(color, 1, 0, 0, 1);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);

    viewport(1, 0);
    glEnable(GL_CULL_FACE);
    glCullFace(GL_BACK);
    glFrontFace(GL_CCW);
    glEnable(GL_DEPTH_TEST);
    glDepthFunc(GL_LESS);
    glBindVertexArray(packed);
    glUniform4f(color, 0, 1, 0, 1);
    glDrawArrays(GL_TRIANGLES, 0, 6);

    glDisable(GL_CULL_FACE);
    glDisable(GL_DEPTH_TEST);
    viewport(0, 1);
    glEnable(GL_SCISSOR_TEST);
    glScissor(0, CELL, CELL, CELL);
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    glBindVertexArray(padded);
    glBindTexture(GL_TEXTURE_2D, sprite);
    glUniform1f(textured, 1);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glDisable(GL_SCISSOR_TEST);

    viewport(0, 2);
    glDisable(GL_BLEND);
    glUniform1f(textured, 0);
    glUniform4f(color, 1, 0, 0, 1);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glEnable(GL_BLEND);
    glBlendFunc(GL_ZERO, GL_ONE_MINUS_SRC_ALPHA);
    glUniform4f(color, 0, 1, 0, 0.25f);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);

    viewport(1, 2);
    glDisable(GL_BLEND);
    glUniform4f(color, 1, 0.5f, 1, 1);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glEnable(GL_BLEND);
    glBlendFunc(GL_DST_COLOR, GL_ZERO);
    glUniform4f(color, 0.5f, 0.5f, 1, 1);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);

    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    glUniform1f(textured, 1);
    const GLuint compressed_squares[] = { bc1_texture, bc3_texture, bc4_texture, bc5_texture };
    for (int i = 0; i < 4; i++) {
        if (!compressed_squares[i]) continue;
        viewport(2 + i % 2, i / 2);
        glBindTexture(GL_TEXTURE_2D, compressed_squares[i]);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }
    if (mipmapped_texture) {
        glBindTexture(GL_TEXTURE_2D, mipmapped_texture);
        viewport(2, 2);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glViewport(3 * CELL, 2 * CELL, 4, 4);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }
    glDisable(GL_BLEND);

    viewport(4, 0);
    *drawn = (Drawn){ .s3tc = s3tc, .rgtc = rgtc, .instanced = draw_instanced(packed) };
    return 1;
}

static int check_cells(const Drawn *drawn) {
    glReadPixels(0, 0, WIDTH, HEIGHT, GL_RGBA, GL_UNSIGNED_BYTE, picture);
    static const Rgb grey = { GREY, GREY, GREY }, kept = { 191, 0, 0 }, multiplied = { 128, 64, 255 };
    Texels want;
    int right = expect_cell("the red", 0, 0, plain(want, RED));
    right &= expect_cell("the green", 1, 0, plain(want, GREEN));
    right &= expect_cell("the textured", 0, 1, plain(want, BLUE));
    right &= expect_cell("the cleared", 1, 1, plain(want, grey));
    right &= expect_cell("the darkened", 0, 2, plain(want, kept));
    right &= expect_cell("the multiplied", 1, 2, plain(want, multiplied));
    if (drawn->instanced) {
        for (int t = 0; t < 16; t++) memcpy(want[t], t % 4 < 2 ? YELLOW : CYAN, 3);
        right &= expect_cell("the instanced", 4, 0, want);
    } else {
        say("the instanced square's shaders didn't compile");
        right = 0;
    }
    if (drawn->s3tc) {
        right &= expect_cell("the BC1", 2, 0, bc1_texels(want, YELLOW, BLUE, pattern));
        bc1_texels(want, MAGENTA, GREEN, pattern);
        for (int t = 0; t < 16; t++) {
            int alpha = on_line(255, 96, checkered(t % 4, t / 4), 7);
            for (int c = 0; c < 3; c++) want[t][c] = (unsigned char)((want[t][c] * alpha + GREY * (255 - alpha) + 127) / 255);
        }
        right &= expect_cell("the BC3", 3, 0, want);
        right &= expect("the mipmapped", 2 * CELL, 2 * CELL, CELL / 8, bc1_texels(want, WHITE, BLACK, pattern));
        right &= expect("the mipmapped", 2 * CELL + CELL / 2, 2 * CELL + CELL / 2, CELL / 8,
                        bc1_texels(want, RED, CYAN, reversed));
        right &= expect("the second mipmap level's", 3 * CELL, 2 * CELL, 1, bc1_texels(want, RED, GREEN, pattern));
    }
    if (drawn->rgtc) {
        plain(want, BLACK);
        channel(want, 0, 192, 64, 7, pattern);
        right &= expect_cell("the BC4", 2, 1, want);
        channel(want, 1, 64, 192, 5, reversed);
        right &= expect_cell("the BC5", 3, 1, want);
    }
    return right;
}

#define UPLOAD_ATLAS 4096
#define UPLOAD_PIECE 64

static int uploads(void) {
    const int pieces = UPLOAD_ATLAS / UPLOAD_PIECE;
    GLuint t = texture();
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, UPLOAD_ATLAS, UPLOAD_ATLAS, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    glFinish();
    static unsigned char piece[UPLOAD_PIECE * UPLOAD_PIECE][4];
    for (int py = 0; py < pieces; py++) {
        for (int px = 0; px < pieces; px++) {
            for (int i = 0; i < UPLOAD_PIECE * UPLOAD_PIECE; i++) {
                piece[i][0] = (unsigned char)(px * 4);
                piece[i][1] = (unsigned char)(py * 4);
                piece[i][2] = 200;
                piece[i][3] = 255;
            }
            glTexSubImage2D(GL_TEXTURE_2D, 0, px * UPLOAD_PIECE, py * UPLOAD_PIECE,
                            UPLOAD_PIECE, UPLOAD_PIECE, GL_RGBA, GL_UNSIGNED_BYTE, piece);
        }
    }
    GLuint framebuffer;
    glGenFramebuffers(1, &framebuffer);
    glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, t, 0);
    int right = (glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE);
    for (int s = 0; s < SPOT_COUNT && right; s++) {
        const int px = SPOTS[s][0] % pieces;
        const int py = SPOTS[s][1] % pieces;
        unsigned char got[4];
        glReadPixels(px * UPLOAD_PIECE + 5, py * UPLOAD_PIECE + 7, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, got);
        if (got[0] != px * 4 || got[1] != py * 4 || got[2] != 200) {
            say("uploads: piece %d,%d reads %d,%d,%d", px, py, got[0], got[1], got[2]);
            right = 0;
        }
    }
    if (glGetError() != GL_NO_ERROR) right = 0;
    glDeleteFramebuffers(1, &framebuffer);
    glDeleteTextures(1, &t);
    say("uploads: %d pieces %s", pieces * pieces, right ? "read right" : "read wrong");
    return !right;
}


static int has_vk_ext(const VkExtensionProperties *exts, uint32_t count, const char *name) {
    for (uint32_t i = 0; i < count; i++) {
        if (strcmp(exts[i].extensionName, name) == 0) return 1;
    }
    return 0;
}

static int probe_zink_vk_caps(fa_zink_vk_caps_t *out) {
    memset(out, 0, sizeof(*out));
    void *loader = dlopen("libmjlvlk.so", RTLD_NOLOAD | RTLD_NOW);
#ifdef FA_HAS_MOJOEXEC
    if (!loader) loader = mojoexec_acq_vulkan_handle();
#endif
    if (!loader) loader = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!loader) loader = dlopen("libvulkan.so.1", RTLD_NOW | RTLD_LOCAL);
    PFN_vkGetInstanceProcAddr proc =
        loader ? (PFN_vkGetInstanceProcAddr)dlsym(loader, "vkGetInstanceProcAddr") : NULL;
    PFN_vkCreateInstance create = proc ? (PFN_vkCreateInstance)proc(NULL, "vkCreateInstance") : NULL;
    if (!create) return 0;

    uint32_t loader_api = VK_API_VERSION_1_1;
    PFN_vkEnumerateInstanceVersion enum_ver =
        (PFN_vkEnumerateInstanceVersion)proc(NULL, "vkEnumerateInstanceVersion");
    if (enum_ver) {
        uint32_t v = 0;
        if (enum_ver(&v) == VK_SUCCESS && v >= VK_API_VERSION_1_1) {
            loader_api = v;
        }
    }

    const VkApplicationInfo application = {
        .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO,
        .pApplicationName = "fa-drivercheck",
        .applicationVersion = 1,
        .apiVersion = loader_api,
    };
    const VkInstanceCreateInfo info = {
        .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
        .pApplicationInfo = &application,
    };
    VkInstance instance = VK_NULL_HANDLE;
    if (create(&info, NULL, &instance) != VK_SUCCESS || !instance) return 0;

    PFN_vkEnumeratePhysicalDevices enumerate =
        (PFN_vkEnumeratePhysicalDevices)proc(instance, "vkEnumeratePhysicalDevices");
    PFN_vkGetPhysicalDeviceProperties get_props =
        (PFN_vkGetPhysicalDeviceProperties)proc(instance, "vkGetPhysicalDeviceProperties");
    PFN_vkEnumerateDeviceExtensionProperties enum_exts =
        (PFN_vkEnumerateDeviceExtensionProperties)proc(instance, "vkEnumerateDeviceExtensionProperties");
    PFN_vkGetPhysicalDeviceFeatures2 get_feats2 =
        (PFN_vkGetPhysicalDeviceFeatures2)proc(instance, "vkGetPhysicalDeviceFeatures2");
    if (!get_feats2) {
        get_feats2 = (PFN_vkGetPhysicalDeviceFeatures2)proc(instance, "vkGetPhysicalDeviceFeatures2KHR");
    }
    PFN_vkDestroyInstance destroy = (PFN_vkDestroyInstance)proc(instance, "vkDestroyInstance");

    VkPhysicalDevice physical = VK_NULL_HANDLE;
    uint32_t dev_count = 1;
    VkResult res = enumerate ? enumerate(instance, &dev_count, &physical) : VK_ERROR_INITIALIZATION_FAILED;
    if ((res != VK_SUCCESS && res != VK_INCOMPLETE) || !physical || !get_props || !enum_exts) {
        if (destroy) destroy(instance, NULL);
        return 0;
    }

    VkPhysicalDeviceProperties props;
    memset(&props, 0, sizeof(props));
    get_props(physical, &props);

    out->probed = true;
    out->api_version = props.apiVersion;
    snprintf(out->device_name, sizeof(out->device_name), "%s", props.deviceName);

    uint32_t ext_count = 0;
    VkExtensionProperties *exts = NULL;
    if (enum_exts(physical, NULL, &ext_count, NULL) == VK_SUCCESS && ext_count > 0) {
        exts = (VkExtensionProperties *)calloc(ext_count, sizeof(*exts));
        if (exts && enum_exts(physical, NULL, &ext_count, exts) != VK_SUCCESS) {
            free(exts);
            exts = NULL;
            ext_count = 0;
        }
    }

    const int ext_m1 = exts && has_vk_ext(exts, ext_count, "VK_KHR_maintenance1");
    const int ext_m5 = exts && has_vk_ext(exts, ext_count, "VK_KHR_maintenance5");
    const int ext_rp2 = exts && has_vk_ext(exts, ext_count, "VK_KHR_create_renderpass2");
    const int ext_dr = exts && has_vk_ext(exts, ext_count, "VK_KHR_dynamic_rendering");
    const int ext_tmpl = exts && has_vk_ext(exts, ext_count, "VK_KHR_descriptor_update_template");
    const int ext_tl = exts && has_vk_ext(exts, ext_count, "VK_KHR_timeline_semaphore");
    const int ext_rb2 = exts && (has_vk_ext(exts, ext_count, "VK_EXT_robustness2") ||
                                 has_vk_ext(exts, ext_count, "VK_KHR_robustness2"));

    const uint32_t vk_1_4 = (1u << 22) | (4u << 12);
    out->has_maintenance1 = ext_m1 || props.apiVersion >= VK_API_VERSION_1_1;
    out->has_create_renderpass2 = ext_rp2 || props.apiVersion >= VK_API_VERSION_1_2;
    out->has_descriptor_template = ext_tmpl || props.apiVersion >= VK_API_VERSION_1_1;

    if (get_feats2) {
        VkPhysicalDeviceFeatures2 feats2;
        memset(&feats2, 0, sizeof(feats2));
        feats2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2;

        VkPhysicalDeviceTimelineSemaphoreFeatures tl_feats;
        memset(&tl_feats, 0, sizeof(tl_feats));
        tl_feats.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_TIMELINE_SEMAPHORE_FEATURES;

        VkPhysicalDeviceDynamicRenderingFeatures dr_feats;
        memset(&dr_feats, 0, sizeof(dr_feats));
        dr_feats.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DYNAMIC_RENDERING_FEATURES;

#ifdef VK_KHR_maintenance5
        VkPhysicalDeviceMaintenance5FeaturesKHR m5_feats;
        memset(&m5_feats, 0, sizeof(m5_feats));
        m5_feats.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_MAINTENANCE_5_FEATURES_KHR;
#endif

#ifdef VK_EXT_robustness2
        VkPhysicalDeviceRobustness2FeaturesEXT rb2_feats;
        memset(&rb2_feats, 0, sizeof(rb2_feats));
        rb2_feats.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_ROBUSTNESS_2_FEATURES_EXT;
#endif

        if (ext_tl || props.apiVersion >= VK_API_VERSION_1_2) {
            tl_feats.pNext = feats2.pNext;
            feats2.pNext = &tl_feats;
        }
        if (ext_dr || props.apiVersion >= VK_API_VERSION_1_3) {
            dr_feats.pNext = feats2.pNext;
            feats2.pNext = &dr_feats;
        }
#ifdef VK_KHR_maintenance5
        if (ext_m5) {
            m5_feats.pNext = feats2.pNext;
            feats2.pNext = &m5_feats;
        }
#endif
#ifdef VK_EXT_robustness2
        if (ext_rb2) {
            rb2_feats.pNext = feats2.pNext;
            feats2.pNext = &rb2_feats;
        }
#endif

        get_feats2(physical, &feats2);
        out->has_timeline_semaphore = (ext_tl || props.apiVersion >= VK_API_VERSION_1_2) &&
                                      tl_feats.timelineSemaphore == VK_TRUE;
        out->has_dynamic_rendering = (ext_dr || props.apiVersion >= VK_API_VERSION_1_3) &&
                                     dr_feats.dynamicRendering == VK_TRUE;
#ifdef VK_KHR_maintenance5
        out->has_maintenance5 = (props.apiVersion >= vk_1_4) || (ext_m5 && m5_feats.maintenance5 == VK_TRUE);
#else
        out->has_maintenance5 = (props.apiVersion >= vk_1_4) || (ext_m5 != 0);
#endif
#ifdef VK_EXT_robustness2
        out->has_null_descriptor = ext_rb2 && rb2_feats.nullDescriptor == VK_TRUE;
#else
        out->has_null_descriptor = ext_rb2 != 0;
#endif
    } else {
        out->has_timeline_semaphore = ext_tl || props.apiVersion >= VK_API_VERSION_1_2;
        out->has_dynamic_rendering = ext_dr || props.apiVersion >= VK_API_VERSION_1_3;
        out->has_maintenance5 = (props.apiVersion >= vk_1_4) || (ext_m5 != 0);
        out->has_null_descriptor = ext_rb2 != 0;
    }

    free(exts);
    if (destroy) destroy(instance, NULL);
    return 1;
}

static int run_zink_preflight(int explicit_probe) {
    fa_mojoexec_preload_vulkan_if_requested();
    fa_zink_vk_caps_t caps;
    if (!probe_zink_vk_caps(&caps)) {
        say("zink gated off: no Vulkan physical device available");
        return 2;
    }
    const char *layers = getenv("VK_INSTANCE_LAYERS");
    const bool has_tl_layer = layers && strstr(layers, "VK_LAYER_KHRONOS_timeline_semaphore") != NULL;
    fa_gate_result_t res = fa_zink_check_vk_caps(&caps, explicit_probe ? true : has_tl_layer);
    if (res.status == FA_GATE_REJECT) {
        say("zink gated off: %s", res.reason);
        return 2;
    }
    if (res.status == FA_GATE_WARN) {
        say("zink warning: %s", res.reason);
    } else if (explicit_probe) {
        say("zink probe ok: Vulkan %u.%u (%s) meets Mesa 26.3 baseline",
            VK_API_VERSION_MAJOR(caps.api_version),
            VK_API_VERSION_MINOR(caps.api_version),
            caps.device_name);
    }
    return 0;
}

int main(int argc, char **argv) {
    on_crash("drivercheck");
    if (argc > 1 && !strcmp(argv[1], "zink-probe")) {
        return fa_exit_clean(run_zink_preflight(1));
    }
    const char *drv = getenv("MESA_LOADER_DRIVER_OVERRIDE");
    const char *gles = getenv("FA_GLES_CONTEXT");
    if (drv && !strcmp(drv, "zink") && (!gles || !gles[0] || !strcmp(gles, "0"))) {
        if (run_zink_preflight(0) != 0) return fa_exit_clean(2);
    }
    FaEglHost host;
    if (!fa_egl_open(&host, WIDTH, HEIGHT)) return fa_exit_clean(2);
    const GLubyte *renderer = glGetString(GL_RENDERER);
    say("%s", renderer ? (const char *)renderer : "(null)");
    if (!make_target()) {
        say("the offscreen picture couldn't be made");
        fa_egl_close(&host);
        return fa_exit_clean(2);
    }
    memory();
    if (argc > 1 && !strcmp(argv[1], "uploads")) {
        int result = uploads();
        fa_egl_close(&host);
        return fa_exit_clean(result);
    }
    if (argc > 1 && !strcmp(argv[1], "textures")) {
        int result = textures();
        fa_egl_close(&host);
        formats();
        return fa_exit_clean(result);
    }
    Drawn drawn;
    if (!draw_cells(&drawn, host.gles_mode)) {
        say("the shaders didn't compile");
        fa_egl_close(&host);
        return fa_exit_clean(2);
    }
    int right = check_cells(&drawn);
    say("%s", right ? "the picture is right" : "the picture is wrong");
    fa_egl_close(&host);
    return fa_exit_clean(right ? 0 : 1);
}
