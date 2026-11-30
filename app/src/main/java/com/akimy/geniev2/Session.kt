package com.akimy.geniev2

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

data class Controls(val buttons: Int, val fields: Int, val scrollable: Boolean) {
    fun description() = buildList {
        if (buttons > 0) add(if (buttons == 1) "1 tappable control" else "$buttons tappable controls")
        if (fields > 0) add(if (fields == 1) "1 input field" else "$fields input fields")
        if (scrollable) add("scrolling available")
    }.joinToString(", ").ifEmpty { "No interactive controls detected" }
}

data class Screen(
    val source: String,
    val lines: List<String>,
    val actions: List<String>,
    val controls: Controls,
    val seenAt: Long,
    val packageId: String = "",
    val windowId: Int = -1,
    val title: String? = null,
    val conversation: String? = null,
    val messages: List<CapturedMessage> = emptyList()
)

data class CapturedMessage(val text: String, val sender: String?, val displayedTime: String?)

enum class Mode { IDLE, LIVE, MEDIA, SAMPLE }

data class CapturedApp(val name: String, val textEntries: Int)

data class Session(
    val mode: Mode = Mode.IDLE,
    val screens: List<Screen> = emptyList(),
    val transcript: List<Evidence> = emptyList(),
    val id: String? = null,
    val captureOnly: Boolean = false,
    val capturedApps: Map<String, CapturedApp> = emptyMap()
) {
    internal fun observations(): List<Observation> = screens.flatMap { it.recallObservations() } +
        transcript.map { Observation(it.source, it.sourceId ?: "media", it.quote, it.seenAt, it.segmentMs) }
}

// The activity and accessibility service mutate the session on Android's main thread.
class SessionMemory {
    private val current = MutableStateFlow(Session())
    val state = current.asStateFlow()
    var generation = 0L
        private set

    fun startLive() {
        if (current.value.mode == Mode.MEDIA) {
            current.value = current.value.copy(mode = Mode.LIVE)
        } else {
            generation++
            current.value = Session(Mode.LIVE, id = UUID.randomUUID().toString())
        }
    }
    fun startMedia() {
        if (current.value.mode == Mode.IDLE) {
            generation++
            current.value = Session(Mode.MEDIA, id = UUID.randomUUID().toString())
        }
    }

    fun startCaptureOnly() {
        if (current.value.captureOnly) return
        if (current.value.mode != Mode.LIVE) startLive()
        current.value = current.value.copy(captureOnly = true, capturedApps = emptyMap())
    }

    fun finishCaptureOnly() {
        current.value = current.value.copy(captureOnly = false)
    }

    fun end() { generation++; current.value = Session() }

    fun startSample(now: Long) {
        current.value = Session(Mode.SAMPLE, listOf(
            Screen("Sample messages", listOf("Tunde: The event is at the main auditorium."),
                listOf("Reply"), Controls(1, 1, false), now),
            Screen("Sample calendar", listOf("Friday", "Community meetup at 4 pm"),
                listOf("Add event"), Controls(1, 0, true), now)
        ))
    }

    internal var remember: ((String, List<Observation>) -> Unit)? = null

    fun record(screen: Screen) {
        val session = current.value
        if (session.mode != Mode.LIVE) return
        if (session.captureOnly && screen.lines.isEmpty()) return
        val sourceId = screen.packageId.ifBlank { screen.source }
        val captured = if (session.captureOnly) {
            session.capturedApps + (sourceId to CapturedApp(screen.source, screen.lines.size))
        } else session.capturedApps
        val previous = session.screens.lastOrNull()
        if (previous != null && previous.copy(seenAt = screen.seenAt) == screen) {
            if (captured != session.capturedApps) current.value = session.copy(capturedApps = captured)
            return
        }
        current.value = session.copy(screens = (session.screens + screen).takeLast(30), capturedApps = captured)
        if (!session.captureOnly) session.id?.let { id -> remember?.invoke(id, screen.recallObservations()) }
    }

