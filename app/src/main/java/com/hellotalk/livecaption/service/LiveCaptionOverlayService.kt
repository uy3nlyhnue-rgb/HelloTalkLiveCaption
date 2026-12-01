package com.hellotalk.livecaption.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.util.DisplayMetrics
import android.util.Log
import android.util.TypedValue
import android.view.*
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.hellotalk.livecaption.LiveCaptionApp
import com.hellotalk.livecaption.R
import com.hellotalk.livecaption.audio.AudioCaptureManager
import com.hellotalk.livecaption.audio.AudioSourceMode
import com.hellotalk.livecaption.audio.SmartVadDetector
import com.hellotalk.livecaption.data.SavedPhrase
import com.hellotalk.livecaption.stt.VietnamesePttManager
import com.hellotalk.livecaption.stt.VoskSttManager
import com.hellotalk.livecaption.ui.MainActivity
import com.hellotalk.livecaption.util.QuickReply
import com.hellotalk.livecaption.util.QuickReplyGenerator
import com.hellotalk.livecaption.util.SmartSentenceSegmenter
import com.hellotalk.livecaption.util.TtsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.ArrayDeque

class LiveCaptionOverlayService : LifecycleService() {

    companion object {
        private const val TAG = "LiveCaptionService"
        private const val NOTIFICATION_ID = 1001
        private const val PREFS_NAME = "caption_prefs"
        private const val MAX_HISTORY_BLOCKS = 20
        private const val MIN_FONT_SP = 14
        private const val MAX_FONT_SP = 32
        private const val DEFAULT_FONT_SP = 19

        private val TURN_COLOR_A = Color.parseColor("#4DD0E1") // Soft Cyan
        private val TURN_COLOR_B = Color.parseColor("#FFD54F") // Warm Amber

        const val EXTRA_SOURCE_MODE = "extra_source_mode"
        const val EXTRA_FILTER_WORDS = "extra_filter_words"
        const val ACTION_STOP = "action_stop_service"

        fun start(context: Context, mode: AudioSourceMode, filterWords: Boolean = true) {
            val intent = Intent(context, LiveCaptionOverlayService::class.java).apply {
                putExtra(EXTRA_SOURCE_MODE, mode.name)
                putExtra(EXTRA_FILTER_WORDS, filterWords)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, LiveCaptionOverlayService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private data class CaptionBlockHolder(
        val rootView: View,
        val tvEnglish: TextView,
        val tvVietnamese: TextView,
        val englishText: String,
        var vietnameseText: String = ""
    )

    private lateinit var prefs: SharedPreferences
    private var windowManager: WindowManager? = null
    private var expandedView: View? = null
    private var bubbleView: View? = null
    private var expandedParams: WindowManager.LayoutParams? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private var audioCaptureManager: AudioCaptureManager? = null
    private var voskSttManager: VoskSttManager? = null
    private lateinit var segmenter: SmartSentenceSegmenter
    private lateinit var quickReplyGenerator: QuickReplyGenerator
    private lateinit var vietnamesePttManager: VietnamesePttManager
    private val vadDetector = SmartVadDetector(turnPauseMs = 1400L, pttAutoStopSilenceMs = 1100L)

    private val translationManager by lazy { (application as LiveCaptionApp).translationManager }
    private val database by lazy { (application as LiveCaptionApp).database }
    private val ttsManager by lazy { TtsManager(this) }

    // State
    private var isPaused = false
    private var isCollapsed = false
    private var isTranslateVisible = true
    private var isQuickReplyEnabled = true
    private var isLocked = false
    private var isFilterWordsEnabled = true
    private var autoScrollEnabled = true
    private var fontSizeSp = DEFAULT_FONT_SP
    private var themeLevel = 0

    // Smart VAD speaker-turn state
    @Volatile
    private var pendingNewTurn = false
    private var speakerTurnParity = false // false -> Cyan, true -> Amber

    // Push-to-Speak (VI -> EN) state
    @Volatile
    private var isPttActive = false
    @Volatile
    private var isPttHoldMode = true
    private var pttDownTimeMs = 0L
    private var pttConsumedByStop = false
    private var currentPttSpeakText = ""
    private var pttPreviousAudioMode: AudioSourceMode? = null

    // Views
    private var cardContainer: View? = null
    private var scrollCaptions: ScrollView? = null
    private var captionScrollContent: LinearLayout? = null
    private var llHistoryBlocks: LinearLayout? = null
    private var llActiveBlock: View? = null
    private var viewActiveAccent: View? = null
    private var tvEnglish: TextView? = null
    private var tvVietnamese: TextView? = null

    private var btnQuickReply: TextView? = null
    private var btnLock: TextView? = null
    private var btnTheme: TextView? = null
    private var btnPauseResume: TextView? = null
    private var btnToggleTranslate: TextView? = null
    private var btnToggleWidth: TextView? = null
    private var btnFontSize: TextView? = null
    private var btnPttMic: TextView? = null
    private var tvBottomHint: TextView? = null
    private var tvResizeHandle: TextView? = null

    // Inline Font Size Slider Panel views
    private var fontSizePanel: View? = null
    private var seekFontSize: SeekBar? = null
    private var tvFontSizeLabel: TextView? = null

    // Tooltip views
    private var tooltipContainer: View? = null
    private var tvSelectedWord: TextView? = null
    private var tvTranslatedWord: TextView? = null
    private var btnSpeakWord: TextView? = null
    private var btnSaveWord: TextView? = null

    // Push-to-Speak & Quick Reply Read-Aloud Card views
    private var pttCardContainer: View? = null
    private var tvPttStatusBadge: TextView? = null
    private var tvPttEnglish: TextView? = null
    private var tvPttSubtitle: TextView? = null

    // Quick Reply Tray views
    private var quickReplyScroll: HorizontalScrollView? = null
    private var llQuickReplies: LinearLayout? = null
    private var latestQuickReplies: List<QuickReply> = emptyList()

    // Conversation History (paired EN + VI blocks)
    private val historyBlocks = ArrayDeque<CaptionBlockHolder>(MAX_HISTORY_BLOCKS + 1)
    private var currentActiveEnglish = ""
    private var currentActiveVietnamese = ""
    private var currentSelectedWord = ""
    private var currentSelectedWordVi = ""

    private var screenWidthPixels = 1080
    private var screenHeightPixels = 2160

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        readScreenDimensions()
        loadSavedPreferences()
        initHelpers()
        startForeground(NOTIFICATION_ID, buildNotification())
        initOverlayViews()
        initSttAndAudio()
    }

    private fun readScreenDimensions() {
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager?.defaultDisplay?.getMetrics(dm)
        screenWidthPixels = dm.widthPixels.coerceAtLeast(720)
        screenHeightPixels = dm.heightPixels.coerceAtLeast(1280)
    }

    private fun loadSavedPreferences() {
        fontSizeSp = prefs.getInt("font_size_sp", DEFAULT_FONT_SP).coerceIn(MIN_FONT_SP, MAX_FONT_SP)
        themeLevel = prefs.getInt("theme_level", 0).coerceIn(0, 3)
        isTranslateVisible = prefs.getBoolean("is_translate_visible", true)
        isQuickReplyEnabled = prefs.getBoolean("show_quick_replies", true)
    }

    private fun initHelpers() {
        segmenter = SmartSentenceSegmenter(
            scope = lifecycleScope,
            onActiveClauseChanged = { activeFormatted, _ ->
                handleActiveClause(activeFormatted)
            },
            onSentenceCommitted = { finalFormatted ->
                handleCommittedSentence(finalFormatted)
            }
        )
        quickReplyGenerator = QuickReplyGenerator(lifecycleScope)
        vietnamesePttManager = VietnamesePttManager(this, lifecycleScope)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val modeName = intent?.getStringExtra(EXTRA_SOURCE_MODE) ?: AudioSourceMode.MIC_FALLBACK.name
        isFilterWordsEnabled = intent?.getBooleanExtra(EXTRA_FILTER_WORDS, true) ?: true

        val selectedMode = try {
            AudioSourceMode.valueOf(modeName)
        } catch (e: Exception) {
            AudioSourceMode.MIC_FALLBACK
        }

        audioCaptureManager?.setSourceMode(selectedMode)
        return START_STICKY
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, LiveCaptionOverlayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, getString(R.string.notification_channel_id))
            .setContentTitle("HelloTalk Live Caption")
            .setContentText("Phụ đề nổi, Gợi ý trả lời & Dịch ngược đang chạy")
            .setSmallIcon(R.drawable.bg_bubble)
            .setContentIntent(openIntent)
            .addAction(0, "Dừng", stopIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    private fun initOverlayViews() {
        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val defaultWidth = (screenWidthPixels * 0.94f).toInt().coerceAtMost(dpToPx(380))
        val defaultHeight = dpToPx(270)
        val savedWidth = prefs.getInt("overlay_width", defaultWidth)
            .coerceIn(dpToPx(240), (screenWidthPixels * 0.98f).toInt())
        val savedHeight = prefs.getInt("overlay_height", defaultHeight)
            .coerceIn(dpToPx(170), (screenHeightPixels * 0.80f).toInt())
        val savedX = prefs.getInt("overlay_x", (screenWidthPixels - savedWidth) / 2)
            .coerceIn(0, (screenWidthPixels - dpToPx(80)).coerceAtLeast(0))
        val savedY = prefs.getInt("overlay_y", dpToPx(80))
            .coerceIn(0, (screenHeightPixels - dpToPx(120)).coerceAtLeast(0))

        expandedParams = WindowManager.LayoutParams(
            savedWidth,
            savedHeight,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedX
            y = savedY
        }

        bubbleParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 30
            y = 220
        }

        val inflater = LayoutInflater.from(this)
        expandedView = inflater.inflate(R.layout.layout_floating_caption, null)
        bubbleView = inflater.inflate(R.layout.layout_floating_bubble, null)

        setupExpandedView()
        setupBubbleView()

        try {
            windowManager?.addView(expandedView, expandedParams)
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi thêm overlay view: ${e.message}")
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupExpandedView() {
        val view = expandedView ?: return

        cardContainer = view.findViewById(R.id.cardContainer)
        scrollCaptions = view.findViewById(R.id.scrollCaptions)
        captionScrollContent = view.findViewById(R.id.captionScrollContent)
        llHistoryBlocks = view.findViewById(R.id.llHistoryBlocks)
        llActiveBlock = view.findViewById(R.id.llActiveBlock)
        viewActiveAccent = view.findViewById(R.id.viewActiveAccent)
        tvEnglish = view.findViewById(R.id.tvEnglishCaption)
        tvVietnamese = view.findViewById(R.id.tvVietnameseCaption)

        btnQuickReply = view.findViewById(R.id.btnQuickReply)
        btnLock = view.findViewById(R.id.btnLock)
        btnTheme = view.findViewById(R.id.btnTheme)
        btnPauseResume = view.findViewById(R.id.btnPauseResume)
        btnToggleWidth = view.findViewById(R.id.btnToggleWidth)
        btnToggleTranslate = view.findViewById(R.id.btnToggleTranslate)
        btnFontSize = view.findViewById(R.id.btnFontSize)
        val btnClear = view.findViewById<TextView>(R.id.btnClear)
        val btnCollapse = view.findViewById<TextView>(R.id.btnCollapse)
        val topBar = view.findViewById<View>(R.id.topBar)

        // Font Size Slider Panel
        fontSizePanel = view.findViewById(R.id.fontSizePanel)
        seekFontSize = view.findViewById(R.id.seekFontSize)
        tvFontSizeLabel = view.findViewById(R.id.tvFontSizeLabel)
        val btnFontMinus = view.findViewById<TextView>(R.id.btnFontMinus)
        val btnFontPlus = view.findViewById<TextView>(R.id.btnFontPlus)
        val btnCloseFontPanel = view.findViewById<TextView>(R.id.btnCloseFontPanel)

        // Push-to-Speak & Quick Reply Read-Aloud Card
        pttCardContainer = view.findViewById(R.id.pttCardContainer)
        tvPttStatusBadge = view.findViewById(R.id.tvPttStatusBadge)
        tvPttEnglish = view.findViewById(R.id.tvPttEnglish)
        tvPttSubtitle = view.findViewById(R.id.tvPttSubtitle)
        val btnSpeakPtt = view.findViewById<TextView>(R.id.btnSpeakPtt)
        val btnClosePttCard = view.findViewById<TextView>(R.id.btnClosePttCard)

        // Quick Reply Tray
        quickReplyScroll = view.findViewById(R.id.quickReplyScroll)
        llQuickReplies = view.findViewById(R.id.llQuickReplies)

        // Bottom Bar: PTT Mic + Hint + Corner Resize Handle
        btnPttMic = view.findViewById(R.id.btnPttMic)
        tvBottomHint = view.findViewById(R.id.tvBottomHint)
        tvResizeHandle = view.findViewById(R.id.tvResizeHandle)

        // Tooltip views
        tooltipContainer = view.findViewById(R.id.tooltipContainer)
        tvSelectedWord = view.findViewById(R.id.tvSelectedWord)
        tvTranslatedWord = view.findViewById(R.id.tvTranslatedWord)
        btnSpeakWord = view.findViewById(R.id.btnSpeakWord)
        btnSaveWord = view.findViewById(R.id.btnSaveWord)
        val btnCloseTooltip = view.findViewById<TextView>(R.id.btnCloseTooltip)

        tvEnglish?.movementMethod = LinkMovementMethod.getInstance()

        // Apply saved preferences
        applyTheme(showToast = false)
        applyFontSize(fontSizeSp)
        applyTranslationVisibilityUI()
        applyQuickReplyToggleUI()
        updateActiveTurnAccent()

        // Font Size Slider
        seekFontSize?.max = MAX_FONT_SP - MIN_FONT_SP
        seekFontSize?.progress = fontSizeSp - MIN_FONT_SP
        tvFontSizeLabel?.text = "${fontSizeSp}sp"
        seekFontSize?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val newSp = MIN_FONT_SP + progress
                if (newSp != fontSizeSp) applyFontSize(newSp)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                prefs.edit().putInt("font_size_sp", fontSizeSp).apply()
            }
        })

        btnFontMinus.setOnClickListener {
            val target = (fontSizeSp - 2).coerceAtLeast(MIN_FONT_SP)
            seekFontSize?.progress = target - MIN_FONT_SP
            applyFontSize(target)
            prefs.edit().putInt("font_size_sp", fontSizeSp).apply()
        }

        btnFontPlus.setOnClickListener {
            val target = (fontSizeSp + 2).coerceAtMost(MAX_FONT_SP)
            seekFontSize?.progress = target - MIN_FONT_SP
            applyFontSize(target)
            prefs.edit().putInt("font_size_sp", fontSizeSp).apply()
        }

        btnCloseFontPanel.setOnClickListener {
            fontSizePanel?.visibility = View.GONE
            btnFontSize?.setTextColor(Color.WHITE)
        }

        // Top Bar Actions
        btnQuickReply?.setOnClickListener { toggleQuickReplyVisibility() }
        btnLock?.setOnClickListener { toggleLockPosition() }
        btnTheme?.setOnClickListener {
            themeLevel = (themeLevel + 1) % 4
            prefs.edit().putInt("theme_level", themeLevel).apply()
            applyTheme(showToast = true)
        }
        btnToggleWidth?.setOnClickListener { toggleQuickFullWidth() }
        btnToggleTranslate?.setOnClickListener { toggleTranslationVisibility() }
        btnFontSize?.setOnClickListener { toggleFontSizePanel() }
        btnPauseResume?.setOnClickListener { togglePauseResume() }
        btnClear.setOnClickListener { clearCaptions() }
        btnCollapse.setOnClickListener { collapseToBubble() }

        // PTT / Read-Aloud Card actions
        btnSpeakPtt.setOnClickListener {
            if (currentPttSpeakText.isNotBlank()) ttsManager.speak(currentPttSpeakText)
        }
        btnClosePttCard.setOnClickListener {
            if (isPttActive) finishPttCapture(discard = true)
            pttCardContainer?.visibility = View.GONE
        }

        // Word Tooltip actions
        btnSpeakWord?.setOnClickListener {
            if (currentSelectedWord.isNotBlank()) ttsManager.speak(currentSelectedWord)
        }
        btnSaveWord?.setOnClickListener { saveWordToDatabase() }
        btnCloseTooltip.setOnClickListener { tooltipContainer?.visibility = View.GONE }

        // Push-to-Speak Mic Touch Listener (Supports BOTH Hold-to-Speak AND Tap-to-Speak!)
        btnPttMic?.let { setupPttButtonListener(it) }

        // Smart Auto-Scroll Detection (never interrupts live stream while scrolling up)
        scrollCaptions?.viewTreeObserver?.addOnScrollChangedListener {
            val scroll = scrollCaptions ?: return@addOnScrollChangedListener
            val content = captionScrollContent ?: return@addOnScrollChangedListener
            val diff = content.bottom - (scroll.height + scroll.scrollY)
            val nearBottom = diff <= dpToPx(36)
            if (nearBottom && !autoScrollEnabled) {
                autoScrollEnabled = true
                updateBottomHintDefault()
            } else if (!nearBottom && autoScrollEnabled && historyBlocks.isNotEmpty()) {
                autoScrollEnabled = false
                tvBottomHint?.text = "↓ Về câu mới nhất"
                tvBottomHint?.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
            }
        }

        tvBottomHint?.setOnClickListener {
            autoScrollEnabled = true
            updateBottomHintDefault()
            scrollToBottomSmooth()
        }

        setupDragListener(topBar, expandedParams, expandedView, persistPosition = true)
        tvResizeHandle?.let { setupCornerResizeListener(it) }
    }

    // ==================== PUSH-TO-SPEAK (VIETNAMESE -> ENGLISH) ====================

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPttButtonListener(pttBtn: TextView) {
        pttBtn.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (isPttActive) {
                        // Already listening in Tap-to-Speak mode -> tap again stops immediately
                        pttConsumedByStop = true
                        finishPttCapture(discard = false)
                    } else {
                        pttConsumedByStop = false
                        pttDownTimeMs = System.currentTimeMillis()
                        isPttHoldMode = true
                        beginPttCapture()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (pttConsumedByStop) {
                        pttConsumedByStop = false
                        return@setOnTouchListener true
                    }
                    val heldMs = System.currentTimeMillis() - pttDownTimeMs
                    if (isPttActive) {
                        if (heldMs >= 420L) {
                            // Hold-to-Speak released -> translate right away
                            finishPttCapture(discard = false)
                        } else {
                            // Quick tap -> hands-free Tap-to-Speak until Smart VAD detects 1.1s silence
                            isPttHoldMode = false
                            tvPttStatusBadge?.text = "🎙 Đang nghe tiếng Việt (ngưng nói hoặc bấm lại 🎙 để dịch)..."
                            btnPttMic?.text = "⏹ Dừng nói"
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun beginPttCapture() {
        pttCardContainer?.visibility = View.VISIBLE
        tvPttStatusBadge?.text = "🎙 Đang chuẩn bị mic tiếng Việt..."
        tvPttStatusBadge?.setTextColor(ContextCompat.getColor(this, R.color.status_red))
        tvPttEnglish?.text = "Hãy nói câu tiếng Việt của bạn..."
        tvPttSubtitle?.text = "Thả tay ra (hoặc ngừng nói) để dịch sang tiếng Anh ngay"
        currentPttSpeakText = ""

        btnPttMic?.text = "🔴 Đang nghe"
        btnPttMic?.setTextColor(ContextCompat.getColor(this, R.color.status_red))

        vietnamesePttManager.ensureLoaded(
            onStatus = { status ->
                tvPttStatusBadge?.text = "⏳ $status"
            },
            onReady = {
                vadDetector.resetPtt()
                vietnamesePttManager.beginCapture()
                // If currently in REMOTE_SUBMIX (internal audio), temporarily switch to MIC so user's voice is captured!
                val currentMode = audioCaptureManager?.getSourceMode()
                if (currentMode == AudioSourceMode.REMOTE_SUBMIX) {
                    pttPreviousAudioMode = AudioSourceMode.REMOTE_SUBMIX
                    audioCaptureManager?.setSourceMode(AudioSourceMode.MIC_FALLBACK)
                } else {
                    pttPreviousAudioMode = null
                }
                isPttActive = true
                if (audioCaptureManager?.isRunning == false) {
                    audioCaptureManager?.start()
                }
                tvPttStatusBadge?.text = if (isPttHoldMode) {
                    "🎙 Đang nghe tiếng Việt... (thả tay để dịch)"
                } else {
                    "🎙 Đang nghe tiếng Việt... (ngưng nói để tự dịch)"
                }
            },
            onError = { err ->
                isPttActive = false
                resetPttButtonUI()
                tvPttStatusBadge?.text = "⚠ Lỗi mic tiếng Việt"
                tvPttEnglish?.text = err
            }
        )
    }

    private fun finishPttCapture(discard: Boolean) {
        if (!isPttActive) {
            resetPttButtonUI()
            return
        }
        isPttActive = false
        resetPttButtonUI()

        val vietnameseSpoken = vietnamesePttManager.finishCapture()

        // Restore REMOTE_SUBMIX (or paused state) immediately after user finishes speaking Vietnamese
        pttPreviousAudioMode?.let { prevMode ->
            audioCaptureManager?.setSourceMode(prevMode)
            pttPreviousAudioMode = null
        }
        if (isPaused) {
            audioCaptureManager?.stop()
        }

        if (discard) return

        if (vietnameseSpoken.isBlank()) {
            tvPttStatusBadge?.text = "🎙 Chưa nghe rõ tiếng Việt"
            tvPttStatusBadge?.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
            tvPttEnglish?.text = "Hãy bấm giữ 🎙 và nói rõ hơn nhé!"
            tvPttSubtitle?.text = ""
            return
        }

        tvPttStatusBadge?.text = "⚡ Đang dịch sang tiếng Anh tự nhiên..."
        tvPttStatusBadge?.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
        tvPttSubtitle?.text = "Ý của bạn: \"$vietnameseSpoken\""

        translationManager.translateViToEn(vietnameseSpoken) { englishResult ->
            lifecycleScope.launch(Dispatchers.Main) {
                currentPttSpeakText = englishResult
                tvPttStatusBadge?.text = "💬 Đọc câu này vào mic HelloTalk:"
                tvPttStatusBadge?.setTextColor(ContextCompat.getColor(this@LiveCaptionOverlayService, R.color.status_green))
                tvPttEnglish?.text = englishResult
                tvPttSubtitle?.text = "Việt: $vietnameseSpoken"
            }
        }
    }

    private fun resetPttButtonUI() {
        btnPttMic?.text = "🎙 Việt→Anh"
        btnPttMic?.setTextColor(Color.WHITE)
    }

    // ==================== QUICK REPLY PROMPTS ====================

    private fun toggleQuickReplyVisibility() {
        isQuickReplyEnabled = !isQuickReplyEnabled
        prefs.edit().putBoolean("show_quick_replies", isQuickReplyEnabled).apply()
        applyQuickReplyToggleUI()
        Toast.makeText(
            this,
            if (isQuickReplyEnabled) "Gợi ý câu trả lời nhanh: BẬT" else "Gợi ý câu trả lời nhanh: TẮT",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun applyQuickReplyToggleUI() {
        btnQuickReply?.setTextColor(
            if (isQuickReplyEnabled) ContextCompat.getColor(this, R.color.status_amber)
            else Color.parseColor("#777777")
        )
        quickReplyScroll?.visibility = if (isQuickReplyEnabled && latestQuickReplies.isNotEmpty()) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    private fun triggerQuickReplies(lastEnglishSentence: String) {
        if (!isQuickReplyEnabled) return
        val apiKey = prefs.getString("gemini_api_key", null)
        quickReplyGenerator.generateReplies(
            lastEnglishSentence = lastEnglishSentence,
            geminiApiKey = apiKey,
            onInstantReplies = { replies ->
                renderQuickReplyChips(replies)
            },
            onAiReplies = { aiReplies ->
                renderQuickReplyChips(aiReplies)
            }
        )
    }

    private fun renderQuickReplyChips(replies: List<QuickReply>) {
        latestQuickReplies = replies
        val container = llQuickReplies ?: return
        container.removeAllViews()

        if (!isQuickReplyEnabled || replies.isEmpty()) {
            quickReplyScroll?.visibility = View.GONE
            return
        }

        val inflater = LayoutInflater.from(this)
        for (reply in replies) {
            val chip = inflater.inflate(R.layout.item_quick_reply_chip, container, false)
            val tvEn = chip.findViewById<TextView>(R.id.tvChipEnglish)
            val tvVi = chip.findViewById<TextView>(R.id.tvChipVietnamese)
            tvEn.text = reply.english
            tvVi.text = reply.vietnamese

            chip.setOnClickListener {
                showQuickReplyReadAloudCard(reply)
            }
            container.addView(chip)
        }

        quickReplyScroll?.visibility = View.VISIBLE
        quickReplyScroll?.post { quickReplyScroll?.scrollTo(0, 0) }
    }

    private fun showQuickReplyReadAloudCard(reply: QuickReply) {
        if (isPttActive) finishPttCapture(discard = true)
        currentPttSpeakText = reply.english
        pttCardContainer?.visibility = View.VISIBLE
        tvPttStatusBadge?.text = "💡 Gợi ý trả lời (chạm 🔊 để nghe phát âm mẫu):"
        tvPttStatusBadge?.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
        tvPttEnglish?.text = reply.english
        tvPttSubtitle?.text = if (reply.phonetic.isNotBlank()) {
            "Đọc: ${reply.phonetic}  •  ${reply.vietnamese}"
        } else {
            reply.vietnamese
        }
    }

    // ==================== CORE UI & CONTROLS ====================

    private fun updateBottomHintDefault() {
        tvBottomHint?.text = "Chạm từ dịch • Kéo góc ◢"
        tvBottomHint?.setTextColor(Color.parseColor("#88FFFFFF"))
    }

    private fun updateActiveTurnAccent() {
        val nextParity = if (pendingNewTurn) !speakerTurnParity else speakerTurnParity
        viewActiveAccent?.setBackgroundColor(if (nextParity) TURN_COLOR_B else TURN_COLOR_A)
    }

    private fun toggleFontSizePanel() {
        val panel = fontSizePanel ?: return
        if (panel.visibility == View.VISIBLE) {
            panel.visibility = View.GONE
            btnFontSize?.setTextColor(Color.WHITE)
        } else {
            panel.visibility = View.VISIBLE
            btnFontSize?.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
        }
    }

    private fun applyFontSize(enSp: Int) {
        fontSizeSp = enSp.coerceIn(MIN_FONT_SP, MAX_FONT_SP)
        val viSp = (fontSizeSp - 2).coerceAtLeast(13).toFloat()
        val enFloat = fontSizeSp.toFloat()

        tvFontSizeLabel?.text = "${fontSizeSp}sp"
        tvEnglish?.setTextSize(TypedValue.COMPLEX_UNIT_SP, enFloat)
        tvVietnamese?.setTextSize(TypedValue.COMPLEX_UNIT_SP, viSp)

        for (block in historyBlocks) {
            block.tvEnglish.setTextSize(TypedValue.COMPLEX_UNIT_SP, enFloat)
            block.tvVietnamese.setTextSize(TypedValue.COMPLEX_UNIT_SP, viSp)
        }
    }

    private fun toggleLockPosition() {
        isLocked = !isLocked
        if (isLocked) {
            btnLock?.text = "🔒"
            btnLock?.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
            tvResizeHandle?.alpha = 0.25f
            Toast.makeText(this, "Đã khóa vị trí & kích thước bảng phụ đề", Toast.LENGTH_SHORT).show()
        } else {
            btnLock?.text = "🔓"
            btnLock?.setTextColor(Color.WHITE)
            tvResizeHandle?.alpha = 1.0f
            Toast.makeText(this, "Đã mở khóa di chuyển & co giãn", Toast.LENGTH_SHORT).show()
        }
    }

    private fun currentEnglishColor(): Int {
        return when (themeLevel) {
            1 -> Color.parseColor("#FFE082")
            2, 3 -> Color.WHITE
            else -> Color.parseColor("#F5F5F5")
        }
    }

    private fun applyTheme(showToast: Boolean) {
        val (bgColor, enColor, name) = when (themeLevel) {
            0 -> Triple(Color.parseColor("#CC121212"), Color.parseColor("#F5F5F5"), "Mặc định (Đen mờ 80%)")
            1 -> Triple(Color.parseColor("#E6000000"), Color.parseColor("#FFE082"), "Phong cách Netflix (Chữ vàng)")
            2 -> Triple(Color.parseColor("#73000000"), Color.parseColor("#FFFFFF"), "Điện ảnh (Kính mờ 45%)")
            3 -> Triple(Color.parseColor("#FA121212"), Color.parseColor("#FFFFFF"), "Tương phản cao (Đen tuyền)")
            else -> Triple(Color.parseColor("#CC121212"), Color.parseColor("#F5F5F5"), "Mặc định")
        }

        val shape = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(bgColor)
            cornerRadius = dpToPx(14).toFloat()
            setStroke(dpToPx(1), Color.parseColor("#33FFFFFF"))
        }
        cardContainer?.background = shape
        tvEnglish?.setTextColor(enColor)

        for (block in historyBlocks) {
            applyClickableEnglishText(block.tvEnglish, block.englishText, isPartial = false)
        }
        if (currentActiveEnglish.isNotBlank()) {
            tvEnglish?.let { applyClickableEnglishText(it, currentActiveEnglish, isPartial = true) }
        }

        if (showToast) Toast.makeText(this, name, Toast.LENGTH_SHORT).show()
    }

    private fun toggleQuickFullWidth() {
        if (isLocked) {
            Toast.makeText(this, "Đang khóa khung (bấm 🔒 để mở)", Toast.LENGTH_SHORT).show()
            return
        }
        val params = expandedParams ?: return
        val fullWidth = (screenWidthPixels * 0.96f).toInt()
        val compactWidth = dpToPx(310)
        val isAlreadyFull = params.width >= (screenWidthPixels * 0.90f).toInt()

        if (isAlreadyFull) {
            params.width = compactWidth
            params.x = (screenWidthPixels - compactWidth) / 2
            Toast.makeText(this, "Thu gọn khung vừa", Toast.LENGTH_SHORT).show()
        } else {
            params.width = fullWidth
            params.x = (screenWidthPixels - fullWidth) / 2
            Toast.makeText(this, "Phóng rộng tối đa (96% màn hình)", Toast.LENGTH_SHORT).show()
        }

        try {
            windowManager?.updateViewLayout(expandedView, params)
            prefs.edit()
                .putInt("overlay_width", params.width)
                .putInt("overlay_x", params.x)
                .apply()
        } catch (e: Exception) {
            Log.e(TAG, "Update width error: ${e.message}")
        }
    }

    private fun toggleTranslationVisibility() {
        isTranslateVisible = !isTranslateVisible
        prefs.edit().putBoolean("is_translate_visible", isTranslateVisible).apply()
        applyTranslationVisibilityUI()

        if (isTranslateVisible) {
            Toast.makeText(this, "Dịch tiếng Việt: BẬT", Toast.LENGTH_SHORT).show()
            for (block in historyBlocks) {
                if (block.vietnameseText.isBlank()) {
                    block.tvVietnamese.text = "..."
                    translationManager.translateFinal(block.englishText) { vi ->
                        lifecycleScope.launch(Dispatchers.Main) {
                            block.vietnameseText = vi
                            block.tvVietnamese.text = vi
                        }
                    }
                }
            }
            if (currentActiveEnglish.isNotBlank() && currentActiveVietnamese.isBlank()) {
                translationManager.translateFinal(currentActiveEnglish) { vi ->
                    lifecycleScope.launch(Dispatchers.Main) {
                        currentActiveVietnamese = vi
                        tvVietnamese?.text = vi
                    }
                }
            }
        } else {
            Toast.makeText(this, "Dịch tiếng Việt: TẮT (Chỉ hiện Tiếng Anh)", Toast.LENGTH_SHORT).show()
        }
    }

    private fun applyTranslationVisibilityUI() {
        val vis = if (isTranslateVisible) View.VISIBLE else View.GONE
        tvVietnamese?.visibility = vis
        for (block in historyBlocks) {
            block.tvVietnamese.visibility = vis
        }
        btnToggleTranslate?.setTextColor(
            if (isTranslateVisible) ContextCompat.getColor(this, R.color.status_green)
            else Color.parseColor("#777777")
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupCornerResizeListener(handle: View) {
        var startWidth = 0
        var startHeight = 0
        var startTouchX = 0f
        var startTouchY = 0f

        val minWidth = dpToPx(240)
        val maxWidth = (screenWidthPixels * 0.98f).toInt()
        val minHeight = dpToPx(170)
        val maxHeight = (screenHeightPixels * 0.80f).toInt()

        handle.setOnTouchListener { _, event ->
            val params = expandedParams ?: return@setOnTouchListener false
            val target = expandedView ?: return@setOnTouchListener false

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (isLocked) {
                        Toast.makeText(this, "Đang khóa khung (bấm 🔒 để mở)", Toast.LENGTH_SHORT).show()
                        return@setOnTouchListener true
                    }
                    startWidth = if (params.width > 0) params.width else target.width
                    startHeight = if (params.height > 0) params.height else target.height
                    startTouchX = event.rawX
                    startTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isLocked) return@setOnTouchListener true
                    val dx = (event.rawX - startTouchX).toInt()
                    val dy = (event.rawY - startTouchY).toInt()
                    val newW = (startWidth + dx).coerceIn(minWidth, maxWidth)
                    val newH = (startHeight + dy).coerceIn(minHeight, maxHeight)

                    if (newW != params.width || newH != params.height) {
                        params.width = newW
                        params.height = newH
                        if (params.x + params.width > screenWidthPixels) {
                            params.x = (screenWidthPixels - params.width).coerceAtLeast(0)
                        }
                        try {
                            windowManager?.updateViewLayout(target, params)
                        } catch (e: Exception) {
                            Log.e(TAG, "Resize update error: ${e.message}")
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!isLocked) {
                        prefs.edit()
                            .putInt("overlay_width", params.width)
                            .putInt("overlay_height", params.height)
                            .putInt("overlay_x", params.x)
                            .apply()
                        if (autoScrollEnabled) scrollToBottomSmooth()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun onWordTapped(rawWord: String) {
        val cleanWord = rawWord.replace(Regex("[^a-zA-Z0-9'-]"), "").trim()
        if (cleanWord.length < 2) return

        currentSelectedWord = cleanWord
        tooltipContainer?.visibility = View.VISIBLE
        tvSelectedWord?.text = cleanWord
        tvTranslatedWord?.text = "đang dịch..."

        ttsManager.speak(cleanWord)

        translationManager.translateFinal(cleanWord) { viResult ->
            lifecycleScope.launch(Dispatchers.Main) {
                currentSelectedWordVi = viResult.trim()
                tvTranslatedWord?.text = currentSelectedWordVi
            }
        }
    }

    private fun saveWordToDatabase() {
        if (currentSelectedWord.isBlank()) return
        val en = currentSelectedWord
        val vi = currentSelectedWordVi.ifBlank { "..." }

        lifecycleScope.launch(Dispatchers.IO) {
            val entity = SavedPhrase(englishText = en, vietnameseText = vi)
            database.savedPhraseDao().insert(entity)
            withContext(Dispatchers.Main) {
                Toast.makeText(this@LiveCaptionOverlayService, "★ Đã lưu từ vựng: $en -> $vi", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupBubbleView() {
        val bubble = bubbleView ?: return
        bubble.setOnClickListener { expandFromBubble() }
        setupDragListener(bubble, bubbleParams, bubbleView, persistPosition = false)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupDragListener(
        touchView: View,
        params: WindowManager.LayoutParams?,
        targetView: View?,
        persistPosition: Boolean
    ) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isClick = false

        touchView.setOnTouchListener { _, event ->
            val p = params ?: return@setOnTouchListener false
            val tv = targetView ?: return@setOnTouchListener false

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = p.x
                    initialY = p.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isClick = true
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isLocked && persistPosition) return@setOnTouchListener false
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (Math.abs(dx) > 10 || Math.abs(dy) > 10) isClick = false
                    p.x = (initialX + dx).coerceIn(0, (screenWidthPixels - dpToPx(60)).coerceAtLeast(0))
                    p.y = (initialY + dy).coerceIn(0, (screenHeightPixels - dpToPx(60)).coerceAtLeast(0))
                    try {
                        windowManager?.updateViewLayout(tv, p)
                    } catch (e: Exception) {
                        Log.e(TAG, "Drag update error: ${e.message}")
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (isClick) {
                        touchView.performClick()
                    } else if (persistPosition && !isLocked) {
                        prefs.edit()
                            .putInt("overlay_x", p.x)
                            .putInt("overlay_y", p.y)
                            .apply()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun togglePauseResume() {
        isPaused = !isPaused
        if (isPaused) {
            voskSttManager?.pause()
            // Release REMOTE_SUBMIX completely so YouTube / Bluetooth returns 100% to native system audio!
            if (!isPttActive) {
                audioCaptureManager?.stop()
            }
            btnPauseResume?.text = "▶"
            btnPauseResume?.setTextColor(ContextCompat.getColor(this, R.color.status_green))
            Toast.makeText(this, "Đã tạm dừng (trả âm thanh gốc cho hệ thống)", Toast.LENGTH_SHORT).show()
        } else {
            voskSttManager?.resume()
            if (voskSttManager?.isModelLoaded() == true) {
                audioCaptureManager?.start()
            }
            btnPauseResume?.text = "⏸"
            btnPauseResume?.setTextColor(Color.WHITE)
            Toast.makeText(this, "Tiếp tục lắng nghe & chuyển tiếp Bluetooth...", Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearCaptions() {
        segmenter.reset()
        vadDetector.resetAll()
        quickReplyGenerator.cancelPending()
        historyBlocks.clear()
        llHistoryBlocks?.removeAllViews()
        latestQuickReplies = emptyList()
        llQuickReplies?.removeAllViews()
        quickReplyScroll?.visibility = View.GONE
        pttCardContainer?.visibility = View.GONE
        currentActiveEnglish = ""
        currentActiveVietnamese = ""
        pendingNewTurn = false
        speakerTurnParity = false
        updateActiveTurnAccent()
        llActiveBlock?.visibility = View.VISIBLE
        tvEnglish?.text = "Đang lắng nghe Voice Room..."
        tvVietnamese?.text = ""
        tooltipContainer?.visibility = View.GONE
        autoScrollEnabled = true
        updateBottomHintDefault()
        voskSttManager?.reset()
    }

    private fun collapseToBubble() {
        if (isCollapsed) return
        try {
            windowManager?.removeView(expandedView)
            windowManager?.addView(bubbleView, bubbleParams)
            isCollapsed = true
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi collapse: ${e.message}")
        }
    }

    private fun expandFromBubble() {
        if (!isCollapsed) return
        try {
            windowManager?.removeView(bubbleView)
            windowManager?.addView(expandedView, expandedParams)
            isCollapsed = false
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi expand: ${e.message}")
        }
    }

    // ==================== STT + SMART VAD PIPELINE ====================

    private fun initSttAndAudio() {
        voskSttManager = VoskSttManager(
            context = this,
            onPartialText = { partial ->
                if (!isPttActive) segmenter.onPartial(partial, isFilterWordsEnabled)
            },
            onFinalText = { final ->
                if (!isPttActive) segmenter.onFinal(final, isFilterWordsEnabled)
            },
            onError = { error ->
                Log.w(TAG, "Vosk error: $error")
                lifecycleScope.launch(Dispatchers.Main) {
                    tvEnglish?.text = "[Lỗi STT: $error]"
                }
            },
            onReady = {
                Log.i(TAG, "Vosk STT đã sẵn sàng! Bắt đầu thu âm...")
                audioCaptureManager?.start()
            }
        )

        audioCaptureManager = AudioCaptureManager(
            context = this,
            sourceMode = AudioSourceMode.REMOTE_SUBMIX,
            onAudioChunk = { buffer, readSize ->
                val vad = vadDetector.processChunk(buffer, readSize, isPttMode = isPttActive)

                if (isPttActive) {
                    // Route PCM directly to Vietnamese PTT recognizer (0ms mic handoff lag)
                    vietnamesePttManager.feedAudioChunk(buffer, readSize) { partialVi ->
                        if (isPttActive) {
                            tvPttEnglish?.text = "\"$partialVi\""
                        }
                    }
                    // Auto-finish in hands-free Tap-to-Speak mode after 1.1s silence
                    if (!isPttHoldMode && vad.pttShouldAutoStop) {
                        lifecycleScope.launch(Dispatchers.Main) {
                            if (isPttActive && !isPttHoldMode) {
                                finishPttCapture(discard = false)
                            }
                        }
                    }
                } else {
                    // Normal English listening + Smart VAD speaker-turn pause detection
                    if (vad.turnPauseDetected) {
                        pendingNewTurn = true
                        lifecycleScope.launch(Dispatchers.Main) {
                            updateActiveTurnAccent()
                        }
                    }
                    voskSttManager?.processAudioChunk(buffer, readSize)
                }
            },
            onError = { msg, isFatal ->
                Log.e(TAG, "Audio error: $msg")
                lifecycleScope.launch(Dispatchers.Main) {
                    if (isFatal) {
                        Toast.makeText(this@LiveCaptionOverlayService, msg, Toast.LENGTH_LONG).show()
                    }
                }
            }
        )

        voskSttManager?.initialize()
    }

    private fun handleActiveClause(activeFormatted: String) {
        currentActiveEnglish = activeFormatted
        llActiveBlock?.visibility = View.VISIBLE
        updateActiveTurnAccent()
        tvEnglish?.let { applyClickableEnglishText(it, activeFormatted, isPartial = true) }

        if (isTranslateVisible) {
            translationManager.translatePartialDebounced(activeFormatted) { viResult ->
                lifecycleScope.launch(Dispatchers.Main) {
                    if (currentActiveEnglish == activeFormatted) {
                        currentActiveVietnamese = viResult
                        tvVietnamese?.text = viResult
                        if (autoScrollEnabled) scrollToBottomSmooth()
                    }
                }
            }
        }
        if (autoScrollEnabled) scrollToBottomSmooth()
    }

    private fun handleCommittedSentence(finalFormatted: String) {
        val container = llHistoryBlocks ?: return
        val blockView = LayoutInflater.from(this).inflate(R.layout.item_caption_block, container, false)
        val tvEn = blockView.findViewById<TextView>(R.id.tvBlockEnglish)
        val tvVi = blockView.findViewById<TextView>(R.id.tvBlockVietnamese)
        val viewAccent = blockView.findViewById<View>(R.id.viewTurnAccent)

        // Smart VAD speaker-turn separation: alternate Cyan / Amber accent + add clean top spacing
        var isNewTurnBreak = false
        if (pendingNewTurn && historyBlocks.isNotEmpty()) {
            speakerTurnParity = !speakerTurnParity
            pendingNewTurn = false
            isNewTurnBreak = true
        } else {
            pendingNewTurn = false
        }

        val accentColor = if (speakerTurnParity) TURN_COLOR_B else TURN_COLOR_A
        viewAccent.setBackgroundColor(accentColor)
        if (isNewTurnBreak) {
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dpToPx(8)
            }
            blockView.layoutParams = lp
        }

        tvEn.movementMethod = LinkMovementMethod.getInstance()
        tvEn.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp.toFloat())
        tvVi.setTextSize(TypedValue.COMPLEX_UNIT_SP, (fontSizeSp - 2).coerceAtLeast(13).toFloat())
        tvVi.visibility = if (isTranslateVisible) View.VISIBLE else View.GONE

        applyClickableEnglishText(tvEn, finalFormatted, isPartial = false)

        val previewVi = if (currentActiveVietnamese.isNotBlank()) currentActiveVietnamese else "..."
        tvVi.text = if (isTranslateVisible) previewVi else ""

        val holder = CaptionBlockHolder(
            rootView = blockView,
            tvEnglish = tvEn,
            tvVietnamese = tvVi,
            englishText = finalFormatted,
            vietnameseText = ""
        )

        if (historyBlocks.size >= MAX_HISTORY_BLOCKS) {
            val oldest = historyBlocks.pollFirst()
            if (oldest != null) container.removeView(oldest.rootView)
        }

        historyBlocks.addLast(holder)
        container.addView(blockView)

        currentActiveEnglish = ""
        currentActiveVietnamese = ""
        tvEnglish?.text = ""
        tvVietnamese?.text = ""
        llActiveBlock?.visibility = View.GONE
        updateActiveTurnAccent()

        if (autoScrollEnabled) scrollToBottomSmooth()

        // Generate 3 Quick Reply Prompts based on what the other speaker just said
        triggerQuickReplies(finalFormatted)

        if (isTranslateVisible) {
            val previousEn = if (historyBlocks.size >= 2) {
                historyBlocks.elementAt(historyBlocks.size - 2).englishText
            } else null

            translationManager.translateFinal(finalFormatted, previousEn) { viResult ->
                lifecycleScope.launch(Dispatchers.Main) {
                    holder.vietnameseText = viResult
                    holder.tvVietnamese.text = viResult
                    if (autoScrollEnabled) scrollToBottomSmooth()
                }
            }
        }
    }

    private fun scrollToBottomSmooth() {
        scrollCaptions?.post {
            scrollCaptions?.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun applyClickableEnglishText(targetView: TextView, text: String, isPartial: Boolean) {
        val ssb = SpannableStringBuilder(text)
        val words = text.split(" ")
        var currentIndex = 0

        val wordColor = if (isPartial) {
            Color.parseColor("#FFF59D")
        } else {
            currentEnglishColor()
        }

        for (word in words) {
            if (word.isBlank()) continue
            val startIndex = text.indexOf(word, currentIndex)
            if (startIndex == -1) continue
            val endIndex = startIndex + word.length
            currentIndex = endIndex

            val clickableSpan = object : ClickableSpan() {
                override fun onClick(widget: View) {
                    onWordTapped(word)
                }

                override fun updateDrawState(ds: TextPaint) {
                    super.updateDrawState(ds)
                    ds.isUnderlineText = false
                    ds.color = wordColor
                }
            }

            ssb.setSpan(clickableSpan, startIndex, endIndex, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        targetView.text = ssb
    }

    override fun onDestroy() {
        super.onDestroy()
        segmenter.reset()
        quickReplyGenerator.cancelPending()
        audioCaptureManager?.release()
        audioCaptureManager = null
        voskSttManager?.release()
        voskSttManager = null
        vietnamesePttManager.release()
        ttsManager.release()

        try {
            if (isCollapsed) {
                if (bubbleView?.windowToken != null) windowManager?.removeView(bubbleView)
            } else {
                if (expandedView?.windowToken != null) windowManager?.removeView(expandedView)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error removing overlay views: ${e.message}")
        }
    }

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }
}
