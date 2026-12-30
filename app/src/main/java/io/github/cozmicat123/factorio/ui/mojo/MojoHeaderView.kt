// Adapted from MojoLauncher/MojoLauncher@803b104c (AccountSpinner.java top bar), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.mojo

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import io.github.cozmicat123.factorio.R

class MojoHeaderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {
    private val underlinePaint = Paint().apply {
        color = ContextCompat.getColor(context, R.color.minebutton_color)
        strokeWidth = resources.getDimensionPixelOffset(R.dimen._2sdp).toFloat()
    }
    private val titleView: TextView
    private val subtitleView: TextView

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        setWillNotDraw(false)
        setBackgroundColor(ContextCompat.getColor(context, R.color.background_status_bar))
        val padStart = resources.getDimensionPixelOffset(R.dimen._14sdp)
        val padEnd = resources.getDimensionPixelOffset(R.dimen._52sdp)
        setPaddingRelative(padStart, 0, padEnd, 0)
        inflate(context, R.layout.view_mojo_header, this)
        titleView = findViewById(R.id.header_title)
        subtitleView = findViewById(R.id.header_subtitle)
    }

    fun setStatus(title: String, subtitle: String) {
        titleView.text = title
        subtitleView.text = subtitle
        subtitleView.visibility = if (subtitle.isBlank()) GONE else VISIBLE
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val y = height - underlinePaint.strokeWidth / 2f
        canvas.drawLine(0f, y, width.toFloat(), y, underlinePaint)
    }
}
