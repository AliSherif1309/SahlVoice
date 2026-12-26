package com.sahl.voice

import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

internal data class SwipePoint(val x: Float, val y: Float)

internal data class SwipeCandidate(
    val word: String,
    val score: Double
)

internal class SwipeTypingEngine {
    private data class WordEntry(
        val word: String,
        val normKey: String,
        val frequency: Long,
        val language: KeyboardLanguage,
        val collapsedKeys: List<String>,
        val idealSamples: List<SwipePoint>,
        val idealPathLength: Float,
        val isGlossary: Boolean
    )

    private val lock = Any()
    private val keyMaps: Map<KeyboardLanguage, Map<String, SwipePoint>> = mapOf(
        KeyboardLanguage.AR to buildNormalizedKeyMap(KeyboardLanguage.AR),
        KeyboardLanguage.EN to buildNormalizedKeyMap(KeyboardLanguage.EN)
    )
    private val bucketsAr = HashMap<String, MutableList<WordEntry>>()
    private val bucketsEn = HashMap<String, MutableList<WordEntry>>()
    private val allWordsAr = HashMap<String, WordEntry>()
    private val allWordsEn = HashMap<String, WordEntry>()
    private val glossaryNormKeys = HashSet<String>()

    @Volatile
    var isLoaded: Boolean = false
        private set

