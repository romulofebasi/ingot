package br.com.febasi.ingot.store;

import br.com.febasi.ingot.HomeFiles;
import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributes;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

/**
 * The global content-addressed store of ADR-0012 (docs/store.md): every file of a source tree
 * once, under {@code INGOT_HOME/store/sha256/<2>/<62>}, named by the SHA-256 of its content,
 * the same digest the content hash is built from (ADR-0004).
 *
 * <p>{@link #place} puts one file of a tree in place from its entry, with the first link of
 * the chain the {@link Mode} allows that works:
 *
 * <ul>
 *   <li>{@link Link#CLONE}: {@code Files.copy} with {@code COPY_ATTRIBUTES}, which the JDK
 *       turns into a copy-on-write clone ({@code clonefile} on APFS) and into a plain copy
 *       where the file system cannot clone. No native code and no {@code --enable-native-access}.
 *   <li>{@link Link#HARDLINK}: a second name for the entry's inode. Opt-in only: a tool that
 *       writes through it changes the entry (docs/store.md, Hard links).
 *   <li>{@link Link#COPY}: the bytes are written into the tree and no entry is kept, so a file
 *       system that can neither clone nor link never holds a second copy of every file.
 * </ul>
 *
 * <p>Entries are written to a temporary file in {@code store/tmp} and renamed into place, so a
 * name under {@code sha256/} always holds complete content; concurrent writers of one entry
 * write the same bytes and the last rename wins. No lock is taken. Entries and tree files are
 * read-only (POSIX mode {@code 0444}, or the DOS read-only mark on Windows, ING-88) and never
 * executable; the executable bit belongs to the tree file, so an
 * executable is never hard-linked. An entry is compared with the content before it is reused,
 * and one that differs (a write through a hard link) is written again.
 *
 * <p>An instance is safe for concurrent use.
 */
public final class Store {
    /** The environment variable that chooses the {@link Mode}. */
    public static final String ENVIRONMENT = "INGOT_STORE_LINK";

