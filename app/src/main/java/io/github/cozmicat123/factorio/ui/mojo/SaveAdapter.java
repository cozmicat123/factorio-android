// Copied & adapted from MojoLauncher/MojoLauncher@803b104c (InstanceAdapter.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.mojo;

import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import io.github.cozmicat123.factorio.R;

/*
 * Adapter for listing Factorio launch targets (Main Menu + saves) in SaveSpinner
 */
public class SaveAdapter extends BaseAdapter {
    public static final class Target {
        @NonNull public final String label;
        @Nullable public final File saveFile;

        public Target(@NonNull String label, @Nullable File saveFile) {
            this.label = label;
            this.saveFile = saveFile;
        }
    }

    private final List<Target> mTargets = new ArrayList<>();
    private int mSelectionIndex = 0;

    @Override
    public int getCount() {
        return mTargets.size();
    }

    @Override
    @Nullable
    public Target getItem(int position) {
        if (position < 0 || position >= mTargets.size()) return null;
        return mTargets.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        View v = convertView;
        if (v == null) {
            v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_version_profile_layout, parent, false);
        }
        setView((TextView) v, position, true);
        return v;
    }

    public void setView(@NonNull TextView textView, int index, boolean displaySelection) {
        Target target = getItem(index);
        if (target == null) return;
        textView.setText(target.label);

        int iconRes = target.saveFile == null ? R.drawable.ic_px_home : R.drawable.ic_px_file;
        boolean isLand = !displaySelection
                && textView.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        int startSize = textView.getResources().getDimensionPixelSize(isLand ? R.dimen._22sdp : R.dimen._28sdp);
        Drawable startDrawable = ContextCompat.getDrawable(textView.getContext(), iconRes);
        if (startDrawable != null) {
            startDrawable = startDrawable.mutate();
            startDrawable.setBounds(0, 0, startSize, startSize);
        }

        Drawable endDrawable = null;
        if (!displaySelection && mTargets.size() > 1) {
            int endSize = textView.getResources().getDimensionPixelSize(R.dimen._12sdp);
            endDrawable = ContextCompat.getDrawable(textView.getContext(), R.drawable.spinner_arrow);
            if (endDrawable != null) {
                endDrawable = endDrawable.mutate();
                endDrawable.setBounds(0, 0, endSize, endSize);
            }
        }
        textView.setCompoundDrawablesRelative(startDrawable, null, endDrawable, null);

        if (index == mSelectionIndex && displaySelection) {
            textView.setBackgroundColor(ColorUtils.setAlphaComponent(Color.WHITE, 60));
        } else if (displaySelection) {
            textView.setBackgroundColor(Color.TRANSPARENT);
        }
    }

    public void applySelectionIndex(int index) {
        mSelectionIndex = index;
    }

    public void applyTargets(@NonNull List<Target> targets, int selectedIndex) {
        mTargets.clear();
        mTargets.addAll(targets);
        mSelectionIndex = selectedIndex;
        notifyDataSetChanged();
    }
}
