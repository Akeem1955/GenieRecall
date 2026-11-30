package com.akimy.geniev2

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes as AndroidAudioAttributes
import android.net.Uri
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class VideoCaptions { OFF, ORIGINAL, TRANSLATED }
private const val ORIGINAL_AUDIO = "original"
private const val READ_ORIGINAL = "read-original"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FullScreenVideo(
    app: GenieApp, uri: Uri, title: String, engine: VideoCaptionEngine, captionsOnOpen: Boolean, close: () -> Unit
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val accessibility = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    val player = remember(uri) { ExoPlayer.Builder(context).build() }
    val speech = remember(uri) { GuideAudio(context, AndroidAudioAttributes.USAGE_MEDIA) }
    var position by rememberSaveable { mutableLongStateOf(0L) }
    var playing by rememberSaveable { mutableStateOf(true) }
    var duration by remember { mutableLongStateOf(0L) }
    var scrub by remember { mutableStateOf<Float?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var touchExploration by remember { mutableStateOf(accessibility?.isTouchExplorationEnabled == true) }
    var controls by remember { mutableStateOf(touchExploration) }
    var fillScreen by rememberSaveable { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf("") }
    var trackState by remember { mutableStateOf(Tracks.EMPTY) }
    var playerError by remember { mutableStateOf(false) }
    var cc by rememberSaveable { mutableStateOf(if (captionsOnOpen) VideoCaptions.ORIGINAL else VideoCaptions.OFF) }
    var audioLanguage by rememberSaveable { mutableStateOf(ORIGINAL_AUDIO) }
    var captionLanguage by rememberSaveable { mutableStateOf("es") }
    var sourceOverride by rememberSaveable { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var cueState by remember { mutableStateOf<List<VideoCue>?>(null) }
    var partialCues by remember { mutableStateOf(emptyList<VideoCue>()) }
    var speechPermission by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED) }
    var requestedPermission by remember { mutableStateOf(false) }
    val askSpeechPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        speechPermission = granted
    }
    var progressText by remember { mutableStateOf<String?>(null) }
    var captionError by remember { mutableStateOf<String?>(null) }
    var voiceError by remember { mutableStateOf<String?>(null) }
    var voiceReady by remember { mutableStateOf(false) }
    val audioGroups = trackState.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSupported }
    val originalTrack = audioGroups.firstOrNull()?.let { group ->
        (0 until group.length).firstOrNull(group::isTrackSupported)?.let { group to it }
    }
    val nativeTrack = if (audioLanguage in setOf(ORIGINAL_AUDIO, READ_ORIGINAL)) null else audioGroups.firstNotNullOfOrNull { group ->
        (0 until group.length).firstOrNull { index ->
            group.isTrackSupported(index) && languageCode(group.getTrackFormat(index).language) == audioLanguage
        }?.let { group to it }
    }
    val needsVoice = audioLanguage != ORIGINAL_AUDIO && nativeTrack == null
    val sourceLanguage = sourceOverride ?: originalTrack?.let { languageCode(it.first.getTrackFormat(it.second).language) }
        ?: "en".takeUnless { engine == VideoCaptionEngine.GEMINI }
    val needCues = cc != VideoCaptions.OFF || needsVoice
    val voiceLanguage = if (audioLanguage == READ_ORIGINAL) sourceLanguage else audioLanguage
    val translateAudioTo = voiceLanguage?.takeIf { needsVoice && it != sourceLanguage }

    DisposableEffect(accessibility) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled ->
            touchExploration = enabled
            if (enabled) controls = true
        }
        accessibility?.addTouchExplorationStateChangeListener(listener)
        onDispose { accessibility?.removeTouchExplorationStateChangeListener(listener) }
    }

    DisposableEffect(player, lifecycle) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) { trackState = tracks }
            override fun onPlaybackStateChanged(playbackState: Int) {
                duration = player.duration.coerceAtLeast(0L)
                if (playbackState == Player.STATE_ENDED) { playing = false; controls = true }
            }
            override fun onPlayerError(error: PlaybackException) {
                playing = false
                playerError = true
                controls = true
            }
        }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) {
            position = player.currentPosition
            playing = false
            speech.stopSpeech()
            player.pause()
        } }
        lifecycle.addObserver(observer)
        player.addListener(listener)
        player.openVideo(uri, position, playing)
        onDispose {
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.release()
            speech.close()
        }
    }

    LaunchedEffect(player, playing) {
        while (playing) {
            if (scrub == null) position = player.currentPosition
            delay(85)
        }
    }
    LaunchedEffect(controls, interaction, playing, menu, touchExploration, scrub != null) {
        if (controls && playing && menu.isEmpty() && !touchExploration && scrub == null) {
            delay(3_750)
            controls = false
        }
    }
    LaunchedEffect(needCues, retry, speechPermission) {
        if (!needCues || cueState != null) return@LaunchedEffect
        if (engine == VideoCaptionEngine.ANDROID && !speechPermission) {
            if (!requestedPermission) {
                requestedPermission = true
                askSpeechPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
            return@LaunchedEffect
        }
        captionError = null
        partialCues = emptyList()
        progressText = "Creating captions…"
        try {
            cueState = captionVideo(context, app.offlineSpeech, uri, engine, { status ->
                progressText = status ?: "Creating captions…"
            }, onCues = { batch ->
                if (batch.isNotEmpty()) withContext(Dispatchers.Main.immediate) {
                    partialCues = (partialCues + batch).distinct().sortedBy(VideoCue::startMs)
                }
            }) { progress ->
                withContext(Dispatchers.Main.immediate) { progressText = "Creating captions ${(progress * 100).toInt()}%" }
            }
            if (cueState.isNullOrEmpty()) captionError = "No clear speech detected."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            captionError = (error as? VideoCaptionException)?.message ?: "Couldn’t generate captions for this video."
        } finally { progressText = null }
    }
    val translationLanguages = setOfNotNull(captionLanguage.takeIf { cc == VideoCaptions.TRANSLATED }, translateAudioTo)
    val translated = remember { mutableStateMapOf<Pair<String, String>, Map<VideoCue, VideoCue>>() }
    var translationError by remember { mutableStateOf<String?>(null) }
    var translating by remember { mutableStateOf(false) }
    LaunchedEffect(translationLanguages, sourceLanguage, retry) {
        val source = sourceLanguage ?: return@LaunchedEffect
        translationError = null
        if (translationLanguages.isEmpty()) return@LaunchedEffect
        try {
            snapshotFlow { cueState ?: partialCues }.collect { cues ->
                if (cues.isEmpty()) return@collect
                for (language in translationLanguages) {
                    if (source == language) continue
                    val key = source to language
                    val existing = translated[key].orEmpty()
                    val newCues = cues.filterNot(existing::containsKey)
                    if (newCues.isEmpty()) continue
                    translating = true
                    val translatedCues = translateVideoCues(newCues, source, language)
                    translated[key] = existing + newCues.zip(translatedCues)
                }
                translating = false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            translationError = "Couldn’t prepare this language. Check the connection and try again."
        } finally { translating = false }
    }
    val currentCues = cueState ?: partialCues
    val narration = if (translateAudioTo != null && sourceLanguage != null) {
        currentCues.mapNotNull(translated[sourceLanguage to translateAudioTo].orEmpty()::get)
    } else currentCues
    val hasNarration = narration.isNotEmpty()
    LaunchedEffect(needsVoice, voiceLanguage, sourceLanguage, hasNarration) {
        voiceError = null
        voiceReady = false
        if (needsVoice && sourceLanguage != null && voiceLanguage != null && hasNarration) {
            val voice = speech.offlineVoices().firstOrNull { it.locale.language == voiceLanguage }
            if (voice != null && speech.selectVoice(voice)) voiceReady = true
            else voiceError = "Install an offline ${Locale.forLanguageTag(voiceLanguage).displayLanguage} voice in Android settings."
        }
    }
    LaunchedEffect(nativeTrack, originalTrack, voiceReady) {
        val track = nativeTrack ?: originalTrack
        val parameters = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        track?.let { parameters.setOverrideForType(TrackSelectionOverride(it.first.mediaTrackGroup, it.second)) }
        player.trackSelectionParameters = parameters.build()
        player.volume = if (voiceReady) 0f else 1f
    }
    var spokenCue by remember { mutableStateOf<VideoCue?>(null) }
    val availableNarration by rememberUpdatedState(narration)
    val captionsComplete by rememberUpdatedState(cueState != null && (translateAudioTo == null || narration.size == cueState?.size))
    LaunchedEffect(playing, voiceReady, audioLanguage, sourceLanguage, revision, scrub != null) {
        if (!playing || !voiceReady || scrub != null) return@LaunchedEffect
        var waiting = false
        try {
            var nextIndex = availableNarration.narrationStartIndex(player.currentPosition)
            while (player.playbackState != Player.STATE_ENDED) {
                val cues = availableNarration
                val index = maxOf(nextIndex, cues.narrationStartIndex(player.currentPosition))
                if (index !in cues.indices) {
                    if (captionsComplete || captionError != null || translationError != null) break
                    if (!waiting && player.currentPosition >= (cues.lastOrNull()?.endMs ?: 0L)) {
                        player.pause()
                        waiting = true
                    }
                    delay(80)
                    continue
                }
                if (waiting) {
                    player.play()
                    waiting = false
                }
                val cue = cues[index]
                while (player.currentPosition < cue.startMs && player.playbackState != Player.STATE_ENDED) delay(45)
                if (player.playbackState == Player.STATE_ENDED) break
                val boundary = cues.getOrNull(index + 1)?.startMs ?: duration.takeIf { it > 0 } ?: cue.endMs
                spokenCue = cue
                val ok = coroutineScope {
                    val utterance = async { speech.speak(cue.text) }
                    while (!utterance.isCompleted && player.currentPosition < boundary - 100) delay(35)
                    val hold = !utterance.isCompleted
                    if (hold) player.pause()
                    try { utterance.await() } finally {
                        if (hold && playing && scrub == null && player.playbackState != Player.STATE_ENDED) player.play()
                    }
                }
                if (!ok) {
                    voiceError = "Couldn’t speak this caption. Original audio resumed."
                    voiceReady = false
                    break
                }
                spokenCue = null
                nextIndex = index + 1
            }
        } finally {
            spokenCue = null
            if (waiting && playing && scrub == null && player.playbackState != Player.STATE_ENDED) player.play()
        }
    }

    val reached = scrub?.toLong() ?: position
    val ccCues = when (cc) {
        VideoCaptions.OFF -> null
        VideoCaptions.ORIGINAL -> currentCues
        VideoCaptions.TRANSLATED -> sourceLanguage?.let { source ->
            if (source == captionLanguage) currentCues else currentCues.mapNotNull(translated[source to captionLanguage].orEmpty()::get)
        }
    }
    val caption = if (voiceReady && (cc == VideoCaptions.TRANSLATED && translateAudioTo == captionLanguage ||
            cc == VideoCaptions.ORIGINAL && voiceLanguage == sourceLanguage)) spokenCue?.text else null
    val visibleCaption = caption ?: ccCues?.atPosition(reached)?.text
    val status = when {
        playerError -> "Couldn’t play this video."
        !needCues -> null
        engine == VideoCaptionEngine.ANDROID && !speechPermission -> "Allow Android speech recognition to generate video captions."
        captionError != null -> captionError
        translationError != null -> translationError
        voiceError != null -> voiceError
        progressText != null -> progressText
        sourceLanguage == null && (needsVoice || cc == VideoCaptions.TRANSLATED) -> "Choose the video’s spoken language."
        translating -> "Preparing translation…"
        else -> null
    }

    val showControls = controls || touchExploration || playerError
    val density = LocalDensity.current
    var bottomControlsHeight by remember { mutableIntStateOf(0) }
    val safeEdges = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    val safeTop = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    val safeBottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
    BackHandler(menu.isNotEmpty()) { menu = "" }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = {
            PlayerView(it).apply {
                useController = false
                setShutterBackgroundColor(android.graphics.Color.BLACK)
                keepScreenOn = true
                this.player = player
            }
        }, modifier = Modifier.matchParentSize(), onRelease = { it.player = null }, update = { view ->
            view.resizeMode = if (fillScreen) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
        })
        if (!touchExploration) {
            Box(Modifier.matchParentSize().pointerInput(Unit) {
                detectTapGestures {
                    controls = !controls
                    interaction++
                }
            })
        }

        Box(Modifier.matchParentSize()) {
            if (visibleCaption != null) {
                val captionOffset = if (showControls && menu.isEmpty()) {
                    with(density) { bottomControlsHeight.toDp() } + 12.dp
                } else WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding() + 22.dp
                Text(visibleCaption, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(safeEdges)
                    .offset(y = -captionOffset)
                    .padding(horizontal = 20.dp)
                    .background(Color.Black.copy(alpha = 0.84f), MaterialTheme.shapes.small)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                    color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
            }

            AnimatedVisibility(showControls && menu.isEmpty(), Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
                Column(Modifier.fillMaxWidth().windowInsetsPadding(safeTop)) {
                    Row(Modifier.fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .90f), Color.Transparent)))
                        .padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        PlayerIcon(Glyph.NEXT, "Back to videos", Modifier.rotate(180f), onClick = close)
                        Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = Color.White, style = MaterialTheme.typography.titleMedium)
                        PlayerIcon(Glyph.FIT, if (fillScreen) "Fit video" else "Fill screen", active = fillScreen) {
                            fillScreen = !fillScreen
                            interaction++
                        }
                    }
                    status?.let { notice ->
                        Column(Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 16.dp)
                            .background(Color.Black.copy(alpha = .82f), MaterialTheme.shapes.medium).padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(notice, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Color.White,
                                textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium)
                            if (engine == VideoCaptionEngine.ANDROID && needCues && !speechPermission) TextButton(onClick = {
                                askSpeechPermission.launch(Manifest.permission.RECORD_AUDIO)
                            }) { Text("Allow", color = Color.White) }
                            if (captionError != null || translationError != null) TextButton(onClick = {
                                if (captionError != null) cueState = null
                                retry++
                                interaction++
                            }) { Text("Retry", color = Color.White) }
                            if (needCues && cueState != null && sourceLanguage == null) TextButton(onClick = {
                                menu = "Source"
                            }) { Text("Spoken language", color = Color.White) }
                        }
                    }
                }
            }

            AnimatedVisibility(showControls && menu.isEmpty(), Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
                Column(Modifier.fillMaxWidth().onSizeChanged { bottomControlsHeight = it.height }
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .95f))))
                    .windowInsetsPadding(safeBottom).padding(horizontal = 14.dp, vertical = 6.dp)) {
                    if (duration > 0L) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(videoTime(reached), color = Color.White, style = MaterialTheme.typography.labelMedium)
                        Slider(reached.toFloat().coerceIn(0f, duration.toFloat()), onValueChange = {
                            if (scrub == null) { player.pause(); speech.stopSpeech() }
                            scrub = it
                            interaction++
                        }, onValueChangeFinished = {
                            scrub?.let { player.seekTo(it.toLong()); position = it.toLong() }
                            scrub = null
                            revision++
                            if (playing) player.play()
                        }, valueRange = 0f..duration.toFloat(),
                            modifier = Modifier.weight(1f).semantics { contentDescription = "Video position" })
                        Text(videoTime(duration), color = Color.White, style = MaterialTheme.typography.labelMedium)
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        PlayerIcon(Glyph.CAPTIONS, "Captions", active = cc != VideoCaptions.OFF) { menu = "CC" }
                        FilledIconButton(enabled = !playerError, onClick = {
                            playing = !playing
                            if (playing) {
                                if (player.playbackState == Player.STATE_ENDED) { player.seekTo(0); revision++ }
                                player.play()
                            } else { player.pause(); speech.stopSpeech() }
                            interaction++
                        }, modifier = Modifier.size(52.dp).semantics { contentDescription = if (playing) "Pause" else "Play" }) {
                            GenieGlyph(if (playing) Glyph.PAUSE else Glyph.PLAY, size = 26.dp)
                        }
                        PlayerIcon(Glyph.AUDIO, "Audio", active = audioLanguage != ORIGINAL_AUDIO) { menu = "Audio" }
                    }
                }
            }

            if (menu.isNotEmpty()) {
                PlayerOptionsPanel(when (menu) {
                    "CC" -> "Captions"
                    "Source" -> "Spoken language"
                    else -> "Audio"
                }, dismiss = { menu = ""; interaction++ }) {
                    when (menu) {
                        "CC" -> {
                            ListItemButton("Off", cc == VideoCaptions.OFF) { cc = VideoCaptions.OFF; menu = "" }
                            ListItemButton("Original captions", cc == VideoCaptions.ORIGINAL) { cc = VideoCaptions.ORIGINAL; menu = "" }
                            for ((code, label) in mediaLanguages) ListItemButton(label,
                                cc == VideoCaptions.TRANSLATED && captionLanguage == code) {
                                captionLanguage = code; cc = VideoCaptions.TRANSLATED; menu = ""
                            }
                        }
                        "Audio" -> {
                            ListItemButton("Original audio", audioLanguage == ORIGINAL_AUDIO) { audioLanguage = ORIGINAL_AUDIO; menu = "" }
                            ListItemButton("Read original captions aloud", audioLanguage == READ_ORIGINAL) { audioLanguage = READ_ORIGINAL; menu = "" }
                            val embedded = audioGroups.flatMap { group -> (0 until group.length).mapNotNull { index ->
                                languageCode(group.getTrackFormat(index).language).takeIf { group.isTrackSupported(index) }
                            } }.distinct()
                            val choices = mediaLanguages + embedded.filter { it !in mediaLanguages }.associateWith { Locale.forLanguageTag(it).displayLanguage }
                            for ((code, label) in choices) ListItemButton(label, audioLanguage == code) {
                                audioLanguage = code; menu = ""
                            }
                        }
                        else -> for ((code, label) in mediaLanguages) ListItemButton(label, sourceLanguage == code) {
                            sourceOverride = code; menu = ""
                        }
                    }
                    if (menu != "Source") TextButton(onClick = { menu = "Source" }) { Text("Spoken language") }
                }
            }
        }
    }
}

