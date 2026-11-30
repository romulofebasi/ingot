package br.com.febasi.ingot.maven;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.lock.MavenLock;
import br.com.febasi.ingot.lock.MavenLockEntry;
import br.com.febasi.ingot.lock.ProcessorLockEntry;
import br.com.febasi.ingot.manifest.AnnotationProcessor;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.processor.Processors;
import br.com.febasi.ingot.resolve.Resolution;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.graph.DependencyNode;
import org.eclipse.aether.graph.Exclusion;

/**
 * Resolves the {@code maven:} dependencies of a build list for standalone mode (ING-34,
 * ADR-0018, docs/maven-artifacts.md), outside the JDK-only core (ADR-0009 rule 3, ADR-0013).
 *
 * <p>The input is the core's {@link Resolution}: this class never resolves git packages, and the
 * core never resolves Maven artifacts. The output is a class path per {@link MavenScope} and the
 * {@code [[maven]]} section of {@code ingot.lock}, which pins every artifact by its SHA-256.
 *
 * <p>When the lock's {@code maven-inputs} matches the current requests and every locked file is
 * in {@code $INGOT_HOME/maven/repository} with its locked hash, the lock answers alone: Maven
 * Resolver is not even loaded and nothing is read from the network. Otherwise the graph is
 * resolved with Maven Resolver and checked against the lock: a locked version whose bytes
 * changed is always an error.
 *
 * <p>The standalone build (ING-16) calls {@link #lock} after the core's {@code Workspace.lock}
 * and compiles against {@link MavenResolution#classpath}.
 */
public final class MavenResolver {
    /**
     * @param locked fail instead of writing when the Maven section would change, as {@code ingot lock --locked}
     * @param offline never contact a repository; what the lock needs must be in the local repository
     * @param refresh resolve the graph again even when the lock answers, and compare
     * @param verify hash every locked file again instead of trusting its verification record
     */
    public record Options(boolean locked, boolean offline, boolean refresh, boolean verify) {
        public static final Options DEFAULT = new Options(false, false, false, false);
    }

    private final Path mavenHome;
    private final Map<String, String> env;

    /** Resolves into {@code home/maven}, with credentials from the process environment. */
    public MavenResolver(Path home) {
        this(home, System.getenv());
    }

    /**
     * @param home the Ingot home ({@code $INGOT_HOME}); artifacts go to {@code home/maven/repository}
     * @param env where {@code INGOT_MAVEN_<ID>_USERNAME} and {@code _PASSWORD} are read from
     */
    public MavenResolver(Path home, Map<String, String> env) {
        this.mavenHome = home.resolve("maven").toAbsolutePath().normalize();
        this.env = Map.copyOf(env);
    }

    /**
     * Resolves against {@code dir/ingot.lock} and writes its Maven section when it changed (never
     * with {@code locked}). The git entries and their inputs digest are left as they are: run the
     * core's lock first.
     */
    public MavenResolution lock(Path dir, Resolution resolution, Options options) {
        Lockfile current = Lockfile.read(dir).orElseGet(() -> new Lockfile(List.of()));
        MavenResolution r = resolve(resolution, current, options);
        if (r.changed() && !options.locked()) {
            write(dir.resolve(Lockfile.FILE_NAME), r.lockfile().render());
        }
        return r;
    }

    /** Resolves without writing {@code ingot.lock}; the result carries the lock to write. */
    public MavenResolution resolve(Resolution resolution, Lockfile lock, Options options) {
        Requests requests = Requests.of(resolution);
        MavenLock before = lock.maven();
        if (requests.isEmpty()) {
            if (!before.equals(MavenLock.EMPTY) && options.locked()) {
                throw outOfDate(before, MavenLock.EMPTY);
            }
            Lockfile next = lock.withMaven(MavenLock.EMPTY);
            return new MavenResolution(next, !next.equals(lock), before.equals(MavenLock.EMPTY), List.of());
        }
        LocalArtifacts local = new LocalArtifacts(mavenHome);
        Credentials credentials = new Credentials(env, mavenHome);
        if (!options.refresh() && before.inputs().equals(requests.digest(before.artifacts())) && complete(requests, before)) {
            return fromLock(requests, lock, local, credentials, options);
        }
        return resolveGraph(requests, resolution, lock, local, credentials, options);
    }

