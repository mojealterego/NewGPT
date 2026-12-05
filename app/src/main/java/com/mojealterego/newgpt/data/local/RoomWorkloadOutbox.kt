package com.mojealterego.newgpt.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.withTransaction
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadEnqueueResult
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadExecutionMode
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadFailure
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadKind
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadOutbox
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadOutboxLease
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Entity(
    tableName = "workload_outbox",
    primaryKeys = ["scopeId", "epoch", "idempotencyKey"],
    indices = [
        Index(value = ["status", "availableAtEpochMs"]),
        Index(value = ["createdAtEpochMs"])
    ]
)
data class WorkloadOutboxEntity(
    val scopeId: String,
    val epoch: Long,
    val idempotencyKey: String,
    val workloadId: String,
    val kind: String,
    val mode: String,
    val payloadBytes: Long,
    val payloadUtf8: String,
    val budgetMs: Long,
    val maxAttempts: Int,
    val fingerprint: String,
    val attemptCount: Int,
    val status: String,
    val availableAtEpochMs: Long,
    val leaseToken: String?,
    val leaseUntilEpochMs: Long,
    val createdAtEpochMs: Long,
    val lastFailure: String?
)

@Dao
interface WorkloadOutboxDao {
    @Query(
        "SELECT * FROM workload_outbox " +
            "WHERE scopeId = :scopeId AND epoch = :epoch AND idempotencyKey = :key LIMIT 1"
    )
    suspend fun find(scopeId: String, epoch: Long, key: String): WorkloadOutboxEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entry: WorkloadOutboxEntity): Long

    @Query("DELETE FROM workload_outbox WHERE createdAtEpochMs < :cutoffEpochMs")
    suspend fun deleteExpired(cutoffEpochMs: Long): Int

    @Query("SELECT COUNT(*) FROM workload_outbox WHERE status = 'QUEUED'")
    suspend fun queuedCount(): Int

    @Query("SELECT COUNT(*) FROM workload_outbox")
    suspend fun totalCount(): Int

    @Query("SELECT COALESCE(SUM(payloadBytes), 0) FROM workload_outbox")
    suspend fun totalPayloadBytes(): Long

    @Query(
        "DELETE FROM workload_outbox WHERE rowid IN " +
            "(SELECT rowid FROM workload_outbox WHERE status = 'DEAD' " +
            "ORDER BY createdAtEpochMs ASC LIMIT :limit)"
    )
    suspend fun deleteOldestDead(limit: Int): Int

    @Query("SELECT COUNT(*) FROM workload_outbox WHERE status = 'DEAD'")
    suspend fun deadCount(): Int

    @Query(
        "UPDATE workload_outbox SET status = 'DEAD', leaseToken = NULL, payloadUtf8 = '', " +
            "payloadBytes = 0, leaseUntilEpochMs = 0, " +
            "lastFailure = 'LEASE_EXPIRED_MAX_ATTEMPTS' " +
            "WHERE status = 'QUEUED' AND attemptCount >= maxAttempts " +
            "AND availableAtEpochMs <= :now AND (leaseToken IS NULL OR leaseUntilEpochMs <= :now)"
    )
    suspend fun deadLetterExhausted(now: Long): Int

    @Query(
        "UPDATE workload_outbox SET status = 'DEAD', leaseToken = NULL, payloadUtf8 = '', " +
            "payloadBytes = 0, leaseUntilEpochMs = 0, " +
            "lastFailure = 'INVALID_PERSISTED_REQUEST' " +
            "WHERE scopeId = :scope AND epoch = :epoch AND idempotencyKey = :key"
    )
    suspend fun deadLetterInvalid(scope: String, epoch: Long, key: String): Int

    @Query(
        "UPDATE workload_outbox SET status = 'DEAD', leaseToken = NULL, payloadUtf8 = '', " +
            "payloadBytes = 0, leaseUntilEpochMs = 0, lastFailure = 'INVALID_STATUS' " +
            "WHERE status NOT IN ('QUEUED', 'DEAD')"
    )
    suspend fun deadLetterUnknownStatuses(): Int

    @Query(
        "SELECT * FROM workload_outbox WHERE status = 'QUEUED' AND attemptCount < maxAttempts " +
            "AND availableAtEpochMs <= :now " +
            "AND (leaseToken IS NULL OR leaseUntilEpochMs <= :now) " +
            "ORDER BY availableAtEpochMs ASC, createdAtEpochMs ASC, idempotencyKey ASC LIMIT 1"
    )
    suspend fun findClaimable(now: Long): WorkloadOutboxEntity?

    @Query(
        "UPDATE workload_outbox SET leaseToken = :token, leaseUntilEpochMs = :until, " +
            "attemptCount = attemptCount + 1 WHERE scopeId = :scope AND epoch = :epoch " +
            "AND idempotencyKey = :key AND status = 'QUEUED' AND availableAtEpochMs <= :now " +
            "AND (leaseToken IS NULL OR leaseUntilEpochMs <= :now)"
    )
    suspend fun claim(scope: String, epoch: Long, key: String, token: String, now: Long, until: Long): Int

    @Query(
        "DELETE FROM workload_outbox WHERE scopeId = :scope AND epoch = :epoch " +
            "AND idempotencyKey = :key AND leaseToken = :token"
    )
    suspend fun complete(scope: String, epoch: Long, key: String, token: String): Int

    @Query(
        "UPDATE workload_outbox SET status = :status, availableAtEpochMs = :retryAt, " +
            "payloadUtf8 = CASE WHEN :status = 'DEAD' THEN '' ELSE payloadUtf8 END, " +
            "payloadBytes = CASE WHEN :status = 'DEAD' THEN 0 ELSE payloadBytes END, " +
            "leaseToken = NULL, leaseUntilEpochMs = 0, lastFailure = :failure " +
            "WHERE scopeId = :scope AND epoch = :epoch AND idempotencyKey = :key " +
            "AND leaseToken = :token"
    )
    suspend fun settleFailure(
        scope: String, epoch: Long, key: String, token: String,
        status: String, retryAt: Long, failure: String
    ): Int

    @Query(
        "UPDATE workload_outbox SET leaseToken = NULL, leaseUntilEpochMs = 0, " +
            "attemptCount = CASE WHEN attemptCount > 0 THEN attemptCount - 1 ELSE 0 END, " +
            "availableAtEpochMs = :now WHERE scopeId = :scope AND epoch = :epoch " +
            "AND idempotencyKey = :key AND leaseToken = :token"
    )
    suspend fun release(scope: String, epoch: Long, key: String, token: String, now: Long): Int
}

