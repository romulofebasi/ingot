package br.com.febasi.ingot;

import br.com.febasi.ingot.bundle.Bundle;
import br.com.febasi.ingot.bundle.Provenance;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.manifest.PackageInfo;
import br.com.febasi.ingot.output.OutputTransport;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.PackageRef;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Cache directories (ING-33, docs/cache.md): the source trees and the compiled outputs of one
 * lock, carried from a machine that has them to a clean one, for CI caches and team caches.
 *
 * <p>A cache directory is a plain directory, never an archive: the transport (a CI cache action,
 * {@code rsync}, an object store) compresses it, and its entries can be copied one by one.
 *
 * <pre>
 * &lt;dir&gt;/
 * ├── ingot-cache            "ingot.cache/1", fixed content
 * ├── sources/&lt;digest&gt;/      one package as a one-package bundle (docs/bundle.md), kind "cache"
 * └── outputs/&lt;key&gt;/         one compiled package, as INGOT_HOME/build/&lt;key&gt;
 * </pre>
 *
 * <p>A source entry is named by the {@link Lockfile#digest() digest} of a lock that holds only that
 * package's entry, and its record copies that entry: it is verified with every rule of
 * {@link Bundle}, file by file, against the importing checkout's {@code ingot.lock}, and the bytes
 * are hashed again when they are written into {@code INGOT_HOME/src}. A cache directory is never
 * trusted for sources.
 *
 * <p>Compiled outputs cannot be checked against the lock: a jar is not in it. They are read only
 * when the importer opts in, only under a key computed again here from the lock, the verified
 * sources and the JDK the record names, and a sample is compiled again and compared byte for byte
 * ({@link OutputTransport}). The trust in a compiled output is the trust in the job that wrote
 * the cache.
 */
public final class CacheTransport {
    /**
     * What {@link #export} did: entries written, entries already there and valid, entries removed
     * with {@code prune}, and compiled outputs left out because they came from a cache directory.
     */
    public record Exported(int sources, int outputs, int kept, int removed, int importedLeftOut) {}

    /**
     * What {@link #importFrom} did.
     *
     * @param sources trees written into {@code INGOT_HOME/src}
     * @param present locked packages whose tree was already verified in this home
     * @param outputs compiled packages written into {@code INGOT_HOME/build}
     * @param presentOutputs compiled packages of this lock that the home already had
     * @param checked compiled packages compiled again and compared before any was imported
     * @param outputsOffered the cache holds compiled outputs that were not read, because the
     *     importer did not opt in
     */
    public record Imported(int sources, int present, int outputs, int presentOutputs, int checked, boolean outputsOffered) {}

    /** How many compiled packages {@code ingot store import --trust-outputs} compiles again by default. */
    public static final int DEFAULT_CHECKS = 1;

    /** The file that marks a cache directory, with fixed content. */
    public static final String MARKER = "ingot-cache";

    static final String FORMAT = "ingot.cache/1\n";
    static final String SOURCES = "sources";
    static final String OUTPUTS = "outputs";
    private static final Pattern NAME = Pattern.compile("[0-9a-f]{64}");

    private final Workspace workspace;
    private final Consumer<String> warnings;

    public CacheTransport(Workspace workspace, Consumer<String> warnings) {
        this.workspace = workspace;
        this.warnings = warnings;
    }

    /**
     * Adds the locked packages' source trees and their compiled outputs in this home to the cache
     * directory {@code dir}, which must be missing, empty or a cache directory. An entry already
     * there that still verifies is kept; one that does not is written again. With {@code prune},
     * entries that the current lock does not use are removed, so the directory holds one lock.
     *
     * <p>Sources are not exported for a project whose manifest chooses {@code transport = "vendor"}
     * or {@code "import"}: its own transport supplies them (ADR-0008). A package whose tree holds a
     * symbolic link is left to git, as for bundles.
     *
     * @param tool the Ingot writing the records, for example {@code ingot 0.6.0}
     */
    public Exported export(Path dir, String tool, boolean prune) {
        return export(dir, tool, prune, false);
    }

    /**
     * {@link #export(Path, String, boolean)}. A compiled output that this home imported from a
     * cache directory is not written into {@code dir} unless {@code includeImported}: it was trusted
     * on the word of that cache's writer, and passing it on would extend that trust to another
     * cache. One already in {@code dir} is kept.
     */
    public Exported export(Path dir, String tool, boolean prune, boolean includeImported) {
        Lockfile lock = requireLock();
        Path root = prepare(dir);
        Path scratch = root.getParent();
        Workspace.LockResult r = workspace.lock(true, false);
        int written = 0;
        int kept = 0;
        Set<String> keep = new HashSet<>();
        if (workspace.manifest().pkg().transport().equals(PackageInfo.GIT)) {
            for (LockEntry e : lock.entries()) {
                Lockfile alone = new Lockfile(List.of(e));
                String name = name(alone);
                Path target = root.resolve(SOURCES).resolve(name);
                Path tree = r.sources().get(e.path()).directory();
                if (hasLink(tree)) {
                    warnings.accept(e.path() + " " + e.version() + " is not exported to the cache: its tree holds a symbolic link,"
                            + " and cache entries carry regular files only (docs/bundle.md#symbolic-links); git serves it");
                    continue;
                }
                keep.add(SOURCES + "/" + name);
                if (exists(target) && valid(target, alone)) {
                    kept++;
                    continue;
                }
                Bundle.write(target, scratch, label(root, SOURCES, name), Provenance.CACHE, tool, alone, Map.of(e.path(), tree));
                written++;
            }
        }
        OutputTransport.Exported out = new OutputTransport(home(), warnings).export(r.resolution(), r.sources(), root.resolve(OUTPUTS),
                scratch, includeImported);
        out.keys().forEach(k -> keep.add(OUTPUTS + "/" + k));
        int removed = prune ? prune(root, keep) : 0;
        return new Exported(written, out.written(), kept + out.kept(), removed, out.importedLeftOut());
    }

    /**
     * Imports what the cache directory {@code dir} holds for this checkout's {@code ingot.lock}
     * into the Ingot home: every locked package's tree, after checking it against the lock file by
     * file, and, with {@code trustOutputs}, the compiled outputs whose keys this lock and this
     * checkout's sources give. Entries for other locks are ignored, so a cache of an earlier lock
     * still serves the packages that did not change. Nothing is written into the project.
     *
     * @param checks how many imported outputs to compile again and compare before importing any
     *     (with {@code trustOutputs}); 0 compiles none
     */
    public Imported importFrom(Path dir, boolean trustOutputs, int checks) {
        Lockfile lock = requireLock();
        Path root = open(dir);
        // Trees and compiled outputs go into the home: refused where macOS would add AppleDouble files (ING-38).
        Volumes.requireNativeAttributes(home(), "the Ingot home (INGOT_HOME)");
        workspace.register();
        int imported = 0;
        int present = 0;
        if (workspace.manifest().pkg().transport().equals(PackageInfo.GIT)) {
            for (LockEntry e : lock.entries()) {
                PackageRef ref = new PackageRef(e.path(), e.source());
                if (workspace.source().verifiedTree(ref, e.version(), e.commit(), e.hash()).isPresent()) {
                    present++;
                    continue;
                }
                Lockfile alone = new Lockfile(List.of(e));
                String name = name(alone);
                Path entry = root.resolve(SOURCES).resolve(name);
                if (!exists(entry)) {
                    continue;
                }
                Bundle b = Bundle.open(entry, label(root, SOURCES, name));
                if (!b.provenance().kind().equals(Provenance.CACHE)) {
                    throw new IngotException(label(root, SOURCES, name) + " is a bundle of kind \"" + b.provenance().kind()
                            + "\", not a cache entry");
                }
                b.verify(alone);
                Provenance.Entry p = b.provenance().packages().getFirst();
                Map<String, byte[]> files = new LinkedHashMap<>();
                for (Provenance.FileDigest f : p.files()) {
                    files.put(f.path(), b.file(p, f.path()).orElseThrow());
                }
                Optional<Materialized> m = workspace.source().install(ref, e.version(), e.commit(), e.hash(), files);
                if (m.isEmpty()) {
                    throw new IngotException("this Ingot home cannot take source trees from a cache directory");
                }
                imported++;
            }
        }
        Path outputs = root.resolve(OUTPUTS);
        if (!trustOutputs) {
            return new Imported(imported, present, 0, 0, 0, !children(outputs).isEmpty());
        }
        // Packages the cache did not have come from git here, and only those: every other tree is recorded.
        workspace.fetch();
        Workspace.LockResult r = workspace.lock(true, false);
        OutputTransport.Imported out = new OutputTransport(home(), warnings).importFrom(outputs, r.resolution(), r.sources(), checks);
        return new Imported(imported, present, out.imported(), out.present(), out.checked(), false);
    }

    private Lockfile requireLock() {
        return workspace.lockfile().orElseThrow(() -> new IngotException(
                "there is no " + Lockfile.FILE_NAME + " in " + workspace.directory() + "; run `ingot lock` first"));
    }

    private Path home() {
        return workspace.source().home().orElseThrow(() -> new IngotException("a cache directory needs an Ingot home (INGOT_HOME)"));
    }

    /** The digest that names the entry of a one-package lock: its {@link Lockfile#digest()} without the prefix. */
    static String name(Lockfile alone) {
        return alone.digest().substring("sha256:".length());
    }

    private static String label(Path root, String kind, String name) {
        return root + "/" + kind + "/" + name;
    }

    /**
     * The cache directory {@code dir} for writing: created when missing; an existing one must be a
     * real directory and empty or a cache directory. Its real path, so temporary entries are
     * created next to it and renamed in on one file system.
     */
    private Path prepare(Path dir) {
        Path abs = dir.toAbsolutePath().normalize();
        Volumes.requireNativeAttributes(abs, "the cache directory");
        BasicFileAttributes a = attributes(abs);
        if (a != null && a.isSymbolicLink()) {
            throw new IngotException(abs + " is a symbolic link; a cache directory must be a real directory");
        }
        try {
            if (a == null) {
                Files.createDirectories(abs);
            } else if (!a.isDirectory()) {
                throw new IngotException(abs + " is not a directory");
            }
            Path root = abs.getParent().toRealPath().resolve(abs.getFileName().toString());
            if (attributes(root.resolve(MARKER)) == null) {
                if (!children(root).isEmpty()) {
                    throw new IngotException(root + " is not a cache directory (it has no " + MARKER + ") and is not empty;"
                            + " export writes a new cache directory or adds to one");
                }
                Files.writeString(root.resolve(MARKER), FORMAT, StandardCharsets.UTF_8);
            }
            checkLayout(root, null);
            Files.createDirectories(root.resolve(SOURCES));
            Files.createDirectories(root.resolve(OUTPUTS));
            return root;
        } catch (IOException e) {
            throw new IngotException("cannot write the cache directory " + abs + ": " + e.getMessage(), e);
        }
    }

    /**
     * The cache directory {@code dir} for reading, after the checks of {@link #checkLayout}. A
     * stray file or a misnamed entry is skipped with a warning: no lock would read it, and in a
     * shared cache it must not stop every project. Entries a lock uses are checked when they are read.
     */
    private Path open(Path dir) {
        Path root = dir.toAbsolutePath().normalize();
        Volumes.requireNativeAttributes(root, "the cache directory");
        BasicFileAttributes a = attributes(root);
        if (a == null) {
            throw new IngotException(root + " does not exist");
        }
        if (a.isSymbolicLink()) {
            throw new IngotException(root + " is a symbolic link; a cache directory must be a real directory");
        }
        if (!a.isDirectory()) {
            throw new IngotException(root + " is not a directory");
        }
        checkLayout(root, warnings);
        return root;
    }

    /**
     * A cache directory holds its marker with the expected content and, optionally, the real
     * directories {@code sources} and {@code outputs}, whose children are real directories named by
     * a hex SHA-256. A wrong or missing marker, or {@code sources} or {@code outputs} that is not a
     * real directory, is always an error. Anything else is an error when {@code stray} is
     * {@code null} (export, which writes there) and otherwise reported to it and never read.
     */
    private static void checkLayout(Path root, Consumer<String> stray) {
        BasicFileAttributes m = attributes(root.resolve(MARKER));
        if (m == null || !m.isRegularFile()) {
            throw new IngotException(root + " is not a cache directory: it has no " + MARKER + " file"
                    + (m != null && m.isSymbolicLink() ? " (it is a symbolic link)" : ""));
        }
        if (!FORMAT.equals(readSmall(root.resolve(MARKER)))) {
            throw new IngotException(root + "/" + MARKER + " does not say " + FORMAT.strip()
                    + "; this Ingot reads cache directories of that format only");
        }
        for (Path p : children(root)) {
            String n = p.getFileName().toString();
            if (n.equals(MARKER)) {
                continue;
            }
            if (!n.equals(SOURCES) && !n.equals(OUTPUTS)) {
                stray(stray, root + "/" + n + " is not part of a cache directory (only " + MARKER + ", " + SOURCES + "/ and "
                        + OUTPUTS + "/ are)");
                continue;
            }
            requireDirectory(p, root + "/" + n);
            for (Path c : children(p)) {
                String name = c.getFileName().toString();
                if (!NAME.matcher(name).matches()) {
                    stray(stray, root + "/" + n + "/" + name + " is not a cache entry: entries are named by a hex SHA-256");
                } else if (stray == null) {
                    requireDirectory(c, root + "/" + n + "/" + name);
                }
            }
        }
    }

    private static void stray(Consumer<String> stray, String problem) {
        if (stray == null) {
            throw new IngotException(problem);
        }
        stray.accept("skipped: " + problem);
    }

    private static void requireDirectory(Path p, String label) {
        BasicFileAttributes a = attributes(p);
        if (a == null) {
            throw new IngotException(label + " disappeared while it was read");
        }
        if (a.isSymbolicLink()) {
            throw new IngotException(label + " is a symbolic link; a cache directory holds real directories and regular files only");
        }
        if (!a.isDirectory()) {
            throw new IngotException(label + " is not a directory");
        }
    }

    /** Whether the one-package bundle at {@code entry} verifies against {@code alone}. */
    private static boolean valid(Path entry, Lockfile alone) {
        try {
            Bundle b = Bundle.open(entry, entry.toString());
            b.verify(alone);
            return b.provenance().kind().equals(Provenance.CACHE);
        } catch (IngotException e) {
            return false;
        }
    }

    /** Removes every entry not in {@code keep} ({@code sources/<name>} or {@code outputs/<name>}). */
    private static int prune(Path root, Set<String> keep) {
        int removed = 0;
        for (String kind : List.of(SOURCES, OUTPUTS)) {
            for (Path entry : children(root.resolve(kind))) {
                if (!keep.contains(kind + "/" + entry.getFileName())) {
                    delete(entry);
                    removed++;
                }
            }
        }
        return removed;
    }

    private static boolean hasLink(Path tree) {
        try (Stream<Path> walk = Files.walk(tree)) {
            return walk.anyMatch(Files::isSymbolicLink);
        } catch (IOException | UncheckedIOException e) {
            throw new IngotException("cannot read " + tree + ": " + e.getMessage(), e);
        }
    }

    private static boolean exists(Path p) {
        return attributes(p) != null;
    }

    private static BasicFileAttributes attributes(Path p) {
        try {
            return Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException e) {
            throw new IngotException("cannot read " + p + ": " + e.getMessage(), e);
        }
    }

    /** The entries of {@code dir}, sorted; empty when it does not exist. Links are listed, not followed. */
    private static List<Path> children(Path dir) {
        BasicFileAttributes a = attributes(dir);
        if (a == null || !a.isDirectory()) {
            return List.of();
        }
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir)) {
            List<Path> out = new ArrayList<>();
            s.forEach(out::add);
            out.sort(null);
            return out;
        } catch (IOException e) {
            throw new IngotException("cannot read " + dir + ": " + e.getMessage(), e);
        }
    }

    private static String readSmall(Path file) {
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            return new String(in.readNBytes(256), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IngotException("cannot read " + file + ": " + e.getMessage(), e);
        }
    }

    /** Deletes a tree without following links; read-only files go too, since their directories are writable. */
    private static void delete(Path root) {
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException | UncheckedIOException e) {
            throw new IngotException("cannot remove " + root + ": " + e.getMessage(), e);
        }
    }
}
