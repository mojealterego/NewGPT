package com.mojealterego.newgpt.data.local

import androidx.room.Dao
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.Index
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.withTransaction
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadFailure
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadIdempotencyLedger
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadResult
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Entity(
    tableName = "workload_idempotency",
    primaryKeys = ["scopeId", "epoch", "idempotencyKey"],
    indices = [Index(value = ["updatedAtEpochMs"])]
)
data class WorkloadLedgerEntity(
    val scopeId: String,
    val epoch: Long,
    val idempotencyKey: String,
    val fingerprint: String,
    val resultType: String,
    val resultPayload: String,
    @ColumnInfo(defaultValue = "'Previously completed workload.'")
    val safeMessage: String = "Previously completed workload.",
    val elapsedMs: Long,
    val updatedAtEpochMs: Long
)

@Dao
interface WorkloadLedgerDao {
    @Query(
        "SELECT * FROM workload_idempotency " +
            "WHERE scopeId = :scopeId AND epoch = :epoch AND idempotencyKey = :key LIMIT 1"
    )
    suspend fun find(scopeId: String, epoch: Long, key: String): WorkloadLedgerEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entry: WorkloadLedgerEntity)

    @Query("DELETE FROM workload_idempotency WHERE updatedAtEpochMs < :cutoffEpochMs")
    suspend fun deleteOlderThan(cutoffEpochMs: Long): Int
}

/**
 * Room-backed idempotency ledger. A single process mutex serializes calls before
 * they enter Room; Room's transaction provides atomic persistence across process
 * restarts and concurrent database callers. Only successful or terminal results
 * are retained; retryable failures never poison a key.
 *
 * The operation executes inside the DB transaction so a crash before commit
 * rolls back the result record. Side effects in an external provider still need
 * their own idempotency key: no local database can atomically commit a remote
 * side effect and this ledger together.
 */
@Singleton
class RoomWorkloadIdempotencyLedger @Inject constructor(
    private val database: ChatDatabase
) : WorkloadIdempotencyLedger {
    private val mutex = Mutex()

    override suspend fun executeOnce(
        scopeId: String,
        epoch: Long,
        idempotencyKey: String,
        fingerprint: String,
        operation: suspend () -> WorkloadResult
    ): WorkloadResult = mutex.withLock {
        database.withTransaction {
            val dao = database.workloadLedgerDao()
            val existing = dao.find(scopeId, epoch, idempotencyKey)
            if (existing != null) {
                if (existing.fingerprint != fingerprint) {
                    return@withTransaction WorkloadResult.Failure(
                        WorkloadFailure.CONFLICT,
                        "Idempotency key conflict.",
                        false,
                        0L
                    )
                }
                return@withTransaction existing.toResult()
            }

            val result = operation()
            if (result.shouldPersist()) {
                dao.insert(result.toEntity(scopeId, epoch, idempotencyKey, fingerprint))
            }
            result
        }
    }

    private fun WorkloadResult.shouldPersist(): Boolean = when (this) {
        is WorkloadResult.Success -> true
        is WorkloadResult.Failure -> !retryable
    }

    private fun WorkloadLedgerEntity.toResult(): WorkloadResult = when (resultType) {
        "success" -> WorkloadResult.Success(resultPayload, elapsedMs)
        "failure" -> WorkloadResult.Failure(
            WorkloadFailure.valueOf(resultPayload),
            safeMessage,
            false,
            elapsedMs
        )
        else -> throw IllegalStateException("Unknown persisted workload result type.")
    }

    private fun WorkloadResult.toEntity(
        scopeId: String,
        epoch: Long,
        key: String,
        fingerprint: String
    ): WorkloadLedgerEntity = when (this) {
        is WorkloadResult.Success -> WorkloadLedgerEntity(
            scopeId, epoch, key, fingerprint, "success", outputUtf8,
            "Workload completed.", elapsedMs, System.currentTimeMillis()
        )
        is WorkloadResult.Failure -> WorkloadLedgerEntity(
            scopeId, epoch, key, fingerprint, "failure", reason.name,
            safeMessage, elapsedMs, System.currentTimeMillis()
        )
    }
}
