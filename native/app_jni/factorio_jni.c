/*
 * JNI bridge for factorio-android (:game runtime + GPU/driver gating).
 * Connects the Android app shell directly to native/core/elf_loader.c and
 * native/graphics/gpu_gating.c with zero duplicated gating logic.
 */
#define _GNU_SOURCE
#include "gpu_gating.h"
#include "loader.h"

#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

JNIEXPORT jboolean JNICALL
Java_io_github_cozmicat123_factorio_core_runtime_FactorioNative_nativeSetEnv(
    JNIEnv *env, jclass cls, jstring jname, jstring jvalue);

JNIEXPORT jint JNICALL
Java_io_github_cozmicat123_factorio_core_runtime_FactorioNative_nativeRunFactorio(
    JNIEnv *env, jclass cls, jstring jbinary, jstring jbionicExtras, jobjectArray jargs);

JNIEXPORT void JNICALL
Java_io_github_cozmicat123_factorio_core_runtime_FactorioNative_nativeExit(
    JNIEnv *env, jclass cls, jint code);

JNIEXPORT jint JNICALL
Java_io_github_cozmicat123_factorio_core_runtime_FactorioNative_nativeClassifyGpuVendor(
    JNIEnv *env, jclass cls, jstring jrenderer);

JNIEXPORT jstring JNICALL
Java_io_github_cozmicat123_factorio_core_runtime_FactorioNative_nativeUnwrapAngleName(
    JNIEnv *env, jclass cls, jstring jrenderer);

JNIEXPORT jstring JNICALL
Java_io_github_cozmicat123_factorio_core_runtime_FactorioNative_nativeValidateDriverMeta(
    JNIEnv *env, jclass cls,
    jstring jname, jstring jlibName, jint schemaVersion, jint minApi, jstring jvendor,
    jint deviceVendor, jint sdkInt);

JNIEXPORT jstring JNICALL
Java_io_github_cozmicat123_factorio_core_runtime_FactorioNative_nativeValidateDriverElf(
    JNIEnv *env, jclass cls, jstring jpath);

JNIEXPORT jboolean JNICALL
Java_io_github_cozmicat123_factorio_core_runtime_FactorioNative_nativeIsSafeArchiveEntry(
    JNIEnv *env, jclass cls, jstring jentry);

static void copy_jstring(JNIEnv *env, jstring jstr, char *dst, size_t dst_sz) {
    if (!dst || dst_sz == 0) {
        return;
    }
    dst[0] = '\0';
    if (!jstr) {
        return;
    }
    const char *utf = (*env)->GetStringUTFChars(env, jstr, NULL);
    if (!utf) {
        return;
    }
    snprintf(dst, dst_sz, "%s", utf);
    (*env)->ReleaseStringUTFChars(env, jstr, utf);
}

static const char *gate_status_tag(fa_gate_status_t st) {
    switch (st) {
        case FA_GATE_OK:
            return "OK";
        case FA_GATE_WARN:
            return "WARN";
        case FA_GATE_REJECT:
        default:
            return "REJECT";
    }
}

