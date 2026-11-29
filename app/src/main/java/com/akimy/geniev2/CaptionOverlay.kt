package com.akimy.geniev2

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.roundToInt

internal class CaptionOverlay(private val service: AccessibilityService) {
    private val windows = service.getSystemService(WindowManager::class.java)
    private var caption: TextView? = null

    fun show(text: String) {
        if (text.isBlank()) {
            close()
            return
        }
        val existing = caption
        if (existing != null) {
            existing.text = text
            return
        }
        val dp = service.resources.displayMetrics.density
        val newView = TextView(service).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 19f
            gravity = Gravity.CENTER
            maxLines = 4
            ellipsize = android.text.TextUtils.TruncateAt.START
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            val padding = (10 * dp).roundToInt()
            setPadding(padding, padding, padding, padding)
            background = GradientDrawable().apply {
                cornerRadius = 12 * dp
                setColor(Color.argb(230, 15, 19, 21))
            }
        }
        val layout = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_SECURE, PixelFormat.TRANSLUCENT)
        layout.gravity = Gravity.BOTTOM
        layout.y = (88 * dp).roundToInt()
        try {
            windows.addView(newView, layout)
            caption = newView
        } catch (_: WindowManager.BadTokenException) {
            // Android can revoke the accessibility window token as the service disconnects.
        }
    }

    fun close() {
        val view = caption ?: return
        caption = null
        runCatching { windows.removeViewImmediate(view) }
    }
}
