package com.sahl.voice

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

internal class GeminiLiveWebSocket private constructor(
    private val input: BufferedInputStream,
    private val output: OutputStream,
    private val closeable: Closeable,
    private val random: SecureRandom = SecureRandom()
) : Closeable {

    data class Streams(
        val input: InputStream,
        val output: OutputStream,
        val closeable: Closeable
    )

    class CloseException(val code: Int, val reason: String) :
        IOException("WebSocket closed ($code): $reason")

    fun interface Connector {
        fun connect(host: String, port: Int, connectTimeoutMs: Int, readTimeoutMs: Int): Streams
    }

    private val writeLock = Any()
    @Volatile private var closed = false

    fun sendText(text: String) {
        sendFrame(OPCODE_TEXT, text.toByteArray(Charsets.UTF_8))
    }

    fun readMessage(): String? {
        val messageBuffer = ByteArrayOutputStream()
        var activeOpcode = -1
        while (true) {
            val b0 = input.read()
            if (b0 < 0) return null
            val fin = (b0 and 0x80) != 0
            val opcode = b0 and 0x0F

            val b1 = readByteOrThrow()
            val masked = (b1 and 0x80) != 0
            var length = (b1 and 0x7F).toLong()
            if (length == 126L) {
                length = ((readByteOrThrow() shl 8) or readByteOrThrow()).toLong()
            } else if (length == 127L) {
                length = 0L
                for (i in 0 until 8) {
                    length = (length shl 8) or readByteOrThrow().toLong()
                }
            }
            if (length < 0 || length > MAX_MESSAGE_BYTES) {
                throw IOException("Frame too large: $length")
            }

            val maskKey = if (masked) ByteArray(4).also { readFully(it) } else null
            val payload = ByteArray(length.toInt())
            readFully(payload)
            if (maskKey != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
                }
            }

            when (opcode) {
                OPCODE_PING -> {
                    runCatching { sendFrame(OPCODE_PONG, payload) }
                }
                OPCODE_PONG -> {
                    // Ignore unsolicited pongs.
                }
                OPCODE_CLOSE -> {
                    val code = if (payload.size >= 2) {
                        ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
                    } else 1000
                    val reason = if (payload.size > 2) {
                        String(payload, 2, payload.size - 2, Charsets.UTF_8)
                    } else ""
                    if (!closed) {
                        runCatching { sendCloseFrame(1000) }
                        close()
                    }
                    if (code != 1000 && code != 1001) {
                        throw CloseException(code, reason)
                    }
                    return null
                }
                OPCODE_TEXT, OPCODE_BINARY -> {
                    if (activeOpcode != -1) throw IOException("Unexpected non-continuation frame")
                    if (messageBuffer.size() + payload.size > MAX_MESSAGE_BYTES) {
                        throw IOException("Message too large")
                    }
                    messageBuffer.write(payload)
                    if (fin) return String(messageBuffer.toByteArray(), Charsets.UTF_8)
                    activeOpcode = opcode
                }
                OPCODE_CONTINUATION -> {
                    if (activeOpcode == -1) throw IOException("Unexpected continuation frame")
                    if (messageBuffer.size() + payload.size > MAX_MESSAGE_BYTES) {
                        throw IOException("Message too large")
                    }
                    messageBuffer.write(payload)
                    if (fin) return String(messageBuffer.toByteArray(), Charsets.UTF_8)
                }
                else -> throw IOException("Unsupported WebSocket opcode: $opcode")
            }
        }
    }

    private fun sendFrame(opcode: Int, payload: ByteArray) {
        synchronized(writeLock) {
            if (closed) throw IOException("WebSocket closed")
            val header = ByteArrayOutputStream(14)
            header.write(0x80 or (opcode and 0x0F))
            val len = payload.size
            when {
                len <= 125 -> header.write(0x80 or len)
                len <= 65_535 -> {
                    header.write(0x80 or 126)
                    header.write((len ushr 8) and 0xFF)
                    header.write(len and 0xFF)
                }
                else -> {
                    header.write(0x80 or 127)
                    val longLen = len.toLong()
                    for (shift in 56 downTo 0 step 8) {
                        header.write(((longLen ushr shift) and 0xFFL).toInt())
                    }
                }
            }
            val mask = ByteArray(4).also { random.nextBytes(it) }
            header.write(mask)
            val masked = ByteArray(len)
            for (i in 0 until len) {
                masked[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
            }
            output.write(header.toByteArray())
            output.write(masked)
            output.flush()
        }
    }

    private fun sendCloseFrame(code: Int) {
        val payload = byteArrayOf(((code ushr 8) and 0xFF).toByte(), (code and 0xFF).toByte())
        sendFrame(OPCODE_CLOSE, payload)
    }

    fun closeGracefully() {
        if (!closed) {
            runCatching { sendCloseFrame(1000) }
        }
        close()
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { closeable.close() }
    }

    private fun readByteOrThrow(): Int {
        val value = input.read()
        if (value < 0) throw EOFException("Unexpected end of WebSocket stream")
        return value
    }

    private fun readFully(target: ByteArray) {
        var offset = 0
        while (offset < target.size) {
            val read = input.read(target, offset, target.size - offset)
            if (read < 0) throw EOFException("Unexpected end of WebSocket stream")
            offset += read
        }
    }

    companion object {
        private const val OPCODE_CONTINUATION = 0x0
        private const val OPCODE_TEXT = 0x1
        private const val OPCODE_BINARY = 0x2
        private const val OPCODE_CLOSE = 0x8
        private const val OPCODE_PING = 0x9
        private const val OPCODE_PONG = 0xA
        private const val MAX_MESSAGE_BYTES = 1_000_000
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        val DEFAULT_CONNECTOR = Connector { host, port, connectTimeoutMs, readTimeoutMs ->
            val raw = Socket()
            raw.connect(InetSocketAddress(host, port), connectTimeoutMs)
            raw.soTimeout = readTimeoutMs
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val ssl = factory.createSocket(raw, host, port, true) as SSLSocket
            ssl.soTimeout = readTimeoutMs
            // Enforce TLS hostname verification (RFC 6125 / HTTPS endpoint identification).
            val sslParams = ssl.sslParameters
            sslParams.endpointIdentificationAlgorithm = "HTTPS"
            ssl.sslParameters = sslParams
            try {
                ssl.startHandshake()
                val verifier = HttpsURLConnection.getDefaultHostnameVerifier()
                if (!verifier.verify(host, ssl.session)) {
                    throw SSLHandshakeException("Hostname verification failed for $host")
                }
            } catch (error: Throwable) {
                runCatching { ssl.close() }
                throw error
            }
            Streams(ssl.inputStream, ssl.outputStream, ssl)
        }

        fun connect(
            uri: URI,
            headers: Map<String, String> = emptyMap(),
            connectTimeoutMs: Int = 10_000,
            readTimeoutMs: Int = 30_000,
            connector: Connector = DEFAULT_CONNECTOR,
            random: SecureRandom = SecureRandom()
        ): GeminiLiveWebSocket {
            require(uri.scheme == "wss") { "Only wss:// is supported" }
            val host = uri.host ?: throw IOException("Missing WebSocket host")
            val port = if (uri.port > 0) uri.port else 443
            val path = buildString {
                append(uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/")
                uri.rawQuery?.let { append('?').append(it) }
            }
            val streams = connector.connect(host, port, connectTimeoutMs, readTimeoutMs)
            try {
                val keyBytes = ByteArray(16).also { random.nextBytes(it) }
                val wsKey = Base64.getEncoder().encodeToString(keyBytes)
                val expectedAccept = expectedAccept(wsKey)

                val request = buildString {
                    append("GET ").append(path).append(" HTTP/1.1\r\n")
                    append("Host: ").append(if (uri.port > 0) "$host:$port" else host).append("\r\n")
                    append("Upgrade: websocket\r\n")
                    append("Connection: Upgrade\r\n")
                    append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
                    append("Sec-WebSocket-Version: 13\r\n")
                    headers.forEach { (name, value) ->
                        if (name.any { it == '\r' || it == '\n' } || value.any { it == '\r' || it == '\n' }) {
                            throw VoiceError.Unauthorized
                        }
                        append(name).append(": ").append(value).append("\r\n")
                    }
                    append("\r\n")
                }
                streams.output.write(request.toByteArray(Charsets.US_ASCII))
                streams.output.flush()

                val buffered = BufferedInputStream(streams.input, 8_192)
                val statusLine = readHttpLine(buffered)
                    ?: throw IOException("Empty WebSocket handshake response")
                val status = parseHttpStatus(statusLine)
                val responseHeaders = linkedMapOf<String, String>()
                while (true) {
                    val line = readHttpLine(buffered) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val name = line.substring(0, colon).trim().lowercase()
                        val value = line.substring(colon + 1).trim()
                        responseHeaders[name] = value
                    }
                }
                if (status != 101) {
                    when (status) {
                        401, 403 -> throw VoiceError.Unauthorized
                        429 -> throw VoiceError.RateLimited
                        else -> throw VoiceError.ApiError(status)
                    }
                }
                val accept = responseHeaders["sec-websocket-accept"]
                if (accept != expectedAccept) {
                    throw IOException("Invalid Sec-WebSocket-Accept header")
                }
                return GeminiLiveWebSocket(buffered, streams.output, streams.closeable, random)
            } catch (error: Throwable) {
                runCatching { streams.closeable.close() }
                throw error
            }
        }

        internal fun expectedAccept(wsKey: String): String {
            val digest = MessageDigest.getInstance("SHA-1")
                .digest((wsKey + WS_GUID).toByteArray(Charsets.US_ASCII))
            return Base64.getEncoder().encodeToString(digest)
        }

        private fun parseHttpStatus(statusLine: String): Int {
            val parts = statusLine.split(' ', limit = 3)
            return parts.getOrNull(1)?.toIntOrNull()
                ?: throw IOException("Malformed HTTP status line: $statusLine")
        }

        private fun readHttpLine(input: InputStream): String? {
            val bytes = ByteArrayOutputStream(128)
            var prev = -1
            while (true) {
                val next = input.read()
                if (next < 0) {
                    return if (bytes.size() == 0) null else bytes.toString(Charsets.ISO_8859_1.name())
                }
                if (next == '\n'.code) {
                    val raw = bytes.toByteArray()
                    val length = if (prev == '\r'.code && raw.isNotEmpty()) raw.size - 1 else raw.size
                    return String(raw, 0, length, Charsets.ISO_8859_1)
                }
                bytes.write(next)
                prev = next
            }
        }
    }
}
