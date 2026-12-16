package com.sahl.voice

import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class VoiceProfileStoreTest {
    private class MapPrefs : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = Editor(data)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private class Editor(private val data: MutableMap<String, Any?>) : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clear = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clear) data.clear()
                pending.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
                pending.clear()
            }
        }
    }

    @Test fun saveLoadAndDeleteVoiceProfile() {
        val dir = Files.createTempDirectory("voice-profile-test").toFile()
        try {
            val store = VoiceProfileStore(dir)
            val prefs = SecurePrefs(MapPrefs())
            assertFalse(store.hasProfile())
            assertNull(store.loadBytes())

            val tooSmall = File(dir, "small.m4a").apply { writeBytes(ByteArray(256)) }
            assertFalse(store.saveFrom(tooSmall, 4, prefs))
            assertFalse(tooSmall.exists())
            assertFalse(store.hasProfile())

            val sampleBytes = ByteArray(2048) { (it % 127).toByte() }
            val validTemp = File(dir, "sample.m4a").apply { writeBytes(sampleBytes) }
            assertTrue(store.saveFrom(validTemp, 6, prefs))
            assertFalse(validTemp.exists())
            assertTrue(store.hasProfile())
            assertEquals(6, prefs.voiceProfileDurationSec)
            assertArrayEquals(sampleBytes, store.loadBytes())

            store.delete(prefs)
            assertFalse(store.hasProfile())
            assertNull(store.loadBytes())
            assertEquals(0, prefs.voiceProfileDurationSec)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun rejectsOversizedVoiceProfile() {
        val dir = Files.createTempDirectory("voice-profile-max").toFile()
        try {
            val store = VoiceProfileStore(dir)
            val prefs = SecurePrefs(MapPrefs())
            val huge = File(dir, "huge.m4a").apply { writeBytes(ByteArray((VoiceProfileStore.MAX_BYTES + 1).toInt())) }
            assertFalse(store.saveFrom(huge, 8, prefs))
            assertFalse(huge.exists())
            assertFalse(store.hasProfile())
        } finally {
            dir.deleteRecursively()
        }
    }
}
