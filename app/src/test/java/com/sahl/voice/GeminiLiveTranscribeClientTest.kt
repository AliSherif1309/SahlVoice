package com.sahl.voice

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.security.SecureRandom
import java.util.Base64

class GeminiLiveTranscribeClientTest {
    private class FixedRandom : SecureRandom() {
        override fun nextBytes(bytes: ByteArray) {
            for (i in bytes.indices) bytes[i] = (i + 1).toByte()
        }
    }

    private fun serverTextFrame(json: String): ByteArray {
        val payload = json.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write(0x81)
        when {
            payload.size <= 125 -> out.write(payload.size)
            payload.size <= 65_535 -> {
                out.write(126)
                out.write((payload.size ushr 8) and 0xFF)
                out.write(payload.size and 0xFF)
            }
            else -> fail("Payload too large")
        }
        out.write(payload)
        return out.toByteArray()
    }

    @Test fun setupPayloadIncludesModelModeLanguageAndVocabulary() {
        val json = JSONObject(
            GeminiLiveTranscribeClient.setupMessage(
                smartMode = true,
                languageCodes = listOf("ar-EG", "en-US"),
                glossary = "GitHub, Obtainium، GitHub"
            )
        )
        val setup = json.getJSONObject("setup")
        assertEquals("models/gemini-transcribe-live-1", setup.getString("model"))
        assertEquals(listOf("TEXT"), setup.getJSONObject("generationConfig").getJSONArray("responseModalities").let { arr ->
            List(arr.length()) { arr.getString(it) }
        })
        val tx = setup.getJSONObject("inputAudioTranscription")
        assertEquals("SMART", tx.getString("mode"))
        assertEquals(listOf("ar-EG", "en-US"), tx.getJSONArray("languageCodes").let { arr ->
            List(arr.length()) { arr.getString(it) }
        })
        assertEquals(listOf("GitHub", "Obtainium"), tx.getJSONArray("customVocabulary").let { arr ->
            List(arr.length()) { arr.getString(it) }
        })

        val autoVerbatim = JSONObject(
            GeminiLiveTranscribeClient.setupMessage(smartMode = false, languageCodes = emptyList(), glossary = "")
        ).getJSONObject("setup").getJSONObject("inputAudioTranscription")
        assertEquals("VERBATIM", autoVerbatim.getString("mode"))
        assertFalse(autoVerbatim.has("languageCodes"))
        assertFalse(autoVerbatim.has("customVocabulary"))
    }

    @Test fun audioChunkAndEndMessagesMatchLiveProtocol() {
        val pcm = byteArrayOf(1, 2, 3, 4)
        val chunk = JSONObject(GeminiLiveTranscribeClient.audioChunkMessage(pcm))
        val audio = chunk.getJSONObject("realtimeInput").getJSONObject("audio")
        assertEquals("audio/pcm;rate=16000", audio.getString("mimeType"))
        assertArrayEquals(pcm, Base64.getDecoder().decode(audio.getString("data")))

        val end = JSONObject(GeminiLiveTranscribeClient.audioStreamEndMessage())
        assertTrue(end.getJSONObject("realtimeInput").getBoolean("audioStreamEnd"))
    }

    @Test fun sessionBuffersUntilSetupCompleteAndHandlesSmartUpdates() {
        val random = FixedRandom()
        val keyBytes = ByteArray(16).also { random.nextBytes(it) }
        val wsKey = Base64.getEncoder().encodeToString(keyBytes)
        val accept = GeminiLiveWebSocket.expectedAccept(wsKey)

        val serverOut = PipedOutputStream()
        val clientIn = PipedInputStream(serverOut)
        val clientOut = ByteArrayOutputStream()

        serverOut.write(
            ("HTTP/1.1 101 Switching Protocols\r\n" +
                "Sec-WebSocket-Accept: $accept\r\n\r\n").toByteArray(Charsets.US_ASCII)
        )
        serverOut.flush()

        val ws = GeminiLiveWebSocket.connect(
            uri = java.net.URI(GeminiLiveTranscribeClient.LIVE_WS_URL),
            connector = { _, _, _, _ -> GeminiLiveWebSocket.Streams(clientIn, clientOut, Closeable { clientIn.close() }) },
            random = FixedRandom()
        )
        val updates = mutableListOf<String>()
        val client = GeminiLiveTranscribeClient()
        val session = client.Session(
            ws,
            smartMode = true,
            listener = object : GeminiLiveTranscribeClient.Listener {
                override fun onTranscriptUpdate(previewText: String) {
                    updates.add(previewText)
                }

                override fun onError(error: VoiceError) {}
            }
        )
        session.start()

        // Send audio before setupComplete — should be buffered, not dropped.
        session.sendAudio(byteArrayOf(10, 20, 30, 40))

        serverOut.write(serverTextFrame("""{"setupComplete":{}}"""))
        serverOut.write(serverTextFrame("""{"serverContent":{"interimInputTranscription":{"text":"أعمل"}}}"""))
        serverOut.write(serverTextFrame("""{"serverContent":{"inputTranscription":{"text":"أعمل update على GitHub."}}}"""))
        serverOut.write(serverTextFrame("""{"serverContent":{"turnComplete":true}}"""))
        serverOut.flush()

        val result = session.finishAndAwait(timeoutMs = 2_000)
        assertEquals("أعمل update على GitHub.", result)
        assertEquals(listOf("أعمل", "أعمل update على GitHub."), updates)
    }
}
