package com.mojealterego.newgpt.data.local

import android.content.Context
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
class EvolutionLabStoreTest {
    private lateinit var context: Context
    private lateinit var store: EvolutionLabStore
    private lateinit var stateFile: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "evolution").deleteRecursively()
        store = EvolutionLabStore(context)
        stateFile = File(context.filesDir, "evolution/evolution.json")
    }

    @Test
    fun concurrentProposalsAreNotLost() = runBlocking {
        coroutineScope {
            (0 until 40).map { index ->
                async(Dispatchers.IO) {
                    store.propose("proposal $index", "reason $index", "change $index")
                }
            }.awaitAll()
        }
        assertEquals(40, store.state().proposals.size)
        assertEquals(40, store.state().proposals.map { it.id }.distinct().size)
    }

    @Test
    fun corruptStateIsReportedAndNeverReplacedWithDefaults() = runBlocking {
        stateFile.parentFile?.mkdirs()
        val corrupt = "{broken evolution state".toByteArray(Charsets.UTF_8)
        stateFile.writeBytes(corrupt)
        try {
            store.propose("new proposal", "reason", "change")
            throw AssertionError("Corrupt state was overwritten.")
        } catch (_: MemoryPersistenceException) {
            assertArrayEquals(corrupt, stateFile.readBytes())
        }
    }

    @Test
    fun legacyProposalFieldsAreBoundedAndUnknownStatusFailsClosed() = runBlocking {
        stateFile.parentFile?.mkdirs()
        stateFile.writeText(
            """{"dgmEnabled":true,"rsiEnabled":true,"humanApprovalRequired":true,"sandboxOnly":true,"proposals":[{"id":"legacy-1","title":"TTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTT","rationale":"reason","change":"change","evidence":"","status":"EXECUTED","score":2.0,"createdAt":-5}]}"""
        )
        val proposal = store.state().proposals.single()
        assertEquals(256, proposal.title.length)
        assertEquals("REJECTED", proposal.status)
        assertEquals(1f, proposal.score)
        assertEquals(0L, proposal.createdAt)
    }

    @Test
    fun nonFiniteEvaluationScoreIsRejected() = runBlocking {
        val proposal = store.propose("title", "reason", "change")
        try {
            store.evaluate(proposal.id, Float.NaN, keep = true)
            throw AssertionError("NaN score must not be persisted.")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
        assertFalse(store.state().proposals.single().status == "KEPT")
    }

    @Test
    fun clearFlagsAndProposalStatePersistAtomicallyAcrossCalls() = runBlocking {
        store.updateFlags(dgm = true, rsi = false, approval = true, sandbox = true)
        store.propose("title", "reason", "change")
        val state = store.state()
        assertTrue(state.dgmEnabled)
        assertFalse(state.rsiEnabled)
        assertTrue(state.humanApprovalRequired)
        assertTrue(state.sandboxOnly)
        assertEquals(1, state.proposals.size)
    }
}
