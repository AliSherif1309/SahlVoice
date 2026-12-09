package com.sahl.voice

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecurePrefs(context: Context) {
    private val prefs = context.getSharedPreferences("voice_settings", Context.MODE_PRIVATE)
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("sahl_voice_api", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("sahl_voice_api", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun apiKey(): String {
        val encrypted = prefs.getString("api_cipher", null) ?: return ""
        val iv = prefs.getString("api_iv", null) ?: return ""
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.getDecoder().decode(iv)))
        return String(cipher.doFinal(Base64.getDecoder().decode(encrypted)), Charsets.UTF_8)
    }
    fun saveApiKey(value: String) {
        if (value.isBlank()) { clearApiKey(); return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.doFinal(value.trim().toByteArray(Charsets.UTF_8))
        check(prefs.edit().putString("api_cipher", Base64.getEncoder().encodeToString(encrypted))
            .putString("api_iv", Base64.getEncoder().encodeToString(cipher.iv)).commit())
    }
    fun clearApiKey() { check(prefs.edit().remove("api_cipher").remove("api_iv").commit()) }
    var model: String
        get() = prefs.getString("model", "gemini-3.5-flash-lite")!!
        set(value) { prefs.edit().putString("model", value).apply() }
    var mode: DictationMode
        get() = runCatching { DictationMode.valueOf(prefs.getString("mode", "CHAT")!!) }.getOrDefault(DictationMode.CHAT)
        set(value) { prefs.edit().putString("mode", value.name).apply() }
    var language: String
        get() = prefs.getString("language", "system")!!
        set(value) { prefs.edit().putString("language", value).apply() }
}
