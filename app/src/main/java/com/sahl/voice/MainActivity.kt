package com.sahl.voice

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.icu.text.CompactDecimalFormat
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.io.File
import java.text.DateFormat
import java.text.NumberFormat
import java.time.Instant
import java.util.Date
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val updateExecutor = Executors.newSingleThreadExecutor()
    private val updater by lazy { AppUpdater(applicationContext) }
    private lateinit var updateStatus: TextView
    private lateinit var checkUpdates: Button
    private lateinit var updateAction: Button
    private var availableUpdate: AppUpdater.Release? = null
    private var downloadedUpdate = false
    private var waitingForInstallPermission = false
    private var pendingBmeExport: Pair<String, String>? = null
    private var bmeFolderStatusRef: TextView? = null
    private var bmeSaveButtonRef: Button? = null
    private var resumed = false
    private val historyExecutor = Executors.newSingleThreadExecutor()
    private val history by lazy { DictationHistory(File(noBackupFilesDir, DictationHistory.FILENAME)) }
    private val geminiUsage by lazy { GeminiUsageTracker(this) }
    private lateinit var usageModel: TextView
    private lateinit var usageStatus: TextView
    private lateinit var usageProgress: ProgressBar
    private lateinit var usageRequests: TextView
    private lateinit var usageTokens: TextView
    private lateinit var usageCountdown: TextView
    private val usageTick = object : Runnable {
        override fun run() {
            val remaining = refreshGeminiUsage()
            usageCountdown.postDelayed(this, remaining % 60_000 + 1)
        }
    }
    private lateinit var historyList: LinearLayout
    private lateinit var clearHistory: Button
    private lateinit var groqStatus: TextView
    private lateinit var providers: LinearLayout
    private lateinit var prefs: SecurePrefs
    private lateinit var microphone: Button
    private lateinit var enabled: Button
    private lateinit var active: Button
    private lateinit var result: TextView
    private lateinit var keyStatus: TextView
    private lateinit var test: Button
    private lateinit var headerBadge: TextView
    private lateinit var myVoiceToggle: SahlToggleView
    private lateinit var voiceProfileTitle: TextView
    private lateinit var voiceProfileIcon: TextView
    private lateinit var voiceProfileRecordBtn: Button
    private lateinit var voiceProfileDeleteBtn: Button
    private val voiceProfile by lazy { VoiceProfileStore(this) }
    private var enrollDialog: Dialog? = null
    private var enrollRecorder: AudioRecorderHelper? = null
    private val enrollHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var back: Any? = null
    override fun attachBaseContext(newBase: Context) { super.attachBaseContext(SahlUi.localized(newBase)) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        prefs = SecurePrefs(this)
        downloadedUpdate = savedInstanceState?.getBoolean("downloaded_update") == true &&
            AppUpdater.updateApk(this).isFile
        waitingForInstallPermission = savedInstanceState?.getBoolean("waiting_for_install_permission") == true
        SahlUi.edgeToEdge(this)
        val page = SahlUi.column(this).apply { setBackgroundColor(SahlUi.surface(this@MainActivity)) }
        fun card(id: Int, content: (LinearLayout) -> Unit) {
            val card = SahlUi.column(this).apply {
                background = cardBackground()
                val pad = SahlUi.dp(this@MainActivity, 16)
                setPadding(pad, SahlUi.dp(this@MainActivity, 14), pad, SahlUi.dp(this@MainActivity, 14))
            }
            card.addView(SahlUi.sectionLabel(this, getString(id)))
            content(card)
            page.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(this@MainActivity, 14) })
        }
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, SahlUi.dp(this@MainActivity, 4), 0, SahlUi.dp(this@MainActivity, 8))
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 24f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SahlUi.ink(this@MainActivity))
            textDirection = View.TEXT_DIRECTION_LOCALE
        })
        titleCol.addView(TextView(this).apply {
            text = getString(R.string.studio_tagline)
            textSize = 13f
            setTextColor(SahlUi.mutedInk(this@MainActivity))
            textDirection = View.TEXT_DIRECTION_LOCALE
        })
        headerBadge = SahlUi.badge(this, getString(R.string.status_needed), 0x26D4A359, SahlUi.GOLD, 0x4DD4A359)
        headerRow.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = SahlUi.dp(this@MainActivity, 8) })
        headerRow.addView(headerBadge, LinearLayout.LayoutParams(-2, -2))
        page.addView(headerRow)

        result = SahlUi.text(this, "", 13.5f).apply {
            setTextColor(SahlUi.ink(this@MainActivity))
            background = SahlUi.subShape(this@MainActivity, 12)
            setPaddingRelative(SahlUi.dp(this@MainActivity, 12), SahlUi.dp(this@MainActivity, 8), SahlUi.dp(this@MainActivity, 12), SahlUi.dp(this@MainActivity, 8))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        page.addView(result, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(this@MainActivity, 10) })

        val studioTab = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val enginesTab = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val keyboardTab = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        fun showTab(index: Int) {
            studioTab.visibility = if (index == 0) View.VISIBLE else View.GONE
            enginesTab.visibility = if (index == 1) View.VISIBLE else View.GONE
            keyboardTab.visibility = if (index == 2) View.VISIBLE else View.GONE
        }
        val tabBar = SahlUi.segmentedControl(
            this,
            listOf(getString(R.string.tab_studio), getString(R.string.tab_engines), getString(R.string.tab_keyboard)),
            0,
            ::showTab
        )
        page.addView(tabBar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(this@MainActivity, 14) })
        page.addView(studioTab, LinearLayout.LayoutParams(-1, -2))
        page.addView(enginesTab, LinearLayout.LayoutParams(-1, -2))
        page.addView(keyboardTab, LinearLayout.LayoutParams(-1, -2))

        fun cardIn(target: LinearLayout, id: Int, content: (LinearLayout) -> Unit) {
            val card = SahlUi.column(this).apply {
                background = cardBackground()
                val pad = SahlUi.dp(this@MainActivity, 16)
                setPadding(pad, SahlUi.dp(this@MainActivity, 14), pad, SahlUi.dp(this@MainActivity, 14))
            }
            card.addView(SahlUi.sectionLabel(this, getString(id)))
            content(card)
            target.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(this@MainActivity, 14) })
        }

        val myVoiceCard = SahlUi.column(this).apply {
            background = cardBackground()
            val pad = SahlUi.dp(this@MainActivity, 16)
            setPadding(pad, SahlUi.dp(this@MainActivity, 14), pad, SahlUi.dp(this@MainActivity, 14))
        }
        myVoiceCard(myVoiceCard)
        studioTab.addView(myVoiceCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(this@MainActivity, 14) })

        cardIn(studioTab, R.string.sandbox_title) { box ->
            val sandbox = SahlUi.inputField(this, getString(R.string.sandbox_hint), multiline = true, minLinesCount = 3).apply {
                maxLines = 6
            }
            box.addView(sandbox, LinearLayout.LayoutParams(-1, -2))
            val clearRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
            }
            clearRow.addView(SahlUi.primaryButton(this, getString(R.string.bme_quick_btn)) {
                val text = sandbox.text.toString().trim()
                if (text.isBlank()) show(R.string.bme_empty_sandbox)
                else showBmeFieldNoteSheet(text, System.currentTimeMillis())
            }.apply {
                minHeight = SahlUi.dp(this@MainActivity, 36)
                minimumHeight = SahlUi.dp(this@MainActivity, 36)
                textSize = 12.5f
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = SahlUi.dp(this@MainActivity, 8) })
            clearRow.addView(SahlUi.button(this, getString(R.string.sandbox_clear)) {
                sandbox.text.clear()
            }.apply {
                minHeight = SahlUi.dp(this@MainActivity, 36)
                minimumHeight = SahlUi.dp(this@MainActivity, 36)
                textSize = 12.5f
            })
            box.addView(clearRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = SahlUi.dp(this@MainActivity, 8) })
        }

        cardIn(studioTab, R.string.setup) { box ->
            val gap = SahlUi.dp(this, 8)
            microphone = SahlUi.button(this, "") { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 10) }
            enabled = SahlUi.button(this, "") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
            active = SahlUi.button(this, "") { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
            box.addView(microphone, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = gap })
            box.addView(enabled, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = gap })
            box.addView(active, LinearLayout.LayoutParams(-1, -2))
        }
        cardIn(enginesTab, R.string.preferences) { box ->
            val gap = SahlUi.dp(this, 8)
            box.addView(SahlUi.text(this, getString(R.string.default_mode), 14f))
            box.addView(
                SahlUi.segmentedControl(this, DictationMode.entries.map { getString(it.label) }, prefs.mode.ordinal) {
                    prefs.mode = DictationMode.entries[it]
                },
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = gap }
            )
            box.addView(SahlUi.text(this, getString(R.string.dictation_language), 14f))
            choices(box, DictationLanguage.entries.map { getString(it.label) }, prefs.dictationLanguage.ordinal) {
                prefs.dictationLanguage = DictationLanguage.entries[it]
            }
            box.addView(SahlUi.divider(this))
            val (liveRow, _) = SahlUi.switchRow(this, getString(R.string.live_streaming), getString(R.string.live_streaming_desc), prefs.liveStreaming) {
                prefs.liveStreaming = it
            }
            box.addView(liveRow)
            box.addView(SahlUi.divider(this))
            val (perAppRow, _) = SahlUi.switchRow(this, getString(R.string.per_app_auto_mode), getString(R.string.per_app_auto_mode_desc), prefs.perAppAutoMode) {
                prefs.perAppAutoMode = it
            }
            box.addView(perAppRow)
            box.addView(SahlUi.divider(this))
            val (deepPolishRow, _) = SahlUi.switchRow(this, getString(R.string.deep_polish_arabic_chat), getString(R.string.deep_polish_arabic_chat_desc), prefs.deepPolishArabicChat) {
                prefs.deepPolishArabicChat = it
            }
            box.addView(deepPolishRow)
            box.addView(SahlUi.divider(this))
            val (offlineRow, _) = SahlUi.switchRow(this, getString(R.string.offline_fallback), getString(R.string.offline_fallback_desc), prefs.offlineFallback) {
                prefs.offlineFallback = it
            }
            box.addView(offlineRow)
            box.addView(SahlUi.divider(this))
            val (voiceCmdRow, _) = SahlUi.switchRow(this, getString(R.string.voice_commands), getString(R.string.voice_commands_desc), prefs.voiceCommands) {
                prefs.voiceCommands = it
            }
            box.addView(voiceCmdRow)
            box.addView(SahlUi.divider(this))
            val (autoStopRow, _) = SahlUi.switchRow(this, getString(R.string.auto_stop_silence), getString(R.string.auto_stop_silence_desc), prefs.autoStopOnSilence) {
                prefs.autoStopOnSilence = it
            }
            box.addView(autoStopRow)
            box.addView(SahlUi.divider(this))
            val (autoInsertRow, _) = SahlUi.switchRow(this, getString(R.string.auto_insert_after_polish), getString(R.string.auto_insert_after_polish_desc), prefs.autoInsertAfterPolish) {
                prefs.autoInsertAfterPolish = it
            }
            box.addView(autoInsertRow)
            box.addView(SahlUi.divider(this))
            val (smartRow, _) = SahlUi.switchRow(this, getString(R.string.smart_transcription), getString(R.string.smart_transcription_desc), prefs.smartTranscription) {
                prefs.smartTranscription = it
            }
            box.addView(smartRow)
            box.addView(SahlUi.divider(this))
            val (naturalChatRow, _) = SahlUi.switchRow(
                this,
                getString(R.string.natural_chat_style),
                getString(R.string.natural_chat_style_desc),
                prefs.naturalChatStyle
            ) {
                prefs.naturalChatStyle = it
            }
            box.addView(naturalChatRow)
            box.addView(SahlUi.divider(this))
            val (voiceEditRow, _) = SahlUi.switchRow(this, getString(R.string.voice_editing), getString(R.string.voice_editing_desc), prefs.voiceEditing) {
                prefs.voiceEditing = it
            }
            box.addView(voiceEditRow)
        }
        cardIn(enginesTab, R.string.api_configuration) { box ->
            val gap = SahlUi.dp(this, 8)
            keyStatus = SahlUi.text(this, "", 13.5f).apply { setTextColor(SahlUi.mutedInk(this@MainActivity)) }
            box.addView(keyStatus)
            val input = keyInput(R.string.api_key)
            box.addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap / 2; bottomMargin = gap })
            val keyActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            keyActions.addView(SahlUi.primaryButton(this, getString(R.string.save)) {
                secureAction { prefs.saveApiKey(input.text.toString()); input.text.clear(); show(R.string.key_saved) }; refreshKeyStatus()
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = gap })
            keyActions.addView(SahlUi.button(this, getString(R.string.clear)) {
                secureAction { prefs.clearApiKey(); input.text.clear(); show(R.string.key_cleared) }; refreshKeyStatus()
            }, LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(keyActions, LinearLayout.LayoutParams(-1, -2))
            val livePanel = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = SahlUi.subShape(this@MainActivity, 12)
                val pad = SahlUi.dp(this@MainActivity, 12)
                setPadding(pad, pad, pad, pad)
            }
            val liveTitleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            liveTitleRow.addView(TextView(this).apply {
                text = getString(R.string.live_engine_title)
                textSize = 14.5f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(SahlUi.ink(this@MainActivity))
                textDirection = View.TEXT_DIRECTION_LOCALE
            })
            liveTitleRow.addView(
                SahlUi.badge(this, getString(R.string.live_engine_badge), 0x2610B981, SahlUi.EMERALD_BRIGHT, 0x4D10B981),
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = SahlUi.dp(this@MainActivity, 8) }
            )
            livePanel.addView(liveTitleRow)
            livePanel.addView(TextView(this).apply {
                text = getString(R.string.live_engine_model, GeminiLiveTranscribeClient.MODEL_ID)
                textSize = 13.5f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(SahlUi.ink(this@MainActivity))
                textDirection = View.TEXT_DIRECTION_LOCALE
                setPadding(0, SahlUi.dp(this@MainActivity, 4), 0, SahlUi.dp(this@MainActivity, 2))
            })
            livePanel.addView(TextView(this).apply {
                text = getString(R.string.live_engine_desc)
                textSize = 12.5f
                setTextColor(SahlUi.mutedInk(this@MainActivity))
                textDirection = View.TEXT_DIRECTION_LOCALE
            })
            box.addView(livePanel, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = SahlUi.dp(this@MainActivity, 12)
                bottomMargin = SahlUi.dp(this@MainActivity, 6)
            })
            box.addView(SahlUi.divider(this))
            box.addView(SahlUi.text(this, getString(R.string.gemini_llm_model), 15f).apply {
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            })
            box.addView(SahlUi.text(this, getString(R.string.gemini_llm_model_desc), 12.5f).apply {
                setTextColor(SahlUi.mutedInk(this@MainActivity))
            })
            val custom = SahlUi.inputField(this, getString(R.string.custom_model)).apply {
                contentDescription = hint
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setText(prefs.model)
            }
            val modelPresets = listOf(SecurePrefs.DEFAULT_MODEL, SecurePrefs.HYDROGEN_MODEL)
            box.addView(
                SahlUi.segmentedControl(
                    this,
                    listOf("Flash Lite", "Hydrogen"),
                    modelPresets.indexOf(prefs.model).coerceAtLeast(0)
                ) { idx ->
                    val chosen = modelPresets[idx]
                    prefs.model = chosen
                    custom.setText(chosen)
                    refreshGeminiUsage()
                },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap; bottomMargin = gap }
            )
            val customRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            customRow.addView(custom, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = gap })
            customRow.addView(SahlUi.button(this, getString(R.string.save)) {
                val model = custom.text.toString().trim()
                if (model.matches(Regex("[A-Za-z0-9._-]{1,100}"))) {
                    prefs.model = model
                    custom.setText(prefs.model)
                    refreshGeminiUsage()
                    show(R.string.status_ready)
                } else show(R.string.invalid_model)
            })
            box.addView(customRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(this@MainActivity, 10) })
            test = SahlUi.primaryButton(this, getString(R.string.test_connection)) {
                test.isEnabled = false; show(R.string.testing_connection)
                val model = prefs.model
                executor.execute {
                    val response = runCatching { GeminiVoiceClient().testConnection(prefs.apiKey(), model, prefs.mode, geminiUsage) }
                    runOnUiThread { if (!isDestroyed) {
                        test.isEnabled = true
                        refreshGeminiUsage()
                        val error = response.exceptionOrNull()
                        if (error is GeminiVoiceClient.ConnectionError) {
                            val status = error.status.toString()
                            show(if (error.detail.isEmpty()) getString(R.string.gemini_http_failure, status)
                                else getString(R.string.gemini_http_failure_detail, status, error.detail))
                        } else {
                            show(error?.let(SahlUi::error) ?: R.string.connection_ok)
                        }
                    } }
                }
            }
            box.addView(test, LinearLayout.LayoutParams(-1, -2))
        }
        cardIn(studioTab, R.string.gemini_usage, ::geminiUsageCard)
        cardIn(enginesTab, R.string.groq_configuration, ::groqSettings)
        cardIn(enginesTab, R.string.custom_glossary, ::glossarySettings)
        cardIn(keyboardTab, R.string.tab_keyboard) { box ->
            box.addView(SahlUi.text(this, getString(R.string.default_start_panel), 14f))
            val startPanels = DefaultStartPanel.entries
            box.addView(
                SahlUi.segmentedControl(
                    this,
                    listOf(getString(R.string.start_panel_voice), getString(R.string.start_panel_keyboard)),
                    startPanels.indexOf(prefs.defaultStartPanel).coerceAtLeast(0)
                ) { idx ->
                    prefs.defaultStartPanel = startPanels[idx]
                },
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(this@MainActivity, 4) }
            )
            box.addView(SahlUi.divider(this))
            val (swipeRow, _) = SahlUi.switchRow(
                this,
                getString(R.string.swipe_typing),
                getString(R.string.swipe_typing_desc),
                prefs.swipeTyping
            ) {
                prefs.swipeTyping = it
            }
            box.addView(swipeRow)
            box.addView(SahlUi.divider(this))
            val (autoCapRow, _) = SahlUi.switchRow(
                this,
                getString(R.string.auto_capitalize),
                getString(R.string.auto_capitalize_desc),
                prefs.autoCapitalize
            ) {
                prefs.autoCapitalize = it
            }
            box.addView(autoCapRow)
            box.addView(SahlUi.divider(this))
            val (autoCorrectRow, _) = SahlUi.switchRow(
                this,
                getString(R.string.auto_correct_space),
                getString(R.string.auto_correct_space_desc),
                prefs.autoCorrectOnSpace
            ) {
                prefs.autoCorrectOnSpace = it
            }
            box.addView(autoCorrectRow)
            box.addView(SahlUi.divider(this))
            val (doubleSpaceRow, _) = SahlUi.switchRow(
                this,
                getString(R.string.double_space_period),
                getString(R.string.double_space_period_desc),
                prefs.doubleSpacePeriod
            ) {
                prefs.doubleSpacePeriod = it
            }
            box.addView(doubleSpaceRow)
            box.addView(SahlUi.divider(this))
            val (numberRowToggle, _) = SahlUi.switchRow(
                this,
                getString(R.string.show_number_row),
                getString(R.string.show_number_row_desc),
                prefs.showNumberRow
            ) {
                prefs.showNumberRow = it
            }
            box.addView(numberRowToggle)
            box.addView(SahlUi.divider(this))
            val (arabicDigitsRow, _) = SahlUi.switchRow(
                this,
                getString(R.string.arabic_indic_digits),
                getString(R.string.arabic_indic_digits_desc),
                prefs.arabicIndicDigits
            ) {
                prefs.arabicIndicDigits = it
            }
            box.addView(arabicDigitsRow)
            box.addView(SahlUi.divider(this))
            val (keyPreviewRow, _) = SahlUi.switchRow(
                this,
                getString(R.string.key_preview_popup),
                getString(R.string.key_preview_popup_desc),
                prefs.keyPreviewPopup
            ) {
                prefs.keyPreviewPopup = it
            }
            box.addView(keyPreviewRow)
            box.addView(SahlUi.divider(this))
            val (hapticRow, _) = SahlUi.switchRow(
                this,
                getString(R.string.haptic_feedback),
                getString(R.string.haptic_feedback_desc),
                prefs.hapticFeedback
            ) {
                prefs.hapticFeedback = it
            }
            box.addView(hapticRow)
            box.addView(SahlUi.divider(this))
            val (soundRow, _) = SahlUi.switchRow(
                this,
                getString(R.string.keypress_sound),
                getString(R.string.keypress_sound_desc),
                prefs.keypressSound
            ) {
                prefs.keypressSound = it
            }
            box.addView(soundRow)
            box.addView(SahlUi.divider(this))
            val (quickPhrasesRow, _) = SahlUi.switchRow(
                this,
                getString(R.string.quick_goodness_phrases),
                getString(R.string.quick_goodness_phrases_desc),
                prefs.quickGoodnessPhrases
            ) {
                prefs.quickGoodnessPhrases = it
            }
            box.addView(quickPhrasesRow)
            box.addView(SahlUi.divider(this))
            box.addView(SahlUi.text(this, getString(R.string.keyboard_height), 14f))
            val heights = KeyboardHeight.entries
            box.addView(
                SahlUi.segmentedControl(
                    this,
                    listOf(getString(R.string.kb_height_compact), getString(R.string.kb_height_normal), getString(R.string.kb_height_tall)),
                    heights.indexOf(prefs.keyboardHeight).coerceAtLeast(1)
                ) { idx ->
                    prefs.keyboardHeight = heights[idx]
                },
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(this@MainActivity, 6) }
            )
            box.addView(SahlUi.text(this, getString(R.string.one_handed_mode), 14f))
            val oneHanded = OneHandedMode.entries
            box.addView(
                SahlUi.segmentedControl(
                    this,
                    listOf(getString(R.string.one_handed_off), getString(R.string.one_handed_left), getString(R.string.one_handed_right)),
                    oneHanded.indexOf(prefs.oneHandedMode).coerceAtLeast(0)
                ) { idx ->
                    prefs.oneHandedMode = oneHanded[idx]
                },
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(this@MainActivity, 6) }
            )
            box.addView(SahlUi.divider(this))
            val clearLexiconConfirm = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                visibility = View.GONE
            }
            val clearLexiconStatus = SahlUi.text(this, getString(R.string.clear_learned_words_confirm), 12.5f).apply {
                setTextColor(SahlUi.mutedInk(this@MainActivity))
                visibility = View.GONE
            }
            val clearLexiconBtn = SahlUi.button(this, getString(R.string.clear_learned_words)) {
                clearLexiconStatus.text = getString(R.string.clear_learned_words_confirm)
                clearLexiconStatus.visibility = View.VISIBLE
                clearLexiconConfirm.visibility = View.VISIBLE
            }
            val confirmYesBtn = SahlUi.primaryButton(this, getString(R.string.confirm_clear)) {
                PersonalLexiconDb(this@MainActivity).use { it.clearAll() }
                clearLexiconConfirm.visibility = View.GONE
                clearLexiconStatus.text = getString(R.string.learned_words_cleared)
                clearLexiconStatus.visibility = View.VISIBLE
            }
            val confirmCancelBtn = SahlUi.button(this, getString(R.string.cancel)) {
                clearLexiconConfirm.visibility = View.GONE
                clearLexiconStatus.visibility = View.GONE
            }
            clearLexiconConfirm.addView(confirmYesBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = SahlUi.dp(this@MainActivity, 6) })
            clearLexiconConfirm.addView(confirmCancelBtn, LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(clearLexiconBtn, LinearLayout.LayoutParams(-1, -2))
            box.addView(clearLexiconStatus, LinearLayout.LayoutParams(-1, -2))
            box.addView(clearLexiconConfirm, LinearLayout.LayoutParams(-1, -2).apply { topMargin = SahlUi.dp(this@MainActivity, 4) })
            box.addView(SahlUi.divider(this))
            box.addView(SahlUi.text(this, getString(R.string.language), 14f))
            val tags = listOf("system", "en", "ar")
            box.addView(
                SahlUi.segmentedControl(
                    this,
                    listOf(getString(R.string.system), getString(R.string.english), getString(R.string.arabic)),
                    tags.indexOf(prefs.language).coerceAtLeast(0)
                ) {
                    if (prefs.language != tags[it]) { prefs.language = tags[it]; recreate() }
                }
            )
        }
        cardIn(keyboardTab, R.string.custom_quick_phrases_title) { box ->
            val gap = SahlUi.dp(this, 8)
            val arInput = SahlUi.inputField(this, getString(R.string.custom_quick_phrases_hint), multiline = true, minLinesCount = 3).apply {
                setText(prefs.customQuickPhrasesAr)
            }
            box.addView(SahlUi.text(this, getString(R.string.arabic), 13f).apply { setTextColor(SahlUi.mutedInk(this@MainActivity)) })
            box.addView(arInput, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = gap })
            val enInput = SahlUi.inputField(this, getString(R.string.custom_quick_phrases_hint), multiline = true, minLinesCount = 2).apply {
                setText(prefs.customQuickPhrasesEn)
            }
            box.addView(SahlUi.text(this, getString(R.string.english), 13f).apply { setTextColor(SahlUi.mutedInk(this@MainActivity)) })
            box.addView(enInput, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = gap })
            box.addView(SahlUi.primaryButton(this, getString(R.string.save)) {
                prefs.customQuickPhrasesAr = arInput.text.toString().trim()
                prefs.customQuickPhrasesEn = enInput.text.toString().trim()
                show(R.string.custom_quick_phrases_saved)
            }, LinearLayout.LayoutParams(-1, -2))
        }
        cardIn(keyboardTab, R.string.updates, ::updatesCard)
        cardIn(studioTab, R.string.recent_dictations) { box ->
            val (saveRow, _) = SahlUi.switchRow(this, getString(R.string.save_history), getString(R.string.save_history_desc), prefs.saveHistory) {
                prefs.saveHistory = it
            }
            box.addView(saveRow)
            historyList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            box.addView(historyList)
            clearHistory = SahlUi.button(this, getString(R.string.clear_all_dictations)) { confirmClearHistory() }
            clearHistory.visibility = View.GONE
            box.addView(clearHistory)
        }
        keyboardTab.addView(SahlUi.text(this, getString(R.string.privacy), 13f).apply {
            setTextColor(SahlUi.mutedInk(this@MainActivity))
        })
        cardIn(studioTab, R.string.union_title, ::unionCard)
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(page) }
        setContentView(scroll)
        SahlUi.applySystemBarAppearance(this)
        SahlUi.insets(page)
        if (Build.VERSION.SDK_INT >= 33) back = Back33.register(this)
        val sinceLastCheck = System.currentTimeMillis() - prefs.lastUpdateCheck
        if (prefs.automaticUpdateChecks && sinceLastCheck >= UPDATE_CHECK_INTERVAL_MS && !downloadedUpdate) {
            checkForUpdates(manual = false)
        }
    }
    private lateinit var unionRow: LinearLayout
    private lateinit var unionEmpty: TextView

    private fun unionCard(box: LinearLayout) {
        unionEmpty = SahlUi.text(this, getString(R.string.union_empty))
        box.addView(unionEmpty)
        unionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        box.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(unionRow)
        })
    }

    @Suppress("DEPRECATION")
    private fun refreshUnion() {
        val pm = packageManager
        val flags = PackageManager.GET_META_DATA
        val discovered = pm.queryIntentActivities(Intent("com.sahl.action.UNION_APP"), flags)
        val legacy = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), flags)
            .filter { it.activityInfo.packageName.startsWith("com.sahl.") ||
                it.activityInfo.packageName.startsWith("com.aly.sahl") }
        val apps = (discovered + legacy).filter { it.activityInfo.packageName != packageName }
            .distinctBy { it.activityInfo.packageName }
            .sortedWith(compareBy<android.content.pm.ResolveInfo> {
                it.activityInfo.metaData?.getInt("com.sahl.union.order", 1000) ?: 1000
            }.thenBy { it.loadLabel(pm).toString() })
        unionRow.removeAllViews()
        unionEmpty.visibility = if (apps.isEmpty()) View.VISIBLE else View.GONE
        val arabic = resources.configuration.locales[0].language == "ar"
        for (app in apps) {
            val info = app.activityInfo
            val labelId = info.metaData?.getInt("com.sahl.union.short_label", 0) ?: 0
            val label = if (labelId != 0) runCatching {
                val config = android.content.res.Configuration(resources.configuration)
                createPackageContext(info.packageName, 0).createConfigurationContext(config).getString(labelId)
            }.getOrNull() else null
            val fallback = app.loadLabel(pm).toString()
                .replace(Regex("^(Sahl[ -]*|سهل[ -]*)", RegexOption.IGNORE_CASE), "").trim()
            val key = info.packageName.substringAfterLast('.').removePrefix("sahl")
            val known = when (key.lowercase(java.util.Locale.ROOT)) {
                "home" -> if (arabic) "الرئيسية" else "Home"
                "phone", "dialer" -> if (arabic) "الهاتف" else "Phone"
                "contacts" -> if (arabic) "الجهات" else "Contacts"
                "messages", "sms" -> if (arabic) "الرسائل" else "Messages"
                "camera" -> if (arabic) "الكاميرا" else "Camera"
                "gallery" -> if (arabic) "المعرض" else "Gallery"
                "adhan", "azhan" -> if (arabic) "الأذان" else "Adhan"
                "tasks" -> if (arabic) "المهام" else "Tasks"
                "voice" -> if (arabic) "الصوت" else "Voice"
                else -> fallback.ifBlank { app.loadLabel(pm).toString() }
            }
            val name = label?.takeIf { it.isNotBlank() } ?: known
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                val pad = SahlUi.dp(this@MainActivity, 12)
                setPadding(pad, pad, pad, pad)
                minimumWidth = SahlUi.dp(this@MainActivity, 88)
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0xFF0E4D3B.toInt())
                    cornerRadius = SahlUi.dp(this@MainActivity, 14).toFloat()
                    setStroke(SahlUi.dp(this@MainActivity, 1), 0xFFD4A359.toInt())
                }
                isFocusable = true
                addView(ImageView(this@MainActivity).apply {
                    setImageDrawable(app.loadIcon(pm))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(SahlUi.dp(this@MainActivity, 40), SahlUi.dp(this@MainActivity, 40)))
                addView(SahlUi.text(this@MainActivity, name, 14f).apply {
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    setSingleLine(true)
                }, LinearLayout.LayoutParams(-2, -2))
                setOnClickListener {
                    try {
                        startActivity(Intent(Intent.ACTION_MAIN).setClassName(info.packageName, info.name))
                    } catch (_: ActivityNotFoundException) { show(R.string.union_open_failed) }
                    catch (_: SecurityException) { show(R.string.union_open_failed) }
                }
            }
            unionRow.addView(tile, LinearLayout.LayoutParams(-2, -2).apply {
                marginEnd = SahlUi.dp(this@MainActivity, 8)
            })
        }
    }

    private fun cardBackground() = SahlUi.cardShape(this, 18)

    private fun myVoiceCard(box: LinearLayout) {
        val gap = SahlUi.dp(this, 10)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleBlock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = getString(R.string.my_voice_only)
            textSize = 16.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SahlUi.ink(this@MainActivity))
            textDirection = View.TEXT_DIRECTION_LOCALE
        })
        titleRow.addView(
            SahlUi.badge(this, getString(R.string.voiceprint_badge), 0x28D4A359, SahlUi.GOLD, 0x4DD4A359),
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = SahlUi.dp(this@MainActivity, 8) }
        )
        titleBlock.addView(titleRow)
        titleBlock.addView(TextView(this).apply {
            text = getString(R.string.my_voice_only_subtitle)
            textSize = 12.5f
            setTextColor(SahlUi.mutedInk(this@MainActivity))
            textDirection = View.TEXT_DIRECTION_LOCALE
            setPadding(0, SahlUi.dp(this@MainActivity, 2), 0, 0)
        })
        myVoiceToggle = SahlToggleView(this).apply {
            contentDescription = getString(R.string.my_voice_only)
            setCheckedSilently(prefs.myVoiceOnly)
            setOnCheckedChangeListener { checked -> prefs.myVoiceOnly = checked }
        }
        header.addView(titleBlock, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = gap })
        header.addView(myVoiceToggle, LinearLayout.LayoutParams(SahlUi.dp(this, 48), SahlUi.dp(this, 28)))
        box.addView(header)

        val profileStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = SahlUi.subShape(this@MainActivity, 12)
            val pad = SahlUi.dp(this@MainActivity, 10)
            setPadding(pad, pad, pad, pad)
        }
        voiceProfileIcon = TextView(this).apply {
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = SahlUi.shape(0x2610B981, SahlUi.dpF(this@MainActivity, 8))
        }
        voiceProfileTitle = TextView(this).apply {
            textSize = 12.5f
            setTextColor(SahlUi.ink(this@MainActivity))
            textDirection = View.TEXT_DIRECTION_LOCALE
        }
        voiceProfileRecordBtn = SahlUi.button(this, "") { startVoiceEnrollment() }.apply {
            textSize = 12.5f
            minHeight = SahlUi.dp(this@MainActivity, 36)
            minimumHeight = SahlUi.dp(this@MainActivity, 36)
            setPaddingRelative(SahlUi.dp(this@MainActivity, 10), 0, SahlUi.dp(this@MainActivity, 10), 0)
        }
        voiceProfileDeleteBtn = SahlUi.button(this, getString(R.string.delete_voice_sample)) {
            voiceProfile.delete(prefs)
            refreshVoiceProfileCard()
            show(R.string.voice_sample_deleted)
        }.apply {
            textSize = 12.5f
            minHeight = SahlUi.dp(this@MainActivity, 36)
            minimumHeight = SahlUi.dp(this@MainActivity, 36)
            setPaddingRelative(SahlUi.dp(this@MainActivity, 10), 0, SahlUi.dp(this@MainActivity, 10), 0)
        }
        profileStrip.addView(voiceProfileIcon, LinearLayout.LayoutParams(SahlUi.dp(this, 28), SahlUi.dp(this, 28)).apply { marginEnd = gap })
        profileStrip.addView(voiceProfileTitle, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = SahlUi.dp(this@MainActivity, 8) })
        profileStrip.addView(voiceProfileRecordBtn, LinearLayout.LayoutParams(-2, -2))
        profileStrip.addView(voiceProfileDeleteBtn, LinearLayout.LayoutParams(-2, -2).apply { marginStart = SahlUi.dp(this@MainActivity, 6) })
        box.addView(profileStrip, LinearLayout.LayoutParams(-1, -2).apply { topMargin = SahlUi.dp(this@MainActivity, 12) })
        refreshVoiceProfileCard()
    }

    private fun refreshVoiceProfileCard() {
        if (!::voiceProfileTitle.isInitialized) return
        myVoiceToggle.setCheckedSilently(prefs.myVoiceOnly)
        val enrolled = voiceProfile.hasProfile()
        if (enrolled) {
            val sec = prefs.voiceProfileDurationSec.coerceAtLeast(2)
            voiceProfileIcon.text = "✓"
            voiceProfileIcon.setTextColor(SahlUi.EMERALD_BRIGHT)
            voiceProfileIcon.background = SahlUi.shape(0x2610B981, SahlUi.dpF(this, 8))
            voiceProfileTitle.text = getString(R.string.voice_profile_active, sec)
            voiceProfileRecordBtn.text = getString(R.string.rerecord_voice_sample)
            voiceProfileDeleteBtn.visibility = View.VISIBLE
        } else {
            voiceProfileIcon.text = "🎙"
            voiceProfileIcon.setTextColor(SahlUi.GOLD)
            voiceProfileIcon.background = SahlUi.shape(0x26D4A359, SahlUi.dpF(this, 8))
            voiceProfileTitle.text = getString(R.string.voice_profile_missing)
            voiceProfileRecordBtn.text = getString(R.string.record_voice_sample)
            voiceProfileDeleteBtn.visibility = View.GONE
        }
    }

    private fun startVoiceEnrollment() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), VOICE_SAMPLE_PERMISSION)
            return
        }
        showVoiceEnrollmentDialog()
    }

    private fun showVoiceEnrollmentDialog() {
        enrollDialog?.dismiss()
        val dialog = Dialog(this)
        enrollDialog = dialog
        val sheet = SahlUi.column(this).apply {
            background = cardBackground()
            layoutDirection = resources.configuration.layoutDirection
            val pad = SahlUi.dp(this@MainActivity, 18)
            setPadding(pad, pad, pad, pad)
        }
        sheet.addView(TextView(this).apply {
            text = getString(R.string.voice_sample_title)
            textSize = 19f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SahlUi.ink(this@MainActivity))
            textDirection = View.TEXT_DIRECTION_LOCALE
        })
        sheet.addView(SahlUi.text(this, getString(R.string.voice_sample_prompt), 14f).apply {
            setTextColor(SahlUi.mutedInk(this@MainActivity))
            setPadding(0, SahlUi.dp(this@MainActivity, 8), 0, SahlUi.dp(this@MainActivity, 10))
        })
        val equalizer = EqualizerView(this)
        sheet.addView(equalizer, LinearLayout.LayoutParams(-1, SahlUi.dp(this, 40)).apply {
            bottomMargin = SahlUi.dp(this@MainActivity, 8)
        })
        val statusLabel = SahlUi.text(this, getString(R.string.voice_sample_ready_hint), 13.5f).apply {
            gravity = Gravity.CENTER
            setTextColor(SahlUi.ink(this@MainActivity))
        }
        sheet.addView(statusLabel)

        var recordingSample = false
        var startedAt = 0L
        val actionBtn = SahlUi.primaryButton(this, getString(R.string.start_recording)) {}
        val cancelBtn = SahlUi.button(this, getString(R.string.cancel)) { dialog.dismiss() }

        fun stopAndSaveSample() {
            if (!recordingSample) return
            recordingSample = false
            enrollHandler.removeCallbacksAndMessages(null)
            equalizer.setActive(false)
            val elapsedSec = ((android.os.SystemClock.elapsedRealtime() - startedAt) / 1000L).toInt()
            val file = runCatching { enrollRecorder?.stop() }.getOrNull()
            enrollRecorder = null
            if (file == null || elapsedSec < 2) {
                file?.delete()
                statusLabel.text = getString(R.string.voice_sample_too_short)
                actionBtn.text = getString(R.string.start_recording)
                return
            }
            if (voiceProfile.saveFrom(file, elapsedSec, prefs)) {
                prefs.myVoiceOnly = true
                refreshVoiceProfileCard()
                show(R.string.voice_sample_saved)
                dialog.dismiss()
            } else {
                statusLabel.text = getString(R.string.record_error)
                actionBtn.text = getString(R.string.start_recording)
            }
        }

        val ticker = object : Runnable {
            override fun run() {
                if (!recordingSample) return
                val elapsedSec = ((android.os.SystemClock.elapsedRealtime() - startedAt) / 1000L).toInt()
                statusLabel.text = getString(R.string.voice_sample_recording, elapsedSec.coerceAtMost(8))
                val amp = ((kotlin.math.sqrt((enrollRecorder?.amplitude() ?: 0) / 32767.0)) * 100).toInt()
                equalizer.setLevel(amp)
                if (elapsedSec >= 8) {
                    stopAndSaveSample()
                } else {
                    enrollHandler.postDelayed(this, 100)
                }
            }
        }

        actionBtn.setOnClickListener {
            if (!recordingSample) {
                val helper = AudioRecorderHelper(this)
                enrollRecorder = helper
                try {
                    helper.start(useBeamforming = true)
                    recordingSample = true
                    startedAt = android.os.SystemClock.elapsedRealtime()
                    equalizer.setActive(true)
                    actionBtn.text = getString(R.string.stop_and_save)
                    enrollHandler.post(ticker)
                } catch (_: Exception) {
                    helper.cancel()
                    enrollRecorder = null
                    statusLabel.text = getString(R.string.record_error)
                }
            } else {
                stopAndSaveSample()
            }
        }

        sheet.addView(actionBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = SahlUi.dp(this@MainActivity, 10) })
        sheet.addView(cancelBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = SahlUi.dp(this@MainActivity, 8) })

        dialog.setOnDismissListener {
            recordingSample = false
            enrollHandler.removeCallbacksAndMessages(null)
            enrollRecorder?.cancel()
            enrollRecorder = null
            if (enrollDialog === dialog) enrollDialog = null
        }
        dialog.setContentView(sheet)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(-1, -2)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == VOICE_SAMPLE_PERMISSION && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            showVoiceEnrollmentDialog()
        }
    }

    private fun updatesCard(box: LinearLayout) {
        val gap = SahlUi.dp(this, 8)
        box.addView(SahlUi.text(this, getString(R.string.update_current_version, BuildConfig.VERSION_NAME)))
        updateStatus = SahlUi.text(this, "", 13f).apply {
            setTextColor(SahlUi.mutedInk(this@MainActivity))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        box.addView(updateStatus)
        checkUpdates = SahlUi.button(this, getString(R.string.update_check)) { checkForUpdates(manual = true) }
        box.addView(checkUpdates, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap / 2; bottomMargin = gap })
        updateAction = SahlUi.primaryButton(this, "") {
            if (downloadedUpdate) installUpdate()
            else availableUpdate?.let(::showUpdateSheet)
        }
        box.addView(updateAction, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = gap })
        refreshUpdateAction()
        box.addView(SahlUi.divider(this))
        val autoLabel = getString(if (prefs.automaticUpdateChecks) R.string.update_automatic_on else R.string.update_automatic_off)
        val (autoRow, _) = SahlUi.switchRow(this, autoLabel, null, prefs.automaticUpdateChecks) { checked ->
            prefs.automaticUpdateChecks = checked
        }
        box.addView(autoRow)
    }

    private fun refreshUpdateAction() {
        val release = availableUpdate
        updateAction.visibility = if (downloadedUpdate || release != null) View.VISIBLE else View.GONE
        updateAction.text = when {
            downloadedUpdate -> getString(R.string.update_install_downloaded)
            release != null -> getString(R.string.update_available, release.tag)
            else -> ""
        }
    }

    private fun checkForUpdates(manual: Boolean) {
        checkUpdates.isEnabled = false
        updateAction.isEnabled = false
        prefs.lastUpdateCheck = System.currentTimeMillis()
        if (manual) updateStatus.setText(R.string.update_checking)
        updateExecutor.execute {
            val response = runCatching { updater.latestRelease() }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                checkUpdates.isEnabled = true
                updateAction.isEnabled = true
                response.fold({ release ->
                    val newer = release?.takeIf { isNewerVersion(it.tag, BuildConfig.VERSION_NAME) }
                    availableUpdate = newer?.takeIf { it.apkUrl != null }
                    when {
                        newer == null && manual -> updateStatus.setText(R.string.update_up_to_date)
                        newer != null && availableUpdate == null && manual -> updateStatus.setText(R.string.update_no_apk)
                        else -> updateStatus.text = ""
                    }
                    if (manual && resumed && !downloadedUpdate) availableUpdate?.let(::showUpdateSheet)
                }, {
                    if (manual) updateStatus.setText(R.string.update_check_failed)
                })
                refreshUpdateAction()
            }
        }
    }

    private fun showUpdateSheet(release: AppUpdater.Release) {
        val dialog = Dialog(this)
        val sheet = SahlUi.column(this).apply {
            background = cardBackground()
            layoutDirection = resources.configuration.layoutDirection
        }
        sheet.addView(SahlUi.text(this, getString(R.string.update_available, release.tag), 20f))
        sheet.addView(SahlUi.button(this, getString(R.string.update_download_install)) {
            dialog.dismiss()
            downloadUpdate(release)
        })
        sheet.addView(SahlUi.button(this, getString(R.string.cancel)) { dialog.dismiss() })
        dialog.setContentView(sheet)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(-1, -2)
        }
    }

    private fun downloadUpdate(release: AppUpdater.Release) {
        checkUpdates.isEnabled = false
        updateAction.isEnabled = false
        updateStatus.setText(R.string.update_downloading)
        updateExecutor.execute {
            val result = runCatching {
                updater.download(release) { progress ->
                    if (progress != null) runOnUiThread {
                        if (!isDestroyed && !isFinishing) {
                            val percent = NumberFormat.getPercentInstance(resources.configuration.locales[0])
                            updateStatus.text = getString(R.string.update_download_progress, percent.format(progress / 100.0))
                        }
                    }
                }
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                checkUpdates.isEnabled = true
                updateAction.isEnabled = true
                downloadedUpdate = result.isSuccess
                refreshUpdateAction()
                updateStatus.setText(if (downloadedUpdate) R.string.update_download_ready else R.string.update_download_failed)
                if (downloadedUpdate && resumed) installUpdate()
            }
        }
    }

    private fun installUpdate() {
        try {
            if (updater.canInstall()) {
                updater.install()
            } else {
                updateStatus.setText(R.string.update_allow_install)
                waitingForInstallPermission = true
                startActivityForResult(updater.installSettingsIntent(), UPDATE_INSTALL_PERMISSION)
            }
        } catch (_: Exception) {
            waitingForInstallPermission = false
            downloadedUpdate = AppUpdater.updateApk(this).isFile
            refreshUpdateAction()
            updateStatus.setText(R.string.update_install_failed)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == UPDATE_INSTALL_PERMISSION && waitingForInstallPermission) {
            waitingForInstallPermission = false
            if (updater.canInstall()) installUpdate()
        } else if (requestCode == OBSIDIAN_FOLDER_PICK_REQUEST && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            if (BmeObsidianExporter.persistFolderUri(this, prefs, uri)) {
                bmeFolderStatusRef?.text = getString(R.string.bme_folder_connected, prefs.obsidianFolderLabel)
                bmeSaveButtonRef?.text = getString(R.string.bme_save_obsidian)
                val pending = pendingBmeExport
                pendingBmeExport = null
                if (pending != null) {
                    val saved = BmeObsidianExporter.saveToObsidianFolder(this, prefs, pending.first, pending.second)
                    saved.fold(
                        { name -> show(getString(R.string.bme_saved_toast, name)) },
                        { show(R.string.bme_save_failed) }
                    )
                }
            } else {
                pendingBmeExport = null
                show(R.string.bme_save_failed)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("downloaded_update", downloadedUpdate)
        outState.putBoolean("waiting_for_install_permission", waitingForInstallPermission)
        super.onSaveInstanceState(outState)
    }

    private fun geminiUsageCard(box: LinearLayout) {
        val gap = SahlUi.dp(this, 8)
        usageModel = SahlUi.text(this, "", 16f).apply { textDirection = View.TEXT_DIRECTION_LTR }
        usageStatus = SahlUi.text(this, "", 14f).apply {
            gravity = Gravity.CENTER
            setPadding(gap, gap / 2, gap, gap / 2)
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(usageModel, LinearLayout.LayoutParams(0, -2, 1f))
            addView(usageStatus, LinearLayout.LayoutParams(-2, -2).apply { marginStart = gap })
        }
        box.addView(header)
        usageProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressBackgroundTintList = ColorStateList.valueOf(
                if (SahlUi.dark(this@MainActivity)) 0xFF345048.toInt() else 0xFFDDE9E4.toInt()
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        box.addView(usageProgress, LinearLayout.LayoutParams(-1, SahlUi.dp(this, 8)).apply {
            topMargin = gap
            bottomMargin = gap
        })
        usageRequests = SahlUi.text(this, "", 14f)
        usageTokens = SahlUi.text(this, "", 14f)
        usageCountdown = SahlUi.text(this, "", 14f)
        val metadata = LinearLayout(this).apply {
            listOf(usageRequests, usageTokens, usageCountdown).forEach { label ->
                addView(label, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = gap / 2 })
            }
        }
        box.addView(metadata)
        box.addView(SahlUi.text(this, getString(R.string.gemini_usage_local), 13f))

        val actions = LinearLayout(this)
        fun action(label: Int, click: () -> Unit) {
            val button = SahlUi.button(this, getString(label), click).apply {
                minWidth = 0
                minimumWidth = 0
                setPadding(gap / 2, paddingTop, gap / 2, paddingBottom)
                textSize = 14f
            }
            actions.addView(button, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = gap / 2 })
        }
        action(R.string.gemini_edit_limit) { editGeminiLimit(prefs.model) }
        action(R.string.reset_counter) {
            geminiUsage.reset(prefs.model)
            refreshGeminiUsage()
        }
        action(R.string.ai_studio_limits) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/rate-limit")))
            } catch (_: ActivityNotFoundException) {
                show(R.string.browser_unavailable)
            }
        }
        box.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap })
    }

    private fun refreshGeminiUsage(): Long {
        val model = prefs.model
        val stats = geminiUsage.usage(model)
        val locale = resources.configuration.locales[0]
        val numbers = NumberFormat.getIntegerInstance(locale)
        usageModel.text = model
        val requests = numbers.format(stats.requestsToday)
        val requestCount = stats.dailyLimit?.let {
            getString(R.string.gemini_usage_fraction, requests, numbers.format(it))
        } ?: requests
        usageRequests.text = getString(R.string.gemini_requests_today, requestCount)
        val fraction = stats.usedFraction
        val left = stats.remainingRequests
        usageStatus.visibility = if (left == null) View.GONE else View.VISIBLE
        usageProgress.visibility = if (fraction == null) View.GONE else View.VISIBLE
        if (left != null && fraction != null) {
            val accent = when {
                fraction >= 0.95 -> 0xFFE87770.toInt()
                fraction >= 0.75 -> SahlUi.GOLD
                else -> SahlUi.EMERALD
            }
            usageStatus.text = if (left == 0L) getString(R.string.gemini_limit_reached)
                else getString(R.string.gemini_requests_left, numbers.format(left))
            usageStatus.setTextColor(0xFF102019.toInt())
            usageStatus.background = SahlUi.shape(accent, 1000f)
            usageProgress.progressTintList = ColorStateList.valueOf(accent)
            usageProgress.progress = (fraction * usageProgress.max).toInt()
        }
        val tokens = if (stats.tokensToday < 1_000) numbers.format(stats.tokensToday) else {
            CompactDecimalFormat.getInstance(locale, CompactDecimalFormat.CompactStyle.SHORT).apply {
                maximumFractionDigits = 1
            }.format(stats.tokensToday)
        }
        usageTokens.text = getString(R.string.gemini_tokens_today, tokens)
        val remaining = GeminiUsageTracker.nextResetCountdown(Instant.now()).toMillis()
        val minutes = (remaining + 59_999) / 60_000
        usageCountdown.text = getString(R.string.gemini_reset_countdown, numbers.format(minutes / 60), numbers.format(minutes % 60))
        return remaining
    }

    private fun editGeminiLimit(model: String) {
        val dialog = Dialog(this)
        val sheet = SahlUi.column(this).apply { background = cardBackground() }
        sheet.addView(SahlUi.text(this, getString(R.string.gemini_edit_limit), 20f))
        sheet.addView(SahlUi.text(this, model, 14f).apply { textDirection = View.TEXT_DIRECTION_LTR })
        val input = EditText(this).apply {
            hint = getString(R.string.gemini_daily_limit_hint)
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            setText(geminiUsage.usage(model).dailyLimit?.toString().orEmpty())
            setTextColor(SahlUi.ink(this@MainActivity))
            selectAll()
        }
        sheet.addView(input)
        sheet.addView(SahlUi.button(this, getString(R.string.save)) {
            val limit = input.text.toString().toIntOrNull()
            if (limit == null || limit < 0) {
                input.error = getString(R.string.gemini_invalid_limit)
            } else {
                geminiUsage.setCustomDailyLimit(model, limit)
                refreshGeminiUsage()
                dialog.dismiss()
            }
        })
        sheet.addView(SahlUi.button(this, getString(R.string.gemini_automatic_limit)) {
            geminiUsage.setCustomDailyLimit(model, null)
            refreshGeminiUsage()
            dialog.dismiss()
        })
        sheet.addView(SahlUi.button(this, getString(R.string.cancel)) { dialog.dismiss() })
        dialog.setContentView(sheet)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(-1, -2)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    private fun keyInput(label: Int) = SahlUi.inputField(this, getString(label), isPassword = true).apply {
        contentDescription = hint
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    }

    private fun groqSettings(box: LinearLayout) {
        val gap = SahlUi.dp(this, 8)
        groqStatus = SahlUi.text(this, "", 13.5f).apply { setTextColor(SahlUi.mutedInk(this@MainActivity)) }
        box.addView(groqStatus)
        val input = keyInput(R.string.groq_key)
        box.addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap / 2; bottomMargin = gap })
        val keyActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        keyActions.addView(SahlUi.primaryButton(this, getString(R.string.save)) {
            secureAction { prefs.saveGroqKey(input.text.toString()); input.text.clear(); show(R.string.key_saved) }
            refreshGroqSettings()
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = gap })
        keyActions.addView(SahlUi.button(this, getString(R.string.clear)) {
            secureAction { prefs.clearGroqKey(); input.text.clear(); show(R.string.key_cleared) }
            refreshGroqSettings()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(keyActions, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = gap })
        val model = SahlUi.inputField(this, getString(R.string.custom_model)).apply {
            contentDescription = getString(R.string.model)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(prefs.groqModel)
        }
        box.addView(SahlUi.text(this, getString(R.string.model), 13.5f).apply { setTextColor(SahlUi.mutedInk(this@MainActivity)) })
        val modelRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        modelRow.addView(model, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = gap })
        modelRow.addView(SahlUi.button(this, getString(R.string.save_model)) {
            val value = model.text.toString().trim()
            if (value.matches(Regex("[A-Za-z0-9._-]{1,100}")) && value !in listOf(".", "..")) {
                prefs.groqModel = value
                show(R.string.status_ready)
            } else show(R.string.invalid_model)
        })
        box.addView(modelRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = gap })
        val testGroq = SahlUi.button(this, getString(R.string.test_groq)) {}
        testGroq.setOnClickListener {
            testGroq.isEnabled = false
            show(R.string.testing_connection)
            val savedModel = prefs.groqModel
            executor.execute {
                val response = runCatching { GroqVoiceClient().testConnection(prefs.groqKey(), savedModel) }
                runOnUiThread {
                    if (!isDestroyed) {
                        testGroq.isEnabled = true
                        show(response.exceptionOrNull()?.let(SahlUi::error) ?: R.string.connection_ok)
                    }
                }
            }
        }
        box.addView(testGroq, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = gap })
        box.addView(SahlUi.text(this, getString(R.string.provider_mode), 14f))
        providers = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(providers, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap / 2; bottomMargin = gap / 2 })
        box.addView(SahlUi.text(this, getString(R.string.groq_mode_details), 12.5f).apply {
            setTextColor(SahlUi.mutedInk(this@MainActivity))
        })
        refreshGroqSettings()
    }

    private fun refreshGroqSettings() {
        val status = runCatching { if (prefs.groqKey().isBlank()) R.string.groq_key_missing else R.string.key_present }
        groqStatus.setText(status.getOrDefault(R.string.storage_error))
        providers.removeAllViews()
        choices(providers, ProviderMode.entries.map { getString(it.label) }, prefs.providerMode.ordinal) {
            prefs.providerMode = ProviderMode.entries[it]
        }
    }

    private fun glossarySettings(box: LinearLayout) {
        val input = SahlUi.inputField(this, getString(R.string.glossary_hint), multiline = true, minLinesCount = 3).apply {
            filters = arrayOf(InputFilter.LengthFilter(4_000))
            setText(prefs.glossary)
        }
        box.addView(input, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(this@MainActivity, 8) })
        box.addView(SahlUi.primaryButton(this, getString(R.string.save_glossary)) {
            prefs.glossary = input.text.toString().trim()
            show(R.string.glossary_saved)
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun loadHistory(edit: () -> Unit = {}) {
        historyExecutor.execute {
            val entries = runCatching { edit(); history.recent() }
            runOnUiThread {
                if (!isDestroyed) entries.fold(::renderHistory) { show(R.string.history_error) }
            }
        }
    }

    private fun renderHistory(entries: List<DictationHistory.Entry>) {
        historyList.removeAllViews()
        clearHistory.visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
        if (entries.isEmpty()) historyList.addView(SahlUi.text(this, getString(R.string.no_dictations)))
        val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, resources.configuration.locales[0])
        entries.forEach { entry ->
            val itemCard = SahlUi.column(this).apply {
                background = SahlUi.subShape(this@MainActivity, 12)
                val p = SahlUi.dp(this@MainActivity, 12)
                setPadding(p, SahlUi.dp(this@MainActivity, 10), p, SahlUi.dp(this@MainActivity, 10))
            }
            itemCard.addView(SahlUi.text(this, entry.text, 14.5f).apply {
                textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            })
            val footer = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            footer.addView(SahlUi.text(this, getString(R.string.history_entry_details,
                date.format(Date(entry.timestampMs)), getString(entry.mode.label), getString(entry.provider.label)), 12f).apply {
                setTextColor(SahlUi.mutedInk(this@MainActivity))
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = SahlUi.dp(this@MainActivity, 8) })
            footer.addView(SahlUi.icon(this, R.drawable.ic_bme_note, R.string.bme_export_action) {
                showBmeFieldNoteSheet(entry.text, entry.timestampMs)
            }.apply {
                minimumWidth = SahlUi.dp(this@MainActivity, 36)
                minimumHeight = SahlUi.dp(this@MainActivity, 36)
                setPadding(SahlUi.dp(this@MainActivity, 8), SahlUi.dp(this@MainActivity, 8), SahlUi.dp(this@MainActivity, 8), SahlUi.dp(this@MainActivity, 8))
            }, LinearLayout.LayoutParams(SahlUi.dp(this@MainActivity, 36), SahlUi.dp(this@MainActivity, 36)).apply { marginEnd = SahlUi.dp(this@MainActivity, 6) })
            footer.addView(SahlUi.icon(this, R.drawable.ic_copy, R.string.copy_dictation) {
                val clip = ClipData.newPlainText(getString(R.string.recent_dictations), entry.text)
                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, R.string.dictation_copied, Toast.LENGTH_SHORT).show()
            }.apply {
                minimumWidth = SahlUi.dp(this@MainActivity, 36)
                minimumHeight = SahlUi.dp(this@MainActivity, 36)
                setPadding(SahlUi.dp(this@MainActivity, 8), SahlUi.dp(this@MainActivity, 8), SahlUi.dp(this@MainActivity, 8), SahlUi.dp(this@MainActivity, 8))
            }, LinearLayout.LayoutParams(SahlUi.dp(this@MainActivity, 36), SahlUi.dp(this@MainActivity, 36)))
            footer.addView(SahlUi.icon(this, R.drawable.ic_delete, R.string.delete_dictation) {
                loadHistory { history.delete(entry.id) }
            }.apply {
                minimumWidth = SahlUi.dp(this@MainActivity, 36)
                minimumHeight = SahlUi.dp(this@MainActivity, 36)
                setPadding(SahlUi.dp(this@MainActivity, 8), SahlUi.dp(this@MainActivity, 8), SahlUi.dp(this@MainActivity, 8), SahlUi.dp(this@MainActivity, 8))
            }, LinearLayout.LayoutParams(SahlUi.dp(this@MainActivity, 36), SahlUi.dp(this@MainActivity, 36)).apply { marginStart = SahlUi.dp(this@MainActivity, 6) })
            itemCard.addView(footer, LinearLayout.LayoutParams(-1, -2).apply { topMargin = SahlUi.dp(this@MainActivity, 6) })
            historyList.addView(itemCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(this@MainActivity, 8) })
        }
    }

    private fun confirmClearHistory() {
        val dialog = Dialog(this)
        val sheet = SahlUi.column(this).apply { background = cardBackground() }
        sheet.addView(SahlUi.text(this, getString(R.string.clear_all_dictations), 20f))
        sheet.addView(SahlUi.text(this, getString(R.string.clear_dictations_confirmation)))
        sheet.addView(SahlUi.button(this, getString(R.string.clear_all_dictations)) {
            dialog.dismiss()
            loadHistory { history.clear() }
        })
        sheet.addView(SahlUi.button(this, getString(R.string.cancel)) { dialog.dismiss() })
        dialog.setContentView(sheet)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(-1, -2)
        }
        dialog.show()
    }

    private fun choices(box: LinearLayout, labels: List<String>, selected: Int, onChange: (Int) -> Unit) {
        box.addView(SahlUi.optionList(this, labels, selected, onChange), LinearLayout.LayoutParams(-1, -2))
    }
    private fun secureAction(block: () -> Unit) { try { block() } catch (_: Exception) { show(R.string.storage_error) } }
    private fun show(id: Int) = show(getString(id))

    private fun show(message: String) {
        result.text = message
        result.visibility = if (message.isBlank()) View.GONE else View.VISIBLE
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
    private fun refreshKeyStatus() {
        keyStatus.setText(runCatching { if (prefs.apiKey().isBlank()) R.string.key_missing else R.string.key_present }.getOrDefault(R.string.storage_error))
    }
    override fun onResume() {
        super.onResume()
        resumed = true
        fun status(label: Int, ready: Boolean) = getString(R.string.check_item,getString(label),getString(if (ready) R.string.status_ready else R.string.status_needed))
        val hasMic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val manager = getSystemService(InputMethodManager::class.java)
        val hasImeEnabled = manager.enabledInputMethodList.any { it.packageName == packageName }
        val hasImeActive = Settings.Secure.getString(contentResolver,Settings.Secure.DEFAULT_INPUT_METHOD)?.let {
            android.content.ComponentName.unflattenFromString(it)?.packageName == packageName
        } == true
        microphone.text = status(R.string.microphone, hasMic)
        enabled.text = status(R.string.enable_keyboard, hasImeEnabled)
        active.text = status(R.string.switch_keyboard, hasImeActive)
        val allReady = hasMic && hasImeEnabled && hasImeActive && runCatching { prefs.hasDictationKey() }.getOrDefault(false)
        headerBadge.text = if (allReady) "● ${getString(R.string.status_ready)}" else getString(R.string.status_needed)
        headerBadge.setTextColor(if (allReady) SahlUi.EMERALD_BRIGHT else SahlUi.GOLD)
        headerBadge.background = SahlUi.pillShape(
            if (allReady) 0x2610B981 else 0x26D4A359,
            if (allReady) 0x4D10B981 else 0x4DD4A359,
            SahlUi.dp(this, 1).coerceAtLeast(1)
        )
        refreshVoiceProfileCard()
        refreshKeyStatus()
        refreshUnion()
        usageTick.run()
        loadHistory()
    }
    override fun onPause() {
        resumed = false
        usageCountdown.removeCallbacks(usageTick)
        super.onPause()
    }
    override fun onDestroy() {
        enrollHandler.removeCallbacksAndMessages(null)
        enrollRecorder?.cancel()
        enrollDialog?.dismiss()
        if (Build.VERSION.SDK_INT >= 33) back?.let { Back33.unregister(this,it) }
        updateExecutor.shutdownNow()
        executor.shutdownNow(); historyExecutor.shutdown(); super.onDestroy()
    }

    private fun showBmeFieldNoteSheet(transcript: String, timestampMs: Long) {
        val dialog = Dialog(this)
        val gap = SahlUi.dp(this, 8)
        val sheet = SahlUi.column(this).apply {
            background = cardBackground()
            layoutDirection = resources.configuration.layoutDirection
            val pad = SahlUi.dp(this@MainActivity, 16)
            setPadding(pad, pad, pad, pad)
        }
        sheet.addView(TextView(this).apply {
            text = getString(R.string.bme_sheet_title)
            textSize = 18f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SahlUi.ink(this@MainActivity))
            textDirection = View.TEXT_DIRECTION_LOCALE
        })
        sheet.addView(SahlUi.text(this, transcript.take(180) + if (transcript.length > 180) "…" else "", 12.5f).apply {
            setTextColor(SahlUi.mutedInk(this@MainActivity))
            maxLines = 2
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        })

        // Analyzer / Vendor quick chips
        var selectedAnalyzer = BmeAnalyzers.find(prefs.bmeLastEquipment)
        var selectedType = BmeNoteType.fromStored(prefs.bmeLastNoteType)

        sheet.addView(SahlUi.sectionLabel(this, getString(R.string.bme_analyzer_label)))
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chipViews = mutableListOf<TextView>()
        fun refreshChipStyles() {
            chipViews.forEachIndexed { idx, chip ->
                val active = BmeAnalyzers.all[idx].displayName == selectedAnalyzer.displayName
                chip.setTextColor(if (active) Color.WHITE else SahlUi.ink(this@MainActivity))
                chip.background = if (active) {
                    SahlUi.pillShape(SahlUi.EMERALD)
                } else {
                    SahlUi.pillShape(SahlUi.subSurface(this@MainActivity), SahlUi.border(this@MainActivity), SahlUi.dp(this@MainActivity, 1).coerceAtLeast(1))
                }
            }
        }
        BmeAnalyzers.all.forEach { analyzer ->
            val chip = TextView(this).apply {
                text = analyzer.displayName
                textSize = 12.5f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setPaddingRelative(SahlUi.dp(this@MainActivity, 12), SahlUi.dp(this@MainActivity, 7), SahlUi.dp(this@MainActivity, 12), SahlUi.dp(this@MainActivity, 7))
                setOnClickListener {
                    selectedAnalyzer = analyzer
                    prefs.bmeLastEquipment = analyzer.displayName
                    refreshChipStyles()
                }
            }
            chipViews.add(chip)
            chipRow.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = SahlUi.dp(this@MainActivity, 6) })
        }
        refreshChipStyles()
        sheet.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipRow)
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = gap })

        // Note type segmented control
        sheet.addView(SahlUi.sectionLabel(this, getString(R.string.bme_note_type_label)))
        val noteTypes = BmeNoteType.entries
        sheet.addView(
            SahlUi.segmentedControl(
                this,
                listOf(getString(R.string.bme_type_breakdown), getString(R.string.bme_type_pm), getString(R.string.bme_type_quick)),
                noteTypes.indexOf(selectedType).coerceAtLeast(0)
            ) { idx ->
                selectedType = noteTypes[idx]
                prefs.bmeLastNoteType = selectedType.name
            },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = gap }
        )

        // Optional compact fields
        val siteInput = SahlUi.inputField(this, getString(R.string.bme_site_hint)).apply {
            setText(prefs.bmeLastSite)
        }
        val serialInput = SahlUi.inputField(this, getString(R.string.bme_serial_hint))
        val errorInput = SahlUi.inputField(this, getString(R.string.bme_error_code_hint))
        sheet.addView(siteInput, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(this@MainActivity, 6) })
        val pairRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pairRow.addView(serialInput, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = SahlUi.dp(this@MainActivity, 6) })
        pairRow.addView(errorInput, LinearLayout.LayoutParams(0, -2, 1f))
        sheet.addView(pairRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = gap })

        fun buildPayload(): Pair<String, String> {
            val site = siteInput.text.toString().trim()
            prefs.bmeLastSite = site
            prefs.bmeLastEquipment = selectedAnalyzer.displayName
            prefs.bmeLastNoteType = selectedType.name
            val input = BmeFieldNoteInput(
                transcript = transcript,
                noteType = selectedType,
                equipment = selectedAnalyzer.displayName,
                vendor = selectedAnalyzer.vendor,
                site = site,
                serialNumber = serialInput.text.toString().trim(),
                errorCode = errorInput.text.toString().trim(),
                timestampMs = timestampMs
            )
            return BmeFieldNoteFormatter.buildFileName(input) to BmeFieldNoteFormatter.formatMarkdown(input)
        }

        // Folder status strip
        val folderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val folderLabel = SahlUi.text(
            this,
            if (BmeObsidianExporter.hasSavedFolder(prefs)) getString(R.string.bme_folder_connected, prefs.obsidianFolderLabel)
            else getString(R.string.bme_folder_not_set),
            12f
        ).apply { setTextColor(SahlUi.mutedInk(this@MainActivity)) }
        val changeFolderBtn = SahlUi.button(this, getString(R.string.bme_change_folder)) {
            pendingBmeExport = null
            startActivityForResult(BmeObsidianExporter.pickFolderIntent(), OBSIDIAN_FOLDER_PICK_REQUEST)
        }.apply {
            textSize = 12f
            minHeight = SahlUi.dp(this@MainActivity, 32)
            minimumHeight = SahlUi.dp(this@MainActivity, 32)
        }
        folderRow.addView(folderLabel, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = gap })
        folderRow.addView(changeFolderBtn, LinearLayout.LayoutParams(-2, -2))
        sheet.addView(folderRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(this@MainActivity, 6) })

        // Primary Save to Obsidian button
        val saveBtn = SahlUi.primaryButton(
            this,
            getString(if (BmeObsidianExporter.hasSavedFolder(prefs)) R.string.bme_save_obsidian else R.string.bme_pick_and_save)
        ) {
            val (fileName, markdown) = buildPayload()
            if (!BmeObsidianExporter.hasSavedFolder(prefs)) {
                pendingBmeExport = fileName to markdown
                dialog.dismiss()
                startActivityForResult(BmeObsidianExporter.pickFolderIntent(), OBSIDIAN_FOLDER_PICK_REQUEST)
            } else {
                val res = BmeObsidianExporter.saveToObsidianFolder(this, prefs, fileName, markdown)
                res.fold(
                    { name ->
                        show(getString(R.string.bme_saved_toast, name))
                        dialog.dismiss()
                    },
                    { show(R.string.bme_save_failed) }
                )
            }
        }
        bmeFolderStatusRef = folderLabel
        bmeSaveButtonRef = saveBtn
        sheet.addView(saveBtn, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = gap })

        // Share .md + Copy MD fallback row
        val fallbackRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fallbackRow.addView(SahlUi.button(this, getString(R.string.bme_share_md)) {
            val (fileName, markdown) = buildPayload()
            if (BmeObsidianExporter.shareMarkdown(this, fileName, markdown)) {
                dialog.dismiss()
            } else {
                show(R.string.bme_share_failed)
            }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = gap })
        fallbackRow.addView(SahlUi.button(this, getString(R.string.bme_copy_md)) {
            val (_, markdown) = buildPayload()
            val clip = ClipData.newPlainText(getString(R.string.bme_sheet_title), markdown)
            getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            show(R.string.bme_md_copied)
            dialog.dismiss()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        sheet.addView(fallbackRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = SahlUi.dp(this@MainActivity, 6) })

        sheet.addView(SahlUi.button(this, getString(R.string.cancel)) { dialog.dismiss() }, LinearLayout.LayoutParams(-1, -2))

        val container = ScrollView(this).apply { addView(sheet) }
        dialog.setOnDismissListener {
            if (bmeFolderStatusRef === folderLabel) bmeFolderStatusRef = null
            if (bmeSaveButtonRef === saveBtn) bmeSaveButtonRef = null
        }
        dialog.setContentView(container)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(-1, -2)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    private companion object {
        const val UPDATE_CHECK_INTERVAL_MS = 12 * 60 * 60 * 1000L
        const val UPDATE_INSTALL_PERMISSION = 11
        const val VOICE_SAMPLE_PERMISSION = 12
        const val OBSIDIAN_FOLDER_PICK_REQUEST = 13
    }
}

@android.annotation.TargetApi(33)
private object Back33 {
    fun register(activity: Activity): Any = android.window.OnBackInvokedCallback { activity.finish() }.also {
        activity.onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,it)
    }
    fun unregister(activity: Activity, callback: Any) { activity.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback as android.window.OnBackInvokedCallback) }
}
