package com.akimy.geniev2

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecallInspector(session: Session, app: GenieApp, close: () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(
        usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn
    )) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = 680.dp).fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { SectionTitle("Inspect Recall") }
                        TextButton(onClick = close) { Text("Done") }
                    }
                    var selected by remember { mutableIntStateOf(0) }
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                        listOf("Captured", "Saved", "Search").forEachIndexed { index, label ->
                            SegmentedButton(selected = selected == index, onClick = { selected = index },
                                shape = SegmentedButtonDefaults.itemShape(index, 3)) { Text(label) }
                        }
                    }
                    when (selected) {
                        0 -> CapturedRecallList(session, app)
                        1 -> SavedRecallList(app.history)
                        else -> RecallSearchResults(app.history)
                    }
                }
            }
        }
    }
}

@Composable
private fun RecallSearchResults(history: PrivateHistory) {
    val trace by history.lastSearch.collectAsState()
    val sent by history.lastVoiceResponse.collectAsState()
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            ToolCard(tint = MaterialTheme.colorScheme.primaryContainer) {
                val search = trace
                if (search == null) Text("Ask a Recall question to see how Genie found the answer.")
                else {
                    Text("Last local search", style = MaterialTheme.typography.titleMedium)
                    Text("${search.durationMs} ms · ${search.indexedVectors} ObjectBox vectors")
                    Text("${search.matches.count { it.similarity > 0 }} semantic matches among ${search.matches.size} results")
                }
            }
        }
        items(trace?.matches.orEmpty()) { match ->
            val item = match.observation
            val scores = buildList {
                item.conversation?.let(::add)
                item.sender?.let(::add)
                if (match.keywords > 0) add("Keyword match")
                if (match.similarity > 0) add("ObjectBox match %.2f".format(match.similarity))
            }.joinToString(" · ")
            RecallTextCard(item.source, item.time, scores, item.text)
        }
        sent?.let { response ->
            item { RecallTextCard("Latest voice response", response.at, "Gemini Live", response.json) }
        }
    }
}

@Composable
private fun CapturedRecallList(session: Session, app: GenieApp) {
    val screens = session.screens
    val captions = session.transcript
    val characters = remember(screens, captions) {
        screens.sumOf { screen -> screen.lines.sumOf(String::length) } + captions.sumOf { it.quote.length }
    }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            ToolCard(tint = MaterialTheme.colorScheme.primaryContainer) {
                Text("Currently in memory", style = MaterialTheme.typography.titleMedium)
                Text("${screens.size} screen snapshots · ${captions.size} caption segments")
                Text("${formatCount(characters.toLong())} text characters")
                if (characters == 0) Text("Open another app during a Recall session to see captured text here.")
            }
        }
        if (BuildConfig.DEBUG) item {
            val logging by app.recallPayloadLogging.collectAsState()
            ToolCard {
                Row(Modifier.fillMaxWidth().toggleable(value = logging, role = Role.Switch,
                    onValueChange = { app.recallPayloadLogging.value = it }),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Log outgoing Recall payload", style = MaterialTheme.typography.titleSmall)
                        Text("Shows the exact tool response in Logcat.", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = logging, onCheckedChange = null)
                }
            }
        }
        items(screens.asReversed()) { screen ->
            val text = remember(screen) { screen.lines.joinToString("\n") }
            RecallTextCard(screen.source, screen.seenAt, "${screen.lines.size} text entries", text)
        }
        items(captions.asReversed()) { caption ->
            RecallTextCard(caption.source, caption.seenAt, "Caption segment", caption.quote)
        }
    }
}

@Composable
private fun SavedRecallList(history: PrivateHistory) {
    val enabled by history.enabled.collectAsState()
    if (!enabled) {
        Box(Modifier.padding(20.dp)) { ToolCard { Text("Private History is off. Turn it on in Recaps to save passages.") } }
        return
    }
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf<SavedRecallPage?>(null) }
    var entries by remember { mutableStateOf(emptyList<SavedRecallEntry>()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }

    suspend fun load(beforeId: Long?) {
        if (loading) return
        loading = true
        error = false
        try {
            val result = history.inspect(beforeId)
            page = result
            entries = if (beforeId == null || result == null) result?.entries.orEmpty() else entries + result.entries
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = true
        } finally {
            loading = false
        }
    }

    LaunchedEffect(history) { load(null) }
    Column {
        ToolCard(tint = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("Private History", style = MaterialTheme.typography.titleMedium)
                    page?.let {
                        Text("${formatCount(it.passageCount)} saved passages")
                        Text("${formatCount(it.payloadBytes)} bytes of encrypted passage data",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                TextButton(onClick = { scope.launch { load(null) } }, enabled = !loading) { Text("Refresh") }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error) Text("Couldn’t read saved passages. Try refreshing.",
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (!loading && page?.passageCount == 0L) Text("No saved passages yet.")
        }
        LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(entries, key = { it.id }) { entry ->
                val observation = entry.observation
                val index = if (entry.indexed) "With search vector" else "Text only"
                val detail = "$index · ${formatCount(entry.payloadBytes)} bytes"
                RecallTextCard(observation.source, observation.time, detail, observation.text)
            }
            page?.nextBeforeId?.let { before ->
                item {
                    OutlinedButton(onClick = { scope.launch { load(before) } }, enabled = !loading,
                        modifier = Modifier.fillMaxWidth()) { Text("Load older passages") }
                }
            }
        }
    }
}

@Composable
private fun RecallTextCard(source: String, time: Long, detail: String, text: String) {
    var expanded by remember(time, text) { mutableStateOf(false) }
    var overflows by remember(text) { mutableStateOf(false) }
    val context = LocalContext.current
    val timestamp = remember(context, time) { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM).format(Date(time)) }
    ToolCard {
        Text(source, style = MaterialTheme.typography.titleMedium)
        Text("$timestamp · $detail", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text.ifBlank { "This screen yielded no text." },
            maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow })
        if (expanded || overflows) TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "Show less" else "Show full text")
        }
    }
}

private fun formatCount(value: Long): String = NumberFormat.getIntegerInstance().format(value)