    /**
     * The annotation processor path of one package (ADR-0020 rule 10): its declared processors as
     * the direct dependencies of their own graph, runtime scope, Maven 3 semantics, from the
     * repositories of {@code root} ({@code [maven-repositories]}, pinned groups included), never
     * mediated with the build's {@code [[maven]]} graph. The jars are checked against, and
     * recorded in, the {@code [[processor]]} entries of {@code dir/ingot.lock} by the core
     * ({@link Processors#verify}) before they are returned.
     *
     * <p>When the lock answers for {@code pkg} ({@link Processors#pinned}: its record names exactly
     * these processors and its digest matches the entries) and every pinned file is in the local
     * repository with its hash, nothing is resolved or contacted. Otherwise the path is resolved
     * again and compared with the lock, which {@code locked} then refuses to change.
     *
     * @param pkg the package path, or {@value #ROOT} for the root package
     * @return the jars, in the order of the lock's entries
     */
    public List<Path> processorPath(Path dir, Manifest root, String pkg, List<AnnotationProcessor> processors, Options options) {
        if (processors.isEmpty()) {
            return List.of();
        }
        LocalArtifacts local = new LocalArtifacts(mavenHome);
        Lockfile lock = Lockfile.read(dir).orElseThrow(() -> new IngotException("there is no " + Lockfile.FILE_NAME + " in " + dir));
        List<String> declared = processors.stream().map(AnnotationProcessor::gav).toList();
        // The lock answers only for the path it resolved for exactly these processors, with its
        // digest intact (ADR-0020 rule 8): an entry added, swapped or removed by hand resolves again.
        Optional<List<ProcessorLockEntry>> pinned = options.refresh() ? Optional.empty() : Processors.pinned(lock, pkg, declared);
        boolean answered = pinned.isPresent()
                && pinned.get().stream().allMatch(e -> local.matches(local.file(e.artifact(), e.version()), e.hash(), options.verify()));
        List<Processors.Jar> jars = new ArrayList<>();
        if (answered) {
            pinned.get().forEach(e -> jars.add(new Processors.Jar(e.artifact(), e.version(), local.file(e.artifact(), e.version()))));
        } else {
            List<Dependency> dependencies = new ArrayList<>();
            for (AnnotationProcessor ap : processors) {
                dependencies.add(new Dependency(new DefaultArtifact(ap.group(), ap.artifact(), "jar", ap.version()), "runtime"));
            }
            ResolverSession.Resolved resolved;
            try (ResolverSession session = new ResolverSession(local.repository(), Requests.repositories(root),
                    new Credentials(env, mavenHome), options.offline())) {
                resolved = session.resolve(dependencies);
            } catch (IngotException e) {
                throw new IngotException("cannot resolve the annotation processors of " + pkg + ": " + e.getMessage(), e);
            }
            Map<String, Path> files = new LinkedHashMap<>();
            for (DependencyNode child : resolved.root().getChildren()) {
                processorJars(child, files);
            }
            files.forEach((key, file) -> {
                int at = key.lastIndexOf(' ');
                jars.add(new Processors.Jar(key.substring(0, at), key.substring(at + 1), file));
            });
        }
        Processors.verify(dir, pkg, declared, jars, options.locked());
        return Lockfile.read(dir).orElseThrow().processors().stream().filter(e -> e.pkg().equals(pkg))
                .map(e -> local.file(e.artifact(), e.version())).toList();
    }

    /** The package key of the root package in {@code [[processor]]} entries: it has no package path. */
    public static final String ROOT = Processors.ROOT;

    private static void processorJars(DependencyNode node, Map<String, Path> out) {
        Artifact a = node.getArtifact();
        if (onClassPath(a)) {
            out.putIfAbsent(LocalArtifacts.key(a.getGroupId(), a.getArtifactId(), a.getExtension(), a.getClassifier()) + " "
                    + a.getVersion(), a.getPath());
        }
        for (DependencyNode child : node.getChildren()) {
            processorJars(child, out);
        }
    }

    /** Whether the locked graph holds every request and every dependency it names. */
    private static boolean complete(Requests requests, MavenLock lock) {
        Set<String> keys = new HashSet<>();
        lock.artifacts().forEach(a -> keys.add(a.artifact()));
        for (Requests.Root r : requests.roots()) {
            if (!keys.contains(r.key())) {
                return false;
            }
        }
        for (MavenLockEntry a : lock.artifacts()) {
            if (!keys.containsAll(a.dependencies())) {
                return false;
            }
        }
        return true;
    }

