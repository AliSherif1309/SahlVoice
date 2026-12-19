package com.sahl.voice

internal object ArabicPostProcessor {
    private val ARABIC_CHAR = Regex("[\\u0600-\\u06FF\\u0750-\\u077F\\u08A0-\\u08FF]")
    private val PROTECTED_TOKEN = Regex(
        "(?:https?://\\S+|www\\.\\S+|[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,})",
        RegexOption.IGNORE_CASE
    )
    private val INSHALLAH = Regex("(?<![\\u0621-\\u064A])[اإ]ن\\s+شاء\\s+الل[هة](?![\\u0621-\\u064A])")
    private val SPACE_BEFORE_ARABIC_PUNCT = Regex("[ \\t]+([؟،.])")
    private val SPACE_BEFORE_LATIN_Q_OR_COMMA = Regex("[ \\t]+([?,])")

    fun process(text: String): String {
        if (text.isBlank()) return text
        if (!ARABIC_CHAR.containsMatchIn(text)) return text

        val placeholders = mutableListOf<String>()
        var result = PROTECTED_TOKEN.replace(text) { match ->
            val token = "\uE000${placeholders.size}\uE001"
            placeholders.add(match.value)
            token
        }

        result = INSHALLAH.replace(result, "إن شاء الله")
        result = convertAdjacentPunctuation(result)
        result = SPACE_BEFORE_ARABIC_PUNCT.replace(result, "$1")
        result = SPACE_BEFORE_LATIN_Q_OR_COMMA.replace(result) { match ->
            // Only strip space if the punctuation was left Latin next to Arabic? Keep safe: strip only if Arabic punct.
            match.value
        }

        placeholders.forEachIndexed { index, original ->
            result = result.replace("\uE000${index}\uE001", original)
        }
        return result
    }

    private fun convertAdjacentPunctuation(input: String): String {
        val sb = StringBuilder(input.length)
        for (i in input.indices) {
            val ch = input[i]
            if (ch == '?' || ch == ',') {
                val prev = nearestNonSpaceBackward(input, i - 1)
                val next = nearestNonSpaceForward(input, i + 1)
                val isThousandSeparator = ch == ',' &&
                    prev != null && prev.isDigit() &&
                    next != null && next.isDigit()
                val nearArabic = (prev != null && isArabicLetterOrMark(prev)) ||
                    (next != null && isArabicLetterOrMark(next))
                val prevIsLatin = prev != null && prev in 'A'..'z' && prev.isLetter()
                val nextIsLatin = next != null && next in 'A'..'z' && next.isLetter()

                if (!isThousandSeparator && nearArabic) {
                    val prevIsArabic = prev != null && isArabicLetterOrMark(prev)
                    val shouldConvert = if (ch == '?') {
                        prevIsArabic || (!prevIsLatin && next != null && isArabicLetterOrMark(next))
                    } else {
                        prevIsArabic || (!prevIsLatin && !nextIsLatin)
                    }
                    if (shouldConvert) {
                        sb.append(if (ch == '?') '؟' else '،')
                        continue
                    }
                }
            }
            sb.append(ch)
        }
        return sb.toString()
    }

    private fun nearestNonSpaceBackward(s: String, start: Int): Char? {
        var i = start
        while (i >= 0) {
            val c = s[i]
            if (!c.isWhitespace() && c !in "\"'”’»)]}") return c
            i--
        }
        return null
    }

    private fun nearestNonSpaceForward(s: String, start: Int): Char? {
        var i = start
        while (i < s.length) {
            val c = s[i]
            if (!c.isWhitespace() && c !in "\"'“‘«([{") return c
            i++
        }
        return null
    }

    private fun isArabicLetterOrMark(c: Char): Boolean {
        val code = c.code
        return code in 0x0600..0x06FF || code in 0x0750..0x077F || code in 0x08A0..0x08FF
    }
}
