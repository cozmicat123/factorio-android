// Adapted from MojoLauncher/MojoLauncher@803b104c (mcVersionSpinner.java & InstanceAdapter.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.mojo

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.transition.Slide
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.TextView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import io.github.cozmicat123.factorio.R
import java.io.File

class SaveSpinner @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : AppCompatTextView(context, attrs, defStyleAttr) {

    data class Target(val label: String, val saveFile: File?)

    private val targets = ArrayList<Target>()
    private var selectedIndex = 0
    private var installed = false
    private var listView: ListView? = null
    private var popupWindow: PopupWindow? = null
    private var onSelectionChanged: ((Target) -> Unit)? = null
    private var onImportRequested: (() -> Unit)? = null

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = targets.size
        override fun getItem(position: Int): Target = targets[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val tv = (convertView as? TextView) ?: LayoutInflater.from(context)
                .inflate(R.layout.item_version_profile_layout, parent, false) as TextView
            val item = targets[position]
            tv.text = item.label
            val iconRes = if (item.saveFile == null) R.drawable.ic_px_home else R.drawable.ic_px_file
            setScaledStartDrawable(tv, iconRes, R.dimen._28sdp)
            tv.setBackgroundColor(
                if (position == selectedIndex) ColorUtils.setAlphaComponent(Color.WHITE, 60)
                else Color.TRANSPARENT,
            )
            return tv
        }
    }

    init {
        val isLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimensionPixelSize(R.dimen._12ssp).toFloat())
        setTextColor(ContextCompat.getColor(context, R.color.primary_text))
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        val startPad = resources.getDimensionPixelOffset(if (isLand) R.dimen._10sdp else R.dimen._17sdp)
        val endPad = resources.getDimensionPixelOffset(R.dimen._5sdp)
        setPaddingRelative(startPad, 0, endPad, 0)
        compoundDrawablePadding = resources.getDimensionPixelOffset(if (isLand) R.dimen._10sdp else R.dimen._17sdp)

        setOnClickListener {
            if (!installed) {
                onImportRequested?.invoke()
                return@setOnClickListener
            }
            if (targets.size <= 1) return@setOnClickListener
            val pw = ensurePopupWindow()
            if (pw.isShowing) {
                pw.dismiss()
                return@setOnClickListener
            }
            val offset = -resources.getDimensionPixelOffset(R.dimen._4sdp)
            pw.showAsDropDown(this, 0, offset)
            post { listView?.setSelection(selectedIndex) }
        }
    }

    fun setOnTargetSelectedListener(listener: (Target) -> Unit) {
        onSelectionChanged = listener
    }

    fun setOnImportRequestedListener(listener: () -> Unit) {
        onImportRequested = listener
    }

    fun selectedTarget(): Target? = targets.getOrNull(selectedIndex)

    fun bind(isInstalled: Boolean, saves: List<File>, savedPath: String) {
        installed = isInstalled
        targets.clear()
        if (!isInstalled) {
            text = context.getString(R.string.main_not_imported)
            setScaledCompoundDrawables(R.drawable.ic_px_data_import, 0)
            popupWindow?.dismiss()
            return
        }
        targets += Target(context.getString(R.string.main_menu_target), null)
        for (save in saves) {
            targets += Target(save.nameWithoutExtension, save)
        }
        selectedIndex = if (savedPath.isNotBlank()) {
            targets.indexOfFirst { it.saveFile?.absolutePath == savedPath }.takeIf { it >= 0 } ?: 0
        } else {
            0
        }
        adapter.notifyDataSetChanged()
        applySelection(selectedIndex, notify = false)
    }

    private fun applySelection(position: Int, notify: Boolean) {
        selectedIndex = position.coerceIn(0, (targets.size - 1).coerceAtLeast(0))
        val target = targets.getOrNull(selectedIndex) ?: return
        text = target.label
        val startIcon = if (target.saveFile == null) R.drawable.ic_px_home else R.drawable.ic_px_file
        val endIcon = if (targets.size > 1) R.drawable.spinner_arrow else 0
        setScaledCompoundDrawables(startIcon, endIcon)
        adapter.notifyDataSetChanged()
        if (notify) onSelectionChanged?.invoke(target)
    }

    private fun setScaledCompoundDrawables(startRes: Int, endRes: Int) {
        val isLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val startSize = resources.getDimensionPixelSize(if (isLand) R.dimen._22sdp else R.dimen._28sdp)
        val endSize = resources.getDimensionPixelSize(R.dimen._12sdp)
        val start: Drawable? = if (startRes != 0) {
            ContextCompat.getDrawable(context, startRes)?.mutate()?.apply { setBounds(0, 0, startSize, startSize) }
        } else null
        val end: Drawable? = if (endRes != 0) {
            ContextCompat.getDrawable(context, endRes)?.mutate()?.apply { setBounds(0, 0, endSize, endSize) }
        } else null
        setCompoundDrawablesRelative(start, null, end, null)
    }

    private fun setScaledStartDrawable(tv: TextView, resId: Int, dimenRes: Int) {
        val sz = resources.getDimensionPixelSize(dimenRes)
        val d = ContextCompat.getDrawable(context, resId)?.mutate()?.apply { setBounds(0, 0, sz, sz) }
        tv.setCompoundDrawablesRelative(d, null, null, null)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensurePopupWindow(): PopupWindow {
        popupWindow?.let { return it }
        val lv = inflate(context, R.layout.spinner_mc_version, null) as ListView
        lv.adapter = adapter
        lv.setOnItemClickListener { _, _, position, _ ->
            popupWindow?.dismiss()
            applySelection(position, notify = true)
        }
        listView = lv
        val pw = PopupWindow(lv, MATCH_PARENT, resources.getDimensionPixelOffset(R.dimen._184sdp)).apply {
            elevation = 5f
            isClippingEnabled = false
            isOutsideTouchable = true
            isFocusable = true
            setTouchInterceptor { _, event ->
                if (event.action == MotionEvent.ACTION_OUTSIDE) {
                    dismiss()
                    true
                } else {
                    false
                }
            }
            val slide = Slide(Gravity.BOTTOM)
            enterTransition = slide
            exitTransition = slide
        }
        popupWindow = pw
        return pw
    }
}
