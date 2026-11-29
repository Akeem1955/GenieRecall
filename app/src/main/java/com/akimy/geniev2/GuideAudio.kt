package com.akimy.geniev2

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID

/** Owns Genie's speech queue. Each cue or narration finishes before the next voice turn. */
internal class GuideAudio(context: Context, usage: Int = AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY) {
    private val appContext = context.applicationContext
    private val attributes = AudioAttributes.Builder()
        .setUsage(usage)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .apply { if (usage == AudioAttributes.USAGE_MEDIA) setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE) }
        .build()
    private val initialized = CompletableDeferred<Int>()
    private val voiceEngine = lazy { TextToSpeech(appContext) { initialized.complete(it) } }
    private val speech by voiceEngine
    private var selected: Voice? = null
    private var activeSpeech: CompletableDeferred<Boolean>? = null

    suspend fun cue(resource: Int) {
        val player = try {
            MediaPlayer.create(appContext, resource, attributes, AudioManager.AUDIO_SESSION_ID_GENERATE)
        } catch (_: IllegalStateException) {
            null
        } ?: return
        val completed = CompletableDeferred<Unit>()
        try {
            player.setOnCompletionListener { completed.complete(Unit) }
            player.setOnErrorListener { _, _, _ ->
                completed.complete(Unit)
                true
            }
            player.start()
            withTimeoutOrNull(15_000) { completed.await() }
        } catch (_: IllegalStateException) {
            // Android may release an unavailable output device between creation and start.
        } finally {
            player.release()
        }
    }

    suspend fun offlineVoices(): List<Voice> {
        val engine = speech
        if (withTimeoutOrNull(5_000) { initialized.await() } != TextToSpeech.SUCCESS) return emptyList()
        return engine.voices.orEmpty().filter { voice ->
            !voice.isNetworkConnectionRequired &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty()
        }.sortedWith(compareByDescending<Voice> { it.quality }.thenBy { it.latency })
            .distinctBy { it.locale }
    }

    fun selectVoice(voice: Voice): Boolean {
        if (selected == voice) return true
        if (speech.setVoice(voice) != TextToSpeech.SUCCESS) return false
        selected = voice
        speech.setAudioAttributes(attributes)
        return true
    }

    suspend fun speak(text: String): Boolean {
        if (selected == null) {
            val english = preferredEnglishVoice(offlineVoices()) ?: return false
            if (!selectVoice(english)) return false
        }
        val id = UUID.randomUUID().toString()
        val completed = CompletableDeferred<Boolean>()
        stopSpeech()
        activeSpeech = completed
        speech.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                if (utteranceId == id) completed.complete(true)
            }
            @Deprecated("Platform callback")
            override fun onError(utteranceId: String?) {
                if (utteranceId == id) completed.complete(false)
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId == id) completed.complete(false)
            }
            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                if (utteranceId == id) completed.complete(false)
            }
        })
        return try {
            speech.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id) == TextToSpeech.SUCCESS &&
                withTimeoutOrNull(35_000) { completed.await() } == true
        } finally {
            if (activeSpeech === completed) stopSpeech()
        }
    }

    fun stopSpeech() {
        val previous = activeSpeech ?: return
        activeSpeech = null
        speech.stop()
        previous.complete(false)
    }

    fun close() {
        stopSpeech()
        if (voiceEngine.isInitialized()) speech.shutdown()
    }
}

internal fun preferredEnglishVoice(voices: List<Voice>): Voice? {
    val english = voices.filter { it.locale.language == Locale.ENGLISH.language }
    return english.firstOrNull { it.locale == Locale.getDefault() }
        ?: english.firstOrNull { it.locale == Locale.US }
        ?: english.firstOrNull()
}
