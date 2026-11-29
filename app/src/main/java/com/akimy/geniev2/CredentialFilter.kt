package com.akimy.geniev2

/** Conservative English credential cues, including labels separated from values in the UI tree. */
internal object CredentialFilter {
    private val cue = Regex(
        """\b(?:one[ -]time (?:pass(?:word|code)|code)|verification code|authentication code|security code|passcode|password|otp)\b""",
        RegexOption.IGNORE_CASE
    )

    fun excludes(text: CharSequence?): Boolean = text != null && cue.containsMatchIn(text)
}
