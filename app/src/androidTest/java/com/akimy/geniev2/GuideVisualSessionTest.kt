package com.akimy.geniev2

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.ai.type.FunctionCallPart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GuideVisualSessionTest {
    private val viewport = GuideViewport(GuideRect(0, 0, 384, 768), 0, 1f)
    private val blue = ControlTarget("", "fixture:id/blue", listOf(0), bounds = GuideRect(145, 290, 185, 330))
    private val send = ControlTarget("Send", "fixture:id/send", listOf(1), bounds = GuideRect(260, 620, 310, 660))
    private val heading = ControlTarget("Heading", "fixture:id/title", listOf(2), clickable = false,
        bounds = GuideRect(20, 30, 180, 65))
    private val reading = ScreenReading(
        Screen("Vision fixture", listOf("Heading"), emptyList(), Controls(2, 0, false), 1,
            "example.canvas", 42),
        listOf(send), viewport, visualTargets = listOf(blue, send, heading)
    )
    private val source = GuideVisuals {
        val bitmap = Bitmap.createBitmap(viewport.bounds.width, viewport.bounds.height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val canvas = Canvas(bitmap)
        canvas.drawRect(145f, 290f, 185f, 330f, Paint().apply { color = Color.BLUE })
        canvas.drawRect(260f, 620f, 310f, 660f, Paint().apply { color = Color.RED })
        GuideVisualFrame(reading, bitmap)
    }

    @Test fun screenshotNumbersOnlyClickableControlsAndInvalidatesOldIds() = runBlocking {
        val session = GuideVisualSession(source)
        val screenshot = requireNotNull(session.capture())
        assertEquals(2, screenshot.ids.size)
        val image = requireNotNull(BitmapFactory.decodeByteArray(screenshot.jpeg, 0, screenshot.jpeg.size))
        try {
            assertEquals(viewport.bounds.width, image.width)
            assertEquals(viewport.bounds.height, image.height)
            assertNotEquals(Color.WHITE, image.getPixel(147, 292))
        } finally {
            image.recycle()
        }
        assertEquals(Selection(reading, blue, fromScreenshot = true), session.selection(screenshot.ids.first()))
        assertEquals(Selection(reading, send, fromScreenshot = true), session.selection(screenshot.ids.last()))
        val next = requireNotNull(session.capture())
        assertNull(session.selection(screenshot.ids.first()))
        assertEquals(blue, session.selection(next.ids.first())?.target)
        session.clear()
        assertNull(session.selection(next.ids.first()))
    }

    @Test fun screenshotClicksRouteToAndroidAndSendStillNeedsAuthorization() = runBlocking(Dispatchers.Main) {
        withVisualGuide { app ->
            val selected = mutableListOf<Selection>()
            tools(app, selected).use { tools ->
                tools.execute(FunctionCallPart("take_screenshot", emptyMap()))
                val shot = requireNotNull(app.guideScreenshot.value)
                assertArrayEquals(shot.jpeg, tools.takeVisualInput())
                assertNull(tools.takeVisualInput())
                suspend fun click(id: Int) = tools.execute(FunctionCallPart("click_element_by_id",
                    mapOf("id" to JsonPrimitive(id)))).response.getValue("result").jsonPrimitive.content

                assertTrue(click(shot.ids.last()).contains("prepare_send"))
                assertTrue(selected.isEmpty())
                assertTrue(click(shot.ids.first()).contains("activated"))
                assertEquals(listOf(Selection(reading, blue, fromScreenshot = true)), selected)
                assertTrue(click(shot.ids.first()).contains("expired"))
            }
        }
    }

    @Test fun liveGeminiUsesTheNumberFromTheAnnotatedScreenshot() = runBlocking(Dispatchers.Main) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("guideVisionSmoke") == "true")
        withVisualGuide { app ->
            val selected = mutableListOf<Selection>()
            tools(app, selected).use { tools ->
                val opening = "The user asks you to open the blue square button. Call take_screenshot, " +
                    "then call click_element_by_id for the box that surrounds the blue square. Speak the result."
                assertTrue(LiveGuideVoice(app).run(tools, false, opening))
                assertEquals(listOf(Selection(reading, blue, fromScreenshot = true)), selected)
            }
        }
    }

    private fun tools(app: GenieApp, selected: MutableList<Selection>) =
        LiveGuideTools(app, { reading }, { selected += it; SelectionResult.APPLIED }, { _, _ -> false },
            GuideAppLauncher(app) { false }, { error("The fixture does not start media capture") },
            spokenSession = true, visuals = source)

    private suspend fun withVisualGuide(test: suspend (GenieApp) -> Unit) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as GenieApp
        val connected = app.serviceConnected.value
        val unlocked = app.guideUnlocked.value
        val visualEnabled = app.guideVisualEnabled.value
        val screenshot = app.guideScreenshot.value
        app.serviceConnected.value = true
        app.guideUnlocked.value = true
        app.guideVisualEnabled.value = true
        try {
            test(app)
        } finally {
            app.guidePhase.value = null
            app.guideScreenshot.value = screenshot
            app.guideVisualEnabled.value = visualEnabled
            app.serviceConnected.value = connected
            app.guideUnlocked.value = unlocked
        }
    }
}
