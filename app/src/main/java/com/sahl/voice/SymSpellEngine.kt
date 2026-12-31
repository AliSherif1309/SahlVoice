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
    private var sortedKeys: List<String> = emptyList()
    private var sortedKeysDirty = false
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
            sortedKeysDirty = true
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

    fun replaceGlossary(glossary: String) {
        synchronized(lock) {
            if (glossaryKeys.isNotEmpty()) {
                for (key in glossaryKeys) {
                    canonicalByKey.remove(key)
                }
                glossaryKeys.clear()
                sortedKeysDirty = true
            }
            applyGlossaryLocked(glossary)
        }
    }

    fun applyGlossary(glossary: String) {
        synchronized(lock) {
            applyGlossaryLocked(glossary)
        }
    }

    private fun applyGlossaryLocked(glossary: String) {
        val terms = GlossaryHints.normalize(glossary)
        if (terms.isEmpty()) return
        for (term in terms) {
            term.split(Regex("\\s+")).filter { it.length >= 2 }.forEach { token ->
                addEntryLocked(token, GLOSSARY_BASE_FREQ, isGlossary = true)
            }
        }
        sortedKeysDirty = true
    }

    private fun ensureSortedKeysLocked(): List<String> {
        if (sortedKeysDirty) {
            sortedKeys = canonicalByKey.keys.sorted()
            sortedKeysDirty = false
        }
        return sortedKeys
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
        bigramHints: Map<String, Int> = emptyMap(),
        preferredLanguage: KeyboardLanguage? = null
    ): List<SuggestionCandidate> {
        val input = rawInput.trim()
        if (input.isEmpty()) return emptyList()
        val inputKey = ArabicNormalizer.normalizeKey(input)
        if (inputKey.isEmpty()) return emptyList()

        val candidates = HashMap<String, SuggestionCandidate>()
        synchronized(lock) {
            // Exact normalized match (e.g. "اخبارك" -> "أخبارك", "تاشيره" -> "تأشيرة", "ايه" -> "إيه")
            canonicalByKey[inputKey]?.let { (canonical, baseFreq) ->
                val adjusted = KeyboardLayouts.preserveCase(input, canonical)
                val isDiff = adjusted != input
                candidates[adjusted] = SuggestionCandidate(
                    text = adjusted,
                    distance = 0,
                    score = PersonalLexiconScorer.score(
                        baseFreq = baseFreq,
                        distance = 0,
                        isGlossary = inputKey in glossaryKeys,
                        personalUnigramCount = personalUnigrams[canonical] ?: 0,
                        bigramCount = bigramHints[canonical] ?: 0,
                        isPrefix = false
                    ) + languageBonus(canonical, preferredLanguage),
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
                        addCandidateLocked(candidates, del, direct.first, direct.second, dist, input, personalUnigrams, bigramHints, false, preferredLanguage)
                    }
                }
                val indexed = deleteIndex[del] ?: continue
                for (dictKey in indexed) {
                    if (!checkedKeys.add(dictKey)) continue
                    val dist = damerauLevenshtein(inputKey, dictKey)
                    if (dist in 1..maxEditDistance) {
                        val (canonical, baseFreq) = canonicalByKey[dictKey] ?: continue
                        addCandidateLocked(candidates, dictKey, canonical, baseFreq, dist, input, personalUnigrams, bigramHints, false, preferredLanguage)
                    }
                }
            }

            // Arabic proclitic-aware exact match (e.g. "والتاشيره" -> "والتأشيرة", "بالانجليزي" -> "بالإنجليزية")
            if (canonicalByKey[inputKey] == null && input.length >= 4 && isArabicWord(input)) {
                for (prefix in ARABIC_PROCLITICS) {
                    if (inputKey.startsWith(prefix) && inputKey.length - prefix.length >= 2) {
                        val stemKey = inputKey.substring(prefix.length)
                        val stemEntry = canonicalByKey[stemKey]
                        if (stemEntry != null) {
                            val combined = prefix + stemEntry.first
                            if (combined != input) {
                                candidates[combined] = SuggestionCandidate(
                                    text = combined,
                                    distance = 0,
                                    score = PersonalLexiconScorer.score(
                                        baseFreq = stemEntry.second,
                                        distance = 0,
                                        isGlossary = stemKey in glossaryKeys,
                                        personalUnigramCount = personalUnigrams[combined] ?: 0,
                                        bigramCount = bigramHints[combined] ?: 0,
                                        isPrefix = false
                                    ) - 8.0 + languageBonus(combined, preferredLanguage),
                                    isCorrection = true
                                )
                            }
                            break
                        }
                    }
                }
            }

            // O(log N + K) binary search prefix completions when typing at least 2 chars
            if (inputKey.length >= 2) {
                val keys = ensureSortedKeysLocked()
                var idx = keys.binarySearch(inputKey)
                if (idx < 0) idx = -(idx + 1)
                var added = 0
                while (idx < keys.size && added < MAX_PREFIX_SCAN) {
                    val dictKey = keys[idx++]
                    if (!dictKey.startsWith(inputKey)) break
                    if (dictKey.length > inputKey.length && dictKey !in checkedKeys) {
                        val (canonical, baseFreq) = canonicalByKey[dictKey] ?: continue
                        val adjusted = KeyboardLayouts.preserveCase(input, canonical)
                        candidates[adjusted] = SuggestionCandidate(
                            text = adjusted,
                            distance = 0,
                            score = PersonalLexiconScorer.score(
                                baseFreq = baseFreq,
                                distance = 0,
                                isGlossary = dictKey in glossaryKeys,
                                personalUnigramCount = personalUnigrams[canonical] ?: 0,
                                bigramCount = bigramHints[canonical] ?: 0,
                                isPrefix = true
                            ) + languageBonus(canonical, preferredLanguage),
                            isCorrection = false
                        )
                        added++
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
        bigramHints: Map<String, Int> = emptyMap(),
        preferredLanguage: KeyboardLanguage? = null
    ): String? {
        val input = rawInput.trim()
        if (input.length < 2) return null
        if ((personalUnigrams[input] ?: 0) > 0) return null
        val inputKey = ArabicNormalizer.normalizeKey(input)
        val results = suggest(
            input,
            limit = 2,
            personalUnigrams = personalUnigrams,
            bigramHints = bigramHints,
            preferredLanguage = preferredLanguage
        )
        val top = results.firstOrNull() ?: return null
        if (!top.isCorrection || top.text == input) return null
        val topKey = ArabicNormalizer.normalizeKey(top.text)
        // High-confidence: exact normalized orthography match (e.g. "اخبارك" -> "أخبارك", "تاشيره" -> "تأشيرة")
        if (topKey == inputKey) return top.text
        // Require >= 4 chars so short dialect words (بدي، هلق، وش، أبي، ليه، كده، طب، بس) are never hijacked.
        if (input.length < 4) return null
        // Check base score without languageBonus so out-of-vocabulary words aren't corrupted.
        val baseScore = top.score - languageBonus(top.text, preferredLanguage)
        val inputIsKnown = synchronized(lock) { canonicalByKey.containsKey(inputKey) }
        if (!inputIsKnown && top.distance == 1 && baseScore >= MIN_AUTOCORRECT_SCORE) {
            return top.text
        }
        return null
    }

    private fun languageBonus(word: String, preferred: KeyboardLanguage?): Double {
        if (preferred == null) return 0.0
        val arabic = isArabicWord(word)
        return when {
            preferred == KeyboardLanguage.AR && arabic -> 18.0
            preferred == KeyboardLanguage.EN && !arabic -> 18.0
            else -> -12.0
        }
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
        isPrefix: Boolean,
        preferredLanguage: KeyboardLanguage?
    ) {
        val adjusted = KeyboardLayouts.preserveCase(input, canonical)
        val score = PersonalLexiconScorer.score(
            baseFreq = baseFreq,
            distance = distance,
            isGlossary = dictKey in glossaryKeys,
            personalUnigramCount = personalUnigrams[canonical] ?: 0,
            bigramCount = bigramHints[canonical] ?: 0,
            isPrefix = isPrefix
        ) + languageBonus(canonical, preferredLanguage)
        val prev = candidates[adjusted]
        if (prev == null || score > prev.score) {
            candidates[adjusted] = SuggestionCandidate(
                text = adjusted,
                distance = distance,
                score = score,
                isCorrection = adjusted != input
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

    private fun isArabicWord(word: String): Boolean =
        word.any { it.code in 0x0600..0x06FF }

    companion object {
        const val GLOSSARY_BASE_FREQ = 500_000L
        const val MIN_AUTOCORRECT_SCORE = 15.0
        private const val MAX_PREFIX_SCAN = 24
        private val ARABIC_PROCLITICS = listOf("وال", "بال", "فال", "كال", "لل", "ال", "و", "ب", "ف", "ل", "ك")
    }
}
