// Copied verbatim from MojoLauncher/MojoLauncher@803b104c (TaskCountListener.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.mojo;

public interface TaskCountListener {
    /**
     * @return whether to remove self after this callback.
     */
    boolean onUpdateTaskCount(int taskCount);
}
