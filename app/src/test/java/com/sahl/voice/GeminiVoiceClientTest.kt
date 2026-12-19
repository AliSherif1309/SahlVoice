package com.sahl.voice

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

class GeminiVoiceClientTest {
    private val client = GeminiVoiceClient()
    private val success = """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"Hello "},{"text":"world"}]}}]}"""
    private inline fun <reified T: Throwable> fails(block: () -> Unit) {
        try { block(); fail("Expected ${T::class.java.simpleName}") }
        catch (e: Throwable) { if (e !is T) throw e }
    }
    @Test fun audioPayloadContainsModeAndBase64() {
        val audio = byteArrayOf(0,1,2,127,-1)
        DictationMode.entries.forEach { mode ->
            val request = client.request("secret","gemini-3.5-flash-lite",mode,audio)
            val root = JSONObject(request.body)
            val parts = root.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
            val inline = parts.getJSONObject(0).getJSONObject("inline_data")
            assertEquals("audio/mp4",inline.getString("mime_type"))
            assertArrayEquals(audio,Base64.getDecoder().decode(inline.getString("data")))
            val prompt = root.getJSONObject("system_instruction").getJSONArray("parts").getJSONObject(0).getString("text")
            assertEquals(mode.instruction(), prompt)
            assertTrue(prompt.contains("always write it in English (Latin script)"))
            assertTrue(prompt.contains("Never transliterate spoken English words into Arabic letters."))
            val config = root.getJSONObject("generationConfig")
            assertEquals(0.0, config.getDouble("temperature"), 0.0)
            assertEquals(0, config.getJSONObject("thinkingConfig").getInt("thinkingBudget"))
            assertEquals("secret",request.headers["x-goog-api-key"])
            assertEquals("application/json",request.headers["Content-Type"])
            assertNull(request.url.query); assertFalse(request.url.toString().contains("secret"))
        }
    }
    @Test fun chatAudioPromptPreservesSpokenWordsAndCodeSwitching() {
        val request = client.request(
            "key", "gemini-3.5-flash-lite", DictationMode.CHAT, byteArrayOf(1), streaming = true
        )
        val prompt = JSONObject(request.body).getJSONObject("system_instruction")
            .getJSONArray("parts").getJSONObject(0).getString("text")

        assertTrue(prompt.contains("Faithfully transcribe the exact spoken words"))
        assertTrue(prompt.contains("Egyptian Arabic, other Arabic, or English"))
        assertTrue(prompt.contains("Arabic-English code-switching"))
        assertTrue(prompt.contains(
            "Never replace a spoken word, proper noun, or kinship term with a more common word, idiom, or phrase."
        ))
        assertTrue(prompt.contains("Preserve the original meaning and spoken terms"))
        assertTrue(prompt.contains("Output ONLY the final transcript. No quotes, markdown, commentary or preamble."))
    }

    @Test fun latinScriptRuleSurvivesStreamingAndGlossaryInEveryMode() {
        for (mode in DictationMode.entries) for (streaming in listOf(false, true)) {
            val request = client.request("key", "model", mode, byteArrayOf(1), "GitHub", streaming)
            val prompt = JSONObject(request.body).getJSONObject("system_instruction")
                .getJSONArray("parts").getJSONObject(0).getString("text")
            assertTrue(prompt.contains("always write it in English (Latin script)"))
            assertTrue(prompt.contains("Never transliterate spoken English words into Arabic letters."))
            listOf("update", "GitHub", "Flash Lite", "Obtainium").forEach { assertTrue(prompt.contains(it)) }
        }
    }

    @Test fun glossaryIsAppendedAsSpellingPreferencesOnlyForAudio() {
        fun instruction(audio: ByteArray?) = JSONObject(
            client.request("key", "model", DictationMode.CHAT, audio, " LIAISON XL،\nsahl, LIAISON XL ").body
        ).getJSONObject("system_instruction").getJSONArray("parts").getJSONObject(0).getString("text")
        assertEquals("Return only OK.", instruction(null))
        val actual = instruction(byteArrayOf(1))
        assertTrue(actual.startsWith(DictationMode.CHAT.instruction()))
        assertTrue(actual.endsWith("""["LIAISON XL","sahl"]"""))
    }

