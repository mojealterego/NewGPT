package com.mojealterego.newgpt.data.local

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadEnqueueResult
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadExecutionMode
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadFailure
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadKind
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadOutboxReplayer
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadRequest
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadResult
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class RoomWorkloadOutboxTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val databaseName = "workload-outbox-test-${UUID.randomUUID()}.db"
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

    private fun request(key: String = "outbox-key", payload: String = "payload", attempts: Int = 2) =
        WorkloadRequest(
            workloadId = "workload-1",
            idempotencyKey = key,
            kind = WorkloadKind.HYPERRAG_INDEX,
            scopeId = "offline-scope",
            epoch = 1,
            mode = WorkloadExecutionMode.STATELESS,
            payloadUtf8 = payload,
            budgetMs = 1_000,
            maxAttempts = attempts,
            allowOfflinePersistence = true
        )

    @After
    fun closeAndDeleteDatabase() {
        database?.close()
        context.deleteDatabase(databaseName)
    }

    @Test
    fun durableOutboxRejectsPayloadWithoutExplicitConsent() = runBlocking {
        val outbox = RoomWorkloadOutbox(openDatabase())
        assertEquals(
            WorkloadEnqueueResult.CONSENT_REQUIRED,
            outbox.enqueue(request().copy(allowOfflinePersistence = false), 900L)
        )
        assertEquals(0, outbox.queuedCount())
    }

    @Test
    fun enqueueIsIdempotentAndRejectsChangedFingerprint() = runBlocking {
        val db = openDatabase()
        val outbox = RoomWorkloadOutbox(db)
        assertEquals(WorkloadEnqueueResult.ENQUEUED, outbox.enqueue(request(), 1_000))
        assertEquals(7L, db.workloadOutboxDao().find("offline-scope", 1, "outbox-key")?.payloadBytes)
        assertEquals(WorkloadEnqueueResult.ALREADY_QUEUED, outbox.enqueue(request(), 1_001))
        assertEquals(
            WorkloadEnqueueResult.KEY_CONFLICT,
            outbox.enqueue(request(payload = "changed"), 1_002)
        )
        assertEquals(1, outbox.queuedCount())
    }

    @Test
    fun idempotencyFingerprintIncludesPayloadControlBytesExactly() = runBlocking {
        val outbox = RoomWorkloadOutbox(openDatabase())
        assertEquals(
            WorkloadEnqueueResult.ENQUEUED,
            outbox.enqueue(request(payload = "prefix\u0000suffix"), 2_000)
        )
        assertEquals(
            WorkloadEnqueueResult.KEY_CONFLICT,
            outbox.enqueue(request(payload = "prefix-suffix"), 2_001)
        )
    }

    @Test
    fun rejectsEnqueueAtQueueCapacityWithoutEvictingPendingWork() = runBlocking {
        val db = openDatabase()
        val dao = db.workloadOutboxDao()
        val now = 15_000L
        db.withTransaction {
            repeat(RoomWorkloadOutbox.MAX_QUEUED_ITEMS) { index ->
                dao.insertIgnore(
                    WorkloadOutboxEntity(
                        scopeId = "capacity-scope",
                        epoch = 1,
                        idempotencyKey = "pending-$index",
                        workloadId = "workload-1",
                        kind = WorkloadKind.HYPERRAG_INDEX.name,
                        mode = WorkloadExecutionMode.STATELESS.name,
                        payloadBytes = 1,
                        payloadUtf8 = "x",
                        budgetMs = 1_000,
                        maxAttempts = 2,
                        fingerprint = "seed-$index",
                        attemptCount = 0,
                        status = "QUEUED",
                        availableAtEpochMs = now,
                        leaseToken = null,
                        leaseUntilEpochMs = 0,
                        createdAtEpochMs = now,
                        lastFailure = null
                    )
                )
            }
        }
        val result = RoomWorkloadOutbox(db).enqueue(request(key = "overflow-key"), now)
        assertEquals(WorkloadEnqueueResult.CAPACITY_REACHED, result)
        assertEquals(RoomWorkloadOutbox.MAX_QUEUED_ITEMS, dao.queuedCount())
    }

    @Test
    fun concurrentDuplicateEnqueuesCreateExactlyOneQueueRecord() = runBlocking {
        val outbox = RoomWorkloadOutbox(openDatabase())
        val outcomes = coroutineScope {
            (0 until 24).map {
                async(Dispatchers.IO) { outbox.enqueue(request(), 7_000) }
            }.map { it.await() }
        }
        assertEquals(1, outcomes.count { it == WorkloadEnqueueResult.ENQUEUED })
        assertEquals(23, outcomes.count { it == WorkloadEnqueueResult.ALREADY_QUEUED })
        assertEquals(1, outbox.queuedCount())
    }

    @Test
    fun queuedRequestAndFingerprintSurviveDatabaseRestart() = runBlocking {
        val firstDatabase = openDatabase()
        val firstOutbox = RoomWorkloadOutbox(firstDatabase)
        assertEquals(WorkloadEnqueueResult.ENQUEUED, firstOutbox.enqueue(request(), 4_000))
        firstDatabase.close()
        database = null

        val reopened = RoomWorkloadOutbox(openDatabase())
        assertEquals(WorkloadEnqueueResult.ALREADY_QUEUED, reopened.enqueue(request(), 4_001))
        val lease = reopened.claimNext(4_001, 5_000)
        assertNotNull(lease)
        assertEquals("payload", lease!!.request.payloadUtf8)
    }

    @Test
    fun malformedPersistedQueueItemIsDeadLetteredWithoutBlockingNextWork() = runBlocking {
        val db = openDatabase()
        db.workloadOutboxDao().insertIgnore(
            WorkloadOutboxEntity(
                scopeId = "offline-scope",
                epoch = 1,
                idempotencyKey = "corrupt-key",
                workloadId = "workload-1",
                kind = "NOT_A_WORKLOAD_KIND",
                mode = WorkloadExecutionMode.STATELESS.name,
                payloadBytes = 1,
                payloadUtf8 = "x",
                budgetMs = 1_000,
                maxAttempts = 2,
                fingerprint = "invalid-fingerprint",
                attemptCount = 0,
                status = "QUEUED",
                availableAtEpochMs = 2_000,
                leaseToken = null,
                leaseUntilEpochMs = 0,
                createdAtEpochMs = 1_000,
                lastFailure = null
            )
        )
        db.workloadOutboxDao().insertIgnore(
            WorkloadOutboxEntity(
                scopeId = "offline-scope",
                epoch = 1,
                idempotencyKey = "unknown-state",
                workloadId = "workload-1",
                kind = WorkloadKind.HYPERRAG_INDEX.name,
                mode = WorkloadExecutionMode.STATELESS.name,
                payloadBytes = 1,
                payloadUtf8 = "x",
                budgetMs = 1_000,
                maxAttempts = 2,
                fingerprint = "unknown-state-fingerprint",
                attemptCount = 0,
                status = "CORRUPTED_STATUS",
                availableAtEpochMs = 2_000,
                leaseToken = null,
                leaseUntilEpochMs = 0,
                createdAtEpochMs = 500,
                lastFailure = null
            )
        )
        val outbox = RoomWorkloadOutbox(db)
        outbox.enqueue(request(key = "valid-key"), 2_000)

        val lease = outbox.claimNext(2_000, 1_000)
        assertNotNull(lease)
        assertEquals("valid-key", lease!!.request.idempotencyKey)
        assertEquals(2, outbox.deadCount())
        val invalidState = db.workloadOutboxDao().find("offline-scope", 1, "unknown-state")
        assertEquals("", invalidState?.payloadUtf8)
        assertEquals(0L, invalidState?.payloadBytes)
        val dead = db.workloadOutboxDao().find("offline-scope", 1, "corrupt-key")
        assertEquals("", dead?.payloadUtf8)
        assertEquals(0L, dead?.payloadBytes)
    }

    @Test
    fun leasesPreventConcurrentClaimsAndExpiredLeaseCanBeRecovered() = runBlocking {
        val outbox = RoomWorkloadOutbox(openDatabase())
        outbox.enqueue(request(), 10_000)
        val first = requireNotNull(outbox.claimNext(10_000, 1_000))
        assertNull(outbox.claimNext(10_500, 1_000))

        val recovered = requireNotNull(outbox.claimNext(first.leaseUntilEpochMs, 1_000))
        assertTrue(recovered.attempt > first.attempt)
        assertFalse(outbox.complete(first))
        assertTrue(outbox.complete(recovered))
        assertEquals(0, outbox.queuedCount())
    }

    @Test
    fun expiredLeaseAtAttemptLimitMovesToDeadLetterWithoutAnotherExecution() = runBlocking {
        val outbox = RoomWorkloadOutbox(openDatabase())
        outbox.enqueue(request(attempts = 1), 1_000)
        val first = requireNotNull(outbox.claimNext(1_000, 1_000))
        assertNull(outbox.claimNext(first.leaseUntilEpochMs - 1, 1_000))
        assertNull(outbox.claimNext(first.leaseUntilEpochMs, 1_000))
        assertEquals(0, outbox.queuedCount())
        assertEquals(1, outbox.deadCount())
        assertEquals(
            WorkloadEnqueueResult.ALREADY_DEAD,
            outbox.enqueue(request(attempts = 1), first.leaseUntilEpochMs)
        )
    }

    @Test
    fun replayCancellationReleasesLeaseAndRestoresAttemptBudget() = runBlocking {
        val outbox = RoomWorkloadOutbox(openDatabase())
        outbox.enqueue(request(), 5_000)
        val started = CompletableDeferred<Unit>()
        val replayer = WorkloadOutboxReplayer(outbox) { _, cancellation ->
            started.complete(Unit)
            while (!cancellation.isCancellationRequested()) delay(5)
            cancellation.throwIfCancelled()
            WorkloadResult.Success("unreachable", 0)
        }
        val replayJob = launch { replayer.replayBatch(maxItems = 1, clock = { 5_000 }) }
        started.await()
        replayJob.cancelAndJoin()

        assertEquals(1, outbox.queuedCount())
        val persisted = requireNotNull(
            database!!.workloadOutboxDao().find("offline-scope", 1, "outbox-key")
        )
        assertEquals(0, persisted.attemptCount)
        assertNull(persisted.leaseToken)
    }

    @Test
    fun replayCompletesSuccessfulWorkAndPersistsRetryUntilDeadLetter() = runBlocking {
        val db = openDatabase()
        val outbox = RoomWorkloadOutbox(db)
        val successCalls = AtomicInteger()
        outbox.enqueue(request(key = "success-key"), 10_000)
        val successReplayer = WorkloadOutboxReplayer(outbox) { _, _ ->
            successCalls.incrementAndGet()
            WorkloadResult.Success("indexed", 7)
        }
        val completed = successReplayer.replayBatch(maxItems = 4, clock = { 10_000 })
        assertEquals(1, completed.completed)
        assertEquals(1, successCalls.get())
        assertEquals(0, outbox.queuedCount())

        outbox.enqueue(request(key = "retry-key", attempts = 2), 20_000)
        val retryReplayer = WorkloadOutboxReplayer(outbox) { _, _ ->
            WorkloadResult.Failure(WorkloadFailure.TRANSIENT, "offline", true, 1)
        }
        val first = retryReplayer.replayBatch(maxItems = 1, clock = { 20_000 })
        assertEquals(1, first.deferred)
        assertEquals(1, outbox.queuedCount())
        val second = retryReplayer.replayBatch(maxItems = 1, clock = { 21_000 })
        assertEquals(1, second.dead)
        assertEquals(0, outbox.queuedCount())
        assertEquals(1, outbox.deadCount())
    }

    @Test
    fun cancellationReleasesLeaseForImmediateRecovery() = runBlocking {
        val outbox = RoomWorkloadOutbox(openDatabase())
        outbox.enqueue(request(), 5_000)
        val lease = outbox.claimNext(5_000, 30_000)!!
        assertTrue(outbox.release(lease, 5_001))
        val next = outbox.claimNext(5_001, 30_000)
        assertNotNull(next)
        assertEquals(lease.attempt, next!!.attempt)
    }
}
