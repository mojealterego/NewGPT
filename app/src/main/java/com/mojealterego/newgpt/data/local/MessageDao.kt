package com.mojealterego.newgpt.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.Index
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "messages", indices = [Index(value = ["conversationId", "timestamp"])])
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val content: String,
    val isUser: Boolean,
    val timestamp: Long,
    val isPending: Boolean,
    val requestFingerprint: String? = null
)

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC, rowid ASC")
    fun observe(conversationId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp DESC, rowid DESC LIMIT :limit")
    suspend fun recentRaw(conversationId: String, limit: Int): List<MessageEntity>

    suspend fun recent(conversationId: String, limit: Int): List<MessageEntity> =
        recentRaw(conversationId, limit.coerceIn(1, MAX_RECENT_QUERY))

    @Query("SELECT * FROM messages WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): MessageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: MessageEntity)

    @Query("UPDATE messages SET content = :content, isPending = :pending WHERE id = :id")
    suspend fun update(id: String, content: String, pending: Boolean)

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun clear(conversationId: String)

    @Query("SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId")
    suspend fun countConversation(conversationId: String): Long

    @Query("SELECT COALESCE(SUM(length(CAST(content AS BLOB))), 0) FROM messages WHERE conversationId = :conversationId")
    suspend fun conversationContentBytes(conversationId: String): Long

    @Query("DELETE FROM messages WHERE rowid IN (SELECT rowid FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC, rowid ASC LIMIT :removeCount)")
    suspend fun deleteOldestRows(conversationId: String, removeCount: Int): Int

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC, rowid ASC LIMIT 1")
    suspend fun oldestMessage(conversationId: String): MessageEntity?

    @Query("DELETE FROM messages WHERE conversationId = :conversationId AND id = :id")
    suspend fun deleteMessage(conversationId: String, id: String): Int

    @Transaction
    suspend fun pruneConversation(conversationId: String) {
        var count = countConversation(conversationId)
        if (count > MAX_RETAINED_MESSAGES) {
            val removeCount = (count - MAX_RETAINED_MESSAGES).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            deleteOldestRows(conversationId, removeCount)
            count = countConversation(conversationId)
        }
        var bytes = conversationContentBytes(conversationId)
        while (count > 0L && bytes > MAX_TOTAL_CONTENT_BYTES) {
            val oldest = oldestMessage(conversationId) ?: break
            val deleted = deleteMessage(conversationId, oldest.id)
            if (deleted == 0) break
            count--
            bytes = (bytes - oldest.content.toByteArray(Charsets.UTF_8).size).coerceAtLeast(0L)
        }
    }

    companion object {
        const val MAX_RETAINED_MESSAGES = 500
        const val MAX_TOTAL_CONTENT_BYTES = 16L * 1024L * 1024L
        const val MAX_RECENT_QUERY = 40
    }
}
