package br.com.febasi.ingot.maven;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.lock.MavenLock;
import br.com.febasi.ingot.lock.MavenLockEntry;
import br.com.febasi.ingot.manifest.DependencyKind;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.MavenDependency;
import br.com.febasi.ingot.manifest.MavenRepository;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.aether.util.version.GenericVersionScheme;
import org.eclipse.aether.version.InvalidVersionSpecificationException;
import org.eclipse.aether.version.Version;
import org.eclipse.aether.version.VersionConstraint;
import org.eclipse.aether.version.VersionScheme;

/**
 * What the Maven part of a build list asks for (docs/maven-artifacts.md#mediation): one root
 * request per coordinate, reconciled across the root manifest and every selected git package
 * before Maven sees the graph.
 *
 * <ul>
 *   <li>A coordinate that a selected package {@code provides} is dropped from the requests and
 *       excluded everywhere below them (Resolution guarantees one provider per coordinate).
 *   <li>Several requests of one coordinate become one: the highest version in Maven's version
 *       order, as minimal version selection picks the highest version anyone asked for
 *       (ADR-0003). A request through any kind of edge takes part (ADR-0017 rule 5). The order
 *       is that of the first request: the root's dependencies, its dev-dependencies, then
 *       each package by path.
 *   <li>The scope is the widest use of all requests (ADR-0017 rule 12): {@code compile} when
 *       some request compiles with the artifact and some runs with it, {@code provided} when
 *       requests only compile with it ({@code compile-only}, or {@code optional} in a package,
 *       which consumers do not inherit), {@code runtime} when they only run with it
 *       ({@code runtime-only}), and {@code test} when only the root's dev-dependencies ask.
 *   <li>Versions are exact: a range or a snapshot is refused, because neither can be compared
 *       across packages or pinned.
 * </ul>
 *
 * <p>Every request is a direct dependency of the Maven graph, so Maven's nearest-wins
 * mediation lets it win over any transitive version of the same artifact.
 */
final class Requests {
    /** Names what {@link #digest(List)} covers; change it whenever the requests or their meaning change. */
    private static final String DOMAIN = "ingot.lock maven inputs 2\n";

    /** One reconciled request. */
    record Root(String group, String artifact, String version, boolean compile, boolean runtime) {
        String key() {
            return group + ":" + artifact;
        }

        /** The Maven scope of the widest use. */
        String scope() {
            if (compile) {
                return runtime ? "compile" : "provided";
            }
            return runtime ? "runtime" : "test";
        }
    }

    /** Who asks: the root's main dependencies, its dev-dependencies, or a package of the build list. */
    private enum Requester {
        ROOT, DEV, PACKAGE;

        /** Whether the build compiles code with the artifact. */
        boolean compiles(DependencyKind kind) {
            return this != DEV && kind.compile();
        }

        /** Whether the root runs with it: its own runtime edges, and what packages export to runs. */
        boolean runs(DependencyKind kind) {
            return switch (this) {
                case ROOT -> kind.runtime();
                case PACKAGE -> kind.exportsRuntime();
                case DEV -> false;
            };
        }
    }

    private final List<Root> roots;
    private final Map<String, String> provided;
    private final List<MavenRepository> repositories;

    private Requests(List<Root> roots, Map<String, String> provided, List<MavenRepository> repositories) {
        this.roots = List.copyOf(roots);
        this.provided = Map.copyOf(provided);
        this.repositories = List.copyOf(repositories);
    }

    static Requests of(Resolution res) {
        VersionScheme scheme = new GenericVersionScheme();
        Map<String, String> provided = res.providers();
        Map<String, Root> byKey = new LinkedHashMap<>();
        Map<String, Version> versions = new LinkedHashMap<>();
        Manifest root = res.root();
        add(byKey, versions, scheme, provided, root.mavenDependencies(), Requester.ROOT, root.source());
        add(byKey, versions, scheme, provided, root.mavenDevDependencies(), Requester.DEV, root.source());
        for (ResolvedPackage p : res.packages()) {
            add(byKey, versions, scheme, provided, p.manifest().mavenDependencies(), Requester.PACKAGE, p.path() + "@" + p.version());
        }
        return new Requests(new ArrayList<>(byKey.values()), provided, repositories(root));
    }

