package com.sahl.voice

import android.content.SharedPreferences
import android.database.Cursor
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickGoodnessPhrasesTest {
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

    private fun fakeCursor(
        rows: List<Map<String, Int?>>,
        onClose: (() -> Unit)? = null
    ): Cursor {
        val columns = rows.firstOrNull()?.keys?.toList().orEmpty()
        var index = -1
        return Proxy.newProxyInstance(
            Cursor::class.java.classLoader,
            arrayOf(Cursor::class.java)
        ) { _, method, args ->
            when (method.name) {
                "moveToFirst" -> {
                    if (rows.isEmpty()) false else {
                        index = 0
                        true
                    }
                }
                "getColumnIndex" -> columns.indexOf(args[0] as String)
                "isNull" -> {
                    val col = columns[args[0] as Int]
                    rows[index][col] == null
                }
                "getInt" -> {
                    val col = columns[args[0] as Int]
                    rows[index][col] ?: 0
                }
                "close" -> {
                    onClose?.invoke()
                    Unit
                }
                else -> error("Unexpected Cursor method: ${method.name}")
            }
        } as Cursor
    }

    @Test
    fun arabicCatalogMatchesRequiredGoodnessPhrases() {
        val expected = listOf(
            "السلام عليكم ورحمة الله وبركاته",
            "وعليكم السلام ورحمة الله وبركاته",
            "جزاك الله خيراً",
            "بارك الله فيك",
            "إن شاء الله",
            "ما شاء الله تبارك الله",
            "صلى الله عليه وسلم",
            "الحمد لله",
            "في الصلاة الآن، سأعاود الاتصال قريباً",
            "جمعة مباركة، اللهم صلِّ وسلّم على نبينا محمد"
        )
        assertEquals(expected, QuickGoodnessPhrases.ARABIC_PHRASES)
        assertEquals(expected, QuickGoodnessPhrases.catalogFor(KeyboardLanguage.AR))
    }

    @Test
    fun englishCatalogMatchesRequiredGoodnessPhrases() {
        val expected = listOf(
            "Assalamu Alaikum",
            "Wa Alaikum Assalam",
            "JazakAllah Khair",
            "BarakAllahu Feek",
            "InshaAllah",
            "MashaAllah",
            "Alhamdulillah",
            "In prayer now, I'll get back to you shortly."
        )
        assertEquals(expected, QuickGoodnessPhrases.ENGLISH_PHRASES)
        assertEquals(expected, QuickGoodnessPhrases.catalogFor(KeyboardLanguage.EN))
    }

    @Test
    fun standaloneFallbackPreservesDefaultCatalogOrderWithNoHighlights() {
        val ar = QuickGoodnessPhrases.phrasesFor(KeyboardLanguage.AR, UnionPrayerContext.STANDALONE)
        assertEquals(QuickGoodnessPhrases.ARABIC_PHRASES, ar.map { it.text })
        assertTrue(ar.all { it.highlight == GoodnessPhraseHighlight.NONE })

        val en = QuickGoodnessPhrases.phrasesFor(KeyboardLanguage.EN, UnionPrayerContext.STANDALONE)
        assertEquals(QuickGoodnessPhrases.ENGLISH_PHRASES, en.map { it.text })
        assertTrue(en.all { it.highlight == GoodnessPhraseHighlight.NONE })
    }

    @Test
    fun inPrayerWindowFloatsPrayerPhraseToFirstSlotWithoutDuplicates() {
        val ctx = UnionPrayerContext(inPrayerWindow = true, isFriday = false, fromUnion = true)

        val ar = QuickGoodnessPhrases.phrasesFor(KeyboardLanguage.AR, ctx)
        assertEquals(QuickGoodnessPhrases.ARABIC_PHRASES.size, ar.size)
        assertEquals(ar.size, ar.map { it.text }.toSet().size)
        assertEquals(QuickGoodnessPhrases.ARABIC_IN_PRAYER_PHRASE, ar[0].text)
        assertEquals(GoodnessPhraseHighlight.PRAYER_WINDOW, ar[0].highlight)
        assertEquals("السلام عليكم ورحمة الله وبركاته", ar[1].text)
        assertTrue(ar.drop(1).all { it.highlight == GoodnessPhraseHighlight.NONE })

        val en = QuickGoodnessPhrases.phrasesFor(KeyboardLanguage.EN, ctx)
        assertEquals(QuickGoodnessPhrases.ENGLISH_PHRASES.size, en.size)
        assertEquals(en.size, en.map { it.text }.toSet().size)
        assertEquals(QuickGoodnessPhrases.ENGLISH_IN_PRAYER_PHRASE, en[0].text)
        assertEquals(GoodnessPhraseHighlight.PRAYER_WINDOW, en[0].highlight)
        assertEquals("Assalamu Alaikum", en[1].text)
    }

    @Test
    fun fridayFloatsFridayGreetingToTopInArabicAndPreservesEnglishCatalog() {
        val ctx = UnionPrayerContext(inPrayerWindow = false, isFriday = true, fromUnion = true)

        val ar = QuickGoodnessPhrases.phrasesFor(KeyboardLanguage.AR, ctx)
        assertEquals(QuickGoodnessPhrases.ARABIC_PHRASES.size, ar.size)
        assertEquals(ar.size, ar.map { it.text }.toSet().size)
        assertEquals(QuickGoodnessPhrases.ARABIC_FRIDAY_PHRASE, ar[0].text)
        assertEquals(GoodnessPhraseHighlight.FRIDAY, ar[0].highlight)
        assertEquals("السلام عليكم ورحمة الله وبركاته", ar[1].text)
        assertTrue(ar.drop(1).all { it.highlight == GoodnessPhraseHighlight.NONE })

        val en = QuickGoodnessPhrases.phrasesFor(KeyboardLanguage.EN, ctx)
        assertEquals(QuickGoodnessPhrases.ENGLISH_PHRASES, en.map { it.text })
        assertTrue(en.all { it.highlight == GoodnessPhraseHighlight.NONE })
    }

    @Test
    fun fridayDuringPrayerWindowPlacesPrayerPhraseFirstAndFridayPhraseSecond() {
        val ctx = UnionPrayerContext(inPrayerWindow = true, isFriday = true, fromUnion = true)

        val ar = QuickGoodnessPhrases.phrasesFor(KeyboardLanguage.AR, ctx)
        assertEquals(QuickGoodnessPhrases.ARABIC_PHRASES.size, ar.size)
        assertEquals(ar.size, ar.map { it.text }.toSet().size)
        assertEquals(QuickGoodnessPhrases.ARABIC_IN_PRAYER_PHRASE, ar[0].text)
        assertEquals(GoodnessPhraseHighlight.PRAYER_WINDOW, ar[0].highlight)
        assertEquals(QuickGoodnessPhrases.ARABIC_FRIDAY_PHRASE, ar[1].text)
        assertEquals(GoodnessPhraseHighlight.FRIDAY, ar[1].highlight)
        assertEquals("السلام عليكم ورحمة الله وبركاته", ar[2].text)
        assertTrue(ar.drop(2).all { it.highlight == GoodnessPhraseHighlight.NONE })
    }

    @Test
    fun unionReaderParsesPrayerAndFridayFlagsAndClosesCursor() {
        var closed = false
        val cursor = fakeCursor(
            listOf(
                mapOf(
                    SahlAdhanUnionContract.COL_IN_PRAYER_WINDOW to 1,
                    SahlAdhanUnionContract.COL_IS_FRIDAY to 1
                )
            ),
            onClose = { closed = true }
        )
        val state = SahlPrayerStateReader.read { cursor }
        assertTrue(closed)
        assertTrue(state.fromUnion)
        assertTrue(state.inPrayerWindow)
        assertTrue(state.isFriday)

        val prayerOnly = SahlPrayerStateReader.read {
            fakeCursor(listOf(mapOf("in_prayer_window" to 1, "is_friday" to 0)))
        }
        assertTrue(prayerOnly.inPrayerWindow)
        assertFalse(prayerOnly.isFriday)

        val fridayOnly = SahlPrayerStateReader.read {
            fakeCursor(listOf(mapOf("in_prayer_window" to 0, "is_friday" to 1)))
        }
        assertFalse(fridayOnly.inPrayerWindow)
        assertTrue(fridayOnly.isFriday)
    }

    @Test
    fun unionReaderFallsBackGracefullyWhenSahlAdhanIsAbsentOrDenied() {
        assertEquals(UnionPrayerContext.STANDALONE, SahlPrayerStateReader.read { null })
        assertEquals(
            UnionPrayerContext.STANDALONE,
            SahlPrayerStateReader.read { throw SecurityException("Missing com.sahl.permission.UNION_READ") }
        )
        assertEquals(
            UnionPrayerContext.STANDALONE,
            SahlPrayerStateReader.read { throw IllegalArgumentException("Unknown authority com.sahl.adhan.union") }
        )
        assertEquals(
            UnionPrayerContext.STANDALONE,
            SahlPrayerStateReader.read { fakeCursor(emptyList()) }
        )
        val missingCols = SahlPrayerStateReader.read {
            fakeCursor(listOf(mapOf("other_col" to 1)))
        }
        assertFalse(missingCols.inPrayerWindow)
        assertFalse(missingCols.isFriday)
    }

    @Test
    fun formatForCommitAlwaysAppendsTrailingSpaceAndSeparatesPreviousWord() {
        assertEquals("الحمد لله ", QuickGoodnessPhrases.formatForCommit("الحمد لله"))
        assertEquals("الحمد لله ", QuickGoodnessPhrases.formatForCommit("الحمد لله", textBeforeCursor = " "))
        assertEquals("الحمد لله ", QuickGoodnessPhrases.formatForCommit("الحمد لله", textBeforeCursor = "("))
        assertEquals(" الحمد لله ", QuickGoodnessPhrases.formatForCommit("الحمد لله", textBeforeCursor = "مرحبا"))
        assertEquals(
            "الحمد لله ",
            QuickGoodnessPhrases.formatForCommit("الحمد لله", textBeforeCursor = "مرحبا", hasSelection = true)
        )
        assertEquals("InshaAllah ", QuickGoodnessPhrases.formatForCommit("InshaAllah"))
    }

    @Test
    fun settingsToggleDefaultsOnPersistsAndGatesQuickPhrasesPanel() {
        val prefs = SecurePrefs(inMemoryBooleanPrefs())
        assertTrue(prefs.quickGoodnessPhrases)

        assertTrue(ImePanelStateMachine.isPanelAllowed(ImePanelMode.QUICK_PHRASES, prefs.quickGoodnessPhrases))
        assertEquals(
            ImePanelMode.QUICK_PHRASES,
            ImePanelStateMachine.toggle(
                current = ImePanelMode.KEYBOARD,
                target = ImePanelMode.QUICK_PHRASES,
                defaultReturn = ImePanelMode.KEYBOARD,
                quickPhrasesEnabled = prefs.quickGoodnessPhrases
            )
        )

        prefs.quickGoodnessPhrases = false
        assertFalse(prefs.quickGoodnessPhrases)
        assertFalse(ImePanelStateMachine.isPanelAllowed(ImePanelMode.QUICK_PHRASES, prefs.quickGoodnessPhrases))
        assertEquals(
            ImePanelMode.KEYBOARD,
            ImePanelStateMachine.toggle(
                current = ImePanelMode.KEYBOARD,
                target = ImePanelMode.QUICK_PHRASES,
                defaultReturn = ImePanelMode.KEYBOARD,
                quickPhrasesEnabled = prefs.quickGoodnessPhrases
            )
        )
        assertEquals(
            ImePanelMode.VOICE,
            ImePanelStateMachine.toggle(
                current = ImePanelMode.VOICE,
                target = ImePanelMode.QUICK_PHRASES,
                defaultReturn = ImePanelMode.VOICE,
                quickPhrasesEnabled = prefs.quickGoodnessPhrases
            )
        )
        assertEquals(
            ImePanelMode.KEYBOARD,
            ImePanelStateMachine.resolveVisiblePanel(
                current = ImePanelMode.QUICK_PHRASES,
                quickPhrasesEnabled = prefs.quickGoodnessPhrases,
                defaultReturn = ImePanelMode.KEYBOARD
            )
        )

        prefs.quickGoodnessPhrases = true
        assertTrue(prefs.quickGoodnessPhrases)
    }
}
