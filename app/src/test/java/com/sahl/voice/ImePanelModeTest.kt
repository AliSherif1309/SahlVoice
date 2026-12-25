package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class ImePanelModeTest {
    @Test
    fun togglesFromVoiceToKeyboardNumpadEmojiAndClipboard() {
        assertEquals(ImePanelMode.KEYBOARD, ImePanelStateMachine.toggle(ImePanelMode.VOICE, ImePanelMode.KEYBOARD))
        assertEquals(ImePanelMode.NUMPAD, ImePanelStateMachine.toggle(ImePanelMode.VOICE, ImePanelMode.NUMPAD))
        assertEquals(ImePanelMode.EMOJI, ImePanelStateMachine.toggle(ImePanelMode.VOICE, ImePanelMode.EMOJI))
        assertEquals(ImePanelMode.CLIPBOARD, ImePanelStateMachine.toggle(ImePanelMode.VOICE, ImePanelMode.CLIPBOARD))
        assertEquals(ImePanelMode.QUICK_PHRASES, ImePanelStateMachine.toggle(ImePanelMode.VOICE, ImePanelMode.QUICK_PHRASES))
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.toggle(ImePanelMode.VOICE, ImePanelMode.VOICE))
    }

    @Test
    fun switchesDirectlyBetweenPanels() {
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.toggle(ImePanelMode.KEYBOARD, ImePanelMode.VOICE))
        assertEquals(ImePanelMode.NUMPAD, ImePanelStateMachine.toggle(ImePanelMode.KEYBOARD, ImePanelMode.NUMPAD))
        assertEquals(ImePanelMode.EMOJI, ImePanelStateMachine.toggle(ImePanelMode.KEYBOARD, ImePanelMode.EMOJI))
        assertEquals(ImePanelMode.CLIPBOARD, ImePanelStateMachine.toggle(ImePanelMode.KEYBOARD, ImePanelMode.CLIPBOARD))
        assertEquals(ImePanelMode.QUICK_PHRASES, ImePanelStateMachine.toggle(ImePanelMode.KEYBOARD, ImePanelMode.QUICK_PHRASES))
        assertEquals(ImePanelMode.EMOJI, ImePanelStateMachine.toggle(ImePanelMode.NUMPAD, ImePanelMode.EMOJI))
        assertEquals(ImePanelMode.NUMPAD, ImePanelStateMachine.toggle(ImePanelMode.EMOJI, ImePanelMode.NUMPAD))
        assertEquals(ImePanelMode.CLIPBOARD, ImePanelStateMachine.toggle(ImePanelMode.EMOJI, ImePanelMode.CLIPBOARD))
        assertEquals(ImePanelMode.QUICK_PHRASES, ImePanelStateMachine.toggle(ImePanelMode.CLIPBOARD, ImePanelMode.QUICK_PHRASES))
    }

    @Test
    fun tappingActiveModeReturnsToDefaultReturnPanel() {
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.toggle(ImePanelMode.NUMPAD, ImePanelMode.NUMPAD))
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.toggle(ImePanelMode.EMOJI, ImePanelMode.EMOJI))
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.toggle(ImePanelMode.CLIPBOARD, ImePanelMode.CLIPBOARD))
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.toggle(ImePanelMode.QUICK_PHRASES, ImePanelMode.QUICK_PHRASES))
        assertEquals(
            ImePanelMode.KEYBOARD,
            ImePanelStateMachine.toggle(ImePanelMode.NUMPAD, ImePanelMode.NUMPAD, defaultReturn = ImePanelMode.KEYBOARD)
        )
        assertEquals(
            ImePanelMode.KEYBOARD,
            ImePanelStateMachine.toggle(ImePanelMode.EMOJI, ImePanelMode.EMOJI, defaultReturn = ImePanelMode.KEYBOARD)
        )
        assertEquals(
            ImePanelMode.KEYBOARD,
            ImePanelStateMachine.toggle(ImePanelMode.CLIPBOARD, ImePanelMode.CLIPBOARD, defaultReturn = ImePanelMode.KEYBOARD)
        )
        assertEquals(
            ImePanelMode.KEYBOARD,
            ImePanelStateMachine.toggle(ImePanelMode.QUICK_PHRASES, ImePanelMode.QUICK_PHRASES, defaultReturn = ImePanelMode.KEYBOARD)
        )
    }

    @Test
    fun resolvesInitialPanelFromDefaultStartPreference() {
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.initialPanel(DefaultStartPanel.VOICE))
        assertEquals(ImePanelMode.KEYBOARD, ImePanelStateMachine.initialPanel(DefaultStartPanel.KEYBOARD))
    }
}
