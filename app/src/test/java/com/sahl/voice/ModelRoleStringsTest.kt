package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class ModelRoleStringsTest {
    private fun resources(folder: String): Map<String, String> {
        val file = File("src/main/res/$folder/strings.xml")
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val nodes = factory.newDocumentBuilder().parse(file).getElementsByTagName("string")
        val result = mutableMapOf<String, String>()
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val key = node.attributes.getNamedItem("name").nodeValue
            result[key] = node.textContent
        }
        return result
    }

    @Test fun modelConstantsMatchExpectedIds() {
        assertEquals("gemini-transcribe-live-1", GeminiLiveTranscribeClient.MODEL_ID)
        assertEquals("gemini-3.5-flash-lite", SecurePrefs.DEFAULT_MODEL)
        assertEquals("gemini-4-hydrogen", SecurePrefs.HYDROGEN_MODEL)
    }

    @Test fun englishStringsClarifyLiveLlmAndGroqRoles() {
        val en = resources("values")
        val liveModel = String.format(en.getValue("live_engine_model"), GeminiLiveTranscribeClient.MODEL_ID)
        assertTrue(liveModel.contains("Gemini Transcribe Live 1"))
        assertTrue(liveModel.contains("gemini-transcribe-live-1"))
        assertTrue(liveModel.contains("Dec 10, 2026"))

        assertTrue(en.getValue("live_streaming_desc").contains("Gemini Transcribe Live 1"))
        assertTrue(en.getValue("voice_editing_desc").contains("Gemini Transcribe Live 1"))

        val llmDesc = en.getValue("gemini_llm_model_desc")
        assertTrue(llmDesc.contains("Formal"))
        assertTrue(llmDesc.contains("Translate"))
        assertTrue(llmDesc.contains("My Voice Only"))
        assertTrue(llmDesc.contains("fallback", ignoreCase = true))

        val groqDetails = en.getValue("groq_mode_details")
        assertTrue(groqDetails.contains("Groq"))
        assertTrue(groqDetails.contains("fallback", ignoreCase = true))
        assertTrue(groqDetails.contains("Gemini"))
    }

    @Test fun arabicStringsClarifyLiveLlmAndGroqRoles() {
        val ar = resources("values-ar")
        val liveModel = String.format(ar.getValue("live_engine_model"), GeminiLiveTranscribeClient.MODEL_ID)
        assertTrue(liveModel.contains("Gemini Transcribe Live 1"))
        assertTrue(liveModel.contains("gemini-transcribe-live-1"))
        assertTrue(liveModel.contains("١٠ ديسمبر ٢٠٢٦"))

        assertTrue(ar.getValue("live_streaming_desc").contains("Gemini Transcribe Live 1"))
        assertTrue(ar.getValue("voice_editing_desc").contains("Gemini Transcribe Live 1"))

        val llmDesc = ar.getValue("gemini_llm_model_desc")
        assertTrue(llmDesc.isNotBlank())
        assertTrue(llmDesc.contains("الرسمي"))
        assertTrue(llmDesc.contains("الترجمة"))
        assertTrue(llmDesc.contains("صوتي فقط"))
        assertTrue(llmDesc.contains("بديل"))

        val groqDetails = ar.getValue("groq_mode_details")
        assertTrue(groqDetails.contains("Groq"))
        assertTrue(groqDetails.contains("بديل"))
        assertTrue(groqDetails.contains("Gemini"))
    }
}
