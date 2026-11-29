package com.akimy.geniev2

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.ViewConfiguration
import kotlin.coroutines.resume
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class SwipeDirection { UP, DOWN, LEFT, RIGHT }

internal sealed interface GuideTouch {
    data class Swipe(val direction: SwipeDirection) : GuideTouch
    data class Press(val target: Selection, val doubleTap: Boolean) : GuideTouch
    data class Drag(val from: Selection, val to: Selection) : GuideTouch
    data class Zoom(val inward: Boolean) : GuideTouch
}

/** Dispatches gestures within the current app window after checking any selected controls again. */
internal class AndroidGuideTouch(
    private val service: AccessibilityService,
    private val observe: () -> ScreenReading?,
    private val enabled: () -> Boolean
) {
    private data class Point(val x: Float, val y: Float) {
        fun path(to: Point = this) = Path().apply {
            moveTo(x, y)
            if (to != this@Point) lineTo(to.x, to.y)
        }
    }

    suspend fun perform(reading: ScreenReading, action: GuideTouch): Boolean {
        if (!enabled()) return false
        val fresh = observe() ?: return false
        val viewport = fresh.viewport?.takeUnless { it.bounds.isEmpty } ?: return false
        if (!reading.sameWindow(fresh)) return false
        fun targetCenter(target: Selection): Point? {
            val bounds = target.reading.resolve(target.target, fresh, target.fromScreenshot)?.bounds
                ?.intersect(viewport.bounds) ?: return null
            return bounds.point(.5f, .5f)
        }

        val bounds = viewport.bounds
        val display = viewport.displayId
        return when (action) {
            is GuideTouch.Swipe -> {
                val (from, to) = when (action.direction) {
                    SwipeDirection.UP -> bounds.point(.5f, .75f) to bounds.point(.5f, .25f)
                    SwipeDirection.DOWN -> bounds.point(.5f, .25f) to bounds.point(.5f, .75f)
                    SwipeDirection.LEFT -> bounds.point(.75f, .5f) to bounds.point(.25f, .5f)
                    SwipeDirection.RIGHT -> bounds.point(.25f, .5f) to bounds.point(.75f, .5f)
                }
                dispatch(display, Stroke(from, to, duration = 360).build())
            }
            is GuideTouch.Press -> {
                val point = targetCenter(action.target) ?: return false
                if (action.doubleTap) {
                    dispatch(display, Stroke(point, duration = 55).build(),
                        Stroke(point, start = 140, duration = 55).build())
                } else {
                    dispatch(display, Stroke(point, duration = longPressDuration()).build())
                }
            }
            is GuideTouch.Drag -> {
                val from = targetCenter(action.from) ?: return false
                val to = targetCenter(action.to) ?: return false
                if (from == to) return false
                drag(reading, display, from, to)
            }
            is GuideTouch.Zoom -> {
                val inner = .10f
                val outer = .27f
                val from = if (action.inward) outer else inner
                val to = if (action.inward) inner else outer
                dispatch(display,
                    Stroke(bounds.point(.5f - from, .5f), bounds.point(.5f - to, .5f), duration = 430).build(),
                    Stroke(bounds.point(.5f + from, .5f), bounds.point(.5f + to, .5f), duration = 430).build())
            }
        }
    }

    private data class Stroke(val from: Point, val to: Point = from, val start: Long = 0, val duration: Long) {
        fun build(willContinue: Boolean = false) =
            GestureDescription.StrokeDescription(from.path(to), start, duration, willContinue)
    }

    private fun GuideRect.point(x: Float, y: Float) = Point(left + width * x, top + height * y)

    private fun longPressDuration() = ViewConfiguration.getLongPressTimeout().toLong() + 100L

    private suspend fun drag(reading: ScreenReading, display: Int, from: Point, to: Point): Boolean {
        val caller = currentCoroutineContext()[Job]
        return withContext(NonCancellable) {
            val hold = Stroke(from, duration = longPressDuration()).build(willContinue = true)
            if (!dispatch(display, hold)) return@withContext false
            val move = caller?.isActive != false && enabled() && observe()?.let(reading::sameWindow) == true
            val end = if (move) to else from
            val released = dispatch(display, hold.continueStroke(from.path(end), 0, if (move) 520 else 30, false))
            move && released
        }
    }

    private suspend fun dispatch(display: Int, vararg strokes: GestureDescription.StrokeDescription): Boolean =
        withTimeoutOrNull(3_000) {
            suspendCancellableCoroutine { continuation ->
                val builder = GestureDescription.Builder().setDisplayId(display)
                strokes.forEach(builder::addStroke)
                val callback = object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription) {
                        if (continuation.isActive) continuation.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription) {
                        if (continuation.isActive) continuation.resume(false)
                    }
                }
                if (!service.dispatchGesture(builder.build(), callback, null)) continuation.resume(false)
            }
        } == true
}
