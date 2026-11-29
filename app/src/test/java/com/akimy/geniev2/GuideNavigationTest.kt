package com.akimy.geniev2

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class GuideNavigationTest {
    @Test fun liveControlIdsAcceptWholeNumbersAndRejectMalformedValues() {
        assertEquals(7, parseLiveControlId(JsonPrimitive(7)))
        assertEquals(7, parseLiveControlId(JsonPrimitive(7.0)))
        assertEquals(7, parseLiveControlId(JsonPrimitive("7")))
        assertNull(parseLiveControlId(null))
        for (invalid in listOf("Updates", "Control 7", "2-7", "7.5", "0", "-7", "2147483648")) {
            assertNull(invalid, parseLiveControlId(JsonPrimitive(invalid)))
        }
    }

    @Test fun nodeDiagnosticsExcludeLabelsAndMalformedIdentifiers() {
        val node = ControlTarget("Private chat label", "com.whatsapp:id/chat_row", listOf(0, 3), "FrameLayout")
        assertEquals("viewId=com.whatsapp:id/chat_row role=FrameLayout path=0.3", node.diagnosticNode())
        assertEquals("viewId=- role=- path=0.3", node.copy(
            viewId = "contains a private label",
            role = "contains a private label"
        ).diagnosticNode())
    }

    @Test fun floatingGuideChangesStateOnAWakeWordAndActualCommandAudio() {
        val levels = listOf(0.2f, 0.6f)
        fun state(phase: GuidePhase? = null, capture: GuideCapture? = null) =
            guidePresentation(true, true, "", capture, phase)

        assertEquals(GuideIndicator.IDLE, state(capture = GuideCapture(true, false, levels)).indicator)
        assertEquals(GuideWave("Waking up…", indicator = GuideIndicator.WAKING), state(GuidePhase.WAKING))
        assertEquals(GuideIndicator.SETUP, state(GuidePhase.LISTENING).indicator)
        assertEquals(GuideWave("Listening…", levels, GuideIndicator.LISTENING),
            state(GuidePhase.LISTENING, GuideCapture(false, false, levels)))
        assertEquals(GuideIndicator.NOTICE, state(GuidePhase.LISTENING, GuideCapture(false, true, levels)).indicator)
        assertEquals(GuideIndicator.THINKING, state(GuidePhase.THINKING).indicator)
        assertEquals(GuideIndicator.MOVING, state(GuidePhase.MOVING).indicator)
        assertEquals(GuideIndicator.SPEAKING, state(GuidePhase.SPEAKING).indicator)
        assertEquals(GuideIndicator.IDLE, state(capture = GuideCapture(true, false, levels)).indicator)
    }

    @Test fun waveformUsesOnlySamplesReadFromTheMicrophone() {
        val samples = shortArrayOf(0, 8192, Short.MIN_VALUE, Short.MAX_VALUE)
        assertEquals(listOf(0f, 0.5f, 1f), guideLevels(samples, 3))
        assertTrue(guideLevels(samples, 0).isEmpty())
        assertEquals(List(24) { 0f }, guideLevels(ShortArray(1600), 1600))
    }

    private val reading = ScreenReading(
        Screen("Settings", listOf("Connections"), emptyList(), Controls(7, 0, true), 1),
        listOf("Connections", "Bluetooth", "Sounds", "Notifications", "Display", "Wi-Fi", "Wi-Fi hotspot")
            .mapIndexed { index, label -> ControlTarget(label, null, listOf(index)) }
    )

    @Test fun findsControlsBeyondTheFirstFourAndRanksTheExactNameFirst() {
        val wifi = reading.targets[5]
        assertEquals(wifi, reading.spokenChoice("Go to Wi-Fi"))
        assertEquals(wifi, reading.rankedChoices("Take me to Wi-Fi").first())
        assertEquals(wifi, reading.resolve(wifi, reading.copy(screen = reading.screen.copy(seenAt = 2))))
        val duplicate = reading.copy(targets = reading.targets + wifi.copy(path = listOf(99)))
        assertNull(duplicate.spokenChoice("Open Wi-Fi"))
    }

    @Test fun appLaunchNamesAreResolvedFromInstalledLabels() {
        val chat = GuideAppTarget("WhatsApp", "chat.app", "Main")
        val business = GuideAppTarget("WhatsApp Business", "chat.work", "Main")
        val installed = listOf(chat, business)
        val name = checkNotNull(requestedAppName("Please open the Whats App app."))
        assertEquals(listOf(chat), explicitAppMatches(name, installed))
        assertEquals(listOf(chat), explicitAppMatches("the Whats App", installed))
        assertEquals(listOf(business), explicitAppMatches("WhatsApp Business", installed))
        assertTrue(explicitAppMatches("WhatsApp and send a message", installed).isEmpty())
        assertEquals(listOf(chat), mentionedApps("Take me into Whats App", installed))
        assertTrue(mentionedApps("Show me WhatsApplication", installed).isEmpty())
    }

    @Test fun whatsappSpokenAliasMatchesOnlyInAnAppCommand() {
        val whatsapp = GuideAppTarget("WhatsApp", "com.whatsapp", "Main")
        val literal = GuideAppTarget("What's Up", "example.whatsup", "Main")
        val command = "open what's up please"
        val name = checkNotNull(requestedAppName(command))
        assertEquals(listOf(whatsapp), mentionedApps(command, listOf(whatsapp)))
        assertEquals(listOf(whatsapp), explicitAppMatches(name, listOf(whatsapp)))
        assertEquals(listOf(literal), explicitAppMatches(name, listOf(whatsapp, literal)))
        assertTrue(mentionedApps("what's up", listOf(whatsapp)).isEmpty())
        assertTrue(explicitAppMatches("what's up and send a message", listOf(whatsapp)).isEmpty())
    }

    @Test fun wakeRequiresTheGemmaPhrase() {
        assertTrue(isGemmaWakeWord("Gemma"))
        assertFalse(isGemmaWakeWord("hey gemma"))
        assertFalse(isGemmaWakeWord("gem a"))
        assertFalse(isGemmaWakeWord("read my incoming message"))
        assertFalse(isGemmaWakeWord("how is gemma doing"))
    }

}
