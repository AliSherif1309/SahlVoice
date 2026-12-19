package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class ImePanelModeTest {
    @Test
    fun togglesFromVoiceToNumpadAndEmoji() {
        assertEquals(ImePanelMode.NUMPAD, ImePanelStateMachine.toggle(ImePanelMode.VOICE, ImePanelMode.NUMPAD))
        assertEquals(ImePanelMode.EMOJI, ImePanelStateMachine.toggle(ImePanelMode.VOICE, ImePanelMode.EMOJI))
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.toggle(ImePanelMode.VOICE, ImePanelMode.VOICE))
    }

    @Test
    fun switchesDirectlyBetweenNumpadAndEmoji() {
        assertEquals(ImePanelMode.EMOJI, ImePanelStateMachine.toggle(ImePanelMode.NUMPAD, ImePanelMode.EMOJI))
        assertEquals(ImePanelMode.NUMPAD, ImePanelStateMachine.toggle(ImePanelMode.EMOJI, ImePanelMode.NUMPAD))
    }

    @Test
    fun tappingActiveModeOrVoiceReturnsToVoice() {
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.toggle(ImePanelMode.NUMPAD, ImePanelMode.NUMPAD))
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.toggle(ImePanelMode.EMOJI, ImePanelMode.EMOJI))
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.toggle(ImePanelMode.NUMPAD, ImePanelMode.VOICE))
        assertEquals(ImePanelMode.VOICE, ImePanelStateMachine.toggle(ImePanelMode.EMOJI, ImePanelMode.VOICE))
    }
}
