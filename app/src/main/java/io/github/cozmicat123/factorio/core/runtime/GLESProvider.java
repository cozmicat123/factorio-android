// Adapted from MojoLauncher/MojoLauncher@39baabb80d1c (GLESProvider.java), LGPL-3.0.
package io.github.cozmicat123.factorio.core.runtime;

import java.util.Map;

public interface GLESProvider {
    static GLESProvider nativeProvider() {
        return new NativeGLESProvider();
    }

    String eglPath();
    String glesPath();
    boolean requiresNamespace();

    default void setEnvironment(Map<String, String> envMap) {
        envMap.put(GLESConstants.ENV_EGL, eglPath());
        envMap.put(GLESConstants.ENV_GLES, glesPath());
    }

    final class NativeGLESProvider implements GLESProvider {
        @Override public String eglPath() { return GLESConstants.NATIVE_EGL; }
        @Override public String glesPath() { return GLESConstants.NATIVE_GLES; }
        @Override public boolean requiresNamespace() { return false; }
    }
}
