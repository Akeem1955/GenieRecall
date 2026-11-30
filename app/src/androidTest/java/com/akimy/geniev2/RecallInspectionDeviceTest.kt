package com.akimy.geniev2

import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.ai.type.FunctionResponsePart
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecallInspectionDeviceTest {
    @Test fun objectBoxUsesRealOnDeviceEmbeddingsAndKeepsGroupContext() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val encoder = SentenceEncoder(context)
        val wanted = Observation("WhatsApp", "fixture.chat", "The delivery is tomorrow morning.", 1000,
            conversation = "Book Club", sender = "Kemi", displayedTime = "08:00")
        val similar = wanted.copy(text = "The parcel arrived last week.", conversation = "Family", displayedTime = "09:00")
        val vector = requireNotNull(encoder.embed(wanted.text))
        assertEquals(100, vector.size)
        RecallSearchIndex(context, "objectbox-fixture").use { index ->
            index.addAll(listOf(IndexedObservation(wanted, vector), IndexedObservation(similar, encoder.embed(similar.text))))
            assertEquals(2, index.vectorCount)
            val semantic = index.query("unmatchedtoken", vector, 0).first()
            assertEquals(wanted, semantic.observation)
            assertEquals(0.0, semantic.keywords, .001)
            assertTrue(semantic.similarity > .99)
            val exact = index.query("What did Kemi say in Book Club?", null, 0).first()
            assertEquals(wanted, exact.observation)
            index.synchronize(listOf(similar)) { error("The retained record should use its existing vector.") }
            assertEquals(1, index.vectorCount)
            assertTrue(index.query("Kemi", vector, 0).none { it.observation == wanted })
        }
    }

    @Test fun recallPayloadLogPreservesTheCompleteResponseAndRequiresOptIn() {
        val response = buildJsonObject { put("result", "x".repeat(930) + "🌱回想\n".repeat(850)) }
        logOutgoingRecallResponses(false, listOf(FunctionResponsePart("recall", response, "disabled")))
        logOutgoingRecallResponses(true, listOf(FunctionResponsePart("end_conversation", response, "other"),
            FunctionResponsePart("recall", response, "enabled")))

        val tool = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val output = tool.executeShellCommand("logcat -d -v raw --pid=${Process.myPid()} -s GenieRecallPayload:D '*:S'")
        val prefix = Regex("^\\d+ \\d+/\\d+ ")
        val payload = ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().useLines { lines ->
            lines.filter(prefix::containsMatchIn).joinToString("") { prefix.replaceFirst(it, "") }
        }
        assertEquals(buildJsonObject {
            put("name", "recall")
            put("id", "enabled")
            put("response", response)
        }, Json.parseToJsonElement(payload))
    }

    @Test fun inspectorReadsActualEncryptedPassagesAndPagesWithoutLosingTiedTimestamps() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = "recall-inspection-${UUID.randomUUID()}.db"
        val vault = HistoryVault(context, database)
        val expired = Observation("Example", "example.app", "Expired entry", 900)
        val recent = List(37) { index ->
            Observation("Example", "example.app", "Captured text $index", 1_000, index * 100L,
                conversation = "Fixture group", sender = "Fixture speaker", displayedTime = "08:12")
        }
        try {
            vault.append("fixture", listOf(IndexedObservation(expired, null)) + recent.mapIndexed { index, entry ->
                IndexedObservation(entry, floatArrayOf(0.25f, 0.75f).takeIf { index % 2 == 0 })
            })
            val first = vault.inspect(1_000, null)
            val second = vault.inspect(1_000, requireNotNull(first.nextBeforeId))
            val entries = first.entries + second.entries

            assertEquals(30, first.entries.size)
            assertNull(second.nextBeforeId)
            assertEquals(37L, first.passageCount)
            assertTrue(first.payloadBytes > 0)
            assertEquals(first.payloadBytes, entries.sumOf { it.payloadBytes })
            assertEquals(recent.reversed(), entries.map { it.observation })
            assertEquals(19, entries.count { it.indexed })
            assertEquals(0L, vault.inspect(2_000, null).passageCount)
        } finally {
            vault.close()
            context.deleteDatabase(database)
        }
    }
}
