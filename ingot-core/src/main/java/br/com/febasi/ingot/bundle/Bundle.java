package br.com.febasi.ingot.bundle;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Volumes;
import br.com.febasi.ingot.hash.ContentHash;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.source.Materialized;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * A directory of package trees with an {@link Provenance ingot.provenance} record at its root:
 * a vendored tree ({@code vendor/ingot}) or an exported bundle. Both use one format
 * (docs/bundle.md), and both are untrusted until {@link #verify(Lockfile)} has checked them
 * against {@code ingot.lock}.
 *
 * <p>The layout is fixed: the record, an optional {@code .gitattributes} with fixed content,
 * and one directory {@code <package path>@<version>} per package holding exactly the files
 * the record lists. Anything else is refused: an unlisted or missing file, a file whose
 * SHA-256 differs from the record, a symbolic link anywhere (the root included), a special
 * file, an unsafe path, or a record written for another lock. Files are opened without
 * following links, so no check reads outside the root.
 */
public final class Bundle {
    /** The attributes file written at the root, so git never converts line endings of vendored files. */
    public static final String GIT_ATTRIBUTES = ".gitattributes";
    static final String ATTRIBUTES = "# Written by Ingot: vendored files must stay byte for byte as ingot.provenance records.\n* -text\n";

    private final Path root;
    private final String label;
    private final Provenance provenance;

    private Bundle(Path root, String label, Provenance provenance) {
        this.root = root;
        this.label = label;
        this.provenance = provenance;
    }

    public Path root() {
        return root;
    }

    public Provenance provenance() {
        return provenance;
    }

    /**
     * Opens the bundle at {@code root} and checks its layout and its record, without reading
     * the package files. {@code label} names it in messages, for example {@code vendor/ingot}.
     *
     * @throws IngotException when the layout or the record is not valid
     */
    public static Bundle open(Path root, String label) {
        Path dir = root.toAbsolutePath().normalize();
        BasicFileAttributes a = attributes(dir, label);
        if (a == null) {
            throw new IngotException(label + " does not exist");
        }
        if (a.isSymbolicLink()) {
            throw new IngotException(label + " is a symbolic link; a bundle must be a real directory");
        }
        if (!a.isDirectory()) {
            throw new IngotException(label + " is not a directory");
        }
        Volumes.requireNativeAttributes(dir, "");
        Path file = dir.resolve(Provenance.FILE_NAME);
        BasicFileAttributes fa = attributes(file, label);
        if (fa == null || !fa.isRegularFile()) {
            throw new IngotException(label + " has no " + Provenance.FILE_NAME
                    + (fa != null && fa.isSymbolicLink() ? " (it is a symbolic link)" : ""));
        }
        Provenance p = Provenance.parse(label + "/" + Provenance.FILE_NAME, new String(read(file, label), StandardCharsets.UTF_8));
        Bundle b = new Bundle(dir, label, p);
        b.checkLayout();
        return b;
    }

    /** Only the record, the attributes file and the package directories (with their parents) may exist. */
    private void checkLayout() {
        Set<String> packages = new HashSet<>();
        Set<String> parents = new HashSet<>();
        for (Provenance.Entry e : provenance.packages()) {
            packages.add(e.directory());
            String d = e.directory();
            for (int i = d.indexOf('/'); i >= 0; i = d.indexOf('/', i + 1)) {
                parents.add(d.substring(0, i));
            }
        }
        walk(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                if (d.equals(root)) {
                    return FileVisitResult.CONTINUE;
                }
                String rel = relative(root, d);
                if (packages.contains(rel)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                if (parents.contains(rel)) {
                    return FileVisitResult.CONTINUE;
                }
                throw unexpected(rel + "/", "a directory that " + Provenance.FILE_NAME + " does not list");
            }

            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                String rel = relative(root, f);
                if (attrs.isSymbolicLink()) {
                    throw unexpected(rel, "a symbolic link");
                }
                if (rel.equals(Provenance.FILE_NAME) && attrs.isRegularFile()) {
                    return FileVisitResult.CONTINUE;
                }
                if (rel.equals(GIT_ATTRIBUTES) && attrs.isRegularFile()) {
                    if (!new String(read(f, label), StandardCharsets.UTF_8).equals(ATTRIBUTES)) {
                        throw unexpected(rel, "changed; Ingot writes it with fixed content");
                    }
                    return FileVisitResult.CONTINUE;
                }
                throw unexpected(rel, "a file that " + Provenance.FILE_NAME + " does not list");
            }
        });
    }

    /**
     * Why this bundle is not a copy of {@code lock}, or empty when every locked package and
     * nothing else is in it, with the same version, source, tag, commit and hash, and the
     * record names this lock's digest.
     */
    public Optional<String> mismatch(Lockfile lock) {
        List<String> notes = new ArrayList<>();
        Map<String, Provenance.Entry> byPath = new HashMap<>();
        provenance.packages().forEach(e -> byPath.put(e.path(), e));
        for (LockEntry e : lock.entries()) {
            Provenance.Entry b = byPath.remove(e.path());
            if (b == null) {
                notes.add(Lockfile.FILE_NAME + " has " + e.path() + " " + e.version() + " and the bundle does not");
            } else if (!b.copies(e)) {
                notes.add("the bundle has " + e.path() + " " + b.version() + " at commit " + abbreviate(b.commit()) + " (" + b.hash()
                        + ") and " + Lockfile.FILE_NAME + " has " + e.version() + " at commit " + abbreviate(e.commit()) + " (" + e.hash() + ")");
            }
        }
        byPath.keySet().stream().sorted().forEach(p -> notes.add("the bundle has " + p + " and " + Lockfile.FILE_NAME + " does not"));
        if (notes.isEmpty() && !provenance.lock().equals(lock.digest())) {
            notes.add("it was written for a different " + Lockfile.FILE_NAME + " (" + provenance.lock() + ", this one is "
                    + lock.digest() + ")");
        }
        return notes.isEmpty() ? Optional.empty() : Optional.of(String.join("; ", notes));
    }

    /**
     * Checks that this bundle is a copy of {@code lock} and that every package tree holds
     * exactly its recorded files; returns the verified trees by package path.
     *
     * @throws IngotException naming the first difference
     */
    public Map<String, Materialized> verify(Lockfile lock) {
        Optional<String> reason = mismatch(lock);
        if (reason.isPresent()) {
            throw new IngotException(label + " does not match " + Lockfile.FILE_NAME + ": " + reason.get());
        }
        Map<String, Materialized> out = new LinkedHashMap<>();
        for (Provenance.Entry e : provenance.packages()) {
            out.put(e.path(), verify(e));
        }
        return out;
    }

    /** The record of {@code path}, when this bundle has one. */
    public Optional<Provenance.Entry> entry(String path) {
        return provenance.packages().stream().filter(e -> e.path().equals(path)).findFirst();
    }

    /**
     * Reads every file of one package tree and compares it with the record.
     *
     * @throws IngotException naming the first file that is modified, missing or unexpected
     */
    public Materialized verify(Provenance.Entry e) {
        Path dir = packageDirectory(e);
        Map<String, String> expected = new HashMap<>();
        e.files().forEach(f -> expected.put(f.path(), f.sha256()));
        Set<String> seen = new HashSet<>();
        Set<String> parents = new HashSet<>();
        for (Provenance.FileDigest f : e.files()) {
            for (int i = f.path().indexOf('/'); i >= 0; i = f.path().indexOf('/', i + 1)) {
                parents.add(f.path().substring(0, i));
            }
        }
        ContentHash hash = new ContentHash();
        walk(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                if (!d.equals(dir) && !parents.contains(relative(dir, d))) {
                    throw unexpected(e.directory() + "/" + relative(dir, d) + "/", "a directory that " + Provenance.FILE_NAME
                            + " does not list");
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                String rel = relative(dir, f);
                String name = e.directory() + "/" + rel;
                if (attrs.isSymbolicLink()) {
                    throw unexpected(name, "a symbolic link; bundles carry regular files only");
                }
                if (!attrs.isRegularFile()) {
                    throw unexpected(name, "not a regular file");
                }
                String want = expected.get(rel);
                if (want == null) {
                    throw unexpected(name, "a file that " + Provenance.FILE_NAME + " does not list");
                }
                String found = ContentHash.fileDigest(read(f, label));
                if (!found.equals(want)) {
                    throw new IngotException(label + ": " + name + " was modified (" + Provenance.FILE_NAME + " records sha256 "
                            + want + ", the file has " + found + "). Restore it, or run `ingot vendor` again.");
                }
                seen.add(rel);
                hash.addDigest(rel, found);
                return FileVisitResult.CONTINUE;
            }
        });
        for (Provenance.FileDigest f : e.files()) {
            if (!seen.contains(f.path())) {
                throw new IngotException(label + ": " + e.directory() + "/" + f.path() + " is missing");
            }
        }
        if (!hash.value().equals(e.hash())) {
            throw new IngotException(label + ": the content of " + e.directory() + " does not match its hash " + e.hash());
        }
        return new Materialized(dir, e.hash());
    }

    /**
     * Reads {@code file} of package {@code e} after checking it against the record, without
     * reading the rest of the tree. Empty when the record does not list the file.
     */
    public Optional<byte[]> file(Provenance.Entry e, String file) {
        Optional<Provenance.FileDigest> listed = e.files().stream().filter(f -> f.path().equals(file)).findFirst();
        if (listed.isEmpty()) {
            return Optional.empty();
        }
        Path dir = packageDirectory(e);
        Path p = dir;
        for (String segment : file.split("/")) {
            BasicFileAttributes a = attributes(p, label);
            if (a == null || !a.isDirectory()) {
                throw new IngotException(label + ": " + e.directory() + "/" + file + " is missing");
            }
            p = p.resolve(segment);
        }
        BasicFileAttributes a = attributes(p, label);
        if (a == null || !a.isRegularFile()) {
            throw new IngotException(label + ": " + e.directory() + "/" + file + " is missing or not a regular file");
        }
        byte[] content = read(p, label);
        if (!ContentHash.fileDigest(content).equals(listed.get().sha256())) {
            throw new IngotException(label + ": " + e.directory() + "/" + file + " was modified");
        }
        return Optional.of(content);
    }

    /** The package directory, after checking that it and every directory above it is a real directory. */
    private Path packageDirectory(Provenance.Entry e) {
        Path p = root;
        for (String segment : e.directory().split("/")) {
            p = p.resolve(segment);
            BasicFileAttributes a = attributes(p, label);
            if (a == null) {
                throw new IngotException(label + ": " + e.directory() + " is missing");
            }
            if (!a.isDirectory()) {
                throw unexpected(relative(root, p), a.isSymbolicLink() ? "a symbolic link" : "not a directory");
            }
        }
        return p;
    }

    /**
     * Writes the trees of every package of {@code lock} into a new bundle at {@code target},
     * replacing what was there only after the new bundle verified. {@code trees} maps each
     * package path to a tree already checked against the lock; the copy is hashed again and
     * must match it. Temporary directories go to {@code scratch}, a real directory on the same
     * file system as {@code target} that the caller checked holds no symbolic link.
     *
     * @param kind {@link Provenance#VENDOR} or {@link Provenance#EXPORT}
     * @param tool the Ingot writing it, recorded in the provenance
     */
    public static Bundle write(Path target, Path scratch, String label, String kind, String tool, Lockfile lock,
            Map<String, Path> trees) {
        Path dest = target.toAbsolutePath().normalize();
        Volumes.requireNativeAttributes(dest, "");
        Path tmp = temporary(scratch);
        try {
            List<Provenance.Entry> entries = new ArrayList<>();
            for (LockEntry e : lock.entries()) {
                Path from = trees.get(e.path());
                if (from == null) {
                    throw new IllegalArgumentException("no tree for " + e.path());
                }
                String problem = Provenance.packageProblem(e.path(), e.version());
                if (problem != null) {
                    throw new IngotException(Lockfile.FILE_NAME + " has an entry that cannot be written to a bundle: " + problem);
                }
                entries.add(copyTree(e, from, tmp.resolve(e.path() + "@" + e.version())));
            }
            Provenance p = new Provenance(kind, tool, Instant.now().truncatedTo(ChronoUnit.SECONDS).toString(), lock.digest(), entries);
            Files.writeString(tmp.resolve(Provenance.FILE_NAME), p.render(), StandardCharsets.UTF_8);
            Files.writeString(tmp.resolve(GIT_ATTRIBUTES), ATTRIBUTES, StandardCharsets.UTF_8);
            open(tmp, label).verify(lock);
            Files.createDirectories(dest.getParent());
            replace(tmp, dest, scratch);
            tmp = null;
            return open(dest, label);
        } catch (IOException ex) {
            throw new IngotException("cannot write " + label + ": " + ex.getMessage(), ex);
        } finally {
            if (tmp != null) {
                delete(tmp);
            }
        }
    }

    /**
     * Copies the files this bundle's record lists, and the record itself, into a new bundle at
     * {@code target}, then verifies the copy against {@code lock} before it replaces what was
     * there. Only listed files are read, each through {@link #file}, so nothing outside the
     * record is copied; the final check is made on the copy, not on this bundle.
     */
    public Bundle copyTo(Path target, Path scratch, String targetLabel, Lockfile lock) {
        Path dest = target.toAbsolutePath().normalize();
        Volumes.requireNativeAttributes(dest, "");
        Path tmp = temporary(scratch);
        try {
            for (Provenance.Entry e : provenance.packages()) {
                Path to = tmp.resolve(e.directory());
                Files.createDirectories(to);
                for (Provenance.FileDigest f : e.files()) {
                    byte[] content = file(e, f.path()).orElseThrow();
                    Path out = to.resolve(f.path());
                    Files.createDirectories(out.getParent());
                    Files.write(out, content);
                }
            }
            Files.write(tmp.resolve(Provenance.FILE_NAME), read(root.resolve(Provenance.FILE_NAME), label));
            if (Files.exists(root.resolve(GIT_ATTRIBUTES), LinkOption.NOFOLLOW_LINKS)) {
                Files.writeString(tmp.resolve(GIT_ATTRIBUTES), ATTRIBUTES, StandardCharsets.UTF_8);
            }
            open(tmp, targetLabel).verify(lock);
            Files.createDirectories(dest.getParent());
            replace(tmp, dest, scratch);
            tmp = null;
            return open(dest, targetLabel);
        } catch (IOException ex) {
            throw new IngotException("cannot write " + targetLabel + ": " + ex.getMessage(), ex);
        } finally {
            if (tmp != null) {
                delete(tmp);
            }
        }
    }

    private static Provenance.Entry copyTree(LockEntry e, Path from, Path to) throws IOException {
        List<Provenance.FileDigest> files = new ArrayList<>();
        ContentHash hash = new ContentHash();
        walk(from, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                String rel = relative(from, f);
                if (attrs.isSymbolicLink()) {
                    throw new IngotException(e.path() + " contains the symbolic link " + rel
                            + "; vendored and exported trees carry regular files only (docs/bundle.md)");
                }
                if (!attrs.isRegularFile()) {
                    throw new IngotException(e.path() + " contains " + rel + ", which is not a regular file");
                }
                String problem = Provenance.pathProblem(rel);
                if (problem != null) {
                    throw new IngotException(e.path() + " contains the unsafe path " + rel + ": " + problem);
                }
                byte[] content = read(f, e.path());
                try {
                    Path out = to.resolve(rel);
                    Files.createDirectories(out.getParent());
                    Files.write(out, content);
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
                String digest = ContentHash.fileDigest(content);
                files.add(new Provenance.FileDigest(rel, digest));
                hash.addDigest(rel, digest);
                return FileVisitResult.CONTINUE;
            }
        });
        Files.createDirectories(to);
        if (!hash.value().equals(e.hash())) {
            throw new IngotException("the sources of " + e.path() + " changed while they were copied (locked " + e.hash()
                    + ", copied " + hash.value() + ")");
        }
        return Provenance.Entry.of(e, files);
    }

    /**
     * A new empty directory in {@code scratch}, which the caller has checked is a real
     * directory on the same file system as the destination, so the final rename is atomic.
     */
    static Path temporary(Path scratch) {
        try {
            Files.createDirectories(scratch);
            return Files.createTempDirectory(scratch, "bundle-");
        } catch (IOException e) {
            throw new IngotException("cannot create a directory in " + scratch + ": " + e.getMessage(), e);
        }
    }

    /**
     * Moves {@code tmp} to {@code dest}. An existing {@code dest} is first moved aside into
     * {@code scratch}; when the new tree cannot be moved in, the previous one is moved back
     * before the failure is reported, so {@code dest} is never left missing. The previous tree
     * is deleted last.
     */
    static void replace(Path tmp, Path dest, Path scratch) throws IOException {
        Path old = null;
        if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) {
            old = Files.createTempDirectory(scratch, "previous-");
            Files.delete(old);
            Files.move(dest, old, StandardCopyOption.ATOMIC_MOVE);
        }
        try {
            try {
                Files.move(tmp, dest, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, dest);
            }
        } catch (IOException | RuntimeException e) {
            if (old != null) {
                try {
                    Files.move(old, dest, StandardCopyOption.ATOMIC_MOVE);
                    old = null;
                } catch (IOException restore) {
                    e.addSuppressed(restore);
                }
            }
            throw e;
        }
        if (old != null) {
            delete(old);
        }
    }

    /** Deletes a tree without following links. Best effort. */
    static void delete(Path root) {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best effort: a leftover .ingot-tmp- or .ingot-old- directory is never read as a bundle.
                }
            });
        } catch (IOException | UncheckedIOException ignored) {
            // Same as above.
        }
    }

    private IngotException unexpected(String name, String what) {
        return new IngotException(label + ": " + name + " is " + what + ". A bundle holds only the files "
                + Provenance.FILE_NAME + " lists (docs/bundle.md).");
    }

    private static void walk(Path dir, SimpleFileVisitor<Path> visitor) {
        try {
            Files.walkFileTree(dir, EnumSet.noneOf(FileVisitOption.class), Integer.MAX_VALUE, visitor);
        } catch (IOException e) {
            throw new IngotException("cannot read " + dir + ": " + e.getMessage(), e);
        } catch (UncheckedIOException e) {
            throw new IngotException("cannot read " + dir + ": " + e.getCause().getMessage(), e);
        }
    }

    private static BasicFileAttributes attributes(Path p, String label) {
        try {
            return Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (java.nio.file.NoSuchFileException e) {
            return null;
        } catch (IOException e) {
            throw new IngotException(label + ": cannot read " + p + ": " + e.getMessage(), e);
        }
    }

    /** Reads a file without following a link in its last component. */
    private static byte[] read(Path f, String label) {
        try (InputStream in = Files.newInputStream(f, LinkOption.NOFOLLOW_LINKS)) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new IngotException(label + ": cannot read " + f + ": " + e.getMessage(), e);
        }
    }

    private static String relative(Path base, Path p) {
        return base.relativize(p).toString().replace('\\', '/');
    }

    private static String abbreviate(String commit) {
        return commit.length() > 12 ? commit.substring(0, 12) : commit;
    }
}
