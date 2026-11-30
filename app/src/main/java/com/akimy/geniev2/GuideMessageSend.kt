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
