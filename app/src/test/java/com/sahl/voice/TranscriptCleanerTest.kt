package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptCleanerTest {
    @Test fun removesFillersFromUserScreenshotExamples() {
        val input = "Sorry, Nicolas, for my late reply. Uh, for the results, I can provided early morning, hopefully. " +
            "For the alinity, also most of the samples went to the alinity, uh, with the exception of some delayed happened."
        val expected = "Sorry, Nicolas, for my late reply. For the results, I can provided early morning, hopefully. " +
            "For the alinity, also most of the samples went to the alinity, with the exception of some delayed happened."
        assertEquals(expected, TranscriptCleaner.removeFillers(input))
    }

    @Test fun removesSentenceInitialAndStartOfTextFillersWithCapitalization() {
        assertEquals("For the results", TranscriptCleaner.removeFillers("Uh, for the results"))
        assertEquals("Let's go", TranscriptCleaner.removeFillers("Um... let's go"))
        assertEquals("Hello there", TranscriptCleaner.removeFillers("Uh, um, hello there"))
        assertEquals("Really? Yes.", TranscriptCleaner.removeFillers("Really? Um, yes."))
        assertEquals("Line one.\nLine two.", TranscriptCleaner.removeFillers("Line one.\nUh, line two."))
        assertEquals("I went home.", TranscriptCleaner.removeFillers("Uh, I went home."))
        assertEquals("Late reply. For the results.", TranscriptCleaner.removeFillers("Late reply. Uh. For the results."))
    }

    @Test fun removesMidSentenceAndTrailingFillersCleanly() {
        assertEquals("went to the alinity, with the exception", TranscriptCleaner.removeFillers("went to the alinity, uh, with the exception"))
        assertEquals("went to the alinity, with the exception", TranscriptCleaner.removeFillers("went to the alinity, um with the exception"))
        assertEquals("went to the alinity with the exception", TranscriptCleaner.removeFillers("went to the alinity uh, with the exception"))
        assertEquals("went to the alinity with the exception", TranscriptCleaner.removeFillers("went to the alinity uh with the exception"))
        assertEquals("went to the alinity with the exception", TranscriptCleaner.removeFillers("went to the alinity uhh umm with the exception"))
        assertEquals("I think we should", TranscriptCleaner.removeFillers("I think—uh—we should"))
        assertEquals("I will check.", TranscriptCleaner.removeFillers("I will check, uh."))
        assertEquals("I will check", TranscriptCleaner.removeFillers("I will check, um"))
        assertEquals("I will check.", TranscriptCleaner.removeFillers("I will check erm."))
        assertEquals("Wait a second.", TranscriptCleaner.removeFillers("Hmm, wait a second."))
    }

    @Test fun removesArabicHesitationFillersAndPreservesCodeSwitching() {
        assertEquals("خلينا نبدأ الاجتماع", TranscriptCleaner.removeFillers("اممم، خلينا نبدأ الاجتماع"))
        assertEquals("في المختبر، خلصنا العينات", TranscriptCleaner.removeFillers("في المختبر، امم، خلصنا العينات"))
        assertEquals("أعمل update على GitHub.", TranscriptCleaner.removeFillers("أممم، أعمل uh update على GitHub."))
        assertEquals("سأتحقق الآن.", TranscriptCleaner.removeFillers("هممم، سأتحقق الآن، آآه."))
    }

    @Test fun fillerOnlyTranscriptReturnsEmpty() {
        assertEquals("", TranscriptCleaner.removeFillers("Uh"))
        assertEquals("", TranscriptCleaner.removeFillers("Uh."))
        assertEquals("", TranscriptCleaner.removeFillers("Uh, um..."))
        assertEquals("", TranscriptCleaner.removeFillers("اممم"))
    }

    @Test fun preservesRealWordsAndHyphenatedResponses() {
        val safeEnglish = "Uh-huh, I brought an umbrella in the summer for the human at the ER. Ah, I see, mm-hmm."
        assertEquals(safeEnglish, TranscriptCleaner.removeFillers(safeEnglish))

        val safeArabic = "آه، إيه الأخبار؟ أم محمد مع الأمم المتحدة، وهم عندهم همم عالية."
        assertEquals(safeArabic, TranscriptCleaner.removeFillers(safeArabic))
    }
}
