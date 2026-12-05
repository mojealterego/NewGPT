package com.mojealterego.newgpt.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import org.robolectric.RobolectricTestRunner
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadFailure
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class RoomWorkloadIdempotencyLedgerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val databaseName = "workload-ledger-test-${UUID.randomUUID()}.db"
    private var database: ChatDatabase? = null

    private fun openDatabase(): ChatDatabase =
        Room.databaseBuilder(context, ChatDatabase::class.java, databaseName)
            .addMigrations(
                ChatDatabase.MIGRATION_1_2,
                ChatDatabase.MIGRATION_2_3,
                ChatDatabase.MIGRATION_3_4,
                ChatDatabase.MIGRATION_4_5,
                ChatDatabase.MIGRATION_5_6
            )
            .build()
            .also { database = it }

    @After
    fun closeAndDeleteDatabase() {
        database?.close()
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrationFromVersionTwoPreservesLedgerAndAddsSafeMessage() = runBlocking {
        val legacy = object : SQLiteOpenHelper(context, databaseName, null, 2) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE messages (id TEXT NOT NULL PRIMARY KEY, " +
                        "conversationId TEXT NOT NULL, content TEXT NOT NULL, " +
                        "isUser INTEGER NOT NULL, timestamp INTEGER NOT NULL, " +
                        "isPending INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE workload_idempotency (" +
                        "scopeId TEXT NOT NULL, epoch INTEGER NOT NULL, " +
                        "idempotencyKey TEXT NOT NULL, fingerprint TEXT NOT NULL, " +
                        "resultType TEXT NOT NULL, resultPayload TEXT NOT NULL, " +
                        "elapsedMs INTEGER NOT NULL, updatedAtEpochMs INTEGER NOT NULL, " +
                        "PRIMARY KEY(scopeId, epoch, idempotencyKey))"
                )
                db.execSQL(
                    "CREATE INDEX index_workload_idempotency_updatedAtEpochMs " +
                        "ON workload_idempotency(updatedAtEpochMs)"
                )
                db.execSQL(
                    "INSERT INTO workload_idempotency VALUES " +
                        "('legacy-scope', 4, 'legacy-key', 'legacy-fp', " +
                        "'failure', 'PERMISSION_DENIED', 23, 1000)"
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        legacy.writableDatabase.close()
        legacy.close()

        val migrated = openDatabase()
        val row = migrated.workloadLedgerDao().find("legacy-scope", 4, "legacy-key")
        assertEquals("Previously completed workload.", row?.safeMessage)
        assertEquals("legacy-fp", row?.fingerprint)
        assertEquals(23L, row?.elapsedMs)
    }

    @Test
    fun successSurvivesDatabaseCloseAndReopen() = runBlocking {
        val calls = AtomicInteger()
        val ledger = RoomWorkloadIdempotencyLedger(openDatabase())
        val original = ledger.executeOnce("scope", 7, "key", "fp") {
            calls.incrementAndGet()
            WorkloadResult.Success("persisted-value", 41)
        }
        database?.close()
        database = null

        val replay = RoomWorkloadIdempotencyLedger(openDatabase()).executeOnce(
            "scope", 7, "key", "fp"
        ) {
            calls.incrementAndGet()
            WorkloadResult.Success("should-not-run", 0)
        }

        assertEquals(WorkloadResult.Success("persisted-value", 41), original)
        assertEquals(original, replay)
        assertEquals(1, calls.get())
    }

    @Test
    fun changedFingerprintConflictsEvenAfterRestart() = runBlocking {
        val ledger = RoomWorkloadIdempotencyLedger(openDatabase())
        ledger.executeOnce("scope", 2, "same-key", "fingerprint-A") {
            WorkloadResult.Success("done", 5)
        }
        database?.close()
        database = null

        val conflict = RoomWorkloadIdempotencyLedger(openDatabase()).executeOnce(
            "scope", 2, "same-key", "fingerprint-B"
        ) {
            fail("Conflicting request must not execute")
            WorkloadResult.Success("unreachable", 0)
        } as WorkloadResult.Failure

        assertEquals(WorkloadFailure.CONFLICT, conflict.reason)
        assertFalse(conflict.retryable)
    }

    @Test
    fun retryableFailureIsNotPersisted() = runBlocking {
        val ledger = RoomWorkloadIdempotencyLedger(openDatabase())
        val first = ledger.executeOnce("scope", 1, "retry-key", "fp") {
            WorkloadResult.Failure(WorkloadFailure.TRANSIENT, "temporary", true, 1)
        }
        val second = ledger.executeOnce("scope", 1, "retry-key", "fp") {
            WorkloadResult.Success("recovered", 2)
        }

        assertTrue(first is WorkloadResult.Failure)
        assertEquals(WorkloadResult.Success("recovered", 2), second)
    }

    @Test
    fun terminalFailureMessageSurvivesRestart() = runBlocking {
        val ledger = RoomWorkloadIdempotencyLedger(openDatabase())
        val terminal = WorkloadResult.Failure(
            WorkloadFailure.PERMISSION_DENIED,
            "Access denied by local policy.",
            false,
            17
        )
        val first = ledger.executeOnce("scope", 3, "terminal-key", "fp") { terminal }
        database?.close()
        database = null

        val replay = RoomWorkloadIdempotencyLedger(openDatabase()).executeOnce(
            "scope", 3, "terminal-key", "fp"
        ) {
            fail("Terminal result must replay")
            WorkloadResult.Success("unreachable", 0)
        }

        assertEquals(first, replay)
    }

    @Test
    fun expiredIdempotencyRecordIsReexecutedAndReplaced() = runBlocking {
        val db = openDatabase()
        val dao = db.workloadLedgerDao()
        dao.insert(
            WorkloadLedgerEntity(
                scopeId = "ttl-scope",
                epoch = 1,
                idempotencyKey = "expired-key",
                fingerprint = "fp",
                resultType = "success",
                resultPayload = "stale",
                elapsedMs = 1,
                updatedAtEpochMs = System.currentTimeMillis() - 31L * 24L * 60L * 60L * 1_000L
            )
        )
        val calls = AtomicInteger()
        val replay = RoomWorkloadIdempotencyLedger(db).executeOnce(
            "ttl-scope", 1, "expired-key", "fp"
        ) {
            calls.incrementAndGet()
            WorkloadResult.Success("fresh", 2)
        }
        assertEquals(WorkloadResult.Success("fresh", 2), replay)
        assertEquals(1, calls.get())
    }

    @Test
    fun ledgerPrunesOldestRowsWhenCapacityIsReached() = runBlocking {
        val db = openDatabase()
        val dao = db.workloadLedgerDao()
        val now = System.currentTimeMillis()
        db.withTransaction {
            repeat(10_000) { index ->
                dao.insert(
                    WorkloadLedgerEntity(
                        scopeId = "capacity-scope",
                        epoch = 1,
                        idempotencyKey = "key-$index",
                        fingerprint = "fp",
                        resultType = "success",
                        resultPayload = "cached",
                        elapsedMs = 1,
                        updatedAtEpochMs = now + index
                    )
                )
            }
        }
        RoomWorkloadIdempotencyLedger(db).executeOnce(
            "capacity-scope", 1, "new-key", "fp"
        ) { WorkloadResult.Success("new", 1) }

        assertEquals(9_001, dao.count())
        assertEquals(null, dao.find("capacity-scope", 1, "key-0"))
        assertTrue(dao.find("capacity-scope", 1, "key-9999") != null)
    }

    @Test
    fun redactsCredentialValuesBeforePersistingFailureMessages() = runBlocking {
        val db = openDatabase()
        val message = "client_secret=\"quoted value with spaces\" Bearer live-token-value authorization: Bearer nested-auth-token"
        val first = RoomWorkloadIdempotencyLedger(db).executeOnce(
            "redaction-scope", 1, "redaction-key", "fp"
        ) {
            WorkloadResult.Failure(WorkloadFailure.PERMISSION_DENIED, message, false, 1)
        } as WorkloadResult.Failure

        assertFalse(first.safeMessage.contains("quoted value with spaces"))
        assertFalse(first.safeMessage.contains("live-token-value"))
        assertFalse(first.safeMessage.contains("nested-auth-token"))
        assertTrue(first.safeMessage.contains("[REDACTED]"))
    }

    @Test
    fun redactsLegacyFailureMessageWhenReplayed() = runBlocking {
        val db = openDatabase()
        db.workloadLedgerDao().insert(
            WorkloadLedgerEntity(
                scopeId = "legacy-redaction",
                epoch = 1,
                idempotencyKey = "legacy-key",
                fingerprint = "fp",
                resultType = "failure",
                resultPayload = WorkloadFailure.PERMISSION_DENIED.name,
                safeMessage = "authorization: Bearer legacy-secret",
                elapsedMs = 2,
                updatedAtEpochMs = System.currentTimeMillis()
            )
        )
        val replay = RoomWorkloadIdempotencyLedger(db).executeOnce(
            "legacy-redaction", 1, "legacy-key", "fp"
        ) {
            fail("Persisted terminal result should be replayed")
            WorkloadResult.Success("unreachable", 0)
        } as WorkloadResult.Failure
        assertFalse(replay.safeMessage.contains("legacy-secret"))
        assertTrue(replay.safeMessage.contains("[REDACTED]"))
    }

    @Test
    fun concurrentDuplicateCallsExecuteOperationOnce() = runBlocking {
        val ledger = RoomWorkloadIdempotencyLedger(openDatabase())
        val calls = AtomicInteger()
        val results = (1..16).map {
            async(Dispatchers.IO) {
                ledger.executeOnce("scope", 9, "parallel-key", "fp") {
                    calls.incrementAndGet()
                    WorkloadResult.Success("single-result", 13)
                }
            }
        }.awaitAll()

        assertEquals(1, calls.get())
        assertTrue(results.all { it == results.first() })
    }
}
