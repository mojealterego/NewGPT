package com.mojealterego.newgpt.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MessageDaoRecentTest {
    @Test
    fun persistsRequestFingerprintAndSupportsStableMessageLookup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ChatDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = database.messageDao()
            val entity = MessageEntity(
                id = "agent-user-stable",
                conversationId = "agent-conversation",
                content = "base user request",
                isUser = true,
                timestamp = 42L,
                isPending = false,
                requestFingerprint = "a".repeat(64)
            )
            dao.insert(entity)
            assertEquals(entity, dao.findById(entity.id))
            dao.insert(entity.copy(content = "retry prompt", timestamp = 42L))
            assertEquals("retry prompt", dao.findById(entity.id)?.content)
            dao.clear(entity.conversationId)
            assertEquals(null, dao.findById(entity.id))
        } finally {
            database.close()
        }
    }

    @Test
    fun conversationRetentionPrunesOldestRowsAtCountBoundary() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ChatDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = database.messageDao()
            repeat(MessageDao.MAX_RETAINED_MESSAGES + 1) { index ->
                dao.insert(MessageEntity(
                    id = "retained-$index",
                    conversationId = "bounded",
                    content = "message-$index",
                    isUser = index % 2 == 0,
                    timestamp = index.toLong(),
                    isPending = false
                ))
            }
            dao.pruneConversation("bounded")
            val recent = dao.recent("bounded", Int.MAX_VALUE)
            assertEquals(MessageDao.MAX_RETAINED_MESSAGES, dao.countConversation("bounded").toInt())
            assertEquals(MessageDao.MAX_RECENT_QUERY, recent.size)
            assertEquals("retained-1", dao.observe("bounded").first().first().id)
        } finally {
            database.close()
        }
    }

    @Test
    fun conversationRetentionPrunesByAggregateUtf8Bytes() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ChatDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = database.messageDao()
            val oneMiB = "M".repeat(1024 * 1024)
            repeat(17) { index ->
                dao.insert(MessageEntity(
                    id = "large-$index",
                    conversationId = "large-conversation",
                    content = oneMiB,
                    isUser = index % 2 == 0,
                    timestamp = index.toLong(),
                    isPending = false
                ))
            }
            dao.pruneConversation("large-conversation")
            assertTrue(dao.conversationContentBytes("large-conversation") <= MessageDao.MAX_TOTAL_CONTENT_BYTES)
            assertEquals(16, dao.countConversation("large-conversation").toInt())
        } finally {
            database.close()
        }
    }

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

            dao.insert(MessageEntity("tie-first", "primary", "first", true, 200L, false))
            dao.insert(MessageEntity("tie-second", "primary", "second", false, 200L, false))
            val recent = dao.recent("primary", 40)
            assertEquals(40, recent.size)
            assertEquals("tie-second", recent[0].id)
            assertEquals("tie-first", recent[1].id)
            assertEquals(61L, recent.last().timestamp)
            assertTrue(recent.zipWithNext().all { (left, right) -> left.timestamp >= right.timestamp })
            assertTrue(recent.none { it.conversationId != "primary" })
            val observed = dao.observe("primary").first()
            assertEquals(listOf("tie-first", "tie-second"), observed.takeLast(2).map { it.id })
        } finally {
            database.close()
        }
    }
}
