package com.mojealterego.newgpt.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [MessageEntity::class, WorkloadLedgerEntity::class, WorkloadOutboxEntity::class],
    version = 6,
    exportSchema = false
)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun messageDao(): MessageDao
    abstract fun workloadLedgerDao(): WorkloadLedgerDao
    abstract fun workloadOutboxDao(): WorkloadOutboxDao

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

        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS workload_outbox (" +
                        "scopeId TEXT NOT NULL, epoch INTEGER NOT NULL, " +
                        "idempotencyKey TEXT NOT NULL, workloadId TEXT NOT NULL, " +
                        "kind TEXT NOT NULL, mode TEXT NOT NULL, payloadBytes INTEGER NOT NULL, " +
                        "payloadUtf8 TEXT NOT NULL, " +
                        "budgetMs INTEGER NOT NULL, maxAttempts INTEGER NOT NULL, " +
                        "fingerprint TEXT NOT NULL, attemptCount INTEGER NOT NULL, " +
                        "status TEXT NOT NULL, availableAtEpochMs INTEGER NOT NULL, " +
                        "leaseToken TEXT, leaseUntilEpochMs INTEGER NOT NULL, " +
                        "createdAtEpochMs INTEGER NOT NULL, lastFailure TEXT, " +
                        "PRIMARY KEY(scopeId, epoch, idempotencyKey))"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_workload_outbox_status_availableAtEpochMs " +
                        "ON workload_outbox(status, availableAtEpochMs)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_workload_outbox_createdAtEpochMs " +
                        "ON workload_outbox(createdAtEpochMs)"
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
