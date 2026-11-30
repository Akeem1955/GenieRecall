package com.akimy.geniev2

import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo

internal enum class TextEditMode { DRAFT, APPEND, REPLACE }

internal data class Selection(
    val reading: ScreenReading,
    val target: ControlTarget,
    val text: String? = null,
    val textMode: TextEditMode = TextEditMode.DRAFT,
    val fromScreenshot: Boolean = false
) {
    val tool get() = when {
        fromScreenshot -> "click_element_by_id"
        text == null -> "click"
        else -> "type_text"
    }
}

internal enum class SelectionResult { APPLIED, SCREEN_CHANGED, UNAVAILABLE, EXISTING_TEXT, TEXT_TOO_LONG, UNVERIFIED }

internal data class ScanResult(
    val reading: ScreenReading, val outcome: SelectionResult, val message: PreparedMessage? = null
) {
    val activated get() = outcome == SelectionResult.APPLIED
}

internal enum class ScrollDirection { FORWARD, BACKWARD }

/** Node handles live only for this synchronous scan. Long-lived state holds values. */
@Suppress("DEPRECATION")
internal fun inspectTree(
    root: AccessibilityNodeInfo,
    source: String,
    selection: Selection? = null,
    scroll: Pair<ScreenReading, ScrollDirection>? = null,
    viewport: GuideViewport? = null,
    includeEmptyScreen: Boolean = false,
    messageAction: MessageAction? = null
): ScanResult? {
    val pkg = root.packageName?.toString() ?: return null
    val lines = linkedSetOf<String>()
    var textRemaining = MAX_SCREEN_TEXT_CHARS
    val labels = linkedMapOf<List<Int>, MutableSet<String>>()
    val controls = mutableMapOf<List<Int>, ControlTarget>()
    var nodes = 0
    var fields = 0
    var buttons = 0
    var scrollable = false
    var pane: String? = null
    var heading: String? = null
    var selectedNode: AccessibilityNodeInfo? = null
    var sendNode: AccessibilityNodeInfo? = null
    var editorNode: AccessibilityNodeInfo? = null
    val recipientContext = mutableListOf<RecipientAnchor>()
    val messageTexts = mutableMapOf<List<Int>, String>()
    val recallNodes = mutableListOf<RecallNode>()
    val scrollNodes = mutableListOf<AccessibilityNodeInfo>()
    val scrollAction = when (scroll?.second) {
        ScrollDirection.FORWARD -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        ScrollDirection.BACKWARD -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        null -> null
    }

    fun captureControl(
        node: AccessibilityNodeInfo, path: List<Int>, label: String?, clickable: Boolean = true, editable: Boolean = false
    ) {
        if (clickable) buttons++
        val role = node.className?.toString()?.substringAfterLast('.').orEmpty()
        controls[path] = ControlTarget(
            label.orEmpty(), node.viewIdResourceName, path, role, clickable, editable, node.screenBounds(),
            checked = node.isChecked.takeIf { node.isCheckable }, selected = node.isSelected,
            focused = node.isFocused,
            focusable = node.isFocusable && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_FOCUS },
            longClickable = node.isLongClickable
        )
        labels[path] = linkedSetOf<String>().apply { if (label != null) add(label) }
        if (selection?.target?.path == path) selectedNode = AccessibilityNodeInfo.obtain(node)
        if (messageAction is MessageAction.Send) {
            if (messageAction.message.send.path == path) sendNode = AccessibilityNodeInfo.obtain(node)
            if (messageAction.message.editor.path == path) editorNode = AccessibilityNodeInfo.obtain(node)
        }
    }

    fun rejectTree(reason: String): Boolean {
        if (selection != null) guideDebug { "${selection.tool} native tree rejected: $reason" }
        return false
    }

    fun recordText(vararg values: CharSequence?) {
        for (value in values) {
            if (textRemaining == 0) return
            val text = value?.toString()?.trim()?.take(textRemaining) ?: continue
            if (text.isNotBlank() && lines.add(text)) textRemaining -= text.length
        }
    }

    fun visit(node: AccessibilityNodeInfo, path: List<Int>, owner: List<Int>?, inScrollable: Boolean): Boolean {
        if (++nodes > MAX_SCREEN_NODES) return rejectTree("node limit reached")
        if (!node.isVisibleToUser || node.packageName?.toString() != pkg) return true
        if (node.isProtected()) {
            return rejectTree("protected accessibility node")
        }
        if (CredentialFilter.excludes(node.contentDescription) || CredentialFilter.excludes(node.paneTitle) ||
            CredentialFilter.excludes(node.hintText)) return rejectTree("credential filter")
        if (node.isEditable) {
            fields++
            // Keep the field name and skip any user-entered value.
            val hint = (node.hintText ?: node.contentDescription.takeIf {
                node.isShowingHintText || node.text.isNullOrEmpty()
            })?.toString()?.trim()?.take(80)?.ifBlank { null }
            recordText(node.hintText, node.contentDescription.takeIf { node.isShowingHintText || node.text.isNullOrEmpty() },
                node.paneTitle)
            if (node.isEnabled) {
                val actions = node.actionList
                val clickable = actions.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
                val editable = actions.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
                if (editable || (clickable && hint != null)) {
                    captureControl(node, path, hint ?: "Text field", clickable, editable)
                }
                if (editable && messageAction != null) {
                    messageTexts[path] = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
                }
            }
            return true
        }
        if (CredentialFilter.excludes(node.text)) return rejectTree("credential filter")
        recallNode(node.viewIdResourceName, path, node.text, inScrollable)?.let(recallNodes::add)
        val label = sequenceOf(node.contentDescription, node.text)
            .mapNotNull { it?.take(240)?.toString()?.trim() }.firstOrNull { it.isNotEmpty() }
        val headerBounds = viewport?.bounds
        val nodeBounds = node.screenBounds()
        val inHeader = headerBounds != null && nodeBounds != null &&
            nodeBounds.top >= headerBounds.top &&
            nodeBounds.bottom <= headerBounds.top + (104 * viewport.density).toInt()
        if (!inScrollable && !node.isScrollable && (node.isHeading || inHeader || node.paneTitle != null)) {
            sequenceOf(node.paneTitle, node.text, node.contentDescription)
                .mapNotNull { it?.toString()?.trim()?.takeIf { text -> text.length in 1..80 && !text.equals(source, true) } }
                .distinct().forEach { recipientContext += RecipientAnchor(it, node.viewIdResourceName, path) }
        }
        recordText(node.text, node.hintText, node.contentDescription, node.paneTitle)
        if (pane == null) pane = node.paneTitle?.take(100)?.toString()?.trim()?.ifBlank { null }
        if (heading == null && node.isHeading) heading = label?.take(100)
        scrollable = scrollable || node.isScrollable
        if (scrollAction != null && node.isEnabled && node.isScrollable && node.actionList.any { it.id == scrollAction }) {
            scrollNodes += AccessibilityNodeInfo.obtain(node)
        }
        var childOwner = owner
        if (node.isClickable || node.isLongClickable) {
            childOwner = null
            val actions = node.actionList
            val clickable = actions.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
            if (node.isEnabled && (clickable || actions.any { it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK })) {
                captureControl(node, path, label, clickable = clickable)
                childOwner = path
            }
        } else if (owner != null && label != null) {
            labels.getValue(owner).add(label)
        }
        if (node.childCount > MAX_SCREEN_NODES - nodes) return rejectTree("node limit reached")
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            try {
                if (!visit(child, path + index, childOwner, inScrollable || node.isScrollable)) return false
            } finally {
                child.recycle()
            }
        }
        return true
    }

    try {
        if (!visit(root, emptyList(), null, false)) return null
        val discovered = labels.map { (path, words) ->
            val control = controls.getValue(path)
            val label = control.label.ifBlank { words.firstOrNull().orEmpty() }.take(80)
            control.copy(label = label, labels = words.map { it.take(80) })
        }
        val targets = discovered.filter { it.label.isNotBlank() }
        val (conversation, messages) = groupRecallMessages(recallNodes)
        val snapshot = Screen(source, lines.toList(), targets.filter { it.clickable }.map { it.label }.distinct().take(4),
            Controls(buttons, fields, scrollable), System.currentTimeMillis(), pkg, root.windowId, pane ?: heading,
            conversation, messages)
        if (!includeEmptyScreen && snapshot.lines.isEmpty() && snapshot.title == null && buttons + fields == 0 && !scrollable) {
            rejectTree("active app window exposes no readable nodes")
            return null
        }
        val reading = ScreenReading(snapshot, targets, viewport, recipientContext.distinctBy { it.label.lowercase() },
            discovered.filter { it.clickable && it.bounds != null })
        if (messageAction != null) {
            return handleMessageAction(messageAction, reading, messageTexts, sendNode, editorNode)
        }
        val outcome = when {
            selection != null -> applySelection(selection, reading, selectedNode)
            scroll != null && scrollAction != null && scroll.first.sameState(reading) &&
                primaryScrollable(scrollNodes)?.performAction(scrollAction) == true -> SelectionResult.APPLIED
            else -> SelectionResult.UNAVAILABLE
        }
        return ScanResult(reading, outcome)
    } finally {
        selectedNode?.recycle()
        sendNode?.recycle()
        editorNode?.recycle()
        scrollNodes.forEach { it.recycle() }
    }
}