    @Test fun referenceAudioAddsVoiceProfilePartsAndIsolationInstruction() {
        val ref = byteArrayOf(10, 20, 30)
        val audio = byteArrayOf(40, 50, 60)
        val request = client.request(
            key = "key",
            model = "gemini-3.5-flash-lite",
            mode = DictationMode.CHAT,
            audio = audio,
            referenceAudio = ref,
            foregroundOnly = true
        )
        val root = JSONObject(request.body)
        val parts = root.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals(4, parts.length())
        assertTrue(parts.getJSONObject(0).getString("text").contains("Reference voice sample"))
        assertArrayEquals(ref, Base64.getDecoder().decode(parts.getJSONObject(1).getJSONObject("inline_data").getString("data")))
        assertTrue(parts.getJSONObject(2).getString("text").contains("Dictation audio"))
        assertArrayEquals(audio, Base64.getDecoder().decode(parts.getJSONObject(3).getJSONObject("inline_data").getString("data")))
        val prompt = root.getJSONObject("system_instruction").getJSONArray("parts").getJSONObject(0).getString("text")
        assertTrue(prompt.contains("Always write spoken Arabic in Arabic script"))
        assertTrue(prompt.contains("ignore the language and words spoken in the reference sample"))
        assertTrue(prompt.contains("Transcribe ONLY speech spoken by the primary speaker"))
    }

    @Test fun voiceEditRequestIncludesSourceTextAudioAndEditInstruction() {
        val audio = byteArrayOf(7, 8, 9)
        val request = client.request(
            key = "key",
            model = "gemini-3.5-flash-lite",
            mode = DictationMode.CHAT,
            audio = audio,
            sourceText = "The meeting is at 2 PM.",
            glossary = "Sahl"
        )
        val root = JSONObject(request.body)
        val parts = root.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals(3, parts.length())
        assertTrue(parts.getJSONObject(0).getString("text").contains("The meeting is at 2 PM."))
        assertArrayEquals(audio, Base64.getDecoder().decode(parts.getJSONObject(1).getJSONObject("inline_data").getString("data")))
        val prompt = root.getJSONObject("system_instruction").getJSONArray("parts").getJSONObject(0).getString("text")
        assertTrue(prompt.contains("Apply the user's spoken editing"))
        assertTrue(prompt.contains("""["Sahl"]"""))
    }

    @Test fun dictationLanguageHintIsIncludedWhenSpecified() {
        val request = client.request(
            key = "key",
            model = "gemini-3.5-flash-lite",
            mode = DictationMode.CHAT,
            audio = byteArrayOf(1, 2, 3),
            dictationLanguage = DictationLanguage.AR_EG_EN
        )
        val prompt = JSONObject(request.body).getJSONObject("system_instruction")
            .getJSONArray("parts").getJSONObject(0).getString("text")
        assertTrue(prompt.contains("Egyptian Arabic (in Arabic script) and English (in Latin script)"))
    }

    @Test fun foregroundOnlyWithoutProfileAddsClosestSpeakerRule() {
        val request = client.request(
            key = "key",
            model = "gemini-3.5-flash-lite",
            mode = DictationMode.CHAT,
            audio = byteArrayOf(1, 2, 3),
            foregroundOnly = true
        )
        val root = JSONObject(request.body)
        val parts = root.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals(2, parts.length())
        val prompt = root.getJSONObject("system_instruction").getJSONArray("parts").getJSONObject(0).getString("text")
        assertTrue(prompt.contains("Transcribe only the closest foreground speaker"))
    }

