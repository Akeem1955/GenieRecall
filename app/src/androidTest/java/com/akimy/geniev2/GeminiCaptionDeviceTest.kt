package com.akimy.geniev2

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GeminiCaptionDeviceTest {
    @Test fun cloudCaptionsReturnForBundledAudio() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("geminiCaptionSmoke") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as GenieApp
        assertTrue("Configure Firebase before running the live caption test", app.firebaseReady)
        val uri = Uri.parse("android.resource://${app.packageName}/${R.raw.genie}")
        val started = SystemClock.elapsedRealtime()
        val captions = captionVideo(app, app.offlineSpeech, uri, VideoCaptionEngine.GEMINI, {}) {}
        Log.i("GeminiCaptionSmoke", "Completed in ${SystemClock.elapsedRealtime() - started} ms with ${captions.size} cues")
        assertTrue("Gemini must return timed captions for the bundled speech clip", captions.isNotEmpty() && captions.all { it.endMs > it.startMs })
    }
}
