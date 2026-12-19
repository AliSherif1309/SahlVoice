package com.sahl.voice

internal enum class ImePanelMode {
    VOICE,
    NUMPAD,
    EMOJI
}

internal object ImePanelStateMachine {
    fun toggle(current: ImePanelMode, target: ImePanelMode): ImePanelMode = when {
        target == ImePanelMode.VOICE -> ImePanelMode.VOICE
        current == target -> ImePanelMode.VOICE
        else -> target
    }
}
