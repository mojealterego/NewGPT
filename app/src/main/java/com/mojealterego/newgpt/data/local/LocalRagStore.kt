package com.mojealterego.newgpt.data.local

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class RagDocument(
    val id: String,
    val name: String,
    val text: String,
    val addedAt: Long,
    val sourceKey: String? = null
)

@Singleton
class LocalRagStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val file = File(context.filesDir, "rag/documents.json")
    private val atomicFile = AtomicFile(file)
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    private fun load(): MutableList<RagDocument> {
        val backup = File(file.path + ".bak")
        if (!file.exists() && !backup.exists()) return mutableListOf()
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
                        throw MemoryPersistenceException("RAG state exceeds the safe read limit; source preserved.")
                    }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            json.decodeFromString<List<RagDocument>>(String(bytes, Charsets.UTF_8))
                .asReversed()
                .asSequence()
                .filter { it.id.isNotBlank() && it.id.length <= MAX_ID_CHARS }
                .take(MAX_DOCUMENTS)
                .toList()
                .asReversed()
                .map { document ->
                    document.copy(
                        name = Utf8ByteLength.truncateToCodePoints(document.name, MAX_NAME_CHARS),
                        text = Utf8ByteLength.truncateToCodePoints(document.text, MAX_DOCUMENT_CHARS),
                        addedAt = document.addedAt.coerceAtLeast(0L),
                        sourceKey = document.sourceKey?.takeIf { SOURCE_KEY_PATTERN.matches(it) }
                    )
                }
                .toMutableList()
        } catch (failure: MemoryPersistenceException) {
            throw failure
        } catch (failure: Exception) {
            throw MemoryPersistenceException("RAG state is unreadable; source file preserved.", failure)
        }
    }

    private fun save(items: List<RagDocument>) {
        file.parentFile?.mkdirs()
        var retained = items.takeLast(MAX_DOCUMENTS).map { doc ->
            doc.copy(
                name = Utf8ByteLength.truncateToCodePoints(doc.name, MAX_NAME_CHARS),
                text = Utf8ByteLength.truncateToCodePoints(doc.text, MAX_DOCUMENT_CHARS)
            )
        }
        var encoded = json.encodeToString(retained)
        while (encoded.toByteArray(Charsets.UTF_8).size > MAX_FILE_BYTES && retained.size > 1) {
            retained = retained.drop(maxOf(1, retained.size / 8))
            encoded = json.encodeToString(retained)
        }
        val bytes = encoded.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FILE_BYTES) {
            throw MemoryPersistenceException("RAG state exceeds the safe write limit; source preserved.")
        }
        val output = atomicFile.startWrite()
        try {
            output.write(bytes)
            atomicFile.finishWrite(output)
        } catch (failure: Exception) {
            atomicFile.failWrite(output)
            throw MemoryPersistenceException("RAG state could not be atomically saved.", failure)
        } catch (failure: Error) {
            atomicFile.failWrite(output)
            throw failure
        }
    }

    suspend fun importUri(uri: Uri): String = withContext(Dispatchers.IO) {
        val name = Utf8ByteLength.truncateToCodePoints(
            uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "document" } ?: "document",
            MAX_NAME_CHARS
        )
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Document stream unavailable.")
        val text = input.bufferedReader().use { reader ->
            val result = StringBuilder()
            val buffer = CharArray(8 * 1024)
            while (result.length < MAX_DOCUMENT_CHARS) {
                val count = reader.read(buffer, 0, minOf(buffer.size, MAX_DOCUMENT_CHARS - result.length))
                if (count < 0) break
                result.append(buffer, 0, count)
            }
            result.toString()
        }.trim().let { Utf8ByteLength.truncateToCodePoints(it, MAX_DOCUMENT_CHARS) }
        require(text.isNotBlank()) { "Imported document is empty." }
        mutex.withLock {
            val existing = load()
            val sourceKey = sourceKey(uri)
            val previous = existing.firstOrNull { it.sourceKey == sourceKey }
            val item = RagDocument(
                id = previous?.id ?: UUID.randomUUID().toString(),
                name = name,
                text = text,
                addedAt = System.currentTimeMillis(),
                sourceKey = sourceKey
            )
            save(existing.filterNot { it.sourceKey == sourceKey } + item)
        }
        name
    }

    /** Atomically upserts a caller-stable document ID for offline workload replay. */
    suspend fun upsertDocument(documentId: String, name: String, text: String): String =
        withContext(Dispatchers.IO) {
            require(documentId.isNotBlank() && documentId.length <= MAX_DOCUMENT_ID_CHARS) {
                "RAG document ID is invalid."
            }
            require(name.isNotBlank() && name.length <= MAX_NAME_CHARS) {
                "RAG document name is invalid."
            }
            require(text.isNotBlank() && text.length <= MAX_DOCUMENT_CHARS) {
                "RAG document text is invalid or exceeds the character limit."
            }
            require(Utf8ByteLength.countUpTo(text, MAX_DOCUMENT_BYTES.toLong()) != null) {
                "RAG document text is malformed or exceeds the UTF-8 byte limit."
            }
            val safeName = Utf8ByteLength.truncateToCodePoints(name, MAX_NAME_CHARS)
            mutex.withLock {
                val existing = load()
                val updated = existing.filterNot { it.id == documentId } +
                    RagDocument(documentId, safeName, text, System.currentTimeMillis())
                save(updated)
            }
            documentId
        }

    suspend fun count(): Int = withContext(Dispatchers.IO) {
        mutex.withLock { load().size }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        mutex.withLock { atomicFile.delete() }
    }

    private fun sourceKey(uri: Uri): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(uri.normalizeScheme().toString().toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    private fun safeSnippet(text: String, start: Int, end: Int): String {
        var safeStart = start
        var safeEnd = end
        if (safeStart in 1 until text.length &&
            Character.isLowSurrogate(text[safeStart]) &&
            Character.isHighSurrogate(text[safeStart - 1])) {
            safeStart--
        }
        if (safeEnd in 1 until text.length &&
            Character.isHighSurrogate(text[safeEnd - 1]) &&
            Character.isLowSurrogate(text[safeEnd])) {
            safeEnd++
        }
        return text.substring(safeStart, safeEnd)
    }

    suspend fun retrieve(query: String, topK: Int): List<RagDocument> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val terms = Utf8ByteLength.truncateToCodePoints(query, MAX_QUERY_CHARS)
                .lowercase(Locale.ROOT)
                .split(Regex("""[^\p{L}\p{Nd}]+"""))
                .filter { it.length >= 3 }
                .map { Utf8ByteLength.truncateToCodePoints(it, MAX_TERM_CHARS) }
                .distinct()
                .take(MAX_QUERY_TERMS)
            if (terms.isEmpty()) return@withLock emptyList()

            load().asSequence()
                .sortedWith(compareByDescending<RagDocument> { it.addedAt }.thenBy { it.id })
                .take(MAX_RETRIEVAL_DOCUMENTS)
                .mapNotNull { doc ->
                val sourceText = doc.text
                var score = 0
                var firstHit = Int.MAX_VALUE
                terms.forEach { term ->
                    var offset = sourceText.indexOf(term, ignoreCase = true)
                    if (offset >= 0) {
                        firstHit = minOf(firstHit, offset)
                        var occurrences = 0
                        while (offset >= 0 && occurrences < MAX_TERM_OCCURRENCES) {
                            score++
                            occurrences++
                            offset = sourceText.indexOf(term, offset + term.length, ignoreCase = true)
                        }
                    }
                }
                if (score == 0) null else {
                    val start = (firstHit - SNIPPET_PREFIX_CHARS).coerceAtLeast(0)
                    val end = (start + MAX_SNIPPET_CHARS).coerceAtMost(doc.text.length)
                    doc.copy(text = safeSnippet(doc.text, start, end)) to score
                }
            }
                .sortedByDescending { it.second }
                .take(topK.coerceIn(1, 12))
                .map { it.first }
                .toList()
        }
    }

    companion object {
        private const val MAX_DOCUMENTS = 100
        private const val MAX_RETRIEVAL_DOCUMENTS = 32
        private const val MAX_DOCUMENT_CHARS = 256 * 1024
        private const val MAX_FILE_BYTES = 16 * 1024 * 1024
        private const val MAX_NAME_CHARS = 256
        private const val MAX_DOCUMENT_ID_CHARS = 128
        private const val MAX_DOCUMENT_BYTES = 1024 * 1024
        private const val MAX_ID_CHARS = 256
        private val SOURCE_KEY_PATTERN = Regex("[0-9a-f]{64}")
        private const val MAX_TERM_CHARS = 64
        private const val MAX_QUERY_CHARS = 16_384
        private const val MAX_QUERY_TERMS = 8
        private const val MAX_TERM_OCCURRENCES = 8
        private const val SNIPPET_PREFIX_CHARS = 1_800
        private const val MAX_SNIPPET_CHARS = 6_000
    }
}
