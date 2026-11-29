package com.akimy.geniev2

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.ai.type.FunctionCallPart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveGuideDeviceTest {
    @Test fun deviceHandlersValidateControlsAndRetrieveRecall() = runBlocking(Dispatchers.Main) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as GenieApp
        val wasConnected = app.serviceConnected.value
        val wasUnlocked = app.guideUnlocked.value
        val chats = ControlTarget("Chats", null, listOf(0))
        val target = ControlTarget("Updates", null, listOf(1))
        val field = ControlTarget("Message", null, listOf(2), editable = true)
        val send = ControlTarget("Send", null, listOf(3))
        val screen = Screen("Test app", emptyList(), listOf("Chats", "Updates", "Message", "Send"), Controls(4, 1, false),
            System.currentTimeMillis(), title = "Test conversation list")
        val snapshot = ScreenReading(screen, listOf(chats, target, field, send))
        var visible = snapshot
        var changeBeforeDraft = true
        var taps = 0
        val edits = mutableListOf<Pair<TextEditMode, String>>()
        val tools = LiveGuideTools(app, { visible }, {
            assertEquals(visible, it.reading)
            when {
                it.target == target && it.text == null -> {
                    taps++
                    visible = snapshot.copy(screen = screen.copy(title = "Updates", windowId = 8))
                    SelectionResult.APPLIED
                }
                it.target == field && it.text != null -> {
                    if (changeBeforeDraft) {
                        changeBeforeDraft = false
                        visible = visible.copy(screen = visible.screen.copy(title = "Chat"))
                        SelectionResult.SCREEN_CHANGED
                    } else {
                        edits += it.textMode to it.text
                        SelectionResult.APPLIED
                    }
                }
                else -> error("Unexpected control action")
            }
        }, { _, _ -> false }, GuideAppLauncher(app) { false }, { error("Status must not request capture") },
            spokenSession = true)
        suspend fun response(name: String, vararg args: Pair<String, JsonPrimitive>) =
            tools.execute(FunctionCallPart(name, args.toMap())).response

        suspend fun call(name: String, vararg args: Pair<String, JsonPrimitive>) =
            response(name, *args).getValue("result")

        suspend fun readControls(): Map<String, JsonPrimitive> {
            val screenResult = call("read_screen").jsonObject
            assertEquals(visible.screen.title, screenResult.getValue("heading").jsonPrimitive.content)
            val controls = screenResult.getValue("controls").jsonArray.map { it.jsonObject }
            assertEquals(listOf("Chats", "Updates", "Message", "Send"), controls.map { it.getValue("label").jsonPrimitive.content })
            assertEquals("Message", controls.single { it.getValue("editable").jsonPrimitive.boolean }
                .getValue("label").jsonPrimitive.content)
            return controls.associate { it.getValue("label").jsonPrimitive.content to it.getValue("id").jsonPrimitive }
        }

        app.serviceConnected.value = true
        app.guideUnlocked.value = true
        try {
            val oldId = readControls().getValue("Updates")
            val currentId = readControls().getValue("Updates")
            assertTrue(currentId.int > oldId.int)
            assertTrue(call("activate_control", "control" to oldId).jsonPrimitive.content.contains("invalid"))
            assertTrue(call("activate_control", "control" to JsonPrimitive("Updates")).jsonPrimitive.content.contains("invalid"))
            assertEquals(0, taps)
            val tapped = response("activate_control", "control" to currentId)
            assertTrue(tapped.getValue("result").jsonPrimitive.content.startsWith("Activated Updates"))
            assertEquals("Updates", tapped.getValue("screen").jsonObject.getValue("heading").jsonPrimitive.content)
            assertTrue(call("activate_control", "control" to currentId).jsonPrimitive.content.contains("invalid"))
            assertEquals(1, taps)
            val controls = readControls()
            val draft = "  Hello!\nI will be late.  "
            assertTrue(call("activate_control", "control" to controls.getValue("Send"))
                .jsonPrimitive.content.contains("prepare_send"))
            assertTrue(call("enter_text", "control" to controls.getValue("Chats"), "text" to JsonPrimitive(draft))
                .jsonPrimitive.content.contains("editable=true"))
            val changed = response("enter_text", "control" to controls.getValue("Message"), "text" to JsonPrimitive(draft))
            assertEquals("screen_changed", changed.getValue("status").jsonPrimitive.content)
            val refreshed = changed.getValue("screen").jsonObject
            assertEquals("Chat", refreshed.getValue("heading").jsonPrimitive.content)
            val refreshedField = refreshed.getValue("controls").jsonArray.map { it.jsonObject }
                .single { it.getValue("editable").jsonPrimitive.boolean }.getValue("id").jsonPrimitive
            assertTrue(refreshedField.int > controls.getValue("Message").int)
            assertTrue(edits.isEmpty())
            assertTrue(call("enter_text", "control" to refreshedField, "text" to JsonPrimitive(draft))
                .jsonPrimitive.content.contains("draft is ready"))
            assertEquals(listOf(TextEditMode.DRAFT to draft), edits)
            val replacementId = readControls().getValue("Message")
            val replacement = "See you tomorrow."
            assertTrue(call("enter_text", "control" to replacementId, "text" to JsonPrimitive(replacement),
                "mode" to JsonPrimitive("replace")).jsonPrimitive.content.contains("draft is ready"))
            assertEquals(listOf(TextEditMode.DRAFT to draft, TextEditMode.REPLACE to replacement), edits)
            assertTrue(call("live_subtitles", "action" to JsonPrimitive("status")).jsonPrimitive.content.isNotBlank())
            assertTrue(mediaProjectionPermission(app).component != null)
            if (!app.history.enabled.value && app.memory.state.value.mode == Mode.IDLE) {
                app.memory.startLive()
                try {
                    app.memory.record(screen.copy(lines = listOf("The Orchid rehearsal is at Birch Library.")))
                    assertTrue(call("recall", "question" to JsonPrimitive("Where is the Orchid rehearsal?"))
                        .jsonPrimitive.content.contains("Birch Library"))
                } finally {
                    app.memory.end()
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

    @Test fun appIndependentFindControlScrollsUntilTheRequestedNativeControlAppears() = runBlocking(Dispatchers.Main) {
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
                val result = tools.execute(FunctionCallPart("find_control",
                    mapOf("query" to JsonPrimitive("Reader mode"), "scroll" to JsonPrimitive("down")))).response
                val id = result.getValue("matches").jsonArray.single()
                val control = result.getValue("screen").jsonObject.getValue("controls").jsonArray.single().jsonObject
                assertEquals(id, control.getValue("id"))
                assertEquals("Switch", control.getValue("role").jsonPrimitive.content)
                assertTrue(control.getValue("checked").jsonPrimitive.boolean)
                assertEquals(1, scrolls)
                tools.execute(FunctionCallPart("activate_control", mapOf("control" to id)))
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
