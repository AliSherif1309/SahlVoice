package com.sahl.voice

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationModeProofreadingTest {
    @Test
    fun chatPromptsIncludeMandatoryOrthographyExampleDialectAndCleanup() {
        val calibrationInput = "عامل ايه? اخبارك? هتسافر امتى ان شاء الله التأشيره ظاهره"
        val calibrationOutput = "عامل إيه؟ أخبارك؟ هتسافر إمتى إن شاء الله؟ التأشيرة ظاهرة."

        listOf(
            DictationMode.CHAT.instruction(removeFillers = true),
            DictationMode.CHAT.textTransformInstruction(removeFillers = true)
        ).forEach { prompt ->
            assertTrue(prompt.contains("Mandatory Arabic Orthography (ZERO EXCEPTIONS)"))
            assertTrue(prompt.contains("أ/إ/آ/ء/ئ/ؤ"))
            assertTrue(prompt.contains("Taa Marbuta (ة) vs Haa (ه)"))
            assertTrue(prompt.contains("Alif Maqsura (ى) vs Yaa (ي)"))
            assertTrue(prompt.contains(calibrationInput))
            assertTrue(prompt.contains(calibrationOutput))
            assertTrue(prompt.contains("Omit vocal hesitation fillers"))
            assertTrue(prompt.contains("natural dialect"))
        }
    }

    @Test
    fun formalPromptsIncludeMandatoryOrthographyAndCleanup() {
        listOf(
            DictationMode.FORMAL.instruction(removeFillers = true),
            DictationMode.FORMAL.textTransformInstruction(removeFillers = true)
        ).forEach { prompt ->
            assertTrue(prompt.contains("Mandatory Arabic Orthography (ZERO EXCEPTIONS)"))
            assertTrue(prompt.contains("Modern Standard Arabic (MSA)"))
            assertTrue(prompt.contains("أ/إ/آ/ء/ئ/ؤ"))
            assertTrue(prompt.contains("Taa Marbuta (ة) vs Haa (ه)"))
            assertTrue(prompt.contains("Alif Maqsura (ى) vs Yaa (ي)"))
            assertTrue(prompt.contains("Omit vocal hesitation fillers"))
        }
    }

    @Test
    fun allModesIncludeAntiReplyGuard() {
        DictationMode.entries.forEach { mode ->
            listOf(mode.instruction(), mode.textTransformInstruction()).forEach { prompt ->
                assertTrue(prompt.contains("NOT a chatbot"))
                assertTrue(prompt.contains("السلام عليكم ورحمة الله وبركاته"))
                assertTrue(prompt.contains("<transcript>السلام عليكم</transcript> -> السلام عليكم (NEVER وعليكم السلام)"))
                assertTrue(prompt.contains("<transcript>"))
            }
        }
    }

    @Test
    fun voiceEditWrapsSourceTextAndIncludesAntiReplyGuard() {
        val request = GeminiVoiceClient().request(
            key = "key",
            model = "gemini-3.5-flash-lite",
            mode = DictationMode.CHAT,
            audio = byteArrayOf(1, 2, 3),
            sourceText = "السلام عليكم"
        )
        val root = JSONObject(request.body)
        val systemText = root.getJSONObject("system_instruction")
            .getJSONArray("parts").getJSONObject(0).getString("text")
        val firstPart = root.getJSONArray("contents").getJSONObject(0)
            .getJSONArray("parts").getJSONObject(0).getString("text")
        assertTrue(systemText.contains("NOT a chatbot"))
        assertTrue(systemText.contains("<transcript>السلام عليكم</transcript> -> السلام عليكم (NEVER وعليكم السلام)"))
        assertTrue(firstPart.contains("<transcript>\nالسلام عليكم\n</transcript>"))
    }

    @Test
    fun textTransformRequestWrapsTranscriptInXmlTags() {
        val request = GeminiVoiceClient().request(
            key = "key",
            model = "gemini-3.5-flash-lite",
            mode = DictationMode.CHAT,
            audio = null,
            sourceText = "السلام عليكم ورحمة الله وبركاته"
        )
        val userText = JSONObject(request.body)
            .getJSONArray("contents").getJSONObject(0)
            .getJSONArray("parts").getJSONObject(0)
            .getString("text")
        assertEquals("<transcript>\nالسلام عليكم ورحمة الله وبركاته\n</transcript>", userText)
    }

    @Test
    fun stripTranscriptTagsRemovesWrapperTagsCaseInsensitively() {
        assertEquals(
            "السلام عليكم ورحمة الله وبركاته.",
            GeminiVoiceClient.stripTranscriptTags("<transcript>\nالسلام عليكم ورحمة الله وبركاته.\n</TRANSCRIPT>").trim()
        )
    }
}
