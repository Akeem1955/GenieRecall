package com.akimy.geniev2

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import kotlinx.coroutines.flow.MutableStateFlow

internal enum class GuideMicState { OFF, STARTING, ACTIVE }

/** Coordinates startup on the main thread, including Android's visible-app requirement. */
internal class GuideWakeStartup(private val app: GenieApp) {
    val state = MutableStateFlow(GuideMicState.OFF)
    private var automaticAttempted = false
    private var setupRequested = false

    fun canStart(): Boolean = app.serviceConnected.value && app.guideUnlocked.value &&
        app.guideEnabledInSettings() && !app.guideWakePaused && !app.memory.state.value.captureOnly

    fun startAutomatically() {
        if (automaticAttempted || !canStart()) return
        automaticAttempted = true
        if (hasMicrophonePermission(app)) startService(app, automatic = true)
        else openSetup()
    }

    fun startManually(context: Context) {
        if (app.memory.state.value.captureOnly) return
        app.guideWakePaused = false
        automaticAttempted = true
        if (canStart()) startService(context, automatic = false)
    }

    fun startFromSetup(context: Context) {
        if (canStart()) startService(context, automatic = false)
    }

    private fun startService(context: Context, automatic: Boolean) {
        if (state.value != GuideMicState.OFF) return
        app.guideStatus.value = GUIDE_MIC_STARTING
        state.value = GuideMicState.STARTING
        try {
            context.startForegroundService(
                Intent(context, GuideMicrophoneService::class.java)
                    .putExtra(GuideMicrophoneService.AUTOMATIC_START, automatic)
            )
        } catch (_: RuntimeException) {
            startRejected(automatic)
        }
    }

    fun startRejected(automatic: Boolean) {
        state.value = GuideMicState.OFF
        if (automatic && canStart()) openSetup()
        else app.guideStatus.value = "Android couldn't start the microphone. Open Genie and try again."
    }

    private fun openSetup() {
        if (setupRequested) return
        setupRequested = true
        app.guideStatus.value = "Finish microphone setup to use the Gemma wake word."
        try {
            app.startActivity(Intent(app, GuideWakeSetupActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: RuntimeException) {
            app.guideStatus.value = "Open Genie to finish setting up the Gemma wake word."
        }
    }

    fun pause(message: String = "") {
        recordPause(message)
        app.stopService(Intent(app, GuideMicrophoneService::class.java))
    }

    fun suspendForCapture(): Boolean {
        if (state.value == GuideMicState.OFF) return false
        automaticAttempted = false
        app.stopService(Intent(app, GuideMicrophoneService::class.java))
        state.value = GuideMicState.OFF
        return true
    }

    fun recordPause(message: String = "") {
        if (app.guideEnabledInSettings()) app.guideWakePaused = true
        app.guideStatus.value = message
    }

    fun onAccessibilityDisconnected() {
        automaticAttempted = false
        setupRequested = false
        app.stopService(Intent(app, GuideMicrophoneService::class.java))
        state.value = GuideMicState.OFF
        app.guideStatus.value = ""
    }
}

internal fun hasMicrophonePermission(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
