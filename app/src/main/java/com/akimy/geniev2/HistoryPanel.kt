package com.akimy.geniev2

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneOffset

internal data class RecapExport(val day: Long, val text: String)

@Composable
internal fun HistoryPanel(session: Session, history: PrivateHistory, assistant: GenieAnswers, firebaseReady: Boolean) {
    val context = LocalContext.current
    val app = context.applicationContext as GenieApp
    val scope = rememberCoroutineScope()
    val enabled by history.enabled.collectAsState()
    val error by history.error.collectAsState()
    var confirmation by remember { mutableStateOf(false) }
    var recaps by remember(session.id, enabled) { mutableStateOf<Map<Long, String>?>(null) }
    var selected by remember(session.id, enabled) { mutableStateOf<Long?>(null) }
    var draft by remember(session.id, enabled) { mutableStateOf("") }
    val exporting by app.pendingRecapExport.collectAsState()
    var status by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val exportData = app.pendingRecapExport.getAndUpdate { null }
        if (uri != null && exportData == null) status = "Open a recap and choose Export text again."
        if (uri != null && exportData != null && exportData.day < System.currentTimeMillis() - RETENTION_MS) {
            status = "This recap expired."
        } else if (uri != null && exportData != null) scope.launch {
            status = try {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(exportData.text) }
                }
                "Recap exported."
            } catch (_: java.io.IOException) {
                "Couldn’t write the recap."
            } catch (_: SecurityException) {
                "Genie no longer has access to that file."
            } catch (_: IllegalArgumentException) {
                "The selected file is unavailable."
            }
        }
    }

    SectionTitle("Daily recaps", "Review what you saw or heard, and export a private text recap.")
    ToolCard(tint = MaterialTheme.colorScheme.primaryContainer) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GenieGlyph(Glyph.SHIELD, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text("Private history", style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.weight(1f).semantics { heading() })
            Switch(checked = enabled, onCheckedChange = { value ->
                if (!value) confirmation = true else history.setEnabled(true)
            }, modifier = Modifier.semantics { contentDescription = "Private history" })
        }
        Text("Saved recaps and selected evidence are encrypted on this phone and expire within seven days.",
            color = MaterialTheme.colorScheme.onPrimaryContainer)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    if (enabled || session.mode == Mode.LIVE || session.mode == Mode.MEDIA) {
        OutlinedButton(enabled = !loading, onClick = {
            loading = true
            scope.launch {
                try {
                    val data = history.recaps(session.observations())
                    recaps = data
                    selected = null
                    draft = ""
                    status = if (data.isEmpty()) "No recap is available yet." else ""
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status = "Couldn’t open private history."
                } finally {
                    loading = false
                }
            }
        }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            if (loading) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
            } else {
                GenieGlyph(Glyph.HISTORY, size = 18.dp)
                Spacer(Modifier.width(10.dp))
            }
            Text(if (loading) "Loading recaps…" else "Review daily recaps")
        }
    }
    recaps?.forEach { (day, recap) ->
        val date = Instant.ofEpochMilli(day).atOffset(ZoneOffset.UTC).toLocalDate()
        val displayDate = date.format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.LONG))
        Surface(onClick = { selected = day; draft = recap; status = "" }, modifier = Modifier.fillMaxWidth(),
            color = if (selected == day) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.large,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Row(Modifier.padding(horizontal = 18.dp, vertical = 15.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                GenieGlyph(Glyph.HISTORY, color = MaterialTheme.colorScheme.primary)
                Text(displayDate, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                GenieGlyph(Glyph.NEXT, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
    selected?.let { day ->
        ToolCard {
        Text("Review before export", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        OutlinedTextField(draft, { draft = it }, enabled = !checking, label = { Text("Review and edit the recap") },
            modifier = Modifier.fillMaxWidth(), minLines = 4, maxLines = 12, shape = MaterialTheme.shapes.medium)
        Text("Check for names or private details before exporting.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (firebaseReady) TextButton(enabled = draft.isNotBlank() && !checking, onClick = {
            val candidate = draft
            checking = true
            scope.launch {
                try {
                    val revised = assistant.redactPrivateEntities(candidate)
                    status = when {
                        revised == null -> "The on-device privacy check was unavailable."
                        revised == candidate -> "The on-device check found no additional details to remove."
                        else -> "Private details were removed. Review the updated recap."
                    }
                    if (selected == day && draft == candidate && revised != null) draft = revised
                } finally {
                    checking = false
                }
            }
        }) { Text(if (checking) "Checking on this phone…" else "Check for private details on this phone") }
        Button(enabled = draft.isNotBlank() && exporting == null && !checking, onClick = {
            if (day < System.currentTimeMillis() - RETENTION_MS) {
                selected = null
                draft = ""
                status = "This recap expired."
                return@Button
            }
            val privacy = EvidencePrivacy()
            val reviewed = draft.lines().map(privacy::redact).filter(String::isNotBlank).joinToString("\n")
            if (reviewed.isBlank()) {
                status = "There’s no text to export after redaction."
            } else if (reviewed != draft) {
                draft = reviewed
                status = "Review the redacted text, then choose Export text again."
            } else {
                app.pendingRecapExport.value = RecapExport(day, reviewed)
                val date = Instant.ofEpochMilli(day).atOffset(ZoneOffset.UTC).toLocalDate()
                try {
                    export.launch("Genie-$date.txt")
                } catch (_: android.content.ActivityNotFoundException) {
                    app.pendingRecapExport.value = null
                    status = "Android’s file picker is unavailable."
                }
            }
        }, modifier = Modifier.fillMaxWidth()) { Text("Export text") }
        }
    }
    if (status.isNotEmpty()) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (confirmation) AlertDialog(
        onDismissRequest = { confirmation = false },
        title = { Text("Turn off and erase private history?") },
        text = { Text("This erases saved recaps and their evidence from Genie.") },
        confirmButton = { TextButton(onClick = {
            app.pendingRecapExport.value = null
            history.setEnabled(false)
            confirmation = false
        }) { Text("Turn off and erase") } },
        dismissButton = { TextButton(onClick = { confirmation = false }) { Text("Cancel") } }
    )
}
