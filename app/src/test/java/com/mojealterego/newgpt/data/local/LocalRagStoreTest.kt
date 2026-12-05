package com.mojealterego.newgpt.data.local

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class LocalRagStoreTest {
    private lateinit var context: Context
    private lateinit var store: LocalRagStore
    private lateinit var stateFile: File
    private lateinit var sourceFile: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "rag").deleteRecursively()
        store = LocalRagStore(context)
        stateFile = File(context.filesDir, "rag/documents.json")
        sourceFile = File(context.cacheDir, "rag-test.txt")
        sourceFile.parentFile?.mkdirs()
        sourceFile.writeText("lamp photosynthesis " + "context ".repeat(20_000))
    }

    @Test
    fun concurrentImportsAreSerializedAndRetrievalIsBounded() = runBlocking {
        val sources = (0 until 8).map { index ->
            File(context.cacheDir, "rag-concurrent-$index.txt").apply {
                writeText("lamp photosynthesis " + "context ".repeat(20_000))
            }
        }
        coroutineScope {
            sources.map { source ->
                async(Dispatchers.IO) { store.importUri(Uri.fromFile(source)) }
            }.awaitAll()
        }
        assertEquals(8, store.count())
        val result = store.retrieve("lamp photosynthesis", topK = 8)
        assertEquals(8, result.size)
        assertTrue(result.all { it.text.length <= 6_000 })
    }

    @Test
    fun repeatedImportOfSameUriUpdatesOneRecordIdempotently() = runBlocking {
        store.importUri(Uri.fromFile(sourceFile))
        sourceFile.writeText("new unique replacement content")
        store.importUri(Uri.fromFile(sourceFile))
        assertEquals(1, store.count())
        assertEquals("new unique replacement content", store.retrieve("replacement", 1).single().text)
        assertFalse(stateFile.readText().contains(sourceFile.absolutePath))
    }

    @Test
    fun concurrentRetriesOfSameUriRemainIdempotent() = runBlocking {
        coroutineScope {
            (0 until 24).map {
                async(Dispatchers.IO) { store.importUri(Uri.fromFile(sourceFile)) }
            }.awaitAll()
        }
        assertEquals(1, store.count())
    }

    @Test
    fun importedDocumentIsClippedAtDeclaredCharacterLimit() = runBlocking {
        sourceFile.writeText("z".repeat(300_000))
        store.importUri(Uri.fromFile(sourceFile))
        val result = store.retrieve("zzzz", topK = 1).single()
        assertTrue(result.text.length <= 6_000)
        assertEquals(1, store.count())
    }

    @Test
    fun retrievalSnippetDoesNotStartInsideSupplementaryCharacter() = runBlocking {
        sourceFile.writeText("a".repeat(1_799) + "😀" + "b".repeat(1_799) + "needle " + "tail ".repeat(1_000))
        store.importUri(Uri.fromFile(sourceFile))
        val snippet = store.retrieve("needle", 1).single().text
        assertTrue(snippet.startsWith("😀"))
    }

    @Test
    fun retrievalOffsetsRemainAlignedWhenUnicodeLowercaseExpands() = runBlocking {
        sourceFile.writeText("a".repeat(1_799) + "İneedle " + "tail ".repeat(2_000))
        store.importUri(Uri.fromFile(sourceFile))
        val snippet = store.retrieve("needle", 1).single().text
        assertTrue(snippet.startsWith("a".repeat(1_799) + "İ"))
    }

    @Test
    fun corruptRagStateIsPreservedAndReported() = runBlocking {
        stateFile.parentFile?.mkdirs()
        val corrupt = "{invalid rag".toByteArray(Charsets.UTF_8)
        stateFile.writeBytes(corrupt)
        try {
            store.importUri(Uri.fromFile(sourceFile))
            throw AssertionError("Corrupt RAG state was overwritten.")
        } catch (_: MemoryPersistenceException) {
            assertArrayEquals(corrupt, stateFile.readBytes())
        }
    }

    @Test
    fun clearRemovesAtomicBackup() = runBlocking {
        store.importUri(Uri.fromFile(sourceFile))
        File(stateFile.path + ".bak").writeText("backup")
        store.clear()
        assertFalse(stateFile.exists())
        assertFalse(File(stateFile.path + ".bak").exists())
        assertEquals(0, store.count())
    }
}
