package com.akimy.geniev2

import android.content.Intent
import com.google.firebase.ai.type.FunctionCallPart
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.FunctionResponsePart
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.Tool
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class LiveGuideTools(
    private val app: GenieApp,
    private val observe: () -> ScreenReading?,
    private val selectControl: (Selection) -> SelectionResult,
    private val move: (ScreenReading, GuideMovement) -> Boolean,
    private val launcher: GuideAppLauncher,
    private val subtitles: suspend () -> String,
    private val spokenSession: Boolean,
    visuals: GuideVisuals? = null,
    private val messageAction: ((MessageAction) -> ScanResult?)? = null,
    private val touch: (suspend (ScreenReading, GuideTouch) -> Boolean)? = null
) : AutoCloseable {
    private var reading: ScreenReading? = null
    private val privacy = EvidencePrivacy()
    private val visual = visuals?.let(::GuideVisualSession)
    private var pendingVisual: ByteArray? = null
    private val completed = mutableMapOf<String, FunctionResponsePart>()
    var pendingMessage: PreparedMessage? = null
        private set
    var endRequested = false
        private set
    var pauseRequested = false
        private set

    val declarations = Tool.functionDeclarations(buildList {
        add(tool("read_screen", "Read the current app, visible labels, and focused input as plain text."))
        if (visual != null && app.guideVisualEnabled.value) {
            add(tool("take_screenshot", "See the current app. Numbered boxes enclose clickable Android controls."))
        }
        if (spokenSession) {
            add(tool("open_app", "Launch an installed app by its name.", "name" to "The installed app name."))
            add(tool("click", "Click a visible control or focus a text field using a label from the latest screen.",
                "target" to "The actual visible label or Android description of the target."))
            add(FunctionDeclaration(
                "type_text", "Enter the user's exact words into the focused field.",
                mapOf("text" to Schema.string("Exact text to enter."),
                    "mode" to Schema.enumeration(listOf("draft", "append", "replace"),
                        "Use draft by default. Use append or replace only when the user requests that edit.")),
                optionalParameters = listOf("mode")
            ))
            add(FunctionDeclaration("scroll", "Scroll the current app one page.",
                mapOf("direction" to Schema.enumeration(listOf("down", "up"), "Direction to scroll."))))
            add(tool("go_back", "Perform Android Back."))
            add(tool("go_home", "Go to the Android Home screen."))
            if (touch != null) {
                add(FunctionDeclaration("swipe", "Swipe a finger through the active app in the requested direction.",
                    mapOf("direction" to Schema.enumeration(listOf("up", "down", "left", "right"), "Finger direction."))))
                add(tool("long_press", "Press and hold a visible control.", "target" to TOUCH_TARGET))
                add(tool("double_tap", "Tap a visible control twice.", "target" to TOUCH_TARGET))
                add(tool("drag", "Press and drag one visible item onto another.", "from" to TOUCH_TARGET, "to" to TOUCH_TARGET))
                add(FunctionDeclaration("pinch", "Perform a two-finger zoom gesture in the active app.",
                    mapOf("direction" to Schema.enumeration(listOf("in", "out"), "Fingers move in to zoom out, or out to zoom in."))))
            }
            if (visual != null && app.guideVisualEnabled.value) {
                add(FunctionDeclaration("click_element_by_id", "Click a numbered Android control from the latest screenshot.",
                    mapOf("id" to Schema.integer("The number visibly shown on the box."))))
            }
            add(tool("prepare_send", "Verify the chat recipient and current draft so the user can confirm sending.",
                "recipient" to "The exact recipient displayed in the chat header."))
            add(tool("recall", "Retrieve evidence about what the user previously saw or heard.",
                "question" to "The user's question about the past."))
            add(tool("recall_recording", "Control screen Recall.", "action" to "start, stop, or status"))
            add(tool("live_subtitles", "Control live captions for media on the device.", "action" to "start, stop, or status"))
            add(tool("end_conversation", "End the session or turn off wake listening.",
                "action" to "sleep to end this session, or stop_listening to disable the wake word"))
        }
    })

    suspend fun execute(call: FunctionCallPart): FunctionResponsePart {
        pendingVisual = null
        call.id?.let { id -> completed[id]?.let { return it } }
        fun rawArg(name: String) = (call.args[name] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        fun arg(name: String) = rawArg(name).trim()
        val response = when {
            !app.guideUnlocked.value || !app.serviceConnected.value -> reply("Genie is unavailable while the phone is locked or the service is off.")
            !spokenSession && call.name !in READ_ONLY_TOOLS -> reply("This shortcut describes the screen aloud.")
            endRequested -> reply("The conversation is ending.")
            pendingMessage != null && call.name != "end_conversation" ->
                reply("A verified draft is waiting. Read the recipient and draft aloud, then ask for confirm send or cancel.")
            call.name in VISION_TOOLS && (visual == null || !app.guideVisualEnabled.value) ->
                reply("Visual screen assistance is off. Read the Android screen for available controls.")
            else -> when (call.name) {
                "read_screen" -> screenText(observe())?.let(::reply) ?: reply("Genie couldn't read the current screen.")
                "click" -> click(arg("target"))
                "type_text" -> typeText(rawArg("text"), arg("mode"))
                "take_screenshot" -> takeScreenshot()
                "click_element_by_id" -> clickBox(parseLiveControlId(call.args["id"]))
                "open_app" -> openApp(arg("name"))
                "scroll" -> when (arg("direction")) {
                    "up" -> navigate(GuideMovement.SCROLL_BACKWARD)
                    "down" -> navigate(GuideMovement.SCROLL_FORWARD)
                    else -> reply("Choose up or down.")
                }
                "go_back" -> navigate(GuideMovement.BACK)
                "go_home" -> navigate(GuideMovement.HOME)
                "swipe" -> SwipeDirection.entries.firstOrNull { it.name.equals(arg("direction"), ignoreCase = true) }
                    ?.let { performTouch(GuideTouch.Swipe(it)) } ?: reply("Choose up, down, left, or right.")
                "long_press" -> press(arg("target"), doubleTap = false)
                "double_tap" -> press(arg("target"), doubleTap = true)
                "drag" -> drag(arg("from"), arg("to"))
                "pinch" -> when (arg("direction")) {
                    "in" -> performTouch(GuideTouch.Zoom(inward = true))
                    "out" -> performTouch(GuideTouch.Zoom(inward = false))
                    else -> reply("Choose in or out for the pinch gesture.")
                }
                "prepare_send" -> prepareSend(arg("recipient"))
                "recall" -> reply(recall(arg("question")))
                "recall_recording" -> reply(recallRecording(arg("action")))
                "live_subtitles" -> reply(liveSubtitles(arg("action")))
                "end_conversation" -> reply(endConversation(arg("action")))
                else -> reply("This tool is unavailable.")
            }
        }
        app.reportGuideIntent("Gemini Live called ${call.name}.")
        return FunctionResponsePart(call.name, response, call.id).also { part ->
            if (call.name !in setOf("prepare_send", "take_screenshot")) call.id?.let { completed[it] = part }
        }
    }

    private fun reply(message: String, screen: String? = null, status: String? = null) = buildJsonObject {
        put("result", message)
        if (screen != null) put("screen", screen)
        if (status != null) put("status", status)
    }

    private fun screenText(snapshot: ScreenReading?): String? {
        reading = snapshot
        snapshot ?: return null
        return buildString {
            appendLine(privacy.redact(snapshot.screen.source))
            snapshot.screen.title?.let { appendLine(privacy.redact(it)) }
            snapshot.targets.singleOrNull { it.editable && it.focused }?.let {
                appendLine("Focused text field · ${privacy.redact(it.label)}")
            }
            val headers = snapshot.recipientContext.map { privacy.redact(it.label) }.distinct().take(8)
            if (headers.isNotEmpty()) appendLine("Header · ${headers.joinToString(" · ")}")
            val controls = snapshot.targets.mapNotNull { target ->
                val label = privacy.redact(target.label).takeIf(String::isNotBlank) ?: return@mapNotNull null
                val detail = when {
                    target.editable -> "text field"
                    target.checked != null -> if (target.checked) "on" else "off"
                    target.selected -> "selected"
                    target.longClickable && !target.clickable -> "long press"
                    else -> null
                }
                if (detail == null) label else "$label ($detail)"
            }.distinct().joinToString("\n").take(2_400)
            if (controls.isNotEmpty()) appendLine("Controls\n$controls")
            val visibleText = snapshot.screen.lines.map(privacy::redact).filter(String::isNotBlank)
                .distinct().joinToString("\n").take(1_200)
            if (visibleText.isNotEmpty()) appendLine("Visible text\n$visibleText")
            if (snapshot.screen.controls.scrollable) appendLine("This screen can scroll.")
        }.trim()
    }

    private suspend fun click(label: String): JsonObject {
        if (label.isBlank() || label.length > 120) return reply("Provide the control's visible label.")
        val current = reading ?: return reply("Call read_screen first.")
        val matches = current.clickMatches(label, privacy::redact)
        val target = matches.singleOrNull() ?: return if (matches.isEmpty()) {
            reply("That label was not found. Read the screen again or take a screenshot.", screenText(observe()))
        } else {
            reply("Several controls match. Use a more specific visible label or a numbered screenshot box.")
        }
        return activate(Selection(current, target), requestedLabel = label)
    }

    private suspend fun clickBox(id: Int?): JsonObject {
        val selection = id?.let { visual?.selection(it) }
            ?: return reply("That box is unavailable or expired. Take a new screenshot.")
        return activate(selection)
    }

    private suspend fun activate(selection: Selection, requestedLabel: String = ""): JsonObject {
        protectedTarget(selection, requestedLabel)?.let { return reply(it) }
        val target = selection.target
        clearScreen()
        val result = selectControl(selection)
        guideDebug { "${selection.tool} result=${result.name.lowercase()} ${target.diagnosticNode()}" }
        return when (result) {
            SelectionResult.APPLIED -> {
                val next = awaitScreen(selection.reading) { fresh ->
                    if (target.editable) {
                        fresh.targets.any { it.path == target.path && it.editable && it.focused }
                    } else !selection.reading.sameState(fresh)
                }
                reply(if (target.editable) "Activated the text field." else "Android activated the requested control.",
                    screenText(next), status = "activated")
            }
            SelectionResult.SCREEN_CHANGED -> reply("The screen or control changed before the click.",
                screenText(observe()), "screen_changed")
            else -> reply("Android could not activate that control.", screenText(observe()), "unavailable")
        }
    }

    private fun protectedTarget(selection: Selection, requestedLabel: String): String? {
        val target = selection.target
        val primaryLabel = target.labels.firstOrNull() ?: target.label
        return when {
            target.isSendControl() || SEND_LABEL.matches(primaryLabel.trim()) || SEND_LABEL.matches(requestedLabel) ->
                "Use prepare_send for the current recipient when the user asks to send."
            CONSEQUENTIAL.containsMatchIn(primaryLabel) || CONSEQUENTIAL.containsMatchIn(requestedLabel) ||
                unlabeledBesideEditor(selection) -> "That protected control is unavailable to gesture tools."
            else -> null
        }
    }

    private fun unlabeledBesideEditor(selection: Selection): Boolean {
        val target = selection.target
        if (!selection.fromScreenshot || target.label.isNotBlank()) return false
        val bounds = target.bounds ?: return true
        return selection.reading.targets.any { editor ->
            val field = editor.bounds
            editor.editable && field != null &&
                bounds.centerY in (field.top - field.height / 2)..(field.bottom + field.height / 2)
        }
    }

    private suspend fun typeText(text: String, mode: String): JsonObject {
        if (text.isBlank() || text.length > 4096) return reply("Provide nonempty text up to 4096 characters.")
        val editMode = TextEditMode.entries.firstOrNull { it.name.equals(mode.ifEmpty { "draft" }, ignoreCase = true) }
            ?: return reply("Choose draft, append, or replace.")
        val previous = reading ?: return reply("Read the screen and click the intended text field first.")
        val current = observe() ?: return reply("Genie could not read the focused field.")
        if (!previous.sameWindow(current)) {
            return reply("The app or screen changed before typing.", screenText(current), "screen_changed")
        }
        val field = current.targets.singleOrNull { it.editable && it.focused }
            ?: return reply("No text field is focused. Click the intended field first.", screenText(current))
        if (previous.targets.none { it.editable && it.focused && it.path == field.path && it.viewId == field.viewId }) {
            return reply("The focused text field changed. Inspect the current screen before typing.",
                screenText(current), "screen_changed")
        }
        clearScreen()
        val result = selectControl(Selection(current, field, text, editMode))
        val next = if (result == SelectionResult.APPLIED) awaitScreen(current) { !current.sameState(it) } else observe()
        return reply(when (result) {
            SelectionResult.APPLIED -> "Entered the requested text."
            SelectionResult.SCREEN_CHANGED, SelectionResult.UNAVAILABLE -> "Android could not fill that field."
            SelectionResult.EXISTING_TEXT -> "The field already has text. Ask whether to append or replace it."
            SelectionResult.TEXT_TOO_LONG -> "The text exceeds this field's limit."
            SelectionResult.UNVERIFIED -> "Android accepted the edit. Genie could not verify the resulting text."
        }, screenText(next), result.name.lowercase())
    }

    private suspend fun takeScreenshot(): JsonObject {
        val screenshot = visual?.capture() ?: return reply("Android couldn't capture the current app screen.")
        if (!app.guideUnlocked.value || !app.serviceConnected.value || !app.guideVisualEnabled.value) {
            visual.clear()
            return reply("Visual screen assistance is unavailable.")
        }
        pendingVisual = screenshot.jpeg
        app.guideScreenshot.value = screenshot
        return reply(if (screenshot.ids.isEmpty()) "Image attached. Android exposed no clickable controls to number."
            else "Annotated image attached. Use the visible box number only for the intended control.")
    }

    fun takeVisualInput(): ByteArray? = pendingVisual.takeIf {
        app.guideVisualEnabled.value && app.guideUnlocked.value && app.serviceConnected.value
    }.also { pendingVisual = null }

    private fun clearScreen() {
        reading = null
        visual?.clear()
    }

    override fun close() {
        clearScreen()
        pendingVisual = null
        pendingMessage = null
    }

    private suspend fun awaitScreen(previous: ScreenReading, changed: (ScreenReading) -> Boolean): ScreenReading? {
        var latest: ScreenReading? = null
        repeat(7) { attempt ->
            if (attempt > 0) delay(125)
            if (!app.guideUnlocked.value || !app.serviceConnected.value) return null
            val current = observe() ?: return@repeat
            latest = current
            if (changed(current) || !previous.sameWindow(current)) return current
        }
        return latest
    }

    private suspend fun openApp(name: String): JsonObject {
        if (name.isBlank() || name.length > 100) return reply("Ask which installed app to open.")
        val matches = explicitAppMatches(name, launcher.candidates("open $name"))
        val target = matches.singleOrNull() ?: return reply(if (matches.isEmpty()) "No installed app matched that name."
            else "Multiple installed apps matched. Ask for the full app name.")
        if (!launcher.launch(target)) return reply("Android couldn't open ${target.label}.")
        clearScreen()
        repeat(24) {
            val current = observe()
            if (current?.screen?.packageId == target.packageId) {
                return reply("Opened ${target.label}.", screenText(current))
            }
            delay(125)
        }
        return reply("Requested ${target.label}, but Genie couldn't verify the resulting screen.")
    }

    private suspend fun navigate(movement: GuideMovement): JsonObject {
        val current = observe() ?: return reply("Genie couldn't read the current screen.")
        clearScreen()
        val moved = move(current, movement) || when (movement) {
            GuideMovement.SCROLL_FORWARD -> touch?.invoke(current, GuideTouch.Swipe(SwipeDirection.UP)) == true
            GuideMovement.SCROLL_BACKWARD -> touch?.invoke(current, GuideTouch.Swipe(SwipeDirection.DOWN)) == true
            else -> false
        }
        return if (moved) {
            reply("Android performed the requested navigation.", screenText(awaitScreen(current) { !current.sameState(it) }))
        } else reply("That navigation action was unavailable.", screenText(observe()))
    }

    private fun touchTarget(label: String, includeLongPress: Boolean): Selection? {
        val id = BOX_NUMBER.matchEntire(label)?.groupValues?.get(1)?.toIntOrNull()
        if (id != null) return visual?.selection(id).takeIf { app.guideVisualEnabled.value }
        val current = reading ?: return null
        val target = current.clickMatches(label, privacy::redact, includeLongPress).singleOrNull() ?: return null
        return Selection(current, target)
    }

    private suspend fun press(label: String, doubleTap: Boolean): JsonObject {
        val target = touchTarget(label, includeLongPress = !doubleTap)
            ?: return reply("Use a unique visible label or a box from a fresh screenshot.")
        protectedTarget(target, label)?.let { return reply(it) }
        return performTouch(GuideTouch.Press(target, doubleTap))
    }

    private suspend fun drag(from: String, to: String): JsonObject {
        val start = touchTarget(from, includeLongPress = true)
        val end = touchTarget(to, includeLongPress = true)
        if (start == null || end == null || start.target == end.target) {
            return reply("Give two different, uniquely labelled or numbered controls to drag between.")
        }
        protectedTarget(start, from)?.let { return reply(it) }
        protectedTarget(end, to)?.let { return reply(it) }
        return performTouch(GuideTouch.Drag(start, end))
    }

    private suspend fun performTouch(action: GuideTouch): JsonObject {
        val current = observe() ?: return reply("Android couldn't identify the current app window.")
        clearScreen()
        val performed = touch?.invoke(current, action) == true
        val screen = if (performed) awaitScreen(current) { !current.sameState(it) } else observe()
        return reply(if (performed) "Android completed the gesture. Check the resulting screen."
            else "Android could not complete the gesture. Inspect the current screen.", screenText(screen),
            if (performed) "gesture_complete" else "unavailable")
    }

    private fun prepareSend(recipient: String): JsonObject {
        if (recipient.isBlank() || recipient.length > 80) {
            return reply("Ask the user which recipient they want, then verify the name in the current message header.")
        }
        val draft = messageAction?.invoke(MessageAction.Prepare(recipient))?.message
            ?: return reply("Genie couldn't verify the recipient, one draft editor, and a Send button in this window.")
        pendingMessage = draft
        return buildJsonObject {
            put("result", "Read the recipient and draft aloud exactly, then ask the user to say confirm send or cancel.")
            put("recipient", draft.recipient.label)
            put("draft", draft.text)
            put("status", "awaiting_spoken_confirmation")
        }
    }

    suspend fun finishSend(message: PreparedMessage, confirmed: Boolean): String {
        if (pendingMessage !== message) return "The Send request expired."
        pendingMessage = null
        if (!confirmed || !app.guideUnlocked.value || !app.serviceConnected.value) return "Send was cancelled."
        val send = messageAction ?: return "Genie couldn't use Send."
        if (send(MessageAction.Send(message))?.activated != true) {
            return "Genie did not press Send. The recipient, draft, or Send control could no longer be verified."
        }
        clearScreen()
        repeat(5) {
            delay(150)
            if (send(MessageAction.Verify(message))?.activated == true) return "Send was pressed and the draft cleared."
        }
        return "Send was pressed. Genie couldn't verify that the draft cleared."
    }


    private suspend fun recall(question: String): String {
        if (question.isBlank() || question.length > 400) return "Ask for a short question about what the user saw or heard."
        val session = app.memory.state.value
        val evidence = app.history.search(question, if (session.mode == Mode.SAMPLE) emptyList() else session.observations())
        return evidence.take(4).mapNotNull { item ->
            val quote = privacy.redact(item.quote).take(350)
            val captured = Instant.ofEpochMilli(item.seenAt).atZone(ZoneId.systemDefault()).toOffsetDateTime()
            if (quote.isBlank()) null else "${privacy.redact(item.source)} at $captured: $quote"
        }.joinToString("\n").ifEmpty { "Recall found no matching evidence." }
    }

    private fun recallRecording(action: String): String = when (action) {
        "start" -> {
            if (app.memory.state.value.mode != Mode.LIVE) app.memory.startLive()
            "Screen Recall is recording."
        }
        "status" -> if (app.memory.state.value.mode == Mode.LIVE) "Screen Recall is recording."
            else "Screen Recall is idle."
        "stop" -> {
            if (app.memory.state.value.mode == Mode.LIVE) app.memory.end()
            "Screen Recall is idle."
        }
        else -> "Choose start, stop or status."
    }

    private suspend fun liveSubtitles(action: String): String = when (action) {
        "start" -> if (app.media.value.running) "Media capture is already active." else subtitles()
        "stop" -> {
            app.stopService(Intent(app, PlaybackCaptionService::class.java))
            "Requested to stop live subtitles."
        }
        "status" -> if (app.media.value.running) "Media capture is active. ${app.media.value.message}"
            else "Live subtitles are off."
        else -> "Choose start, stop or status."
    }

    private fun endConversation(action: String): String {
        if (action !in setOf("sleep", "stop_listening")) return "Choose sleep or stop_listening."
        pendingMessage = null
        endRequested = true
        pauseRequested = action == "stop_listening"
        return if (pauseRequested) "The wake word will turn off after your goodbye."
        else "Return to the Gemma wake word after your goodbye."
    }

    private companion object {
        const val TOUCH_TARGET = "A visible control label, or box followed by its number from the latest screenshot."
        val BOX_NUMBER = Regex("box ([1-9][0-9]*)", RegexOption.IGNORE_CASE)
        val READ_ONLY_TOOLS = setOf("read_screen", "take_screenshot")
        val VISION_TOOLS = setOf("take_screenshot", "click_element_by_id")
        val SEND_LABEL = Regex("send(?: message)?", RegexOption.IGNORE_CASE)
        val CONSEQUENTIAL = Regex("\\b(?:buy|purchase|pay|delete|send|submit|transfer|erase|remove|sign out|call|confirm)\\b",
            RegexOption.IGNORE_CASE)
        fun tool(name: String, description: String, vararg parameters: Pair<String, String>) =
            FunctionDeclaration(name, description, parameters.associate { (key, hint) -> key to Schema.string(hint) })
    }
}
internal fun parseLiveControlId(argument: JsonElement?): Int? {
    val text = (argument as? JsonPrimitive)?.content?.trim()?.takeIf { it.length <= 24 } ?: return null
    val number = text.toBigDecimalOrNull() ?: return null
    return try {
        number.intValueExact().takeIf { it > 0 }
    } catch (_: ArithmeticException) {
        null
    }
}
