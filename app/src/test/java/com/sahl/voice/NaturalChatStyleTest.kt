package com.sahl.voice

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NaturalChatStyleTest {
    private fun inMemoryBooleanPrefs(): SharedPreferences {
        val values = linkedMapOf<String, Any?>()
        lateinit var editor: SharedPreferences.Editor
        editor = Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java)
        ) { _, method, args ->
            when (method.name) {
                "putBoolean" -> {
                    values[args[0] as String] = args[1] as Boolean
                    editor
                }
                "apply" -> Unit
                "commit" -> true
                else -> error("Unexpected Editor method: ${method.name}")
            }
        } as SharedPreferences.Editor
        return Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getBoolean" -> (values[args[0] as String] as? Boolean) ?: (args[1] as Boolean)
                "edit" -> editor
                else -> error("Unexpected SharedPreferences method: ${method.name}")
            }
        } as SharedPreferences
    }

    @Test
    fun naturalChatStylePreferenceDefaultsToTrueAndPersistsToggle() {
        val prefs = SecurePrefs(inMemoryBooleanPrefs())
        assertTrue(prefs.naturalChatStyle)
        prefs.naturalChatStyle = false
        assertFalse(prefs.naturalChatStyle)
        prefs.naturalChatStyle = true
        assertTrue(prefs.naturalChatStyle)
    }

    @Test
    fun chatModeIncludesNaturalDialectAndNoSemicolonRulesWhenEnabledAndOmitsWhenDisabled() {
        val audioNatural = DictationMode.CHAT.instruction(naturalChatStyle = true)
        val textNatural = DictationMode.CHAT.textTransformInstruction(naturalChatStyle = true)
        listOf(audioNatural, textNatural).forEach { prompt ->
            assertTrue(prompt.contains("Natural Chat Style"))
            assertTrue(prompt.contains("معاها"))
            assertTrue(prompt.contains("قولها"))
            assertTrue(prompt.contains("ليا"))
            assertTrue(prompt.contains("معرفش"))
            assertTrue(prompt.contains("تحولهالي"))
            assertTrue(prompt.contains("NEVER insert Arabic semicolons (؛)"))
            assertTrue(prompt.contains("NOT a chatbot"))
            assertTrue(prompt.contains("<transcript>السلام عليكم</transcript> -> السلام عليكم (NEVER وعليكم السلام)"))
        }

        val audioFull = DictationMode.CHAT.instruction(naturalChatStyle = false)
        val textFull = DictationMode.CHAT.textTransformInstruction(naturalChatStyle = false)
        listOf(audioFull, textFull).forEach { prompt ->
            assertFalse(prompt.contains("Natural Chat Style"))
            assertFalse(prompt.contains("NEVER insert Arabic semicolons (؛)"))
            assertTrue(prompt.contains("Mandatory Arabic Orthography (ZERO EXCEPTIONS)"))
            assertTrue(prompt.contains("NOT a chatbot"))
            assertTrue(prompt.contains("<transcript>السلام عليكم</transcript> -> السلام عليكم (NEVER وعليكم السلام)"))
        }
    }

    @Test
    fun formalModeIsUnaffectedByNaturalChatStyleFlag() {
        assertEquals(
            DictationMode.FORMAL.instruction(naturalChatStyle = false),
            DictationMode.FORMAL.instruction(naturalChatStyle = true)
        )
        assertEquals(
            DictationMode.FORMAL.textTransformInstruction(naturalChatStyle = false),
            DictationMode.FORMAL.textTransformInstruction(naturalChatStyle = true)
        )
    }

    @Test
    fun geminiRequestWrapsTranscriptAndAppliesNaturalChatStyleInBothStates() {
        val client = GeminiVoiceClient()
        val reqOn = client.request(
            key = "key",
            model = "gemini-3.5-flash-lite",
            mode = DictationMode.CHAT,
            sourceText = "قولها معاها الفلوس",
            naturalChatStyle = true
        )
        val rootOn = JSONObject(reqOn.body)
        val sysOn = rootOn.getJSONObject("system_instruction").getJSONArray("parts").getJSONObject(0).getString("text")
        val userOn = rootOn.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
        assertTrue(sysOn.contains("Natural Chat Style"))
        assertTrue(sysOn.contains("NOT a chatbot"))
        assertEquals("<transcript>\nقولها معاها الفلوس\n</transcript>", userOn)

        val reqOff = client.request(
            key = "key",
            model = "gemini-3.5-flash-lite",
            mode = DictationMode.CHAT,
            sourceText = "قولها معاها الفلوس",
            naturalChatStyle = false
        )
        val rootOff = JSONObject(reqOff.body)
        val sysOff = rootOff.getJSONObject("system_instruction").getJSONArray("parts").getJSONObject(0).getString("text")
        val userOff = rootOff.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
        assertFalse(sysOff.contains("Natural Chat Style"))
        assertTrue(sysOff.contains("Mandatory Arabic Orthography (ZERO EXCEPTIONS)"))
        assertTrue(sysOff.contains("NOT a chatbot"))
        assertEquals("<transcript>\nقولها معاها الفلوس\n</transcript>", userOff)
    }

    @Test
    fun postSanitizerStripsSemicolonAndUnrequestedDiacriticsOnlyForNaturalChatMode() {
        val raw = "قولها معاها الفلوس ليا"
        val leaked = "قولها؛ معاها الفلوس ليّ وأهلاً"

        // CHAT + naturalChatStyle = true -> strips ؛ (to space) and unrequested diacritics
        assertEquals(
            "قولها معاها الفلوس لي وأهلا",
            ArabicPostProcessor.sanitizeNaturalChat(leaked, DictationMode.CHAT, naturalChatStyle = true, rawTranscript = raw)
        )

        // CHAT + naturalChatStyle = false -> untouched
        assertEquals(
            leaked,
            ArabicPostProcessor.sanitizeNaturalChat(leaked, DictationMode.CHAT, naturalChatStyle = false, rawTranscript = raw)
        )

        // FORMAL (Professional) -> never touched even if naturalChatStyle = true
        val formalText = "يرجى إرسال التقرير؛ شكرًا جزيلًا."
        assertEquals(
            formalText,
            ArabicPostProcessor.sanitizeNaturalChat(formalText, DictationMode.FORMAL, naturalChatStyle = true, rawTranscript = "يرجى ارسال التقرير شكرا جزيلا")
        )
    }
}
