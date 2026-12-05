package com.mojealterego.newgpt.domain.cognitive

import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import java.util.Locale
import kotlin.math.ln
import javax.inject.Inject
import javax.inject.Singleton

data class SemanticHit(
    val id: String,
    val text: String,
    val score: Float,
    val matchedTerms: List<String>
)

@Singleton
class SemanticIndex @Inject constructor() {
    private data class Entry(val id: String, val text: String, val textBytes: Long, val terms: List<String>)
    private val entries = LinkedHashMap<String, Entry>()
    private var retainedTextBytes = 0L

    @Synchronized
    fun upsert(id: String, text: String) {
        require(id.length <= MAX_ID_CHARS && id.matches(ID_PATTERN)) {
            "Semantic entry ID is invalid."
        }
        val clean = Utf8ByteLength.truncateToCodePoints(
            Utf8ByteLength.truncateToBytes(text.trim(), MAX_ENTRY_BYTES.toLong()),
            MAX_ENTRY_CHARS
        )
        if (clean.isBlank()) return
        val bytes = Utf8ByteLength.countUpTo(clean, MAX_ENTRY_BYTES.toLong())
            ?: throw IllegalArgumentException("Semantic entry text is malformed.")
        val extracted = terms(clean, MAX_ENTRY_CHARS, MAX_ENTRY_TERMS)
        val previous = entries.remove(id)
        if (previous != null) retainedTextBytes -= previous.textBytes
        while (entries.isNotEmpty() &&
            (entries.size >= MAX_ENTRIES || retainedTextBytes + bytes > MAX_TOTAL_TEXT_BYTES)) {
            val oldest = entries.entries.iterator().next()
            retainedTextBytes -= oldest.value.textBytes
            entries.remove(oldest.key)
        }
        require(bytes <= MAX_TOTAL_TEXT_BYTES) { "Semantic entry exceeds the retained index budget." }
        entries[id] = Entry(id, clean, bytes, extracted)
        retainedTextBytes += bytes
    }

    @Synchronized
    fun remove(id: String) {
        entries.remove(id)?.let { retainedTextBytes -= it.textBytes }
    }

    @Synchronized
    fun search(query: String, topK: Int = 8): List<SemanticHit> {
        val q = terms(query, MAX_QUERY_CHARS, MAX_QUERY_TERMS).toSet()
        if (q.isEmpty()) return emptyList()
        val df = q.associateWith { term -> entries.values.count { term in it.terms } }
        return entries.values.mapNotNull { entry ->
            val matched = q.filter { it in entry.terms }
            if (matched.isEmpty()) return@mapNotNull null
            val score = matched.sumOf { term ->
                val tf = entry.terms.count { it == term }.toDouble()
                tf * (ln((entries.size + 1.0) / (df.getValue(term) + 1.0)) + 1.0)
            }.toFloat()
            SemanticHit(entry.id, entry.text, score, matched)
        }.sortedByDescending { it.score }.take(topK.coerceIn(1, MAX_RESULTS))
    }

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun retainedTextBytes(): Long = retainedTextBytes

    private fun terms(text: String, maximumChars: Int, maximumTerms: Int): List<String> =
        Utf8ByteLength.truncateToCodePoints(text, maximumChars)
            .lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{Nd}]+"))
            .asSequence()
            .filter { it.length >= MIN_TERM_CHARS }
            .map { Utf8ByteLength.truncateToCodePoints(it, MAX_TERM_CHARS) }
            .distinct()
            .take(maximumTerms)
            .toList()

    companion object {
        const val MAX_ENTRIES = 2_048
        const val MAX_ID_CHARS = 256
        const val MAX_ENTRY_CHARS = 16_000
        const val MAX_ENTRY_BYTES = 32 * 1024
        const val MAX_TOTAL_TEXT_BYTES = 32L * 1024L * 1024L
        const val MAX_QUERY_CHARS = 8_192
        const val MAX_QUERY_TERMS = 32
        const val MAX_ENTRY_TERMS = 256
        const val MAX_TERM_CHARS = 64
        const val MAX_RESULTS = 50
        private const val MIN_TERM_CHARS = 3
        private val ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,255}")
    }
}
