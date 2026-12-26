package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Keyboard10xUpgradeTest {

    private fun simulateSwipePath(
        engine: SwipeTypingEngine,
        language: KeyboardLanguage,
        keys: List<String>,
        jitter: Float = 0.01f
    ): List<SwipePoint> {
        val centers = keys.mapNotNull { engine.keyCenter(language, it) }
        val dense = ArrayList<SwipePoint>()
        for (i in 0 until centers.lastIndex) {
            val a = centers[i]
            val b = centers[i + 1]
            for (step in 0..4) {
                val t = step / 5f
                val jx = if (step % 2 == 0) jitter else -jitter
                dense.add(SwipePoint((a.x + (b.x - a.x) * t + jx).coerceIn(0f, 1f), (a.y + (b.y - a.y) * t).coerceIn(0f, 1f)))
            }
        }
        centers.lastOrNull()?.let { dense.add(it) }
        return dense
    }

    @Test
    fun swipeTypingDecodesEnglishAndArabicWordsAccurately() {
        val engine = SwipeTypingEngine()
        engine.loadEntries(
            listOf(
                "hello" to 80_000L,
                "help" to 40_000L,
                "world" to 75_000L,
                "thanks" to 70_000L,
                "morning" to 65_000L,
                "السلام" to 90_000L,
                "عليكم" to 85_000L,
                "أخبارك" to 80_000L,
                "صباح" to 75_000L,
                "تمام" to 70_000L
            )
        )

        val enPath = simulateSwipePath(engine, KeyboardLanguage.EN, listOf("h", "e", "l", "o"))
        val enResult = engine.decode(enPath, KeyboardLanguage.EN, limit = 3)
        assertTrue("Expected English swipe match", enResult.isNotEmpty())
        assertEquals("hello", enResult.first().word)

        val enWorld = simulateSwipePath(engine, KeyboardLanguage.EN, listOf("w", "o", "r", "l", "d"))
        assertEquals("world", engine.decode(enWorld, KeyboardLanguage.EN, limit = 3).first().word)

        val arPath = simulateSwipePath(engine, KeyboardLanguage.AR, listOf("ا", "ل", "س", "ل", "ا", "م"))
        val arResult = engine.decode(arPath, KeyboardLanguage.AR, limit = 3)
        assertTrue("Expected Arabic swipe match", arResult.isNotEmpty())
        assertEquals("السلام", arResult.first().word)

        val arAkhbarak = simulateSwipePath(engine, KeyboardLanguage.AR, listOf("ا", "خ", "ب", "ا", "ر", "ك"))
        assertEquals("أخبارك", engine.decode(arAkhbarak, KeyboardLanguage.AR, limit = 3).first().word)
    }

    @Test
    fun swipeTypingRejectsShortTapsAndSupportsGlossaryReload() {
        val engine = SwipeTypingEngine()
        engine.loadEntries(listOf("hello" to 50_000L))
        val tinyTap = listOf(SwipePoint(0.5f, 0.5f), SwipePoint(0.51f, 0.51f))
        assertTrue(engine.decode(tinyTap, KeyboardLanguage.EN).isEmpty())

        engine.replaceGlossary("SahlVoice")
        val path = simulateSwipePath(engine, KeyboardLanguage.EN, listOf("s", "a", "h", "l", "v", "o", "i", "c", "e"), jitter = 0.005f)
        val decoded = engine.decode(path, KeyboardLanguage.EN, limit = 3)
        assertTrue("Glossary term should be swipeable", decoded.any { it.word == "SahlVoice" })
    }

    @Test
    fun autoCapitalizationRespectsSentenceBoundariesAndFieldTypes() {
        val normalText = 0x00000001 // TYPE_CLASS_TEXT
        val emailText = 0x00000001 or 0x00000020
        val uriText = 0x00000001 or 0x00000010
        val passwordText = 0x00000001 or 0x00000080
        val capWordsText = 0x00000001 or 0x00002000
        val capCharsText = 0x00000001 or 0x00001000

        // Start of empty field -> ONCE
        assertEquals(ShiftState.ONCE, KeyboardLayouts.resolveAutoShift(true, KeyboardLanguage.EN, normalText, "", ShiftState.OFF))
        // After sentence-ending punctuation + space -> ONCE
        assertEquals(ShiftState.ONCE, KeyboardLayouts.resolveAutoShift(true, KeyboardLanguage.EN, normalText, "Hello. ", ShiftState.OFF))
        assertEquals(ShiftState.ONCE, KeyboardLayouts.resolveAutoShift(true, KeyboardLanguage.EN, normalText, "Really? ", ShiftState.OFF))
        assertEquals(ShiftState.ONCE, KeyboardLayouts.resolveAutoShift(true, KeyboardLanguage.EN, normalText, "Line 1\n", ShiftState.OFF))
        // Mid-sentence -> OFF
        assertEquals(ShiftState.OFF, KeyboardLayouts.resolveAutoShift(true, KeyboardLanguage.EN, normalText, "Hello ", ShiftState.OFF))
        // Never auto-cap in email, URI, password, or Arabic
        assertEquals(ShiftState.OFF, KeyboardLayouts.resolveAutoShift(true, KeyboardLanguage.EN, emailText, "", ShiftState.OFF))
        assertEquals(ShiftState.OFF, KeyboardLayouts.resolveAutoShift(true, KeyboardLanguage.EN, uriText, "", ShiftState.OFF))
        assertEquals(ShiftState.OFF, KeyboardLayouts.resolveAutoShift(true, KeyboardLanguage.EN, passwordText, "", ShiftState.OFF))
        assertEquals(ShiftState.OFF, KeyboardLayouts.resolveAutoShift(true, KeyboardLanguage.AR, normalText, "", ShiftState.OFF))
        // Explicit CAP_WORDS and CAP_CHARACTERS flags
        assertEquals(ShiftState.ONCE, KeyboardLayouts.resolveAutoShift(true, KeyboardLanguage.EN, capWordsText, "john ", ShiftState.OFF))
        assertEquals(ShiftState.CAPS_LOCK, KeyboardLayouts.resolveAutoShift(true, KeyboardLanguage.EN, capCharsText, "ab", ShiftState.OFF))
        // Preserves manual CAPS_LOCK
        assertEquals(ShiftState.CAPS_LOCK, KeyboardLayouts.resolveAutoShift(true, KeyboardLanguage.EN, normalText, "hello ", ShiftState.CAPS_LOCK))
    }

    @Test
    fun fieldContextResolvesSmartInitialPanelAndContextKeys() {
        val passwordType = 0x00000001 or 0x00000080
        val phoneType = 0x00000003
        val numberType = 0x00000002
        val emailType = 0x00000001 or 0x00000020
        val uriType = 0x00000001 or 0x00000010

        assertEquals(InputFieldContext.PASSWORD, KeyboardLayouts.resolveFieldContext(passwordType))
        assertEquals(InputFieldContext.PHONE, KeyboardLayouts.resolveFieldContext(phoneType))
        assertEquals(InputFieldContext.NUMERIC, KeyboardLayouts.resolveFieldContext(numberType))
        assertEquals(InputFieldContext.EMAIL, KeyboardLayouts.resolveFieldContext(emailType))
        assertEquals(InputFieldContext.URI, KeyboardLayouts.resolveFieldContext(uriType))

        // Password auto-opens KEYBOARD even if user prefers VOICE
        assertEquals(ImePanelMode.KEYBOARD, KeyboardLayouts.resolveInitialPanelForField(DefaultStartPanel.VOICE, InputFieldContext.PASSWORD))
        // Phone / Numeric auto-open NUMPAD
        assertEquals(ImePanelMode.NUMPAD, KeyboardLayouts.resolveInitialPanelForField(DefaultStartPanel.VOICE, InputFieldContext.PHONE))
        assertEquals(ImePanelMode.NUMPAD, KeyboardLayouts.resolveInitialPanelForField(DefaultStartPanel.KEYBOARD, InputFieldContext.NUMERIC))

        // Dynamic bottom-row quick keys
        assertEquals("@", KeyboardLayouts.quickKeyForContext(KeyboardLanguage.EN, InputFieldContext.EMAIL))
        assertEquals("/", KeyboardLayouts.quickKeyForContext(KeyboardLanguage.EN, InputFieldContext.URI))
        assertTrue(KeyboardLayouts.variantsFor("@").contains(".com"))
        assertTrue(KeyboardLayouts.variantsFor("/").contains("https://"))
    }

    @Test
    fun smartPunctuationCollapsesAutoSpaceCleanly() {
        val collapsed = KeyboardLayouts.smartPunctuationEdit("hello ", ".", justAutoSpaced = true)
        assertEquals(1, collapsed.deleteBefore)
        assertEquals(". ", collapsed.commitText)

        val arabicComma = KeyboardLayouts.smartPunctuationEdit("مرحبا ", "،", justAutoSpaced = true)
        assertEquals(1, arabicComma.deleteBefore)
        assertEquals("، ", arabicComma.commitText)

        val manualSpace = KeyboardLayouts.smartPunctuationEdit("hello ", ".", justAutoSpaced = false)
        assertEquals(0, manualSpace.deleteBefore)
        assertEquals(".", manualSpace.commitText)
    }

    @Test
    fun casePreservingAutoCorrectAndBuiltInNextWordsWork() {
        val engine = SymSpellEngine(maxEditDistance = 2)
        engine.loadEntries(listOf("hello" to 90_000L, "morning" to 70_000L))
        assertEquals("Hello", engine.bestAutoCorrection("Helo", preferredLanguage = KeyboardLanguage.EN))
        assertEquals("HELLO", engine.bestAutoCorrection("HELO", preferredLanguage = KeyboardLanguage.EN))
        assertEquals("hello", engine.bestAutoCorrection("helo", preferredLanguage = KeyboardLanguage.EN))

        assertEquals("عليكم", KeyboardLayouts.builtInNextWords("السلام", KeyboardLanguage.AR).first())
        assertEquals("شاء", KeyboardLayouts.builtInNextWords("ان", KeyboardLanguage.AR).first())
        assertEquals("you", KeyboardLayouts.builtInNextWords("Thank", KeyboardLanguage.EN).first())
        assertEquals("morning", KeyboardLayouts.builtInNextWords("good", KeyboardLanguage.EN).first())
    }

    @Test
    fun inlineEmojiSuggestionAndTextEditPanelToggleWork() {
        assertEquals("😂", EmojiCatalog.suggestForWord("ضحك"))
        assertEquals("🙏", EmojiCatalog.suggestForWord("شكرا"))
        assertEquals("🔥", EmojiCatalog.suggestForWord("fire"))
        assertNull(EmojiCatalog.suggestForWord("xyznonexistent"))
        assertNotNull(EmojiCatalog.QUICK_FILTERS.firstOrNull())

        assertEquals(ImePanelMode.TEXT_EDIT, ImePanelStateMachine.toggle(ImePanelMode.KEYBOARD, ImePanelMode.TEXT_EDIT))
        assertEquals(
            ImePanelMode.KEYBOARD,
            ImePanelStateMachine.toggle(ImePanelMode.TEXT_EDIT, ImePanelMode.TEXT_EDIT, defaultReturn = ImePanelMode.KEYBOARD)
        )
    }

    @Test
    fun primaryHintsHideRedundantDigitsWhenNumberRowIsVisible() {
        assertEquals("1", KeyboardLayouts.primaryHintFor("q", KeyboardLanguage.EN, showNumberRow = false))
        assertNull(KeyboardLayouts.primaryHintFor("q", KeyboardLanguage.EN, showNumberRow = true))
        assertEquals("é", KeyboardLayouts.primaryHintFor("e", KeyboardLanguage.EN, showNumberRow = true))
        assertEquals("أ", KeyboardLayouts.primaryHintFor("ا", KeyboardLanguage.AR, showNumberRow = true))
    }
}
