package com.akimy.geniev2

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class RecallService : AccessibilityService() {
    private val app get() = application as GenieApp
    private val scope = MainScope()
    private var connected = false
    private var captionWatcher: Job? = null
    private var waveWatcher: Job? = null
    private var captureModeWatcher: Job? = null
    private val captions by lazy { CaptionOverlay(this) }
    private val waveOverlay by lazy {
        GuideWaveOverlay(this) {
            if (connected && !locked) app.guideRequests.trySend(GuideRequest.READ_SCREEN)
        }
    }
    private var guide: GuideConversation? = null
    private val locked get() = getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private val screenState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            app.guideUnlocked.value = intent.action != Intent.ACTION_SCREEN_OFF && !locked
            if (!app.guideUnlocked.value) {
                app.guideScreenshot.value = null
                guide?.interrupt()
                captions.close()
                waveOverlay.close()
            } else {
                app.guideWake.startAutomatically()
                if (app.media.value.running) {
                    captions.show(app.media.value.caption(app.captionDisplay.value))
                }
            }
        }
    }

    override fun onServiceConnected() {
        if (connected) return
        connected = true
        app.guideUnlocked.value = !locked
        val touch = AndroidGuideTouch(this, { scanActive(allowEmptyScreen = true)?.reading }) {
            connected && !locked && app.guideUnlocked.value
        }
        guide = GuideConversation(app, scope, observe = { scanActive(allowEmptyScreen = true)?.reading },
            selectControl = { selection -> scanActive(choice = selection)?.outcome ?: SelectionResult.UNAVAILABLE },
            move = ::moveOnScreen,
            launcher = GuideAppLauncher(this) { connected && app.guideUnlocked.value && !locked },
            requestCaptions = { requestGuideCaptions(this, app) },
            messageAction = { action -> scanActive(messageAction = action) },
            visuals = AndroidGuideVisuals(this, { scanActive(allowEmptyScreen = true)?.reading }) {
                connected && !locked && app.guideUnlocked.value && app.guideVisualEnabled.value
            },
            touch = touch::perform
        ).also { it.start(welcome = !locked && !app.memory.state.value.captureOnly && app.claimGuideWelcome()) }
        app.serviceConnected.value = true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenState, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(screenState, filter)
        captionWatcher = scope.launch {
            app.media.combine(app.captionDisplay) { media, display ->
                if (media.running) media.caption(display) else ""
            }.collect { text -> captions.show(if (!locked && app.guideUnlocked.value) text else "") }
        }
        val captureOnly = app.memory.state.map { it.captureOnly }.distinctUntilChanged()
        waveWatcher = scope.launch {
            combine(app.guideWave(), app.guideForeground, app.guideUnlocked, captureOnly) {
                    wave, foreground, unlocked, recordingOnly ->
                wave.takeIf { !foreground && unlocked && !recordingOnly }
            }.collect { wave ->
                if (wave == null || locked) waveOverlay.close() else waveOverlay.show(wave)
            }
        }
        captureModeWatcher = scope.launch {
            var resumeWake = false
            captureOnly.collect { recordingOnly ->
                if (recordingOnly) {
                    guide?.interrupt()
                    resumeWake = app.guideWake.suspendForCapture()
                    if (app.media.value.running) stopService(Intent(this@RecallService, PlaybackCaptionService::class.java))
                } else if (resumeWake) {
                    resumeWake = false
                    app.guideWake.startAutomatically()
                }
            }
        }
        app.guideWake.startAutomatically()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val session = app.memory.state.value
        if (!connected || !app.guideUnlocked.value || locked || session.mode != Mode.LIVE || event == null) return
        if (event.packageName == packageName || event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) return
        val screen = scanActive(event.packageName?.toString(), event.windowId, includeGenie = false)?.reading?.screen ?: return
        app.memory.record(screen)
        if (session.captureOnly && screen.lines.isNotEmpty() && screen.packageId !in session.capturedApps) {
            guideDebug { "Recall capture-only package=${screen.packageId} textEntries=${screen.lines.size}" }
        }
    }

    private fun moveOnScreen(reading: ScreenReading, movement: GuideMovement): Boolean {
        val direction = when (movement) {
            GuideMovement.SCROLL_FORWARD -> ScrollDirection.FORWARD
            GuideMovement.SCROLL_BACKWARD -> ScrollDirection.BACKWARD
            else -> null
        }
        if (direction != null) return scanActive(scroll = reading to direction, allowEmptyScreen = true)?.activated == true
        if (scanActive(allowEmptyScreen = true)?.reading?.let(reading::sameWindow) != true) return false
        return performGlobalAction(if (movement == GuideMovement.BACK) GLOBAL_ACTION_BACK else GLOBAL_ACTION_HOME)
    }

    @Suppress("DEPRECATION")
    private fun scanActive(
        pkgHint: String? = null,
        windowHint: Int? = null,
        choice: Selection? = null,
        scroll: Pair<ScreenReading, ScrollDirection>? = null,
        includeGenie: Boolean = true,
        allowEmptyScreen: Boolean = false,
        messageAction: MessageAction? = null
    ): ScanResult? {
        fun rejected(reason: String): ScanResult? {
            if (choice != null) guideDebug { "${choice.tool} native scan rejected: $reason" }
            return null
        }
        if (!connected || locked || !app.guideUnlocked.value) return rejected("service disconnected or device locked")
        val root = rootInActiveWindow ?: return rejected("no active accessibility root")
        try {
            if ((choice != null || scroll != null || messageAction != null) && !root.refresh()) return rejected("root refresh failed")
            val pkg = root.packageName?.toString() ?: return rejected("active root has no package")
            if ((pkgHint != null && pkg != pkgHint) || (windowHint != null && root.windowId != windowHint)) {
                return rejected("active window did not match the request")
            }
            val window = root.window ?: return rejected("active root has no window")
            val viewport = try {
                if (!window.isActive || window.type != AccessibilityWindowInfo.TYPE_APPLICATION) {
                    return rejected("window is inactive or isn't an app window, type=${window.type}")
                }
                val rect = Rect().also(window::getBoundsInScreen)
                GuideViewport(GuideRect(rect.left, rect.top, rect.right, rect.bottom),
                    window.displayId, resources.displayMetrics.density)
            } finally { window.recycle() }
            if ((!includeGenie && pkg == packageName) || pkg == "android" || pkg == "com.android.systemui" ||
                pkg.endsWith(".permissioncontroller") || pkg.endsWith(".packageinstaller")) {
                return rejected("system window excluded, package=$pkg")
            }
            val ime = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            if (ime != null && ComponentName.unflattenFromString(ime)?.packageName == pkg) {
                return rejected("keyboard window excluded")
            }
            val source = if (pkg == packageName) "Genie" else try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
            } catch (_: PackageManager.NameNotFoundException) { pkg }
            return inspectTree(root, source, choice, scroll, viewport, allowEmptyScreen, messageAction)
        } finally { root.recycle() }
    }

    override fun onInterrupt() {
        guide?.interrupt()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        scope.cancel()
        super.onDestroy()
    }

    private fun disconnect() {
        app.clearGuideActivationIfDisabled()
        if (!connected) return
        connected = false
        app.guideUnlocked.value = false
        app.serviceConnected.value = false
        app.guideScreenshot.value = null
        guide?.close()
        guide = null
        app.guideWake.onAccessibilityDisconnected()
        captionWatcher?.cancel()
        captions.close()
        waveWatcher?.cancel()
        captureModeWatcher?.cancel()
        waveOverlay.close()
        unregisterReceiver(screenState)
        if (app.memory.state.value.mode == Mode.LIVE) app.memory.end()
    }
}
