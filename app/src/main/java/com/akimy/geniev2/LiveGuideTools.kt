package com.akimy.geniev2

import android.content.Intent
import com.google.firebase.ai.type.FunctionCallPart
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.FunctionResponsePart
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.Tool
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId

internal class LiveGuideTools(
    private val app: GenieApp,
    private val observe: () -> ScreenReading?,
    private val selectControl: (Selection) -> SelectionResult,
    private val move: (ScreenReading, GuideMovement) -> Boolean,
    private val launcher: GuideAppLauncher,
    private val subtitles: suspend () -> String,
    private val spokenSession: Boolean,
    visuals: GuideVisuals? = null,
    private val messageAction: ((MessageAction) -> ScanResult?)? = null
) : AutoCloseable {
    private var reading: ScreenReading? = null
    private var controls = emptyMap<Int, ControlTarget>()
    private var revision = 0
    private var nextControlId = 1
    private val privacy = EvidencePrivacy()
    private val visual = visuals?.let(::GuideVisualSession)
    private var pendingVisual: ByteArray? = null
    var pendingMessage: PreparedMessage? = null
        private set
    private val completed = mutableMapOf<String, FunctionResponsePart>()
    var endRequested = false
        private set
    var pauseRequested = false
        private set

    val declarations = Tool.functionDeclarations(listOf(
        tool("read_screen", "Read the current screen heading and labeled controls. Use this to answer what is on screen."),
        tool("prepare_send", "When the user asks to send their message, verify the current recipient and draft for spoken confirmation. " +
            "Read the returned recipient and draft aloud exactly and ask the user to say confirm send or cancel.",
            "recipient" to "The exact visible recipient name in the screen header."),
        FunctionDeclaration(
            "find_control",
            "Find matching Android controls by label or role. Return fresh ids and optionally search by scrolling.",
            mapOf(
                "query" to Schema.string("A likely label or role for the user's requested target."),
                "scroll" to Schema.enumeration(listOf("down", "up"), "Search in this direction if the target is off screen.")
            ),
            optionalParameters = listOf("scroll")
        ),
        tool("inspect_screen", "Capture the current app for visual inspection when Android's labels are insufficient. " +
            "The image has the same numeric control IDs and an adaptive grid for looking closer."),
        FunctionDeclaration(
            "inspect_region", "Zoom in on a grid region from the latest inspect_screen image.",
            mapOf("frame" to Schema.integer("The frame id from inspect_screen."),
                "cell" to Schema.string("One grid cell, for example D7."))
        ),
        FunctionDeclaration(
            "mark_visual_target", "Mark the exact outline of an unlabelled navigation target in the latest zoomed region. " +
                "A marked image is returned for checking before activation.",
            mapOf(
                "frame" to Schema.integer("The frame id from inspect_region."),
                "region" to Schema.integer("The region id from the latest inspect_region result."),
                "description" to Schema.string("The visible control and the navigation action it performs."),
                "left" to Schema.integer("Left edge in the zoomed image, 0 to 1000."),
                "top" to Schema.integer("Top edge in the zoomed image, 0 to 1000."),
                "right" to Schema.integer("Right edge in the zoomed image, 0 to 1000."),
                "bottom" to Schema.integer("Bottom edge in the zoomed image, 0 to 1000.")
            )
        ),
        FunctionDeclaration(
            "activate_visual_target", "Tap the checked visual mark for the requested navigation action on this screen.",
            mapOf("frame" to Schema.integer("The current marked frame id."),
                "target" to Schema.integer("The visual target id returned by mark_visual_target."))
        ),
        FunctionDeclaration(
            "activate_control",
            "Tap a clickable control from the latest screen snapshot after the user asks for it.",
            mapOf("control" to Schema.integer("The numeric id of a clickable item from the latest controls list."))
        ),
        FunctionDeclaration(
            "enter_text",
            "Fill a visible editable field with text the user requested. This leaves a draft for the user.",
            mapOf(
                "control" to Schema.integer("The numeric id of an item with editable=true in the latest controls list."),
                "text" to Schema.string("The text the user asked to enter. Preserve their wording and punctuation."),
                "mode" to Schema.enumeration(
                    listOf("draft", "append", "replace"),
                    "Draft fills an empty field. Append adds text to the end and replace replaces existing text. " +
                        "Use append or replace only when the user asks for that edit."
                )
            ),
            optionalParameters = listOf("mode")
        ),
        tool("open_app", "Open an installed Android app the user names.", "name" to "The app name, such as WhatsApp."),
        tool("navigate", "Use an explicitly requested Android navigation action.", "direction" to "back, home, scroll_down or scroll_up"),
        tool("recall", "Retrieve relevant evidence from the user's current session and enabled history for a question about the past.",
            "question" to "The user's question about what they previously saw or heard."),
        tool("recall_recording", "Start or stop screen Recall, or check its state.", "action" to "start, stop, or status"),
        tool("live_subtitles", "Start, stop, or check live captions for media playing on this phone.",
            "action" to "start, stop, or status"),
        tool("end_conversation", "Return to the Gemma wake word, or turn it off if asked to stop listening.",
            "action" to "sleep for ending this session, or stop_listening for disabling wake listening")
    ))

    suspend fun execute(call: FunctionCallPart): FunctionResponsePart {
        pendingVisual = null
        call.id?.let { id -> completed[id]?.let { return it } }
        fun rawArg(name: String) = (call.args[name] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        fun arg(name: String) = rawArg(name).trim()
        val response = when {
            !app.guideUnlocked.value || !app.serviceConnected.value -> reply("Genie is unavailable while the phone is locked.")
            !spokenSession && call.name !in READ_ONLY_TOOLS -> reply("This screen shortcut only describes the current screen.")
            endRequested -> reply("The conversation is ending.")
            pendingMessage != null && call.name != "end_conversation" ->
                reply("A verified draft is waiting for its spoken readback. Read the recipient and draft, then ask the user to say confirm send or cancel.")
            call.name in VISION_TOOLS && (visual == null || !app.guideVisualEnabled.value) ->
                reply("Visual screen assistance is off. Android controls may still be available.")
            else -> when (call.name) {
                "read_screen" -> buildJsonObject {
                    put("result", publishScreen(observe()) ?: JsonPrimitive("Genie couldn't read the current screen."))
                }
                "find_control" -> findControl(arg("query"), arg("scroll"))
                "prepare_send" -> prepareSend(arg("recipient"))
                "inspect_screen" -> inspectScreen()
                "inspect_region" -> inspectRegion(parseLiveControlId(call.args["frame"]), arg("cell"))
                "mark_visual_target" -> markVisualTarget(call.args, arg("description"))
                "activate_visual_target" -> activateVisualTarget(
                    parseLiveControlId(call.args["frame"]), parseLiveControlId(call.args["target"])
                )
                "activate_control" -> useControl(call.args["control"])
                "enter_text" -> enterText(call.args["control"], rawArg("text"), arg("mode"))
                "open_app" -> openApp(arg("name"))
                "navigate" -> navigate(arg("direction"))
                "recall" -> reply(recall(arg("question")))
                "recall_recording" -> reply(recallRecording(arg("action")))
                "live_subtitles" -> reply(liveSubtitles(arg("action")))
                "end_conversation" -> reply(endConversation(arg("action")))
                else -> reply("This tool is unavailable.")
            }
        }
        app.reportGuideIntent("Gemini Live called ${call.name}.")
        return FunctionResponsePart(call.name, response, call.id).also { part ->
            if (call.name != "prepare_send") call.id?.let { completed[it] = part }
        }
    }

    private fun reply(message: String, screen: JsonObject? = null, status: String? = null) = buildJsonObject {
        put("result", message)
        if (screen != null) put("screen", screen)
        if (status != null) put("status", status)
    }

    private fun publishScreen(snapshot: ScreenReading?, preferred: List<ControlTarget> = emptyList()): JsonObject? {
        reading = snapshot
        val choices = snapshot?.choices().orEmpty()
        val offered = (preferred + choices).asSequence().distinct().mapNotNull { target ->
            val label = privacy.redact(target.label)
            if (label.isBlank()) null else target to label
        }.take(64).associateBy { nextControlId++ }
        controls = offered.mapValues { (_, targetAndLabel) -> targetAndLabel.first }
        revision++
        if (snapshot == null) {
            guideDebug { "read_screen revision=$revision unavailable" }
            return null
        }
        guideDebug {
            "read_screen revision=$revision package=${snapshot.screen.packageId} window=${snapshot.screen.windowId} " +
                "clickable=${snapshot.screen.controls.buttons} labeled=${snapshot.targets.size} " +
                "unique=${choices.size} offered=${controls.size} ids=${controls.keys}"
        }
        return buildJsonObject {
            put("app", privacy.redact(snapshot.screen.source))
            snapshot.screen.title?.let { put("heading", privacy.redact(it)) }
            val header = snapshot.recipientContext.map { privacy.redact(it.label) }.filter { it.isNotBlank() }.take(12)
            if (header.isNotEmpty()) put("header", JsonArray(header.map(::JsonPrimitive)))
            put("layout", snapshot.screen.controls.description())
            put("controls", JsonArray(offered.map { (id, targetAndLabel) ->
                buildJsonObject {
                    put("id", id)
                    put("label", targetAndLabel.second)
                    put("clickable", targetAndLabel.first.clickable)
                    put("editable", targetAndLabel.first.editable)
                    targetAndLabel.first.role.takeIf { it.isNotBlank() }?.let { put("role", it) }
                    targetAndLabel.first.checked?.let { put("checked", it) }
                    if (targetAndLabel.first.selected) put("selected", true)
                    if (targetAndLabel.first.focused) put("focused", true)
                }
            }))
        }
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
        reading = null
        visual?.clear()
        repeat(5) {
            delay(150)
            if (send(MessageAction.Verify(message))?.activated == true) return "Send was pressed and the draft cleared."
        }
        return "Send was pressed. Genie couldn't verify that the draft cleared."
    }

    private suspend fun findControl(query: String, scroll: String): JsonObject {
        if (query.isBlank() || query.length > 120) return reply("Provide a short label or control role to find.")
        var current = observe() ?: return reply("Genie couldn't read the current screen.")
        val movement = when (scroll) {
            "up" -> GuideMovement.SCROLL_BACKWARD
            "down" -> GuideMovement.SCROLL_FORWARD
            "" -> null
            else -> return reply("Choose up or down to search beyond the visible controls.")
        }
        var matches = current.matchingControls(query)
        if (movement != null && matches.isEmpty()) {
            visual?.clear()
            for (step in 0 until 3) {
                if (!app.guideUnlocked.value || !app.serviceConnected.value || !move(current, movement)) {
                    break
                }
                val next = awaitScreenChange(current) ?: break
                if (next.screen.packageId != current.screen.packageId || next.screen.windowId != current.screen.windowId) {
                    return reply("The app changed while looking for the control.", publishScreen(next), "screen_changed")
                }
                current = next
                matches = current.matchingControls(query)
                if (matches.isNotEmpty()) return foundControls(current, matches)
            }
        }
        return foundControls(current, matches)
    }

    private fun foundControls(current: ScreenReading, matches: List<ControlTarget>): JsonObject {
        val screen = checkNotNull(publishScreen(current, matches))
        return buildJsonObject {
            put("result", if (matches.isEmpty()) "No matching Android control was found." else "Matching controls found.")
            put("screen", screen)
            put("matches", JsonArray(controls.filterValues { it in matches }.keys.map(::JsonPrimitive)))
        }
    }

    private suspend fun inspectScreen(): JsonObject {
        val session = visual ?: return reply("Visual screen assistance is unavailable.")
        val snapshot = session.capture() ?: return reply("Android couldn't capture the current app window.")
        val screen = publishScreen(snapshot)
        val view = session.overview(controls) ?: return reply("The visual frame is unavailable.")
        return visualReply(view, "Current app image. Use a numeric Android control or inspect a grid region.", screen)
    }

    private suspend fun inspectRegion(frame: Int?, cell: String): JsonObject {
        val view = frame?.let { visual?.inspectRegion(it, cell) }
            ?: return reply("The frame or grid cell is unavailable. Use inspect_screen for the current app.")
        return visualReply(view, "Zoomed app region. A visual target box uses coordinates from 0 to 1000 within this image.")
    }

    private suspend fun markVisualTarget(args: Map<String, JsonElement>, description: String): JsonObject {
        if (description.isBlank() || description.length > 120 || CONSEQUENTIAL.containsMatchIn(description)) {
            return reply("The visual target needs a clear navigation purpose.")
        }
        val frame = parseLiveControlId(args["frame"]) ?: return reply("Use the current inspected frame id.")
        val region = parseLiveControlId(args["region"]) ?: return reply("Use the current inspected region id.")
        val coordinates = listOf("left", "top", "right", "bottom").map { name ->
            parseGuideInteger(args[name]) ?: return reply("Use four integer edges from 0 to 1000 in the zoomed image.")
        }
        val (left, top, right, bottom) = coordinates
        val view = visual?.markTarget(frame, region, GuideRect(left, top, right, bottom), ::blockedVisualTarget)
            ?: return reply("The mark is unavailable. Inspect the region and outline the exact navigation control.")
        return visualReply(view, "Check that the marked box covers the requested control before activating its visual target id.")
    }

    private suspend fun activateVisualTarget(frame: Int?, target: Int?): JsonObject {
        if (frame == null || target == null) return reply("Use the current marked frame and visual target id.")
        val outcome = visual?.activate(frame, target, ::blockedVisualTarget) ?: VisualActivation.UNAVAILABLE
        guideDebug { "activate_visual_target frame=$frame target=$target result=${outcome.name.lowercase()}" }
        return when (outcome) {
            VisualActivation.CHANGED -> reply("Tap completed and the screen changed. Verify the user's destination.",
                publishScreen(observe()), "screen_changed_after_tap")
            VisualActivation.DELIVERED -> reply("Tap completed. Genie couldn't verify a resulting change.",
                publishScreen(observe()), "unverified")
            VisualActivation.STALE -> reply("The target changed before the tap. Inspect the current screen.", status = "screen_changed")
            VisualActivation.BLOCKED -> reply("That region contains a protected control. Continue with Android controls.")
            VisualActivation.UNAVAILABLE -> reply("Android couldn't activate that visual target.")
        }
    }

    private fun blockedVisualTarget(reading: ScreenReading, bounds: GuideRect): Boolean =
        reading.targets.any { target ->
            (target.editable || CONSEQUENTIAL.containsMatchIn(target.label)) && target.bounds?.intersect(bounds) != null
        }

    private fun visualReply(view: GuideVisualView, message: String, screen: JsonObject? = null): JsonObject {
        pendingVisual = view.jpeg
        return buildJsonObject {
            put("result", message)
            put("frame", view.frameId)
            if (view.columns > 0) put("columns", view.columns)
            if (view.rows > 0) put("rows", view.rows)
            view.regionId?.let { put("region", it) }
            view.targetId?.let { put("target", it) }
            if (screen != null) put("screen", screen)
        }
    }

    fun takeVisualInput(): ByteArray? = pendingVisual.takeIf { app.guideVisualEnabled.value }
        .also { pendingVisual = null }

    override fun close() {
        pendingVisual = null
        pendingMessage = null
        visual?.close()
    }

    private suspend fun enterText(argument: JsonElement?, text: String, mode: String): JsonObject {
        if (text.isBlank() || text.length > 4096) {
            return reply("Ask the user for the text to enter, up to 4096 characters.")
        }
        val editMode = TextEditMode.entries.firstOrNull { it.name.equals(mode.ifEmpty { "draft" }, ignoreCase = true) }
            ?: return reply("Choose draft, append, or replace.")
        return useControl(argument, text, editMode)
    }

    private suspend fun useControl(
        argument: JsonElement?, text: String? = null, editMode: TextEditMode = TextEditMode.DRAFT
    ): JsonObject {
        val tool = if (text == null) "activate_control" else "enter_text"
        val id = parseLiveControlId(argument)
        val loggedId = id?.toString() ?: if (argument == null) "<missing>" else "<malformed>"
        guideDebug { "$tool requested id=$loggedId revision=$revision" }
        val snapshot = reading
        if (snapshot == null) {
            guideDebug { "$tool id=$loggedId rejected: no current screen reading" }
            return reply("Read the current screen first.")
        }
        val target = id?.let(controls::get)
        if (target == null) {
            guideDebug {
                "$tool id=$loggedId rejected: invalid or stale control ID, current revision=$revision offered=${controls.size}"
            }
            return reply("That control ID is invalid. Call read_screen again and use a current numeric id.")
        }
        guideDebug {
            "$tool id=$loggedId package=${snapshot.screen.packageId} window=${snapshot.screen.windowId} " +
                target.diagnosticNode()
        }
        if (text == null) {
            if (!target.clickable) return reply("The control cannot be tapped.")
            if (target.isSendControl()) return reply("Use prepare_send for the current recipient when the user asks to send.")
            val sensitiveAction = CONSEQUENTIAL.find(target.label)
            if (sensitiveAction != null) {
                guideDebug { "activate_control id=$loggedId rejected: sensitive-action filter, keyword=${sensitiveAction.value.lowercase()}" }
                return reply("Genie cannot perform this protected action through the navigation tool.")
            }
        } else if (!target.editable) {
            return reply("Choose a control with editable=true to enter text.")
        }
        reading = null
        visual?.clear()
        val outcome = selectControl(Selection(snapshot, target, text, editMode))
        guideDebug { "$tool id=$loggedId result=${outcome.name.lowercase()}" }
        if (outcome == SelectionResult.SCREEN_CHANGED) return reply(
            "The requested action did not run. Check the updated screen against the user's original destination before choosing a new control.",
            publishScreen(observe()),
            status = "screen_changed"
        )
        if (text == null) {
            if (outcome != SelectionResult.APPLIED) return reply("Android could not tap that control. Read the current screen before continuing.")
            val next = publishScreen(awaitScreenChange(snapshot))
            return reply("Activated ${privacy.redact(target.label)}.", next)
        }
        val message = when (outcome) {
            SelectionResult.APPLIED -> "Entered the requested text. For a message, the draft is ready for the user to send."
            SelectionResult.SCREEN_CHANGED, SelectionResult.UNAVAILABLE -> "Android could not fill that field. Read the current screen before continuing."
            SelectionResult.EXISTING_TEXT -> "This field already has text. Ask whether to add the requested words or replace the draft."
            SelectionResult.TEXT_TOO_LONG -> "The edit exceeds this field's text limit. Ask the user for a shorter draft."
            SelectionResult.UNVERIFIED -> "Android accepted text entry but Genie could not verify it."
        }
        return reply(message, status = outcome.name.lowercase())
    }

    private suspend fun awaitScreenChange(previous: ScreenReading): ScreenReading? {
        repeat(6) {
            delay(125)
            val current = observe()
            if (current != null && !previous.sameState(current)) return current
        }
        return null
    }

    private suspend fun openApp(name: String): JsonObject {
        if (name.isBlank() || name.length > 100) return reply("Ask which installed app to open.")
        val targets = explicitAppMatches(name, launcher.candidates("open $name"))
        if (targets.isEmpty()) return reply("No installed app matched that name.")
        if (targets.size > 1) return reply("Multiple installed apps matched that name. Ask for its full app name.")
        val target = targets.single()
        if (!launcher.launch(target)) return reply("Android couldn't open ${target.label}.")
        reading = null
        visual?.clear()
        repeat(24) {
            val current = observe()
            if (current?.screen?.packageId == target.packageId) {
                return reply("Opened ${target.label}.", publishScreen(current))
            }
            delay(125)
        }
        return reply("Requested ${target.label}, but Genie couldn't verify the resulting screen.")
    }

    private suspend fun navigate(direction: String): JsonObject {
        val movement = when (direction) {
            "back" -> GuideMovement.BACK
            "home" -> GuideMovement.HOME
            "scroll_down" -> GuideMovement.SCROLL_FORWARD
            "scroll_up" -> GuideMovement.SCROLL_BACKWARD
            else -> return reply("Ask for one of back, home, scroll down or scroll up.")
        }
        val snapshot = observe() ?: return reply("Genie couldn't read the current screen.")
        reading = null
        visual?.clear()
        return if (move(snapshot, movement)) {
            reply("Android performed the requested navigation.", publishScreen(awaitScreenChange(snapshot)))
        } else reply("That navigation action was unavailable.")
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
        val READ_ONLY_TOOLS = setOf("read_screen", "inspect_screen", "inspect_region")
        val VISION_TOOLS = setOf("inspect_screen", "inspect_region", "mark_visual_target", "activate_visual_target")
        val CONSEQUENTIAL = Regex("\\b(?:buy|purchase|pay|delete|send|submit|transfer|erase|remove|sign out|call|confirm)\\b",
            RegexOption.IGNORE_CASE)
        fun tool(name: String, description: String, vararg parameters: Pair<String, String>) =
            FunctionDeclaration(name, description, parameters.associate { (key, hint) -> key to Schema.string(hint) })
    }
}

internal fun parseLiveControlId(argument: JsonElement?): Int? = parseGuideInteger(argument)?.takeIf { it > 0 }

private fun parseGuideInteger(argument: JsonElement?): Int? {
    val text = (argument as? JsonPrimitive)?.content?.trim()?.takeIf { it.length <= 24 } ?: return null
    val number = text.toBigDecimalOrNull() ?: return null
    return try {
        number.intValueExact()
    } catch (_: ArithmeticException) {
        null
    }
}
