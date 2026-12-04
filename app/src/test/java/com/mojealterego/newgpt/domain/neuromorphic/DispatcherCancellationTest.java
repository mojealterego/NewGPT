package com.mojealterego.newgpt.domain.neuromorphic;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.concurrent.*;
public class DispatcherCancellationTest {
 @Test public void cancelledQueuedJobReleasesCapacity() throws Exception {
  CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
  try (VirtualDeadlineDispatcher d = new VirtualDeadlineDispatcher(1)) {
   d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 0, 10000, () -> {
    started.countDown(); release.await(); return 1;
   });
   assertTrue(started.await(5, TimeUnit.SECONDS));
   CompletableFuture<?> queued = d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 1, 10000, () -> 2);
   assertTrue(queued.cancel(false));
   assertEquals(0, d.pendingJobs());
   var replacement = d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 2, 10000, () -> 3);
   release.countDown();
   assertEquals(Integer.valueOf(3), replacement.get(5, TimeUnit.SECONDS).value);
  } finally { release.countDown(); }
 }


 @Test public void cancelledRunningJobNeverPublishesLateValue() throws Exception {
  CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1), finished = new CountDownLatch(1);
  try (VirtualDeadlineDispatcher d = new VirtualDeadlineDispatcher(2)) {
   CompletableFuture<VirtualDeadlineDispatcher.Receipt<Integer>> running =
    d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 0, 10000, () -> {
     started.countDown();
     try { release.await(); return 42; } finally { finished.countDown(); }
    });
   assertTrue(started.await(5, TimeUnit.SECONDS));
   assertTrue(running.cancel(false));
   release.countDown();
   assertTrue(finished.await(5, TimeUnit.SECONDS));
   assertTrue(running.isCancelled());
   assertEquals(0, d.pendingJobs());
  } finally { release.countDown(); }
 }

 @Test public void closeCompletesRunningJobAsCancelled() throws Exception {
  CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
  VirtualDeadlineDispatcher d = new VirtualDeadlineDispatcher(2);
  CompletableFuture<VirtualDeadlineDispatcher.Receipt<Integer>> running =
   d.submit(VirtualDeadlineDispatcher.Lane.E_BACKGROUND, 0, 10000, () -> {
    started.countDown();
    release.await();
    return 7;
   });
  try {
   assertTrue(started.await(5, TimeUnit.SECONDS));
   d.close();
   assertEquals(VirtualDeadlineDispatcher.Outcome.CANCELLED,
    running.get(5, TimeUnit.SECONDS).outcome);
  } finally {
   release.countDown();
   d.close();
  }
 }


 @Test public void taskFailureDoesNotKillWorkerOrLeakCapacity() throws Exception {
  try (VirtualDeadlineDispatcher d = new VirtualDeadlineDispatcher(1)) {
   CompletableFuture<VirtualDeadlineDispatcher.Receipt<Integer>> failed =
    d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 0, 1000, () -> {
     throw new IllegalStateException("simulated task failure");
    });
   try {
    failed.get(5, TimeUnit.SECONDS);
    fail("task exception must propagate through the future");
   } catch (ExecutionException expected) {
    assertTrue(expected.getCause() instanceof IllegalStateException);
   }
   assertEquals(0, d.pendingJobs());
   CompletableFuture<VirtualDeadlineDispatcher.Receipt<Integer>> recovered =
    d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 1, 1000, () -> 9);
   VirtualDeadlineDispatcher.Receipt<Integer> receipt = recovered.get(5, TimeUnit.SECONDS);
   assertEquals(Integer.valueOf(9), receipt.value);
   assertEquals(VirtualDeadlineDispatcher.Outcome.COMPLETE, receipt.outcome);
  }
 }


 @Test public void backgroundLaneProgressesWhileCriticalLaneIsBlocked() throws Exception {
  CountDownLatch criticalStarted = new CountDownLatch(1), releaseCritical = new CountDownLatch(1);
  try (VirtualDeadlineDispatcher d = new VirtualDeadlineDispatcher(2)) {
   CompletableFuture<?> blocked = d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 0, 10000, () -> {
    criticalStarted.countDown(); releaseCritical.await(); return 1;
   });
   assertTrue(criticalStarted.await(5, TimeUnit.SECONDS));
   CompletableFuture<VirtualDeadlineDispatcher.Receipt<Integer>> background =
    d.submit(VirtualDeadlineDispatcher.Lane.E_BACKGROUND, 1, 10000, () -> 5);
   assertEquals(Integer.valueOf(5), background.get(5, TimeUnit.SECONDS).value);
   releaseCritical.countDown();
   assertEquals(Integer.valueOf(1), blocked.get(5, TimeUnit.SECONDS).value);
  } finally { releaseCritical.countDown(); }
 }

 @Test public void invalidCapacityAndBudgetAreRejected() {
  try {
   new VirtualDeadlineDispatcher(0);
   fail("zero capacity must be rejected");
  } catch (IllegalArgumentException expected) { }
  try (VirtualDeadlineDispatcher d = new VirtualDeadlineDispatcher(1)) {
   try {
    d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, -1, 10, () -> 1);
    fail("negative deadline must be rejected");
   } catch (IllegalArgumentException expected) { }
   try {
    d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 0, Double.NaN, () -> 1);
    fail("non-finite budget must be rejected");
   } catch (IllegalArgumentException expected) { }
  }
 }

 @Test public void overBudgetTaskReturnsLateWithoutValue() throws Exception {
  try (VirtualDeadlineDispatcher d = new VirtualDeadlineDispatcher(1)) {
   CompletableFuture<VirtualDeadlineDispatcher.Receipt<Integer>> future =
    d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 7, 0.05, () -> {
     Thread.sleep(15);
     return 99;
    });
   VirtualDeadlineDispatcher.Receipt<Integer> receipt = future.get(5, TimeUnit.SECONDS);
   assertEquals(VirtualDeadlineDispatcher.Outcome.LATE, receipt.outcome);
   assertNull("late value must not be published", receipt.value);
   assertTrue("elapsed time must exceed the configured budget", receipt.elapsedMs > 0.05);
  }
 }

 @Test public void queuedJobsRunByEarliestVirtualDeadline() throws Exception {
  CountDownLatch firstStarted = new CountDownLatch(1), releaseFirst = new CountDownLatch(1);
  java.util.List<Integer> executionOrder = new java.util.concurrent.CopyOnWriteArrayList<>();
  try (VirtualDeadlineDispatcher d = new VirtualDeadlineDispatcher(3)) {
   CompletableFuture<?> first = d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 0, 10000, () -> {
    executionOrder.add(0);
    firstStarted.countDown();
    releaseFirst.await();
    return 0;
   });
   assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
   CompletableFuture<?> later = d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 20, 10000, () -> {
    executionOrder.add(20); return 20;
   });
   CompletableFuture<?> earlier = d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 10, 10000, () -> {
    executionOrder.add(10); return 10;
   });
   releaseFirst.countDown();
   first.get(5, TimeUnit.SECONDS);
   earlier.get(5, TimeUnit.SECONDS);
   later.get(5, TimeUnit.SECONDS);
   assertEquals(java.util.Arrays.asList(0, 10, 20), executionOrder);
  } finally { releaseFirst.countDown(); }
 }


 @Test public void equalDeadlinesPreserveSubmissionOrder() throws Exception {
  CountDownLatch runningStarted = new CountDownLatch(1), releaseRunning = new CountDownLatch(1);
  java.util.List<Integer> order = new java.util.concurrent.CopyOnWriteArrayList<>();
  try (VirtualDeadlineDispatcher d = new VirtualDeadlineDispatcher(3)) {
   CompletableFuture<?> running = d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 0, 10000, () -> {
    runningStarted.countDown(); releaseRunning.await(); order.add(0); return 0;
   });
   assertTrue(runningStarted.await(5, TimeUnit.SECONDS));
   CompletableFuture<?> first = d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 55, 10000, () -> { order.add(1); return 1; });
   CompletableFuture<?> second = d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 55, 10000, () -> { order.add(2); return 2; });
   CompletableFuture<?> third = d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 55, 10000, () -> { order.add(3); return 3; });
   releaseRunning.countDown();
   running.get(5, TimeUnit.SECONDS); first.get(5, TimeUnit.SECONDS);
   second.get(5, TimeUnit.SECONDS); third.get(5, TimeUnit.SECONDS);
   assertEquals(java.util.Arrays.asList(0, 1, 2, 3), order);
  } finally { releaseRunning.countDown(); }
 }

 @Test public void queueLimitRejectsOverflowAndCancellationReopensSlot() throws Exception {
  CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
  try (VirtualDeadlineDispatcher d = new VirtualDeadlineDispatcher(2)) {
   CompletableFuture<?> running = d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 0, 10000, () -> {
    started.countDown(); release.await(); return 0;
   });
   assertTrue(started.await(5, TimeUnit.SECONDS));
   CompletableFuture<?> queued1 = d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 1, 10000, () -> 1);
   CompletableFuture<?> queued2 = d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 2, 10000, () -> 2);
   try {
    d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 3, 10000, () -> 3);
    fail("queue overflow must be rejected");
   } catch (RejectedExecutionException expected) { }
   assertTrue(queued1.cancel(false));
   CompletableFuture<?> replacement = d.submit(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 4, 10000, () -> 4);
   release.countDown();
   running.get(5, TimeUnit.SECONDS); queued2.get(5, TimeUnit.SECONDS);
   replacement.get(5, TimeUnit.SECONDS);
   assertEquals(0, d.pendingJobs());
  } finally { release.countDown(); }
 }

 @Test public void closeRejectsQueuedWorkAndFutureSubmissions() throws Exception {
  CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
  VirtualDeadlineDispatcher d = new VirtualDeadlineDispatcher(2);
  try {
   d.submit(VirtualDeadlineDispatcher.Lane.E_BACKGROUND, 0, 10000, () -> {
    started.countDown(); release.await(); return 0;
   });
   assertTrue(started.await(5, TimeUnit.SECONDS));
   CompletableFuture<?> queued = d.submit(VirtualDeadlineDispatcher.Lane.E_BACKGROUND, 1, 10000, () -> 1);
   d.close();
   try {
    queued.get(5, TimeUnit.SECONDS);
    fail("queued work must be rejected when closed");
   } catch (ExecutionException expected) {
    assertTrue(expected.getCause() instanceof RejectedExecutionException);
   }
   try {
    d.submit(VirtualDeadlineDispatcher.Lane.E_BACKGROUND, 2, 10000, () -> 2);
    fail("closed dispatcher must reject submissions");
   } catch (RejectedExecutionException expected) { }
   assertEquals(0, d.pendingJobs());
  } finally { release.countDown(); d.close(); }
 }


 @Test public void cancellingRunningCancellableTaskSignalsCooperativeStop() throws Exception {
  CountDownLatch started = new CountDownLatch(1), observed = new CountDownLatch(1);
  try (VirtualDeadlineDispatcher d = new VirtualDeadlineDispatcher(2)) {
   CompletableFuture<VirtualDeadlineDispatcher.Receipt<Integer>> running =
    d.submitCancellable(VirtualDeadlineDispatcher.Lane.P_CRITICAL, 0, 10000, cancellation -> {
     started.countDown();
     while (!cancellation.isCancellationRequested()) Thread.sleep(2);
     observed.countDown();
     return 17;
    });
   assertTrue(started.await(5, TimeUnit.SECONDS));
   assertTrue(running.cancel(false));
   assertTrue("task must observe cancellation without relying on thread interruption",
    observed.await(5, TimeUnit.SECONDS));
   assertTrue(running.isCancelled());
  }
 }
}