private fun handleMessageAction(
    action: MessageAction,
    current: ScreenReading,
    drafts: Map<List<Int>, String>,
    sendNode: AccessibilityNodeInfo?,
    editorNode: AccessibilityNodeInfo?
): ScanResult {
    val missing = ScanResult(current, SelectionResult.UNAVAILABLE)
    fun unavailable(reason: String): ScanResult {
        if (action !is MessageAction.Verify) guideDebug { "send_message blocked: $reason" }
        return missing
    }
    val recipient = current.recipientContext.singleOrNull { it.label.equals(action.recipient.trim(), ignoreCase = true) }
        ?: return unavailable("recipient header did not match")
    val editor = current.choices().singleOrNull { it.editable } ?: return unavailable("no unique draft editor")
    val text = drafts[editor.path] ?: return unavailable("draft text unavailable")
    if (action is MessageAction.Verify) {
        val previous = action.message
        val cleared = current.screen.packageId == previous.packageId && current.screen.windowId == previous.windowId &&
            recipient == previous.recipient && editor.path == previous.editor.path &&
            editor.viewId == previous.editor.viewId && !text.hasVisibleDraft()
        return ScanResult(current, if (cleared) SelectionResult.APPLIED else SelectionResult.UNVERIFIED)
    }
    val send = current.choices().singleOrNull { it.isSendControl() } ?: return unavailable("no unique Send control")
    if (!text.hasVisibleDraft()) return unavailable("draft is empty")
    val draft = PreparedMessage(current.screen.source, current.screen.packageId, current.screen.windowId,
        current.viewport, recipient, editor, send, text)
    if (action is MessageAction.Prepare) return ScanResult(current, SelectionResult.APPLIED, draft)
    if (action !is MessageAction.Send || !action.message.matches(draft)) return unavailable("draft or recipient changed")
    if (editorNode == null || !editorNode.refresh() || editorNode.isProtected() || editorNode.isShowingHintText ||
        editorNode.text?.toString() != text || sendNode == null || !sendNode.refresh() ||
        sendNode.isProtected() || !sendNode.isEnabled || !sendNode.isVisibleToUser ||
        sendNode.actionList.none { it.id == AccessibilityNodeInfo.ACTION_CLICK } ||
        sequenceOf(sendNode.contentDescription, sendNode.text).mapNotNull { it?.toString()?.trim() }
            .firstOrNull { it.isNotEmpty() } != send.label) return unavailable("editor or Send control changed during refresh")
    guideDebug { "send_message calling Android ACTION_CLICK, ${send.diagnosticNode()}" }
    val accepted = sendNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    guideDebug { "send_message Android ACTION_CLICK accepted=$accepted" }
    return ScanResult(current, if (accepted) SelectionResult.APPLIED else SelectionResult.UNAVAILABLE)
}

