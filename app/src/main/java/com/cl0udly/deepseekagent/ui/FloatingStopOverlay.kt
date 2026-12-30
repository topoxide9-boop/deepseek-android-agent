package com.cl0udly.deepseekagent.ui

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import com.cl0udly.deepseekagent.R

class FloatingStopOverlay(
    private val context: Context,
    private val onStop: () -> Unit
) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var button: TextView? = null

    fun canShow(): Boolean = Settings.canDrawOverlays(context)

    fun show() {
        if (button != null || !canShow()) return
        val density = context.resources.displayMetrics.density
        val view = TextView(context).apply {
            text = context.getString(R.string.overlay_stop)
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(14, density), dp(9, density), dp(14, density), dp(9, density))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(22, density).toFloat()
                setColor(Color.parseColor("#D92D20"))
            }
            elevation = dp(6, density).toFloat()
            setOnClickListener { onStop() }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(12, density)
            y = dp(90, density)
        }
        try {
            windowManager.addView(view, params)
            button = view
        } catch (_: Exception) {
            button = null
        }
    }

    fun hide() {
        val view = button ?: return
        button = null
        try {
            windowManager.removeViewImmediate(view)
        } catch (_: Exception) {
        }
    }

    private fun dp(value: Int, density: Float): Int = (value * density + 0.5f).toInt()
}
