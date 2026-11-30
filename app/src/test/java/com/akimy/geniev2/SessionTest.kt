package com.akimy.geniev2

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class SessionTest {
    private fun screen(i: Int) = Screen("Messages", listOf("Entry $i"), listOf("Reply"),
        Controls(1, 1, false), i.toLong())

    @Test fun liveCaptureIsExplicitAndBounded() {
        val memory = SessionMemory()
        memory.record(screen(1))
        assertTrue(memory.state.value.screens.isEmpty())
        memory.startLive()
        repeat(40) { memory.record(screen(it)) }
        memory.record(screen(39).copy(seenAt = 55))
        assertEquals(30, memory.state.value.screens.size)
        assertEquals(screen(10), memory.state.value.screens.first())
        memory.end()
        memory.record(screen(41))
        assertEquals(Session(), memory.state.value)
    }

    @Test fun recallKeepsGroupAndSenderWithTheMessageFromTheSameRow() {
        val nodes = listOfNotNull(
            recallNode("fixture:id/chat_title", listOf(0, 0), "Book Club", false),
            recallNode("fixture:id/sender_name", listOf(1, 0, 0), "Kemi", true),
            recallNode("fixture:id/message_body", listOf(1, 0, 1), "Pick up a copy tomorrow.", true),
            recallNode("fixture:id/message_time", listOf(1, 0, 2), "10:15", true),
            recallNode("fixture:id/message_body", listOf(1, 1, 0), "Okay", true)
        )
        val (group, messages) = groupRecallMessages(nodes)
        val memory = SessionMemory()
        memory.startLive()
        memory.record(screen(1).copy(conversation = group, messages = messages))
        val (first, second) = memory.state.value.observations()
        assertEquals("Book Club", first.conversation)
        assertEquals("Kemi", first.sender)
        assertEquals("10:15", first.displayedTime)
        assertEquals("Pick up a copy tomorrow.", first.text)
        assertNull(second.sender)
    }

    @Test fun recordingTestKeepsAccessibleTextInMemoryUntilNormalCaptureResumes() {
        val memory = SessionMemory()
        var savedObservations = 0
        memory.remember = { _, observations -> savedObservations += observations.size }
        val whatsapp = screen(1).copy(source = "WhatsApp", packageId = "com.whatsapp")
        val youtube = screen(2).copy(source = "YouTube", packageId = "com.google.android.youtube")

        memory.startCaptureOnly()
        val id = memory.state.value.id
        memory.record(youtube.copy(lines = emptyList()))
        memory.record(whatsapp)
        memory.recordTranscript("Spoken text", 3L, 0L, "media")

        assertTrue(memory.state.value.captureOnly)
        assertEquals(mapOf("com.whatsapp" to CapturedApp("WhatsApp", 1)), memory.state.value.capturedApps)
        assertEquals(listOf(whatsapp), memory.state.value.screens)
        assertTrue(memory.state.value.transcript.isEmpty())
        assertEquals(0, savedObservations)

        memory.finishCaptureOnly()
        memory.record(youtube)
        assertFalse(memory.state.value.captureOnly)
        assertEquals(id, memory.state.value.id)
        assertEquals(listOf(whatsapp, youtube), memory.state.value.screens)
        assertEquals(1, savedObservations)
    }

    @Test fun sampleRecallFindsEarlierSourceAfterSwitchingApps() = runBlocking {
        val memory = SessionMemory()
        memory.startSample(1234)
        memory.record(screen(3))
        val screens = memory.state.value.screens
        assertEquals(2, screens.size)
        assertEquals("Sample calendar", screens.last().source)
        val answer = GenieAnswers(false).recall("Where did Tunde say the event was?", screens)
        assertEquals("Tunde: The event is at the main auditorium.", answer.body)
        assertEquals("Sample messages", answer.evidence?.source)
        assertEquals(1234L, answer.evidence?.seenAt)
        assertTrue(answer.origin.contains("Local text match"))
        assertTrue(RecallIndex.candidates("spaceship", screens).isEmpty())
        assertTrue(RecallIndex.candidates("where was it?", screens).isEmpty())
        assertTrue(RecallIndex.recentPassages(screens).any { it.quote == answer.body })
        assertNull(GenieAnswers(false).recall("spaceship", screens).evidence)
    }

    @Test fun recallFindsAConclusionDeepInRealScreenTextAndKeepsAdjacentContext() = runBlocking {
        val details = "A paragraph of earlier context. ".repeat(25) + "Pickup is at Birch Library."
        val source = screen(1).copy(lines = List(40) { "Item $it" } + details)
        val target = screen(2).copy(lines = listOf("Orchid rehearsal", "Venue", "Cedar Hall", "Friday at 4 pm"))
        val memory = SessionMemory()
        memory.startLive()
        memory.record(source)
        memory.record(target)
        val session = memory.state.value
        assertTrue(session.observations().any { "Item 39" in it.text })
        assertTrue(session.observations().any { "Pickup is at Birch Library." in it.text })
        assertTrue(session.observations().all { it.text.length <= 350 })
        val fromEarlierScreen = GenieAnswers(false).recall("What did I read about Birch Library?", session.screens)
        assertTrue(fromEarlierScreen.body.contains("Pickup is at Birch Library."))
        val adjacent = GenieAnswers(false).recall("Where was the Orchid rehearsal?", session.screens)
        assertTrue(adjacent.body.contains("Orchid rehearsal\nVenue\nCedar Hall"))
    }

    @Test fun controlDescriptionContainsOnlyCountsAndCapabilities() {
        val snapshot = screen(0).copy(lines = listOf("Secret account number"), actions = listOf("Tunde"))
        assertEquals("1 tappable control, 1 input field", snapshot.controls.description())
        val answer = runBlocking { GenieAnswers(false).describe(snapshot) }
        assertTrue(answer.body.contains("Tunde"))
        assertTrue(answer.origin.contains("Local screen summary"))
    }
}
