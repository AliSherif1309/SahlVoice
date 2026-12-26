package com.sahl.voice

import java.util.Locale

internal enum class ShiftState {
    OFF,
    ONCE,
    CAPS_LOCK
}

internal enum class KeyboardHeight(val scale: Float) {
    COMPACT(0.9f),
    NORMAL(1.0f),
    TALL(1.16f)
}

internal enum class OneHandedMode {
    OFF,
    LEFT,
    RIGHT
}

internal enum class EnterAction {
    NEWLINE,
    SEND,
    SEARCH,
    DONE,
    NEXT,
    GO
}

internal object ShiftStateMachine {
    const val DOUBLE_TAP_WINDOW_MS = 350L

    fun onShiftTap(current: ShiftState, lastTapMs: Long, nowMs: Long): ShiftState = when (current) {
        ShiftState.CAPS_LOCK -> ShiftState.OFF
        ShiftState.ONCE -> if (nowMs - lastTapMs in 0..DOUBLE_TAP_WINDOW_MS) {
            ShiftState.CAPS_LOCK
        } else {
            ShiftState.OFF
        }
        ShiftState.OFF -> ShiftState.ONCE
    }

    fun afterCharacterCommitted(current: ShiftState): ShiftState =
        if (current == ShiftState.ONCE) ShiftState.OFF else current
}

internal object KeyboardLayouts {
    val NUMBER_ROW: List<String> = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
    val ARABIC_INDIC_NUMBER_ROW: List<String> = listOf("١", "٢", "٣", "٤", "٥", "٦", "٧", "٨", "٩", "٠")

    val SYMBOLS_PAGE_1: List<List<String>> = listOf(
        listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
        listOf("+", "-", "/", ":", ".", ",", "،"),
        listOf("?", "؟", "@", "#", "%", "(", ")"),
        listOf("=", "*", "&", "!", "\"", "'")
    )

    val SYMBOLS_PAGE_2: List<List<String>> = listOf(
        listOf("$", "£", "€", "_", "\\", "|", "~", "^", "`", ";"),
        listOf("[", "]", "{", "}", "<", ">", "«", "»"),
        listOf("َ", "ُ", "ِ", "ْ", "ّ", "ً", "ٌ", "ٍ"),
        listOf("ـ", "…", "•", "°", "©", "®")
    )

    fun numberRow(language: KeyboardLanguage, useArabicIndic: Boolean): List<String> =
        if (language == KeyboardLanguage.AR && useArabicIndic) ARABIC_INDIC_NUMBER_ROW else NUMBER_ROW

    fun shouldApplyDoubleSpacePeriod(
        enabled: Boolean,
        lastSpaceMs: Long,
        nowMs: Long,
        textBeforeCursor: String
    ): Boolean {
        if (!enabled) return false
        if (nowMs - lastSpaceMs !in 1..500L) return false
        if (textBeforeCursor.length < 2) return false
        if (!textBeforeCursor.endsWith(" ")) return false
        val prev = textBeforeCursor[textBeforeCursor.length - 2]
        return prev.isLetterOrDigit() || prev in ")\"'"
    }

    val ARABIC_ROWS: List<List<String>> = listOf(
        listOf("ض", "ص", "ث", "ق", "ف", "غ", "ع", "ه", "خ", "ح", "ج", "د"),
        listOf("ش", "س", "ي", "ب", "ل", "ا", "ت", "ن", "م", "ك", "ط"),
        listOf("ذ", "ئ", "ء", "ؤ", "ر", "لا", "ى", "ة", "و", "ز", "ظ")
    )

    val ENGLISH_ROWS: List<List<String>> = listOf(
        listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"),
        listOf("z", "x", "c", "v", "b", "n", "m")
    )

    val LONG_PRESS_VARIANTS: Map<String, List<String>> = mapOf(
        "ا" to listOf("أ", "إ", "آ", "ى"),
        "ه" to listOf("ة"),
        "ي" to listOf("ى", "ئ"),
        "و" to listOf("ؤ"),
        "ت" to listOf("ة"),
        "." to listOf("،", ",", "؟", "?", "!", ":"),
        "؟" to listOf("?", "!", ".", "،", ":"),
        "?" to listOf("؟", "!", ".", ",", ":")
    )

    private const val IME_MASK_ACTION = 0x000000FF
    private const val IME_FLAG_NO_ENTER_ACTION = 0x40000000
    private const val IME_ACTION_GO = 2
    private const val IME_ACTION_SEARCH = 3
    private const val IME_ACTION_SEND = 4
    private const val IME_ACTION_NEXT = 5
    private const val IME_ACTION_DONE = 6

    fun rows(language: KeyboardLanguage): List<List<String>> = when (language) {
        KeyboardLanguage.AR -> ARABIC_ROWS
        KeyboardLanguage.EN -> ENGLISH_ROWS
    }

    fun applyShift(key: String, language: KeyboardLanguage, shift: ShiftState): String =
        if (language == KeyboardLanguage.EN && shift != ShiftState.OFF) {
            key.uppercase(Locale.ROOT)
        } else {
            key
        }

    fun variantsFor(key: String): List<String> = LONG_PRESS_VARIANTS[key] ?: emptyList()

    fun quickPunctuation(language: KeyboardLanguage): String =
        if (language == KeyboardLanguage.AR) "؟" else "."

    fun computeCursorDelta(accumulatedPx: Float, stepPx: Float): Pair<Int, Float> {
        if (stepPx <= 0f) return 0 to 0f
        val steps = (accumulatedPx / stepPx).toInt()
        val remainder = accumulatedPx - (steps * stepPx)
        return steps to remainder
    }

    fun resolveEnterAction(imeOptions: Int): EnterAction {
        if ((imeOptions and IME_FLAG_NO_ENTER_ACTION) != 0) return EnterAction.NEWLINE
        return when (imeOptions and IME_MASK_ACTION) {
            IME_ACTION_SEND -> EnterAction.SEND
            IME_ACTION_SEARCH -> EnterAction.SEARCH
            IME_ACTION_DONE -> EnterAction.DONE
            IME_ACTION_NEXT -> EnterAction.NEXT
            IME_ACTION_GO -> EnterAction.GO
            else -> EnterAction.NEWLINE
        }
    }
}
