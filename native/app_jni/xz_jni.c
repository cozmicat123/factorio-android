/*
 * Adapted from JulioFerrero/pocket-foundry@7bb35b37d8240520589855b1b63e6124b3d1d6a3
 * (app/src/main/cpp/xz_jni.c), licensed under GPL-3.0.
 * Modified 2026-12-20 for factorio-android: package namespace, multithreaded
 * lzma_stream_decoder_mt (with single-threaded fallback), and JNI-spec-safe
 * native bounce buffers (no GetPrimitiveArrayCritical held across blocking MT waits).
 */
#include <jni.h>
#include <lzma.h>
#include <stdint.h>
#include <stdlib.h>

#define FA_XZ_MT_MEMLIMIT_THREADING (128ULL * 1024ULL * 1024ULL)
#define FA_XZ_MAX_CHUNK_BYTES (16U * 1024U * 1024U)

typedef struct fa_xz_decoder {
    lzma_stream stream;
    uint8_t *in_buf;
    size_t in_cap;
    uint8_t *out_buf;
    size_t out_cap;
} fa_xz_decoder_t;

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

static int ensure_buf(uint8_t **buf, size_t *cap, size_t need) {
    if (need == 0) {
        return 1;
    }
    if (need > FA_XZ_MAX_CHUNK_BYTES) {
        return 0;
    }
    if (*cap >= need) {
        return 1;
    }
    uint8_t *grown = (uint8_t *)realloc(*buf, need);
    if (!grown) {
        return 0;
    }
    *buf = grown;
    *cap = need;
    return 1;
}

JNIEXPORT jlong JNICALL
Java_io_github_cozmicat123_factorio_core_system_NativeXz_open(JNIEnv *env, jclass cls, jint requestedThreads) {
    (void)env;
    (void)cls;
    fa_xz_decoder_t *ctx = (fa_xz_decoder_t *)calloc(1, sizeof(*ctx));
    if (!ctx) {
        return 0;
    }
    ctx->stream = (lzma_stream)LZMA_STREAM_INIT;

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
        ret = lzma_stream_decoder_mt(&ctx->stream, &mt);
    }
    if (ret != LZMA_OK) {
        ctx->stream = (lzma_stream)LZMA_STREAM_INIT;
        ret = lzma_stream_decoder(&ctx->stream, UINT64_MAX, LZMA_CONCATENATED);
    }
    if (ret != LZMA_OK) {
        free(ctx);
        return 0;
    }
    return (jlong)(intptr_t)ctx;
}

JNIEXPORT jlong JNICALL
Java_io_github_cozmicat123_factorio_core_system_NativeXz_decode(
    JNIEnv *env, jclass cls, jlong handle,
    jbyteArray in, jint inOff, jint inLen,
    jbyteArray out, jint outOff, jint outLen,
    jboolean inputEnded) {
    (void)cls;
    fa_xz_decoder_t *ctx = (fa_xz_decoder_t *)(intptr_t)handle;
    if (!ctx || !in || !out || inOff < 0 || inLen < 0 || outOff < 0 || outLen < 0) {
        return -(jlong)LZMA_PROG_ERROR;
    }
    const jsize inArrLen = (*env)->GetArrayLength(env, in);
    const jsize outArrLen = (*env)->GetArrayLength(env, out);
    if (inOff > inArrLen || inLen > inArrLen - inOff ||
        outOff > outArrLen || outLen > outArrLen - outOff) {
        return -(jlong)LZMA_PROG_ERROR;
    }

    const size_t inNeed = (size_t)inLen;
    const size_t outNeed = (size_t)outLen;
    if (!ensure_buf(&ctx->in_buf, &ctx->in_cap, inNeed) ||
        !ensure_buf(&ctx->out_buf, &ctx->out_cap, outNeed)) {
        return -(jlong)LZMA_MEM_ERROR;
    }

    if (inLen > 0) {
        (*env)->GetByteArrayRegion(env, in, inOff, inLen, (jbyte *)ctx->in_buf);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            return -(jlong)LZMA_PROG_ERROR;
        }
    }

    ctx->stream.next_in = (inLen > 0) ? ctx->in_buf : NULL;
    ctx->stream.avail_in = inNeed;
    ctx->stream.next_out = (outLen > 0) ? ctx->out_buf : NULL;
    ctx->stream.avail_out = outNeed;

    lzma_ret ret = lzma_code(&ctx->stream, inputEnded ? LZMA_FINISH : LZMA_RUN);
    const jlong consumed = (jlong)(inNeed - ctx->stream.avail_in);
    const jlong produced = (jlong)(outNeed - ctx->stream.avail_out);

    if (produced > 0) {
        (*env)->SetByteArrayRegion(env, out, outOff, (jsize)produced, (const jbyte *)ctx->out_buf);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            return -(jlong)LZMA_PROG_ERROR;
        }
    }

    if (ret != LZMA_OK && ret != LZMA_STREAM_END) {
        return -(jlong)ret;
    }
    return (consumed << 32) | (produced & 0xFFFFFFFFLL) | (ret == LZMA_STREAM_END ? (1LL << 62) : 0LL);
}

JNIEXPORT void JNICALL
Java_io_github_cozmicat123_factorio_core_system_NativeXz_close(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    fa_xz_decoder_t *ctx = (fa_xz_decoder_t *)(intptr_t)handle;
    if (!ctx) {
        return;
    }
    lzma_end(&ctx->stream);
    free(ctx->in_buf);
    free(ctx->out_buf);
    free(ctx);
}
