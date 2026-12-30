package com.sahl.voice

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

class ColloquialArabicPipelineTest {
    private class CaptureConnection(url: URL, private val body: String = """{"text":"أهلا"}""") :
        HttpURLConnection(url) {
        val sent = ByteArrayOutputStream()
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getResponseCode() = 200
        override fun getOutputStream() = sent
        override fun getInputStream() = ByteArrayInputStream(body.toByteArray(Charsets.UTF_8))
    }

    @Test
    fun audioGroundedPassRoutesArabicSessionsAndKeepsEnglishChatInstant() {
        // Arabic Chat with deep polish ON -> audio-grounded Gemini pass
        assertTrue(
            ArabicPostProcessor.shouldUseAudioGroundedPass(
                mode = DictationMode.CHAT,
                rawTranscript = "بقولك إيه هكلمك بعدين",
                dictationLanguage = DictationLanguage.AUTO,
                deepPolishArabicChat = true,
                hasGeminiKey = true,
                hasAudioBytes = true
            )
        )
        // Mixed Arabic + English Chat -> audio-grounded Gemini pass
        assertTrue(
            ArabicPostProcessor.shouldUseAudioGroundedPass(
                mode = DictationMode.CHAT,
                rawTranscript = "اعمل update على GitHub",
                dictationLanguage = DictationLanguage.AR_EG_EN,
                deepPolishArabicChat = true,
                hasGeminiKey = true,
                hasAudioBytes = true
            )
        )
        // Arabic Chat with deep polish OFF -> respects user toggle
        assertFalse(
            ArabicPostProcessor.shouldUseAudioGroundedPass(
                mode = DictationMode.CHAT,
                rawTranscript = "عامل إيه",
                dictationLanguage = DictationLanguage.AR_EG_EN,
                deepPolishArabicChat = false,
                hasGeminiKey = true,
                hasAudioBytes = true
            )
        )
        // English-only Chat -> instant (no extra Gemini audio pass)
        assertFalse(
            ArabicPostProcessor.shouldUseAudioGroundedPass(
                mode = DictationMode.CHAT,
                rawTranscript = "See you tomorrow morning",
                dictationLanguage = DictationLanguage.AUTO,
                deepPolishArabicChat = true,
                hasGeminiKey = true,
                hasAudioBytes = true
            )
        )
        // AR_ONLY recovers even when live ASR mistakenly returned Latin/Arabizi
        assertTrue(
            ArabicPostProcessor.shouldUseAudioGroundedPass(
                mode = DictationMode.CHAT,
                rawTranscript = "mashi tamam",
                dictationLanguage = DictationLanguage.AR_ONLY,
                deepPolishArabicChat = true,
                hasGeminiKey = true,
                hasAudioBytes = true
            )
        )
        // Formal & Translate use audio-grounded pass for Arabic, stay text-only for English
        assertTrue(
            ArabicPostProcessor.shouldUseAudioGroundedPass(
                mode = DictationMode.FORMAL,
                rawTranscript = "معلش مش هقدر أجي النهارده",
                dictationLanguage = DictationLanguage.AUTO,
                deepPolishArabicChat = false,
                hasGeminiKey = true,
                hasAudioBytes = true
            )
        )
        assertTrue(
            ArabicPostProcessor.shouldUseAudioGroundedPass(
                mode = DictationMode.TRANSLATE,
                rawTranscript = "معلش مش هقدر أجي النهارده",
                dictationLanguage = DictationLanguage.AUTO,
                deepPolishArabicChat = false,
                hasGeminiKey = true,
                hasAudioBytes = true
            )
        )
        assertFalse(
            ArabicPostProcessor.shouldUseAudioGroundedPass(
                mode = DictationMode.FORMAL,
                rawTranscript = "Please reschedule our call",
                dictationLanguage = DictationLanguage.AUTO,
                deepPolishArabicChat = true,
                hasGeminiKey = true,
                hasAudioBytes = true
            )
        )
        // Missing key or audio disables audio pass cleanly
        assertFalse(
            ArabicPostProcessor.shouldUseAudioGroundedPass(
                mode = DictationMode.CHAT,
                rawTranscript = "عامل إيه",
                dictationLanguage = DictationLanguage.AR_ONLY,
                deepPolishArabicChat = true,
                hasGeminiKey = false,
                hasAudioBytes = true
            )
        )
        assertFalse(
            ArabicPostProcessor.shouldUseAudioGroundedPass(
                mode = DictationMode.CHAT,
                rawTranscript = "عامل إيه",
                dictationLanguage = DictationLanguage.AR_ONLY,
                deepPolishArabicChat = true,
                hasGeminiKey = true,
                hasAudioBytes = false
            )
        )
    }

