package com.akimy.geniev2

internal data class GuideRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val centerY get() = top + height / 2
    val isEmpty get() = width <= 0 || height <= 0
    val area get() = width.toLong() * height

    fun intersect(other: GuideRect): GuideRect? =
        GuideRect(maxOf(left, other.left), maxOf(top, other.top), minOf(right, other.right), minOf(bottom, other.bottom))
            .takeUnless { it.isEmpty }

    fun translate(x: Int, y: Int) = GuideRect(left + x, top + y, right + x, bottom + y)
}

internal data class GuideViewport(val bounds: GuideRect, val displayId: Int, val density: Float)
