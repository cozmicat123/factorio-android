// Copied verbatim from MojoLauncher/MojoLauncher@803b104c (ProgressListener.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.mojo;

public interface ProgressListener {
    void onProgressStarted();
    void onProgressUpdated(int progress, int resid, Object... va);
    void onProgressEnded();
}
