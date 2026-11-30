package com.akimy.geniev2

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Recognizer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToLong

internal data class VideoCue(val startMs: Long, val endMs: Long, val text: String)
internal class VideoCaptionException(message: String) : Exception(message)
internal enum class VideoCaptionEngine(val label: String) {
    VOSK("Vosk"),
    ANDROID("Android STT"),
    GEMINI("Gemini captions")
}

internal fun List<VideoCue>.atPosition(positionMs: Long): VideoCue? {
    val index = binarySearchBy(positionMs) { it.startMs }
    val cue = getOrNull(if (index >= 0) index else -index - 2)
    return cue?.takeIf { positionMs <= it.endMs + 250 }
}

/** A seek into a caption replays it. A seek into silence waits for the next caption. */
internal fun List<VideoCue>.narrationStartIndex(positionMs: Long): Int {
    val index = binarySearchBy(positionMs) { it.startMs }
    if (index >= 0) return index
    val next = -index - 1
    return if (getOrNull(next - 1)?.let { it.endMs > positionMs } == true) next - 1 else next
}

internal suspend fun captionVideo(
    context: Context,
    speech: OfflineSpeech,
    uri: Uri,
    engine: VideoCaptionEngine,
    reportSetup: (String?) -> Unit,
    onCues: suspend (List<VideoCue>) -> Unit = {},
    progress: suspend (Float) -> Unit
): List<VideoCue> = withContext(Dispatchers.IO) {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(context, uri, null)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: throw VideoCaptionException("This video has no audio track.")
        val format = extractor.getTrackFormat(track)
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        extractor.selectTrack(track)
        val timeline = VideoSpeechTimeline()
        when (engine) {
            VideoCaptionEngine.VOSK -> {
                speech.install()
                speech.openModel().use { model ->
                    Recognizer(model, 16_000f).use { recognizer ->
                        recognizer.setWords(true)
                        val cues = mutableListOf<VideoCue>()
                        decodeVideoAudio(extractor, format, durationUs, timeline, progress) { pcm ->
                            if (recognizer.acceptWaveForm(pcm, pcm.size)) {
                                val batch = videoCues(recognizer.result, timeline)
                                cues += batch
                                onCues(batch)
                            }
                        }
                        cues += videoCues(recognizer.finalResult, timeline)
                        cues.sortedBy(VideoCue::startMs)
                    }
                }
            }
            VideoCaptionEngine.ANDROID -> {
                if (Build.VERSION.SDK_INT < 33) throw VideoCaptionException("Android STT for video requires Android 13 or newer.")
                val recognizer = AndroidVideoSpeech(context, timeline, reportSetup, onCues)
                decodeVideoAudio(extractor, format, durationUs, timeline, progress, recognizer::accept)
                recognizer.finish()
            }
            VideoCaptionEngine.GEMINI -> {
                if (FirebaseApp.getApps(context).isEmpty()) {
                    throw VideoCaptionException("Set up Firebase AI Logic to use Gemini captions.")
                }
                val recognizer = GeminiVideoSpeech(timeline, reportSetup, onCues)
                decodeVideoAudio(extractor, format, durationUs, timeline, progress, recognizer::accept)
                recognizer.finish()
            }
        }
    } finally {
        extractor.release()
    }
}

