package io.github.cozmicat123.factorio.core.runtime;

/**
 * JNI bridge to native/app_jni/factorio_jni.c (libfactorio_app.so).
 */
public final class FactorioNative {
    static {
        System.loadLibrary("factorio_app");
    }

    private FactorioNative() {}

    public static native boolean nativeSetEnv(String name, String value);

    public static native int nativeRunFactorio(String binaryPath, String bionicExtrasPath, String[] args);

    public static native void nativeExit(int code);

    public static native int nativeClassifyGpuVendor(String renderer);

    public static native String nativeUnwrapAngleName(String renderer);

    public static native String nativeValidateDriverMeta(
            String name, String libraryName, int schemaVersion, int minApi, String vendor,
            int deviceVendor, int sdkInt);

    public static native String nativeValidateDriverElf(String path);

    public static native boolean nativeIsSafeArchiveEntry(String entry);
}
