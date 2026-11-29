package com.akimy.geniev2

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class IndexedObservation(val observation: Observation, val vector: FloatArray?)

internal class HistoryVault(context: Context) : SQLiteOpenHelper(context, "private-history.db", null, 1) {
    private val key: SecretKey by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey) ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                generateKey()
            }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE evidence (id INTEGER PRIMARY KEY, session TEXT NOT NULL, time INTEGER NOT NULL, payload BLOB NOT NULL)")
        db.execSQL("CREATE INDEX evidence_time ON evidence(time)")
        db.execSQL("CREATE INDEX evidence_session ON evidence(session, time)")
        db.execSQL("CREATE TABLE recaps (session TEXT NOT NULL, day INTEGER NOT NULL, payload BLOB NOT NULL, PRIMARY KEY(session, day))")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    override fun onConfigure(db: SQLiteDatabase) {
        db.execSQL("PRAGMA secure_delete=ON")
    }

    fun append(session: String, batch: List<IndexedObservation>) = transaction { db ->
        for ((observation, vector) in batch) {
            val data = JSONObject().put("source", observation.source).put("sourceId", observation.sourceId)
                .put("text", observation.text).put("segment", observation.segmentMs)
            if (vector != null) data.put("vector", JSONArray(vector.toList()))
            val values = ContentValues().apply {
                put("session", session)
                put("time", observation.time)
                put("payload", seal(data.toString(), "$session/${observation.time}"))
            }
            db.insertOrThrow("evidence", null, values)
        }
        db.execSQL("DELETE FROM evidence WHERE id IN (SELECT id FROM evidence WHERE session=? ORDER BY time DESC,id DESC LIMIT -1 OFFSET 6500)", arrayOf(session))
    }

    fun evidence(cutoff: Long, before: Long = Long.MAX_VALUE, session: String? = null): List<IndexedObservation> =
        readEvidence(cutoff, before, session).map { it.value }

    private data class Row(val id: Long, val session: String, val value: IndexedObservation)

    private fun readEvidence(cutoff: Long, before: Long, session: String? = null): List<Row> {
        val filter = if (session == null) "time>=? AND time<?" else "time>=? AND time<? AND session=?"
        val args = listOfNotNull(cutoff.toString(), before.toString(), session).toTypedArray()
        return readableDatabase.query("evidence", arrayOf("id", "session", "time", "payload"),
            filter, args, null, null, "time DESC,id DESC", "10000").use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val owner = cursor.getString(1)
                    val time = cursor.getLong(2)
                    val data = JSONObject(open(cursor.getBlob(3), "$owner/$time"))
                    val vector = data.optJSONArray("vector")?.let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
                    add(Row(cursor.getLong(0), owner, IndexedObservation(
                        Observation(data.getString("source"), data.getString("sourceId"), data.getString("text"), time,
                            data.takeUnless { it.isNull("segment") }?.getLong("segment")), vector)))
                }
            }
        }
    }

    fun erase(session: String) = transaction { db ->
        db.delete("evidence", "session=?", arrayOf(session))
        db.delete("recaps", "session=?", arrayOf(session))
    }

    fun eraseAll() = transaction { db ->
        db.delete("evidence", null, null)
        db.delete("recaps", null, null)
    }

    fun maintain(now: Long) = transaction { db ->
        val cutoff = now - RETENTION_MS
        db.delete("evidence", "time<?", arrayOf(cutoff.toString()))
        db.delete("recaps", "day<?", arrayOf(cutoff.toString()))
        val today = dayOf(now)
        val old = readEvidence(cutoff, today)
        for ((group, rows) in old.groupBy { it.session to dayOf(it.value.observation.time) }) {
            val (session, day) = group
            if (day < cutoff) continue
            val key = "$session/recap/$day"
            val exists = db.query("recaps", arrayOf("day"), "session=? AND day=?",
                arrayOf(session, day.toString()), null, null, null).use { cursor ->
                cursor.moveToFirst()
            }
            if (exists) continue
            val excerpts = rows.distinctBy { it.value.observation.sourceId to it.value.observation.text }
                .groupBy { it.value.observation.sourceId }.values.flatMap { records ->
                    records.sortedByDescending { it.value.observation.text.length.coerceAtMost(160) }.take(16)
                }.take(120)
            val retained = excerpts.mapTo(mutableSetOf()) { it.id }
            val recap = buildRecap(excerpts.map { it.value.observation })
            db.insertWithOnConflict("recaps", null, ContentValues().apply {
                put("session", session)
                put("day", day)
                put("payload", seal(recap, key))
            }, SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
            for (row in rows) if (row.id !in retained) db.delete("evidence", "id=?", arrayOf(row.id.toString()))
        }
    }

    fun recaps(now: Long): Map<Long, List<String>> = readableDatabase.query("recaps",
        arrayOf("session", "day", "payload"), "day>=?", arrayOf((now - RETENTION_MS).toString()),
        null, null, "day DESC").use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val owner = cursor.getString(0)
                val day = cursor.getLong(1)
                add(day to open(cursor.getBlob(2), "$owner/recap/$day"))
            }
        }.groupBy({ it.first }, { it.second })
    }

    private fun transaction(run: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            run(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun seal(text: String, scope: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(scope.toByteArray())
        return cipher.iv + cipher.doFinal(text.toByteArray(Charsets.UTF_8))
    }

    private fun open(record: ByteArray, scope: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, record, 0, 12))
        cipher.updateAAD(scope.toByteArray())
        return cipher.doFinal(record, 12, record.size - 12).toString(Charsets.UTF_8)
    }

    private companion object {
        const val KEY_ALIAS = "genie-private-history-v1"
    }
}

internal const val DAY_MS = 24 * 60 * 60 * 1000L
internal const val RETENTION_MS = 7 * DAY_MS
internal fun dayOf(time: Long): Long = Math.floorDiv(time, DAY_MS) * DAY_MS

internal fun buildRecap(observations: List<Observation>): String {
    val privacy = EvidencePrivacy()
    return observations.sortedBy { it.time }.groupBy { it.source }.mapNotNull { (source, entries) ->
        val lines = entries.map { privacy.redact(it.text) }.filter { it.isNotBlank() }.distinct().take(16)
        if (lines.isEmpty()) null else (listOf(privacy.redact(source)) + lines.map { "• $it" }).joinToString("\n")
    }.joinToString("\n\n")
}
