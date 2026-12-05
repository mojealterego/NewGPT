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

    @Query("SELECT COUNT(*) FROM workload_idempotency")
    suspend fun count(): Int

    @Query(
        "DELETE FROM workload_idempotency WHERE rowid IN " +
            "(SELECT rowid FROM workload_idempotency ORDER BY updatedAtEpochMs ASC LIMIT :limit)"
    )
    suspend fun deleteOldest(limit: Int): Int
}

/**
 * Room-backed idempotency ledger. A single process mutex serializes calls before
 * they enter Room; Room's transaction provides atomic persistence across process
 * restarts and concurrent database callers. Only successful or terminal results
 * are retained; retryable failures never poison a key. Entries expire after 30 days
 * and the table is pruned in deterministic 1k-row batches at its 10k high-water mark;
 * after expiry/eviction the caller must not reuse an old operation key.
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
    companion object {
        private const val RETENTION_MILLIS = 30L * 24L * 60L * 60L * 1_000L
        private const val MAX_ENTRIES = 10_000
        private const val PRUNE_BATCH_SIZE = 1_000
        private val LEDGER_KEY_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
    }

    override suspend fun executeOnce(
        scopeId: String,
        epoch: Long,
        idempotencyKey: String,
        fingerprint: String,
        operation: suspend () -> WorkloadResult
    ): WorkloadResult {
        require(scopeId.matches(LEDGER_KEY_PATTERN)) { "Invalid idempotency scope." }
        require(idempotencyKey.matches(LEDGER_KEY_PATTERN)) { "Invalid idempotency key." }
        require(fingerprint.length in 1..128) { "Invalid idempotency fingerprint." }
        require(epoch >= 0L) { "Invalid idempotency epoch." }
        return mutex.withLock {
            database.withTransaction {
                val dao = database.workloadLedgerDao()
                val now = System.currentTimeMillis()
                dao.deleteOlderThan(now - RETENTION_MILLIS)
                if (dao.count() >= MAX_ENTRIES) {
                    dao.deleteOldest(PRUNE_BATCH_SIZE)
                }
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

                val result = operation().let { outcome ->
                    if (outcome is WorkloadResult.Failure) {
                        outcome.copy(safeMessage = redactPersistedMessage(outcome.safeMessage))
                    } else outcome
                }
                if (result.shouldPersist()) {
                    dao.insert(result.toEntity(scopeId, epoch, idempotencyKey, fingerprint))
                }
                result
            }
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
            redactPersistedMessage(safeMessage),
            false,
            elapsedMs
        )
        else -> throw IllegalStateException("Unknown persisted workload result type.")
    }

    private fun redactPersistedMessage(value: String): String {
        val credentialPattern = Regex(
            """(?i)\b(client[_-]?secret|refresh[_-]?token|id[_-]?token|api[_-]?key|access[_-]?token|password|credential|authorization|secret|token)\b(\s*[:=]\s*)(?:Bearer\s+[^\s,;]+|"[^"]*"|'[^']*'|[^\s,;]+)"""
        )
        val withFieldsRedacted = credentialPattern.replace(value) { match ->
            match.groupValues[1] + match.groupValues[2] + "[REDACTED]"
        }
        return Regex("""(?i)\bBearer\s+[^\s,;]+""")
            .replace(withFieldsRedacted, "Bearer [REDACTED]")
            .take(256)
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
            redactPersistedMessage(safeMessage), elapsedMs, System.currentTimeMillis()
        )
    }
}
