package com.sahl.voice

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DictationHistoryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun capsAtLastTwentyAndReopensWithMetadata() {
        val file = File(folder.root, "history.json")
        val history = DictationHistory(file)
        assertTrue(history.recent().isEmpty())
        repeat(24) { index -> history.add(VoiceTranscript("نص $index", VoiceProvider.GROQ), DictationMode.FORMAL) }
        val reopened = DictationHistory(file).recent()
        assertEquals((23 downTo 4).map { "نص $it" }, reopened.map { it.text })
        assertEquals(20, reopened.map { it.id }.toSet().size)
        assertTrue(reopened.all { it.timestampMs > 0 && it.mode == DictationMode.FORMAL && it.provider == VoiceProvider.GROQ })
        assertEquals(history.recent(), reopened)
        assertEquals(listOf("history.json"), folder.root.list()!!.toList())
    }

    @Test fun deletesOneAndClearsAllAcrossInstances() {
        val file = File(folder.root, "history.json")
        val history = DictationHistory(file)
        repeat(3) { history.add(VoiceTranscript("Text $it", VoiceProvider.GEMINI), DictationMode.CHAT) }
        val middle = history.recent()[1]
        DictationHistory(file).delete(middle.id)
        assertEquals(listOf("Text 2", "Text 0"), history.recent().map { it.text })
        history.clear()
        assertTrue(DictationHistory(file).recent().isEmpty())
    }
}
