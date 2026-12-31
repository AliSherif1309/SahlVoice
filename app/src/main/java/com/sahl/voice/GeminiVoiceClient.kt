package com.sahl.voice

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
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
    internal data class ConnectionError(val status: Int, val detail: String) :
        Exception(if (detail.isEmpty()) "HTTP $status" else "HTTP $status: $detail")

    private val modelsWithoutThinking = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun request(
        key: String,
        model: String,
        mode: DictationMode,
        audio: ByteArray? = null,
        glossary: String = "",
        streaming: Boolean = false,
        thinkingConfig: Boolean = audio != null,
        temperature: Boolean = true,
        mimeType: String = "audio/mp4",
        sourceText: String? = null,
        removeFillers: Boolean = true,
        referenceAudio: ByteArray? = null,
        referenceMimeType: String = "audio/mp4",
        foregroundOnly: Boolean = false,
        dictationLanguage: DictationLanguage = DictationLanguage.AUTO,
        customSystemInstruction: String? = null,
        naturalChatStyle: Boolean = false,
        surroundingContext: String? = null
    ): Request {
        if (key.isBlank()) throw VoiceError.MissingApiKey
        if (key.any { it.code < 33 || it.code > 126 }) throw VoiceError.Unauthorized
        if (!model.matches(Regex("[A-Za-z0-9._-]{1,100}"))) throw VoiceError.ApiError(400)
        val hasVoiceProfile = audio != null && referenceAudio != null
        val isVoiceEdit = audio != null && !sourceText.isNullOrBlank()
        val parts = JSONArray()
        if (hasVoiceProfile) {
            parts.put(JSONObject().put("text", "Reference voice sample of the primary speaker:"))
            parts.put(JSONObject().put("inline_data", JSONObject()
                .put("mime_type", referenceMimeType).put("data", Base64.getEncoder().encodeToString(referenceAudio))))
            if (isVoiceEdit) {
                parts.put(JSONObject().put("text", "Existing text to edit:\n<transcript>\n$sourceText\n</transcript>"))
                parts.put(JSONObject().put("text", "Spoken editing instruction from the primary speaker:"))
            } else {
                parts.put(JSONObject().put("text", "Dictation audio to transcribe (primary speaker only):"))
            }
            parts.put(JSONObject().put("inline_data", JSONObject()
                .put("mime_type", mimeType).put("data", Base64.getEncoder().encodeToString(audio))))
        } else if (isVoiceEdit) {
            parts.put(JSONObject().put("text", "Existing text to edit:\n<transcript>\n$sourceText\n</transcript>"))
            parts.put(JSONObject().put("inline_data", JSONObject()
                .put("mime_type", mimeType).put("data", Base64.getEncoder().encodeToString(audio))))
            parts.put(JSONObject().put("text", "Apply the spoken editing instruction to the existing text."))
        } else {
            if (audio != null) parts.put(JSONObject().put("inline_data", JSONObject()
                .put("mime_type", mimeType).put("data", Base64.getEncoder().encodeToString(audio))))
            parts.put(
                JSONObject().put(
                    "text",
                    when {
                        sourceText != null -> "<transcript>\n$sourceText\n</transcript>"
                        audio == null -> "Reply with OK."
                        else -> "Process this audio using the system instruction."
                    }
                )
            )
        }
        val generationConfig = JSONObject()
        if (temperature) generationConfig.put("temperature", 0.0)
        if ((audio != null || sourceText != null) && thinkingConfig) {
            generationConfig.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
        }
        val ctxNote = surroundingContext?.takeIf { it.isNotBlank() && !isVoiceEdit && audio != null }
            ?.let { " Preceding text before cursor (read-only context — do NOT repeat it, and do NOT force its language if the speaker speaks another language): <context>$it</context>" }
            .orEmpty()
        val systemText = when {
            !customSystemInstruction.isNullOrBlank() -> customSystemInstruction
            isVoiceEdit -> voiceEditInstruction(
                glossary = glossary,
                foregroundOnly = foregroundOnly || hasVoiceProfile,
                hasVoiceProfile = hasVoiceProfile,
                dictationLanguage = dictationLanguage
            )
            sourceText != null -> textInstruction(mode, glossary, removeFillers, naturalChatStyle)
            audio == null -> "Return only OK."
            else -> instruction(
                mode = mode,
                glossary = glossary,
                removeFillers = removeFillers,
                foregroundOnly = foregroundOnly || hasVoiceProfile,
                hasVoiceProfile = hasVoiceProfile,
                dictationLanguage = dictationLanguage,
                naturalChatStyle = naturalChatStyle
            ) + ctxNote
        }
        val body = JSONObject().put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemText))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
        if (generationConfig.length() > 0) body.put("generationConfig", generationConfig)
        val operation = if (streaming) "streamGenerateContent?alt=sse" else "generateContent"
        return Request(URL("https://generativelanguage.googleapis.com/v1beta/models/$model:$operation"),
            mapOf("x-goog-api-key" to key, "Content-Type" to "application/json"), body.toString())
    }

    private fun instruction(
        mode: DictationMode,
        glossary: String,
        removeFillers: Boolean,
        foregroundOnly: Boolean = false,
        hasVoiceProfile: Boolean = false,
        dictationLanguage: DictationLanguage = DictationLanguage.AUTO,
        naturalChatStyle: Boolean = false
    ): String {
        val terms = GlossaryHints.normalize(glossary)
        val langHint = when (dictationLanguage) {
            DictationLanguage.AUTO -> ""
            DictationLanguage.AR_EG_EN ->
                " Expected speech language: Egyptian Arabic (in Arabic script) and English (in Latin script) — " +
                    "transcribe colloquial Egyptian Arabic (العامية المصرية) naturally with code-switching."
            DictationLanguage.AR_EN ->
                " Expected speech language: Arabic (in Arabic script) and English (in Latin script) — " +
                    "preserve the speaker's exact Arabic dialect or MSA (العامية بمختلف اللهجات والفصحى) with seamless code-switching."
            DictationLanguage.AR_ONLY ->
                " Expected speech language: Arabic only, written in Arabic script " +
                    "(preserve the speaker's exact spoken dialect or MSA — العامية بمختلف اللهجات والفصحى — in Chat mode)."
            DictationLanguage.EN_ONLY -> " Expected speech language: English only, written in Latin script."
        }
        val base = mode.instruction(removeFillers, foregroundOnly, hasVoiceProfile, naturalChatStyle) + langHint
        return if (terms.isEmpty()) base else
            "$base Prefer these spellings when the terms are spoken: ${JSONArray(terms)}"
    }

    private fun textInstruction(
        mode: DictationMode,
        glossary: String,
        removeFillers: Boolean,
        naturalChatStyle: Boolean = false
    ): String {
        val terms = GlossaryHints.normalize(glossary)
        val base = mode.textTransformInstruction(removeFillers, naturalChatStyle)
        return if (terms.isEmpty()) base else
            "$base Prefer these spellings when relevant: ${JSONArray(terms)}"
    }

    private fun voiceEditInstruction(
        glossary: String,
        foregroundOnly: Boolean,
        hasVoiceProfile: Boolean,
        dictationLanguage: DictationLanguage
    ): String {
        val terms = GlossaryHints.normalize(glossary)
        val langHint = when (dictationLanguage) {
            DictationLanguage.AUTO -> ""
            DictationLanguage.AR_EG_EN ->
                " Expected speech language: Egyptian Arabic (in Arabic script) and English (in Latin script) — " +
                    "transcribe colloquial Egyptian Arabic (العامية المصرية) naturally with code-switching."
            DictationLanguage.AR_EN ->
                " Expected speech language: Arabic (in Arabic script) and English (in Latin script) — " +
                    "preserve the speaker's exact Arabic dialect or MSA (العامية بمختلف اللهجات والفصحى) with seamless code-switching."
            DictationLanguage.AR_ONLY ->
                " Expected speech language: Arabic only, written in Arabic script " +
                    "(preserve the speaker's exact spoken dialect or MSA — العامية بمختلف اللهجات والفصحى — in Chat mode)."
            DictationLanguage.EN_ONLY -> " Expected speech language: English only, written in Latin script."
        }
        val isolationRule = when {
            hasVoiceProfile -> " Follow ONLY the primary speaker matching the reference voice sample; ignore other voices."
            foregroundOnly -> " Follow ONLY the closest foreground speaker speaking directly into the microphone."
            else -> ""
        }
        val base = "Apply the user's spoken editing, rewriting, formatting, or replacement instruction to the provided existing text. " +
            "Return ONLY the complete updated text with no quotes, markdown, commentary, or preamble. " +
            "Always write Arabic in Arabic script and keep English words/terms in Latin script. $ANTI_REPLY_GUARD$langHint$isolationRule"
        return if (terms.isEmpty()) base else
            "$base Prefer these spellings when relevant: ${JSONArray(terms)}"
    }

    fun extract(status: Int, body: String): String {
        checkStatus(status)
        return extractTranscript(parseJson(body))
    }

    private fun extractTranscript(root: JSONObject): String {
        val candidate = root.optJSONArray("candidates")?.optJSONObject(0) ?: throw VoiceError.EmptyTranscript
        checkFinish(candidate)
        return candidateText(candidate).trim().ifEmpty { throw VoiceError.EmptyTranscript }
    }

    private fun candidateText(candidate: JSONObject): String {
        val parts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: return ""
        return buildString {
            for (index in 0 until parts.length()) {
                val part = parts.optJSONObject(index) ?: continue
                if (!part.optBoolean("thought", false)) append(part.optString("text"))
            }
        }
    }

    private fun checkFinish(candidate: JSONObject): Boolean {
        val reason = candidate.optString("finishReason")
        if (reason.isNotEmpty() && reason != "STOP") throw VoiceError.ApiError(200)
        return reason == "STOP"
    }

    internal fun readStream(
        reader: BufferedReader,
        onChunk: (String) -> Unit,
        onUsage: (Long) -> Unit
    ): String {
        val transcript = StringBuilder()
        val event = StringBuilder()
        var finished = false
        fun dispatch() {
            if (event.isEmpty()) return
            val data = event.toString()
            event.clear()
            if (data == "[DONE]") {
                finished = true
                return
            }
            val root = parseJson(data)
            root.optJSONObject("error")?.let { error ->
                val code = error.optInt("code", 200)
                checkStatus(code)
                throw VoiceError.ApiError(code)
            }
            root.totalTokens()?.let(onUsage)
            val candidate = root.optJSONArray("candidates")?.optJSONObject(0) ?: return
            if (checkFinish(candidate)) finished = true
            val raw = candidateText(candidate)
            val delta = if (transcript.isEmpty()) raw.trimStart() else raw
            if (delta.isEmpty()) return
            if (transcript.length + delta.length > RESPONSE_LIMIT) throw VoiceError.ApiError(200)
            onChunk(delta)
            transcript.append(delta)
        }

        while (true) {
            if (Thread.currentThread().isInterrupted) throw VoiceError.NetworkError
            val line = reader.readLine() ?: break
            if (line.isEmpty()) {
                dispatch()
            } else if (line.startsWith("data:")) {
                if (event.length + line.length > RESPONSE_LIMIT) throw VoiceError.ApiError(200)
                if (event.isNotEmpty()) event.append('\n')
                event.append(line.removePrefix("data:").removePrefix(" "))
            }
        }
        dispatch()
        if (!finished) throw VoiceError.NetworkError
        return transcript.toString().trimEnd().ifEmpty { throw VoiceError.EmptyTranscript }
    }

    fun generate(key: String, model: String, mode: DictationMode, audio: ByteArray? = null, glossary: String = ""): String =
        execute(key, model, mode, audio, glossary, usage = null, onChunk = null)

    internal fun testConnection(key: String, model: String, mode: DictationMode, usage: GeminiUsageTracker) =
        execute(key, model, mode, audio = null, glossary = "", usage = usage, onChunk = null, diagnoseHttp = true)

    internal fun stream(
        key: String, model: String, mode: DictationMode, audio: ByteArray, glossary: String,
        usage: GeminiUsageTracker, onChunk: (String) -> Unit
    ) = execute(key, model, mode, audio, glossary, usage, onChunk)

    internal fun stream(
        key: String, model: String, mode: DictationMode, audio: ByteArray, glossary: String,
        usage: GeminiUsageTracker, mimeType: String, removeFillers: Boolean = true,
        referenceAudio: ByteArray? = null, foregroundOnly: Boolean = false,
        dictationLanguage: DictationLanguage = DictationLanguage.AUTO,
        naturalChatStyle: Boolean = false,
        surroundingContext: String? = null,
        onChunk: (String) -> Unit
    ) = execute(
        key, model, mode, audio, glossary, usage, onChunk,
        mimeType = mimeType, removeFillers = removeFillers,
        referenceAudio = referenceAudio, foregroundOnly = foregroundOnly,
        dictationLanguage = dictationLanguage, naturalChatStyle = naturalChatStyle,
        surroundingContext = surroundingContext
    )

    internal fun streamTextTransform(
        key: String, model: String, mode: DictationMode, transcript: String, glossary: String,
        usage: GeminiUsageTracker, removeFillers: Boolean = true,
        naturalChatStyle: Boolean = false, onChunk: (String) -> Unit
    ): String {
        val raw = execute(
            key, model, mode, audio = null, glossary = glossary, usage = usage,
            onChunk = { chunk ->
                val cleaned = stripTranscriptTags(chunk)
                if (cleaned.isNotEmpty()) onChunk(cleaned)
            },
            sourceText = transcript, removeFillers = removeFillers,
            naturalChatStyle = naturalChatStyle
        )
        val guarded = AntiReplyGuard.sanitize(transcript, stripTranscriptTags(raw).trim())
        return ArabicPostProcessor.sanitizeNaturalChat(guarded, mode, naturalChatStyle, transcript)
    }

    internal fun streamQuickActionTransform(
        key: String, model: String, action: AiQuickAction, text: String, glossary: String,
        usage: GeminiUsageTracker, onChunk: (String) -> Unit
    ): String {
        val systemPrompt = AiQuickActionPromptBuilder.buildSystemInstruction(action, text, glossary)
            ?: return ""
        val raw = execute(
            key, model, DictationMode.CHAT, audio = null, glossary = glossary, usage = usage,
            onChunk = { chunk ->
                val cleaned = stripTranscriptTags(chunk)
                if (cleaned.isNotEmpty()) onChunk(cleaned)
            },
            sourceText = text.trim(), removeFillers = false,
            customSystemInstruction = systemPrompt
        )
        return AntiReplyGuard.sanitize(text, stripTranscriptTags(raw).trim())
    }

    internal fun streamVoiceEdit(
        key: String, model: String, mode: DictationMode, audio: ByteArray, sourceText: String,
        glossary: String, usage: GeminiUsageTracker, mimeType: String,
        referenceAudio: ByteArray? = null, foregroundOnly: Boolean = false,
        dictationLanguage: DictationLanguage = DictationLanguage.AUTO, onChunk: (String) -> Unit
    ) = execute(
        key, model, mode, audio, glossary, usage, onChunk,
        mimeType = mimeType, sourceText = sourceText, removeFillers = true,
        referenceAudio = referenceAudio, foregroundOnly = foregroundOnly,
        dictationLanguage = dictationLanguage
    )

    private fun execute(
        key: String, model: String, mode: DictationMode, audio: ByteArray?, glossary: String,
        usage: GeminiUsageTracker?, onChunk: ((String) -> Unit)?, diagnoseHttp: Boolean = false,
        mimeType: String = "audio/mp4", sourceText: String? = null, removeFillers: Boolean = true,
        referenceAudio: ByteArray? = null, foregroundOnly: Boolean = false,
        dictationLanguage: DictationLanguage = DictationLanguage.AUTO,
        customSystemInstruction: String? = null,
        naturalChatStyle: Boolean = false,
        surroundingContext: String? = null
    ): String {
        val hasPayload = audio != null || sourceText != null
        var thinking = hasPayload && model !in modelsWithoutThinking
        var temperature = !diagnoseHttp
        while (true) {
            val request = request(
                key, model, mode, audio, glossary, onChunk != null, thinking, temperature,
                mimeType = mimeType, sourceText = sourceText, removeFillers = removeFillers,
                referenceAudio = referenceAudio, foregroundOnly = foregroundOnly,
                dictationLanguage = dictationLanguage,
                customSystemInstruction = customSystemInstruction,
                naturalChatStyle = naturalChatStyle,
                surroundingContext = surroundingContext
            )
            var connection: HttpURLConnection? = null
            var counted: GeminiUsageTracker.RequestDay? = null
            var totalTokens: Long? = null
            try {
                if (Thread.currentThread().isInterrupted) throw VoiceError.NetworkError
                counted = usage?.recordRequest(model)
                connection = open(request.url)
                connection.apply {
                    requestMethod = "POST"
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = false
                    doOutput = true
                    request.headers.forEach { (name, value) -> setRequestProperty(name, value) }
                }
                val payload = request.body.toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(payload.size)
                connection.outputStream.use { it.write(payload) }
                val status = connection.responseCode
                if (status !in 200..299) {
                    if (status == 400 && hasPayload) {
                        if (thinking) {
                            modelsWithoutThinking.add(model)
                            thinking = false
                            continue
                        }
                        if (temperature) {
                            temperature = false
                            continue
                        }
                    }
                    val body = if (diagnoseHttp || status == 429) readErrorBody(connection, status) else ""
                    if (status == 429) dailyLimit(body)?.let { usage?.learnDailyLimit(model, it) }
                    if (diagnoseHttp) throw ConnectionError(status, errorDetail(body, key))
                    checkStatus(status)
                }
                return connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    if (onChunk != null) {
                        readStream(reader, onChunk) { totalTokens = it }
                    } else {
                        val root = parseJson(readBody(reader, status))
                        totalTokens = root.totalTokens()
                        extractTranscript(root)
                    }
                }
            } catch (_: IOException) {
                throw VoiceError.NetworkError
            } finally {
                connection?.disconnect()
                counted?.let { day -> totalTokens?.let { usage?.recordTokens(model, day, it) } }
            }
        }
    }

    private fun readErrorBody(connection: HttpURLConnection, status: Int): String = try {
        connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { readBody(it, status) }.orEmpty()
    } catch (_: IOException) {
        ""
    } catch (_: VoiceError.ApiError) {
        ""
    }

    private fun errorDetail(body: String, key: String): String {
        val message = errorObject(body)?.optString("message").orEmpty()
            .replace(key, "", ignoreCase = true)
            .replace(URLEncoder.encode(key, "UTF-8"), "", ignoreCase = true)
            .replace(Regex("[\\p{Cc}\\p{Cf}\\s]+"), " ").trim()
        if (message.length <= 120) return message
        val prefix = message.take(117)
        val wordBreak = prefix.lastIndexOf(' ')
        return (if (wordBreak >= 90) prefix.take(wordBreak) else prefix).trimEnd() + "..."
    }

    private fun readBody(reader: BufferedReader, status: Int): String = buildString {
        val buffer = CharArray(4_096)
        while (true) {
            val count = reader.read(buffer)
            if (count < 0) break
            if (length + count > RESPONSE_LIMIT) throw VoiceError.ApiError(status)
            append(buffer, 0, count)
        }
    }

    private fun JSONObject.totalTokens() = optJSONObject("usageMetadata")?.optLong("totalTokenCount", -1)
        ?.takeIf { it >= 0 }

    private fun parseJson(body: String): JSONObject = try {
        JSONObject(body)
    } catch (_: JSONException) {
        throw VoiceError.ApiError(200)
    }

    private fun checkStatus(status: Int) {
        when (status) {
            401, 403 -> throw VoiceError.Unauthorized
            429 -> throw VoiceError.RateLimited
            !in 200..299 -> throw VoiceError.ApiError(status)
        }
    }

    internal fun dailyLimit(body: String): Int? {
        val error = errorObject(body) ?: return null
        val details = error.optJSONArray("details")
        var unclassifiedLimit: Int? = null
        var hasDailyQuota = false
        var hasOtherQuota = false
        for (index in 0 until (details?.length() ?: 0)) {
            val violations = details?.optJSONObject(index)?.optJSONArray("violations") ?: continue
            for (entry in 0 until violations.length()) {
                val violation = violations.optJSONObject(entry) ?: continue
                val quota = listOf("quotaId", "quotaMetric", "description").joinToString(" ") { violation.optString(it) }.trim()
                val value = violation.limit()
                when {
                    DAILY_REQUESTS.containsMatchIn(quota) -> {
                        if (value != null) return value
                        hasDailyQuota = true
                    }
                    quota.isEmpty() -> unclassifiedLimit = unclassifiedLimit ?: value
                    else -> hasOtherQuota = true
                }
            }
        }
        val message = error.optString("message")
        val messageLimit = NUMERIC_LIMIT.find(message)?.groupValues?.get(1)?.toIntOrNull()
        if (DAILY_REQUESTS.containsMatchIn(message)) return messageLimit ?: error.limit() ?: unclassifiedLimit
        if (hasOtherQuota || OTHER_QUOTA.containsMatchIn(message)) {
            return if (hasDailyQuota && !hasOtherQuota) error.limit() else null
        }
        return error.limit() ?: unclassifiedLimit ?: messageLimit
    }

    private fun JSONObject.limit() = (optString("quotaValue").ifEmpty { optString("limit") })
        .toIntOrNull()?.takeIf { it >= 0 }

    private fun errorObject(body: String): JSONObject? = try {
        val root = JSONObject(body)
        root.optJSONObject("error") ?: root
    } catch (_: JSONException) {
        null
    }

    internal companion object {
        const val RESPONSE_LIMIT = 1_000_000
        val TRANSCRIPT_WRAPPER_TAG = Regex("</?transcript>", RegexOption.IGNORE_CASE)
        val DAILY_REQUESTS = Regex("requests?.{0,45}(?:per.?day|daily)|(?:per.?day|daily).{0,45}requests?|\\bRPD\\b", RegexOption.IGNORE_CASE)
        val OTHER_QUOTA = Regex("per.?minute|\\b(?:RPM|TPM|TPD)\\b|tokens?", RegexOption.IGNORE_CASE)
        val NUMERIC_LIMIT = Regex("\\blimit\\s*[:=]\\s*(\\d+)\\b", RegexOption.IGNORE_CASE)

        internal fun stripTranscriptTags(text: String): String =
            TRANSCRIPT_WRAPPER_TAG.replace(text, "")
    }
}
