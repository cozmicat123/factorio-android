// Copied & adapted from MojoLauncher/MojoLauncher@803b104c (LauncherMenuButton.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.mojo;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatButton;

import io.github.cozmicat123.factorio.R;

public class LauncherMenuButton extends AppCompatButton {

    public LauncherMenuButton(@NonNull Context context) {
        super(context);
        setSettings();
    }
    public LauncherMenuButton(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setSettings();
    }


    /** Set style stuff */
    private void setSettings(){
        Resources resources = getContext().getResources();

        int padding = resources.getDimensionPixelSize(R.dimen._22sdp);
        setCompoundDrawablePadding(padding);
        setPaddingRelative(padding, 0, 0, 0);
        setGravity(Gravity.CENTER_VERTICAL);

        setTextSize(TypedValue.COMPLEX_UNIT_PX, getResources().getDimensionPixelSize(R.dimen._12ssp));

        // Set compound start drawable size to exact Mojo _30sdp
        int iconSize = resources.getDimensionPixelSize(R.dimen._30sdp);
        Drawable[] drawables = getCompoundDrawablesRelative();
        if (drawables[0] != null) {
            drawables[0] = drawables[0].mutate();
            drawables[0].setBounds(0, 0, iconSize, iconSize);
            setCompoundDrawablesRelative(drawables[0], drawables[1], drawables[2], drawables[3]);
        }
    }
}
