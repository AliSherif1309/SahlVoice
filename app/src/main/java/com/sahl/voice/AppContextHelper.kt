package com.sahl.voice

import android.text.InputType
import android.view.inputmethod.EditorInfo

internal enum class SpokenCommand {
    NEWLINE,
    SCRATCH_LAST,
    SEND
}

internal data class SpokenCommandResult(
    val text: String,
    val command: SpokenCommand?
)

internal object AppContextHelper {
    private const val IME_FLAG_NO_PERSONALIZED_LEARNING = 0x01000000

    private val CHAT_PACKAGES = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "org.thunderdog.challegram",
        "com.sahl.messages",
        "com.google.android.apps.messaging",
        "com.facebook.orca",
        "com.instagram.android",
        "com.snapchat.android",
        "com.viber.voip",
        "jp.naver.line.android",
        "org.thoughtcrime.securesms"
    )

    private val FORMAL_PACKAGES = setOf(
        "com.google.android.gm",
        "com.microsoft.office.outlook",
        "com.Slack",
        "com.slack",
        "com.linkedin.android",
        "com.microsoft.teams",
        "com.yahoo.mobile.client.android.mail",
        "ch.protonmail.android",
        "com.google.android.apps.docs"
    )

    fun isIncognito(info: EditorInfo?): Boolean {
        val options = info?.imeOptions ?: 0
        return (options and IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
    }

    fun isSearchOrUrl(info: EditorInfo?): Boolean {
        val type = info?.inputType ?: 0
        val variation = type and InputType.TYPE_MASK_VARIATION
        val imeAction = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        return imeAction == EditorInfo.IME_ACTION_SEARCH ||
            imeAction == EditorInfo.IME_ACTION_GO ||
            variation == InputType.TYPE_TEXT_VARIATION_URI ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
    }

    fun suggestMode(packageName: String?, inputType: Int, imeOptions: Int, defaultMode: DictationMode): DictationMode {
        val pkg = packageName?.lowercase().orEmpty()
        if (pkg.isNotEmpty()) {
            if (CHAT_PACKAGES.any { it.equals(pkg, ignoreCase = true) }) return DictationMode.CHAT
            if (FORMAL_PACKAGES.any { it.equals(pkg, ignoreCase = true) }) return DictationMode.FORMAL
        }
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (variation == InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT ||
            variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        ) {
            return DictationMode.FORMAL
        }
        if ((imeOptions and EditorInfo.IME_MASK_ACTION) == EditorInfo.IME_ACTION_SEND) {
            return DictationMode.CHAT
        }
        return defaultMode
    }

    fun cleanSurroundingContext(beforeCursor: String?, maxChars: Int = 180): String? {
        val trimmed = beforeCursor?.trim()?.takeLast(maxChars)?.trim().orEmpty()
        return trimmed.ifEmpty { null }
    }

    private val NEWLINE_CMD = Regex("(?:^|\\s+)(?:سطر\\s+جديد|انزل\\s+سطر|new\\s+line)\\s*[.،,؟?]?$", RegexOption.IGNORE_CASE)
    private val SCRATCH_CMD = Regex("(?:^|\\s+)(?:امسح\\s+(?:آخر|اخر)\\s+(?:جملة|جمله|كلمة|كلمه)|تراجع|scratch\\s+that|delete\\s+last)\\s*[.،,؟?]?$", RegexOption.IGNORE_CASE)
    private val SEND_CMD = Regex(
        "(?:^|\\s+)(?:(?:ابعت|أرسل|ارسل)\\s+(?:الرسالة|الرساله|دلوقتي|الآن|الان)|send\\s+it|send\\s+message)\\s*[.،,؟?]?$",
        RegexOption.IGNORE_CASE
    )

    fun extractSpokenCommand(rawText: String, enabled: Boolean): SpokenCommandResult {
        if (!enabled || rawText.isBlank()) return SpokenCommandResult(rawText, null)
        val trimmed = rawText.trim()
        NEWLINE_CMD.find(trimmed)?.let { match ->
            return SpokenCommandResult(trimmed.removeRange(match.range).trim(), SpokenCommand.NEWLINE)
        }
        SCRATCH_CMD.find(trimmed)?.let { match ->
            return SpokenCommandResult(trimmed.removeRange(match.range).trim(), SpokenCommand.SCRATCH_LAST)
        }
        SEND_CMD.find(trimmed)?.let { match ->
            return SpokenCommandResult(trimmed.removeRange(match.range).trim(), SpokenCommand.SEND)
        }
        return SpokenCommandResult(trimmed, null)
    }

    fun findRepeatedReplacement(original: String, edited: String): String? {
        val origWords = ArabicNormalizer.extractWords(original)
        val editWords = ArabicNormalizer.extractWords(edited)
        if (origWords.size == editWords.size && origWords.size == 1) {
            val a = origWords[0]
            val b = editWords[0]
            if (a != b && b.length >= 2) return b
        }
        return null
    }
}
