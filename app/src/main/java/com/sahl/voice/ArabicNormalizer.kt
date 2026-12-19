package com.sahl.voice

import java.util.Locale

internal object ArabicNormalizer {
    private val DIACRITICS_REGEX = Regex("[\\u0610-\\u061A\\u064B-\\u065F\\u0670\\u06D6-\\u06ED\\u0640]")

    fun normalizeKey(word: String): String {
        val stripped = DIACRITICS_REGEX.replace(word.trim(), "")
        if (stripped.isEmpty()) return ""
        val sb = StringBuilder(stripped.length)
        for (ch in stripped) {
            sb.append(
                when (ch) {
                    'أ', 'إ', 'آ', 'ٱ' -> 'ا'
                    'ة' -> 'ه'
                    'ى' -> 'ي'
                    else -> ch
                }
            )
        }
        return sb.toString().lowercase(Locale.ROOT)
    }

    fun isWordChar(ch: Char): Boolean =
        ch.isLetter() || ch == '\'' || ch == '\u2019' || ch == '\u0640'

    fun extractWords(text: String): List<String> =
        text.split(Regex("[^\\p{L}\\u0621-\\u064A0-9']+"))
            .map { it.trim('\'', '\u2019', '\u0640') }
            .filter { it.length >= 2 && it.any { ch -> ch.isLetter() } }
}
