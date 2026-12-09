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
            assertEquals(mode.instruction(),root.getJSONObject("system_instruction").getJSONArray("parts").getJSONObject(0).getString("text"))
            val config = root.getJSONObject("generationConfig")
            assertEquals(0.2, config.getDouble("temperature"), 0.0001)
            assertEquals(0, config.getJSONObject("thinkingConfig").getInt("thinkingBudget"))
            assertEquals("secret",request.headers["x-goog-api-key"])
            assertEquals("application/json",request.headers["Content-Type"])
            assertNull(request.url.query); assertFalse(request.url.toString().contains("secret"))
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

    @Test fun thinkingRejectionRetriesOnceAndTracksBothConnectionTestRequests() {
        val attempts = mutableListOf<Connection>()
        val rejected = """{"error":{"message":"Unknown name \"thinkingConfig\" at generation_config."}}"""
        val successful = """{"candidates":[{"content":{"parts":[{"text":"OK"}]}}],"usageMetadata":{"totalTokenCount":13}}"""
        val transport = GeminiVoiceClient { url ->
            (if (attempts.isEmpty()) Connection(url, 400, rejected) else Connection(url, 200, successful))
                .also(attempts::add)
        }
        val usage = GeminiUsageTracker(InMemoryVoicePreferences().prefs)
        assertEquals("OK", transport.testConnection("test-key", "custom", DictationMode.CHAT, usage))
        assertEquals(GeminiUsageTracker.DailyUsage(2, 13, null), usage.usage("custom"))
        assertEquals(2, attempts.size)
        val configs = attempts.map { JSONObject(it.output.toString("UTF-8")).getJSONObject("generationConfig") }
        assertTrue(configs.first().has("thinkingConfig"))
        assertFalse(configs.last().has("thinkingConfig"))
        assertTrue(attempts.all { it.url.path.endsWith(":generateContent") && it.disconnected })
    }

    @Test fun unrelated400DoesNotRetryAndRepeatedThinkingRejectionStopsAfterOneRetry() {
        listOf("Audio is invalid" to 1, "Thinking budget is not supported" to 2).forEach { (message, expected) ->
            var attempts = 0
            val transport = GeminiVoiceClient {
                attempts++
                Connection(it, 400, JSONObject().put("error", JSONObject().put("message", message)).toString())
            }
            fails<VoiceError.ApiError> { transport.generate("key", "custom", DictationMode.CHAT) }
            assertEquals(expected, attempts)
        }
    }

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
        fails<VoiceError.RateLimited> { transport.testConnection("key", "flash", DictationMode.CHAT, usage) }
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
}
