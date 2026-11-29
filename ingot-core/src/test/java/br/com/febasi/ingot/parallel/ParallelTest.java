package br.com.febasi.ingot.parallel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** ING-28: the bounded, order-preserving batches behind parallel resolution. */
class ParallelTest {
    private record Item(String url, int n) {}

    private static List<Item> items(String url, int count) {
        List<Item> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            out.add(new Item(url + "/r" + i, i));
        }
        return out;
    }

    @Test
    void jobsComeFromIngotJobs() {
        assertEquals(Parallel.DEFAULT_JOBS, Parallel.fromEnvironment(Map.of()).jobs());
        assertEquals(Parallel.DEFAULT_JOBS, Parallel.fromEnvironment(Map.of("INGOT_JOBS", " ")).jobs());
        assertEquals(3, Parallel.fromEnvironment(Map.of("INGOT_JOBS", "3")).jobs());
        for (String bad : List.of("0", "-2", "many", "2.5")) {
            IngotException e = assertThrows(IngotException.class, () -> Parallel.fromEnvironment(Map.of("INGOT_JOBS", bad)));
            assertEquals("INGOT_JOBS must be a whole number of at least 1 (concurrent git operations per host), not \"" + bad + "\"",
                    e.getMessage());
        }
    }

    @Test
    void hostsAreReadFromEveryGitUrlForm() {
        assertEquals("github.com", Parallel.host("https://github.com/acme/money.git"));
        assertEquals("github.com", Parallel.host("https://token@GitHub.com:443/acme/money.git"));
        assertEquals("gitlab.example.com", Parallel.host("ssh://git@gitlab.example.com:2222/acme/money.git"));
        assertEquals("github.com", Parallel.host("git@github.com:acme/money.git"));
        assertEquals("example.com", Parallel.host("git://example.com/money"));
        assertEquals("", Parallel.host("file:///tmp/repos/money"));
        assertEquals("", Parallel.host("/tmp/repos/money"));
        assertEquals("", Parallel.host("C:/repos/money"));
    }

    @Test
    void resultsComeBackInItemOrderWhateverFinishesFirst() {
        List<Item> in = items("https://a.example", 6);
        try (Batch<Integer> b = Parallel.jobs(6).start(in, Item::url, it -> {
            sleep(60 - 10 * it.n());
            return it.n() * 10;
        })) {
            for (int i = 0; i < in.size(); i++) {
                assertEquals(i * 10, b.get(i));
            }
        }
    }

    @Test
    void theLowestFailingItemWinsEvenWhenALaterOneFailedFirst() {
        CountDownLatch laterFailed = new CountDownLatch(1);
        List<Item> in = items("https://a.example", 3);
        try (Batch<Integer> b = Parallel.jobs(3).start(in, Item::url, it -> {
            if (it.n() == 2) {
                laterFailed.countDown();
                throw new IngotException("item 2 failed");
            }
            if (it.n() == 0) {
                await(laterFailed);
                throw new IngotException("item 0 failed");
            }
            return it.n();
        })) {
            IngotException e = assertThrows(IngotException.class, () -> b.get(0));
            assertEquals("item 0 failed", e.getMessage());
            assertEquals(1, b.get(1));
        }
    }

    @Test
    void warningsAreReplayedInItemOrder() {
        List<String> out = Collections.synchronizedList(new ArrayList<>());
        List<Item> in = items("https://a.example", 4);
        try (Batch<Integer> b = Parallel.jobs(4).start(in, Item::url, it -> {
            sleep(40 - 10 * it.n());
            Parallel.warn(out::add, "warning " + it.n());
            return it.n();
        })) {
            for (int i = 0; i < in.size(); i++) {
                b.get(i);
            }
            b.get(2);
        }
        assertEquals(List.of("warning 0", "warning 1", "warning 2", "warning 3"), out);
    }

    @Test
    void outsideABatchWarningsGoStraightToTheSink() {
        List<String> out = new ArrayList<>();
        Parallel.warn(out::add, "now");
        assertEquals(List.of("now"), out);
    }

    @Test
    void itemsOfOneRepositoryRunInOrderAndStopAtTheFirstFailure() {
        List<Item> in = List.of(new Item("u", 0), new Item("u", 1), new Item("u", 2), new Item("u", 3));
        AtomicInteger running = new AtomicInteger();
        List<Integer> ran = Collections.synchronizedList(new ArrayList<>());
        try (Batch<Integer> b = Parallel.jobs(4).start(in, Item::url, it -> {
            assertEquals(1, running.incrementAndGet());
            sleep(10);
            ran.add(it.n());
            running.decrementAndGet();
            if (it.n() == 2) {
                throw new IngotException("item 2 failed");
            }
            return it.n();
        })) {
            assertEquals(0, b.get(0));
            assertEquals(1, b.get(1));
            assertEquals("item 2 failed", assertThrows(IngotException.class, () -> b.get(2)).getMessage());
            assertThrows(IllegalStateException.class, () -> b.value(3));
        }
        assertEquals(List.of(0, 1, 2), ran);
    }

    @Test
    void atMostJobsItemsRunAtOnceForOneHostAndHostsDoNotShareTheLimit() {
        Map<String, AtomicInteger> running = new ConcurrentHashMap<>();
        Map<String, AtomicInteger> peak = new ConcurrentHashMap<>();
        AtomicInteger total = new AtomicInteger();
        AtomicInteger totalPeak = new AtomicInteger();
        List<Item> in = new ArrayList<>(items("https://a.example", 8));
        in.addAll(items("ssh://git@b.example", 8));
        try (Batch<Integer> b = Parallel.jobs(2).start(in, Item::url, it -> {
            String host = Parallel.host(it.url());
            int now = running.computeIfAbsent(host, h -> new AtomicInteger()).incrementAndGet();
            peak.computeIfAbsent(host, h -> new AtomicInteger()).accumulateAndGet(now, Math::max);
            totalPeak.accumulateAndGet(total.incrementAndGet(), Math::max);
            sleep(30);
            total.decrementAndGet();
            running.get(host).decrementAndGet();
            return it.n();
        })) {
            for (int i = 0; i < in.size(); i++) {
                b.get(i);
            }
        }
        assertEquals(2, peak.get("a.example").get());
        assertEquals(2, peak.get("b.example").get());
        assertTrue(totalPeak.get() > 2, "hosts should run concurrently, peak " + totalPeak.get());
    }

    @Test
    void closingCancelsWhatIsStillRunningAndWaitsForIt() {
        AtomicBoolean interrupted = new AtomicBoolean();
        AtomicBoolean ended = new AtomicBoolean();
        CountDownLatch started = new CountDownLatch(1);
        List<Item> in = items("https://a.example", 2);
        long t0 = System.nanoTime();
        try (Batch<Integer> b = Parallel.jobs(2).start(in, Item::url, it -> {
            if (it.n() == 0) {
                throw new IngotException("first failed");
            }
            started.countDown();
            try {
                Thread.sleep(Duration.ofMinutes(1));
            } catch (InterruptedException e) {
                interrupted.set(true);
            } finally {
                ended.set(true);
            }
            return 1;
        })) {
            await(started);
            assertThrows(IngotException.class, () -> b.get(0));
        }
        assertTrue(interrupted.get());
        assertTrue(ended.get(), "close returns only after every item ended");
        assertTrue(System.nanoTime() - t0 < TimeUnit.SECONDS.toNanos(20));
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(30, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
