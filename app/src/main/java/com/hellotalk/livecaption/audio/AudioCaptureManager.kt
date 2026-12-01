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
import android.os.Build
import android.util.Log
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

/**
 * High-performance Audio Capture Manager with HD 48kHz Stereo Pass-Through for REMOTE_SUBMIX.
 *
 * Why Pass-Through is needed:
 * On Android 8.1+ (MIUI), opening MediaRecorder.AudioSource.REMOTE_SUBMIX captures internal
 * STREAM_MUSIC (YouTube, media, voice apps) cleanly, but Android's AudioPolicy redirects
 * STREAM_MUSIC away from Bluetooth/Speaker into the virtual submix pipe.
 *
 * Solution:
 * - Captures REMOTE_SUBMIX at 48kHz Stereo (fallback 48kHz Mono / 16kHz Mono).
 * - Immediately plays the raw 48kHz Stereo audio out to Bluetooth A2DP / Wired Headset via
 *   USAGE_VOICE_COMMUNICATION + setPreferredDevice (which routes directly to bt_a2dp and NEVER
 *   loops back into remote_submix!), or to Speaker via USAGE_ALARM + setPreferredDevice when no
 *   headphones are attached.
 * - Downsamples 48kHz Stereo -> 16kHz Mono on the fly (<0.2ms CPU) for Vosk STT & Smart VAD.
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
        const val HD_SAMPLE_RATE = 48000
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var audioRecord: AudioRecord? = null
    private var passThroughTrack: AudioTrack? = null
    private var activeCaptureRate = STT_SAMPLE_RATE
    private var activeChannelCount = 1

    private val isRecording = AtomicBoolean(false)
    private var captureJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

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
            // Try HD 48kHz Stereo -> 48kHz Mono -> 16kHz Mono for REMOTE_SUBMIX
            record = tryCreateSubmixRecord(HD_SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, 2)
                ?: tryCreateSubmixRecord(HD_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, 1)
                ?: tryCreateSubmixRecord(STT_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, 1)

            if (record == null) {
                Log.w(TAG, "REMOTE_SUBMIX không khả dụng, tự động fallback sang Microphone")
                onError("Không thể mở Remote Submix. Đang chuyển sang Microphone...", false)
                sourceMode = AudioSourceMode.MIC_FALLBACK
            }
        }

        if (record == null) {
            // Standard 16kHz Mono Microphone capture
            activeCaptureRate = STT_SAMPLE_RATE
            activeChannelCount = 1
            record = tryCreateMicRecord()
        }

        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            onError("AudioRecord không thể khởi tạo. Hãy kiểm tra quyền RECORD_AUDIO.", true)
            return
        }

        audioRecord = record

        // Initialize HD Pass-Through AudioTrack ONLY when capturing REMOTE_SUBMIX
        if (sourceMode == AudioSourceMode.REMOTE_SUBMIX) {
            rebuildPassThroughTrack()
        } else {
            releasePassThroughTrack()
        }

        try {
            record.startRecording()
            isRecording.set(true)
            Log.i(TAG, "Bắt đầu thu âm: mode=$sourceMode, rate=${activeCaptureRate}Hz, ch=$activeChannelCount")
        } catch (e: Exception) {
            Log.e(TAG, "Không thể startRecording: ${e.message}")
            onError("Không thể bắt đầu ghi âm: ${e.message}", true)
            releasePassThroughTrack()
            return
        }

        val captureRate = activeCaptureRate
        val channels = activeChannelCount
        val isSubmix = (sourceMode == AudioSourceMode.REMOTE_SUBMIX)

        captureJob = scope.launch {
            // Read chunk size tuned for ~20-32ms latency (smooth real-time pass-through to Bluetooth!)
            val readShorts = if (captureRate == HD_SAMPLE_RATE) {
                if (channels == 2) 1920 else 960 // 20ms at 48kHz
            } else {
                1024 // 64ms at 16kHz
            }

            val rawBuffer = ShortArray(readShorts)
            val downsampledBuffer = ShortArray(1024)

            while (isRecording.get() && isActive) {
                val readSize = record.read(rawBuffer, 0, rawBuffer.size)
                if (readSize > 0) {
                    // 1. Immediately write raw HD audio to Bluetooth / Speaker Pass-Through (zero lag!)
                    if (isSubmix) {
                        val track = passThroughTrack
                        if (track != null && track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                            try {
                                track.write(rawBuffer, 0, readSize, AudioTrack.WRITE_NON_BLOCKING)
                            } catch (_: Exception) {
                                // Track may be rebuilding during Bluetooth switch
                            }
                        }
                    }

                    // 2. Feed 16kHz Mono PCM to Vosk STT & Smart VAD
                    if (captureRate == STT_SAMPLE_RATE && channels == 1) {
                        onAudioChunk(rawBuffer, readSize)
                    } else {
                        val sttCount = downsampleTo16kMono(rawBuffer, readSize, captureRate, channels, downsampledBuffer)
                        if (sttCount > 0) {
                            onAudioChunk(downsampledBuffer, sttCount)
                        }
                    }
                } else if (readSize < 0) {
                    Log.w(TAG, "AudioRecord read error code: $readSize")
                    delay(40)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun tryCreateSubmixRecord(sampleRate: Int, channelMask: Int, channelCount: Int): AudioRecord? {
        return try {
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelMask, AUDIO_FORMAT)
            if (minBuf <= 0) return null
            val bufSize = (minBuf * 2).coerceAtLeast(sampleRate * channelCount / 5)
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
     * Creates or rebuilds the anti-loopback Pass-Through AudioTrack:
     * - Bluetooth A2DP / Wired Headset connected -> USAGE_VOICE_COMMUNICATION + setPreferredDevice
     *   (verified via dumpsys audio to route strictly to bt_a2dp and NEVER back into remote_submix!)
     * - Phone Speaker only -> USAGE_ALARM + setPreferredDevice(TYPE_BUILTIN_SPEAKER)
     *   (routes loudly to bottom speaker and NEVER back into remote_submix!)
     */
    @Synchronized
    private fun rebuildPassThroughTrack() {
        releasePassThroughTrack()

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
            val trackBufSize = (minTrackBuf * 2).coerceAtLeast(activeCaptureRate * activeChannelCount / 10)

            val attrs = AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()

            val format = AudioFormat.Builder()
                .setSampleRate(activeCaptureRate)
                .setEncoding(AUDIO_FORMAT)
                .setChannelMask(channelOutMask)
                .build()

            val builder = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(trackBufSize)
                .setTransferMode(AudioTrack.MODE_STREAM)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            }

            val track = builder.build()
            if (targetDevice != null) {
                track.setPreferredDevice(targetDevice)
            }
            track.play()
            passThroughTrack = track

            Log.i(
                TAG,
                "Pass-Through AudioTrack sẵn sàng: ${activeCaptureRate}Hz ch=$activeChannelCount -> " +
                        "${targetDevice?.productName ?: "default"} (type=${targetDevice?.type}, usage=$usage)"
            )
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi khởi tạo Pass-Through AudioTrack: ${e.message}")
        }
    }

    @Synchronized
    private fun releasePassThroughTrack() {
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
     * Fast low-CPU downsampler: converts 48kHz Stereo/Mono -> 16kHz Mono for Vosk STT.
     */
    private fun downsampleTo16kMono(
        src: ShortArray,
        srcLen: Int,
        srcRate: Int,
        srcChannels: Int,
        dst: ShortArray
    ): Int {
        val ratio = (srcRate / STT_SAMPLE_RATE).coerceAtLeast(1) // 3 for 48kHz -> 16kHz
        val step = ratio * srcChannels // 6 shorts per output sample for 48kHz stereo
        var outIdx = 0
        var i = 0
        while (i + step <= srcLen && outIdx < dst.size) {
            var sum = 0
            for (k in 0 until step) {
                sum += src[i + k].toInt()
            }
            dst[outIdx++] = (sum / step).toShort()
            i += step
        }
        return outIdx
    }

    @Synchronized
    fun stop() {
        isRecording.set(false)
        captureJob?.cancel()
        captureJob = null
        releasePassThroughTrack()
        try {
            audioRecord?.apply {
                if (state == AudioRecord.STATE_INITIALIZED) stop()
                release()
            }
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
        scope.cancel()
    }
}
