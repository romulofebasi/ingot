package br.com.febasi.ingot.parallel;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Every thread the core starts (ING-99, ADR-0031): virtual threads on Java 24 and newer,
 * daemon platform threads below. No other code in the core starts a thread or an executor.
 *
 * <p>Before Java 24 (JEP 491) a virtual thread that blocks while holding a monitor pins its
 * carrier thread. The core runs inside Gradle and Maven, which may call it while holding
 * monitors of their own, so below 24 it starts no virtual thread at all. The platform threads
 * come from an unbounded cached pool, never a fixed one: a {@link Batch} item may start a
 * {@link Prefetch}, so the work nests, and a fixed pool could fill with items waiting for work
 * queued behind them.
 *
 * <p>The system property {@value #PROPERTY} overrides the choice: {@code virtual},
 * {@code platform} or {@code auto} (the default). {@code virtual} lets a test on Java 21 run the
 * virtual path under pinning detection. When virtual threads are chosen and the JDK does not
 * provide them, for example a native image without the reflection entry for
 * {@code Thread.ofVirtual}, the first use fails rather than quietly running something else.
 *
 * <p>The core compiles for Java 17, which has no {@code Thread.ofVirtual}, so the factory is
 * reached by reflection.
 */
public final class Threads {
    /** The system property that overrides the choice: {@code virtual}, {@code platform} or {@code auto}. */
    public static final String PROPERTY = "ingot.threads";

    /** The first Java release whose virtual threads do not pin their carrier under a monitor (JEP 491). */
    static final int VIRTUAL_FROM = 24;

    private Threads() {
    }

    /** Whether {@code mode} (the value of {@value #PROPERTY}, or {@code null}) on Java {@code feature} asks for virtual threads. */
    static boolean wantsVirtual(String mode, int feature) {
        String m = mode == null ? "auto" : mode.strip().toLowerCase(Locale.ROOT);
        switch (m) {
            case "virtual":
                return true;
            case "platform":
                return false;
            case "auto":
            case "":
                return feature >= VIRTUAL_FROM;
            default:
                throw new IllegalArgumentException("-D" + PROPERTY + "=" + mode + ": expected virtual, platform or auto");
        }
    }

    /** Whether this process starts virtual threads. */
    public static boolean virtual() {
        return !(Holder.FACTORY instanceof Platform);
    }

    /** Starts {@code work} on a new thread: a pipe drainer, a writer, one exchange with a process. */
    public static Thread start(Runnable work) {
        Thread t = Holder.FACTORY.newThread(work);
        t.start();
        return t;
    }

    /** An executor that runs each task on a thread of its own, without a bound. */
    public static ExecutorService perTask() {
        return Executors.newCachedThreadPool(Holder.FACTORY);
    }

    /**
     * {@code ExecutorService.close()} of Java 19: shuts {@code executor} down and waits for its
     * tasks; an interrupt while waiting cancels them, and the interrupt status is kept.
     */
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

    /** The factory of {@code Thread.ofVirtual()}, by reflection. */
    static ThreadFactory virtualFactory() {
        try {
            Object builder = Thread.class.getMethod("ofVirtual").invoke(null);
            return (ThreadFactory) Class.forName("java.lang.Thread$Builder").getMethod("factory").invoke(builder);
        } catch (ReflectiveOperationException | LinkageError e) {
            throw new IllegalStateException("virtual threads were chosen (" + PROPERTY + "=" + System.getProperty(PROPERTY, "auto")
                    + " on Java " + Runtime.version().feature() + "), but this runtime does not provide them: " + e, e);
        }
    }

    private static final class Holder {
        static final ThreadFactory FACTORY = wantsVirtual(System.getProperty(PROPERTY), Runtime.version().feature())
                ? virtualFactory() : new Platform();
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
