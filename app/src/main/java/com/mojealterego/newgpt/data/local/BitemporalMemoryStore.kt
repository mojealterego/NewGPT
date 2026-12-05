package com.mojealterego.newgpt.data.local

import android.content.Context
import android.util.AtomicFile
import com.mojealterego.newgpt.domain.cognitive.BitemporalInterval
import com.mojealterego.newgpt.domain.cognitive.CognitiveMemoryItem
import com.mojealterego.newgpt.domain.cognitive.MemoryKind
import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

class MemoryPersistenceException(message: String, cause: Throwable? = null) :
    IOException(message, cause)

@Singleton
class BitemporalMemoryStore @Inject constructor(
    @ApplicationContext context: Context
) {
    private val file = File(context.filesDir, "cognitive/memory_v2.json")
    private val atomicFile = AtomicFile(file)
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    suspend fun remember(
        content: String,
        kind: MemoryKind,
        source: String,
        validAt: Long? = null,
        confidence: Float = 0.5f,
        importance: Float = 0.5f,
        provenance: List<String> = emptyList(),
        idempotencyKey: String? = null
    ): CognitiveMemoryItem = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(validAt == null || validAt >= 0L) { "validAt must be non-negative." }
            val now = System.currentTimeMillis()
            val effectiveValidAt = validAt ?: now
            val clean = Utf8ByteLength.truncateToCodePoints(content, MAX_CONTENT_CHARS).trim()
            require(clean.isNotBlank()) { "Memory content must not be blank." }
            val cleanSource = Utf8ByteLength.truncateToCodePoints(source, MAX_SOURCE_CHARS).trim()
            val cleanConfidence = confidence.safeUnitInterval()
            val cleanImportance = importance.safeUnitInterval()
            val cleanProvenance = provenance.take(MAX_PROVENANCE_ITEMS).map { Utf8ByteLength.truncateToCodePoints(it, MAX_PROVENANCE_CHARS) }
            val operationKey = idempotencyKey?.let { rawKey ->
                require(rawKey.isNotBlank() && rawKey.length <= MAX_IDEMPOTENCY_KEY_CHARS &&
                    Utf8ByteLength.countUpTo(rawKey, MAX_IDEMPOTENCY_KEY_CHARS.toLong()) != null) {
                    "Memory idempotency key is invalid."
                }
                sha256(rawKey)
            }
            val existing = load()
            if (operationKey != null) {
                val previous = existing.firstOrNull { it.operationKey == operationKey }
                if (previous != null) {
                    require(
                        previous.kind == kind &&
                            previous.content == clean &&
                            previous.source == cleanSource &&
                            (validAt == null || previous.interval.validFrom == validAt) &&
                            previous.confidence == cleanConfidence &&
                            previous.importance == cleanImportance &&
                            previous.provenance == cleanProvenance
                    ) { "Memory idempotency key was reused with different input." }
                    return@withLock previous
                }
            }
            val item = CognitiveMemoryItem(
                id = UUID.randomUUID().toString(),
                kind = kind,
                content = clean,
                source = cleanSource,
                confidence = cleanConfidence,
                interval = BitemporalInterval(validFrom = effectiveValidAt, recordedFrom = now),
                concepts = extractConcepts(clean),
                provenance = cleanProvenance,
                importance = cleanImportance,
                operationKey = operationKey
            )
            save((existing + item).takeLast(MAX_ITEMS))
            item
        }
    }

    private fun sha256(value: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    suspend fun query(
        query: String,
        atValidTime: Long? = null,
        atRecordedTime: Long? = null,
        limit: Int = 12
    ): List<CognitiveMemoryItem> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cleanQuery = Utf8ByteLength.truncateToCodePoints(query, MAX_QUERY_CHARS)
            val terms = extractConcepts(cleanQuery).toSet()
            val validAt = atValidTime ?: Long.MAX_VALUE
            val recordedAt = atRecordedTime ?: Long.MAX_VALUE

            load().asSequence()
                .filter { item ->
                    item.interval.validFrom <= validAt &&
                        (item.interval.validTo == null || validAt < item.interval.validTo!!) &&
                        item.interval.recordedFrom <= recordedAt &&
                        (item.interval.recordedTo == null || recordedAt < item.interval.recordedTo!!)
                }
                .map { item ->
                    val overlap = terms.count { term -> term in item.concepts }
                    val lexical = if (cleanQuery.isNotBlank() && item.content.contains(cleanQuery, ignoreCase = true)) 3 else 0
                    item to (overlap * 2 + lexical + item.importance)
                }
                .filter { it.second > 0 }
                .sortedByDescending { it.second }
                .take(limit.coerceIn(1, 50))
                .map { it.first }
                .toList()
        }
    }

    suspend fun pointInTime(at: Long): List<CognitiveMemoryItem> = withContext(Dispatchers.IO) {
        mutex.withLock {
            load().filter { item ->
                item.interval.validFrom <= at &&
                    (item.interval.validTo == null || at < item.interval.validTo!!) &&
                    item.interval.recordedFrom <= at &&
                    (item.interval.recordedTo == null || at < item.interval.recordedTo!!)
            }
        }
    }

    suspend fun closeFact(id: String, validTo: Long, recordedTo: Long = System.currentTimeMillis()) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                require(id.isNotBlank()) { "Memory id must not be blank." }
                val updated = load().map { item ->
                    if (item.id == id) {
                        require(validTo >= item.interval.validFrom) { "validTo precedes validFrom." }
                        require(recordedTo >= item.interval.recordedFrom) { "recordedTo precedes recordedFrom." }
                        item.copy(interval = item.interval.copy(validTo = validTo, recordedTo = recordedTo))
                    } else item
                }
                save(updated)
            }
        }

    suspend fun all(): List<CognitiveMemoryItem> = withContext(Dispatchers.IO) {
        mutex.withLock { load() }
    }

    private fun load(): List<CognitiveMemoryItem> {
        val backup = File(file.path + ".bak")
        if (!file.exists() && !backup.exists()) return emptyList()
        return try {
            val bytes = atomicFile.openRead().use { input ->
                val output = java.io.ByteArrayOutputStream(minOf(file.length(), MAX_FILE_BYTES.toLong()).toInt())
                val buffer = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_FILE_BYTES) {
                        throw MemoryPersistenceException("Memory file exceeds the safe read limit; source preserved.")
                    }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            json.decodeFromString<MemoryState>(String(bytes, Charsets.UTF_8)).items
                .asReversed()
                .asSequence()
                .filter { item ->
                    item.id.isNotBlank() && item.id.length <= MAX_ID_CHARS &&
                        item.interval.validFrom >= 0L && item.interval.recordedFrom >= 0L &&
                        (item.interval.validTo == null || item.interval.validTo >= item.interval.validFrom) &&
                        (item.interval.recordedTo == null || item.interval.recordedTo >= item.interval.recordedFrom)
                }
                .distinctBy { it.id }
                .take(MAX_ITEMS)
                .toList()
                .asReversed()
                .map { item ->
                    val cleanContent = Utf8ByteLength.truncateToCodePoints(item.content, MAX_CONTENT_CHARS)
                    item.copy(
                        content = cleanContent,
                        source = Utf8ByteLength.truncateToCodePoints(item.source, MAX_SOURCE_CHARS),
                        confidence = item.confidence.safeUnitInterval(),
                        concepts = extractConcepts(cleanContent),
                        provenance = item.provenance.take(MAX_PROVENANCE_ITEMS)
                            .map { Utf8ByteLength.truncateToCodePoints(it, MAX_PROVENANCE_CHARS) },
                        importance = item.importance.safeUnitInterval(),
                        operationKey = item.operationKey?.takeIf { OPERATION_KEY_PATTERN.matches(it) }
                    )
                }
        } catch (failure: MemoryPersistenceException) {
            throw failure
        } catch (failure: Exception) {
            // Do not turn corrupt persisted state into an empty store: a later write
            // would silently destroy recoverable user memory.
            throw MemoryPersistenceException("Memory state is unreadable; source file preserved.", failure)
        }
    }

    private fun save(items: List<CognitiveMemoryItem>) {
        file.parentFile?.mkdirs()
        var retained = items.takeLast(MAX_ITEMS)
        var encoded = json.encodeToString(MemoryState(retained))
        while (encoded.toByteArray(Charsets.UTF_8).size > MAX_FILE_BYTES && retained.size > 1) {
            retained = retained.drop(maxOf(1, retained.size / 8))
            encoded = json.encodeToString(MemoryState(retained))
        }
        val bytes = encoded.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FILE_BYTES) {
            throw MemoryPersistenceException("Memory state exceeds the safe write limit; source preserved.")
        }

        val output = atomicFile.startWrite()
        try {
            output.write(bytes)
            atomicFile.finishWrite(output)
        } catch (failure: Exception) {
            atomicFile.failWrite(output)
            throw MemoryPersistenceException("Memory state could not be atomically saved.", failure)
        } catch (failure: Error) {
            atomicFile.failWrite(output)
            throw failure
        }
    }

    private fun extractConcepts(text: String): List<String> =
        Utf8ByteLength.truncateToCodePoints(text, MAX_QUERY_CHARS).lowercase(Locale.ROOT)
            .split(Regex("""[^\p{L}\p{Nd}]+"""))
            .filter { it.length >= 4 }
            .map { Utf8ByteLength.truncateToCodePoints(it, MAX_CONCEPT_CHARS) }
            .distinct()
            .take(48)

    private fun Float.safeUnitInterval(): Float =
        if (isFinite()) coerceIn(0f, 1f) else 0.5f

    @Serializable
    private data class MemoryState(val items: List<CognitiveMemoryItem> = emptyList())

    companion object {
        private const val MAX_ITEMS = 1_000
        private const val MAX_CONTENT_CHARS = 8_192
        private const val MAX_SOURCE_CHARS = 256
        private const val MAX_IDEMPOTENCY_KEY_CHARS = 256
        private const val MAX_PROVENANCE_ITEMS = 8
        private const val MAX_PROVENANCE_CHARS = 256
        private const val MAX_CONCEPT_CHARS = 128
        private const val MAX_QUERY_CHARS = 16_384
        private const val MAX_ID_CHARS = 256
        private val OPERATION_KEY_PATTERN = Regex("[0-9a-f]{64}")
        private const val MAX_FILE_BYTES = 16 * 1024 * 1024
    }
}
