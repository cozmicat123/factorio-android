// Adapted from MojoLauncher/MojoLauncher@39baabb80d1c (SurfaceViewSurfaceProvider.java), LGPL-3.0.
// Native SurfaceView only (no TextureView/ASR — avoids Vulkan/Zink 90-degree pre-rotation flip).
package io.github.cozmicat123.factorio.core.runtime;

import android.content.Context;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import androidx.annotation.NonNull;

public final class SurfaceViewSurfaceProvider {
    public interface SurfaceCallback {
        void onSurfaceAvailable(Surface surface, int width, int height);
        void onSurfaceResized(int width, int height);
        void onSurfaceDestroyed();
    }

    private SurfaceView surfaceView;

    public SurfaceView create(Context context, int fixedWidth, int fixedHeight, SurfaceCallback callback) {
        surfaceView = new SurfaceView(context);
        if (fixedWidth > 0 && fixedHeight > 0) {
            surfaceView.getHolder().setFixedSize(fixedWidth, fixedHeight);
        }
        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(@NonNull SurfaceHolder holder) {
                int w = fixedWidth > 0 ? fixedWidth : surfaceView.getWidth();
                int h = fixedHeight > 0 ? fixedHeight : surfaceView.getHeight();
                callback.onSurfaceAvailable(holder.getSurface(), w, h);
            }

            @Override
            public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
                int w = fixedWidth > 0 ? fixedWidth : width;
                int h = fixedHeight > 0 ? fixedHeight : height;
                callback.onSurfaceResized(w, h);
            }

            @Override
            public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
                callback.onSurfaceDestroyed();
            }
        });
        return surfaceView;
    }

    public void updateFixedSize(int width, int height) {
        if (surfaceView != null && width > 0 && height > 0) {
            surfaceView.getHolder().setFixedSize(width, height);
        }
    }
}
