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
}
