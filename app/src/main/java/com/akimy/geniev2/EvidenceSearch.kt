package com.akimy.geniev2

import android.content.Context
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.text.textembedder.TextEmbedder
import kotlin.math.sqrt

internal class SentenceEncoder(context: Context) {
    private val encoder by lazy {
        runCatching {
            TextEmbedder.createFromOptions(context, TextEmbedder.TextEmbedderOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("universal_sentence_encoder.tflite").build())
                .build())
        }.getOrNull()
    }

    fun embed(text: String): FloatArray? = try {
        encoder?.embed(text.take(800))?.embeddingResult()?.embeddings()?.firstOrNull()?.floatEmbedding()
    } catch (_: RuntimeException) {
        null
    }
}

internal fun similarity(left: FloatArray?, right: FloatArray?): Double {
    if (left == null || right == null || left.size != right.size) return 0.0
    var dot = 0.0
    var leftNorm = 0.0
    var rightNorm = 0.0
    for (i in left.indices) {
        dot += left[i] * right[i]
        leftNorm += left[i] * left[i]
        rightNorm += right[i] * right[i]
    }
    return if (leftNorm > 0 && rightNorm > 0) dot / sqrt(leftNorm * rightNorm) else 0.0
}

internal data class Observation(
    val source: String,
    val sourceId: String,
    val text: String,
    val time: Long,
    val segmentMs: Long? = null,
    val conversation: String? = null,
    val sender: String? = null,
    val displayedTime: String? = null
) {
    fun identity() = copy(time = 0)
    fun evidence() = Evidence(source, text, time, segmentMs, sourceId, conversation, sender, displayedTime)
}

/** Claims link event nodes to places or times, with an observation behind every edge. */
internal class SessionGraph(observations: List<Observation>) {
    private enum class Relation { VENUE, START }
    private data class Event(val name: String, val sourceScope: String?)
    private data class Claim(
        val event: Event, val relation: Relation, val value: String, val evidence: Observation, val speaker: String?
    )

    private val edges = observations.flatMap { observation ->
        observation.text.lineSequence().flatMap { line ->
            val prefix = speakerPrefix.find(line)?.value
            val speaker = prefix?.trim()?.removeSuffix(":")
            val statement = line.removePrefix(prefix.orEmpty())
            relationPatterns.asSequence().mapNotNull { (relation, pattern) ->
                pattern.find(statement)?.let { match ->
                    val name = match.groupValues[1].lowercase().trim().removePrefix("the ")
                    val event = Event(name, observation.sourceId.takeIf { name in genericEvents })
                    Claim(event, relation, match.groupValues[2].lowercase().trim(), observation, speaker)
                }
            }
        }.toList()
    }.groupBy { it.event to it.relation }

    fun related(question: String, seeds: List<Observation>): List<Observation> {
        val relation = when {
            asksTime.containsMatchIn(question) -> Relation.START
            asksPlace.containsMatchIn(question) -> Relation.VENUE
            else -> return emptyList()
        }
        val explicitSpeakers = seeds.asSequence().flatMap { it.text.lineSequence() }.mapNotNull {
            speakerPrefix.find(it)?.value?.trim()?.removeSuffix(":")
        }.filter { question.contains(it, ignoreCase = true) }.map(String::lowercase).toSet()
        val relevant = edges.filter { (key, claims) ->
            key.second == relation && (claims.any { it.evidence in seeds.take(3) } ||
                (key.first.sourceScope == null && question.contains(key.first.name, ignoreCase = true)))
        }.values
        return relevant.flatMap { claims ->
            claims.filter { claim ->
                explicitSpeakers.isEmpty() || claim.speaker?.lowercase() in explicitSpeakers
            }.sortedByDescending { it.evidence.time }.distinctBy { it.value }.take(3)
        }
            .map { it.evidence }.distinct()
    }

    private companion object {
        val genericEvents = setOf("event", "meeting", "call", "appointment", "class", "show")
        val speakerPrefix = Regex("""^\p{Lu}[\p{L}'’-]+(?: \p{Lu}[\p{L}'’-]+){0,2}:\s+""")
        val asksPlace = Regex("""(?i)\b(where|venue|location|held|place)\b""")
        val asksTime = Regex("""(?i)\b(when|what time|what day|start time|scheduled)\b""")
        val relationPatterns = mapOf(
            Relation.VENUE to Regex("""(?i)^([\p{L}][\p{L}0-9 '\-]{1,55}?)\s+(?:is (?:now )?(?:at|in)|will be (?:held )?(?:at|in)|(?:has )?moved to)\s+([^\d.!?\n][^.!?\n]{1,84})"""),
            Relation.START to Regex("""(?i)^([\p{L}][\p{L}0-9 '\-]{1,55}?)\s+(?:(?:starts|begins|is scheduled for|is now at)\s+(?:at\s+)?)(\d{1,2}(?::\d{2})?(?:\s*[ap]\.?m\.?)?|(?:mon|tues|wednes|thurs|fri|satur|sun)day)\b""")
        )
    }
}
