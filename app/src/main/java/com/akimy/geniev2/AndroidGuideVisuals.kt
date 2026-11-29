package com.akimy.geniev2

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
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

internal fun interface GuideVisuals {
    suspend fun capture(): GuideVisualFrame?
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
        if (!enabled() || current == null || !before.sameWindow(current) ||
            before.visualTargets != current.visualTargets) {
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
                    guideDebug { "take_screenshot unavailable code=$errorCode" }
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
