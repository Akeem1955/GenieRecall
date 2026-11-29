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

    @Test fun controlDescriptionContainsOnlyCountsAndCapabilities() {
        val snapshot = screen(0).copy(lines = listOf("Secret account number"), actions = listOf("Tunde"))
        assertEquals("1 tappable control, 1 input field", snapshot.controls.description())
        val answer = runBlocking { GenieAnswers(false).describe(snapshot) }
        assertTrue(answer.body.contains("Tunde"))
        assertTrue(answer.origin.contains("Local screen summary"))
    }
}
