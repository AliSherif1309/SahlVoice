package com.sahl.voice

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

class GroqVoiceClientTest {
    private class Connection(url: URL, private val status: Int, private val body: String) : HttpURLConnection(url) {
        val sent = ByteArrayOutputStream()
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getOutputStream() = sent
        override fun getInputStream() = ByteArrayInputStream(body.toByteArray(Charsets.UTF_8))
    }

    @Test fun sendsBinaryMultipartAndSanitizedCappedPrompt() {
        lateinit var connection: Connection
        val client = GroqVoiceClient { Connection(it, 200, """{"text":"  Cairo Lab  "}""").also { c -> connection = c } }
        val audio = byteArrayOf(0, -1, 64, 13, 10)
        val glossary = " Cairo Lab, LIAISON XL،\nCairo Lab\n" + "ب".repeat(1_000)
        assertEquals("Cairo Lab", client.transcribe("test-key", GroqVoiceClient.DEFAULT_MODEL, DictationMode.CHAT, audio, glossary))
        assertEquals("/openai/v1/audio/transcriptions", connection.url.path)
        assertEquals("Bearer test-key", connection.getRequestProperty("Authorization"))
        assertFalse(connection.url.toString().contains("test-key"))
        assertFalse(connection.instanceFollowRedirects)
        assertEquals("POST", connection.requestMethod)
        val contentType = connection.getRequestProperty("Content-Type")
        assertTrue(contentType.startsWith("multipart/form-data; boundary="))
        val boundary = contentType.substringAfter("boundary=")
        val parts = connection.sent.toString(Charsets.ISO_8859_1.name()).split("--$boundary")
        assertEquals("", parts[0])
        assertEquals("\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.m4a\"\r\n" +
            "Content-Type: audio/mp4\r\n\r\n" + String(audio, Charsets.ISO_8859_1) + "\r\n", parts[1])
        assertEquals("\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\nwhisper-large-v3-turbo\r\n", parts[2])
        assertEquals("\r\nContent-Disposition: form-data; name=\"response_format\"\r\n\r\njson\r\n", parts[3])
        assertTrue(parts[4].startsWith("\r\nContent-Disposition: form-data; name=\"prompt\"\r\n\r\n"))
        val promptBytes = parts[4].substringAfter("\r\n\r\n").removeSuffix("\r\n").toByteArray(Charsets.ISO_8859_1)
        val prompt = String(promptBytes, Charsets.UTF_8)
        assertTrue(prompt.startsWith("Cairo Lab, LIAISON XL, ب"))
        assertFalse(prompt.contains("Cairo Lab, LIAISON XL, Cairo Lab"))
        assertTrue(promptBytes.size in 223..224)
        assertEquals("--\r\n", parts[5])
    }

    @Test fun translationUsesTranslationModelAndOmitsBlankPrompt() {
        lateinit var connection: Connection
        val client = GroqVoiceClient { Connection(it, 200, """{"text":"Hello"}""").also { c -> connection = c } }
        client.transcribe("key", GroqVoiceClient.DEFAULT_MODEL, DictationMode.TRANSLATE, byteArrayOf(0), " , \n،")
        assertEquals("/openai/v1/audio/translations", connection.url.path)
        val body = connection.sent.toString(Charsets.UTF_8.name())
        assertTrue(body.contains("\r\nwhisper-large-v3\r\n"))
        assertFalse(body.contains("name=\"prompt\""))
    }

    @Test fun mapsHttpErrorsAndRejectsMalformedOrEmptyText() {
        fun call(status: Int, body: String) = runCatching {
            GroqVoiceClient { Connection(it, status, body) }
                .transcribe("key", "model", DictationMode.FORMAL, byteArrayOf(0))
        }.exceptionOrNull()
        assertEquals(VoiceError.Unauthorized, call(401, "private error"))
        assertEquals(VoiceError.RateLimited, call(429, "private error"))
        assertEquals(VoiceError.ApiError(500), call(500, "private error"))
        assertEquals(VoiceError.ApiError(200), call(200, "bad JSON"))
        assertEquals(VoiceError.EmptyTranscript, call(200, """{"text":null}"""))
    }

    @Test fun testConnectionChecksModelWithoutUploadingAudio() {
        lateinit var connection: Connection
        val client = GroqVoiceClient { Connection(it, 200, "{}").also { c -> connection = c } }
        client.testConnection("key", GroqVoiceClient.DEFAULT_MODEL)
        assertEquals("GET", connection.requestMethod)
        assertEquals("/openai/v1/models/whisper-large-v3-turbo", connection.url.path)
        assertEquals(0, connection.sent.size())
    }
}
