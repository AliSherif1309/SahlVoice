package com.sahl.voice

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

enum class DictationLanguage(val label: Int, val codes: List<String>) {
    AUTO(R.string.lang_auto, emptyList()),
    AR_EG_EN(R.string.lang_ar_eg_en, listOf("ar-EG", "en-US")),
    AR_EN(R.string.lang_ar_en, listOf("ar", "en")),
    AR_ONLY(R.string.lang_ar_only, listOf("ar-EG")),
    EN_ONLY(R.string.lang_en_only, listOf("en-US"));

    /**
     * Returns explicit BCP-47 language hints for Gemini Live Transcribe.
     * Even when set to AUTO ("Arabic and English"), supplying Arabic + English hints
     * prevents live ASR from drifting into unrelated languages on short colloquial Arabic phrases.
     */
    fun effectiveLiveCodes(preferArabicFirst: Boolean): List<String> = when (this) {
        AUTO -> if (preferArabicFirst) listOf("ar-EG", "en-US") else listOf("en-US", "ar-EG")
        else -> codes
    }
}

internal class GeminiLiveTranscribeClient(
    private val connector: GeminiLiveWebSocket.Connector = GeminiLiveWebSocket.DEFAULT_CONNECTOR
) {
    interface Listener {
        fun onTranscriptUpdate(previewText: String)
        fun onError(error: VoiceError)
    }

    inner class Session internal constructor(
        private val socket: GeminiLiveWebSocket,
        private val smartMode: Boolean,
        private val voiceEdit: Boolean = false,
        private val listener: Listener
    ) {
        private val lock = Object()
        private val pendingAudio = ArrayDeque<ByteArray>()
        private val writeQueue = LinkedBlockingQueue<String>(MAX_QUEUED_WRITES)
        private val finishLatch = CountDownLatch(1)
        private var setupReady = false
        private var closed = false
        private var finishing = false
        private var finalReceivedAfterEnd = false
        private var receivedFinalTranscription = false
        private var finalizedText = ""
        private var interimText = ""
        private var sessionError: VoiceError? = null

        private val readerThread = Thread({
            readLoop()
        }, "SahlVoiceLiveReader").apply { isDaemon = true }

        private val writerThread = Thread({
            writeLoop()
        }, "SahlVoiceLiveWriter").apply { isDaemon = true }

        internal fun start() {
            readerThread.start()
            writerThread.start()
        }

        private fun writeLoop() {
            try {
                while (true) {
                    val payload = writeQueue.take()
                    if (payload === WRITE_SENTINEL) break
                    if (synchronized(lock) { closed }) break
                    socket.sendText(payload)
                }
            } catch (_: InterruptedException) {
                // Closing session.
            } catch (_: IOException) {
                fail(VoiceError.NetworkError)
            }
        }

        private fun enqueueWrite(message: String) {
            if (synchronized(lock) { closed }) return
            if (!writeQueue.offer(message)) {
                // Drop oldest queued audio frame if network stalls rather than blocking AudioRecord.
                writeQueue.poll()
                writeQueue.offer(message)
            }
        }

        fun sendAudio(pcm16kMono: ByteArray) {
            if (pcm16kMono.isEmpty()) return
            val chunk = pcm16kMono.copyOf()
            var sendNow = false
            synchronized(lock) {
                if (closed || finishing || sessionError != null) return
                if (!setupReady) {
                    if (pendingAudio.size < MAX_BUFFERED_CHUNKS) {
                        pendingAudio.addLast(chunk)
                    }
                    return
                }
                sendNow = true
            }
            if (sendNow) {
                enqueueWrite(audioChunkMessage(chunk))
            }
        }

        fun finishAndAwait(timeoutMs: Long = if (voiceEdit) 5_000 else 3_500): String {
            var shouldSendEnd = false
            var alreadyHasFinal = false
            synchronized(lock) {
                sessionError?.let { throw it }
                if (closed) {
                    if (voiceEdit && receivedFinalTranscription) return finalizedText
                    return combinedText().ifEmpty { throw VoiceError.EmptyTranscript }
                }
                finishing = true
                alreadyHasFinal = !voiceEdit && finalizedText.isNotEmpty() && interimText.isEmpty()
                shouldSendEnd = setupReady
            }
            if (shouldSendEnd) {
                enqueueWrite(endSignalMessage())
            }
            val waitMs = if (alreadyHasFinal) 600L else timeoutMs
            finishLatch.await(waitMs, TimeUnit.MILLISECONDS)
            close()
            synchronized(lock) {
                if (voiceEdit && receivedFinalTranscription) return finalizedText
                val text = combinedText()
                if (text.isNotEmpty()) return text
                sessionError?.let { throw it }
                throw VoiceError.EmptyTranscript
            }
        }

        fun close() {
            synchronized(lock) {
                if (closed) return
                closed = true
                pendingAudio.clear()
            }
            writeQueue.clear()
            writeQueue.offer(WRITE_SENTINEL)
            writerThread.interrupt()
            socket.closeGracefully()
            finishLatch.countDown()
        }

        private fun sendChunkSafely(chunk: ByteArray) {
            enqueueWrite(audioChunkMessage(chunk))
        }

        private fun readLoop() {
            try {
                while (true) {
                    val message = socket.readMessage() ?: break
                    handleServerMessage(message)
                }
                synchronized(lock) {
                    if (finishing) finishLatch.countDown()
                }
            } catch (closeError: GeminiLiveWebSocket.CloseException) {
                val mapped = when (closeError.code) {
                    1008 -> VoiceError.Unauthorized
                    1007 -> VoiceError.ApiError(400)
                    else -> VoiceError.NetworkError
                }
                fail(mapped)
            } catch (error: VoiceError) {
                fail(error)
            } catch (_: IOException) {
                val ignore = synchronized(lock) { closed }
                if (!ignore) fail(VoiceError.NetworkError)
            } catch (_: Exception) {
                val ignore = synchronized(lock) { closed }
                if (!ignore) fail(VoiceError.ApiError(200))
            } finally {
                finishLatch.countDown()
            }
        }

        internal fun handleServerMessage(rawJson: String) {
            val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return
            root.optJSONObject("error")?.let { error ->
                val code = error.optInt("code", 200)
                fail(
                    when (code) {
                        401, 403 -> VoiceError.Unauthorized
                        429 -> VoiceError.RateLimited
                        else -> VoiceError.ApiError(code)
                    }
                )
                return
            }

            if (root.has("setupComplete")) {
                val toFlush: List<ByteArray>
                var sendEndAfterFlush = false
                synchronized(lock) {
                    setupReady = true
                    toFlush = pendingAudio.toList()
                    pendingAudio.clear()
                    sendEndAfterFlush = finishing
                }
                if (voiceEdit) {
                    enqueueWrite(activityStartMessage())
                }
                toFlush.forEach(::sendChunkSafely)
                if (sendEndAfterFlush) {
                    enqueueWrite(endSignalMessage())
                }
            }

            val serverContent = root.optJSONObject("serverContent") ?: return
            var updatedText: String? = null
            var shouldCountDown = false

            synchronized(lock) {
                val inputTx = serverContent.optJSONObject("inputTranscription")
                if (inputTx != null) {
                    val finalized = inputTx.optString("text").trim()
                    if (voiceEdit) {
                        receivedFinalTranscription = true
                        finalizedText = finalized
                        interimText = ""
                        updatedText = finalized
                        if (finishing) {
                            finalReceivedAfterEnd = true
                            shouldCountDown = true
                        }
                    } else if (finalized.isNotEmpty()) {
                        finalizedText = if (smartMode) {
                            finalized
                        } else {
                            appendSegment(finalizedText, finalized)
                        }
                        interimText = ""
                        updatedText = combinedText()
                        if (finishing) {
                            finalReceivedAfterEnd = true
                            shouldCountDown = true
                        }
                    }
                }

                val interim = serverContent.optJSONObject("interimInputTranscription")
                    ?.optString("text")
                    ?.trim()
                    .orEmpty()
                if (interim.isNotEmpty()) {
                    interimText = interim
                    updatedText = combinedText()
                }

                if (finishing && (serverContent.optBoolean("turnComplete", false) ||
                        serverContent.optBoolean("generationComplete", false))
                ) {
                    if (finalReceivedAfterEnd || receivedFinalTranscription || combinedText().isNotEmpty()) {
                        shouldCountDown = true
                    }
                }
            }

            updatedText?.let { listener.onTranscriptUpdate(it) }
            if (shouldCountDown) finishLatch.countDown()
        }

        private fun endSignalMessage(): String =
            if (voiceEdit) activityEndMessage() else audioStreamEndMessage()

        private fun combinedText(): String = when {
            finalizedText.isEmpty() -> interimText
            interimText.isEmpty() -> finalizedText
            else -> "$finalizedText $interimText"
        }.trim()

        private fun appendSegment(existing: String, next: String): String {
            if (existing.isEmpty()) return next
            return "$existing $next"
        }

        private fun fail(error: VoiceError) {
            var notify = false
            synchronized(lock) {
                if (closed) return
                if (sessionError == null) {
                    sessionError = error
                    notify = !finishing
                }
            }
            finishLatch.countDown()
            if (notify) listener.onError(error)
        }
    }

    fun startSession(
        key: String,
        language: DictationLanguage,
        smartMode: Boolean,
        glossary: String,
        usage: GeminiUsageTracker? = null,
        sourceText: String? = null,
        overrideLanguageCodes: List<String>? = null,
        listener: Listener
    ): Session {
        if (key.isBlank()) throw VoiceError.MissingApiKey
        if (key.any { it.code < 33 || it.code > 126 }) throw VoiceError.Unauthorized
        val normalizedSource = normalizeSourceText(sourceText)
        val isVoiceEdit = normalizedSource != null
        val effectiveSmart = smartMode || isVoiceEdit
        usage?.recordRequest(MODEL_ID)
        val socket = try {
            GeminiLiveWebSocket.connect(
                uri = URI(LIVE_WS_URL),
                headers = mapOf("x-goog-api-key" to key),
                connector = connector
            )
        } catch (error: VoiceError) {
            throw error
        } catch (_: IOException) {
            throw VoiceError.NetworkError
        }
        try {
            socket.sendText(setupMessage(effectiveSmart, overrideLanguageCodes ?: language.codes, glossary, normalizedSource))
        } catch (_: IOException) {
            socket.close()
            throw VoiceError.NetworkError
        }
        return Session(socket, effectiveSmart, voiceEdit = isVoiceEdit, listener = listener).also { it.start() }
    }

    companion object {
        const val MODEL_ID = "gemini-transcribe-live-1"
        const val LIVE_WS_URL =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        private const val MAX_BUFFERED_CHUNKS = 60
        private const val MAX_QUEUED_WRITES = 80
        private val WRITE_SENTINEL = ""
        const val MAX_SOURCE_TEXT_BYTES = 60_000

        fun normalizeSourceText(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val bytes = raw.toByteArray(Charsets.UTF_8)
            if (bytes.size <= MAX_SOURCE_TEXT_BYTES) return raw
            var end = MAX_SOURCE_TEXT_BYTES
            // Avoid splitting a multi-byte UTF-8 sequence (continuation bytes are 10xxxxxx).
            while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) {
                end--
            }
            return String(bytes, 0, end, Charsets.UTF_8).ifBlank { null }
        }

        fun setupMessage(
            smartMode: Boolean,
            languageCodes: List<String>,
            glossary: String,
            sourceText: String? = null
        ): String {
            val normalizedSource = normalizeSourceText(sourceText)
            val effectiveSmart = smartMode || normalizedSource != null
            val transcriptionConfig = JSONObject()
                .put("mode", if (effectiveSmart) "SMART" else "VERBATIM")
            if (languageCodes.isNotEmpty()) {
                transcriptionConfig.put("languageCodes", JSONArray(languageCodes))
            }
            val terms = GlossaryHints.normalize(glossary).take(1_000)
            if (terms.isNotEmpty()) {
                transcriptionConfig.put("customVocabulary", JSONArray(terms))
            }
            if (normalizedSource != null) {
                transcriptionConfig.put("sourceText", normalizedSource)
            }
            val setup = JSONObject()
                .put("model", "models/$MODEL_ID")
                .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT")))
                .put("inputAudioTranscription", transcriptionConfig)
            if (normalizedSource != null) {
                setup.put(
                    "realtimeInputConfig",
                    JSONObject().put(
                        "automaticActivityDetection",
                        JSONObject().put("disabled", true)
                    )
                )
            }
            return JSONObject().put("setup", setup).toString()
        }

        fun activityStartMessage(): String =
            JSONObject().put(
                "realtimeInput",
                JSONObject().put("activityStart", JSONObject())
            ).toString()

        fun activityEndMessage(): String =
            JSONObject().put(
                "realtimeInput",
                JSONObject().put("activityEnd", JSONObject())
            ).toString()

        fun audioChunkMessage(pcm16kMono: ByteArray): String =
            JSONObject().put(
                "realtimeInput",
                JSONObject().put(
                    "audio",
                    JSONObject()
                        .put("mimeType", "audio/pcm;rate=16000")
                        .put("data", Base64.getEncoder().encodeToString(pcm16kMono))
                )
            ).toString()

        fun audioStreamEndMessage(): String =
            JSONObject().put(
                "realtimeInput",
                JSONObject().put("audioStreamEnd", true)
            ).toString()
    }
}
