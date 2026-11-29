package com.akimy.geniev2

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.flow.combine
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal enum class GuidePhase { WAKING, LISTENING, THINKING, MOVING, SPEAKING }

internal enum class GuideIndicator { IDLE, SETUP, WAKING, LISTENING, THINKING, MOVING, SPEAKING, NOTICE }

internal data class GuideCapture(val wake: Boolean, val muted: Boolean, val levels: List<Float>)
internal data class GuideWave(
    val label: String,
    val levels: List<Float> = emptyList(),
    val indicator: GuideIndicator = GuideIndicator.SETUP
)

/** Draw a peak envelope from exactly the PCM sent to Vosk. */
internal fun guideLevels(samples: ShortArray, count: Int): List<Float> {
    val size = count.coerceIn(0, samples.size)
    if (size == 0) return emptyList()
    val bars = minOf(size, 24)
    return List(bars) { index ->
        var peak = 0
        for (sample in index * size / bars until (index + 1) * size / bars) {
            peak = maxOf(peak, abs(samples[sample].toInt()))
        }
        sqrt(peak / 32768f)
    }
}

internal fun GenieApp.guideWave() =
    combine(serviceConnected, guideVoiceInput, guideStatus, guideCapture, guidePhase) {
            connected, input, status, capture, phase ->
        guidePresentation(connected, input != null, status, capture, phase)
    }

internal fun guidePresentation(
    connected: Boolean,
    micReady: Boolean,
    status: String,
    capture: GuideCapture?,
    phase: GuidePhase?
): GuideWave = when {
    !connected -> GuideWave("Accessibility service is off", indicator = GuideIndicator.IDLE)
    capture?.muted == true -> GuideWave("Microphone muted by Android", indicator = GuideIndicator.NOTICE)
    phase == GuidePhase.WAKING -> GuideWave("Waking up…", indicator = GuideIndicator.WAKING)
    phase == GuidePhase.MOVING -> GuideWave("Navigating…", indicator = GuideIndicator.MOVING)
    phase == GuidePhase.THINKING -> GuideWave("Thinking…", indicator = GuideIndicator.THINKING)
    phase == GuidePhase.SPEAKING -> GuideWave("Speaking…", indicator = GuideIndicator.SPEAKING)
    capture?.wake == false -> GuideWave("Listening…", capture.levels, GuideIndicator.LISTENING)
    phase == GuidePhase.LISTENING -> GuideWave("Opening microphone…")
    capture?.wake == true && status.isBlank() -> GuideWave("Waiting for “Gemma”", capture.levels, GuideIndicator.IDLE)
    status == GUIDE_MIC_STARTING -> GuideWave("Initializing…")
    status.isNotBlank() -> GuideWave(status, indicator = GuideIndicator.NOTICE)
    micReady -> GuideWave("Preparing microphone…")
    else -> GuideWave("Wake word is off", indicator = GuideIndicator.IDLE)
}

@Composable
internal fun GuideVoiceMeter(app: GenieApp) {
    val meter = remember(app) { app.guideWave() }
    val wave by meter.collectAsState(GuideWave("Checking voice navigation"))
    val color = MaterialTheme.colorScheme.primary.toArgb()
    AndroidView(
        factory = { WaveformView(it) },
        modifier = Modifier.fillMaxWidth().height(36.dp),
        update = { it.show(wave.levels, color) }
    )
    Text(wave.label, style = MaterialTheme.typography.bodyMedium)
}

private class WaveformView(context: Context) : View(context) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private var peaks = emptyList<Float>()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun show(levels: List<Float>, color: Int) {
        if (levels == peaks && color == line.color) return
        peaks = levels
        line.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val step = width / 24f
        line.strokeWidth = (step * .42f).coerceAtLeast(1f)
        val center = height / 2f
        repeat(24) { index ->
            val x = step * (index + .5f)
            val peak = peaks.getOrNull(index) ?: 0f
            val half = (center - line.strokeWidth).coerceAtLeast(0f) * peak
            canvas.drawLine(x, center - half, x, center + half, line)
        }
    }
}

