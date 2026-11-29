package com.akimy.geniev2

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer

internal const val GUIDE_MIC_STARTING = "Starting the Gemma wake word."

internal interface GuideVoiceInput {
    suspend fun awaitWake()
    suspend fun confirmSend(): Boolean
    fun failed()
}

internal fun isGemmaWakeWord(text: String): Boolean =
    text.trim().equals("gemma", ignoreCase = true)

internal const val GUIDE_WAKE_GRAMMAR = """["gemma","hey gemma","gem a","[unk]"]"""

private class GuideMicInput(
    private val model: Model,
    private val reportCapture: (GuideCapture?) -> Unit,
    private val reportFailure: () -> Unit
) : GuideVoiceInput {
    private val access = Mutex()
    private var closed = false

    override fun failed() = reportFailure()

    suspend fun close() = access.withLock {
        closed = true
        model.close()
    }

    override suspend fun awaitWake() = withContext(Dispatchers.IO) {
        access.withLock {
            check(!closed)
            Recognizer(model, RATE.toFloat(), GUIDE_WAKE_GRAMMAR).use {
                readUtterance(it, wake = true, accept = ::isGemmaWakeWord)
            }
        }
        Unit
    }

    override suspend fun confirmSend(): Boolean = withContext(Dispatchers.IO) {
        withTimeoutOrNull(10_000) {
            access.withLock {
                check(!closed)
                Recognizer(model, RATE.toFloat()).use {
                    isSendConfirmation(readUtterance(it, wake = false, accept = String::isNotBlank))
                }
            }
        } == true
    }

    @SuppressLint("MissingPermission")
    private suspend fun readUtterance(recognizer: Recognizer, wake: Boolean, accept: (String) -> Boolean): String {
        val format = AudioFormat.Builder()
            .setSampleRate(RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val minimum = AudioRecord.getMinBufferSize(RATE, format.channelMask, format.encoding)
        check(minimum > 0)
        val recorder = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minimum, RATE / 2))
            .build()
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val audio = ShortArray(RATE / 10)
            var nextWaveAt = SystemClock.elapsedRealtime()
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = recorder.read(audio, 0, audio.size, AudioRecord.READ_NON_BLOCKING)
                check(count >= 0)
                if (count == 0) {
                    delay(20)
                    continue
                }
                val now = SystemClock.elapsedRealtime()
                val muted = recorder.activeRecordingConfiguration?.isClientSilenced == true
                if (now >= nextWaveAt) {
                    reportCapture(GuideCapture(wake, muted, if (muted) emptyList() else guideLevels(audio, count)))
                    nextWaveAt = now + 50
                }
                if (muted) continue
                if (!recognizer.acceptWaveForm(audio, count)) continue
                val result = recognizer.result.orEmpty()
                val text = if (result.isBlank()) "" else JSONObject(result).optString("text")
                if (accept(text)) return text
            }
        } finally {
            reportCapture(null)
            try {
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
            } finally {
                recorder.release()
            }
        }
    }

    private companion object {
        const val RATE = 16_000
    }
}

/** Owns the foreground microphone and the offline wake word model. */
class GuideMicrophoneService : Service() {
    private val app get() = application as GenieApp
    private val scope = MainScope()
    private var worker: Job? = null
    private var currentInput: GuideVoiceInput? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            app.guideWake.recordPause()
            stopListening()
            return START_NOT_STICKY
        }
        if (worker != null) return START_NOT_STICKY
        if (!app.guideWake.canStart()) {
            if (app.guideStatus.value == GUIDE_MIC_STARTING) app.guideStatus.value = ""
            app.guideWake.state.value = GuideMicState.OFF
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (_: RuntimeException) {
            stopSelf()
            app.guideWake.startRejected(intent?.getBooleanExtra(AUTOMATIC_START, false) == true)
            return START_NOT_STICKY
        }
        app.guideWake.state.value = GuideMicState.ACTIVE
        app.guideStatus.value = GUIDE_MIC_STARTING
        worker = scope.launch {
            try {
                // Keep ownership on the worker until all native recognition work has finished.
                withContext(Dispatchers.IO) {
                    app.offlineSpeech.install()
                    val capture: (GuideCapture?) -> Unit = { app.guideCapture.value = it }
                    val input = GuideMicInput(app.offlineSpeech.openModel(), capture) {
                        stopListening("Genie couldn't use the microphone. Check access and try again.")
                    }
                    try {
                        withContext(Dispatchers.Main) {
                            currentInput = input
                            app.guideVoiceInput.value = input
                            app.guideStatus.value = ""
                            awaitCancellation()
                        }
                    } finally {
                        withContext(NonCancellable) { input.close() }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                stopListening("Genie couldn't prepare its offline speech model.")
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Genie wake word", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 40, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 41, Intent(this, javaClass).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("Genie voice navigation is on")
            .setContentText("Say Gemma to start a navigation turn.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop listening", stop).build())
            .build()
    }

    private fun stopListening(message: String = "") {
        app.guideStatus.value = message
        detachInput()
        worker?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun detachInput() {
        if (app.guideVoiceInput.value === currentInput) app.guideVoiceInput.value = null
        currentInput = null
    }

    override fun onDestroy() {
        detachInput()
        if (worker != null) {
            app.guideWake.state.value = GuideMicState.OFF
            if (app.guideStatus.value == GUIDE_MIC_STARTING) app.guideStatus.value = ""
        }
        scope.cancel()
        super.onDestroy()
    }

    internal companion object {
        const val AUTOMATIC_START = "automaticGuideWake"
        private const val STOP = "com.akimy.geniev2.STOP_GUIDE_MIC"
        private const val NOTIFICATION = 41
        private const val CHANNEL = "genie-guide-microphone"
    }
}
