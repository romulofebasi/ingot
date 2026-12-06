package br.com.febasi.ingot.parallel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.function.Function;

/**
 * Items started by {@link Parallel#start}, read back in their original order.
 *
 * <p>Reading item {@code i} waits for it alone; its warnings are replayed by {@link #report}
 * and its result or failure is returned by {@link #value}. A caller that walks the items in
 * order and stops at the first failure therefore sees exactly what a sequential run would:
 * the same values, the same warnings in the same order, and the failure of the lowest item,
 * whichever item happened to fail first in time. {@link #close} interrupts every item still
 * running (a git process is killed, a wait for a lock is abandoned) and waits until all have
 * ended, so nothing outlives the batch.
 *
 * <p>At one job no thread is started: each item runs on the reading thread when it is read,
 * after every earlier item, which is a plain sequential run.
 */
public final class Batch<R> implements AutoCloseable {
    private sealed interface Outcome<R> {
        List<Runnable> notices();
    }

    private record Done<R>(R value, List<Runnable> notices) implements Outcome<R> {}

    private record Failed<R>(Throwable error, List<Runnable> notices) implements Outcome<R> {}

    /** Not run: an earlier item of the same repository failed, or the batch was closed. */
    private record Skipped<R>(List<Runnable> notices) implements Outcome<R> {}

    private final List<CompletableFuture<Outcome<R>>> slots = new ArrayList<>();
    private final boolean[] reported;
    private final ExecutorService executor;
    /** At one job, the work of each item not run yet; it runs on the reading thread when read. */
    private final Runnable[] pending;

    <T> Batch(Parallel parallel, List<T> items, Function<? super T, String> url, Function<? super T, ? extends R> work) {
        reported = new boolean[items.size()];
        Map<String, List<Integer>> groups = new LinkedHashMap<>();
        for (int i = 0; i < items.size(); i++) {
            slots.add(new CompletableFuture<>());
            groups.computeIfAbsent(url.apply(items.get(i)), k -> new ArrayList<>()).add(i);
        }
        if (parallel.jobs() == 1) {
            executor = null;
            pending = new Runnable[items.size()];
            for (List<Integer> g : groups.values()) {
                boolean[] failed = {false};
                for (int i : g) {
                    pending[i] = () -> runItem(i, items.get(i), work, null, failed);
                }
            }
            return;
        }
        pending = null;
        executor = items.isEmpty() ? null : Threads.perTask();
        for (Map.Entry<String, List<Integer>> g : groups.entrySet()) {
            Semaphore permits = parallel.permits(g.getKey());
            executor.execute(() -> {
                boolean[] failed = {false};
                for (int i : g.getValue()) {
                    runItem(i, items.get(i), work, permits, failed);
                }
            });
        }
    }

    /**
     * Runs item {@code i} unless an earlier item of its repository failed ({@code failed}) or
     * the batch is being closed. {@code permits} is null when the reading thread runs it.
     */
    private <T> void runItem(int i, T item, Function<? super T, ? extends R> work, Semaphore permits, boolean[] failed) {
        if (failed[0] || permits != null && Thread.currentThread().isInterrupted()) {
            slots.get(i).complete(new Skipped<>(List.of()));
            return;
        }
        if (permits != null) {
            try {
                permits.acquire();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                slots.get(i).complete(new Skipped<>(List.of()));
                failed[0] = true;
                return;
            }
        }
        List<Runnable> notices = new ArrayList<>();
        try {
            Object[] result = new Object[1];
            Parallel.withNotices(notices, () -> result[0] = work.apply(item));
            @SuppressWarnings("unchecked")
            R value = (R) result[0];
            slots.get(i).complete(new Done<>(value, notices));
        } catch (Throwable t) {
            slots.get(i).complete(new Failed<>(t, notices));
            failed[0] = true;
        } finally {
            if (permits != null) {
                permits.release();
            }
        }
    }

    private Outcome<R> await(int i) {
        if (pending != null) {
            // One job: run every item up to i, in order, here.
            for (int k = 0; k <= i; k++) {
                Runnable r = pending[k];
                pending[k] = null;
                if (r != null) {
                    r.run();
                }
            }
        }
        return slots.get(i).join();
    }

    public int size() {
        return slots.size();
    }

    /**
     * Waits for item {@code i} and replays the warnings it reported, once. Call it where a
     * sequential run would have done the item's work, so warnings keep their order.
     */
    public void report(int i) {
        Outcome<R> o = await(i);
        if (!reported[i]) {
            reported[i] = true;
            o.notices().forEach(Runnable::run);
        }
    }

    /** Waits for item {@code i} and returns its result, or throws its failure unchanged. */
    public R value(int i) {
        // An instanceof chain, not a pattern switch: the core compiles for Java 17 (ADR-0031).
        Outcome<R> o = await(i);
        if (o instanceof Done<R> d) {
            return d.value();
        }
        if (o instanceof Failed<R> f) {
            throw rethrow(f.error());
        }
        if (o instanceof Skipped<R>) {
            throw new IllegalStateException("item " + i + " was not run: an earlier item of its repository "
                    + "failed or the batch was closed, so a caller reading in order never reaches it");
        }
        throw new AssertionError(o);
    }

    /** {@link #report} then {@link #value}. */
    public R get(int i) {
        report(i);
        return value(i);
    }

    private static RuntimeException rethrow(Throwable t) {
        if (t instanceof RuntimeException r) {
            throw r;
        }
        if (t instanceof Error e) {
            throw e;
        }
        throw new IllegalStateException(t);
    }

    /** Cancels the items still running and waits for every one to end. */
    @Override
    public void close() {
        if (executor != null) {
            executor.shutdownNow();
            Threads.close(executor);
        }
    }
}
