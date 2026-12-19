package com.sahl.voice

import kotlin.math.min

internal data class SuggestionCandidate(
    val text: String,
    val distance: Int,
    val score: Double,
    val isCorrection: Boolean
)

internal class SymSpellEngine(private val maxEditDistance: Int = 2) {
    private val canonicalByKey = HashMap<String, Pair<String, Long>>()
    private val deleteIndex = HashMap<String, MutableList<String>>()
    private val glossaryKeys = HashSet<String>()
    private val lock = Any()

    @Volatile
    var isLoaded: Boolean = false
        private set

    fun size(): Int = synchronized(lock) { canonicalByKey.size }

    fun loadEntries(entries: Iterable<Pair<String, Long>>) {
        synchronized(lock) {
            for ((rawWord, freq) in entries) {
                addEntryLocked(rawWord, freq.coerceAtLeast(1L), isGlossary = false)
            }
            isLoaded = true
        }
    }

    fun loadTsv(content: String) {
        val parsed = ArrayList<Pair<String, Long>>(4096)
        content.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val tab = line.indexOf('\t')
            if (tab <= 0) return@forEach
            val word = line.substring(0, tab).trim()
            val freq = line.substring(tab + 1).trim().toLongOrNull() ?: return@forEach
            if (word.isNotEmpty() && freq > 0L) {
                parsed.add(word to freq)
            }
        }
        loadEntries(parsed)
    }

    fun applyGlossary(glossary: String) {
        val terms = GlossaryHints.normalize(glossary)
        if (terms.isEmpty()) return
        synchronized(lock) {
            for (term in terms) {
                term.split(Regex("\\s+")).filter { it.length >= 2 }.forEach { token ->
                    addEntryLocked(token, GLOSSARY_BASE_FREQ, isGlossary = true)
                }
            }
        }
    }

    private fun addEntryLocked(word: String, frequency: Long, isGlossary: Boolean) {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return
        val key = ArabicNormalizer.normalizeKey(trimmed)
        if (key.isEmpty()) return

        val existing = canonicalByKey[key]
        if (existing == null || frequency > existing.second || (isGlossary && key !in glossaryKeys)) {
            val chosenFreq = if (existing != null) maxOf(existing.second, frequency) else frequency
            canonicalByKey[key] = trimmed to chosenFreq
        }
        if (isGlossary) glossaryKeys.add(key)

        val deletes = generateDeletes(key, min(maxEditDistance, (key.length - 1).coerceAtLeast(0)))
        for (del in deletes) {
            val bucket = deleteIndex.getOrPut(del) { ArrayList(2) }
            if (key !in bucket) bucket.add(key)
        }
    }

    fun suggest(
        rawInput: String,
        limit: Int = 3,
        personalUnigrams: Map<String, Int> = emptyMap(),
        bigramHints: Map<String, Int> = emptyMap()
    ): List<SuggestionCandidate> {
        val input = rawInput.trim()
        if (input.isEmpty()) return emptyList()
        val inputKey = ArabicNormalizer.normalizeKey(input)
        if (inputKey.isEmpty()) return emptyList()

        val candidates = HashMap<String, SuggestionCandidate>()
        synchronized(lock) {
            // Exact normalized match (e.g. "اخبارك" -> "أخبارك", "تاشيره" -> "تأشيرة", "ايه" -> "إيه")
            canonicalByKey[inputKey]?.let { (canonical, baseFreq) ->
                val isDiff = canonical != input
                candidates[canonical] = SuggestionCandidate(
                    text = canonical,
                    distance = 0,
                    score = PersonalLexiconScorer.score(
                        baseFreq = baseFreq,
                        distance = 0,
                        isGlossary = inputKey in glossaryKeys,
                        personalUnigramCount = personalUnigrams[canonical] ?: 0,
                        bigramCount = bigramHints[canonical] ?: 0,
                        isPrefix = false
                    ),
                    isCorrection = isDiff
                )
            }

            // SymSpell delete-index lookup for edit distance 1..2
            val queryDeletes = generateDeletes(inputKey, min(maxEditDistance, (inputKey.length - 1).coerceAtLeast(0)))
            val checkedKeys = HashSet<String>(64)
            checkedKeys.add(inputKey)

            for (del in queryDeletes) {
                val direct = canonicalByKey[del]
                if (direct != null && checkedKeys.add(del)) {
                    val dist = damerauLevenshtein(inputKey, del)
                    if (dist in 1..maxEditDistance) {
                        addCandidateLocked(candidates, del, direct.first, direct.second, dist, input, personalUnigrams, bigramHints, false)
                    }
                }
                val indexed = deleteIndex[del] ?: continue
                for (dictKey in indexed) {
                    if (!checkedKeys.add(dictKey)) continue
                    val dist = damerauLevenshtein(inputKey, dictKey)
                    if (dist in 1..maxEditDistance) {
                        val (canonical, baseFreq) = canonicalByKey[dictKey] ?: continue
                        addCandidateLocked(candidates, dictKey, canonical, baseFreq, dist, input, personalUnigrams, bigramHints, false)
                    }
                }
            }

            // Prefix completions when typing at least 2 chars
            if (inputKey.length >= 2) {
                for ((dictKey, pair) in canonicalByKey) {
                    if (dictKey.length > inputKey.length && dictKey.startsWith(inputKey) && dictKey !in checkedKeys) {
                        val (canonical, baseFreq) = pair
                        candidates[canonical] = SuggestionCandidate(
                            text = canonical,
                            distance = 0,
                            score = PersonalLexiconScorer.score(
                                baseFreq = baseFreq,
                                distance = 0,
                                isGlossary = dictKey in glossaryKeys,
                                personalUnigramCount = personalUnigrams[canonical] ?: 0,
                                bigramCount = bigramHints[canonical] ?: 0,
                                isPrefix = true
                            ),
                            isCorrection = false
                        )
                    }
                }
            }
        }

        return candidates.values
            .sortedWith(compareByDescending<SuggestionCandidate> { it.score }.thenBy { it.distance })
            .take(limit)
    }

    fun bestAutoCorrection(
        rawInput: String,
        personalUnigrams: Map<String, Int> = emptyMap(),
        bigramHints: Map<String, Int> = emptyMap()
    ): String? {
        val input = rawInput.trim()
        if (input.length < 2) return null
        val inputKey = ArabicNormalizer.normalizeKey(input)
        val results = suggest(input, limit = 2, personalUnigrams = personalUnigrams, bigramHints = bigramHints)
        val top = results.firstOrNull() ?: return null
        if (!top.isCorrection || top.text == input) return null
        val topKey = ArabicNormalizer.normalizeKey(top.text)
        // High-confidence: exact normalized orthography match (e.g. "اخبارك" -> "أخبارك", "تاشيره" -> "تأشيرة")
        if (topKey == inputKey) return top.text
        // Or distance 1 typo where input itself isn't already a known canonical word
        val inputIsKnown = synchronized(lock) { canonicalByKey.containsKey(inputKey) }
        if (!inputIsKnown && top.distance == 1 && top.score >= MIN_AUTOCORRECT_SCORE) {
            return top.text
        }
        return null
    }

    private fun addCandidateLocked(
        candidates: MutableMap<String, SuggestionCandidate>,
        dictKey: String,
        canonical: String,
        baseFreq: Long,
        distance: Int,
        input: String,
        personalUnigrams: Map<String, Int>,
        bigramHints: Map<String, Int>,
        isPrefix: Boolean
    ) {
        val score = PersonalLexiconScorer.score(
            baseFreq = baseFreq,
            distance = distance,
            isGlossary = dictKey in glossaryKeys,
            personalUnigramCount = personalUnigrams[canonical] ?: 0,
            bigramCount = bigramHints[canonical] ?: 0,
            isPrefix = isPrefix
        )
        val prev = candidates[canonical]
        if (prev == null || score > prev.score) {
            candidates[canonical] = SuggestionCandidate(
                text = canonical,
                distance = distance,
                score = score,
                isCorrection = canonical != input
            )
        }
    }

    internal fun generateDeletes(word: String, maxDistance: Int): Set<String> {
        val result = LinkedHashSet<String>()
        result.add(word)
        if (maxDistance <= 0) return result
        var frontier = listOf(word)
        repeat(maxDistance) {
            val next = ArrayList<String>()
            for (item in frontier) {
                if (item.length <= 1) continue
                for (i in item.indices) {
                    val deleted = item.removeRange(i, i + 1)
                    if (result.add(deleted)) {
                        next.add(deleted)
                    }
                }
            }
            frontier = next
        }
        return result
    }

    internal fun damerauLevenshtein(a: String, b: String): Int {
        val n = a.length
        val m = b.length
        if (n == 0) return m
        if (m == 0) return n
        val d = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) d[i][0] = i
        for (j in 0..m) d[0][j] = j
        for (i in 1..n) {
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var value = min(min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    value = min(value, d[i - 2][j - 2] + 1)
                }
                d[i][j] = value
            }
        }
        return d[n][m]
    }

    companion object {
        const val GLOSSARY_BASE_FREQ = 500_000L
        const val MIN_AUTOCORRECT_SCORE = 15.0
    }
}
