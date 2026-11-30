package com.akimy.geniev2

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.withLock

internal enum class GuideRequest { READ_SCREEN }
internal enum class GuideMovement { BACK, HOME, SCROLL_FORWARD, SCROLL_BACKWARD }

@OptIn(ExperimentalCoroutinesApi::class)
internal class GuideConversation(
    private val app: GenieApp,
    private val scope: CoroutineScope,
    private val observe: () -> ScreenReading?,
    private val selectControl: (Selection) -> SelectionResult,
    private val move: (ScreenReading, GuideMovement) -> Boolean,
    private val launcher: GuideAppLauncher,
    private val requestCaptions: suspend () -> String,
    private val messageAction: (MessageAction) -> ScanResult?,
    private val visuals: GuideVisuals,
    private val touch: suspend (ScreenReading, GuideTouch) -> Boolean
) {
    private val audio = GuideAudio(app)
    private val live = LiveGuideVoice(app)
    private val captureOnly = app.memory.state.map { it.captureOnly }.distinctUntilChanged()
    private val microphone = combine(app.guideVoiceInput, app.guideUnlocked, app.recallVoiceActive, captureOnly) {
            input, unlocked, recalling, recordingOnly ->
        input.takeIf { unlocked && !recalling && !recordingOnly }
    }
    private var job: Job? = null

    fun start(welcome: Boolean) {
        val previous = job
        previous?.cancel()
        job = scope.launch {
            previous?.join()
            if (welcome) app.voiceAccess.withLock {
                app.guidePhase.value = GuidePhase.SPEAKING
                try {
                    audio.cue(R.raw.genie)
                } finally {
                    app.guidePhase.value = null
                }
            }
            var pending: GuideRequest? = null
            while (true) {
                if (pending != null) {
                    runLive()
                    pending = null
                } else {
                    val input = awaitWakeOrShortcut()
                    if (input == null) runLive()
                    else pending = voiceTurn(input)
                }
            }
        }
    }

    fun interrupt() {
        app.guideRequests.tryReceive()
        start(welcome = false)
    }

    fun close() {
        job?.cancel()
        app.guideRequests.tryReceive()
        audio.close()
    }

    private suspend fun awaitWakeOrShortcut(): GuideVoiceInput? = coroutineScope {
        val wake = async {
            microphone.transformLatest { input ->
                if (input != null) {
                    try {
                        app.voiceAccess.withLock { input.awaitWake() }
                        emit(input)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        input.failed()
                    }
                }
            }.first()
        }
        try {
            select {
                app.guideRequests.onReceive { null }
                wake.onAwait { it }
            }
        } finally {
            wake.cancelAndJoin()
        }
    }

    private suspend fun voiceTurn(input: GuideVoiceInput): GuideRequest? = coroutineScope {
        val stopped = async { microphone.first { it !== input } }
        val conversation = async { runLive(input) }
        try {
            select {
                app.guideRequests.onReceive { it }
                stopped.onAwait { null }
                conversation.onAwait { null }
            }
        } finally {
            conversation.cancelAndJoin()
            stopped.cancelAndJoin()
        }
    }

    private suspend fun runLive(input: GuideVoiceInput? = null) {
        if (!app.guideUnlocked.value || app.recallVoiceActive.value || app.memory.state.value.captureOnly) return
        val voice = input != null
        val tools = LiveGuideTools(app, observe, selectControl, move, launcher, requestCaptions, spokenSession = voice,
            visuals = visuals, messageAction = messageAction.takeIf { voice }, touch = touch)
        app.guideStatus.value = ""
        try {
            if (!live.run(tools, voice)) {
                app.guideStatus.value = "Gemini Live returned no spoken response. Say Gemma to try again."
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (BuildConfig.DEBUG) Log.w("GenieGuide", "Gemini Live session failed (${error.javaClass.simpleName}).")
            app.guideStatus.value = "Gemini Live couldn't connect or continue. Say Gemma to try again."
        } finally {
            tools.close()
            if (tools.pauseRequested) app.guideWake.pause()
        }
    }
}