private suspend fun decodeVideoAudio(
    extractor: MediaExtractor,
    format: MediaFormat,
    durationUs: Long,
    timeline: VideoSpeechTimeline,
    progress: suspend (Float) -> Unit,
    accept: suspend (ShortArray) -> Unit
) {
    val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
    val decoder = MediaCodec.createDecoderByType(mime)
    var emittedSamples = 0L

    var inputEnded = false
    var outputEnded = false
    var lastProgress = -1
    var resampler: VideoSpeechPcm? = null
    val info = MediaCodec.BufferInfo()
    try {
        decoder.configure(format, null, null, 0)
        decoder.start()
        var lastOutput = SystemClock.elapsedRealtime()
        while (!outputEnded) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (!inputEnded) {
                val slot = decoder.dequeueInputBuffer(5_000)
                if (slot >= 0) {
                    val input = requireNotNull(decoder.getInputBuffer(slot))
                    input.clear()
                    val size = extractor.readSampleData(input, 0)
                    inputEnded = size < 0
                    decoder.queueInputBuffer(
                        slot, 0, size.coerceAtLeast(0), extractor.sampleTime.coerceAtLeast(0L),
                        if (inputEnded) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                    )
                    if (!inputEnded) extractor.advance()
                }
            }
            val slot = decoder.dequeueOutputBuffer(info, 5_000)
            when {
                slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> resampler = VideoSpeechPcm(decoder.outputFormat)
                slot >= 0 -> {
                    var samples: ShortArray? = null
                    val timeUs = info.presentationTimeUs
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val audio = requireNotNull(decoder.getOutputBuffer(slot)).order(ByteOrder.nativeOrder())
                            audio.limit(info.offset + info.size)
                            audio.position(info.offset)
                            val pcmConverter = resampler ?: VideoSpeechPcm(decoder.outputFormat).also { resampler = it }
                            samples = pcmConverter.read(audio)
                        }
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    } finally {
                        decoder.releaseOutputBuffer(slot, false)
                    }
                    if (samples != null && samples.isNotEmpty()) {
                        timeline.observe(emittedSamples, timeUs)
                        emittedSamples += samples.size
                        accept(samples)
                        val percent = if (durationUs > 0) (timeUs * 100 / durationUs).toInt().coerceIn(0, 99) else -1
                        if (percent > lastProgress) {
                            lastProgress = percent
                            progress(percent / 100f)
                        }
                    }
                    lastOutput = SystemClock.elapsedRealtime()
                }
                SystemClock.elapsedRealtime() - lastOutput > 15_000 ->
                    throw VideoCaptionException("Android stopped decoding the audio track.")
            }
        }
    } finally {
        decoder.release()
    }
}

/** Maintains a continuous 16 kHz mono PCM stream across decoder buffers. */
private class VideoSpeechPcm(format: MediaFormat) {
    private val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).also { require(it > 0) }
    private val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).also { require(it > 0) }
    private val encoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
    private val bytes = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> 2
        AudioFormat.ENCODING_PCM_FLOAT -> 4
        else -> throw VideoCaptionException("This video uses an unsupported decoded audio format.")
    }
    private var phase = 0
    private var total = 0L
    private var frames = 0

    fun read(audio: ByteBuffer): ShortArray {
        val inputFrames = audio.remaining() / (channels * bytes)
        val output = ShortArray(((inputFrames * 16_000L + phase) / rate).toInt())
        var written = 0
        repeat(inputFrames) {
            var frame = 0
            repeat(channels) {
                frame += if (bytes == 2) audio.short.toInt()
                    else (audio.float.coerceIn(-1f, 1f) * 32767).toInt()
            }
            total += frame / channels
            frames++
            phase += 16_000
            if (phase >= rate) {
                val value = (total / frames).toShort()
                repeat(phase / rate) { output[written++] = value }
                phase %= rate
                total = 0
                frames = 0
            }
        }
        return output
    }
}

/** Converts Vosk's continuous sample clock to the video timeline, including track offsets or gaps. */
internal class VideoSpeechTimeline {
    private data class Anchor(val speechMs: Long, val videoMs: Long)
    private val anchors = mutableListOf<Anchor>()

    fun observe(samples: Long, presentationUs: Long) {
        val speechMs = samples / 16
        val videoMs = presentationUs / 1000
        if (anchors.isEmpty() || videoMs - at(speechMs) > 100) anchors += Anchor(speechMs, videoMs)
    }

    fun at(speechMs: Long): Long {
        val index = anchors.binarySearchBy(speechMs) { it.speechMs }
        val anchor = anchors.getOrNull(if (index >= 0) index else -index - 2)
        return (if (anchor == null) speechMs else anchor.videoMs + speechMs - anchor.speechMs).coerceAtLeast(0L)
    }
}

private fun videoCues(json: String?, timeline: VideoSpeechTimeline): List<VideoCue> {
    val words = JSONObject(json ?: return emptyList()).optJSONArray("result") ?: return emptyList()
    return (0 until words.length()).chunked(8).mapNotNull { indices ->
        val first = words.optJSONObject(indices.first()) ?: return@mapNotNull null
        val last = words.optJSONObject(indices.last()) ?: return@mapNotNull null
        val start = first.optDouble("start")
        val end = last.optDouble("end")
        if (!start.isFinite() || !end.isFinite()) return@mapNotNull null
        val from = timeline.at((start * 1000).roundToLong())
        val until = timeline.at((end * 1000).roundToLong()).coerceAtLeast(from)
        val text = indices.joinToString(" ") { words.optJSONObject(it)?.optString("word").orEmpty() }.trim()
        if (text.isEmpty()) null else VideoCue(from, until, text)
    }
}
