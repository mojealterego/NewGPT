package com.mojealterego.newgpt.presentation.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatUiStatusResolverTest {
    @Test
    fun mapsAllLifecycleStatesWithErrorAndLoadingPriority() {
        assertEquals(ChatUiStatus.EMPTY, ChatUiStatusResolver.resolve(false, false, null, false))
        assertEquals(ChatUiStatus.IDLE, ChatUiStatusResolver.resolve(true, false, null, false))
        assertEquals(ChatUiStatus.SUCCESS, ChatUiStatusResolver.resolve(true, false, null, true))
        assertEquals(ChatUiStatus.LOADING, ChatUiStatusResolver.resolve(true, true, null, false))
        assertEquals(ChatUiStatus.ERROR, ChatUiStatusResolver.resolve(false, false, "error", false))
        assertEquals(ChatUiStatus.ERROR, ChatUiStatusResolver.resolve(true, true, "error", true))
    }
}
