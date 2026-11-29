package com.akimy.geniev2

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.speech.tts.Voice
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoCaptionPicker(app: GenieApp) {
    var engine by rememberSaveable { mutableStateOf(VideoCaptionEngine.VOSK) }
    var video by remember { mutableStateOf<Pair<Uri, VideoCaptionEngine>?>(null) }
    var installingEnglish by remember { mutableStateOf(false) }
    var englishStatus by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { selected ->
        if (selected != null) video = selected to engine
    }
    val pickVideo = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }
    ToolCard(tint = MaterialTheme.colorScheme.secondaryContainer) {
        Text("Caption a video", style = MaterialTheme.typography.titleLarge)
        Text("Choose a caption engine, then pick a video.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VideoCaptionEngine.entries.forEach { option ->
                FilterChip(
                    selected = engine == option,
                    onClick = { engine = option },
                    enabled = when (option) {
                        VideoCaptionEngine.VOSK -> true
                        VideoCaptionEngine.ANDROID -> Build.VERSION.SDK_INT >= 33
                        VideoCaptionEngine.GEMINI -> app.firebaseReady
                    },
                    label = { Text(option.label) }
                )
            }
        }
        if (engine == VideoCaptionEngine.GEMINI) {
            Text("Gemini sends the selected video’s audio to Google over the internet and captions it in the spoken language.",
                style = MaterialTheme.typography.bodySmall)
        }
        if (engine == VideoCaptionEngine.ANDROID) {
            Text("Android STT uses this phone’s on-device recognizer. Video-audio support and timing vary by phone.",
                style = MaterialTheme.typography.bodySmall)
            if (englishStatus.isNotEmpty()) Text(englishStatus, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(enabled = !installingEnglish, onClick = {
                installingEnglish = true
                scope.launch {
                    try {
                        installAndroidEnglishSpeechPack(app) { englishStatus = it }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: VideoCaptionException) {
                        englishStatus = error.message.orEmpty()
                    } catch (_: Exception) {
                        englishStatus = "Genie couldn't request the Android English speech pack."
                    } finally {
                        installingEnglish = false
                    }
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("Install English speech pack") }
        }
        Button(onClick = pickVideo, enabled = engine != VideoCaptionEngine.ANDROID || !installingEnglish,
            modifier = Modifier.fillMaxWidth()) { Text("Pick a video") }
    }
    video?.let { (uri, selectedEngine) ->
        key(uri, selectedEngine) {
            LocalVideoPlayer(app, uri, selectedEngine, pickVideo) { video = null }
        }
    }
}

@Composable
private fun LocalVideoPlayer(app: GenieApp, uri: Uri, engine: VideoCaptionEngine, pickAnother: () -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = remember(context) { VideoView(context) }
    val scope = rememberCoroutineScope()
    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var duration by remember { mutableIntStateOf(0) }
    var position by remember { mutableIntStateOf(0) }
    var scrub by remember { mutableFloatStateOf(-1f) }
    var playing by remember { mutableStateOf(false) }
    var seeking by remember { mutableStateOf(false) }
    var reachedEnd by remember { mutableStateOf(false) }
    var playerError by remember { mutableStateOf(false) }
    var captionError by remember { mutableStateOf<String?>(null) }
    var setupStatus by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableFloatStateOf(-1f) }
    var cues by remember { mutableStateOf<List<VideoCue>?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var audio by remember { mutableStateOf<GuideAudio?>(null) }
    var voices by remember { mutableStateOf<List<Voice>>(emptyList()) }
    var narrationVoice by remember { mutableStateOf<Voice?>(null) }
    var voiceMenu by remember { mutableStateOf(false) }
    var voiceLoading by remember { mutableStateOf(false) }
    var voiceError by remember { mutableStateOf<String?>(null) }
    var spokenCue by remember { mutableStateOf<VideoCue?>(null) }
    var heldForVoice by remember { mutableStateOf(false) }
    var narrationRevision by remember { mutableIntStateOf(0) }
    var lastSpokenIndex by remember { mutableIntStateOf(-1) }
    val processing = cues == null && captionError == null && !playerError
    val scrubbing = scrub >= 0f

    fun muteOriginal(mute: Boolean) {
        val volume = if (mute) 0f else 1f
        runCatching { mediaPlayer?.setVolume(volume, volume) }
    }

    fun resumeVideo() {
        if (playing && !seeking && scrub < 0f && !heldForVoice && !reachedEnd && !playerError) view.start()
    }

    fun interruptSpeech() {
        narrationRevision++
        spokenCue = null
        val wasHeld = heldForVoice
        heldForVoice = false
        audio?.stopSpeech()
        if (wasHeld) resumeVideo()
    }

    fun pausePlayback() {
        playing = false
        if (!seeking && !reachedEnd) position = view.currentPosition
        view.pause()
        interruptSpeech()
    }

    fun seek(target: Int) {
        seeking = true
        reachedEnd = false
        lastSpokenIndex = -1
        position = target
        view.pause()
        interruptSpeech()
        view.seekTo(target)
    }

    fun useVoice(voice: Voice?) {
        interruptSpeech()
        lastSpokenIndex = -1
        narrationVoice = voice?.takeIf { audio?.selectVoice(it) == true }
        if (voice != null && narrationVoice == null) voiceError = "Android couldn't select that voice."
        muteOriginal(narrationVoice != null)
    }

    fun prepareVoice() {
        voiceError = null
        voiceLoading = true
        val output = audio ?: GuideAudio(context, AudioAttributes.USAGE_MEDIA).also { audio = it }
        scope.launch {
            try {
                voices = output.offlineVoices()
                val voice = preferredEnglishVoice(voices) ?: voices.firstOrNull { it.locale == Locale.getDefault() }
                    ?: voices.firstOrNull()
                if (voice == null) voiceError = "Install an offline voice in Android text-to-speech settings."
                else if (!playerError) useVoice(voice)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                voiceError = "Android couldn't start text-to-speech."
            } finally {
                voiceLoading = false
            }
        }
    }

    LaunchedEffect(uri, retry, playerError) {
        if (playerError) return@LaunchedEffect
        progress = -1f
        captionError = null
        setupStatus = null
        try {
            cues = captionVideo(context, app.offlineSpeech, uri, engine, { setupStatus = it }) { value ->
                withContext(Dispatchers.Main.immediate) { progress = value }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: VideoCaptionException) {
            captionError = error.message
        } catch (_: Exception) {
            captionError = "Genie couldn't read this video’s audio. Try another file."
        }
    }

    DisposableEffect(view, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && playing) {
                pausePlayback()
            }
        }
        lifecycle.addObserver(observer)
        view.setOnPreparedListener { player ->
            mediaPlayer = player
            duration = player.duration.coerceAtLeast(0)
            muteOriginal(narrationVoice != null)
            player.setOnSeekCompleteListener { current ->
                if (mediaPlayer === current) {
                    seeking = false
                    position = current.currentPosition
                    resumeVideo()
                }
            }
            view.seekTo(1)
        }
        view.setOnCompletionListener {
            reachedEnd = true
            position = duration
            if (spokenCue == null) playing = false
        }
        view.setOnErrorListener { _, _, _ ->
            playerError = true
            playing = false
            interruptSpeech()
            true
        }
        view.setVideoURI(uri)
        onDispose {
            lifecycle.removeObserver(observer)
            audio?.close()
            view.stopPlayback()
        }
    }

    LaunchedEffect(view, playing, duration) {
        while (playing && duration > 0) {
            if (!seeking && !reachedEnd && scrub < 0f) position = view.currentPosition.coerceAtLeast(0)
            delay(80)
        }
    }

    LaunchedEffect(playing, seeking, scrubbing, narrationVoice, narrationRevision, cues, duration) {
        val output = audio ?: return@LaunchedEffect
        val captions = cues ?: return@LaunchedEffect
        if (!playing || seeking || scrubbing || narrationVoice == null || duration <= 0) return@LaunchedEffect
        val revision = narrationRevision
        val first = maxOf(captions.narrationStartIndex(view.currentPosition.toLong()), lastSpokenIndex + 1)
        for (index in first until captions.size) {
            val cue = captions[index]
            if (cue.startMs >= duration) break
            while (!reachedEnd && view.currentPosition < cue.startMs) delay(35)
            spokenCue = cue
            val next = captions.getOrNull(index + 1)?.startMs ?: duration.toLong()
            val boundary = minOf(next, duration.toLong()) - 100
            val completed = coroutineScope {
                val utterance = async { output.speak(cue.text) }
                while (!utterance.isCompleted && !reachedEnd && view.currentPosition < boundary) delay(35)
                if (!utterance.isCompleted && !reachedEnd) {
                    view.pause()
                    heldForVoice = true
                }
                utterance.await()
            }
            if (revision != narrationRevision) return@LaunchedEffect
            spokenCue = null
            if (!completed) {
                voiceError = "Android couldn't read this caption. Original audio was restored."
                useVoice(null)
                break
            }
            lastSpokenIndex = index
            if (heldForVoice) {
                heldForVoice = false
                resumeVideo()
            }
        }
        if (reachedEnd) playing = false
    }

    val selectedPosition = if (scrub >= 0f) scrub.toInt() else position
    val caption = spokenCue?.text ?: cues?.atPosition(selectedPosition.toLong())?.text
    Dialog(onDismissRequest = close) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surface) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Video captions", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                Text(engine.label, style = MaterialTheme.typography.labelLarge)
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black),
                    contentAlignment = Alignment.Center) {
                    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
                }
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
                    Box(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(10.dp),
                        contentAlignment = Alignment.Center) {
                        Text(
                            when {
                                playerError -> "Android couldn't play this video."
                                captionError != null -> captionError.orEmpty()
                                setupStatus != null -> setupStatus.orEmpty()
                                processing -> "Creating captions with ${engine.label}…"
                                cues.isNullOrEmpty() -> "No clear speech was detected."
                                else -> caption.orEmpty()
                            },
                            textAlign = TextAlign.Center,
                            style = if (caption == null) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleMedium
                        )
                    }
                }
                if (processing) {
                    val progressLabel = Modifier.fillMaxWidth().semantics { contentDescription = "Creating video captions" }
                    if (progress >= 0f) LinearProgressIndicator(progress = { progress }, modifier = progressLabel)
                    else LinearProgressIndicator(modifier = progressLabel)
                }
                if (duration > 0 && !playerError) {
                    val voiceEnabled = !cues.isNullOrEmpty() && !voiceLoading
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                            value = narrationVoice != null, enabled = voiceEnabled, role = Role.Switch,
                            onValueChange = { enabled ->
                                if (enabled) prepareVoice() else {
                                    voiceError = null
                                    useVoice(null)
                                }
                            }
                        ),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Read captions aloud", style = MaterialTheme.typography.titleSmall)
                            Text(when {
                                voiceLoading -> "Preparing the Android voice…"
                                narrationVoice != null -> "Original audio muted"
                                else -> "Replace original audio with an offline voice"
                            }, style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = narrationVoice != null, onCheckedChange = null, enabled = voiceEnabled)
                    }
                    if (narrationVoice != null && voices.size > 1) {
                        Box {
                            OutlinedButton(onClick = { voiceMenu = true }) {
                                Text("Voice: ${narrationVoice?.locale?.displayName.orEmpty()}")
                            }
                            DropdownMenu(expanded = voiceMenu, onDismissRequest = { voiceMenu = false }) {
                                voices.sortedBy { it.locale.displayName }.forEach { voice ->
                                    DropdownMenuItem(text = { Text(voice.locale.displayName) }, onClick = {
                                        voiceMenu = false
                                        voiceError = null
                                        useVoice(voice)
                                    })
                                }
                            }
                        }
                    }
                    if (heldForVoice) Text("Finishing the spoken caption…", style = MaterialTheme.typography.bodySmall)
                    voiceError?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Slider(
                        value = selectedPosition.toFloat().coerceIn(0f, duration.toFloat()),
                        onValueChange = { selected ->
                            val firstChange = scrub < 0f
                            scrub = selected
                            if (firstChange) {
                                view.pause()
                                interruptSpeech()
                            }
                        },
                        onValueChangeFinished = {
                            if (scrub >= 0f) {
                                val target = scrub.toInt()
                                scrub = -1f
                                seek(target)
                            }
                        },
                        valueRange = 0f..duration.toFloat(),
                        modifier = Modifier.semantics { contentDescription = "Video position" }
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        Button(enabled = !processing, onClick = {
                            if (playing) {
                                pausePlayback()
                            } else {
                                playing = true
                                if (reachedEnd || position >= duration) seek(0) else resumeVideo()
                            }
                        }) { Text(if (playing) "Pause" else "Play") }
                        Text("${videoTime(selectedPosition)} / ${videoTime(duration)}",
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = close) { Text("Close") }
                    TextButton(onClick = {
                        if (playing) pausePlayback()
                        pickAnother()
                    }) { Text("Pick another") }
                }
                if (captionError != null && !playerError) {
                    TextButton(onClick = { retry++ }) {
                        Text("Retry captions")
                    }
                }
            }
        }
    }
}

private fun videoTime(ms: Int): String {
    val seconds = ms / 1000
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
