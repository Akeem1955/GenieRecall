package com.akimy.geniev2

import android.content.Context
import io.objectbox.annotation.Entity
import io.objectbox.annotation.HnswIndex
import io.objectbox.annotation.Id
import io.objectbox.annotation.VectorDistanceType
import java.util.Locale

private const val EMBEDDING_DIMENSIONS = 100L
private const val SEMANTIC_CANDIDATES = 32

@Entity
internal class RecallVector(
    @Id var id: Long = 0,
    @HnswIndex(dimensions = EMBEDDING_DIMENSIONS, distanceType = VectorDistanceType.COSINE)
    var embedding: FloatArray = floatArrayOf()
)

internal data class RankedRecall(val observation: Observation, val keywords: Double, val similarity: Double) {
    val score get() = keywords + similarity
}

/** The database is derived from the vault and can be recreated without changing history. */
internal class RecallSearchIndex(context: Context, name: String) : AutoCloseable {
    private val store = MyObjectBox.builder().androidContext(context).inMemory(name).build()
    private val vectors = store.boxFor(RecallVector::class.java)
    private var nextId = 0L
    private data class Entry(val observation: Observation, val tokens: Set<String>, val vectorId: Long?)

    private val entries = mutableMapOf<Long, Entry>()
    private val identities = mutableMapOf<Observation, Long>()
    private val vectorIds = mutableMapOf<Long, Long>()
    private val postings = mutableMapOf<String, MutableSet<Long>>()
    val vectorCount get() = vectorIds.size

    fun addAll(batch: List<IndexedObservation>) = store.runInTx {
        for (item in batch) {
            val observation = item.observation
            val key = observation.identity()
            val previous = identities[key]
            if (previous != null) {
                val entry = entries.getValue(previous)
                if (observation.time > entry.observation.time) entries[previous] = entry.copy(observation = observation)
                continue
            }
            val id = ++nextId
            val terms = RecallIndex.tokens(observation.text) +
                listOfNotNull(observation.source, observation.sender, observation.conversation).flatMap(RecallIndex::tokens)
            val vectorId = item.vector?.takeIf { it.size.toLong() == EMBEDDING_DIMENSIONS }?.let {
                vectors.put(RecallVector(embedding = it)).also { vectorId -> vectorIds[vectorId] = id }
            }
            entries[id] = Entry(observation, terms, vectorId)
            identities[key] = id
            for (term in terms) postings.getOrPut(term, ::mutableSetOf).add(id)
        }
    }

    fun synchronize(observations: List<Observation>, encode: (Observation) -> FloatArray?) {
        val current = observations.distinctBy(Observation::identity).associateBy(Observation::identity)
        store.runInTx {
            for (key in identities.keys.toList()) if (key !in current) {
                val id = identities.remove(key) ?: continue
                val entry = entries.remove(id) ?: continue
                entry.vectorId?.let {
                    vectors.remove(it)
                    vectorIds.remove(it)
                }
                for (token in entry.tokens) {
                    val matching = postings[token] ?: continue
                    matching.remove(id)
                    if (matching.isEmpty()) postings.remove(token)
                }
            }
        }
        addAll(current.values.map { observation ->
            IndexedObservation(observation, if (observation.identity() !in identities) encode(observation) else null)
        })
    }

    fun query(question: String, embedding: FloatArray?, cutoff: Long): List<RankedRecall> {
        val terms = RecallIndex.tokens(question)
        val keys = terms.flatMap { postings[it].orEmpty() }.toMutableSet()
        val semantic = if (embedding?.size?.toLong() == EMBEDDING_DIMENSIONS && vectorIds.isNotEmpty()) {
            vectors.query(RecallVector_.embedding.nearestNeighbors(embedding, SEMANTIC_CANDIDATES)).build().use { query ->
                query.findIdsWithScores().mapNotNull { entry ->
                    val id = vectorIds[entry.id] ?: return@mapNotNull null
                    val score = 1.0 - entry.score
                    if (score >= 0.44) id to score else null
                }.toMap()
            }
        } else emptyMap()
        keys += semantic.keys
        val normalized = question.lowercase(Locale.ROOT)
        return keys.mapNotNull { id ->
            val entry = entries[id]?.takeIf { it.observation.time >= cutoff } ?: return@mapNotNull null
            val item = entry.observation
            val sender = item.sender?.let { exactPhrase(normalized, it) } == true
            val conversation = item.conversation?.let { exactPhrase(normalized, it) } == true
            val lexical = entry.tokens.count { it in terms }.toDouble() +
                (if (sender) 4.0 else 0.0) + (if (conversation) 2.0 else 0.0)
            // App names alone narrow a search but shouldn't flood it with unrelated screens.
            val appOnly = lexical > 0.0 && !sender && !conversation &&
                terms.intersect(entry.tokens).all { it in RecallIndex.tokens(item.source) }
            val similarity = semantic[id] ?: 0.0
            if (appOnly && terms.size > 1 && similarity == 0.0) null else RankedRecall(item, lexical, similarity)
        }.sortedWith(compareByDescending<RankedRecall> { it.score }.thenByDescending { it.observation.time }).take(24)
    }

    override fun close() = store.close()
}

internal fun exactPhrase(question: String, value: String): Boolean = Regex(
    "(?<![\\p{L}\\p{N}])${Regex.escape(value.lowercase(Locale.ROOT))}(?![\\p{L}\\p{N}])"
).containsMatchIn(question)