    fun recordTranscript(text: String, time: Long, segmentMs: Long, mediaId: String) {
        val session = current.value
        val id = session.id ?: return
        if (session.captureOnly || session.mode !in listOf(Mode.LIVE, Mode.MEDIA) || text.isBlank() ||
            CredentialFilter.excludes(text)) return
        val evidence = Evidence("Media playback", text.take(1200), time, segmentMs, mediaId)
        current.value = session.copy(transcript = (session.transcript + evidence).takeLast(90))
        remember?.invoke(id, listOf(Observation(evidence.source, mediaId, evidence.quote, time, segmentMs)))
    }
}

data class Evidence(
    val source: String,
    val quote: String,
    val seenAt: Long,
    val segmentMs: Long? = null,
    val sourceId: String? = null,
    val conversation: String? = null,
    val sender: String? = null,
    val displayedTime: String? = null
)

private const val RECALL_PASSAGE_CHARS = 350
private const val RECALL_PASSAGE_OVERLAP = 50

private fun Screen.recallObservations(): List<Observation> {
    val sourceId = packageId.ifBlank { source }
    if (messages.isEmpty()) {
        return recallPassages().map { Observation(source, sourceId, it, seenAt, conversation = conversation) }
    }
    return messages.flatMap { message ->
        copy(lines = listOf(message.text)).recallPassages().map { text ->
            Observation(source, sourceId, text, seenAt, conversation = conversation,
                sender = message.sender, displayedTime = message.displayedTime)
        }
    }
}

/** Preserve accessible wording and keep short nearby lines together, such as a title and its details. */
internal fun Screen.recallPassages(): List<String> = buildList {
    val passage = StringBuilder()
    for (line in lines.asSequence().flatMap { it.lineSequence() }.map(String::trim).filter(String::isNotEmpty)) {
        if (passage.isNotEmpty() && passage.length + 1 + line.length > RECALL_PASSAGE_CHARS) {
            add(passage.toString())
            passage.clear()
        }
        if (line.length > RECALL_PASSAGE_CHARS) {
            addAll(line.splitRecallLine())
        } else {
            if (passage.isNotEmpty()) passage.append('\n')
            passage.append(line)
        }
    }
    if (passage.isNotEmpty()) add(passage.toString())
}

private fun String.splitRecallLine(): List<String> = buildList {
    var start = 0
    while (start < length) {
        val limit = (start + RECALL_PASSAGE_CHARS).coerceAtMost(length)
        val end = if (limit == length) limit else {
            (limit downTo limit - RECALL_PASSAGE_OVERLAP).firstOrNull { this@splitRecallLine[it].isWhitespace() }
                ?: (if (this@splitRecallLine[limit].isLowSurrogate()) limit - 1 else limit)
        }
        substring(start, end).trim().takeIf(String::isNotEmpty)?.let(::add)
        if (end == length) break
        val overlap = end - RECALL_PASSAGE_OVERLAP
        start = (overlap until end).firstOrNull { this@splitRecallLine[it].isWhitespace() }?.plus(1)
            ?: (if (this@splitRecallLine[overlap].isLowSurrogate()) overlap - 1 else overlap)
    }
}

object RecallIndex {
    private val words = Regex("[\\p{L}\\p{N}]+")
    private val stopWords = "a an the at to of in is was are were for on my i it that this what where when who did do does say said see saw from about me please can you earlier find".split(" ").toSet()
    internal fun tokens(text: String) = words.findAll(text.lowercase()).map { it.value }
        .filter { it !in stopWords }.toSet()

    fun candidates(question: String, screens: List<Screen>): List<Evidence> {
        val query = tokens(question)
        if (query.isEmpty()) return emptyList()
        return screens.asReversed().flatMap { screen ->
            screen.recallPassages().map { Evidence(screen.source, it, screen.seenAt) }
        }.distinctBy { it.source to it.quote }
            .map { evidence -> evidence to tokens(evidence.quote).intersect(query).size }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(5)
            .map { it.first }
    }

    fun recentPassages(screens: List<Screen>): List<Evidence> =
        screens.asReversed().take(5).flatMap { screen ->
            screen.recallPassages().sortedByDescending { it.length }.take(3).map {
                Evidence(screen.source, it, screen.seenAt)
            }
        }.distinctBy { it.source to it.quote }
}
