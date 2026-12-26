package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SahlVoice10xUpgradeTest {
    @Test
    fun clipboardFiltersOtpsAndPrunesExpiredUnpinnedOnly() {
        assertTrue(ClipboardHistoryStore.looksSensitiveOtp("482910"))
        assertTrue(ClipboardHistoryStore.looksSensitiveOtp("Your OTP code is 123456"))
        assertTrue(ClipboardHistoryStore.looksSensitiveOtp("رمز التحقق الخاص بك 9876"))
        assertFalse(ClipboardHistoryStore.looksSensitiveOtp("Meeting at 14:30 in Cairo"))

        val now = 10_000_000L
        val old = now - ClipboardHistoryStore.UNPINNED_TTL_MS - 1_000L
        val items = listOf(
            ClipboardItem("pinned-old", pinned = true, timestampMs = old),
            ClipboardItem("unpinned-old", pinned = false, timestampMs = old),
            ClipboardItem("unpinned-fresh", pinned = false, timestampMs = now - 1_000L)
        )
        val pruned = ClipboardHistoryStore.pruneExpired(items, nowMs = now)
        assertEquals(listOf("pinned-old", "unpinned-fresh"), pruned.map { it.text })
    }

    @Test
    fun updaterParsesSha256SumsAndChecksumsAsset() {
        val hash = "a".repeat(64)
        val sums = "$hash  SahlVoice-v1.0.25.apk\n"
        assertEquals(hash, AppUpdater.parseSha256FromSums(sums, "SahlVoice-v1.0.25.apk"))
        assertNull(AppUpdater.parseSha256FromSums(sums, "OtherApp.apk"))

        val json = """
            {
              "tag_name": "v1.0.25",
              "assets": [
                {"name": "SahlVoice-v1.0.25.apk", "browser_download_url": "https://example.com/SahlVoice-v1.0.25.apk", "size": 1234},
                {"name": "SHA256SUMS.txt", "browser_download_url": "https://example.com/SHA256SUMS.txt", "size": 90}
              ]
            }
        """.trimIndent()
        val release = AppUpdater.parseRelease(json)
        assertEquals("https://example.com/SHA256SUMS.txt", release.checksumsUrl)
    }

    @Test
    fun adaptiveVadRaisesThresholdInNoise() {
        val vad = AdaptiveVad(calibrationChunks = 3, minSpeechLevel = 12, maxSpeechLevel = 48, snrMargin = 8)
        assertFalse(vad.observe(20))
        assertFalse(vad.observe(22))
        assertFalse(vad.observe(24))
        assertEquals(22, vad.noiseFloor)
        assertEquals(30, vad.speechThreshold)
        assertFalse(vad.observe(25))
        assertTrue(vad.observe(35))
    }

    @Test
    fun appContextSuggestsModeAndExtractsSpokenCommands() {
        assertEquals(DictationMode.CHAT, AppContextHelper.suggestMode("com.whatsapp", 0, 0, DictationMode.FORMAL))
        assertEquals(DictationMode.FORMAL, AppContextHelper.suggestMode("com.google.android.gm", 0, 0, DictationMode.CHAT))
        assertEquals(DictationMode.CHAT, AppContextHelper.suggestMode("com.unknown.app", 0, 0, DictationMode.CHAT))

        val cmdAr = AppContextHelper.extractSpokenCommand("أهلا بيك سطر جديد", enabled = true)
        assertEquals("أهلا بيك", cmdAr.text)
        assertEquals(SpokenCommand.NEWLINE, cmdAr.command)

        val cmdEn = AppContextHelper.extractSpokenCommand("hello there send it", enabled = true)
        assertEquals("hello there", cmdEn.text)
        assertEquals(SpokenCommand.SEND, cmdEn.command)

        val disabled = AppContextHelper.extractSpokenCommand("hello there send it", enabled = false)
        assertNull(disabled.command)
    }

    @Test
    fun symSpellSupportsArabicProcliticsAndGlossaryHotReload() {
        val engine = SymSpellEngine()
        engine.loadEntries(listOf("تأشيرة" to 5000L, "بالإنجليزية" to 3000L, "السفر" to 4000L))
        val results = engine.suggest("والتاشيره", limit = 3)
        assertTrue(results.any { it.text == "والتأشيرة" })

        engine.replaceGlossary("SahlVoice")
        assertTrue(engine.suggest("sahlvoice").any { it.text == "SahlVoice" })
        engine.replaceGlossary("SahlNotes")
        assertTrue(engine.suggest("sahlnotes").any { it.text == "SahlNotes" })
    }

    @Test
    fun keyboardLayoutsSupportArabicIndicDoubleSpaceAndEmojiSearch() {
        assertEquals("١", KeyboardLayouts.numberRow(KeyboardLanguage.AR, true).first())
        assertEquals("1", KeyboardLayouts.numberRow(KeyboardLanguage.EN, true).first())
        assertTrue(KeyboardLayouts.SYMBOLS_PAGE_2.flatten().contains("€"))
        assertTrue(KeyboardLayouts.shouldApplyDoubleSpacePeriod(true, 1000L, 1250L, "hello "))
        assertFalse(KeyboardLayouts.shouldApplyDoubleSpacePeriod(true, 1000L, 1800L, "hello "))
        assertTrue(EmojiCatalog.search("ضحك").contains("😂"))
        assertTrue(EmojiCatalog.search("rocket").contains("🚀"))
    }

    @Test
    fun customQuickPhrasesMergeCleanly() {
        val custom = QuickGoodnessPhrases.parseCustomPhrases("صباح الخير\n  \nمساء النور\nصباح الخير")
        assertEquals(listOf("صباح الخير", "مساء النور"), custom)
        val items = QuickGoodnessPhrases.phrasesFor(KeyboardLanguage.AR, UnionPrayerContext.STANDALONE, custom)
        assertEquals("صباح الخير", items[0].text)
        assertEquals("مساء النور", items[1].text)
    }
}
