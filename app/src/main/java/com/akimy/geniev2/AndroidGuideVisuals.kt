package com.akimy.geniev2

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.SystemClock
import android.view.Display
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal class GuideVisualFrame(val reading: ScreenReading, val bitmap: Bitmap) : AutoCloseable {
    val capturedAt = SystemClock.elapsedRealtime()
    val viewport = checkNotNull(reading.viewport)

    override fun close() = bitmap.recycle()
}

internal interface GuideVisuals {
    suspend fun capture(): GuideVisualFrame?
    suspend fun tap(reading: ScreenReading, x: Int, y: Int): Boolean
}

internal class AndroidGuideVisuals(
    private val service: AccessibilityService,
    private val observe: () -> ScreenReading?,
    private val enabled: () -> Boolean
) : GuideVisuals {
    override suspend fun capture(): GuideVisualFrame? {
        if (!enabled()) return null
        val before = observe() ?: return null
        val viewport = before.viewport?.takeUnless { it.bounds.isEmpty } ?: return null
        val raw = withTimeoutOrNull(2_000) { captureBitmap(before.screen.windowId, viewport.displayId) }
            ?: return null
        val current = observe()
        if (!enabled() || current == null || !before.sameVisualContext(current)) {
            raw.recycle()
            return null
        }
        val bounds = viewport.bounds
        if (raw.width == bounds.width && raw.height == bounds.height) return GuideVisualFrame(current, raw)
        val imageBounds = GuideRect(0, 0, raw.width, raw.height)
        return try {
            if (imageBounds.intersect(bounds) != bounds) null
            else GuideVisualFrame(current, Bitmap.createBitmap(raw, bounds.left, bounds.top, bounds.width, bounds.height))
        } finally {
            raw.recycle()
        }
    }

    override suspend fun tap(reading: ScreenReading, x: Int, y: Int): Boolean {
        if (!enabled() || observe()?.let(reading::sameVisualContext) != true) return false
        val viewport = reading.viewport ?: return false
        if (x !in viewport.bounds.left until viewport.bounds.right ||
            y !in viewport.bounds.top until viewport.bounds.bottom) return false
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val gesture = GestureDescription.Builder().setDisplayId(viewport.displayId)
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
        return withTimeoutOrNull(1_500) {
            suspendCancellableCoroutine { continuation ->
                val callback = object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription) {
                        if (continuation.isActive) continuation.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription) {
                        if (continuation.isActive) continuation.resume(false)
                    }
                }
                if (!service.dispatchGesture(gesture, callback, null)) continuation.resume(false)
            }
        } == true
    }

    private suspend fun captureBitmap(windowId: Int, displayId: Int): Bitmap? =
        suspendCancellableCoroutine { continuation ->
            val callback = object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    val buffer = screenshot.hardwareBuffer
                    val bitmap = try {
                        if (!continuation.isActive) return
                        val hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                        try {
                            hardware?.copy(Bitmap.Config.ARGB_8888, false)
                        } finally {
                            hardware?.recycle()
                        }
                    } finally {
                        buffer.close()
                    }
                    continuation.resume(bitmap) { _, image, _ -> image?.recycle() }
                }

                override fun onFailure(errorCode: Int) {
                    guideDebug { "inspect_screen screenshot unavailable code=$errorCode" }
                    if (continuation.isActive) continuation.resume(null)
                }
            }
            try {
                if (Build.VERSION.SDK_INT >= 34) {
                    service.takeScreenshotOfWindow(windowId, service.mainExecutor, callback)
                } else if (displayId == Display.DEFAULT_DISPLAY) {
                    service.takeScreenshot(displayId, service.mainExecutor, callback)
                } else {
                    continuation.resume(null)
                }
            } catch (_: SecurityException) {
                continuation.resume(null)
            }
        }
}

internal fun ScreenReading.sameVisualContext(fresh: ScreenReading): Boolean =
    screen.packageId == fresh.screen.packageId && screen.windowId == fresh.screen.windowId &&
        screen.title == fresh.screen.title && viewport != null && viewport == fresh.viewport
