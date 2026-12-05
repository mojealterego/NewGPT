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
        coroutineScope {
            (0 until 8).map {
                async(Dispatchers.IO) { store.importUri(Uri.fromFile(sourceFile)) }
            }.awaitAll()
        }
        assertEquals(8, store.count())
        val result = store.retrieve("lamp photosynthesis", topK = 8)
        assertEquals(8, result.size)
        assertTrue(result.all { it.text.length <= 6_000 })
    }

    @Test
    fun importedDocumentIsClippedAtDeclaredCharacterLimit() = runBlocking {
        sourceFile.writeText("z".repeat(LocalRagStore.MAX_DOCUMENT_CHARS + 10_000))
        store.importUri(Uri.fromFile(sourceFile))
        val result = store.retrieve("zzzz", topK = 1).single()
        assertTrue(result.text.length <= 6_000)
        assertTrue(store.count() == 1)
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
