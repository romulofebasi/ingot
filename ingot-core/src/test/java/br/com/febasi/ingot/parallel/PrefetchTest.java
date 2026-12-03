package br.com.febasi.ingot.parallel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** ING-56: work started ahead of the batch that reads it. */
class PrefetchTest {
    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Test
    void eachKeyRunsOnceWhetherStartedOrRead() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        CompletableFuture<String> then = new CompletableFuture<>();
        try (Prefetch p = new Prefetch(Parallel.jobs(4))) {
            p.start("k", null, "https://example.com/a", () -> "v" + runs.incrementAndGet(), then::complete);
            p.start("k", null, "https://example.com/a", () -> "v" + runs.incrementAndGet(), v -> {});
            assertEquals("v1", p.get("k", null, "https://example.com/a", () -> "v" + runs.incrementAndGet()));
            assertEquals("v1", then.get(5, TimeUnit.SECONDS));
            assertEquals("v2", p.get("other", null, "https://example.com/a", () -> "v" + runs.incrementAndGet()),
                    "a key nothing started runs when read");
        }
        assertEquals(2, runs.get());
    }

    @Test
    void aFailureIsThrownUnchangedAndStopsTheChain() {
        IllegalStateException boom = new IllegalStateException("boom");
        AtomicInteger next = new AtomicInteger();
        try (Prefetch p = new Prefetch(Parallel.jobs(4))) {
            p.start("k", null, "u", () -> {
                throw boom;
            }, v -> next.incrementAndGet());
            assertSame(boom, assertThrows(IllegalStateException.class, () -> p.get("k", null, "u", () -> "never")));
            assertSame(boom, assertThrows(IllegalStateException.class, () -> p.get("k", null, "u", () -> "never")));
        }
        assertEquals(0, next.get());
    }

    /**
     * Works started in a random order, each warning, read back by a batch in a fixed order:
     * the warnings come out in the reading order, once each, at every job count.
     */
    @Test
    void warningsAreReplayedInReadingOrderOnce() {
        Random random = new Random(56);
        for (int round = 0; round < 20; round++) {
            List<String> sink = Collections.synchronizedList(new ArrayList<>());
            List<Integer> items = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                items.add(i);
            }
            List<Integer> startOrder = new ArrayList<>(items);
            Collections.shuffle(startOrder, random);
            int jobs = 1 + random.nextInt(4);
            try (Prefetch p = new Prefetch(Parallel.jobs(jobs))) {
                for (int i : startOrder) {
                    int delay = random.nextInt(5);
                    p.start(i, null, "https://h" + (i % 3) + ".example/r" + i, () -> {
                        sleep(delay);
                        Parallel.warn(sink::add, "w" + i);
                        return i;
                    }, v -> {});
                }
                try (Batch<Integer> batch = Parallel.jobs(Integer.MAX_VALUE).start(items, i -> "r" + i,
                        i -> p.get(i, null, "https://h" + (i % 3) + ".example/r" + i, () -> -1))) {
                    for (int i = 0; i < items.size(); i++) {
                        assertEquals(i, batch.get(i));
                    }
                }
                // Read again: nothing is replayed twice.
                for (int i : items) {
                    p.get(i, null, "https://h" + (i % 3) + ".example/r" + i, () -> -1);
                }
            }
            List<String> expected = items.stream().map(i -> "w" + i).toList();
            assertEquals(expected, sink, "round " + round + ", jobs " + jobs);
        }
    }

    @Test
    void aGroupsWarningsComeWithTheFirstKeyRead() throws Exception {
        List<String> sink = new ArrayList<>();
        try (Prefetch p = new Prefetch(Parallel.jobs(2))) {
            CompletableFuture<Object> b = new CompletableFuture<>();
            // b runs first and does the work the group shares, which warns.
            p.start("b", "g", "u", () -> {
                Parallel.warn(sink::add, "shared");
                return "b";
            }, b::complete);
            b.get(5, TimeUnit.SECONDS);
            p.start("other", "h", "u", () -> {
                Parallel.warn(sink::add, "other group");
                return "o";
            }, v -> {});
            assertEquals("a", p.get("a", "g", "u", () -> "a"));
            assertEquals(List.of("shared"), sink, "replayed with a, read first, and not the other group");
            assertEquals("b", p.get("b", "g", "u", () -> "never"));
            assertEquals(List.of("shared"), sink, "not twice");
        }
    }

    @Test
    void workHoldsTheHostPermitsAndOneRepositoryAtATime() {
        AtomicInteger running = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        AtomicInteger sameRepository = new AtomicInteger();
        AtomicInteger peakSameRepository = new AtomicInteger();
        try (Prefetch p = new Prefetch(Parallel.jobs(3))) {
            for (int i = 0; i < 24; i++) {
                String url = "https://example.com/r" + (i % 6);
                int key = i;
                p.start(key, null, url, () -> {
                    peak.accumulateAndGet(running.incrementAndGet(), Math::max);
                    if (url.endsWith("/r0")) {
                        peakSameRepository.accumulateAndGet(sameRepository.incrementAndGet(), Math::max);
                    }
                    sleep(5);
                    if (url.endsWith("/r0")) {
                        sameRepository.decrementAndGet();
                    }
                    running.decrementAndGet();
                    return key;
                }, v -> {});
            }
            for (int i = 0; i < 24; i++) {
                assertEquals(i, (int) p.get(i, null, "https://example.com/r" + (i % 6), () -> -1));
            }
        }
        assertTrue(peak.get() <= 3, "peak " + peak.get());
        assertTrue(peak.get() >= 2, "work runs concurrently, peak " + peak.get());
        assertEquals(1, peakSameRepository.get());
    }

    @Test
    void closeInterruptsRunningWorkAndWaitsForIt() {
        CountDownLatch running = new CountDownLatch(1);
        AtomicInteger interrupted = new AtomicInteger();
        long start = System.nanoTime();
        try (Prefetch p = new Prefetch(Parallel.jobs(2))) {
            p.start("slow", null, "u", () -> {
                running.countDown();
                try {
                    Thread.sleep(60_000);
                } catch (InterruptedException e) {
                    interrupted.incrementAndGet();
                }
                return "done";
            }, v -> {});
            try {
                assertTrue(running.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        assertEquals(1, interrupted.get(), "the work was interrupted, and close waited for it");
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(30));
    }
}