private fun AccessibilityNodeInfo.screenBounds(): GuideRect? {
    val rect = Rect().also(::getBoundsInScreen)
    return GuideRect(rect.left, rect.top, rect.right, rect.bottom).takeUnless { it.isEmpty }
}

private fun primaryScrollable(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
    nodes.singleOrNull()?.let { return it }
    val focused = nodes.filter { it.isAccessibilityFocused || it.isFocused }
    focused.singleOrNull()?.let { return it }
    val bySize = nodes.mapNotNull { node -> node.screenBounds()?.let { node to it.area } }
        .sortedByDescending { it.second }
    val largest = bySize.firstOrNull() ?: return null
    val next = bySize.getOrNull(1) ?: return largest.first
    return largest.first.takeIf { largest.second > next.second * 2 }
}

private fun applySelection(
    selection: Selection, fresh: ScreenReading, node: AccessibilityNodeInfo?
): SelectionResult {
    val expected = selection.target
    val current = selection.reading.resolve(expected, fresh, selection.fromScreenshot)
    if (current == null) {
        guideDebug { "${selection.tool} rejected a changed window or target, ${expected.diagnosticNode()}" }
        return SelectionResult.SCREEN_CHANGED
    }
    if (node == null || !node.refresh() || !node.isEnabled || !node.isVisibleToUser || node.isProtected() ||
        node.screenBounds() != current.bounds) return SelectionResult.UNAVAILABLE
    val text = selection.text
    if (text != null) {
        if (!node.isFocused) return SelectionResult.SCREEN_CHANGED
        return writeText(current, node, text, selection.textMode)
    }
    if (current.editable && node.isFocused) return SelectionResult.APPLIED
    val action = when {
        current.editable && current.focusable -> AccessibilityNodeInfo.ACTION_FOCUS
        current.clickable -> AccessibilityNodeInfo.ACTION_CLICK
        else -> return SelectionResult.UNAVAILABLE
    }
    guideDebug { "${selection.tool} calling Android action=$action, ${current.diagnosticNode()}" }
    val accepted = node.performAction(action)
    guideDebug { "${selection.tool} Android action accepted=$accepted" }
    return if (accepted) SelectionResult.APPLIED else SelectionResult.UNAVAILABLE
}

