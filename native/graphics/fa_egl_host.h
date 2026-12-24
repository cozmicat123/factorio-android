/*
 * Native Android EGL + mojoexec host and dynamic GL 3.3 / GLES3 function loader
 * for fa-drivercheck and fa-speedtest (zero X11, zero GLX, zero libhybris).
 *
 * Environment variables:
 *   FA_EGL_LIBRARY       - EGL library to open (e.g. libEGL_mesa.so, libltw.so, libfactorio_gl_layer.so)
 *   FA_GLES_CONTEXT      - "1" to request an OpenGL ES 3 context (LTW); default "0" (Desktop OpenGL 3.3 Core)
 *   FA_NATIVE_LIB_DIR    - Directory containing libmojoexec.so / liblinkerhook.so / libfopenhook.so
 *   FA_VULKAN_DRIVER_LIB - Custom Vulkan driver .so filename (e.g. vulkan.adreno.so) for mojoexec preload
 *   FA_VULKAN_DRIVER_DIR - Directory containing extracted AdrenoTools custom Vulkan driver .so files
 *   FA_QGL_CONFIG        - Optional qgl_config.txt path for Qualcomm proprietary custom Vulkan drivers
 */
#ifndef FACTORIO_ANDROID_EGL_HOST_H
#define FACTORIO_ANDROID_EGL_HOST_H

#define GL_GLEXT_PROTOTYPES
#include <SDL3/SDL_egl.h>
#include <SDL3/SDL_opengl.h>
#include <dlfcn.h>
#include <stdarg.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#ifdef FA_HAS_MOJOEXEC
#include <jni.h>
#if defined(__clang__)
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wstrict-prototypes"
#endif
#include <mojoexec.h>
#if defined(__clang__)
#pragma clang diagnostic pop
#endif
#endif

#include "fa_crash.h"

__attribute__((format(printf, 1, 2))) static void say(const char *format, ...) {
    va_list args;
    va_start(args, format);
    printf("%s: ", fa_crash_program);
    vprintf(format, args);
    putchar('\n');
    va_end(args);
}

static void *must_alloc(size_t size) {
    void *memory = malloc(size ? size : 1);
    if (!memory) {
        say("out of memory");
        exit(2);
    }
    return memory;
}

/* Dynamic GL function table resolved via eglGetProcAddress (supports Mesa, LTW, and libfactorio_gl_layer.so) */
#define FA_GL_REQUIRED(X) \
    X(glGetString) X(glGetStringi) X(glGetIntegerv) X(glGetError) \
    X(glCreateShader) X(glShaderSource) X(glCompileShader) X(glGetShaderiv) X(glDeleteShader) \
    X(glCreateProgram) X(glAttachShader) X(glLinkProgram) X(glGetProgramiv) X(glUseProgram) \
    X(glGetUniformLocation) X(glGenVertexArrays) X(glBindVertexArray) \
    X(glGenBuffers) X(glBindBuffer) X(glBufferData) X(glBufferSubData) \
    X(glVertexAttribPointer) X(glEnableVertexAttribArray) X(glVertexAttribDivisor) \
    X(glGenTextures) X(glBindTexture) X(glDeleteTextures) X(glTexParameteri) \
    X(glTexImage2D) X(glTexSubImage2D) X(glCompressedTexImage2D) X(glCompressedTexSubImage2D) \
    X(glGenerateMipmap) X(glGenRenderbuffers) X(glBindRenderbuffer) X(glRenderbufferStorage) \
    X(glGenFramebuffers) X(glBindFramebuffer) X(glDeleteFramebuffers) \
    X(glFramebufferTexture2D) X(glFramebufferRenderbuffer) X(glCheckFramebufferStatus) \
    X(glViewport) X(glClearColor) X(glClear) X(glEnable) X(glDisable) \
    X(glCullFace) X(glFrontFace) X(glDepthFunc) X(glScissor) X(glBlendFunc) \
    X(glUniform1f) X(glUniform1i) X(glUniform2i) X(glUniform4f) \
    X(glDrawArrays) X(glDrawArraysInstanced) X(glDrawElements) \
    X(glReadPixels) X(glFlush) X(glFinish)

