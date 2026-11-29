package com.akimy.geniev2

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
fun VoiceQuestion(command: Boolean = false, onQuestion: (String) -> Unit) {
    val context = LocalContext.current
    if (Build.VERSION.SDK_INT < 31 || !remember(context) {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        }) return

    val deliver by rememberUpdatedState(onQuestion)
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }
    var status by remember { mutableStateOf("") }
    val owner = LocalView.current.findViewTreeLifecycleOwner()
    DisposableEffect(owner) {
        fun release() {
            val active = recognizer
            recognizer = null
            active?.destroy()
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && recognizer != null) {
                release()
                status = "Dictation stopped."
            }
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose {
            owner?.lifecycle?.removeObserver(observer)
            release()
        }
    }

    fun finish(message: String) {
        val current = recognizer
        recognizer = null
        current?.destroy()
        status = message
    }

    fun listen() {
        try {
            val speech = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            recognizer = speech
            speech.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { status = "Listening…" }
                override fun onEndOfSpeech() { status = "Transcribing on this device…" }
                override fun onResults(results: Bundle?) {
                    if (recognizer !== speech) return
                    val words = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!words.isNullOrBlank()) deliver(words.take(400))
                    finish(when {
                        words.isNullOrBlank() -> "No words heard. Try again."
                        command -> ""
                        else -> "Question ready. Tap Ask Genie."
                    })
                }
                override fun onError(error: Int) {
                    if (recognizer !== speech) return
                    finish(when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No words heard. Try again."
                        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Download an offline speech language in Android settings."
                        else -> "On-device dictation is unavailable."
                    })
                }
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            status = "Starting microphone…"
            speech.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            })
        } catch (_: RuntimeException) {
            finish("On-device dictation is unavailable.")
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else status = "Microphone access is off."
    }
    TextButton(onClick = {
        if (recognizer != null) finish("Dictation stopped.")
        else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) listen()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }) {
        GenieGlyph(Glyph.MIC, size = 19.dp)
        Spacer(Modifier.width(7.dp))
        Text(if (recognizer != null) "Cancel dictation" else if (command) "Speak control name" else "Speak a question")
    }
    if (status.isNotEmpty()) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}
