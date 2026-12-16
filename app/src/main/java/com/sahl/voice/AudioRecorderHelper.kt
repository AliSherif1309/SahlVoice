package com.sahl.voice

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File

class AudioRecorderHelper(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    @Suppress("DEPRECATION")
    fun start(useBeamforming: Boolean = false): File {
        cancel()
        val output = File.createTempFile("dictation-", ".m4a", context.cacheDir)
        file = output
        fun newRecorder(): MediaRecorder {
            val next = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
            recorder = next
            return next
        }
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
        try {
            var configured: MediaRecorder? = null
            for (source in sources) {
                val candidate = newRecorder()
                val ok = try {
                    candidate.setAudioSource(source)
                    true
                } catch (_: Exception) {
                    recorder = null
                    candidate.release()
                    false
                }
                if (ok) {
                    configured = candidate
                    break
                }
            }
            val next = configured ?: error("Unable to configure audio source")
            next.apply {
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(16_000)
                setAudioChannels(1)
                setAudioEncodingBitRate(24_000)
                setOutputFile(output.absolutePath)
                prepare()
                start()
            }
        } catch (e: Exception) {
            cancel()
            throw e
        }
        return output
    }
    fun amplitude(): Int = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)
    fun stop(): File {
        val current = recorder ?: error("No recording")
        try { current.stop() } catch (e: RuntimeException) { file?.delete(); file = null; throw e }
        finally { current.release(); recorder = null }
        return checkNotNull(file).also { file = null }
    }
    fun cancel() {
        recorder?.let { runCatching { it.reset() }; it.release() }; recorder = null
        file?.delete(); file = null
    }
}
