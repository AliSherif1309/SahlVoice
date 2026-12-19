package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class ImePanelModeTest {
    @Test
    fun togglesFromVoiceToKeyboardNumpadAndEmoji() {
        assertEquals(ImePanelMode.KEYBOARD, ImePanelStateMachine.toggle(ImePanelMode.VOICE, ImePanelMode.KEYBOARD))
        assertEquals(ImePanelMode.NUMPAD, ImePanelStateMachine.toggle(ImePanelMode.VOICE, ImePanelMode.NUMPAD))
        assertEquals(ImePanelMode.EMOJI, ImePanelStateMachine.toggle(ImePanelMode.VOICE, ImePanelMode.EMOJI))
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.toggle(ImePanelMode.VOICE, ImePanelMode.VOICE))
    }

    @Test
    fun switchesDirectlyBetweenVoiceKeyboardNumpadAndEmoji() {
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.toggle(ImePanelMode.KEYBOARD, ImePanelMode.VOICE))
        assertEquals(ImePanelMode.NUMPAD, ImePanelStateMachine.toggle(ImePanelMode.KEYBOARD, ImePanelMode.NUMPAD))
        assertEquals(ImePanelMode.EMOJI, ImePanelStateMachine.toggle(ImePanelMode.KEYBOARD, ImePanelMode.EMOJI))
        assertEquals(ImePanelMode.EMOJI, ImePanelStateMachine.toggle(ImePanelMode.NUMPAD, ImePanelMode.EMOJI))
        assertEquals(ImePanelMode.NUMPAD, ImePanelStateMachine.toggle(ImePanelMode.EMOJI, ImePanelMode.NUMPAD))
    }

    @Test
    fun tappingActiveModeReturnsToDefaultReturnPanel() {
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.toggle(ImePanelMode.NUMPAD, ImePanelMode.NUMPAD))
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.toggle(ImePanelMode.EMOJI, ImePanelMode.EMOJI))
        assertEquals(
            ImePanelMode.KEYBOARD,
            ImePanelStateMachine.toggle(ImePanelMode.NUMPAD, ImePanelMode.NUMPAD, defaultReturn = ImePanelMode.KEYBOARD)
        )
        assertEquals(
            ImePanelMode.KEYBOARD,
            ImePanelStateMachine.toggle(ImePanelMode.EMOJI, ImePanelMode.EMOJI, defaultReturn = ImePanelMode.KEYBOARD)
        )
    }

    @Test
    fun resolvesInitialPanelFromDefaultStartPreference() {
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.initialPanel(DefaultStartPanel.VOICE))
        assertEquals(ImePanelMode.KEYBOARD, ImePanelStateMachine.initialPanel(DefaultStartPanel.KEYBOARD))
    }
}
