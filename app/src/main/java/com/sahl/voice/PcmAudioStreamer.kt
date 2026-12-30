package com.sahl.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlin.math.sqrt

internal class AdaptiveVad(
    private val calibrationChunks: Int = 3,
    private val minSpeechLevel: Int = 12,
    private val maxSpeechLevel: Int = 48,
    private val snrMargin: Int = 8
) {
    private var samplesSeen = 0
    private var noiseSum = 0
    var noiseFloor: Int = 0
        private set
    var speechThreshold: Int = minSpeechLevel
        private set

    fun observe(level: Int): Boolean {
        if (samplesSeen < calibrationChunks) {
            noiseSum += level
            samplesSeen++
            noiseFloor = noiseSum / samplesSeen
            speechThreshold = (noiseFloor + snrMargin).coerceIn(minSpeechLevel, maxSpeechLevel)
        }
        return level >= speechThreshold
    }

    fun reset() {
        samplesSeen = 0
        noiseSum = 0
        noiseFloor = 0
        speechThreshold = minSpeechLevel
    }
}

internal class PcmAudioStreamer(private val context: Context) {
    interface Callback {
        fun onPcmChunk(pcm: ByteArray)
        fun onAmplitude(level: Int)
        fun onSilenceTimeout()
        fun onCaptureError()
        fun onSilenceProgress(fraction: Float) {}
    }

    private val audioManager by lazy { context.getSystemService(AudioManager::class.java) }
    private var focusRequest: AudioFocusRequest? = null
    private var usedCommDevice = false
    private var record: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var worker: Thread? = null
    private var wavFile: File? = null
    @Volatile private var running = false
    @Volatile private var currentLevel = 0
    @Volatile private var peakLevel = 0

    @SuppressLint("MissingPermission")
    fun start(autoStopSilenceMs: Long, callback: Callback): File =
        start(autoStopSilenceMs, useBeamforming = false, callback = callback)

