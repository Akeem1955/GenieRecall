package com.akimy.geniev2

import org.junit.Assert.*
import org.junit.Test

class GuideMessageSendTest {
    private val editor = ControlTarget("Message", "fixture:id/entry", listOf(1), editable = true)
    private val send = ControlTarget("Send", "fixture:id/send", listOf(2))
    private val recipient = RecipientAnchor("Anu Work", "fixture:id/title", listOf(0))

    private fun message(
        recipient: RecipientAnchor = this.recipient, text: String = "I'll be late.", window: Int = 7
    ) = PreparedMessage("Fixture", "example.fixture", window, null, recipient, editor, send, text)

    @Test fun confirmationMustBeTheCompleteSpokenPhrase() {
        assertTrue(isSendConfirmation("Confirm send."))
        for (phrase in listOf("yes", "cancel", "send it", "do not confirm send", "confirm send but wait")) {
            assertFalse(phrase, isSendConfirmation(phrase))
        }
    }

    @Test fun readbackRequiresTheRecipientAndExactDraftBeforeConfirmation() {
        val prepared = message()
        assertTrue(confirmsReadback(prepared, "To Anu Work. I’ll be late. Say confirm send or cancel."))
        assertFalse(confirmsReadback(prepared, "To Anu. I’ll be late. Say confirm send or cancel."))
        assertFalse(confirmsReadback(prepared, "To Anu Work. Say confirm send or cancel."))
        assertFalse(confirmsReadback(prepared, "To Anu Work. I’ll be late."))
        assertFalse(confirmsReadback(prepared, "Confirm send. To Anu Work. I’ll be late."))
    }

    @Test fun approvedDraftCannotBeTransferredToAnotherRecipientOrWindow() {
        val prepared = message()
        assertTrue(prepared.matches(message()))
        assertFalse(prepared.matches(message(recipient = recipient.copy(label = "Anu"))))
        assertFalse(prepared.matches(message(recipient = recipient.copy(path = listOf(9)))))
        assertFalse(prepared.matches(message(text = "I'll be on time.")))
        assertFalse(prepared.matches(message(window = 8)))
    }
}
