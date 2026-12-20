package com.sahl.voice

/**
 * Lightweight deterministic guard that catches conversational replies or assistant preambles
 * leaked by an LLM during dictation polishing/formatting (zero spelling dictionary).
 */
internal object AntiReplyGuard {
    private val ARABIC_DIACRITICS_AND_TATWEEL = Regex("[\\u064B-\\u065F\\u0670\\u0640]")
    private val MULTI_SPACE = Regex("\\s+")
    private val LEADING_PUNCT_OR_SPACE = Regex("^[\\s:：،,؛;!！?？.\\-–—\"'«»“”‘’]+")
    private val TRAILING_WRAPPING_QUOTES = Regex("^[\"'«»“”‘’]+|[\"'«»“”‘’]+$")

    private val GREETING_REPLY_PHRASES = listOf(
        "وعليكم السلام",
        "عليكم السلام"
    )

    private val RAW_GREETING_REPLY_MARKERS = listOf(
        "وعليكم",
        "عليكم السلام"
    )

    // Phrases that unambiguously indicate an assistant reply anywhere in the output when absent from raw input.
    private val ASSISTANT_REPLY_ANYWHERE = listOf(
        "كيف يمكنني مساعدتك",
        "كيف استطيع مساعدتك",
        "how can i help you",
        "how may i help you",
        "how can i assist you",
        "as an ai"
    )

    // Assistant preambles at the start of the output (normalized form) when absent from raw input.
    private val ASSISTANT_PREAMBLE_PREFIXES = listOf(
        "اهلا بك",
        "اهلا وسهلا",
        "مرحبا بك",
        "كيف يمكنني مساعدتك",
        "كيف اساعدك",
        "تفضل",
        "بالطبع",
        "بالتاكيد",
        "اليك النص",
        "النص المصحح",
        "النص المعدل",
        "النص بعد التعديل",
        "sure",
        "certainly",
        "of course",
        "here is",
        "here's",
        "here are",
        "as an ai",
        "i'm an ai",
        "i am an ai"
    )

    // Captures a leaked preamble up to a delimiter (colon or newline) so the remaining user text can be preserved.
    private val STRIPPABLE_PREAMBLE_REGEX = Regex(
        "^(?:" +
            "(?:أهلا[ً]?\\s+بك|أهلا[ً]?\\s+وسهلا[ً]?|اهلا\\s+بك|مرحبا[ً]?\\s+بك|" +
            "تفضل|بالطبع|بالتأكيد|بالتاكيد|إليك\\s+النص|اليك\\s+النص|" +
            "النص\\s+(?:المصحح|المعدل|بعد\\s+التعديل)|" +
            "sure|certainly|of\\s+course|here\\s+is|here's|here\\s+are)" +
            "[^:\\n]{0,80}[:：\\n]" +
            ")+\\s*",
        RegexOption.IGNORE_CASE
    )

    fun sanitize(rawTranscript: String, modelOutput: String): String {
        val rawTrimmed = rawTranscript.trim()
        val outputTrimmed = modelOutput.trim()
        if (outputTrimmed.isEmpty()) return rawTrimmed

        val normRaw = normalizeForMatch(rawTrimmed)
        val normOut = normalizeForMatch(outputTrimmed)

        // 1. Reject Arabic greeting-reply leak ("وعليكم السلام" / "عليكم السلام") when absent from rawTranscript.
        if (normRaw.isNotEmpty() && containsGreetingReplyLeak(normRaw, normOut)) {
            return rawTrimmed
        }

        // 2. Reject unmistakable assistant-reply phrases anywhere in output when absent from rawTranscript.
        if (ASSISTANT_REPLY_ANYWHERE.any { phrase -> normOut.contains(phrase) && !normRaw.contains(phrase) }) {
            return if (rawTrimmed.isNotEmpty()) rawTrimmed else outputTrimmed
        }

        // 3. Check for assistant-reply preambles at the start of output when absent from rawTranscript.
        val leakedPrefix = ASSISTANT_PREAMBLE_PREFIXES.firstOrNull { prefix ->
            startsWithPreamble(normOut, prefix) && !normRaw.contains(prefix)
        }
        if (leakedPrefix != null) {
            val match = STRIPPABLE_PREAMBLE_REGEX.find(outputTrimmed)
            if (match != null) {
                val remainder = outputTrimmed.substring(match.range.last + 1)
                    .replace(LEADING_PUNCT_OR_SPACE, "")
                    .replace(TRAILING_WRAPPING_QUOTES, "")
                    .trim()
                if (remainder.isNotEmpty()) {
                    val normRem = normalizeForMatch(remainder)
                    if (normRaw.isEmpty() || !containsGreetingReplyLeak(normRaw, normRem)) {
                        return remainder
                    }
                }
            }
            return if (rawTrimmed.isNotEmpty()) rawTrimmed else outputTrimmed
        }

        return outputTrimmed
    }

    private fun containsGreetingReplyLeak(normRaw: String, normOut: String): Boolean {
        val outputHasReply = GREETING_REPLY_PHRASES.any { normOut.contains(it) }
        if (!outputHasReply) return false
        val rawHasReply = RAW_GREETING_REPLY_MARKERS.any { normRaw.contains(it) }
        return !rawHasReply
    }

    private fun startsWithPreamble(normOut: String, prefix: String): Boolean {
        if (!normOut.startsWith(prefix)) return false
        if (normOut.length == prefix.length) return true
        val next = normOut[prefix.length]
        return !next.isLetterOrDigit()
    }

    internal fun normalizeForMatch(text: String): String {
        if (text.isEmpty()) return ""
        val stripped = ARABIC_DIACRITICS_AND_TATWEEL.replace(text, "")
        val sb = StringBuilder(stripped.length)
        for (ch in stripped) {
            sb.append(
                when (ch) {
                    'أ', 'إ', 'آ', 'ٱ' -> 'ا'
                    'ة' -> 'ه'
                    'ى' -> 'ي'
                    else -> ch.lowercaseChar()
                }
            )
        }
        return MULTI_SPACE.replace(sb.toString(), " ").trim()
    }
}
