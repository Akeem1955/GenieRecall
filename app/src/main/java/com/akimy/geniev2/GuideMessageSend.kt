package com.akimy.geniev2

internal data class RecipientAnchor(val label: String, val viewId: String?, val path: List<Int>)

internal class PreparedMessage(
    val app: String,
    val packageId: String,
    val windowId: Int,
    val viewport: GuideViewport?,
    val recipient: RecipientAnchor,
    val editor: ControlTarget,
    val send: ControlTarget,
    val text: String
) {
    fun matches(other: PreparedMessage): Boolean =
        packageId == other.packageId && windowId == other.windowId && viewport == other.viewport &&
            recipient == other.recipient && editor.copy(focused = false) == other.editor.copy(focused = false) &&
            send.copy(focused = false) == other.send.copy(focused = false) && text == other.text
}

internal sealed interface MessageAction {
    val recipient: String

    data class Prepare(override val recipient: String) : MessageAction
    data class Send(val message: PreparedMessage) : MessageAction {
        override val recipient get() = message.recipient.label
    }
    data class Verify(val message: PreparedMessage) : MessageAction {
        override val recipient get() = message.recipient.label
    }
}

internal fun ControlTarget.isSendControl(): Boolean =
    clickable && !editable && label.trim().lowercase() in setOf("send", "send message")

internal fun isSendConfirmation(text: String): Boolean =
    wordsForReadback(text) == "confirm send"

internal fun confirmsReadback(message: PreparedMessage, transcript: String): Boolean {
    val spoken = " ${wordsForReadback(transcript)} "
    val recipient = wordsForReadback(message.recipient.label)
    val draft = wordsForReadback(message.text)
    if (recipient.isEmpty() || draft.isEmpty()) return false
    val nameStart = spoken.indexOf(" $recipient ")
    if (nameStart < 0) return false
    val textStart = spoken.indexOf(" $draft ", nameStart + recipient.length + 1)
    if (textStart < 0) return false
    return spoken.indexOf(" confirm send ", textStart + draft.length + 1) >= 0
}

private fun wordsForReadback(text: String): String = text.lowercase().replace(Regex("[’']"), "")
    .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
