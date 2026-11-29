package com.akimy.geniev2

internal class EvidencePrivacy {
    private val aliases = linkedMapOf<String, String>()

    fun redact(raw: String): String {
        if (CredentialFilter.excludes(raw)) return ""
        var text = email.replace(raw, "[email removed]")
        text = url.replace(text, "[link removed]")
        text = address.replace(text, "[address removed]")
        text = identifiers.replace(text, "[number removed]")
        return names.replace(text) { match ->
            aliases.getOrPut(match.value.lowercase()) { "Person ${aliases.size + 1}" }
        }.trim()
    }

    companion object {
        private val email = Regex("""[\p{L}0-9._%+-]+@[\p{L}0-9.-]+\.[\p{L}]{2,}""")
        private val url = Regex("""(?i)\b(?:https?://|www\.)\S+""")
        private val address = Regex("""(?i)\b\d{1,6}\s+[\p{L}][\p{L}0-9 .'-]{1,45}\s+(?:street|avenue|road|lane|drive|boulevard|close)\b""")
        private val identifiers = Regex("""(?<![\p{L}\d])(?:\+?\d(?:[(). -]*\d){5,}|\p{Lu}{2}\d{2}(?:[ -]*[A-Z0-9]){10,30})(?![\p{L}\d])""")
        // Person-shaped text in speaker labels or direct introductions. Export includes a review step.
        private val names = Regex("""(?:(?<=^)|(?<=\n)|(?<=• ))\p{Lu}[\p{L}'’-]+(?:[ ]\p{Lu}[\p{L}'’-]+){0,2}(?=:\s)|(?<=(?i:my name is ))\p{Lu}[\p{L}'’-]+(?: \p{Lu}[\p{L}'’-]+){0,2}""")
    }
}