    /** How a file of a tree is made from its entry. */
    public enum Link {
        CLONE, HARDLINK, COPY;

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** The {@value Store#ENVIRONMENT} setting. */
    public enum Mode {
        /** Clone on APFS, hard-link on Linux file systems and NTFS, copy elsewhere. */
        AUTO,
        /** Clone, and copy if cloning fails; on a file system that cannot clone the JDK copies. */
        CLONE,
        /** Hard-link non-executable files, and copy if linking fails. */
        HARDLINK,
        /** Copy every file, without entries: the layout of Ingot 0.2. */
        COPY;

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** Parses a setting; null or blank is {@link #AUTO}. */
        public static Mode parse(String value) {
            if (value == null || value.isBlank()) {
                return AUTO;
            }
            for (Mode m : values()) {
                if (m.id().equals(value.strip().toLowerCase(Locale.ROOT))) {
                    return m;
                }
            }
            throw new IngotException(ENVIRONMENT + " must be auto, clone, hardlink or copy, not \"" + value + "\"");
        }
    }

    /** File operations, replaced in tests to force a link to fail. */
    interface Ops {
        /** Creates {@code file}, which must not exist, read-only from the start and executable when asked. */
        void write(Path file, byte[] content, boolean executable) throws IOException;

        void clone(Path entry, Path target) throws IOException;

        void link(Path entry, Path target) throws IOException;
    }

    /** Entries under {@code sha256/}, their total size, and temporary files under {@code tmp/}. */
    public record Usage(long entries, long bytes, long temporary) {}

    /** What {@link #retain} deleted. */
    public record Removed(long entries, long bytes, long temporary) {}

    /** File system types on which {@code Files.copy} with {@code COPY_ATTRIBUTES} was measured to clone. */
    private static final Set<String> CLONING = Set.of("apfs");
    /**
     * Linux file system types that support hard links and on which {@code auto} hard-links (ING-39),
     * and NTFS, as Windows names it (ING-65).
     * Writing through a link is the exception there: tree files are read-only and binary mode serves
     * IDEs sources jars, not trees (docs/store.md).
     */
    private static final Set<String> HARD_LINKING = Set.of("ext2", "ext3", "ext4", "xfs", "btrfs", "zfs", "f2fs", "overlay", "tmpfs",
            // Windows (ING-65, ADR-0028): FAT and exFAT cannot link, and ReFS block cloning is a later optimization.
            "ntfs");

    private final Path root;
    private final Mode mode;
    private final Consumer<String> warnings;
    private final Ops ops;
    /** The first link to try; lowered to COPY once the preferred link fails. Null until resolved. */
    private volatile Link preferred;
    /** Directories this store created, so each costs one {@code mkdir} per process. */
    private final Set<Path> created = ConcurrentHashMap.newKeySet();

    public Store(Path root, Mode mode, Consumer<String> warnings) {
        this(root, mode, warnings, defaultOps(warnings));
    }

    Store(Path root, Mode mode, Consumer<String> warnings, Ops ops) {
        this.root = root;
        this.mode = mode;
        this.warnings = warnings;
        this.ops = ops;
        this.preferred = switch (mode) {
            case AUTO -> null;
            case CLONE -> Link.CLONE;
            case HARDLINK -> Link.HARDLINK;
            case COPY -> Link.COPY;
        };
    }

    /** The store of {@code home} ({@code INGOT_HOME/store}) with the mode {@value #ENVIRONMENT} in {@code env} sets. */
    public static Store forHome(Path home, Map<String, String> env, Consumer<String> warnings) {
        return new Store(home.resolve("store"), Mode.parse(env.get(ENVIRONMENT)), warnings);
    }

    /** The link {@link Mode#AUTO} prefers on a file system of type {@code fileSystemType}. */
    static Link autoLink(String fileSystemType) {
        String type = fileSystemType.toLowerCase(Locale.ROOT);
        if (CLONING.contains(type)) {
            return Link.CLONE;
        }
        return HARD_LINKING.contains(type) ? Link.HARDLINK : Link.COPY;
    }

    static Ops defaultOps() {
        return defaultOps(w -> {});
    }

    /** The real file operations; {@code warnings} hears once per process about a volume that refuses the read-only mark. */
    static Ops defaultOps(Consumer<String> warnings) {
        return new Ops() {
            @Override
            public void write(Path file, byte[] content, boolean executable) throws IOException {
                if (!file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                    Files.write(file, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                    // Windows (ING-88): the DOS mark, set before the file is renamed into view.
                    HomeFiles.markReadOnly(file, warnings);
                    return;
                }
                // Created with its final mode: one system call less than a chmod after the write.
                try (SeekableByteChannel ch = Files.newByteChannel(file, EnumSet.of(StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE), PosixFilePermissions.asFileAttribute(executable ? EXECUTABLE : READ_ONLY))) {
                    ByteBuffer b = ByteBuffer.wrap(content);
                    while (b.hasRemaining()) {
                        ch.write(b);
                    }
                }
            }

            @Override
            public void clone(Path entry, Path target) throws IOException {
                // COPY_ATTRIBUTES is what makes the JDK use clonefile(2) on macOS (docs/store.md).
                Files.copy(entry, target, StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS);
            }

            @Override
            public void link(Path entry, Path target) throws IOException {
                Files.createLink(target, entry);
            }
        };
    }

    public Path root() {
        return root;
    }

    public Mode mode() {
        return mode;
    }

    /** The link this store uses for a non-executable file now; resolving {@link Mode#AUTO} reads the file system type. */
    public Link link() {
        Link l = preferred;
        if (l != null) {
            return l;
        }
        try {
            Path probe = root;
            while (probe != null && !Files.exists(probe)) {
                probe = probe.getParent();
            }
            l = probe == null ? Link.COPY : autoLink(Files.getFileStore(probe).type());
        } catch (IOException | RuntimeException e) {
            l = Link.COPY;
        }
        preferred = l;
        return l;
    }

    /** Where the entry of {@code digest} ({@code hex(sha256(content))}) lives. */
    public Path entry(String digest) {
        if (digest.length() != 64) {
            throw new IllegalArgumentException("not a SHA-256 digest: " + digest);
        }
        return root.resolve("sha256").resolve(digest.substring(0, 2)).resolve(digest.substring(2));
    }

    /**
     * Creates {@code target}, which must not exist and whose directory must, with
     * {@code content}, read-only and executable as asked. {@code digest} must be
     * {@code hex(sha256(content))}. Returns the link used.
     *
     * @throws IOException when the content cannot be written at all
     */
    public Link place(byte[] content, String digest, Path target, boolean executable) throws IOException {
        Link l = link();
        if (l == Link.HARDLINK && executable) {
            // The inode carries the mode, and entries are never executable.
            l = Link.COPY;
        }
        for (int attempt = 0; l != Link.COPY && attempt < ATTEMPTS; attempt++) {
            Path entry = ensure(content, digest);
            try {
                apply(l, entry, target);
                if (l == Link.CLONE && executable) {
                    // A clone carries the entry's mode, read-only and never executable.
                    readOnly(target, true, warnings);
                }
                return l;
            } catch (FileAlreadyExistsException e) {
                throw e;
            } catch (NoSuchFileException e) {
                if (!Files.isDirectory(target.getParent())) {
                    throw e;
                }
                // The entry was removed (a concurrent prune) or replaced (a concurrent repair) after
                // it was checked. Not a failure of the link: this process still has the bytes.
                HomeFiles.deleteOwned(home(), target, this::sharing);
            } catch (IOException | UnsupportedOperationException e) {
                HomeFiles.deleteOwned(home(), target, this::sharing);
                fallBack(l, e);
                l = Link.COPY;
            }
        }
        ops.write(target, content, executable);
        return Link.COPY;
    }

    /** Tries per file before a file whose entry keeps disappearing is copied. */
    private static final int ATTEMPTS = 3;

    private void apply(Link l, Path entry, Path target) throws IOException {
        if (l == Link.CLONE) {
            ops.clone(entry, target);
        } else {
            ops.link(entry, target);
        }
    }

    /** Copies from now on; warns once per store. */
    private synchronized void fallBack(Link failed, Exception e) {
        if (preferred == Link.COPY) {
            return;
        }
        preferred = Link.COPY;
        warnings.accept("cannot " + (failed == Link.CLONE ? "clone" : "hard-link") + " files from the store " + root + " ("
                + e.getMessage() + "); Ingot copies them instead. Set " + ENVIRONMENT + " to choose (docs/store.md).");
    }

    /** The entry of {@code digest}, written when it is missing or does not hold {@code content}. */
    private Path ensure(byte[] content, String digest) throws IOException {
        Path entry = entry(digest);
        BasicFileAttributes a = attributes(entry);
        if (a != null) {
            if (holds(entry, content)) {
                if (posix(a) ? !((PosixFileAttributes) a).permissions().equals(READ_ONLY)
                        : a instanceof DosFileAttributes d && !d.isReadOnly()) {
                    // Someone made the entry writable or executable; clones would inherit that,
                    // and on Windows the mark is also that of every tree linked to the entry.
                    readOnly(entry, false, warnings);
                }
                return entry;
            }
            warnings.accept("the store entry " + digest + " did not match its digest and was written again; a tool may have"
                    + " written through a hard link (docs/store.md)");
        }
        Path tmp = temporary();
        try {
            try {
                ops.write(tmp, content, false);
            } catch (NoSuchFileException e) {
                // The store directory was deleted while this process ran: create it again.
                created.clear();
                tmp = temporary();
                ops.write(tmp, content, false);
            }
            directory(entry.getParent());
            if (a == null ? publishNew(tmp, entry, content) : replace(tmp, entry)) {
                tmp = null;
            }
        } finally {
            if (tmp != null) {
                HomeFiles.deleteOwned(root, tmp);
            }
        }
        return entry;
    }

    /**
     * Renames {@code tmp} to {@code entry}, which did not exist when it was checked, without
     * replacing an entry another writer published meanwhile: that one holds the same bytes, and
     * replacing it would only race with its readers, or on Windows wait out the retries on its
     * read-only mark. Returns false when such an entry is kept, so {@code tmp} is left to delete.
     * A rename without {@code REPLACE_EXISTING} within one directory is still a single rename, so
     * a name under {@code sha256/} only ever holds complete content.
     */
    private boolean publishNew(Path tmp, Path entry, byte[] content) throws IOException {
        try {
            Files.move(tmp, entry);
            return true;
        } catch (FileAlreadyExistsException | AccessDeniedException e) {
            if (holds(entry, content)) {
                return false;
            }
            // A transient lock on Windows, or an entry that differs: the replacing rename, with retries.
        }
        return replace(tmp, entry);
    }

    /** Renames {@code tmp} over {@code entry}, which may exist and differ from its digest (a damaged entry). */
    private boolean replace(Path tmp, Path entry) throws IOException {
        // Windows refuses to rename over a read-only file: the damaged entry loses its mark.
        HomeFiles.clearReadOnly(root, entry);
        try {
            HomeFiles.move(tmp, entry, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            HomeFiles.move(tmp, entry, StandardCopyOption.REPLACE_EXISTING);
        }
        return true;
    }

    /**
     * A new name in {@code tmp/} that no other writer uses. The directory is created once per
     * store; if it was deleted meanwhile, writing fails and is reported.
     */
    private Path temporary() throws IOException {
        Path dir = directory(root.resolve("tmp"));
        return dir.resolve("entry-" + Long.toHexString(ProcessHandle.current().pid()) + "-"
                + Long.toHexString(ThreadLocalRandom.current().nextLong()) + ".tmp");
    }

    /** Creates {@code dir} unless this store already did. */
    private Path directory(Path dir) throws IOException {
        if (!created.contains(dir)) {
            Files.createDirectories(dir);
            created.add(dir);
        }
        return dir;
    }

    private static boolean posix(BasicFileAttributes a) {
        return a instanceof PosixFileAttributes;
    }

    /** Whether {@code entry} is a regular file with exactly {@code content}; links are not followed. */
    private static boolean holds(Path entry, byte[] content) {
        BasicFileAttributes a = attributes(entry);
        return a != null && a.isRegularFile() && a.size() == content.length && Arrays.equals(read(entry), content);
    }

    private static byte[] read(Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            return null;
        }
    }

    private static BasicFileAttributes attributes(Path p) {
        try {
            if (p.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                return Files.readAttributes(p, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            }
            if (HomeFiles.marks(p)) {
                return Files.readAttributes(p, DosFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            }
            return Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            return null;
        }
    }

    private static final Set<PosixFilePermission> READ_ONLY = Set.copyOf(PosixFilePermissions.fromString("r--r--r--"));
    private static final Set<PosixFilePermission> EXECUTABLE = Set.copyOf(PosixFilePermissions.fromString("r-xr-xr-x"));

    /**
     * Read-only for everyone; executable for everyone when asked. Without POSIX modes (Windows)
     * the DOS read-only mark is set instead, best effort, and nothing is executable (ING-88).
     */
    static void readOnly(Path file, boolean executable, Consumer<String> warnings) throws IOException {
        if (!file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            HomeFiles.markReadOnly(file, warnings);
            return;
        }
        Files.setPosixFilePermissions(file, executable ? EXECUTABLE : READ_ONLY);
    }

    /** Counts entries and temporary files; reads no content. */
    public Usage usage() {
        long[] n = new long[3];
        forEachEntry((digest, file, a) -> {
            n[0]++;
            n[1] += a.size();
        });
        forEachTemporary((file, a) -> n[2]++);
        return new Usage(n[0], n[1], n[2]);
    }

    /**
     * Deletes every entry whose digest is not in {@code digests} and every temporary file, when
     * it was last modified before {@code cutoff}. Entries are only ever renamed into place, so a
     * newer one may belong to a tree being written now and is kept. Deleting an entry never
     * changes a tree: a clone or a copy has its own data, and a hard link keeps the inode.
     */
    public Removed retain(Set<String> digests, Instant cutoff) {
        long[] n = new long[3];
        forEachEntry((digest, file, a) -> {
            if (!digests.contains(digest) && a.lastModifiedTime().toInstant().isBefore(cutoff) && delete(file)) {
                n[0]++;
                n[1] += a.size();
            }
        });
        forEachTemporary((file, a) -> {
            if (a.lastModifiedTime().toInstant().isBefore(cutoff) && delete(file)) {
                n[2]++;
            }
        });
        return new Removed(n[0], n[1], n[2]);
    }

    /**
     * The entry that may be another hard link of {@code file}, a tree file: the entry of its
     * content, when it exists. Used to mark that entry read-only again after Windows made Ingot
     * clear the mark of the record they share to delete the tree file (ING-88). Reads the file.
     */
    public Optional<Path> sharing(Path file) throws IOException {
        if (!Files.isDirectory(root.resolve("sha256"), LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        Path entry = entry(digest(file));
        return Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS) ? Optional.of(entry) : Optional.empty();
    }

    /** {@code hex(sha256(content))} of {@code file}, read as a stream: a tree file may be large. */
    private static String digest(Path file) throws IOException {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[64 * 1024];
            for (int n; (n = in.read(buffer)) > 0; ) {
                md.update(buffer, 0, n);
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    /** The Ingot home this store belongs to, inside which Ingot may clear the mark of a tree file it removes. */
    private Path home() {
        Path parent = root.toAbsolutePath().getParent();
        return parent == null ? root : parent;
    }

    /** Deletes an entry or a temporary file. Retained entries are linked by no remaining tree, so no other name needs its mark back. */
    private boolean delete(Path file) {
        try {
            return HomeFiles.deleteOwned(root, file);
        } catch (IOException e) {
            return false;
        }
    }

    private interface EntryVisitor {
        void visit(String digest, Path file, BasicFileAttributes a);
    }

    private interface FileVisitor {
        void visit(Path file, BasicFileAttributes a);
    }

    private void forEachEntry(EntryVisitor visitor) {
        Path shards = root.resolve("sha256");
        for (Path shard : list(shards)) {
            String prefix = shard.getFileName().toString();
            if (prefix.length() != 2) {
                continue;
            }
            for (Path file : list(shard)) {
                BasicFileAttributes a = attributes(file);
                if (a != null && a.isRegularFile()) {
                    visitor.visit(prefix + file.getFileName(), file, a);
                }
            }
        }
    }

    private void forEachTemporary(FileVisitor visitor) {
        for (Path file : list(root.resolve("tmp"))) {
            BasicFileAttributes a = attributes(file);
            if (a != null && a.isRegularFile()) {
                visitor.visit(file, a);
            }
        }
    }

    private static List<Path> list(Path dir) {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir)) {
            List<Path> out = new ArrayList<>();
            s.forEach(out::add);
            out.sort(null);
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list " + dir + ": " + e.getMessage(), e);
        }
    }
}
