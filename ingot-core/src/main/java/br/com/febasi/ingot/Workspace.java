package br.com.febasi.ingot;

import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.model.ModelBuilder;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import br.com.febasi.ingot.resolve.Resolver;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.PackageSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * A project directory with an {@code ingot.toml}: the entry point every integration uses
 * (CLI, bridges, LSP). It applies the verification rules of docs/lockfile.md.
 */
public final class Workspace {
    /** The outcome of {@link #lock}. */
    public record LockResult(Resolution resolution, Lockfile lockfile, Map<String, Materialized> sources, boolean changed) {}

    private final Path dir;
    private final PackageSource source;
    private Manifest manifest;

    public Workspace(Path dir, PackageSource source) {
        this.dir = dir.toAbsolutePath().normalize();
        this.source = source;
    }

    public Path directory() {
        return dir;
    }

    public Manifest manifest() {
        if (manifest == null) {
            manifest = ManifestParser.read(dir);
        }
        return manifest;
    }

    public Optional<Lockfile> lockfile() {
        return Lockfile.read(dir);
    }

    /** Resolves without touching the lock or materializing sources. */
    public Resolution resolve() {
        return new Resolver(source).resolve(manifest());
    }

    /**
     * Resolves, materializes and hashes every package, and checks the existing lock.
     *
     * @param locked fail instead of changing the lock ({@code --locked})
     * @param write write {@code ingot.lock} when it changed
     */
    public LockResult lock(boolean locked, boolean write) {
        Resolution res = resolve();
        Optional<Lockfile> existing = lockfile();
        if (locked && existing.isEmpty()) {
            throw new IngotException("there is no " + Lockfile.FILE_NAME + " in " + dir + "; run `ingot lock` first");
        }
        existing.ifPresent(lock -> checkTags(res, lock));

        Map<String, Materialized> sources = new LinkedHashMap<>();
        List<LockEntry> entries = new ArrayList<>();
        for (ResolvedPackage p : res.packages()) {
            Materialized m = source.materialize(p.ref(), p.version(), p.commit());
            existing.flatMap(l -> l.find(p.path())).ifPresent(e -> {
                if (e.commit().equals(p.commit()) && !e.hash().equals(m.hash())) {
                    throw new IngotException("the content of " + p.path() + " at commit " + p.commit()
                            + " does not match " + Lockfile.FILE_NAME + " (locked " + e.hash() + ", found " + m.hash() + ")");
                }
            });
            sources.put(p.path(), m);
            entries.add(new LockEntry(p.path(), p.version(), p.ref().url(), p.tag() == null ? "" : p.tag(), p.commit(), m.hash(),
                    p.dependencies()));
        }
        Lockfile next = new Lockfile(entries);
        boolean changed = existing.map(l -> !l.equals(next)).orElse(true);
        if (locked && changed) {
            throw new IngotException(Lockfile.FILE_NAME + " is out of date: " + difference(existing.get(), next)
                    + ". Run `ingot lock` and commit the result.");
        }
        if (write && changed) {
            writeLock(next);
        }
        return new LockResult(res, next, sources, changed);
    }

    /** Materializes every locked package and verifies its content hash, without resolving. */
    public List<Materialized> fetch() {
        Lockfile lock = lockfile().orElseThrow(() -> new IngotException(
                "there is no " + Lockfile.FILE_NAME + " in " + dir + "; run `ingot lock` first"));
        List<Materialized> out = new ArrayList<>();
        for (LockEntry e : lock.entries()) {
            Materialized m = source.materialize(new PackageRef(e.path(), e.source()), e.version(), e.commit());
            if (!m.hash().equals(e.hash())) {
                throw new IngotException("the content of " + e.path() + " at commit " + e.commit() + " does not match "
                        + Lockfile.FILE_NAME + " (locked " + e.hash() + ", found " + m.hash() + ")");
            }
            out.add(m);
        }
        return out;
    }

    /**
     * Builds {@code ingot.model/1}. With {@code fetch}, sources are materialized and the lock,
     * when present, must be up to date; without it, directories are {@code null} and hashes
     * come from matching lock entries.
     */
    public Map<String, Object> model(boolean fetch) {
        if (fetch) {
            LockResult r = lock(lockfile().isPresent(), false);
            Map<String, String> hashes = new LinkedHashMap<>();
            Map<String, Path> dirs = new LinkedHashMap<>();
            r.sources().forEach((path, m) -> {
                hashes.put(path, m.hash());
                dirs.put(path, m.directory());
            });
            return ModelBuilder.build(dir, r.resolution(), hashes, dirs);
        }
        Resolution res = resolve();
        Map<String, String> hashes = new LinkedHashMap<>();
        lockfile().ifPresent(lock -> {
            for (ResolvedPackage p : res.packages()) {
                lock.find(p.path()).filter(e -> e.commit().equals(p.commit())).ifPresent(e -> hashes.put(p.path(), e.hash()));
            }
        });
        return ModelBuilder.build(dir, res, hashes, Map.of());
    }

    /** A locked tag that now points elsewhere is never accepted (ADR-0004). */
    private static void checkTags(Resolution res, Lockfile lock) {
        for (ResolvedPackage p : res.packages()) {
            lock.find(p.path()).ifPresent(e -> {
                if (e.version().equals(p.version()) && !e.version().equals(ResolvedPackage.REVISION) && !e.commit().equals(p.commit())) {
                    throw new IngotException("tag " + e.tag() + " of " + p.path() + " moved: " + Lockfile.FILE_NAME
                            + " has commit " + e.commit() + ", the repository now has " + p.commit() + ".\n"
                            + "If the new commit is legitimate, delete that [[package]] entry from " + Lockfile.FILE_NAME
                            + " and run `ingot lock` again, so the change is visible in review.");
                }
            });
        }
    }

    private static String difference(Lockfile before, Lockfile after) {
        Set<String> notes = new TreeSet<>();
        for (LockEntry e : after.entries()) {
            Optional<LockEntry> old = before.find(e.path());
            if (old.isEmpty()) {
                notes.add("adds " + e.path() + " " + e.version());
            } else if (!old.get().equals(e)) {
                notes.add("changes " + e.path() + " " + old.get().version() + " to " + e.version());
            }
        }
        for (LockEntry e : before.entries()) {
            if (after.find(e.path()).isEmpty()) {
                notes.add("removes " + e.path());
            }
        }
        return "resolution " + String.join(", ", notes);
    }

    private void writeLock(Lockfile lock) {
        Path file = dir.resolve(Lockfile.FILE_NAME);
        try {
            Path tmp = Files.createTempFile(dir, ".ingot.lock", ".tmp");
            Files.writeString(tmp, lock.render(), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IngotException("cannot write " + file + ": " + e.getMessage(), e);
        }
    }
}
