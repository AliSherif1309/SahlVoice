package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EmojiCatalogTest {
    @Test
    fun allStandardCategoriesHaveFullGrids() {
        EmojiCategory.entries.filter { it != EmojiCategory.RECENT }.forEach { category ->
            val items = EmojiCatalog.items(category)
            assertTrue("$category should contain a full grid", items.size >= 30)
        }
    }

    @Test
    fun recentEmojiStoreDeduplicatesOrdersAndCaps() {
        var list = emptyList<String>()
        list = RecentEmojiStore.record(list, "😀")
        list = RecentEmojiStore.record(list, "👍")
        list = RecentEmojiStore.record(list, "😀")
        list = RecentEmojiStore.record(list, "   ")
        assertEquals(listOf("😀", "👍"), list)

        val encoded = RecentEmojiStore.encode(list)
        assertEquals(list, RecentEmojiStore.decode(encoded))
        assertEquals(emptyList<String>(), RecentEmojiStore.decode(""))
        assertEquals(emptyList<String>(), RecentEmojiStore.decode(null))

        val overflow = (1..40).fold(emptyList<String>()) { acc, i ->
            RecentEmojiStore.record(acc, "E$i")
        }
        assertEquals(RecentEmojiStore.MAX_RECENT, overflow.size)
        assertEquals("E40", overflow.first())
    }
}
