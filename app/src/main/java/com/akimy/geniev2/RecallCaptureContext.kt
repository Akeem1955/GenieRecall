package com.akimy.geniev2

internal enum class RecallNodeRole { CONVERSATION, MESSAGE, SENDER, TIME }
internal data class RecallNode(val path: List<Int>, val role: RecallNodeRole, val text: String)

internal fun recallNode(id: String?, path: List<Int>, text: CharSequence?, inScrollable: Boolean): RecallNode? {
    val value = text?.toString()?.trim()?.takeIf(String::isNotBlank) ?: return null
    val role = when (id?.substringAfterLast('/')) {
        "conversation_contact_name", "conversation_title", "chat_title", "thread_title", "room_title" ->
            RecallNodeRole.CONVERSATION.takeUnless { inScrollable }
        "message_text", "message_body", "chat_message_text", "message_content" -> RecallNodeRole.MESSAGE
        "name_in_group", "sender_name", "message_sender", "author_name" -> RecallNodeRole.SENDER
        "message_time", "message_timestamp", "chat_message_time", "date" -> RecallNodeRole.TIME
        else -> null
    } ?: return null
    return RecallNode(path, role, value.take(if (role == RecallNodeRole.MESSAGE) 4_000 else 120))
}

internal fun groupRecallMessages(nodes: List<RecallNode>): Pair<String?, List<CapturedMessage>> {
    val conversation = nodes.filter { it.role == RecallNodeRole.CONVERSATION }.map { it.text }.distinct().singleOrNull()
    val texts = nodes.filter { it.role == RecallNodeRole.MESSAGE }
    val groups = mutableMapOf<List<Int>, MutableList<RecallNode>>()
    for (node in nodes) for (depth in maxOf(1, node.path.size - 4) until node.path.size) {
        groups.getOrPut(node.path.take(depth)) { mutableListOf() }.add(node)
    }
    val messages = texts.map { node ->
        var sender: String? = null
        var time: String? = null
        for (depth in node.path.size - 1 downTo maxOf(1, node.path.size - 4)) {
            val siblings = groups[node.path.take(depth)].orEmpty()
            if (siblings.count { it.role == RecallNodeRole.MESSAGE } != 1) break
            sender = sender ?: siblings.filter { it.role == RecallNodeRole.SENDER }.map { it.text }.distinct().singleOrNull()
            time = time ?: siblings.filter { it.role == RecallNodeRole.TIME }.map { it.text }.distinct().singleOrNull()
            if (sender != null && time != null) break
        }
        CapturedMessage(node.text, sender, time)
    }
    return conversation to messages
}