@Singleton
class RoomWorkloadOutbox @Inject constructor(
    private val database: ChatDatabase
) : WorkloadOutbox {
    private val mutex = Mutex()

    override suspend fun enqueue(
        request: WorkloadRequest,
        nowEpochMs: Long
    ): WorkloadEnqueueResult = withContext(Dispatchers.IO) {
        request.validate()
        require(nowEpochMs >= 0L) { "Outbox timestamp must be non-negative." }
        if (!request.allowOfflinePersistence) return@withContext WorkloadEnqueueResult.CONSENT_REQUIRED
        mutex.withLock {
            database.withTransaction {
                val dao = database.workloadOutboxDao()
                dao.deleteExpired(nowEpochMs - RETENTION_MILLIS)
                dao.deadLetterExhausted(nowEpochMs)
                dao.deadLetterUnknownStatuses()
                val fingerprint = requestFingerprint(request)
                val existing = dao.find(request.scopeId, request.epoch, request.idempotencyKey)
                if (existing != null) {
                    return@withTransaction when {
                        existing.fingerprint != fingerprint -> WorkloadEnqueueResult.KEY_CONFLICT
                        existing.status == STATUS_DEAD -> WorkloadEnqueueResult.ALREADY_DEAD
                        else -> WorkloadEnqueueResult.ALREADY_QUEUED
                    }
                }
                val payloadBytes = com.mojealterego.newgpt.domain.util.Utf8ByteLength
                    .countUpTo(request.payloadUtf8, WorkloadRequest.MAX_INPUT_BYTES.toLong())
                    ?: throw IllegalArgumentException("Validated workload payload exceeded its byte limit.")
                if (dao.queuedCount() >= MAX_QUEUED_ITEMS) {
                    return@withTransaction WorkloadEnqueueResult.CAPACITY_REACHED
                }
                if (dao.totalCount() >= MAX_TOTAL_ITEMS ||
                    dao.totalPayloadBytes() + payloadBytes > MAX_TOTAL_PAYLOAD_BYTES) {
                    dao.deleteOldestDead(PRUNE_DEAD_BATCH_SIZE)
                    if (dao.totalCount() >= MAX_TOTAL_ITEMS ||
                        dao.totalPayloadBytes() + payloadBytes > MAX_TOTAL_PAYLOAD_BYTES) {
                        return@withTransaction WorkloadEnqueueResult.CAPACITY_REACHED
                    }
                }
                val inserted = dao.insertIgnore(
                    WorkloadOutboxEntity(
                        scopeId = request.scopeId,
                        epoch = request.epoch,
                        idempotencyKey = request.idempotencyKey,
                        workloadId = request.workloadId,
                        kind = request.kind.name,
                        mode = request.mode.name,
                        payloadBytes = payloadBytes,
                        payloadUtf8 = request.payloadUtf8,
                        budgetMs = request.budgetMs,
                        maxAttempts = request.maxAttempts,
                        fingerprint = fingerprint,
                        attemptCount = 0,
                        status = STATUS_QUEUED,
                        availableAtEpochMs = nowEpochMs,
                        leaseToken = null,
                        leaseUntilEpochMs = 0L,
                        createdAtEpochMs = nowEpochMs,
                        lastFailure = null
                    )
                )
                if (inserted != -1L) WorkloadEnqueueResult.ENQUEUED
                else {
                    val raced = dao.find(request.scopeId, request.epoch, request.idempotencyKey)
                    raced?.let {
                        when {
                            it.fingerprint != fingerprint -> WorkloadEnqueueResult.KEY_CONFLICT
                            it.status == STATUS_DEAD -> WorkloadEnqueueResult.ALREADY_DEAD
                            else -> WorkloadEnqueueResult.ALREADY_QUEUED
                        }
                    } ?: WorkloadEnqueueResult.KEY_CONFLICT
                }
            }
        }
    }

    override suspend fun claimNext(
        nowEpochMs: Long,
        leaseDurationMs: Long
    ): WorkloadOutboxLease? = withContext(Dispatchers.IO) {
        require(nowEpochMs >= 0L) { "Outbox timestamp must be non-negative." }
        require(leaseDurationMs in MIN_LEASE_MILLIS..MAX_LEASE_MILLIS) {
            "Outbox lease duration is invalid."
        }
        require(nowEpochMs <= Long.MAX_VALUE - leaseDurationMs) { "Outbox lease timestamp overflows." }
        mutex.withLock {
            database.withTransaction {
                val dao = database.workloadOutboxDao()
                dao.deadLetterExhausted(nowEpochMs)
                dao.deadLetterUnknownStatuses()
                while (true) {
                    val candidate = dao.findClaimable(nowEpochMs) ?: return@withTransaction null
                    val validatedRequest = try {
                        candidate.toRequest()
                    } catch (_: Exception) {
                        dao.deadLetterInvalid(candidate.scopeId, candidate.epoch, candidate.idempotencyKey)
                        continue
                    }
                    val effectiveLeaseMillis = maxOf(
                        leaseDurationMs, validatedRequest.budgetMs + LEASE_SAFETY_MILLIS
                    )
                    require(effectiveLeaseMillis <= MAX_LEASE_MILLIS) {
                        "Outbox lease cannot cover the workload execution budget."
                    }
                    require(nowEpochMs <= Long.MAX_VALUE - effectiveLeaseMillis) {
                        "Outbox lease timestamp overflows."
                    }
                    val token = UUID.randomUUID().toString()
                    val until = nowEpochMs + effectiveLeaseMillis
                    if (dao.claim(
                            candidate.scopeId, candidate.epoch, candidate.idempotencyKey,
                            token, nowEpochMs, until
                        ) != 1) return@withTransaction null
                    val claimed = dao.find(candidate.scopeId, candidate.epoch, candidate.idempotencyKey)
                        ?: return@withTransaction null
                    return@withTransaction WorkloadOutboxLease(
                        claimed.toRequest(), token, claimed.attemptCount, claimed.leaseUntilEpochMs
                    )
                }
                return@withTransaction null
            }
        }
    }

    override suspend fun complete(lease: WorkloadOutboxLease): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            database.withTransaction {
                database.workloadOutboxDao().complete(
                    lease.request.scopeId, lease.request.epoch,
                    lease.request.idempotencyKey, lease.leaseToken
                ) == 1
            }
        }
    }

    override suspend fun fail(
        lease: WorkloadOutboxLease,
        failure: WorkloadFailure,
        retryable: Boolean,
        retryAtEpochMs: Long
    ): Boolean = withContext(Dispatchers.IO) {
        require(retryAtEpochMs >= 0L) { "Retry timestamp must be non-negative." }
        mutex.withLock {
            database.withTransaction {
                val mayRetry = retryable && failure != WorkloadFailure.CANCELLED &&
                    failure != WorkloadFailure.INVALID_INPUT &&
                    failure != WorkloadFailure.PERMISSION_DENIED
                val terminal = !mayRetry || lease.attempt >= lease.request.maxAttempts
                database.workloadOutboxDao().settleFailure(
                    lease.request.scopeId, lease.request.epoch, lease.request.idempotencyKey,
                    lease.leaseToken,
                    if (terminal) STATUS_DEAD else STATUS_QUEUED,
                    retryAtEpochMs,
                    failure.name
                ) == 1
            }
        }
    }

    override suspend fun release(lease: WorkloadOutboxLease, nowEpochMs: Long): Boolean =
        withContext(Dispatchers.IO) {
            require(nowEpochMs >= 0L) { "Outbox timestamp must be non-negative." }
            mutex.withLock {
                database.withTransaction {
                    database.workloadOutboxDao().release(
                        lease.request.scopeId, lease.request.epoch,
                        lease.request.idempotencyKey, lease.leaseToken, nowEpochMs
                    ) == 1
                }
            }
        }

    override suspend fun queuedCount(): Int = withContext(Dispatchers.IO) {
        database.workloadOutboxDao().queuedCount()
    }

    override suspend fun deadCount(): Int = withContext(Dispatchers.IO) {
        database.workloadOutboxDao().deadCount()
    }

    private fun WorkloadOutboxEntity.toRequest(): WorkloadRequest {
        val request = WorkloadRequest(
            workloadId = workloadId,
            idempotencyKey = idempotencyKey,
            kind = WorkloadKind.valueOf(kind),
            scopeId = scopeId,
            epoch = epoch,
            mode = WorkloadExecutionMode.valueOf(mode),
            payloadUtf8 = payloadUtf8,
            budgetMs = budgetMs,
            maxAttempts = maxAttempts
        )
        request.validate()
        val actualBytes = com.mojealterego.newgpt.domain.util.Utf8ByteLength
            .countUpTo(payloadUtf8, WorkloadRequest.MAX_INPUT_BYTES.toLong())
            ?: throw IllegalArgumentException("Persisted outbox payload is malformed.")
        require(payloadBytes == actualBytes) { "Persisted outbox payload byte count is inconsistent." }
        require(fingerprint == requestFingerprint(request)) { "Persisted outbox request fingerprint is inconsistent." }
        return request
    }

    private fun requestFingerprint(request: WorkloadRequest): String {
        val fields = listOf(
            request.workloadId, request.idempotencyKey, request.kind.name,
            request.scopeId, request.epoch.toString(), request.mode.name,
            request.payloadUtf8, request.budgetMs.toString(), request.maxAttempts.toString()
        )
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        fields.forEach { field ->
            val bytes = field.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes.size).array())
            digest.update(bytes)
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    companion object {
        const val MAX_QUEUED_ITEMS = 5_000
        private const val MAX_TOTAL_ITEMS = 10_000
        private const val MAX_TOTAL_PAYLOAD_BYTES = 64L * 1024L * 1024L
        private const val PRUNE_DEAD_BATCH_SIZE = 1_000
        private const val RETENTION_MILLIS = 30L * 24L * 60L * 60L * 1_000L
        private const val MIN_LEASE_MILLIS = 1_000L
        private const val MAX_LEASE_MILLIS = 300_000L
        private const val LEASE_SAFETY_MILLIS = 30_000L
        private const val STATUS_QUEUED = "QUEUED"
        private const val STATUS_DEAD = "DEAD"
    }
}
