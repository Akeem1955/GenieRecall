package com.akimy.geniev2

import kotlinx.coroutines.awaitCancellation

internal enum class MediaMode(val usesCloud: Boolean) {
    PRIVATE(false), PRIVATE_SPEECH(false), PRIVATE_TRANSLATION(false), PRIVATE_TRANSLATED_SPEECH(false),
    CLOUD_CAPTIONS(true), ADAPT(true), TRANSLATE(true)
}
internal enum class CaptionDisplay { ORIGINAL, ADAPTED, BOTH }

internal data class MediaRequest(val mode: MediaMode, val language: String = "en")

internal data class MediaStatus(
    val running: Boolean = false,
    val message: String = "",
    val original: String = "",
    val adapted: String = "",
    val mode: MediaMode? = null
) {
    fun caption(display: CaptionDisplay): String = when (display) {
        CaptionDisplay.ORIGINAL -> original
        CaptionDisplay.ADAPTED -> adapted
        CaptionDisplay.BOTH -> listOf(original, adapted).filter(String::isNotBlank).distinct().joinToString("\n")
    }
}

internal fun pcmLevel(data: ByteArray, count: Int): Float {
    var peak = 0
    for (index in 0 until minOf(data.size, count) - 1 step 2) {
        val sample = (data[index + 1].toInt() shl 8) or (data[index].toInt() and 0xff)
        peak = maxOf(peak, kotlin.math.abs(sample))
    }
    return peak / 32768f
}

internal data class MediaUpdate(
    val original: String? = null,
    val adapted: String? = null,
    val audio: ByteArray? = null,
    val final: Boolean = false,
    val interrupted: Boolean = false,
    val replaces: Boolean = false,
    val pairedOriginal: String? = null
)

internal interface CaptionEngine {
    suspend fun accept(pcm: ByteArray, output: suspend (MediaUpdate) -> Unit)
    suspend fun receive(output: suspend (MediaUpdate) -> Unit): Unit = awaitCancellation()
    suspend fun close()
}

internal open class MediaNotice(message: String) : RuntimeException(message)
internal class LiveStreamEnded(message: String) : MediaNotice(message)
