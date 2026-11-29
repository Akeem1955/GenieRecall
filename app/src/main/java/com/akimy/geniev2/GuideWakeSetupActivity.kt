package com.akimy.geniev2

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class GuideWakeSetupActivity : ComponentActivity() {
    private val wake get() = (application as GenieApp).guideWake
    private var permissionRequested = false
    private var started = false

    private val permission = registerForActivityResult(RequestPermission()) { granted ->
        if (granted) advance()
        else {
            wake.pause("Allow microphone access in Genie to use the Gemma wake word.")
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permissionRequested = savedInstanceState?.getBoolean("permissionRequested") == true
        onBackPressedDispatcher.addCallback(this) {
            wake.pause()
            finish()
        }
        setContent {
            GenieTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.safeDrawingPadding().padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("Set up the Gemma wake word", style = MaterialTheme.typography.titleLarge)
                        Text("Genie detects Gemma on your phone. After you wake it, Gemini Live processes your voice online.")
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("permissionRequested", permissionRequested)
        super.onSaveInstanceState(outState)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) advance()
    }

    private fun advance() {
        if (isFinishing || started || !hasWindowFocus()) return
        if (!wake.canStart()) {
            finish()
        } else if (hasMicrophonePermission(this)) {
            started = true
            wake.startFromSetup(this)
            // Keep the activity visible until Android promotes the microphone service.
            lifecycleScope.launch {
                withTimeoutOrNull(6_000) { wake.state.first { it != GuideMicState.STARTING } }
                finish()
            }
        } else if (!permissionRequested) {
            permissionRequested = true
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}
