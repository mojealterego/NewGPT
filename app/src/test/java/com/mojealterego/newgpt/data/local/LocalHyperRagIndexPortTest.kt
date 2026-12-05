package com.mojealterego.newgpt.data.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class LocalHyperRagIndexPortTest {
    private lateinit var store: LocalRagStore
    private lateinit var index: LocalHyperRagIndexPort

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "rag").deleteRecursively()
        store = LocalRagStore(context)
        index = LocalHyperRagIndexPort(store)
    }

    @Test
    fun retriesUseStableDocumentIdentityAndDoNotDuplicateRows() = runBlocking {
        val payload = """{"documentId":"document-1","name":"offline document","text":"unique hyperrag retry marker"}"""
        val cancellation = WorkloadCancellation { false }

        val first = index.index("scope-a", 7L, payload, cancellation)
        val retry = index.index("scope-a", 7L, payload, cancellation)

        assertEquals(first, retry)
        assertEquals(1, store.count())
        assertEquals(
            "unique hyperrag retry marker",
            store.retrieve("hyperrag retry marker", 1).single().text
        )
    }

    @Test
    fun scopeAndEpochAreIncludedInStableDocumentIdentity() = runBlocking {
        val payload = """{"documentId":"document-1","name":"scoped document","text":"scoped index record"}"""
        val cancellation = WorkloadCancellation { false }

        index.index("scope-a", 7L, payload, cancellation)
        index.index("scope-b", 7L, payload, cancellation)
        index.index("scope-a", 8L, payload, cancellation)

        assertEquals(3, store.count())
    }

    @Test
    fun rejectsMalformedOrUnexpectedPayloadBeforePersistence() = runBlocking {
        val cancellation = WorkloadCancellation { false }
        try {
            index.index("scope-a", 7L, "{invalid", cancellation)
            fail("Malformed JSON must be rejected.")
        } catch (_: IllegalArgumentException) {
            // Expected: malformed JSON is a permanent input error.
        }
        try {
            index.index(
                "scope-a",
                7L,
                """{"documentId":"doc","name":"name","text":"text","unexpected":true}""",
                cancellation
            )
            fail("Unknown JSON fields must be rejected.")
        } catch (_: IllegalArgumentException) {
            // Expected: strict payload schema rejects unknown fields.
        }
        assertEquals(0, store.count())
    }

    @Test
    fun cancellationBeforeIndexingLeavesStoreUnchanged() = runBlocking {
        try {
            index.index(
                "scope-a",
                7L,
                """{"documentId":"doc","name":"name","text":"text"}""",
                WorkloadCancellation { true }
            )
            fail("Pre-cancelled work must not be persisted.")
        } catch (_: CancellationException) {
            // Expected cooperative cancellation.
        }
        assertEquals(0, store.count())
    }
}
