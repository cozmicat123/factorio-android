/*
 * Adapted from JulioFerrero/pocket-foundry@7bb35b37d8240520589855b1b63e6124b3d1d6a3
 * (app/src/main/cpp/xz_jni.c), licensed under GPL-3.0.
 * Modified 2026-12-20 for factorio-android: package namespace, multithreaded
 * lzma_stream_decoder_mt (with single-threaded fallback), and strict C17 warnings.
 */
#include <jni.h>
#include <lzma.h>
#include <stdint.h>
#include <stdlib.h>

#define FA_XZ_MT_MEMLIMIT_THREADING (128ULL * 1024ULL * 1024ULL)

JNIEXPORT jlong JNICALL
Java_io_github_cozmicat123_factorio_core_system_NativeXz_open(JNIEnv *env, jclass cls, jint requestedThreads);

JNIEXPORT jlong JNICALL
Java_io_github_cozmicat123_factorio_core_system_NativeXz_decode(
    JNIEnv *env, jclass cls, jlong handle,
    jbyteArray in, jint inOff, jint inLen,
    jbyteArray out, jint outOff, jint outLen,
    jboolean inputEnded);

JNIEXPORT void JNICALL
Java_io_github_cozmicat123_factorio_core_system_NativeXz_close(JNIEnv *env, jclass cls, jlong handle);

JNIEXPORT jlong JNICALL
Java_io_github_cozmicat123_factorio_core_system_NativeXz_open(JNIEnv *env, jclass cls, jint requestedThreads) {
    (void)env;
    (void)cls;
    lzma_stream *s = malloc(sizeof *s);
    if (!s) {
        return 0;
    }
    *s = (lzma_stream)LZMA_STREAM_INIT;

    uint32_t threads = (requestedThreads > 0) ? (uint32_t)requestedThreads : lzma_cputhreads();
    if (threads < 1u) {
        threads = 1u;
    } else if (threads > 8u) {
        threads = 8u;
    }

    lzma_ret ret = LZMA_PROG_ERROR;
    if (threads > 1u) {
        lzma_mt mt = {
            .flags = LZMA_CONCATENATED,
            .threads = threads,
            .timeout = 0,
            .memlimit_threading = FA_XZ_MT_MEMLIMIT_THREADING,
            .memlimit_stop = UINT64_MAX,
        };
        ret = lzma_stream_decoder_mt(s, &mt);
    }
    if (ret != LZMA_OK) {
        *s = (lzma_stream)LZMA_STREAM_INIT;
        ret = lzma_stream_decoder(s, UINT64_MAX, LZMA_CONCATENATED);
    }
    if (ret != LZMA_OK) {
        free(s);
        return 0;
    }
    return (jlong)(intptr_t)s;
}

JNIEXPORT jlong JNICALL
Java_io_github_cozmicat123_factorio_core_system_NativeXz_decode(
    JNIEnv *env, jclass cls, jlong handle,
    jbyteArray in, jint inOff, jint inLen,
    jbyteArray out, jint outOff, jint outLen,
    jboolean inputEnded) {
    (void)cls;
    lzma_stream *s = (lzma_stream *)(intptr_t)handle;
    if (!s || inOff < 0 || inLen < 0 || outOff < 0 || outLen < 0) {
        return -(jlong)LZMA_PROG_ERROR;
    }
    jbyte *inBytes = (*env)->GetPrimitiveArrayCritical(env, in, NULL);
    if (!inBytes) {
        return -(jlong)LZMA_MEM_ERROR;
    }
    jbyte *outBytes = (*env)->GetPrimitiveArrayCritical(env, out, NULL);
    if (!outBytes) {
        (*env)->ReleasePrimitiveArrayCritical(env, in, inBytes, JNI_ABORT);
        return -(jlong)LZMA_MEM_ERROR;
    }
    s->next_in = (const uint8_t *)inBytes + inOff;
    s->avail_in = (size_t)inLen;
    s->next_out = (uint8_t *)outBytes + outOff;
    s->avail_out = (size_t)outLen;
    lzma_ret ret = lzma_code(s, inputEnded ? LZMA_FINISH : LZMA_RUN);
    jlong consumed = (jlong)inLen - (jlong)s->avail_in;
    jlong produced = (jlong)outLen - (jlong)s->avail_out;
    (*env)->ReleasePrimitiveArrayCritical(env, out, outBytes, 0);
    (*env)->ReleasePrimitiveArrayCritical(env, in, inBytes, JNI_ABORT);

    if (ret != LZMA_OK && ret != LZMA_STREAM_END) {
        return -(jlong)ret;
    }
    return (consumed << 32) | (produced & 0xFFFFFFFFLL) | (ret == LZMA_STREAM_END ? (1LL << 62) : 0LL);
}

JNIEXPORT void JNICALL
Java_io_github_cozmicat123_factorio_core_system_NativeXz_close(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    lzma_stream *s = (lzma_stream *)(intptr_t)handle;
    if (!s) {
        return;
    }
    lzma_end(s);
    free(s);
}
