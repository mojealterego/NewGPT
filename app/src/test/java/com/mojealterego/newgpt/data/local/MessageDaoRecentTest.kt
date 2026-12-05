package com.mojealterego.newgpt.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MessageDaoRecentTest {
    @Test
    fun recentQueryReturnsOnlyNewestRowsInDescendingOrder() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ChatDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = database.messageDao()
            repeat(100) { index ->
                dao.insert(
                    MessageEntity(
                        id = "message-$index",
                        conversationId = if (index == 99) "other" else "primary",
                        content = "body-$index",
                        isUser = index % 2 == 0,
                        timestamp = index.toLong(),
                        isPending = false
                    )
                )
            }

            val recent = dao.recent("primary", 40)
            assertEquals(40, recent.size)
            assertEquals(98L, recent.first().timestamp)
            assertEquals(59L, recent.last().timestamp)
            assertTrue(recent.zipWithNext().all { (left, right) -> left.timestamp > right.timestamp })
            assertTrue(recent.none { it.conversationId != "primary" })
        } finally {
            database.close()
        }
    }
}
