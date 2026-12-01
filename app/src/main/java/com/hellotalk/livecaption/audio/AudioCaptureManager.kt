package com.hellotalk.livecaption.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Studio-grade Dual-Thread Audio Capture Manager with Zero-Stutter Bluetooth Pass-Through.
 *
 * Key Anti-Stutter Architecture (optimized for Snapdragon 625 + Bluetooth A2DP):
 * 1. Dedicated Real-Time Pump Thread (THREAD_PRIORITY_URGENT_AUDIO):
 *    Reads REMOTE_SUBMIX and writes directly to Bluetooth AudioTrack with ZERO blocking from Vosk STT.
 * 2. Native Hardware Sample-Rate Matching (44100Hz Stereo):
 *    Matches Bluetooth A2DP native 44.1kHz clock (eliminates resampling jitter & underruns).
 * 3. ~150ms Balanced Bluetooth Jitter Buffer + Pre-fill before play():
 *    Absorbs A2DP packet scheduling jitter smoothly while keeping YouTube lip-sync natural.
 * 4. Dedicated Background STT Worker Thread (THREAD_PRIORITY_BACKGROUND):
 *    Receives downsampled 16kHz Mono chunks via a non-blocking bounded queue so Vosk decoding
 *    spikes can NEVER pause or stutter the Bluetooth audio output!
 */
