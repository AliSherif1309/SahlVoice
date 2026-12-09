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
            assertEquals(0.2,root.getJSONObject("generationConfig").getDouble("temperature"),0.0001)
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
    private class Connection(url: URL, private val code: Int = 200): HttpURLConnection(url) {
        val output = ByteArrayOutputStream()
        var disconnected = false
        override fun connect() {}
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getOutputStream() = output
        override fun getResponseCode() = code
        override fun getInputStream() = ByteArrayInputStream("""{"candidates":[{"content":{"parts":[{"text":"OK"}]}}]}""".toByteArray())
        override fun getErrorStream() = ByteArrayInputStream("secret server error".toByteArray())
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
}
