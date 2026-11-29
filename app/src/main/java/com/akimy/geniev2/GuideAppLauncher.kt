package com.akimy.geniev2

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class GuideAppTarget(val label: String, val packageId: String, val activity: String)

private val appLaunchPhrase = Regex(
    "^(?:(?:please|can you|could you)\\s+)?(?:open|launch|start|switch to)\\s+(.+)$",
    RegexOption.IGNORE_CASE
)
private val nameSeparator = Regex("[^\\p{L}\\p{N}]+")

internal fun requestedAppName(command: String): String? =
    appLaunchPhrase.matchEntire(command.trim().trimEnd('.', '!', '?'))?.groupValues?.get(1)?.trim()

internal fun explicitAppMatches(name: String, targets: List<GuideAppTarget>): List<GuideAppTarget> {
    val words = name.lowercase().split(nameSeparator).filter(String::isNotEmpty)
    val core = if (words.lastOrNull() == "please") words.dropLast(1) else words
    val first = if (core.firstOrNull() == "the") 1 else 0
    val end = if (core.lastOrNull() == "app") core.lastIndex else core.size
    val names = listOf(words, core, core.drop(first), core.take(end), core.subList(first, end))
        .map { it.joinToString("") }.filter { it.isNotEmpty() }.distinct()
    val byName = targets.groupBy { appNameKey(it.label) }
    val matches = names.firstNotNullOfOrNull { byName[it] } ?: targets.filter {
        spokenAppAlias(it)?.let(names::contains) == true
    }
    return matches.distinctBy { it.packageId }
}

internal fun mentionedApps(command: String, targets: List<GuideAppTarget>): List<GuideAppTarget> {
    val words = command.lowercase().split(nameSeparator).filter(String::isNotEmpty)
    val names = targets.groupByTo(mutableMapOf<String, MutableList<GuideAppTarget>>()) { appNameKey(it.label) }
    if (requestedAppName(command) != null) {
        for (target in targets) {
            val alias = spokenAppAlias(target) ?: continue
            names.getOrPut(alias) { mutableListOf() }.add(target)
        }
    }
    val longestName = names.keys.maxOfOrNull { it.length } ?: return emptyList()
    val matches = linkedSetOf<GuideAppTarget>()
    for (start in words.indices) {
        val name = StringBuilder()
        for (end in start until words.size) {
            name.append(words[end])
            if (name.length > longestName) break
            names[name.toString()]?.let(matches::addAll)
        }
    }
    return matches.toList()
}

private fun appNameKey(name: String): String = name.lowercase().filter(Char::isLetterOrDigit)

// Speech recognizers can transcribe WhatsApp as "what's up".
private fun spokenAppAlias(target: GuideAppTarget): String? =
    "whatsup".takeIf { target.packageId == "com.whatsapp" }

internal class GuideAppLauncher(private val context: Context, private val canLaunch: () -> Boolean) {
    @Suppress("DEPRECATION")
    suspend fun candidates(command: String): List<GuideAppTarget> = withContext(Dispatchers.IO) {
        val manager = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val installed = manager.queryIntentActivities(launcher, 0).mapNotNull { result ->
            val activity = result.activityInfo ?: return@mapNotNull null
            if (!activity.exported || !activity.enabled || !activity.applicationInfo.enabled ||
                (activity.permission != null &&
                    context.checkSelfPermission(activity.permission) != PackageManager.PERMISSION_GRANTED)) {
                return@mapNotNull null
            }
            val label = result.loadLabel(manager).toString().trim().takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            GuideAppTarget(label, activity.packageName, activity.name)
        }
        mentionedApps(command, installed)
    }

    fun launch(target: GuideAppTarget): Boolean {
        if (!canLaunch()) return false
        val launch = Intent.makeMainActivity(ComponentName(target.packageId, target.activity))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try {
            context.startActivity(launch)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
