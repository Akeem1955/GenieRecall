package com.akimy.geniev2

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal object OfflineMedia {
    private fun translator(language: String): Translator {
        val target = TranslateLanguage.fromLanguageTag(language)
            ?: throw MediaNotice("This language is unavailable for private translation.")
        return Translation.getClient(TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH).setTargetLanguage(target).build())
    }

    suspend fun prepareTranslation(language: String) {
        val client = translator(language)
        try {
            withTimeout(120_000) {
                client.downloadModelIfNeeded(DownloadConditions.Builder().requireWifi().build()).awaitResult()
            }
        } finally {
            client.close()
        }
    }

    suspend fun open(app: GenieApp, request: MediaRequest): CaptionEngine {
        app.offlineSpeech.install()
        val recognizer = app.offlineSpeech.open()
        var translation: Translator? = null
        var voice: OfflineVoice? = null
        try {
            if (request.mode == MediaMode.PRIVATE_TRANSLATION || request.mode == MediaMode.PRIVATE_TRANSLATED_SPEECH) {
                translation = translator(request.language)
            }
            if (request.mode == MediaMode.PRIVATE_SPEECH || request.mode == MediaMode.PRIVATE_TRANSLATED_SPEECH) {
                voice = OfflineVoice.open(app, if (request.mode == MediaMode.PRIVATE_SPEECH) "en" else request.language)
            }
            val sentences = Channel<String>(4, BufferOverflow.DROP_OLDEST)
            return object : CaptionEngine {
                override suspend fun accept(pcm: ByteArray, output: suspend (MediaUpdate) -> Unit) {
                    recognizer.accept(pcm) { update ->
                        output(update)
                        val text = update.original
                        if (update.final && !text.isNullOrBlank()) sentences.trySend(text)
                    }
                }

                override suspend fun receive(output: suspend (MediaUpdate) -> Unit) {
                    for (text in sentences) {
                        val translated = translation?.translate(text)?.awaitResult()
                        voice?.speak(translated?.takeUnless(String::isBlank) ?: text)
                        if (!translated.isNullOrBlank()) output(MediaUpdate(
                            adapted = translated, replaces = true, pairedOriginal = text))
                    }
                }

                override suspend fun close() {
                    sentences.cancel()
                    try {
                        recognizer.close()
                    } finally {
                        translation?.close()
                        voice?.close()
                    }
                }
            }
        } catch (problem: Exception) {
            withContext(kotlinx.coroutines.NonCancellable) {
                try {
                    recognizer.close()
                } finally {
                    translation?.close()
                    voice?.close()
                }
            }
            throw problem
        }
    }
}

private class OfflineVoice(private val speaker: TextToSpeech) {
    private val inFlight = AtomicInteger()
    private var next = 0L

    init {
        speaker.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) = Unit
            override fun onDone(utteranceId: String) = finished()
            @Deprecated("Platform callback")
            override fun onError(utteranceId: String) = finished()
            override fun onStop(utteranceId: String, interrupted: Boolean) = finished()
            private fun finished() { inFlight.updateAndGet { count -> (count - 1).coerceAtLeast(0) } }
        })
    }

    suspend fun speak(text: String) = withContext(Dispatchers.Main.immediate) {
        if (inFlight.get() < 2) {
            inFlight.incrementAndGet()
            if (speaker.speak(text, TextToSpeech.QUEUE_ADD, null, "genie-caption-${next++}") == TextToSpeech.ERROR) {
                inFlight.decrementAndGet()
            }
        }
    }

    suspend fun close() = withContext(Dispatchers.Main.immediate) {
        speaker.stop()
        speaker.shutdown()
    }

    companion object {
        suspend fun open(context: Context, language: String): OfflineVoice {
            val ready = CompletableDeferred<Int>()
            var owned: TextToSpeech? = null
            try {
                return withContext(Dispatchers.Main.immediate) {
                    val engine = TextToSpeech(context) { ready.complete(it) }
                    owned = engine
                    if (withTimeout(5_000) { ready.await() } != TextToSpeech.SUCCESS) {
                        throw MediaNotice("Android couldn’t start the text-to-speech engine.")
                    }
                    val locale = Locale.forLanguageTag(language)
                    val offline = engine.voices.orEmpty().filter {
                        it.locale.language == locale.language && !it.isNetworkConnectionRequired &&
                            TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
                    }.maxWithOrNull(compareBy({ it.locale == Locale.getDefault() }, { it.quality }))
                        ?: throw MediaNotice("Install an offline ${locale.displayLanguage} voice in Android’s text-to-speech settings.")
                    if (engine.setVoice(offline) != TextToSpeech.SUCCESS) throw MediaNotice("Android couldn't select an offline voice.")
                    engine.setSpeechRate(0.86f)
                    engine.setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE).build())
                    OfflineVoice(engine)
                }
            } catch (problem: Exception) {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main.immediate) { owned?.shutdown() }
                if (problem is kotlinx.coroutines.TimeoutCancellationException)
                    throw MediaNotice("Android took too long to start the offline voice.")
                throw problem
            }
        }
    }
}

internal suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { task ->
        if (task.isSuccessful) continuation.resume(task.result)
        else continuation.resumeWithException(task.exception ?: IllegalStateException("Android task failed"))
    }
}
