package com.sahl.voice

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiQuickActionTest {
    @Test
    fun blankInputReturnsNullSafely() {
        assertNull(AiQuickActionPromptBuilder.buildUserContent(""))
        assertNull(AiQuickActionPromptBuilder.buildUserContent("   \n\t  "))
        AiQuickAction.entries.forEach { action ->
            assertNull(AiQuickActionPromptBuilder.buildSystemInstruction(action, ""))
            assertNull(AiQuickActionPromptBuilder.buildSystemInstruction(action, "   "))
        }
    }

    @Test
    fun wrapsTranscriptAndIncludesAntiReplyGuard() {
        val wrapped = AiQuickActionPromptBuilder.buildUserContent("  السلام عليكم  ")
        assertEquals("<transcript>\nالسلام عليكم\n</transcript>", wrapped)

        AiQuickAction.entries.forEach { action ->
            val prompt = AiQuickActionPromptBuilder.buildSystemInstruction(action, "السلام عليكم", "SahlVoice")
            assertNotNull(prompt)
            assertTrue("$action missing anti-reply guard", prompt!!.contains("NEVER reply"))
            assertTrue("$action missing transcript delimiter rule", prompt.contains("<transcript>"))
            assertTrue("$action missing glossary term", prompt.contains("SahlVoice"))
        }
    }

    @Test
    fun detectsArabicDominantForSmartTranslate() {
        assertTrue(AiQuickActionPromptBuilder.isArabicDominant("أخبارك إيه النهارده"))
        assertFalse(AiQuickActionPromptBuilder.isArabicDominant("Hello how are you today"))
        val arToEn = AiQuickActionPromptBuilder.buildSystemInstruction(AiQuickAction.TRANSLATE, "أخبارك إيه النهارده")!!
        val enToAr = AiQuickActionPromptBuilder.buildSystemInstruction(AiQuickAction.TRANSLATE, "Hello how are you today")!!
        assertTrue(arToEn.contains("into natural, idiomatic English"))
        assertTrue(enToAr.contains("into clear, natural Arabic"))
    }

    @Test
    fun geminiRequestUsesCustomInstructionAndTranscriptWrapper() {
        val source = "عامل ايه اخبارك"
        val custom = AiQuickActionPromptBuilder.buildSystemInstruction(AiQuickAction.FIX, source)!!
        val req = GeminiVoiceClient().request(
            key = "test-key-123",
            model = SecurePrefs.DEFAULT_MODEL,
            mode = DictationMode.CHAT,
            audio = null,
            sourceText = source,
            customSystemInstruction = custom
        )
        val body = JSONObject(req.body)
        val systemText = body.getJSONObject("system_instruction")
            .getJSONArray("parts").getJSONObject(0).getString("text")
        val userText = body.getJSONArray("contents").getJSONObject(0)
            .getJSONArray("parts").getJSONObject(0).getString("text")
        assertEquals(custom, systemText)
        assertEquals("<transcript>\nعامل ايه اخبارك\n</transcript>", userText)
    }
}
