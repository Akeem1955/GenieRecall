package com.akimy.geniev2

/** A selection is valid only on the same application window and the same observed screen. */
internal data class ControlTarget(
    val label: String,
    val viewId: String?,
    val path: List<Int>,
    val role: String = "",
    val clickable: Boolean = true,
    val editable: Boolean = false,
    val bounds: GuideRect? = null,
    val checked: Boolean? = null,
    val selected: Boolean = false,
    val focused: Boolean = false
)

internal data class ScreenReading(
    val screen: Screen,
    val targets: List<ControlTarget>,
    val viewport: GuideViewport? = null,
    val recipientContext: List<RecipientAnchor> = emptyList()
) {
    fun choices(): List<ControlTarget> {
        return targets.groupBy { it.label.lowercase() to it.editable }.values.mapNotNull { it.singleOrNull() }
    }

    fun resolve(choice: ControlTarget, fresh: ScreenReading): ControlTarget? {
        if (choice !in choices()) return null
        val current = fresh.screen
        val sameSnapshot = screen.copy(seenAt = current.seenAt) == current
        val candidate = fresh.choices().singleOrNull { target ->
            target.copy(bounds = choice.bounds, focused = choice.focused) == choice
        } ?: return null
        if (sameSnapshot) return candidate
        val sameContext = choice.viewId != null && screen.packageId.isNotBlank() && screen.windowId >= 0 &&
            screen.packageId == current.packageId && screen.windowId == current.windowId &&
            screen.title == current.title && viewport == fresh.viewport
        if (!sameContext) return null
        if (screen.title != null && screen.title != screen.source) return candidate

        // Message previews and other body text can change while an untitled list stays in place.
        val unchangedTap = choice.clickable && !choice.editable && choice.bounds != null &&
            choice.bounds == candidate.bounds &&
            screen.copy(lines = current.lines, seenAt = current.seenAt) == current
        return candidate.takeIf { unchangedTap }
    }

    fun sameState(fresh: ScreenReading): Boolean =
        screen.copy(seenAt = fresh.screen.seenAt) == fresh.screen && targets == fresh.targets

    fun matchingControls(query: String): List<ControlTarget> {
        val phrase = query.trim().lowercase()
        val words = tokens(phrase)
        if (words.isEmpty()) return emptyList()
        return choices().mapNotNull { target ->
            val label = target.label.lowercase()
            val labelWords = tokens(label)
            val score = when {
                label == phrase -> 4
                label.contains(phrase) -> 3
                labelWords.containsAll(words) -> 2
                (labelWords + tokens(target.role.lowercase())).containsAll(words) -> 1
                else -> 0
            }
            target.takeIf { score > 0 }?.let { it to score }
        }.sortedByDescending { it.second }.map { it.first }
    }

    fun spokenChoice(words: String): ControlTarget? {
        val command = words.trim().trimEnd('.', '!', '?').trim()
        val label = navigationTarget(command)
        return choices().singleOrNull {
            it.label.equals(command, true) || it.label.equals(label, true)
        }
    }

    fun rankedChoices(request: String): List<ControlTarget> {
        val query = navigationTarget(request) ?: request
        val words = tokens(query)
        return choices().sortedByDescending { target ->
            if (target.label.equals(query, true)) Int.MAX_VALUE
            else tokens(target.label).count { it in words }
        }
    }

    private fun tokens(value: String): Set<String> =
        value.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 }.toSet()
}

private val navigationVerb = Regex(
    "^(?:please\\s+)?(?:open|activate|tap|select|click|go to|take me to|move to)\\s+(.+)$",
    RegexOption.IGNORE_CASE
)

internal fun navigationTarget(command: String): String? =
    navigationVerb.matchEntire(command.trim().trimEnd('.', '!', '?'))?.groupValues?.get(1)?.trim()

internal fun Screen.orientation(previous: Screen?): String {
    val location = listOfNotNull(source, title?.takeUnless { it == source }).joinToString(" · ")
    val change = when {
        previous == null -> null
        previous.packageId != packageId -> "Switched from ${previous.source}."
        previous.title != title && title != null -> "This screen has opened."
        previous.controls.fields < controls.fields -> "A text field has appeared."
        else -> (actions - previous.actions.toSet()).take(2).takeIf { it.isNotEmpty() }
            ?.let { "Now available: ${it.joinToString()}." }
    }
    return listOfNotNull(location, change, actions.takeIf { it.isNotEmpty() }
        ?.let { "Available actions: ${it.joinToString()}." } ?: controls.description()).joinToString("\n")
}
