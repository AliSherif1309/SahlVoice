package com.sahl.voice

internal enum class ImeDictationState {
    IDLE,
    LISTENING,
    PROCESSING,
    READY
}

internal enum class ImeDictationEvent {
    START_LISTENING,
    START_PROCESSING,
    TRANSCRIPT_READY,
    INSERTED,
    CANCELLED,
    FAILED
}

internal enum class StageGesture {
    QUICK_TAP,
    HOLD_RELEASE
}

internal object ImeDictationStateMachine {
    const val HOLD_TO_TALK_THRESHOLD_MS = 350L

    fun next(current: ImeDictationState, event: ImeDictationEvent): ImeDictationState = when (event) {
        ImeDictationEvent.START_LISTENING -> ImeDictationState.LISTENING
        ImeDictationEvent.START_PROCESSING -> ImeDictationState.PROCESSING
        ImeDictationEvent.TRANSCRIPT_READY -> if (
            current == ImeDictationState.PROCESSING || current == ImeDictationState.LISTENING
        ) {
            ImeDictationState.READY
        } else {
            current
        }
        ImeDictationEvent.INSERTED,
        ImeDictationEvent.CANCELLED,
        ImeDictationEvent.FAILED -> ImeDictationState.IDLE
    }

    fun shouldAutoInsert(autoInsertAfterPolish: Boolean, state: ImeDictationState): Boolean =
        autoInsertAfterPolish && state == ImeDictationState.READY

    fun classifyStageGesture(pressDurationMs: Long): StageGesture =
        if (pressDurationMs >= HOLD_TO_TALK_THRESHOLD_MS) StageGesture.HOLD_RELEASE else StageGesture.QUICK_TAP
}