#define FA_GL_OPTIONAL(X) \
    X(glClearDepth) X(glGetTexLevelParameteriv) X(glGetCompressedTexImage) X(glCopyImageSubData) \
    X(glBlitFramebuffer) X(glFenceSync) X(glClientWaitSync) X(glDeleteSync)

#define FA_TYPE_GL(name) typedef __typeof__(name) *fa_pfn_##name;
#define FA_DECL_GL(name) static fa_pfn_##name p_##name;
FA_GL_REQUIRED(FA_TYPE_GL)
FA_GL_OPTIONAL(FA_TYPE_GL)
FA_GL_REQUIRED(FA_DECL_GL)
FA_GL_OPTIONAL(FA_DECL_GL)
#undef FA_TYPE_GL
#undef FA_DECL_GL

#define glGetString p_glGetString
#define glGetStringi p_glGetStringi
#define glGetIntegerv p_glGetIntegerv
#define glGetError p_glGetError
#define glCreateShader p_glCreateShader
#define glShaderSource p_glShaderSource
#define glCompileShader p_glCompileShader
#define glGetShaderiv p_glGetShaderiv
#define glDeleteShader p_glDeleteShader
#define glCreateProgram p_glCreateProgram
#define glAttachShader p_glAttachShader
#define glLinkProgram p_glLinkProgram
#define glGetProgramiv p_glGetProgramiv
#define glUseProgram p_glUseProgram
#define glGetUniformLocation p_glGetUniformLocation
#define glGenVertexArrays p_glGenVertexArrays
#define glBindVertexArray p_glBindVertexArray
#define glGenBuffers p_glGenBuffers
#define glBindBuffer p_glBindBuffer
#define glBufferData p_glBufferData
#define glBufferSubData p_glBufferSubData
#define glVertexAttribPointer p_glVertexAttribPointer
#define glEnableVertexAttribArray p_glEnableVertexAttribArray
#define glVertexAttribDivisor p_glVertexAttribDivisor
#define glGenTextures p_glGenTextures
#define glBindTexture p_glBindTexture
#define glDeleteTextures p_glDeleteTextures
#define glTexParameteri p_glTexParameteri
#define glTexImage2D p_glTexImage2D
#define glTexSubImage2D p_glTexSubImage2D
#define glCompressedTexImage2D p_glCompressedTexImage2D
#define glCompressedTexSubImage2D p_glCompressedTexSubImage2D
#define glGenerateMipmap p_glGenerateMipmap
#define glGenRenderbuffers p_glGenRenderbuffers
#define glBindRenderbuffer p_glBindRenderbuffer
#define glRenderbufferStorage p_glRenderbufferStorage
#define glGenFramebuffers p_glGenFramebuffers
#define glBindFramebuffer p_glBindFramebuffer
#define glDeleteFramebuffers p_glDeleteFramebuffers
#define glFramebufferTexture2D p_glFramebufferTexture2D
#define glFramebufferRenderbuffer p_glFramebufferRenderbuffer
#define glCheckFramebufferStatus p_glCheckFramebufferStatus
#define glViewport p_glViewport
#define glClearColor p_glClearColor
#define glClearDepth p_glClearDepth
#define glClear p_glClear
#define glEnable p_glEnable
#define glDisable p_glDisable
#define glCullFace p_glCullFace
#define glFrontFace p_glFrontFace
#define glDepthFunc p_glDepthFunc
#define glScissor p_glScissor
#define glBlendFunc p_glBlendFunc
#define glUniform1f p_glUniform1f
#define glUniform1i p_glUniform1i
#define glUniform2i p_glUniform2i
#define glUniform4f p_glUniform4f
#define glDrawArrays p_glDrawArrays
#define glDrawArraysInstanced p_glDrawArraysInstanced
#define glDrawElements p_glDrawElements
#define glReadPixels p_glReadPixels
#define glFlush p_glFlush
#define glFinish p_glFinish
#define glGetTexLevelParameteriv p_glGetTexLevelParameteriv
#define glGetCompressedTexImage p_glGetCompressedTexImage
#define glCopyImageSubData p_glCopyImageSubData
#define glBlitFramebuffer p_glBlitFramebuffer
#define glFenceSync p_glFenceSync
#define glClientWaitSync p_glClientWaitSync
#define glDeleteSync p_glDeleteSync