    @SuppressLint("MissingPermission")
    fun start(autoStopSilenceMs: Long, useBeamforming: Boolean = false, callback: Callback): File {
        cancel()
        val output = File.createTempFile("dictation-live-", ".wav", context.cacheDir)
        wavFile = output
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
            .coerceAtLeast(CHUNK_BYTES * 4)
        val bufferSize = (minBuffer * 2).coerceAtLeast(CHUNK_BYTES * 4)

        val audioRecord = createAudioRecord(bufferSize, useBeamforming)
        record = audioRecord
        acquireAudioFocusAndRoute()
        val sessionId = audioRecord.audioSessionId
        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = runCatching {
                NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }.getOrNull()
        }
        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceler = runCatching {
                AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }.getOrNull()
        }

        val stream = FileOutputStream(output)
        stream.write(ByteArray(WAV_HEADER_BYTES))

        running = true
        currentLevel = 0
        peakLevel = 0
        audioRecord.startRecording()
        if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            runCatching { stream.close() }
            cancel()
            throw IllegalStateException("AudioRecord failed to start")
        }

        worker = Thread({
            val chunk = ByteArray(CHUNK_BYTES)
            val vad = AdaptiveVad()
            var heardSpeech = false
            var silenceStartedAt = 0L
            var silenceTriggered = false
            try {
                stream.use { out ->
                    while (running) {
                        var readTotal = 0
                        while (running && readTotal < chunk.size) {
                            val read = audioRecord.read(chunk, readTotal, chunk.size - readTotal)
                            if (read < 0) throw IllegalStateException("AudioRecord read error: $read")
                            if (read == 0) break
                            readTotal += read
                        }
                        if (readTotal <= 0) continue
                        val actual = if (readTotal == chunk.size) chunk else chunk.copyOf(readTotal)
                        out.write(actual)
                        val level = computeLevel(actual)
                        currentLevel = level
                        if (level > peakLevel) peakLevel = level
                        callback.onAmplitude(level)
                        callback.onPcmChunk(actual)

                        if (autoStopSilenceMs > 0) {
                            val isSpeech = vad.observe(level)
                            if (isSpeech) {
                                heardSpeech = true
                                if (silenceStartedAt != 0L) {
                                    silenceStartedAt = 0L
                                    callback.onSilenceProgress(0f)
                                }
                            } else if (heardSpeech && !silenceTriggered) {
                                val now = SystemClock.elapsedRealtime()
                                if (silenceStartedAt == 0L) {
                                    silenceStartedAt = now
                                } else {
                                    val elapsedSilence = now - silenceStartedAt
                                    callback.onSilenceProgress((elapsedSilence.toFloat() / autoStopSilenceMs).coerceIn(0f, 1f))
                                    if (elapsedSilence >= autoStopSilenceMs) {
                                        silenceTriggered = true
                                        callback.onSilenceTimeout()
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                if (running) {
                    running = false
                    callback.onCaptureError()
                }
            }
        }, "SahlVoicePcmCapture").apply { start() }

        return output
    }

    fun amplitude(): Int = currentLevel

    fun heardSpeech(): Boolean = peakLevel >= SPEECH_LEVEL_THRESHOLD

    fun stop(): File {
        running = false
        val current = record ?: error("No recording")
        runCatching { current.stop() }
        worker?.let { thread ->
            runCatching { thread.join(1_000) }
        }
        worker = null
        releaseEffects()
        runCatching { current.release() }
        record = null
        currentLevel = 0

        val output = checkNotNull(wavFile)
        wavFile = null
        finalizeWavHeader(output)
        return output
    }

    fun cancel() {
        running = false
        val current = record
        record = null
        runCatching { current?.stop() }
        worker?.let { thread ->
            runCatching { thread.join(500) }
        }
        worker = null
        releaseEffects()
        runCatching { current?.release() }
        currentLevel = 0
        peakLevel = 0
        wavFile?.delete()
        wavFile = null
    }

    private fun releaseEffects() {
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        releaseAudioFocusAndRoute()
    }

    private fun acquireAudioFocusAndRoute() {
        val am = audioManager ?: return
        runCatching {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .build()
            focusRequest = req
            am.requestAudioFocus(req)
        }
        if (Build.VERSION.SDK_INT >= 31) {
            runCatching {
                val bt = am.availableCommunicationDevices.firstOrNull { dev ->
                    dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                if (bt != null && am.setCommunicationDevice(bt)) {
                    usedCommDevice = true
                }
            }
        }
    }

    private fun releaseAudioFocusAndRoute() {
        val am = audioManager ?: return
        if (usedCommDevice && Build.VERSION.SDK_INT >= 31) {
            runCatching { am.clearCommunicationDevice() }
            usedCommDevice = false
        }
        focusRequest?.let { req ->
            runCatching { am.abandonAudioFocusRequest(req) }
            focusRequest = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(bufferSize: Int, useBeamforming: Boolean): AudioRecord {
        val format = AudioFormat.Builder()
            .setEncoding(AUDIO_FORMAT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(CHANNEL_CONFIG)
            .build()
        val sources = if (useBeamforming) {
            listOf(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC
            )
        } else {
            listOf(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC
            )
        }
        for (source in sources) {
            val candidate = runCatching {
                AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferSize)
                    .build()
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            candidate?.release()
        }
        throw IllegalStateException("AudioRecord initialization failed")
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val CHUNK_MS = 100
        private const val BYTES_PER_SAMPLE = 2
        const val CHUNK_BYTES = (SAMPLE_RATE / (1000 / CHUNK_MS)) * BYTES_PER_SAMPLE
        private const val WAV_HEADER_BYTES = 44
        private const val SPEECH_LEVEL_THRESHOLD = 14

        internal fun computeLevel(pcm16: ByteArray): Int {
            val samples = pcm16.size / 2
            if (samples == 0) return 0
            var sumSq = 0.0
            for (i in 0 until samples) {
                val lo = pcm16[i * 2].toInt() and 0xFF
                val hi = pcm16[i * 2 + 1].toInt()
                val sample = ((hi shl 8) or lo).toShort().toDouble()
                sumSq += sample * sample
            }
            val rms = sqrt(sumSq / samples)
            // Boost quiet speech curves smoothly into 0..100 for UI meter & VAD.
            return (sqrt(rms / 32767.0) * 140.0).toInt().coerceIn(0, 100)
        }

        internal fun finalizeWavHeader(file: File) {
            if (!file.isFile) return
            val totalLen = file.length()
            if (totalLen < WAV_HEADER_BYTES) return
            val dataSize = (totalLen - WAV_HEADER_BYTES).toInt()
            val riffSize = dataSize + 36
            val byteRate = SAMPLE_RATE * 1 * BYTES_PER_SAMPLE
            val header = byteArrayOf(
                'R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(),
                (riffSize and 0xFF).toByte(), ((riffSize ushr 8) and 0xFF).toByte(),
                ((riffSize ushr 16) and 0xFF).toByte(), ((riffSize ushr 24) and 0xFF).toByte(),
                'W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte(),
                'f'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte(), ' '.code.toByte(),
                16, 0, 0, 0, // Subchunk1Size = 16 (PCM)
                1, 0, // AudioFormat = 1 (PCM)
                1, 0, // NumChannels = 1
                (SAMPLE_RATE and 0xFF).toByte(), ((SAMPLE_RATE ushr 8) and 0xFF).toByte(),
                ((SAMPLE_RATE ushr 16) and 0xFF).toByte(), ((SAMPLE_RATE ushr 24) and 0xFF).toByte(),
                (byteRate and 0xFF).toByte(), ((byteRate ushr 8) and 0xFF).toByte(),
                ((byteRate ushr 16) and 0xFF).toByte(), ((byteRate ushr 24) and 0xFF).toByte(),
                BYTES_PER_SAMPLE.toByte(), 0, // BlockAlign
                16, 0, // BitsPerSample
                'd'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte(),
                (dataSize and 0xFF).toByte(), ((dataSize ushr 8) and 0xFF).toByte(),
                ((dataSize ushr 16) and 0xFF).toByte(), ((dataSize ushr 24) and 0xFF).toByte()
            )
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(0)
                raf.write(header)
            }
        }
    }
}