JNIEXPORT jboolean JNICALL
Java_io_github_cozmicat123_factorio_core_runtime_FactorioNative_nativeSetEnv(
    JNIEnv *env, jclass cls, jstring jname, jstring jvalue) {
    (void)cls;
    if (!jname) {
        return JNI_FALSE;
    }
    const char *name = (*env)->GetStringUTFChars(env, jname, NULL);
    if (!name) {
        return JNI_FALSE;
    }
    int rc;
    if (!jvalue) {
        rc = unsetenv(name);
    } else {
        const char *val = (*env)->GetStringUTFChars(env, jvalue, NULL);
        if (!val) {
            (*env)->ReleaseStringUTFChars(env, jname, name);
            return JNI_FALSE;
        }
        rc = setenv(name, val, 1);
        (*env)->ReleaseStringUTFChars(env, jvalue, val);
    }
    (*env)->ReleaseStringUTFChars(env, jname, name);
    return (rc == 0) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_io_github_cozmicat123_factorio_core_runtime_FactorioNative_nativeRunFactorio(
    JNIEnv *env, jclass cls, jstring jbinary, jstring jbionicExtras, jobjectArray jargs) {
    (void)cls;
    if (!jbinary || !jbionicExtras) {
        return 2;
    }
    char binary_path[PATH_MAX];
    char bionic_extras_path[PATH_MAX];
    copy_jstring(env, jbinary, binary_path, sizeof(binary_path));
    copy_jstring(env, jbionicExtras, bionic_extras_path, sizeof(bionic_extras_path));
    if (!binary_path[0] || !bionic_extras_path[0]) {
        return 2;
    }

    jsize extra_argc = jargs ? (*env)->GetArrayLength(env, jargs) : 0;
    if (extra_argc < 0 || extra_argc > 256) {
        return 2;
    }

    int argc = 1 + (int)extra_argc;
    char **argv = calloc((size_t)argc + 1u, sizeof(char *));
    if (!argv) {
        return 12;
    }
    argv[0] = strdup(binary_path);
    if (!argv[0]) {
        free(argv);
        return 12;
    }
    for (jsize i = 0; i < extra_argc; i++) {
        jstring item = (jstring)(*env)->GetObjectArrayElement(env, jargs, i);
        const char *utf = item ? (*env)->GetStringUTFChars(env, item, NULL) : NULL;
        argv[1 + i] = strdup(utf ? utf : "");
        if (utf) {
            (*env)->ReleaseStringUTFChars(env, item, utf);
        }
        if (item) {
            (*env)->DeleteLocalRef(env, item);
        }
        if (!argv[1 + i]) {
            for (int j = 0; j < 1 + (int)i; j++) {
                free(argv[j]);
            }
            free(argv);
            return 12;
        }
    }
    argv[argc] = NULL;

    int rc = fa_elf_run(binary_path, bionic_extras_path, argc, argv);
    for (int j = 0; j < argc; j++) {
        free(argv[j]);
    }
    free(argv);
    return (jint)rc;
}

JNIEXPORT void JNICALL
Java_io_github_cozmicat123_factorio_core_runtime_FactorioNative_nativeExit(
    JNIEnv *env, jclass cls, jint code) {
    (void)env;
    (void)cls;
    fflush(NULL);
    /* Avoids game/driver FINI_ARRAY crashes (e.g. QCOM vkbhidlbase.so) on :game teardown */
    _exit((int)code);
}

JNIEXPORT jint JNICALL
Java_io_github_cozmicat123_factorio_core_runtime_FactorioNative_nativeClassifyGpuVendor(
    JNIEnv *env, jclass cls, jstring jrenderer) {
    (void)cls;
    char buf[256];
    copy_jstring(env, jrenderer, buf, sizeof(buf));
    return (jint)fa_gpu_classify_vendor(buf);
}

JNIEXPORT jstring JNICALL
Java_io_github_cozmicat123_factorio_core_runtime_FactorioNative_nativeUnwrapAngleName(
    JNIEnv *env, jclass cls, jstring jrenderer) {
    (void)cls;
    char in_buf[256];
    char out_buf[256];
    copy_jstring(env, jrenderer, in_buf, sizeof(in_buf));
    fa_gpu_unwrap_angle_name(in_buf, out_buf, sizeof(out_buf));
    return (*env)->NewStringUTF(env, out_buf);
}

JNIEXPORT jstring JNICALL
Java_io_github_cozmicat123_factorio_core_runtime_FactorioNative_nativeValidateDriverMeta(
    JNIEnv *env, jclass cls,
    jstring jname, jstring jlibName, jint schemaVersion, jint minApi, jstring jvendor,
    jint deviceVendor, jint sdkInt) {
    (void)cls;
    fa_driver_meta_t meta;
    memset(&meta, 0, sizeof(meta));
    copy_jstring(env, jname, meta.name, sizeof(meta.name));
    copy_jstring(env, jlibName, meta.library_name, sizeof(meta.library_name));
    meta.schema_version = (int)schemaVersion;
    meta.min_api = (int)minApi;
    copy_jstring(env, jvendor, meta.vendor, sizeof(meta.vendor));

    fa_device_caps_t caps;
    memset(&caps, 0, sizeof(caps));
    caps.vendor = (fa_gpu_vendor_t)deviceVendor;
    caps.sdk_int = (int)sdkInt;

    fa_gpu_vendor_t drv_vendor = FA_GPU_UNKNOWN;
    fa_gate_result_t res = fa_driver_validate_meta(&meta, &caps, &drv_vendor);

    char out[320];
    snprintf(out, sizeof(out), "%s|%d|%s", gate_status_tag(res.status), (int)drv_vendor, res.reason);
    return (*env)->NewStringUTF(env, out);
}

JNIEXPORT jstring JNICALL
Java_io_github_cozmicat123_factorio_core_runtime_FactorioNative_nativeValidateDriverElf(
    JNIEnv *env, jclass cls, jstring jpath) {
    (void)cls;
    char path[PATH_MAX];
    copy_jstring(env, jpath, path, sizeof(path));
    fa_gate_result_t res = fa_driver_validate_elf_file(path);
    char out[320];
    snprintf(out, sizeof(out), "%s|%s", gate_status_tag(res.status), res.reason);
    return (*env)->NewStringUTF(env, out);
}

JNIEXPORT jboolean JNICALL
Java_io_github_cozmicat123_factorio_core_runtime_FactorioNative_nativeIsSafeArchiveEntry(
    JNIEnv *env, jclass cls, jstring jentry) {
    (void)cls;
    char entry[PATH_MAX];
    copy_jstring(env, jentry, entry, sizeof(entry));
    return fa_path_is_safe_archive_entry(entry) ? JNI_TRUE : JNI_FALSE;
}
