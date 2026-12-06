package br.com.febasi.ingot;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.CopyOption;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Deletes and renames under {@code INGOT_HOME} that survive a short-lived lock (ING-65, ADR-0028
 * decision 6). On Windows a file another process holds open (an antivirus scanner reading a new
 * file, a Gradle daemon or an IDE with a jar open) cannot be deleted or renamed for a moment, and
 * the call fails with {@link AccessDeniedException} or a plain {@link FileSystemException}. Those
 * failures are retried with a growing pause, about 1.5 s in all, and then reported with a message
 * that names the file and the likely holder. Other failures (a missing file, a target that already
 * exists, a rename the file system cannot make atomic) are never retried, and on other systems,
 * where such a failure is not transient, nothing is retried.
 *
 * <p>On Windows Ingot marks store entries, tree files and compiled outputs read-only with the DOS
 * attribute (ING-88, ADR-0028 amendment), which Windows also enforces on deletes and on renames
 * that replace a file. {@link #deleteOwned} clears it on the one file being removed, only inside a
 * directory Ingot owns, and marks again the store entry that shares the file's record.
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
     * {@link Files#deleteIfExists} that retries a transient lock on Windows. It never clears the
     * DOS read-only mark: a file Ingot may have marked is removed with {@link #deleteOwned}.
     */
    public static boolean deleteIfExists(Path file) throws IOException {
        return retrying("delete", file, () -> Files.deleteIfExists(file), WINDOWS, Thread::sleep);
    }

    // The DOS read-only mark (ING-88) ------------------------------------------------------------

    /**
     * Another name of the same file record as a file being deleted, to mark read-only again once
     * the file is gone: on NTFS the mark belongs to the record, so clearing it to delete one hard
     * link clears it on every other link too. Empty when there is none to restore.
     */
    @FunctionalInterface
    public interface Sharing {
        Optional<Path> of(Path file) throws IOException;
    }

    /** No other name to restore: the file is not a hard link of a store entry. */
    public static final Sharing ALONE = f -> Optional.empty();

    /** The file operations of the mark; tests replace them with a fake disk. */
    interface Disk {
        /** {@link Files#deleteIfExists}, without following a link. */
        boolean delete(Path file) throws IOException;

        /** Whether the DOS read-only mark stands in for POSIX modes on the file system of {@code file}. */
        boolean marks(Path file);

        boolean readOnly(Path file) throws IOException;

        void readOnly(Path file, boolean value) throws IOException;

        /** Whether {@code file} itself is a symbolic link or a junction. */
        boolean link(Path file);

        /** {@code dir} with every link and junction resolved. */
        Path real(Path dir) throws IOException;

        boolean exists(Path file);
    }

    static final Disk DISK = new Disk() {
        @Override
        public boolean delete(Path file) throws IOException {
            return Files.deleteIfExists(file);
        }

        @Override
        public boolean marks(Path file) {
            return HomeFiles.marks(file);
        }

        @Override
        public boolean readOnly(Path file) throws IOException {
            return Boolean.TRUE.equals(Files.getAttribute(file, "dos:readonly", LinkOption.NOFOLLOW_LINKS));
        }

        @Override
        public void readOnly(Path file, boolean value) throws IOException {
            Files.setAttribute(file, "dos:readonly", value, LinkOption.NOFOLLOW_LINKS);
        }

        @Override
        public boolean link(Path file) {
            try {
                BasicFileAttributes a = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                return a.isSymbolicLink() || a.isOther();
            } catch (IOException e) {
                return true;
            }
        }

        @Override
        public Path real(Path dir) throws IOException {
            return dir.toRealPath();
        }

        @Override
        public boolean exists(Path file) {
            return Files.exists(file, LinkOption.NOFOLLOW_LINKS);
        }
    };

    /**
     * Whether Ingot marks files read-only with the DOS attribute on the file system of {@code p}:
     * where it has the {@code dos} view and no {@code posix} view, that is on Windows. Where POSIX
     * modes exist they are used, as before.
     */
    public static boolean marks(Path p) {
        Set<String> views = p.getFileSystem().supportedFileAttributeViews();
        return views.contains("dos") && !views.contains("posix");
    }

    /** Whether a volume that refuses the mark was already reported in this process. */
    private static final AtomicBoolean MARK_REFUSED = new AtomicBoolean();

    /**
     * Sets the DOS read-only mark on {@code file}, a file Ingot has just written and not yet made
     * visible, where the mark stands in for POSIX modes ({@link #marks}); elsewhere does nothing.
     * Links are not followed. Best effort: a volume that refuses the attribute (some NAS, SMB or
     * WebDAV drives) leaves the file writable, as before ING-88, and {@code warnings} hears about
     * it once per process, with the volume named. Returns whether the file is marked.
     */
    public static boolean markReadOnly(Path file, Consumer<String> warnings) {
        return markReadOnly(file, warnings, DISK, MARK_REFUSED);
    }

    static boolean markReadOnly(Path file, Consumer<String> warnings, Disk disk, AtomicBoolean refused) {
        if (!disk.marks(file)) {
            return false;
        }
        try {
            disk.readOnly(file, true);
            return true;
        } catch (IOException | RuntimeException e) {
            if (refused.compareAndSet(false, true)) {
                warnings.accept("cannot mark files read-only on the volume " + volume(file) + " (" + e.getMessage() + "); Ingot"
                        + " goes on without the mark, so its files there can be written through (docs/store.md#windows)."
                        + " This is shown once per process.");
            }
            return false;
        }
    }

    /** The volume of {@code file} for a message: its root and, when known, its file system type. */
    private static String volume(Path file) {
        Path root = file.toAbsolutePath().getRoot();
        try {
            return root + " (" + Files.getFileStore(file.toAbsolutePath().getParent()).type() + ")";
        } catch (IOException | RuntimeException e) {
            return String.valueOf(root);
        }
    }

    /**
     * Clears the DOS read-only mark that {@link Files#copy} carries over on Windows, where a copy
     * gets the attributes of its source, on {@code copy}: a file Ingot has just copied out of
     * {@code INGOT_HOME} into a directory of the user's. Where POSIX modes exist, {@link Files#copy}
     * keeps the source's mode instead, so a copy of a {@code 0444} file gets write permission for
     * its owner back (ING-89). Links are not followed.
     *
     * @param home {@code INGOT_HOME}
     * @throws IllegalArgumentException when {@code copy} is inside {@code home}, as given or with
     *     the links of its directory resolved: Ingot's own files keep their mark
     */
    public static void clearCopiedMark(Path home, Path copy) throws IOException {
        Path h = home.toAbsolutePath().normalize();
        Path c = copy.toAbsolutePath().normalize();
        boolean inside = c.startsWith(h);
        if (!inside && Files.exists(h) && c.getParent() != null) {
            inside = c.getParent().toRealPath().startsWith(h.toRealPath());
        }
        if (inside) {
            throw new IllegalArgumentException(copy + " is inside " + home + ", whose files keep their read-only mark");
        }
        if (marks(copy)) {
            if (DISK.readOnly(copy)) {
                DISK.readOnly(copy, false);
            }
            return;
        }
        if (copy.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Set<PosixFilePermission> modes = Files.getPosixFilePermissions(copy, LinkOption.NOFOLLOW_LINKS);
            if (modes.add(PosixFilePermission.OWNER_WRITE)) {
                Files.setPosixFilePermissions(copy, modes);
            }
        }
    }

    /** {@link #deleteOwned(Path, Path, Sharing)} for a file whose record no store entry shares. */
    public static boolean deleteOwned(Path owner, Path file) throws IOException {
        return deleteOwned(owner, file, ALONE);
    }

    /**
     * Deletes {@code file}, inside {@code owner} (the Ingot home, or a directory of a project that
     * Ingot writes), retrying a transient lock on Windows like {@link #deleteIfExists}. Where the
     * file carries the DOS read-only mark, the mark is cleared on that file only, and only when
     * Ingot owns it ({@link #owned}); {@code sharing} names the store entry that may be another
     * link of the same record, which is marked read-only again after the delete. It is asked once,
     * however many attempts the delete takes. The steps are those of
     * {@link #deleteClearingReadOnly} (docs/store.md#windows).
     */
    public static boolean deleteOwned(Path owner, Path file, Sharing sharing) throws IOException {
        Sharing once = once(sharing);
        return retrying("delete", file, () -> deleteClearingReadOnly(owner, file, once, DISK), WINDOWS, Thread::sleep);
    }

    /** {@code sharing}, asked at most once successfully: its answer is kept for the next attempts. */
    static Sharing once(Sharing sharing) {
        return new Sharing() {
            private Optional<Path> found;

            @Override
            public Optional<Path> of(Path file) throws IOException {
                if (found == null) {
                    found = sharing.of(file);
                }
                return found;
            }
        };
    }

    /**
     * Clears the DOS read-only mark of {@code file} so that a rename can replace it, when it has
     * the mark and Ingot owns it ({@link #owned}). Returns whether the mark was cleared.
     */
    public static boolean clearReadOnly(Path owner, Path file) throws IOException {
        return clearReadOnly(owner, file, DISK);
    }

    static boolean clearReadOnly(Path owner, Path file, Disk disk) throws IOException {
        if (!disk.marks(file) || !disk.exists(file) || !readOnly(file, disk) || owned(owner, file, disk) != null) {
            return false;
        }
        disk.readOnly(file, false);
        return true;
    }

    /**
     * One attempt of {@link #deleteOwned}:
     *
     * <ol>
     *   <li>Delete. Where nothing is marked (POSIX, or a file without the mark) this is all.
     *   <li>On access denied, go on only if the mark is used here, the file has it, and Ingot owns
     *       the file; otherwise fail, with a message that says why the mark was left in place.
     *   <li>Ask {@code sharing} for the store entry that may share the record, while the file can
     *       still be read. Not finding one does not stop the delete.
     *   <li>Clear the mark on the file, which clears it on every link of its record.
     *   <li>Delete again. If that fails, mark the file again before reporting the failure.
     *   <li>In every case, mark the entry of step 3 again if it still exists, which marks every
     *       other link of the record. A failure there never hides the outcome of step 5: it is
     *       added to that failure as suppressed, or dropped when the delete succeeded (the entry
     *       gets its mark back when it is next used).
     * </ol>
     */
    static boolean deleteClearingReadOnly(Path owner, Path file, Sharing sharing, Disk disk) throws IOException {
        try {
            return disk.delete(file);
        } catch (AccessDeniedException e) {
            if (!disk.marks(file) || !readOnly(file, disk)) {
                throw e;
            }
            String foreign = owned(owner, file, disk);
            if (foreign != null) {
                throw new MarkKept(file, foreign, e);
            }
            Optional<Path> other;
            try {
                other = sharing.of(file).filter(o -> !o.equals(file));
            } catch (IOException | RuntimeException unknown) {
                other = Optional.empty();
            }
            disk.readOnly(file, false);
            Exception failure = null;
            boolean deleted = false;
            try {
                deleted = disk.delete(file);
            } catch (IOException | RuntimeException failed) {
                try {
                    if (disk.exists(file)) {
                        disk.readOnly(file, true);
                    }
                } catch (IOException | RuntimeException restore) {
                    failed.addSuppressed(restore);
                }
                failure = failed;
            }
            try {
                if (other.isPresent() && disk.exists(other.get())) {
                    disk.readOnly(other.get(), true);
                }
            } catch (IOException | RuntimeException remark) {
                if (failure != null) {
                    failure.addSuppressed(remark);
                }
            }
            if (failure instanceof IOException io) {
                throw io;
            }
            if (failure instanceof RuntimeException runtime) {
                throw runtime;
            }
            return deleted;
        }
    }

    /** A read-only file Ingot does not own: never retried, and its mark is left alone. */
    static final class MarkKept extends AccessDeniedException {
        private static final long serialVersionUID = 1L;

        MarkKept(Path file, String why, AccessDeniedException cause) {
            super(file.toString(), null, "it is marked read-only and " + why
                    + ", so Ingot leaves the mark alone; clear it yourself if the file should go");
            initCause(cause);
        }
    }

    private static boolean readOnly(Path file, Disk disk) {
        try {
            return disk.readOnly(file);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Null when Ingot owns {@code file} for the purpose of clearing its mark: its normalized path is
     * strictly inside {@code owner}, it is not itself a link, and its directory, with links and
     * junctions resolved, is inside {@code owner} resolved the same way. Otherwise the reason it
     * does not, for {@link MarkKept}.
     */
    static String owned(Path owner, Path file, Disk disk) {
        Path o = owner.toAbsolutePath().normalize();
        Path f = file.toAbsolutePath().normalize();
        if (!f.startsWith(o) || f.equals(o)) {
            return "is not inside " + o;
        }
        if (disk.link(f)) {
            return "is a symbolic link or a junction, which Ingot never follows";
        }
        Path real;
        try {
            real = disk.real(f.getParent());
            if (real.startsWith(disk.real(o))) {
                return null;
            }
        } catch (IOException | RuntimeException e) {
            return "its directory cannot be resolved (" + e.getMessage() + ")";
        }
        return "its directory resolves through a link or a junction to " + real + ", outside " + o;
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
        return (e instanceof AccessDeniedException && !(e instanceof MarkKept)) || e.getClass() == FileSystemException.class;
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
