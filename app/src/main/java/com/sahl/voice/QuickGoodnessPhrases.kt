package com.sahl.voice

import android.content.Context
import android.database.Cursor
import android.net.Uri

internal object SahlAdhanUnionContract {
    const val AUTHORITY = "com.sahl.adhan.union"
    const val PATH_PRAYER_STATE = "prayer_state"
    const val CONTENT_URI_STRING = "content://$AUTHORITY/$PATH_PRAYER_STATE"
    const val PERMISSION_UNION_READ = "com.sahl.permission.UNION_READ"
    const val COL_IN_PRAYER_WINDOW = "in_prayer_window"
    const val COL_IS_FRIDAY = "is_friday"

    val PROJECTION = arrayOf(COL_IN_PRAYER_WINDOW, COL_IS_FRIDAY)
}

internal data class UnionPrayerContext(
    val inPrayerWindow: Boolean = false,
    val isFriday: Boolean = false,
    val fromUnion: Boolean = false
) {
    companion object {
        val STANDALONE = UnionPrayerContext(
            inPrayerWindow = false,
            isFriday = false,
            fromUnion = false
        )
    }
}

internal enum class GoodnessPhraseHighlight {
    NONE,
    PRAYER_WINDOW,
    FRIDAY
}

internal data class GoodnessPhraseItem(
    val text: String,
    val highlight: GoodnessPhraseHighlight = GoodnessPhraseHighlight.NONE
)

internal object QuickGoodnessPhrases {
    const val ARABIC_IN_PRAYER_PHRASE = "في الصلاة الآن، سأعاود الاتصال قريباً"
    const val ARABIC_FRIDAY_PHRASE = "جمعة مباركة، اللهم صلِّ وسلّم على نبينا محمد"
    const val ENGLISH_IN_PRAYER_PHRASE = "In prayer now, I'll get back to you shortly."

    val ARABIC_PHRASES: List<String> = listOf(
        "السلام عليكم ورحمة الله وبركاته",
        "وعليكم السلام ورحمة الله وبركاته",
        "جزاك الله خيراً",
        "بارك الله فيك",
        "إن شاء الله",
        "ما شاء الله تبارك الله",
        "صلى الله عليه وسلم",
        "الحمد لله",
        ARABIC_IN_PRAYER_PHRASE,
        ARABIC_FRIDAY_PHRASE
    )

    val ENGLISH_PHRASES: List<String> = listOf(
        "Assalamu Alaikum",
        "Wa Alaikum Assalam",
        "JazakAllah Khair",
        "BarakAllahu Feek",
        "InshaAllah",
        "MashaAllah",
        "Alhamdulillah",
        ENGLISH_IN_PRAYER_PHRASE
    )

    fun catalogFor(language: KeyboardLanguage): List<String> = when (language) {
        KeyboardLanguage.AR -> ARABIC_PHRASES
        KeyboardLanguage.EN -> ENGLISH_PHRASES
    }

    fun parseCustomPhrases(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(20)
            .toList()
    }

    fun phrasesFor(
        language: KeyboardLanguage,
        unionContext: UnionPrayerContext = UnionPrayerContext.STANDALONE,
        customPhrases: List<String> = emptyList()
    ): List<GoodnessPhraseItem> {
        val base = catalogFor(language)
        val result = ArrayList<GoodnessPhraseItem>(base.size + customPhrases.size)
        val placed = HashSet<String>(base.size + customPhrases.size)

        if (unionContext.inPrayerWindow) {
            val prayerPhrase = when (language) {
                KeyboardLanguage.AR -> ARABIC_IN_PRAYER_PHRASE
                KeyboardLanguage.EN -> ENGLISH_IN_PRAYER_PHRASE
            }
            if (prayerPhrase in base && placed.add(prayerPhrase)) {
                result.add(GoodnessPhraseItem(prayerPhrase, GoodnessPhraseHighlight.PRAYER_WINDOW))
            }
        }

        if (unionContext.isFriday && language == KeyboardLanguage.AR) {
            if (ARABIC_FRIDAY_PHRASE in base && placed.add(ARABIC_FRIDAY_PHRASE)) {
                result.add(GoodnessPhraseItem(ARABIC_FRIDAY_PHRASE, GoodnessPhraseHighlight.FRIDAY))
            }
        }

        for (custom in customPhrases) {
            val trimmed = custom.trim()
            if (trimmed.isNotEmpty() && placed.add(trimmed)) {
                result.add(GoodnessPhraseItem(trimmed, GoodnessPhraseHighlight.NONE))
            }
        }

        for (phrase in base) {
            if (placed.add(phrase)) {
                result.add(GoodnessPhraseItem(phrase, GoodnessPhraseHighlight.NONE))
            }
        }
        return result
    }

    fun formatForCommit(
        phrase: String,
        textBeforeCursor: String = "",
        hasSelection: Boolean = false
    ): String {
        val leading = if (
            !hasSelection &&
            textBeforeCursor.isNotEmpty() &&
            !textBeforeCursor.last().isWhitespace() &&
            textBeforeCursor.last() !in "([{\n"
        ) {
            " "
        } else {
            ""
        }
        return "$leading$phrase "
    }

    fun isFullWidthPhrase(item: GoodnessPhraseItem): Boolean =
        item.highlight != GoodnessPhraseHighlight.NONE || item.text.length > 20
}

internal object SahlPrayerStateReader {
    fun read(context: Context): UnionPrayerContext = read {
        context.contentResolver.query(
            Uri.parse(SahlAdhanUnionContract.CONTENT_URI_STRING),
            SahlAdhanUnionContract.PROJECTION,
            null,
            null,
            null
        )
    }

    fun read(query: () -> Cursor?): UnionPrayerContext = runCatching {
        val cursor = query() ?: return@runCatching UnionPrayerContext.STANDALONE
        readFromCursor(cursor)
    }.getOrDefault(UnionPrayerContext.STANDALONE)

    fun readFromCursor(cursor: Cursor?): UnionPrayerContext {
        if (cursor == null) return UnionPrayerContext.STANDALONE
        return runCatching {
            cursor.use { c ->
                if (!c.moveToFirst()) return@use UnionPrayerContext.STANDALONE
                val prayerIdx = c.getColumnIndex(SahlAdhanUnionContract.COL_IN_PRAYER_WINDOW)
                val fridayIdx = c.getColumnIndex(SahlAdhanUnionContract.COL_IS_FRIDAY)
                val inPrayer = prayerIdx >= 0 && !c.isNull(prayerIdx) && c.getInt(prayerIdx) == 1
                val isFriday = fridayIdx >= 0 && !c.isNull(fridayIdx) && c.getInt(fridayIdx) == 1
                UnionPrayerContext(
                    inPrayerWindow = inPrayer,
                    isFriday = isFriday,
                    fromUnion = true
                )
            }
        }.getOrDefault(UnionPrayerContext.STANDALONE)
    }
}