    /** The lock answers: check each locked file, download only the missing ones. */
    private MavenResolution fromLock(Requests requests, Lockfile lock, LocalArtifacts local, Credentials credentials, Options options) {
        ResolverSession session = null;
        try {
            for (MavenLockEntry e : lock.maven().artifacts()) {
                Path file = local.file(e.artifact(), e.version());
                if (local.matches(file, e.hash(), options.verify())) {
                    continue;
                }
                LocalArtifacts.discard(file);
                if (options.offline()) {
                    throw new IngotException(e.artifact() + " " + e.version() + " is not in " + local.repository()
                            + " with the hash ingot.lock records, and the resolution is offline; run it once online");
                }
                if (session == null) {
                    session = new ResolverSession(local.repository(), requests.repositories(), credentials, false);
                }
                Path got = download(session, e);
                if (!local.matches(got, e.hash(), true)) {
                    String actual = LocalArtifacts.sha256(got);
                    LocalArtifacts.discard(got);
                    throw mismatch(e.artifact(), e.version(), e.hash(), actual);
                }
            }
        } finally {
            if (session != null) {
                session.close();
            }
        }
        return new MavenResolution(lock, false, true, order(requests, lock.maven(), local));
    }

    private static Path download(ResolverSession session, MavenLockEntry e) {
        String[] p = e.artifact().split(":", -1);
        Artifact a = new DefaultArtifact(p[0], p[1], p.length > 3 ? p[3] : "", p.length > 2 ? p[2] : "jar", e.version());
        try {
            return session.download(a);
        } catch (IngotException ex) {
            throw new IngotException("cannot download " + e.artifact() + " " + e.version() + ": " + ex.getMessage(), ex);
        }
    }

    /** Resolves the graph with Maven Resolver, then checks it against the lock. */
    private MavenResolution resolveGraph(Requests requests, Resolution resolution, Lockfile lock, LocalArtifacts local,
            Credentials credentials, Options options) {
        List<Exclusion> exclusions = new ArrayList<>();
        for (String coordinate : requests.provided().keySet()) {
            String[] ga = coordinate.split(":");
            // An exclusion of a direct dependency applies to its whole subtree, and every
            // request is direct, so a provided artifact is cut everywhere in the graph.
            exclusions.add(new Exclusion(ga[0], ga[1], "*", "*"));
        }
        List<Dependency> dependencies = new ArrayList<>();
        for (Requests.Root r : requests.roots()) {
            dependencies.add(new Dependency(new DefaultArtifact(r.group(), r.artifact(), "jar", r.version()), r.scope(), false, exclusions));
        }
        ResolverSession.Resolved resolved;
        try (ResolverSession session = new ResolverSession(local.repository(), requests.repositories(), credentials, options.offline())) {
            try {
                resolved = session.resolve(dependencies);
            } catch (IngotException e) {
                throw new IngotException("cannot resolve the Maven artifacts of " + resolution.root().source() + ": " + e.getMessage(), e);
            }
        }

        Map<String, MavenLockEntry> entries = new LinkedHashMap<>();
        for (DependencyNode child : resolved.root().getChildren()) {
            visit(child, entries, lock.maven(), local, resolved.repositories());
        }
        List<MavenLockEntry> artifacts = new MavenLock("", new ArrayList<>(entries.values())).artifacts();
        MavenLock after = new MavenLock(requests.digest(artifacts), artifacts);
        if (options.locked()) {
            if (!lock.maven().artifacts().equals(after.artifacts())) {
                throw outOfDate(lock.maven(), after);
            }
            return new MavenResolution(lock, false, false, order(requests, after, local));
        }
        Lockfile next = lock.withMaven(after);
        return new MavenResolution(next, !next.equals(lock), false, order(requests, after, local));
    }

