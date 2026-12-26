package com.sahl.voice

import android.Manifest
import android.content.ClipDescription
import android.content.ClipboardManager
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
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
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
    private val lexiconExecutor = Executors.newSingleThreadExecutor()
    private val symSpell = SymSpellEngine(maxEditDistance = 2)
    private val lexiconDb by lazy { PersonalLexiconDb(this) }
    @Volatile private var cachedUnigrams: Map<String, Int> = emptyMap()
    private var lastAutoCorrection: Pair<String, String>? = null
    private var showAiInKbTopBar = false
    private var incognito = false
    private var lastLoadedGlossary: String? = null
    private var lastUiLocaleTag: String? = null
    private var lastUiDark: Boolean? = null
    @Volatile private var suggestionGen = 0
    private var lastSpaceTapMs = 0L
    private var symbolsPage = 1
    private var lastDeletedWord: String? = null
    private var lastInsertedText: String? = null
    private var lastRawTranscript: String? = null
    private val offlineFallback by lazy { OfflineSpeechFallback(this) }
    private var clipboardManager: ClipboardManager? = null
    private var clipboardItems: List<ClipboardItem> = emptyList()
    @Volatile private var unionPrayerContext: UnionPrayerContext = UnionPrayerContext.STANDALONE
    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener {
        captureCurrentPrimaryClip()
    }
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
    private lateinit var voiceEditPreview: TextView
    private lateinit var postInsertBar: LinearLayout
    private lateinit var myVoicePill: Button
    private lateinit var modelPill: Button
    private lateinit var timer: TextView
    private lateinit var level: EqualizerView
    private val modes = mutableListOf<Button>()
    private val quickActionButtons = mutableListOf<Button>()
    private var mode = DictationMode.CHAT
    private var panelMode = ImePanelMode.VOICE
    private var returnPanel = ImePanelMode.VOICE
    private var keyboardLanguage = KeyboardLanguage.AR
    private var shiftState = ShiftState.OFF
    private var lastShiftTapMs = 0L
    private var emojiCategory = EmojiCategory.SMILEYS
    private lateinit var voiceContainer: LinearLayout
    private lateinit var keyboardContainer: LinearLayout
    private lateinit var keyboardRowsHost: LinearLayout
    private lateinit var keyboardLangBtn: Button
    private lateinit var keyboardSpaceBtn: Button
    private lateinit var keyboardPunctBtn: Button
    private lateinit var keyboardEnterBtn: ImageButton
    private lateinit var keyboardStatusHint: TextView
    private val keyboardAiButtons = mutableListOf<Button>()
    private var keyboardShiftBtn: ImageButton? = null
    private val keyboardLetterButtons = mutableListOf<Pair<String, Button>>()
    private var variantPopup: PopupWindow? = null
    private lateinit var numpadContainer: LinearLayout
    private lateinit var emojiContainer: LinearLayout
    private lateinit var clipboardContainer: LinearLayout
    private lateinit var clipboardListHost: LinearLayout
    private lateinit var clipboardToggleBtn: ImageButton
    private lateinit var quickPhrasesContainer: LinearLayout
    private lateinit var quickPhrasesListHost: LinearLayout
    private lateinit var quickPhrasesContextBadge: TextView
    private lateinit var quickPhrasesLangBtn: Button
    private lateinit var quickPhrasesToggleBtn: ImageButton
    private lateinit var kbQuickPhrasesBtn: ImageButton
    private lateinit var kbSuggestionStrip: LinearLayout
    private lateinit var kbAiStrip: LinearLayout
    private lateinit var kbSuggestionToggleBtn: Button
    private val kbSuggestionChips = mutableListOf<Button>()
    private lateinit var utilitiesRow: LinearLayout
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
    private val postInsertReset = Runnable {
        if (::postInsertBar.isInitialized) {
            postInsertBar.visibility = View.GONE
        }
        lastInsertedText = null
        lastRawTranscript = null
    }
    private val keyboardHintReset = Runnable {
        if (::keyboardStatusHint.isInitialized) {
            keyboardStatusHint.visibility = View.GONE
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
        clipboardItems = ClipboardHistoryStore.pruneExpired(ClipboardHistoryStore.decode(prefs.clipboardHistory))
        prefs.clipboardHistory = ClipboardHistoryStore.encode(clipboardItems)
        clipboardManager = getSystemService(ClipboardManager::class.java)
        runCatching { clipboardManager?.addPrimaryClipChangedListener(clipboardListener) }
        val initialGlossary = prefs.glossary
        lastLoadedGlossary = initialGlossary
        lexiconExecutor.submit {
            runCatching {
                val ar = assets.open("dict_ar.tsv").bufferedReader(Charsets.UTF_8).use { it.readText() }
                symSpell.loadTsv(ar)
            }
            runCatching {
                val en = assets.open("dict_en.tsv").bufferedReader(Charsets.UTF_8).use { it.readText() }
                symSpell.loadTsv(en)
            }
            runCatching { symSpell.applyGlossary(initialGlossary) }
            cachedUnigrams = lexiconDb.getUnigramsMap()
            handler.post { refreshKeyboardSuggestions() }
        }
        refreshUnionPrayerContextAsync()
    }
    override fun onEvaluateFullscreenMode() = false
    override fun onCreateInputView(): View {
        ui = SahlUi.localized(this)
        lastUiLocaleTag = prefs.language + ":" + ui.resources.configuration.locales[0].toLanguageTag()
        lastUiDark = SahlUi.dark(ui)
        mode = prefs.mode
        val panel = SahlUi.column(ui).apply {
            setBackgroundColor(SahlUi.surface(ui))
            layoutDirection = ui.resources.configuration.layoutDirection
        }
        keyboardLanguage = prefs.keyboardLanguage
        panelMode = ImePanelStateMachine.initialPanel(prefs.defaultStartPanel)
        returnPanel = if (panelMode == ImePanelMode.KEYBOARD) ImePanelMode.KEYBOARD else ImePanelMode.VOICE
        voiceContainer = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
        keyboardContainer = buildKeyboardView()
        numpadContainer = buildNumpadView()
        emojiCategory = if (RecentEmojiStore.decode(prefs.recentEmojis).isNotEmpty()) EmojiCategory.RECENT else EmojiCategory.SMILEYS
        emojiContainer = buildEmojiView()
        clipboardContainer = buildClipboardView()
        quickPhrasesContainer = buildQuickPhrasesView()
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
        val voiceKeyboardBtn = SahlUi.icon(ui, R.drawable.ic_keyboard, R.string.panel_keyboard) {
            switchPanel(ImePanelMode.KEYBOARD)
        }.apply {
            background = null
            setPadding(SahlUi.dp(ui, 7), SahlUi.dp(ui, 7), SahlUi.dp(ui, 7), SahlUi.dp(ui, 7))
            minimumWidth = SahlUi.dp(ui, 36)
            minimumHeight = SahlUi.dp(ui, 36)
            imageTintList = android.content.res.ColorStateList.valueOf(SahlUi.mutedInk(ui))
        }
        topBar.addView(strip, LinearLayout.LayoutParams(0, -2, 1f))
        topBar.addView(voiceKeyboardBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 38), SahlUi.dp(ui, 38)).apply { marginStart = SahlUi.dp(ui, 6) })
        topBar.addView(settingsBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 38), SahlUi.dp(ui, 38)).apply { marginStart = SahlUi.dp(ui, 2) })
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
        voiceEditPreview = SahlUi.text(ui, "", 12f).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(SahlUi.GOLD_BRIGHT)
            background = SahlUi.pillShape(0x26D4A359, 0x4DD4A359, SahlUi.dp(ui, 1).coerceAtLeast(1))
            val hPad = SahlUi.dp(ui, 10)
            val vPad = SahlUi.dp(ui, 3)
            setPaddingRelative(hPad, vPad, hPad, vPad)
            visibility = View.GONE
        }
        voiceContainer.addView(voiceEditPreview, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = SahlUi.dp(ui, 4)
        })
        postInsertBar = buildPostInsertBar()
        voiceContainer.addView(postInsertBar, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = SahlUi.dp(ui, 4)
        })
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
        panel.addView(keyboardContainer, LinearLayout.LayoutParams(-1, -2))
        panel.addView(numpadContainer, LinearLayout.LayoutParams(-1, -2))
        panel.addView(emojiContainer, LinearLayout.LayoutParams(-1, -2))
        panel.addView(clipboardContainer, LinearLayout.LayoutParams(-1, -2))
        panel.addView(quickPhrasesContainer, LinearLayout.LayoutParams(-1, -2))
        val utilities = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        utilitiesRow = utilities
        val utilGap = SahlUi.dp(ui, 4)
        micReturnBtn = SahlUi.icon(ui, R.drawable.ic_mic, R.string.panel_voice) { switchPanel(ImePanelMode.VOICE) }.apply {
            imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
            background = SahlUi.shape(SahlUi.EMERALD, SahlUi.dpF(ui, 12))
            minimumWidth = SahlUi.dp(ui, 38)
            minimumHeight = SahlUi.dp(ui, 44)
            setPadding(SahlUi.dp(ui, 9), SahlUi.dp(ui, 9), SahlUi.dp(ui, 9), SahlUi.dp(ui, 9))
        }
        numpadToggleBtn = Button(ui).apply {
            text = "123"
            isAllCaps = false
            textSize = 13f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            contentDescription = getStringFromUi(R.string.panel_numpad)
            backgroundTintList = null
            minHeight = SahlUi.dp(ui, 44)
            minimumHeight = SahlUi.dp(ui, 44)
            minWidth = SahlUi.dp(ui, 42)
            minimumWidth = SahlUi.dp(ui, 42)
            setPadding(SahlUi.dp(ui, 6), 0, SahlUi.dp(ui, 6), 0)
            setOnClickListener { switchPanel(ImePanelMode.NUMPAD) }
        }
        emojiToggleBtn = SahlUi.icon(ui, R.drawable.ic_emoji, R.string.panel_emoji) {
            switchPanel(ImePanelMode.EMOJI)
        }.apply {
            minimumWidth = SahlUi.dp(ui, 38)
            minimumHeight = SahlUi.dp(ui, 44)
            setPadding(SahlUi.dp(ui, 9), SahlUi.dp(ui, 9), SahlUi.dp(ui, 9), SahlUi.dp(ui, 9))
        }
        clipboardToggleBtn = SahlUi.icon(ui, R.drawable.ic_clipboard, R.string.panel_clipboard) {
            switchPanel(ImePanelMode.CLIPBOARD)
        }.apply {
            minimumWidth = SahlUi.dp(ui, 38)
            minimumHeight = SahlUi.dp(ui, 44)
            setPadding(SahlUi.dp(ui, 9), SahlUi.dp(ui, 9), SahlUi.dp(ui, 9), SahlUi.dp(ui, 9))
        }
        quickPhrasesToggleBtn = SahlUi.icon(ui, R.drawable.ic_goodness_phrases, R.string.panel_quick_phrases) {
            switchPanel(ImePanelMode.QUICK_PHRASES)
        }.apply {
            minimumWidth = SahlUi.dp(ui, 38)
            minimumHeight = SahlUi.dp(ui, 44)
            setPadding(SahlUi.dp(ui, 9), SahlUi.dp(ui, 9), SahlUi.dp(ui, 9), SahlUi.dp(ui, 9))
        }
        utilities.addView(micReturnBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 38), SahlUi.dp(ui, 44)).apply { marginEnd = utilGap })
        utilities.addView(numpadToggleBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 42), SahlUi.dp(ui, 44)).apply { marginEnd = utilGap })
        utilities.addView(emojiToggleBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 38), SahlUi.dp(ui, 44)).apply { marginEnd = utilGap })
        utilities.addView(clipboardToggleBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 38), SahlUi.dp(ui, 44)).apply { marginEnd = utilGap })
        utilities.addView(quickPhrasesToggleBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 38), SahlUi.dp(ui, 44)).apply { marginEnd = utilGap })
        utilities.addView(SahlUi.icon(ui, R.drawable.ic_space, R.string.space) { currentInputConnection?.commitText(" ", 1) }.apply {
            minimumWidth = SahlUi.dp(ui, 36)
        }, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 44), 2.0f).apply { marginEnd = utilGap })
        utilities.addView(SahlUi.icon(ui, R.drawable.ic_newline, R.string.newline) { currentInputConnection?.commitText("\n", 1) }.apply {
            minimumWidth = SahlUi.dp(ui, 36)
        }, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 44), 1f))
        panel.addView(utilities, LinearLayout.LayoutParams(-1, -2).apply { topMargin = SahlUi.dp(ui, 4) })
        applyPanelMode()
        // Only bottom/side system insets belong to an IME window, never the status bar.
        panel.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val edges = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(SahlUi.dp(ui, 16) + edges.left, SahlUi.dp(ui, 12), SahlUi.dp(ui, 16) + edges.right, SahlUi.dp(ui, 12) + edges.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(SahlUi.dp(ui, 16) + insets.systemWindowInsetLeft, SahlUi.dp(ui, 12), SahlUi.dp(ui, 16) + insets.systemWindowInsetRight, SahlUi.dp(ui, 12) + insets.systemWindowInsetBottom)
            }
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

    private fun dismissVariantPopup() {
        variantPopup?.dismiss()
        variantPopup = null
    }

    private fun switchPanel(target: ImePanelMode) {
        if (recording || busy) return
        val quickPhrasesEnabled = prefs.quickGoodnessPhrases
        if (!ImePanelStateMachine.isPanelAllowed(target, quickPhrasesEnabled)) return
        dismissVariantPopup()
        if (target == ImePanelMode.NUMPAD ||
            target == ImePanelMode.EMOJI ||
            target == ImePanelMode.CLIPBOARD ||
            target == ImePanelMode.QUICK_PHRASES
        ) {
            if (panelMode == ImePanelMode.VOICE || panelMode == ImePanelMode.KEYBOARD) {
                returnPanel = panelMode
            }
        }
        panelMode = ImePanelStateMachine.toggle(
            current = panelMode,
            target = target,
            defaultReturn = returnPanel,
            quickPhrasesEnabled = quickPhrasesEnabled
        )
        if (panelMode == ImePanelMode.VOICE || panelMode == ImePanelMode.KEYBOARD) {
            returnPanel = panelMode
        }
        performKeyHaptic()
        if (panelMode == ImePanelMode.EMOJI) {
            renderEmojiGrid()
        } else if (panelMode == ImePanelMode.CLIPBOARD) {
            renderClipboardList()
        } else if (panelMode == ImePanelMode.QUICK_PHRASES) {
            renderQuickPhrasesPanel()
            refreshUnionPrayerContextAsync()
        } else if (panelMode == ImePanelMode.KEYBOARD) {
            renderKeyboardSmartEnter()
            refreshKeyboardSuggestions()
        }
        applyPanelMode()
    }

    private fun applyPanelMode() {
        if (!::voiceContainer.isInitialized ||
            !::keyboardContainer.isInitialized ||
            !::numpadContainer.isInitialized ||
            !::emojiContainer.isInitialized ||
            !::clipboardContainer.isInitialized ||
            !::quickPhrasesContainer.isInitialized
        ) return
        val quickPhrasesEnabled = prefs.quickGoodnessPhrases
        panelMode = ImePanelStateMachine.resolveVisiblePanel(panelMode, quickPhrasesEnabled, returnPanel)
        voiceContainer.visibility = if (panelMode == ImePanelMode.VOICE) View.VISIBLE else View.GONE
        keyboardContainer.visibility = if (panelMode == ImePanelMode.KEYBOARD) View.VISIBLE else View.GONE
        numpadContainer.visibility = if (panelMode == ImePanelMode.NUMPAD) View.VISIBLE else View.GONE
        emojiContainer.visibility = if (panelMode == ImePanelMode.EMOJI) View.VISIBLE else View.GONE
        clipboardContainer.visibility = if (panelMode == ImePanelMode.CLIPBOARD) View.VISIBLE else View.GONE
        quickPhrasesContainer.visibility = if (panelMode == ImePanelMode.QUICK_PHRASES) View.VISIBLE else View.GONE
        if (::utilitiesRow.isInitialized) {
            utilitiesRow.visibility = if (panelMode == ImePanelMode.KEYBOARD) View.GONE else View.VISIBLE
        }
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
        if (::clipboardToggleBtn.isInitialized) {
            val active = panelMode == ImePanelMode.CLIPBOARD
            clipboardToggleBtn.isSelected = active
            clipboardToggleBtn.imageTintList = android.content.res.ColorStateList.valueOf(
                if (active) android.graphics.Color.WHITE else SahlUi.ink(ui)
            )
            clipboardToggleBtn.background = if (active) {
                SahlUi.shape(SahlUi.EMERALD, SahlUi.dpF(ui, 12))
            } else {
                SahlUi.subShape(ui, 12)
            }
        }
        if (::quickPhrasesToggleBtn.isInitialized) {
            quickPhrasesToggleBtn.visibility = if (quickPhrasesEnabled) View.VISIBLE else View.GONE
            val active = panelMode == ImePanelMode.QUICK_PHRASES
            quickPhrasesToggleBtn.isSelected = active
            quickPhrasesToggleBtn.imageTintList = android.content.res.ColorStateList.valueOf(
                if (active) SahlUi.DEEP_EMERALD else SahlUi.GOLD_BRIGHT
            )
            quickPhrasesToggleBtn.background = if (active) {
                SahlUi.shape(SahlUi.GOLD_BRIGHT, SahlUi.dpF(ui, 12))
            } else {
                kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 12)
            }
        }
        if (::kbQuickPhrasesBtn.isInitialized) {
            kbQuickPhrasesBtn.visibility = if (quickPhrasesEnabled) View.VISIBLE else View.GONE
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
        keyboardAiButtons.forEach { btn ->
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
        if (::keyboardStatusHint.isInitialized && panelMode == ImePanelMode.KEYBOARD) {
            keyboardStatusHint.setText(messageRes)
            keyboardStatusHint.setTextColor(
                if (showCheck) 0xFFE5BC54.toInt() else SahlUi.mutedInk(ui)
            )
            keyboardStatusHint.visibility = View.VISIBLE
            handler.removeCallbacks(keyboardHintReset)
            handler.postDelayed(keyboardHintReset, 1400L)
        }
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
                val guarded = AntiReplyGuard.sanitize(sourceText, transformed)
                val cleaned = ArabicPostProcessor.process(guarded)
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

    private fun kbSurfaceColor() = if (SahlUi.dark(ui)) 0xFF0E2A22.toInt() else SahlUi.subSurface(ui)
    private fun kbBorderColor() = if (SahlUi.dark(ui)) 0xFF133128.toInt() else SahlUi.border(ui)

    private fun kbKeyDrawable(fillColor: Int = kbSurfaceColor(), strokeColor: Int = kbBorderColor(), radiusDp: Int = 8) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(fillColor)
            cornerRadius = SahlUi.dpF(ui, radiusDp)
            setStroke(SahlUi.dp(ui, 1).coerceAtLeast(1), strokeColor)
        }

    private fun buildKeyboardView(): LinearLayout {
        val container = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, SahlUi.dp(ui, 2), 0, SahlUi.dp(ui, 2))
        }
        val topBar = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val micBtn = SahlUi.icon(ui, R.drawable.ic_mic, R.string.panel_voice) {
            switchPanel(ImePanelMode.VOICE)
        }.apply {
            imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
            background = kbKeyDrawable(0xFF0B5D4B.toInt(), 0xFF133128.toInt(), 10)
            minimumWidth = SahlUi.dp(ui, 36)
            minimumHeight = SahlUi.dp(ui, 36)
            setPadding(SahlUi.dp(ui, 7), SahlUi.dp(ui, 7), SahlUi.dp(ui, 7), SahlUi.dp(ui, 7))
            setOnLongClickListener {
                if (!recording && !busy && !blocked) {
                    switchPanel(ImePanelMode.VOICE)
                    performReadyHaptic()
                    begin()
                    true
                } else false
            }
        }
        topBar.addView(micBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 36), SahlUi.dp(ui, 36)).apply {
            marginEnd = SahlUi.dp(ui, 5)
        })
        kbSuggestionStrip = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        kbSuggestionChips.clear()
        repeat(3) { idx ->
            val chip = Button(ui).apply {
                text = ""
                isAllCaps = false
                textSize = 12f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(SahlUi.ink(ui))
                background = SahlUi.pillShape(kbSurfaceColor(), kbBorderColor(), SahlUi.dp(ui, 1).coerceAtLeast(1))
                backgroundTintList = null
                minHeight = SahlUi.dp(ui, 32)
                minimumHeight = SahlUi.dp(ui, 32)
                minWidth = 0
                minimumWidth = 0
                setPaddingRelative(SahlUi.dp(ui, 6), 0, SahlUi.dp(ui, 6), 0)
                setOnClickListener {
                    val chosen = tag as? String ?: return@setOnClickListener
                    applySuggestion(chosen)
                }
            }
            kbSuggestionChips.add(chip)
            kbSuggestionStrip.addView(chip, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 32), 1f).apply {
                if (idx < 2) marginEnd = SahlUi.dp(ui, 4)
            })
        }
        topBar.addView(kbSuggestionStrip, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 32), 1f))

        kbAiStrip = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        keyboardAiButtons.clear()
        val kbActions = listOf(AiQuickAction.FIX, AiQuickAction.SHORTEN, AiQuickAction.TRANSLATE)
        kbActions.forEachIndexed { idx, action ->
            val chip = Button(ui).apply {
                text = getStringFromUi(action.labelRes)
                isAllCaps = false
                textSize = 11.5f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(SahlUi.ink(ui))
                background = SahlUi.pillShape(kbSurfaceColor(), kbBorderColor(), SahlUi.dp(ui, 1).coerceAtLeast(1))
                backgroundTintList = null
                minHeight = SahlUi.dp(ui, 32)
                minimumHeight = SahlUi.dp(ui, 32)
                minWidth = 0
                minimumWidth = 0
                setPaddingRelative(SahlUi.dp(ui, 5), 0, SahlUi.dp(ui, 5), 0)
                setOnClickListener { runAiQuickAction(action) }
            }
            keyboardAiButtons.add(chip)
            kbAiStrip.addView(chip, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 32), 1f).apply {
                if (idx < kbActions.lastIndex) marginEnd = SahlUi.dp(ui, 4)
            })
        }
        topBar.addView(kbAiStrip, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 32), 1f))

        kbSuggestionToggleBtn = Button(ui).apply {
            text = getStringFromUi(R.string.kb_toggle_ai)
            isAllCaps = false
            textSize = 11f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(0xFFE5BC54.toInt())
            background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 8)
            backgroundTintList = null
            minHeight = SahlUi.dp(ui, 32)
            minimumHeight = SahlUi.dp(ui, 32)
            minWidth = 0
            minimumWidth = 0
            setPaddingRelative(SahlUi.dp(ui, 6), 0, SahlUi.dp(ui, 6), 0)
            setOnClickListener {
                showAiInKbTopBar = !showAiInKbTopBar
                performKeyHaptic()
                syncKbTopBarMode()
            }
        }
        topBar.addView(kbSuggestionToggleBtn, LinearLayout.LayoutParams(-2, SahlUi.dp(ui, 32)).apply {
            marginStart = SahlUi.dp(ui, 4)
        })
        kbQuickPhrasesBtn = SahlUi.icon(ui, R.drawable.ic_goodness_phrases, R.string.panel_quick_phrases) {
            switchPanel(ImePanelMode.QUICK_PHRASES)
        }.apply {
            background = null
            setPadding(SahlUi.dp(ui, 5), SahlUi.dp(ui, 5), SahlUi.dp(ui, 5), SahlUi.dp(ui, 5))
            minimumWidth = SahlUi.dp(ui, 30)
            minimumHeight = SahlUi.dp(ui, 32)
            imageTintList = android.content.res.ColorStateList.valueOf(SahlUi.GOLD_BRIGHT)
            visibility = if (prefs.quickGoodnessPhrases) View.VISIBLE else View.GONE
        }
        topBar.addView(kbQuickPhrasesBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 30), SahlUi.dp(ui, 32)).apply {
            marginStart = SahlUi.dp(ui, 2)
        })
        val kbClipboardBtn = SahlUi.icon(ui, R.drawable.ic_clipboard, R.string.panel_clipboard) {
            switchPanel(ImePanelMode.CLIPBOARD)
        }.apply {
            background = null
            setPadding(SahlUi.dp(ui, 5), SahlUi.dp(ui, 5), SahlUi.dp(ui, 5), SahlUi.dp(ui, 5))
            minimumWidth = SahlUi.dp(ui, 30)
            minimumHeight = SahlUi.dp(ui, 32)
            imageTintList = android.content.res.ColorStateList.valueOf(SahlUi.mutedInk(ui))
        }
        topBar.addView(kbClipboardBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 30), SahlUi.dp(ui, 32)).apply {
            marginStart = SahlUi.dp(ui, 2)
        })
        val kbSettingsBtn = SahlUi.icon(ui, R.drawable.ic_settings, R.string.open_setup) { openSetup() }.apply {
            background = null
            setPadding(SahlUi.dp(ui, 5), SahlUi.dp(ui, 5), SahlUi.dp(ui, 5), SahlUi.dp(ui, 5))
            minimumWidth = SahlUi.dp(ui, 30)
            minimumHeight = SahlUi.dp(ui, 32)
            imageTintList = android.content.res.ColorStateList.valueOf(SahlUi.mutedInk(ui))
        }
        topBar.addView(kbSettingsBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 30), SahlUi.dp(ui, 32)))
        syncKbTopBarMode()
        container.addView(topBar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(ui, 4) })

        keyboardStatusHint = SahlUi.text(ui, "", 11.5f).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, 0, 0, SahlUi.dp(ui, 3))
        }
        container.addView(keyboardStatusHint, LinearLayout.LayoutParams(-1, -2))

        keyboardRowsHost = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        container.addView(keyboardRowsHost, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(ui, 5) })
        renderKeyboardRows()

        val kbBottom = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val gap = SahlUi.dp(ui, 5)
        val kbNumpadBtn = Button(ui).apply {
            text = "123"
            isAllCaps = false
            textSize = 12.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SahlUi.ink(ui))
            background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
            backgroundTintList = null
            contentDescription = getStringFromUi(R.string.panel_numpad)
            minHeight = SahlUi.dp(ui, 42)
            minimumHeight = SahlUi.dp(ui, 42)
            minWidth = 0
            minimumWidth = 0
            setPadding(0, 0, 0, 0)
            setOnClickListener { switchPanel(ImePanelMode.NUMPAD) }
        }
        val kbEmojiBtn = SahlUi.icon(ui, R.drawable.ic_emoji, R.string.panel_emoji) {
            switchPanel(ImePanelMode.EMOJI)
        }.apply {
            background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
            minimumWidth = SahlUi.dp(ui, 40)
            minimumHeight = SahlUi.dp(ui, 42)
            setPadding(SahlUi.dp(ui, 9), SahlUi.dp(ui, 9), SahlUi.dp(ui, 9), SahlUi.dp(ui, 9))
        }
        keyboardLangBtn = Button(ui).apply {
            isAllCaps = false
            textSize = 12.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(0xFFE5BC54.toInt())
            background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
            backgroundTintList = null
            contentDescription = getStringFromUi(R.string.kb_switch_lang)
            minHeight = SahlUi.dp(ui, 42)
            minimumHeight = SahlUi.dp(ui, 42)
            minWidth = 0
            minimumWidth = 0
            setPadding(0, 0, 0, 0)
            setOnClickListener {
                keyboardLanguage = if (keyboardLanguage == KeyboardLanguage.AR) KeyboardLanguage.EN else KeyboardLanguage.AR
                prefs.keyboardLanguage = keyboardLanguage
                shiftState = ShiftState.OFF
                performKeyHaptic()
                renderKeyboardRows()
                refreshKeyboardBottomChrome()
            }
        }
        keyboardSpaceBtn = Button(ui).apply {
            isAllCaps = false
            textSize = 12.5f
            setTextColor(SahlUi.mutedInk(ui))
            background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
            backgroundTintList = null
            contentDescription = getStringFromUi(R.string.space)
            minHeight = SahlUi.dp(ui, 42)
            minimumHeight = SahlUi.dp(ui, 42)
            minWidth = 0
            minimumWidth = 0
            setPadding(0, 0, 0, 0)
            var downX = 0f
            var accX = 0f
            var swiped = false
            val stepPx = SahlUi.dpF(ui, 16).coerceAtLeast(10f)
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.x
                        accX = 0f
                        swiped = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.x - downX
                        downX = event.x
                        accX += dx
                        val (steps, remainder) = KeyboardLayouts.computeCursorDelta(accX, stepPx)
                        if (steps != 0) {
                            swiped = true
                            accX = remainder
                            moveCursorBy(steps)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!swiped) {
                            performKeyHaptic()
                            handleSpacePressed()
                            view.performClick()
                        }
                        true
                    }
                    else -> false
                }
            }
        }
        keyboardPunctBtn = Button(ui).apply {
            isAllCaps = false
            textSize = 16f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SahlUi.ink(ui))
            background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
            backgroundTintList = null
            minHeight = SahlUi.dp(ui, 42)
            minimumHeight = SahlUi.dp(ui, 42)
            minWidth = 0
            minimumWidth = 0
            setPadding(0, 0, 0, 0)
            setOnClickListener {
                performKeyHaptic()
                currentInputConnection?.commitText(KeyboardLayouts.quickPunctuation(keyboardLanguage), 1)
            }
            setOnLongClickListener { view ->
                val variants = KeyboardLayouts.variantsFor(KeyboardLayouts.quickPunctuation(keyboardLanguage))
                if (variants.isNotEmpty()) {
                    showVariantPopup(view, variants)
                    true
                } else false
            }
        }
        keyboardEnterBtn = SahlUi.icon(ui, R.drawable.ic_newline, R.string.newline) {
            performKeyHaptic()
            handleSmartEnter()
        }.apply {
            background = kbKeyDrawable(0xFF0B5D4B.toInt(), 0xFF133128.toInt(), 10)
            imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
            minimumHeight = SahlUi.dp(ui, 42)
            setPadding(SahlUi.dp(ui, 10), SahlUi.dp(ui, 10), SahlUi.dp(ui, 10), SahlUi.dp(ui, 10))
        }
        kbBottom.addView(kbNumpadBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 42), SahlUi.dp(ui, 42)).apply { marginEnd = gap })
        kbBottom.addView(kbEmojiBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 40), SahlUi.dp(ui, 42)).apply { marginEnd = gap })
        kbBottom.addView(keyboardLangBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 44), SahlUi.dp(ui, 42)).apply { marginEnd = gap })
        kbBottom.addView(keyboardSpaceBtn, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 42), 1f).apply { marginEnd = gap })
        kbBottom.addView(keyboardPunctBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 38), SahlUi.dp(ui, 42)).apply { marginEnd = gap })
        kbBottom.addView(keyboardEnterBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 46), SahlUi.dp(ui, 42)))
        container.addView(kbBottom, LinearLayout.LayoutParams(-1, -2))
        refreshKeyboardBottomChrome()
        return container
    }

    private fun refreshKeyboardBottomChrome() {
        if (!::keyboardLangBtn.isInitialized) return
        keyboardLangBtn.text = if (keyboardLanguage == KeyboardLanguage.AR) "EN" else "ع"
        keyboardSpaceBtn.text = getStringFromUi(
            if (keyboardLanguage == KeyboardLanguage.AR) R.string.kb_space_ar else R.string.kb_space_en
        )
        keyboardPunctBtn.text = KeyboardLayouts.quickPunctuation(keyboardLanguage)
        renderKeyboardSmartEnter()
    }

    private fun renderKeyboardSmartEnter() {
        if (!::keyboardEnterBtn.isInitialized) return
        val action = KeyboardLayouts.resolveEnterAction(currentInputEditorInfo?.imeOptions ?: 0)
        val (iconRes, descRes) = when (action) {
            EnterAction.SEND -> R.drawable.ic_send to R.string.kb_action_send
            EnterAction.SEARCH -> R.drawable.ic_search to R.string.kb_action_search
            EnterAction.DONE -> R.drawable.ic_check to R.string.kb_action_done
            EnterAction.NEXT -> R.drawable.ic_send to R.string.kb_action_next
            EnterAction.GO -> R.drawable.ic_send to R.string.kb_action_go
            EnterAction.NEWLINE -> R.drawable.ic_newline to R.string.newline
        }
        keyboardEnterBtn.setImageResource(iconRes)
        keyboardEnterBtn.contentDescription = getStringFromUi(descRes)
    }

    private fun handleSmartEnter() {
        val ic = currentInputConnection ?: return
        val imeOptions = currentInputEditorInfo?.imeOptions ?: 0
        when (KeyboardLayouts.resolveEnterAction(imeOptions)) {
            EnterAction.SEND, EnterAction.SEARCH, EnterAction.DONE, EnterAction.NEXT, EnterAction.GO -> {
                val rawAction = imeOptions and EditorInfo.IME_MASK_ACTION
                val handled = ic.performEditorAction(rawAction)
                if (!handled) ic.commitText("\n", 1)
            }
            EnterAction.NEWLINE -> ic.commitText("\n", 1)
        }
    }

    private fun moveCursorBy(steps: Int) {
        val ic = currentInputConnection ?: return
        val keyCode = if (steps > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
        val count = kotlin.math.abs(steps).coerceAtMost(8)
        repeat(count) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
    }

    private fun renderKeyboardRows() {
        if (!::keyboardRowsHost.isInitialized) return
        keyboardRowsHost.removeAllViews()
        keyboardLetterButtons.clear()
        keyboardShiftBtn = null
        val rowGap = SahlUi.dp(ui, 5)
        val keyGap = SahlUi.dp(ui, 3)

        val keyHeightDp = (42f * prefs.keyboardHeight.scale).toInt().coerceIn(36, 52)
        val numHeightDp = (36f * prefs.keyboardHeight.scale).toInt().coerceIn(30, 44)
        val oneHandPad = when (prefs.oneHandedMode) {
            OneHandedMode.OFF -> 0 to 0
            OneHandedMode.LEFT -> 0 to SahlUi.dp(ui, 56)
            OneHandedMode.RIGHT -> SahlUi.dp(ui, 56) to 0
        }
        keyboardRowsHost.setPadding(oneHandPad.first, 0, oneHandPad.second, 0)

        val numRow = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val activeNumberRow = KeyboardLayouts.numberRow(keyboardLanguage, prefs.arabicIndicDigits)
        activeNumberRow.forEachIndexed { idx, digit ->
            val key = createKeyboardKey(digit, textSizeSp = 15f, heightDp = numHeightDp)
            numRow.addView(key, LinearLayout.LayoutParams(0, SahlUi.dp(ui, numHeightDp), 1f).apply {
                if (idx < activeNumberRow.lastIndex) marginEnd = keyGap
            })
        }
        keyboardRowsHost.addView(numRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowGap })

        val layoutRows = KeyboardLayouts.rows(keyboardLanguage)
        layoutRows.forEachIndexed { rowIdx, keys ->
            val row = LinearLayout(ui).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            if (keyboardLanguage == KeyboardLanguage.EN && rowIdx == 1) {
                row.setPadding(SahlUi.dp(ui, 12), 0, SahlUi.dp(ui, 12), 0)
            }
            if (keyboardLanguage == KeyboardLanguage.EN && rowIdx == 2) {
                val shiftBtn = SahlUi.icon(ui, R.drawable.ic_shift, R.string.kb_shift) {
                    val now = SystemClock.elapsedRealtime()
                    shiftState = ShiftStateMachine.onShiftTap(shiftState, lastShiftTapMs, now)
                    lastShiftTapMs = now
                    performKeyHaptic()
                    refreshShiftVisuals()
                }.apply {
                    minimumHeight = SahlUi.dp(ui, keyHeightDp)
                    setPadding(SahlUi.dp(ui, 9), SahlUi.dp(ui, 9), SahlUi.dp(ui, 9), SahlUi.dp(ui, 9))
                }
                keyboardShiftBtn = shiftBtn
                row.addView(shiftBtn, LinearLayout.LayoutParams(0, SahlUi.dp(ui, keyHeightDp), 1.45f).apply {
                    marginEnd = keyGap
                })
            }
            keys.forEachIndexed { keyIdx, baseKey ->
                val display = KeyboardLayouts.applyShift(baseKey, keyboardLanguage, shiftState)
                val key = createKeyboardKey(
                    baseKey = baseKey,
                    initialLabel = display,
                    textSizeSp = if (keyboardLanguage == KeyboardLanguage.AR) 17f else 16.5f,
                    heightDp = keyHeightDp
                )
                keyboardLetterButtons.add(baseKey to key)
                row.addView(key, LinearLayout.LayoutParams(0, SahlUi.dp(ui, keyHeightDp), 1f).apply {
                    if (keyIdx < keys.lastIndex || rowIdx == 2) marginEnd = keyGap
                })
            }
            if (rowIdx == 2) {
                val delBtn = SahlUi.icon(ui, R.drawable.ic_backspace, R.string.backspace) { deleteOnce() }.apply {
                    background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 8)
                    imageTintList = android.content.res.ColorStateList.valueOf(SahlUi.ink(ui))
                    minimumHeight = SahlUi.dp(ui, keyHeightDp)
                    setPadding(SahlUi.dp(ui, 9), SahlUi.dp(ui, 9), SahlUi.dp(ui, 9), SahlUi.dp(ui, 9))
                    var downX = 0f
                    var swipedWord = false
                    setOnTouchListener { view, event ->
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                downX = event.x
                                swipedWord = false
                                deleting = true
                                handler.postDelayed(deleteRepeat, 400)
                                true
                            }
                            MotionEvent.ACTION_MOVE -> {
                                if (!swipedWord && (downX - event.x) > SahlUi.dpF(ui, 36)) {
                                    swipedWord = true
                                    stopDeleting()
                                    deleteWholeWord()
                                }
                                true
                            }
                            MotionEvent.ACTION_UP -> {
                                stopDeleting()
                                if (!swipedWord) view.performClick()
                                true
                            }
                            MotionEvent.ACTION_CANCEL -> {
                                stopDeleting()
                                true
                            }
                            else -> true
                        }
                    }
                }
                val delWeight = if (keyboardLanguage == KeyboardLanguage.EN) 1.45f else 1.25f
                row.addView(delBtn, LinearLayout.LayoutParams(0, SahlUi.dp(ui, keyHeightDp), delWeight))
            }
            keyboardRowsHost.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                if (rowIdx < layoutRows.lastIndex) bottomMargin = rowGap
            })
        }
        refreshShiftVisuals()
    }

    private fun createKeyboardKey(
        baseKey: String,
        initialLabel: String = baseKey,
        textSizeSp: Float = 16f,
        heightDp: Int = 42
    ): Button = Button(ui).apply {
        text = initialLabel
        isAllCaps = false
        textSize = textSizeSp
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(SahlUi.ink(ui))
        background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 8)
        backgroundTintList = null
        minHeight = SahlUi.dp(ui, heightDp)
        minimumHeight = SahlUi.dp(ui, heightDp)
        minWidth = 0
        minimumWidth = 0
        setPadding(0, 0, 0, 0)
        setOnClickListener {
            val out = KeyboardLayouts.applyShift(baseKey, keyboardLanguage, shiftState)
            performKeyHaptic()
            lastAutoCorrection = null
            currentInputConnection?.commitText(out, 1)
            val nextShift = ShiftStateMachine.afterCharacterCommitted(shiftState)
            if (nextShift != shiftState) {
                shiftState = nextShift
                refreshShiftVisuals()
            }
            refreshKeyboardSuggestions()
        }
        val variants = KeyboardLayouts.variantsFor(baseKey)
        if (variants.isNotEmpty()) {
            setOnLongClickListener { view ->
                performKeyHaptic()
                showVariantPopup(view, variants)
                true
            }
        }
    }

    private fun refreshShiftVisuals() {
        keyboardShiftBtn?.let { btn ->
            when (shiftState) {
                ShiftState.CAPS_LOCK -> {
                    btn.background = kbKeyDrawable(0xFFE5BC54.toInt(), 0xFFE5BC54.toInt(), 8)
                    btn.imageTintList = android.content.res.ColorStateList.valueOf(0xFF091E18.toInt())
                }
                ShiftState.ONCE -> {
                    btn.background = kbKeyDrawable(0xFF0B5D4B.toInt(), 0xFF133128.toInt(), 8)
                    btn.imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
                }
                ShiftState.OFF -> {
                    btn.background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 8)
                    btn.imageTintList = android.content.res.ColorStateList.valueOf(SahlUi.ink(ui))
                }
            }
        }
        keyboardLetterButtons.forEach { (baseKey, btn) ->
            btn.text = KeyboardLayouts.applyShift(baseKey, keyboardLanguage, shiftState)
        }
    }

    private fun showVariantPopup(anchor: View, variants: List<String>) {
        dismissVariantPopup()
        val row = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = kbKeyDrawable(0xFF0E2A22.toInt(), 0xFFE5BC54.toInt(), 12)
            val pad = SahlUi.dp(ui, 4)
            setPadding(pad, pad, pad, pad)
        }
        val popup = PopupWindow(row, -2, -2, true).apply {
            isOutsideTouchable = true
            elevation = SahlUi.dpF(ui, 8)
        }
        variants.forEachIndexed { idx, variant ->
            val vBtn = Button(ui).apply {
                text = variant
                isAllCaps = false
                textSize = 18f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(0xFFE5BC54.toInt())
                background = kbKeyDrawable(0xFF091E18.toInt(), 0xFF133128.toInt(), 8)
                backgroundTintList = null
                minWidth = SahlUi.dp(ui, 42)
                minimumWidth = SahlUi.dp(ui, 42)
                minHeight = SahlUi.dp(ui, 42)
                minimumHeight = SahlUi.dp(ui, 42)
                setPadding(SahlUi.dp(ui, 8), 0, SahlUi.dp(ui, 8), 0)
                setOnClickListener {
                    performKeyHaptic()
                    currentInputConnection?.commitText(variant, 1)
                    dismissVariantPopup()
                }
            }
            row.addView(vBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 42), SahlUi.dp(ui, 42)).apply {
                if (idx < variants.lastIndex) marginEnd = SahlUi.dp(ui, 4)
            })
        }
        row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val xOff = (anchor.width - row.measuredWidth) / 2
        val yOff = -(anchor.height + row.measuredHeight + SahlUi.dp(ui, 8))
        popup.showAsDropDown(anchor, xOff, yOff)
        variantPopup = popup
    }

    private fun buildNumpadView(): LinearLayout {
        val container = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, SahlUi.dp(ui, 2), 0, SahlUi.dp(ui, 6))
        }
        renderNumpadRows(container)
        return container
    }

    private fun renderNumpadRows(container: LinearLayout) {
        container.removeAllViews()
        val rows = if (symbolsPage == 1) KeyboardLayouts.SYMBOLS_PAGE_1 else KeyboardLayouts.SYMBOLS_PAGE_2
        val gap = SahlUi.dp(ui, 5)
        rows.forEachIndexed { rowIndex, keys ->
            val row = LinearLayout(ui).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            if (rowIndex == rows.lastIndex) {
                val pageToggle = Button(ui).apply {
                    text = if (symbolsPage == 1) "=\\<" else "123"
                    isAllCaps = false
                    textSize = 13f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(SahlUi.GOLD_BRIGHT)
                    background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
                    backgroundTintList = null
                    minHeight = SahlUi.dp(ui, 44)
                    minimumHeight = SahlUi.dp(ui, 44)
                    minWidth = 0
                    minimumWidth = 0
                    setPadding(0, 0, 0, 0)
                    setOnClickListener {
                        performKeyHaptic()
                        symbolsPage = if (symbolsPage == 1) 2 else 1
                        renderNumpadRows(container)
                    }
                }
                row.addView(pageToggle, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 44), 1.35f).apply { marginEnd = gap })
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
        container.addView(tabBar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(ui, 4) })

        val searchBox = EditText(ui).apply {
            hint = getStringFromUi(R.string.emoji_search_hint)
            textSize = 12.5f
            setSingleLine(true)
            setTextColor(SahlUi.ink(ui))
            setHintTextColor(SahlUi.mutedInk(ui))
            background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 8)
            val padH = SahlUi.dp(ui, 10)
            val padV = SahlUi.dp(ui, 5)
            setPadding(padH, padV, padH, padV)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) {
                    renderEmojiGrid(s?.toString().orEmpty())
                }
            })
        }
        container.addView(searchBox, LinearLayout.LayoutParams(-1, SahlUi.dp(ui, 32)).apply { bottomMargin = SahlUi.dp(ui, 4) })

        val scroll = ScrollView(ui).apply {
            isVerticalScrollBarEnabled = true
        }
        emojiGridHost = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(emojiGridHost)
        container.addView(scroll, LinearLayout.LayoutParams(-1, SahlUi.dp(ui, 136)))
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

    private fun renderEmojiGrid(searchQuery: String = "") {
        if (!::emojiGridHost.isInitialized) return
        emojiGridHost.removeAllViews()
        val recent = RecentEmojiStore.decode(prefs.recentEmojis)
        val items = if (searchQuery.isNotBlank()) EmojiCatalog.search(searchQuery) else EmojiCatalog.items(emojiCategory, recent)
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
    private fun currentWordAndPrev(connection: InputConnection): Pair<String, String?> {
        val before = connection.getTextBeforeCursor(80, 0)?.toString().orEmpty()
        if (before.isEmpty()) return "" to null
        var idx = before.length
        while (idx > 0 && ArabicNormalizer.isWordChar(before[idx - 1])) idx--
        val current = before.substring(idx)
        val prefix = before.substring(0, idx).trimEnd()
        val prevWords = ArabicNormalizer.extractWords(prefix)
        val prev = prevWords.lastOrNull()
        return current to prev
    }

    private fun handleSpacePressed() {
        val ic = currentInputConnection ?: return
        val now = SystemClock.elapsedRealtime()
        val beforeDouble = ic.getTextBeforeCursor(4, 0)?.toString().orEmpty()
        if (KeyboardLayouts.shouldApplyDoubleSpacePeriod(prefs.doubleSpacePeriod, lastSpaceTapMs, now, beforeDouble)) {
            ic.beginBatchEdit()
            try {
                ic.deleteSurroundingText(1, 0)
                ic.commitText(". ", 1)
            } finally {
                ic.endBatchEdit()
            }
            lastSpaceTapMs = 0L
            lastAutoCorrection = null
            refreshKeyboardSuggestions()
            return
        }
        lastSpaceTapMs = now
        val (current, prev) = currentWordAndPrev(ic)
        if (!blocked && !incognito && current.length >= 2) {
            val bigramHints = lexiconDb.getBigramsFor(prev)
            val correction = if (prefs.autoCorrectOnSpace && symSpell.isLoaded) {
                symSpell.bestAutoCorrection(current, cachedUnigrams, bigramHints)
            } else null
            if (correction != null && correction != current) {
                ic.beginBatchEdit()
                try {
                    ic.deleteSurroundingText(current.length, 0)
                    ic.commitText("$correction ", 1)
                } finally {
                    ic.endBatchEdit()
                }
                lastAutoCorrection = current to correction
                learnWordAsync(correction, prev)
                refreshKeyboardSuggestions()
                return
            }
            lastAutoCorrection = null
            learnWordAsync(current, prev)
        } else {
            lastAutoCorrection = null
        }
        ic.commitText(" ", 1)
        refreshKeyboardSuggestions()
    }

    private fun deleteWholeWord() {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(60, 0)?.toString().orEmpty()
        if (before.isEmpty()) return
        var end = before.length
        while (end > 0 && before[end - 1].isWhitespace()) end--
        var start = end
        while (start > 0 && !before[start - 1].isWhitespace()) start--
        val deleteCount = before.length - start
        if (deleteCount <= 0) return
        val removed = before.substring(start, end)
        ic.deleteSurroundingText(deleteCount, 0)
        if (removed.isNotBlank()) {
            lastDeletedWord = removed
            performKeyHaptic()
            refreshKeyboardSuggestions()
        }
    }

    private fun learnWordAsync(word: String, prevWord: String?) {
        if (blocked || incognito || word.length < 2) return
        lexiconExecutor.submit {
            lexiconDb.learnWord(word, prevWord)
            cachedUnigrams = lexiconDb.getUnigramsMap()
        }
    }

    private fun applySuggestion(word: String) {
        val ic = currentInputConnection ?: return
        performKeyHaptic()
        val (current, prev) = currentWordAndPrev(ic)
        ic.beginBatchEdit()
        try {
            if (current.isNotEmpty()) {
                ic.deleteSurroundingText(current.length, 0)
            }
            ic.commitText("$word ", 1)
        } finally {
            ic.endBatchEdit()
        }
        lastAutoCorrection = if (current.isNotEmpty() && current != word) current to word else null
        learnWordAsync(word, prev)
        refreshKeyboardSuggestions()
    }

    private fun syncKbTopBarMode() {
        if (!::kbSuggestionStrip.isInitialized || !::kbAiStrip.isInitialized || !::kbSuggestionToggleBtn.isInitialized) return
        kbSuggestionStrip.visibility = if (showAiInKbTopBar) View.GONE else View.VISIBLE
        kbAiStrip.visibility = if (showAiInKbTopBar) View.VISIBLE else View.GONE
        kbSuggestionToggleBtn.background = if (showAiInKbTopBar) {
            kbKeyDrawable(0xFF0B5D4B.toInt(), 0xFF133128.toInt(), 8)
        } else {
            kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 8)
        }
        if (!showAiInKbTopBar) refreshKeyboardSuggestions()
    }

    private fun refreshKeyboardSuggestions() {
        if (!::kbSuggestionStrip.isInitialized || kbSuggestionChips.isEmpty()) return
        if (showAiInKbTopBar || blocked) return
        val restored = lastDeletedWord
        if (!restored.isNullOrBlank()) {
            val chip0 = kbSuggestionChips[0]
            chip0.text = ui.getString(R.string.restore_deleted, restored)
            chip0.tag = restored
            chip0.isEnabled = true
            chip0.alpha = 1f
            chip0.setTextColor(0xFF091E18.toInt())
            chip0.typeface = android.graphics.Typeface.DEFAULT_BOLD
            chip0.background = SahlUi.pillShape(0xFFE5BC54.toInt(), 0xFFE5BC54.toInt(), SahlUi.dp(ui, 1).coerceAtLeast(1))
            lastDeletedWord = null
            for (i in 1 until kbSuggestionChips.size) {
                val c = kbSuggestionChips[i]
                c.text = ""
                c.tag = null
                c.isEnabled = false
                c.alpha = 0.35f
            }
            return
        }
        val ic = currentInputConnection ?: return
        val (current, prev) = currentWordAndPrev(ic)
        val gen = ++suggestionGen
        lexiconExecutor.submit {
            val candidates: List<SuggestionCandidate> = if (current.isNotEmpty()) {
                val bigrams = if (incognito) emptyMap() else lexiconDb.getBigramsFor(prev)
                if (symSpell.isLoaded) symSpell.suggest(current, limit = 3, personalUnigrams = cachedUnigrams, bigramHints = bigrams) else emptyList()
            } else {
                val bigrams = if (incognito) emptyMap() else lexiconDb.getBigramsFor(prev)
                PersonalLexiconScorer.rankNextWords(bigrams, cachedUnigrams, limit = 3)
                    .map { SuggestionCandidate(it, distance = 0, score = 0.0, isCorrection = false) }
            }
            handler.post {
                if (gen != suggestionGen || !::kbSuggestionStrip.isInitialized || showAiInKbTopBar) return@post
                kbSuggestionChips.forEachIndexed { idx, chip ->
                    val cand = candidates.getOrNull(idx)
                    if (cand == null) {
                        chip.text = ""
                        chip.tag = null
                        chip.isEnabled = false
                        chip.alpha = 0.35f
                        chip.setTextColor(SahlUi.mutedInk(ui))
                        chip.background = SahlUi.pillShape(kbSurfaceColor(), kbBorderColor(), SahlUi.dp(ui, 1).coerceAtLeast(1))
                    } else {
                        chip.text = cand.text
                        chip.tag = cand.text
                        chip.isEnabled = true
                        chip.alpha = 1f
                        val highlight = idx == 0 && cand.isCorrection
                        chip.setTextColor(if (highlight) 0xFF091E18.toInt() else SahlUi.ink(ui))
                        chip.typeface = if (highlight) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
                        chip.background = if (highlight) {
                            SahlUi.pillShape(0xFFE5BC54.toInt(), 0xFFE5BC54.toInt(), SahlUi.dp(ui, 1).coerceAtLeast(1))
                        } else {
                            SahlUi.pillShape(kbSurfaceColor(), kbBorderColor(), SahlUi.dp(ui, 1).coerceAtLeast(1))
                        }
                    }
                }
            }
        }
    }

    private fun captureCurrentPrimaryClip() {
        if (blocked || incognito) return
        val cm = clipboardManager ?: return
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return
        if (clip.itemCount <= 0) return
        val isSensitive = if (Build.VERSION.SDK_INT >= 33) {
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        } else false
        if (isSensitive) return
        val text = clip.getItemAt(0)?.coerceToText(this)?.toString() ?: return
        val updated = ClipboardHistoryStore.add(clipboardItems, text, isSensitive = false)
        if (updated != clipboardItems) {
            clipboardItems = updated
            prefs.clipboardHistory = ClipboardHistoryStore.encode(updated)
            handler.post {
                if (panelMode == ImePanelMode.CLIPBOARD) renderClipboardList()
            }
        }
    }

    private fun persistClipboard() {
        prefs.clipboardHistory = ClipboardHistoryStore.encode(clipboardItems)
        renderClipboardList()
    }

    private fun buildClipboardView(): LinearLayout {
        val container = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, SahlUi.dp(ui, 2), 0, SahlUi.dp(ui, 4))
        }
        val header = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = SahlUi.text(ui, getStringFromUi(R.string.panel_clipboard), 13.5f).apply {
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(0xFFE5BC54.toInt())
        }
        val clearBtn = Button(ui).apply {
            text = getStringFromUi(R.string.clipboard_clear_unpinned)
            isAllCaps = false
            textSize = 11.5f
            setTextColor(SahlUi.mutedInk(ui))
            background = SahlUi.pillShape(kbSurfaceColor(), kbBorderColor(), SahlUi.dp(ui, 1).coerceAtLeast(1))
            backgroundTintList = null
            minHeight = SahlUi.dp(ui, 30)
            minimumHeight = SahlUi.dp(ui, 30)
            setPaddingRelative(SahlUi.dp(ui, 10), 0, SahlUi.dp(ui, 10), 0)
            setOnClickListener {
                performKeyHaptic()
                clipboardItems = ClipboardHistoryStore.clearUnpinned(clipboardItems)
                persistClipboard()
            }
        }
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(clearBtn, LinearLayout.LayoutParams(-2, SahlUi.dp(ui, 30)))
        container.addView(header, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(ui, 6) })

        val scroll = ScrollView(ui).apply { isVerticalScrollBarEnabled = true }
        clipboardListHost = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(clipboardListHost)
        container.addView(scroll, LinearLayout.LayoutParams(-1, SahlUi.dp(ui, 168)))
        renderClipboardList()
        return container
    }

    private fun renderClipboardList() {
        if (!::clipboardListHost.isInitialized) return
        clipboardItems = ClipboardHistoryStore.pruneExpired(clipboardItems)
        clipboardListHost.removeAllViews()
        if (clipboardItems.isEmpty()) {
            val empty = SahlUi.text(ui, getStringFromUi(R.string.clipboard_empty), 13f).apply {
                gravity = Gravity.CENTER
                setTextColor(SahlUi.mutedInk(ui))
                setPadding(0, SahlUi.dp(ui, 44), 0, 0)
            }
            clipboardListHost.addView(empty, LinearLayout.LayoutParams(-1, -2))
            return
        }
        clipboardItems.forEach { item ->
            val row = LinearLayout(ui).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = kbKeyDrawable(
                    if (item.pinned) 0xFF133128.toInt() else kbSurfaceColor(),
                    if (item.pinned) 0xFFE5BC54.toInt() else kbBorderColor(),
                    10
                )
                val pad = SahlUi.dp(ui, 8)
                setPadding(pad, pad, pad, pad)
            }
            val textCol = LinearLayout(ui).apply {
                orientation = LinearLayout.VERTICAL
                setOnClickListener {
                    performKeyHaptic()
                    currentInputConnection?.commitText(item.text, 1)
                }
            }
            if (item.pinned) {
                val badge = SahlUi.text(ui, getStringFromUi(R.string.clipboard_pinned_badge), 10.5f).apply {
                    setTextColor(0xFFE5BC54.toInt())
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                }
                textCol.addView(badge)
            }
            val preview = SahlUi.text(ui, item.text, 13f).apply {
                setTextColor(SahlUi.ink(ui))
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            }
            textCol.addView(preview)
            val pinBtn = Button(ui).apply {
                text = getStringFromUi(if (item.pinned) R.string.clipboard_unpin else R.string.clipboard_pin)
                isAllCaps = false
                textSize = 11f
                setTextColor(if (item.pinned) 0xFFE5BC54.toInt() else SahlUi.mutedInk(ui))
                background = null
                minWidth = 0
                minimumWidth = 0
                minHeight = SahlUi.dp(ui, 30)
                minimumHeight = SahlUi.dp(ui, 30)
                setPadding(SahlUi.dp(ui, 6), 0, SahlUi.dp(ui, 6), 0)
                setOnClickListener {
                    performKeyHaptic()
                    clipboardItems = ClipboardHistoryStore.togglePin(clipboardItems, item.text)
                    persistClipboard()
                }
            }
            val delBtn = SahlUi.icon(ui, R.drawable.ic_cancel, R.string.clipboard_delete) {
                performKeyHaptic()
                clipboardItems = ClipboardHistoryStore.remove(clipboardItems, item.text)
                persistClipboard()
            }.apply {
                background = null
                minimumWidth = SahlUi.dp(ui, 30)
                minimumHeight = SahlUi.dp(ui, 30)
                setPadding(SahlUi.dp(ui, 6), SahlUi.dp(ui, 6), SahlUi.dp(ui, 6), SahlUi.dp(ui, 6))
                imageTintList = android.content.res.ColorStateList.valueOf(SahlUi.mutedInk(ui))
            }
            row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = SahlUi.dp(ui, 6) })
            row.addView(pinBtn, LinearLayout.LayoutParams(-2, SahlUi.dp(ui, 30)))
            row.addView(delBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 30), SahlUi.dp(ui, 30)))
            clipboardListHost.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(ui, 5) })
        }
    }

    private fun refreshUnionPrayerContextAsync() {
        runCatching {
            lexiconExecutor.submit {
                val latest = SahlPrayerStateReader.read(this)
                if (latest != unionPrayerContext) {
                    unionPrayerContext = latest
                    handler.post {
                        if (panelMode == ImePanelMode.QUICK_PHRASES) {
                            renderQuickPhrasesPanel()
                        }
                    }
                }
            }
        }
    }

    private fun buildQuickPhrasesView(): LinearLayout {
        val container = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, SahlUi.dp(ui, 2), 0, SahlUi.dp(ui, 4))
        }
        val header = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = SahlUi.text(ui, getStringFromUi(R.string.quick_goodness_phrases), 13.5f).apply {
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SahlUi.GOLD_BRIGHT)
        }
        quickPhrasesContextBadge = SahlUi.badge(
            ui,
            "",
            0x28E5BC54,
            SahlUi.GOLD_BRIGHT,
            0x55E5BC54
        ).apply {
            visibility = View.GONE
        }
        quickPhrasesLangBtn = Button(ui).apply {
            isAllCaps = false
            textSize = 11.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SahlUi.GOLD_BRIGHT)
            background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 8)
            backgroundTintList = null
            contentDescription = getStringFromUi(R.string.kb_switch_lang)
            minWidth = SahlUi.dp(ui, 36)
            minimumWidth = SahlUi.dp(ui, 36)
            minHeight = SahlUi.dp(ui, 30)
            minimumHeight = SahlUi.dp(ui, 30)
            setPaddingRelative(SahlUi.dp(ui, 8), 0, SahlUi.dp(ui, 8), 0)
            setOnClickListener {
                keyboardLanguage = if (keyboardLanguage == KeyboardLanguage.AR) KeyboardLanguage.EN else KeyboardLanguage.AR
                prefs.keyboardLanguage = keyboardLanguage
                shiftState = ShiftState.OFF
                performKeyHaptic()
                renderKeyboardRows()
                refreshKeyboardBottomChrome()
                renderQuickPhrasesPanel()
            }
        }
        val closeBtn = SahlUi.icon(ui, R.drawable.ic_cancel, R.string.quick_phrases_close) {
            switchPanel(ImePanelMode.QUICK_PHRASES)
        }.apply {
            background = null
            minimumWidth = SahlUi.dp(ui, 30)
            minimumHeight = SahlUi.dp(ui, 30)
            setPadding(SahlUi.dp(ui, 6), SahlUi.dp(ui, 6), SahlUi.dp(ui, 6), SahlUi.dp(ui, 6))
            imageTintList = android.content.res.ColorStateList.valueOf(SahlUi.mutedInk(ui))
        }
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(quickPhrasesContextBadge, LinearLayout.LayoutParams(-2, -2).apply {
            marginEnd = SahlUi.dp(ui, 6)
        })
        header.addView(quickPhrasesLangBtn, LinearLayout.LayoutParams(-2, SahlUi.dp(ui, 30)).apply {
            marginEnd = SahlUi.dp(ui, 4)
        })
        header.addView(closeBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 30), SahlUi.dp(ui, 30)))
        container.addView(header, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(ui, 6) })

        val scroll = ScrollView(ui).apply { isVerticalScrollBarEnabled = true }
        quickPhrasesListHost = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(quickPhrasesListHost)
        container.addView(scroll, LinearLayout.LayoutParams(-1, SahlUi.dp(ui, 168)))
        renderQuickPhrasesPanel()
        return container
    }

    private fun renderQuickPhrasesPanel() {
        if (!::quickPhrasesListHost.isInitialized) return
        quickPhrasesListHost.removeAllViews()
        if (::quickPhrasesLangBtn.isInitialized) {
            quickPhrasesLangBtn.text = if (keyboardLanguage == KeyboardLanguage.AR) "EN" else "ع"
        }
        val customList = QuickGoodnessPhrases.parseCustomPhrases(
            if (keyboardLanguage == KeyboardLanguage.AR) prefs.customQuickPhrasesAr else prefs.customQuickPhrasesEn
        )
        val items = QuickGoodnessPhrases.phrasesFor(keyboardLanguage, unionPrayerContext, customList)
        if (::quickPhrasesContextBadge.isInitialized) {
            val topHighlight = items.firstOrNull()?.highlight ?: GoodnessPhraseHighlight.NONE
            when (topHighlight) {
                GoodnessPhraseHighlight.PRAYER_WINDOW -> {
                    quickPhrasesContextBadge.text = getStringFromUi(R.string.quick_phrases_prayer_badge)
                    quickPhrasesContextBadge.visibility = View.VISIBLE
                }
                GoodnessPhraseHighlight.FRIDAY -> {
                    quickPhrasesContextBadge.text = getStringFromUi(R.string.quick_phrases_friday_badge)
                    quickPhrasesContextBadge.visibility = View.VISIBLE
                }
                GoodnessPhraseHighlight.NONE -> {
                    quickPhrasesContextBadge.visibility = View.GONE
                }
            }
        }

        val isAr = keyboardLanguage == KeyboardLanguage.AR
        val rowDirection = if (isAr) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        val rowGap = SahlUi.dp(ui, 6)
        val colGap = SahlUi.dp(ui, 6)

        var idx = 0
        while (idx < items.size) {
            val current = items[idx]
            if (QuickGoodnessPhrases.isFullWidthPhrase(current)) {
                val chip = buildGoodnessPhraseButton(current, isAr, fullWidth = true)
                quickPhrasesListHost.addView(chip, LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = rowGap
                })
                idx++
            } else {
                val next = items.getOrNull(idx + 1)?.takeUnless { QuickGoodnessPhrases.isFullWidthPhrase(it) }
                if (next != null) {
                    val pairRow = LinearLayout(ui).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        layoutDirection = rowDirection
                    }
                    pairRow.addView(
                        buildGoodnessPhraseButton(current, isAr, fullWidth = false),
                        LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = colGap }
                    )
                    pairRow.addView(
                        buildGoodnessPhraseButton(next, isAr, fullWidth = false),
                        LinearLayout.LayoutParams(0, -1, 1f)
                    )
                    quickPhrasesListHost.addView(pairRow, LinearLayout.LayoutParams(-1, -2).apply {
                        bottomMargin = rowGap
                    })
                    idx += 2
                } else {
                    val chip = buildGoodnessPhraseButton(current, isAr, fullWidth = true)
                    quickPhrasesListHost.addView(chip, LinearLayout.LayoutParams(-1, -2).apply {
                        bottomMargin = rowGap
                    })
                    idx++
                }
            }
        }
    }

    private fun buildGoodnessPhraseButton(
        item: GoodnessPhraseItem,
        isArabic: Boolean,
        fullWidth: Boolean
    ): Button {
        val highlighted = item.highlight != GoodnessPhraseHighlight.NONE
        val darkMode = SahlUi.dark(ui)
        val fillColor = when {
            highlighted && darkMode -> SahlUi.DEEP_EMERALD
            highlighted -> 0xFFE6F4EE.toInt()
            darkMode -> SahlUi.CARD_EMERALD
            else -> SahlUi.subSurface(ui)
        }
        val strokeColor = when {
            highlighted -> SahlUi.GOLD_BRIGHT
            darkMode -> SahlUi.BORDER_EMERALD
            else -> SahlUi.border(ui)
        }
        val strokeWidthPx = SahlUi.dp(ui, if (highlighted) 2 else 1).coerceAtLeast(1)
        val bg = android.graphics.drawable.GradientDrawable().apply {
            setColor(fillColor)
            cornerRadius = SahlUi.dpF(ui, 12)
            setStroke(strokeWidthPx, strokeColor)
        }
        val textColor = when {
            highlighted && darkMode -> SahlUi.GOLD_BRIGHT
            else -> SahlUi.ink(ui)
        }
        return Button(ui).apply {
            text = item.text
            isAllCaps = false
            textSize = if (isArabic) 14f else 13f
            typeface = if (highlighted) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
            setTextColor(textColor)
            background = bg
            backgroundTintList = null
            textDirection = if (isArabic) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_LTR
            layoutDirection = if (isArabic) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            gravity = if (fullWidth) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.CENTER
            minHeight = SahlUi.dp(ui, 42)
            minimumHeight = SahlUi.dp(ui, 42)
            minWidth = 0
            minimumWidth = 0
            setPaddingRelative(
                SahlUi.dp(ui, 12),
                SahlUi.dp(ui, 8),
                SahlUi.dp(ui, 12),
                SahlUi.dp(ui, 8)
            )
            setOnClickListener { insertGoodnessPhrase(item.text) }
        }
    }

    private fun insertGoodnessPhrase(phrase: String) {
        val ic = currentInputConnection ?: return
        performKeyHaptic()
        val before = ic.getTextBeforeCursor(1, 0)?.toString().orEmpty()
        val hasSelection = !ic.getSelectedText(0).isNullOrEmpty()
        val toCommit = QuickGoodnessPhrases.formatForCommit(
            phrase = phrase,
            textBeforeCursor = before,
            hasSelection = hasSelection
        )
        ic.commitText(toCommit, 1)
        lastAutoCorrection = null
    }

    private fun openSetup() { resetSession(); startActivity(Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    private fun shouldUseLiveStreaming(): Boolean =
        prefs.liveStreaming &&
            prefs.providerMode != ProviderMode.GROQ_ONLY &&
            !(prefs.myVoiceOnly && voiceProfile.hasProfile()) &&
            runCatching { prefs.apiKey().isNotBlank() }.getOrDefault(false)

    private fun readSurroundingContext(): String? {
        if (blocked || incognito) return null
        val before = currentInputConnection?.getTextBeforeCursor(200, 0)?.toString()
        return AppContextHelper.cleanSurroundingContext(before, 180)
    }

    private fun buildPostInsertBar(): LinearLayout {
        val row = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        val gap = SahlUi.dp(ui, 5)
        fun chip(labelRes: Int, action: () -> Unit): Button = Button(ui).apply {
            text = getStringFromUi(labelRes)
            isAllCaps = false
            textSize = 11.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SahlUi.GOLD_BRIGHT)
            background = SahlUi.pillShape(0x22D4A359, 0x55D4A359, SahlUi.dp(ui, 1).coerceAtLeast(1))
            backgroundTintList = null
            minHeight = SahlUi.dp(ui, 30)
            minimumHeight = SahlUi.dp(ui, 30)
            minWidth = 0
            minimumWidth = 0
            setPaddingRelative(SahlUi.dp(ui, 8), 0, SahlUi.dp(ui, 8), 0)
            setOnClickListener {
                performKeyHaptic()
                action()
            }
        }
        val undoBtn = chip(R.string.undo_action) {
            val inserted = lastInsertedText ?: return@chip
            val ic = currentInputConnection ?: return@chip
            val before = ic.getTextBeforeCursor(inserted.length + 2, 0)?.toString().orEmpty()
            if (before.endsWith(inserted)) {
                ic.deleteSurroundingText(inserted.length, 0)
            }
            hidePostInsertBar()
        }
        val rawBtn = chip(R.string.raw_action) {
            val inserted = lastInsertedText ?: return@chip
            val raw = lastRawTranscript?.takeIf { it.isNotBlank() && it != inserted } ?: return@chip
            val ic = currentInputConnection ?: return@chip
            val before = ic.getTextBeforeCursor(inserted.length + 2, 0)?.toString().orEmpty()
            if (before.endsWith(inserted)) {
                ic.beginBatchEdit()
                try {
                    ic.deleteSurroundingText(inserted.length, 0)
                    ic.commitText(raw, 1)
                } finally {
                    ic.endBatchEdit()
                }
            }
            hidePostInsertBar()
        }
        val formalBtn = chip(R.string.formal) {
            hidePostInsertBar()
            runAiQuickAction(AiQuickAction.FIX)
        }
        val translateBtn = chip(R.string.action_translate) {
            hidePostInsertBar()
            runAiQuickAction(AiQuickAction.TRANSLATE)
        }
        row.addView(undoBtn, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 30), 1f).apply { marginEnd = gap })
        row.addView(rawBtn, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 30), 1f).apply { marginEnd = gap })
        row.addView(formalBtn, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 30), 1f).apply { marginEnd = gap })
        row.addView(translateBtn, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 30), 1f))
        return row
    }

    private fun showPostInsertBar(inserted: String, raw: String?) {
        if (!::postInsertBar.isInitialized || inserted.isBlank()) return
        lastInsertedText = inserted
        lastRawTranscript = raw
        postInsertBar.visibility = View.VISIBLE
        handler.removeCallbacks(postInsertReset)
        handler.postDelayed(postInsertReset, 4_500L)
    }

    private fun hidePostInsertBar() {
        handler.removeCallbacks(postInsertReset)
        if (::postInsertBar.isInitialized) postInsertBar.visibility = View.GONE
        lastInsertedText = null
        lastRawTranscript = null
    }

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
        val naturalChat = prefs.naturalChatStyle
        val myVoiceOnly = prefs.myVoiceOnly
        val dictationLang = prefs.dictationLanguage
        val voiceEditSource = editSourceText
        awaitingSend = false; busy = true; dictationState = ImeDictationStateMachine.next(dictationState, ImeDictationEvent.START_PROCESSING)
        render(if (voiceEditSource != null) R.string.editing_voice else R.string.polishing)

        job = executor.submit {
            var streamed = false
            var rawLiveTranscript = ""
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
                                dictationLanguage = dictationLang, naturalChatStyle = naturalChat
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

                rawLiveTranscript = rawTranscript
                if (voiceEditSource != null) {
                    VoiceTranscript(rawTranscript, VoiceProvider.GEMINI)
                } else if (selectedMode == DictationMode.CHAT) {
                    if (prefs.deepPolishArabicChat &&
                        ArabicPostProcessor.shouldPolishLiveChat(selectedMode, rawTranscript, geminiKey.isNotBlank())
                    ) {
                        handler.post {
                            if (token == generation && ::status.isInitialized) {
                                status.setText(R.string.polishing)
                            }
                        }
                        val previewBuf = StringBuilder()
                        val polished = runCatching {
                            geminiClient.streamTextTransform(
                                geminiKey,
                                geminiModel,
                                selectedMode,
                                rawTranscript,
                                glossary,
                                usage,
                                removeFillers = smartCleanup,
                                naturalChatStyle = naturalChat
                            ) { chunk ->
                                previewBuf.append(chunk)
                                val snap = previewBuf.toString()
                                handler.post {
                                    if (token == generation && ::livePreview.isInitialized) {
                                        livePreview.text = snap
                                        livePreview.visibility = if (snap.isNotBlank()) View.VISIBLE else View.GONE
                                    }
                                }
                            }
                        }.getOrNull()
                        val finalText = polished?.takeIf { it.isNotBlank() }
                            ?.let { AntiReplyGuard.sanitize(rawTranscript, it) }
                            ?: rawTranscript
                        val sanitized = ArabicPostProcessor.sanitizeNaturalChat(
                            cleanTranscript(finalText, smartCleanup),
                            selectedMode,
                            naturalChat,
                            rawTranscript
                        )
                        VoiceTranscript(sanitized, VoiceProvider.GEMINI)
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
                        geminiClient.streamTextTransform(
                            geminiKey,
                            geminiModel,
                            selectedMode,
                            rawTranscript,
                            glossary,
                            usage,
                            removeFillers = smartCleanup
                        ) {}
                    }.getOrElse { error ->
                        if (streamed || error is StreamCommitError) throw error
                        val audio = file.readBytes()
                        val router = VoiceEngineRouter(
                            gemini = { m, bytes ->
                                geminiClient.stream(
                                    geminiKey, geminiModel, m, bytes, glossary, usage,
                                    mimeType = "audio/wav", removeFillers = smartCleanup,
                                    referenceAudio = referenceAudio, foregroundOnly = myVoiceOnly,
                                    dictationLanguage = dictationLang, naturalChatStyle = naturalChat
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
                    VoiceTranscript(AntiReplyGuard.sanitize(rawTranscript, transformed), VoiceProvider.GEMINI)
                }
            }
            deliverTranscriptionResult(token, connection, selectedMode, streamed, response, edited = voiceEditSource != null, rawTranscript = rawLiveTranscript, naturalChatStyle = naturalChat)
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
        val naturalChat = prefs.naturalChatStyle
        val myVoiceOnly = prefs.myVoiceOnly
        val dictationLang = prefs.dictationLanguage
        val voiceEditSource = editSourceText
        val mimeType = if (file.extension.equals("wav", ignoreCase = true)) "audio/wav" else "audio/mp4"
        val audio = try { file.readBytes() } catch (_: Exception) { render(R.string.record_error); return }
        val surroundingContext = readSurroundingContext()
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
                            dictationLanguage = dictationLang, naturalChatStyle = naturalChat,
                            surroundingContext = surroundingContext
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
            deliverTranscriptionResult(token, connection, selectedMode, streamed, response, edited = voiceEditSource != null, naturalChatStyle = naturalChat)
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
        edited: Boolean = false,
        rawTranscript: String = "",
        naturalChatStyle: Boolean = false
    ) {
        if (token != generation || Thread.currentThread().isInterrupted) return
        val historyFailed = response.getOrNull()?.takeIf { it.text.isNotBlank() }?.let { transcript ->
            if (!blocked && !incognito) {
                lexiconExecutor.submit {
                    lexiconDb.learnText(transcript.text)
                    cachedUnigrams = lexiconDb.getUnigramsMap()
                }
            }
            !incognito && prefs.saveHistory && runCatching { history.add(transcript, selectedMode) }.isFailure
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
                    val guarded = AntiReplyGuard.sanitize(rawTranscript, transcript.text)
                    val processed = ArabicPostProcessor.process(guarded)
                    val sanitized = ArabicPostProcessor.sanitizeNaturalChat(
                        processed, selectedMode, naturalChatStyle, rawTranscript
                    )
                    val cmdResult = AppContextHelper.extractSpokenCommand(sanitized, prefs.voiceCommands && !edited)
                    val finalText = cmdResult.text
                    val polished = transcript.copy(text = finalText)
                    pendingTranscript = polished
                    pendingEdited = edited
                    dictationState = ImeDictationStateMachine.next(dictationState, ImeDictationEvent.TRANSCRIPT_READY)
                    if (ImeDictationStateMachine.shouldAutoInsert(prefs.autoInsertAfterPolish, dictationState)) {
                        insertTranscript(connection, polished, edited, autoInserted = true)
                        when (cmdResult.command) {
                            SpokenCommand.NEWLINE -> connection.commitText("\n", 1)
                            SpokenCommand.SCRATCH_LAST -> deleteWholeWord()
                            SpokenCommand.SEND -> handleSmartEnter()
                            null -> Unit
                        }
                        showPostInsertBar(finalText, rawTranscript.takeIf { it.isNotBlank() })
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
                if (!streamed && error == VoiceError.NetworkError && prefs.offlineFallback && offlineFallback.isAvailable()) {
                    val langTag = if (prefs.dictationLanguage == DictationLanguage.EN_ONLY) "en-US" else "ar-EG"
                    render(R.string.offline_listening)
                    offlineFallback.start(langTag, object : OfflineSpeechFallback.Listener {
                        override fun onPartial(text: String) {
                            if (::livePreview.isInitialized) {
                                livePreview.text = text
                                livePreview.visibility = View.VISIBLE
                            }
                        }
                        override fun onResult(text: String) {
                            val ic = currentInputConnection ?: return
                            insertTranscript(ic, VoiceTranscript(text, VoiceProvider.GEMINI), edited = false, autoInserted = true)
                            showPostInsertBar(text, null)
                        }
                        override fun onError() {
                            render(R.string.network_error)
                        }
                    })
                } else {
                    render(when {
                        streamed -> R.string.partial_transcript
                        error is StreamCommitError -> R.string.commit_error
                        else -> SahlUi.error(error)
                    })
                }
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
        val ic = currentInputConnection ?: return
        val revert = lastAutoCorrection
        if (revert != null && ic.getSelectedText(0).isNullOrEmpty()) {
            val (orig, corrected) = revert
            val before = ic.getTextBeforeCursor(corrected.length + 2, 0)?.toString().orEmpty()
            if (before.endsWith("$corrected ")) {
                ic.beginBatchEdit()
                try {
                    ic.deleteSurroundingText(corrected.length + 1, 0)
                    ic.commitText(orig, 1)
                } finally {
                    ic.endBatchEdit()
                }
                lastAutoCorrection = null
                refreshKeyboardSuggestions()
                return
            }
        }
        lastAutoCorrection = null
        if (!ic.getSelectedText(0).isNullOrEmpty()) ic.commitText("", 1) else ic.deleteSurroundingTextInCodePoints(1, 0)
        refreshKeyboardSuggestions()
    }
    private fun stopDeleting() { deleting = false; handler.removeCallbacks(deleteRepeat) }
    private fun resetSession() {
        generation++; job?.cancel(true); job = null; pendingTranscript = null; pendingEdited = false; busy = false; recording = false; awaitingSend = false
        holdStartedRecording = false
        dictationState = ImeDictationStateMachine.next(dictationState, ImeDictationEvent.CANCELLED)
        liveActive = false; closeLiveSession(); editSourceText = null
        dismissVariantPopup()
        handler.removeCallbacks(tick); handler.removeCallbacks(holdStartRunnable); handler.removeCallbacks(insertedFeedbackReset); handler.removeCallbacks(keyboardHintReset); stopDeleting()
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
        val selectedForEdit = activeSelectionForVoiceEdit()
        if (selectedForEdit != null) {
            status.setText(R.string.voice_edit_ready)
            if (::voiceEditPreview.isInitialized) {
                voiceEditPreview.text = "“${selectedForEdit.take(48).replace('\n', ' ')}${if (selectedForEdit.length > 48) "…" else ""}”"
                voiceEditPreview.visibility = View.VISIBLE
            }
        } else {
            if (::voiceEditPreview.isInitialized) voiceEditPreview.visibility = View.GONE
            if (status.text == getStringFromUi(R.string.voice_edit_ready)) {
                status.setText(R.string.idle)
            }
        }
        if (panelMode == ImePanelMode.KEYBOARD) {
            refreshKeyboardSuggestions()
        }
    }
    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute,restarting); resetSession()
        val defaultMode = prefs.mode
        mode = if (prefs.perAppAutoMode && attribute != null) {
            AppContextHelper.suggestMode(attribute.packageName, attribute.inputType, attribute.imeOptions, defaultMode)
        } else {
            defaultMode
        }
        keyboardLanguage = prefs.keyboardLanguage; shiftState = ShiftState.OFF; panelMode = ImePanelStateMachine.initialPanel(prefs.defaultStartPanel); returnPanel = if (panelMode == ImePanelMode.KEYBOARD) ImePanelMode.KEYBOARD else ImePanelMode.VOICE
        incognito = AppContextHelper.isIncognito(attribute)
        val currentGlossary = prefs.glossary
        if (currentGlossary != lastLoadedGlossary) {
            lastLoadedGlossary = currentGlossary
            lexiconExecutor.submit {
                runCatching { symSpell.replaceGlossary(currentGlossary) }
            }
        }
        val type = attribute?.inputType ?: 0
        val variation = type and InputType.TYPE_MASK_VARIATION
        blocked = (type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT && variation in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)) ||
            (type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }
    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info,restarting)
        refreshUnionPrayerContextAsync()
        val localized = SahlUi.localized(this)
        val expectedLocale = prefs.language + ":" + localized.resources.configuration.locales[0].toLanguageTag()
        val expectedDark = SahlUi.dark(localized)
        if (inputRoot != null && expectedLocale == lastUiLocaleTag && expectedDark == lastUiDark) {
            applyPanelMode()
            updateModes()
            refreshMyVoicePill()
            refreshModelPill()
            if (::keyboardRowsHost.isInitialized) {
                renderKeyboardRows()
                refreshKeyboardBottomChrome()
            }
            if (panelMode == ImePanelMode.KEYBOARD) refreshKeyboardSuggestions()
            render(
                when {
                    blocked -> R.string.password_blocked
                    incognito -> R.string.incognito_active
                    activeSelectionForVoiceEdit() != null -> R.string.voice_edit_ready
                    else -> R.string.idle
                }
            )
            return
        }
        // Rebuild only when locale or theme actually changed.
        setInputView(onCreateInputView())
    }
    override fun onFinishInputView(finishingInput: Boolean) { resetSession(); super.onFinishInputView(finishingInput) }
    override fun onFinishInput() { resetSession(); super.onFinishInput() }
    override fun onWindowHidden() { resetSession(); super.onWindowHidden() }
    override fun onDestroy() {
        runCatching { clipboardManager?.removePrimaryClipChangedListener(clipboardListener) }
        offlineFallback.cancel()
        resetSession()
        executor.shutdownNow()
        liveExecutor.shutdownNow()
        lexiconExecutor.shutdownNow()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
