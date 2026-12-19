package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class ImeDictationStateTest {
    @Test
    fun fullDictationInsertFlow() {
        var state = ImeDictationState.IDLE
        state = ImeDictationStateMachine.next(state, ImeDictationEvent.START_LISTENING)
        assertEquals(ImeDictationState.LISTENING, state)

        state = ImeDictationStateMachine.next(state, ImeDictationEvent.START_PROCESSING)
        assertEquals(ImeDictationState.PROCESSING, state)

        state = ImeDictationStateMachine.next(state, ImeDictationEvent.TRANSCRIPT_READY)
        assertEquals(ImeDictationState.READY, state)

        state = ImeDictationStateMachine.next(state, ImeDictationEvent.INSERTED)
        assertEquals(ImeDictationState.IDLE, state)
    }

    @Test
    fun cancelResetsFromEveryActiveState() {
        listOf(
            ImeDictationState.LISTENING,
            ImeDictationState.PROCESSING,
            ImeDictationState.READY
        ).forEach { active ->
            assertEquals(
                ImeDictationState.IDLE,
                ImeDictationStateMachine.next(active, ImeDictationEvent.CANCELLED)
            )
        }
    }

    @Test
    fun failureResetsToIdle() {
        assertEquals(
            ImeDictationState.IDLE,
            ImeDictationStateMachine.next(ImeDictationState.PROCESSING, ImeDictationEvent.FAILED)
        )
    }

    @Test
    fun startListeningOverridesReadyState() {
        assertEquals(
            ImeDictationState.LISTENING,
            ImeDictationStateMachine.next(ImeDictationState.READY, ImeDictationEvent.START_LISTENING)
        )
    }

    @Test
    fun readyIgnoredWhenIdle() {
        assertEquals(
            ImeDictationState.IDLE,
            ImeDictationStateMachine.next(ImeDictationState.IDLE, ImeDictationEvent.TRANSCRIPT_READY)
        )
    }

    @Test
    fun directListeningToReadyTransitionAllowed() {
        assertEquals(
            ImeDictationState.READY,
            ImeDictationStateMachine.next(ImeDictationState.LISTENING, ImeDictationEvent.TRANSCRIPT_READY)
        )
    }
}
