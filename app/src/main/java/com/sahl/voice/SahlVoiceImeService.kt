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
    private val swipeEngine = SwipeTypingEngine()
    private val lexiconDb by lazy { PersonalLexiconDb(this) }
    @Volatile private var cachedUnigrams: Map<String, Int> = emptyMap()
    private var lastAutoCorrection: Pair<String, String>? = null
    private var lastSwipedWord: String? = null
    private var swipeAlternatives: List<String> = emptyList()
    private var justAutoSpaced = false
    private var fieldContext = InputFieldContext.NORMAL
    private var showAiInKbTopBar = false
    private var showToolsInKbTopBar = true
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
    private var freshClipboardText: String? = null
    private var freshClipboardAtMs: Long = 0L
    private var dismissedFreshClip: String? = null
    private var activeEmojiFilter: String = ""
    private var textEditSelectMode: Boolean = false
    private var swipeDeleteAnchorEnd: Int = -1
    private var swipeDeleteSelectedWords: Int = 0
    private var swipeDeletePreviewText: String = ""
    private val swipeDeleteWordBounds = ArrayList<Int>()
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
    private lateinit var langPill: Button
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
    private lateinit var sahlKeyboardView: SahlKeyboardView
    private lateinit var keyboardStatusHint: TextView
    private val keyboardAiButtons = mutableListOf<Button>()
    private lateinit var numpadContainer: LinearLayout
    private lateinit var emojiContainer: LinearLayout
    private lateinit var emojiFilterRow: LinearLayout
    private lateinit var clipboardContainer: LinearLayout
    private lateinit var clipboardListHost: LinearLayout
    private lateinit var clipboardToggleBtn: ImageButton
    private lateinit var quickPhrasesContainer: LinearLayout
    private lateinit var quickPhrasesListHost: LinearLayout
    private lateinit var quickPhrasesContextBadge: TextView
    private lateinit var quickPhrasesLangBtn: Button
    private lateinit var quickPhrasesToggleBtn: ImageButton
    private lateinit var textEditContainer: LinearLayout
    private lateinit var textEditSelectBtn: Button
    private lateinit var kbQuickPhrasesBtn: ImageButton
    private lateinit var kbTextEditBtn: ImageButton
    private lateinit var kbSuggestionStrip: LinearLayout
    private lateinit var kbToolsStrip: LinearLayout
    private lateinit var kbAiStrip: LinearLayout
    private lateinit var kbSuggestionToggleBtn: ImageButton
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
                swipeEngine.loadTsv(ar)
            }
            runCatching {
                val en = assets.open("dict_en.tsv").bufferedReader(Charsets.UTF_8).use { it.readText() }
                symSpell.loadTsv(en)
                swipeEngine.loadTsv(en)
            }
            runCatching {
                symSpell.applyGlossary(initialGlossary)
                swipeEngine.replaceGlossary(initialGlossary)
            }
            val loadedUnigrams = lexiconDb.getUnigramsMap()
            cachedUnigrams = loadedUnigrams
            loadedUnigrams.forEach { (w, count) ->
                if (count >= 2) swipeEngine.addPersonalWord(w, count)
            }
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
        panelMode = KeyboardLayouts.resolveInitialPanelForField(prefs.defaultStartPanel, fieldContext)
        returnPanel = if (panelMode == ImePanelMode.KEYBOARD) ImePanelMode.KEYBOARD else ImePanelMode.VOICE
        val hPad = SahlUi.dp(ui, 14)
        voiceContainer = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(hPad, 0, hPad, 0)
        }
        keyboardContainer = buildKeyboardView()
        numpadContainer = buildNumpadView()
        emojiCategory = if (RecentEmojiStore.decode(prefs.recentEmojis).isNotEmpty()) EmojiCategory.RECENT else EmojiCategory.SMILEYS
        emojiContainer = buildEmojiView()
        clipboardContainer = buildClipboardView()
        quickPhrasesContainer = buildQuickPhrasesView()
        textEditContainer = buildTextEditView()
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
        statusRow.addView(myVoicePill, LinearLayout.LayoutParams(-2, SahlUi.dp(ui, 30)).apply { marginEnd = SahlUi.dp(ui, 5) })
        langPill = Button(ui).apply {
            textSize = 11.5f
            isAllCaps = false
            minHeight = SahlUi.dp(ui, 30)
            minimumHeight = SahlUi.dp(ui, 30)
            minWidth = 0
            minimumWidth = 0
            val inset = SahlUi.dp(ui, 9)
            setPaddingRelative(inset, 0, inset, 0)
            backgroundTintList = null
            setOnClickListener {
                if (!recording && !busy) {
                    val values = DictationLanguage.entries
                    val next = values[(prefs.dictationLanguage.ordinal + 1) % values.size]
                    prefs.dictationLanguage = next
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    refreshLangPill()
                }
            }
        }
        statusRow.addView(langPill, LinearLayout.LayoutParams(-2, SahlUi.dp(ui, 30)).apply { marginEnd = SahlUi.dp(ui, 5) })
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
        livePreview = SahlUi.text(ui, "", 14.5f).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.START
            background = SahlUi.subShape(ui, 12)
            setPaddingRelative(SahlUi.dp(ui, 12), SahlUi.dp(ui, 8), SahlUi.dp(ui, 12), SahlUi.dp(ui, 8))
            visibility = View.GONE
        }
        voiceContainer.addView(livePreview, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = SahlUi.dp(ui, 6)
        })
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
            visibility = View.GONE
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
        panel.addView(textEditContainer, LinearLayout.LayoutParams(-1, -2))
        val utilities = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(SahlUi.dp(ui, 14), 0, SahlUi.dp(ui, 14), 0)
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
        // Keep root horizontal padding tight so the keyboard reaches edge-to-edge like Gboard.
        panel.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val edges = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(edges.left, SahlUi.dp(ui, 6), edges.right, SahlUi.dp(ui, 8) + edges.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, SahlUi.dp(ui, 6), insets.systemWindowInsetRight, SahlUi.dp(ui, 8) + insets.systemWindowInsetBottom)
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
    private fun refreshLangPill() {
        if (!::langPill.isInitialized) return
        val lang = prefs.dictationLanguage
        langPill.text = getStringFromUi(
            when (lang) {
                DictationLanguage.AUTO -> R.string.lang_short_auto
                DictationLanguage.AR_EG_EN -> R.string.lang_short_ar_eg_en
                DictationLanguage.AR_EN -> R.string.lang_short_ar_en
                DictationLanguage.AR_ONLY -> R.string.lang_short_ar_only
                DictationLanguage.EN_ONLY -> R.string.lang_short_en_only
            }
        )
        langPill.contentDescription = getStringFromUi(lang.label)
        langPill.isEnabled = !recording && !busy
        langPill.alpha = if (langPill.isEnabled) 1f else 0.6f
        val isAuto = lang == DictationLanguage.AUTO
        langPill.setTextColor(if (isAuto) SahlUi.EMERALD_BRIGHT else SahlUi.ink(ui))
        langPill.background = if (isAuto) {
            SahlUi.pillShape(0x2210B981, 0x4410B981, SahlUi.dp(ui, 1).coerceAtLeast(1))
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
        if (!recording) {
            timer.text = ""
            timer.visibility = View.GONE
        } else {
            timer.visibility = View.VISIBLE
        }
        updateModes()
        refreshQuickActions()
        refreshMyVoicePill()
        refreshLangPill()
        refreshModelPill()
        applyPanelMode()
    }

    private fun performKeyHaptic() {
        if (!prefs.hapticFeedback) return
        val anchor = inputRoot ?: return
        val constant = if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.KEYBOARD_TAP else HapticFeedbackConstants.VIRTUAL_KEY
        anchor.performHapticFeedback(constant)
    }

    private fun dismissVariantPopup() {
        if (::sahlKeyboardView.isInitialized) {
            sahlKeyboardView.dismissPopups()
        }
    }

    private fun switchPanel(target: ImePanelMode) {
        if (recording || busy) return
        val quickPhrasesEnabled = prefs.quickGoodnessPhrases
        if (!ImePanelStateMachine.isPanelAllowed(target, quickPhrasesEnabled)) return
        dismissVariantPopup()
        if (target == ImePanelMode.NUMPAD ||
            target == ImePanelMode.EMOJI ||
            target == ImePanelMode.CLIPBOARD ||
            target == ImePanelMode.QUICK_PHRASES ||
            target == ImePanelMode.TEXT_EDIT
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
        } else if (panelMode == ImePanelMode.NUMPAD) {
            renderNumpadRows(numpadContainer)
        } else if (panelMode == ImePanelMode.CLIPBOARD) {
            renderClipboardList()
        } else if (panelMode == ImePanelMode.QUICK_PHRASES) {
            renderQuickPhrasesPanel()
            refreshUnionPrayerContextAsync()
        } else if (panelMode == ImePanelMode.TEXT_EDIT) {
            textEditSelectMode = false
            refreshTextEditSelectButton()
        } else if (panelMode == ImePanelMode.KEYBOARD) {
            refreshAutoShift()
            syncKeyboardViewConfig()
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
            !::quickPhrasesContainer.isInitialized ||
            !::textEditContainer.isInitialized
        ) return
        val quickPhrasesEnabled = prefs.quickGoodnessPhrases
        panelMode = ImePanelStateMachine.resolveVisiblePanel(panelMode, quickPhrasesEnabled, returnPanel)
        voiceContainer.visibility = if (panelMode == ImePanelMode.VOICE) View.VISIBLE else View.GONE
        keyboardContainer.visibility = if (panelMode == ImePanelMode.KEYBOARD) View.VISIBLE else View.GONE
        numpadContainer.visibility = if (panelMode == ImePanelMode.NUMPAD) View.VISIBLE else View.GONE
        emojiContainer.visibility = if (panelMode == ImePanelMode.EMOJI) View.VISIBLE else View.GONE
        clipboardContainer.visibility = if (panelMode == ImePanelMode.CLIPBOARD) View.VISIBLE else View.GONE
        quickPhrasesContainer.visibility = if (panelMode == ImePanelMode.QUICK_PHRASES) View.VISIBLE else View.GONE
        textEditContainer.visibility = if (panelMode == ImePanelMode.TEXT_EDIT) View.VISIBLE else View.GONE
        if (::utilitiesRow.isInitialized) {
            val hideUtilities = panelMode == ImePanelMode.KEYBOARD ||
                panelMode == ImePanelMode.TEXT_EDIT ||
                (panelMode == ImePanelMode.NUMPAD && (fieldContext == InputFieldContext.NUMERIC || fieldContext == InputFieldContext.PHONE))
            utilitiesRow.visibility = if (hideUtilities) View.GONE else View.VISIBLE
        }
        inputRoot?.setBackgroundColor(
            if (panelMode == ImePanelMode.KEYBOARD) kbBgColor() else SahlUi.surface(ui)
        )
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

    private fun kbSurfaceColor() = if (SahlUi.dark(ui)) 0xFF1A2522.toInt() else 0xFFFFFFFF.toInt()
    private fun kbBorderColor() = if (SahlUi.dark(ui)) 0x16FFFFFF else 0x14000000
    private fun kbBgColor() = if (SahlUi.dark(ui)) 0xFF0B1110.toInt() else 0xFFE6ECEA.toInt()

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
            setBackgroundColor(kbBgColor())
            setPadding(SahlUi.dp(ui, 3), SahlUi.dp(ui, 2), SahlUi.dp(ui, 3), SahlUi.dp(ui, 2))
        }
        val topBar = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(SahlUi.dp(ui, 4), SahlUi.dp(ui, 2), SahlUi.dp(ui, 4), SahlUi.dp(ui, 2))
        }
        val barH = SahlUi.dp(ui, 38)
        val micBtn = SahlUi.icon(ui, R.drawable.ic_mic, R.string.panel_voice) {
            switchPanel(ImePanelMode.VOICE)
        }.apply {
            imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
            background = SahlUi.shape(SahlUi.EMERALD, SahlUi.dpF(ui, 10))
            minimumWidth = SahlUi.dp(ui, 36)
            minimumHeight = SahlUi.dp(ui, 34)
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
        topBar.addView(micBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 36), SahlUi.dp(ui, 34)).apply {
            marginEnd = SahlUi.dp(ui, 6)
        })

        val centerHost = FrameLayout(ui)
        kbSuggestionStrip = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        kbSuggestionChips.clear()
        val dividerColor = if (SahlUi.dark(ui)) 0x22FFFFFF else 0x1A000000
        repeat(3) { idx ->
            val chip = Button(ui).apply {
                text = ""
                isAllCaps = false
                textSize = 14.5f
                maxLines = 1
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(SahlUi.ink(ui))
                background = null
                backgroundTintList = null
                minHeight = barH
                minimumHeight = barH
                minWidth = 0
                minimumWidth = 0
                setPaddingRelative(SahlUi.dp(ui, 6), 0, SahlUi.dp(ui, 6), 0)
                setOnClickListener {
                    val payload = tag ?: return@setOnClickListener
                    handleSuggestionChipTap(payload)
                }
            }
            kbSuggestionChips.add(chip)
            kbSuggestionStrip.addView(chip, LinearLayout.LayoutParams(0, barH, 1f))
            if (idx < 2) {
                kbSuggestionStrip.addView(
                    View(ui).apply { setBackgroundColor(dividerColor) },
                    LinearLayout.LayoutParams(SahlUi.dp(ui, 1).coerceAtLeast(1), SahlUi.dp(ui, 18))
                )
            }
        }
        centerHost.addView(kbSuggestionStrip, FrameLayout.LayoutParams(-1, barH))

        kbToolsStrip = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val toolIconTint = if (SahlUi.dark(ui)) 0xFFD2E2DC.toInt() else 0xFF28423A.toInt()
        val kbToolAiBtn = Button(ui).apply {
            text = "✨"
            isAllCaps = false
            textSize = 15f
            background = null
            backgroundTintList = null
            contentDescription = getStringFromUi(R.string.kb_toggle_ai)
            minWidth = 0
            minimumWidth = 0
            minHeight = barH
            minimumHeight = barH
            setPadding(0, 0, 0, 0)
            setOnClickListener {
                showAiInKbTopBar = true
                showToolsInKbTopBar = false
                performKeyHaptic()
                syncKbTopBarMode()
            }
        }
        kbTextEditBtn = SahlUi.icon(ui, R.drawable.ic_cursor_edit, R.string.panel_text_edit) {
            switchPanel(ImePanelMode.TEXT_EDIT)
        }.apply {
            background = null
            setPadding(SahlUi.dp(ui, 7), SahlUi.dp(ui, 7), SahlUi.dp(ui, 7), SahlUi.dp(ui, 7))
            minimumWidth = 0
            minimumHeight = barH
            imageTintList = android.content.res.ColorStateList.valueOf(toolIconTint)
        }
        kbQuickPhrasesBtn = SahlUi.icon(ui, R.drawable.ic_goodness_phrases, R.string.panel_quick_phrases) {
            switchPanel(ImePanelMode.QUICK_PHRASES)
        }.apply {
            background = null
            setPadding(SahlUi.dp(ui, 7), SahlUi.dp(ui, 7), SahlUi.dp(ui, 7), SahlUi.dp(ui, 7))
            minimumWidth = 0
            minimumHeight = barH
            imageTintList = android.content.res.ColorStateList.valueOf(SahlUi.GOLD_BRIGHT)
            visibility = if (prefs.quickGoodnessPhrases) View.VISIBLE else View.GONE
        }
        val kbClipboardBtn = SahlUi.icon(ui, R.drawable.ic_clipboard, R.string.panel_clipboard) {
            switchPanel(ImePanelMode.CLIPBOARD)
        }.apply {
            background = null
            setPadding(SahlUi.dp(ui, 7), SahlUi.dp(ui, 7), SahlUi.dp(ui, 7), SahlUi.dp(ui, 7))
            minimumWidth = 0
            minimumHeight = barH
            imageTintList = android.content.res.ColorStateList.valueOf(toolIconTint)
        }
        val kbSettingsBtn = SahlUi.icon(ui, R.drawable.ic_settings, R.string.open_setup) { openSetup() }.apply {
            background = null
            setPadding(SahlUi.dp(ui, 7), SahlUi.dp(ui, 7), SahlUi.dp(ui, 7), SahlUi.dp(ui, 7))
            minimumWidth = 0
            minimumHeight = barH
            imageTintList = android.content.res.ColorStateList.valueOf(toolIconTint)
        }
        kbToolsStrip.addView(kbToolAiBtn, LinearLayout.LayoutParams(0, barH, 1f))
        kbToolsStrip.addView(kbTextEditBtn, LinearLayout.LayoutParams(0, barH, 1f))
        kbToolsStrip.addView(kbQuickPhrasesBtn, LinearLayout.LayoutParams(0, barH, 1f))
        kbToolsStrip.addView(kbClipboardBtn, LinearLayout.LayoutParams(0, barH, 1f))
        kbToolsStrip.addView(kbSettingsBtn, LinearLayout.LayoutParams(0, barH, 1f))
        centerHost.addView(kbToolsStrip, FrameLayout.LayoutParams(-1, barH))

        kbAiStrip = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        keyboardAiButtons.clear()
        val kbActions = listOf(AiQuickAction.FIX, AiQuickAction.SHORTEN, AiQuickAction.BULLETS, AiQuickAction.TRANSLATE)
        kbActions.forEachIndexed { idx, action ->
            val chip = Button(ui).apply {
                text = getStringFromUi(action.labelRes)
                isAllCaps = false
                textSize = 12.5f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                maxLines = 1
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(SahlUi.ink(ui))
                background = SahlUi.pillShape(kbSurfaceColor(), kbBorderColor(), SahlUi.dp(ui, 1).coerceAtLeast(1))
                backgroundTintList = null
                minHeight = SahlUi.dp(ui, 32)
                minimumHeight = SahlUi.dp(ui, 32)
                minWidth = 0
                minimumWidth = 0
                setPaddingRelative(SahlUi.dp(ui, 6), 0, SahlUi.dp(ui, 6), 0)
                setOnClickListener { runAiQuickAction(action) }
            }
            keyboardAiButtons.add(chip)
            kbAiStrip.addView(chip, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 32), 1f).apply {
                if (idx < kbActions.lastIndex) marginEnd = SahlUi.dp(ui, 4)
            })
        }
        centerHost.addView(kbAiStrip, FrameLayout.LayoutParams(-1, barH))
        topBar.addView(centerHost, LinearLayout.LayoutParams(0, barH, 1f))

        kbSuggestionToggleBtn = SahlUi.icon(ui, R.drawable.ic_settings, R.string.kb_tools_toggle) {
            if (showAiInKbTopBar) {
                showAiInKbTopBar = false
                showToolsInKbTopBar = false
            } else {
                showToolsInKbTopBar = !showToolsInKbTopBar
            }
            performKeyHaptic()
            syncKbTopBarMode()
        }.apply {
            background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
            setPadding(SahlUi.dp(ui, 7), SahlUi.dp(ui, 7), SahlUi.dp(ui, 7), SahlUi.dp(ui, 7))
            minimumWidth = SahlUi.dp(ui, 34)
            minimumHeight = SahlUi.dp(ui, 34)
            imageTintList = android.content.res.ColorStateList.valueOf(SahlUi.mutedInk(ui))
        }
        topBar.addView(kbSuggestionToggleBtn, LinearLayout.LayoutParams(SahlUi.dp(ui, 34), SahlUi.dp(ui, 34)).apply {
            marginStart = SahlUi.dp(ui, 6)
        })
        syncKbTopBarMode()
        container.addView(topBar, LinearLayout.LayoutParams(-1, SahlUi.dp(ui, 42)).apply { bottomMargin = SahlUi.dp(ui, 2) })

        keyboardStatusHint = SahlUi.text(ui, "", 11.5f).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, 0, 0, SahlUi.dp(ui, 2))
        }
        container.addView(keyboardStatusHint, LinearLayout.LayoutParams(-1, -2))

        sahlKeyboardView = SahlKeyboardView(ui).apply {
            listener = object : SahlKeyboardView.Listener {
                override fun onCharacter(text: String) = handleKeyboardCharacter(text)
                override fun onPunctuation(text: String) = handleKeyboardPunctuation(text)
                override fun onShiftTap() {
                    val now = SystemClock.elapsedRealtime()
                    shiftState = ShiftStateMachine.onShiftTap(shiftState, lastShiftTapMs, now)
                    lastShiftTapMs = now
                    syncKeyboardViewShiftAndContext()
                }
                override fun onBackspaceTap() = deleteOnce()
                override fun onSwipeDeleteStep(deltaWords: Int) = handleSwipeDeleteStep(deltaWords)
                override fun onSwipeDeleteCommit() = handleSwipeDeleteCommit()
                override fun onSwipeDeleteCancel() = handleSwipeDeleteCancel()
                override fun onSpaceTap() = handleSpacePressed()
                override fun onCursorMove(steps: Int) = moveCursorBy(steps)
                override fun onEnterTap() = handleSmartEnter()
                override fun onLanguageSwitch() {
                    keyboardLanguage = if (keyboardLanguage == KeyboardLanguage.AR) KeyboardLanguage.EN else KeyboardLanguage.AR
                    prefs.keyboardLanguage = keyboardLanguage
                    shiftState = ShiftState.OFF
                    lastSwipedWord = null
                    swipeAlternatives = emptyList()
                    refreshAutoShift()
                    syncKeyboardViewConfig()
                    refreshKeyboardSuggestions()
                }
                override fun onSwitchImePicker() {
                    getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
                }
                override fun onNumpadToggle() = switchPanel(ImePanelMode.NUMPAD)
                override fun onEmojiToggle() = switchPanel(ImePanelMode.EMOJI)
                override fun onSwipeGesture(normalizedPath: List<SwipePoint>) = handleSwipeGesture(normalizedPath)
                override fun onOneHandedChange(mode: OneHandedMode) {
                    prefs.oneHandedMode = mode
                    syncKeyboardViewConfig()
                }
            }
        }
        container.addView(sahlKeyboardView, LinearLayout.LayoutParams(-1, -2))
        syncKeyboardViewConfig()
        return container
    }

    private fun syncKeyboardViewConfig() {
        if (!::sahlKeyboardView.isInitialized) return
        val enterAction = KeyboardLayouts.resolveEnterAction(currentInputEditorInfo?.imeOptions ?: 0)
        val spaceLabel = getStringFromUi(
            if (keyboardLanguage == KeyboardLanguage.AR) R.string.kb_space_ar else R.string.kb_space_en
        )
        sahlKeyboardView.configure(
            language = keyboardLanguage,
            shiftState = shiftState,
            enterAction = enterAction,
            fieldContext = fieldContext,
            showNumberRow = prefs.showNumberRow,
            arabicIndicDigits = prefs.arabicIndicDigits,
            keyboardHeight = prefs.keyboardHeight,
            oneHandedMode = prefs.oneHandedMode,
            swipeTypingEnabled = prefs.swipeTyping && !blocked,
            keyPreviewEnabled = prefs.keyPreviewPopup,
            hapticEnabled = prefs.hapticFeedback,
            soundEnabled = prefs.keypressSound,
            spaceLabel = spaceLabel
        )
    }

    private fun syncKeyboardViewShiftAndContext() {
        if (!::sahlKeyboardView.isInitialized) return
        val enterAction = KeyboardLayouts.resolveEnterAction(currentInputEditorInfo?.imeOptions ?: 0)
        sahlKeyboardView.updateShiftAndContext(shiftState, enterAction, fieldContext)
    }

    private fun refreshAutoShift() {
        if (keyboardLanguage != KeyboardLanguage.EN) {
            if (shiftState != ShiftState.OFF) {
                shiftState = ShiftState.OFF
                syncKeyboardViewShiftAndContext()
            }
            return
        }
        val before = currentInputConnection?.getTextBeforeCursor(40, 0)?.toString().orEmpty()
        val inputType = currentInputEditorInfo?.inputType ?: 0
        val nextShift = KeyboardLayouts.resolveAutoShift(
            enabled = prefs.autoCapitalize,
            language = keyboardLanguage,
            inputType = inputType,
            textBeforeCursor = before,
            currentShift = shiftState
        )
        if (nextShift != shiftState) {
            shiftState = nextShift
            syncKeyboardViewShiftAndContext()
        }
    }

    private fun handleKeyboardCharacter(text: String) {
        val ic = currentInputConnection ?: return
        lastAutoCorrection = null
        lastSwipedWord = null
        swipeAlternatives = emptyList()
        justAutoSpaced = false
        dismissedFreshClip = freshClipboardText
        ic.commitText(text, 1)
        val nextShift = ShiftStateMachine.afterCharacterCommitted(shiftState)
        if (nextShift != shiftState) {
            shiftState = nextShift
            syncKeyboardViewShiftAndContext()
        }
        refreshKeyboardSuggestions()
    }

    private fun handleKeyboardPunctuation(punct: String) {
        val ic = currentInputConnection ?: return
        lastAutoCorrection = null
        lastSwipedWord = null
        swipeAlternatives = emptyList()
        val before = ic.getTextBeforeCursor(6, 0)?.toString().orEmpty()
        val edit = KeyboardLayouts.smartPunctuationEdit(before, punct, justAutoSpaced)
        ic.beginBatchEdit()
        try {
            if (edit.deleteBefore > 0) {
                ic.deleteSurroundingText(edit.deleteBefore, 0)
            }
            ic.commitText(edit.commitText, 1)
        } finally {
            ic.endBatchEdit()
        }
        justAutoSpaced = edit.commitText.endsWith(" ")
        refreshAutoShift()
        refreshKeyboardSuggestions()
    }

    private fun handleSwipeGesture(normalizedPath: List<SwipePoint>) {
        if (blocked || !prefs.swipeTyping || !swipeEngine.isLoaded) return
        val ic = currentInputConnection ?: return
        val (_, prev) = currentWordAndPrev(ic)
        val lang = keyboardLanguage
        val activeShift = shiftState
        val gen = ++suggestionGen
        lexiconExecutor.submit {
            val bigrams = if (incognito) emptyMap() else lexiconDb.getBigramsFor(prev)
            val matches = swipeEngine.decode(
                rawPath = normalizedPath,
                language = lang,
                limit = 3,
                personalUnigrams = cachedUnigrams,
                bigramHints = bigrams
            )
            handler.post {
                if (gen != suggestionGen || matches.isEmpty()) return@post
                val conn = currentInputConnection ?: return@post
                val formatted = matches.map { cand ->
                    when {
                        lang == KeyboardLanguage.EN && activeShift == ShiftState.CAPS_LOCK ->
                            cand.word.uppercase(java.util.Locale.ROOT)
                        lang == KeyboardLanguage.EN && activeShift == ShiftState.ONCE ->
                            cand.word.replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
                        else -> cand.word
                    }
                }
                val topWord = formatted.first()
                val before = conn.getTextBeforeCursor(2, 0)?.toString().orEmpty()
                val needLeadingSpace = before.isNotEmpty() && !before.last().isWhitespace() && before.last() !in "([{\n"
                val toCommit = (if (needLeadingSpace) " " else "") + topWord + " "
                conn.commitText(toCommit, 1)
                lastSwipedWord = topWord
                swipeAlternatives = formatted
                lastAutoCorrection = null
                justAutoSpaced = true
                dismissedFreshClip = freshClipboardText
                learnWordAsync(topWord, prev)
                val nextShift = ShiftStateMachine.afterCharacterCommitted(shiftState)
                if (nextShift != shiftState) {
                    shiftState = nextShift
                    syncKeyboardViewShiftAndContext()
                }
                refreshKeyboardSuggestions()
            }
        }
    }

    private fun handleSwipeDeleteStep(deltaWords: Int) {
        val ic = currentInputConnection ?: return
        if (swipeDeleteAnchorEnd < 0) {
            val extracted = runCatching { ic.getExtractedText(ExtractedTextRequest(), 0) }.getOrNull()
            if (extracted != null && extracted.selectionEnd >= 0) {
                val full = extracted.text?.toString().orEmpty()
                val end = extracted.selectionEnd.coerceIn(0, full.length)
                swipeDeleteAnchorEnd = end
                swipeDeleteSelectedWords = 0
                swipeDeleteWordBounds.clear()
                var pos = end
                while (pos > 0 && swipeDeleteWordBounds.size < 16) {
                    while (pos > 0 && full[pos - 1].isWhitespace()) pos--
                    val wordEnd = pos
                    while (pos > 0 && !full[pos - 1].isWhitespace()) pos--
                    if (pos < wordEnd) {
                        swipeDeleteWordBounds.add(pos)
                    } else break
                }
            }
        }
        val nextCount = (swipeDeleteSelectedWords + deltaWords).coerceIn(0, swipeDeleteWordBounds.size)
        if (nextCount == swipeDeleteSelectedWords) return
        swipeDeleteSelectedWords = nextCount
        if (swipeDeleteAnchorEnd >= 0) {
            if (nextCount == 0) {
                ic.setSelection(swipeDeleteAnchorEnd, swipeDeleteAnchorEnd)
                swipeDeletePreviewText = ""
            } else {
                val start = swipeDeleteWordBounds[nextCount - 1]
                ic.setSelection(start, swipeDeleteAnchorEnd)
                swipeDeletePreviewText = ic.getSelectedText(0)?.toString().orEmpty()
            }
        }
    }

    private fun handleSwipeDeleteCommit() {
        val ic = currentInputConnection ?: return
        if (swipeDeleteAnchorEnd >= 0 && swipeDeleteSelectedWords > 0) {
            val removed = ic.getSelectedText(0)?.toString().orEmpty().ifBlank { swipeDeletePreviewText }
            ic.commitText("", 1)
            if (removed.isNotBlank()) {
                lastDeletedWord = removed.trim()
            }
            resetSwipeDeleteState()
            refreshAutoShift()
            refreshKeyboardSuggestions()
        } else {
            resetSwipeDeleteState()
            deleteWholeWord()
        }
    }

    private fun handleSwipeDeleteCancel() {
        val ic = currentInputConnection
        if (ic != null && swipeDeleteAnchorEnd >= 0) {
            ic.setSelection(swipeDeleteAnchorEnd, swipeDeleteAnchorEnd)
        }
        resetSwipeDeleteState()
    }

    private fun resetSwipeDeleteState() {
        swipeDeleteAnchorEnd = -1
        swipeDeleteSelectedWords = 0
        swipeDeletePreviewText = ""
        swipeDeleteWordBounds.clear()
    }

    private fun handleSmartEnter() {
        val ic = currentInputConnection ?: return
        lastSwipedWord = null
        swipeAlternatives = emptyList()
        justAutoSpaced = false
        val imeOptions = currentInputEditorInfo?.imeOptions ?: 0
        when (KeyboardLayouts.resolveEnterAction(imeOptions)) {
            EnterAction.SEND, EnterAction.SEARCH, EnterAction.DONE, EnterAction.NEXT, EnterAction.GO -> {
                val rawAction = imeOptions and EditorInfo.IME_MASK_ACTION
                val handled = ic.performEditorAction(rawAction)
                if (!handled) ic.commitText("\n", 1)
            }
            EnterAction.NEWLINE -> ic.commitText("\n", 1)
        }
        refreshAutoShift()
        refreshKeyboardSuggestions()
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

    private fun buildNumpadView(): LinearLayout {
        val container = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(SahlUi.dp(ui, 4), SahlUi.dp(ui, 2), SahlUi.dp(ui, 4), SahlUi.dp(ui, 4))
        }
        renderNumpadRows(container)
        return container
    }

    private fun renderNumpadRows(container: LinearLayout) {
        container.removeAllViews()
        val gap = SahlUi.dp(ui, 5)
        if (fieldContext == InputFieldContext.NUMERIC || fieldContext == InputFieldContext.PHONE) {
            val padRows = if (fieldContext == InputFieldContext.PHONE) {
                KeyboardLayouts.PHONE_PAD_ROWS
            } else {
                KeyboardLayouts.NUMERIC_PAD_ROWS
            }
            val keyH = SahlUi.dp(ui, 48)
            padRows.forEachIndexed { rIdx, rowKeys ->
                val row = LinearLayout(ui).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                }
                rowKeys.forEachIndexed { kIdx, symbol ->
                    val label = if (symbol == " ") "␣" else symbol
                    val btn = Button(ui).apply {
                        text = label
                        isAllCaps = false
                        textSize = if (symbol.length == 1 && symbol[0].isDigit()) 21f else 18f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        setTextColor(SahlUi.ink(ui))
                        background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
                        backgroundTintList = null
                        minHeight = keyH
                        minimumHeight = keyH
                        minWidth = 0
                        minimumWidth = 0
                        setPadding(0, 0, 0, 0)
                        setOnClickListener {
                            performKeyHaptic()
                            currentInputConnection?.commitText(symbol, 1)
                        }
                    }
                    row.addView(btn, LinearLayout.LayoutParams(0, keyH, 1f).apply {
                        if (kIdx < rowKeys.lastIndex || rIdx == padRows.lastIndex) marginEnd = gap
                    })
                }
                if (rIdx == padRows.lastIndex) {
                    val delBtn = SahlUi.icon(ui, R.drawable.ic_backspace, R.string.backspace) { deleteOnce() }.apply {
                        background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
                        minimumHeight = keyH
                        setOnTouchListener { view, event ->
                            when (event.actionMasked) {
                                MotionEvent.ACTION_DOWN -> { deleting = true; handler.postDelayed(deleteRepeat, 380); true }
                                MotionEvent.ACTION_UP -> { stopDeleting(); view.performClick(); true }
                                MotionEvent.ACTION_CANCEL -> { stopDeleting(); true }
                                else -> true
                            }
                        }
                    }
                    row.addView(delBtn, LinearLayout.LayoutParams(0, keyH, 1f))
                }
                container.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = gap })
            }
            val bottomRow = LinearLayout(ui).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            val abcBtn = Button(ui).apply {
                text = getStringFromUi(R.string.kb_return_letters)
                isAllCaps = false
                textSize = 13.5f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(SahlUi.GOLD_BRIGHT)
                background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
                backgroundTintList = null
                minHeight = SahlUi.dp(ui, 44)
                minimumHeight = SahlUi.dp(ui, 44)
                setOnClickListener { switchPanel(ImePanelMode.KEYBOARD) }
            }
            val enterBtn = SahlUi.icon(ui, R.drawable.ic_check, R.string.kb_action_done) {
                performKeyHaptic()
                handleSmartEnter()
            }.apply {
                background = kbKeyDrawable(SahlUi.EMERALD, SahlUi.BORDER_EMERALD, 10)
                imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
                minimumHeight = SahlUi.dp(ui, 44)
            }
            bottomRow.addView(abcBtn, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 44), 1f).apply { marginEnd = gap })
            bottomRow.addView(enterBtn, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 44), 2f))
            container.addView(bottomRow, LinearLayout.LayoutParams(-1, -2))
            return
        }

        val rows = if (symbolsPage == 1) {
            KeyboardLayouts.symbolsPage1(keyboardLanguage, prefs.arabicIndicDigits)
        } else {
            KeyboardLayouts.SYMBOLS_PAGE_2
        }
        val keyH = SahlUi.dp(ui, 44)
        rows.forEachIndexed { rowIndex, keys ->
            val row = LinearLayout(ui).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            if (rowIndex == rows.lastIndex) {
                val returnBtn = Button(ui).apply {
                    text = getStringFromUi(R.string.kb_return_letters)
                    isAllCaps = false
                    textSize = 12.5f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(SahlUi.ink(ui))
                    background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
                    backgroundTintList = null
                    minHeight = keyH
                    minimumHeight = keyH
                    minWidth = 0
                    minimumWidth = 0
                    setPadding(0, 0, 0, 0)
                    setOnClickListener { switchPanel(ImePanelMode.KEYBOARD) }
                }
                row.addView(returnBtn, LinearLayout.LayoutParams(0, keyH, 1.3f).apply { marginEnd = gap })

                val pageToggle = Button(ui).apply {
                    text = if (symbolsPage == 1) "=\\<" else "123"
                    isAllCaps = false
                    textSize = 12.5f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(SahlUi.GOLD_BRIGHT)
                    background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
                    backgroundTintList = null
                    minHeight = keyH
                    minimumHeight = keyH
                    minWidth = 0
                    minimumWidth = 0
                    setPadding(0, 0, 0, 0)
                    setOnClickListener {
                        performKeyHaptic()
                        symbolsPage = if (symbolsPage == 1) 2 else 1
                        renderNumpadRows(container)
                    }
                }
                row.addView(pageToggle, LinearLayout.LayoutParams(0, keyH, 1.25f).apply { marginEnd = gap })
            }
            keys.forEachIndexed { keyIndex, symbol ->
                val btn = Button(ui).apply {
                    text = symbol
                    isAllCaps = false
                    textSize = if (rowIndex == 0) 17f else 16f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(SahlUi.ink(ui))
                    background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
                    backgroundTintList = null
                    minHeight = keyH
                    minimumHeight = keyH
                    minWidth = 0
                    minimumWidth = 0
                    setPadding(0, 0, 0, 0)
                    setOnClickListener {
                        performKeyHaptic()
                        handleKeyboardPunctuation(symbol)
                    }
                }
                row.addView(btn, LinearLayout.LayoutParams(0, keyH, 1f).apply {
                    if (keyIndex < keys.lastIndex || rowIndex == rows.lastIndex) marginEnd = gap
                })
            }
            if (rowIndex == rows.lastIndex) {
                val delBtn = SahlUi.icon(ui, R.drawable.ic_backspace, R.string.backspace) { deleteOnce() }.apply {
                    background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
                    minimumHeight = keyH
                    setOnTouchListener { view, event ->
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> { deleting = true; handler.postDelayed(deleteRepeat, 380); true }
                            MotionEvent.ACTION_UP -> { stopDeleting(); view.performClick(); true }
                            MotionEvent.ACTION_CANCEL -> { stopDeleting(); true }
                            else -> true
                        }
                    }
                }
                row.addView(delBtn, LinearLayout.LayoutParams(0, keyH, 1.3f))
            }
            container.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                if (rowIndex < rows.lastIndex) bottomMargin = gap
            })
        }
    }

    private fun buildTextEditView(): LinearLayout {
        val padH = SahlUi.dp(ui, 10)
        val gap = SahlUi.dp(ui, 6)
        val container = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(padH, SahlUi.dp(ui, 2), padH, SahlUi.dp(ui, 4))
        }
        val header = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = SahlUi.text(ui, getStringFromUi(R.string.panel_text_edit), 13.5f).apply {
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SahlUi.GOLD_BRIGHT)
        }
        val backBtn = Button(ui).apply {
            text = getStringFromUi(R.string.kb_return_letters)
            isAllCaps = false
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(android.graphics.Color.WHITE)
            background = kbKeyDrawable(SahlUi.EMERALD, SahlUi.BORDER_EMERALD, 10)
            backgroundTintList = null
            minHeight = SahlUi.dp(ui, 30)
            minimumHeight = SahlUi.dp(ui, 30)
            setPaddingRelative(SahlUi.dp(ui, 12), 0, SahlUi.dp(ui, 12), 0)
            setOnClickListener { switchPanel(ImePanelMode.KEYBOARD) }
        }
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(backBtn, LinearLayout.LayoutParams(-2, SahlUi.dp(ui, 30)))
        container.addView(header, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(ui, 6) })

        fun actionKey(label: String, textSizeSp: Float = 13f, onClick: () -> Unit): Button = Button(ui).apply {
            text = label
            isAllCaps = false
            textSize = textSizeSp
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SahlUi.ink(ui))
            background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
            backgroundTintList = null
            minHeight = SahlUi.dp(ui, 44)
            minimumHeight = SahlUi.dp(ui, 44)
            minWidth = 0
            minimumWidth = 0
            setPadding(SahlUi.dp(ui, 4), 0, SahlUi.dp(ui, 4), 0)
            setOnClickListener {
                performKeyHaptic()
                onClick()
            }
        }

        fun navKey(label: String, keyCode: Int): Button = actionKey(label, 18f) {
            sendDirectionalKey(keyCode)
        }.apply {
            var repeating = false
            val repeater = object : Runnable {
                override fun run() {
                    if (repeating) {
                        sendDirectionalKey(keyCode)
                        handler.postDelayed(this, 65L)
                    }
                }
            }
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        repeating = true
                        handler.postDelayed(repeater, 340L)
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        repeating = false
                        handler.removeCallbacks(repeater)
                        v.performClick()
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        repeating = false
                        handler.removeCallbacks(repeater)
                        true
                    }
                    else -> true
                }
            }
        }

        val grid = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }

        // Left column: Select, Select All, Undo
        val leftCol = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
        textEditSelectBtn = actionKey(getStringFromUi(R.string.text_edit_select), 12.5f) {
            textEditSelectMode = !textEditSelectMode
            refreshTextEditSelectButton()
        }
        val selectAllBtn = actionKey(getStringFromUi(R.string.text_edit_select_all), 12.5f) {
            currentInputConnection?.performContextMenuAction(android.R.id.selectAll)
        }
        val undoBtn = actionKey("↶ ${getStringFromUi(R.string.text_edit_undo)}", 12f) {
            currentInputConnection?.performContextMenuAction(android.R.id.undo)
        }
        leftCol.addView(textEditSelectBtn, LinearLayout.LayoutParams(-1, SahlUi.dp(ui, 46)).apply { bottomMargin = gap })
        leftCol.addView(selectAllBtn, LinearLayout.LayoutParams(-1, SahlUi.dp(ui, 46)).apply { bottomMargin = gap })
        leftCol.addView(undoBtn, LinearLayout.LayoutParams(-1, SahlUi.dp(ui, 46)))

        // Center D-Pad: Home/Up/End, Left/Select-dot/Right, Cut/Down/Paste
        val centerCol = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
        val topNavRow = LinearLayout(ui).apply { orientation = LinearLayout.HORIZONTAL }
        topNavRow.addView(navKey("⇤", KeyEvent.KEYCODE_MOVE_HOME), LinearLayout.LayoutParams(0, SahlUi.dp(ui, 46), 1f).apply { marginEnd = gap })
        topNavRow.addView(navKey("▲", KeyEvent.KEYCODE_DPAD_UP), LinearLayout.LayoutParams(0, SahlUi.dp(ui, 46), 1.2f).apply { marginEnd = gap })
        topNavRow.addView(navKey("⇥", KeyEvent.KEYCODE_MOVE_END), LinearLayout.LayoutParams(0, SahlUi.dp(ui, 46), 1f))

        val midNavRow = LinearLayout(ui).apply { orientation = LinearLayout.HORIZONTAL }
        midNavRow.addView(navKey("◀", KeyEvent.KEYCODE_DPAD_LEFT), LinearLayout.LayoutParams(0, SahlUi.dp(ui, 46), 1.2f).apply { marginEnd = gap })
        midNavRow.addView(actionKey("⌫", 18f) { deleteOnce() }, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 46), 1f).apply { marginEnd = gap })
        midNavRow.addView(navKey("▶", KeyEvent.KEYCODE_DPAD_RIGHT), LinearLayout.LayoutParams(0, SahlUi.dp(ui, 46), 1.2f))

        val botNavRow = LinearLayout(ui).apply { orientation = LinearLayout.HORIZONTAL }
        botNavRow.addView(actionKey(getStringFromUi(R.string.text_edit_cut), 12f) {
            currentInputConnection?.performContextMenuAction(android.R.id.cut)
        }, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 46), 1f).apply { marginEnd = gap })
        botNavRow.addView(navKey("▼", KeyEvent.KEYCODE_DPAD_DOWN), LinearLayout.LayoutParams(0, SahlUi.dp(ui, 46), 1.2f).apply { marginEnd = gap })
        botNavRow.addView(actionKey("↷", 16f) {
            currentInputConnection?.performContextMenuAction(android.R.id.redo)
        }, LinearLayout.LayoutParams(0, SahlUi.dp(ui, 46), 1f))

        centerCol.addView(topNavRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = gap })
        centerCol.addView(midNavRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = gap })
        centerCol.addView(botNavRow, LinearLayout.LayoutParams(-1, -2))

        // Right column: Copy, Paste, Enter
        val rightCol = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
        val copyBtn = actionKey(getStringFromUi(R.string.text_edit_copy), 12.5f) {
            currentInputConnection?.performContextMenuAction(android.R.id.copy)
        }
        val pasteBtn = actionKey(getStringFromUi(R.string.text_edit_paste), 12.5f) {
            currentInputConnection?.performContextMenuAction(android.R.id.paste)
        }
        val enterBtn = SahlUi.icon(ui, R.drawable.ic_newline, R.string.newline) {
            performKeyHaptic()
            handleSmartEnter()
        }.apply {
            background = kbKeyDrawable(SahlUi.EMERALD, SahlUi.BORDER_EMERALD, 10)
            imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
            minimumHeight = SahlUi.dp(ui, 46)
        }
        rightCol.addView(copyBtn, LinearLayout.LayoutParams(-1, SahlUi.dp(ui, 46)).apply { bottomMargin = gap })
        rightCol.addView(pasteBtn, LinearLayout.LayoutParams(-1, SahlUi.dp(ui, 46)).apply { bottomMargin = gap })
        rightCol.addView(enterBtn, LinearLayout.LayoutParams(-1, SahlUi.dp(ui, 46)))

        grid.addView(leftCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = gap })
        grid.addView(centerCol, LinearLayout.LayoutParams(0, -2, 2.2f).apply { marginEnd = gap })
        grid.addView(rightCol, LinearLayout.LayoutParams(0, -2, 1f))
        container.addView(grid, LinearLayout.LayoutParams(-1, -2))
        refreshTextEditSelectButton()
        return container
    }

    private fun refreshTextEditSelectButton() {
        if (!::textEditSelectBtn.isInitialized) return
        if (textEditSelectMode) {
            textEditSelectBtn.background = kbKeyDrawable(SahlUi.GOLD_BRIGHT, SahlUi.GOLD_BRIGHT, 10)
            textEditSelectBtn.setTextColor(SahlUi.DEEP_EMERALD)
        } else {
            textEditSelectBtn.background = kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
            textEditSelectBtn.setTextColor(SahlUi.ink(ui))
        }
    }

    private fun sendDirectionalKey(keyCode: Int) {
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        val meta = if (textEditSelectMode) KeyEvent.META_SHIFT_ON else 0
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, meta))
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, meta))
    }

    private fun buildEmojiView(): LinearLayout {
        val container = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(SahlUi.dp(ui, 12), SahlUi.dp(ui, 2), SahlUi.dp(ui, 12), SahlUi.dp(ui, 4))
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
                    activeEmojiFilter = ""
                    performKeyHaptic()
                    refreshEmojiTabs()
                    renderEmojiQuickFilters()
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

        val filterScroll = HorizontalScrollView(ui).apply {
            isHorizontalScrollBarEnabled = false
        }
        emojiFilterRow = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        filterScroll.addView(emojiFilterRow)
        container.addView(filterScroll, LinearLayout.LayoutParams(-1, SahlUi.dp(ui, 32)).apply { bottomMargin = SahlUi.dp(ui, 4) })
        renderEmojiQuickFilters()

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

    private fun renderEmojiQuickFilters() {
        if (!::emojiFilterRow.isInitialized) return
        emojiFilterRow.removeAllViews()
        val gap = SahlUi.dp(ui, 4)
        EmojiCatalog.QUICK_FILTERS.forEachIndexed { idx, (icon, tag) ->
            val active = activeEmojiFilter == tag
            val pill = Button(ui).apply {
                text = icon
                isAllCaps = false
                textSize = 15f
                background = if (active) {
                    SahlUi.pillShape(SahlUi.GOLD_BRIGHT, SahlUi.GOLD_BRIGHT, SahlUi.dp(ui, 1).coerceAtLeast(1))
                } else {
                    SahlUi.pillShape(kbSurfaceColor(), kbBorderColor(), SahlUi.dp(ui, 1).coerceAtLeast(1))
                }
                backgroundTintList = null
                minHeight = SahlUi.dp(ui, 30)
                minimumHeight = SahlUi.dp(ui, 30)
                minWidth = SahlUi.dp(ui, 40)
                minimumWidth = SahlUi.dp(ui, 40)
                setPadding(SahlUi.dp(ui, 8), 0, SahlUi.dp(ui, 8), 0)
                setOnClickListener {
                    performKeyHaptic()
                    activeEmojiFilter = if (active) "" else tag
                    renderEmojiQuickFilters()
                    renderEmojiGrid(activeEmojiFilter)
                }
            }
            emojiFilterRow.addView(pill, LinearLayout.LayoutParams(-2, SahlUi.dp(ui, 30)).apply {
                if (idx < EmojiCatalog.QUICK_FILTERS.lastIndex) marginEnd = gap
            })
        }
    }

    private fun refreshEmojiTabs() {
        emojiTabButtons.forEach { (cat, btn) ->
            val selected = cat == emojiCategory && activeEmojiFilter.isEmpty()
            btn.isSelected = selected
            btn.setTextColor(if (selected) android.graphics.Color.WHITE else SahlUi.mutedInk(ui))
            btn.typeface = if (selected) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
            btn.background = if (selected) SahlUi.pillShape(SahlUi.EMERALD) else SahlUi.pillShape(SahlUi.subSurface(ui), SahlUi.border(ui), SahlUi.dp(ui, 1).coerceAtLeast(1))
        }
    }

    private fun renderEmojiGrid(searchQuery: String = activeEmojiFilter) {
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

    private sealed class SuggestionPayload {
        data class Word(val text: String) : SuggestionPayload()
        data class SwipeSwap(val replacement: String) : SuggestionPayload()
        data class Emoji(val emoji: String) : SuggestionPayload()
        data class Paste(val text: String) : SuggestionPayload()
        data class RestoreDeleted(val text: String) : SuggestionPayload()
        data class RevertAutoCorrect(val original: String, val corrected: String) : SuggestionPayload()
    }

    private fun handleSuggestionChipTap(rawPayload: Any) {
        val ic = currentInputConnection ?: return
        when (rawPayload) {
            is SuggestionPayload.Word -> applySuggestion(rawPayload.text)
            is SuggestionPayload.SwipeSwap -> {
                val prevSwiped = lastSwipedWord ?: return
                performKeyHaptic()
                val before = ic.getTextBeforeCursor(prevSwiped.length + 2, 0)?.toString().orEmpty()
                if (before.endsWith("$prevSwiped ")) {
                    ic.beginBatchEdit()
                    try {
                        ic.deleteSurroundingText(prevSwiped.length + 1, 0)
                        ic.commitText("${rawPayload.replacement} ", 1)
                    } finally {
                        ic.endBatchEdit()
                    }
                    lastSwipedWord = rawPayload.replacement
                    justAutoSpaced = true
                    learnWordAsync(rawPayload.replacement, currentWordAndPrev(ic).second)
                    refreshKeyboardSuggestions()
                }
            }
            is SuggestionPayload.Emoji -> {
                performKeyHaptic()
                insertEmoji(rawPayload.emoji)
                refreshKeyboardSuggestions()
            }
            is SuggestionPayload.Paste -> {
                performKeyHaptic()
                ic.commitText(rawPayload.text, 1)
                dismissedFreshClip = rawPayload.text
                justAutoSpaced = false
                refreshAutoShift()
                refreshKeyboardSuggestions()
            }
            is SuggestionPayload.RestoreDeleted -> {
                performKeyHaptic()
                ic.commitText("${rawPayload.text} ", 1)
                lastDeletedWord = null
                justAutoSpaced = true
                refreshAutoShift()
                refreshKeyboardSuggestions()
            }
            is SuggestionPayload.RevertAutoCorrect -> {
                performKeyHaptic()
                val before = ic.getTextBeforeCursor(rawPayload.corrected.length + 2, 0)?.toString().orEmpty()
                if (before.endsWith("${rawPayload.corrected} ")) {
                    ic.beginBatchEdit()
                    try {
                        ic.deleteSurroundingText(rawPayload.corrected.length + 1, 0)
                        ic.commitText("${rawPayload.original} ", 1)
                    } finally {
                        ic.endBatchEdit()
                    }
                    learnWordAsync(rawPayload.original, null)
                }
                lastAutoCorrection = null
                refreshKeyboardSuggestions()
            }
            is String -> applySuggestion(rawPayload)
        }
    }

    private fun handleSpacePressed() {
        val ic = currentInputConnection ?: return
        val now = SystemClock.elapsedRealtime()
        lastSwipedWord = null
        swipeAlternatives = emptyList()
        dismissedFreshClip = freshClipboardText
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
            justAutoSpaced = true
            refreshAutoShift()
            refreshKeyboardSuggestions()
            return
        }
        lastSpaceTapMs = now
        val (current, prev) = currentWordAndPrev(ic)
        if (!blocked && !incognito && current.length >= 2) {
            val bigramHints = lexiconDb.getBigramsFor(prev)
            val correction = if (prefs.autoCorrectOnSpace && symSpell.isLoaded) {
                symSpell.bestAutoCorrection(current, cachedUnigrams, bigramHints, preferredLanguage = keyboardLanguage)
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
                justAutoSpaced = true
                learnWordAsync(correction, prev)
                refreshAutoShift()
                refreshKeyboardSuggestions()
                return
            }
            lastAutoCorrection = null
            learnWordAsync(current, prev)
        } else {
            lastAutoCorrection = null
        }
        ic.commitText(" ", 1)
        justAutoSpaced = false
        refreshAutoShift()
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
            refreshAutoShift()
            refreshKeyboardSuggestions()
        }
    }

    private fun learnWordAsync(word: String, prevWord: String?) {
        if (blocked || incognito || word.length < 2) return
        lexiconExecutor.submit {
            lexiconDb.learnWord(word, prevWord)
            val updated = lexiconDb.getUnigramsMap()
            cachedUnigrams = updated
            val count = updated[word] ?: 1
            if (count >= 2) swipeEngine.addPersonalWord(word, count)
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
        lastSwipedWord = null
        swipeAlternatives = emptyList()
        justAutoSpaced = true
        dismissedFreshClip = freshClipboardText
        learnWordAsync(word, prev)
        refreshAutoShift()
        refreshKeyboardSuggestions()
    }

    private fun syncKbTopBarMode() {
        if (!::kbSuggestionStrip.isInitialized || !::kbAiStrip.isInitialized || !::kbSuggestionToggleBtn.isInitialized) return
        val showTools = !showAiInKbTopBar && showToolsInKbTopBar
        kbSuggestionStrip.visibility = if (!showAiInKbTopBar && !showTools) View.VISIBLE else View.GONE
        if (::kbToolsStrip.isInitialized) {
            kbToolsStrip.visibility = if (showTools) View.VISIBLE else View.GONE
        }
        kbAiStrip.visibility = if (showAiInKbTopBar) View.VISIBLE else View.GONE
        kbSuggestionToggleBtn.setImageResource(
            if (showAiInKbTopBar || showTools) R.drawable.ic_cancel else R.drawable.ic_settings
        )
        kbSuggestionToggleBtn.background = if (showAiInKbTopBar) {
            SahlUi.shape(SahlUi.EMERALD, SahlUi.dpF(ui, 10))
        } else {
            kbKeyDrawable(kbSurfaceColor(), kbBorderColor(), 10)
        }
        kbSuggestionToggleBtn.imageTintList = android.content.res.ColorStateList.valueOf(
            if (showAiInKbTopBar) android.graphics.Color.WHITE else SahlUi.mutedInk(ui)
        )
    }

    private fun bindSuggestionChip(chip: Button, label: String?, payload: SuggestionPayload?, highlight: Boolean = false) {
        if (label.isNullOrEmpty() || payload == null) {
            chip.text = ""
            chip.tag = null
            chip.isEnabled = false
            chip.alpha = 0.3f
            chip.setTextColor(SahlUi.mutedInk(ui))
            chip.typeface = android.graphics.Typeface.DEFAULT
            chip.background = null
        } else {
            chip.text = label
            chip.tag = payload
            chip.isEnabled = true
            chip.alpha = 1f
            chip.setTextColor(
                when {
                    highlight && SahlUi.dark(ui) -> SahlUi.GOLD_BRIGHT
                    highlight -> SahlUi.DEEP_EMERALD
                    else -> SahlUi.ink(ui)
                }
            )
            chip.typeface = if (highlight) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
            chip.background = if (highlight) {
                SahlUi.pillShape(
                    if (SahlUi.dark(ui)) 0x26D4A359 else 0x33D4A359,
                    if (SahlUi.dark(ui)) 0x55D4A359 else 0x55D4A359,
                    SahlUi.dp(ui, 1).coerceAtLeast(1)
                )
            } else null
        }
    }

    private fun refreshKeyboardSuggestions() {
        if (!::kbSuggestionStrip.isInitialized || kbSuggestionChips.isEmpty()) return
        if (showAiInKbTopBar) return
        if (blocked) {
            kbSuggestionChips.forEach { bindSuggestionChip(it, null, null) }
            showToolsInKbTopBar = true
            syncKbTopBarMode()
            return
        }

        // 1. Priority: Restore deleted word(s) after swipe-backspace
        val restored = lastDeletedWord
        if (!restored.isNullOrBlank()) {
            showToolsInKbTopBar = false
            syncKbTopBarMode()
            val preview = restored.take(16) + if (restored.length > 16) "…" else ""
            bindSuggestionChip(
                kbSuggestionChips[0],
                ui.getString(R.string.restore_deleted, preview),
                SuggestionPayload.RestoreDeleted(restored),
                highlight = true
            )
            for (i in 1 until kbSuggestionChips.size) bindSuggestionChip(kbSuggestionChips[i], null, null)
            return
        }

        // 2. Priority: Alternative glide/swipe candidates right after a swipe
        if (lastSwipedWord != null && swipeAlternatives.size > 1) {
            showToolsInKbTopBar = false
            syncKbTopBarMode()
            val alts = swipeAlternatives.filterNot { it == lastSwipedWord }.take(3)
            kbSuggestionChips.forEachIndexed { idx, chip ->
                val alt = alts.getOrNull(idx)
                bindSuggestionChip(chip, alt, alt?.let { SuggestionPayload.SwipeSwap(it) }, highlight = idx == 0)
            }
            return
        }

        // 3. Priority: One-tap revert chip right after auto-correction on space
        val revert = lastAutoCorrection
        val ic = currentInputConnection ?: return
        val (current, prev) = currentWordAndPrev(ic)

        // 4. Priority: Fresh clipboard 1-tap paste pill when idle (not mid-word)
        val freshClip = freshClipboardText
        val clipIsFresh = !freshClip.isNullOrBlank() &&
            freshClip != dismissedFreshClip &&
            (System.currentTimeMillis() - freshClipboardAtMs) <= 120_000L &&
            current.isEmpty() &&
            revert == null
        if (clipIsFresh && freshClip != null) {
            showToolsInKbTopBar = false
            syncKbTopBarMode()
            val preview = freshClip.replace('\n', ' ').trim().let {
                if (it.length > 18) it.take(18) + "…" else it
            }
            bindSuggestionChip(
                kbSuggestionChips[0],
                ui.getString(R.string.kb_paste_chip, preview),
                SuggestionPayload.Paste(freshClip),
                highlight = true
            )
            val fallbackWords = KeyboardLayouts.builtInNextWords(prev, keyboardLanguage)
            for (i in 1 until kbSuggestionChips.size) {
                val w = fallbackWords.getOrNull(i - 1)
                bindSuggestionChip(kbSuggestionChips[i], w, w?.let { SuggestionPayload.Word(it) })
            }
            return
        }

        // Auto-switch between spacious Suggestions strip (when typing/reverting) and Tools strip (when idle)
        val hasActiveInput = current.isNotEmpty() || revert != null
        showToolsInKbTopBar = !hasActiveInput
        syncKbTopBarMode()
        if (!hasActiveInput) return

        val activeLang = keyboardLanguage
        val gen = ++suggestionGen
        lexiconExecutor.submit {
            val bigrams = if (incognito) emptyMap() else lexiconDb.getBigramsFor(prev)
            val candidates: List<SuggestionCandidate> = if (current.isNotEmpty()) {
                if (symSpell.isLoaded) {
                    symSpell.suggest(
                        current,
                        limit = 3,
                        personalUnigrams = cachedUnigrams,
                        bigramHints = bigrams,
                        preferredLanguage = activeLang
                    )
                } else emptyList()
            } else {
                val personalNext = PersonalLexiconScorer.rankNextWords(bigrams, cachedUnigrams, limit = 3)
                val builtInNext = KeyboardLayouts.builtInNextWords(prev, activeLang)
                (personalNext + builtInNext)
                    .distinct()
                    .take(3)
                    .map { SuggestionCandidate(it, distance = 0, score = 0.0, isCorrection = false) }
            }
            val emojiHint = if (current.length >= 2) EmojiCatalog.suggestForWord(current) else null
            handler.post {
                if (gen != suggestionGen || !::kbSuggestionStrip.isInitialized || showAiInKbTopBar) return@post
                if (revert != null && current.isEmpty()) {
                    bindSuggestionChip(
                        kbSuggestionChips[0],
                        ui.getString(R.string.kb_revert_autocorrect, revert.first),
                        SuggestionPayload.RevertAutoCorrect(revert.first, revert.second),
                        highlight = true
                    )
                    for (i in 1 until kbSuggestionChips.size) {
                        val cand = candidates.getOrNull(i - 1)
                        bindSuggestionChip(kbSuggestionChips[i], cand?.text, cand?.let { SuggestionPayload.Word(it.text) })
                    }
                    return@post
                }
                kbSuggestionChips.forEachIndexed { idx, chip ->
                    if (idx == 2 && emojiHint != null) {
                        bindSuggestionChip(chip, emojiHint, SuggestionPayload.Emoji(emojiHint), highlight = false)
                    } else {
                        val cand = candidates.getOrNull(idx)
                        val highlight = idx == 0 && cand != null && cand.isCorrection
                        bindSuggestionChip(chip, cand?.text, cand?.let { SuggestionPayload.Word(it.text) }, highlight = highlight)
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
            val cleaned = text.trim()
            if (cleaned.isNotEmpty() && !ClipboardHistoryStore.looksSensitiveOtp(cleaned)) {
                freshClipboardText = cleaned
                freshClipboardAtMs = System.currentTimeMillis()
                dismissedFreshClip = null
            }
            handler.post {
                if (panelMode == ImePanelMode.CLIPBOARD) renderClipboardList()
                if (panelMode == ImePanelMode.KEYBOARD) refreshKeyboardSuggestions()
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
            setPadding(SahlUi.dp(ui, 12), SahlUi.dp(ui, 2), SahlUi.dp(ui, 12), SahlUi.dp(ui, 4))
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
            setPadding(SahlUi.dp(ui, 12), SahlUi.dp(ui, 2), SahlUi.dp(ui, 12), SahlUi.dp(ui, 4))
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
                syncKeyboardViewConfig()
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
        val preferArabicFirst = keyboardLanguage == KeyboardLanguage.AR ||
            ui.resources.configuration.locales[0].language == "ar"
        val liveLanguageCodes = language.effectiveLiveCodes(preferArabicFirst)
        val smart = prefs.smartTranscription
        val glossary = prefs.glossary
        val myVoice = prefs.myVoiceOnly
        val voiceEditSource = editSourceText
        val autoStopMs = if (prefs.autoStopOnSilence) 2_400L else 0L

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

                override fun onSilenceProgress(fraction: Float) {
                    handler.post {
                        if (recording && liveActive && token == generation && ::stageHalo.isInitialized) {
                            stageHalo.setSilenceProgress(fraction)
                        }
                    }
                }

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
                    overrideLanguageCodes = liveLanguageCodes,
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
                val liveHeardSpeech = pcmStreamer.heardSpeech()
                cached = pcmStreamer.stop()
                finishLiveAndSend(liveHeardSpeech)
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

    private fun previewChunkConsumer(token: Int): (String) -> Unit {
        val previewBuf = StringBuilder()
        return { chunk ->
            previewBuf.append(chunk)
            val snap = previewBuf.toString()
            handler.post {
                if (token == generation && ::livePreview.isInitialized) {
                    livePreview.text = snap
                    livePreview.visibility = if (snap.isNotBlank()) View.VISIBLE else View.GONE
                }
            }
        }
    }

    private fun finishLiveAndSend(liveHeardSpeech: Boolean = false) {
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
        val surroundingContext = readSurroundingContext()
        awaitingSend = false; busy = true; dictationState = ImeDictationStateMachine.next(dictationState, ImeDictationEvent.START_PROCESSING)
        render(if (voiceEditSource != null) R.string.editing_voice else R.string.polishing)

        job = executor.submit {
            val streamed = false
            var rawLiveTranscript = ""
            val response = runCatching {
                val geminiKey = if (providerMode != ProviderMode.GROQ_ONLY) prefs.apiKey() else ""
                val referenceAudio = if (myVoiceOnly) voiceProfile.loadBytes() else null
                val previewSnap = if (::livePreview.isInitialized) livePreview.text?.toString().orEmpty() else ""
                val fastWait = voiceEditSource == null &&
                    previewSnap.isNotBlank() &&
                    prefs.deepPolishArabicChat &&
                    previewSnap.any { it.code in 0x0600..0x06FF }
                val liveOutcome = runCatching {
                    if (fastWait) session.finishAndAwait(timeoutMs = 1_100L) else session.finishAndAwait()
                }
                val rawTranscript = liveOutcome.getOrElse { error ->
                    if (error == VoiceError.EmptyTranscript && !liveHeardSpeech) throw error
                    // Fall back to batch Gemini / Groq using the locally saved WAV file
                    // (also rescues short colloquial Arabic words dropped by Live ASR when speech was heard).
                    val audio = file.readBytes()
                    if (voiceEditSource != null) {
                        val edited = geminiClient.streamVoiceEdit(
                            geminiKey, geminiModel, selectedMode, audio, voiceEditSource,
                            glossary, usage, mimeType = "audio/wav",
                            referenceAudio = referenceAudio, foregroundOnly = myVoiceOnly,
                            dictationLanguage = dictationLang,
                            onChunk = previewChunkConsumer(token)
                        )
                        return@runCatching VoiceTranscript(edited, VoiceProvider.GEMINI)
                    }
                    val router = VoiceEngineRouter(
                        gemini = { m, bytes ->
                            val raw = geminiClient.stream(
                                geminiKey, geminiModel, m, bytes, glossary, usage,
                                mimeType = "audio/wav", removeFillers = smartCleanup,
                                referenceAudio = referenceAudio, foregroundOnly = myVoiceOnly,
                                dictationLanguage = dictationLang, naturalChatStyle = naturalChat,
                                surroundingContext = surroundingContext,
                                onChunk = previewChunkConsumer(token)
                            )
                            cleanTranscript(raw, smartCleanup)
                        },
                        groq = { m, bytes ->
                            cleanTranscript(
                                GroqVoiceClient().transcribe(prefs.groqKey(), groqModel, m, bytes, glossary, dictationLang),
                                smartCleanup
                            )
                        }
                    )
                    return@runCatching router.transcribe(
                        providerMode, prefs.hasGroqKey(), selectedMode, audio,
                        hasGeminiKey = geminiKey.isNotBlank(),
                        hasCommittedGeminiText = { false }
                    )
                }

                rawLiveTranscript = rawTranscript
                val audioBytes = if (file.isFile && file.length() in 45L..MAX_AUDIO_INLINE_BYTES) {
                    runCatching { file.readBytes() }.getOrNull()
                } else {
                    null
                }
                val useAudioPass = ArabicPostProcessor.shouldUseAudioGroundedPass(
                    mode = selectedMode,
                    rawTranscript = rawTranscript,
                    dictationLanguage = dictationLang,
                    deepPolishArabicChat = prefs.deepPolishArabicChat,
                    hasGeminiKey = geminiKey.isNotBlank(),
                    hasAudioBytes = audioBytes != null
                )

                if (voiceEditSource != null) {
                    VoiceTranscript(rawTranscript, VoiceProvider.GEMINI)
                } else if (selectedMode == DictationMode.CHAT) {
                    if (useAudioPass) {
                        handler.post {
                            if (token == generation && ::status.isInitialized) {
                                status.setText(R.string.polishing)
                            }
                        }
                        val audioPolished = runCatching {
                            geminiClient.stream(
                                geminiKey,
                                geminiModel,
                                selectedMode,
                                audioBytes!!,
                                glossary,
                                usage,
                                mimeType = "audio/wav",
                                removeFillers = smartCleanup,
                                referenceAudio = referenceAudio,
                                foregroundOnly = myVoiceOnly,
                                dictationLanguage = dictationLang,
                                naturalChatStyle = naturalChat,
                                surroundingContext = surroundingContext,
                                onChunk = previewChunkConsumer(token)
                            )
                        }.getOrNull()?.takeIf { it.isNotBlank() }
                        val polished = audioPolished ?: runCatching {
                            geminiClient.streamTextTransform(
                                geminiKey,
                                geminiModel,
                                selectedMode,
                                rawTranscript,
                                glossary,
                                usage,
                                removeFillers = smartCleanup,
                                naturalChatStyle = naturalChat,
                                onChunk = previewChunkConsumer(token)
                            )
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
                    } else if (prefs.deepPolishArabicChat &&
                        ArabicPostProcessor.shouldPolishLiveChat(selectedMode, rawTranscript, geminiKey.isNotBlank())
                    ) {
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
                                removeFillers = smartCleanup,
                                naturalChatStyle = naturalChat,
                                onChunk = previewChunkConsumer(token)
                            )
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
                        if (useAudioPass) {
                            geminiClient.stream(
                                geminiKey,
                                geminiModel,
                                selectedMode,
                                audioBytes!!,
                                glossary,
                                usage,
                                mimeType = "audio/wav",
                                removeFillers = smartCleanup,
                                referenceAudio = referenceAudio,
                                foregroundOnly = myVoiceOnly,
                                dictationLanguage = dictationLang,
                                naturalChatStyle = naturalChat,
                                surroundingContext = surroundingContext,
                                onChunk = previewChunkConsumer(token)
                            )
                        } else {
                            geminiClient.streamTextTransform(
                                geminiKey,
                                geminiModel,
                                selectedMode,
                                rawTranscript,
                                glossary,
                                usage,
                                removeFillers = smartCleanup,
                                onChunk = previewChunkConsumer(token)
                            )
                        }
                    }.getOrElse {
                        val textFallback = if (useAudioPass) {
                            runCatching {
                                geminiClient.streamTextTransform(
                                    geminiKey,
                                    geminiModel,
                                    selectedMode,
                                    rawTranscript,
                                    glossary,
                                    usage,
                                    removeFillers = smartCleanup,
                                    onChunk = previewChunkConsumer(token)
                                )
                            }.getOrNull()?.takeIf { it.isNotBlank() }
                        } else {
                            null
                        }
                        if (textFallback != null) {
                            textFallback
                        } else {
                            val audio = audioBytes ?: file.readBytes()
                            val router = VoiceEngineRouter(
                                gemini = { m, bytes ->
                                    geminiClient.stream(
                                        geminiKey, geminiModel, m, bytes, glossary, usage,
                                        mimeType = "audio/wav", removeFillers = smartCleanup,
                                        referenceAudio = referenceAudio, foregroundOnly = myVoiceOnly,
                                        dictationLanguage = dictationLang, naturalChatStyle = naturalChat,
                                        surroundingContext = surroundingContext,
                                        onChunk = previewChunkConsumer(token)
                                    )
                                },
                                groq = { m, bytes ->
                                    cleanTranscript(
                                        GroqVoiceClient().transcribe(prefs.groqKey(), groqModel, m, bytes, glossary, dictationLang),
                                        smartCleanup
                                    )
                                }
                            )
                            return@runCatching router.transcribe(
                                providerMode, prefs.hasGroqKey(), selectedMode, audio,
                                hasGeminiKey = geminiKey.isNotBlank(),
                                hasCommittedGeminiText = { false }
                            )
                        }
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
            val streamed = false
            val response = runCatching {
                val geminiKey = if (providerMode != ProviderMode.GROQ_ONLY) prefs.apiKey() else ""
                val referenceAudio = if (myVoiceOnly) voiceProfile.loadBytes() else null
                if (voiceEditSource != null) {
                    val edited = geminiClient.streamVoiceEdit(
                        geminiKey, geminiModel, selectedMode, audio, voiceEditSource,
                        glossary, usage, mimeType = mimeType,
                        referenceAudio = referenceAudio, foregroundOnly = myVoiceOnly,
                        dictationLanguage = dictationLang,
                        onChunk = previewChunkConsumer(token)
                    )
                    return@runCatching VoiceTranscript(edited, VoiceProvider.GEMINI)
                }
                val router = VoiceEngineRouter(
                    gemini = { mode, bytes ->
                        val raw = geminiClient.stream(
                            geminiKey, geminiModel, mode, bytes, glossary, usage,
                            mimeType = mimeType, removeFillers = smartCleanup,
                            referenceAudio = referenceAudio, foregroundOnly = myVoiceOnly,
                            dictationLanguage = dictationLang, naturalChatStyle = naturalChat,
                            surroundingContext = surroundingContext,
                            onChunk = previewChunkConsumer(token)
                        )
                        cleanTranscript(raw, smartCleanup)
                    },
                    groq = { mode, bytes ->
                        cleanTranscript(
                            GroqVoiceClient().transcribe(prefs.groqKey(), groqModel, mode, bytes, glossary, dictationLang),
                            smartCleanup
                        )
                    }
                )
                router.transcribe(
                    providerMode, prefs.hasGroqKey(), selectedMode, audio,
                    hasGeminiKey = geminiKey.isNotBlank(),
                    hasCommittedGeminiText = { false }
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
                        when (cmdResult.command) {
                            SpokenCommand.SCRATCH_LAST -> {
                                if (finalText.isBlank()) {
                                    deleteWholeWord()
                                } else {
                                    insertTranscript(connection, polished, edited, autoInserted = true)
                                    showPostInsertBar(finalText, rawTranscript.takeIf { it.isNotBlank() })
                                }
                            }
                            SpokenCommand.NEWLINE -> {
                                insertTranscript(connection, polished, edited, autoInserted = true)
                                connection.commitText("\n", 1)
                                showPostInsertBar(finalText, rawTranscript.takeIf { it.isNotBlank() })
                            }
                            SpokenCommand.SEND -> {
                                insertTranscript(connection, polished, edited, autoInserted = true)
                                handleSmartEnter()
                                showPostInsertBar(finalText, rawTranscript.takeIf { it.isNotBlank() })
                            }
                            null -> {
                                insertTranscript(connection, polished, edited, autoInserted = true)
                                showPostInsertBar(finalText, rawTranscript.takeIf { it.isNotBlank() })
                            }
                        }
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
        justAutoSpaced = false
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
                refreshAutoShift()
                refreshKeyboardSuggestions()
                return
            }
        }
        val swiped = lastSwipedWord
        if (swiped != null && ic.getSelectedText(0).isNullOrEmpty()) {
            val before = ic.getTextBeforeCursor(swiped.length + 2, 0)?.toString().orEmpty()
            if (before.endsWith("$swiped ")) {
                ic.deleteSurroundingText(swiped.length + 1, 0)
                lastSwipedWord = null
                swipeAlternatives = emptyList()
                lastDeletedWord = swiped
                refreshAutoShift()
                refreshKeyboardSuggestions()
                return
            }
        }
        lastAutoCorrection = null
        lastSwipedWord = null
        swipeAlternatives = emptyList()
        if (!ic.getSelectedText(0).isNullOrEmpty()) ic.commitText("", 1) else ic.deleteSurroundingTextInCodePoints(1, 0)
        refreshAutoShift()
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
            refreshAutoShift()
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
        val type = attribute?.inputType ?: 0
        fieldContext = KeyboardLayouts.resolveFieldContext(type)
        blocked = fieldContext == InputFieldContext.PASSWORD
        keyboardLanguage = prefs.keyboardLanguage
        shiftState = ShiftState.OFF
        lastSwipedWord = null
        swipeAlternatives = emptyList()
        justAutoSpaced = false
        textEditSelectMode = false
        panelMode = KeyboardLayouts.resolveInitialPanelForField(prefs.defaultStartPanel, fieldContext)
        returnPanel = if (panelMode == ImePanelMode.KEYBOARD) ImePanelMode.KEYBOARD else ImePanelMode.VOICE
        incognito = AppContextHelper.isIncognito(attribute) || blocked
        val currentGlossary = prefs.glossary
        if (currentGlossary != lastLoadedGlossary) {
            lastLoadedGlossary = currentGlossary
            lexiconExecutor.submit {
                runCatching {
                    symSpell.replaceGlossary(currentGlossary)
                    swipeEngine.replaceGlossary(currentGlossary)
                }
            }
        }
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
            if (::sahlKeyboardView.isInitialized) {
                refreshAutoShift()
                syncKeyboardViewConfig()
            }
            if (::numpadContainer.isInitialized && panelMode == ImePanelMode.NUMPAD) {
                renderNumpadRows(numpadContainer)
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
        if (panelMode == ImePanelMode.KEYBOARD) {
            refreshAutoShift()
            syncKeyboardViewConfig()
            refreshKeyboardSuggestions()
        }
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

    private companion object {
        private const val MAX_AUDIO_INLINE_BYTES = 12L * 1024L * 1024L
    }
}
