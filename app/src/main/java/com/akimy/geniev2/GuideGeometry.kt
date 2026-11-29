package com.akimy.geniev2

import kotlin.math.ceil

internal data class GuideRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = left + width / 2
    val centerY get() = top + height / 2
    val isEmpty get() = width <= 0 || height <= 0
    val area get() = width.toLong() * height

    fun intersect(other: GuideRect): GuideRect? =
        GuideRect(maxOf(left, other.left), maxOf(top, other.top), minOf(right, other.right), minOf(bottom, other.bottom))
            .takeUnless { it.isEmpty }

    fun translate(x: Int, y: Int) = GuideRect(left + x, top + y, right + x, bottom + y)

    fun normalizedBox(left: Int, top: Int, right: Int, bottom: Int): GuideRect? {
        if (left !in 0..1000 || top !in 0..1000 || right !in 0..1000 || bottom !in 0..1000 ||
            left >= right || top >= bottom) return null
        return GuideRect(
            this.left + width * left / 1000, this.top + height * top / 1000,
            this.left + width * right / 1000, this.top + height * bottom / 1000
        ).takeUnless { it.isEmpty }
    }
}

internal data class GuideViewport(val bounds: GuideRect, val displayId: Int, val density: Float)

internal class GuideGrid(private val bounds: GuideRect, density: Float) {
    private val cellSize = (48 * density).coerceAtLeast(1f)
    val columns = ceil(bounds.width / cellSize).toInt().coerceIn(1, 26)
    val rows = ceil(bounds.height / cellSize).toInt().coerceIn(1, 99)

    fun x(edge: Int): Int = bounds.left + bounds.width * edge / columns
    fun y(edge: Int): Int = bounds.top + bounds.height * edge / rows

    fun region(label: String): GuideRect? {
        val match = CELL.matchEntire(label.trim().uppercase()) ?: return null
        val col = match.groupValues[1].single() - 'A'
        val row = match.groupValues[2].toInt() - 1
        if (col !in 0 until columns || row !in 0 until rows) return null
        val cell = GuideRect(x(col), y(row), x(col + 1), y(row + 1))
        val margin = maxOf(cell.width, cell.height) / 2
        return GuideRect(cell.left - margin, cell.top - margin, cell.right + margin, cell.bottom + margin)
            .intersect(bounds)
    }

    private companion object {
        val CELL = Regex("([A-Z])([1-9][0-9]?)")
    }
}
