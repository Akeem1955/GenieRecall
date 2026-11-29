package com.akimy.geniev2

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GuideVisualSessionTest {
    @Test fun visualTapUsesTheMarkedFreshTargetAndVerifiesTheChange() = runBlocking {
        val bounds = GuideRect(50, 100, 434, 868)
        val screen = Screen("Canvas fixture", emptyList(), emptyList(), Controls(0, 0, false), 1,
            "example.canvas", 42)
        val reading = ScreenReading(screen, emptyList(), GuideViewport(bounds, 0, 1f))
        var color = Color.BLUE
        var taps = 0
        val source = object : GuideVisuals {
            override suspend fun capture(): GuideVisualFrame {
                val bitmap = Bitmap.createBitmap(bounds.width, bounds.height, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(color)
                return GuideVisualFrame(reading, bitmap)
            }

            override suspend fun tap(reading: ScreenReading, x: Int, y: Int): Boolean {
                assertEquals(122, x)
                assertEquals(172, y)
                taps++
                color = Color.RED
                return true
            }
        }
        val unrelated = GuideRect(250, 250, 750, 750)
        GuideVisualSession(source).use { session ->
            assertEquals(reading, session.capture())
            val overview = requireNotNull(session.overview(emptyMap()))
            val decoded = BitmapFactory.decodeByteArray(overview.jpeg, 0, overview.jpeg.size)
            assertNotNull(decoded)
            decoded.recycle()
            assertEquals(8, overview.columns)
            assertEquals(16, overview.rows)
            assertNull(session.inspectRegion(overview.frameId + 1, "B2"))
            assertNull(session.markTarget(overview.frameId, 1, unrelated) { _, _ -> false })
            val oldRegion = requireNotNull(session.inspectRegion(overview.frameId, "A1")?.regionId)
            val activeRegion = requireNotNull(session.inspectRegion(overview.frameId, "B2")?.regionId)
            assertNull(session.markTarget(overview.frameId, oldRegion, unrelated) { _, _ -> false })
            assertNull(session.markTarget(overview.frameId, activeRegion, unrelated) { _, _ -> true })
            val mark = requireNotNull(session.markTarget(overview.frameId, activeRegion, unrelated) { _, _ -> false })
            val targetId = requireNotNull(mark.targetId)
            assertEquals(VisualActivation.CHANGED, session.activate(mark.frameId, targetId) { _, _ -> false })
            assertEquals(VisualActivation.STALE, session.activate(mark.frameId, targetId) { _, _ -> false })
            assertEquals(1, taps)

            session.capture()
            val second = requireNotNull(session.overview(emptyMap()))
            val region = requireNotNull(session.inspectRegion(second.frameId, "B2")?.regionId)
            val updated = requireNotNull(session.markTarget(second.frameId, region, unrelated) { _, _ -> false })
            color = Color.GREEN
            assertEquals(VisualActivation.STALE,
                session.activate(updated.frameId, requireNotNull(updated.targetId)) { _, _ -> false })
            assertEquals(1, taps)
        }
    }

    @Test fun liveGeminiInspectsAVisualFrameAndRequestsARegion() = runBlocking(Dispatchers.Main) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("guideVisionSmoke") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as GenieApp
        val connected = app.serviceConnected.value
        val unlocked = app.guideUnlocked.value
        val visualEnabled = app.guideVisualEnabled.value
        val bounds = GuideRect(0, 0, 384, 768)
        val reading = ScreenReading(Screen("Vision fixture", emptyList(), emptyList(),
            Controls(0, 0, false), 1, "example.canvas", 42), emptyList(), GuideViewport(bounds, 0, 1f))
        val source = object : GuideVisuals {
            override suspend fun capture(): GuideVisualFrame {
                val bitmap = Bitmap.createBitmap(bounds.width, bounds.height, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                Canvas(bitmap).drawRect(150f, 296f, 180f, 326f, Paint().apply { color = Color.BLUE })
                return GuideVisualFrame(reading, bitmap)
            }

            override suspend fun tap(reading: ScreenReading, x: Int, y: Int): Boolean =
                error("The visual inspection fixture does not tap")
        }
        app.serviceConnected.value = true
        app.guideUnlocked.value = true
        app.guideVisualEnabled.value = true
        try {
            LiveGuideTools(app, { reading }, { SelectionResult.UNAVAILABLE }, { _, _ -> false },
                GuideAppLauncher(app) { false }, { error("The fixture does not start media capture") },
                spokenSession = true, visuals = source).use { tools ->
                app.lastGuideIntent.value = ""
                val opening = "The user asks you to find the only blue square in the app. Call inspect_screen, then " +
                    "call inspect_region with the grid cell containing the square. Then speak the cell aloud."
                assertTrue(LiveGuideVoice(app).run(tools, false, opening))
                assertEquals("Gemini Live called inspect_region.", app.lastGuideIntent.value)
            }
        } finally {
            app.guidePhase.value = null
            app.guideVisualEnabled.value = visualEnabled
            app.serviceConnected.value = connected
            app.guideUnlocked.value = unlocked
        }
    }
}
