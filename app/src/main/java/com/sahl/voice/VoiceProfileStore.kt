package com.sahl.voice

import android.content.Context
import java.io.File

class VoiceProfileStore internal constructor(private val dir: File) {
    constructor(context: Context) : this(context.noBackupFilesDir)

    fun file(): File = File(dir, FILENAME)

    fun hasProfile(): Boolean {
        val target = file()
        return target.isFile && target.length() in MIN_BYTES..MAX_BYTES
    }

    fun loadBytes(): ByteArray? {
        if (!hasProfile()) return null
        return runCatching { file().readBytes() }.getOrNull()
    }

    fun saveFrom(tempFile: File, durationSec: Int, prefs: SecurePrefs): Boolean {
        if (!tempFile.isFile || tempFile.length() !in MIN_BYTES..MAX_BYTES) {
            tempFile.delete()
            return false
        }
        dir.mkdirs()
        val target = file()
        val staging = File(dir, "$FILENAME.tmp")
        val copied = runCatching {
            tempFile.inputStream().use { input ->
                staging.outputStream().use { output -> input.copyTo(output) }
            }
            if (target.exists() && !target.delete()) error("Unable to replace profile")
            if (!staging.renameTo(target)) {
                staging.copyTo(target, overwrite = true)
                staging.delete()
            }
        }.isSuccess
        tempFile.delete()
        if (!copied) {
            staging.delete()
            return false
        }
        prefs.voiceProfileDurationSec = durationSec.coerceIn(1, 15)
        return true
    }

    fun delete(prefs: SecurePrefs) {
        file().delete()
        prefs.voiceProfileDurationSec = 0
    }

    companion object {
        const val FILENAME = "voice_profile.m4a"
        const val MIN_BYTES = 1_024L
        const val MAX_BYTES = 262_144L
    }
}
