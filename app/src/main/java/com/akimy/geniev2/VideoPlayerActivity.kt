package com.akimy.geniev2

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class VideoPlayerActivity : ComponentActivity() {
    private val app get() = application as GenieApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        if (uri == null) {
            finish()
            return
        }
        val engine = VideoCaptionEngine.entries.firstOrNull { it.name == intent.getStringExtra(ENGINE) }
            ?: VideoCaptionEngine.VOSK
        val providedTitle = intent.getStringExtra(TITLE)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        window.isNavigationBarContrastEnforced = false
        enterImmersiveMode()
        setContent {
            GenieTheme {
                val session by app.memory.state.collectAsState()
                val history by app.history.enabled.collectAsState()
                val media by app.media.collectAsState()
                SideEffect {
                    if (session.mode == Mode.LIVE || session.mode == Mode.MEDIA || history || media.running) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    } else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
                val title by produceState(providedTitle ?: "Video", uri) {
                    if (providedTitle == null) value = withContext(Dispatchers.IO) { displayName(uri) ?: "Video" }
                }
                FullScreenVideo(app, uri, title, engine, intent.getBooleanExtra(CAPTIONS, false), ::finish)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersiveMode()
    }

    override fun onResume() {
        super.onResume()
        app.guideForeground.value = true
        enterImmersiveMode()
    }

    override fun onPause() {
        app.guideForeground.value = false
        super.onPause()
    }

    private fun enterImmersiveMode() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun displayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    companion object {
        private const val TITLE = "video-title"
        private const val ENGINE = "caption-engine"
        private const val CAPTIONS = "captions-on-open"

        internal fun intent(context: Context, uri: Uri, title: String?, engine: VideoCaptionEngine, captions: Boolean) =
            Intent(context, VideoPlayerActivity::class.java)
                .setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra(TITLE, title).putExtra(ENGINE, engine.name).putExtra(CAPTIONS, captions)

        internal fun open(context: Context, uri: Uri, title: String?, engine: VideoCaptionEngine, captions: Boolean) {
            context.startActivity(intent(context, uri, title, engine, captions))
        }
    }
}
