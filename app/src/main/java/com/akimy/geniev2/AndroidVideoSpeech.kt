package com.akimy.geniev2

import android.content.Context
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionPart
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RequiresApi(33)
internal class AndroidVideoSpeech(
    context: Context,
    private val timeline: VideoSpeechTimeline,
    private val reportSetup: (String?) -> Unit,
    private val onCues: suspend (List<VideoCue>) -> Unit
) {
    private val app = context.applicationContext
    private val chunk = ShortArray(16_000 * 10)
    private val cues = mutableListOf<VideoCue>()
    private var used = 0
    private var start = 0L
    private var requestedEnglish = false

    suspend fun accept(samples: ShortArray) {
        var offset = 0
        while (offset < samples.size) {
            val count = minOf(samples.size - offset, chunk.size - used)
            samples.copyInto(chunk, used, offset, offset + count)
            used += count
            offset += count
            if (used == chunk.size) transcribeChunk(findQuietCaptionCut(chunk))
        }
    }

    suspend fun finish(): List<VideoCue> {
        while (used > 0) transcribeChunk(used)
        return cues
    }

    private suspend fun transcribeChunk(length: Int) {
        val file = File.createTempFile("android-video-speech-", ".pcm", app.cacheDir)
        val consumed: Int
        try {
            val audio = ByteBuffer.allocate(length * 2).order(ByteOrder.LITTLE_ENDIAN)
            audio.asShortBuffer().put(chunk, 0, length)
            file.writeBytes(audio.array())
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { source ->
                val result = try {
                    listen(source)
                } catch (_: MissingAndroidEnglish) {
                    if (requestedEnglish) throw englishAudioError()
                    requestedEnglish = true
                    try {
                        installAndroidEnglishSpeechPack(app, reportSetup)
                        Os.lseek(source.fileDescriptor, 0, OsConstants.SEEK_SET)
                        try {
                            listen(source)
                        } catch (_: MissingAndroidEnglish) {
                            throw englishAudioError()
                        }
                    } finally {
                        withContext(Dispatchers.Main.immediate) { reportSetup(null) }
                    }
                }
                val read = (Os.lseek(source.fileDescriptor, 0, OsConstants.SEEK_CUR) / 2)
                    .coerceIn(0, length.toLong()).toInt()
                if (read < minOf(length, 1600)) {
                    throw VideoCaptionException("Android STT stopped before reading enough of the selected video audio.")
                }
                consumed = if (length - read >= 2400) read else length
                val offset = start / 16L
                val batch = androidCaptionCues(result, consumed / 16L).map { cue ->
                    VideoCue(timeline.at(offset + cue.startMs), timeline.at(offset + cue.endMs), cue.text)
                }
                cues += batch
                onCues(batch)
            }
        } finally {
            file.delete()
        }
        // A recognizer can end the session early. Keep the unread audio for the next request.
        chunk.copyInto(chunk, startIndex = consumed, endIndex = used)
        start += consumed
        used -= consumed
    }

    private suspend fun listen(source: ParcelFileDescriptor): List<AndroidCaptionWord> =
        withTimeoutOrNull(30_000) {
            withContext(Dispatchers.Main.immediate) {
                if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(app)) {
                    throw VideoCaptionException("On-device Android STT is unavailable on this phone.")
                }
                val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(app)
                try {
                    val result = CompletableDeferred<List<AndroidCaptionWord>>()
                    val segments = mutableListOf<AndroidCaptionWord>()
                    var partial = emptyList<AndroidCaptionWord>()
                    fun complete(final: List<AndroidCaptionWord> = emptyList()) {
                        val words = mergeAndroidCaptionWords(segments, final)
                        result.complete(words.ifEmpty { partial })
                    }
                    recognizer.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) = Unit
                        override fun onBeginningOfSpeech() = Unit
                        override fun onRmsChanged(rmsdB: Float) = Unit
                        override fun onBufferReceived(buffer: ByteArray?) = Unit
                        override fun onEndOfSpeech() = Unit
                        override fun onPartialResults(partialResults: Bundle?) {
                            val words = partialResults.words()
                            if (words.isNotEmpty()) partial = words
                        }
                        override fun onEvent(eventType: Int, params: Bundle?) = Unit
                        override fun onSegmentResults(segmentResults: Bundle) { segments += segmentResults.words() }
                        override fun onEndOfSegmentedSession() = complete()
                        override fun onResults(results: Bundle?) = complete(results.words())
                        override fun onError(error: Int) {
                            when (error) {
                                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                                    complete()
                                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ->
                                    result.completeExceptionally(MissingAndroidEnglish())
                                else -> result.completeExceptionally(
                                    VideoCaptionException("Android STT couldn't transcribe the selected audio (error $error).")
                                )
                            }
                        }
                    })
                    val request = englishSpeechRequest().apply {
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, source)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16_000)
                        putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                        if (Build.VERSION.SDK_INT >= 34) putExtra(RecognizerIntent.EXTRA_REQUEST_WORD_TIMING, true)
                    }
                    recognizer.startListening(request)
                    result.await()
                } finally {
                    recognizer.destroy()
                }
            }
        } ?: throw VideoCaptionException("Android STT did not finish reading the video audio on this phone.")

    private fun Bundle?.words(): List<AndroidCaptionWord> {
        if (this == null) return emptyList()
        val text = captionWords(getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty())
        if (Build.VERSION.SDK_INT >= 34) {
            val timed = getParcelableArrayList(SpeechRecognizer.RECOGNITION_PARTS, RecognitionPart::class.java)
                .orEmpty().map { AndroidCaptionWord(it.formattedText ?: it.rawText, it.timestampMillis) }
            if (text.isEmpty()) return timed
            if (timed.size == text.size && timed.zip(text).all { (part, word) -> part.key == word.key }) {
                return text.zip(timed) { word, part -> word.copy(timeMs = part.timeMs) }
            }
        }
        return text
    }

    private fun englishAudioError() =
        VideoCaptionException("Android installed English, but its recognizer still rejected the video audio language.")

    private class MissingAndroidEnglish : Exception()
}
