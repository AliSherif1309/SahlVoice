package com.sahl.voice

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
}
