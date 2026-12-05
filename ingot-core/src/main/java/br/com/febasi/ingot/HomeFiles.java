package br.com.febasi.ingot;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.CopyOption;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Deletes and renames under {@code INGOT_HOME} that survive a short-lived lock (ING-65, ADR-0028
 * decision 6). On Windows a file another process holds open (an antivirus scanner reading a new
 * file, a Gradle daemon or an IDE with a jar open) cannot be deleted or renamed for a moment, and
 * the call fails with {@link AccessDeniedException} or a plain {@link FileSystemException}. Those
 * failures are retried with a growing pause, about 1.5 s in all, and then reported with a message
 * that names the file and the likely holder. Other failures (a missing file, a target that already
 * exists, a rename the file system cannot make atomic) are never retried, and on other systems,
 * where such a failure is not transient, nothing is retried.
 */
public final class HomeFiles {
    /** One file operation that may fail because another process holds the file. */
    @FunctionalInterface
    interface Operation<T> {
        T run() throws IOException;
    }

    /** Waits between attempts; tests replace it. */
    @FunctionalInterface
    interface Pause {
        void sleep(long millis) throws InterruptedException;
    }

    /** The pauses between attempts, in milliseconds; one attempt more than pauses. */
    static final long[] PAUSES = {25, 50, 100, 200, 400, 800};

    static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

    private HomeFiles() {}

    /** {@link Files#move} that retries a transient lock on Windows. */
    public static Path move(Path from, Path to, CopyOption... options) throws IOException {
        return retrying("rename", from, () -> Files.move(from, to, options), WINDOWS, Thread::sleep);
    }

    /**
     * {@link Files#deleteIfExists} that retries a transient lock on Windows. There a file marked
     * read-only (a jar copied from a cache that marks its files so) cannot be deleted either: the
     * mark is cleared and the delete tried again.
     */
    public static boolean deleteIfExists(Path file) throws IOException {
        return retrying("delete", file, () -> deleteClearingReadOnly(file, WINDOWS), WINDOWS, Thread::sleep);
    }

    static boolean deleteClearingReadOnly(Path file, boolean windows) throws IOException {
        try {
            return Files.deleteIfExists(file);
        } catch (AccessDeniedException e) {
            if (!windows || !readOnly(file)) {
                throw e;
            }
            Files.setAttribute(file, "dos:readonly", false, LinkOption.NOFOLLOW_LINKS);
            return Files.deleteIfExists(file);
        }
    }

    private static boolean readOnly(Path file) {
        try {
            return Boolean.TRUE.equals(Files.getAttribute(file, "dos:readonly", LinkOption.NOFOLLOW_LINKS));
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Runs {@code operation}; when {@code retry} is set, retries a transient failure after each of
     * {@link #PAUSES} and then fails with the last one, rewritten to name {@code file} and the
     * likely holder.
     */
    static <T> T retrying(String verb, Path file, Operation<T> operation, boolean retry, Pause pause) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try {
                return operation.run();
            } catch (FileSystemException e) {
                if (!retry || !transientLock(e)) {
                    throw e;
                }
                if (attempt == PAUSES.length) {
                    throw stillLocked(verb, file, e, attempt + 1);
                }
                try {
                    pause.sleep(PAUSES[attempt]);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    /**
     * Whether {@code e} is what Windows reports for a file another process has open: access
     * denied, or a sharing violation, which the JDK reports as a plain {@link FileSystemException}.
     */
    static boolean transientLock(FileSystemException e) {
        return e instanceof AccessDeniedException || e.getClass() == FileSystemException.class;
    }

    private static FileSystemException stillLocked(String verb, Path file, FileSystemException last, int attempts) {
        // FileSystemException.getMessage() puts the file first: "<file>: <reason>".
        String reason = "cannot " + verb + " it, still in use after " + attempts + " attempts over " + total() + " ms ("
                + (last.getReason() == null ? last.getClass().getSimpleName() : last.getReason()) + "). Another process holds it"
                + " open, most likely an antivirus scanner, a Gradle daemon or an IDE; close it, or exclude INGOT_HOME from"
                + " scanning, and run the command again";
        FileSystemException e = last instanceof AccessDeniedException
                ? new AccessDeniedException(file.toString(), null, reason)
                : new FileSystemException(file.toString(), null, reason);
        e.initCause(last);
        return e;
    }

    private static long total() {
        long sum = 0;
        for (long p : PAUSES) {
            sum += p;
        }
        return sum;
    }
}
