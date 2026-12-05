package com.mojealterego.newgpt.data.local

import android.content.Context
import android.util.AtomicFile
import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class EvolutionProposal(
    val id: String,
    val title: String,
    val rationale: String,
    val change: String,
    val evidence: String = "",
    val status: String = "PROPOSED",
    val score: Float? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Serializable
data class EvolutionState(
    val dgmEnabled: Boolean = false,
    val rsiEnabled: Boolean = false,
    val humanApprovalRequired: Boolean = true,
    val sandboxOnly: Boolean = true,
    val proposals: List<EvolutionProposal> = emptyList()
)

@Singleton
class EvolutionLabStore @Inject constructor(@ApplicationContext context: Context) {
    private val file = File(context.filesDir, "evolution/evolution.json")
    private val atomicFile = AtomicFile(file)
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    private fun load(): EvolutionState {
        val backup = File(file.path + ".bak")
        if (!file.exists() && !backup.exists()) return EvolutionState()
        return try {
            val bytes = atomicFile.openRead().use { input ->
                val output = ByteArrayOutputStream(minOf(file.length(), MAX_FILE_BYTES.toLong()).toInt())
                val buffer = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_FILE_BYTES) {
                        throw MemoryPersistenceException("Evolution state exceeds the safe read limit; source preserved.")
                    }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            val decoded = json.decodeFromString<EvolutionState>(String(bytes, Charsets.UTF_8))
            decoded.copy(proposals = decoded.proposals.asReversed().asSequence()
                .filter { it.id.matches(ID_PATTERN) }
                .distinctBy { it.id }
                .take(MAX_PROPOSALS)
                .toList()
                .asReversed()
                .map(::sanitizeProposal))
        } catch (failure: MemoryPersistenceException) {
            throw failure
        } catch (failure: Exception) {
            throw MemoryPersistenceException("Evolution state is unreadable; source file preserved.", failure)
        }
    }

    private fun sanitizeProposal(proposal: EvolutionProposal): EvolutionProposal =
        proposal.copy(
            title = Utf8ByteLength.truncateToCodePoints(proposal.title, MAX_TITLE_CHARS),
            rationale = Utf8ByteLength.truncateToCodePoints(proposal.rationale, MAX_RATIONALE_CHARS),
            change = Utf8ByteLength.truncateToCodePoints(proposal.change, MAX_CHANGE_CHARS),
            evidence = Utf8ByteLength.truncateToCodePoints(proposal.evidence, MAX_EVIDENCE_CHARS),
            status = proposal.status.takeIf { it in VALID_STATUSES } ?: "REJECTED",
            score = proposal.score?.takeIf { it.isFinite() }?.coerceIn(0f, 1f),
            createdAt = proposal.createdAt.coerceAtLeast(0L)
        )

    private fun save(state: EvolutionState) {
        file.parentFile?.mkdirs()
        val bounded = state.copy(proposals = state.proposals.takeLast(MAX_PROPOSALS).map(::sanitizeProposal))
        val bytes = json.encodeToString(bounded).toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FILE_BYTES) {
            throw MemoryPersistenceException("Evolution state exceeds the safe write limit; source preserved.")
        }
        val output = atomicFile.startWrite()
        try {
            output.write(bytes)
            atomicFile.finishWrite(output)
        } catch (failure: Exception) {
            atomicFile.failWrite(output)
            throw MemoryPersistenceException("Evolution state could not be atomically saved.", failure)
        } catch (failure: Error) {
            atomicFile.failWrite(output)
            throw failure
        }
    }

    suspend fun state(): EvolutionState = withContext(Dispatchers.IO) {
        mutex.withLock { load() }
    }

    suspend fun updateFlags(dgm: Boolean, rsi: Boolean, approval: Boolean, sandbox: Boolean) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                save(load().copy(
                    dgmEnabled = dgm,
                    rsiEnabled = rsi,
                    humanApprovalRequired = approval,
                    sandboxOnly = sandbox
                ))
            }
        }

    suspend fun propose(title: String, rationale: String, change: String): EvolutionProposal =
        withContext(Dispatchers.IO) {
            require(title.isNotBlank()) { "Proposal title is required." }
            require(rationale.isNotBlank()) { "Proposal rationale is required." }
            require(change.isNotBlank()) { "Proposal change is required." }
            val proposal = sanitizeProposal(EvolutionProposal(
                id = UUID.randomUUID().toString(),
                title = title,
                rationale = rationale,
                change = change
            ))
            mutex.withLock {
                val current = load()
                save(current.copy(proposals = (current.proposals + proposal).takeLast(MAX_PROPOSALS)))
            }
            proposal
        }

    suspend fun evaluate(id: String, score: Float, keep: Boolean): Unit = withContext(Dispatchers.IO) {
        require(id.matches(ID_PATTERN)) { "Proposal ID is invalid." }
        require(score.isFinite()) { "Proposal score must be finite." }
        mutex.withLock {
            val current = load()
            save(current.copy(proposals = current.proposals.map { proposal ->
                if (proposal.id == id) proposal.copy(
                    score = score.coerceIn(0f, 1f),
                    status = if (keep) "KEPT" else "REJECTED"
                ) else proposal
            }))
        }
    }

    companion object {
        const val MAX_PROPOSALS = 100
        const val MAX_FILE_BYTES = 4 * 1024 * 1024
        const val MAX_TITLE_CHARS = 256
        const val MAX_RATIONALE_CHARS = 4_096
        const val MAX_CHANGE_CHARS = 16_384
        const val MAX_EVIDENCE_CHARS = 8_192
        private val ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
        private val VALID_STATUSES = setOf("PROPOSED", "EVALUATED", "KEPT", "REJECTED")
    }
}
