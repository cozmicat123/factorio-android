// Copied & adapted from MojoLauncher/MojoLauncher@803b104c (BaseActivity.java), LGPL-3.0.
package io.github.cozmicat123.factorio;

import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import io.github.cozmicat123.factorio.core.system.Settings;
import io.github.cozmicat123.factorio.core.system.WindowInsetsHelper;

public abstract class BaseActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowInsetsHelper.setInsetsMode(this, setFullscreen(), shouldIgnoreNotch());
    }

    /** @return Whether the activity should be set as a fullscreen one */
    public boolean setFullscreen() {
        return true;
    }

    @Override
    public void startActivity(Intent i) {
        super.startActivity(i);
    }

    @Override
    protected void onPostResume() {
        super.onPostResume();
        WindowInsetsHelper.setInsetsMode(this, setFullscreen(), shouldIgnoreNotch());
    }

    @Override
    public void onMultiWindowModeChanged(boolean isInMultiWindowMode) {
        super.onMultiWindowModeChanged(isInMultiWindowMode);
        onMultiWindowModeChangedInner();
    }

    @Override
    public void onMultiWindowModeChanged(boolean isInMultiWindowMode, @NonNull Configuration newConfig) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig);
        onMultiWindowModeChangedInner();
    }

    private void onMultiWindowModeChangedInner() {
        boolean wantsFullscreen = setFullscreen();
        if (wantsFullscreen) {
            WindowInsetsHelper.setInsetsMode(this, true, shouldIgnoreNotch());
        }
    }

    /** @return Whether or not the notch should be ignored */
    protected boolean shouldIgnoreNotch() {
        return new Settings(this).getIgnoreNotch();
    }
}
