package com.akimy.geniev2

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

@Composable
internal fun MediaControls(app: GenieApp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val media by app.media.collectAsState()
    val display by app.captionDisplay.collectAsState()
    val connected by app.serviceConnected.collectAsState()
    var pendingMode by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingLanguage by rememberSaveable { mutableStateOf("es") }
    var language by rememberSaveable { mutableStateOf("es") }
    var preparingLanguage by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    val projection = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val selected = MediaMode.entries.firstOrNull { it.name == pendingMode }
        pendingMode = null
        val grant = result.data
        if (result.resultCode == Activity.RESULT_OK && grant != null && selected != null) {
            try {
                startMediaCapture(context, grant, selected, pendingLanguage)
            } catch (_: RuntimeException) {
                message = "Android couldn’t start capture. Try again while Genie is open."
            }
        } else message = "Media capture permission was declined."
    }

    fun askProjection() {
        projection.launch(mediaProjectionPermission(context))
    }

    val audio = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) askProjection() else {
            pendingMode = null
            message = "Android’s audio capture permission was declined."
        }
    }

    fun choose(mode: MediaMode, target: String = language) {
        pendingMode = mode.name
        pendingLanguage = target
        message = ""
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) askProjection()
        else audio.launch(Manifest.permission.RECORD_AUDIO)
    }

    fun choosePrivateTranslation(mode: MediaMode) {
        val target = language
        preparingLanguage = true
        message = "Preparing the ${languages.getValue(target)} language pack…"
        scope.launch {
            try {
                OfflineMedia.prepareTranslation(target)
                choose(mode, target)
            } catch (_: TimeoutCancellationException) {
                message = "The language pack needs more time. Connect to Wi-Fi and try again."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "The language pack couldn’t be prepared. Connect to Wi-Fi and try again."
            } finally {
                preparingLanguage = false
            }
        }
    }

    SectionTitle("Live media", "Follow a movie or clip with captions, translation, or spoken audio.")
    VideoCaptionPicker(app)
    SignalCard(app, media)
    if (message.isNotBlank()) ToolCard { Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    if (media.running) {
        val caption = media.caption(display)
        ToolCard {
            Text("Live captions", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Text(caption.ifBlank { "Captions will appear when Genie hears speech." },
                style = if (caption.isBlank()) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleLarge)
            if (media.mode in setOf(MediaMode.PRIVATE_TRANSLATION, MediaMode.PRIVATE_TRANSLATED_SPEECH,
                    MediaMode.TRANSLATE, MediaMode.ADAPT)) {
                FlowCaptionOptions(display) { app.captionDisplay.value = it }
            }
            Button(onClick = {
                context.startService(Intent(context, PlaybackCaptionService::class.java).setAction(PlaybackCaptionService.STOP))
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Stop media capture") }
        }
        return
    }

    if (!connected) ToolCard {
        Text("Captions over other apps", style = MaterialTheme.typography.titleMedium)
        Text("Enable Genie in Android Accessibility to see captions while you watch.")
        TextButton(onClick = {
            context.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }) { Text("Open accessibility settings") }
    }

    val inSample = app.memory.state.collectAsState().value.mode == Mode.SAMPLE
    val canStart = pendingMode == null && !preparingLanguage && !inSample
    ToolCard {
        Text("Translation language", style = MaterialTheme.typography.titleMedium)
        LanguageSelector(language, enabled = canStart) { language = it }
    }
    ToolCard {
        Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
            GenieGlyph(Glyph.SHIELD, color = MaterialTheme.colorScheme.primary, size = 22.dp)
            Text("On-device media", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        }
        Text("English playback audio stays on this phone.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(enabled = canStart, onClick = { choose(MediaMode.PRIVATE) }, modifier = Modifier.fillMaxWidth()) {
            Text("Start private captions")
        }
        OutlinedButton(enabled = canStart, onClick = { choose(MediaMode.PRIVATE_SPEECH) }, modifier = Modifier.fillMaxWidth()) {
            Text("Read captions aloud with an offline voice")
        }
        if (language != "en") {
            OutlinedButton(enabled = canStart, onClick = { choosePrivateTranslation(MediaMode.PRIVATE_TRANSLATION) },
                modifier = Modifier.fillMaxWidth()) { Text("Translate to ${languages.getValue(language)} on-device") }
            OutlinedButton(enabled = canStart, onClick = { choosePrivateTranslation(MediaMode.PRIVATE_TRANSLATED_SPEECH) },
                modifier = Modifier.fillMaxWidth()) { Text("Speak ${languages.getValue(language)} with an offline voice") }
        }
    }
    ToolCard {
        Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
            GenieGlyph(Glyph.WAND, color = MaterialTheme.colorScheme.primary, size = 22.dp)
            Text("Gemini Live", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        }
        if (app.firebaseReady) {
            Text("Choosing a Gemini mode sends eligible playback audio to Google until you stop capture.")
            OutlinedButton(enabled = canStart, onClick = { choose(MediaMode.CLOUD_CAPTIONS) }, modifier = Modifier.fillMaxWidth()) {
                Text("Gemini live captions")
            }
            OutlinedButton(enabled = canStart, onClick = { choose(MediaMode.ADAPT) }, modifier = Modifier.fillMaxWidth()) {
                Text("Gemini adapted speech")
            }
            if (BuildConfig.LIVE_TOKEN_URL.isNotBlank()) {
                OutlinedButton(enabled = canStart, onClick = { choose(MediaMode.TRANSLATE) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Speak in ${languages.getValue(language)}")
                }
            } else Text("Live translation needs the Genie token service.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else Text("Gemini modes become available when Firebase is configured in this build.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (inSample) Text("End the sample session in Recall to start live media.")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowCaptionOptions(display: CaptionDisplay, select: (CaptionDisplay) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        val items = mapOf(CaptionDisplay.ORIGINAL to "Original", CaptionDisplay.ADAPTED to "Adapted", CaptionDisplay.BOTH to "Both")
        items.forEach { (option, label) ->
            FilterChip(selected = display == option, onClick = { select(option) }, label = { Text(label) })
        }
    }
}

@Composable
private fun LanguageSelector(language: String, enabled: Boolean, select: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(enabled = enabled, onClick = { expanded = true }) { Text(languages.getValue(language)) }
        DropdownMenu(expanded, { expanded = false }) {
            languages.forEach { (code, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { select(code); expanded = false })
            }
        }
    }
}

@Composable
private fun SignalCard(app: GenieApp, media: MediaStatus) {
    val level = if (media.running) app.mediaLevel.collectAsState().value else 0f
    val strength by animateFloatAsState(kotlin.math.sqrt(level.coerceIn(0f, 1f)), tween(130), label = "Playback level")
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge)
        .background(Brush.linearGradient(listOf(GenieInk, GenieMoss))).padding(21.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)) {
        StateLozenge(when {
            !media.running -> "Capture off"
            media.mode?.usesCloud == true -> "Gemini capture"
            else -> "Private capture"
        }, media.running, onDark = true)
        Canvas(Modifier.fillMaxWidth().height(84.dp)) {
            val bars = listOf(13, 24, 18, 31, 25, 41, 53, 34, 49, 61, 38, 49, 65, 43, 63, 47, 28, 49, 34, 50, 36, 27, 35, 21, 25, 12, 18)
            drawLine(GenieLime.copy(alpha = .30f), Offset(0f, center.y), Offset(size.width, center.y), 1f)
            bars.forEachIndexed { index, value ->
                val x = size.width * (index + .5f) / bars.size
                val height = (value / 72f) * size.height * (.33f + .67f * strength)
                val color = if (index in 8..19) GenieLime else Color(0xFFA6C78C)
                drawLine(color.copy(alpha = if (media.running) .88f else .58f),
                    Offset(x, center.y - height / 2), Offset(x, center.y + height / 2),
                    (size.width / 105).coerceIn(1f, 11f), StrokeCap.Round)
            }
        }
        Text(media.message.ifBlank { "Playback level" }, color = GenieHeroText,
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

private val languages = linkedMapOf("es" to "Spanish", "en" to "English", "fr" to "French", "pt" to "Portuguese",
    "ar" to "Arabic", "de" to "German", "it" to "Italian", "hi" to "Hindi", "ja" to "Japanese", "ko" to "Korean", "zh" to "Chinese")
