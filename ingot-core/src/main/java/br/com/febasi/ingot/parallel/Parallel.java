package br.com.febasi.ingot.parallel;

import br.com.febasi.ingot.IngotException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Bounded concurrency for the work that waits on git: listing tags, fetching, reading
 * manifests, materializing and hashing trees (ING-28, docs/architecture.md, Parallel
 * resolution).
 *
 * <p>{@link #start} runs one virtual thread per repository URL. Items of one URL run one
 * after the other, in the order given, so a {@code PackageSource} never sees two calls for
 * the same repository at once; items of different URLs run concurrently, at most
 * {@link #jobs()} at a time per host. Results are read back in the order given, so callers
 * see the same values, warnings and first failure whatever the scheduling was.
 *
 * <p>The limit is per host because the cost being bounded is the host's: each running item
 * holds one git process, and over SSH or HTTPS one connection, to that host. The work is
 * latency bound rather than CPU bound, so the default does not follow the processor count.
 * It is {@value #DEFAULT_JOBS}, below the 10 unauthenticated connections at which OpenSSH
 * (MaxStartups 10:30:100, the default of most SSH git servers) starts refusing new ones, and
 * below the 32 connections {@code git daemon} accepts by default. {@code INGOT_JOBS}
 * overrides it; 1 runs everything sequentially on the calling thread.
 */
public final class Parallel {
    /** The environment variable that sets {@link #jobs()}. */
    public static final String ENVIRONMENT = "INGOT_JOBS";

    /** Concurrent items per host when {@code INGOT_JOBS} is not set. */
    public static final int DEFAULT_JOBS = 8;

    /** Warnings of the item running on this thread, replayed by {@link Batch#report}. */
    static final ThreadLocal<List<Runnable>> NOTICES = new ThreadLocal<>();

    /** Runs {@code work} with {@link #NOTICES} set to {@code notices}, then restores it (ScopedValue needs Java 25, ADR-0031). */
    static void withNotices(List<Runnable> notices, Runnable work) {
        List<Runnable> previous = NOTICES.get();
        NOTICES.set(notices);
        try {
            work.run();
        } finally {
            if (previous == null) {
                NOTICES.remove();
            } else {
                NOTICES.set(previous);
            }
        }
    }

    private final int jobs;
    private final Map<String, Semaphore> hosts = new ConcurrentHashMap<>();

    private Parallel(int jobs) {
        this.jobs = jobs;
    }

    /** At most {@code jobs} concurrent items per host. */
    public static Parallel jobs(int jobs) {
        if (jobs < 1) {
            throw new IllegalArgumentException("jobs must be at least 1, not " + jobs);
        }
        return new Parallel(jobs);
    }

    /** The limit from {@code INGOT_JOBS} in the process environment, or the default. */
    public static Parallel fromEnvironment() {
        return fromEnvironment(System.getenv());
    }

    /** The limit from {@code INGOT_JOBS} in {@code env}, or the default when it is unset or blank. */
    public static Parallel fromEnvironment(Map<String, String> env) {
        String value = env.get(ENVIRONMENT);
        if (value == null || value.isBlank()) {
            return new Parallel(DEFAULT_JOBS);
        }
        try {
            int n = Integer.parseInt(value.strip());
            if (n >= 1) {
                return new Parallel(n);
            }
        } catch (NumberFormatException e) {
            // Reported below.
        }
        throw new IngotException(ENVIRONMENT + " must be a whole number of at least 1 (concurrent git operations per host), not \""
                + value + "\"");
    }

    public int jobs() {
        return jobs;
    }

    /**
     * Starts {@code work} for every item. {@code url} names the repository an item works on:
     * items with the same URL run sequentially in list order, and an item after a failed one
     * of the same URL is not run. Close the batch to cancel what is still running.
     */
    public <T, R> Batch<R> start(List<T> items, Function<? super T, String> url, Function<? super T, ? extends R> work) {
        return new Batch<>(this, List.copyOf(items), url, work);
    }

    Semaphore permits(String url) {
        return hosts.computeIfAbsent(host(url), h -> new Semaphore(jobs, true));
    }

    /**
     * Reports a warning. Inside a {@link Batch} item it is held and replayed when the caller
     * reads that item, so warnings appear in item order; elsewhere it goes to {@code sink} at once.
     */
    public static void warn(Consumer<String> sink, String message) {
        if (NOTICES.get() != null) {
            NOTICES.get().add(() -> sink.accept(message));
        } else {
            sink.accept(message);
        }
    }

    /**
     * The host a git URL connects to, lowercase: {@code example.com} for
     * {@code https://example.com/a.git}, {@code ssh://git@example.com:22/a} and
     * {@code git@example.com:a.git}. Local repositories ({@code file://} and paths) share
     * the empty host.
     */
    static String host(String url) {
        int scheme = url.indexOf("://");
        if (scheme > 0) {
            try {
                String host = new URI(url).getHost();
                return host == null ? "" : host.toLowerCase(Locale.ROOT);
            } catch (URISyntaxException e) {
                String rest = url.substring(scheme + 3);
                int end = rest.indexOf('/');
                String authority = end < 0 ? rest : rest.substring(0, end);
                authority = authority.substring(authority.lastIndexOf('@') + 1);
                int colon = authority.lastIndexOf(':');
                return (colon < 0 ? authority : authority.substring(0, colon)).toLowerCase(Locale.ROOT);
            }
        }
        int colon = url.indexOf(':');
        int slash = url.indexOf('/');
        if (colon > 1 && (slash < 0 || colon < slash)) {
            // scp-like syntax: [user@]host:path. A single letter before the colon is a Windows drive.
            String authority = url.substring(0, colon);
            return authority.substring(authority.lastIndexOf('@') + 1).toLowerCase(Locale.ROOT);
        }
        return "";
    }
}
