// Adapted from MojoLauncher/MojoLauncher@803b104c (AccountSpinner.java & item_account.xml), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.mojo

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import io.github.cozmicat123.factorio.R

class MojoHeaderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {
    private val underlinePaint = Paint().apply {
        color = ContextCompat.getColor(context, R.color.minebutton_color)
        strokeWidth = resources.getDimensionPixelOffset(R.dimen._2sdp).toFloat()
    }
    private val titleView: TextView

    init {
        setWillNotDraw(false)
        setBackgroundColor(ContextCompat.getColor(context, R.color.background_status_bar))
        inflate(context, R.layout.view_mojo_header, this)
        titleView = findViewById(R.id.header_title)
        val iconSize = resources.getDimensionPixelSize(R.dimen._28sdp)
        val icon = ContextCompat.getDrawable(context, R.mipmap.ic_launcher)?.mutate()?.apply {
            setBounds(0, 0, iconSize, iconSize)
        }
        titleView.setCompoundDrawablesRelative(icon, null, null, null)
    }

    fun setTitle(title: String) {
        titleView.text = title
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val y = height - underlinePaint.strokeWidth / 2f
        canvas.drawLine(0f, y, width.toFloat(), y, underlinePaint)
    }
}
