package br.com.febasi.ingot.parallel;

import br.com.febasi.ingot.IngotException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Work started before the batch that needs it is reached, so that a chain of dependent steps
 * (list a repository's tags, read a manifest, list the tags of what it requires) runs as soon
 * as each step's input is known instead of a level at a time (ING-56, docs/architecture.md,
 * Pipelined resolution).
 *
 * <p>Each piece of work has a key and runs at most once. It holds one of the {@link Parallel}
 * permits of its host while it runs, as a batch item does, and works of one repository URL
 * never overlap. Its result, its failure and the warnings it reported are kept. {@link #get}
 * returns the result or throws the failure unchanged, and replays the warnings into the
 * caller's batch item the first time, so they appear where a sequential run reports them: a
 * caller that reads results in a fixed order sees what a sequential run would, whichever work
 * started first or ran ahead.
 *
 * <p>Works may share a group: work that a source does once for several keys (listing the tags
 * of a repository that holds several packages) reports its warnings in whichever work of the
 * group ran first. Reading a key of a group therefore replays the warnings of every work of
 * the group that ran before it, so they appear with the first key a sequential run reads.
 *
 * <p>Callers that wait in {@link #get} must not hold a permit of the same {@link Parallel}:
 * batches that read through a prefetch use a separate, unbounded {@link Parallel}. Work never
 * waits for a caller, so the permits cannot all end up held by waiters. {@link #close}
 * interrupts every work still running (a git process is killed) and waits until all ended.
 */
public final class Prefetch implements AutoCloseable {
    private final Parallel parallel;
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<Object, Entry> started = new ConcurrentHashMap<>();
    private final Map<String, ReentrantLock> repositories = new ConcurrentHashMap<>();
    private final AtomicLong order = new AtomicLong();
    private volatile boolean closed;

    /** A result or failure, with the warnings reported while it was computed. */
    private record Held(Object value, Throwable error, List<Runnable> notices) {}

    private static final class Entry {
        final String group;
        final CompletableFuture<Held> done = new CompletableFuture<>();
        final AtomicBoolean replayed = new AtomicBoolean();
        /** When the work started running, among all works; {@code Long.MAX_VALUE} until then. */
        volatile long ran = Long.MAX_VALUE;

        Entry(String group) {
            this.group = group;
        }
    }

    /** A prefetch whose work shares the host limits of {@code parallel}. */
    public Prefetch(Parallel parallel) {
        this.parallel = parallel;
    }

    /**
     * Starts {@code work} for {@code key} unless it was started already. {@code url} names the
     * repository it works on, {@code group} the works it shares warnings with, or {@code null}.
     * When it succeeds, {@code then} runs with its result, typically to start the next step.
     * Does nothing once closed.
     */
    public <R> void start(Object key, String group, String url, Supplier<R> work, Consumer<R> then) {
        Entry e = entry(key, group, url, work);
        e.done.thenAccept(h -> {
            if (h.error() != null || closed) {
                return;
            }
            try {
                @SuppressWarnings("unchecked")
                R value = (R) h.value();
                then.accept(value);
            } catch (RuntimeException ignored) {
                // Only a guess at what comes next: a read that needs it starts it again and fails there.
            }
        });
    }

    /**
     * The result of {@code key}'s work, starting it now if nothing started it: waits for it,
     * replays its warnings (and those of its group that ran before it) the first time, and
     * throws its failure unchanged. {@code group} and {@code url} are as for {@link #start}.
     */
    public <R> R get(Object key, String group, String url, Supplier<R> work) {
        Entry e = entry(key, group, url, work);
        Held h;
        try {
            h = e.done.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IngotException("interrupted while waiting for " + key, ex);
        } catch (ExecutionException ex) {
            throw new IllegalStateException(ex.getCause());
        }
        replay(e);
        if (h.error() != null) {
            throw rethrow(h.error());
        }
        @SuppressWarnings("unchecked")
        R value = (R) h.value();
        return value;
    }

    /** Replays the warnings of {@code e}, and of the works of its group that ran before it, once each. */
    private void replay(Entry e) {
        List<Entry> due = new ArrayList<>();
        if (e.group == null) {
            due.add(e);
        } else {
            for (Entry other : started.values()) {
                if (e.group.equals(other.group) && other.done.isDone() && other.ran <= e.ran) {
                    due.add(other);
                }
            }
            due.sort(Comparator.comparingLong(x -> x.ran));
        }
        for (Entry d : due) {
            if (d.replayed.compareAndSet(false, true)) {
                for (Runnable n : d.done.join().notices()) {
                    if (Parallel.NOTICES.isBound()) {
                        Parallel.NOTICES.get().add(n);
                    } else {
                        n.run();
                    }
                }
            }
        }
    }

    private <R> Entry entry(Object key, String group, String url, Supplier<R> work) {
        Entry fresh = new Entry(group);
        Entry e = started.putIfAbsent(key, fresh);
        if (e != null) {
            return e;
        }
        try {
            if (closed) {
                throw new RejectedExecutionException();
            }
            threads.execute(() -> run(fresh, url, work));
        } catch (RejectedExecutionException ex) {
            fresh.done.complete(new Held(null, new IngotException("cancelled before " + key + " started"), List.of()));
        }
        return fresh;
    }

    private <R> void run(Entry e, String url, Supplier<R> work) {
        ReentrantLock repository = repositories.computeIfAbsent(url, u -> new ReentrantLock());
        Semaphore permits = parallel.permits(url);
        List<Runnable> notices = new ArrayList<>();
        Held held;
        try {
            repository.lockInterruptibly();
            try {
                permits.acquire();
                try {
                    e.ran = order.incrementAndGet();
                    Object[] result = new Object[1];
                    ScopedValue.where(Parallel.NOTICES, notices).run(() -> result[0] = work.get());
                    held = new Held(result[0], null, notices);
                } catch (Throwable t) {
                    held = new Held(null, t, notices);
                } finally {
                    permits.release();
                }
            } finally {
                repository.unlock();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            held = new Held(null, new IngotException("interrupted while waiting to run", ex), notices);
        }
        e.done.complete(held);
    }

    private static RuntimeException rethrow(Throwable t) {
        if (t instanceof RuntimeException r) {
            throw r;
        }
        if (t instanceof Error err) {
            throw err;
        }
        throw new IllegalStateException(t);
    }

    /** Cancels the work still running or waiting and waits for every one to end. */
    @Override
    public void close() {
        closed = true;
        threads.shutdownNow();
        threads.close();
        for (Entry e : started.values()) {
            e.done.complete(new Held(null, new IngotException("cancelled"), List.of()));
        }
    }
}
