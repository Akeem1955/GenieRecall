package com.akimy.geniev2

import android.util.Base64
import com.google.android.gms.tasks.Tasks
import com.google.firebase.appcheck.FirebaseAppCheck
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal object DedicatedLiveSpeech {
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(20, TimeUnit.SECONDS).build()

    suspend fun connect(endpoint: String, request: MediaRequest): CaptionEngine = withContext(Dispatchers.IO) {
        val appCheck = Tasks.await(FirebaseAppCheck.getInstance().getAppCheckToken(false), 12, TimeUnit.SECONDS).token
        val body = JSONObject().put("data", JSONObject()
            .put("mode", if (request.mode == MediaMode.TRANSLATE) "translate" else "captions")
            .put("language", request.language))
        val credentials = http.newCall(Request.Builder().url(endpoint)
            .header("X-Firebase-AppCheck", appCheck)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { response ->
            if (!response.isSuccessful) throw MediaNotice("Genie couldn’t authorize Gemini Live. Check the token service and App Check.")
            JSONObject(requireNotNull(response.body).string()).getJSONObject("result")
        }
        val token = credentials.getString("token")
        val setup = credentials.getJSONObject("setup")
        coroutineContext.ensureActive()
        val ready = CompletableDeferred<Unit>()
        val events = Channel<MediaUpdate>(32)
        fun ended(problem: MediaNotice) {
            ready.completeExceptionally(problem)
            events.close(problem)
        }
        val websocket = http.newWebSocket(Request.Builder().url(
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContentConstrained")
            .header("Authorization", "Token $token").build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!webSocket.send(JSONObject().put("setup", setup).toString())) {
                    ended(MediaNotice("The Gemini Live session couldn’t open."))
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onMessage(webSocket, bytes.utf8())

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val frame = JSONObject(text)
                    if (frame.has("setupComplete")) ready.complete(Unit)
                    if (frame.has("goAway")) {
                        ended(LiveStreamEnded("Gemini Live asked to renew the connection."))
                        return
                    }
                    if (frame.has("error")) {
                        ended(MediaNotice("Gemini Live rejected the media session."))
                        return
                    }
                    val content = frame.optJSONObject("serverContent") ?: return
                    val input = content.optJSONObject("inputTranscription")
                    val output = content.optJSONObject("outputTranscription")
                    fun deliver(update: MediaUpdate) {
                        if (events.trySend(update).isFailure) {
                            ended(MediaNotice("The audio stream fell behind. Start capture again."))
                            webSocket.cancel()
                        }
                    }
                    if (input != null || output != null || content.optBoolean("turnComplete") || content.optBoolean("interrupted")) {
                        deliver(MediaUpdate(original = input?.optString("text"), adapted = output?.optString("text"),
                            final = content.optBoolean("turnComplete") || input?.optBoolean("finished") == true,
                            interrupted = content.optBoolean("interrupted")))
                    }
                    val parts = content.optJSONObject("modelTurn")?.optJSONArray("parts") ?: return
                    if (request.mode == MediaMode.TRANSLATE) for (i in 0 until parts.length()) {
                        val data = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                        if (data.optString("mimeType").startsWith("audio/pcm")) {
                            deliver(MediaUpdate(audio = Base64.decode(data.getString("data"), Base64.DEFAULT)))
                        }
                    }
                } catch (_: Exception) {
                    ended(MediaNotice("Gemini Live returned an invalid media response."))
                    webSocket.cancel()
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                ended(if (response == null) LiveStreamEnded("The Gemini Live connection failed.")
                else MediaNotice("Gemini Live rejected the connection."))
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
                ended(if (code in listOf(1000, 1001, 1011, 1012, 1013)) LiveStreamEnded("The Gemini Live connection closed.")
                else MediaNotice("Gemini Live closed the connection."))
            }
        })
        try {
            withTimeout(15_000) { ready.await() }
        } catch (problem: Exception) {
            websocket.cancel()
            events.cancel()
            if (problem is kotlinx.coroutines.TimeoutCancellationException) throw LiveStreamEnded("Gemini Live took too long to connect.")
            throw problem
        }
        object : CaptionEngine {
            override suspend fun accept(pcm: ByteArray, output: suspend (MediaUpdate) -> Unit) {
                if (websocket.queueSize() > 64 * 1024) throw MediaNotice("The connection fell behind the media playback.")
                val frame = JSONObject().put("realtimeInput", JSONObject().put("audio", JSONObject()
                    .put("mimeType", "audio/pcm;rate=16000").put("data", Base64.encodeToString(pcm, Base64.NO_WRAP))))
                if (!websocket.send(frame.toString())) throw LiveStreamEnded("The Gemini Live connection closed.")
            }

            override suspend fun receive(output: suspend (MediaUpdate) -> Unit) {
                for (event in events) output(event)
            }

        override suspend fun close() {
                websocket.cancel()
                events.cancel()
            }
        }
    }
}
