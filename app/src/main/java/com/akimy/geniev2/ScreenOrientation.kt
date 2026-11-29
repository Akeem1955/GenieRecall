package com.akimy.geniev2

/** A control's identity is checked against the active window before an action. */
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
    val focused: Boolean = false,
    val labels: List<String> = emptyList(),
    val focusable: Boolean = false,
    val longClickable: Boolean = false
)

internal data class ScreenReading(
    val screen: Screen,
    val targets: List<ControlTarget>,
    val viewport: GuideViewport? = null,
    val recipientContext: List<RecipientAnchor> = emptyList(),
    val visualTargets: List<ControlTarget> = targets
) {
    fun choices(): List<ControlTarget> {
        return targets.groupBy { it.label.lowercase() to it.editable }.values.mapNotNull { it.singleOrNull() }
    }

    fun resolve(choice: ControlTarget, fresh: ScreenReading, fromScreenshot: Boolean = false): ControlTarget? {
        if (!sameWindow(fresh)) return null
        val offered = if (fromScreenshot) visualTargets else targets
        val current = if (fromScreenshot) fresh.visualTargets else fresh.targets
        if (choice !in offered || (fromScreenshot && choice.label.isBlank() && !sameState(fresh))) return null
        if (!fromScreenshot && !choice.editable &&
            (clickMatches(choice.label, includeLongPress = choice.longClickable).size != 1 ||
                fresh.clickMatches(choice.label, includeLongPress = choice.longClickable).size != 1)) return null
        return current.singleOrNull { it.copy(focused = choice.focused, focusable = choice.focusable) == choice }
    }

    fun sameState(fresh: ScreenReading): Boolean =
        screen.copy(seenAt = fresh.screen.seenAt) == fresh.screen && targets == fresh.targets

    fun sameWindow(fresh: ScreenReading): Boolean = screen.packageId == fresh.screen.packageId &&
        screen.windowId == fresh.screen.windowId && screen.title == fresh.screen.title && viewport == fresh.viewport

    fun clickMatches(
        query: String, displayLabel: (String) -> String = { it }, includeLongPress: Boolean = false
    ): List<ControlTarget> {
        if (query.isBlank()) return emptyList()
        val named = targets.filter { it.clickable || (it.editable && it.focusable) || (includeLongPress && it.longClickable) }
        fun ControlTarget.names() = (listOf(label) + labels).asSequence().map(displayLabel).filter(String::isNotBlank)
        val exact = named.filter { target -> target.names().any { it.equals(query, ignoreCase = true) } }
        return exact.ifEmpty {
            named.filter { target -> target.names().any { it.contains(query, ignoreCase = true) } }
        }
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
