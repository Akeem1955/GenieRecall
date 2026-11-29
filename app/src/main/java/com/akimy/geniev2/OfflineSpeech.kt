package com.akimy.geniev2

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

internal class OfflineSpeech(private val context: Context) {
    private val installer = Mutex()
    private val modelDirectory get() = File(context.noBackupFilesDir, MODEL_NAME)
    private val available get() = File(modelDirectory, "am/final.mdl").isFile

    suspend fun install() = installer.withLock { installModel() }

    private suspend fun installModel() = withContext(Dispatchers.IO) {
        if (available) return@withContext
        val stage = File.createTempFile("speech-model-", ".zip", context.cacheDir)
        val destination = File(context.noBackupFilesDir, "speech-model-${UUID.randomUUID()}")
        try {
            context.assets.open("$MODEL_NAME.zip").use { input ->
                stage.outputStream().use { input.copyTo(it) }
            }
            check(destination.mkdirs())
            ZipFile(stage).use { zip ->
                for (entry in zip.entries().asSequence()) {
                    coroutineContext.ensureActive()
                    val name = entry.name.removePrefix("$MODEL_NAME/")
                    if (name.isBlank() || entry.isDirectory) continue
                    val file = File(destination, name).canonicalFile
                    require(file.toPath().startsWith(destination.canonicalFile.toPath()))
                    file.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input -> file.outputStream().use { input.copyTo(it) } }
                }
            }
            check(File(destination, "am/final.mdl").isFile)
            check(destination.renameTo(modelDirectory))
        } finally {
            stage.delete()
            destination.deleteRecursively()
        }
    }

    fun openModel(): Model = Model(modelDirectory.path)

    fun open(): CaptionEngine {
        val model = openModel()
        val recognizer = try {
            Recognizer(model, 16_000f)
        } catch (problem: Exception) {
            model.close()
            throw problem
        }
        return object : CaptionEngine {
            override suspend fun accept(pcm: ByteArray, output: suspend (MediaUpdate) -> Unit) {
                val final = recognizer.acceptWaveForm(pcm, pcm.size)
                val key = if (final) "text" else "partial"
                val result = JSONObject(if (final) recognizer.result else recognizer.partialResult).optString(key)
                if (result.isNotBlank()) output(MediaUpdate(original = result, final = final, replaces = true))
            }

            override suspend fun close() {
                recognizer.close()
                model.close()
            }
        }
    }

    private companion object {
        const val MODEL_NAME = "vosk-model-small-en-us-0.15"
    }
}
