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
    val title: String? = null
)

enum class Mode { IDLE, LIVE, MEDIA, SAMPLE }

data class Session(
    val mode: Mode = Mode.IDLE,
    val screens: List<Screen> = emptyList(),
    val transcript: List<Evidence> = emptyList(),
    val id: String? = null
) {
    internal fun observations(): List<Observation> = screens.flatMap { screen ->
        screen.lines.map { Observation(screen.source, screen.packageId.ifBlank { screen.source }, it, screen.seenAt) }
    } + transcript.map { Observation(it.source, it.sourceId ?: "media", it.quote, it.seenAt, it.segmentMs) }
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
        val previous = session.screens.lastOrNull()
        if (previous != null && previous.copy(seenAt = screen.seenAt) == screen) return
        current.value = session.copy(screens = (session.screens + screen).takeLast(30))
        session.id?.let { id ->
            remember?.invoke(id, screen.lines.map {
                Observation(screen.source, screen.packageId.ifBlank { screen.source }, it, screen.seenAt)
            })
        }
    }

    fun recordTranscript(text: String, time: Long, segmentMs: Long, mediaId: String) {
        val session = current.value
        val id = session.id ?: return
        if (session.mode !in listOf(Mode.LIVE, Mode.MEDIA) || text.isBlank() || CredentialFilter.excludes(text)) return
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
    val sourceId: String? = null
)

object RecallIndex {
    private val words = Regex("[\\p{L}\\p{N}]+")
    private val stopWords = "a an the at to of in is was are were for on my i it that this what where when who did do does say said see saw from about me please can you earlier find".split(" ").toSet()
    internal fun tokens(text: String) = words.findAll(text.lowercase()).map { it.value }
        .filter { it !in stopWords }.toSet()

    fun candidates(question: String, screens: List<Screen>): List<Evidence> {
        val query = tokens(question)
        if (query.isEmpty()) return emptyList()
        return screens.asReversed().flatMap { screen ->
            screen.lines.map { Evidence(screen.source, it, screen.seenAt) }
        }.distinctBy { it.source to it.quote }
            .map { evidence -> evidence to tokens(evidence.quote).intersect(query).size }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(5)
            .map { it.first }
    }

    fun recentPassages(screens: List<Screen>): List<Evidence> =
        screens.asReversed().take(5).flatMap { screen ->
            screen.lines.sortedByDescending { it.length }.take(3).map {
                Evidence(screen.source, it, screen.seenAt)
            }
        }.distinctBy { it.source to it.quote }
}