typedef struct {
    void *egl_lib;
    void *fallback_egl_lib;
    EGLDisplay display;
    EGLConfig config;
    EGLSurface surface;
    EGLContext context;
    int gles_mode;

    PFNEGLGETPROCADDRESSPROC get_proc;
    PFNEGLGETDISPLAYPROC get_display;
    PFNEGLINITIALIZEPROC initialize;
    PFNEGLTERMINATEPROC terminate;
    PFNEGLBINDAPIPROC bind_api;
    PFNEGLCHOOSECONFIGPROC choose_config;
    PFNEGLCREATEPBUFFERSURFACEPROC create_pbuffer;
    PFNEGLDESTROYSURFACEPROC destroy_surface;
    PFNEGLCREATECONTEXTPROC create_context;
    PFNEGLDESTROYCONTEXTPROC destroy_context;
    PFNEGLMAKECURRENTPROC make_current;
    PFNEGLSWAPBUFFERSPROC swap_buffers;
    PFNEGLSWAPINTERVALPROC swap_interval;
    PFNEGLGETERRORPROC get_error;
} FaEglHost;

static int fa_mojoexec_custom_vk_loaded;

static int fa_exit_clean(int rc) {
    /* Proprietary custom Vulkan blobs (e.g. QCOM vkbhidlbase.so) can SIGSEGV in
     * static FINI_ARRAY destructors at process exit after isolated-namespace loads. */
    if (fa_mojoexec_custom_vk_loaded) {
        fflush(NULL);
        _exit(rc);
    }
    return rc;
}

#ifdef FA_HAS_MOJOEXEC
/* Minimal JNIEnv shim so CLI tools can invoke untouched third_party/mojoexec setters without a JVM */
static const char *fa_fake_get_utf(JNIEnv *env, jstring s, jboolean *is_copy) {
    (void)env;
    if (is_copy) *is_copy = JNI_FALSE;
    return (const char *)s;
}

static void fa_fake_rel_utf(JNIEnv *env, jstring s, const char *utf) {
    (void)env;
    (void)s;
    (void)utf;
}

typedef void (*fn_mojo_set_dir_t)(JNIEnv *, jclass, jstring);
typedef void (*fn_mojo_cfg_vk_t)(JNIEnv *, jclass, jstring, jstring);
typedef void (*fn_mojo_qgl_t)(JNIEnv *, jclass, jstring);
typedef void (*fn_mojo_preload_t)(JNIEnv *, jclass);
typedef jboolean (*fn_mojo_prep_egl_t)(JNIEnv *, jclass, jstring, jboolean, jboolean, jint);

static void fa_mojoexec_preload_vulkan_if_requested(void) {
    static int vk_attempted = 0;
    if (vk_attempted) return;
    const char *vk_lib = getenv("FA_VULKAN_DRIVER_LIB");
    if (!vk_lib || !vk_lib[0]) return;
    vk_attempted = 1;

    const char *vk_dir = getenv("FA_VULKAN_DRIVER_DIR");
    const char *native_dir = getenv("FA_NATIVE_LIB_DIR");
    const char *qgl = getenv("FA_QGL_CONFIG");

    void *h = dlopen("libmojoexec.so", RTLD_NOW | RTLD_LOCAL);
    if (!h) {
        say("mojoexec unavailable (%s), continuing without custom Vulkan preload", dlerror());
        return;
    }

    struct JNINativeInterface jni_table;
    memset(&jni_table, 0, sizeof(jni_table));
    jni_table.GetStringUTFChars = fa_fake_get_utf;
    jni_table.ReleaseStringUTFChars = fa_fake_rel_utf;
    JNIEnv env_val = &jni_table;
    JNIEnv *env = &env_val;

    fn_mojo_set_dir_t set_dir = (fn_mojo_set_dir_t)dlsym(h, "Java_git_artdeell_mojoexec_MojoExec_setNativeLibraryDir");
    fn_mojo_cfg_vk_t cfg_vk = (fn_mojo_cfg_vk_t)dlsym(h, "Java_git_artdeell_mojoexec_MojoExec_configureCustomVulkanDriver");
    fn_mojo_qgl_t set_qgl = (fn_mojo_qgl_t)dlsym(h, "Java_git_artdeell_mojoexec_MojoExec_setQglConfigPath");
    fn_mojo_preload_t preload = (fn_mojo_preload_t)dlsym(h, "Java_git_artdeell_mojoexec_MojoExec_preloadVulkan");

    if (set_dir && native_dir && native_dir[0]) {
        set_dir(env, NULL, (jstring)native_dir);
    }
    if (set_qgl && qgl && qgl[0]) {
        set_qgl(env, NULL, (jstring)qgl);
    }
    if (cfg_vk && preload) {
        cfg_vk(env, NULL, (jstring)vk_lib, (jstring)(vk_dir && vk_dir[0] ? vk_dir : NULL));
        preload(env, NULL);
        fa_mojoexec_custom_vk_loaded = 1;
    }
}

