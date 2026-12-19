package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardEngineTest {
    @Test
    fun arabicAndEnglishLayoutsHaveExpectedStructure() {
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"), KeyboardLayouts.NUMBER_ROW)
        assertEquals(3, KeyboardLayouts.rows(KeyboardLanguage.AR).size)
        assertEquals(3, KeyboardLayouts.rows(KeyboardLanguage.EN).size)

        val arKeys = KeyboardLayouts.rows(KeyboardLanguage.AR).flatten().toSet()
        listOf("ض", "ص", "ا", "ه", "ي", "و", "ت", "ة", "ى", "ئ", "ء", "ؤ", "د", "ظ").forEach { letter ->
            assertTrue("Missing Arabic key: $letter", letter in arKeys)
        }

        val enKeys = KeyboardLayouts.rows(KeyboardLanguage.EN).flatten().toSet()
        ('a'..'z').forEach { ch ->
            assertTrue("Missing English key: $ch", ch.toString() in enKeys)
        }
    }

    @Test
    fun shiftAndCapsLockTransitionsWorkCorrectly() {
        // First tap -> ONCE
        var state = ShiftStateMachine.onShiftTap(ShiftState.OFF, lastTapMs = 0L, nowMs = 1_000L)
        assertEquals(ShiftState.ONCE, state)

        // Second tap within window -> CAPS_LOCK
        state = ShiftStateMachine.onShiftTap(state, lastTapMs = 1_000L, nowMs = 1_250L)
        assertEquals(ShiftState.CAPS_LOCK, state)

        // Typing a char keeps CAPS_LOCK active
        assertEquals(ShiftState.CAPS_LOCK, ShiftStateMachine.afterCharacterCommitted(state))

        // Tap in CAPS_LOCK -> OFF
        state = ShiftStateMachine.onShiftTap(state, lastTapMs = 1_250L, nowMs = 2_000L)
        assertEquals(ShiftState.OFF, state)

        // Single shift resets after character commit
        assertEquals(ShiftState.OFF, ShiftStateMachine.afterCharacterCommitted(ShiftState.ONCE))

        // Slow second tap turns ONCE back to OFF instead of CAPS_LOCK
        assertEquals(ShiftState.OFF, ShiftStateMachine.onShiftTap(ShiftState.ONCE, lastTapMs = 1_000L, nowMs = 1_600L))
    }

    @Test
    fun shiftAppliesOnlyToEnglishLetters() {
        assertEquals("a", KeyboardLayouts.applyShift("a", KeyboardLanguage.EN, ShiftState.OFF))
        assertEquals("A", KeyboardLayouts.applyShift("a", KeyboardLanguage.EN, ShiftState.ONCE))
        assertEquals("A", KeyboardLayouts.applyShift("a", KeyboardLanguage.EN, ShiftState.CAPS_LOCK))
        assertEquals("ا", KeyboardLayouts.applyShift("ا", KeyboardLanguage.AR, ShiftState.ONCE))
        assertEquals("ا", KeyboardLayouts.applyShift("ا", KeyboardLanguage.AR, ShiftState.CAPS_LOCK))
    }

    @Test
    fun longPressAccentMapCoversKeyArabicLettersAndPunctuation() {
        assertEquals(listOf("أ", "إ", "آ", "ى"), KeyboardLayouts.variantsFor("ا"))
        assertEquals(listOf("ة"), KeyboardLayouts.variantsFor("ه"))
        assertEquals(listOf("ى", "ئ"), KeyboardLayouts.variantsFor("ي"))
        assertEquals(listOf("ؤ"), KeyboardLayouts.variantsFor("و"))
        assertEquals(listOf("ة"), KeyboardLayouts.variantsFor("ت"))
        assertTrue(KeyboardLayouts.variantsFor(".").containsAll(listOf("،", ",", "؟", "?", "!", ":")))
        assertTrue(KeyboardLayouts.variantsFor("ب").isEmpty())
    }

    @Test
    fun cursorSwipeMathComputesExactStepsAndRemainder() {
        assertEquals(0 to 12f, KeyboardLayouts.computeCursorDelta(12f, 16f))
        assertEquals(2 to 6f, KeyboardLayouts.computeCursorDelta(38f, 16f))
        assertEquals(-2 to -4f, KeyboardLayouts.computeCursorDelta(-36f, 16f))
        assertEquals(0 to 0f, KeyboardLayouts.computeCursorDelta(20f, 0f))
    }

    @Test
    fun smartEnterResolvesStandardImeOptions() {
        assertEquals(EnterAction.SEND, KeyboardLayouts.resolveEnterAction(4))
        assertEquals(EnterAction.SEARCH, KeyboardLayouts.resolveEnterAction(3))
        assertEquals(EnterAction.DONE, KeyboardLayouts.resolveEnterAction(6))
        assertEquals(EnterAction.NEXT, KeyboardLayouts.resolveEnterAction(5))
        assertEquals(EnterAction.GO, KeyboardLayouts.resolveEnterAction(2))
        assertEquals(EnterAction.NEWLINE, KeyboardLayouts.resolveEnterAction(0))
        // IME_FLAG_NO_ENTER_ACTION overrides action
        assertEquals(EnterAction.NEWLINE, KeyboardLayouts.resolveEnterAction(0x40000000 or 4))
    }
}
