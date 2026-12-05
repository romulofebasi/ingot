package br.com.febasi.ingot.parallel;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Every thread the core starts (ING-76 spike, ADR-0031): virtual threads on Java 24 and newer,
 * platform threads below.
 *
 * <p>Before Java 24 (JEP 491) a virtual thread that blocks while holding a monitor pins its
 * carrier thread. The core runs inside Gradle and Maven, which may call it while holding their
 * own monitors, so below 24 it does not use virtual threads at all. The platform threads are
 * daemon threads from an unbounded cached pool, never a fixed one: a {@code Batch} item may start
 * a {@code Prefetch}, and a fixed pool could fill with items waiting for work queued behind them.
 *
 * <p>{@code -Dingot.threads=virtual} or {@code =platform} overrides the choice, so a test on an
 * older JDK can run the virtual path under pinning detection.
 */
public final class Threads {
    /** The system property that overrides the choice: {@code virtual}, {@code platform} or {@code auto}. */
    public static final String PROPERTY = "ingot.threads";

    private static final ThreadFactory FACTORY = factory();

    private Threads() {
    }

    /** Whether this process starts virtual threads. */
    public static boolean virtual() {
        return !(FACTORY instanceof Platform);
    }

    /** Starts {@code work} on a new thread: a pipe drainer, a writer, one exchange with a process. */
    public static Thread start(Runnable work) {
        Thread t = FACTORY.newThread(work);
        t.start();
        return t;
    }

    /** An executor that runs each task on its own thread, without a bound, as {@code newThreadPerTaskExecutor} does. */
    public static ExecutorService perTask() {
        return Executors.newCachedThreadPool(FACTORY);
    }

    /** {@code ExecutorService.close()} (Java 19): shuts down and waits; an interrupt cancels the rest. */
    public static void close(ExecutorService executor) {
        executor.shutdown();
        boolean interrupted = false;
        while (!executor.isTerminated()) {
            try {
                executor.awaitTermination(1, TimeUnit.DAYS);
            } catch (InterruptedException e) {
                if (!interrupted) {
                    executor.shutdownNow();
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static ThreadFactory factory() {
        String mode = System.getProperty(PROPERTY, "auto");
        boolean wanted = mode.equals("virtual") || mode.equals("auto") && Runtime.version().feature() >= 24;
        if (wanted) {
            try {
                // Thread.ofVirtual().factory(), by reflection: the bridges compile for a release without it.
                Object builder = Thread.class.getMethod("ofVirtual").invoke(null);
                return (ThreadFactory) Class.forName("java.lang.Thread$Builder").getMethod("factory").invoke(builder);
            } catch (ReflectiveOperationException e) {
                // A JDK without virtual threads: platform threads below.
            }
        }
        return new Platform();
    }

    private static final class Platform implements ThreadFactory {
        private final AtomicInteger count = new AtomicInteger();

        @Override
        public Thread newThread(Runnable work) {
            Thread t = new Thread(work, "ingot-" + count.incrementAndGet());
            t.setDaemon(true);
            return t;
        }
    }
}
