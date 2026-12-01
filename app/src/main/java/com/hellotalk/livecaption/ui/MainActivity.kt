package com.hellotalk.livecaption.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.hellotalk.livecaption.LiveCaptionApp
import com.hellotalk.livecaption.R
import com.hellotalk.livecaption.audio.AudioSourceMode
import com.hellotalk.livecaption.databinding.ActivityMainBinding
import com.hellotalk.livecaption.root.RootHelper
import com.hellotalk.livecaption.service.LiveCaptionOverlayService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val translationManager by lazy { (application as LiveCaptionApp).translationManager }
    private val database by lazy { (application as LiveCaptionApp).database }
    private lateinit var phrasesAdapter: SavedPhrasesAdapter

    private var isServiceRunning = false
    private var isRootGranted = false
    private var isModelReady = false

    private val requestRecordAudioPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            updatePermissionStatus()
            if (!granted) {
                Toast.makeText(this, "Cần quyền ghi âm để nhận dạng giọng nói", Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupRecyclerView()
        setupListeners()
        checkEnvironmentStatus()
        observeSavedPhrases()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionStatus()
        checkModelStatus()
    }

    private fun setupRecyclerView() {
        phrasesAdapter = SavedPhrasesAdapter(
            onDeleteClicked = { phrase ->
                lifecycleScope.launch(Dispatchers.IO) {
                    database.savedPhraseDao().delete(phrase)
                }
            }
        )
        binding.rvSavedPhrases.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = phrasesAdapter
        }
    }

    private fun setupListeners() {
        // Main Toggle Button
        binding.btnToggleService.setOnClickListener {
            toggleLiveCaptionService()
        }

        // Filler Word Filter Switch
        val prefs = getSharedPreferences("caption_prefs", MODE_PRIVATE)
        binding.switchFilterWords.isChecked = prefs.getBoolean("filter_words", true)
        binding.switchFilterWords.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("filter_words", isChecked).apply()
        }

        // Optional Gemini API Key for AI Quick Replies
        binding.etGeminiApiKey.setText(prefs.getString("gemini_api_key", ""))
        binding.btnSaveApiKey.setOnClickListener {
            val key = binding.etGeminiApiKey.text?.toString()?.trim().orEmpty()
            prefs.edit().putString("gemini_api_key", key).apply()
            val msg = if (key.isNotEmpty()) {
                "✓ Đã lưu Gemini API Key (Gợi ý AI nâng cao đã bật)"
            } else {
                "Đã xóa Key (Dùng gợi ý Offline siêu tốc)"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        // Grant Overlay
        binding.btnGrantOverlay.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                Toast.makeText(this, "Quyền hiển thị trên ứng dụng khác đã được cấp!", Toast.LENGTH_SHORT).show()
            }
        }

        // Grant Mic
        binding.btnGrantMic.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                requestRecordAudioPermission.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                Toast.makeText(this, "Quyền ghi âm đã được cấp!", Toast.LENGTH_SHORT).show()
            }
        }

        // Install Magisk Priv-App
        binding.btnInstallPrivApp.setOnClickListener {
            installMagiskPrivApp()
        }

        // Download Model
        binding.btnDownloadModel.setOnClickListener {
            downloadTranslationModel()
        }

        // Clear All Saved Phrases
        binding.btnClearAllPhrases.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Xác nhận xóa")
                .setMessage("Bạn có chắc chắn muốn xóa toàn bộ từ vựng đã lưu?")
                .setPositiveButton("Xóa") { _, _ ->
                    lifecycleScope.launch(Dispatchers.IO) {
                        database.savedPhraseDao().clearAll()
                    }
                }
                .setNegativeButton("Hủy", null)
                .show()
        }
    }

    private fun toggleLiveCaptionService() {
        if (!checkRequiredPermissions()) return

        val selectedMode = if (binding.rbRemoteSubmix.isChecked) {
            AudioSourceMode.REMOTE_SUBMIX
        } else {
            AudioSourceMode.MIC_FALLBACK
        }

        if (isServiceRunning) {
            LiveCaptionOverlayService.stop(this)
            isServiceRunning = false
            updateServiceButtonUI(false)
            Toast.makeText(this, "Đã dừng Live Caption", Toast.LENGTH_SHORT).show()
        } else {
            val filterWords = binding.switchFilterWords.isChecked
            LiveCaptionOverlayService.start(this, selectedMode, filterWords)
            isServiceRunning = true
            updateServiceButtonUI(true)
            Toast.makeText(this, "Đã khởi chạy Live Caption! Hãy mở HelloTalk Voice Room.", Toast.LENGTH_LONG).show()
        }
    }

    private fun updateServiceButtonUI(running: Boolean) {
        if (running) {
            binding.btnToggleService.text = getString(R.string.stop_service)
            binding.btnToggleService.setBackgroundColor(ContextCompat.getColor(this, R.color.status_red))
        } else {
            binding.btnToggleService.text = getString(R.string.start_service)
            binding.btnToggleService.setBackgroundColor(ContextCompat.getColor(this, R.color.primary))
        }
    }

    private fun checkRequiredPermissions(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Vui lòng cấp quyền Hiển thị trên ứng dụng khác trước!", Toast.LENGTH_LONG).show()
            binding.btnGrantOverlay.performClick()
            return false
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(this, "Vui lòng cấp quyền Microphone!", Toast.LENGTH_LONG).show()
            binding.btnGrantMic.performClick()
            return false
        }
        return true
    }

    private fun checkEnvironmentStatus() {
        lifecycleScope.launch {
            val rootAvailable = RootHelper.isRootAvailable()
            val suGranted = if (rootAvailable) RootHelper.checkSuGranted() else false
            isRootGranted = suGranted

            withContext(Dispatchers.Main) {
                if (suGranted) {
                    binding.pillRootStatus.text = "✓ Root: Đã cấp quyền (su)"
                    binding.pillRootStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.status_green))
                    // Try granting CAPTURE_AUDIO_OUTPUT right away
                    lifecycleScope.launch {
                        RootHelper.grantCaptureAudioPermission(packageName)
                    }
                } else if (rootAvailable) {
                    binding.pillRootStatus.text = "! Root: Có su nhưng chưa cấp quyền"
                    binding.pillRootStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.status_amber))
                } else {
                    binding.pillRootStatus.text = "✗ Root: Không tìm thấy"
                    binding.pillRootStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                }
            }
        }
    }

    private fun updatePermissionStatus() {
        val hasOverlay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else true

        if (hasOverlay) {
            binding.tvOverlayStatus.text = "✓ Quyền hiển thị trên ứng dụng khác (Đã cấp)"
            binding.tvOverlayStatus.setTextColor(ContextCompat.getColor(this, R.color.status_green))
            binding.btnGrantOverlay.visibility = View.GONE
        } else {
            binding.tvOverlayStatus.text = "✗ Quyền hiển thị trên ứng dụng khác (Chưa cấp)"
            binding.tvOverlayStatus.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
            binding.btnGrantOverlay.visibility = View.VISIBLE
        }

        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (hasMic) {
            binding.tvMicStatus.text = "✓ Quyền Microphone (Đã cấp)"
            binding.tvMicStatus.setTextColor(ContextCompat.getColor(this, R.color.status_green))
            binding.btnGrantMic.visibility = View.GONE
        } else {
            binding.tvMicStatus.text = "✗ Quyền Microphone (Chưa cấp)"
            binding.tvMicStatus.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
            binding.btnGrantMic.visibility = View.VISIBLE
        }
    }

    private fun checkModelStatus() {
        translationManager.checkModelDownloaded { downloaded ->
            isModelReady = downloaded
            if (downloaded) {
                binding.pillModelStatus.text = "✓ Dịch: Sẵn sàng Offline"
                binding.pillModelStatus.setTextColor(ContextCompat.getColor(this, R.color.status_green))
                binding.tvModelDownloadStatus.text = "✓ Mô hình EN -> VI (~30MB) đã tải xong"
                binding.btnDownloadModel.visibility = View.GONE
            } else {
                binding.pillModelStatus.text = "! Dịch: Cần tải mô hình"
                binding.pillModelStatus.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
                binding.tvModelDownloadStatus.text = "Mô hình dịch EN -> VI chưa được tải"
                binding.btnDownloadModel.visibility = View.VISIBLE
            }
        }
    }

    private fun downloadTranslationModel() {
        binding.pbModelDownload.visibility = View.VISIBLE
        binding.btnDownloadModel.isEnabled = false

        translationManager.downloadModel(
            onSuccess = {
                binding.pbModelDownload.visibility = View.GONE
                binding.btnDownloadModel.isEnabled = true
                checkModelStatus()
                Toast.makeText(this, "Đã tải xong mô hình dịch Offline!", Toast.LENGTH_SHORT).show()
            },
            onFailure = { error ->
                binding.pbModelDownload.visibility = View.GONE
                binding.btnDownloadModel.isEnabled = true
                Toast.makeText(this, "Lỗi tải mô hình: ${error.message}", Toast.LENGTH_LONG).show()
            }
        )
    }

    private fun installMagiskPrivApp() {
        if (!isRootGranted) {
            Toast.makeText(this, "Thiết bị chưa cấp quyền Root (su)!", Toast.LENGTH_LONG).show()
            return
        }

        AlertDialog.Builder(this)
            .setTitle("Cài đặt Magisk Priv-App")
            .setMessage("Ứng dụng sẽ tạo module Magisk để đưa app vào /system/priv-app, cho phép bắt âm thanh Bluetooth HelloTalk trực tiếp. Bạn có muốn tiếp tục?")
            .setPositiveButton("Cài đặt") { _, _ ->
                lifecycleScope.launch {
                    val (success, message) = RootHelper.installAsSystemPrivApp(this@MainActivity)
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle(if (success) "Thành công!" else "Lỗi")
                        .setMessage(message)
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun observeSavedPhrases() {
        lifecycleScope.launch {
            database.savedPhraseDao().getAllPhrases().collect { phrases ->
                phrasesAdapter.submitList(phrases)
                if (phrases.isEmpty()) {
                    binding.tvEmptyPhrases.visibility = View.VISIBLE
                    binding.rvSavedPhrases.visibility = View.GONE
                    binding.btnClearAllPhrases.visibility = View.GONE
                } else {
                    binding.tvEmptyPhrases.visibility = View.GONE
                    binding.rvSavedPhrases.visibility = View.VISIBLE
                    binding.btnClearAllPhrases.visibility = View.VISIBLE
                }
            }
        }
    }
}
