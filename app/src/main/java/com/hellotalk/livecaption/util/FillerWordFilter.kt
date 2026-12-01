package com.hellotalk.livecaption.util

import java.util.regex.Pattern

object FillerWordFilter {
    // Common spoken filler words and verbal pauses in English
    private val FILLER_PATTERNS = listOf(
        Pattern.compile("\\b(um+|uh+|er+|ah+|eh+)\\b", Pattern.CASE_INSENSITIVE),
        Pattern.compile("\\b(you know|i mean|sort of|kind of)\\b", Pattern.CASE_INSENSITIVE)
    )

    // Repeated stutter words e.g. "I I want" -> "I want", "the the" -> "the"
    private val REPEATED_WORD_PATTERN = Pattern.compile("\\b(\\w+)\\s+\\1\\b", Pattern.CASE_INSENSITIVE)

    fun clean(text: String, enabled: Boolean): String {
        if (!enabled || text.isBlank()) return text

        var result = text
        for (pattern in FILLER_PATTERNS) {
            result = pattern.matcher(result).replaceAll("")
        }

        // Clean repeated words
        result = REPEATED_WORD_PATTERN.matcher(result).replaceAll("$1")

        // Clean up excess whitespace
        result = result.replace(Regex("\\s{2,}"), " ").trim()

        return result
    }
}
