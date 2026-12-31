package com.sahl.voice

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

class GroqVoiceClient(private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }) {
    fun transcribe(
        key: String,
        model: String,
        mode: DictationMode,
        audio: ByteArray,
        glossary: String = "",
        dictationLanguage: DictationLanguage = DictationLanguage.AUTO
    ): String {
        validate(key, model)
        // The translation endpoint auto-detects source speech and always produces English.
        val translating = mode == DictationMode.TRANSLATE
        val endpoint = if (translating) "translations" else "transcriptions"
        val selectedModel = if (translating && model == DEFAULT_MODEL) TRANSLATION_MODEL else model
        val languageCode = if (translating) null else when (dictationLanguage) {
            DictationLanguage.AR_ONLY -> "ar"
            DictationLanguage.EN_ONLY -> "en"
            else -> null
        }
        val styleAnchor = if (translating) "" else when (dictationLanguage) {
            DictationLanguage.AR_EG_EN -> EGYPTIAN_STYLE_ANCHOR
            DictationLanguage.AR_ONLY, DictationLanguage.AR_EN -> PAN_DIALECT_ARABIC_STYLE_ANCHOR
            DictationLanguage.AUTO, DictationLanguage.EN_ONLY -> ""
        }
        val boundary = "SahlVoice-${UUID.randomUUID()}"
        return execute(URL("$API/audio/$endpoint"), key, { connection ->
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            connection.outputStream.buffered().use { stream ->
                fun line(value: String) = stream.write("$value\r\n".toByteArray(Charsets.UTF_8))
                fun field(name: String, value: String) {
                    line("--$boundary")
                    line("Content-Disposition: form-data; name=\"$name\"")
                    line("")
                    line(value)
                }
                val isWav = audio.size >= 12 &&
                    audio[0] == 'R'.code.toByte() && audio[1] == 'I'.code.toByte() &&
                    audio[2] == 'F'.code.toByte() && audio[3] == 'F'.code.toByte()
                line("--$boundary")
                line("Content-Disposition: form-data; name=\"file\"; filename=\"${if (isWav) "audio.wav" else "audio.m4a"}\"")
                line("Content-Type: ${if (isWav) "audio/wav" else "audio/mp4"}")
                line("")
                stream.write(audio)
                line("")
                field("model", selectedModel)
                field("response_format", "json")
                languageCode?.let { field("language", it) }
                GlossaryHints.whisperPrompt(glossary, styleAnchor).takeIf { it.isNotEmpty() }?.let { field("prompt", it) }
                line("--$boundary--")
            }
        }) { status, connection ->
            try {
                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buffer = CharArray(4096)
                    val output = StringBuilder()
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        if (output.length + count > 1_000_000) throw VoiceError.ApiError(status)
                        output.append(buffer, 0, count)
                    }
                    output.toString()
                }
                val text = (JSONObject(body).opt("text") as? String)?.trim().orEmpty()
                if (text.isEmpty()) throw VoiceError.EmptyTranscript
                text
            } catch (_: JSONException) {
                throw VoiceError.ApiError(status)
            }
        }
    }

    fun testConnection(key: String, model: String) {
        validate(key, model)
        execute(URL("$API/models/$model"), key, { it.requestMethod = "GET" }) { _, connection ->
            connection.inputStream.close()
        }
    }

    private fun validate(key: String, model: String) {
        if (key.isBlank()) throw VoiceError.MissingApiKey
        if (key.any { it.code < 33 || it.code > 126 }) throw VoiceError.Unauthorized
        if (!model.matches(Regex("[A-Za-z0-9._-]{1,100}")) || model in listOf(".", "..")) throw VoiceError.ApiError(400)
    }

    private fun <T> execute(
        url: URL,
        key: String,
        send: (HttpURLConnection) -> Unit,
        success: (Int, HttpURLConnection) -> T
    ): T {
        var connection: HttpURLConnection? = null
        try {
            connection = open(url)
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Authorization", "Bearer $key")
            send(connection)
            val status = connection.responseCode
            if (status in 200..299) return success(status, connection)
            connection.errorStream?.close()
            throw when (status) {
                401, 403 -> VoiceError.Unauthorized
                429 -> VoiceError.RateLimited
                else -> VoiceError.ApiError(status)
            }
        } catch (_: IOException) {
            throw VoiceError.NetworkError
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        const val DEFAULT_MODEL = "whisper-large-v3-turbo"
        const val TRANSLATION_MODEL = "whisper-large-v3"
        private const val API = "https://api.groq.com/openai/v1"
        internal const val EGYPTIAN_STYLE_ANCHOR =
            "كلام بالعامية المصرية طبيعي: إزيك عامل إيه؟ دلوقتي إن شاء الله، عشان، معلش، مفيش مشكلة"
        internal const val PAN_DIALECT_ARABIC_STYLE_ANCHOR =
            "كلام عربي طبيعي بكل اللهجات: إزيك عامل إيه؟ شلونك وش أخبارك؟ شو كيفك؟ دلوقتي الحين هلق إن شاء الله، عشان، أبغى، بدي، معلش"
        internal const val GENERAL_ARABIC_STYLE_ANCHOR = PAN_DIALECT_ARABIC_STYLE_ANCHOR
    }
}
