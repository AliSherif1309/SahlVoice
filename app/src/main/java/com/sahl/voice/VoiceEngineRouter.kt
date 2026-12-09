package com.sahl.voice

enum class ProviderMode(val label: Int) {
    GEMINI_WITH_GROQ_FALLBACK(R.string.gemini_with_fallback),
    GEMINI_ONLY(R.string.gemini_only),
    GROQ_ONLY(R.string.groq_only)
}

enum class VoiceProvider(val label: Int) {
    GEMINI(R.string.provider_gemini), GROQ(R.string.provider_groq)
}

data class VoiceTranscript(val text: String, val provider: VoiceProvider)

internal class VoiceEngineRouter(
    private val gemini: (DictationMode, ByteArray) -> String,
    private val groq: (DictationMode, ByteArray) -> String
) {
    fun transcribe(
        providerMode: ProviderMode,
        hasGroqKey: Boolean,
        mode: DictationMode,
        audio: ByteArray,
        hasGeminiKey: Boolean = true,
        hasCommittedGeminiText: () -> Boolean = { false }
    ): VoiceTranscript {
        fun transcribeWithGroq() = VoiceTranscript(groq(mode, audio), VoiceProvider.GROQ)
        if (providerMode == ProviderMode.GROQ_ONLY) return transcribeWithGroq()
        val fallbackAvailable = providerMode == ProviderMode.GEMINI_WITH_GROQ_FALLBACK && hasGroqKey
        if (!hasGeminiKey && fallbackAvailable) return transcribeWithGroq()
        try {
            return VoiceTranscript(gemini(mode, audio), VoiceProvider.GEMINI)
        } catch (error: VoiceError) {
            val retryable = error == VoiceError.RateLimited || error == VoiceError.NetworkError ||
                error is VoiceError.ApiError && error.status in 500..599
            if (!fallbackAvailable || !retryable || hasCommittedGeminiText() || Thread.currentThread().isInterrupted) throw error
            return transcribeWithGroq()
        }
    }
}
