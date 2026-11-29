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
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal data class GuideVisualView(
    val jpeg: ByteArray,
    val frameId: Int,
    val columns: Int = 0,
    val rows: Int = 0,
    val regionId: Int? = null,
    val targetId: Int? = null
)

internal enum class VisualActivation { CHANGED, DELIVERED, STALE, BLOCKED, UNAVAILABLE }

/** A request owns one live screenshot, one zoomed region, and at most one tap target. */
internal class GuideVisualSession(private val source: GuideVisuals) : AutoCloseable {
    private data class Mark(val id: Int, val bounds: GuideRect)
    private data class Region(val id: Int, val bounds: GuideRect)

    private var frame: GuideVisualFrame? = null
    private var frameId = 0
    private var region: Region? = null
    private var mark: Mark? = null
    private var nextMark = 1
    private var nextRegion = 1

    suspend fun capture(): ScreenReading? {
        clear()
        frame = source.capture() ?: return null
        frameId++
        return frame?.reading
    }

    suspend fun overview(controls: Map<Int, ControlTarget>): GuideVisualView? {
        val current = currentFrame(frameId) ?: return null
        val grid = GuideGrid(current.viewport.bounds, current.viewport.density)
        val badges = controls.mapNotNull { (id, target) ->
            val bounds = target.bounds?.intersect(current.viewport.bounds) ?: return@mapNotNull null
            id to bounds
        }
        return GuideVisualView(
            renderGuideImage(current, current.viewport.bounds, badges, grid), frameId, grid.columns, grid.rows
        )
    }

    suspend fun inspectRegion(id: Int, cell: String): GuideVisualView? {
        val current = currentFrame(id) ?: return null
        val bounds = GuideGrid(current.viewport.bounds, current.viewport.density).region(cell) ?: return null
        val zoom = Region(nextRegion++, bounds)
        region = zoom
        mark = null
        return GuideVisualView(renderGuideImage(current, bounds), frameId, regionId = zoom.id)
    }

    suspend fun markTarget(
        frameId: Int, regionId: Int, box: GuideRect, blocked: (ScreenReading, GuideRect) -> Boolean
    ): GuideVisualView? {
        val current = currentFrame(frameId) ?: return null
        val zoom = region?.takeIf { it.id == regionId }?.bounds ?: return null
        val bounds = zoom.normalizedBox(box.left, box.top, box.right, box.bottom) ?: return null
        val minSide = (8 * current.viewport.density).roundToInt().coerceAtLeast(2)
        if (bounds.width < minSide || bounds.height < minSide || bounds.area * 10 > zoom.area * 9 ||
            blocked(current.reading, bounds)) return null
        val next = Mark(nextMark++, bounds)
        mark = next
        return GuideVisualView(renderGuideImage(current, zoom, listOf(next.id to bounds)), frameId,
            regionId = regionId, targetId = next.id)
    }

    suspend fun activate(frameId: Int, targetId: Int, blocked: (ScreenReading, GuideRect) -> Boolean): VisualActivation {
        val previous = currentFrame(frameId) ?: return VisualActivation.STALE
        val target = mark?.takeIf { it.id == targetId } ?: return VisualActivation.STALE
        mark = null
        try {
            val before = source.capture() ?: return VisualActivation.UNAVAILABLE
            before.use {
                if (!previous.reading.sameVisualContext(before.reading) ||
                    difference(previous, before, previous.viewport.bounds) > 7 ||
                    difference(previous, before, target.bounds) > 5) return VisualActivation.STALE
                if (blocked(before.reading, target.bounds)) return VisualActivation.BLOCKED
                if (!source.tap(before.reading, target.bounds.centerX, target.bounds.centerY)) {
                    return VisualActivation.UNAVAILABLE
                }
                repeat(2) {
                    delay(250)
                    source.capture()?.use { after ->
                        if (!before.reading.sameVisualContext(after.reading) ||
                            !before.reading.sameState(after.reading) ||
                            difference(before, after, before.viewport.bounds) > 3 ||
                            difference(before, after, target.bounds) > 5) return VisualActivation.CHANGED
                    }
                }
                return VisualActivation.DELIVERED
            }
        } finally {
            clear()
        }
    }

