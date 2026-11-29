package com.akimy.geniev2

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun ScreenGuideSettings(app: GenieApp, connected: Boolean, accessibilitySettings: () -> Unit) {
    val context = LocalContext.current
    val voice by app.guideVoiceInput.collectAsState()
    val status by app.guideStatus.collectAsState()
    val lastIntent by app.lastGuideIntent.collectAsState()
    val visualEnabled by app.guideVisualEnabled.collectAsState()
    val screenshot by app.guideScreenshot.collectAsState()
    var previewOpen by remember(connected && visualEnabled && screenshot != null) { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    fun startVoice() {
        if (!app.serviceConnected.value) return
        message = ""
        app.guideWake.startManually(context)
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasMicrophonePermission(context)) startVoice()
        else message = "Allow microphone access to use the Gemma wake word."
    }

    Text("Screen guide", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    Text(if (connected) "Say Gemma for hands-free control. The floating Genie button reads the current screen aloud."
        else "In Android Accessibility, open Installed apps, select Genie Recall, and turn on Use Genie Recall. The shortcut is a separate switch.")
    OutlinedButton(onClick = accessibilitySettings, modifier = Modifier.fillMaxWidth()) { Text("Open Genie accessibility settings") }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Visual screen assistance", style = MaterialTheme.typography.bodyLarge)
            Text("Let Gemini Live see the current app with numbered boxes around clickable controls.")
        }
        Switch(
            checked = visualEnabled,
            onCheckedChange = app::setGuideVisualEnabled,
            modifier = Modifier.semantics { contentDescription = "Visual screen assistance" }
        )
    }
    if (connected && visualEnabled && screenshot != null) {
        OutlinedButton(onClick = { previewOpen = true }, modifier = Modifier.fillMaxWidth()) {
            Text("View last annotated screenshot")
        }
    }
    screenshot?.takeIf { connected && visualEnabled && previewOpen }?.let { latest ->
        val image = remember(latest) {
            BitmapFactory.decodeByteArray(latest.jpeg, 0, latest.jpeg.size)?.asImageBitmap()
        }
        AlertDialog(
            onDismissRequest = { previewOpen = false },
            title = { Text("Annotated screenshot") },
            text = {
                if (image != null) {
                    Image(image, "Screen with ${latest.ids.size} numbered controls",
                        Modifier.fillMaxWidth().heightIn(max = 460.dp))
                }
            },
            confirmButton = { TextButton(onClick = { previewOpen = false }) { Text("Close") } }
        )
    }
    if (connected) {
        GuideVoiceMeter(app)
        Text("The Gemma wake word runs on your phone. After it wakes, Gemini Live processes your voice and relevant tool results online.")
        OutlinedButton(enabled = status != GUIDE_MIC_STARTING, modifier = Modifier.fillMaxWidth(),
            onClick = {
                if (voice != null) {
                    app.guideWake.pause()
                } else {
                    val requested = buildList {
                        if (!hasMicrophonePermission(context)) {
                            add(Manifest.permission.RECORD_AUDIO)
                        }
                        if (Build.VERSION.SDK_INT >= 33 &&
                            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                            add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                    if (requested.isEmpty()) startVoice() else permission.launch(requested.toTypedArray())
                }
            }) {
            Text(when {
                status == GUIDE_MIC_STARTING -> "Preparing the wake word"
                voice != null -> "Turn off the Gemma wake word"
                else -> "Turn on the Gemma wake word"
            })
        }
    }
    val feedback = message.ifEmpty { if (connected) "" else status }
    if (feedback.isNotEmpty()) {
        Text(feedback, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    if (lastIntent.isNotBlank()) {
        Text("Last tool used", style = MaterialTheme.typography.labelLarge)
        Text(lastIntent, style = MaterialTheme.typography.bodyMedium)
    }
}
