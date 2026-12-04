package com.mojealterego.newgpt.data.local

import android.content.Context
import androidx.room.Room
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
            .addMigrations(ChatDatabase.MIGRATION_1_2, ChatDatabase.MIGRATION_2_3)
            .build()
            .also { database = it }

    @After
    fun closeAndDeleteDatabase() {
        database?.close()
        context.deleteDatabase(databaseName)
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
