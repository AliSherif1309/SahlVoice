package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class AntiReplyGuardTest {
    @Test
    fun rejectsArabicGreetingReplyWhenAbsentFromRawTranscript() {
        assertEquals(
            "السلام عليكم",
            AntiReplyGuard.sanitize("السلام عليكم", "وعليكم السلام ورحمة الله وبركاته")
        )
        assertEquals(
            "السلام عليكم",
            AntiReplyGuard.sanitize("السلام عليكم", "عليكم السلام ورحمة الله")
        )
        assertEquals(
            "السلام عليكم",
            AntiReplyGuard.sanitize("السلام عليكم", "وَعَلَيْكُمُ السَّلَامُ وَرَحْمَةُ اللَّهِ")
        )
    }

    @Test
    fun preservesNormalArabicGreetingUnchanged() {
        assertEquals(
            "السلام عليكم يا أحمد",
            AntiReplyGuard.sanitize("السلام عليكم يا أحمد", "السلام عليكم يا أحمد")
        )
    }

    @Test
    fun preservesUserSpokenWaAlaykumAssalam() {
        assertEquals(
            "وعليكم السلام ورحمة الله",
            AntiReplyGuard.sanitize("وعليكم السلام ورحمة الله", "وعليكم السلام ورحمة الله")
        )
        assertEquals(
            "وعليكم السلام ورحمة الله وبركاته.",
            AntiReplyGuard.sanitize("وعليكم السلام", "وعليكم السلام ورحمة الله وبركاته.")
        )
    }

    @Test
    fun rejectsAssistantPreamblesWhenAbsentFromRawInput() {
        assertEquals(
            "السلام عليكم",
            AntiReplyGuard.sanitize("السلام عليكم", "كيف يمكنني مساعدتك؟")
        )
        assertEquals(
            "السلام عليكم",
            AntiReplyGuard.sanitize("السلام عليكم", "أهلاً بك! كيف يمكنني مساعدتك اليوم؟")
        )
        assertEquals(
            "السلام عليكم",
            AntiReplyGuard.sanitize("السلام عليكم", "تفضل، كيف أساعدك؟")
        )
        assertEquals(
            "السلام عليكم",
            AntiReplyGuard.sanitize("السلام عليكم", "بالطبع، يسعدني مساعدتك.")
        )
        assertEquals(
            "السلام عليكم",
            AntiReplyGuard.sanitize("السلام عليكم", "بالتأكيد، أنا هنا للمساعدة.")
        )
        assertEquals(
            "hello",
            AntiReplyGuard.sanitize("hello", "Sure, how can I help you?")
        )
        assertEquals(
            "hello",
            AntiReplyGuard.sanitize("hello", "As an AI language model, I can help you with that.")
        )
    }

    @Test
    fun stripsLeakedPreambleWhenUserTextFollows() {
        assertEquals(
            "Please send the report tomorrow.",
            AntiReplyGuard.sanitize(
                "please send the report tomorrow",
                "Sure, here is the cleaned text:\nPlease send the report tomorrow."
            )
        )
        assertEquals(
            "Please send the report tomorrow.",
            AntiReplyGuard.sanitize(
                "please send the report tomorrow",
                "Here is the polished version: Please send the report tomorrow."
            )
        )
        assertEquals(
            "السلام عليكم.",
            AntiReplyGuard.sanitize(
                "السلام عليكم",
                "بالطبع، إليك النص المصحح:\nالسلام عليكم."
            )
        )
        assertEquals(
            "السلام عليكم.",
            AntiReplyGuard.sanitize(
                "السلام عليكم",
                "تفضل:\nالسلام عليكم."
            )
        )
    }

    @Test
    fun preservesLegitimateUserSpeechContainingPreambleWords() {
        assertEquals(
            "أهلاً بك في الاجتماع.",
            AntiReplyGuard.sanitize("أهلاً بك في الاجتماع", "أهلاً بك في الاجتماع.")
        )
        assertEquals(
            "تفضل بالدخول.",
            AntiReplyGuard.sanitize("تفضل بالدخول", "تفضل بالدخول.")
        )
        assertEquals(
            "Sure, let's meet at 3 PM.",
            AntiReplyGuard.sanitize("sure let's meet at 3 pm", "Sure, let's meet at 3 PM.")
        )
    }

    @Test
    fun handlesBlankRawTranscriptSafely() {
        assertEquals(
            "وعليكم السلام",
            AntiReplyGuard.sanitize("", "وعليكم السلام")
        )
        assertEquals(
            "Hello world.",
            AntiReplyGuard.sanitize("", "Sure, here is the transcript:\nHello world.")
        )
    }
}
