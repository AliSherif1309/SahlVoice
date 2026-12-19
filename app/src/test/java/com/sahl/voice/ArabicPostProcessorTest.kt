package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class ArabicPostProcessorTest {
    @Test
    fun convertsQuestionMarkAndCommaInArabic() {
        assertEquals(
            "أخبارك إيه؟ كويس، الحمد لله.",
            ArabicPostProcessor.process("أخبارك إيه ? كويس , الحمد لله .")
        )
    }

    @Test
    fun fixesInshallahVariants() {
        assertEquals(
            "هشوفك بكرة إن شاء الله.",
            ArabicPostProcessor.process("هشوفك بكرة ان شاء الله.")
        )
        assertEquals(
            "إن شاء الله نخلص بدري، تمام؟",
            ArabicPostProcessor.process("ان شاء اللة نخلص بدري , تمام ?")
        )
    }

    @Test
    fun preservesEnglishOnlyTextUntouched() {
        val english = "How are you? I'm fine, thanks."
        assertEquals(english, ArabicPostProcessor.process(english))
    }

    @Test
    fun preservesUrlsAndEmailsInsideArabic() {
        val url = "ht" + "tps://example.test/search?q=1,2"
        val email = "test@example.test"
        val input = "افتح $url وابعت على $email ؟"
        assertEquals(
            "افتح $url وابعت على $email؟",
            ArabicPostProcessor.process(input)
        )
    }

    @Test
    fun handlesMixedArabicAndEnglishText() {
        val input = "بص، اعمل update من GitHub? وبعدين check the status, please?"
        assertEquals(
            "بص، اعمل update من GitHub? وبعدين check the status, please?",
            ArabicPostProcessor.process(input)
        )
    }

    @Test
    fun convertsCommaAfterArabicBeforeEnglishTerm() {
        assertEquals(
            "تمام، GitHub جاهز.",
            ArabicPostProcessor.process("تمام, GitHub جاهز .")
        )
    }

    @Test
    fun preservesNumbersWithThousandSeparator() {
        assertEquals(
            "السعر 1,000 ريال.",
            ArabicPostProcessor.process("السعر 1,000 ريال .")
        )
    }

    @Test
    fun removesExtraSpacesBeforeArabicPunctuation() {
        assertEquals(
            "إزيك؟ كويس، تمام.",
            ArabicPostProcessor.process("إزيك   ؟ كويس\t، تمام  .")
        )
    }

    @Test
    fun handlesBlankAndEmpty() {
        assertEquals("", ArabicPostProcessor.process(""))
        assertEquals("   ", ArabicPostProcessor.process("   "))
    }
}