    fun loadTsv(content: String) {
        val entries = ArrayList<Pair<String, Long>>(2048)
        content.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val tab = line.indexOf('\t')
            if (tab <= 0) return@forEach
            val word = line.substring(0, tab).trim()
            val freq = line.substring(tab + 1).trim().toLongOrNull() ?: return@forEach
            if (word.length >= 2 && freq > 0L) {
                entries.add(word to freq)
            }
        }
        loadEntries(entries)
    }

    fun loadEntries(entries: Iterable<Pair<String, Long>>) {
        synchronized(lock) {
            for ((word, freq) in entries) {
                addWordLocked(word, freq.coerceAtLeast(1L), isGlossary = false)
            }
            isLoaded = true
        }
    }

    fun addPersonalWord(word: String, count: Int) {
        synchronized(lock) {
            addWordLocked(word, (count.coerceAtLeast(1) * 5_000L), isGlossary = false)
        }
    }

    fun replaceGlossary(glossary: String) {
        synchronized(lock) {
            if (glossaryNormKeys.isNotEmpty()) {
                for (key in glossaryNormKeys) {
                    allWordsAr.remove(key)?.let { removeFromBucketLocked(bucketsAr, it) }
                    allWordsEn.remove(key)?.let { removeFromBucketLocked(bucketsEn, it) }
                }
                glossaryNormKeys.clear()
            }
            val terms = GlossaryHints.normalize(glossary)
            for (term in terms) {
                term.split(Regex("\\s+")).filter { it.length >= 2 }.forEach { token ->
                    val addedKey = addWordLocked(token, SymSpellEngine.GLOSSARY_BASE_FREQ, isGlossary = true)
                    if (addedKey != null) glossaryNormKeys.add(addedKey)
                }
            }
        }
    }

    private fun removeFromBucketLocked(buckets: HashMap<String, MutableList<WordEntry>>, entry: WordEntry) {
        val bucketKey = "${entry.collapsedKeys.first()}|${entry.collapsedKeys.last()}"
        buckets[bucketKey]?.removeAll { it.normKey == entry.normKey }
    }

    private fun addWordLocked(rawWord: String, frequency: Long, isGlossary: Boolean): String? {
        val word = rawWord.trim()
        if (word.length < 2) return null
        val isArabic = word.any { it.code in 0x0600..0x06FF }
        val lang = if (isArabic) KeyboardLanguage.AR else KeyboardLanguage.EN
        val keyMap = keyMaps[lang] ?: return null
        val keys = wordToKeySequence(word, lang, keyMap)
        if (keys.size < 2) return null

        val normKey = ArabicNormalizer.normalizeKey(word)
        if (normKey.isEmpty()) return null

        val allMap = if (lang == KeyboardLanguage.AR) allWordsAr else allWordsEn
        val buckets = if (lang == KeyboardLanguage.AR) bucketsAr else bucketsEn

        val existing = allMap[normKey]
        if (existing != null && existing.frequency >= frequency && !isGlossary) {
            return normKey
        }

        val rawPoints = keys.mapNotNull { keyMap[it] }
        if (rawPoints.size < 2) return null
        val samples = resamplePath(rawPoints, RESAMPLE_COUNT)
        val pathLen = polylineLength(rawPoints)
        val entry = WordEntry(
            word = word,
            normKey = normKey,
            frequency = if (existing != null) max(existing.frequency, frequency) else frequency,
            language = lang,
            collapsedKeys = keys,
            idealSamples = samples,
            idealPathLength = pathLen,
            isGlossary = isGlossary || (existing?.isGlossary == true)
        )

        if (existing != null) removeFromBucketLocked(buckets, existing)
        allMap[normKey] = entry
        val bucketKey = "${keys.first()}|${keys.last()}"
        buckets.getOrPut(bucketKey) { ArrayList(8) }.add(entry)
        return normKey
    }

    fun decode(
        rawPath: List<SwipePoint>,
        language: KeyboardLanguage,
        limit: Int = 3,
        personalUnigrams: Map<String, Int> = emptyMap(),
        bigramHints: Map<String, Int> = emptyMap()
    ): List<SwipeCandidate> {
        if (rawPath.size < 2) return emptyList()
        val pathLen = polylineLength(rawPath)
        if (pathLen < MIN_SWIPE_DISTANCE) return emptyList()

        val keyMap = keyMaps[language] ?: return emptyList()
        val startPt = rawPath.first()
        val endPt = rawPath.last()
        val startKeys = nearestKeys(startPt, keyMap, MAX_ENDPOINT_KEYS, ENDPOINT_RADIUS)
        val endKeys = nearestKeys(endPt, keyMap, MAX_ENDPOINT_KEYS, ENDPOINT_RADIUS)
        if (startKeys.isEmpty() || endKeys.isEmpty()) return emptyList()

        val userSamples = resamplePath(rawPath, RESAMPLE_COUNT)
        val candidates = ArrayList<SwipeCandidate>(32)
        val seenWords = HashSet<String>(32)

        synchronized(lock) {
            val buckets = if (language == KeyboardLanguage.AR) bucketsAr else bucketsEn
            for ((sKey, sDist) in startKeys) {
                for ((eKey, eDist) in endKeys) {
                    val bucket = buckets["$sKey|$eKey"] ?: continue
                    for (entry in bucket) {
                        if (!seenWords.add(entry.word)) continue
                        // Filter wildly incompatible path lengths quickly
                        val lenRatio = abs(pathLen - entry.idealPathLength) / max(max(pathLen, entry.idealPathLength), 0.12f)
                        if (lenRatio > 0.78f && entry.collapsedKeys.size > 3) continue

                        val shapeErr = averageSampleDistance(userSamples, entry.idealSamples)
                        if (shapeErr > MAX_SHAPE_ERROR) continue

                        val coverageErr = monotonicKeyCoverageError(rawPath, entry.collapsedKeys, keyMap)
                        if (coverageErr > MAX_COVERAGE_ERROR) continue

                        val endpointErr = (sDist + eDist) * 0.5f
                        val geomPenalty = (shapeErr * 320.0) + (coverageErr * 280.0) + (endpointErr * 160.0) + (lenRatio * 42.0)

                        val freqPrior = ln((entry.frequency + 1L).toDouble()) * 8.5
                        val glossaryBonus = if (entry.isGlossary) 22.0 else 0.0
                        val unigramBonus = ln(((personalUnigrams[entry.word] ?: 0) + 1).toDouble()) * 14.0
                        val bigramBonus = (bigramHints[entry.word] ?: 0).let { bc ->
                            if (bc > 0) 28.0 + ln((bc + 1).toDouble()) * 12.0 else 0.0
                        }

                        val totalScore = freqPrior + glossaryBonus + unigramBonus + bigramBonus - geomPenalty
                        candidates.add(SwipeCandidate(entry.word, totalScore))
                    }
                }
            }
        }

        return candidates
            .sortedByDescending { it.score }
            .take(limit)
    }

    internal fun keyCenter(language: KeyboardLanguage, key: String): SwipePoint? =
        keyMaps[language]?.get(key)

    companion object {
        private const val RESAMPLE_COUNT = 20
        private const val MIN_SWIPE_DISTANCE = 0.08f
        private const val ENDPOINT_RADIUS = 0.22f
        private const val MAX_ENDPOINT_KEYS = 4
        private const val MAX_SHAPE_ERROR = 0.24f
        private const val MAX_COVERAGE_ERROR = 0.20f

        internal fun buildNormalizedKeyMap(language: KeyboardLanguage): Map<String, SwipePoint> {
            val map = LinkedHashMap<String, SwipePoint>()
            val rows = KeyboardLayouts.rows(language)
            val rowCount = rows.size
            rows.forEachIndexed { rowIdx, keys ->
                val y = (rowIdx + 0.5f) / rowCount.toFloat()
                val leftPad = when {
                    language == KeyboardLanguage.EN && rowIdx == 1 -> 0.05f
                    language == KeyboardLanguage.EN && rowIdx == 2 -> 0.13f
                    else -> 0f
                }
                val rightPad = when {
                    language == KeyboardLanguage.EN && rowIdx == 1 -> 0.05f
                    language == KeyboardLanguage.EN && rowIdx == 2 -> 0.13f
                    language == KeyboardLanguage.AR && rowIdx == 2 -> 0.10f
                    else -> 0f
                }
                val usableW = (1f - leftPad - rightPad).coerceAtLeast(0.1f)
                val count = keys.size
                keys.forEachIndexed { colIdx, key ->
                    val x = leftPad + ((colIdx + 0.5f) / count.toFloat()) * usableW
                    map[key] = SwipePoint(x, y)
                }
            }
            return map
        }

        internal fun wordToKeySequence(
            word: String,
            language: KeyboardLanguage,
            keyMap: Map<String, SwipePoint>
        ): List<String> {
            val result = ArrayList<String>(word.length)
            val cleaned = if (language == KeyboardLanguage.AR) {
                word.replace(Regex("[\\u0610-\\u061A\\u064B-\\u065F\\u0670\\u06D6-\\u06ED\\u0640]"), "")
            } else {
                word.lowercase(Locale.ROOT)
            }
            var i = 0
            while (i < cleaned.length) {
                val ch = cleaned[i]
                val mappedKey = if (language == KeyboardLanguage.AR) {
                    // Fold hamza alef forms to 'ا', keep ة/ى/ئ/ؤ/ء on their actual Arabic keys!
                    when (ch) {
                        'أ', 'إ', 'آ', 'ٱ' -> "ا"
                        else -> ch.toString()
                    }
                } else {
                    ch.toString()
                }
                if (mappedKey in keyMap) {
                    if (result.isEmpty() || result.last() != mappedKey) {
                        result.add(mappedKey)
                    }
                }
                i++
            }
            return result
        }

        private fun nearestKeys(
            point: SwipePoint,
            keyMap: Map<String, SwipePoint>,
            maxCount: Int,
            maxRadius: Float
        ): List<Pair<String, Float>> {
            val hits = ArrayList<Pair<String, Float>>(8)
            for ((key, center) in keyMap) {
                val d = hypot((point.x - center.x).toDouble(), (point.y - center.y).toDouble()).toFloat()
                if (d <= maxRadius) {
                    hits.add(key to d)
                }
            }
            if (hits.isEmpty()) {
                val closest = keyMap.entries.minByOrNull { (_, center) ->
                    hypot((point.x - center.x).toDouble(), (point.y - center.y).toDouble())
                }
                if (closest != null) {
                    val d = hypot((point.x - closest.value.x).toDouble(), (point.y - closest.value.y).toDouble()).toFloat()
                    hits.add(closest.key to d)
                }
            }
            hits.sortBy { it.second }
            return hits.take(maxCount)
        }

        internal fun polylineLength(points: List<SwipePoint>): Float {
            if (points.size < 2) return 0f
            var total = 0f
            for (i in 1 until points.size) {
                total += hypot((points[i].x - points[i - 1].x).toDouble(), (points[i].y - points[i - 1].y).toDouble()).toFloat()
            }
            return total
        }

        internal fun resamplePath(points: List<SwipePoint>, count: Int): List<SwipePoint> {
            if (points.isEmpty()) return emptyList()
            if (points.size == 1 || count <= 1) return List(count) { points.first() }
            val totalLen = polylineLength(points)
            if (totalLen <= 1e-5f) return List(count) { points.first() }

            val step = totalLen / (count - 1).toFloat()
            val out = ArrayList<SwipePoint>(count)
            out.add(points.first())

            var segIdx = 0
            var acc = 0f
            var prev = points[0]
            var nextTarget = step

            while (out.size < count - 1 && segIdx < points.size - 1) {
                val cur = points[segIdx + 1]
                val segLen = hypot((cur.x - prev.x).toDouble(), (cur.y - prev.y).toDouble()).toFloat()
                if (segLen <= 1e-6f) {
                    segIdx++
                    prev = cur
                    continue
                }
                if (acc + segLen >= nextTarget) {
                    val t = ((nextTarget - acc) / segLen).coerceIn(0f, 1f)
                    val interp = SwipePoint(prev.x + (cur.x - prev.x) * t, prev.y + (cur.y - prev.y) * t)
                    out.add(interp)
                    prev = interp
                    acc = nextTarget
                    nextTarget += step
                } else {
                    acc += segLen
                    segIdx++
                    prev = cur
                }
            }
            while (out.size < count) {
                out.add(points.last())
            }
            return out
        }

        private fun averageSampleDistance(a: List<SwipePoint>, b: List<SwipePoint>): Float {
            val n = min(a.size, b.size)
            if (n == 0) return 1f
            var sum = 0f
            for (i in 0 until n) {
                sum += hypot((a[i].x - b[i].x).toDouble(), (a[i].y - b[i].y).toDouble()).toFloat()
            }
            return sum / n.toFloat()
        }

        private fun monotonicKeyCoverageError(
            rawPath: List<SwipePoint>,
            keys: List<String>,
            keyMap: Map<String, SwipePoint>
        ): Float {
            if (keys.isEmpty() || rawPath.isEmpty()) return 1f
            var pathCursor = 0
            var totalErr = 0f
            val lastIdx = rawPath.lastIndex
            for (kIdx in keys.indices) {
                val target = keyMap[keys[kIdx]] ?: continue
                var bestDist = Float.MAX_VALUE
                var bestPos = pathCursor
                val searchEnd = if (kIdx == keys.lastIndex) lastIdx else lastIdx
                for (p in pathCursor..searchEnd) {
                    val pt = rawPath[p]
                    val d = hypot((pt.x - target.x).toDouble(), (pt.y - target.y).toDouble()).toFloat()
                    if (d < bestDist) {
                        bestDist = d
                        bestPos = p
                    }
                }
                totalErr += bestDist
                pathCursor = bestPos
            }
            return totalErr / keys.size.toFloat()
        }
    }
}