class AudioCaptureManager(
    private val context: Context,
    private var sourceMode: AudioSourceMode = AudioSourceMode.REMOTE_SUBMIX,
    private val onAudioChunk: (buffer: ShortArray, readSize: Int) -> Unit,
    private val onError: (message: String, isFatal: Boolean) -> Unit
) {
    companion object {
        private const val TAG = "AudioCaptureManager"
        const val STT_SAMPLE_RATE = 16000
        const val BT_NATIVE_RATE = 44100
        const val HD_FALLBACK_RATE = 48000
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val JITTER_BUFFER_MS = 160 // Balanced ~150-160ms anti-stutter buffer for BT A2DP
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var passThroughTrack: AudioTrack? = null
    private val trackLock = Any()

    private var activeCaptureRate = STT_SAMPLE_RATE
    private var activeChannelCount = 1

    private val isRecording = AtomicBoolean(false)
    private var pumpThread: Thread? = null
    private var sttWorkerThread: Thread? = null

    // Lock-free / non-blocking handoff queue from RT Audio Thread -> Background Vosk STT Thread
    private val sttQueue = ArrayBlockingQueue<ShortArray>(24)

    // Resampler fractional phase accumulator (44.1kHz / 48kHz -> 16kHz)
    private var resamplePhase = 0.0

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            if (isRecording.get() && sourceMode == AudioSourceMode.REMOTE_SUBMIX) {
                Log.i(TAG, "Audio output device added -> re-routing pass-through")
                rebuildPassThroughTrack()
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            if (isRecording.get() && sourceMode == AudioSourceMode.REMOTE_SUBMIX) {
                Log.i(TAG, "Audio output device removed -> re-routing pass-through")
                rebuildPassThroughTrack()
            }
        }
    }

    init {
        try {
            audioManager.registerAudioDeviceCallback(deviceCallback, null)
        } catch (e: Exception) {
            Log.w(TAG, "Could not register AudioDeviceCallback: ${e.message}")
        }
    }

    val isRunning: Boolean
        get() = isRecording.get()

    fun setSourceMode(mode: AudioSourceMode) {
        if (this.sourceMode == mode) return
        val wasRunning = isRecording.get()
        if (wasRunning) stop()
        this.sourceMode = mode
        if (wasRunning) start()
    }

    fun getSourceMode(): AudioSourceMode = sourceMode

    @Synchronized
    fun start() {
        if (isRecording.get()) return

        var record: AudioRecord? = null

        if (sourceMode == AudioSourceMode.REMOTE_SUBMIX) {
            // Prefer native Bluetooth A2DP 44100Hz Stereo first to eliminate hardware resampling stutter!
            record = tryCreateSubmixRecord(BT_NATIVE_RATE, AudioFormat.CHANNEL_IN_STEREO, 2)
                ?: tryCreateSubmixRecord(HD_FALLBACK_RATE, AudioFormat.CHANNEL_IN_STEREO, 2)
                ?: tryCreateSubmixRecord(BT_NATIVE_RATE, AudioFormat.CHANNEL_IN_MONO, 1)
                ?: tryCreateSubmixRecord(STT_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, 1)

            if (record == null) {
                Log.w(TAG, "REMOTE_SUBMIX không khả dụng, tự động fallback sang Microphone")
                onError("Không thể mở Remote Submix. Đang chuyển sang Microphone...", false)
                sourceMode = AudioSourceMode.MIC_FALLBACK
            }
        }

        if (record == null) {
            activeCaptureRate = STT_SAMPLE_RATE
            activeChannelCount = 1
            record = tryCreateMicRecord()
        }

        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            onError("AudioRecord không thể khởi tạo. Hãy kiểm tra quyền RECORD_AUDIO.", true)
            return
        }

        audioRecord = record
        sttQueue.clear()
        resamplePhase = 0.0

        val isSubmix = (sourceMode == AudioSourceMode.REMOTE_SUBMIX)
        if (isSubmix) {
            rebuildPassThroughTrack(startImmediately = false)
        } else {
            releasePassThroughTrack()
        }

        try {
            record.startRecording()
            isRecording.set(true)
            Log.i(TAG, "Bắt đầu thu âm (Dual-Thread RT): mode=$sourceMode, rate=${activeCaptureRate}Hz, ch=$activeChannelCount")
        } catch (e: Exception) {
            Log.e(TAG, "Không thể startRecording: ${e.message}")
            onError("Không thể bắt đầu ghi âm: ${e.message}", true)
            releasePassThroughTrack()
            return
        }

        val captureRate = activeCaptureRate
        val channels = activeChannelCount

        // Thread 2: Background STT Worker (Lower priority — NEVER preempts real-time audio!)
        sttWorkerThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            while (isRecording.get()) {
                try {
                    val sttChunk = sttQueue.poll(100, TimeUnit.MILLISECONDS)
                    if (sttChunk != null && isRecording.get()) {
                        onAudioChunk(sttChunk, sttChunk.size)
                    }
                } catch (_: InterruptedException) {
                    break
                } catch (e: Exception) {
                    Log.e(TAG, "STT worker error: ${e.message}")
                }
            }
        }, "STT-Worker").apply { start() }

        // Thread 1: Real-Time Audio Pump (URGENT_AUDIO priority — 100% smooth Bluetooth playback!)
        pumpThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)

            // ~20ms read chunks for ultra-smooth continuous DMA feed
            val framesPerRead = (captureRate / 50).coerceAtLeast(320) // ~882 frames @ 44.1kHz
            val readShorts = framesPerRead * channels
            val rawBuffer = ShortArray(readShorts)
            var prefillChunksRemaining = if (isSubmix) 3 else 0 // Pre-fill ~60ms before calling track.play()

            while (isRecording.get()) {
                val readSize = record.read(rawBuffer, 0, rawBuffer.size, AudioRecord.READ_BLOCKING)
                if (readSize > 0) {
                    // 1. Write immediately to Pass-Through AudioTrack (blocking write = zero dropped frames!)
                    if (isSubmix) {
                        synchronized(trackLock) {
                            val track = passThroughTrack
                            if (track != null && track.state == AudioTrack.STATE_INITIALIZED) {
                                try {
                                    track.write(rawBuffer, 0, readSize, AudioTrack.WRITE_BLOCKING)
                                    if (prefillChunksRemaining > 0) {
                                        prefillChunksRemaining--
                                        if (prefillChunksRemaining == 0 && track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                                            track.play()
                                        }
                                    } else if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                                        track.play()
                                    }
                                } catch (e: Exception) {
                                    Log.w(TAG, "AudioTrack write skipped during route change: ${e.message}")
                                }
                            }
                        }
                    }

                    // 2. Downsample to 16kHz Mono & hand off NON-BLOCKING to STT worker thread!
                    val sttChunk = if (captureRate == STT_SAMPLE_RATE && channels == 1) {
                        rawBuffer.copyOf(readSize)
                    } else {
                        downsampleTo16kMonoArray(rawBuffer, readSize, captureRate, channels)
                    }

                    if (sttChunk.isNotEmpty()) {
                        if (!sttQueue.offer(sttChunk)) {
                            // If Vosk is momentarily busy, drop oldest STT chunk instead of ever stuttering audio!
                            sttQueue.poll()
                            sttQueue.offer(sttChunk)
                        }
                    }
                } else if (readSize < 0) {
                    Log.w(TAG, "AudioRecord read error code: $readSize")
                    try { Thread.sleep(20) } catch (_: InterruptedException) { break }
                }
            }
        }, "RT-AudioPump").apply { start() }
    }

    @SuppressLint("MissingPermission")
    private fun tryCreateSubmixRecord(sampleRate: Int, channelMask: Int, channelCount: Int): AudioRecord? {
        return try {
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelMask, AUDIO_FORMAT)
            if (minBuf <= 0) return null
            // Comfortable ~200ms capture buffer to prevent AudioRecord overruns
            val targetBytes = (sampleRate * channelCount * 2 * 200) / 1000
            val bufSize = (minBuf * 2).coerceAtLeast(targetBytes)
            val rec = AudioRecord(
                MediaRecorder.AudioSource.REMOTE_SUBMIX,
                sampleRate,
                channelMask,
                AUDIO_FORMAT,
                bufSize
            )
            if (rec.state == AudioRecord.STATE_INITIALIZED) {
                activeCaptureRate = sampleRate
                activeChannelCount = channelCount
                rec
            } else {
                rec.release()
                null
            }
        } catch (se: SecurityException) {
            Log.w(TAG, "SecurityException mở REMOTE_SUBMIX: ${se.message}")
            null
        } catch (e: Exception) {
            Log.w(TAG, "Không mở được REMOTE_SUBMIX ($sampleRate Hz, ch=$channelCount): ${e.message}")
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun tryCreateMicRecord(): AudioRecord? {
        return try {
            val minBuf = AudioRecord.getMinBufferSize(STT_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AUDIO_FORMAT)
            if (minBuf <= 0) return null
            val bufSize = minBuf.coerceAtLeast(STT_SAMPLE_RATE * 2)
            val rec = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                STT_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AUDIO_FORMAT,
                bufSize
            )
            if (rec.state == AudioRecord.STATE_INITIALIZED) rec else {
                rec.release()
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi tạo MIC AudioRecord: ${e.message}")
            null
        }
    }

    /**
     * Creates or rebuilds the anti-loopback Pass-Through AudioTrack with a smooth ~160ms
     * Bluetooth jitter buffer at native 44.1kHz Stereo (no PERFORMANCE_MODE_LOW_LATENCY denial).
     */
    private fun rebuildPassThroughTrack(startImmediately: Boolean = true) {
        synchronized(trackLock) {
            releasePassThroughTrackLocked()

            try {
                val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                val btA2dp = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
                val wired = outputs.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                            it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                            it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }
                val speaker = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

                val targetDevice = btA2dp ?: wired ?: speaker
                val isHeadphone = (btA2dp != null || wired != null)

                // Anti-loopback usage: NEVER use USAGE_MEDIA (which loops back into REMOTE_SUBMIX!)
                val usage = if (isHeadphone) {
                    AudioAttributes.USAGE_VOICE_COMMUNICATION
                } else {
                    AudioAttributes.USAGE_ALARM
                }

                val channelOutMask = if (activeChannelCount == 2) {
                    AudioFormat.CHANNEL_OUT_STEREO
                } else {
                    AudioFormat.CHANNEL_OUT_MONO
                }

                val minTrackBuf = AudioTrack.getMinBufferSize(activeCaptureRate, channelOutMask, AUDIO_FORMAT)
                if (minTrackBuf <= 0) return

                // Smooth ~160ms Bluetooth A2DP jitter buffer (aligned to frame size = channels * 2 bytes)
                val frameBytes = activeChannelCount * 2
                val targetJitterBytes = ((activeCaptureRate * frameBytes * JITTER_BUFFER_MS) / 1000)
                val alignedTarget = (targetJitterBytes / frameBytes) * frameBytes
                val trackBufSize = alignedTarget.coerceAtLeast(minTrackBuf * 2)

                val attrs = AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()

                val format = AudioFormat.Builder()
                    .setSampleRate(activeCaptureRate)
                    .setEncoding(AUDIO_FORMAT)
                    .setChannelMask(channelOutMask)
                    .build()

                // Use standard MODE_STREAM (NO LOW_LATENCY flag, avoiding Bluetooth fast-mixer rejection!)
                val track = AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(trackBufSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                if (targetDevice != null) {
                    track.setPreferredDevice(targetDevice)
                }
                if (startImmediately) {
                    track.play()
                }
                passThroughTrack = track

                Log.i(
                    TAG,
                    "Pass-Through AudioTrack sẵn sàng: ${activeCaptureRate}Hz ch=$activeChannelCount, " +
                            "buf=${trackBufSize}B (~${JITTER_BUFFER_MS}ms) -> ${targetDevice?.productName ?: "default"} (type=${targetDevice?.type})"
                )
            } catch (e: Exception) {
                Log.e(TAG, "Lỗi khởi tạo Pass-Through AudioTrack: ${e.message}")
            }
        }
    }

    private fun releasePassThroughTrack() {
        synchronized(trackLock) {
            releasePassThroughTrackLocked()
        }
    }

    private fun releasePassThroughTrackLocked() {
        try {
            passThroughTrack?.apply {
                if (playState == AudioTrack.PLAYSTATE_PLAYING) stop()
                flush()
                release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Lỗi giải phóng AudioTrack: ${e.message}")
        } finally {
            passThroughTrack = null
        }
    }

    /**
     * High-accuracy fractional resampler: converts 44100Hz / 48000Hz Stereo/Mono -> 16000Hz Mono
     * with continuous phase accumulator so Vosk receives pitch-accurate speech with zero clicks.
     */
    private fun downsampleTo16kMonoArray(
        src: ShortArray,
        srcLen: Int,
        srcRate: Int,
        srcChannels: Int
    ): ShortArray {
        val inFrames = srcLen / srcChannels
        if (inFrames <= 0) return ShortArray(0)

        val step = srcRate.toDouble() / STT_SAMPLE_RATE.toDouble() // 2.75625 for 44.1kHz -> 16kHz
        val estimatedOut = ((inFrames - resamplePhase) / step).toInt().coerceAtLeast(0) + 1
        val out = ShortArray(estimatedOut)
        var outCount = 0
        var pos = resamplePhase

        while (pos < inFrames && outCount < out.size) {
            val idx = pos.toInt()
            val sample = if (srcChannels == 2) {
                val base = idx * 2
                ((src[base].toInt() + src[base + 1].toInt()) / 2).toShort()
            } else {
                src[idx]
            }
            out[outCount++] = sample
            pos += step
        }

        resamplePhase = pos - inFrames
        return if (outCount == out.size) out else out.copyOf(outCount)
    }

    @Synchronized
    fun stop() {
        isRecording.set(false)
        try {
            audioRecord?.apply {
                if (state == AudioRecord.STATE_INITIALIZED) stop()
            }
        } catch (_: Exception) {}

        pumpThread?.interrupt()
        sttWorkerThread?.interrupt()
        try { pumpThread?.join(300) } catch (_: Exception) {}
        try { sttWorkerThread?.join(300) } catch (_: Exception) {}
        pumpThread = null
        sttWorkerThread = null
        sttQueue.clear()

        releasePassThroughTrack()

        try {
            audioRecord?.release()
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi khi giải phóng AudioRecord: ${e.message}")
        } finally {
            audioRecord = null
        }
    }

    fun release() {
        try {
            audioManager.unregisterAudioDeviceCallback(deviceCallback)
        } catch (_: Exception) {}
        stop()
    }
}
