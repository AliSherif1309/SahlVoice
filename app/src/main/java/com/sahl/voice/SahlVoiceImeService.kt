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
    private val recorder by lazy { AudioRecorderHelper(this) }
    private val usage by lazy { GeminiUsageTracker(this) }
    private val geminiClient = GeminiVoiceClient()
    private val history by lazy { DictationHistory(File(noBackupFilesDir, DictationHistory.FILENAME)) }
    private class StreamCommitError : Exception()

    private var pendingTranscript: VoiceTranscript? = null
    private lateinit var prefs: SecurePrefs
    private lateinit var ui: Context
    private lateinit var stage: ImageButton
    private lateinit var cancel: ImageButton
    private lateinit var retry: Button
    private lateinit var status: TextView
    private lateinit var modelPill: Button
    private lateinit var timer: TextView
    private lateinit var level: ProgressBar
    private val modes = mutableListOf<Button>()
    private var mode = DictationMode.CHAT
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
    private var cached: File? = null
    private var started = 0L
    @Volatile private var generation = 0
    private var job: Future<*>? = null
    private var blocked = false
    private var deleting = false
    private val tick = object : Runnable {
        override fun run() {
            if (!recording) return
            val elapsed = (SystemClock.elapsedRealtime() - started) / 1000
            timer.text = String.format(ui.resources.configuration.locales[0], "%02d:%02d", elapsed / 60, elapsed % 60)
            level.progress = (sqrt(recorder.amplitude() / 32767.0) * 100).toInt()
            if (elapsed >= 120) {
                recording = false
                try { cached = recorder.stop(); awaitingSend = true; render(R.string.recording_limit) }
                catch (_: Exception) { recorder.cancel(); render(R.string.record_error) }
            } else handler.postDelayed(this,150)
        }
    }
    private val deleteRepeat = object : Runnable {
        override fun run() { if (deleting) { deleteOnce(); handler.postDelayed(this,70) } }
    }
    override fun onCreate() {
        super.onCreate(); prefs = SecurePrefs(this)
        cacheDir.listFiles()?.filter { it.name.startsWith("dictation-") && it.extension == "m4a" }?.forEach { it.delete() }
    }
    override fun onEvaluateFullscreenMode() = false
    override fun onCreateInputView(): View {
        ui = SahlUi.localized(this)
        mode = prefs.mode
        val panel = SahlUi.column(ui).apply { setBackgroundColor(SahlUi.surface(ui)); layoutDirection = ui.resources.configuration.layoutDirection }
        inputRoot?.keepScreenOn = false
        inputRoot = panel
        panel.keepScreenOn = recording
        val strip = LinearLayout(ui)
        modes.clear()
        DictationMode.entries.forEach { value ->
            val pill = SahlUi.button(ui,getStringFromUi(value.label)) { mode = value; updateModes() }
            modes.add(pill); strip.addView(pill, LinearLayout.LayoutParams(0,SahlUi.dp(ui,48),1f))
        }
        panel.addView(strip); updateModes()
        status = SahlUi.text(ui,getStringFromUi(R.string.idle)).apply { gravity = android.view.Gravity.CENTER; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val statusRow = LinearLayout(ui).apply { gravity = Gravity.CENTER_VERTICAL }
        statusRow.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        modelPill = Button(ui).apply {
            textSize = 13f
            isAllCaps = false
            minHeight = 0
            minimumHeight = 0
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
        statusRow.addView(modelPill, LinearLayout.LayoutParams(-2, -1))
        panel.addView(statusRow)
        val center = LinearLayout(ui).apply { gravity = android.view.Gravity.CENTER }
        stage = SahlUi.icon(ui,R.drawable.ic_mic,R.string.record) { if (recording) stopAndSend() else begin() }.apply { background = SahlUi.shape(SahlUi.EMERALD,1000f) }
        center.addView(stage,LinearLayout.LayoutParams(SahlUi.dp(ui,76),SahlUi.dp(ui,76)))
        cancel = SahlUi.icon(ui,R.drawable.ic_cancel,R.string.cancel) { resetSession(); render(R.string.idle) }
        center.addView(cancel,LinearLayout.LayoutParams(SahlUi.dp(ui,48),SahlUi.dp(ui,48)).apply { marginStart = SahlUi.dp(ui,16) })
        panel.addView(center)
        timer = SahlUi.text(ui, "").apply { gravity = android.view.Gravity.CENTER }; panel.addView(timer)
        level = ProgressBar(ui,null,android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progressTintList = android.content.res.ColorStateList.valueOf(SahlUi.GOLD); contentDescription = getStringFromUi(R.string.amplitude)
        }; panel.addView(level,LinearLayout.LayoutParams(-1,SahlUi.dp(ui,4)))
        retry = SahlUi.button(ui,getStringFromUi(R.string.retry)) { sendCached() }; panel.addView(retry)
        val utilities = LinearLayout(ui)
        fun utility(icon: Int, label: Int, action: () -> Unit): ImageButton {
            return SahlUi.icon(ui,icon,label,action).also { utilities.addView(it,LinearLayout.LayoutParams(0,SahlUi.dp(ui,48),1f)) }
        }
        utility(R.drawable.ic_globe,R.string.switch_keyboard) {
            val manager = getSystemService(InputMethodManager::class.java)
            @Suppress("DEPRECATION")
            val switched = if (Build.VERSION.SDK_INT >= 28) switchToNextInputMethod(false)
                else window.window?.attributes?.token?.let { manager.switchToNextInputMethod(it,false) } ?: false
            if (!switched) manager.showInputMethodPicker()
        }
        utility(R.drawable.ic_space,R.string.space) { currentInputConnection?.commitText(" ",1) }
        utility(R.drawable.ic_newline,R.string.newline) { currentInputConnection?.commitText("\n",1) }
        utility(R.drawable.ic_backspace,R.string.backspace) { deleteOnce() }.apply {
            setOnTouchListener { view,event ->
                when(event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { deleting = true; handler.postDelayed(deleteRepeat,400); true }
                    MotionEvent.ACTION_UP -> { stopDeleting(); view.performClick(); true }
                    MotionEvent.ACTION_CANCEL -> { stopDeleting(); true }
                    else -> true
                }
            }
        }
        panel.addView(utilities)
        panel.addView(SahlUi.button(ui,getStringFromUi(R.string.open_setup)) { openSetup() })
        // Only bottom/side system insets belong to an IME window, never the status bar.
        panel.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(SahlUi.dp(ui,16)+insets.systemWindowInsetLeft,SahlUi.dp(ui,12),SahlUi.dp(ui,16)+insets.systemWindowInsetRight,SahlUi.dp(ui,12)+insets.systemWindowInsetBottom)
            insets
        }
        render(if (blocked) R.string.password_blocked else R.string.idle)
        return panel
    }
    private fun getStringFromUi(id: Int) = ui.getString(id)
    private fun updateModes() {
        modes.forEachIndexed { i, button ->
            button.isSelected = i == mode.ordinal
            button.setTextColor(if (button.isSelected) 0xFF142A23.toInt() else SahlUi.ink(ui))
            button.backgroundTintList = android.content.res.ColorStateList.valueOf(
                if (button.isSelected) SahlUi.GOLD else if (SahlUi.dark(ui)) 0xFF203C32.toInt() else 0xFFE2F0EA.toInt())
            button.isEnabled = !recording && !busy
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
        val color = when {
            hydrogen -> SahlUi.GOLD
            SahlUi.dark(ui) -> 0xFF203C32.toInt()
            else -> 0xFFE2F0EA.toInt()
        }
        modelPill.background = SahlUi.shape(color, 1000f)
    }
    private fun render(message: Int) {
        if (!::stage.isInitialized) return
        status.setText(message)
        stage.isEnabled = !busy && !blocked
        stage.setImageResource(if (recording) R.drawable.ic_send else R.drawable.ic_mic)
        stage.contentDescription = getStringFromUi(if (recording) R.string.send else R.string.record)
        stage.imageTintList = android.content.res.ColorStateList.valueOf(if (recording) 0xFF142A23.toInt() else SahlUi.ink(ui))
        stage.background = SahlUi.shape(if (recording) SahlUi.GOLD else SahlUi.EMERALD,1000f)
        cancel.visibility = if (recording || cached != null || pendingTranscript != null || busy) View.VISIBLE else View.GONE
        retry.setText(if (awaitingSend) R.string.send_recording else R.string.retry)
        retry.visibility = if (!recording && !busy && (cached != null || pendingTranscript != null) && !blocked) View.VISIBLE else View.GONE
        level.visibility = if (recording) View.VISIBLE else View.INVISIBLE
        if (!recording) timer.text = ""
        updateModes()
        refreshModelPill()
    }
    private fun openSetup() { resetSession(); startActivity(Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    private fun begin() {
        if (blocked) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { render(R.string.permission_needed); openSetup(); return }
        try {
            if (!prefs.hasDictationKey()) { render(R.string.missing_key); openSetup(); return }
        } catch (_: Exception) { render(R.string.storage_error); openSetup(); return }
        resetSession()
        try {
            recorder.start()
            recording = true
            started = SystemClock.elapsedRealtime()
            render(R.string.listening)
            handler.post(tick)
        } catch (_: Exception) {
            recording = false
            recorder.cancel()
            render(R.string.record_error)
        }
    }
    private fun stopAndSend() {
        handler.removeCallbacks(tick)
        recording = false
        try { cached = recorder.stop(); sendCached() }
        catch (_: Exception) { recorder.cancel(); render(R.string.record_error) }
    }
    private fun sendCached() {
        if (busy || blocked) return
        val connection = currentInputConnection ?: run { render(R.string.commit_error); return }
        pendingTranscript?.let { insertTranscript(connection, it); return }
        val file = cached ?: return
        val token = ++generation
        val selectedMode = mode
        val providerMode = prefs.providerMode
        val geminiModel = prefs.model
        val groqModel = prefs.groqModel
        val glossary = prefs.glossary
        val audio = try { file.readBytes() } catch (_: Exception) { render(R.string.record_error); return }
        awaitingSend = false; busy = true; render(R.string.transcribing)
        job = executor.submit {
            var streamed = false
            val response = runCatching {
                val geminiKey = if (providerMode != ProviderMode.GROQ_ONLY) prefs.apiKey() else ""
                val router = VoiceEngineRouter(
                    gemini = { mode, bytes ->
                        geminiClient.stream(geminiKey, geminiModel, mode, bytes, glossary, usage) { delta ->
                            commitStreamChunk(token, connection, delta, first = !streamed)
                            streamed = true
                        }
                    },
                    groq = { mode, bytes -> GroqVoiceClient().transcribe(prefs.groqKey(), groqModel, mode, bytes, glossary) }
                )
                router.transcribe(
                    providerMode, prefs.hasGroqKey(), selectedMode, audio,
                    hasGeminiKey = geminiKey.isNotBlank(),
                    hasCommittedGeminiText = { streamed }
                )
            }
            if (token != generation || Thread.currentThread().isInterrupted) return@submit
            val historyFailed = response.getOrNull()?.let { transcript ->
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
                    if (streamed) showTranscribed(transcript.provider) else {
                        pendingTranscript = transcript
                        insertTranscript(connection, transcript)
                    }
                    if (historyFailed) Toast.makeText(ui, R.string.history_error, Toast.LENGTH_SHORT).show()
                }, { error ->
                    render(when {
                        streamed -> R.string.partial_transcript
                        error is StreamCommitError -> R.string.commit_error
                        else -> SahlUi.error(error)
                    })
                })
            }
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

    private fun showTranscribed(provider: VoiceProvider) {
        render(R.string.idle)
        status.text = ui.getString(R.string.transcribed_by, getStringFromUi(provider.label))
    }

    private fun insertTranscript(connection: InputConnection, transcript: VoiceTranscript) {
        if (runCatching { commit(connection, transcript.text) }.getOrDefault(false)) {
            pendingTranscript = null
            showTranscribed(transcript.provider)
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
        generation++; job?.cancel(true); job = null; pendingTranscript = null; busy = false; recording = false; awaitingSend = false
        handler.removeCallbacks(tick); stopDeleting(); recorder.cancel(); cached?.delete(); cached = null
    }
    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute,restarting); resetSession(); mode = prefs.mode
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
    override fun onDestroy() { resetSession(); executor.shutdownNow(); handler.removeCallbacksAndMessages(null); super.onDestroy() }
}
