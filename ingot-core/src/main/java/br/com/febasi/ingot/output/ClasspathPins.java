package br.com.febasi.ingot.output;

import br.com.febasi.ingot.HomeFiles;
import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.lock.ClasspathLockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.source.git.MirrorLock;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Optional;

/**
 * The {@code [[classpath]]} section of {@code ingot.lock} (ING-74, ADR-0032): a bridge records
 * there the Maven artifacts of the class path it compiled a package against, so another checkout
 * of the same lock computes the package's effective key ({@link OutputCache#pinned}) without
 * resolving anything, and finds the output a machine already holds.
 */
public final class ClasspathPins {
    private ClasspathPins() {}

    /**
     * Makes the {@code [[classpath]]} entries of {@code effective}'s package in {@code dir}'s
     * {@code ingot.lock} the Maven artifacts of its class path. The lock is rewritten atomically,
     * under an operating system lock, only when it changed; without a lock nothing is written.
     *
     * @return whether {@code ingot.lock} was written
     */
    public static boolean record(Path dir, Output effective) {
        List<ClasspathLockEntry> entries = OutputCache.pins(effective);
        MirrorLock guard = MirrorLock.acquire(dir.resolve(".ingot").resolve(Lockfile.FILE_NAME));
        try {
            Optional<Lockfile> read = Lockfile.read(dir);
            if (read.isEmpty() || read.get().classpath(effective.path()).equals(sorted(entries))) {
                return false;
            }
            Path file = dir.resolve(Lockfile.FILE_NAME);
            try {
                Path tmp = Files.createTempFile(dir, "." + Lockfile.FILE_NAME, ".tmp");
                Files.writeString(tmp, read.get().withClasspath(effective.path(), entries).render(), StandardCharsets.UTF_8);
                HomeFiles.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                throw new IngotException("cannot write " + file + ": " + e.getMessage(), e);
            }
            return true;
        } finally {
            guard.close();
        }
    }

    private static List<ClasspathLockEntry> sorted(List<ClasspathLockEntry> entries) {
        return entries.stream().sorted(ClasspathLockEntry.ORDER).toList();
    }
}
