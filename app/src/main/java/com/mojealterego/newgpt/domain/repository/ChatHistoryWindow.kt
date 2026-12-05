package com.mojealterego.newgpt.domain.repository

import com.mojealterego.newgpt.domain.model.Message
import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import java.util.ArrayDeque

/** Deterministic, bounded provider history selection; current user input is added separately. */
object ChatHistoryWindow {
    const val MAX_MESSAGES = 40
    const val MAX_MESSAGE_BYTES = 32 * 1024
    const val MAX_TOTAL_BYTES = 128 * 1024

    fun select(messagesInChronologicalOrder: List<Message>): List<Message> {
        val selected = ArrayDeque<Message>()
        var retainedBytes = 0L
        messagesInChronologicalOrder.asReversed()
            .filterNot { it.isPending || (!it.isUser && it.content.isBlank()) }
            .forEach { message ->
                if (selected.size >= MAX_MESSAGES) return@forEach
                val bytes = Utf8ByteLength.countUpTo(message.content, MAX_MESSAGE_BYTES.toLong())
                    ?: return@forEach
                if (retainedBytes + bytes > MAX_TOTAL_BYTES) return@forEach
                selected.addFirst(message)
                retainedBytes += bytes
            }
        return selected.toList()
    }
}
