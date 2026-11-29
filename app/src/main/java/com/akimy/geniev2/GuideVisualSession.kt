package com.akimy.geniev2

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class GuideScreenshot(val jpeg: ByteArray, val ids: List<Int>)

/** Box IDs are single-use and always point to a node from the captured window. */
internal class GuideVisualSession(private val source: GuideVisuals) {
    private data class Marks(
        val reading: ScreenReading,
        val capturedAt: Long,
        val targets: Map<Int, ControlTarget>
    )

    private var marks: Marks? = null
    private var nextId = 1

    suspend fun capture(): GuideScreenshot? {
        clear()
        val frame = source.capture() ?: return null
        frame.use {
            val viewport = frame.viewport.bounds
            val targets = frame.reading.visualTargets.filter { it.clickable && it.bounds != null }
                .distinctBy { it.bounds }
                .mapNotNull { target -> target.bounds?.intersect(viewport)?.let { target to it } }
                .associateBy { nextId++ }
            val jpeg = renderScreenshot(frame, targets.mapValues { it.value.second })
            marks = Marks(frame.reading, frame.capturedAt, targets.mapValues { it.value.first })
            return GuideScreenshot(jpeg, targets.keys.toList())
        }
    }
    fun selection(id: Int): Selection? {
        val current = marks?.takeIf { SystemClock.elapsedRealtime() - it.capturedAt <= 45_000 } ?: return null
        val target = current.targets[id] ?: return null
        return Selection(current.reading, target, fromScreenshot = true)
    }

    fun clear() {
        marks = null
    }
}

private suspend fun renderScreenshot(frame: GuideVisualFrame, marks: Map<Int, GuideRect>): ByteArray =
    withContext(Dispatchers.Default) {
        val region = frame.viewport.bounds
        val scale = (1440f / maxOf(region.width, region.height)).coerceAtMost(1f)
        val width = (region.width * scale).roundToInt().coerceAtLeast(1)
        val height = (region.height * scale).roundToInt().coerceAtLeast(1)
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(image)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(frame.bitmap, null, Rect(0, 0, width, height), paint)
            fun x(value: Int) = (value - region.left) * width.toFloat() / region.width
            fun y(value: Int) = (value - region.top) * height.toFloat() / region.height

            for ((id, bounds) in marks) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.5f
                paint.color = 0xFF5127E8.toInt()
                canvas.drawRect(x(bounds.left), y(bounds.top), x(bounds.right), y(bounds.bottom), paint)

                paint.style = Paint.Style.FILL
                paint.typeface = Typeface.DEFAULT_BOLD
                paint.textSize = (width / 32f).coerceIn(13f, 26f)
                val text = id.toString()
                val badgeWidth = paint.measureText(text) + 8
                val badgeHeight = paint.textSize + 5
                val left = x(bounds.left).coerceIn(0f, (width - badgeWidth).coerceAtLeast(0f))
                val top = y(bounds.top).coerceIn(0f, (height - badgeHeight).coerceAtLeast(0f))
                paint.color = 0xFF4420C7.toInt()
                canvas.drawRoundRect(RectF(left, top, left + badgeWidth, top + badgeHeight), 3f, 3f, paint)
                paint.color = Color.WHITE
                canvas.drawText(text, left + 4, top + paint.textSize, paint)
            }
            ByteArrayOutputStream().use { bytes ->
                check(image.compress(Bitmap.CompressFormat.JPEG, 88, bytes))
                bytes.toByteArray()
            }
        } finally {
            image.recycle()
        }
    }
