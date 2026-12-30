package com.sahl.voice

internal object GlossaryHints {
    fun normalize(input: String): List<String> = input.take(4_000)
        .split(',', '،', '\n', '\r')
        .map { term -> term.filterNot { it.isISOControl() }.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

    fun whisperPrompt(input: String, styleAnchor: String = ""): String {
        // UTF-8 bytes bound the token count even for Arabic and uncommon spellings.
        val terms = normalize(input).joinToString(", ")
        val anchor = styleAnchor.trim()
        val combined = when {
            terms.isNotEmpty() && anchor.isNotEmpty() -> "$terms. $anchor"
            terms.isNotEmpty() -> terms
            else -> anchor
        }
        if (combined.isEmpty()) return ""
        val prompt = StringBuilder()
        var remainingBytes = 224
        val iterator = combined.codePoints().iterator()
        while (iterator.hasNext()) {
            val codePoint = iterator.nextInt()
            val text = String(Character.toChars(codePoint))
            remainingBytes -= text.toByteArray(Charsets.UTF_8).size
            if (remainingBytes < 0) break
            prompt.append(text)
        }
        return prompt.toString().trimEnd(' ', ',', '.')
    }
}