internal class GuideWaveOverlay(private val service: AccessibilityService, onDescribe: () -> Unit) {
    private val windows = service.getSystemService(WindowManager::class.java)
    private val badge = LinearLayout(service).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        minimumWidth = dp(48)
        isFocusable = true
        setOnClickListener { onDescribe() }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
    }
    private val background = GradientDrawable().apply { cornerRadius = dp(32).toFloat() }
    private val dotBackground = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val character = TextView(service).apply {
        text = "🧞"
        textSize = 23f
        gravity = Gravity.CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val dot = View(service).apply { background = dotBackground }
    private val meter = WaveformView(service)
    private val label = TextView(service).apply {
        setTextColor(Color.WHITE)
        textSize = 16f
        maxLines = 2
        maxWidth = dp(192)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val detail = LinearLayout(service).apply {
        orientation = LinearLayout.VERTICAL
        addView(label)
        addView(meter, LinearLayout.LayoutParams(dp(112), dp(13)))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    private var attached = false
    private var shown: GuideIndicator? = null

    init {
        badge.background = background
        badge.addView(character, LinearLayout.LayoutParams(dp(48), dp(48)))
        badge.addView(dot, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(12) })
        badge.addView(detail, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    fun show(wave: GuideWave) {
        val idle = wave.indicator == GuideIndicator.IDLE
        val listening = wave.indicator == GuideIndicator.LISTENING
        if (shown != wave.indicator) {
            shown = wave.indicator
            character.visibility = if (idle) View.VISIBLE else View.GONE
            dot.visibility = if (idle) View.GONE else View.VISIBLE
            detail.visibility = if (idle) View.GONE else View.VISIBLE
            meter.visibility = if (listening) View.VISIBLE else View.GONE
            background.setColor(if (idle) Color.rgb(76, 63, 166) else Color.rgb(24, 24, 24))
            dotBackground.setColor(indicatorColor(wave.indicator))
            badge.setPaddingRelative(if (idle) 0 else dp(14), if (idle) 0 else dp(7),
                if (idle) 0 else dp(14), if (idle) 0 else dp(7))
            if (attached && ValueAnimator.areAnimatorsEnabled()) {
                badge.animate().cancel()
                badge.alpha = .76f
                badge.animate().alpha(1f).setDuration(160).start()
            }
        }
        if (!idle && label.text != wave.label) label.text = wave.label
        if (listening) meter.show(wave.levels, indicatorColor(wave.indicator))
        val description = "Genie. ${wave.label} Hear this screen."
        if (badge.contentDescription != description) badge.contentDescription = description
        if (attached) return
        val layout = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = dp(14)
            y = dp(156)
        }
        try {
            windows.addView(badge, layout)
            attached = true
        } catch (_: WindowManager.BadTokenException) {
            // The window can disappear while Android disconnects the service.
        }
    }

    fun close() {
        if (!attached) return
        attached = false
        badge.animate().cancel()
        badge.alpha = 1f
        runCatching { windows.removeViewImmediate(badge) }
    }

    private fun dp(value: Int) = (value * service.resources.displayMetrics.density).roundToInt()

    private fun indicatorColor(state: GuideIndicator): Int = when (state) {
        GuideIndicator.IDLE, GuideIndicator.SETUP -> Color.rgb(121, 104, 255)
        GuideIndicator.WAKING, GuideIndicator.NOTICE -> Color.rgb(251, 188, 5)
        GuideIndicator.LISTENING -> Color.rgb(234, 67, 53)
        GuideIndicator.THINKING -> Color.rgb(66, 133, 244)
        GuideIndicator.MOVING, GuideIndicator.SPEAKING -> Color.rgb(52, 168, 83)
    }
}
