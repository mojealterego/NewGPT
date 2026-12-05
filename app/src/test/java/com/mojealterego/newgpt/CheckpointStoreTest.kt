package com.mojealterego.newgpt

import com.mojealterego.newgpt.domain.cognitive.CheckpointStore
import com.mojealterego.newgpt.domain.cognitive.ExecutionCheckpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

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
    fun clearRemovesOnlyRequestedExecution() {
        val store = CheckpointStore()
        store.save(ExecutionCheckpoint("one", "planned", ""))
        store.save(ExecutionCheckpoint("two", "planned", ""))
        store.clear("one")
        assertNull(store.load("one"))
        assertNotNull(store.load("two"))
    }
}
