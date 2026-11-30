package br.com.febasi.ingot;

import br.com.febasi.ingot.hash.ContentHash;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.store.Store;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * {@code ingot store status} and {@code ingot store prune} (docs/store.md): what the store and
 * the source trees of one Ingot home hold, and the removal of what no lock on the machine uses.
 */
public final class StoreMaintenance {
    /**
     * Trees, entries and temporary files written within this period are never pruned: they may
     * belong to a command that is materializing them now, before its project's lock exists.
     */
    public static final Duration GRACE = Duration.ofHours(1);

    /**
     * The state of a home.
     *
     * @param treeBytes the logical size of the trees: clones and hard links share their data with the store
     */
    public record Status(Path store, Store.Mode mode, Store.Link link, Store.Usage usage, int trees, long treeBytes, int projects) {}

    /** What {@link #prune} removed. Sizes are logical, as {@link Status} reports them. */
    public record Pruned(int projects, int trees, long treeBytes, long entries, long entryBytes, int records, long temporary) {}

    private StoreMaintenance() {}

    public static Status status(GitSource source) {
        Path home = home(source);
        List<Path> trees = source.trees();
        long bytes = 0;
        for (Path t : trees) {
            bytes += GitSource.size(t);
        }
        Store store = source.store();
        return new Status(store.root(), store.mode(), store.link(), store.usage(), trees.size(), bytes, Projects.list(home).size());
    }

    /**
     * Removes the source trees no registered project's {@code ingot.lock} references, then the
     * store entries no remaining tree holds, then stale verification records and temporary
     * files. Nothing written after {@code cutoff} is removed. Mirrors are never touched, so a
     * pruned tree that is needed again is materialized from its mirror without the network.
     *
     * @throws IngotException when a registered project's lock cannot be read: what it references is unknown
     */
    public static Pruned prune(GitSource source, Instant cutoff) {
        Path home = home(source);
        Set<String> live = new HashSet<>();
        int dropped = 0;
        for (Projects.Entry p : Projects.list(home)) {
            Path project = p.project();
            if (!Files.isRegularFile(project.resolve(Lockfile.FILE_NAME), LinkOption.NOFOLLOW_LINKS)) {
                if (p.registered().isBefore(cutoff) && delete(p.file())) {
                    dropped++;
                }
                continue;
            }
            Optional<Lockfile> lock;
            try {
                lock = Lockfile.read(project);
            } catch (IngotException e) {
                throw new IngotException("cannot read " + project.resolve(Lockfile.FILE_NAME) + ", so the trees it references are"
                        + " unknown: " + e.getMessage() + ". Fix it, or delete the project, and prune again.", e);
            }
            for (LockEntry e : lock.map(Lockfile::entries).orElse(List.of())) {
                live.add(GitSource.treeName(e.path(), e.version(), e.commit()));
            }
        }
        GitSource.TreePrune trees = source.pruneTrees(live, cutoff);
        Store store = source.store();
        Store.Usage usage = store.usage();
        Set<String> digests = new HashSet<>();
        if (usage.entries() > 0) {
            for (Path tree : trees.kept()) {
                digests(tree, digests);
            }
        }
        Store.Removed removed = store.retain(digests, cutoff);
        return new Pruned(dropped, trees.removed(), trees.bytes(), removed.entries(), removed.bytes(), trees.records(),
                removed.temporary() + trees.temporary());
    }

    /** Adds the digest of every regular file of {@code tree}; links are not followed. */
    private static void digests(Path tree, Set<String> out) {
        try (Stream<Path> walk = Files.walk(tree)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (a.isRegularFile()) {
                    out.add(ContentHash.fileDigest(Files.readAllBytes(p)));
                }
            }
        } catch (IOException | UncheckedIOException e) {
            throw new IngotException("cannot read the source tree " + tree + ": " + e.getMessage()
                    + ". No store entry was removed.", e);
        }
    }

    private static boolean delete(Path file) {
        try {
            return Files.deleteIfExists(file);
        } catch (IOException e) {
            return false;
        }
    }

    private static Path home(GitSource source) {
        return source.home().orElseThrow();
    }
}
