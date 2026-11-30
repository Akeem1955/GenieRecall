package com.akimy.geniev2

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun RecallPanel(
    session: Session,
    assistant: GenieAnswers,
    app: GenieApp,
    startScreen: () -> Unit,
    connected: Boolean,
    showSample: () -> Unit,
    end: () -> Unit,
    save: () -> Unit
) {
    val sample = session.mode == Mode.SAMPLE
    val live = session.mode == Mode.LIVE || session.mode == Mode.MEDIA
    val latest = session.screens.lastOrNull()
    val history = app.history
    val stored by history.enabled.collectAsState()
    val voiceActive by app.recallVoiceActive.collectAsState()
    val scope = rememberCoroutineScope()
    var question by remember { mutableStateOf(if (sample) "Where did Tunde say the event was?" else "") }
    var answer by remember { mutableStateOf<Answer?>(null) }
    var working by remember { mutableStateOf(false) }
    var inspect by remember { mutableStateOf(false) }

    if (inspect) RecallInspector(session, app) { inspect = false }

    fun submit(request: suspend () -> Answer) {
        if (working) return
        working = true
        answer = null
        scope.launch {
            try { answer = request() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { answer = Answer("Genie couldn’t read private history.", "Local search") }
            finally { working = false }
        }
    }

    if (session.captureOnly) {
        val unlocked by app.guideUnlocked.collectAsState()
        val recording = connected && unlocked
        SectionTitle("Recall", "Open an app to check what Genie can capture from its screen.")
        ToolCard(tint = MaterialTheme.colorScheme.primaryContainer) {
            StateLozenge(if (recording) "Recording only" else "Recording paused", recording)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                if (session.capturedApps.isEmpty()) Text("No app text captured yet")
                session.capturedApps.values.forEach { app ->
                    Text("${app.name} · ${app.textEntries} text entries")
                }
            }
            Text("Genie keeps the last 30 screens in memory for this test.")
            Button(onClick = { inspect = true }) { Text("Inspect Recall") }
            OutlinedButton(onClick = app.memory::finishCaptureOnly) { Text("Finish recording test") }
        }
        return
    }

    SectionTitle("Recall", "Ask about something you saw or heard earlier.")
    ToolCard(tint = MaterialTheme.colorScheme.primaryContainer) {
        StateLozenge(if (session.mode == Mode.IDLE && stored) "Private history on" else session.statusLabel(), live || stored)
        val title = when {
            sample -> "Try asking about Tunde’s message"
            latest != null -> latest.source
            session.mode == Mode.MEDIA -> "Listening session"
            session.mode == Mode.LIVE -> "Ready to remember screens"
            stored -> "Search saved screen text and captions"
            else -> "Start remembering"
        }
        Text(title, style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.semantics { heading() })
        if (session.mode == Mode.IDLE || session.mode == Mode.MEDIA) {
            Text(if (session.mode == Mode.IDLE) "Start a screen session to build recall while you use other apps."
                else "You can add screen recall and keep all of this session’s captions.",
                color = MaterialTheme.colorScheme.onPrimaryContainer)
            OutlinedButton(onClick = startScreen) {
                Text(if (!connected) "Enable screen guide" else if (session.mode == Mode.MEDIA) "Also remember screens" else "Start a session")
            }
            if (!stored && session.mode == Mode.IDLE) TextButton(onClick = showSample) { Text("Try a sample session") }
        }
        if (session.mode == Mode.LIVE) {
            Text("Activate the floating Genie logo while using another app to hear a screen guide.",
                color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        if (BuildConfig.DEBUG && connected && !sample) {
            OutlinedButton(onClick = app.memory::startCaptureOnly, enabled = !working) { Text("Record only") }
        }
        if (!sample) TextButton(onClick = { inspect = true }) { Text("Inspect Recall") }
    }

    ToolCard {
        Text("Ask Genie", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        OutlinedTextField(question, { question = it.take(400) }, enabled = !working && !voiceActive,
            label = { Text(if (session.mode == Mode.IDLE && stored) "Ask about private history" else "Your question") },
            placeholder = { Text("Where was the meetup?") }, minLines = 2, maxLines = 4,
            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium)
        if (!working) RecallVoiceButton(app)
        Button(onClick = {
            val submitted = question
            submit {
                val evidence = if (sample) emptyList() else history.search(submitted, session.observations())
                assistant.recall(submitted, session.screens, evidence)
            }
        }, enabled = (latest != null || session.transcript.isNotEmpty() || stored) && question.isNotBlank() &&
            !working && !voiceActive,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            GenieGlyph(Glyph.WAND, size = 19.dp)
            Spacer(Modifier.width(9.dp))
            Text("Ask Genie")
        }
        if (latest != null) OutlinedButton(onClick = { submit { assistant.describe(latest) } },
            enabled = !working && !voiceActive, modifier = Modifier.fillMaxWidth()) { Text("Describe last screen") }
    }
    if (working) ToolCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            Text("Looking through the evidence…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
    AnimatedVisibility(answer != null, enter = fadeIn(tween(180)), exit = fadeOut(tween(90))) {
        answer?.let { result -> AnswerCard(result) }
    }
    if (live || sample) {
        if (stored && live) TextButton(onClick = save, modifier = Modifier.fillMaxWidth()) {
            Text("End session and keep private history")
        }
        TextButton(onClick = end, modifier = Modifier.fillMaxWidth()) {
            Text("End session and erase", color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun AnswerCard(answer: Answer) {
    ToolCard(tint = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GenieGlyph(Glyph.RECALL, color = MaterialTheme.colorScheme.primary, size = 19.dp)
            Text(answer.origin, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Text(answer.body, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
        answer.evidence?.let { item ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(item.seenAt))
            val media = item.segmentMs?.let { " · %d:%02d into capture".format(it / 60_000, (it / 1_000) % 60) }.orEmpty()
            Text("${item.source} · $time$media", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}
