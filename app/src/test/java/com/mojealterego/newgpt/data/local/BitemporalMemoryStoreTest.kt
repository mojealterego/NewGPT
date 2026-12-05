package com.mojealterego.newgpt.data.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mojealterego.newgpt.domain.cognitive.MemoryKind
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
class BitemporalMemoryStoreTest {
    private lateinit var context: Context
    private lateinit var store: BitemporalMemoryStore
    private lateinit var stateFile: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "cognitive").deleteRecursively()
        store = BitemporalMemoryStore(context)
        stateFile = File(context.filesDir, "cognitive/memory_v2.json")
    }

    @Test
    fun concurrentRememberCallsDoNotLoseEntriesOrCorruptJson() = runBlocking {
        coroutineScope {
            (0 until 120).map { index ->
                async(Dispatchers.IO) {
                    store.remember(
                        content = "Concurrent memory record $index",
                        kind = MemoryKind.EPISODIC,
                        source = "test"
                    )
                }
            }.awaitAll()
        }
        val items = store.all()
        assertEquals(120, items.size)
        assertEquals(120, items.map { it.id }.distinct().size)
        assertTrue(stateFile.isFile)
    }

    @Test
    fun idempotencyKeyReturnsExistingRecordAndRejectsConflictingReuse() = runBlocking {
        val first = store.remember(
            content = "idempotent fact",
            kind = MemoryKind.SEMANTIC,
            source = "agent",
            idempotencyKey = "pipeline:node:memory"
        )
        val retry = store.remember(
            content = "idempotent fact",
            kind = MemoryKind.SEMANTIC,
            source = "agent",
            idempotencyKey = "pipeline:node:memory"
        )
        assertEquals(first.id, retry.id)
        assertEquals(1, store.all().size)
        assertFalse(stateFile.readText().contains("pipeline:node:memory"))

        var conflictRejected = false
        try {
            store.remember(
                content = "different payload",
                kind = MemoryKind.SEMANTIC,
                source = "agent",
                idempotencyKey = "pipeline:node:memory"
            )
        } catch (_: IllegalArgumentException) {
            conflictRejected = true
        }
        assertTrue(conflictRejected)
        assertEquals(1, store.all().size)
    }

    @Test
    fun concurrentRetriesWithSameMemoryOperationKeyCreateOneRecord() = runBlocking {
        val results = coroutineScope {
            (0 until 40).map {
                async(Dispatchers.IO) {
                    store.remember(
                        content = "once per operation",
                        kind = MemoryKind.WORKING,
                        source = "agent",
                        idempotencyKey = "same-operation"
                    )
                }
            }.awaitAll()
        }
        assertEquals(1, results.map { it.id }.distinct().size)
        assertEquals(1, store.all().size)
    }

    @Test
    fun inputFieldsAndNonFiniteScoresAreBoundedBeforePersistence() = runBlocking {
        val item = store.remember(
            content = "x".repeat(9_000),
            kind = MemoryKind.WORKING,
            source = "s".repeat(500),
            confidence = Float.NaN,
            importance = Float.POSITIVE_INFINITY,
            provenance = List(20) { "p".repeat(500) }
        )
        assertEquals(8_192, item.content.length)
        assertEquals(256, item.source.length)
        assertEquals(8, item.provenance.size)
        assertTrue(item.provenance.all { it.length == 256 })
        assertEquals(0.5f, item.confidence)
        assertEquals(0.5f, item.importance)
        assertEquals(item, store.all().single())
    }

    @Test
    fun bitemporalContentClippingPreservesSupplementaryCharacters() = runBlocking {
        val rocket = String(Character.toChars(0x1F680))
        val item = store.remember(
            content = rocket.repeat(8_191) + rocket + "trailing",
            kind = MemoryKind.SEMANTIC,
            source = "unicode-test"
        )
        assertTrue(item.content.endsWith(rocket))
        var index = 0
        while (index < item.content.length) {
            val current = item.content[index]
            if (Character.isHighSurrogate(current)) {
                assertTrue(index + 1 < item.content.length)
                assertTrue(Character.isLowSurrogate(item.content[index + 1]))
                index += 2
            } else {
                assertFalse(Character.isLowSurrogate(current))
                index++
            }
        }
        assertEquals(8_192, item.content.codePointCount(0, item.content.length))
    }

    @Test
    fun bitemporalCloseRespectsValidAndRecordedIntervals() = runBlocking {
        val item = store.remember(
            content = "temporal memory fact",
            kind = MemoryKind.SEMANTIC,
            source = "test",
            validAt = 100L
        )
        val closeRecordedAt = item.interval.recordedFrom + 1_000L
        store.closeFact(item.id, validTo = 200L, recordedTo = closeRecordedAt)

        assertEquals(1, store.query("temporal", atValidTime = 199L, atRecordedTime = closeRecordedAt - 1).size)
        assertTrue(store.query("temporal", atValidTime = 200L, atRecordedTime = closeRecordedAt - 1).isEmpty())
        assertTrue(store.query("temporal", atValidTime = 150L, atRecordedTime = closeRecordedAt).isEmpty())
    }

    @Test
    fun corruptStateIsReportedAndNeverReplacedByEmptyMemory() = runBlocking {
        stateFile.parentFile?.mkdirs()
        val corrupt = "{not valid json".toByteArray(Charsets.UTF_8)
        stateFile.writeBytes(corrupt)

        try {
            store.remember("new entry", MemoryKind.EPISODIC, "test")
            throw AssertionError("Corrupt state was silently overwritten.")
        } catch (_: MemoryPersistenceException) {
            assertArrayEquals(corrupt, stateFile.readBytes())
        }
    }

    @Test
    fun oversizedStateIsRejectedWithoutMutation() = runBlocking {
        stateFile.parentFile?.mkdirs()
        val oversized = ByteArray(16 * 1024 * 1024 + 1) { 0x41 }
        stateFile.writeBytes(oversized)

        try {
            store.all()
            throw AssertionError("Oversized state was accepted.")
        } catch (_: MemoryPersistenceException) {
            assertArrayEquals(oversized, stateFile.readBytes())
        }
    }
}
