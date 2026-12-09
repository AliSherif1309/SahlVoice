package com.sahl.voice

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File

class AudioRecorderHelper(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    @Suppress("DEPRECATION")
    fun start(): File {
        cancel()
        val output = File.createTempFile("dictation-", ".m4a", context.cacheDir)
        file = output
        val next = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        recorder = next
        try {
            next.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(16_000); setAudioChannels(1); setAudioEncodingBitRate(20_000)
                setOutputFile(output.absolutePath); prepare(); start()
            }
        } catch (e: Exception) { cancel(); throw e }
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
