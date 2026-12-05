package com.mojealterego.newgpt.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [MessageEntity::class, WorkloadLedgerEntity::class],
    version = 5,
    exportSchema = false
)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun messageDao(): MessageDao
    abstract fun workloadLedgerDao(): WorkloadLedgerDao

    companion object {
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS workload_idempotency (" +
                        "scopeId TEXT NOT NULL, " +
                        "epoch INTEGER NOT NULL, " +
                        "idempotencyKey TEXT NOT NULL, " +
                        "fingerprint TEXT NOT NULL, " +
                        "resultType TEXT NOT NULL, " +
                        "resultPayload TEXT NOT NULL, " +
                        "elapsedMs INTEGER NOT NULL, " +
                        "updatedAtEpochMs INTEGER NOT NULL, " +
                        "PRIMARY KEY(scopeId, epoch, idempotencyKey))"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_workload_idempotency_updatedAtEpochMs " +
                        "ON workload_idempotency(updatedAtEpochMs)"
                )
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE workload_idempotency ADD COLUMN safeMessage TEXT " +
                        "NOT NULL DEFAULT 'Previously completed workload.'"
                )
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_messages_conversationId_timestamp " +
                        "ON messages(conversationId, timestamp)"
                )
            }
        }

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE messages ADD COLUMN requestFingerprint TEXT")
            }
        }
    }
}
