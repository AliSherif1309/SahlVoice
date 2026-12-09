package com.sahl.voice

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

sealed class VoiceError : Exception() {
    data object MissingApiKey : VoiceError()
    data object Unauthorized : VoiceError()
    data object RateLimited : VoiceError()
    data object NetworkError : VoiceError()
    data object EmptyTranscript : VoiceError()
    data class ApiError(val status: Int) : VoiceError()
}

class GeminiVoiceClient(private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }) {
    data class Request(val url: URL, val headers: Map<String, String>, val body: String)
    fun request(key: String, model: String, mode: DictationMode, audio: ByteArray? = null, glossary: String = ""): Request {
        if (key.isBlank()) throw VoiceError.MissingApiKey
        if (key.any { it.code < 33 || it.code > 126 }) throw VoiceError.Unauthorized
        if (!model.matches(Regex("[A-Za-z0-9._-]{1,100}"))) throw VoiceError.ApiError(400)
        val parts = JSONArray()
        if (audio != null) parts.put(JSONObject().put("inline_data", JSONObject()
            .put("mime_type", "audio/mp4").put("data", Base64.getEncoder().encodeToString(audio))))
        parts.put(JSONObject().put("text", if (audio == null) "Reply with OK." else "Process this audio using the system instruction."))
        val body = JSONObject().put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", if (audio == null) "Return only OK." else instruction(mode, glossary)))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("temperature", 0.2)).toString()
        return Request(URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"),
            mapOf("x-goog-api-key" to key, "Content-Type" to "application/json"), body)
    }
    private fun instruction(mode: DictationMode, glossary: String): String {
        val terms = GlossaryHints.normalize(glossary)
        return if (terms.isEmpty()) mode.instruction() else
            "${mode.instruction()} Prefer these spellings when the terms are spoken: ${JSONArray(terms)}"
    }

    fun extract(status: Int, body: String): String {
        when (status) {
            401, 403 -> throw VoiceError.Unauthorized
            429 -> throw VoiceError.RateLimited
        }
        if (status !in 200..299) throw VoiceError.ApiError(status)
        try {
            val root = JSONObject(body)
            val candidate = root.optJSONArray("candidates")?.optJSONObject(0) ?: throw VoiceError.EmptyTranscript
            val finish = candidate.optString("finishReason")
            if (finish.isNotEmpty() && finish != "STOP") throw VoiceError.ApiError(200)
            val parts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: throw VoiceError.EmptyTranscript
            val result = (0 until parts.length()).mapNotNull { index ->
                parts.optJSONObject(index)?.takeUnless { it.optBoolean("thought", false) }?.optString("text")?.takeIf { it.isNotBlank() }
            }.joinToString("").trim()
            if (result.isEmpty()) throw VoiceError.EmptyTranscript
            return result
        } catch (e: VoiceError) { throw e }
        catch (_: org.json.JSONException) { throw VoiceError.ApiError(200) }
    }
    fun generate(key: String, model: String, mode: DictationMode, audio: ByteArray? = null, glossary: String = ""): String {
        val request = request(key, model, mode, audio, glossary)
        var connection: HttpURLConnection? = null
        try {
            connection = open(request.url)
            connection.apply {
                requestMethod = "POST"; connectTimeout = 15_000; readTimeout = 30_000
                instanceFollowRedirects = false; doOutput = true
                request.headers.forEach { (name, value) -> setRequestProperty(name, value) }
            }
            connection.outputStream.use { it.write(request.body.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            // Never expose server error bodies: they can echo request data.
            val body = if (status in 200..299) stream?.bufferedReader()?.use { reader ->
                val buffer = CharArray(4096); val output = StringBuilder()
                while (true) { val n = reader.read(buffer); if (n < 0) break
                    if (output.length + n > 1_000_000) throw VoiceError.ApiError(status)
                    output.append(buffer, 0, n)
                }; output.toString()
            }.orEmpty() else { stream?.close(); "" }
            return extract(status, body)
        } catch (e: VoiceError) { throw e }
        catch (_: IOException) { throw VoiceError.NetworkError }
        finally { connection?.disconnect() }
    }
}
