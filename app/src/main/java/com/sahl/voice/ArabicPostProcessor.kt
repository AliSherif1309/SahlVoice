package com.sahl.voice

internal object ArabicPostProcessor {
    private val ARABIC_CHAR = Regex("[\\u0600-\\u06FF\\u0750-\\u077F\\u08A0-\\u08FF]")
    private val PROTECTED_TOKEN = Regex(
        "(?:https?://\\S+|www\\.\\S+|[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,})",
        RegexOption.IGNORE_CASE
    )
    private val SPACE_BEFORE_ARABIC_PUNCT = Regex("[ \\t]+([؟،.])")

    fun containsArabic(text: String): Boolean = ARABIC_CHAR.containsMatchIn(text)

    fun shouldPolishLiveChat(mode: DictationMode, text: String, hasGeminiKey: Boolean): Boolean =
        mode == DictationMode.CHAT && hasGeminiKey && containsArabic(text)

    /**
     * Decides whether a completed Live Streaming session should re-listen to the saved WAV audio
     * with the multimodal Gemini LLM instead of relying on text-only polishing of the Live draft.
     *
     * Colloquial Arabic (العامية) is often misheard or formalized by live ASR; sending the
     * recorded WAV directly to Gemini lets the LLM hear the real dialect audio while keeping
     * English-only Chat instant (zero extra latency).
     */
    fun shouldUseAudioGroundedPass(
        mode: DictationMode,
        rawTranscript: String,
        dictationLanguage: DictationLanguage,
        deepPolishArabicChat: Boolean,
        hasGeminiKey: Boolean,
        hasAudioBytes: Boolean
    ): Boolean {
        if (!hasGeminiKey || !hasAudioBytes) return false
        val isArabicSession = containsArabic(rawTranscript) || dictationLanguage == DictationLanguage.AR_ONLY
        return when (mode) {
            DictationMode.CHAT -> deepPolishArabicChat && isArabicSession
            DictationMode.FORMAL, DictationMode.TRANSLATE -> isArabicSession
        }
    }

    /**
     * Deterministic script-punctuation normalization only (no hardcoded word-replacement dictionary).
     * Converts Latin `?` and `,` to Arabic `؟` and `،` when adjacent to Arabic script and trims
     * extra spaces before Arabic punctuation while leaving URLs, emails, numbers, and English intact.
     */
    fun process(text: String): String {
        if (text.isBlank()) return text
        if (!containsArabic(text)) return text

        val placeholders = mutableListOf<String>()
        var result = PROTECTED_TOKEN.replace(text) { match ->
            val token = "\uE000${placeholders.size}\uE001"
            placeholders.add(match.value)
            token
        }

        result = convertAdjacentPunctuation(result)
        result = SPACE_BEFORE_ARABIC_PUNCT.replace(result, "$1")

        placeholders.forEachIndexed { index, original ->
            result = result.replace("\uE000${index}\uE001", original)
        }
        return result
    }

    /**
     * Lightweight CHAT-only post-sanitizer for Natural Chat Style:
     * strips leaked Arabic semicolons (`؛` -> space) and unrequested diacritics/shadda
     * not present in [rawTranscript]. Never modifies FORMAL/TRANSLATE or non-natural CHAT.
     */
    fun sanitizeNaturalChat(
        text: String,
        mode: DictationMode,
        naturalChatStyle: Boolean,
        rawTranscript: String = ""
    ): String {
        if (mode != DictationMode.CHAT || !naturalChatStyle || text.isBlank()) return text
        val allowedDiacritics = rawTranscript.filter { isArabicDiacritic(it) }.toSet()
        val sb = StringBuilder(text.length)
        for (ch in text) {
            when {
                ch == '؛' -> sb.append(' ')
                isArabicDiacritic(ch) && ch !in allowedDiacritics -> Unit
                else -> sb.append(ch)
            }
        }
        return sb.toString()
            .replace(Regex("[ \\t]{2,}"), " ")
            .replace(SPACE_BEFORE_ARABIC_PUNCT, "$1")
            .replace(Regex("[ \\t]*\\n[ \\t]*"), "\n")
            .trim()
    }

    private fun isArabicDiacritic(ch: Char): Boolean {
        val code = ch.code
        return code in 0x064B..0x065F || code == 0x0670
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
