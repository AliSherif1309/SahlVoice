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

internal object ImeDictationStateMachine {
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
}