    private static void add(Map<String, Root> byKey, Map<String, Version> versions, VersionScheme scheme, Map<String, String> provided,
            List<MavenDependency> deps, Requester who, String requester) {
        for (MavenDependency d : deps) {
            if (provided.containsKey(d.coordinate())) {
                continue;
            }
            Version v = exact(scheme, d, requester);
            boolean compile = who.compiles(d.kind());
            boolean runtime = who.runs(d.kind());
            Root before = byKey.get(d.coordinate());
            if (before == null) {
                byKey.put(d.coordinate(), new Root(d.group(), d.artifact(), d.version(), compile, runtime));
                versions.put(d.coordinate(), v);
                continue;
            }
            boolean higher = v.compareTo(versions.get(d.coordinate())) > 0;
            if (higher) {
                versions.put(d.coordinate(), v);
            }
            byKey.put(d.coordinate(), new Root(d.group(), d.artifact(), higher ? d.version() : before.version(),
                    before.compile() || compile, before.runtime() || runtime));
        }
    }

    private static Version exact(VersionScheme scheme, MavenDependency d, String requester) {
        String where = "maven:" + d.coordinate() + " = \"" + d.version() + "\" in " + requester;
        if (d.version().endsWith("-SNAPSHOT")) {
            throw new IngotException(where + " is a snapshot; standalone mode resolves released versions only, because a snapshot"
                    + " changes under the same version (docs/maven-artifacts.md#versions)");
        }
        if (d.version().equals("LATEST") || d.version().equals("RELEASE") || d.version().contains("${")) {
            throw new IngotException(where + " is not an exact version; standalone mode needs one, so that every package that"
                    + " requests the artifact can be compared (docs/maven-artifacts.md#versions)");
        }
        try {
            VersionConstraint c = scheme.parseVersionConstraint(d.version());
            if (c.getRange() != null) {
                throw new IngotException(where + " is a version range; standalone mode needs an exact version, so that every package"
                        + " that requests the artifact can be compared (docs/maven-artifacts.md#versions)");
            }
            return scheme.parseVersion(d.version());
        } catch (InvalidVersionSpecificationException e) {
            throw new IngotException(where + " is not a Maven version: " + e.getMessage(), e);
        }
    }

    /** Maven Central first (the root's {@code central} replaces its URL), then the root's others in order. */
    private static List<MavenRepository> repositories(Manifest root) {
        List<MavenRepository> out = new ArrayList<>();
        MavenRepository central = new MavenRepository(MavenRepository.CENTRAL, MavenRepository.CENTRAL_URL, false);
        for (MavenRepository r : root.mavenRepositories()) {
            if (r.id().equals(MavenRepository.CENTRAL)) {
                central = r;
            }
        }
        out.add(central);
        for (MavenRepository r : root.mavenRepositories()) {
            if (!r.id().equals(MavenRepository.CENTRAL)) {
                out.add(r);
            }
        }
        return out;
    }

    List<Root> roots() {
        return roots;
    }

    /** Coordinates ({@code group:artifact}) replaced by a package, mapped to its path. */
    Map<String, String> provided() {
        return provided;
    }

    List<MavenRepository> repositories() {
        return repositories;
    }

    boolean isEmpty() {
        return roots.isEmpty();
    }

    /**
     * The {@code maven-inputs} digest: the repositories with their pinned groups, the reconciled
     * requests in order, the provided coordinates and the {@code [[maven]]} entries of
     * {@code artifacts}. The lock answers alone while it matches (docs/lockfile.md).
     */
    String digest(List<MavenLockEntry> artifacts) {
        StringBuilder sb = new StringBuilder(DOMAIN);
        for (MavenRepository r : repositories) {
            sb.append("repository ").append(r.id()).append(' ').append(r.url()).append(' ').append(String.join(",", r.groups()))
                    .append('\n');
        }
        for (Root r : roots) {
            sb.append("root ").append(r.key()).append(' ').append(r.version()).append(' ').append(r.scope()).append('\n');
        }
        provided.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(e -> sb.append("provided ").append(e.getKey()).append(' ').append(e.getValue()).append('\n'));
        // The locked entries themselves, rendered as the lock renders them: a hand edit of
        // [[maven]] (an added, downgraded or dropped artifact) no longer matches, so the graph is
        // resolved again and compared, as Lockfile.inputs does for [[package]].
        sb.append(new Lockfile(List.of(), "", new MavenLock("", artifacts)).render());
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
    }
}