    /** Records {@code node} and, in preorder, everything below it; a node off the class path ({@code pom}) passes its children up. */
    private static void visit(DependencyNode node, Map<String, MavenLockEntry> entries, MavenLock before, LocalArtifacts local,
            Map<String, String> repositories) {
        Artifact a = node.getArtifact();
        if (!onClassPath(a)) {
            for (DependencyNode child : node.getChildren()) {
                visit(child, entries, before, local, repositories);
            }
            return;
        }
        String key = LocalArtifacts.key(a.getGroupId(), a.getArtifactId(), a.getExtension(), a.getClassifier());
        if (entries.containsKey(key)) {
            return;
        }
        String scope = node.getDependency().getScope();
        if (scope.equals("system")) {
            throw new IngotException(key + " " + a.getVersion() + " has the system scope, a file outside any repository that"
                    + " ingot.lock cannot pin; exclude it or depend on a published artifact (docs/maven-artifacts.md#scopes)");
        }
        Path file = a.getPath();
        String hash = local.hashAndRecord(file);
        Optional<MavenLockEntry> locked = before.find(key).filter(e -> e.version().equals(a.getVersion()));
        if (locked.isPresent() && !locked.get().hash().equals(hash)) {
            LocalArtifacts.discard(file);
            throw mismatch(key, a.getVersion(), locked.get().hash(), hash);
        }
        List<String> children = new ArrayList<>();
        childKeys(node, children);
        String served = repositories.getOrDefault(key + ":" + a.getVersion(), "");
        entries.put(key, new MavenLockEntry(key, a.getVersion(), scope, served, hash, children));
        for (DependencyNode child : node.getChildren()) {
            visit(child, entries, before, local, repositories);
        }
    }

    private static void childKeys(DependencyNode node, List<String> out) {
        for (DependencyNode child : node.getChildren()) {
            Artifact a = child.getArtifact();
            if (onClassPath(a)) {
                String key = LocalArtifacts.key(a.getGroupId(), a.getArtifactId(), a.getExtension(), a.getClassifier());
                if (!out.contains(key)) {
                    out.add(key);
                }
            } else {
                childKeys(child, out);
            }
        }
    }

    /** Jars are class path entries; a {@code pom} dependency only brings its own dependencies. */
    private static boolean onClassPath(Artifact a) {
        return "jar".equals(a.getExtension());
    }

    /**
     * The artifacts in Maven's class path order: a preorder walk from the requests along the
     * locked dependencies, each artifact at its first visit. The same walk serves a fresh
     * resolution and a locked build, so both give the same class path.
     */
    private static List<MavenArtifact> order(Requests requests, MavenLock lock, LocalArtifacts local) {
        Map<String, MavenLockEntry> byKey = new LinkedHashMap<>();
        lock.artifacts().forEach(a -> byKey.put(a.artifact(), a));
        Map<String, MavenArtifact> out = new LinkedHashMap<>();
        for (Requests.Root r : requests.roots()) {
            walk(r.key(), byKey, out, local);
        }
        return new ArrayList<>(out.values());
    }

    private static void walk(String key, Map<String, MavenLockEntry> byKey, Map<String, MavenArtifact> out, LocalArtifacts local) {
        MavenLockEntry e = byKey.get(key);
        if (e == null || out.containsKey(key)) {
            return;
        }
        out.put(key, new MavenArtifact(e.artifact(), e.version(), e.scope(), e.hash(), local.file(e.artifact(), e.version())));
        for (String d : e.dependencies()) {
            walk(d, byKey, out, local);
        }
    }

    private static IngotException mismatch(String key, String version, String locked, String actual) {
        return new IngotException(key + " " + version + " does not match ingot.lock: the lock has " + locked + ", the file is " + actual
                + ". The file was deleted. If the repository serves these bytes again, the released artifact was replaced:"
                + " investigate, and only if the change is legitimate delete its [[maven]] entry from ingot.lock and resolve again,"
                + " so the change shows in review.");
    }

    private static IngotException outOfDate(MavenLock before, MavenLock after) {
        Set<String> notes = new TreeSet<>();
        for (MavenLockEntry e : after.artifacts()) {
            Optional<MavenLockEntry> old = before.find(e.artifact());
            if (old.isEmpty()) {
                notes.add("adds " + e.artifact() + " " + e.version());
            } else if (!old.get().version().equals(e.version())) {
                notes.add("changes " + e.artifact() + " " + old.get().version() + " to " + e.version());
            } else if (!old.get().equals(e)) {
                notes.add("changes " + e.artifact() + " " + e.version());
            }
        }
        for (MavenLockEntry e : before.artifacts()) {
            if (after.find(e.artifact()).isEmpty()) {
                notes.add("removes " + e.artifact());
            }
        }
        return new IngotException(Lockfile.FILE_NAME + " is out of date: Maven resolution " + String.join(", ", notes)
                + ". Run the standalone resolution without --locked and commit the result.");
    }

    private static void write(Path file, String text) {
        try {
            Path tmp = Files.createTempFile(file.toAbsolutePath().getParent(), "." + file.getFileName(), ".tmp");
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IngotException("cannot write " + file + ": " + e.getMessage(), e);
        }
    }
}
