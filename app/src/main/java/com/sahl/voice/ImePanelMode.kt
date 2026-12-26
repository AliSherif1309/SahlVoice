package com.sahl.voice

internal enum class ImePanelMode {
    VOICE,
    KEYBOARD,
    NUMPAD,
    EMOJI,
    CLIPBOARD,
    QUICK_PHRASES,
    TEXT_EDIT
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

    fun isPanelAllowed(target: ImePanelMode, quickPhrasesEnabled: Boolean = true): Boolean =
        target != ImePanelMode.QUICK_PHRASES || quickPhrasesEnabled

    fun resolveVisiblePanel(
        current: ImePanelMode,
        quickPhrasesEnabled: Boolean,
        defaultReturn: ImePanelMode = ImePanelMode.VOICE
    ): ImePanelMode = if (!isPanelAllowed(current, quickPhrasesEnabled)) defaultReturn else current

    fun toggle(
        current: ImePanelMode,
        target: ImePanelMode,
        defaultReturn: ImePanelMode = ImePanelMode.VOICE,
        quickPhrasesEnabled: Boolean = true
    ): ImePanelMode = when {
        !isPanelAllowed(target, quickPhrasesEnabled) ->
            resolveVisiblePanel(current, quickPhrasesEnabled, defaultReturn)
        target == ImePanelMode.VOICE -> ImePanelMode.VOICE
        target == ImePanelMode.KEYBOARD -> ImePanelMode.KEYBOARD
        current == target -> defaultReturn
        else -> target
    }
}
