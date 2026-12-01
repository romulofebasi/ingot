package br.com.febasi.ingot.lsp;

import static br.com.febasi.ingot.lsp.Protocol.ERROR;
import static br.com.febasi.ingot.lsp.Protocol.INFORMATION;
import static br.com.febasi.ingot.lsp.Protocol.WARNING;
import static br.com.febasi.ingot.lsp.Protocol.diagnostic;
import static br.com.febasi.ingot.lsp.Protocol.range;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Workspace;

import br.com.febasi.ingot.freshness.Freshness;
import br.com.febasi.ingot.freshness.FreshnessRecords;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.manifest.GitDependency;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.manifest.PackagePath;
import br.com.febasi.ingot.processor.Processors;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.MajorConflictException;
import br.com.febasi.ingot.resolve.Resolver;
import br.com.febasi.ingot.source.PackageSource;
import br.com.febasi.ingot.source.TaggedVersion;
import br.com.febasi.ingot.toml.Position;
import br.com.febasi.ingot.toml.TomlException;
import br.com.febasi.ingot.toml.TomlParser;
import br.com.febasi.ingot.toml.TomlTable;
import br.com.febasi.ingot.version.Requirement;
import br.com.febasi.ingot.version.Version;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The diagnostics of one {@code ingot.toml} buffer. Everything here is local: the buffer,
 * {@code ingot.lock} on disk and the git cache. No git host is contacted (the IDE rule "no
 * hidden network" in docs/ide-integration.md).
 */
final class Diagnostics {
    static final String SYNTAX = "syntax";
    static final String MANIFEST = "manifest";
    static final String PACKAGE_PATH = "package-path";
    static final String LOCK_MISSING = "lock-missing";
    static final String LOCK_UNREADABLE = "lock-unreadable";
    static final String LOCK_MISSING_ENTRY = "lock-missing-entry";
    static final String LOCK_STALE = "lock-stale";
    static final String TWO_MAJORS = "two-majors";
    static final String UPDATE_AVAILABLE = "update-available";
    static final String TAG_MOVED = "tag-moved";
    static final String PROCESSORS_NOT_ALLOWED = "processors-not-allowed";

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);

    /** Codes that {@code ingot lock} fixes; the server offers the lock action for them. */
    static final Set<String> LOCK_CODES = Set.of(LOCK_MISSING, LOCK_MISSING_ENTRY, LOCK_STALE);

    static final String SOURCE = ManifestParser.FILE_NAME;

    private final String[] lines;
    private final List<Map<String, Object>> out = new ArrayList<>();
    /** Where each dependency key of the buffer starts, for diagnostics about that dependency. */
    private final Map<String, Position> keys = new HashMap<>();
    /** Where the requirement string of each git dependency starts ({@code "1.4.0"} or {@code tag = "v1.4.0"}). */
    private final Map<String, Position> requirements = new HashMap<>();
    private Position dependencies = new Position(SOURCE, 1, 1);
    /** Where {@code [workspace]} starts, for diagnostics about its members. */
    private Position workspace = new Position(SOURCE, 1, 1);
    /** The package paths of the workspace members, when the buffer is a workspace root. */
    private Set<String> members = Set.of();

    private Diagnostics(String text) {
        this.lines = ManifestText.lines(text);
    }

    /**
     * @param dir the directory of the manifest, for {@code ingot.lock}; {@code null} for a buffer that is not a file
     * @param offline the cache-only view of the git source, used to find two majors in the graph
     * @param records what the hosts had at their last read, for newer releases and moved tags (ING-41)
     */
    static List<Map<String, Object>> of(String text, Path dir, Supplier<Optional<PackageSource>> offline, FreshnessRecords records) {
        Diagnostics d = new Diagnostics(text);
        Optional<Manifest> manifest = d.manifest(text);
        if (manifest.isPresent() && dir != null) {
            Optional<Workspace.Enclosing> enclosing = manifest.get().workspace() == null ? Workspace.enclosing(dir) : Optional.empty();
            if (enclosing.isPresent()) {
                // A member is checked against its workspace root's lock, with this buffer as its manifest.
                // Processors are allowed by the root's manifest, so the root's buffer reports them.
                Path root = enclosing.get().root();
                d.memberResolutionRoot(manifest.get(), root, enclosing.get().subdir())
                        .ifPresent(r -> d.lock(r, manifest.get(), root, offline));
                d.freshness(manifest.get(), root, records);
            } else {
                Optional<Manifest> root = d.resolutionRoot(manifest.get(), dir);
                root.ifPresent(r -> d.lock(r, r, dir, offline));
                root.ifPresent(r -> d.processors(manifest.get(), r, offline));
                d.freshness(manifest.get(), dir, records);
            }
        }
        return d.out;
    }

    /**
     * The build list as the cache alone knows it, for {@code manifest} whose requirements (with a
     * workspace's members) are {@code root}; empty when the cache cannot answer. Never contacts a host.
     */
    static Optional<Resolution> cachedResolution(Manifest root, Set<String> members, Optional<PackageSource> cache) {
        if (cache.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new Resolver(cache.get()).resolveWithLock(root, members).resolution());
        } catch (IngotException e) {
            return Optional.empty();
        }
    }

    /**
     * ADR-0020: a package of the cached build list that declares annotation processors the
     * buffer's {@code [allow-processors]} does not allow, which would fail the build. Reported on
     * the dependency when the root requires it directly, on {@code [dependencies]} otherwise.
     */
    private void processors(Manifest manifest, Manifest root, Supplier<Optional<PackageSource>> offline) {
        Optional<Resolution> resolution = cachedResolution(root, members, offline.get());
        if (resolution.isEmpty()) {
            return;
        }
        for (Processors.Denied denied : Processors.denied(manifest, resolution.get())) {
            Position at = keys.getOrDefault(denied.path(), dependencies);
            out.add(diagnostic(range(lines, at), ERROR, PROCESSORS_NOT_ALLOWED, denied.path() + " " + denied.version()
                    + " declares annotation processors that [allow-processors] does not allow: "
                    + String.join(", ", denied.processors().stream().map(ap -> ap.spelling()).toList())
                    + ". Processors run code at build time, so the build fails until you review them and allow each one:\n"
                    + Processors.consentLines(manifest, List.of(denied)).strip()));
        }
    }

    /**
     * What the lock was resolved from: the buffer's manifest, or for the root of a workspace that
     * manifest with its members' requirements (ADR-0016), read from disk. A member that cannot be
     * read is reported, and the lock checks are skipped.
     */
    private Optional<Manifest> resolutionRoot(Manifest manifest, Path dir) {
        try {
            List<Workspace.Member> local = Workspace.members(manifest, dir);
            members = Workspace.memberPaths(local);
            return Optional.of(Workspace.resolutionRoot(manifest, local));
        } catch (IngotException e) {
            out.add(diagnostic(range(lines, workspace), ERROR, MANIFEST, e.getMessage()));
            return Optional.empty();
        }
    }

    /**
     * What the workspace lock at {@code root} was resolved from when the buffer is the member in
     * {@code subdir}: the root manifest and every member read from disk, this member taken from
     * the buffer.
     */
    private Optional<Manifest> memberResolutionRoot(Manifest buffer, Path root, String subdir) {
        try {
            Manifest rootManifest = ManifestParser.read(root);
            List<Workspace.Member> local = new ArrayList<>();
            for (Workspace.Member m : Workspace.members(rootManifest, root)) {
                local.add(m.subdir().equals(subdir) ? new Workspace.Member(m.path(), m.subdir(), m.directory(), buffer) : m);
            }
            members = Workspace.memberPaths(local);
            return Optional.of(Workspace.resolutionRoot(rootManifest, local));
        } catch (IngotException e) {
            out.add(diagnostic(range(lines, dependencies), ERROR, MANIFEST, "the workspace in " + root + " cannot be read: "
                    + e.getMessage()));
            return Optional.empty();
        }
    }

    private Optional<Manifest> manifest(String text) {
        TomlTable root;
        try {
            root = TomlParser.parse(SOURCE, text);
        } catch (TomlException e) {
            report(e, SYNTAX);
            return Optional.empty();
        }
        TomlTable.Entry ws = root.entry("workspace");
        if (ws != null) {
            workspace = ws.keyPosition();
        }
        Set<Position> paths = new HashSet<>();
        for (String table : ManifestText.DEPENDENCY_TABLES) {
            TomlTable.Entry entry = root.entry(table);
            if (entry == null || !(entry.value() instanceof TomlTable t)) {
                continue;
            }
            if (table.equals("dependencies")) {
                dependencies = entry.keyPosition();
            }
            for (String key : t.keys()) {
                Position at = t.entry(key).keyPosition();
                keys.putIfAbsent(key, at);
                requirementAt(key, t.entry(key));
                String problem = key.startsWith("maven:") ? null : PackagePath.problem(key);
                if (problem != null) {
                    paths.add(at);
                    out.add(diagnostic(range(lines, at), ERROR, PACKAGE_PATH, "\"" + key + "\": " + problem
                            + (key.contains(":") ? " (Maven coordinates start with \"maven:\")" : "")));
                }
            }
        }
        try {
            return Optional.of(ManifestParser.parse(SOURCE, text));
        } catch (TomlException e) {
            if (!paths.contains(e.position())) {
                report(e, MANIFEST);
            }
            return Optional.empty();
        }
    }

    private void requirementAt(String key, TomlTable.Entry e) {
        if (e.value() instanceof String) {
            requirements.putIfAbsent(key, e.valuePosition());
        } else if (e.value() instanceof TomlTable t) {
            for (String field : List.of("version", "tag")) {
                if (t.entry(field) != null && t.get(field) instanceof String) {
                    requirements.putIfAbsent(key, t.entry(field).valuePosition());
                    return;
                }
            }
        }
    }

    /**
     * Newer releases and moved tags, from the freshness records alone (docs/freshness.md). A
     * newer release is information on the requirement string; a locked tag that named another
     * commit at the last host read is a warning on its dependency, or on {@code [dependencies]}
     * for an indirect package. Nothing is fetched: what the editor shows is as fresh as the
     * last host read of any command, completion included.
     */
    private void freshness(Manifest manifest, Path dir, FreshnessRecords records) {
        Optional<Lockfile> read;
        try {
            read = Lockfile.read(dir);
        } catch (IngotException e) {
            read = Optional.empty();
        }
        Optional<Lockfile> lock = read;
        List<GitDependency> roots = new ArrayList<>(manifest.gitDependencies());
        roots.addAll(manifest.gitDevDependencies());
        for (GitDependency d : roots) {
            if (!(d.requirement() instanceof Requirement.Minimum min)) {
                continue;
            }
            Optional<FreshnessRecords.Entry> record = records.read(d.url());
            if (record.isEmpty()) {
                continue;
            }
            // Compare with what the build uses: the locked version when it is current for this requirement.
            Version base = lock.flatMap(l -> l.find(d.path())).filter(e -> e.ref().equals(d.ref()))
                    .flatMap(e -> Version.tryParse(e.version()))
                    .filter(v -> v.major() == min.version().major() && v.compareTo(min.version()) > 0)
                    .orElse(min.version());
            List<TaggedVersion> tags = record.get().tags(d.subdir());
            Optional<TaggedVersion> compatible = Freshness.compatible(base.toString(), tags);
            Optional<TaggedVersion> latest = Freshness.latest(base.toString(), tags);
            if (compatible.isEmpty() && latest.isEmpty()) {
                continue;
            }
            List<String> parts = new ArrayList<>();
            compatible.ifPresent(t -> parts.add(t.version().toString()));
            latest.ifPresent(t -> parts.add(t.version() + " (new major)"));
            String message = String.join(" and ", parts) + (parts.size() == 1 ? " is" : " are") + " available; "
                    + Lockfile.FILE_NAME + " has " + base + ". The host was read on " + DAY.format(record.get().read())
                    + "; run `ingot outdated` to read it again.";
            Position at = requirements.getOrDefault(d.path(), keys.getOrDefault(d.path(), dependencies));
            out.add(diagnostic(range(lines, at), INFORMATION, UPDATE_AVAILABLE, message));
        }
        if (lock.isEmpty()) {
            return;
        }
        for (LockEntry e : lock.get().entries()) {
            Optional<FreshnessRecords.Entry> record = records.read(e.source());
            if (record.isEmpty() || Freshness.drift(e, record.get().tags(e.subdir())).filter(k -> k == Freshness.Drift.MOVED).isEmpty()) {
                continue;
            }
            String host = record.get().tag(e.tag()).map(TaggedVersion::commit).orElseThrow();
            Position at = keys.getOrDefault(e.path(), dependencies);
            out.add(diagnostic(range(lines, at), WARNING, TAG_MOVED, "tag " + e.tag() + " of " + e.path() + " named commit "
                    + abbreviate(host) + " when its host was read on " + DAY.format(record.get().read()) + "; " + Lockfile.FILE_NAME
                    + " has " + abbreviate(e.commit()) + ". Builds keep the locked, verified commit. Run `ingot outdated` to"
                    + " check the host; if the move is legitimate, delete the entry from " + Lockfile.FILE_NAME
                    + " and run `ingot lock`."));
        }
    }

    private static String abbreviate(String commit) {
        return commit.substring(0, Math.min(12, commit.length()));
    }

    private void report(TomlException e, String code) {
        String prefix = e.position() + ": ";
        String message = e.getMessage().startsWith(prefix) ? e.getMessage().substring(prefix.length()) : e.getMessage();
        out.add(diagnostic(range(lines, e.position()), ERROR, code, message));
    }

    /**
     * @param manifest what the lock was resolved from
     * @param own the manifest of this buffer, whose requirements are checked one by one
     */
    private void lock(Manifest manifest, Manifest own, Path dir, Supplier<Optional<PackageSource>> offline) {
        List<GitDependency> roots = new ArrayList<>(manifest.gitDependencies());
        roots.addAll(manifest.gitDevDependencies());
        List<GitDependency> checked = new ArrayList<>(own.gitDependencies());
        checked.addAll(own.gitDevDependencies());
        checked.removeIf(d -> members.contains(d.path()));
        Optional<Lockfile> read;
        try {
            read = Lockfile.read(dir);
        } catch (IngotException e) {
            out.add(diagnostic(range(lines, dependencies), ERROR, LOCK_UNREADABLE, Lockfile.FILE_NAME + " cannot be read: " + e.getMessage()));
            return;
        }
        if (read.isEmpty()) {
            if (!checked.isEmpty()) {
                out.add(diagnostic(range(lines, dependencies), INFORMATION, LOCK_MISSING,
                        "there is no " + Lockfile.FILE_NAME + " yet; run `ingot lock` to resolve and record the versions"));
            }
            return;
        }
        Lockfile lock = read.get();
        // The inputs digest (docs/lockfile.md, "The fast path") answers "is the lock current"
        // without resolving. A lock written by Ingot 0.2.0 has none; only the checks per
        // dependency apply to it.
        boolean current = !lock.inputs().isEmpty() && lock.inputs().equals(Lockfile.inputs(manifest, lock.entries()));
        if (current) {
            return;
        }
        int before = out.size();
        for (GitDependency d : checked) {
            stale(d, lock);
        }
        Set<String> required = new HashSet<>();
        roots.forEach(d -> required.add(d.path()));
        lock.entries().forEach(e -> required.addAll(e.dependencies()));
        for (LockEntry e : lock.entries()) {
            if (!required.contains(e.path())) {
                out.add(diagnostic(range(lines, dependencies), WARNING, LOCK_STALE,
                        Lockfile.FILE_NAME + " still lists " + e.path() + ", which nothing requires; run `ingot lock`"));
            }
        }
        if (out.size() == before && !lock.inputs().isEmpty()) {
            out.add(diagnostic(range(lines, dependencies), WARNING, LOCK_STALE,
                    Lockfile.FILE_NAME + " was not written for this manifest; run `ingot lock`"));
        }
        majors(manifest, offline);
    }

    private void stale(GitDependency d, Lockfile lock) {
        Position at = keys.getOrDefault(d.path(), dependencies);
        Optional<LockEntry> found = lock.find(d.path());
        if (found.isEmpty()) {
            out.add(diagnostic(range(lines, at), WARNING, LOCK_MISSING_ENTRY,
                    d.path() + " is not in " + Lockfile.FILE_NAME + " yet; run `ingot lock`"));
            return;
        }
        LockEntry e = found.get();
        String problem = null;
        if (!e.source().equals(d.url())) {
            problem = Lockfile.FILE_NAME + " fetches " + d.path() + " from " + e.source() + ", this manifest from " + d.url();
        } else if (d.requirement() instanceof Requirement.Minimum min) {
            Optional<Version> locked = Version.tryParse(e.version());
            if (locked.isEmpty() || locked.get().major() != min.version().major() || locked.get().compareTo(min.version()) < 0) {
                problem = Lockfile.FILE_NAME + " has " + d.path() + " " + e.version() + ", this manifest requires " + min.version()
                        + " or newer within major " + min.version().major();
            }
        } else if (d.requirement() instanceof Requirement.Revision rev && !rev.commit().equals(e.commit())) {
            problem = Lockfile.FILE_NAME + " has " + d.path() + " at commit " + e.commit() + ", this manifest requires rev " + rev.commit();
        }
        if (problem != null) {
            out.add(diagnostic(range(lines, at), WARNING, LOCK_STALE, problem + "; run `ingot lock`"));
        }
    }

    /**
     * Two majors in the graph, when the cache already knows the graph: the core resolver runs
     * against the cache-only source. Anything it cannot answer offline (a tag the cache has
     * not seen, a repository never fetched) is left to {@code ingot lock}, not reported.
     */
    private void majors(Manifest manifest, Supplier<Optional<PackageSource>> offline) {
        Optional<PackageSource> cache = offline.get();
        if (cache.isEmpty()) {
            return;
        }
        try {
            new Resolver(cache.get()).resolveWithLock(manifest, members);
        } catch (MajorConflictException e) {
            Position at = keys.getOrDefault(e.path(), dependencies);
            out.add(diagnostic(range(lines, at), ERROR, TWO_MAJORS, e.getMessage()));
        } catch (IngotException e) {
            // Not answerable from the cache alone; `ingot lock` reports it with the network.
        }
    }
}
