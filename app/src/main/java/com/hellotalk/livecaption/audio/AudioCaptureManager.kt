package com.hellotalk.livecaption.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

class AudioCaptureManager(
    private var sourceMode: AudioSourceMode = AudioSourceMode.REMOTE_SUBMIX,
    private val onAudioChunk: (buffer: ShortArray, readSize: Int) -> Unit,
    private val onError: (message: String, isFatal: Boolean) -> Unit
) {
    companion object {
        private const val TAG = "AudioCaptureManager"
        const val SAMPLE_RATE = 16000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    }

    private var audioRecord: AudioRecord? = null
    private val isRecording = AtomicBoolean(false)
    private var captureJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    val isRunning: Boolean
        get() = isRecording.get()

    fun setSourceMode(mode: AudioSourceMode) {
        val wasRunning = isRecording.get()
        if (wasRunning) stop()
        this.sourceMode = mode
        if (wasRunning) start()
    }

    fun getSourceMode(): AudioSourceMode = sourceMode

    @Synchronized
    fun start() {
        if (isRecording.get()) return

        val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        if (minBufferSize == AudioRecord.ERROR || minBufferSize == AudioRecord.ERROR_BAD_VALUE) {
            onError("Không thể tính toán kích thước bộ đệm âm thanh", true)
            return
        }

        val bufferSize = minBufferSize.coerceAtLeast(SAMPLE_RATE * 2)

        val audioSource = when (sourceMode) {
            AudioSourceMode.REMOTE_SUBMIX -> MediaRecorder.AudioSource.REMOTE_SUBMIX
            AudioSourceMode.MIC_FALLBACK -> MediaRecorder.AudioSource.MIC
        }

        try {
            audioRecord = createAudioRecord(audioSource, bufferSize)
        } catch (se: SecurityException) {
            Log.w(TAG, "Thiếu quyền CAPTURE_AUDIO_OUTPUT cho REMOTE_SUBMIX, tự động fallback sang MIC")
            onError("Thiếu quyền hệ thống cho Bluetooth capture. Đang chuyển sang Microphone fallback...", false)
            sourceMode = AudioSourceMode.MIC_FALLBACK
            audioRecord = createAudioRecord(MediaRecorder.AudioSource.MIC, bufferSize)
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi tạo AudioRecord: ${e.message}")
            onError("Lỗi khởi tạo AudioRecord: ${e.message}", true)
            return
        }

        val record = audioRecord
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            // If REMOTE_SUBMIX failed to initialize, try MIC as fallback
            if (sourceMode == AudioSourceMode.REMOTE_SUBMIX) {
                Log.w(TAG, "REMOTE_SUBMIX không thể khởi tạo. Thử lại với MIC...")
                record?.release()
                sourceMode = AudioSourceMode.MIC_FALLBACK
                audioRecord = createAudioRecord(MediaRecorder.AudioSource.MIC, bufferSize)
            }
        }

        val finalRecord = audioRecord
        if (finalRecord == null || finalRecord.state != AudioRecord.STATE_INITIALIZED) {
            onError("AudioRecord không thể khởi tạo. Hãy kiểm tra quyền RECORD_AUDIO hoặc cài Priv-App.", true)
            return
        }

        try {
            finalRecord.startRecording()
            isRecording.set(true)
        } catch (e: Exception) {
            Log.e(TAG, "Không thể bắt đầu ghi âm: ${e.message}")
            onError("Không thể startRecording: ${e.message}", true)
            return
        }

        captureJob = scope.launch {
            val audioBuffer = ShortArray(1024)
            while (isRecording.get() && isActive) {
                val readSize = finalRecord.read(audioBuffer, 0, audioBuffer.size)
                if (readSize > 0) {
                    onAudioChunk(audioBuffer, readSize)
                } else if (readSize < 0) {
                    Log.w(TAG, "AudioRecord read error code: $readSize")
                    delay(50)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(source: Int, bufferSize: Int): AudioRecord {
        return AudioRecord(
            source,
            SAMPLE_RATE,
            CHANNEL_CONFIG,
            AUDIO_FORMAT,
            bufferSize
        )
    }

    @Synchronized
    fun stop() {
        isRecording.set(false)
        captureJob?.cancel()
        captureJob = null
        try {
            audioRecord?.apply {
                if (state == AudioRecord.STATE_INITIALIZED) {
                    stop()
                }
                release()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi khi giải phóng AudioRecord: ${e.message}")
        } finally {
            audioRecord = null
        }
    }

    fun release() {
        stop()
        scope.cancel()
    }
}
