package cn.whitedragon.kit.sample

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal const val INK = 0xFF2F2948.toInt()
internal const val MUTED = 0xFF6F6885.toInt()
internal const val PURPLE = 0xFF6950B6.toInt()
internal const val LIGHT = 0xFFEDE9FA.toInt()
internal const val PAPER = 0xFFF8F7FC.toInt()
internal const val WHITE = 0xFFFFFFFF.toInt()
internal const val MATCH = -1
internal const val WRAP = -2
internal fun Context.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

internal fun Context.shape(fill: Int, radius: Int, border: Int? = null) = GradientDrawable().apply {
    setColor(fill)
    cornerRadius = dp(radius).toFloat()
    if (border != null) setStroke(dp(1), border)
}

internal fun Context.label(value: String, size: Int, ink: Int = INK, bold: Boolean = false) =
    TextView(this).apply {
        text = value
        setTextColor(ink)
        textSize = size.toFloat()
        if (bold) typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        setLineSpacing(dp(3).toFloat(), 1f)
    }

internal fun Context.action(value: String, fill: Int = LIGHT, ink: Int = PURPLE, click: () -> Unit) =
    label(value, 14, ink, true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(13), dp(7), dp(13), dp(7))
        minHeight = dp(40)
        isFocusable = true
        background = RippleDrawable(ColorStateList.valueOf(0x226950B6), shape(fill, 22), null)
        setOnClickListener { click() }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Button::class.java.name
            }
        }
    }

internal fun Context.stack(horizontal: Boolean = false) = LinearLayout(this).apply {
    orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
    if (horizontal) gravity = Gravity.CENTER_VERTICAL
}

internal fun LinearLayout.put(child: View, w: Int = MATCH, h: Int = WRAP, weight: Float = 0f,
                              top: Int = 0, start: Int = 0, align: Int = -1) {
    addView(child, LinearLayout.LayoutParams(w, h, weight).apply {
        topMargin = context.dp(top)
        marginStart = context.dp(start)
        gravity = align
    })
}
