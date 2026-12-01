package com.mojealterego.newgpt

import com.mojealterego.newgpt.domain.neuromorphic.OmegaXNeuromorphicVArch
import com.mojealterego.newgpt.domain.neuromorphic.VirtualDeadlineDispatcher
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class NeuromorphicVArchTest {
    private val telemetry = OmegaXNeuromorphicVArch.Telemetry(0.75, 3.2, 0.8)

    @Test fun resultContains36FiniteSignalsAndTypedSubvectors() {
        val engine = OmegaXNeuromorphicVArch(
            200.0, 16, 0.05, OmegaXNeuromorphicVArch.Mode.STATELESS_FRAME)
        val frame = engine.execute(DoubleArray(16) { 0.35 }, telemetry, "session:a", 0)
        assertEquals(OmegaXNeuromorphicVArch.Status.COMMIT_NEUROMORPHIC_VARCH, frame.status)
        assertEquals(36, frame.combined().size)
        assertEquals(6, frame.logic.size)
        assertEquals(10, frame.graphics.size)
        assertEquals(8, frame.physics.size)
        assertTrue(frame.combined().all { it.isFinite() })
    }

    @Test fun r3memIsIsolatedByScopeAndEpoch() {
        val engine = OmegaXNeuromorphicVArch(
            200.0, 8, 0.05, OmegaXNeuromorphicVArch.Mode.STATELESS_FRAME)
        val signals = DoubleArray(16) { 0.15 }
        assertEquals(OmegaXNeuromorphicVArch.Status.COMMIT_NEUROMORPHIC_VARCH,
            engine.execute(signals, telemetry, "a", 0).status)
        assertEquals(OmegaXNeuromorphicVArch.Status.COMMIT_R3MEM,
            engine.execute(signals, telemetry, "a", 0).status)
        assertEquals(OmegaXNeuromorphicVArch.Status.COMMIT_NEUROMORPHIC_VARCH,
            engine.execute(signals, telemetry, "b", 0).status)
        assertEquals(OmegaXNeuromorphicVArch.Status.COMMIT_NEUROMORPHIC_VARCH,
            engine.execute(signals, telemetry, "a", 1).status)
    }

    @Test fun persistentStateDoesNotCrossTenantsOrCausalEpochs() {
        val engine = OmegaXNeuromorphicVArch(
            200.0, 8, 0.05, OmegaXNeuromorphicVArch.Mode.STATEFUL)
        val signals = DoubleArray(16) { 0.25 }
        engine.execute(signals, telemetry, "tenant:a", 7)
        try {
            engine.execute(signals, telemetry, "tenant:b", 7)
            fail("Cross-scope stateful execution must fail")
        } catch (_: IllegalArgumentException) { }
        try {
            engine.execute(signals, telemetry, "tenant:a", 8)
            fail("Cross-epoch stateful execution must fail")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun closingDispatcherSuppressesInflightResults() {
        val dispatcher = VirtualDeadlineDispatcher(2)
        val started = CountDownLatch(1)
        val release = AtomicBoolean(false)
        val result = dispatcher.submit(
            VirtualDeadlineDispatcher.Lane.P_CRITICAL, 100, 1000.0
        ) {
            started.countDown()
            while (!release.get()) Thread.onSpinWait()
            123
        }
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS))
            dispatcher.close()
            val receipt = result.get(2, TimeUnit.SECONDS)
            assertEquals(VirtualDeadlineDispatcher.Outcome.CANCELLED, receipt.outcome)
            assertNull(receipt.value)
        } finally {
            release.set(true)
            dispatcher.close()
        }
    }
}
