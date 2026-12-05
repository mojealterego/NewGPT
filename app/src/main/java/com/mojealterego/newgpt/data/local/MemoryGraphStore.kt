package com.mojealterego.newgpt.data.local

import android.content.Context
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import com.mojealterego.newgpt.domain.util.Utf8ByteLength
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
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class MemoryNode(
    val id: String,
    val label: String,
    val type: String,
    val weight: Float = 1f,
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
data class MemoryEdge(
    val from: String,
    val to: String,
    val relation: String,
    val weight: Float = 1f
)

@Serializable
data class MemoryGraph(
    val nodes: List<MemoryNode> = emptyList(),
    val edges: List<MemoryEdge> = emptyList()
)

@Serializable
data class MemoryRecord(
    val id: String,
    val kind: String,
    val text: String,
    val createdAt: Long
)

@Singleton
class MemoryGraphStore @Inject constructor(@ApplicationContext context: Context) {
    private val file = File(context.filesDir, "memory/memory_graph.json")
    private val atomicFile = AtomicFile(file)
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    private fun load(): Pair<MemoryGraph, List<MemoryRecord>> {
        val backup = File(file.path + ".bak")
        if (!file.exists() && !backup.exists()) return MemoryGraph() to emptyList()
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
                        throw MemoryPersistenceException("Memory graph exceeds the safe read limit; source preserved.")
                    }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            val payload = json.decodeFromString<MemoryPayload>(String(bytes, Charsets.UTF_8))
            val nodes = payload.graph.nodes.asReversed().asSequence()
                .filter { it.id.isNotBlank() && it.id.length <= MAX_ID_CHARS }
                .distinctBy { it.id }
                .take(MAX_NODES)
                .toList()
                .asReversed()
                .map { node ->
                    node.copy(
                        label = Utf8ByteLength.truncateToCodePoints(node.label, MAX_NODE_LABEL_CHARS),
                        type = Utf8ByteLength.truncateToCodePoints(node.type, MAX_KIND_CHARS),
                        weight = if (node.weight.isFinite()) node.weight.coerceIn(0f, 10f) else 1f
                    )
                }
            val nodeIds = nodes.mapTo(HashSet()) { it.id }
            val edges = payload.graph.edges.asReversed().asSequence()
                .filter {
                    it.from in nodeIds && it.to in nodeIds &&
                        it.relation.isNotBlank() && it.relation.length <= MAX_RELATION_CHARS
                }
                .distinctBy { it.from + "|" + it.to + "|" + it.relation }
                .take(MAX_EDGES)
                .toList()
                .asReversed()
                .map { edge ->
                    edge.copy(
                        relation = Utf8ByteLength.truncateToCodePoints(edge.relation, MAX_RELATION_CHARS),
                        weight = if (edge.weight.isFinite()) edge.weight.coerceIn(0f, 10f) else 1f
                    )
                }
            val records = payload.records.asReversed().asSequence()
                .filter { it.id.isNotBlank() && it.id.length <= MAX_ID_CHARS }
                .take(MAX_RECORDS)
                .toList()
                .asReversed()
                .map { record ->
                    record.copy(
                        kind = Utf8ByteLength.truncateToCodePoints(record.kind, MAX_KIND_CHARS),
                        text = Utf8ByteLength.truncateToCodePoints(record.text, MAX_RECORD_CHARS),
                        createdAt = record.createdAt.coerceAtLeast(0L)
                    )
                }
            MemoryGraph(nodes, edges) to records
        } catch (failure: MemoryPersistenceException) {
            throw failure
        } catch (failure: Exception) {
            throw MemoryPersistenceException("Memory graph is unreadable; source file preserved.", failure)
        }
    }

    private fun save(graph: MemoryGraph, records: List<MemoryRecord>) {
        file.parentFile?.mkdirs()
        val nodes = graph.nodes.distinctBy { it.id }.takeLast(MAX_NODES)
        val nodeIds = nodes.mapTo(HashSet()) { it.id }
        val edges = graph.edges.distinctBy { it.from + "|" + it.to + "|" + it.relation }
            .filter { it.from in nodeIds && it.to in nodeIds }
            .takeLast(MAX_EDGES)
        val boundedGraph = MemoryGraph(nodes, edges)
        val boundedRecords = records.takeLast(MAX_RECORDS).map {
            it.copy(
                kind = Utf8ByteLength.truncateToCodePoints(it.kind, MAX_KIND_CHARS),
                text = Utf8ByteLength.truncateToCodePoints(it.text, MAX_RECORD_CHARS)
            )
        }
        val encoded = json.encodeToString(MemoryPayload(boundedGraph, boundedRecords))
        val bytes = encoded.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FILE_BYTES) {
            throw MemoryPersistenceException("Memory graph exceeds the safe write limit; source preserved.")
        }
        val output = atomicFile.startWrite()
        try {
            output.write(bytes)
            atomicFile.finishWrite(output)
        } catch (failure: Exception) {
            atomicFile.failWrite(output)
            throw MemoryPersistenceException("Memory graph could not be atomically saved.", failure)
        } catch (failure: Error) {
            atomicFile.failWrite(output)
            throw failure
        }
    }

    suspend fun rememberWorking(text: String) = remember("working", text)

    suspend fun rememberPermanent(text: String) = remember("permanent", text)

    suspend fun remember(kind: String, text: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val clean = Utf8ByteLength.truncateToCodePoints(text, MAX_RECORD_CHARS).trim()
            if (clean.isBlank()) return@withLock
            val (oldGraph, oldRecords) = load()
            val now = System.currentTimeMillis()
            val record = MemoryRecord(UUID.randomUUID().toString(), Utf8ByteLength.truncateToCodePoints(kind, MAX_KIND_CHARS), clean, now)
            val terms = terms(clean).take(24)
            val nodes = oldGraph.nodes.toMutableList()
            val edges = oldGraph.edges.toMutableList()
            val memoryId = "memory:" + record.id
            nodes += MemoryNode(memoryId, Utf8ByteLength.truncateToCodePoints(clean, 72), record.kind, if (record.kind == "permanent") 2f else 1f, now)
            val termIds = terms.map { term ->
                val id = "concept:" + term
                if (nodes.none { node -> node.id == id }) {
                    nodes += MemoryNode(id, term, "concept", 1f, now)
                }
                id
            }
            termIds.forEach { conceptId ->
                edges += MemoryEdge(memoryId, conceptId, "associated_with", 1f)
            }
            termIds.zipWithNext().forEach { pair ->
                edges += MemoryEdge(pair.first, pair.second, "co_occurs", 0.5f)
            }
            save(
                MemoryGraph(
                    nodes.distinctBy { it.id }.takeLast(MAX_NODES),
                    edges.distinctBy { it.from + "|" + it.to + "|" + it.relation }.takeLast(MAX_EDGES)
                ),
                oldRecords + record
            )
        }
    }

    suspend fun retrieve(query: String, limit: Int = 5): List<MemoryRecord> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val (_, records) = load()
            val terms = terms(Utf8ByteLength.truncateToCodePoints(query, MAX_QUERY_CHARS))
                .take(MAX_QUERY_TERMS).toSet()
            records.asSequence()
                .map { record ->
                    val score = terms.sumOf { term ->
                        countOccurrences(record.text, term, MAX_TERM_OCCURRENCES)
                    } + if (record.kind == "permanent") 1 else 0
                    record to score
                }
                .filter { pair -> pair.second > 0 }
                .sortedByDescending { pair -> pair.second }
                .take(limit.coerceIn(1, 12))
                .map { pair -> pair.first }
                .toList()
        }
    }

    suspend fun graph(): MemoryGraph = withContext(Dispatchers.IO) {
        mutex.withLock { load().first }
    }

    suspend fun clearWorking() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val (graph, records) = load()
            val ids = records.filter { it.kind == "working" }.map { "memory:" + it.id }.toSet()
            val remainingRecords = records.filter { it.kind != "working" }
            val remainingNodes = graph.nodes.filterNot { it.id in ids }
            val remainingIds = remainingNodes.mapTo(HashSet()) { it.id }
            val remainingEdges = graph.edges.filter { it.from in remainingIds && it.to in remainingIds }
            val retainedMemoryIds = remainingRecords.mapTo(HashSet()) { "memory:" + it.id }
            val associatedConceptIds = remainingEdges
                .filter { it.from in retainedMemoryIds || it.to in retainedMemoryIds }
                .flatMapTo(HashSet()) { edge ->
                    if (edge.from in retainedMemoryIds) listOf(edge.to) else listOf(edge.from)
                }
            val compactNodes = remainingNodes.filter { node ->
                !node.id.startsWith("concept:") || node.id in associatedConceptIds
            }
            val compactIds = compactNodes.mapTo(HashSet()) { it.id }
            val compactEdges = remainingEdges.filter { it.from in compactIds && it.to in compactIds }
            save(
                graph.copy(nodes = compactNodes, edges = compactEdges),
                remainingRecords
            )
        }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        mutex.withLock { atomicFile.delete() }
    }

    private fun countOccurrences(text: String, term: String, maximum: Int): Int {
        var count = 0
        var offset = 0
        while (count < maximum) {
            val found = text.indexOf(term, offset, ignoreCase = true)
            if (found < 0) break
            count++
            offset = found + term.length
        }
        return count
    }

    private fun terms(text: String): List<String> =
        text.lowercase(Locale.ROOT)
            .split(Regex("""[^\p{L}\p{Nd}]+"""))
            .filter { term -> term.length >= 4 }
            .map { Utf8ByteLength.truncateToCodePoints(it, MAX_TERM_CHARS) }
            .distinct()
            .filterNot { term -> term in STOPWORDS }

    @Serializable
    private data class MemoryPayload(
        val graph: MemoryGraph,
        val records: List<MemoryRecord>
    )

    companion object {
        private const val MAX_NODES = 1_200
        private const val MAX_EDGES = 2_500
        private const val MAX_RECORDS = 500
        private const val MAX_RECORD_CHARS = 4_000
        private const val MAX_ID_CHARS = 256
        private const val MAX_NODE_LABEL_CHARS = 256
        private const val MAX_RELATION_CHARS = 128
        private const val MAX_KIND_CHARS = 64
        private const val MAX_TERM_CHARS = 128
        private const val MAX_QUERY_CHARS = 16_384
        private const val MAX_QUERY_TERMS = 24
        private const val MAX_TERM_OCCURRENCES = 6
        private const val MAX_FILE_BYTES = 16 * 1024 * 1024
        private val STOPWORDS = setOf(
            "jest","jestem","jako","który","która","które","oraz","albo","tego","taka","takie",
            "this","that","with","from","have","your","about","into","then","when","where"
        )
    }
}
