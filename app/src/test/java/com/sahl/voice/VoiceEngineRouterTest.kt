package com.sahl.voice

import org.junit.Assert.*
import org.junit.Test

class VoiceEngineRouterTest {
    private val audio = byteArrayOf(1, 2, 3)
    private val fallback = ProviderMode.GEMINI_WITH_GROQ_FALLBACK

    @Test fun retryableGeminiErrorsFallBackWithSameRecordingAndMode() {
        listOf(VoiceError.RateLimited, VoiceError.NetworkError, VoiceError.ApiError(500), VoiceError.ApiError(503)).forEach { error ->
            val router = VoiceEngineRouter(
                { mode, bytes -> assertEquals(DictationMode.FORMAL, mode); assertSame(audio, bytes); throw error },
                { mode, bytes -> assertEquals(DictationMode.FORMAL, mode); assertSame(audio, bytes); "fallback result" }
            )
            assertEquals(VoiceTranscript("fallback result", VoiceProvider.GROQ),
                router.transcribe(fallback, true, DictationMode.FORMAL, audio))
        }
    }

    @Test fun retryableFailureAfterAnEditorCommitNeverRepeatsTheRecordingInGroq() {
        val router = VoiceEngineRouter(
            { _, _ -> throw VoiceError.NetworkError },
            { _, _ -> throw AssertionError("Groq should not run after text was inserted") }
        )
        val error = runCatching {
            router.transcribe(fallback, true, DictationMode.CHAT, audio, hasCommittedGeminiText = { true })
        }.exceptionOrNull()
        assertSame(VoiceError.NetworkError, error)
    }

    @Test fun noFallbackInGeminiOnlyWithoutGroqKeyOrForNonRetryableErrors() {
        fun failure(error: VoiceError, mode: ProviderMode, groqKey: Boolean): Throwable? {
            val router = VoiceEngineRouter({ _, _ -> throw error }, { _, _ -> throw AssertionError("Groq should not run") })
            return runCatching { router.transcribe(mode, groqKey, DictationMode.CHAT, audio) }.exceptionOrNull()
        }
        assertSame(VoiceError.RateLimited, failure(VoiceError.RateLimited, ProviderMode.GEMINI_ONLY, true))
        assertSame(VoiceError.NetworkError, failure(VoiceError.NetworkError, fallback, false))
        assertSame(VoiceError.Unauthorized, failure(VoiceError.Unauthorized, fallback, true))
        assertEquals(VoiceError.ApiError(400), failure(VoiceError.ApiError(400), fallback, true))
    }

    @Test fun groqOnlyAndFallbackWithOnlyGroqConfiguredRunGroqDirectly() {
        val router = VoiceEngineRouter({ _, _ -> throw AssertionError("Gemini should not run") }, { _, _ -> "Groq result" })
        assertEquals(VoiceProvider.GROQ, router.transcribe(ProviderMode.GROQ_ONLY, true, DictationMode.CHAT, audio).provider)
        assertEquals(VoiceProvider.GROQ, router.transcribe(fallback, true, DictationMode.CHAT, audio, hasGeminiKey = false).provider)
    }

    @Test fun geminiSuccessReportsGeminiAndSkipsGroq() {
        val router = VoiceEngineRouter({ _, _ -> "Gemini result" }, { _, _ -> throw AssertionError("Groq should not run") })
        assertEquals(VoiceTranscript("Gemini result", VoiceProvider.GEMINI), router.transcribe(fallback, true, DictationMode.CHAT, audio))
    }
}