static void *fa_mojoexec_preload_if_requested(const char *egl_path, int gles_mode) {
    fa_mojoexec_preload_vulkan_if_requested();
    const char *use_ns = getenv("FA_MOJOEXEC_BYPASS");
    if (!use_ns || strcmp(use_ns, "1") != 0 || !egl_path || !egl_path[0]) {
        return NULL;
    }

    void *h = dlopen("libmojoexec.so", RTLD_NOW | RTLD_LOCAL);
    if (!h) {
        say("mojoexec unavailable (%s), continuing without namespace EGL preload", dlerror());
        return NULL;
    }

    struct JNINativeInterface jni_table;
    memset(&jni_table, 0, sizeof(jni_table));
    jni_table.GetStringUTFChars = fa_fake_get_utf;
    jni_table.ReleaseStringUTFChars = fa_fake_rel_utf;
    JNIEnv env_val = &jni_table;
    JNIEnv *env = &env_val;

    const char *native_dir = getenv("FA_NATIVE_LIB_DIR");
    fn_mojo_set_dir_t set_dir = (fn_mojo_set_dir_t)dlsym(h, "Java_git_artdeell_mojoexec_MojoExec_setNativeLibraryDir");
    fn_mojo_prep_egl_t prep_egl = (fn_mojo_prep_egl_t)dlsym(h, "Java_git_artdeell_mojoexec_MojoExec_prepareEgl");
    if (set_dir && native_dir && native_dir[0]) {
        set_dir(env, NULL, (jstring)native_dir);
    }
    if (prep_egl && prep_egl(env, NULL, (jstring)egl_path, JNI_TRUE, gles_mode ? JNI_TRUE : JNI_FALSE, gles_mode ? 3 : 0)) {
        return mojoexec_acq_egl_handle();
    }
    return NULL;
}
#else
static void fa_mojoexec_preload_vulkan_if_requested(void) {
}

static void *fa_mojoexec_preload_if_requested(const char *egl_path, int gles_mode) {
    fa_mojoexec_preload_vulkan_if_requested();
    (void)egl_path;
    (void)gles_mode;
    return NULL;
}
#endif

static void *fa_egl_sym(const FaEglHost *h, const char *name) {
    void *fn = h->egl_lib ? dlsym(h->egl_lib, name) : NULL;
    if (!fn && h->get_proc) fn = (void *)h->get_proc(name);
    if (!fn && h->fallback_egl_lib) fn = dlsym(h->fallback_egl_lib, name);
    return fn;
}

static void *fa_gl_sym(const FaEglHost *h, const char *name) {
    void *fn = h->get_proc ? (void *)h->get_proc(name) : NULL;
    if (!fn && h->egl_lib) fn = dlsym(h->egl_lib, name);
    return fn;
}

