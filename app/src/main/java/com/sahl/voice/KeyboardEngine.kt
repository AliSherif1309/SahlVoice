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

internal enum class InputFieldContext {
    NORMAL,
    EMAIL,
    URI,
    NUMERIC,
    PHONE,
    PASSWORD
}

internal data class SmartPunctuationEdit(
    val deleteBefore: Int,
    val commitText: String
)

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
        listOf("@", "#", "$", "_", "&", "-", "+", "(", ")", "/"),
        listOf("*", "\"", "'", ":", ";", "!", "?", "؟", "،"),
        listOf(".", ",", "%", "=", "~", "\\")
    )

    val SYMBOLS_PAGE_2: List<List<String>> = listOf(
        listOf("£", "€", "﷼", "¥", "^", "°", "[", "]", "{", "}"),
        listOf("<", ">", "«", "»", "|", "`", "•", "…", "—", "§"),
        listOf("َ", "ُ", "ِ", "ْ", "ّ", "ً", "ٌ", "ٍ", "ـ"),
        listOf("©", "®", "™", "✓", "×", "÷")
    )

    val NUMERIC_PAD_ROWS: List<List<String>> = listOf(
        listOf("1", "2", "3", "-"),
        listOf("4", "5", "6", " "),
        listOf("7", "8", "9", "."),
        listOf(",", "0", "+")
    )

    val PHONE_PAD_ROWS: List<List<String>> = listOf(
        listOf("1", "2", "3", "-"),
        listOf("4", "5", "6", " "),
        listOf("7", "8", "9", "+"),
        listOf("*", "0", "#")
    )

    fun numberRow(language: KeyboardLanguage, useArabicIndic: Boolean): List<String> =
        if (language == KeyboardLanguage.AR && useArabicIndic) ARABIC_INDIC_NUMBER_ROW else NUMBER_ROW

    fun symbolsPage1(language: KeyboardLanguage, useArabicIndic: Boolean): List<List<String>> {
        val firstRow = numberRow(language, useArabicIndic)
        return listOf(firstRow) + SYMBOLS_PAGE_1.drop(1)
    }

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
        // Arabic letter variants & tashkeel
        "ا" to listOf("أ", "إ", "آ", "ى"),
        "ه" to listOf("ة"),
        "ي" to listOf("ى", "ئ"),
        "و" to listOf("ؤ"),
        "ت" to listOf("ة"),
        "ل" to listOf("لا", "لأ", "لإ", "لآ"),
        "ك" to listOf("گ", "ک"),
        "ذ" to listOf("ّ", "َ", "ُ", "ِ", "ْ", "ً", "ٌ", "ٍ"),
        "لا" to listOf("لأ", "لإ", "لآ"),
        // English numbers (top row) & symbols / accents
        "q" to listOf("1"),
        "w" to listOf("2"),
        "e" to listOf("3", "é", "è", "ê", "ë"),
        "r" to listOf("4"),
        "t" to listOf("5"),
        "y" to listOf("6"),
        "u" to listOf("7", "ú", "ù", "û", "ü"),
        "i" to listOf("8", "í", "ì", "î", "ï"),
        "o" to listOf("9", "ó", "ò", "ô", "ö"),
        "p" to listOf("0"),
        "a" to listOf("@", "á", "à", "â", "ä"),
        "s" to listOf("#", "$"),
        "d" to listOf("$", "€", "£"),
        "f" to listOf("%", "_"),
        "g" to listOf("&"),
        "h" to listOf("-", "_"),
        "j" to listOf("+", "="),
        "k" to listOf("(", "["),
        "l" to listOf(")", "]"),
        "z" to listOf("*"),
        "x" to listOf("\"", "«", "»"),
        "c" to listOf("'", "ç"),
        "v" to listOf(":"),
        "b" to listOf(";"),
        "n" to listOf("!", "ñ"),
        "m" to listOf("?"),
        // Punctuation & context keys
        "." to listOf("،", ",", "؟", "?", "!", ":", ";", "…"),
        "؟" to listOf("?", "!", ".", "،", ":", "؛", "…"),
        "?" to listOf("؟", "!", ".", ",", ":", ";", "…"),
        "،" to listOf(",", ".", "؛", ":", "؟", "!"),
        "," to listOf("،", ".", ";", ":", "?", "!"),
        "@" to listOf(".com", ".net", ".org", ".eg", ".sa", ".qa"),
        "/" to listOf(".com", "https://", "www.", ".org", ".net")
    )

    private const val IME_MASK_ACTION = 0x000000FF
    private const val IME_FLAG_NO_ENTER_ACTION = 0x40000000
    private const val IME_ACTION_GO = 2
    private const val IME_ACTION_SEARCH = 3
    private const val IME_ACTION_SEND = 4
    private const val IME_ACTION_NEXT = 5
    private const val IME_ACTION_DONE = 6

    private const val TYPE_MASK_CLASS = 0x0000000F
    private const val TYPE_MASK_VARIATION = 0x00000FF0
    private const val TYPE_MASK_FLAGS = 0x00FFF000
    private const val TYPE_CLASS_TEXT = 0x00000001
    private const val TYPE_CLASS_NUMBER = 0x00000002
    private const val TYPE_CLASS_PHONE = 0x00000003
    private const val TYPE_TEXT_VARIATION_URI = 0x00000010
    private const val TYPE_TEXT_VARIATION_EMAIL_ADDRESS = 0x00000020
    private const val TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS = 0x000000D0
    private const val TYPE_TEXT_VARIATION_PASSWORD = 0x00000080
    private const val TYPE_TEXT_VARIATION_VISIBLE_PASSWORD = 0x00000090
    private const val TYPE_TEXT_VARIATION_WEB_PASSWORD = 0x000000E0
    private const val TYPE_NUMBER_VARIATION_PASSWORD = 0x00000010
    private const val TYPE_TEXT_FLAG_CAP_CHARACTERS = 0x00001000
    private const val TYPE_TEXT_FLAG_CAP_WORDS = 0x00002000
    private const val TYPE_TEXT_FLAG_CAP_SENTENCES = 0x00004000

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

    fun primaryHintFor(key: String, language: KeyboardLanguage, showNumberRow: Boolean): String? {
        val variants = LONG_PRESS_VARIANTS[key] ?: return null
        if (variants.isEmpty()) return null
        val first = variants.first()
        // If dedicated number row is already visible, avoid redundant digit hints on top English row
        if (language == KeyboardLanguage.EN && showNumberRow && first.length == 1 && first[0].isDigit()) {
            return variants.getOrNull(1)
        }
        return first
    }

    fun quickPunctuation(language: KeyboardLanguage): String =
        if (language == KeyboardLanguage.AR) "؟" else "."

    fun quickKeyForContext(language: KeyboardLanguage, context: InputFieldContext): String = when (context) {
        InputFieldContext.EMAIL -> "@"
        InputFieldContext.URI -> "/"
        else -> quickPunctuation(language)
    }

    fun quickCommaForLanguage(language: KeyboardLanguage): String =
        if (language == KeyboardLanguage.AR) "،" else ","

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

    fun resolveFieldContext(inputType: Int): InputFieldContext {
        val cls = inputType and TYPE_MASK_CLASS
        val variation = inputType and TYPE_MASK_VARIATION
        return when (cls) {
            TYPE_CLASS_PHONE -> InputFieldContext.PHONE
            TYPE_CLASS_NUMBER -> if (variation == TYPE_NUMBER_VARIATION_PASSWORD) {
                InputFieldContext.PASSWORD
            } else {
                InputFieldContext.NUMERIC
            }
            TYPE_CLASS_TEXT -> when (variation) {
                TYPE_TEXT_VARIATION_PASSWORD,
                TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                TYPE_TEXT_VARIATION_WEB_PASSWORD -> InputFieldContext.PASSWORD
                TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> InputFieldContext.EMAIL
                TYPE_TEXT_VARIATION_URI -> InputFieldContext.URI
                else -> InputFieldContext.NORMAL
            }
            else -> InputFieldContext.NORMAL
        }
    }

    fun resolveInitialPanelForField(
        defaultStartPanel: DefaultStartPanel,
        fieldContext: InputFieldContext
    ): ImePanelMode = when (fieldContext) {
        InputFieldContext.PASSWORD -> ImePanelMode.KEYBOARD
        InputFieldContext.NUMERIC, InputFieldContext.PHONE -> ImePanelMode.NUMPAD
        else -> ImePanelStateMachine.initialPanel(defaultStartPanel)
    }

    fun resolveAutoShift(
        enabled: Boolean,
        language: KeyboardLanguage,
        inputType: Int,
        textBeforeCursor: String,
        currentShift: ShiftState
    ): ShiftState {
        if (language != KeyboardLanguage.EN) return ShiftState.OFF
        if (currentShift == ShiftState.CAPS_LOCK) return ShiftState.CAPS_LOCK
        if (!enabled) return ShiftState.OFF
        val context = resolveFieldContext(inputType)
        if (context == InputFieldContext.PASSWORD || context == InputFieldContext.EMAIL || context == InputFieldContext.URI) {
            return ShiftState.OFF
        }
        val flags = inputType and TYPE_MASK_FLAGS
        if ((flags and TYPE_TEXT_FLAG_CAP_CHARACTERS) != 0) return ShiftState.CAPS_LOCK
        if ((flags and TYPE_TEXT_FLAG_CAP_WORDS) != 0) {
            return if (textBeforeCursor.isEmpty() || textBeforeCursor.last().isWhitespace()) {
                ShiftState.ONCE
            } else {
                ShiftState.OFF
            }
        }
        // Default sentence capitalization when editor requests it or has no explicit cap flags in normal text
        if (textBeforeCursor.isEmpty()) return ShiftState.ONCE
        if (textBeforeCursor.endsWith("\n")) return ShiftState.ONCE
        val trimmed = textBeforeCursor.trimEnd(' ', '\t')
        if (trimmed.isEmpty()) return ShiftState.ONCE
        if (trimmed.length < textBeforeCursor.length) {
            val lastNonSpace = trimmed.last()
            if (lastNonSpace == '.' || lastNonSpace == '!' || lastNonSpace == '?' || lastNonSpace == '؟') {
                return ShiftState.ONCE
            }
        }
        return ShiftState.OFF
    }

    fun smartPunctuationEdit(
        textBeforeCursor: String,
        punctuation: String,
        justAutoSpaced: Boolean
    ): SmartPunctuationEdit {
        val attachesToWord = punctuation in setOf(".", ",", "،", "!", "?", "؟", ":", ";", "؛")
        if (justAutoSpaced && attachesToWord && textBeforeCursor.endsWith(" ") && textBeforeCursor.length >= 2) {
            val prev = textBeforeCursor[textBeforeCursor.length - 2]
            if (!prev.isWhitespace()) {
                return SmartPunctuationEdit(deleteBefore = 1, commitText = "$punctuation ")
            }
        }
        return SmartPunctuationEdit(deleteBefore = 0, commitText = punctuation)
    }

    fun preserveCase(typed: String, replacement: String): String {
        if (typed.isEmpty() || replacement.isEmpty()) return replacement
        val letters = typed.filter { it.isLetter() }
        if (letters.isEmpty()) return replacement
        val isLatin = letters.all { it.code < 0x0250 }
        if (!isLatin) return replacement
        return when {
            letters.length >= 2 && letters.all { it.isUpperCase() } -> replacement.uppercase(Locale.ROOT)
            typed.first().isUpperCase() -> replacement.replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
            }
            else -> replacement
        }
    }

    val BUILTIN_NEXT_WORDS_AR: Map<String, List<String>> = mapOf(
        "السلام" to listOf("عليكم", "ورحمة", "عليك"),
        "عليكم" to listOf("ورحمة", "السلام", "جميعا"),
        "ورحمه" to listOf("الله", "وبركاته"),
        "ان" to listOf("شاء", "الله", "يكون"),
        "شاء" to listOf("الله", "ربنا"),
        "الحمد" to listOf("لله", "على"),
        "جزاك" to listOf("الله", "خيرا"),
        "جزاكم" to listOf("الله", "خيرا"),
        "بارك" to listOf("الله", "فيك", "فيكم"),
        "صباح" to listOf("الخير", "النور", "الفل"),
        "مساء" to listOf("الخير", "النور", "الفل"),
        "كيف" to listOf("حالك", "الحال", "الأمور"),
        "ازيك" to listOf("يا", "عامل", "أخبارك"),
        "اخبارك" to listOf("إيه", "يا", "تمام"),
        "عامل" to listOf("إيه", "النهاردة"),
        "شكرا" to listOf("جزيلا", "لك", "يا"),
        "ما" to listOf("شاء", "في", "فيش"),
        "يا" to listOf("رب", "باشا", "غالي"),
        "الله" to listOf("يبارك", "يعافيك", "يسلمك"),
        "تمام" to listOf("الحمد", "يا", "إن"),
        "اهلا" to listOf("بك", "وسهلا", "بيك")
    )

    val BUILTIN_NEXT_WORDS_EN: Map<String, List<String>> = mapOf(
        "thank" to listOf("you", "god", "goodness"),
        "thanks" to listOf("so", "a", "for"),
        "good" to listOf("morning", "evening", "night"),
        "how" to listOf("are", "is", "much"),
        "are" to listOf("you", "we", "they"),
        "see" to listOf("you", "soon", "what"),
        "let" to listOf("me", "us", "you"),
        "sounds" to listOf("good", "great", "like"),
        "please" to listOf("let", "send", "check"),
        "on" to listOf("my", "the", "time"),
        "my" to listOf("way", "friend", "side"),
        "i" to listOf("am", "will", "have"),
        "happy" to listOf("to", "birthday", "friday"),
        "looking" to listOf("forward", "for", "at")
    )

    fun builtInNextWords(prevWord: String?, language: KeyboardLanguage): List<String> {
        val norm = prevWord?.let { ArabicNormalizer.normalizeKey(it) }.orEmpty()
        if (norm.isEmpty()) {
            return if (language == KeyboardLanguage.AR) {
                listOf("السلام", "تمام", "إن")
            } else {
                listOf("I", "Thank", "Good")
            }
        }
        return BUILTIN_NEXT_WORDS_AR[norm]
            ?: BUILTIN_NEXT_WORDS_EN[norm]
            ?: emptyList()
    }
}
