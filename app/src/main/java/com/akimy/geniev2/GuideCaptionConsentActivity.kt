package com.akimy.geniev2

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

internal class GuideCaptionRequest {
    val id: String = UUID.randomUUID().toString()
    val result = CompletableDeferred<String>()
}

internal fun mediaProjectionPermission(context: Context): Intent {
    val manager = context.getSystemService(MediaProjectionManager::class.java)
    return if (Build.VERSION.SDK_INT >= 34) {
        manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
    } else manager.createScreenCaptureIntent()
}

internal fun startMediaCapture(context: Context, grant: Intent, mode: MediaMode, language: String = "en") {
    context.startForegroundService(Intent(context, PlaybackCaptionService::class.java)
        .putExtra(PlaybackCaptionService.GRANT, grant)
        .putExtra(PlaybackCaptionService.MODE, mode.name)
        .putExtra(PlaybackCaptionService.LANGUAGE, language))
}

internal suspend fun requestGuideCaptions(context: Context, app: GenieApp): String {
    if (app.guideCaptionRequest != null) return "Android is already asking for media capture permission."
    val request = GuideCaptionRequest()
    app.guideCaptionRequest = request
    return try {
        context.startActivity(Intent(context, GuideCaptionConsentActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("request", request.id))
        withTimeoutOrNull(60_000) { request.result.await() } ?: "Media capture permission timed out."
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        "Android couldn't open the media capture prompt."
    } finally {
        request.result.cancel()
        if (app.guideCaptionRequest === request) app.guideCaptionRequest = null
    }
}

class GuideCaptionConsentActivity : ComponentActivity() {
    private val app get() = application as GenieApp
    private val request get() = app.guideCaptionRequest?.takeIf { it.id == intent.getStringExtra("request") }
    private val permission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { outcome ->
        val pending = request
        val grant = outcome.data
        if (pending == null || !app.guideUnlocked.value) {
            finish()
        } else if (outcome.resultCode != Activity.RESULT_OK || grant == null) {
            complete("Media capture permission was declined.")
        } else {
            try {
                val previous = app.media.value
                startMediaCapture(this, grant, MediaMode.CLOUD_CAPTIONS)
                lifecycleScope.launch {
                    val status = withTimeoutOrNull(5_000) {
                        app.media.first { it.running || (it != previous && it.message.isNotBlank()) }
                    }
                    complete(if (status?.running == true) "Live subtitles are starting for eligible media playback."
                        else status?.message ?: "Android hasn't confirmed that the subtitles started.")
                }
            } catch (_: RuntimeException) {
                complete("Android couldn't start live subtitles.")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pending = request
        if (pending == null) {
            finish()
            return
        }
        lifecycleScope.launch {
            pending.result.join()
            if (pending.result.isCancelled) finish()
        }
        setContentView(TextView(this).apply {
            text = "Allow Android media capture to start Gemini Live subtitles."
            textSize = 20f
            setPadding(40, 80, 40, 40)
        })
        if (savedInstanceState == null) permission.launch(mediaProjectionPermission(this))
    }

    private fun complete(message: String) {
        request?.result?.complete(message)
        finish()
    }
}
