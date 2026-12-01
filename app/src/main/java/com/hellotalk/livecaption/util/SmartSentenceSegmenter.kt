package com.hellotalk.livecaption.util

import kotlinx.coroutines.*

/**
 * Smart real-time sentence & clause segmenter modeled after flagship live-caption apps
 * (VoicePing, Transiz, eJOY, Google Live Transcribe).
 *
 * Solves Vosk's long-silence run-on issue by:
 * 1. Auto-committing a clause after a natural short breath pause (~850ms) when >= 4 words.
 * 2. Splitting long continuous speech (>= 12 words) cleanly before natural English connectors
 *    (and, but, because, so, when, while, if, actually, however, then, which, that...).
 * 3. Adding smart capitalization & question-mark detection (?) so Google Neural NMT translates
 *    questions into natural Vietnamese ("...không?", "...chưa?", "...sao?").
 */
class SmartSentenceSegmenter(
    private val scope: CoroutineScope,
    private val onActiveClauseChanged: (activeFormatted: String, rawWordCount: Int) -> Unit,
    private val onSentenceCommitted: (finalFormatted: String) -> Unit
) {
    companion object {
        private const val SHORT_PAUSE_COMMIT_MS = 850L
        private const val MIN_WORDS_FOR_PAUSE_COMMIT = 4
        private const val SOFT_SPLIT_WORD_COUNT = 12
        private const val HARD_SPLIT_WORD_COUNT = 16

        private val CLAUSE_CONNECTORS = setOf(
            "and", "but", "because", "so", "however", "actually", "although",
            "though", "while", "when", "where", "if", "unless", "since",
            "then", "therefore", "also", "anyway", "meanwhile", "which", "that",
            "honestly", "basically", "instead", "otherwise"
        )

        private val QUESTION_STARTERS = setOf(
            "who", "what", "where", "when", "why", "how",
            "do", "does", "did", "don't", "doesn't", "didn't",
            "is", "are", "am", "was", "were", "isn't", "aren't",
            "can", "could", "can't", "couldn't",
            "will", "would", "won't", "wouldn't",
            "should", "shouldn't", "have", "has", "had", "haven't", "hasn't",
            "may", "might", "shall"
        )

        private val QUESTION_ENDINGS = listOf(
            "right", "isn't it", "aren't you", "don't you", "didn't you",
            "can't you", "won't you", "do you", "did you", "are you", "is it", "or not"
        )
    }

    private var committedWordCount = 0
    private var lastPartialWords: List<String> = emptyList()
    private var pauseCommitJob: Job? = null

    fun onPartial(rawPartial: String, filterFillers: Boolean) {
        val cleaned = FillerWordFilter.clean(rawPartial, filterFillers).trim()
        if (cleaned.isBlank()) return

        val allWords = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (allWords.isEmpty()) return

        // If Vosk revised earlier words and shrank below committedWordCount, reset safely
        if (allWords.size < committedWordCount) {
            committedWordCount = 0
        }

        // Extract uncommitted tail
        var tail = allWords.drop(committedWordCount)
        if (tail.isEmpty()) return

        // Check if tail is long enough for natural clause splitting
        if (tail.size >= SOFT_SPLIT_WORD_COUNT) {
            val splitIndex = findBestSplitIndex(tail)
            if (splitIndex > 0) {
                val sentenceToCommit = formatSentence(tail.take(splitIndex).joinToString(" "), isFinal = true)
                committedWordCount += splitIndex
                tail = allWords.drop(committedWordCount)
                pauseCommitJob?.cancel()
                onSentenceCommitted(sentenceToCommit)
            }
        }

        lastPartialWords = allWords

        if (tail.isNotEmpty()) {
            val activeFormatted = formatSentence(tail.joinToString(" "), isFinal = false)
            onActiveClauseChanged(activeFormatted, tail.size)

            // Schedule short-pause auto-commit so speech commits cleanly at natural breath pauses
            schedulePauseCommit(tail)
        }
    }

    fun onFinal(rawFinal: String, filterFillers: Boolean) {
        pauseCommitJob?.cancel()
        val cleaned = FillerWordFilter.clean(rawFinal, filterFillers).trim()
        val allWords = if (cleaned.isBlank()) emptyList() else cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }

        if (allWords.isNotEmpty()) {
            val remaining = if (allWords.size > committedWordCount) {
                allWords.drop(committedWordCount)
            } else {
                emptyList()
            }

            if (remaining.isNotEmpty()) {
                // If remaining is very long, split cleanly into readable chunks
                var cursor = 0
                while (cursor < remaining.size) {
                    val slice = remaining.subList(cursor, remaining.size)
                    if (slice.size >= HARD_SPLIT_WORD_COUNT) {
                        val splitAt = findBestSplitIndex(slice).coerceAtLeast(10)
                        val chunk = formatSentence(slice.take(splitAt).joinToString(" "), isFinal = true)
                        onSentenceCommitted(chunk)
                        cursor += splitAt
                    } else {
                        val chunk = formatSentence(slice.joinToString(" "), isFinal = true)
                        onSentenceCommitted(chunk)
                        break
                    }
                }
            }
        }

        committedWordCount = 0
        lastPartialWords = emptyList()
    }

    fun reset() {
        pauseCommitJob?.cancel()
        committedWordCount = 0
        lastPartialWords = emptyList()
    }

    private fun schedulePauseCommit(currentTail: List<String>) {
        pauseCommitJob?.cancel()
        if (currentTail.size < MIN_WORDS_FOR_PAUSE_COMMIT) return

        val snapshotTail = currentTail.toList()
        val snapshotCommitted = committedWordCount
        pauseCommitJob = scope.launch(Dispatchers.Main) {
            delay(SHORT_PAUSE_COMMIT_MS)
            if (isActive && committedWordCount == snapshotCommitted && snapshotTail.isNotEmpty()) {
                val sentence = formatSentence(snapshotTail.joinToString(" "), isFinal = true)
                committedWordCount += snapshotTail.size
                onSentenceCommitted(sentence)
            }
        }
    }

    /**
     * Finds the best natural clause boundary before a connector word.
     * Returns index to split at (exclusive of first clause), or -1 if no split needed yet.
     */
    private fun findBestSplitIndex(words: List<String>): Int {
        // Prefer splitting before a connector between index 6 and size-3
        val minIdx = 6.coerceAtMost(words.size - 1)
        val maxIdx = (words.size - 3).coerceAtLeast(minIdx)
        for (i in maxIdx downTo minIdx) {
            val w = words[i].lowercase().replace(Regex("[^a-z']"), "")
            if (w in CLAUSE_CONNECTORS) {
                return i
            }
        }
        // Hard limit: force split at 13 words so line never becomes an unreadable wall of text
        if (words.size >= HARD_SPLIT_WORD_COUNT) {
            return 13
        }
        return -1
    }

    /**
     * Formats sentence with proper English capitalization and smart question-mark detection.
     */
    fun formatSentence(raw: String, isFinal: Boolean): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""

        // Fix standalone "i" and contractions ("i'm", "i've", "i'll", "i'd")
        var text = trimmed
            .replace(Regex("\\bi\\b"), "I")
            .replace(Regex("\\bi'(m|ve|ll|d)\\b", RegexOption.IGNORE_CASE)) { m ->
                "I'" + m.groupValues[1].lowercase()
            }

        // Capitalize first letter
        text = text.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }

        if (!isFinal) return text

        // Strip existing trailing punctuation before adding smart punctuation
        text = text.trimEnd('.', '?', '!', ',')
        if (text.isBlank()) return ""

        val lower = text.lowercase()
        val firstWord = lower.split(Regex("\\s+")).firstOrNull() ?: ""
        val isQuestion = (firstWord in QUESTION_STARTERS && text.split(" ").size >= 2) ||
                QUESTION_ENDINGS.any { lower.endsWith(" $it") || lower == it }

        return if (isQuestion) "$text?" else "$text."
    }
}
