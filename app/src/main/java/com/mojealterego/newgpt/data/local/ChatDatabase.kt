package com.mojealterego.newgpt.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [MessageEntity::class, WorkloadLedgerEntity::class],
    version = 2,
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
    }
}
