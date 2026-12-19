package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SymSpellAndNormalizerTest {
    @Test
    fun normalizesArabicHamzaTaaMarbutaAndAlefMaksura() {
        assertEquals("اخبارك", ArabicNormalizer.normalizeKey("أخبارك"))
        assertEquals("ايه", ArabicNormalizer.normalizeKey("إيه"))
        assertEquals("تاشيره", ArabicNormalizer.normalizeKey("تأشيرة"))
        assertEquals("علي", ArabicNormalizer.normalizeKey("على"))
        assertEquals("الامن", ArabicNormalizer.normalizeKey("الأمن"))
    }

    @Test
    fun extractsWordsProperlyAcrossArabicAndEnglish() {
        val words = ArabicNormalizer.extractWords("السلام عليكم، hello world!")
        assertEquals(listOf("السلام", "عليكم", "hello", "world"), words)
    }

    @Test
    fun correctsCommonArabicTyposAndHamzasOffline() {
        val engine = SymSpellEngine(maxEditDistance = 2)
        engine.loadEntries(
            listOf(
                "السلام" to 100_000L,
                "تأشيرة" to 80_000L,
                "أخبارك" to 90_000L,
                "إيه" to 95_000L,
                "التقارير" to 50_000L
            )
        )
        assertEquals("السلام", engine.bestAutoCorrection("السللم"))
        assertEquals("تأشيرة", engine.bestAutoCorrection("تاشيره"))
        assertEquals("أخبارك", engine.bestAutoCorrection("اخبارك"))
        assertEquals("إيه", engine.bestAutoCorrection("ايه"))
        val prefixes = engine.suggest("التق", limit = 3).map { it.text }
        assertTrue(prefixes.contains("التقارير"))
    }

    @Test
    fun glossaryTermsTakePriorityOverGenericMatches() {
        val engine = SymSpellEngine(maxEditDistance = 2)
        engine.loadEntries(listOf("ساهل" to 5_000L, "سالم" to 5_000L))
        engine.applyGlossary("سهل")
        val top = engine.suggest("سهل", limit = 2).first()
        assertEquals("سهل", top.text)
    }

    @Test
    fun personalLexiconScorerRanksBigramsAheadOfFrequencyOnly() {
        val ranked = PersonalLexiconScorer.rankNextWords(
            bigramCounts = mapOf("عليكم" to 5, "يا" to 1),
            personalUnigrams = mapOf("يا" to 10, "عليكم" to 2),
            limit = 2
        )
        assertEquals("عليكم", ranked.first())
        assertNotNull(ranked)
        assertFalse(ranked.isEmpty())
    }
}
