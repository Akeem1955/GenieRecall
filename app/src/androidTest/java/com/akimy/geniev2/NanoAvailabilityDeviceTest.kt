package com.akimy.geniev2

import android.content.Intent
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.Firebase
import com.google.firebase.ai.DownloadStatus
import com.google.firebase.ai.InferenceMode
import com.google.firebase.ai.OnDeviceConfig
import com.google.firebase.ai.OnDeviceModelOption
import com.google.firebase.ai.OnDeviceModelStatus
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.PublicPreviewAPI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(PublicPreviewAPI::class)
@RunWith(AndroidJUnit4::class)
class NanoAvailabilityDeviceTest {
    @Test fun triesEveryNanoCategoryOnTheDevice() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("nanoDeviceProbe") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as GenieApp
        assertTrue("Configure Firebase before probing Nano", app.firebaseReady)
        val activity = instrumentation.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val categories = listOf(
            "STABLE" to OnDeviceModelOption.STABLE,
            "PREVIEW_FAST" to OnDeviceModelOption.PREVIEW_FAST,
            "PREVIEW" to OnDeviceModelOption.PREVIEW
        )
        fun report(detail: String) {
            instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\n$detail\n") })
        }

        try {
            assertTrue("Open Genie in the foreground for the Nano probe",
                withTimeoutOrNull(5_000) { app.guideForeground.first { it } } == true)
            for ((name, option) in categories) {
                val model = Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
                    modelName = "gemini-3.5-flash-lite",
                    onDeviceConfig = OnDeviceConfig(mode = InferenceMode.ONLY_ON_DEVICE, modelOption = option)
                )
                val extension = model.onDeviceExtension
                var status = withTimeoutOrNull(15_000) { extension?.checkStatus() }
                report("$name availability ${status ?: if (extension == null) "MISSING_EXTENSION" else "TIMED_OUT"}")
                if (extension != null && status == OnDeviceModelStatus.DOWNLOADABLE) {
                    report("$name starting model download")
                    val download = withTimeoutOrNull(600_000) {
                        extension.download().first {
                            it is DownloadStatus.DownloadCompleted || it is DownloadStatus.DownloadFailed
                        }
                    }
                    report("$name download ${download?.javaClass?.simpleName ?: "TIMED_OUT"}")
                } else if (extension != null && status == OnDeviceModelStatus.DOWNLOADING) {
                    status = withTimeoutOrNull(600_000) {
                        while (extension.checkStatus().also { status = it } == OnDeviceModelStatus.DOWNLOADING) {
                            delay(2_000)
                        }
                        status
                    }
                    report("$name availability after download ${status ?: "TIMED_OUT"}")
                }
                val outcome = try {
                    withTimeoutOrNull(45_000) {
                        val response = model.generateContent("Reply with just the word READY.")
                        if (response.text.isNullOrBlank()) "EMPTY_REPLY" else "RETURNED_TEXT"
                    } ?: "TIMED_OUT"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    "FAILED ${error.javaClass.simpleName} ${error.message.orEmpty().lineSequence().firstOrNull().orEmpty()}"
                }
                report("$name on-device inference $outcome")
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
