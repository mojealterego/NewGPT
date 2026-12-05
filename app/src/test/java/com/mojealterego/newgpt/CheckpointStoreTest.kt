package com.mojealterego.newgpt

import com.mojealterego.newgpt.domain.cognitive.CheckpointStore
import com.mojealterego.newgpt.domain.cognitive.ExecutionCheckpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.util.concurrent.Executors

class CheckpointStoreTest {
    @Test
    fun evictsOldestCheckpointAtBoundAndKeepsRecentState() {
        val store = CheckpointStore()
        repeat(CheckpointStore.MAX_CHECKPOINTS + 44) { index ->
            store.save(ExecutionCheckpoint("run-$index", "stage", "payload", index.toLong()))
        }
        assertEquals(CheckpointStore.MAX_CHECKPOINTS, store.size())
        assertNull(store.load("run-0"))
        assertNull(store.load("run-43"))
        assertNotNull(store.load("run-44"))
        assertNotNull(store.load("run-299"))
    }

    @Test
    fun resavingCheckpointRefreshesRetentionOrder() {
        val store = CheckpointStore()
        repeat(CheckpointStore.MAX_CHECKPOINTS) { index ->
            store.save(ExecutionCheckpoint("run-$index", "stage", "payload", index.toLong()))
        }
        store.save(ExecutionCheckpoint("run-0", "resumed", "latest", 0L))
        store.save(ExecutionCheckpoint("run-new", "stage", "payload", 1L))

        assertEquals(CheckpointStore.MAX_CHECKPOINTS, store.size())
        assertNull(store.load("run-1"))
        assertNotNull(store.load("run-0"))
        assertNotNull(store.load("run-new"))
    }

    @Test
    fun concurrentSavesNeverExceedRetentionBound() {
        val store = CheckpointStore()
        val executor = Executors.newFixedThreadPool(8)
        try {
            val tasks = (0 until 1_000).map { index ->
                executor.submit {
                    store.save(ExecutionCheckpoint("parallel-$index", "stage", "payload", index.toLong()))
                }
            }
            tasks.forEach { it.get() }
            assertEquals(CheckpointStore.MAX_CHECKPOINTS, store.size())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun rejectsInvalidIdentityAndOversizedOrMalformedPayload() {
        val store = CheckpointStore()
        val invalid = listOf(
            ExecutionCheckpoint("", "stage", "payload"),
            ExecutionCheckpoint("valid", "", "payload"),
            ExecutionCheckpoint("valid", "stage", "x".repeat(CheckpointStore.MAX_PAYLOAD_BYTES + 1)),
            ExecutionCheckpoint("valid", "stage", "\uD800")
        )
        invalid.forEach { checkpoint ->
            try {
                store.save(checkpoint)
                throw AssertionError("Invalid checkpoint was accepted.")
            } catch (_: IllegalArgumentException) {
                assertEquals(0, store.size())
            }
        }
    }

    @Test
    fun clearRemovesOnlyRequestedExecution() {
        val store = CheckpointStore()
        store.save(ExecutionCheckpoint("one", "planned", ""))
        store.save(ExecutionCheckpoint("two", "planned", ""))
        store.clear("one")
        assertNull(store.load("one"))
        assertNotNull(store.load("two"))
    }
}
