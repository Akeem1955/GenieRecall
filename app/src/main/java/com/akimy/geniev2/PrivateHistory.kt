package com.akimy.geniev2

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

internal class PrivateHistory(private val context: Context) {
    private val preferences = context.getSharedPreferences("history-settings", Context.MODE_PRIVATE)
    private val vault = HistoryVault(context)
    private val encoder = SentenceEncoder(context)
    private val dispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val discarded = ConcurrentHashMap.newKeySet<String>().apply {
        addAll(preferences.getStringSet("erased-sessions", emptySet()).orEmpty())
    }
    private val recentlyStored = LinkedHashSet<Pair<String, String>>()
    private var maintenanceAt = 0L
    val enabled = MutableStateFlow(preferences.getBoolean("enabled", false))
    val error = MutableStateFlow<String?>(null)
    @Volatile private var epoch = 0L

    init {
        if (enabled.value) HistoryMaintenance.schedule(context)
        background { purge(); maintain() }
    }

    fun setEnabled(value: Boolean) {
        if (value == enabled.value) return
        enabled.value = value
        if (!value) {
            epoch++
            preferences.edit().putBoolean("enabled", false).putBoolean("erase-history", true).commit()
            background { purge() }
        } else {
            preferences.edit().putBoolean("enabled", true).apply()
            HistoryMaintenance.schedule(context)
        }
    }

    fun append(session: String, observations: List<Observation>) {
        if (!enabled.value || observations.isEmpty()) return
        val started = epoch
        background {
            if (!enabled.value || started != epoch || session in discarded) return@background
            val candidates = observations.filter {
                it.text.isNotBlank() && !CredentialFilter.excludes(it.text)
            }.distinctBy { it.sourceId to it.text }.filter {
                session to (dayOf(it.time).toString() + "\n" + it.sourceId + "\n" + it.text) !in recentlyStored
            }
            val encoded = candidates.map { observation ->
                val text = EvidencePrivacy().redact(observation.text)
                IndexedObservation(observation, text.takeIf(String::isNotBlank)?.let(encoder::embed))
            }
            if (started == epoch && session !in discarded && encoded.isNotEmpty()) {
                vault.append(session, encoded)
                for (item in candidates) recentlyStored += session to (dayOf(item.time).toString() + "\n" + item.sourceId + "\n" + item.text)
                while (recentlyStored.size > 5000) recentlyStored.remove(recentlyStored.first())
            }
            maintain()
        }
    }

    fun erase(session: String) {
        discarded += session
        persistErasedSessions()
        background { purge() }
    }

    suspend fun search(question: String, active: List<Observation>): List<Evidence> = withContext(dispatcher) {
        val cutoff = System.currentTimeMillis() - RETENTION_MS
        purge()
        val readEpoch = epoch
        val stored = if (enabled.value) vault.evidence(cutoff) else emptyList()
        val indexed = (stored + active.filter { it.time >= cutoff }.map { IndexedObservation(it, null) })
            .distinctBy { it.observation.sourceId to it.observation.text }
        val activeVectors = active.asReversed().take(120).toHashSet()
        val safeQuestion = EvidencePrivacy().redact(question)
        val vector = safeQuestion.takeIf(String::isNotBlank)?.let(encoder::embed)
        val query = RecallIndex.tokens(question)
        val ranked = indexed.map { entry ->
            val observation = entry.observation
            val lexical = RecallIndex.tokens(observation.text).intersect(query).size.toDouble()
            val embedded = entry.vector ?: if (vector != null && observation in activeVectors) {
                EvidencePrivacy().redact(observation.text).takeIf(String::isNotBlank)?.let(encoder::embed)
            } else null
            val semantic = similarity(vector, embedded)
            observation to (lexical + if (semantic >= 0.44) semantic else 0.0)
        }.filter { it.second > 0 }.sortedWith(compareByDescending<Pair<Observation, Double>> { it.second }
            .thenByDescending { it.first.time }).take(6).map { it.first }
        val graph = SessionGraph(indexed.map { it.observation }).related(question, ranked)
        if (readEpoch != epoch) emptyList()
        else (graph + ranked).distinct().take(8).map { Evidence(it.source, it.text, it.time, it.segmentMs, it.sourceId) }
    }

    suspend fun recaps(active: List<Observation>): Map<Long, String> = withContext(dispatcher) {
        purge()
        maintain(force = true)
        val sections = if (enabled.value) vault.recaps(System.currentTimeMillis()).toMutableMap() else mutableMapOf()
        if (enabled.value) {
            val today = dayOf(System.currentTimeMillis())
            val current = vault.evidence(today).map { it.observation } + active.filter { it.time >= today }
            val recap = buildRecap(current)
            if (recap.isNotBlank()) sections[today] = listOf(recap)
        } else {
            for ((day, evidence) in active.groupBy { dayOf(it.time) }) sections[day] = listOf(buildRecap(evidence))
        }
        sections.mapValues { (_, summaries) -> summaries.filter(String::isNotBlank).joinToString("\n\n") }
            .filterValues(String::isNotBlank).toSortedMap(compareByDescending { it })
    }

    suspend fun cleanExpired() = withContext(dispatcher) {
        purge()
        maintain(force = true)
    }

    private fun background(operation: () -> Unit) {
        scope.launch {
            try {
                operation()
            } catch (_: Exception) {
                error.value = "Genie couldn’t update private history. Recent session memory is still available."
            }
        }
    }

    private fun maintain(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (force || maintenanceAt == 0L || now - maintenanceAt > 15 * 60 * 1000) {
            vault.maintain(System.currentTimeMillis())
            maintenanceAt = now
        }
    }

    private fun purge() {
        if (preferences.getBoolean("erase-history", false)) {
            vault.eraseAll()
            recentlyStored.clear()
            preferences.edit().remove("erase-history").commit()
        }
        for (session in discarded.toList()) {
            vault.erase(session)
            recentlyStored.removeAll { it.first == session }
            discarded.remove(session)
        }
        persistErasedSessions()
    }

    @Synchronized
    private fun persistErasedSessions() {
        preferences.edit().putStringSet("erased-sessions", discarded.toSet()).commit()
    }
}
