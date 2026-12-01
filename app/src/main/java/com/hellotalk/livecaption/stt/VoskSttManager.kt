package com.hellotalk.livecaption.stt

import android.content.Context
import android.util.Log
import kotlinx.coroutines.*
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService
import java.io.File
import java.io.IOException

class VoskSttManager(
    private val context: Context,
    private val onPartialText: (text: String) -> Unit,
    private val onFinalText: (text: String) -> Unit,
    private val onError: (error: String) -> Unit,
    private val onReady: () -> Unit
) {
    companion object {
        private const val TAG = "VoskSttManager"
        const val MODEL_NAME = "vosk-model-small-en-us-0.15"
    }

    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var isPaused = false

    fun isModelLoaded(): Boolean = model != null && recognizer != null

    fun initialize() {
        scope.launch(Dispatchers.IO) {
            try {
                // 1. Check external app files directory
                val extModel = context.getExternalFilesDir("model")
                if (extModel != null && File(extModel, "am").exists()) {
                    Log.i(TAG, "Tim thay mo hinh tai external: ${extModel.absolutePath}")
                    initRecognizer(extModel.absolutePath)
                    return@launch
                }

                // 2. Check internal files directory
                val intModel = File(context.filesDir, "model")
                if (intModel.exists() && File(intModel, "am").exists()) {
                    Log.i(TAG, "Tim thay mo hinh tai internal: ${intModel.absolutePath}")
                    initRecognizer(intModel.absolutePath)
                    return@launch
                }

                // 3. Fallback: manual robust recursive asset copy to internal storage
                Log.i(TAG, "Dang sao chep mo hinh tu assets vao bo nho may...")
                copyAssetsRecursively(MODEL_NAME, intModel)
                if (File(intModel, "am").exists()) {
                    initRecognizer(intModel.absolutePath)
                } else {
                    withContext(Dispatchers.Main) {
                        onError("Không thể giải nén mô hình tiếng Anh từ assets")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Lỗi khởi tạo Vosk: ${e.message}")
                withContext(Dispatchers.Main) {
                    onError("Lỗi Vosk: ${e.message}")
                }
            }
        }
    }

    private fun copyAssetsRecursively(assetPath: String, targetDir: File) {
        if (!targetDir.exists()) targetDir.mkdirs()
        val list = context.assets.list(assetPath) ?: return
        if (list.isEmpty()) {
            // It's a file
            context.assets.open(assetPath).use { input ->
                File(targetDir.parentFile, File(assetPath).name).outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        } else {
            // Directory
            for (item in list) {
                val subAsset = "$assetPath/$item"
                val subTarget = File(targetDir, item)
                val subList = context.assets.list(subAsset)
                if (subList != null && subList.isNotEmpty()) {
                    subTarget.mkdirs()
                    copyAssetsRecursively(subAsset, subTarget)
                } else {
                    context.assets.open(subAsset).use { input ->
                        subTarget.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                }
            }
        }
    }

    private fun initRecognizer(modelPath: String) {
        try {
            model = Model(modelPath)
            createRecognizer()
        } catch (e: IOException) {
            Log.e(TAG, "Không thể load model từ $modelPath: ${e.message}")
            onError("Không thể nạp mô hình Vosk: ${e.message}")
        }
    }

    private fun createRecognizer() {
        try {
            model?.let {
                recognizer = Recognizer(it, 16000.0f)
                scope.launch(Dispatchers.Main) {
                    onReady()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi khởi tạo Recognizer: ${e.message}")
            onError("Lỗi khởi tạo nhận dạng: ${e.message}")
        }
    }

    fun processAudioChunk(buffer: ShortArray, readSize: Int) {
        if (isPaused) return
        val rec = recognizer ?: return

        try {
            if (rec.acceptWaveForm(buffer, readSize)) {
                val resultJson = rec.result
                parseResult(resultJson, isFinal = true)
            } else {
                val partialJson = rec.partialResult
                parseResult(partialJson, isFinal = false)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi khi xử lý audio chunk: ${e.message}")
        }
    }

    private fun parseResult(jsonStr: String, isFinal: Boolean) {
        try {
            val json = JSONObject(jsonStr)
            if (isFinal) {
                val text = json.optString("text", "").trim()
                if (text.isNotEmpty()) {
                    scope.launch(Dispatchers.Main) {
                        onFinalText(text)
                    }
                }
            } else {
                val partial = json.optString("partial", "").trim()
                if (partial.isNotEmpty()) {
                    scope.launch(Dispatchers.Main) {
                        onPartialText(partial)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi parse JSON kết quả Vosk: ${e.message}")
        }
    }

    fun pause() {
        isPaused = true
    }

    fun resume() {
        isPaused = false
    }

    fun reset() {
        recognizer?.reset()
    }

    fun release() {
        scope.cancel()
        recognizer?.close()
        recognizer = null
        model?.close()
        model = null
    }
}
