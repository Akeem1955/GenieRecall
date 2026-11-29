package com.akimy.geniev2

import org.junit.Assert.*
import org.junit.Test

class ScreenOrientationTest {
    private val search = ControlTarget("Search", "id/search", listOf(0, 2))
    private val screen = Screen("Chat", listOf("Chats", "Search"), listOf("Search"),
        Controls(1, 0, false), 100, "com.chat", 7, "Chats")
    private val reading = ScreenReading(screen, listOf(search))

    @Test fun credentialLabelsSuppressScreensEvenWhenTheCodeIsInAnotherNode() {
        assertTrue(CredentialFilter.excludes("Your verification code is 184532"))
        assertTrue(CredentialFilter.excludes("ONE-TIME PASSCODE"))
        assertTrue(CredentialFilter.excludes("OTP"))
        assertFalse(CredentialFilter.excludes("The event starts at 14:30"))
        assertFalse(CredentialFilter.excludes(null))
    }

    @Test fun voiceRequiresOneUnambiguousVisibleControl() {
        assertEquals(search, reading.spokenChoice("Open Search."))
        assertNull(reading.spokenChoice("send message"))
        val other = search.copy(label = "Open Search", path = listOf(2))
        assertNull(reading.copy(targets = listOf(search, other)).spokenChoice("Open Search"))
    }

    @Test fun controlSearchRanksExactLabelsAndUsesRolesAcrossApps() {
        val toggle = ControlTarget("Reader mode", "web:id/setting", listOf(1), role = "Switch", checked = true)
        val related = toggle.copy(label = "More reader mode options", path = listOf(2), role = "Button", checked = null)
        val browser = reading.copy(screen = screen.copy(source = "Browser", packageId = "example.browser"),
            targets = listOf(related, toggle))
        assertEquals(listOf(toggle, related), browser.matchingControls("reader mode"))
        assertEquals(listOf(toggle), browser.matchingControls("reader mode switch"))
        assertTrue(browser.matchingControls("Wi-Fi").isEmpty())
        assertEquals(listOf(search), reading.matchingControls("Search"))
    }

    @Test fun activationRequiresSameScreenAndUniqueCurrentTarget() {
        assertEquals(search, reading.resolve(search, reading.copy(screen = screen.copy(seenAt = 122))))
        for (changed in listOf(screen.copy(windowId = 8), screen.copy(packageId = "different"),
            screen.copy(title = "Payment"))) {
            assertNull(reading.resolve(search, reading.copy(screen = changed)))
        }
        assertNull(reading.resolve(search, reading.copy(targets = listOf(search.copy(path = listOf(1))))))
        assertNull(reading.resolve(search, reading.copy(targets = listOf(search.copy(viewId = "id/other")))))
        val ambiguous = reading.copy(targets = listOf(search, search.copy(label = "SEARCH", path = listOf(3))))
        assertTrue(ambiguous.choices().isEmpty())
        assertNull(reading.resolve(search, ambiguous))
        assertNull(ambiguous.resolve(search, reading))
    }

    @Test fun statusUpdatesKeepExactControlsValidOnlyWhenScreenIdentityIsKnown() {
        val updated = reading.copy(screen = screen.copy(lines = listOf("New message"), controls = Controls(2, 0, false)))
        assertEquals(search, reading.resolve(search, updated))
        val untitled = reading.copy(screen = screen.copy(title = null))
        assertNull(untitled.resolve(search, updated.copy(screen = updated.screen.copy(title = null))))
        val unnamedNode = search.copy(viewId = null)
        assertNull(reading.copy(targets = listOf(unnamedNode))
            .resolve(unnamedNode, updated.copy(targets = listOf(unnamedNode))))
    }

    @Test fun untitledListCanTapTheSameControlWhenOnlyPreviewTextChanges() {
        val bounds = GuideRect(10, 100, 350, 150)
        val row = ControlTarget("Anu", "chat:id/row", listOf(0, 2), role = "LinearLayout", bounds = bounds)
        val list = reading.copy(screen = screen.copy(title = null, actions = listOf("Anu")), targets = listOf(row))
        val updated = list.copy(screen = list.screen.copy(lines = listOf("New message preview"), seenAt = 122))
        assertEquals(row, list.resolve(row, updated))
        assertNull(list.resolve(row, updated.copy(targets = listOf(row.copy(bounds = bounds.translate(0, 50))))))
        assertNull(list.resolve(row, updated.copy(targets = listOf(row.copy(label = "Different contact")))))
        assertNull(list.resolve(row, updated.copy(screen = updated.screen.copy(actions = listOf("Updates")))))
        assertNull(list.resolve(row, updated.copy(screen = updated.screen.copy(windowId = 8))))
        val editable = row.copy(editable = true)
        assertNull(list.copy(targets = listOf(editable)).resolve(editable, updated.copy(targets = listOf(editable))))
    }

    @Test fun guideDescribesWhereAndWhatChangedWithoutReadingMessages() {
        val opened = screen.copy(title = "Search", lines = listOf("Private message"), controls = Controls(1, 1, false))
        val text = opened.orientation(screen)
        assertTrue(text.contains("Chat · Search"))
        assertTrue(text.contains("opened"))
        assertFalse(text.contains("Private message"))
        assertTrue(screen.orientation(screen.copy(packageId = "calendar", source = "Calendar")).contains("from Calendar"))
    }

    @Test fun erasureInvalidatesSelectionsEvenIfAnotherSessionHasAlreadyStarted() {
        val memory = SessionMemory()
        memory.startLive()
        val first = memory.generation
        memory.end()
        memory.startLive()
        assertNotEquals(first, memory.generation)
    }
}
