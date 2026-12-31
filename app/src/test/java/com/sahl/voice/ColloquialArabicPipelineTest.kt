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
    fun effectiveLiveCodesUsePanDialectalArabicAndEnglish() {
        assertEquals(listOf("ar", "en-US"), DictationLanguage.AUTO.effectiveLiveCodes(preferArabicFirst = true))
        assertEquals(listOf("en-US", "ar"), DictationLanguage.AUTO.effectiveLiveCodes(preferArabicFirst = false))
        assertEquals(listOf("ar-EG", "en-US"), DictationLanguage.AR_EG_EN.effectiveLiveCodes(preferArabicFirst = false))
        assertEquals(listOf("ar", "en"), DictationLanguage.AR_EN.effectiveLiveCodes(preferArabicFirst = true))
        assertEquals(listOf("ar"), DictationLanguage.AR_ONLY.effectiveLiveCodes(preferArabicFirst = false))
        assertEquals(listOf("en-US"), DictationLanguage.EN_ONLY.effectiveLiveCodes(preferArabicFirst = true))
    }

    @Test
    fun panDialectalArabicPromptsPreserveEgyptianGulfLevantineMsaAndDiscourseWords() {
        val chatNatural = DictationMode.CHAT.instruction(removeFillers = true, naturalChatStyle = true)
        assertTrue(chatNatural.contains("العامية"))
        assertTrue(chatNatural.contains("دلوقتي"))
        assertTrue(chatNatural.contains("بقولك"))
        assertTrue(chatNatural.contains("مفيش"))
        assertTrue(chatNatural.contains("إن شاء الله"))
        assertTrue(chatNatural.contains("أبغى"))
        assertTrue(chatNatural.contains("الحين"))
        assertTrue(chatNatural.contains("شلونك"))
        assertTrue(chatNatural.contains("بدي"))
        assertTrue(chatNatural.contains("هلق"))
        assertTrue(chatNatural.contains("الفصحى"))
        assertTrue(chatNatural.contains("NEVER convert Gulf, Levantine, Iraqi, Sudanese, Maghrebi, or MSA into Egyptian"))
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
    fun groqSendsPanDialectAnchorForArOnlyAndEgyptianAnchorForArEgEn() {
        lateinit var arOnlyConn: CaptureConnection
        GroqVoiceClient { CaptureConnection(it).also { c -> arOnlyConn = c } }
            .transcribe("key", GroqVoiceClient.DEFAULT_MODEL, DictationMode.CHAT, byteArrayOf(1, 2), "", DictationLanguage.AR_ONLY)
        val arOnlyBody = arOnlyConn.sent.toString(Charsets.UTF_8.name())
        assertTrue(arOnlyBody.contains("name=\"language\"\r\n\r\nar\r\n"))
        assertTrue(arOnlyBody.contains("بكل اللهجات"))
        assertTrue(arOnlyBody.contains("أبغى"))
        assertTrue(arOnlyBody.contains("بدي"))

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
    fun colloquialArabicSentenceEndingInSendVerbOrReviewWordDoesNotTriggerCommand() {
        val casual = AppContextHelper.extractSpokenCommand("لما توصل البيت ابعت", enabled = true)
        assertEquals("لما توصل البيت ابعت", casual.text)
        assertNull(casual.command)

        val review = AppContextHelper.extractSpokenCommand("ممكن تراجع", enabled = true)
        assertEquals("ممكن تراجع", review.text)
        assertNull(review.command)

        val explicitScratchAr = AppContextHelper.extractSpokenCommand("مرحبا امسح آخر كلمة", enabled = true)
        assertEquals("مرحبا", explicitScratchAr.text)
        assertEquals(SpokenCommand.SCRATCH_LAST, explicitScratchAr.command)

        val explicitScratchEn = AppContextHelper.extractSpokenCommand("hello scratch that", enabled = true)
        assertEquals("hello", explicitScratchEn.text)
        assertEquals(SpokenCommand.SCRATCH_LAST, explicitScratchEn.command)

        val explicit = AppContextHelper.extractSpokenCommand("تمام وصلت ابعت الرسالة", enabled = true)
        assertEquals("تمام وصلت", explicit.text)
        assertEquals(SpokenCommand.SEND, explicit.command)
    }

    @Test
    fun adaptiveVadDoesNotInflateNoiseFloorWhenUserSpeaksImmediately() {
        val vad = AdaptiveVad(calibrationChunks = 3, minSpeechLevel = 12, maxSpeechLevel = 48, snrMargin = 8)
        assertTrue(vad.observe(55))
        assertEquals(0, vad.noiseFloor)
        assertEquals(12, vad.speechThreshold)
    }

    @Test
    fun symSpellAutoCorrectDoesNotHijackShortDialectWords() {
        val engine = SymSpellEngine()
        engine.loadEntries(
            listOf(
                "السلام" to 50000L,
                "تأشيرة" to 8000L,
                "Hello" to 60000L,
                "بدا" to 40000L,
                "خلق" to 40000L,
                "كدت" to 40000L
            )
        )
        assertEquals("السلام", engine.bestAutoCorrection("السللم", preferredLanguage = KeyboardLanguage.AR))
        assertEquals("تأشيرة", engine.bestAutoCorrection("تاشيره", preferredLanguage = KeyboardLanguage.AR))
        assertEquals("Hello", engine.bestAutoCorrection("Helo", preferredLanguage = KeyboardLanguage.EN))
        assertNull(engine.bestAutoCorrection("بدي", preferredLanguage = KeyboardLanguage.AR))
        assertNull(engine.bestAutoCorrection("هلق", preferredLanguage = KeyboardLanguage.AR))
        assertNull(engine.bestAutoCorrection("وش", preferredLanguage = KeyboardLanguage.AR))
        assertNull(engine.bestAutoCorrection("أبي", preferredLanguage = KeyboardLanguage.AR))
        assertNull(engine.bestAutoCorrection("كده", preferredLanguage = KeyboardLanguage.AR))
    }

    @Test
    fun multiDialectArabicDictionaryContainsEgyptianGulfAndLevantineWords() {
        val file = java.io.File("src/main/assets/dict_ar.tsv")
        val content = if (file.isFile) file.readText(Charsets.UTF_8) else java.io.File("app/src/main/assets/dict_ar.tsv").readText(Charsets.UTF_8)
        val words = content.lineSequence()
            .mapNotNull { it.substringBefore('\t').takeIf { w -> w.isNotBlank() } }
            .toSet()
        listOf("دلوقتي", "عايز", "معلش", "أبغى", "الحين", "شلونك", "بدي", "هلق", "منيح").forEach { expected ->
            assertTrue("Expected dialect word '$expected' in dict_ar.tsv", expected in words)
        }
    }
}
