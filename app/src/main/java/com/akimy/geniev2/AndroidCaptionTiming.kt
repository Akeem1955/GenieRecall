package com.akimy.geniev2

import java.util.Locale
import kotlin.math.abs

private val wordSeparators = Regex("\\s+")
private val punctuation = Regex("[^\\p{L}\\p{N}]+")

internal data class AndroidCaptionWord(val text: String, val timeMs: Long? = null) {
    val key = text.lowercase(Locale.ROOT).replace(punctuation, "")
}

internal fun captionWords(text: String): List<AndroidCaptionWord> =
    text.split(wordSeparators).filter(String::isNotBlank).map { AndroidCaptionWord(it) }

internal fun mergeAndroidCaptionWords(
    segments: List<AndroidCaptionWord>,
    final: List<AndroidCaptionWord>
): List<AndroidCaptionWord> {
    if (segments.isEmpty()) return final
    if (final.isEmpty()) return segments

    fun matches(left: AndroidCaptionWord, right: AndroidCaptionWord): Boolean {
        if (left.key.isEmpty() || left.key != right.key) return false
        val a = left.timeMs
        val b = right.timeMs
        return a == null || b == null || abs(a - b) <= 500
    }

    fun offset(haystack: List<AndroidCaptionWord>, needle: List<AndroidCaptionWord>): Int? =
        (0..haystack.size - needle.size).firstOrNull { start ->
            needle.indices.all { matches(haystack[start + it], needle[it]) }
        }

    fun combine(earlier: AndroidCaptionWord, later: AndroidCaptionWord) =
        earlier.copy(timeMs = earlier.timeMs ?: later.timeMs)

    offset(segments, final)?.let { begin ->
        return segments.mapIndexed { index, word ->
            final.getOrNull(index - begin)?.let { combine(word, it) } ?: word
        }
    }
    offset(final, segments)?.let { begin ->
        return final.mapIndexed { index, word ->
            segments.getOrNull(index - begin)?.let { combine(it, word) } ?: word
        }
    }
    val overlap = (minOf(segments.size, final.size) downTo 1).firstOrNull { count ->
        (0 until count).all { matches(segments[segments.size - count + it], final[it]) }
    } ?: return segments + final
    val begin = segments.size - overlap
    return segments.take(begin) + final.mapIndexed { index, word ->
        segments.getOrNull(begin + index)?.let { combine(it, word) } ?: word
    }
}

internal fun androidCaptionCues(words: List<AndroidCaptionWord>, duration: Long): List<VideoCue> {
    if (words.isEmpty()) return emptyList()
    val positions = LongArray(words.size + 1) { -1 }
    val timed = BooleanArray(words.size)
    var previousTime = -1L
    words.forEachIndexed { index, word ->
        val time = word.timeMs
        if (time != null && time in 0 until duration && time > previousTime) {
            positions[index] = time
            timed[index] = true
            previousTime = time
        }
    }
    if (positions[0] < 0) positions[0] = 0
    positions[words.size] = duration
    var anchor = 0
    for (index in 1..words.size) {
        if (positions[index] < 0) continue
        for (missing in anchor + 1 until index) {
            positions[missing] = positions[anchor] +
                (positions[index] - positions[anchor]) * (missing - anchor) / (index - anchor)
        }
        anchor = index
    }

    val cues = mutableListOf<VideoCue>()
    var begin = 0
    for (end in 1..words.size) {
        val gap = end < words.size && timed[end - 1] && timed[end] && positions[end] - positions[end - 1] > 1_000
        if (end - begin == 8 || gap || end == words.size) {
            val holdUntil = if (timed[end - 1]) minOf(positions[end], positions[end - 1] + 850) else positions[end]
            cues += VideoCue(positions[begin], holdUntil, words.subList(begin, end).joinToString(" ") { it.text })
            begin = end
        }
    }
    return cues
}

/** Find the middle of a quiet stretch near the end of the 16 kHz recognizer input. */
internal fun findQuietCaptionCut(samples: ShortArray): Int {
    val frame = 320
    val minimum = samples.size - 32_000
    var quietFrames = 0
    for (index in samples.size - frame downTo maxOf(0, minimum) step frame) {
        var level = 0
        for (sample in index until index + frame) level += abs(samples[sample].toInt())
        quietFrames = if (level <= 180 * frame) quietFrames + 1 else 0
        if (quietFrames == 8) return index + frame * 4
    }
    return samples.size
}
