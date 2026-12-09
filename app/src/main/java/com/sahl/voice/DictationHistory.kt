package com.sahl.voice

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

internal class DictationHistory(private val file: File) {
    data class Entry(
        val id: String,
        val text: String,
        val timestampMs: Long,
        val mode: DictationMode,
        val provider: VoiceProvider
    )

    fun recent(): List<Entry> = synchronized(lock) { read() }

    fun add(transcript: VoiceTranscript, mode: DictationMode) = synchronized(lock) {
        val entry = Entry(UUID.randomUUID().toString(), transcript.text, System.currentTimeMillis(), mode, transcript.provider)
        write((listOf(entry) + read()).take(LIMIT))
    }

    fun delete(id: String) = synchronized(lock) {
        write(read().filterNot { it.id == id })
    }

    fun clear() = synchronized(lock) { write(emptyList()) }

    private fun read(): List<Entry> {
        if (!file.exists()) return emptyList()
        val json = JSONArray(file.readText())
        return List(minOf(json.length(), LIMIT)) { index ->
            val item = json.getJSONObject(index)
            Entry(item.getString("id"), item.getString("text"), item.getLong("timestampMs"),
                DictationMode.valueOf(item.getString("mode")), VoiceProvider.valueOf(item.getString("provider")))
        }
    }

    private fun write(entries: List<Entry>) {
        val json = JSONArray()
        entries.forEach { entry ->
            json.put(JSONObject().put("id", entry.id).put("text", entry.text).put("timestampMs", entry.timestampMs)
                .put("mode", entry.mode.name).put("provider", entry.provider.name))
        }
        val temporary = Files.createTempFile(file.parentFile!!.toPath(), "dictations-", ".tmp")
        try {
            FileOutputStream(temporary.toFile()).use {
                it.write(json.toString().toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            Files.move(temporary, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    companion object {
        const val FILENAME = "dictation-history.json"
        private const val LIMIT = 20
        private val lock = Any()
    }
}
