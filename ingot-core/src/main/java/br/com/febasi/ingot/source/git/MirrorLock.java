package br.com.febasi.ingot.source.git;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The exclusive lock of one mirror, held while it is created or fetched into
 * (docs/architecture.md, Caches).
 *
 * <p>It is an operating system lock on {@code git/<mirror>.lock}, so it excludes other
 * processes (two {@code ingot} commands, a Gradle build and the language server) and is
 * released by the kernel when a process dies, which leaves no stale lock to clean up. The
 * file is never deleted: deleting it would let two processes lock different files. A JVM
 * holds file locks per process, so threads of one JVM, including separate {@link GitSource}
 * instances, first take an in-process lock for the same file.
 *
 * <p>Readers do not lock. A mirror appears under its final name only once it is complete
 * (it is built in a temporary directory and renamed), and git keeps a repository readable
 * while a fetch writes to it: objects are written before the refs that name them, and refs
 * are replaced by rename.
 */
public final class MirrorLock implements AutoCloseable {
    private static final Map<Path, ReentrantLock> LOCAL = new ConcurrentHashMap<>();

    private final ReentrantLock local;
    private final FileChannel channel;
    private final FileLock lock;

    private MirrorLock(ReentrantLock local, FileChannel channel, FileLock lock) {
        this.local = local;
        this.channel = channel;
        this.lock = lock;
    }

    /** Waits until this thread holds the lock of {@code mirror}. Interrupting the wait abandons it. */
    public static MirrorLock acquire(Path mirror) {
        Path file = mirror.resolveSibling(mirror.getFileName() + ".lock").toAbsolutePath().normalize();
        ReentrantLock local = LOCAL.computeIfAbsent(file, f -> new ReentrantLock());
        try {
            local.lockInterruptibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IngotException("interrupted while waiting for the lock " + file, e);
        }
        FileChannel channel = null;
        try {
            Files.createDirectories(file.getParent());
            channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            return new MirrorLock(local, channel, await(channel));
        } catch (InterruptedException e) {
            closeQuietly(channel);
            local.unlock();
            Thread.currentThread().interrupt();
            throw new IngotException("interrupted while waiting for the lock " + file, e);
        } catch (IOException | RuntimeException e) {
            closeQuietly(channel);
            local.unlock();
            throw new IngotException("cannot lock " + file + ": " + e.getMessage(), e);
        }
    }

    /**
     * Polls with {@code tryLock} instead of blocking in {@code lock}. POSIX record locks belong
     * to the process, so the kernel's deadlock detection sees two processes whose threads wait
     * for each other's mirrors as a cycle and fails the blocking call with EDEADLK, although
     * every thread holds one lock at a time and the wait would end.
     */
    private static FileLock await(FileChannel channel) throws IOException, InterruptedException {
        long pause = 2;
        while (true) {
            FileLock lock = channel.tryLock();
            if (lock != null) {
                return lock;
            }
            Thread.sleep(pause);
            pause = Math.min(pause * 2, 50);
        }
    }

    @Override
    public void close() {
        try {
            lock.release();
        } catch (IOException ignored) {
            // Closing the channel below releases it too.
        } finally {
            closeQuietly(channel);
            local.unlock();
        }
    }

    private static void closeQuietly(FileChannel channel) {
        if (channel != null) {
            try {
                channel.close();
            } catch (IOException ignored) {
                // The lock is released with the channel or with the process.
            }
        }
    }
}