    private fun currentFrame(id: Int): GuideVisualFrame? =
        frame?.takeIf { id == frameId && SystemClock.elapsedRealtime() - it.capturedAt <= 45_000 }

    fun clear() {
        frame?.close()
        frame = null
        region = null
        mark = null
    }

    override fun close() = clear()
}

private suspend fun renderGuideImage(
    frame: GuideVisualFrame,
    region: GuideRect,
    marks: List<Pair<Int, GuideRect>> = emptyList(),
    grid: GuideGrid? = null
): ByteArray = withContext(Dispatchers.Default) {
    val native = frame.viewport.bounds
    val scale = (1280f / maxOf(region.width, region.height)).coerceAtMost(if (grid == null) 3f else 1f)
    val width = (region.width * scale).roundToInt().coerceAtLeast(1)
    val height = (region.height * scale).roundToInt().coerceAtLeast(1)
    val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(image)
        val src = region.translate(-native.left, -native.top)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(frame.bitmap, Rect(src.left, src.top, src.right, src.bottom),
            Rect(0, 0, width, height), paint)
        fun x(value: Int) = (value - region.left) * width.toFloat() / region.width
        fun y(value: Int) = (value - region.top) * height.toFloat() / region.height

        fun label(text: String, left: Float, top: Float, size: Float, background: Int) {
            paint.style = Paint.Style.FILL
            paint.typeface = Typeface.DEFAULT_BOLD
            paint.textSize = size
            val boxWidth = paint.measureText(text) + 8
            val boxHeight = size + 5
            val actualLeft = left.coerceIn(0f, (width - boxWidth).coerceAtLeast(0f))
            val actualTop = top.coerceIn(0f, (height - boxHeight).coerceAtLeast(0f))
            paint.color = background
            canvas.drawRoundRect(RectF(actualLeft, actualTop, actualLeft + boxWidth, actualTop + boxHeight),
                3f, 3f, paint)
            paint.color = Color.WHITE
            canvas.drawText(text, actualLeft + 4, actualTop + size, paint)
        }

        if (grid != null) {
            paint.strokeWidth = 1f
            paint.color = 0x66BDEBFF
            for (col in 1 until grid.columns) canvas.drawLine(x(grid.x(col)), 0f, x(grid.x(col)), height.toFloat(), paint)
            for (row in 1 until grid.rows) canvas.drawLine(0f, y(grid.y(row)), width.toFloat(), y(grid.y(row)), paint)
        }
        for ((id, bounds) in marks) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.5f
            paint.color = 0xFF5127E8.toInt()
            canvas.drawRect(x(bounds.left), y(bounds.top), x(bounds.right), y(bounds.bottom), paint)
            label(id.toString(), x(bounds.left), y(bounds.top), 17f, 0xFF4420C7.toInt())
        }
        if (grid != null) {
            for (col in 0 until grid.columns) {
                val center = (x(grid.x(col)) + x(grid.x(col + 1))) / 2
                label(('A' + col).toString(), center - 7, 0f, 12f, 0xDD172F44.toInt())
            }
            for (row in 0 until grid.rows) {
                val center = (y(grid.y(row)) + y(grid.y(row + 1))) / 2
                label((row + 1).toString(), 0f, center - 7, 12f, 0xDD172F44.toInt())
            }
        }
        ByteArrayOutputStream().use { bytes ->
            check(image.compress(Bitmap.CompressFormat.JPEG, 88, bytes))
            bytes.toByteArray()
        }
    } finally {
        image.recycle()
    }
}

private fun difference(first: GuideVisualFrame, second: GuideVisualFrame, bounds: GuideRect): Double {
    val origin = first.viewport.bounds
    val region = bounds.translate(-origin.left, -origin.top)
    var total = 0
    for (row in 0 until 16) {
        val y = region.top + (2 * row + 1) * region.height / 32
        for (col in 0 until 16) {
            val x = region.left + (2 * col + 1) * region.width / 32
            val a = first.bitmap.getPixel(x, y)
            val b = second.bitmap.getPixel(x, y)
            total += abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) +
                abs(Color.blue(a) - Color.blue(b))
        }
    }
    return total / (16.0 * 16.0 * 3)
}
