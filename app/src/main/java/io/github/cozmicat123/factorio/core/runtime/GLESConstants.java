// Adapted verbatim from MojoLauncher/MojoLauncher@39baabb80d1c (GLESConstants.java), LGPL-3.0.
package io.github.cozmicat123.factorio.core.runtime;

public final class GLESConstants {
    public static final String ANGLE_EGL = "libEGL_angle.so";
    public static final String ANGLE_GLES = "libGLESv2_angle.so";

    public static final String NATIVE_EGL = "libEGL.so";
    public static final String NATIVE_GLES = "libGLESv2.so";

    public static final String ENV_EGL = "LIBGL_EGL";
    public static final String ENV_GLES = "LIBGL_GLES";

    private GLESConstants() {}
}
