// Adapted from MojoLauncher/MojoLauncher@803b104c (AccountSpinner.java & item_account.xml), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.mojo;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import io.github.cozmicat123.factorio.R;

public class MojoHeaderView extends FrameLayout {
    private final Paint mLoginBarPaint = new Paint();
    private TextView mTitleView;

    public MojoHeaderView(@NonNull Context context) {
        super(context);
        init();
    }

    public MojoHeaderView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public MojoHeaderView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        setWillNotDraw(false);
        setBackgroundColor(ContextCompat.getColor(getContext(), R.color.background_status_bar));
        mLoginBarPaint.setColor(ContextCompat.getColor(getContext(), R.color.minebutton_color));
        mLoginBarPaint.setStrokeWidth(getResources().getDimensionPixelOffset(R.dimen._2sdp));

        inflate(getContext(), R.layout.view_mojo_header, this);
        mTitleView = findViewById(R.id.header_title);

        int iconSize = getResources().getDimensionPixelSize(R.dimen._28sdp);
        Drawable icon = ContextCompat.getDrawable(getContext(), R.mipmap.ic_launcher);
        if (icon != null) {
            icon = icon.mutate();
            icon.setBounds(0, 0, iconSize, iconSize);
        }
        mTitleView.setCompoundDrawablesRelative(icon, null, null, null);
    }

    public void setTitle(@NonNull CharSequence title) {
        mTitleView.setText(title);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        float bottom = getHeight() - mLoginBarPaint.getStrokeWidth() / 2f;
        canvas.drawLine(0f, bottom, getWidth(), bottom, mLoginBarPaint);
    }
}
