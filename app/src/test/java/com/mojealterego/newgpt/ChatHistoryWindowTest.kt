package com.mojealterego.newgpt

import com.mojealterego.newgpt.domain.model.Message
import com.mojealterego.newgpt.domain.repository.ChatHistoryWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatHistoryWindowTest {
    private fun message(index: Int, content: String = "message-$index") =
        Message("id-$index", "conversation", content, index % 2 == 0, index.toLong())

    @Test
    fun keepsRecentMessagesInChronologicalOrderWithinCountLimit() {
        val history = (0 until 75).map(::message)
        val selected = ChatHistoryWindow.select(history)
        assertEquals(ChatHistoryWindow.MAX_MESSAGES, selected.size)
        assertEquals("id-35", selected.first().id)
        assertEquals("id-74", selected.last().id)
    }

    @Test
    fun refillsWindowPastOversizedNewestMessages() {
        val history = (0 until 80).map { index ->
            message(index, if (index >= 40) "x".repeat(ChatHistoryWindow.MAX_MESSAGE_BYTES + 1) else "small-$index")
        }
        val selected = ChatHistoryWindow.select(history)
        assertEquals(40, selected.size)
        assertEquals("id-0", selected.first().id)
        assertEquals("id-39", selected.last().id)
    }

    @Test
    fun excludesPendingAndEmptyAssistantRows() {
        val history = listOf(
            Message("id-1", "conversation", "user request", true, 1L, false),
            Message("pending", "conversation", "", false, 2L, true),
            Message("empty", "conversation", "", false, 3L, false),
            Message("id-4", "conversation", "completed assistant response", false, 4L, false)
        )
        assertEquals(listOf("id-1", "id-4"), ChatHistoryWindow.select(history).map { it.id })
    }

    @Test
    fun skipsOversizedOrMalformedHistoryItemsAndCapsTotalBytes() {
        val history = listOf(
            message(1, "old"),
            message(2, "é".repeat(ChatHistoryWindow.MAX_MESSAGE_BYTES / 2 + 1)),
            message(3, "\uD800"),
            message(4, "recent".repeat(10_000)),
            message(5, "kept")
        )
        val selected = ChatHistoryWindow.select(history)
        assertTrue(selected.all { it.id != "id-2" && it.id != "id-3" && it.id != "id-4" })
        assertEquals(listOf("id-1", "id-5"), selected.map { it.id })
    }
}
