package com.mojealterego.newgpt.domain.neuromorphic;

import java.util.Comparator;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;\nimport java.util.concurrent.atomic.AtomicBoolean;

/**
 * Two bounded admission domains (P-critical and E-background), each with an independent worker.
 * Priority is a virtual deadline, not preemptive CPU scheduling. Jobs must be bounded and
 * cooperatively cancellable. Closing the dispatcher suppresses uncommitted in-flight results.
 */
public final class VirtualDeadlineDispatcher implements AutoCloseable {
    public enum Lane { P_CRITICAL, E_BACKGROUND }
    public enum Outcome { COMPLETE, LATE, CANCELLED }\n\n    /** Cooperative cancellation signal for work that can stop before publishing side effects. */\n    @FunctionalInterface public interface CancellationSignal { boolean isCancellationRequested(); }\n    @FunctionalInterface public interface CancellableTask<T> { T call(CancellationSignal cancellation) throws Exception; }

    public static final class Receipt<T> {
        public final Outcome outcome;
        public final T value;
        public final double elapsedMs;
        public final long virtualDeadlineUs;
        private Receipt(Outcome outcome, T value, double elapsedMs, long deadline) {
            this.outcome = outcome;
            this.value = value;
            this.elapsedMs = elapsedMs;
            this.virtualDeadlineUs = deadline;
        }
    }

    private static final class Work<T> {
        final Lane lane;
        final long order;
        final long deadline;
        final long budgetNs;
        final CancellableTask<T> task;
        final AtomicBoolean cancellationRequested = new AtomicBoolean(false);
        final CompletableFuture<Receipt<T>> result = new CompletableFuture<>();
        Work(Lane lane, long order, long deadline, long budgetNs, CancellableTask<T> task) {
            this.lane = lane;
            this.order = order;
            this.deadline = deadline;
            this.budgetNs = budgetNs;
            this.task = task;
        }
    }

    private static final Comparator<Work<?>> ORDER = (a, b) -> {
        int compare = Long.compare(a.deadline, b.deadline);
        return compare == 0 ? Long.compare(a.order, b.order) : compare;
    };
    private final PriorityBlockingQueue<Work<?>> pQueue = new PriorityBlockingQueue<>(16, ORDER);
    private final PriorityBlockingQueue<Work<?>> eQueue = new PriorityBlockingQueue<>(16, ORDER);
    private final Set<Work<?>> inFlight = ConcurrentHashMap.newKeySet();
    private final AtomicInteger pending = new AtomicInteger();
    private final AtomicLong sequence = new AtomicLong();
    private final int maxPending;
    private final Thread criticalWorker, backgroundWorker;
    private volatile boolean closed;

    public VirtualDeadlineDispatcher(int maxPending) {
        if (maxPending < 1 || maxPending > 1024)
            throw new IllegalArgumentException("maxPending must be in [1,1024]");
        this.maxPending = maxPending;
        criticalWorker = new Thread(() -> runLoop(pQueue), "omega-varch-critical");
        backgroundWorker = new Thread(() -> runLoop(eQueue), "omega-varch-background");
        criticalWorker.setDaemon(true);
        backgroundWorker.setDaemon(true);
        criticalWorker.start();
        backgroundWorker.start();
    }

    public <T> CompletableFuture<Receipt<T>> submit(
            Lane lane, long virtualDeadlineUs, double budgetMs, Callable<T> task) {
        Objects.requireNonNull(task, "task");
        return submitCancellable(lane, virtualDeadlineUs, budgetMs, ignored -> task.call());
    }

    public synchronized <T> CompletableFuture<Receipt<T>> submitCancellable(
            Lane lane, long virtualDeadlineUs, double budgetMs, CancellableTask<T> task) {
        Objects.requireNonNull(lane, "lane");
        Objects.requireNonNull(task, "task");
        if (virtualDeadlineUs < 0 || !Double.isFinite(budgetMs) ||
                budgetMs < 0.05 || budgetMs > 60_000.0)
            throw new IllegalArgumentException("Invalid virtual deadline or budget");
        while (true) {
            int current = pending.get();
            if (closed || current >= maxPending)
                throw new RejectedExecutionException("Dispatcher closed or queue full");
            if (pending.compareAndSet(current, current + 1)) break;
        }
        Work<T> item = new Work<>(lane, sequence.incrementAndGet(), virtualDeadlineUs,
                (long) (budgetMs * 1_000_000.0), task);
        if (closed) {
            pending.decrementAndGet();
            throw new RejectedExecutionException("Dispatcher closed");
        }
        boolean accepted = (lane == Lane.P_CRITICAL ? pQueue : eQueue).offer(item);
        if (!accepted) {
            pending.decrementAndGet();
            throw new RejectedExecutionException("Dispatcher rejected the job");
        }
        item.result.whenComplete((receipt, failure) -> {
            if (item.result.isCancelled()) {
                item.cancellationRequested.set(true);
                PriorityBlockingQueue<Work<?>> queue = lane == Lane.P_CRITICAL ? pQueue : eQueue;
                if (queue.remove(item)) pending.decrementAndGet();
            }
        });
        return item.result;
    }

    private void runLoop(PriorityBlockingQueue<Work<?>> queue) {
        while (!closed || !queue.isEmpty()) {
            try {
                Work<?> item = queue.poll(100, TimeUnit.MILLISECONDS);
                if (item == null) continue;
                pending.decrementAndGet();
                inFlight.add(item);
                try {
                    if (closed) cancelInFlight(item);
                    else runItem(item);
                } finally {
                    inFlight.remove(item);
                }
                if (!closed) Thread.interrupted();
            } catch (InterruptedException interrupted) {
                if (closed) break;
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private static <T> void cancelInFlight(Work<T> item) {
        item.cancellationRequested.set(true);\n        item.result.complete(new Receipt<>(Outcome.CANCELLED, null, 0.0, item.deadline));
    }

    private <T> void runItem(Work<T> item) {
        if (item.result.isCancelled()) return;
        long started = System.nanoTime();
        try {
            T value = item.task.call(() -> item.cancellationRequested.get() || closed || item.result.isCancelled());
            long elapsed = System.nanoTime() - started;
            boolean cancelled = closed || item.result.isCancelled();
            item.result.complete(new Receipt<>(
                    cancelled ? Outcome.CANCELLED :
                        (elapsed > item.budgetNs ? Outcome.LATE : Outcome.COMPLETE),
                    cancelled || elapsed > item.budgetNs ? null : value,
                    elapsed / 1_000_000.0, item.deadline));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            item.result.complete(new Receipt<>(Outcome.CANCELLED, null,
                    (System.nanoTime() - started) / 1_000_000.0, item.deadline));
        } catch (Throwable failure) {
            if (closed) cancelInFlight(item);
            else item.result.completeExceptionally(failure);
        }
    }

    public int pendingJobs() { return pending.get(); }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        rejectQueued(pQueue);
        rejectQueued(eQueue);
        // Task bodies may ignore interruption, but no stale completed result can be published.
        for (Work<?> item : inFlight) cancelInFlight(item);
        criticalWorker.interrupt();
        backgroundWorker.interrupt();
    }

    private void rejectQueued(PriorityBlockingQueue<Work<?>> queue) {
        Work<?> item;
        while ((item = queue.poll()) != null) {
            pending.decrementAndGet();
            item.result.completeExceptionally(new RejectedExecutionException("Dispatcher closed"));
        }
    }
}