    @Test
    fun effectiveLiveCodesBiasAutoToArabicAndEnglish() {
        assertEquals(listOf("ar-EG", "en-US"), DictationLanguage.AUTO.effectiveLiveCodes(preferArabicFirst = true))
        assertEquals(listOf("en-US", "ar-EG"), DictationLanguage.AUTO.effectiveLiveCodes(preferArabicFirst = false))
        assertEquals(listOf("ar-EG", "en-US"), DictationLanguage.AR_EG_EN.effectiveLiveCodes(preferArabicFirst = false))
        assertEquals(listOf("ar-EG"), DictationLanguage.AR_ONLY.effectiveLiveCodes(preferArabicFirst = false))
        assertEquals(listOf("en-US"), DictationLanguage.EN_ONLY.effectiveLiveCodes(preferArabicFirst = true))
    }

    @Test
    fun colloquialArabicPromptsPreserveDialectPhonologyAndDiscourseWords() {
        val chatNatural = DictationMode.CHAT.instruction(removeFillers = true, naturalChatStyle = true)
        assertTrue(chatNatural.contains("العامية"))
        assertTrue(chatNatural.contains("دلوقتي"))
        assertTrue(chatNatural.contains("بقولك"))
        assertTrue(chatNatural.contains("مفيش"))
        assertTrue(chatNatural.contains("إن شاء الله"))
        assertTrue(chatNatural.contains("NEVER delete natural Arabic colloquial discourse words"))
        assertTrue(chatNatural.contains("يعني، طب، بص"))

        val formalPrompt = DictationMode.FORMAL.instruction()
        assertTrue(formalPrompt.contains("العامية"))
        assertTrue(formalPrompt.contains("الفصحى"))

        val translatePrompt = DictationMode.TRANSLATE.instruction()
        assertTrue(translatePrompt.contains("العامية"))
        assertTrue(translatePrompt.contains("idiomatic English"))

        val req = GeminiVoiceClient().request(
            key = "k",
            model = SecurePrefs.DEFAULT_MODEL,
            mode = DictationMode.CHAT,
            audio = byteArrayOf(1, 2, 3),
            dictationLanguage = DictationLanguage.AR_EG_EN,
            naturalChatStyle = true
        )
        val sys = JSONObject(req.body).getJSONObject("system_instruction")
            .getJSONArray("parts").getJSONObject(0).getString("text")
        assertTrue(sys.contains("العامية المصرية"))
    }

    @Test
    fun groqSendsArabicLanguageAndEgyptianStyleAnchorWhenConfigured() {
        lateinit var arOnlyConn: CaptureConnection
        GroqVoiceClient { CaptureConnection(it).also { c -> arOnlyConn = c } }
            .transcribe("key", GroqVoiceClient.DEFAULT_MODEL, DictationMode.CHAT, byteArrayOf(1, 2), "", DictationLanguage.AR_ONLY)
        val arOnlyBody = arOnlyConn.sent.toString(Charsets.UTF_8.name())
        assertTrue(arOnlyBody.contains("name=\"language\"\r\n\r\nar\r\n"))
        assertTrue(arOnlyBody.contains("العامية المصرية"))

        lateinit var arEgEnConn: CaptureConnection
        GroqVoiceClient { CaptureConnection(it).also { c -> arEgEnConn = c } }
            .transcribe("key", GroqVoiceClient.DEFAULT_MODEL, DictationMode.CHAT, byteArrayOf(1, 2), "SahlVoice", DictationLanguage.AR_EG_EN)
        val arEgEnBody = arEgEnConn.sent.toString(Charsets.UTF_8.name())
        assertFalse(arEgEnBody.contains("name=\"language\""))
        assertTrue(arEgEnBody.contains("SahlVoice. "))
        assertTrue(arEgEnBody.contains("العامية المصرية"))

        lateinit var enOnlyConn: CaptureConnection
        GroqVoiceClient { CaptureConnection(it).also { c -> enOnlyConn = c } }
            .transcribe("key", GroqVoiceClient.DEFAULT_MODEL, DictationMode.CHAT, byteArrayOf(1, 2), "", DictationLanguage.EN_ONLY)
        val enOnlyBody = enOnlyConn.sent.toString(Charsets.UTF_8.name())
        assertTrue(enOnlyBody.contains("name=\"language\"\r\n\r\nen\r\n"))
        assertFalse(enOnlyBody.contains("name=\"prompt\""))
    }

    @Test
    fun colloquialArabicSentenceEndingInSendVerbDoesNotAutoSend() {
        val casual = AppContextHelper.extractSpokenCommand("لما توصل البيت ابعت", enabled = true)
        assertEquals("لما توصل البيت ابعت", casual.text)
        assertNull(casual.command)

        val explicit = AppContextHelper.extractSpokenCommand("تمام وصلت ابعت الرسالة", enabled = true)
        assertEquals("تمام وصلت", explicit.text)
        assertEquals(SpokenCommand.SEND, explicit.command)
    }
}
