// Copied & adapted from MojoLauncher/MojoLauncher@803b104c (BackButtonPreference.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.mojo;

import android.content.Context;
import android.content.ContextWrapper;
import android.util.AttributeSet;

import androidx.activity.ComponentActivity;
import androidx.preference.Preference;

import io.github.cozmicat123.factorio.R;

public class BackButtonPreference extends Preference {
    public BackButtonPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    @SuppressWarnings("unused") public BackButtonPreference(Context context) {
        this(context, null);
    }

    private void init(){
        if(getTitle() == null){
            setTitle(R.string.preference_back_title);
        }
        if(getIcon() == null){
            setIcon(R.drawable.ic_px_arrow_left);
        }
    }


    @Override
    protected void onClick() {
        Context ctx = getContext();
        while (ctx instanceof ContextWrapper) {
            if (ctx instanceof ComponentActivity) {
                ((ComponentActivity) ctx).getOnBackPressedDispatcher().onBackPressed();
                return;
            }
            ctx = ((ContextWrapper) ctx).getBaseContext();
        }
    }
}
