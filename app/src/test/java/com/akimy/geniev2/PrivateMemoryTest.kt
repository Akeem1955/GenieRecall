package com.akimy.geniev2

import org.junit.Assert.*
import org.junit.Test

class PrivateMemoryTest {
    @Test fun temporalGraphUsesTheLatestClaimAndKeepsItsEarlierSource() {
        val original = Observation("Chat", "chat", "Community chat\nTunde: Community meetup is at the main auditorium.", 1)
        val change = Observation("Media playback", "media", "Community meetup moved to Room B.", 2, 9_000)
        val start = Observation("Calendar", "calendar", "Community meetup starts at 4 pm.", 3)
        val graph = SessionGraph(listOf(original, change, start))
        assertEquals(listOf(change, original), graph.related("Where is the community meetup now?", listOf(original)))
        assertEquals(listOf(original), graph.related("Where did Tunde say the community meetup was?", listOf(original)))
        assertEquals(listOf(start), graph.related("What time is the community meetup?", listOf(original)))
    }

    @Test fun genericEventNamesDoNotJoinAcrossSourcesWithoutContext() {
        val first = Observation("Chat", "chat", "Tunde: The event is at the auditorium.", 1)
        val unrelated = Observation("Calendar", "calendar", "The event is at the library.", 2)
        assertEquals(listOf(first), SessionGraph(listOf(first, unrelated)).related("Where was the event?", listOf(first)))
    }

    @Test fun recapRedactsIdentifiersAndExcludesCredentialLines() {
        val recap = buildRecap(listOf(
            Observation("Mail", "mail", "Tunde: Email tunde@example.com or call +234 800 123 4567.", 2),
            Observation("Mail", "mail", "Tunde: Meet at 45 Abiola Road.", 3),
            Observation("Mail", "mail", "Your verification code is 123456.", 4)
        ))
        assertFalse(recap.contains("Tunde"))
        assertFalse(recap.contains("example.com"))
        assertFalse(recap.contains("234"))
        assertFalse(recap.contains("Abiola"))
        assertFalse(recap.contains("123456"))
        assertTrue(recap.lines().count { it.contains("Person 1") } == 2)
    }

    @Test fun transcriptRetainsOnlyEligibleFinalizedEvidenceInMediaSessions() {
        val memory = SessionMemory()
        memory.recordTranscript("The venue is on the left.", 1, 1_000, "test-media")
        assertTrue(memory.state.value.transcript.isEmpty())
        memory.startMedia()
        memory.recordTranscript("Your verification code is 123456.", 2, 2_000, "test-media")
        memory.recordTranscript("The venue is on the left.", 3, 3_000, "test-media")
        val evidence = memory.state.value.transcript.single()
        assertEquals(3_000L, evidence.segmentMs)
        assertEquals("The venue is on the left.", evidence.quote)
        val mediaSessionId = memory.state.value.id
        memory.startLive()
        assertEquals(Mode.LIVE, memory.state.value.mode)
        assertEquals(mediaSessionId, memory.state.value.id)
        assertEquals(evidence, memory.state.value.transcript.single())
        memory.end()
        assertTrue(memory.state.value.transcript.isEmpty())
    }

    @Test fun vectorsUseCosineSimilarityAndRejectInvalidDimensions() {
        assertEquals(1.0, similarity(floatArrayOf(3f, 4f), floatArrayOf(6f, 8f)), 0.0001)
        assertEquals(0.0, similarity(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 0.0001)
        assertEquals(0.0, similarity(floatArrayOf(1f), floatArrayOf(1f, 0f)), 0.0)
    }

    @Test fun captionsShowOriginalTranslationOrBoth() {
        val caption = MediaStatus(original = "Bonsoir", adapted = "Good evening")
        assertEquals("Bonsoir", caption.caption(CaptionDisplay.ORIGINAL))
        assertEquals("Good evening", caption.caption(CaptionDisplay.ADAPTED))
        assertEquals("Bonsoir\nGood evening", caption.caption(CaptionDisplay.BOTH))
        assertEquals("Good evening", mergeCaption("Good", "Good evening", replaces = false))
        assertEquals("Good evening", mergeCaption("Good", " evening", replaces = false))
    }

    @Test fun audioMeterReadsSignedPcmAndIgnoresStaleBufferData() {
        assertEquals(0f, pcmLevel(byteArrayOf(0, 0, 0, -128), 2), 0f)
        assertEquals(1f, pcmLevel(byteArrayOf(0, -128), 2), 0f)
        assertEquals(.5f, pcmLevel(byteArrayOf(0, 64, 0), 3), 0f)
        assertEquals(0f, pcmLevel(byteArrayOf(-1), 1), 0f)
    }

    @Test fun privateSpeechAndTranslationAreLocalModes() {
        assertFalse(MediaMode.PRIVATE.usesCloud)
        assertFalse(MediaMode.PRIVATE_SPEECH.usesCloud)
        assertFalse(MediaMode.PRIVATE_TRANSLATION.usesCloud)
        assertFalse(MediaMode.PRIVATE_TRANSLATED_SPEECH.usesCloud)
        assertTrue(MediaMode.CLOUD_CAPTIONS.usesCloud)
        assertTrue(MediaMode.ADAPT.usesCloud)
        assertTrue(MediaMode.TRANSLATE.usesCloud)
    }
}
