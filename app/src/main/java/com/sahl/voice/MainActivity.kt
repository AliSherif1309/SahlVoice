package com.sahl.voice

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var prefs: SecurePrefs
    private lateinit var microphone: Button
    private lateinit var enabled: Button
    private lateinit var active: Button
    private lateinit var result: TextView
    private lateinit var keyStatus: TextView
    private lateinit var test: Button
    private var back: Any? = null
    override fun attachBaseContext(newBase: Context) { super.attachBaseContext(SahlUi.localized(newBase)) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        prefs = SecurePrefs(this)
        SahlUi.edgeToEdge(this)
        val page = SahlUi.column(this).apply { setBackgroundColor(SahlUi.surface(this@MainActivity)) }
        fun heading(id: Int) { page.addView(SahlUi.text(this, getString(id), 22f)) }
        fun card(id: Int, content: (LinearLayout) -> Unit) {
            val card = SahlUi.column(this).apply {
                background = SahlUi.shape(if (SahlUi.dark(this@MainActivity)) 0xFF172820.toInt() else 0xFFFFFFFF.toInt())
            }
            card.addView(SahlUi.text(this, getString(id), 20f)); content(card)
            page.addView(card, LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = SahlUi.dp(this@MainActivity,16) })
        }
        heading(R.string.app_name); page.addView(SahlUi.text(this, getString(R.string.intro)))
        card(R.string.setup) { box ->
            microphone = SahlUi.button(this, "") { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 10) }
            enabled = SahlUi.button(this, "") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
            active = SahlUi.button(this, "") { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
            box.addView(microphone); box.addView(enabled); box.addView(active)
        }
        card(R.string.api_configuration) { box ->
            keyStatus = SahlUi.text(this, ""); box.addView(keyStatus)
            val input = EditText(this).apply {
                hint = getString(R.string.api_key); contentDescription = hint
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                isSaveEnabled = false
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                setSingleLine(true); setTextColor(SahlUi.ink(this@MainActivity))
            }
            box.addView(input)
            box.addView(SahlUi.button(this, getString(R.string.save)) {
                secureAction { prefs.saveApiKey(input.text.toString()); input.text.clear(); show(R.string.key_saved) }; refreshKeyStatus()
            })
            box.addView(SahlUi.button(this, getString(R.string.clear)) {
                secureAction { prefs.clearApiKey(); input.text.clear(); show(R.string.key_cleared) }; refreshKeyStatus()
            })
            box.addView(SahlUi.text(this, getString(R.string.model)))
            val custom = EditText(this).apply {
                hint = getString(R.string.custom_model); contentDescription = hint
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setSingleLine(true); setText(prefs.model); setTextColor(SahlUi.ink(this@MainActivity))
            }
            val presets = arrayOf("gemini-3.5-flash-lite", "gemini-3.8-flash", "gemini-4-hydrogen")
            presets.forEach { model -> box.addView(SahlUi.button(this, model) { prefs.model = model; custom.setText(model) }) }
            box.addView(custom)
            box.addView(SahlUi.button(this, getString(R.string.save)) {
                val model = custom.text.toString().trim()
                if (model.matches(Regex("[A-Za-z0-9._-]{1,100}"))) { prefs.model = model; show(R.string.status_ready) }
                else show(R.string.invalid_model)
            })
            test = SahlUi.button(this, getString(R.string.test_connection)) {
                test.isEnabled = false; show(R.string.transcribing)
                val model = prefs.model
                executor.execute {
                    val response = runCatching { GeminiVoiceClient().generate(prefs.apiKey(), model, prefs.mode) }
                    runOnUiThread { if (!isDestroyed) {
                        test.isEnabled = true
                        show(response.exceptionOrNull()?.let(SahlUi::error) ?: R.string.connection_ok)
                    } }
                }
            }; box.addView(test)
        }
        card(R.string.preferences) { box ->
            box.addView(SahlUi.text(this, getString(R.string.default_mode)))
            choices(box, DictationMode.entries.map { getString(it.label) }, prefs.mode.ordinal) { prefs.mode = DictationMode.entries[it] }
            box.addView(SahlUi.text(this, getString(R.string.language)))
            val tags = listOf("system", "en", "ar")
            choices(box, listOf(getString(R.string.system),getString(R.string.english),getString(R.string.arabic)), tags.indexOf(prefs.language).coerceAtLeast(0)) {
                if (prefs.language != tags[it]) { prefs.language = tags[it]; recreate() }
            }
        }
        result = SahlUi.text(this, "").apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }; page.addView(result)
        page.addView(SahlUi.text(this,getString(R.string.privacy),14f))
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(page) }
        setContentView(scroll)
        SahlUi.applySystemBarAppearance(this)
        SahlUi.insets(page)
        if (Build.VERSION.SDK_INT >= 33) back = Back33.register(this)
    }
    private fun choices(box: LinearLayout, labels: List<String>, selected: Int, onChange: (Int) -> Unit) {
        val group = RadioGroup(this)
        labels.forEachIndexed { index, label -> group.addView(RadioButton(this).apply { id = View.generateViewId(); text = label; setTextColor(SahlUi.ink(this@MainActivity)); isChecked = index == selected }) }
        group.setOnCheckedChangeListener { _, id -> onChange((0 until group.childCount).first { group.getChildAt(it).id == id }) }
        box.addView(group)
    }
    private fun secureAction(block: () -> Unit) { try { block() } catch (_: Exception) { show(R.string.storage_error) } }
    private fun show(id: Int) { result.setText(id) }
    private fun refreshKeyStatus() {
        keyStatus.setText(runCatching { if (prefs.apiKey().isBlank()) R.string.key_missing else R.string.key_present }.getOrDefault(R.string.storage_error))
    }
    override fun onResume() {
        super.onResume()
        fun status(label: Int, ready: Boolean) = getString(R.string.check_item,getString(label),getString(if (ready) R.string.status_ready else R.string.status_needed))
        microphone.text = status(R.string.microphone, checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val manager = getSystemService(InputMethodManager::class.java)
        enabled.text = status(R.string.enable_keyboard, manager.enabledInputMethodList.any { it.packageName == packageName })
        active.text = status(R.string.switch_keyboard, Settings.Secure.getString(contentResolver,Settings.Secure.DEFAULT_INPUT_METHOD)?.let {
            android.content.ComponentName.unflattenFromString(it)?.packageName == packageName
        } == true)
        refreshKeyStatus()
    }
    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= 33) back?.let { Back33.unregister(this,it) }
        executor.shutdownNow(); super.onDestroy()
    }
}

@android.annotation.TargetApi(33)
private object Back33 {
    fun register(activity: Activity): Any = android.window.OnBackInvokedCallback { activity.finish() }.also {
        activity.onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,it)
    }
    fun unregister(activity: Activity, callback: Any) { activity.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback as android.window.OnBackInvokedCallback) }
}
