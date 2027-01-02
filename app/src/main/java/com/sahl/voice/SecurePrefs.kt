package com.sahl.voice

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecurePrefs internal constructor(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("voice_settings", Context.MODE_PRIVATE))
    private fun key(): SecretKey = synchronized(keyLock) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("sahl_voice_api", null) as? SecretKey)?.let { return it }
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("sahl_voice_api", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun apiKey() = readKey("api")
    fun groqKey() = readKey("groq_api")
    fun saveApiKey(value: String) = saveKey("api", value)
    fun saveGroqKey(value: String) = saveKey("groq_api", value)
    fun clearApiKey() = clearKey("api")
    fun clearGroqKey() = clearKey("groq_api")

    private fun readKey(prefix: String): String {
        val encrypted = prefs.getString("${prefix}_cipher", null) ?: return ""
        val iv = prefs.getString("${prefix}_iv", null) ?: return ""
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.getDecoder().decode(iv)))
        return String(cipher.doFinal(Base64.getDecoder().decode(encrypted)), Charsets.UTF_8)
    }
    private fun saveKey(prefix: String, value: String) {
        if (value.isBlank()) { clearKey(prefix); return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.doFinal(value.trim().toByteArray(Charsets.UTF_8))
        check(prefs.edit().putString("${prefix}_cipher", Base64.getEncoder().encodeToString(encrypted))
            .putString("${prefix}_iv", Base64.getEncoder().encodeToString(cipher.iv)).commit())
    }
    private fun clearKey(prefix: String) {
        check(prefs.edit().remove("${prefix}_cipher").remove("${prefix}_iv").commit())
    }

    var providerMode: ProviderMode
        get() = prefs.getString("provider_mode", null)
            ?.let { stored -> ProviderMode.entries.find { it.name == stored } }
            ?: if (hasGroqKey()) ProviderMode.GEMINI_WITH_GROQ_FALLBACK else ProviderMode.GEMINI_ONLY
        set(value) { prefs.edit().putString("provider_mode", value.name).apply() }

    fun hasGroqKey() = prefs.contains("groq_api_cipher")
    fun hasDictationKey(): Boolean = when (providerMode) {
        ProviderMode.GROQ_ONLY -> groqKey().isNotBlank()
        ProviderMode.GEMINI_ONLY -> apiKey().isNotBlank()
        ProviderMode.GEMINI_WITH_GROQ_FALLBACK -> apiKey().isNotBlank() || groqKey().isNotBlank()
    }

    var groqModel: String
        get() = prefs.getString("groq_model", GroqVoiceClient.DEFAULT_MODEL)!!
        set(value) { prefs.edit().putString("groq_model", value).apply() }
    var glossary: String
        get() = prefs.getString("glossary", "")!!
        set(value) { prefs.edit().putString("glossary", value).apply() }
    var saveHistory: Boolean
        get() = prefs.getBoolean("save_history", true)
        set(value) { prefs.edit().putBoolean("save_history", value).apply() }

    var automaticUpdateChecks: Boolean
        get() = prefs.getBoolean("automatic_update_checks", true)
        set(value) { prefs.edit().putBoolean("automatic_update_checks", value).apply() }

    var lastUpdateCheck: Long
        get() = prefs.getLong("last_update_check", 0)
        set(value) { prefs.edit().putLong("last_update_check", value).apply() }

    var model: String
        get() {
            val saved = prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL
            if (saved != REMOVED_MODEL) return saved
            model = DEFAULT_MODEL
            return DEFAULT_MODEL
        }
        set(value) { prefs.edit().putString("model", if (value == REMOVED_MODEL) DEFAULT_MODEL else value).apply() }
    var mode: DictationMode
        get() = runCatching { DictationMode.valueOf(prefs.getString("mode", "CHAT")!!) }.getOrDefault(DictationMode.CHAT)
        set(value) { prefs.edit().putString("mode", value.name).apply() }
    var language: String
        get() = prefs.getString("language", "system")!!
        set(value) { prefs.edit().putString("language", value).apply() }
    var liveStreaming: Boolean
        get() = prefs.getBoolean("live_streaming", true)
        set(value) { prefs.edit().putBoolean("live_streaming", value).apply() }
    var autoStopOnSilence: Boolean
        get() = prefs.getBoolean("auto_stop_silence", true)
        set(value) { prefs.edit().putBoolean("auto_stop_silence", value).apply() }
    var autoInsertAfterPolish: Boolean
        get() = prefs.getBoolean("auto_insert_after_polish", true)
        set(value) { prefs.edit().putBoolean("auto_insert_after_polish", value).apply() }
    var recentEmojis: String
        get() = prefs.getString("recent_emojis", "") ?: ""
        set(value) { prefs.edit().putString("recent_emojis", value).apply() }
    internal var keyboardLanguage: KeyboardLanguage
        get() = runCatching {
            KeyboardLanguage.valueOf(prefs.getString("keyboard_language", KeyboardLanguage.AR.name)!!)
        }.getOrDefault(KeyboardLanguage.AR)
        set(value) { prefs.edit().putString("keyboard_language", value.name).apply() }
    internal var defaultStartPanel: DefaultStartPanel
        get() = runCatching {
            DefaultStartPanel.valueOf(prefs.getString("default_start_panel", DefaultStartPanel.VOICE.name)!!)
        }.getOrDefault(DefaultStartPanel.VOICE)
        set(value) { prefs.edit().putString("default_start_panel", value.name).apply() }
    var autoCorrectOnSpace: Boolean
        get() = prefs.getBoolean("auto_correct_on_space", true)
        set(value) { prefs.edit().putBoolean("auto_correct_on_space", value).apply() }
    var clipboardHistory: String
        get() = prefs.getString("clipboard_history", "") ?: ""
        set(value) { prefs.edit().putString("clipboard_history", value).apply() }
    var smartTranscription: Boolean
        get() = prefs.getBoolean("smart_transcription", true)
        set(value) { prefs.edit().putBoolean("smart_transcription", value).apply() }
    var naturalChatStyle: Boolean
        get() = prefs.getBoolean("natural_chat_style", true)
        set(value) { prefs.edit().putBoolean("natural_chat_style", value).apply() }
    var quickGoodnessPhrases: Boolean
        get() = prefs.getBoolean("quick_goodness_phrases", true)
        set(value) { prefs.edit().putBoolean("quick_goodness_phrases", value).apply() }
    var voiceEditing: Boolean
        get() = prefs.getBoolean("voice_editing", true)
        set(value) { prefs.edit().putBoolean("voice_editing", value).apply() }
    var dictationLanguage: DictationLanguage
        get() = runCatching {
            DictationLanguage.valueOf(prefs.getString("dictation_language", DictationLanguage.AUTO.name)!!)
        }.getOrDefault(DictationLanguage.AUTO)
        set(value) { prefs.edit().putString("dictation_language", value.name).apply() }
    var myVoiceOnly: Boolean
        get() = prefs.getBoolean("my_voice_only", false)
        set(value) { prefs.edit().putBoolean("my_voice_only", value).apply() }
    var voiceProfileDurationSec: Int
        get() = prefs.getInt("voice_profile_duration_sec", 0)
        set(value) { prefs.edit().putInt("voice_profile_duration_sec", value).apply() }
    var perAppAutoMode: Boolean
        get() = prefs.getBoolean("per_app_auto_mode", true)
        set(value) { prefs.edit().putBoolean("per_app_auto_mode", value).apply() }
    var deepPolishArabicChat: Boolean
        get() = prefs.getBoolean("deep_polish_arabic_chat", true)
        set(value) { prefs.edit().putBoolean("deep_polish_arabic_chat", value).apply() }
    var offlineFallback: Boolean
        get() = prefs.getBoolean("offline_fallback", true)
        set(value) { prefs.edit().putBoolean("offline_fallback", value).apply() }
    var voiceCommands: Boolean
        get() = prefs.getBoolean("voice_commands", true)
        set(value) { prefs.edit().putBoolean("voice_commands", value).apply() }
    var doubleSpacePeriod: Boolean
        get() = prefs.getBoolean("double_space_period", true)
        set(value) { prefs.edit().putBoolean("double_space_period", value).apply() }
    var arabicIndicDigits: Boolean
        get() = prefs.getBoolean("arabic_indic_digits", false)
        set(value) { prefs.edit().putBoolean("arabic_indic_digits", value).apply() }
    var swipeTyping: Boolean
        get() = prefs.getBoolean("swipe_typing", true)
        set(value) { prefs.edit().putBoolean("swipe_typing", value).apply() }
    var autoCapitalize: Boolean
        get() = prefs.getBoolean("auto_capitalize", true)
        set(value) { prefs.edit().putBoolean("auto_capitalize", value).apply() }
    var showNumberRow: Boolean
        get() = prefs.getBoolean("show_number_row", true)
        set(value) { prefs.edit().putBoolean("show_number_row", value).apply() }
    var keyPreviewPopup: Boolean
        get() = prefs.getBoolean("key_preview_popup", true)
        set(value) { prefs.edit().putBoolean("key_preview_popup", value).apply() }
    var hapticFeedback: Boolean
        get() = prefs.getBoolean("haptic_feedback", true)
        set(value) { prefs.edit().putBoolean("haptic_feedback", value).apply() }
    var keypressSound: Boolean
        get() = prefs.getBoolean("keypress_sound", false)
        set(value) { prefs.edit().putBoolean("keypress_sound", value).apply() }
    internal var keyboardHeight: KeyboardHeight
        get() = runCatching {
            KeyboardHeight.valueOf(prefs.getString("keyboard_height", KeyboardHeight.NORMAL.name)!!)
        }.getOrDefault(KeyboardHeight.NORMAL)
        set(value) { prefs.edit().putString("keyboard_height", value.name).apply() }
    internal var oneHandedMode: OneHandedMode
        get() = runCatching {
            OneHandedMode.valueOf(prefs.getString("one_handed_mode", OneHandedMode.OFF.name)!!)
        }.getOrDefault(OneHandedMode.OFF)
        set(value) { prefs.edit().putString("one_handed_mode", value.name).apply() }
    var customQuickPhrasesAr: String
        get() = prefs.getString("custom_quick_phrases_ar", "") ?: ""
        set(value) { prefs.edit().putString("custom_quick_phrases_ar", value).apply() }
    var customQuickPhrasesEn: String
        get() = prefs.getString("custom_quick_phrases_en", "") ?: ""
        set(value) { prefs.edit().putString("custom_quick_phrases_en", value).apply() }
    var obsidianFolderUri: String
        get() = prefs.getString("obsidian_folder_uri", "") ?: ""
        set(value) { prefs.edit().putString("obsidian_folder_uri", value).apply() }
    var obsidianFolderLabel: String
        get() = prefs.getString("obsidian_folder_label", "") ?: ""
        set(value) { prefs.edit().putString("obsidian_folder_label", value).apply() }
    var bmeLastEquipment: String
        get() = prefs.getString("bme_last_equipment", BmeAnalyzers.all.first().displayName) ?: BmeAnalyzers.all.first().displayName
        set(value) { prefs.edit().putString("bme_last_equipment", value).apply() }
    var bmeLastSite: String
        get() = prefs.getString("bme_last_site", "") ?: ""
        set(value) { prefs.edit().putString("bme_last_site", value).apply() }
    var bmeLastNoteType: String
        get() = prefs.getString("bme_last_note_type", BmeNoteType.BREAKDOWN_FIX.name) ?: BmeNoteType.BREAKDOWN_FIX.name
        set(value) { prefs.edit().putString("bme_last_note_type", value).apply() }

    companion object {
        const val HYDROGEN_MODEL = "gemini-4-hydrogen"
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
        private const val REMOVED_MODEL = "gemini-3.8-flash"
        private val keyLock = Any()
    }
}
