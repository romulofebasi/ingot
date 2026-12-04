package br.com.febasi.ingot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

/**
 * The projects of this machine that use an Ingot home, so {@code ingot store prune} knows
 * which locks exist (docs/store.md, Prune). One small file per project under
 * {@code INGOT_HOME/projects}, named by the SHA-256 of its absolute directory and holding that
 * directory. A project is registered by every command that locks or fetches in it, before any
 * tree is materialized; prune drops a registration whose lock is gone.
 */
final class Projects {
    static final String DIRECTORY = "projects";

    /** A registered project and when it was registered. */
    record Entry(Path file, Path project, Instant registered) {}

    private Projects() {}

    /**
     * Registers {@code project} in {@code home} unless it already is: one {@code stat} on the
     * common path. Best effort: a project that cannot be registered only loses its trees to a
     * prune, and they are materialized again from the mirrors on next use.
     */
    static void register(Path home, Path project) {
        Path file = home.resolve(DIRECTORY).resolve(key(project));
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Path tmp = null;
        try {
            Files.createDirectories(file.getParent());
            tmp = Files.createTempFile(file.getParent(), ".tmp-", "");
            Files.writeString(tmp, project.toString() + "\n", StandardCharsets.UTF_8);
            HomeFiles.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            tmp = null;
        } catch (IOException | RuntimeException e) {
            // Best effort, as documented above.
        } finally {
            if (tmp != null) {
                try {
                    HomeFiles.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // A leftover .tmp- file is never read as a registration.
                }
            }
        }
    }

    /** Every registration in {@code home}; unreadable ones and temporary files are skipped. */
    static List<Entry> list(Path home) {
        Path dir = home.resolve(DIRECTORY);
        List<Entry> out = new ArrayList<>();
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return out;
        }
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : (Iterable<Path>) files.sorted()::iterator) {
                if (f.getFileName().toString().startsWith(".")) {
                    continue;
                }
                try {
                    BasicFileAttributes a = Files.readAttributes(f, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    String text = Files.readString(f, StandardCharsets.UTF_8).strip();
                    if (a.isRegularFile() && !text.isEmpty()) {
                        out.add(new Entry(f, Path.of(text), a.lastModifiedTime().toInstant()));
                    }
                } catch (IOException | RuntimeException e) {
                    // Unreadable: skipped.
                }
            }
        } catch (IOException e) {
            throw new IngotException("cannot list " + dir + ": " + e.getMessage(), e);
        }
        return out;
    }

    static String key(Path project) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(project.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
    }
}
