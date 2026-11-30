package com.akimy.geniev2

import android.content.Intent
import android.content.ComponentName
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val app get() = application as GenieApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            GenieTheme {
                GenieAppContent(app, onPrivacyChange = { protect ->
                    if (protect) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }, accessibilitySettings = {
                    val details = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
                        .putExtra(Intent.EXTRA_COMPONENT_NAME, ComponentName(this, RecallService::class.java).flattenToString())
                    try {
                        startActivity(details)
                    } catch (_: android.content.ActivityNotFoundException) {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    } catch (_: SecurityException) {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                })
            }
        }
    }

    override fun onResume() {
        super.onResume()
        app.guideForeground.value = true
    }

    override fun onPause() {
        app.guideForeground.value = false
        super.onPause()
    }
}

@Composable
private fun GenieAppContent(app: GenieApp, onPrivacyChange: (Boolean) -> Unit, accessibilitySettings: () -> Unit) {
    val session by app.memory.state.collectAsState()
    val connected by app.serviceConnected.collectAsState()
    val historyEnabled by app.history.enabled.collectAsState()
    val media by app.media.collectAsState()
    val assistant = remember { GenieAnswers(app.firebaseReady) }
    var tab by rememberSaveable { mutableStateOf(GenieTab.HOME) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val compactNavigationLabels = LocalDensity.current.fontScale > 1.6f
    val states = rememberSaveableStateHolder()
    val startScreen = {
        if (connected) app.memory.startLive()
        else accessibilitySettings()
    }
    val showSample = {
        app.memory.startSample(System.currentTimeMillis())
        tab = GenieTab.RECALL
    }
    val navigate: (GenieTab) -> Unit = { next ->
        if (next != tab) focus.clearFocus()
        tab = next
    }

    SideEffect {
        onPrivacyChange(session.mode == Mode.LIVE || session.mode == Mode.MEDIA || historyEnabled || media.running)
    }
    BackHandler(tab != GenieTab.HOME) { navigate(GenieTab.HOME) }
    Scaffold(containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (tab != GenieTab.MEDIA) Surface(color = MaterialTheme.colorScheme.background) {
                Box(Modifier.fillMaxWidth().statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = 680.dp)) { GenieBrand { showSettings = true } }
                }
            }
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    NavigationBar(modifier = Modifier.widthIn(max = 680.dp), containerColor = MaterialTheme.colorScheme.surface) {
                        GenieTab.entries.forEach { item ->
                            NavigationBarItem(selected = tab == item, onClick = { navigate(item) },
                                icon = {
                                    val label = if (compactNavigationLabels && tab != item) Modifier.semantics {
                                        contentDescription = item.title
                                    } else Modifier
                                    GenieGlyph(item.glyph, modifier = label, size = 22.dp)
                                }, alwaysShowLabel = !compactNavigationLabels,
                                label = { Text(item.title, maxLines = 1) },
                                colors = NavigationBarItemDefaults.colors(
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface))
                        }
                    }
                }
            }
        }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
            Crossfade(tab, animationSpec = tween(170), label = "Genie tab",
                modifier = Modifier.widthIn(max = 680.dp).fillMaxSize()) { destination ->
                states.SaveableStateProvider(destination.name) {
                    if (destination == GenieTab.MEDIA) {
                        VideoLibrary(app)
                        return@SaveableStateProvider
                    }
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(horizontal = 22.dp).padding(top = 8.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        when (destination) {
                            GenieTab.HOME -> {
                                GenieDashboard(app, session, media, historyEnabled, connected,
                                    onStart = { startScreen(); if (connected) navigate(GenieTab.RECALL) },
                                    showSample = showSample, navigate = navigate,
                                    screenGuide = {
                                        if (connected) app.guideRequests.trySend(GuideRequest.READ_SCREEN)
                                        else accessibilitySettings()
                                    },
                                    guideSettings = { showSettings = true })
                            }
                            GenieTab.RECALL -> key(session.id, session.mode, historyEnabled) {
                                RecallPanel(session, assistant, app,
                                    startScreen = startScreen, connected = connected,
                                    showSample = showSample,
                                    end = {
                                        app.pendingRecapExport.value = null
                                        session.id?.let(app.history::erase)
                                        app.memory.end()
                                    }, save = app.memory::end)
                            }
                            GenieTab.MEDIA -> Unit
                            GenieTab.HISTORY -> key(session.id, historyEnabled) {
                                HistoryPanel(session, app.history, assistant, app.firebaseReady)
                            }
                        }
                    }
                }
            }
        }
    }
    if (showSettings) {
        AlertDialog(onDismissRequest = { showSettings = false },
            icon = { GenieGlyph(Glyph.SETTINGS, color = MaterialTheme.colorScheme.primary) },
            title = { Text("Genie settings") },
            text = {
                Column(Modifier.heightIn(max = 430.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(15.dp)) {
                    ScreenGuideSettings(app, connected, accessibilitySettings)
                    HorizontalDivider()
                    Text("Gemini models", style = MaterialTheme.typography.titleMedium)
                    if (app.firebaseReady) {
                        Text("Check whether this phone can run Gemini Nano for private answers.")
                        ModelSetup(assistant)
                        if (BuildConfig.LIVE_TOKEN_URL.isBlank()) {
                            Text("Dedicated live translation requires the Genie Live token service.")
                        }
                    } else Text("Set up Firebase to enable Gemini Live. Local Recall search and offline captions are available.")
                }
            },
            confirmButton = { TextButton(onClick = { showSettings = false }) { Text("Done") } })
    }
}

@Composable
private fun ModelSetup(assistant: GenieAnswers) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf<String?>(null) }
    fun prepare(full: Boolean) {
        val model = if (full) "Nano Full" else "Nano Fast"
        checking = model
        scope.launch {
            try { assistant.prepareLocalModel(full) { status = "$model. $it" } }
            finally { checking = null }
        }
    }
    OutlinedButton(enabled = checking == null, onClick = { prepare(false) }, modifier = Modifier.fillMaxWidth()) {
        Text(if (checking == "Nano Fast") "Checking Nano Fast" else "Check or download Nano Fast")
    }
    OutlinedButton(enabled = checking == null, onClick = { prepare(true) }, modifier = Modifier.fillMaxWidth()) {
        Text(if (checking == "Nano Full") "Checking Nano Full" else "Check or download Nano Full")
    }
    if (status.isNotEmpty()) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}
