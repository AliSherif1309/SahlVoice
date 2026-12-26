package com.sahl.voice

import java.util.Base64

internal data class ClipboardItem(
    val text: String,
    val pinned: Boolean = false,
    val timestampMs: Long = 0L
)

internal object ClipboardHistoryStore {
    const val MAX_ITEMS = 20
    const val UNPINNED_TTL_MS = 60 * 60 * 1000L // 1 hour
    private const val RECORD_SEP = "\n"
    private const val FIELD_SEP = "\t"
    private val OTP_ONLY_REGEX = Regex("^\\d{4,8}$")
    private val OTP_HINT_REGEX = Regex(
        "(?:otp|verification|passcode|security\\s+code|one[- ]time|رمز\\s+التحقق|كود\\s+التحقق|كلمة\\s+المرور\\s+المؤقتة)",
        RegexOption.IGNORE_CASE
    )

    fun looksSensitiveOtp(text: String): Boolean {
        val trimmed = text.trim()
        if (OTP_ONLY_REGEX.matches(trimmed)) return true
        return trimmed.length <= 80 && OTP_HINT_REGEX.containsMatchIn(trimmed) && Regex("\\d{4,8}").containsMatchIn(trimmed)
    }

    fun pruneExpired(
        current: List<ClipboardItem>,
        nowMs: Long = System.currentTimeMillis(),
        ttlMs: Long = UNPINNED_TTL_MS
    ): List<ClipboardItem> = current.filter { item ->
        item.pinned || item.timestampMs <= 0L || (nowMs - item.timestampMs) <= ttlMs
    }

    fun add(
        current: List<ClipboardItem>,
        rawText: String?,
        isSensitive: Boolean = false,
        timestampMs: Long = System.currentTimeMillis(),
        maxItems: Int = MAX_ITEMS
    ): List<ClipboardItem> {
        if (isSensitive) return current
        val text = rawText?.trim().orEmpty()
        if (text.isEmpty() || looksSensitiveOtp(text)) return current
        val fresh = pruneExpired(current, nowMs = timestampMs)
        val existingPinned = fresh.find { it.text == text }?.pinned ?: false
        val withoutDup = fresh.filterNot { it.text == text }
        val updated = listOf(ClipboardItem(text, pinned = existingPinned, timestampMs = timestampMs)) + withoutDup
        return sortAndCap(updated, maxItems)
    }

    fun togglePin(current: List<ClipboardItem>, text: String, maxItems: Int = MAX_ITEMS): List<ClipboardItem> {
        val updated = current.map { item ->
            if (item.text == text) item.copy(pinned = !item.pinned) else item
        }
        return sortAndCap(updated, maxItems)
    }

    fun remove(current: List<ClipboardItem>, text: String): List<ClipboardItem> =
        current.filterNot { it.text == text }

    fun clearUnpinned(current: List<ClipboardItem>): List<ClipboardItem> =
        current.filter { it.pinned }

    private fun sortAndCap(items: List<ClipboardItem>, maxItems: Int): List<ClipboardItem> {
        val pinned = items.filter { it.pinned }.sortedByDescending { it.timestampMs }
        val unpinned = items.filterNot { it.pinned }.sortedByDescending { it.timestampMs }
        return (pinned + unpinned).take(maxItems)
    }

    fun encode(items: List<ClipboardItem>): String = items.joinToString(RECORD_SEP) { item ->
        val encodedText = Base64.getEncoder().encodeToString(item.text.toByteArray(Charsets.UTF_8))
        "${if (item.pinned) "1" else "0"}${FIELD_SEP}${item.timestampMs}${FIELD_SEP}$encodedText"
    }

    fun decode(raw: String?): List<ClipboardItem> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(RECORD_SEP).mapNotNull { line ->
            val parts = line.split(FIELD_SEP, limit = 3)
            if (parts.size != 3) return@mapNotNull null
            val pinned = parts[0] == "1"
            val ts = parts[1].toLongOrNull() ?: 0L
            val decoded = runCatching {
                String(Base64.getDecoder().decode(parts[2]), Charsets.UTF_8)
            }.getOrNull() ?: return@mapNotNull null
            if (decoded.isBlank()) null else ClipboardItem(decoded, pinned, ts)
        }.take(MAX_ITEMS)
    }
}
