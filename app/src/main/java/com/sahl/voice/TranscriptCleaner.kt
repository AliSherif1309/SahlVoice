package com.sahl.voice

import java.util.Locale

internal object TranscriptCleaner {
    private const val FILLER_TOKEN =
        "(?:uh+|um+|uhm+|erm+|hmm+|امم+|[أإ]ممم+|هممم+|آآ+ه?)"
    private const val WORD_BEFORE = "(?<![\\p{L}\\p{N}_'-])"
    private const val WORD_AFTER = "(?![\\p{L}\\p{N}_'-])"
    private const val FILLER = "$WORD_BEFORE$FILLER_TOKEN$WORD_AFTER"
    private const val FILLER_SEQ = "$FILLER(?:[ \\t]*(?:[,،…—–-]|\\.\\.\\.)?[ \\t]*$FILLER)*"

    private val SENTENCE_INITIAL_FILLER = Regex(
        "(^|[.!?؟\\n][ \\t]*)$FILLER_SEQ(?:[ \\t]*(?:[,،;:…—–]|[.!?؟]+))?[ \\t]*(\\p{Ll})?",
        RegexOption.IGNORE_CASE
    )
    private val COMMA_WRAPPED_FILLER = Regex(
        "([,،])[ \\t]*$FILLER_SEQ[ \\t]*[,،]",
        RegexOption.IGNORE_CASE
    )
    private val DASH_WRAPPED_FILLER = Regex(
        "[ \\t]*[—–-][ \\t]*$FILLER_SEQ[ \\t]*[—–-][ \\t]*",
        RegexOption.IGNORE_CASE
    )
    private val TRAILING_COMMA_FILLER = Regex(
        "[ \\t]*[,،][ \\t]*$FILLER_SEQ(?=[ \\t]*(?:[.!?؟;:…\\n]|$))",
        RegexOption.IGNORE_CASE
    )
    private val INLINE_FILLER = Regex(
        "[ \\t]*$FILLER_SEQ(?:[ \\t]*[,،])?",
        RegexOption.IGNORE_CASE
    )
    private val MULTI_SPACE = Regex("[ \\t]{2,}")
    private val SPACE_BEFORE_PUNCT = Regex("[ \\t]+([,،.!?;:؟؛])")
    private val SPACE_AROUND_NEWLINE = Regex("[ \\t]*\\n[ \\t]*")

    fun removeFillers(text: String): String {
        if (text.isBlank()) return text.trim()
        var cleaned = SENTENCE_INITIAL_FILLER.replace(text) { match ->
            val prefix = match.groupValues[1]
            val nextLower = match.groupValues[2]
            if (nextLower.isNotEmpty()) prefix + nextLower.uppercase(Locale.ROOT) else prefix
        }
        cleaned = COMMA_WRAPPED_FILLER.replace(cleaned, "$1")
        cleaned = DASH_WRAPPED_FILLER.replace(cleaned, " ")
        cleaned = TRAILING_COMMA_FILLER.replace(cleaned, "")
        cleaned = INLINE_FILLER.replace(cleaned, " ")
        cleaned = MULTI_SPACE.replace(cleaned, " ")
        cleaned = SPACE_BEFORE_PUNCT.replace(cleaned, "$1")
        cleaned = SPACE_AROUND_NEWLINE.replace(cleaned, "\n")
        return cleaned.trim()
    }
}
