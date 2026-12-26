package com.sahl.voice

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlin.math.ln

internal object PersonalLexiconScorer {
    fun score(
        baseFreq: Long,
        distance: Int,
        isGlossary: Boolean,
        personalUnigramCount: Int,
        bigramCount: Int,
        isPrefix: Boolean
    ): Double {
        val baseScore = ln((baseFreq + 1).toDouble()) * 10.0
        val glossaryBonus = if (isGlossary) 120.0 else 0.0
        val unigramBonus = ln((personalUnigramCount + 1).toDouble()) * 18.0
        val bigramBonus = if (bigramCount > 0) 80.0 + ln((bigramCount + 1).toDouble()) * 25.0 else 0.0
        val distancePenalty = when (distance) {
            0 -> if (isPrefix) 35.0 else 0.0
            1 -> 55.0
            2 -> 125.0
            else -> distance * 80.0
        }
        return baseScore + glossaryBonus + unigramBonus + bigramBonus - distancePenalty
    }

    fun rankNextWords(
        bigramCounts: Map<String, Int>,
        personalUnigrams: Map<String, Int> = emptyMap(),
        limit: Int = 3
    ): List<String> = bigramCounts.entries
        .sortedByDescending { (word, count) ->
            score(
                baseFreq = 100L,
                distance = 0,
                isGlossary = false,
                personalUnigramCount = personalUnigrams[word] ?: 0,
                bigramCount = count,
                isPrefix = false
            )
        }
        .map { it.key }
        .take(limit)
}

internal class PersonalLexiconDb(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    private val bigramCacheLock = Any()
    private val bigramCache = object : LinkedHashMap<String, Map<String, Int>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, Int>>?): Boolean =
            size > BIGRAM_CACHE_SIZE
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE unigrams (
                word TEXT PRIMARY KEY,
                norm_key TEXT NOT NULL,
                freq INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_unigrams_norm ON unigrams(norm_key)")
        db.execSQL(
            """
            CREATE TABLE bigrams (
                prev_word TEXT NOT NULL,
                next_word TEXT NOT NULL,
                freq INTEGER NOT NULL,
                PRIMARY KEY (prev_word, next_word)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_bigrams_prev ON bigrams(prev_word)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS unigrams")
        db.execSQL("DROP TABLE IF EXISTS bigrams")
        onCreate(db)
    }

    fun learnWord(word: String, prevWord: String? = null) {
        val cleaned = word.trim()
        if (cleaned.length < 2) return
        val norm = ArabicNormalizer.normalizeKey(cleaned)
        if (norm.isEmpty()) return
        runCatching {
            val db = writableDatabase
            db.beginTransaction()
            try {
                upsertUnigram(db, cleaned, norm)
                val prevClean = prevWord?.trim().orEmpty()
                if (prevClean.length >= 2) {
                    val prevNorm = ArabicNormalizer.normalizeKey(prevClean)
                    if (prevNorm.isNotEmpty()) {
                        upsertBigram(db, prevNorm, cleaned)
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            clearBigramCache()
        }
    }

    fun learnText(text: String) {
        val words = ArabicNormalizer.extractWords(text)
        if (words.isEmpty()) return
        runCatching {
            val db = writableDatabase
            db.beginTransaction()
            try {
                var prevNorm: String? = null
                for (w in words) {
                    val norm = ArabicNormalizer.normalizeKey(w)
                    if (norm.isEmpty()) continue
                    upsertUnigram(db, w, norm)
                    if (prevNorm != null) {
                        upsertBigram(db, prevNorm, w)
                    }
                    prevNorm = norm
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            clearBigramCache()
        }
    }

    private fun upsertUnigram(db: SQLiteDatabase, word: String, normKey: String) {
        val cursor = db.rawQuery("SELECT freq FROM unigrams WHERE word = ?", arrayOf(word))
        val existing = cursor.use { if (it.moveToFirst()) it.getInt(0) else null }
        val cv = ContentValues().apply {
            put("word", word)
            put("norm_key", normKey)
            put("freq", (existing ?: 0) + 1)
        }
        if (existing == null) db.insert("unigrams", null, cv)
        else db.update("unigrams", cv, "word = ?", arrayOf(word))
    }

    private fun upsertBigram(db: SQLiteDatabase, prevNorm: String, nextWord: String) {
        val cursor = db.rawQuery(
            "SELECT freq FROM bigrams WHERE prev_word = ? AND next_word = ?",
            arrayOf(prevNorm, nextWord)
        )
        val existing = cursor.use { if (it.moveToFirst()) it.getInt(0) else null }
        val cv = ContentValues().apply {
            put("prev_word", prevNorm)
            put("next_word", nextWord)
            put("freq", (existing ?: 0) + 1)
        }
        if (existing == null) db.insert("bigrams", null, cv)
        else db.update("bigrams", cv, "prev_word = ? AND next_word = ?", arrayOf(prevNorm, nextWord))
    }

    fun getUnigramsMap(limit: Int = 500): Map<String, Int> = runCatching {
        val result = HashMap<String, Int>()
        readableDatabase.rawQuery(
            "SELECT word, freq FROM unigrams ORDER BY freq DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                result[c.getString(0)] = c.getInt(1)
            }
        }
        result
    }.getOrDefault(emptyMap())

    fun getBigramsFor(prevWord: String?, limit: Int = 8): Map<String, Int> {
        val prevNorm = prevWord?.let { ArabicNormalizer.normalizeKey(it) }.orEmpty()
        if (prevNorm.isEmpty()) return emptyMap()
        val cacheKey = "$prevNorm|$limit"
        synchronized(bigramCacheLock) {
            bigramCache[cacheKey]?.let { return it }
        }
        val fetched = runCatching {
            val result = LinkedHashMap<String, Int>()
            readableDatabase.rawQuery(
                "SELECT next_word, freq FROM bigrams WHERE prev_word = ? ORDER BY freq DESC LIMIT ?",
                arrayOf(prevNorm, limit.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    result[c.getString(0)] = c.getInt(1)
                }
            }
            result
        }.getOrDefault(emptyMap())
        synchronized(bigramCacheLock) {
            bigramCache[cacheKey] = fetched
        }
        return fetched
    }

    fun clearBigramCache() {
        synchronized(bigramCacheLock) {
            bigramCache.clear()
        }
    }

    fun clearAll() {
        clearBigramCache()
        runCatching {
            val db = writableDatabase
            db.delete("unigrams", null, null)
            db.delete("bigrams", null, null)
        }
    }

    companion object {
        private const val DB_NAME = "personal_lexicon.db"
        private const val DB_VERSION = 1
        private const val BIGRAM_CACHE_SIZE = 128
    }
}
