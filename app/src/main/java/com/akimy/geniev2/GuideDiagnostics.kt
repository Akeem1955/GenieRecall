package com.akimy.geniev2

import android.util.Log
import com.google.firebase.ai.type.FunctionResponsePart
import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal inline fun guideDebug(message: () -> String) {
    if (BuildConfig.DEBUG) Log.d("GenieGuide", message())
}

private val recallLogSequence = AtomicLong()

internal fun logOutgoingRecallResponses(enabled: Boolean, responses: List<FunctionResponsePart>) {
    if (!BuildConfig.DEBUG || !enabled) return
    for (part in responses) {
        if (part.name != "recall") continue
        val payload = buildJsonObject {
            put("name", part.name)
            part.id?.let { put("id", it) }
            put("response", part.response)
        }.toString()
        val sequence = recallLogSequence.incrementAndGet()
        val chunks = recallPayloadChunks(payload)
        chunks.forEachIndexed { index, chunk ->
            Log.d("GenieRecallPayload", "$sequence ${index + 1}/${chunks.size} $chunk")
        }
    }
}

internal fun recallPayloadChunks(payload: String): List<String> = buildList {
    var start = 0
    while (start < payload.length) {
        // Keep each line below Logcat's byte limit, including the tag and sequence prefix.
        var end = (start + 1_000).coerceAtMost(payload.length)
        if (end < payload.length && payload[end - 1].isHighSurrogate()) end--
        add(payload.substring(start, end))
        start = end
    }
}

private val resourceIdentifier = Regex("[A-Za-z0-9_.]+:id/[A-Za-z0-9_]{1,120}")
private val classIdentifier = Regex("[A-Za-z0-9_.\$]{1,100}")

internal fun ControlTarget.diagnosticNode(): String {
    val resource = viewId?.takeIf(resourceIdentifier::matches) ?: "-"
    val className = role.takeIf(classIdentifier::matches) ?: "-"
    val nodePath = path.joinToString(".").ifBlank { "root" }
    return "viewId=$resource role=$className path=$nodePath"
}
