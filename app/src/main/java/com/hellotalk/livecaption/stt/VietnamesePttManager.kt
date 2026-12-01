package com.hellotalk.livecaption.stt

import android.content.Context
import android.util.Log
import kotlinx.coroutines.*
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

/**
 * Push-to-Speak Vietnamese Speech-to-Text engine powered by lightweight Vosk Vietnamese (32MB).
 * Works 100% natively on ALL Android phones (including China ROMs / Redmi without Google Speech Services)
 * and reuses the already-open AudioCaptureManager PCM stream for 0ms mic-switch latency!
 */
class VietnamesePttManager(
    private val context: Context,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "VietnamesePttManager"
        private const val VN_MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-vn-0.4.zip"
    }

    private var vnModel: Model? = null
    private var vnRecognizer: Recognizer? = null
    private val isLoading = AtomicBoolean(false)
    private val isCapturing = AtomicBoolean(false)
    private val accumulatedSegments = StringBuilder()
    private var lastPartialText = ""

    fun isReady(): Boolean = vnModel != null && vnRecognizer != null

    /**
     * Ensures Vietnamese Vosk model is loaded (or auto-downloads on other devices if missing).
     */
    fun ensureLoaded(
        onStatus: (String) -> Unit,
        onReady: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (isReady()) {
            onReady()
            return
        }
        if (isLoading.getAndSet(true)) {
            onStatus("Đang nạp mô hình tiếng Việt...")
            return
        }

        scope.launch(Dispatchers.IO) {
            try {
                val modelDir = context.getExternalFilesDir("model_vn")
                    ?: File(context.filesDir, "model_vn")

                if (!File(modelDir, "am").exists()) {
                    withContext(Dispatchers.Main) {
                        onStatus("Đang tải mô hình giọng nói tiếng Việt (~32MB)...")
                    }
                    val ok = downloadAndExtractModel(modelDir) { pct ->
                        scope.launch(Dispatchers.Main) {
                            onStatus("Đang tải tiếng Việt: $pct%...")
                        }
                    }
                    if (!ok || !File(modelDir, "am").exists()) {
                        isLoading.set(false)
                        withContext(Dispatchers.Main) {
                            onError("Không tải được mô hình tiếng Việt. Kiểm tra kết nối mạng!")
                        }
                        return@launch
                    }
                }

                withContext(Dispatchers.Main) {
                    onStatus("Đang khởi tạo nhận diện tiếng Việt...")
                }

                vnModel = Model(modelDir.absolutePath)
                vnRecognizer = Recognizer(vnModel, 16000.0f)
                isLoading.set(false)

                withContext(Dispatchers.Main) {
                    onReady()
                }
            } catch (e: Exception) {
                Log.e(TAG, "VN Vosk init error: ${e.message}")
                isLoading.set(false)
                withContext(Dispatchers.Main) {
                    onError("Lỗi nạp tiếng Việt: ${e.message}")
                }
            }
        }
    }

    @Synchronized
    fun beginCapture() {
        accumulatedSegments.clear()
        lastPartialText = ""
        try {
            vnRecognizer?.reset()
        } catch (_: Exception) {}
        isCapturing.set(true)
    }

    fun feedAudioChunk(buffer: ShortArray, readSize: Int, onPartialVi: (String) -> Unit) {
        if (!isCapturing.get()) return
        val rec = vnRecognizer ?: return

        try {
            if (rec.acceptWaveForm(buffer, readSize)) {
                val text = JSONObject(rec.result).optString("text", "").trim()
                if (text.isNotEmpty()) {
                    if (accumulatedSegments.isNotEmpty()) accumulatedSegments.append(" ")
                    accumulatedSegments.append(text)
                    lastPartialText = ""
                    val full = accumulatedSegments.toString()
                    scope.launch(Dispatchers.Main) { onPartialVi(full) }
                }
            } else {
                val partial = JSONObject(rec.partialResult).optString("partial", "").trim()
                if (partial.isNotEmpty() && partial != lastPartialText) {
                    lastPartialText = partial
                    val combined = if (accumulatedSegments.isNotEmpty()) {
                        "$accumulatedSegments $partial"
                    } else partial
                    scope.launch(Dispatchers.Main) { onPartialVi(combined) }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "VN chunk error: ${e.message}")
        }
    }

    @Synchronized
    fun finishCapture(): String {
        isCapturing.set(false)
        val rec = vnRecognizer ?: return accumulatedSegments.toString().trim()
        return try {
            val tail = JSONObject(rec.finalResult).optString("text", "").trim()
            if (tail.isNotEmpty()) {
                if (accumulatedSegments.isNotEmpty()) accumulatedSegments.append(" ")
                accumulatedSegments.append(tail)
            } else if (lastPartialText.isNotEmpty()) {
                if (accumulatedSegments.isNotEmpty()) accumulatedSegments.append(" ")
                accumulatedSegments.append(lastPartialText)
            }
            val finalStr = accumulatedSegments.toString().trim()
            accumulatedSegments.clear()
            lastPartialText = ""
            rec.reset()
            finalStr
        } catch (e: Exception) {
            Log.e(TAG, "VN finalResult error: ${e.message}")
            accumulatedSegments.toString().trim()
        }
    }

    private fun downloadAndExtractModel(targetDir: File, onProgress: (Int) -> Unit): Boolean {
        val zipFile = File(context.cacheDir, "vosk_vn.zip")
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(VN_MODEL_URL)
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000
                readTimeout = 20000
                instanceFollowRedirects = true
            }
            if (conn.responseCode != 200) return false

            val totalBytes = conn.contentLength.toLong().coerceAtLeast(1L)
            var downloaded = 0L
            var lastPct = -1

            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(zipFile).use { output ->
                    val buf = ByteArray(16384)
                    var n: Int
                    while (input.read(buf).also { n = it } != -1) {
                        output.write(buf, 0, n)
                        downloaded += n
                        val pct = ((downloaded * 100) / totalBytes).toInt().coerceIn(0, 99)
                        if (pct != lastPct && pct % 5 == 0) {
                            lastPct = pct
                            onProgress(pct)
                        }
                    }
                }
            }

            if (!targetDir.exists()) targetDir.mkdirs()
            ZipInputStream(BufferedInputStream(zipFile.inputStream())).use { zis ->
                var entry = zis.nextEntry
                val buf = ByteArray(16384)
                while (entry != null) {
                    // Strip top-level folder "vosk-model-small-vn-0.4/"
                    val relPath = entry.name.substringAfter("/", "")
                    if (relPath.isNotEmpty()) {
                        val outFile = File(targetDir, relPath)
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                var len: Int
                                while (zis.read(buf).also { len = it } > 0) {
                                    fos.write(buf, 0, len)
                                }
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            zipFile.delete()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Download VN model failed: ${e.message}")
            zipFile.delete()
            false
        } finally {
            conn?.disconnect()
        }
    }

    fun release() {
        isCapturing.set(false)
        try {
            vnRecognizer?.close()
            vnModel?.close()
        } catch (_: Exception) {}
        vnRecognizer = null
        vnModel = null
    }
}
