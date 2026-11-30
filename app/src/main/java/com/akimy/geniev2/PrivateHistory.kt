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

internal data class RecallSearchTrace(
    val durationMs: Long,
    val indexedVectors: Int,
    val matches: List<RankedRecall>
)

internal data class RecallVoiceResponse(val at: Long, val json: String)

internal class PrivateHistory(private val context: Context) {
    private val preferences = context.getSharedPreferences("history-settings", Context.MODE_PRIVATE)
    private val vault = HistoryVault(context)
    private val encoder = SentenceEncoder(context)
    private val dispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val discarded = ConcurrentHashMap.newKeySet<String>().apply {
        addAll(preferences.getStringSet("erased-sessions", emptySet()).orEmpty())
    }
    private val recentlyStored = LinkedHashSet<Triple<String, Long, Observation>>()
    private var savedIndex: RecallSearchIndex? = null
    private val activeIndex by lazy { RecallSearchIndex(context, "active-recall") }
    private var maintenanceAt = 0L
    val enabled = MutableStateFlow(preferences.getBoolean("enabled", false))
    val error = MutableStateFlow<String?>(null)
    val lastSearch = MutableStateFlow<RecallSearchTrace?>(null)
    val lastVoiceResponse = MutableStateFlow<RecallVoiceResponse?>(null)
    @Volatile private var epoch = 0L

    init {
        if (enabled.value) HistoryMaintenance.schedule(context)
        background {
            purge()
            maintain()
            if (enabled.value) openSavedIndex(System.currentTimeMillis() - RETENTION_MS)
        }
    }

    fun setEnabled(value: Boolean) {
        if (value == enabled.value) return
        enabled.value = value
        if (!value) {
            epoch++
            lastSearch.value = null
            lastVoiceResponse.value = null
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
            }.distinctBy(Observation::identity).filter {
                Triple(session, dayOf(it.time), it.identity()) !in recentlyStored
            }
            val encoded = candidates.map { IndexedObservation(it, embed(it.text)) }
            if (started == epoch && session !in discarded && encoded.isNotEmpty()) {
                if (vault.append(session, encoded)) invalidateSavedIndex()
                else savedIndex?.addAll(encoded)
                for (item in candidates) recentlyStored += Triple(session, dayOf(item.time), item.identity())
                while (recentlyStored.size > 5000) recentlyStored.remove(recentlyStored.first())
            }
            maintain()
        }
    }

    fun erase(session: String) {
        lastSearch.value = null
        lastVoiceResponse.value = null
        discarded += session
        persistErasedSessions()
        background { purge() }
    }

    suspend fun inspect(beforeId: Long?): SavedRecallPage? = withContext(dispatcher) {
        if (!enabled.value) return@withContext null
        val readEpoch = epoch
        purge()
        val page = vault.inspect(System.currentTimeMillis() - RETENTION_MS, beforeId)
        page.takeIf { enabled.value && readEpoch == epoch }
    }

    suspend fun search(question: String, active: List<Observation>): List<Evidence> = withContext(dispatcher) {
        val started = SystemClock.elapsedRealtime()
        val cutoff = System.currentTimeMillis() - RETENTION_MS
        purge()
        val readEpoch = epoch
        val saved = if (enabled.value) openSavedIndex(cutoff) else null
        val vector = embed(question)
        val recent = active.asReversed().filter { it.time >= cutoff }
        val activeVectors = recent.take(120).mapTo(hashSetOf(), Observation::identity)
        activeIndex.synchronize(recent) { item -> if (item.identity() in activeVectors) embed(item.text) else null }
        val ranked = (saved?.query(question, vector, cutoff).orEmpty() + activeIndex.query(question, vector, cutoff))
            .sortedWith(compareByDescending<RankedRecall> { it.score }.thenByDescending { it.observation.time })
            .distinctBy { it.observation.identity() }
        val candidates = ranked.map { it.observation }
        val graph = SessionGraph(candidates).related(question, candidates.take(6))
        if (readEpoch != epoch || discarded.isNotEmpty()) return@withContext emptyList()
        val selected = selectRecallEvidence(graph + candidates)
        val byIdentity = ranked.associateBy { it.observation.identity() }
        lastSearch.value = RecallSearchTrace(SystemClock.elapsedRealtime() - started,
            (saved?.vectorCount ?: 0) + activeIndex.vectorCount,
            selected.map { byIdentity.getValue(it.identity()) })
        guideDebug { "Recall search vectors=${lastSearch.value?.indexedVectors} results=${selected.size} elapsedMs=${lastSearch.value?.durationMs}" }
        selected.map(Observation::evidence)
    }

    private fun embed(text: String): FloatArray? = EvidencePrivacy().redact(text).takeIf(String::isNotBlank)?.let(encoder::embed)

    private fun openSavedIndex(cutoff: Long): RecallSearchIndex = savedIndex ?: RecallSearchIndex(context, "saved-recall").also { index ->
        try {
            index.addAll(vault.evidence(cutoff).map { row ->
                if (row.vector == null) row.copy(vector = embed(row.observation.text)) else row
            })
            savedIndex = index
        } catch (error: Exception) {
            index.close()
            throw error
        }
    }

    private fun invalidateSavedIndex() {
        savedIndex?.close()
        savedIndex = null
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
            if (vault.maintain(System.currentTimeMillis())) invalidateSavedIndex()
            maintenanceAt = now
        }
    }

    private fun purge() {
        if (preferences.getBoolean("erase-history", false)) {
            invalidateSavedIndex()
            vault.eraseAll()
            recentlyStored.clear()
            preferences.edit().remove("erase-history").commit()
        }
        val sessions = discarded.toList()
        if (sessions.isNotEmpty()) invalidateSavedIndex()
        for (session in sessions) {
            vault.erase(session)
            recentlyStored.removeAll { it.first == session }
            discarded.remove(session)
        }
        if (sessions.isNotEmpty()) persistErasedSessions()
    }

    @Synchronized
    private fun persistErasedSessions() {
        preferences.edit().putStringSet("erased-sessions", discarded.toSet()).commit()
    }
}

private fun selectRecallEvidence(ranked: List<Observation>): List<Observation> = buildList {
    val seen = mutableMapOf<Pair<String, String?>, MutableList<Set<String>>>()
    for (item in ranked.distinctBy(Observation::identity)) {
        if (item.sender == null && item.displayedTime == null) {
            val terms = RecallIndex.tokens(item.text)
            val previous = seen.getOrPut(item.sourceId to item.conversation, ::mutableListOf)
            if (terms.size >= 8 && previous.any { earlier ->
                    val overlap = terms.intersect(earlier).size
                    overlap.toDouble() / (terms.size + earlier.size - overlap) >= .85
                }) continue
            previous.add(terms)
        }
        add(item)
        if (size == 8) break
    }
}
