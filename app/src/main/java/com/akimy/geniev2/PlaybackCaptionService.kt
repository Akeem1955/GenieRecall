package com.akimy.geniev2

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.IOException
import java.util.UUID

class PlaybackCaptionService : Service() {
    private val app get() = application as GenieApp
    private val scope = MainScope()
    private var capture: Job? = null
    private var projection: MediaProjection? = null
    private var record: AudioRecord? = null
    private var active = false
    private var stopping = false
    private var session: String? = null
    private var requested = MediaRequest(MediaMode.PRIVATE)
    private var startedAt = 0L
    private var mediaId = ""
    private var firstWordOffset = 0L
    private var original = ""
    private var adapted = ""

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() { stopCapture("Android stopped media capture.") }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopCapture("Media capture stopped.")
            return START_NOT_STICKY
        }
        if (active || stopping) return START_NOT_STICKY
        val grant = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(GRANT, Intent::class.java)
        else @Suppress("DEPRECATION") (intent?.getParcelableExtra<Intent>(GRANT))
        val mode = intent?.getStringExtra(MODE)?.let { value -> MediaMode.entries.find { it.name == value } }
        if (grant == null || mode == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForeground(NOTIFICATION_ID, captureNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val manager = getSystemService(MediaProjectionManager::class.java)
            projection = requireNotNull(manager.getMediaProjection(Activity.RESULT_OK, grant))
            projection?.registerCallback(callback, Handler(Looper.getMainLooper()))
            requested = MediaRequest(mode, intent.getStringExtra(LANGUAGE) ?: "en")
            app.memory.startMedia()
            session = app.memory.state.value.id
            check(session != null)
            mediaId = "media:" + UUID.randomUUID()
            active = true
            startedAt = SystemClock.elapsedRealtime()
            app.captionDisplay.value = CaptionDisplay.BOTH
            app.media.value = MediaStatus(true, "Preparing the speech engine…", mode = mode)
            capture = scope.launch {
                try {
                    coroutineScope {
                        launch {
                            app.memory.state.collect {
                                if (it.id != session) stopCapture("Session ended.")
                            }
                        }
                        captureWithRenewal(requireNotNull(projection))
                    }
                } catch (problem: MediaNotice) {
                    stopCapture(problem.message ?: "Media capture ended.")
                } catch (_: TimeoutCancellationException) {
                    stopCapture("The speech engine did not connect in time.")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    stopCapture("Genie couldn’t start or maintain this media capture.")
                }
            }
        } catch (_: Exception) {
            stopCapture("Media capture permission was unavailable. Start again from Genie.")
        }
        return START_NOT_STICKY
    }

    private suspend fun captureWithRenewal(grant: MediaProjection) {
        var failures = 0
        while (currentCoroutineContext().isActive) {
            val attemptStarted = SystemClock.elapsedRealtime()
            try {
                if (usesDedicatedLive()) {
                    // Renew the short-lived provider session before its ten-minute token expires.
                    withTimeoutOrNull(8 * 60 * 1000L) { captureAudio(grant) }
                } else {
                    captureAudio(grant)
                }
                if (!requested.mode.usesCloud) break
                failures = 0
            } catch (problem: Exception) {
                currentCoroutineContext().ensureActive()
                val networkFailure = generateSequence<Throwable>(problem) { it.cause }
                    .take(6).any { it is IOException }
                if (problem !is LiveStreamEnded && !networkFailure) throw problem
                if (!requested.mode.usesCloud) throw problem
                if (SystemClock.elapsedRealtime() - attemptStarted >= 60_000) failures = 0
                if (++failures >= 4) {
                    throw MediaNotice("Gemini Live couldn’t reconnect. Start capture again when the network is available.")
                }
            }
            currentCoroutineContext().ensureActive()
            original = ""
            adapted = ""
            app.mediaLevel.value = 0f
            app.media.value = MediaStatus(true, "Reconnecting to Gemini Live…", mode = requested.mode)
            delay(750L * (1 shl failures.coerceAtLeast(0)))
        }
    }

    private fun usesDedicatedLive() = requested.mode == MediaMode.TRANSLATE ||
        (requested.mode == MediaMode.CLOUD_CAPTIONS && BuildConfig.LIVE_TOKEN_URL.isNotBlank())

    private suspend fun openEngine(): CaptionEngine = when (requested.mode) {
        MediaMode.PRIVATE -> app.offlineSpeech.open()
        MediaMode.PRIVATE_SPEECH, MediaMode.PRIVATE_TRANSLATION, MediaMode.PRIVATE_TRANSLATED_SPEECH -> OfflineMedia.open(app, requested)
        MediaMode.ADAPT -> firebaseLiveEngine(requested.mode)
        MediaMode.CLOUD_CAPTIONS, MediaMode.TRANSLATE -> if (usesDedicatedLive()) {
            DedicatedLiveSpeech.connect(BuildConfig.LIVE_TOKEN_URL, requested)
        } else firebaseLiveEngine(requested.mode)
    }

    private suspend fun captureAudio(grant: MediaProjection) = coroutineScope {
        var acquired: CaptionEngine? = null
        var recorder: AudioRecord? = null
        try {
            val engine = withTimeout(30_000) {
                withContext(Dispatchers.IO) { openEngine().also { acquired = it } }
            }
            val media = createRecorder(grant)
            recorder = media
            record = media
            media.startRecording()
            stream(media, engine)
        } finally {
            if (record === recorder) record = null
            recorder?.let {
                runCatching { it.stop() }
                it.release()
            }
            withContext(NonCancellable + Dispatchers.IO) {
                withTimeoutOrNull(2_000) { runCatching { acquired?.close() } }
            }
        }
    }

    private fun createRecorder(grant: MediaProjection): AudioRecord {
        val format = AudioFormat.Builder().setSampleRate(16_000).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val config = AudioPlaybackCaptureConfiguration.Builder(grant)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME)
            .excludeUid(applicationInfo.uid).build()
        return AudioRecord.Builder().setAudioFormat(format).setAudioPlaybackCaptureConfig(config)
            .setBufferSizeInBytes(maxOf(9600, AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT))).build()
    }

    private suspend fun stream(recorder: AudioRecord, engine: CaptionEngine) = coroutineScope {
        val playback = Channel<MediaUpdate>(16)
        val player = if (requested.mode == MediaMode.ADAPT || requested.mode == MediaMode.TRANSLATE) {
            launch(Dispatchers.IO) { playAudio(playback) }
        } else null
        val receive = launch {
            engine.receive { update ->
                if (update.audio != null || (update.interrupted && player != null)) {
                    if (!playback.trySend(update).isSuccess && player != null)
                        throw MediaNotice("Adapted audio fell behind. Start capture again.")
                }
                updateCaption(update)
            }
        }
        try {
            app.media.value = MediaStatus(true, "Waiting for eligible media playback.", mode = requested.mode)
            withContext(Dispatchers.IO) {
                val buffer = ByteArray(3200)
                var quietSamples = 0
                while (isActive) {
                    val count = recorder.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                    if (count <= 0) throw MediaNotice("Android stopped providing playback audio.")
                    ensureActive()
                    val level = pcmLevel(buffer, count)
                    app.mediaLevel.value = level
                    val pcm = buffer.copyOf(count)
                    val lastQuiet = quietSamples
                    quietSamples = if (level < .004f) minOf(quietSamples + count / 2, 16_000 * 12) else 0
                    if (lastQuiet < 16_000 * 12 && quietSamples == 16_000 * 12) withContext(Dispatchers.Main.immediate) {
                        if (active) app.media.value = app.media.value.copy(message = "No eligible audio yet. Start playing a movie or clip.")
                    }
                    ensureActive()
                    engine.accept(pcm) { update -> withContext(Dispatchers.Main.immediate) { updateCaption(update) } }
                }
            }
        } finally {
            receive.cancel()
            playback.cancel()
            player?.cancel()
        }
    }

    private suspend fun playAudio(updates: Channel<MediaUpdate>) {
        val audioFormat = AudioFormat.Builder().setSampleRate(24_000).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        val track = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE).build())
            .setAudioFormat(audioFormat).setBufferSizeInBytes(maxOf(4800, AudioTrack.getMinBufferSize(
                24_000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)))
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        try {
            track.play()
            for (update in updates) {
                if (update.interrupted) {
                    track.pause()
                    track.flush()
                    track.play()
                }
                val audio = update.audio ?: continue
                var written = 0
                while (written < audio.size) {
                    currentCoroutineContext().ensureActive()
                    val count = track.write(audio, written, audio.size - written, AudioTrack.WRITE_NON_BLOCKING)
                    if (count < 0) throw MediaNotice("Android couldn’t play adapted audio.")
                    if (count == 0) delay(10) else written += count
                }
            }
        } finally {
            track.release()
        }
    }

    private fun updateCaption(update: MediaUpdate) {
        if (!active || session != app.memory.state.value.id) return
        if (update.interrupted) {
            original = ""
            adapted = ""
        }
        if (update.original != null) {
            if (original.isBlank()) firstWordOffset = SystemClock.elapsedRealtime() - startedAt
            original = mergeCaption(original, update.original, update.replaces)
        }
        if (update.adapted != null) adapted = mergeCaption(adapted, update.adapted, update.replaces)
        if (update.original != null || update.adapted != null || update.interrupted) {
            app.media.value = MediaStatus(true, "Media capture active.",
                (update.pairedOriginal ?: original).takeLast(340), adapted.takeLast(340), requested.mode)
        }
        if (update.final && original.isNotBlank()) {
            app.memory.recordTranscript(original, System.currentTimeMillis(), firstWordOffset, mediaId)
            original = ""
            adapted = ""
        }
    }

    private fun stopCapture(message: String) {
        if (stopping) return
        stopping = true
        active = false
        capture?.cancel()
        capture = null
        // Stop unblocks the active read. The capture coroutine releases the recorder after it exits.
        record?.let { runCatching { it.stop() } }
        val grant = projection
        projection = null
        grant?.unregisterCallback(callback)
        grant?.stop()
        app.media.value = MediaStatus(message = message)
        app.mediaLevel.value = 0f
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun captureNotification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Genie media capture", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, PlaybackCaptionService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Genie is capturing media audio").setContentIntent(open)
            .setOngoing(true).addAction(Notification.Action.Builder(null, "Stop capture", stop).build()).build()
    }

    override fun onDestroy() {
        if (active || projection != null) stopCapture("Media capture stopped.")
        scope.cancel()
        super.onDestroy()
    }

    internal companion object {
        const val GRANT = "projection-grant"
        const val MODE = "media-mode"
        const val LANGUAGE = "target-language"
        const val STOP = "genie.stop-media"
        private const val CHANNEL = "genie-media"
        private const val NOTIFICATION_ID = 204
    }
}

internal fun mergeCaption(previous: String, next: String, replaces: Boolean): String = when {
    replaces || next.startsWith(previous) -> next.takeLast(2400)
    previous.endsWith(next) -> previous
    else -> (previous + next).takeLast(2400)
}
