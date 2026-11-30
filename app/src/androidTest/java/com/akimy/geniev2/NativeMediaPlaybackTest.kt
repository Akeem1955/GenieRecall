package com.akimy.geniev2

import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeMediaPlaybackTest {
    @Test fun playerUsesTheWholeDisplayAndTappingRevealsSizingAndPlaybackOptions() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val clip = File(context.cacheDir, "genie-player-verification.mp4")
        assumeTrue(clip.isFile)
        val activity = instrumentation.startActivitySync(VideoPlayerActivity.intent(context,
            Uri.fromFile(clip), "Immersive playback test", VideoCaptionEngine.VOSK, captions = false)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as VideoPlayerActivity
        try {
            val window = activity.window
            val decor = window.decorView
            var playerView: PlayerView? = null
            var x = 0f
            var y = 0f
            awaitCheck("The app did not obtain a full-display window with immersive bars") {
                var fullscreen = false
                instrumentation.runOnMainSync {
                    playerView = findPlayer(decor)
                    val bounds = activity.windowManager.maximumWindowMetrics.bounds
                    val insets = decor.rootWindowInsets
                    val location = IntArray(2).also(decor::getLocationOnScreen)
                    fullscreen = activity.hasWindowFocus() && insets != null &&
                        !insets.isVisible(WindowInsets.Type.statusBars()) && !insets.isVisible(WindowInsets.Type.navigationBars()) &&
                        location[0] == bounds.left && location[1] == bounds.top &&
                        decor.width == bounds.width() && decor.height == bounds.height() &&
                        playerView?.width == decor.width && playerView?.height == decor.height &&
                        (playerView?.player?.videoSize?.width ?: 0) > 0
                    x = decor.width / 2f
                    y = decor.height / 2f
                }
                fullscreen
            }

            fun currentFrames(): Pair<Rect, Rect> {
                lateinit var frames: Pair<Rect, Rect>
                instrumentation.runOnMainSync {
                    val view = requireNotNull(playerView)
                    val content = view.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
                    frames = view.screenBounds() to content.screenBounds()
                }
                return frames
            }
            instrumentation.waitForIdleSync()
            val fittedFrames = currentFrames()

            val automation = instrumentation.uiAutomation
            assertNull(findLabel(automation.rootInActiveWindow, "Fill screen"))
            val downTime = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
            }
            awaitCheck("Tapping did not reveal playback controls") {
                findLabel(automation.rootInActiveWindow, "Fill screen") != null
            }
            fun click(label: String) = findLabel(automation.rootInActiveWindow, label)
                ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            if (findLabel(automation.rootInActiveWindow, "Pause") != null) assertTrue(click("Pause"))
            assertEquals("Playback controls moved or resized the video", fittedFrames, currentFrames())
            assertTrue(click("Fill screen"))
            awaitCheck("Fill did not resize the video inside the full-display player") {
                var filled = false
                instrumentation.runOnMainSync {
                    val content = playerView?.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
                    filled = playerView?.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM && content != null &&
                        content.width >= decor.width - 1 && content.height >= decor.height - 1
                }
                filled
            }
            assertTrue(click("Fit video"))
            awaitCheck("Fit did not restore the video frame") { currentFrames() == fittedFrames }
            assertTrue(click("Audio"))
            awaitCheck("Audio options are outside the visible window") {
                val root = automation.rootInActiveWindow
                findLabel(root, "Original audio")?.isVisibleToUser == true && findLabel(root, "Done")?.isVisibleToUser == true
            }
            assertEquals("The Audio menu moved or resized the video", fittedFrames, currentFrames())
            assertTrue(click("Done"))
            awaitCheck("Captions control did not return after closing Audio") {
                findLabel(automation.rootInActiveWindow, "Captions") != null
            }
            assertTrue(click("Captions"))
            awaitCheck("Caption options are outside the visible window") {
                val root = automation.rootInActiveWindow
                findLabel(root, "Original captions")?.isVisibleToUser == true && findLabel(root, "Done")?.isVisibleToUser == true
            }
            assertEquals("The captions menu moved or resized the video", fittedFrames, currentFrames())
        } finally { instrumentation.runOnMainSync(activity::finish) }
    }

    @Test fun localVideoOpensPlaysAndSeeks() = runBlocking(Dispatchers.Main) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val clip = File(context.cacheDir, "genie-player-verification.mp4")
        assumeTrue(clip.isFile)
        val player = ExoPlayer.Builder(context).build()
        try {
            player.openVideo(Uri.fromFile(clip), 0L, true)
            withTimeout(15_000) { while (!player.isPlaying || player.currentPosition < 100) delay(60) }
            assertTrue(player.currentTracks.isTypeSupported(C.TRACK_TYPE_VIDEO))
            assertTrue(player.currentTracks.isTypeSupported(C.TRACK_TYPE_AUDIO))
            val midpoint = player.duration / 2
            assertTrue(midpoint > 500)
            player.pause()
            player.seekTo(midpoint)
            withTimeout(10_000) {
                while (player.playbackState != Player.STATE_READY || player.currentPosition < midpoint) delay(50)
            }
            assertTrue(!player.isPlaying)
        } finally { player.release() }
    }
}

private fun findPlayer(view: View): PlayerView? {
    if (view is PlayerView) return view
    if (view is ViewGroup) for (index in 0 until view.childCount) findPlayer(view.getChildAt(index))?.let { return it }
    return null
}

private fun View.screenBounds(): Rect {
    val coordinates = IntArray(2).also(::getLocationOnScreen)
    return Rect(coordinates[0], coordinates[1], coordinates[0] + width, coordinates[1] + height)
}

private fun findLabel(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
    if (node == null) return null
    if (node.text?.toString() == label || node.contentDescription?.toString() == label) return node
    for (index in 0 until node.childCount) findLabel(node.getChild(index), label)?.let { return it }
    return null
}

private fun awaitCheck(message: String, condition: () -> Boolean) {
    val end = SystemClock.elapsedRealtime() + 30_000L
    do {
        if (condition()) return
        SystemClock.sleep(85)
    } while (SystemClock.elapsedRealtime() < end)
    throw AssertionError(message)
}
