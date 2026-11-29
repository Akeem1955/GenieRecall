package com.akimy.geniev2

import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.ModelDownloadListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

internal const val VIDEO_SPEECH_LANGUAGE = "en-US"

internal fun englishSpeechRequest() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    putExtra(RecognizerIntent.EXTRA_LANGUAGE, VIDEO_SPEECH_LANGUAGE)
}

@RequiresApi(33)
internal suspend fun installAndroidEnglishSpeechPack(
    context: Context,
    report: (String) -> Unit
) = withContext(Dispatchers.Main.immediate) {
    val app = context.applicationContext
    if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(app)) {
        throw VideoCaptionException("On-device Android STT is unavailable on this phone.")
    }
    val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(app)
    val request = englishSpeechRequest()
    try {
        val installed = withTimeoutOrNull(120_000) {
            report("Checking the Android English speech pack…")
            if (recognizer.hasEnglishSpeechPack(app, request)) return@withTimeoutOrNull true
            report("Downloading the Android English speech pack…")
            if (Build.VERSION.SDK_INT >= 34) {
                val immediate = recognizer.requestEnglishPack(app, request, report)
                if (immediate) return@withTimeoutOrNull true
            } else {
                recognizer.triggerModelDownload(request)
            }
            report("Waiting for Android to finish installing English…")
            while (!recognizer.hasEnglishSpeechPack(app, request)) delay(3_000)
            true
        }
        if (installed != true) {
            throw VideoCaptionException("Android hasn’t finished installing English. Try again after its download completes.")
        }
        report("Android English speech pack is ready.")
    } finally {
        recognizer.destroy()
    }
}

@RequiresApi(34)
private suspend fun SpeechRecognizer.requestEnglishPack(
    context: Context,
    request: Intent,
    report: (String) -> Unit
): Boolean {
    val result = CompletableDeferred<Boolean>()
    triggerModelDownload(request, context.mainExecutor, object : ModelDownloadListener {
        override fun onProgress(completedPercent: Int) {
            if (result.isActive) report("Downloading the Android English speech pack… $completedPercent%")
        }
        override fun onSuccess() { result.complete(true) }
        override fun onScheduled() { result.complete(false) }
        override fun onError(error: Int) {
            if (error == SpeechRecognizer.ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS) {
                triggerModelDownload(request)
                result.complete(false)
            } else {
                result.completeExceptionally(VideoCaptionException("Android couldn't download the English speech pack (error $error)."))
            }
        }
    })
    return try {
        result.await()
    } finally {
        result.cancel()
    }
}

@RequiresApi(33)
private suspend fun SpeechRecognizer.hasEnglishSpeechPack(context: Context, request: Intent): Boolean {
    val result = CompletableDeferred<Boolean>()
    checkRecognitionSupport(request, context.mainExecutor, object : RecognitionSupportCallback {
        override fun onSupportResult(support: RecognitionSupport) {
            val installed = support.installedOnDeviceLanguages.any { tag ->
                Locale.forLanguageTag(tag.replace('_', '-')).toLanguageTag().equals(VIDEO_SPEECH_LANGUAGE, true)
            }
            result.complete(installed)
        }
        override fun onError(error: Int) { result.complete(false) }
    })
    return withTimeoutOrNull(5_000) { result.await() } == true
}
