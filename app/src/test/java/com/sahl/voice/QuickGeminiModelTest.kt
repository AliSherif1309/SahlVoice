package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class QuickGeminiModelTest {
    @Test fun togglesBetweenLiteAndHydrogen() {
        assertEquals("gemini-4-hydrogen", toggleQuickGeminiModel("gemini-3.5-flash-lite"))
        assertEquals("gemini-3.5-flash-lite", toggleQuickGeminiModel("gemini-4-hydrogen"))
    }

    @Test fun switchesCustomModelToLite() {
        assertEquals("gemini-3.5-flash-lite", toggleQuickGeminiModel("gemini-custom"))
    }
}
