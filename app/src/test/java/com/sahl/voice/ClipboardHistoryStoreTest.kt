package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardHistoryStoreTest {
    @Test
    fun skipsSensitiveAndBlankClips() {
        val start = listOf(ClipboardItem("hello", timestampMs = 1L))
        val afterSensitive = ClipboardHistoryStore.add(start, "secret-otp-1234", isSensitive = true, timestampMs = 2L)
        assertEquals(start, afterSensitive)
        val afterBlank = ClipboardHistoryStore.add(start, "   ", isSensitive = false, timestampMs = 3L)
        assertEquals(start, afterBlank)
    }

    @Test
    fun pinsCapsAtTwentyAndClearsUnpinned() {
        var list = emptyList<ClipboardItem>()
        for (i in 1..25) {
            list = ClipboardHistoryStore.add(list, "item-$i", timestampMs = i.toLong())
        }
        assertEquals(ClipboardHistoryStore.MAX_ITEMS, list.size)
        assertEquals("item-25", list.first().text)

        list = ClipboardHistoryStore.togglePin(list, "item-10")
        assertTrue(list.first().pinned)
        assertEquals("item-10", list.first().text)

        val cleared = ClipboardHistoryStore.clearUnpinned(list)
        assertEquals(1, cleared.size)
        assertEquals("item-10", cleared.first().text)

        val unpinned = ClipboardHistoryStore.togglePin(cleared, "item-10")
        assertFalse(unpinned.first().pinned)
    }

    @Test
    fun encodesAndDecodesRoundTripWithNewlinesAndArabic() {
        val items = listOf(
            ClipboardItem("السلام عليكم\nكيف حالك؟", pinned = true, timestampMs = 1234L),
            ClipboardItem("Hello\tworld", pinned = false, timestampMs = 5678L)
        )
        val encoded = ClipboardHistoryStore.encode(items)
        val decoded = ClipboardHistoryStore.decode(encoded)
        assertEquals(items, decoded)
    }
}