    @Test fun modelCannotInjectUrlOrQuery() {
        listOf("bad?key=x","../other","bad/model", "").forEach { model -> fails<VoiceError.ApiError> { client.request("secret",model,DictationMode.CHAT) } }
        fails<VoiceError.MissingApiKey> { client.request(" ","model",DictationMode.CHAT) }
        fails<VoiceError.Unauthorized> { client.request("bad\r\nheader","model",DictationMode.CHAT) }
    }
    @Test fun responseJoinsPartsAndExcludesThoughts() {
        assertEquals("Hello world",client.extract(200,success))
        assertEquals("final",client.extract(200,"""{"candidates":[{"content":{"parts":[{"text":"private","thought":true},{"text":"final"}]}}]}"""))
    }
    @Test fun typedHttpAndInvalidResponseErrors() {
        fails<VoiceError.Unauthorized> { client.extract(401,"") }
        fails<VoiceError.Unauthorized> { client.extract(403,"") }
        fails<VoiceError.RateLimited> { client.extract(429,"") }
        fails<VoiceError.ApiError> { client.extract(503,"server body") }
        fails<VoiceError.ApiError> { client.extract(200,"invalid json") }
        listOf("{}","{\"candidates\":[]}","""{"candidates":[{"content":{"parts":[{"text":" "}]}}]}""").forEach {
            fails<VoiceError.EmptyTranscript> { client.extract(200,it) }
        }
        fails<VoiceError.ApiError> { client.extract(200,"""{"candidates":[{"finishReason":"MAX_TOKENS","content":{"parts":[{"text":"partial"}]}}]}""") }
    }
    private class Connection(
        url: URL,
        private val code: Int = 200,
        private val body: String = """{"candidates":[{"content":{"parts":[{"text":"OK"}]}}]}"""
    ) : HttpURLConnection(url) {
        val output = ByteArrayOutputStream()
        var disconnected = false
        override fun connect() {}
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getOutputStream() = output
        override fun getResponseCode() = code
        override fun getInputStream() = ByteArrayInputStream(body.toByteArray())
        override fun getErrorStream() = ByteArrayInputStream(body.toByteArray())
    }
    @Test fun actualTransportUsesHeadersTimeoutsAndDisablesRedirects() {
        lateinit var connection: Connection
        val transport = GeminiVoiceClient { Connection(it).also { c -> connection = c } }
        assertEquals("OK",transport.generate("test-key","model",DictationMode.CHAT))
        assertEquals("test-key",connection.getRequestProperty("x-goog-api-key"))
        assertEquals("POST",connection.requestMethod)
        assertEquals(15_000,connection.connectTimeout); assertEquals(30_000,connection.readTimeout)
        assertFalse(connection.instanceFollowRedirects); assertTrue(connection.disconnected)
        assertNull(connection.url.query)
        assertFalse(JSONObject(connection.output.toString("UTF-8")).getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).has("inline_data"))
    }
    @Test fun ioFailureMapsToNetworkAndClosesConnection() {
        val broken = GeminiVoiceClient { throw java.io.IOException("private detail") }
        fails<VoiceError.NetworkError> { broken.generate("key","model",DictationMode.CHAT) }
    }

    @Test fun streamingDeliversChunksAsDeltasAndSavesOnlyFinalUsage() {
        val events = """
            : heartbeat

            data: {"candidates":[{"content":{"parts":[{"text":"hidden","thought":true},{"text":"Hello"}]}}],"usageMetadata":{"totalTokenCount":20}}

            data: {"candidates":[{"content":{"parts":[{"text":" "}]}}]}

            data: {"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"world"}]}}]}

            data: {"usageMetadata":{"totalTokenCount":34}}
        """.trimIndent()
        lateinit var connection: Connection
        val transport = GeminiVoiceClient { Connection(it, 200, events).also { c -> connection = c } }
        val usage = GeminiUsageTracker(InMemoryVoicePreferences().prefs)
        val chunks = mutableListOf<String>()
        val text = transport.stream("test-key", "model", DictationMode.CHAT, byteArrayOf(1), "", usage, chunks::add)

        assertEquals("Hello world", text)
        assertEquals(listOf("Hello", " ", "world"), chunks)
        assertEquals("/v1beta/models/model:streamGenerateContent", connection.url.path)
        assertEquals("alt=sse", connection.url.query)
        assertEquals("test-key", connection.getRequestProperty("x-goog-api-key"))
        assertEquals(GeminiUsageTracker.DailyUsage(1, 34, null), usage.usage("model"))
        assertTrue(connection.disconnected)
    }

    @Test fun lightweightConnectionTestOmitsThinkingAndTemperature() {
        lateinit var connection: Connection
        val transport = GeminiVoiceClient { Connection(it).also { c -> connection = c } }
        val usage = GeminiUsageTracker(InMemoryVoicePreferences().prefs)
        val model = "gemini-3.5-flash-lite"

        assertEquals("OK", transport.testConnection("test-key", model, DictationMode.CHAT, usage))
        assertNull(connection.config())
        assertEquals(1L, usage.usage(model).requestsToday)
    }

    @Test fun streamingRetriesAny400AndRemembersThinkingRejectionForThatModel() {
        val attempts = mutableListOf<Connection>()
        val events = "data: $success"
        val transport = GeminiVoiceClient { url ->
            (if (attempts.isEmpty()) Connection(url, 400, "Bad request") else Connection(url, 200, events))
                .also(attempts::add)
        }
        val usage = GeminiUsageTracker(InMemoryVoicePreferences().prefs)
        fun stream(model: String) = transport.stream("test-key", model, DictationMode.CHAT, byteArrayOf(1), "", usage) {}

        assertEquals("Hello world", stream("custom"))
        assertEquals("Hello world", stream("custom"))
        assertEquals("Hello world", stream("other"))
        assertEquals(4, attempts.size)
        assertEquals(listOf(true, false, false, true), attempts.map { it.config()?.has("thinkingConfig") })
        assertTrue(attempts.all { it.config()?.has("temperature") == true && it.disconnected })
        assertEquals(3L, usage.usage("custom").requestsToday)
    }

    @Test fun audioRemovesTemperatureAfterSecond400AndStopsAfterFinalAttempt() {
        listOf(200, 400).forEach { finalStatus ->
            val attempts = mutableListOf<Connection>()
            val transport = GeminiVoiceClient { url ->
                val status = if (attempts.size < 2) 400 else finalStatus
                Connection(url, status).also(attempts::add)
            }
            val generate = { transport.generate("test-key", "custom", DictationMode.CHAT, byteArrayOf(1)) }
            if (finalStatus == 200) assertEquals("OK", generate()) else fails<VoiceError.ApiError> { generate() }
            assertEquals(3, attempts.size)
            assertTrue(attempts[0].config()!!.has("thinkingConfig"))
            assertEquals(0.0, attempts[1].config()!!.getDouble("temperature"), 0.0)
            assertFalse(attempts[1].config()!!.has("thinkingConfig"))
            assertNull(attempts[2].config())
        }
    }

    @Test fun connectionErrorsKeepStatusAndSafeServerTextWithoutRetrying() {
        val key = "test-key"
        val usage = GeminiUsageTracker(InMemoryVoicePreferences().prefs)
        listOf(400, 403, 404, 429, 503).forEach { status ->
            var attempts = 0
            val body = JSONObject().put("error", JSONObject().put("message",
                "Model is unavailable. $key\nTemporary server detail. ".repeat(8))).toString()
            val transport = GeminiVoiceClient { url ->
                attempts++
                Connection(url, status, body)
            }
            val error = assertThrows(GeminiVoiceClient.ConnectionError::class.java) {
                transport.testConnection(key, "custom", DictationMode.CHAT, usage)
            }
            assertEquals(status, error.status)
            assertTrue(error.message!!.startsWith("HTTP $status: Model is unavailable."))
            assertFalse(error.detail.contains(key))
            assertFalse(error.detail.contains('\n'))
            assertTrue(error.detail.length <= 120)
            assertTrue(error.detail.endsWith("..."))
            assertEquals(1, attempts)
        }
    }

    @Test fun connectionErrorWithNonJsonBodyDisplaysOnlyTheStatus() {
        val transport = GeminiVoiceClient { Connection(it, 502, "<html>test-key</html>") }
        val usage = GeminiUsageTracker(InMemoryVoicePreferences().prefs)
        val error = assertThrows(GeminiVoiceClient.ConnectionError::class.java) {
            transport.testConnection("test-key", "custom", DictationMode.CHAT, usage)
        }
        assertEquals("HTTP 502", error.message)
    }

    private fun Connection.config() = JSONObject(output.toString("UTF-8")).optJSONObject("generationConfig")

    @Test fun recordsDailyQuotaOn429AndIgnoresMinuteAndTokenCaps() {
        val body = """
            {"error":{"message":"Quota exceeded","details":[{"violations":[
              {"quotaId":"GenerateRequestsPerMinutePerProjectPerModel-FreeTier","quotaValue":"5"},
              {"quotaId":"GenerateContentInputTokensPerDayPerModel-FreeTier","quotaValue":"20000"},
              {"quotaId":"GenerateRequestsPerDayPerProjectPerModel-FreeTier","quotaValue":"20"}
            ]}]}}
        """.trimIndent()
        val transport = GeminiVoiceClient { Connection(it, 429, body) }
        val usage = GeminiUsageTracker(InMemoryVoicePreferences().prefs)
        usage.setCustomDailyLimit("flash", 90)
        val error = assertThrows(GeminiVoiceClient.ConnectionError::class.java) {
            transport.testConnection("key", "flash", DictationMode.CHAT, usage)
        }
        assertEquals("HTTP 429: Quota exceeded", error.message)
        assertEquals(GeminiUsageTracker.DailyUsage(1, 0, 20), usage.usage("flash"))
        assertEquals(32, client.dailyLimit("""{"error":{"message":"Daily requests exceeded, limit: 32"}}"""))
        assertEquals(40, client.dailyLimit("""{"error":{"quotaValue":"40"}}"""))
        assertNull(client.dailyLimit("""{"error":{"message":"Requests per minute limit: 8"}}"""))
    }

    @Test fun aTruncatedStreamSurfacesAnErrorAfterDeliveringAvailableText() {
        val chunks = mutableListOf<String>()
        val partial = """data: {"candidates":[{"content":{"parts":[{"text":"partial"}]}}]}"""
        fails<VoiceError.NetworkError> { client.readStream(partial.reader().buffered(), chunks::add) {} }
        assertEquals(listOf("partial"), chunks)
    }

    @Test fun wavMimeTypeAndTextTransformBuildExpectedPayloads() {
        val wavReq = client.request("key", "model", DictationMode.CHAT, byteArrayOf(1, 2), mimeType = "audio/wav")
        val wavInline = JSONObject(wavReq.body).getJSONArray("contents").getJSONObject(0)
            .getJSONArray("parts").getJSONObject(0).getJSONObject("inline_data")
        assertEquals("audio/wav", wavInline.getString("mime_type"))

        val sse = "data: {\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\"Please send the update.\"}]}}]}\n\n"
        lateinit var captured: Connection
        val transport = GeminiVoiceClient { Connection(it, 200, sse).also { c -> captured = c } }
        val usage = GeminiUsageTracker(InMemoryVoicePreferences().prefs)
        val chunks = mutableListOf<String>()
        val out = transport.streamTextTransform(
            "key", "gemini-3.5-flash-lite", DictationMode.FORMAL,
            "ابعت الـ update لو سمحت", "GitHub", usage
        ) { chunks.add(it) }
        assertEquals("Please send the update.", out)
        assertEquals(listOf("Please send the update."), chunks)
        val sentRoot = JSONObject(captured.output.toString("UTF-8"))
        val sentText = sentRoot.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
        assertEquals("<transcript>\nابعت الـ update لو سمحت\n</transcript>", sentText)
        assertEquals(0, sentRoot.getJSONObject("generationConfig").getJSONObject("thinkingConfig").getInt("thinkingBudget"))
    }

    @Test fun fillerOmissionRuleIsIncludedByDefaultAndOptional() {
        for (mode in DictationMode.entries) {
            val defaultAudio = JSONObject(client.request("key", "model", mode, byteArrayOf(1)).body)
                .getJSONObject("system_instruction").getJSONArray("parts").getJSONObject(0).getString("text")
            assertTrue(defaultAudio.contains("Omit vocal hesitation fillers"))

            val verbatimAudio = JSONObject(client.request("key", "model", mode, byteArrayOf(1), removeFillers = false).body)
                .getJSONObject("system_instruction").getJSONArray("parts").getJSONObject(0).getString("text")
            assertFalse(verbatimAudio.contains("Omit vocal hesitation fillers"))

            val defaultText = JSONObject(client.request("key", "model", mode, sourceText = "uh hello").body)
                .getJSONObject("system_instruction").getJSONArray("parts").getJSONObject(0).getString("text")
            assertTrue(defaultText.contains("Omit vocal hesitation fillers"))

            val verbatimText = JSONObject(client.request("key", "model", mode, sourceText = "uh hello", removeFillers = false).body)
                .getJSONObject("system_instruction").getJSONArray("parts").getJSONObject(0).getString("text")
            assertFalse(verbatimText.contains("Omit vocal hesitation fillers"))
        }
    }
}
