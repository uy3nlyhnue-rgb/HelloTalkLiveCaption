package com.hellotalk.livecaption.audio

import kotlin.math.sqrt

/**
 * Lightweight Adaptive Energy VAD (Voice Activity Detector) running directly on 16kHz PCM chunks.
 * Detects natural speech-to-silence pauses (>1.4s) to separate speaker turns visually in Voice Rooms,
 * and detects short silence (>1.1s) to auto-stop Tap-to-Speak Vietnamese Push-to-Speak mode.
 */
class SmartVadDetector(
    private val turnPauseMs: Long = 1400L,
    private val pttAutoStopSilenceMs: Long = 1100L
) {
    private var noiseFloor = 220.0
    private var speechActive = false
    private var hadSpeechSinceLastTurn = false
    private var silenceStartMs = 0L
    private var speechStartMs = 0L
    private var turnCallbackFired = false

    // PTT tracking
    private var pttHadSpeech = false
    private var pttSilenceStartMs = 0L

    /**
     * Process a 16-bit PCM chunk and return:
     * - turnPauseDetected: true exactly once when silence after real speech exceeds turnPauseMs
     * - pttShouldAutoStop: true when in PTT mode, speech occurred, then silence exceeded pttAutoStopSilenceMs
     */
    data class VadResult(
        val isSpeech: Boolean,
        val rms: Double,
        val turnPauseDetected: Boolean,
        val pttShouldAutoStop: Boolean
    )

    fun resetPtt() {
        pttHadSpeech = false
        pttSilenceStartMs = 0L
    }

    fun resetAll() {
        speechActive = false
        hadSpeechSinceLastTurn = false
        silenceStartMs = 0L
        speechStartMs = 0L
        turnCallbackFired = false
        resetPtt()
    }

    fun processChunk(buffer: ShortArray, readSize: Int, isPttMode: Boolean): VadResult {
        if (readSize <= 0) {
            return VadResult(false, 0.0, false, false)
        }

        var sumSquares = 0.0
        for (i in 0 until readSize) {
            val s = buffer[i].toDouble()
            sumSquares += s * s
        }
        val rms = sqrt(sumSquares / readSize)
        val now = System.currentTimeMillis()

        // Adaptive threshold above ambient noise floor
        val speechThreshold = (noiseFloor * 2.1).coerceIn(320.0, 2600.0)
        val isSpeechNow = rms > speechThreshold

        if (!isSpeechNow) {
            // Gently adapt noise floor downward/upward during quiet frames
            noiseFloor = noiseFloor * 0.96 + rms.coerceIn(100.0, 1200.0) * 0.04
        }

        var turnPauseDetected = false
        var pttShouldAutoStop = false

        if (isPttMode) {
            if (isSpeechNow) {
                pttHadSpeech = true
                pttSilenceStartMs = 0L
            } else if (pttHadSpeech) {
                if (pttSilenceStartMs == 0L) {
                    pttSilenceStartMs = now
                } else if (now - pttSilenceStartMs >= pttAutoStopSilenceMs) {
                    pttShouldAutoStop = true
                    pttHadSpeech = false
                    pttSilenceStartMs = 0L
                }
            }
        } else {
            if (isSpeechNow) {
                if (!speechActive) {
                    speechActive = true
                    speechStartMs = now
                }
                if (now - speechStartMs >= 250L) {
                    hadSpeechSinceLastTurn = true
                }
                silenceStartMs = 0L
                turnCallbackFired = false
            } else {
                speechActive = false
                if (hadSpeechSinceLastTurn && !turnCallbackFired) {
                    if (silenceStartMs == 0L) {
                        silenceStartMs = now
                    } else if (now - silenceStartMs >= turnPauseMs) {
                        turnPauseDetected = true
                        turnCallbackFired = true
                        hadSpeechSinceLastTurn = false
                    }
                }
            }
        }

        return VadResult(
            isSpeech = isSpeechNow,
            rms = rms,
            turnPauseDetected = turnPauseDetected,
            pttShouldAutoStop = pttShouldAutoStop
        )
    }
}
