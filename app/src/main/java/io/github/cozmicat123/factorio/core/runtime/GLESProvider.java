// Copied & adapted from MojoLauncher/MojoLauncher@803b104c (GLESProvider.java), LGPL-3.0.
package io.github.cozmicat123.factorio.core.runtime;

import static io.github.cozmicat123.factorio.core.runtime.GLESConstants.ANGLE_EGL;
import static io.github.cozmicat123.factorio.core.runtime.GLESConstants.ANGLE_GLES;
import static io.github.cozmicat123.factorio.core.runtime.GLESConstants.ENV_EGL;
import static io.github.cozmicat123.factorio.core.runtime.GLESConstants.ENV_GLES;
import static io.github.cozmicat123.factorio.core.runtime.GLESConstants.NATIVE_EGL;
import static io.github.cozmicat123.factorio.core.runtime.GLESConstants.NATIVE_GLES;

import java.io.File;
import java.util.Map;

/**
 * OpenGL ES driver provider for GLES-wrapper renderers (LTW)
 */
public interface GLESProvider {
    /**
     * Get fitting OpenGL ES provider for the current device
     *
     * @param context     Application context
     * @param preferAngle Whether the ANGLE provider should be selected
     * @return OpenGL ES provider
     */
    static GLESProvider nativeProvider() {
        return new NativeGLESProvider();
    }

    static GLESProvider getGlesProvider(File angleDir, boolean preferAngle) {
        if (!preferAngle) return new NativeGLESProvider();
        GLESProvider provider;
        // External ANGLE takes priority over system ANGLE so we can override it easily
        provider = new GLESProvider.ExternalAngleProvider(angleDir);
        if (provider.supported()) {
            return provider;
        }
        provider = new GLESProvider.SystemAngleProvider();
        if (provider.supported()) {
            return provider;
        }
        return new NativeGLESProvider();
    }

    /**
     * Name of the provider
     *
     * @return name
     */
    String type();

    /**
     * OpenGL EGL library name or the absolute path to it
     *
     * @return path
     */

    String eglPath();

    /**
     * OpenGL ES driver library name or the absolute path to it
     *
     * @return path
     */
    String glesPath();

    /**
     * {@link File} of the EGL library. You can use this to check if the library exists
     *
     * @return instance of {@link File}
     */
    File egl();

    /**
     * {@link File} of the OpenGL ES library. ou can use this to check if the library exists
     *
     * @return instance of {@link File}
     */
    File gles();

    /**
     * Set environment needed for this OpenGL ES provider
     *
     * @param envMap environment map
     */
    default void setEnvironment(Map<String, String> envMap) {
        envMap.put(ENV_EGL, eglPath());
        envMap.put(ENV_GLES, glesPath());
    }

    /**
     * Check if the current device supports this OpenGL ES provider
     *
     * @return state
     */
    boolean supported();

    /**
     * Check if the current OpenGL ES provider requires to load its libraries in a global/unrestricted namespace to avoid linker issues
     *
     * @return state
     */
    boolean requiresNamespace();

    /**
     * Native OpenGL ES provider. Doesn't do much as the wrappers already use it automatically if no EGL/GLES override was given, but we still implement this
     * for the correctness
     */
    class NativeGLESProvider implements GLESProvider {
        public String type() {
            return "Native OpenGL ES Driver";
        }
        public String eglPath() {
            return NATIVE_EGL;
        }
        public String glesPath() {
            return NATIVE_GLES;
        }
        public File egl() {
            return null;
        }
        public File gles() {
            return null;
        }
        public void setEnvironment(Map<String, String> envMap) {
        }
        public boolean supported() {
            return true; // Native GLES is always present even in a form of ANGLE (hello Samsung)
        }
        public boolean requiresNamespace() {
            return false;
        }
    }

    /**
     * System ANGLE provider. Android 15+ devices often have ANGLE libraries located in their system partition, so we can take advantage of them
     */
    class SystemAngleProvider implements GLESProvider {
        private static final String BASE_PATH = "/system/lib64/";
        public String type() {
            return "System ANGLE";
        }
        public String eglPath() {
            return egl().getAbsolutePath();
        }
        public String glesPath() {
            return gles().getAbsolutePath();
        }
        public File egl() {
            return new File(BASE_PATH, ANGLE_EGL);
        }
        public File gles() {
            return new File(BASE_PATH, ANGLE_GLES);
        }
        public boolean supported() {
            return egl().exists() && gles().exists();
        }
        public boolean requiresNamespace() {
            return true;
        }
    }

    /**
     * External ANGLE provider. Loads extracted arm64 ANGLE libraries from app files/angle.
     * Useful for using newer ANGLE, patching ANGLE to overcome OpenGL ES restrictions or when nsbypass misbehaves on this device
     */
    class ExternalAngleProvider implements GLESProvider {
        private final File angleDir;
        public ExternalAngleProvider(File angleDir) {
            this.angleDir = angleDir;
        }
        public String type() {
            return "External ANGLE";
        }
        public String eglPath() {
            return egl().getAbsolutePath();
        }
        public String glesPath() {
            return gles().getAbsolutePath();
        }
        public File egl() {
            return angleDir == null ? null : new File(angleDir, ANGLE_EGL);
        }
        public File gles() {
            return angleDir == null ? null : new File(angleDir, ANGLE_GLES);
        }
        public boolean supported() {
            File e = egl();
            File g = gles();
            return e != null && g != null && e.isFile() && g.isFile();
        }
        public boolean requiresNamespace() {
            return false;
        }
    }
    // One might add other OpenGLES providers (such as Mesa and/or bundled ANGLE), but this is not something we want right now
}
