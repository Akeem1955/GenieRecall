package com.akimy.geniev2

import android.util.Log

internal inline fun guideDebug(message: () -> String) {
    if (BuildConfig.DEBUG) Log.d("GenieGuide", message())
}

private val resourceIdentifier = Regex("[A-Za-z0-9_.]+:id/[A-Za-z0-9_]{1,120}")
private val classIdentifier = Regex("[A-Za-z0-9_.\$]{1,100}")

internal fun ControlTarget.diagnosticNode(): String {
    val resource = viewId?.takeIf(resourceIdentifier::matches) ?: "-"
    val className = role.takeIf(classIdentifier::matches) ?: "-"
    val nodePath = path.joinToString(".").ifBlank { "root" }
    return "viewId=$resource role=$className path=$nodePath"
}
