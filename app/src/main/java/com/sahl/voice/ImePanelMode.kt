package com.sahl.voice

internal enum class ImePanelMode {
    VOICE,
    KEYBOARD,
    NUMPAD,
    EMOJI,
    CLIPBOARD
}

internal enum class KeyboardLanguage {
    AR,
    EN
}

internal enum class DefaultStartPanel {
    VOICE,
    KEYBOARD
}

internal object ImePanelStateMachine {
    fun initialPanel(defaultStartPanel: DefaultStartPanel): ImePanelMode = when (defaultStartPanel) {
        DefaultStartPanel.VOICE -> ImePanelMode.VOICE
        DefaultStartPanel.KEYBOARD -> ImePanelMode.KEYBOARD
    }

    fun toggle(
        current: ImePanelMode,
        target: ImePanelMode,
        defaultReturn: ImePanelMode = ImePanelMode.VOICE
    ): ImePanelMode = when {
        target == ImePanelMode.VOICE -> ImePanelMode.VOICE
        target == ImePanelMode.KEYBOARD -> ImePanelMode.KEYBOARD
        current == target -> defaultReturn
        else -> target
    }
}
