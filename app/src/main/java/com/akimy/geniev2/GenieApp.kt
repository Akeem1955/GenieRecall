package com.akimy.geniev2

import android.app.Application
import android.content.ComponentName
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex

class GenieApp : Application() {
    val memory = SessionMemory()
    internal val history by lazy { PrivateHistory(this) }
    internal val offlineSpeech by lazy { OfflineSpeech(this) }
    internal val media = MutableStateFlow(MediaStatus())
    internal val mediaLevel = MutableStateFlow(0f)
    internal val captionDisplay = MutableStateFlow(CaptionDisplay.BOTH)
    internal val pendingRecapExport = MutableStateFlow<RecapExport?>(null)
    val serviceConnected = MutableStateFlow(false)
    internal val guideVoiceInput = MutableStateFlow<GuideVoiceInput?>(null)
    internal val recallVoiceActive = MutableStateFlow(false)
    internal val recallPayloadLogging = MutableStateFlow(false)
    internal val voiceAccess = Mutex()
    internal val guideCapture = MutableStateFlow<GuideCapture?>(null)
    internal val guideScreenshot = MutableStateFlow<GuideScreenshot?>(null)
    internal val guidePhase = MutableStateFlow<GuidePhase?>(null)
    internal val guideUnlocked = MutableStateFlow(false)
    internal val guideForeground = MutableStateFlow(false)
    internal val guideStatus = MutableStateFlow("")
    internal val lastGuideIntent = MutableStateFlow("")
    internal var guideCaptionRequest: GuideCaptionRequest? = null
    internal val guideRequests = Channel<GuideRequest>(Channel.CONFLATED)
    private val guideSettings by lazy { getSharedPreferences("screen_guide", MODE_PRIVATE) }
    internal val guideVisualEnabled by lazy { MutableStateFlow(guideSettings.getBoolean("visual_enabled", false)) }
    internal val guideWake by lazy { GuideWakeStartup(this) }
    internal var guideWakePaused: Boolean
        get() = guideSettings.getBoolean("wake_paused", false)
        set(paused) = guideSettings.edit().putBoolean("wake_paused", paused).apply()

    internal fun setGuideVisualEnabled(enabled: Boolean) {
        guideSettings.edit().putBoolean("visual_enabled", enabled).apply()
        guideVisualEnabled.value = enabled
        if (!enabled) guideScreenshot.value = null
    }
    var firebaseReady = false
        private set

    override fun onCreate() {
        super.onCreate()
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            false,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) = clearGuideActivationIfDisabled()
            }
        )
        clearGuideActivationIfDisabled()
        memory.remember = history::append
        if (FirebaseApp.initializeApp(this) != null) {
            FirebaseAppCheck.getInstance().installAppCheckProviderFactory(appCheckProvider())
            firebaseReady = true
        }
    }

    internal fun guideEnabledInSettings(): Boolean {
        val component = ComponentName(this, RecallService::class.java)
        return Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == component }
    }

    internal fun clearGuideActivationIfDisabled() {
        if (!guideEnabledInSettings()) {
            guideSettings.edit().remove("welcomed").remove("wake_paused").apply()
        }
    }

    internal fun claimGuideWelcome(): Boolean {
        if (!guideEnabledInSettings() || guideSettings.getBoolean("welcomed", false)) return false
        guideSettings.edit().putBoolean("welcomed", true).apply()
        return true
    }

    internal fun reportGuideIntent(detail: String) {
        lastGuideIntent.value = detail
        if (BuildConfig.DEBUG) Log.d("GenieGuide", detail)
    }
}
