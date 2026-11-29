package com.akimy.geniev2

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.ai.type.FunctionCallPart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveGuideDeviceTest {
    @Test fun gestureToolsDispatchTheRequestedMovementAndGuardSend() = runBlocking(Dispatchers.Main) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as GenieApp
        val connected = app.serviceConnected.value
        val unlocked = app.guideUnlocked.value
        val photo = ControlTarget("Photo", null, listOf(1), longClickable = true)
        val album = ControlTarget("Album", null, listOf(2))
        val send = ControlTarget("Send", null, listOf(3))
        val reading = ScreenReading(Screen("Test photos", emptyList(), emptyList(), Controls(3, 0, false), 1,
            "fixture.photos", 5, "Albums"), listOf(photo, album, send))
        val actions = mutableListOf<GuideTouch>()
        app.serviceConnected.value = true
        app.guideUnlocked.value = true
        try {
            LiveGuideTools(app, { reading }, { error("Expected a gesture") }, { _, _ -> false },
                GuideAppLauncher(app) { false }, { error("Gestures must not start capture") }, spokenSession = true,
                touch = { current, action ->
                    assertEquals(reading, current)
                    actions += action
                    true
                }).use { tools ->
                suspend fun call(name: String, vararg args: Pair<String, String>) =
                    tools.execute(FunctionCallPart(name, args.associate { it.first to JsonPrimitive(it.second) })).response
                call("read_screen")
                assertTrue(call("double_tap", "target" to "Send").getValue("result").jsonPrimitive.content.contains("prepare_send"))
                assertTrue(actions.isEmpty())
                call("swipe", "direction" to "left")
                call("scroll", "direction" to "down")
                call("long_press", "target" to "Photo")
                call("double_tap", "target" to "Album")
                call("drag", "from" to "Photo", "to" to "Album")
                call("pinch", "direction" to "out")
                assertEquals(listOf(GuideTouch.Swipe(SwipeDirection.LEFT), GuideTouch.Swipe(SwipeDirection.UP),
                    GuideTouch.Press(Selection(reading, photo), doubleTap = false),
                    GuideTouch.Press(Selection(reading, album), doubleTap = true),
                    GuideTouch.Drag(Selection(reading, photo), Selection(reading, album)), GuideTouch.Zoom(inward = false)), actions)
            }
        } finally {
            app.serviceConnected.value = connected
            app.guideUnlocked.value = unlocked
        }
    }

    @Test fun deviceToolLoopClicksByLabelAndTypesOnlyInTheFocusedField() = runBlocking(Dispatchers.Main) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as GenieApp
        val wasConnected = app.serviceConnected.value
        val wasUnlocked = app.guideUnlocked.value
        val updates = ControlTarget("Updates", null, listOf(1))
        val field = ControlTarget("Message", null, listOf(2), editable = true)
        val send = ControlTarget("Send", null, listOf(3))
        val screen = Screen("Test app", emptyList(), listOf("Updates", "Message", "Send"), Controls(3, 1, false),
            System.currentTimeMillis(), title = "Chat list")
        var visible = ScreenReading(screen, listOf(updates, field, send))
        val taps = mutableListOf<String>()
        val edits = mutableListOf<Pair<TextEditMode, String>>()
        app.serviceConnected.value = true
        app.guideUnlocked.value = true
        try {
            LiveGuideTools(app, { visible }, { selection ->
                assertEquals(visible, selection.reading)
                when {
                    selection.target == updates -> {
                        taps += updates.label
                        visible = visible.copy(screen = screen.copy(title = "Updates", windowId = 8))
                    }
                    selection.target == field -> {
                        taps += field.label
                        visible = visible.copy(targets = listOf(updates, field.copy(focused = true), send))
                    }
                    selection.target == field.copy(focused = true) -> {
                        edits += selection.textMode to requireNotNull(selection.text)
                    }
                    else -> error("Unexpected control action")
                }
                SelectionResult.APPLIED
            }, { _, _ -> false }, GuideAppLauncher(app) { false }, { error("Status must not request capture") },
                spokenSession = true).use { tools ->
                suspend fun call(name: String, vararg args: Pair<String, String>) =
                    tools.execute(FunctionCallPart(name, args.associate { it.first to JsonPrimitive(it.second) })).response

                val draft = "  Hello!\nI will be late.  "
                assertTrue(call("click", "target" to "Updates").getValue("result").jsonPrimitive.content.contains("read_screen"))
                val initial = call("read_screen").getValue("result").jsonPrimitive.content
                assertTrue(initial.contains("Chat list") && initial.contains("Message (text field)"))
                val clicked = call("click", "target" to "Updates")
                assertTrue(clicked.getValue("screen").jsonPrimitive.content.contains("Updates"))
                assertTrue(call("click", "target" to "Send").getValue("result").jsonPrimitive.content.contains("prepare_send"))
                assertTrue(call("type_text", "text" to draft).getValue("result").jsonPrimitive.content.contains("No text field"))
                assertTrue(edits.isEmpty())
                assertTrue(call("click", "target" to "Message").getValue("screen").jsonPrimitive.content
                    .contains("Focused text field"))
                assertEquals("applied", call("type_text", "text" to draft).getValue("status").jsonPrimitive.content)
                val replacement = "See you tomorrow."
                assertEquals("applied", call("type_text", "text" to replacement, "mode" to "replace")
                    .getValue("status").jsonPrimitive.content)
                assertEquals(listOf("Updates", "Message"), taps)
                assertEquals(listOf(TextEditMode.DRAFT to draft, TextEditMode.REPLACE to replacement), edits)
                assertTrue(call("live_subtitles", "action" to "status").getValue("result").jsonPrimitive.content.isNotBlank())
                assertTrue(mediaProjectionPermission(app).component != null)
                if (!app.history.enabled.value && app.memory.state.value.mode == Mode.IDLE) {
                    app.memory.startLive()
                    try {
                        app.memory.record(screen.copy(lines = listOf("The Orchid rehearsal is at Birch Library.")))
                        assertTrue(call("recall", "question" to "Where is the Orchid rehearsal?")
                            .getValue("result").jsonPrimitive.content.contains("Birch Library"))
                    } finally {
                        app.memory.end()
                    }
                }
            }
        } finally {
            app.serviceConnected.value = wasConnected
            app.guideUnlocked.value = wasUnlocked
        }
    }

    @Test fun liveModelCallsDeviceToolsAndSpeaksTheirResults() = runBlocking(Dispatchers.Main) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("guideToolsSmoke") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as GenieApp
        val wasConnected = app.serviceConnected.value
        val wasUnlocked = app.guideUnlocked.value
        val snapshot = ScreenReading(Screen("Test Settings", emptyList(), listOf("Wi-Fi"),
            Controls(1, 0, false), System.currentTimeMillis(), title = "Test connections"),
            listOf(ControlTarget("Wi-Fi", null, listOf(0))))
        app.serviceConnected.value = true
        app.guideUnlocked.value = true
        try {
            val prompts = mutableListOf(
                "read_screen" to "Call read_screen now and speak the returned app and heading.",
                "recall_recording" to "Call recall_recording with action status now. Speak its result.",
                "live_subtitles" to "Call live_subtitles with action status now. Speak its result."
            )
            var seededRecall = false
            if (!app.history.enabled.value && app.memory.state.value.mode == Mode.IDLE) {
                app.memory.startLive()
                app.memory.record(Screen("Test note", listOf("The Orchid rehearsal is at Birch Library."),
                    emptyList(), Controls(0, 0, false), System.currentTimeMillis()))
                seededRecall = true
                prompts += "recall" to "Call recall with the question 'Where is the Orchid rehearsal?' and speak the evidence."
            }
            try {
                for ((name, prompt) in prompts) {
                    val tools = LiveGuideTools(app, { snapshot }, { SelectionResult.UNAVAILABLE }, { _, _ -> false },
                        GuideAppLauncher(app) { false }, { error("A status check must not start capture") },
                        spokenSession = true)
                    app.lastGuideIntent.value = ""
                    assertTrue("$name must return audible output", LiveGuideVoice(app).run(tools, false, prompt))
                    assertEquals("Gemini Live called $name.", app.lastGuideIntent.value)
                }
            } finally {
                if (seededRecall) app.memory.end()
            }
        } finally {
            app.guidePhase.value = null
            app.serviceConnected.value = wasConnected
            app.guideUnlocked.value = wasUnlocked
        }
    }

    @Test fun liveGuideCarriesOutASpokenNavigationRequest() = runBlocking(Dispatchers.Main) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("guideToolsSmoke") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as GenieApp
        val connected = app.serviceConnected.value
        val unlocked = app.guideUnlocked.value
        val notifications = ControlTarget("Notifications", null, listOf(1))
        val screen = Screen("Test Settings", emptyList(), listOf("Sound", "Notifications"),
            Controls(2, 0, false), 1, "fixture.settings", 5, "Settings")
        var visible = ScreenReading(screen, listOf(ControlTarget("Sound", null, listOf(0)), notifications))
        var activations = 0
        app.serviceConnected.value = true
        app.guideUnlocked.value = true
        try {
            LiveGuideTools(app, { visible }, { selection ->
                assertEquals(notifications, selection.target)
                activations++
                visible = ScreenReading(screen.copy(title = "Notifications", actions = emptyList(),
                    controls = Controls(0, 0, false)), emptyList())
                SelectionResult.APPLIED
            }, { _, _ -> false }, GuideAppLauncher(app) { false }, { error("Navigation must not start media capture") },
                spokenSession = true).use { tools ->
                assertTrue(LiveGuideVoice(app).run(tools, false, "The user says: Take me to Notifications."))
                assertEquals(1, activations)
            }
        } finally {
            app.guidePhase.value = null
            app.serviceConnected.value = connected
            app.guideUnlocked.value = unlocked
        }
    }

    @Test fun appIndependentScrollReturnsTheCurrentLabelsForTheNextClick() = runBlocking(Dispatchers.Main) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as GenieApp
        val connected = app.serviceConnected.value
        val unlocked = app.guideUnlocked.value
        val toggle = ControlTarget("Reader mode", "test:id/toggle", listOf(0), role = "Switch", checked = true)
        val first = ScreenReading(Screen("Test Browser", emptyList(), listOf("Menu"), Controls(1, 0, true), 1L,
            "test.browser", 3, "Browser settings"), listOf(ControlTarget("Menu", null, listOf(0))))
        var visible = first
        var scrolls = 0
        var taps = 0
        app.serviceConnected.value = true
        app.guideUnlocked.value = true
        try {
            val tools = LiveGuideTools(app, { visible }, {
                assertEquals(toggle, it.target)
                taps++
                SelectionResult.APPLIED
            }, { reading, direction ->
                assertEquals(first, reading)
                assertEquals(GuideMovement.SCROLL_FORWARD, direction)
                scrolls++
                visible = first.copy(screen = first.screen.copy(actions = listOf("Reader mode")), targets = listOf(toggle))
                true
            }, GuideAppLauncher(app) { false }, { error("Search must not start media capture") }, spokenSession = true)
            tools.use {
                val result = tools.execute(FunctionCallPart("scroll",
                    mapOf("direction" to JsonPrimitive("down")))).response
                assertTrue(result.getValue("screen").jsonPrimitive.content.contains("Reader mode (on)"))
                assertEquals(1, scrolls)
                tools.execute(FunctionCallPart("click", mapOf("target" to JsonPrimitive("Reader mode"))))
                assertEquals(1, taps)
            }
        } finally {
            app.serviceConnected.value = connected
            app.guideUnlocked.value = unlocked
        }
    }

    @Test fun modelCanPrepareSendButTheDeviceMustConfirmItOnce() = runBlocking(Dispatchers.Main) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as GenieApp
        val connected = app.serviceConnected.value
        val unlocked = app.guideUnlocked.value
        val recipient = RecipientAnchor("Fixture recipient", null, listOf(0))
        val editor = ControlTarget("Message", null, listOf(1), editable = true)
        val send = ControlTarget("Send", null, listOf(2))
        val screen = Screen("Fixture", emptyList(), listOf("Send"), Controls(2, 1, false), 1, "fixture.app", 4)
        val reading = ScreenReading(screen, listOf(editor, send), recipientContext = listOf(recipient))
        val draft = PreparedMessage(screen.source, screen.packageId, screen.windowId, null, recipient, editor, send, "I'll be late.")
        var presses = 0
        app.serviceConnected.value = true
        app.guideUnlocked.value = true
        try {
            LiveGuideTools(app, { reading }, { error("Generic taps cannot send") }, { _, _ -> false },
                GuideAppLauncher(app) { false }, { error("Send must not start media capture") }, spokenSession = true,
                messageAction = { action ->
                    when (action) {
                        is MessageAction.Prepare -> ScanResult(reading, SelectionResult.APPLIED, draft)
                        is MessageAction.Send -> {
                            assertSame(draft, action.message)
                            presses++
                            ScanResult(reading, SelectionResult.APPLIED)
                        }
                        is MessageAction.Verify -> ScanResult(reading, SelectionResult.APPLIED)
                    }
                }).use { tools ->
                suspend fun prepare() = tools.execute(FunctionCallPart("prepare_send",
                    mapOf("recipient" to JsonPrimitive(recipient.label)))).response

                assertEquals("awaiting_spoken_confirmation", prepare().getValue("status").jsonPrimitive.content)
                assertEquals(0, presses)
                assertTrue(tools.finishSend(draft, confirmed = false).contains("cancelled"))
                assertEquals(0, presses)
                prepare()
                assertTrue(tools.finishSend(draft, confirmed = true).contains("draft cleared"))
                assertEquals(1, presses)
                assertTrue(tools.finishSend(draft, confirmed = true).contains("expired"))
                assertEquals(1, presses)
            }
        } finally {
            app.serviceConnected.value = connected
            app.guideUnlocked.value = unlocked
        }
    }
}
