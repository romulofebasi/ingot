package br.com.febasi.ingot.parallel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import java.lang.reflect.Method;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** ING-99, ADR-0031: every thread the core starts comes from one factory. */
class ThreadsTest {
    /** {@code Thread.isVirtual()} (Java 21) by reflection: the core's tests compile for Java 17. */
    private static boolean isVirtual(Thread t) throws ReflectiveOperationException {
        Method m;
        try {
            m = Thread.class.getMethod("isVirtual");
        } catch (NoSuchMethodException e) {
            return false;
        }
        return (Boolean) m.invoke(t);
    }

    @Test
    void autoChoosesVirtualThreadsFromJava24Only() {
        for (String auto : new String[] {null, "", "auto", " AUTO "}) {
            assertFalse(Threads.wantsVirtual(auto, 17), "Java 17: no virtual threads");
            assertFalse(Threads.wantsVirtual(auto, 21), "Java 21: a blocked virtual thread pins under a monitor");
            assertFalse(Threads.wantsVirtual(auto, 23));
            assertTrue(Threads.wantsVirtual(auto, 24), "Java 24: JEP 491");
            assertTrue(Threads.wantsVirtual(auto, 25));
        }
    }

    @Test
    void thePropertyOverridesTheChoice() {
        assertTrue(Threads.wantsVirtual("virtual", 21), "a pinning run forces the virtual path on Java 21");
        assertFalse(Threads.wantsVirtual("platform", 25));
        IngotException e = assertThrows(IngotException.class, () -> Threads.wantsVirtual("fixed", 25));
        assertEquals("-Dingot.threads=fixed: expected virtual, platform or auto", e.getMessage());
    }

    @Test
    void thisProcessStartsTheThreadsItChose() throws Exception {
        boolean wanted = Threads.wantsVirtual(System.getProperty(Threads.PROPERTY), Runtime.version().feature());
        assertEquals(wanted, Threads.virtual());
        AtomicBoolean ran = new AtomicBoolean();
        Thread t = Threads.start(() -> ran.set(true));
        t.join();
        assertTrue(ran.get());
        assertEquals(wanted, isVirtual(t));
        assertTrue(t.isDaemon(), "a thread of the core never keeps the build's JVM alive");
    }

    @Test
    void virtualThreadsThatTheJdkLacksFailInsteadOfFallingBack() throws Exception {
        if (Runtime.version().feature() >= 21) {
            ThreadFactory f = Threads.virtualFactory();
            Thread t = f.newThread(() -> { });
            assertTrue(isVirtual(t));
        } else {
            IngotException e = assertThrows(IngotException.class, Threads::virtualFactory);
            assertTrue(e.getMessage().startsWith("virtual threads were chosen"), e.getMessage());
            assertTrue(e.getMessage().endsWith("; set -Dingot.threads=platform"), e.getMessage());
        }
    }

    /**
     * An unknown value fails every call with the same {@link IngotException}, not once with an
     * initialization error and then with {@code NoClassDefFoundError}; a valid value works again.
     */
    @Test
    void anUnknownPropertyValueFailsEveryCallAndRecovers() throws Exception {
        String before = System.getProperty(Threads.PROPERTY);
        System.setProperty(Threads.PROPERTY, "fixed");
        try {
            for (int i = 0; i < 3; i++) {
                IngotException e = assertThrows(IngotException.class, () -> Threads.start(() -> { }));
                assertEquals("-Dingot.threads=fixed: expected virtual, platform or auto", e.getMessage());
                assertThrows(IngotException.class, Threads::perTask);
            }
            System.setProperty(Threads.PROPERTY, "platform");
            Thread t = Threads.start(() -> { });
            t.join();
            assertFalse(isVirtual(t));
            assertFalse(Threads.virtual());
        } finally {
            if (before == null) {
                System.clearProperty(Threads.PROPERTY);
            } else {
                System.setProperty(Threads.PROPERTY, before);
            }
        }
        assertEquals(Threads.wantsVirtual(before, Runtime.version().feature()), Threads.virtual());
    }

    /**
     * A {@link Batch} item can start {@link Prefetch} work and wait for it, so a bounded pool
     * could fill with waiters. Every task here waits until all have started.
     */
    @Test
    void perTaskHasNoBound() throws Exception {
        int tasks = 300;
        CountDownLatch started = new CountDownLatch(tasks);
        AtomicInteger finished = new AtomicInteger();
        ExecutorService executor = Threads.perTask();
        try {
            for (int i = 0; i < tasks; i++) {
                executor.execute(() -> {
                    started.countDown();
                    try {
                        if (started.await(30, TimeUnit.SECONDS)) {
                            finished.incrementAndGet();
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
        } finally {
            Threads.close(executor);
        }
        assertEquals(tasks, finished.get(), "every task ran at the same time as every other");
    }

    @Test
    void closeWaitsForTheRunningTasks() {
        ExecutorService executor = Threads.perTask();
        AtomicBoolean done = new AtomicBoolean();
        executor.execute(() -> {
            try {
                Thread.sleep(200);
                done.set(true);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        Threads.close(executor);
        assertTrue(executor.isTerminated());
        assertTrue(done.get(), "close returned only after the task ended");
    }

    @Test
    void anInterruptWhileClosingCancelsTheTasksAndIsKept() {
        ExecutorService executor = Threads.perTask();
        CountDownLatch running = new CountDownLatch(1);
        AtomicBoolean cancelled = new AtomicBoolean();
        executor.execute(() -> {
            running.countDown();
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                cancelled.set(true);
            }
        });
        try {
            assertTrue(running.await(30, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
        Thread.currentThread().interrupt();
        Threads.close(executor);
        assertTrue(Thread.interrupted(), "the caller's interrupt status is kept");
        assertTrue(executor.isTerminated());
        assertTrue(cancelled.get(), "the interrupt reached the running task");
    }
}