@Composable
private fun PlayerIcon(
    glyph: Glyph, label: String, iconModifier: Modifier = Modifier, active: Boolean = false, onClick: () -> Unit
) {
    IconButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = label }) {
        GenieGlyph(glyph, iconModifier, color = if (active) GenieLime else Color.White, size = 24.dp)
    }
}

@Composable
private fun PlayerOptionsPanel(title: String, dismiss: () -> Unit, choices: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .54f))
            .clickable(onClick = dismiss, onClickLabel = "Dismiss playback options"))
        Surface(Modifier.align(Alignment.BottomCenter).widthIn(max = 520.dp).fillMaxWidth()
            .heightIn(max = maxHeight * .86f).semantics { paneTitle = title }, shape = MaterialTheme.shapes.large) {
            Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .padding(horizontal = 18.dp, vertical = 6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = dismiss) { Text("Done") }
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), content = choices)
            }
        }
    }
}

@Composable
private fun ListItemButton(label: String, selected: Boolean, choose: () -> Unit) {
    Surface(onClick = choose, modifier = Modifier.fillMaxWidth().semantics { this.selected = selected }) {
        Row(Modifier.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RadioButton(selected, onClick = null)
            Text(label)
        }
    }
}

@Composable
internal fun VideoSettings(app: GenieApp, engine: VideoCaptionEngine, select: (VideoCaptionEngine) -> Unit, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = close, title = { Text("Media settings") }, text = {
        Column {
            Text("Caption engine", style = MaterialTheme.typography.titleSmall)
            VideoCaptionEngine.entries.filter {
                when (it) {
                    VideoCaptionEngine.GEMINI -> app.firebaseReady
                    VideoCaptionEngine.ANDROID -> Build.VERSION.SDK_INT >= 33
                    VideoCaptionEngine.VOSK -> true
                }
            }.forEach { candidate -> ListItemButton(candidate.label, engine == candidate) { select(candidate) } }
            if (engine == VideoCaptionEngine.GEMINI) Text("Gemini sends the video’s audio to Google to generate captions.")
            if (engine == VideoCaptionEngine.ANDROID) TextButton(onClick = {
                scope.launch {
                    try { installAndroidEnglishSpeechPack(app) { status = it } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { status = "Couldn’t prepare the Android speech pack." }
                }
            }) { Text("Install English speech pack") }
            if (status.isNotBlank()) Text(status)
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Done") } })
}

private fun languageCode(raw: String?): String? = raw?.takeUnless { it == "und" }?.let { code ->
    val value = Locale.forLanguageTag(code)
    if (value.language.length == 2) value.language else mediaLanguages.keys.firstOrNull { language ->
        runCatching { Locale.forLanguageTag(language).isO3Language == value.language }.getOrDefault(false)
    }
}

private suspend fun translateVideoCues(cues: List<VideoCue>, source: String, target: String): List<VideoCue> {
    if (source == target) return cues
    val sourceLanguage = TranslateLanguage.fromLanguageTag(source) ?: throw VideoCaptionException("Unsupported source language.")
    val targetLanguage = TranslateLanguage.fromLanguageTag(target) ?: throw VideoCaptionException("Unsupported target language.")
    val translator = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(sourceLanguage)
        .setTargetLanguage(targetLanguage).build())
    return try {
        translator.downloadModelIfNeeded().awaitResult()
        cues.map { cue -> cue.copy(text = translator.translate(cue.text).awaitResult()) }
    } finally { translator.close() }
}

internal fun videoTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1_000
    return if (seconds >= 3_600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3_600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}

internal fun ExoPlayer.openVideo(uri: Uri, position: Long, play: Boolean) {
    setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).build(), true)
    setMediaItem(MediaItem.fromUri(uri))
    if (position > 0) seekTo(position)
    prepare()
    playWhenReady = play
}