private fun writeText(
    target: ControlTarget, node: AccessibilityNodeInfo, text: String, mode: TextEditMode
): SelectionResult {
    if (!target.editable || text.isBlank() || !node.refresh() || !node.isVisibleToUser ||
        !node.isEditable || !node.isEnabled || node.isProtected() ||
        node.actionList.none { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }) {
        return SelectionResult.UNAVAILABLE
    }
    val existing = node.text?.toString().orEmpty()
    val hasDraft = !node.isShowingHintText && existing.hasVisibleDraft()
    if (mode == TextEditMode.DRAFT && hasDraft && existing != text) {
        guideDebug {
            "type_text occupied field, hintAvailable=${!node.hintText.isNullOrEmpty()} " +
                "valueMatchesHint=${node.hintText?.toString() == existing} focused=${node.isFocused}"
        }
        return SelectionResult.EXISTING_TEXT
    }
    val updated = if (mode == TextEditMode.APPEND && hasDraft) existing + text else text
    if (hasDraft && existing == updated) return SelectionResult.APPLIED
    val maxLength = node.maxTextLength
    if (maxLength >= 0 && updated.length > maxLength) return SelectionResult.TEXT_TOO_LONG
    val arguments = Bundle().apply {
        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
    }
    guideDebug { "type_text calling Android ACTION_SET_TEXT, ${target.diagnosticNode()}" }
    val accepted = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    guideDebug { "type_text Android ACTION_SET_TEXT accepted=$accepted" }
    if (!accepted) return SelectionResult.UNAVAILABLE
    // Verify locally. The existing value and the supplied draft never enter the screen summary.
    return if (node.refresh() && !node.isShowingHintText && node.text?.toString() == updated) {
        SelectionResult.APPLIED
    } else SelectionResult.UNVERIFIED
}

private fun AccessibilityNodeInfo.isProtected(): Boolean =
    isPassword || (Build.VERSION.SDK_INT >= 34 && isAccessibilityDataSensitive)

private fun String.hasVisibleDraft(): Boolean = any {
    !it.isWhitespace() && !it.isISOControl() && Character.getType(it) != Character.FORMAT.toInt()
}

private const val MAX_SCREEN_NODES = 640
private const val MAX_SCREEN_TEXT_CHARS = 64_000
