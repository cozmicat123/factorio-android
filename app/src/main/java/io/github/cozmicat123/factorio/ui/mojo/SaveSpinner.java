// Copied & adapted from MojoLauncher/MojoLauncher@803b104c (mcVersionSpinner.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.mojo;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.transition.Slide;
import android.transition.Transition;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ListView;
import android.widget.PopupWindow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatTextView;
import androidx.core.content.ContextCompat;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import io.github.cozmicat123.factorio.R;

/**
 * Custom spinner matching MojoLauncher's mcVersionSpinner dropdown behavior for Factorio saves.
 */
public class SaveSpinner extends AppCompatTextView {
    public interface OnTargetSelectedListener {
        void onTargetSelected(@NonNull SaveAdapter.Target target);
    }

    private ListView mListView = null;
    private PopupWindow mPopupWindow = null;
    private Transition mPopupAnimation;
    private int mSelectedIndex = 0;
    private boolean mInstalled = false;

    private final SaveAdapter mSaveAdapter = new SaveAdapter();
    private OnTargetSelectedListener mTargetSelectedListener;
    private Runnable mImportRequestedListener;

    public SaveSpinner(@NonNull Context context) {
        super(context);
        init();
    }

    public SaveSpinner(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public SaveSpinner(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    public void setOnTargetSelectedListener(@Nullable OnTargetSelectedListener listener) {
        mTargetSelectedListener = listener;
    }

    public void setOnImportRequestedListener(@Nullable Runnable listener) {
        mImportRequestedListener = listener;
    }

    @Nullable
    public SaveAdapter.Target getSelectedTarget() {
        return mSaveAdapter.getItem(mSelectedIndex);
    }

    public void bind(boolean isInstalled, @NonNull List<File> saves, @NonNull String savedPath) {
        mInstalled = isInstalled;
        if (!isInstalled) {
            mSaveAdapter.applyTargets(new ArrayList<>(), 0);
            setText(R.string.main_not_imported);
            boolean isLand = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
            int startSize = getResources().getDimensionPixelSize(isLand ? R.dimen._22sdp : R.dimen._28sdp);
            Drawable icon = ContextCompat.getDrawable(getContext(), R.drawable.ic_px_data_import);
            if (icon != null) {
                icon = icon.mutate();
                icon.setBounds(0, 0, startSize, startSize);
            }
            setCompoundDrawablesRelative(icon, null, null, null);
            hidePopup(false);
            return;
        }

        List<SaveAdapter.Target> targets = new ArrayList<>(saves.size() + 1);
        targets.add(new SaveAdapter.Target(getContext().getString(R.string.main_menu_target), null));
        int chosen = 0;
        for (File save : saves) {
            String name = save.getName();
            if (name.endsWith(".zip")) name = name.substring(0, name.length() - 4);
            targets.add(new SaveAdapter.Target(name, save));
            if (!savedPath.isEmpty() && save.getAbsolutePath().equals(savedPath)) {
                chosen = targets.size() - 1;
            }
        }
        mSaveAdapter.applyTargets(targets, chosen);
        setSelection(chosen);
    }

    public void setProfileSelection(int position) {
        setSelection(position);
        SaveAdapter.Target selected = mSaveAdapter.getItem(position);
        if (selected != null && mTargetSelectedListener != null) {
            mTargetSelectedListener.onTargetSelected(selected);
        }
    }

    public void setSelection(int position) {
        if (mSaveAdapter.getCount() == 0) return;
        int clamped = Math.max(0, Math.min(position, mSaveAdapter.getCount() - 1));
        if (mListView != null) mListView.setSelection(clamped);
        mSelectedIndex = clamped;
        mSaveAdapter.applySelectionIndex(mSelectedIndex);
        mSaveAdapter.setView(this, mSelectedIndex, false);
        mSaveAdapter.notifyDataSetChanged();
    }

    private void init() {
        boolean isLand = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        setTextSize(TypedValue.COMPLEX_UNIT_PX, getResources().getDimensionPixelSize(R.dimen._12ssp));
        setTextColor(ContextCompat.getColor(getContext(), R.color.primary_text));
        setGravity(Gravity.CENTER_VERTICAL);
        setMaxLines(1);
        setEllipsize(TextUtils.TruncateAt.END);
        int startPadding = getContext().getResources().getDimensionPixelOffset(isLand ? R.dimen._10sdp : R.dimen._17sdp);
        int endPadding = getContext().getResources().getDimensionPixelOffset(R.dimen._5sdp);
        setPaddingRelative(startPadding, 0, endPadding, 0);
        setCompoundDrawablePadding(startPadding);

        // Popup window behavior
        setOnClickListener(new OnClickListener() {
            final int offset = -getContext().getResources().getDimensionPixelOffset(R.dimen._4sdp);

            @Override
            public void onClick(View v) {
                if (!mInstalled) {
                    if (mImportRequestedListener != null) mImportRequestedListener.run();
                    return;
                }
                if (mSaveAdapter.getCount() <= 1) return;
                if (mPopupWindow == null) getPopupWindow();

                if (mPopupWindow.isShowing()) {
                    mPopupWindow.dismiss();
                    return;
                }
                mPopupWindow.showAsDropDown(SaveSpinner.this, 0, offset);
                // Post() is required for the layout inflation phase
                post(() -> {
                    if (mListView != null) mListView.setSelection(mSelectedIndex);
                });
            }
        });
    }

    @Override
    protected void onDetachedFromWindow() {
        hidePopup(false);
        super.onDetachedFromWindow();
    }

    @SuppressLint("ClickableViewAccessibility")
    private void getPopupWindow() {
        mListView = (ListView) inflate(getContext(), R.layout.spinner_mc_version, null);
        mListView.setAdapter(mSaveAdapter);
        mListView.setOnItemClickListener((parent, view, position, id) -> {
            hidePopup(true);
            setProfileSelection(position);
        });

        mPopupWindow = new PopupWindow(mListView, MATCH_PARENT, getContext().getResources().getDimensionPixelOffset(R.dimen._184sdp));
        mPopupWindow.setElevation(5);
        mPopupWindow.setClippingEnabled(false);

        // Block clicking outside of the popup window
        mPopupWindow.setOutsideTouchable(true);
        mPopupWindow.setFocusable(true);
        mPopupWindow.setTouchInterceptor((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_OUTSIDE) {
                mPopupWindow.dismiss();
                return true;
            }
            return false;
        });

        // Custom animation, nice slide in
        mPopupAnimation = new Slide(Gravity.BOTTOM);
        mPopupWindow.setEnterTransition(mPopupAnimation);
        mPopupWindow.setExitTransition(mPopupAnimation);
    }

    private void hidePopup(boolean animate) {
        if (mPopupWindow == null || !mPopupWindow.isShowing()) return;
        if (!animate) {
            mPopupWindow.setEnterTransition(null);
            mPopupWindow.setExitTransition(null);
            mPopupWindow.dismiss();
            mPopupWindow.setEnterTransition(mPopupAnimation);
            mPopupWindow.setExitTransition(mPopupAnimation);
        } else {
            mPopupWindow.dismiss();
        }
    }
}
