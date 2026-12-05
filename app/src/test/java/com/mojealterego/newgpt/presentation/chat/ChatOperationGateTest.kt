package com.mojealterego.newgpt.presentation.chat

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatOperationGateTest {
    @Test
    fun sendAndClearCannotAcquireAtSameTime() {
        val gate = ChatOperationGate()
        val start = CountDownLatch(1)
        val attempted = CountDownLatch(2)
        val winners = AtomicInteger()
        val threads = listOf(
            Thread {
                start.await()
                if (gate.tryBegin {}) {
                    winners.incrementAndGet()
                    attempted.countDown()
                    attempted.await()
                    gate.finish {}
                } else attempted.countDown()
            },
            Thread {
                start.await()
                if (gate.tryBegin {}) {
                    winners.incrementAndGet()
                    attempted.countDown()
                    attempted.await()
                    gate.finish {}
                } else attempted.countDown()
            }
        )
        threads.forEach(Thread::start)
        start.countDown()
        threads.forEach { it.join(2_000) }
        assertTrue(threads.none { it.isAlive })
        assertEquals(1, winners.get())
        assertFalse(gate.isActive())
    }

    @Test
    fun stateCallbacksAreSerializedWithGateRelease() {
        val gate = ChatOperationGate()
        var loading = false
        assertTrue(gate.tryBegin { loading = true })
        gate.finish { loading = false }
        assertFalse(loading)
        assertTrue(gate.tryBegin { loading = true })
        assertTrue(loading)
        assertTrue(gate.isActive())
    }
}
