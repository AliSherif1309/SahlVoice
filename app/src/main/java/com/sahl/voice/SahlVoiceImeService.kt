package com.sahl.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.io.File
import java.text.NumberFormat
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import kotlin.math.sqrt

internal fun toggleQuickGeminiModel(currentModel: String): String =
    if (currentModel == SecurePrefs.DEFAULT_MODEL) SecurePrefs.HYDROGEN_MODEL else SecurePrefs.DEFAULT_MODEL

class SahlVoiceImeService : InputMethodService() {
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val liveExecutor = Executors.newSingleThreadExecutor()
    private val recorder by lazy { AudioRecorderHelper(this) }
    private val pcmStreamer by lazy { PcmAudioStreamer(this) }
    private val usage by lazy { GeminiUsageTracker(this) }
    private val geminiClient = GeminiVoiceClient()
    private val liveClient = GeminiLiveTranscribeClient()
    private val voiceProfile by lazy { VoiceProfileStore(this) }
    private val history by lazy { DictationHistory(File(noBackupFilesDir, DictationHistory.FILENAME)) }
    private class StreamCommitError : Exception()

    private var pendingTranscript: VoiceTranscript? = null
    private var pendingEdited = false
    private var dictationState = ImeDictationState.IDLE
    private lateinit var prefs: SecurePrefs
    private lateinit var ui: Context
    private lateinit var stage: ImageButton
    private lateinit var stageHalo: StageHaloView
    private lateinit var cancel: ImageButton
    private lateinit var retry: Button
    private lateinit var statusIcon: ImageView
    private lateinit var status: TextView
    private lateinit var livePreview: TextView
    private lateinit var myVoicePill: Button
    private lateinit var modelPill: Button
    private lateinit var timer: TextView
    private lateinit var level: EqualizerView
    private val modes = mutableListOf<Button>()
    private val quickActionButtons = mutableListOf<Button>()
    private var mode = DictationMode.CHAT
    private var panelMode = ImePanelMode.VOICE
    private var emojiCategory = EmojiCategory.SMILEYS
    private lateinit var voiceContainer: LinearLayout
    private lateinit var numpadContainer: LinearLayout
    private lateinit var emojiContainer: LinearLayout
    private lateinit var emojiGridHost: LinearLayout
    private val emojiTabButtons = linkedMapOf<EmojiCategory, Button>()
    private lateinit var numpadToggleBtn: Button
    private lateinit var emojiToggleBtn: ImageButton
    private lateinit var micReturnBtn: ImageButton
    private var inputRoot: View? = null
    private var recording = false
        set(value) {
            field = value
            inputRoot?.keepScreenOn = value
            window?.window?.let { imeWindow ->
                val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                if (value) imeWindow.addFlags(flag) else imeWindow.clearFlags(flag)
            }
        }
    private var busy = false
    private var awaitingSend = false
    private var liveActive = false
    private val liveLock = Any()
    private var liveSession: GeminiLiveTranscribeClient.Session? = null
    private val preConnectChunks = ArrayDeque<ByteArray>()
    private var cached: File? = null
    private var editSourceText: String? = null
    private var started = 0L
    @Volatile private var generation = 0
    private var job: Future<*>? = null
    private var blocked = false
    private var deleting = false
    private var stageDownAt = 0L
    private var holdStartedRecording = false
    private val holdStartRunnable = Runnable {
        if (dictationState == ImeDictationState.IDLE && !busy && !blocked && !recording) {
            holdStartedRecording = true
            performReadyHaptic()
            begin()
        }
    }
    private val insertedFeedbackReset = Runnable {
        if (dictationState == ImeDictationState.IDLE && !recording && !busy && ::status.isInitialized) {
            render(if (activeSelectionForVoiceEdit() != null) R.string.voice_edit_ready else R.string.idle)
        }
    }
    private val tick = object : Runnable {
        override fun run() {
            if (!recording) return
            val elapsed = (SystemClock.elapsedRealtime() - started) / 1000
            timer.text = String.format(ui.resources.configuration.locales[0], "%02d:%02d", elapsed / 60, elapsed % 60)
            val amp = if (liveActive) pcmStreamer.amplitude() else (sqrt(recorder.amplitude() / 32767.0) * 100).toInt()
            level.setLevel(amp)
            if (elapsed >= 120) {
                recording = false
                try {
                    if (liveActive) {
                        closeLiveSession()
                        liveActive = false
                        cached = pcmStreamer.stop()
                    } else {
                        cached = recorder.stop()
                    }
                    awaitingSend = true
                    render(R.string.recording_limit)
                } catch (_: Exception) {
                    closeLiveSession()
                    liveActive = false
                    pcmStreamer.cancel()
                    recorder.cancel()
                    render(R.string.record_error)
                }
            } else handler.postDelayed(this, 100)
        }
    }
    private val deleteRepeat = object : Runnable {
        override fun run() { if (deleting) { deleteOnce(); handler.postDelayed(this,70) } }
    }
    override fun onCreate() {
        super.onCreate(); prefs = SecurePrefs(this)
        cacheDir.listFiles()?.filter {
            (it.name.startsWith("dictation-") && it.extension == "m4a") ||
                (it.name.startsWith("dictation-live-") && it.extension == "wav")
        }?.forEach { it.delete() }
    }
    override fun onEvaluateFullscreenMode() = false
    override fun onCreateInputView(): View {
        ui = SahlUi.localized(this)
        mode = prefs.mode
        val panel = SahlUi.column(ui).apply {
            setBackgroundColor(SahlUi.surface(ui))
            layoutDirection = ui.resources.configuration.layoutDirection
        }
        voiceContainer = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
        numpadContainer = buildNumpadView()
        emojiCategory = if (RecentEmojiStore.decode(prefs.recentEmojis).isNotEmpty()) EmojiCategory.RECENT else EmojiCategory.SMILEYS
        emojiContainer = buildEmojiView()
        inputRoot?.keepScreenOn = false
        inputRoot = panel
        panel.keepScreenOn = recording
        val strip = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            background = SahlUi.subShape(ui, 12)
            val pad = SahlUi.dp(ui, 4)
            setPadding(pad, pad, pad, pad)
        }
        modes.clear()
        DictationMode.entries.forEach { value ->
            val pill = Button(ui).apply {
                text = getStringFromUi(value.label)
                isAllCaps = false
                textSize = 13f
                backgroundTintList = null
                minHeight = SahlUi.dp(ui, 38)
                minimumHeight = SahlUi.dp(ui, 38)
                setPadding(SahlUi.dp(ui, 6), 0, SahlUi.dp(ui, 6), 0)
                setOnClickListener { mode = value; updateModes() }
            }
            modes.add(pill)
            strip.addView(pill, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 38), 1f))
        }
        val settingsBtn = SahlUi.icon(ui, R.drawable.ic_settings, R.string.open_setup) { openSetup() }.apply {
            background = null
            setPadding(SahlUi.dp(ui, 8), SahlUi.dp(ui, 8), SahlUi.dp(ui, 8), SahlUi.dp(ui, 8))
            minimumWidth = SahlUi.dp(ui, 36)
            minimumHeight = SahlUi.dp(ui, 36)
            imageTintList = android.content.res.ColorStateList.valueOf(SahlUi.mutedInk(ui))
        }
        val topBar = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topBar.addView(strip, LinearLayout.LayoutParams(0, -2, 1f))
        topBar.addView(settingsBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 38), SahlUi.dp(ui, 38)).apply { marginStart = SahlUi.dp(ui, 6) })
        voiceContainer.addView(topBar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(ui, 8) })
        updateModes()
        statusIcon = ImageView(ui).apply {
            setImageResource(R.drawable.ic_check)
            imageTintList = android.content.res.ColorStateList.valueOf(SahlUi.EMERALD_BRIGHT)
            visibility = View.GONE
            contentDescription = null
        }
        status = SahlUi.text(ui, getStringFromUi(R.string.idle), 13.5f).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setTextColor(SahlUi.mutedInk(ui))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val statusRow = LinearLayout(ui).apply { gravity = Gravity.CENTER_VERTICAL }
        statusRow.addView(statusIcon, LinearLayout.LayoutParams(SahlUi.dp(ui, 16), SahlUi.dp(ui, 16)).apply { marginEnd = SahlUi.dp(ui, 6) })
        statusRow.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        myVoicePill = Button(ui).apply {
            textSize = 12f
            isAllCaps = false
            minHeight = SahlUi.dp(ui, 30)
            minimumHeight = SahlUi.dp(ui, 30)
            val inset = SahlUi.dp(ui, 10)
            setPaddingRelative(inset, 0, inset, 0)
            backgroundTintList = null
            setOnClickListener {
                if (!recording && !busy) {
                    prefs.myVoiceOnly = !prefs.myVoiceOnly
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    refreshMyVoicePill()
                }
            }
        }
        statusRow.addView(myVoicePill, LinearLayout.LayoutParams(-2, SahlUi.dp(ui, 30)).apply { marginEnd = SahlUi.dp(ui, 6) })
        modelPill = Button(ui).apply {
            textSize = 12f
            isAllCaps = false
            minHeight = SahlUi.dp(ui, 30)
            minimumHeight = SahlUi.dp(ui, 30)
            val inset = SahlUi.dp(ui, 10)
            setPaddingRelative(inset, 0, inset, 0)
            backgroundTintList = null
            setOnClickListener {
                if (!recording && !busy && prefs.providerMode != ProviderMode.GROQ_ONLY) {
                    prefs.model = toggleQuickGeminiModel(prefs.model)
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    refreshModelPill()
                }
            }
        }
        statusRow.addView(modelPill, LinearLayout.LayoutParams(-2, SahlUi.dp(ui, 30)))
        voiceContainer.addView(statusRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(ui, 6) })
        livePreview = SahlUi.text(ui, "", 15f).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.START
            visibility = View.GONE
        }
        voiceContainer.addView(livePreview)
        level = EqualizerView(ui).apply {
            contentDescription = getStringFromUi(R.string.amplitude)
        }
        voiceContainer.addView(level, LinearLayout.LayoutParams(-1, SahlUi.dp(ui, 32)).apply { bottomMargin = SahlUi.dp(ui, 4) })
        val center = LinearLayout(ui).apply { gravity = Gravity.CENTER_VERTICAL }
        val globeBtn = SahlUi.icon(ui, R.drawable.ic_globe, R.string.switch_keyboard) {
            val manager = getSystemService(InputMethodManager::class.java)
            @Suppress("DEPRECATION")
            val switched = if (Build.VERSION.SDK_INT >= 28) switchToNextInputMethod(false)
            else window.window?.attributes?.token?.let { manager.switchToNextInputMethod(it, false) } ?: false
            if (!switched) manager.showInputMethodPicker()
        }
        val micWrap = LinearLayout(ui).apply { gravity = Gravity.CENTER }
        val stageFrame = FrameLayout(ui)
        stageHalo = StageHaloView(ui).apply { visibility = View.INVISIBLE }
        stageFrame.addView(stageHalo, FrameLayout.LayoutParams(SahlUi.dp(ui, 88), SahlUi.dp(ui, 88), Gravity.CENTER))
        stage = SahlUi.icon(ui, R.drawable.ic_mic, R.string.record) {
            when (dictationState) {
                ImeDictationState.READY -> commitPendingTranscript()
                ImeDictationState.LISTENING -> stopAndSend()
                ImeDictationState.IDLE -> begin()
                ImeDictationState.PROCESSING -> Unit
            }
        }.apply {
            background = SahlUi.shape(SahlUi.EMERALD, 1000f)
            setOnTouchListener { view, event ->
                if (!view.isEnabled) return@setOnTouchListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        stageDownAt = SystemClock.elapsedRealtime()
                        holdStartedRecording = false
                        if (dictationState == ImeDictationState.IDLE && !busy && !blocked) {
                            handler.postDelayed(holdStartRunnable, ImeDictationStateMachine.HOLD_TO_TALK_THRESHOLD_MS)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        handler.removeCallbacks(holdStartRunnable)
                        val gesture = ImeDictationStateMachine.classifyStageGesture(SystemClock.elapsedRealtime() - stageDownAt)
                        if (holdStartedRecording || (gesture == StageGesture.HOLD_RELEASE && recording && dictationState == ImeDictationState.LISTENING)) {
                            holdStartedRecording = false
                            if (recording) stopAndSend()
                        } else {
                            view.performClick()
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        handler.removeCallbacks(holdStartRunnable)
                        holdStartedRecording = false
                        true
                    }
                    else -> false
                }
            }
        }
        stageFrame.addView(stage, FrameLayout.LayoutParams(SahlUi.dp(ui, 68), SahlUi.dp(ui, 68), Gravity.CENTER))
        micWrap.addView(stageFrame, LinearLayout.LayoutParams(SahlUi.dp(ui, 88), SahlUi.dp(ui, 88)))
        cancel = SahlUi.icon(ui, R.drawable.ic_cancel, R.string.cancel) { resetSession(); render(R.string.idle) }
        micWrap.addView(cancel, LinearLayout.LayoutParams(SahlUi.dp(ui, 44), SahlUi.dp(ui, 44)).apply { marginStart = SahlUi.dp(ui, 12) })
        val backspaceBtn = SahlUi.icon(ui, R.drawable.ic_backspace, R.string.backspace) { deleteOnce() }.apply {
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { deleting = true; handler.postDelayed(deleteRepeat, 400); true }
                    MotionEvent.ACTION_UP -> { stopDeleting(); view.performClick(); true }
                    MotionEvent.ACTION_CANCEL -> { stopDeleting(); true }
                    else -> true
                }
            }
        }
        center.addView(globeBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 46), SahlUi.dp(ui, 46)))
        center.addView(micWrap, LinearLayout.LayoutParams(0, -2, 1f))
        center.addView(backspaceBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 46), SahlUi.dp(ui, 46)))
        voiceContainer.addView(center, LinearLayout.LayoutParams(-1, -2).apply { topMargin = SahlUi.dp(ui, 2); bottomMargin = SahlUi.dp(ui, 2) })
        timer = SahlUi.text(ui, "", 13f).apply {
            gravity = Gravity.CENTER
            setTextColor(SahlUi.mutedInk(ui))
        }
        voiceContainer.addView(timer)
        retry = SahlUi.primaryButton(ui, getStringFromUi(R.string.retry)) { sendCached() }
        voiceContainer.addView(retry, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(ui, 6) })
        voiceContainer.addView(buildQuickActionsStrip(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = SahlUi.dp(ui, 4); bottomMargin = SahlUi.dp(ui, 6) })
        panel.addView(voiceContainer, LinearLayout.LayoutParams(-1, -2))
        panel.addView(numpadContainer, LinearLayout.LayoutParams(-1, -2))
        panel.addView(emojiContainer, LinearLayout.LayoutParams(-1, -2))
        val utilities = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val utilGap = SahlUi.dp(ui, 6)
        micReturnBtn = SahlUi.icon(ui, R.drawable.ic_mic, R.string.panel_voice) { switchPanel(ImePanelMode.VOICE) }.apply {
            imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
            background = SahlUi.shape(SahlUi.EMERALD, SahlUi.dpF(ui, 12))
            minimumWidth = SahlUi.dp(ui, 46)
            minimumHeight = SahlUi.dp(ui, 44)
        }
        numpadToggleBtn = Button(ui).apply {
            text = "123"
            isAllCaps = false
            textSize = 13.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            contentDescription = getStringFromUi(R.string.panel_numpad)
            backgroundTintList = null
            minHeight = SahlUi.dp(ui, 44)
            minimumHeight = SahlUi.dp(ui, 44)
            minWidth = SahlUi.dp(ui, 48)
            minimumWidth = SahlUi.dp(ui, 48)
            setPadding(SahlUi.dp(ui, 8), 0, SahlUi.dp(ui, 8), 0)
            setOnClickListener { switchPanel(ImePanelMode.NUMPAD) }
        }
        emojiToggleBtn = SahlUi.icon(ui, R.drawable.ic_emoji, R.string.panel_emoji) {
            switchPanel(ImePanelMode.EMOJI)
        }.apply {
            minimumWidth = SahlUi.dp(ui, 46)
            minimumHeight = SahlUi.dp(ui, 44)
            setPadding(SahlUi.dp(ui, 10), SahlUi.dp(ui, 10), SahlUi.dp(ui, 10), SahlUi.dp(ui, 10))
        }
        utilities.addView(micReturnBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 46), SahlUi.dp(ui, 44)).apply { marginEnd = utilGap })
        utilities.addView(numpadToggleBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 50), SahlUi.dp(ui, 44)).apply { marginEnd = utilGap })
        utilities.addView(emojiToggleBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 46), SahlUi.dp(ui, 44)).apply { marginEnd = utilGap })
        utilities.addView(SahlUi.icon(ui, R.drawable.ic_space, R.string.space) { currentInputConnection?.commitText(" ", 1) },
            LinearLayout.LayoutParams(0, SahlUi.dp(ui, 44), 2.2f).apply { marginEnd = utilGap })
        utilities.addView(SahlUi.icon(ui, R.drawable.ic_newline, R.string.newline) { currentInputConnection?.commitText("\n", 1) },
            LinearLayout.LayoutParams(0, SahlUi.dp(ui, 44), 1f))
        panel.addView(utilities, LinearLayout.LayoutParams(-1, -2).apply { topMargin = SahlUi.dp(ui, 4) })
        applyPanelMode()
        // Only bottom/side system insets belong to an IME window, never the status bar.
        panel.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(SahlUi.dp(ui,16)+insets.systemWindowInsetLeft,SahlUi.dp(ui,12),SahlUi.dp(ui,16)+insets.systemWindowInsetRight,SahlUi.dp(ui,12)+insets.systemWindowInsetBottom)
            insets
        }
        render(
            when {
                blocked -> R.string.password_blocked
                activeSelectionForVoiceEdit() != null -> R.string.voice_edit_ready
                else -> R.string.idle
            }
        )
        return panel
    }
    private fun getStringFromUi(id: Int) = ui.getString(id)
    private fun updateModes() {
        modes.forEachIndexed { i, button ->
            val selected = i == mode.ordinal
            button.isSelected = selected
            button.setTextColor(if (selected) android.graphics.Color.WHITE else SahlUi.mutedInk(ui))
            button.typeface = if (selected) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
            button.background = if (selected) SahlUi.shape(SahlUi.EMERALD, SahlUi.dpF(ui, 9)) else null
            button.isEnabled = !recording && !busy
        }
    }
    private fun refreshMyVoicePill() {
        if (!::myVoicePill.isInitialized) return
        val enabled = prefs.myVoiceOnly
        myVoicePill.text = getStringFromUi(if (enabled) R.string.quick_my_voice_on else R.string.quick_my_voice_off)
        myVoicePill.contentDescription = ui.getString(R.string.quick_my_voice_action, myVoicePill.text)
        myVoicePill.isEnabled = !recording && !busy
        myVoicePill.alpha = if (myVoicePill.isEnabled) 1f else 0.6f
        myVoicePill.setTextColor(if (enabled) SahlUi.GOLD else SahlUi.mutedInk(ui))
        myVoicePill.background = if (enabled) {
            SahlUi.pillShape(0x28D4A359, 0x55D4A359, SahlUi.dp(ui, 1).coerceAtLeast(1))
        } else {
            SahlUi.pillShape(SahlUi.subSurface(ui), SahlUi.border(ui), SahlUi.dp(ui, 1).coerceAtLeast(1))
        }
    }
    private fun refreshModelPill() {
        val visible = prefs.providerMode != ProviderMode.GROQ_ONLY
        modelPill.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return
        val model = prefs.model
        val hydrogen = model == SecurePrefs.HYDROGEN_MODEL
        modelPill.text = when (model) {
            SecurePrefs.HYDROGEN_MODEL -> {
                val remaining = usage.usage(model).remainingRequests ?: 0
                val numbers = NumberFormat.getIntegerInstance(ui.resources.configuration.locales[0])
                ui.getString(R.string.quick_model_hydrogen, numbers.format(remaining))
            }
            SecurePrefs.DEFAULT_MODEL -> getStringFromUi(R.string.quick_model_lite)
            else -> getStringFromUi(R.string.quick_model_custom)
        }
        modelPill.contentDescription = ui.getString(R.string.quick_model_action, modelPill.text)
        modelPill.isEnabled = !recording && !busy
        modelPill.alpha = if (modelPill.isEnabled) 1f else 0.6f
        modelPill.setTextColor(if (hydrogen) 0xFF142A23.toInt() else SahlUi.ink(ui))
        modelPill.background = if (hydrogen) {
            SahlUi.pillShape(SahlUi.GOLD)
        } else {
            SahlUi.pillShape(SahlUi.subSurface(ui), SahlUi.border(ui), SahlUi.dp(ui, 1).coerceAtLeast(1))
        }
    }
    private fun render(message: Int) {
        if (!::stage.isInitialized) return
        val isReady = dictationState == ImeDictationState.READY
        val isProcessing = dictationState == ImeDictationState.PROCESSING
        val isArrow = recording || isProcessing || isReady
        status.setText(if (isReady) R.string.status_ready else message)
        if (::statusIcon.isInitialized) {
            statusIcon.visibility = if (isReady) View.VISIBLE else View.GONE
            statusIcon.imageTintList = android.content.res.ColorStateList.valueOf(
                if (SahlUi.dark(ui)) SahlUi.EMERALD_BRIGHT else SahlUi.EMERALD
            )
        }
        status.setTextColor(
            if (isReady) (if (SahlUi.dark(ui)) SahlUi.EMERALD_BRIGHT else SahlUi.EMERALD) else SahlUi.mutedInk(ui)
        )
        status.typeface = if (isReady) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
        stage.isEnabled = !busy && !blocked && !isProcessing
        stage.setImageResource(if (isArrow) R.drawable.ic_send else R.drawable.ic_mic)
        stage.contentDescription = getStringFromUi(
            when {
                isReady -> R.string.tap_to_insert
                recording -> R.string.send
                else -> R.string.record
            }
        )
        stage.imageTintList = android.content.res.ColorStateList.valueOf(
            if (isArrow) 0xFF142A23.toInt() else android.graphics.Color.WHITE
        )
        stage.background = when {
            isReady -> SahlUi.pillShape(0xFFE5BC54.toInt(), SahlUi.EMERALD_BRIGHT, SahlUi.dp(ui, 2).coerceAtLeast(2))
            isArrow -> SahlUi.shape(0xFFE5BC54.toInt(), 1000f)
            else -> SahlUi.shape(SahlUi.EMERALD, 1000f)
        }
        if (::stageHalo.isInitialized) {
            stageHalo.setState(dictationState)
        }
        cancel.visibility = if (recording || isReady || cached != null || pendingTranscript != null || busy) View.VISIBLE else View.GONE
        retry.setText(if (awaitingSend) R.string.send_recording else R.string.retry)
        retry.visibility = if (!recording && !busy && !isReady && (cached != null || pendingTranscript != null) && !blocked) View.VISIBLE else View.GONE
        level.setActive(recording)
        if (!recording) timer.text = ""
        updateModes()
        refreshQuickActions()
        refreshMyVoicePill()
        refreshModelPill()
        applyPanelMode()
    }

    private fun performKeyHaptic() {
        val anchor = inputRoot ?: return
        val constant = if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.KEYBOARD_TAP else HapticFeedbackConstants.VIRTUAL_KEY
        anchor.performHapticFeedback(constant)
    }

    private fun switchPanel(target: ImePanelMode) {
        if (recording || busy) return
        panelMode = ImePanelStateMachine.toggle(panelMode, target)
        performKeyHaptic()
        if (panelMode == ImePanelMode.EMOJI) {
            renderEmojiGrid()
        }
        applyPanelMode()
    }

    private fun applyPanelMode() {
        if (!::voiceContainer.isInitialized || !::numpadContainer.isInitialized || !::emojiContainer.isInitialized) return
        voiceContainer.visibility = if (panelMode == ImePanelMode.VOICE) View.VISIBLE else View.GONE
        numpadContainer.visibility = if (panelMode == ImePanelMode.NUMPAD) View.VISIBLE else View.GONE
        emojiContainer.visibility = if (panelMode == ImePanelMode.EMOJI) View.VISIBLE else View.GONE
        if (::micReturnBtn.isInitialized) {
            micReturnBtn.visibility = if (panelMode == ImePanelMode.VOICE) View.GONE else View.VISIBLE
        }
        if (::numpadToggleBtn.isInitialized) {
            val active = panelMode == ImePanelMode.NUMPAD
            numpadToggleBtn.isSelected = active
            numpadToggleBtn.setTextColor(if (active) android.graphics.Color.WHITE else SahlUi.ink(ui))
            numpadToggleBtn.background = if (active) {
                SahlUi.shape(SahlUi.EMERALD, SahlUi.dpF(ui, 12))
            } else {
                SahlUi.subShape(ui, 12)
            }
        }
        if (::emojiToggleBtn.isInitialized) {
            val active = panelMode == ImePanelMode.EMOJI
            emojiToggleBtn.isSelected = active
            emojiToggleBtn.imageTintList = android.content.res.ColorStateList.valueOf(
                if (active) android.graphics.Color.WHITE else SahlUi.ink(ui)
            )
            emojiToggleBtn.background = if (active) {
                SahlUi.shape(SahlUi.EMERALD, SahlUi.dpF(ui, 12))
            } else {
                SahlUi.subShape(ui, 12)
            }
        }
    }

    private fun buildQuickActionsStrip(): View {
        val row = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        quickActionButtons.clear()
        val gap = SahlUi.dp(ui, 6)
        AiQuickAction.entries.forEachIndexed { index, action ->
            val chip = Button(ui).apply {
                text = getStringFromUi(action.labelRes)
                isAllCaps = false
                textSize = 12.5f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(SahlUi.ink(ui))
                background = SahlUi.pillShape(SahlUi.subSurface(ui), SahlUi.border(ui), SahlUi.dp(ui, 1).coerceAtLeast(1))
                backgroundTintList = null
                minHeight = SahlUi.dp(ui, 34)
                minimumHeight = SahlUi.dp(ui, 34)
                setPaddingRelative(SahlUi.dp(ui, 6), 0, SahlUi.dp(ui, 6), 0)
                setOnClickListener { runAiQuickAction(action) }
            }
            quickActionButtons.add(chip)
            row.addView(chip, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 34), 1f).apply {
                if (index < AiQuickAction.entries.lastIndex) marginEnd = gap
            })
        }
        return row
    }

    private fun refreshQuickActions() {
        val enabled = !recording && !busy && !blocked
        quickActionButtons.forEach { btn ->
            btn.isEnabled = enabled
            btn.alpha = if (enabled) 1f else 0.5f
        }
    }

    private fun readFieldTextForQuickAction(connection: InputConnection): Pair<String, Boolean>? {
        val selected = connection.getSelectedText(0)?.toString()
        if (!selected.isNullOrBlank()) return selected to true
        val extracted = runCatching { connection.getExtractedText(ExtractedTextRequest(), 0)?.text?.toString() }.getOrNull()
        if (!extracted.isNullOrBlank()) return extracted to false
        val before = connection.getTextBeforeCursor(4000, 0)?.toString().orEmpty()
        val after = connection.getTextAfterCursor(4000, 0)?.toString().orEmpty()
        val combined = before + after
        if (combined.isNotBlank()) return combined to false
        return null
    }

    private fun showTransientStatus(messageRes: Int, showCheck: Boolean = false) {
        if (!::status.isInitialized) return
        render(messageRes)
        if (showCheck && ::statusIcon.isInitialized) {
            statusIcon.visibility = View.VISIBLE
            statusIcon.imageTintList = android.content.res.ColorStateList.valueOf(
                if (SahlUi.dark(ui)) SahlUi.EMERALD_BRIGHT else SahlUi.EMERALD
            )
            status.setTextColor(if (SahlUi.dark(ui)) SahlUi.EMERALD_BRIGHT else SahlUi.EMERALD)
            status.typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        handler.removeCallbacks(insertedFeedbackReset)
        handler.postDelayed(insertedFeedbackReset, 1400L)
    }

    private fun runAiQuickAction(action: AiQuickAction) {
        if (recording || busy || blocked) return
        val connection = currentInputConnection ?: run { render(R.string.commit_error); return }
        val (sourceText, replaceSelection) = readFieldTextForQuickAction(connection) ?: run {
            performKeyHaptic()
            showTransientStatus(R.string.quick_action_empty)
            return
        }
        if (prefs.providerMode == ProviderMode.GROQ_ONLY) {
            render(R.string.missing_key)
            return
        }
        val geminiKey = runCatching { prefs.apiKey() }.getOrDefault("")
        if (geminiKey.isBlank()) {
            render(R.string.missing_key)
            openSetup()
            return
        }
        val token = ++generation
        val geminiModel = prefs.model
        val glossary = prefs.glossary
        performKeyHaptic()
        busy = true
        dictationState = ImeDictationStateMachine.next(dictationState, ImeDictationEvent.START_PROCESSING)
        render(if (action == AiQuickAction.TRANSLATE) R.string.translating else R.string.polishing)

        job = executor.submit {
            val outcome = runCatching {
                val transformed = geminiClient.streamQuickActionTransform(
                    key = geminiKey,
                    model = geminiModel,
                    action = action,
                    text = sourceText,
                    glossary = glossary,
                    usage = usage
                ) {}
                val cleaned = ArabicPostProcessor.process(transformed)
                cleaned.ifBlank { throw VoiceError.EmptyTranscript }
            }
            handler.post {
                if (!canInsert(token, connection)) return@post
                busy = false
                dictationState = ImeDictationStateMachine.next(
                    dictationState,
                    if (outcome.isSuccess) ImeDictationEvent.INSERTED else ImeDictationEvent.FAILED
                )
                outcome.fold({ result ->
                    val replaced = runCatching {
                        connection.beginBatchEdit()
                        try {
                            if (replaceSelection) {
                                connection.commitText(result, 1)
                            } else {
                                val extracted = connection.getExtractedText(ExtractedTextRequest(), 0)?.text
                                if (extracted != null) {
                                    connection.setSelection(0, extracted.length)
                                } else {
                                    val beforeLen = connection.getTextBeforeCursor(4000, 0)?.length ?: 0
                                    val afterLen = connection.getTextAfterCursor(4000, 0)?.length ?: 0
                                    connection.deleteSurroundingText(beforeLen, afterLen)
                                }
                                connection.commitText(result, 1)
                            }
                        } finally {
                            connection.endBatchEdit()
                        }
                    }.getOrDefault(false)
                    if (replaced) {
                        performReadyHaptic()
                        showTransientStatus(R.string.status_inserted, showCheck = true)
                    } else {
                        render(R.string.commit_error)
                    }
                }, { error ->
                    render(SahlUi.error(error))
                })
            }
        }
    }

    private fun buildNumpadView(): LinearLayout {
        val container = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, SahlUi.dp(ui, 2), 0, SahlUi.dp(ui, 6))
        }
        val rows = listOf(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
            listOf("+", "-", "/", ":", ".", ",", "،"),
            listOf("?", "؟", "@", "#", "%", "(", ")"),
            listOf("=", "*", "&", "!", "\"", "'")
        )
        val gap = SahlUi.dp(ui, 5)
        rows.forEachIndexed { rowIndex, keys ->
            val row = LinearLayout(ui).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            keys.forEachIndexed { keyIndex, symbol ->
                val btn = Button(ui).apply {
                    text = symbol
                    isAllCaps = false
                    textSize = if (rowIndex == 0) 17f else 16f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(SahlUi.ink(ui))
                    background = SahlUi.subShape(ui, 10)
                    backgroundTintList = null
                    minHeight = SahlUi.dp(ui, 44)
                    minimumHeight = SahlUi.dp(ui, 44)
                    minWidth = 0
                    minimumWidth = 0
                    setPadding(0, 0, 0, 0)
                    setOnClickListener {
                        performKeyHaptic()
                        currentInputConnection?.commitText(symbol, 1)
                    }
                }
                row.addView(btn, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 44), 1f).apply {
                    if (keyIndex < keys.lastIndex || rowIndex == rows.lastIndex) marginEnd = gap
                })
            }
            if (rowIndex == rows.lastIndex) {
                val delBtn = SahlUi.icon(ui, R.drawable.ic_backspace, R.string.backspace) { deleteOnce() }.apply {
                    minimumHeight = SahlUi.dp(ui, 44)
                    setOnTouchListener { view, event ->
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> { deleting = true; handler.postDelayed(deleteRepeat, 400); true }
                            MotionEvent.ACTION_UP -> { stopDeleting(); view.performClick(); true }
                            MotionEvent.ACTION_CANCEL -> { stopDeleting(); true }
                            else -> true
                        }
                    }
                }
                row.addView(delBtn, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 44), 1.35f))
            }
            container.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                if (rowIndex < rows.lastIndex) bottomMargin = gap
            })
        }
        return container
    }

    private fun buildEmojiView(): LinearLayout {
        val container = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, SahlUi.dp(ui, 2), 0, SahlUi.dp(ui, 4))
        }
        val tabBar = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tabsScroll = HorizontalScrollView(ui).apply {
            isHorizontalScrollBarEnabled = false
        }
        val tabsRow = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        emojiTabButtons.clear()
        val gap = SahlUi.dp(ui, 4)
        EmojiCategory.entries.forEachIndexed { idx, cat ->
            val tab = Button(ui).apply {
                text = getStringFromUi(cat.labelRes)
                isAllCaps = false
                textSize = 12f
                backgroundTintList = null
                minHeight = SahlUi.dp(ui, 32)
                minimumHeight = SahlUi.dp(ui, 32)
                minWidth = 0
                minimumWidth = 0
                setPaddingRelative(SahlUi.dp(ui, 10), 0, SahlUi.dp(ui, 10), 0)
                setOnClickListener {
                    emojiCategory = cat
                    performKeyHaptic()
                    refreshEmojiTabs()
                    renderEmojiGrid()
                }
            }
            emojiTabButtons[cat] = tab
            tabsRow.addView(tab, LinearLayout.LayoutParams(-2, SahlUi.dp(ui, 32)).apply {
                if (idx < EmojiCategory.entries.lastIndex) marginEnd = gap
            })
        }
        tabsScroll.addView(tabsRow)
        val emojiBackspace = SahlUi.icon(ui, R.drawable.ic_backspace, R.string.backspace) { deleteOnce() }.apply {
            minimumWidth = SahlUi.dp(ui, 38)
            minimumHeight = SahlUi.dp(ui, 34)
            setPadding(SahlUi.dp(ui, 8), SahlUi.dp(ui, 8), SahlUi.dp(ui, 8), SahlUi.dp(ui, 8))
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { deleting = true; handler.postDelayed(deleteRepeat, 400); true }
                    MotionEvent.ACTION_UP -> { stopDeleting(); view.performClick(); true }
                    MotionEvent.ACTION_CANCEL -> { stopDeleting(); true }
                    else -> true
                }
            }
        }
        tabBar.addView(tabsScroll, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = SahlUi.dp(ui, 6) })
        tabBar.addView(emojiBackspace, LinearLayout.LayoutParams(SahlUi.dp(ui, 38), SahlUi.dp(ui, 34)))
        container.addView(tabBar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(ui, 6) })

        val scroll = ScrollView(ui).apply {
            isVerticalScrollBarEnabled = true
        }
        emojiGridHost = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(emojiGridHost)
        container.addView(scroll, LinearLayout.LayoutParams(-1, SahlUi.dp(ui, 168)))
        refreshEmojiTabs()
        renderEmojiGrid()
        return container
    }

    private fun refreshEmojiTabs() {
        emojiTabButtons.forEach { (cat, btn) ->
            val selected = cat == emojiCategory
            btn.isSelected = selected
            btn.setTextColor(if (selected) android.graphics.Color.WHITE else SahlUi.mutedInk(ui))
            btn.typeface = if (selected) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
            btn.background = if (selected) SahlUi.pillShape(SahlUi.EMERALD) else SahlUi.pillShape(SahlUi.subSurface(ui), SahlUi.border(ui), SahlUi.dp(ui, 1).coerceAtLeast(1))
        }
    }

    private fun renderEmojiGrid() {
        if (!::emojiGridHost.isInitialized) return
        emojiGridHost.removeAllViews()
        val recent = RecentEmojiStore.decode(prefs.recentEmojis)
        val items = EmojiCatalog.items(emojiCategory, recent)
        if (items.isEmpty()) {
            val empty = SahlUi.text(ui, getStringFromUi(R.string.emoji_recent_empty), 13f).apply {
                gravity = Gravity.CENTER
                setTextColor(SahlUi.mutedInk(ui))
                setPadding(0, SahlUi.dp(ui, 48), 0, 0)
            }
            emojiGridHost.addView(empty, LinearLayout.LayoutParams(-1, -2))
            return
        }
        val columns = 7
        val cellHeight = SahlUi.dp(ui, 42)
        items.chunked(columns).forEach { chunk ->
            val row = LinearLayout(ui).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            chunk.forEach { emoji ->
                val cell = TextView(ui).apply {
                    text = emoji
                    textSize = 22f
                    gravity = Gravity.CENTER
                    background = null
                    setOnClickListener { insertEmoji(emoji) }
                }
                row.addView(cell, LinearLayout.LayoutParams(0, cellHeight, 1f))
            }
            repeat(columns - chunk.size) {
                row.addView(View(ui), LinearLayout.LayoutParams(0, cellHeight, 1f))
            }
            emojiGridHost.addView(row, LinearLayout.LayoutParams(-1, cellHeight))
        }
    }

    private fun insertEmoji(emoji: String) {
        performKeyHaptic()
        currentInputConnection?.commitText(emoji, 1)
        val updated = RecentEmojiStore.record(RecentEmojiStore.decode(prefs.recentEmojis), emoji)
        prefs.recentEmojis = RecentEmojiStore.encode(updated)
    }
    private fun openSetup() { resetSession(); startActivity(Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    private fun shouldUseLiveStreaming(): Boolean =
        prefs.liveStreaming &&
            prefs.providerMode != ProviderMode.GROQ_ONLY &&
            runCatching { prefs.apiKey().isNotBlank() }.getOrDefault(false)

    private fun activeSelectionForVoiceEdit(): String? {
        if (!prefs.voiceEditing) return null
        if (prefs.providerMode == ProviderMode.GROQ_ONLY) return null
        if (runCatching { prefs.apiKey().isBlank() }.getOrDefault(true)) return null
        val selected = currentInputConnection?.getSelectedText(0)?.toString()
        return GeminiLiveTranscribeClient.normalizeSourceText(selected)
    }

    private fun closeLiveSession() {
        val session = synchronized(liveLock) {
            preConnectChunks.clear()
            liveSession.also { liveSession = null }
        }
        session?.close()
    }

    private fun begin() {
        if (blocked) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { render(R.string.permission_needed); openSetup(); return }
        try {
            if (!prefs.hasDictationKey()) { render(R.string.missing_key); openSetup(); return }
        } catch (_: Exception) { render(R.string.storage_error); openSetup(); return }
        val selectedForEdit = activeSelectionForVoiceEdit()
        resetSession()
        editSourceText = selectedForEdit
        val token = generation
        if (shouldUseLiveStreaming()) {
            beginLive(token)
            return
        }
        try {
            recorder.start(useBeamforming = prefs.myVoiceOnly)
            recording = true
            dictationState = ImeDictationStateMachine.next(dictationState, ImeDictationEvent.START_LISTENING)
            started = SystemClock.elapsedRealtime()
            render(
                when {
                    editSourceText != null -> R.string.listening_voice_edit
                    prefs.myVoiceOnly -> R.string.status_listening_my_voice
                    else -> R.string.listening
                }
            )
            handler.post(tick)
        } catch (_: Exception) {
            recording = false
            dictationState = ImeDictationStateMachine.next(dictationState, ImeDictationEvent.FAILED)
            recorder.cancel()
            render(R.string.record_error)
        }
    }

    private fun beginLive(token: Int) {
        val geminiKey = runCatching { prefs.apiKey() }.getOrDefault("")
        val language = prefs.dictationLanguage
        val smart = prefs.smartTranscription
        val glossary = prefs.glossary
        val myVoice = prefs.myVoiceOnly
        val voiceEditSource = editSourceText
        val autoStopMs = if (prefs.autoStopOnSilence) 1_800L else 0L

        liveActive = true
        try {
            pcmStreamer.start(autoStopMs, useBeamforming = myVoice, callback = object : PcmAudioStreamer.Callback {
                override fun onPcmChunk(pcm: ByteArray) {
                    val active = synchronized(liveLock) {
                        val s = liveSession
                        if (s == null && liveActive && preConnectChunks.size < 60) {
                            preConnectChunks.addLast(pcm.copyOf())
                        }
                        s
                    }
                    active?.sendAudio(pcm)
                }

                override fun onAmplitude(level: Int) = Unit

                override fun onSilenceTimeout() {
                    handler.post {
                        if (recording && liveActive && token == generation) {
                            stopAndSend()
                        }
                    }
                }

                override fun onCaptureError() {
                    handler.post {
                        if (recording && token == generation) {
                            resetSession()
                            render(R.string.record_error)
                        }
                    }
                }
            })
            recording = true
            dictationState = ImeDictationStateMachine.next(dictationState, ImeDictationEvent.START_LISTENING)
            started = SystemClock.elapsedRealtime()
            render(
                when {
                    voiceEditSource != null -> R.string.listening_voice_edit
                    myVoice -> R.string.status_listening_my_voice
                    else -> R.string.listening
                }
            )
            handler.post(tick)
        } catch (_: Exception) {
            liveActive = false
            recording = false
            dictationState = ImeDictationStateMachine.next(dictationState, ImeDictationEvent.FAILED)
            pcmStreamer.cancel()
            render(R.string.record_error)
            return
        }

        liveExecutor.submit {
            val connected = runCatching {
                liveClient.startSession(
                    key = geminiKey,
                    language = language,
                    smartMode = smart,
                    glossary = glossary,
                    usage = usage,
                    sourceText = voiceEditSource,
                    listener = object : GeminiLiveTranscribeClient.Listener {
                        override fun onTranscriptUpdate(previewText: String) {
                            val display = if (smart && voiceEditSource == null) {
                                TranscriptCleaner.removeFillers(previewText)
                            } else {
                                previewText
                            }
                            handler.post {
                                if (token == generation && ::livePreview.isInitialized) {
                                    livePreview.text = display
                                    livePreview.visibility = if (display.isNotEmpty()) View.VISIBLE else View.GONE
                                }
                            }
                        }

                        override fun onError(error: VoiceError) {
                            // Keep local PCM capture running so Stop can fall back cleanly.
                        }
                    }
                )
            }
            val session = connected.getOrNull() ?: return@submit
            val buffered: List<ByteArray>
            val stillValid: Boolean
            synchronized(liveLock) {
                stillValid = token == generation && liveActive
                if (stillValid) {
                    liveSession = session
                    buffered = preConnectChunks.toList()
                    preConnectChunks.clear()
                } else {
                    buffered = emptyList()
                    preConnectChunks.clear()
                }
            }
            if (!stillValid) {
                session.close()
                return@submit
            }
            buffered.forEach { session.sendAudio(it) }
        }
    }

    private fun stopAndSend() {
        handler.removeCallbacks(tick)
        recording = false
        if (liveActive) {
            liveActive = false
            try {
                cached = pcmStreamer.stop()
                finishLiveAndSend()
            } catch (_: Exception) {
                closeLiveSession()
                pcmStreamer.cancel()
                render(R.string.record_error)
            }
            return
        }
        try { cached = recorder.stop(); sendCached() }
        catch (_: Exception) { recorder.cancel(); render(R.string.record_error) }
    }

    private fun finishLiveAndSend() {
        if (busy || blocked) return
        val connection = currentInputConnection ?: run { closeLiveSession(); render(R.string.commit_error); return }
        val file = cached ?: run { closeLiveSession(); return }
        val session = synchronized(liveLock) {
            preConnectChunks.clear()
            liveSession.also { liveSession = null }
        }
        if (session == null) {
            sendCached()
            return
        }
        if (prefs.myVoiceOnly && voiceProfile.hasProfile()) {
            session.close()
            sendCached()
            return
        }

        val token = ++generation
        val selectedMode = mode
        val providerMode = prefs.providerMode
        val geminiModel = prefs.model
        val groqModel = prefs.groqModel
        val glossary = prefs.glossary
        val smartCleanup = prefs.smartTranscription
        val myVoiceOnly = prefs.myVoiceOnly
        val dictationLang = prefs.dictationLanguage
        val voiceEditSource = editSourceText
        awaitingSend = false; busy = true; dictationState = ImeDictationStateMachine.next(dictationState, ImeDictationEvent.START_PROCESSING)
        render(if (voiceEditSource != null) R.string.editing_voice else R.string.polishing)

        job = executor.submit {
            var streamed = false
            val response = runCatching {
                val geminiKey = if (providerMode != ProviderMode.GROQ_ONLY) prefs.apiKey() else ""
                val referenceAudio = if (myVoiceOnly) voiceProfile.loadBytes() else null
                val liveOutcome = runCatching { session.finishAndAwait() }
                val rawTranscript = liveOutcome.getOrElse { error ->
                    if (error == VoiceError.EmptyTranscript) throw error
                    // Fall back to batch Gemini / Groq using the locally saved WAV file.
                    val audio = file.readBytes()
                    if (voiceEditSource != null) {
                        val edited = geminiClient.streamVoiceEdit(
                            geminiKey, geminiModel, selectedMode, audio, voiceEditSource,
                            glossary, usage, mimeType = "audio/wav",
                            referenceAudio = referenceAudio, foregroundOnly = myVoiceOnly,
                            dictationLanguage = dictationLang
                        ) { delta ->
                            commitStreamChunk(token, connection, delta, first = !streamed)
                            streamed = true
                        }
                        return@runCatching VoiceTranscript(edited, VoiceProvider.GEMINI)
                    }
                    val router = VoiceEngineRouter(
                        gemini = { m, bytes ->
                            geminiClient.stream(
                                geminiKey, geminiModel, m, bytes, glossary, usage,
                                mimeType = "audio/wav", removeFillers = smartCleanup,
                                referenceAudio = referenceAudio, foregroundOnly = myVoiceOnly,
                                dictationLanguage = dictationLang
                            ) { delta ->
                                commitStreamChunk(token, connection, delta, first = !streamed)
                                streamed = true
                            }
                        },
                        groq = { m, bytes -> cleanTranscript(GroqVoiceClient().transcribe(prefs.groqKey(), groqModel, m, bytes, glossary), smartCleanup) }
                    )
                    return@runCatching router.transcribe(
                        providerMode, prefs.hasGroqKey(), selectedMode, audio,
                        hasGeminiKey = geminiKey.isNotBlank(),
                        hasCommittedGeminiText = { streamed }
                    )
                }

                if (voiceEditSource != null) {
                    VoiceTranscript(rawTranscript, VoiceProvider.GEMINI)
                } else if (selectedMode == DictationMode.CHAT) {
                    if (ArabicPostProcessor.shouldPolishLiveChat(selectedMode, rawTranscript, geminiKey.isNotBlank())) {
                        handler.post {
                            if (token == generation && ::status.isInitialized) {
                                status.setText(R.string.polishing)
                            }
                        }
                        val polished = runCatching {
                            geminiClient.streamTextTransform(
                                geminiKey,
                                geminiModel,
                                selectedMode,
                                rawTranscript,
                                glossary,
                                usage,
                                removeFillers = smartCleanup
                            ) {}
                        }.getOrNull()
                        val finalText = polished?.takeIf { it.isNotBlank() } ?: rawTranscript
                        VoiceTranscript(cleanTranscript(finalText, smartCleanup), VoiceProvider.GEMINI)
                    } else {
                        VoiceTranscript(cleanTranscript(rawTranscript, smartCleanup), VoiceProvider.GEMINI)
                    }
                } else {
                    handler.post {
                        if (token == generation && ::status.isInitialized) {
                            status.setText(if (selectedMode == DictationMode.TRANSLATE) R.string.translating else R.string.polishing)
                        }
                    }
                    val transformed = runCatching {
                        geminiClient.streamTextTransform(geminiKey, geminiModel, selectedMode, rawTranscript, glossary, usage, removeFillers = smartCleanup) { delta ->
                            commitStreamChunk(token, connection, delta, first = !streamed)
                            streamed = true
                        }
                    }.getOrElse { error ->
                        if (streamed || error is StreamCommitError) throw error
                        val audio = file.readBytes()
                        val router = VoiceEngineRouter(
                            gemini = { m, bytes ->
                                geminiClient.stream(
                                    geminiKey, geminiModel, m, bytes, glossary, usage,
                                    mimeType = "audio/wav", removeFillers = smartCleanup,
                                    referenceAudio = referenceAudio, foregroundOnly = myVoiceOnly,
                                    dictationLanguage = dictationLang
                                ) { delta ->
                                    commitStreamChunk(token, connection, delta, first = !streamed)
                                    streamed = true
                                }
                            },
                            groq = { m, bytes -> cleanTranscript(GroqVoiceClient().transcribe(prefs.groqKey(), groqModel, m, bytes, glossary), smartCleanup) }
                        )
                        return@runCatching router.transcribe(
                            providerMode, prefs.hasGroqKey(), selectedMode, audio,
                            hasGeminiKey = geminiKey.isNotBlank(),
                            hasCommittedGeminiText = { streamed }
                        )
                    }
                    VoiceTranscript(transformed, VoiceProvider.GEMINI)
                }
            }
            deliverTranscriptionResult(token, connection, selectedMode, streamed, response, edited = voiceEditSource != null)
        }
    }

    private fun sendCached() {
        if (busy || blocked) return
        val connection = currentInputConnection ?: run { render(R.string.commit_error); return }
        pendingTranscript?.let { insertTranscript(connection, it, edited = editSourceText != null); return }
        val file = cached ?: return
        val token = ++generation
        val selectedMode = mode
        val providerMode = prefs.providerMode
        val geminiModel = prefs.model
        val groqModel = prefs.groqModel
        val glossary = prefs.glossary
        val smartCleanup = prefs.smartTranscription
        val myVoiceOnly = prefs.myVoiceOnly
        val dictationLang = prefs.dictationLanguage
        val voiceEditSource = editSourceText
        val mimeType = if (file.extension.equals("wav", ignoreCase = true)) "audio/wav" else "audio/mp4"
        val audio = try { file.readBytes() } catch (_: Exception) { render(R.string.record_error); return }
        awaitingSend = false; busy = true; dictationState = ImeDictationStateMachine.next(dictationState, ImeDictationEvent.START_PROCESSING)
        render(if (voiceEditSource != null) R.string.editing_voice else R.string.polishing)
        job = executor.submit {
            var streamed = false
            val response = runCatching {
                val geminiKey = if (providerMode != ProviderMode.GROQ_ONLY) prefs.apiKey() else ""
                val referenceAudio = if (myVoiceOnly) voiceProfile.loadBytes() else null
                if (voiceEditSource != null) {
                    val edited = geminiClient.streamVoiceEdit(
                        geminiKey, geminiModel, selectedMode, audio, voiceEditSource,
                        glossary, usage, mimeType = mimeType,
                        referenceAudio = referenceAudio, foregroundOnly = myVoiceOnly,
                        dictationLanguage = dictationLang
                    ) { delta ->
                        commitStreamChunk(token, connection, delta, first = !streamed)
                        streamed = true
                    }
                    return@runCatching VoiceTranscript(edited, VoiceProvider.GEMINI)
                }
                val router = VoiceEngineRouter(
                    gemini = { mode, bytes ->
                        geminiClient.stream(
                            geminiKey, geminiModel, mode, bytes, glossary, usage,
                            mimeType = mimeType, removeFillers = smartCleanup,
                            referenceAudio = referenceAudio, foregroundOnly = myVoiceOnly,
                            dictationLanguage = dictationLang
                        ) { delta ->
                            commitStreamChunk(token, connection, delta, first = !streamed)
                            streamed = true
                        }
                    },
                    groq = { mode, bytes -> cleanTranscript(GroqVoiceClient().transcribe(prefs.groqKey(), groqModel, mode, bytes, glossary), smartCleanup) }
                )
                router.transcribe(
                    providerMode, prefs.hasGroqKey(), selectedMode, audio,
                    hasGeminiKey = geminiKey.isNotBlank(),
                    hasCommittedGeminiText = { streamed }
                )
            }
            deliverTranscriptionResult(token, connection, selectedMode, streamed, response, edited = voiceEditSource != null)
        }
    }

    private fun cleanTranscript(text: String, smartCleanup: Boolean): String {
        val base = if (smartCleanup) TranscriptCleaner.removeFillers(text) else text
        return ArabicPostProcessor.process(base).ifEmpty {
            if (smartCleanup) throw VoiceError.EmptyTranscript else base
        }
    }

    private fun deliverTranscriptionResult(
        token: Int,
        connection: InputConnection,
        selectedMode: DictationMode,
        streamed: Boolean,
        response: Result<VoiceTranscript>,
        edited: Boolean = false
    ) {
        if (token != generation || Thread.currentThread().isInterrupted) return
        val historyFailed = response.getOrNull()?.takeIf { it.text.isNotBlank() }?.let { transcript ->
            prefs.saveHistory && runCatching { history.add(transcript, selectedMode) }.isFailure
        } ?: false
        handler.post {
            if (!canInsert(token, connection)) return@post
            busy = false
            if (streamed || response.isSuccess) {
                cached?.delete()
                cached = null
            }
            response.fold({ transcript ->
                if (streamed) {
                    if (::livePreview.isInitialized) {
                        livePreview.text = ""
                        livePreview.visibility = View.GONE
                    }
                    editSourceText = null
                    pendingEdited = false
                    dictationState = ImeDictationStateMachine.next(dictationState, ImeDictationEvent.INSERTED)
                    showTranscribed(transcript.provider, edited)
                } else {
                    val polished = transcript.copy(text = ArabicPostProcessor.process(transcript.text))
                    pendingTranscript = polished
                    pendingEdited = edited
                    dictationState = ImeDictationStateMachine.next(dictationState, ImeDictationEvent.TRANSCRIPT_READY)
                    if (ImeDictationStateMachine.shouldAutoInsert(prefs.autoInsertAfterPolish, dictationState)) {
                        insertTranscript(connection, polished, edited, autoInserted = true)
                    } else {
                        if (::livePreview.isInitialized) {
                            livePreview.text = polished.text
                            livePreview.visibility = View.VISIBLE
                        }
                        render(R.string.status_ready)
                        performReadyHaptic()
                    }
                }
                if (historyFailed) Toast.makeText(ui, R.string.history_error, Toast.LENGTH_SHORT).show()
            }, { error ->
                if (::livePreview.isInitialized) {
                    livePreview.text = ""
                    livePreview.visibility = View.GONE
                }
                dictationState = ImeDictationStateMachine.next(dictationState, ImeDictationEvent.FAILED)
                render(when {
                    streamed -> R.string.partial_transcript
                    error is StreamCommitError -> R.string.commit_error
                    else -> SahlUi.error(error)
                })
            })
        }
    }

    private fun canInsert(token: Int, connection: InputConnection) =
        token == generation && isInputViewShown && connection === currentInputConnection

    private fun commitStreamChunk(token: Int, connection: InputConnection, delta: String, first: Boolean) {
        // Wait for the UI acknowledgement so fallback sees whether text reached the editor.
        val insert = FutureTask {
            canInsert(token, connection) && runCatching {
                if (first) commit(connection, delta) else connection.commitText(delta, 1)
            }.getOrDefault(false)
        }
        if (!handler.post(insert)) throw StreamCommitError()
        try {
            if (!insert.get()) throw StreamCommitError()
        } catch (error: InterruptedException) {
            insert.cancel(false)
            Thread.currentThread().interrupt()
            throw error
        }
    }

    private fun performReadyHaptic() {
        if (::stage.isInitialized) {
            val constant = if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.KEYBOARD_TAP else HapticFeedbackConstants.VIRTUAL_KEY
            stage.performHapticFeedback(constant)
        }
    }

    private fun commitPendingTranscript() {
        val connection = currentInputConnection ?: run { render(R.string.commit_error); return }
        val transcript = pendingTranscript ?: return
        insertTranscript(connection, transcript, pendingEdited)
    }

    private fun showTranscribed(provider: VoiceProvider, edited: Boolean = false) {
        render(R.string.idle)
        val labelRes = if (edited) R.string.edited_by else R.string.transcribed_by
        status.text = ui.getString(labelRes, getStringFromUi(provider.label))
    }

    private fun insertTranscript(
        connection: InputConnection,
        transcript: VoiceTranscript,
        edited: Boolean = false,
        autoInserted: Boolean = false
    ) {
        if (runCatching { commit(connection, transcript.text) }.getOrDefault(false)) {
            pendingTranscript = null
            pendingEdited = false
            editSourceText = null
            dictationState = ImeDictationStateMachine.next(dictationState, ImeDictationEvent.INSERTED)
            if (::livePreview.isInitialized) { livePreview.text = ""; livePreview.visibility = View.GONE }
            if (autoInserted) {
                performReadyHaptic()
                render(R.string.status_inserted)
                if (::statusIcon.isInitialized) {
                    statusIcon.visibility = View.VISIBLE
                    statusIcon.imageTintList = android.content.res.ColorStateList.valueOf(
                        if (SahlUi.dark(ui)) SahlUi.EMERALD_BRIGHT else SahlUi.EMERALD
                    )
                }
                status.setTextColor(if (SahlUi.dark(ui)) SahlUi.EMERALD_BRIGHT else SahlUi.EMERALD)
                status.typeface = android.graphics.Typeface.DEFAULT_BOLD
                handler.removeCallbacks(insertedFeedbackReset)
                handler.postDelayed(insertedFeedbackReset, 1400L)
            } else {
                showTranscribed(transcript.provider, edited)
            }
        } else {
            render(R.string.commit_error)
        }
    }

    private fun commit(connection: InputConnection, text: String): Boolean {
        val selected = connection.getSelectedText(0)
        val before = connection.getTextBeforeCursor(1,0)?.toString().orEmpty()
        val leading = if (selected.isNullOrEmpty() && before.isNotEmpty() && !before.last().isWhitespace() && before.last() !in "([{\n" && text.firstOrNull()?.let { !it.isWhitespace() && it !in ".,!?;:،؛؟)]}" } == true) " " else ""
        return connection.commitText(leading + text,1)
    }
    private fun deleteOnce() {
        currentInputConnection?.let { if (!it.getSelectedText(0).isNullOrEmpty()) it.commitText("",1) else it.deleteSurroundingTextInCodePoints(1,0) }
    }
    private fun stopDeleting() { deleting = false; handler.removeCallbacks(deleteRepeat) }
    private fun resetSession() {
        generation++; job?.cancel(true); job = null; pendingTranscript = null; pendingEdited = false; busy = false; recording = false; awaitingSend = false
        holdStartedRecording = false
        dictationState = ImeDictationStateMachine.next(dictationState, ImeDictationEvent.CANCELLED)
        liveActive = false; closeLiveSession(); editSourceText = null
        handler.removeCallbacks(tick); handler.removeCallbacks(holdStartRunnable); handler.removeCallbacks(insertedFeedbackReset); stopDeleting()
        if (::stageHalo.isInitialized) stageHalo.setState(ImeDictationState.IDLE)
        if (::statusIcon.isInitialized) statusIcon.visibility = View.GONE
        if (::livePreview.isInitialized) { livePreview.text = ""; livePreview.visibility = View.GONE }
        pcmStreamer.cancel(); recorder.cancel(); cached?.delete(); cached = null
    }
    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (!::status.isInitialized || recording || busy || blocked || awaitingSend || cached != null || pendingTranscript != null) return
        if (activeSelectionForVoiceEdit() != null) {
            status.setText(R.string.voice_edit_ready)
        } else if (status.text == getStringFromUi(R.string.voice_edit_ready)) {
            status.setText(R.string.idle)
        }
    }
    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute,restarting); resetSession(); mode = prefs.mode; panelMode = ImePanelMode.VOICE
        val type = attribute?.inputType ?: 0
        val variation = type and InputType.TYPE_MASK_VARIATION
        blocked = (type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT && variation in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)) ||
            (type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }
    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info,restarting)
        // Rebuild with the latest saved language, theme and default mode.
        setInputView(onCreateInputView())
    }
    override fun onFinishInputView(finishingInput: Boolean) { resetSession(); super.onFinishInputView(finishingInput) }
    override fun onFinishInput() { resetSession(); super.onFinishInput() }
    override fun onWindowHidden() { resetSession(); super.onWindowHidden() }
    override fun onDestroy() { resetSession(); executor.shutdownNow(); liveExecutor.shutdownNow(); handler.removeCallbacksAndMessages(null); super.onDestroy() }
}