static int fa_load_gl_procs(const FaEglHost *h) {
#define LOAD_REQ(name) \
    p_##name = (fa_pfn_##name)fa_gl_sym(h, #name); \
    if (!p_##name) { say("no %s", #name); return 0; }
#define LOAD_OPT(name) \
    p_##name = (fa_pfn_##name)fa_gl_sym(h, #name);
    FA_GL_REQUIRED(LOAD_REQ)
    FA_GL_OPTIONAL(LOAD_OPT)
#undef LOAD_REQ
#undef LOAD_OPT
    return 1;
}

static int fa_egl_open(FaEglHost *h, int width, int height) {
    memset(h, 0, sizeof(*h));
    const char *egl_path = getenv("FA_EGL_LIBRARY");
    if (!egl_path || !egl_path[0]) egl_path = "libEGL.so";
    const char *gles_env = getenv("FA_GLES_CONTEXT");
    h->gles_mode = (gles_env && strcmp(gles_env, "1") == 0);

    h->egl_lib = fa_mojoexec_preload_if_requested(egl_path, h->gles_mode);
    if (!h->egl_lib) {
        h->egl_lib = dlopen(egl_path, RTLD_NOW | RTLD_LOCAL);
    }
    if (!h->egl_lib) {
        say("cannot open EGL library %s: %s", egl_path, dlerror());
        return 0;
    }

    /* Fallback host EGL handle for wrappers like libltw.so that only export 4 EGL symbols */
    const char *host_egl = getenv("LIBGL_EGL");
    if (!host_egl || !host_egl[0]) host_egl = "libEGL.so";
    if (strcmp(host_egl, egl_path) != 0) {
        h->fallback_egl_lib = dlopen(host_egl, RTLD_LAZY | RTLD_LOCAL);
    }

    h->get_proc = (PFNEGLGETPROCADDRESSPROC)dlsym(h->egl_lib, "eglGetProcAddress");
    h->get_display = (PFNEGLGETDISPLAYPROC)fa_egl_sym(h, "eglGetDisplay");
    h->initialize = (PFNEGLINITIALIZEPROC)fa_egl_sym(h, "eglInitialize");
    h->terminate = (PFNEGLTERMINATEPROC)fa_egl_sym(h, "eglTerminate");
    h->bind_api = (PFNEGLBINDAPIPROC)fa_egl_sym(h, "eglBindAPI");
    h->choose_config = (PFNEGLCHOOSECONFIGPROC)fa_egl_sym(h, "eglChooseConfig");
    h->create_pbuffer = (PFNEGLCREATEPBUFFERSURFACEPROC)fa_egl_sym(h, "eglCreatePbufferSurface");
    h->destroy_surface = (PFNEGLDESTROYSURFACEPROC)fa_egl_sym(h, "eglDestroySurface");
    h->create_context = (PFNEGLCREATECONTEXTPROC)fa_egl_sym(h, "eglCreateContext");
    h->destroy_context = (PFNEGLDESTROYCONTEXTPROC)fa_egl_sym(h, "eglDestroyContext");
    h->make_current = (PFNEGLMAKECURRENTPROC)fa_egl_sym(h, "eglMakeCurrent");
    h->swap_buffers = (PFNEGLSWAPBUFFERSPROC)fa_egl_sym(h, "eglSwapBuffers");
    h->swap_interval = (PFNEGLSWAPINTERVALPROC)fa_egl_sym(h, "eglSwapInterval");
    h->get_error = (PFNEGLGETERRORPROC)fa_egl_sym(h, "eglGetError");

    if (!h->get_display || !h->initialize || !h->choose_config ||
        !h->create_pbuffer || !h->create_context || !h->make_current) {
        say("no OpenGL configuration (missing core EGL entrypoints in %s)", egl_path);
        return 0;
    }

    h->display = h->get_display(EGL_DEFAULT_DISPLAY);
    EGLint major = 0, minor = 0;
    if (h->display == EGL_NO_DISPLAY || !h->initialize(h->display, &major, &minor)) {
        say("no OpenGL configuration (eglInitialize failed, err=0x%x)",
            h->get_error ? (unsigned)h->get_error() : 0u);
        return 0;
    }

    if (h->bind_api) {
        EGLenum api = h->gles_mode ? EGL_OPENGL_ES_API : EGL_OPENGL_API;
        if (!h->bind_api(api) && !h->gles_mode) {
            say("no OpenGL 3.3 context (eglBindAPI(EGL_OPENGL_API) failed)");
            return 0;
        }
    }

    EGLint cfg_attribs[] = {
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RENDERABLE_TYPE, h->gles_mode ? EGL_OPENGL_ES3_BIT : EGL_OPENGL_BIT,
        EGL_RED_SIZE, 8,
        EGL_GREEN_SIZE, 8,
        EGL_BLUE_SIZE, 8,
        EGL_ALPHA_SIZE, 8,
        EGL_NONE,
    };
    EGLint num_cfg = 0;
    if (!h->choose_config(h->display, cfg_attribs, &h->config, 1, &num_cfg) || num_cfg < 1) {
        /* Fallback without EGL_ALPHA_SIZE requirement (RGB888 configs) */
        cfg_attribs[11] = 0;
        if (!h->choose_config(h->display, cfg_attribs, &h->config, 1, &num_cfg) || num_cfg < 1) {
            say("no OpenGL configuration");
            return 0;
        }
    }

    const EGLint pb_attribs[] = {
        EGL_WIDTH, width > 0 ? width : 16,
        EGL_HEIGHT, height > 0 ? height : 16,
        EGL_NONE,
    };
    h->surface = h->create_pbuffer(h->display, h->config, pb_attribs);
    if (h->surface == EGL_NO_SURFACE) {
        say("no OpenGL configuration (eglCreatePbufferSurface %dx%d failed, err=0x%x)",
            width, height, h->get_error ? (unsigned)h->get_error() : 0u);
        return 0;
    }

    static const EGLint gl33_attribs[] = {
        EGL_CONTEXT_MAJOR_VERSION, 3,
        EGL_CONTEXT_MINOR_VERSION, 3,
        EGL_CONTEXT_OPENGL_PROFILE_MASK, EGL_CONTEXT_OPENGL_CORE_PROFILE_BIT,
        EGL_NONE,
    };
    static const EGLint gles3_attribs[] = {
        EGL_CONTEXT_MAJOR_VERSION, 3,
        EGL_NONE,
    };
    h->context = h->create_context(h->display, h->config, EGL_NO_CONTEXT,
                                   h->gles_mode ? gles3_attribs : gl33_attribs);
    if (h->context == EGL_NO_CONTEXT ||
        !h->make_current(h->display, h->surface, h->surface, h->context)) {
        say("no OpenGL 3.3 context");
        return 0;
    }

    return fa_load_gl_procs(h);
}

static void fa_egl_close(FaEglHost *h) {
    if (h->display != EGL_NO_DISPLAY) {
        if (h->make_current) h->make_current(h->display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (h->context != EGL_NO_CONTEXT && h->destroy_context) h->destroy_context(h->display, h->context);
        if (h->surface != EGL_NO_SURFACE && h->destroy_surface) h->destroy_surface(h->display, h->surface);
        if (h->terminate) h->terminate(h->display);
    }
}

static GLuint shader(GLenum type, const char *source) {
    GLuint s = glCreateShader(type);
    GLint ok = 0;
    glShaderSource(s, 1, &source, NULL);
    glCompileShader(s);
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    return ok ? s : 0;
}

static GLuint program(const char *vertex_source, const char *fragment_source) {
    GLuint made = glCreateProgram();
    GLuint vertex = shader(GL_VERTEX_SHADER, vertex_source);
    GLuint fragment = shader(GL_FRAGMENT_SHADER, fragment_source);
    GLint linked = 0;
    if (vertex && fragment) {
        glAttachShader(made, vertex);
        glAttachShader(made, fragment);
        glLinkProgram(made);
        glGetProgramiv(made, GL_LINK_STATUS, &linked);
    }
    return linked ? made : 0;
}

static int has_extension(const char *name) {
    GLint count = 0;
    glGetIntegerv(GL_NUM_EXTENSIONS, &count);
    for (GLint i = 0; i < count; i++) {
        const GLubyte *extension = glGetStringi(GL_EXTENSIONS, (GLuint)i);
        if (extension && !strcmp((const char *)extension, name)) return 1;
    }
    return 0;
}

#endif /* FACTORIO_ANDROID_EGL_HOST_H */
