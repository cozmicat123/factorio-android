// Adapted from MojoLauncher/MojoLauncher@39baabb80d1c (GLESProvider.java), LGPL-3.0.
// Simplified for arm64-v8a factorio-android (probing /system/lib64 ANGLE cleanly without Mojo Tools).
package io.github.cozmicat123.factorio.core.runtime;

import java.io.File;
import java.util.Map;

public interface GLESProvider {
    static GLESProvider getGlesProvider(boolean preferAngle) {
        if (!preferAngle) return new NativeGLESProvider();
        GLESProvider systemAngle = new SystemAngleProvider();
        if (systemAngle.supported()) {
            return systemAngle;
        }
        return new NativeGLESProvider();
    }

    static boolean hasSystemAngle() {
        return new SystemAngleProvider().supported();
    }

    String type();
    String eglPath();
    String glesPath();
    boolean supported();
    boolean requiresNamespace();

    default void setEnvironment(Map<String, String> envMap) {
        envMap.put(GLESConstants.ENV_EGL, eglPath());
        envMap.put(GLESConstants.ENV_GLES, glesPath());
    }

    final class NativeGLESProvider implements GLESProvider {
        @Override public String type() { return "Native OpenGL ES"; }
        @Override public String eglPath() { return GLESConstants.NATIVE_EGL; }
        @Override public String glesPath() { return GLESConstants.NATIVE_GLES; }
        @Override public boolean supported() { return true; }
        @Override public boolean requiresNamespace() { return false; }
    }

    final class SystemAngleProvider implements GLESProvider {
        private static final File SYSTEM_LIB64 = new File("/system/lib64");
        private final File egl = new File(SYSTEM_LIB64, GLESConstants.ANGLE_EGL);
        private final File gles = new File(SYSTEM_LIB64, GLESConstants.ANGLE_GLES);

        @Override public String type() { return "System ANGLE"; }
        @Override public String eglPath() { return egl.getAbsolutePath(); }
        @Override public String glesPath() { return gles.getAbsolutePath(); }
        @Override public boolean supported() { return egl.isFile() && gles.isFile(); }
        @Override public boolean requiresNamespace() { return true; }
    }
}
