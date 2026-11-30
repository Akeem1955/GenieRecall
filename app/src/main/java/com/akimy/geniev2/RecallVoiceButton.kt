package com.akimy.geniev2

import android.Manifest
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun RecallVoiceButton(app: GenieApp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val owner = LocalView.current.findViewTreeLifecycleOwner()
    val active by app.recallVoiceActive.collectAsState()
    val phase by app.guidePhase.collectAsState()
    var request by remember { mutableStateOf<Job?>(null) }
    var status by remember { mutableStateOf("") }

    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) request?.cancel()
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose {
            owner?.lifecycle?.removeObserver(observer)
            request?.cancel()
        }
    }

    fun listen() {
        if (!app.recallVoiceActive.compareAndSet(expect = false, update = true)) return
        status = ""
        request = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val spoken = LiveGuideVoice(app).run(
                    tools = RecallVoiceTools(app),
                    voice = true,
                    opening = "The user tapped Speak a question in Recall. Say 'What would you like to recall?' and wait.",
                    instructions = RecallVoiceTools.INSTRUCTIONS
                )
                if (!spoken) status = "Gemini Live returned no spoken answer. Try again."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (BuildConfig.DEBUG) Log.w("GenieGuide", "Voice Recall failed (${error.javaClass.simpleName}).")
                status = "Gemini Live couldn’t connect. Check your connection and try again."
            } finally {
                app.recallVoiceActive.value = false
            }
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else status = "Allow microphone access to ask by voice."
    }
    TextButton(onClick = {
        if (active) {
            request?.cancel()
            status = "Voice Recall ended."
        } else if (hasMicrophonePermission(context)) {
            listen()
        } else {
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }) {
        GenieGlyph(Glyph.MIC, size = 19.dp)
        Spacer(Modifier.width(7.dp))
        Text(if (active) "End voice Recall" else "Speak a question")
    }
    if (active) {
        Text(when (phase) {
            GuidePhase.LISTENING -> "Listening…"
            GuidePhase.THINKING -> "Searching Recall…"
            GuidePhase.SPEAKING -> "Speaking…"
            else -> "Connecting to Gemini Live…"
        })
    } else if (status.isNotEmpty()) {
        Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}
