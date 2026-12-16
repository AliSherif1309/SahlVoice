package com.sahl.voice

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.URI
import java.security.SecureRandom

class GeminiLiveWebSocketTest {
    private class FixedRandom : SecureRandom() {
        override fun nextBytes(bytes: ByteArray) {
            for (i in bytes.indices) bytes[i] = (i + 1).toByte()
        }
    }

    private fun serverFrame(opcode: Int, payload: ByteArray, fin: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((if (fin) 0x80 else 0x00) or (opcode and 0x0F))
        val len = payload.size
        when {
            len <= 125 -> out.write(len)
            len <= 65_535 -> {
                out.write(126)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> fail("Test payload too large")
        }
        out.write(payload)
        return out.toByteArray()
    }

    private fun unmaskClientFrame(bytes: ByteArray): Pair<Int, ByteArray> {
        val opcode = bytes[0].toInt() and 0x0F
        val b1 = bytes[1].toInt() and 0xFF
        assertTrue((b1 and 0x80) != 0)
        var offset = 2
        var len = b1 and 0x7F
        if (len == 126) {
            len = ((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)
            offset = 4
        }
        val mask = bytes.copyOfRange(offset, offset + 4)
        offset += 4
        val payload = ByteArray(len)
        for (i in 0 until len) {
            payload[i] = (bytes[offset + i].toInt() xor mask[i % 4].toInt()).toByte()
        }
        return opcode to payload
    }

    @Test fun handshakeSendsHeaderKeyAndDecodesFramesIncludingPingAndFragments() {
        val random = FixedRandom()
        val keyBytes = ByteArray(16).also { random.nextBytes(it) }
        val wsKey = java.util.Base64.getEncoder().encodeToString(keyBytes)
        val accept = GeminiLiveWebSocket.expectedAccept(wsKey)

        val response = ByteArrayOutputStream()
        response.write(
            ("HTTP/1.1 101 Switching Protocols\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Accept: $accept\r\n\r\n").toByteArray(Charsets.US_ASCII)
        )
        response.write(serverFrame(0x9, "hi".toByteArray()))
        response.write(serverFrame(0x1, "{\"part\":".toByteArray(), fin = false))
        response.write(serverFrame(0x0, "1}".toByteArray(), fin = true))
        response.write(serverFrame(0x8, byteArrayOf(0x03, 0xE8.toByte())))

        val sent = ByteArrayOutputStream()
        val ws = GeminiLiveWebSocket.connect(
            uri = URI("wss://example.com/ws/test"),
            headers = mapOf("x-goog-api-key" to "secret-key"),
            connector = { _, _, _, _ ->
                GeminiLiveWebSocket.Streams(ByteArrayInputStream(response.toByteArray()), sent, Closeable {})
            },
            random = FixedRandom()
        )

        assertEquals("{\"part\":1}", ws.readMessage())
        assertNull(ws.readMessage())

        val sentText = sent.toByteArray().toString(Charsets.ISO_8859_1)
        assertTrue(sentText.contains("GET /ws/test HTTP/1.1\r\n"))
        assertTrue(sentText.contains("x-goog-api-key: secret-key\r\n"))
        assertFalse(sentText.contains("?key="))
    }

    @Test fun sendTextMasksPayloadAndMapsHttpErrors() {
        val random = FixedRandom()
        val keyBytes = ByteArray(16).also { random.nextBytes(it) }
        val wsKey = java.util.Base64.getEncoder().encodeToString(keyBytes)
        val accept = GeminiLiveWebSocket.expectedAccept(wsKey)

        val response = ("HTTP/1.1 101 Switching Protocols\r\n" +
            "Sec-WebSocket-Accept: $accept\r\n\r\n").toByteArray(Charsets.US_ASCII)
        val sent = ByteArrayOutputStream()

        val ws = GeminiLiveWebSocket.connect(
            uri = URI("wss://example.com/ws"),
            connector = { _, _, _, _ ->
                GeminiLiveWebSocket.Streams(ByteArrayInputStream(response), sent, Closeable {})
            },
            random = FixedRandom()
        )
        val handshakeSize = sent.size()
        ws.sendText("hello world")
        val frameBytes = sent.toByteArray().copyOfRange(handshakeSize, sent.size())
        val (opcode, payload) = unmaskClientFrame(frameBytes)
        assertEquals(0x1, opcode)
        assertEquals("hello world", payload.toString(Charsets.UTF_8))

        fun connectWithStatus(code: Int): Throwable? = runCatching {
            GeminiLiveWebSocket.connect(
                uri = URI("wss://example.com/ws"),
                connector = { _, _, _, _ ->
                    GeminiLiveWebSocket.Streams(
                        ByteArrayInputStream("HTTP/1.1 $code Err\r\n\r\n".toByteArray(Charsets.US_ASCII)),
                        ByteArrayOutputStream(),
                        Closeable {}
                    )
                }
            )
        }.exceptionOrNull()

        assertSame(VoiceError.Unauthorized, connectWithStatus(401))
        assertSame(VoiceError.RateLimited, connectWithStatus(429))
        assertEquals(VoiceError.ApiError(503), connectWithStatus(503))
    }

    @Test fun closeWithPolicyCodeThrowsCloseException() {
        val random = FixedRandom()
        val keyBytes = ByteArray(16).also { random.nextBytes(it) }
        val wsKey = java.util.Base64.getEncoder().encodeToString(keyBytes)
        val accept = GeminiLiveWebSocket.expectedAccept(wsKey)

        val serverOut = PipedOutputStream()
        val clientIn = PipedInputStream(serverOut)
        serverOut.write(
            ("HTTP/1.1 101 Switching Protocols\r\n" +
                "Sec-WebSocket-Accept: $accept\r\n\r\n").toByteArray(Charsets.US_ASCII)
        )
        // 1008 policy violation
        serverOut.write(serverFrame(0x8, byteArrayOf(0x03, 0xF0.toByte()) + "bad key".toByteArray()))
        serverOut.flush()

        val ws = GeminiLiveWebSocket.connect(
            uri = URI("wss://example.com/ws"),
            connector = { _, _, _, _ ->
                GeminiLiveWebSocket.Streams(clientIn, ByteArrayOutputStream(), Closeable {})
            },
            random = FixedRandom()
        )
        val err = runCatching { ws.readMessage() }.exceptionOrNull()
        assertTrue(err is GeminiLiveWebSocket.CloseException)
        assertEquals(1008, (err as GeminiLiveWebSocket.CloseException).code)
    }
}
