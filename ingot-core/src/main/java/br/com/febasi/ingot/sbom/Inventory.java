package br.com.febasi.ingot.sbom;

import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.lock.MavenLockEntry;
import br.com.febasi.ingot.lock.ProcessorLockEntry;
import br.com.febasi.ingot.manifest.DependencyKind;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.MavenDependency;
import br.com.febasi.ingot.resolve.Classpaths;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Everything an SBOM or a license report says, read from {@code ingot.lock}, the manifests at
 * their locked commits and the POMs in local repositories (docs/sbom.md). Components and edges
 * are sorted, so the same inputs always give the same documents.
 *
 * @param root the project: the root manifest's package name and license
 * @param components git packages, Maven artifacts and processor jars, sorted by {@code ref}
 * @param edges who depends on whom and how, sorted
 * @param lock the lock the inventory was read from
 */
public record Inventory(Root root, List<Component> components, List<Edge> edges, Lockfile lock) {
    /** The {@code ref} of the root component. */
    public static final String ROOT_REF = "ingot:root";

    /** Where a component comes from. */
    public enum Kind {
        /** A git package of {@code [[package]]}. */
        GIT("git"),
        /** A Maven artifact pinned in {@code [[maven]]} or {@code [[processor]]}, with its SHA-256. */
        MAVEN("maven"),
        /**
         * A {@code maven:} dependency declared in a manifest but not pinned in the lock: bridge and
         * hybrid modes, where Gradle or Maven resolve it. Its version is the declared one and it has no hash.
         */
        DECLARED("maven-declared");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** Whether the root needs the component at run time (CycloneDX {@code scope}). */
    public enum Scope {
        /** On the root's runtime class path. */
        REQUIRED,
        /** Not on it, but an {@code optional = true} edge reaches it: a consumer opts in. */
        OPTIONAL,
        /** Needed only to compile (compile-only, Maven {@code provided}), to test, or to build (processors). */
        EXCLUDED;

        public String label() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /** How an edge is used. */
    public enum Relation {
        COMPILE,
        COMPILE_ONLY,
        RUNTIME_ONLY,
        OPTIONAL,
        /** A {@code [dev-dependencies]} entry of the root. */
        DEV,
        /** A jar of the package's annotation processor path (ADR-0020). */
        PROCESSOR,
        /** A dependency inside the resolved Maven graph of {@code [[maven]]}. */
        MAVEN;

        static Relation of(DependencyKind kind) {
            return switch (kind) {
                case COMPILE -> COMPILE;
                case COMPILE_ONLY -> COMPILE_ONLY;
                case RUNTIME_ONLY -> RUNTIME_ONLY;
                case OPTIONAL -> OPTIONAL;
            };
        }
    }

    /** The project the SBOM describes. */
    public record Root(String name, License license) {}

    /**
     * What the lock records about a git package. A signer (ADR-0022) will be one more field
     * here, written by both formats as described in docs/sbom.md#signers.
     */
    public record Git(String path, String source, String subdir, String tag, String commit, String contentHash) {}

    /**
     * One component.
     *
     * @param ref the identifier inside a document: the purl, which is unique in a build
     * @param label how a person names it: the package path, or {@code maven:group:artifact[:ext[:classifier]]}
     * @param group the Maven group, or empty
     * @param name the package path, or the Maven artifact id
     * @param sha256 the hex SHA-256: of the content (git, docs/lockfile.md#the-content-hash) or of
     *     the file (Maven); empty for a declared artifact
     * @param git the lock record of a git package, or {@code null}
     * @param mavenScope the effective Maven scope of a {@code [[maven]]} entry, or empty
     * @param processorOf the packages whose processor path holds the jar ({@code .} for the root), sorted
     */
    public record Component(String ref, Kind kind, String label, String group, String name, String version, String purl,
            String sha256, Scope scope, License license, Git git, String mavenScope, List<String> processorOf) {
        public Component {
            processorOf = List.copyOf(processorOf);
        }

        /** A component while the inventory collects it; its scope is known only at the end. */
        static final class Builder {
            final String ref;
            final Kind kind;
            final String label;
            final String group;
            final String name;
            final String version;
            final String sha256;
            License license = License.none("none", "");
            Git git;
            String mavenScope = "";
            final Set<String> processorOf = new TreeSet<>();

            Builder(String ref, Kind kind, String label, String group, String name, String version, String sha256) {
                this.ref = ref;
                this.kind = kind;
                this.label = label;
                this.group = group;
                this.name = name;
                this.version = version;
                this.sha256 = sha256;
            }

            Component build(Scope scope) {
                return new Component(ref, kind, label, group, name, version, ref, sha256, scope, license, git, mavenScope,
                        List.copyOf(processorOf));
            }
        }
    }

    /** {@code from} depends on {@code to}; {@code from} is a component ref or {@link #ROOT_REF}. */
    public record Edge(String from, String to, Relation relation) {}

    private static final Comparator<Edge> EDGE_ORDER = Comparator.comparing(Edge::from).thenComparing(Edge::to)
            .thenComparing(Edge::relation);

    public Inventory {
        components = List.copyOf(components);
        edges = List.copyOf(edges);
    }

    /** The component with {@code ref}. */
    public Optional<Component> find(String ref) {
        return components.stream().filter(c -> c.ref().equals(ref)).findFirst();
    }

    /**
     * Builds the inventory.
     *
     * @param project the root manifest as written (its name and license)
     * @param resolution the build list of the lock, with manifests at the locked commits
     * @param lock the lock
     * @param poms where Maven licenses are read
     */
    public static Inventory of(Manifest project, Resolution resolution, Lockfile lock, PomLicenses poms) {
        Map<String, Component.Builder> byRef = new TreeMap<>();
        Map<String, String> refOfPath = new LinkedHashMap<>();
        Set<Edge> edges = new TreeSet<>(EDGE_ORDER);

        for (LockEntry e : lock.entries()) {
            ResolvedPackage p = resolution.find(e.path()).orElseThrow(() -> new IllegalStateException(e.path() + " is not in the build list"));
            String purl = Purl.git(e.path(), e.subdir(), e.version(), e.commit(), e.source());
            Component.Builder b = new Component.Builder(purl, Kind.GIT, e.path(), "", e.path(), e.version(), strip(e.hash()));
            b.license = License.fromManifest(p.manifest().pkg().license());
            b.git = new Git(e.path(), e.source(), e.subdir(), e.tag(), e.commit(), e.hash());
            byRef.put(purl, b);
            refOfPath.put(e.path(), purl);
        }

        Map<String, String> refOfArtifact = new TreeMap<>();
        for (MavenLockEntry m : lock.maven().artifacts()) {
            String purl = Purl.maven(m.artifact(), m.version());
            String[] ga = m.artifact().split(":", -1);
            Component.Builder b = new Component.Builder(purl, Kind.MAVEN, "maven:" + m.artifact(), ga[0], ga[1], m.version(),
                    strip(m.hash()));
            b.mavenScope = m.scope();
            b.license = poms.find(ga[0], ga[1], m.version());
            byRef.put(purl, b);
            refOfArtifact.put(m.artifact(), purl);
        }
        for (MavenLockEntry m : lock.maven().artifacts()) {
            for (String d : m.dependencies()) {
                String to = refOfArtifact.get(d);
                if (to != null) {
                    edges.add(new Edge(refOfArtifact.get(m.artifact()), to, Relation.MAVEN));
                }
            }
        }

        // Git edges: the root's (its members' included, ADR-0016) and each package's, with their kinds.
        Map<String, DependencyKind> rootEdges = resolution.rootEdges();
        rootEdges.forEach((path, kind) -> edges.add(new Edge(ROOT_REF, refOfPath.get(path), Relation.of(kind))));
        for (String path : resolution.rootDevPackages()) {
            if (!rootEdges.containsKey(path)) {
                edges.add(new Edge(ROOT_REF, refOfPath.get(path), Relation.DEV));
            }
        }
        for (ResolvedPackage p : resolution.packages()) {
            resolution.edges(p).forEach((path, kind) -> edges.add(new Edge(refOfPath.get(p.path()), refOfPath.get(path), Relation.of(kind))));
        }

        // maven: dependencies of the manifests: an edge to the pinned artifact, or a declared component.
        Manifest root = resolution.root();
        resolution.passedThrough(root.mavenDependencies()).forEach(d -> maven(d, ROOT_REF, Relation.of(d.kind()), byRef, refOfArtifact, edges, poms));
        resolution.passedThrough(root.mavenDevDependencies()).forEach(d -> maven(d, ROOT_REF, Relation.DEV, byRef, refOfArtifact, edges, poms));
        for (ResolvedPackage p : resolution.packages()) {
            resolution.passedThrough(p.manifest().mavenDependencies())
                    .forEach(d -> maven(d, refOfPath.get(p.path()), Relation.of(d.kind()), byRef, refOfArtifact, edges, poms));
        }

        // Processor paths (ADR-0020): build-time jars of the package, or of the root for "." and members.
        for (ProcessorLockEntry pe : lock.processors()) {
            String purl = Purl.maven(pe.artifact(), pe.version());
            Component.Builder b = byRef.get(purl);
            if (b == null) {
                String[] ga = pe.artifact().split(":", -1);
                b = new Component.Builder(purl, Kind.MAVEN, "maven:" + pe.artifact(), ga[0], ga[1], pe.version(), strip(pe.hash()));
                b.license = poms.find(ga[0], ga[1], pe.version());
                byRef.put(purl, b);
            }
            b.processorOf.add(pe.pkg());
            String from = refOfPath.getOrDefault(pe.pkg(), ROOT_REF);
            edges.add(new Edge(from, purl, Relation.PROCESSOR));
        }

        // Scopes, from the class paths of the root (ADR-0017 rule 7).
        Classpaths classpaths = new Classpaths(resolution);
        Classpaths.Classpath runtime = classpaths.rootRuntime();
        Set<String> runtimeRefs = new HashSet<>();
        runtime.packages().forEach(path -> runtimeRefs.add(refOfPath.get(path)));
        for (MavenDependency d : runtime.maven()) {
            String pinned = refOfArtifact.get(d.coordinate());
            runtimeRefs.add(pinned != null ? pinned : declaredPurl(d));
        }
        Set<String> optionalTargets = new HashSet<>();
        edges.stream().filter(e -> e.relation() == Relation.OPTIONAL).forEach(e -> optionalTargets.add(e.to()));
        List<Component> components = new ArrayList<>();
        for (Component.Builder b : byRef.values()) {
            Scope scope;
            if (b.kind == Kind.MAVEN && !b.mavenScope.isEmpty()) {
                scope = b.mavenScope.equals("compile") || b.mavenScope.equals("runtime") ? Scope.REQUIRED : Scope.EXCLUDED;
            } else if (b.kind == Kind.MAVEN) {
                scope = Scope.EXCLUDED;
            } else if (runtimeRefs.contains(b.ref)) {
                scope = Scope.REQUIRED;
            } else if (optionalTargets.contains(b.ref)) {
                scope = Scope.OPTIONAL;
            } else {
                scope = Scope.EXCLUDED;
            }
            components.add(b.build(scope));
        }
        License rootLicense = License.fromManifest(project.pkg().license());
        return new Inventory(new Root(project.pkg().name(), rootLicense), components, List.copyOf(edges), lock);
    }

    private static void maven(MavenDependency d, String from, Relation relation, Map<String, Component.Builder> byRef,
            Map<String, String> refOfArtifact, Set<Edge> edges, PomLicenses poms) {
        String pinned = refOfArtifact.get(d.coordinate());
        if (pinned != null) {
            edges.add(new Edge(from, pinned, relation));
            return;
        }
        String purl = declaredPurl(d);
        byRef.computeIfAbsent(purl, k -> {
            Component.Builder b = new Component.Builder(purl, Kind.DECLARED, "maven:" + d.coordinate(), d.group(), d.artifact(),
                    d.version(), "");
            b.license = poms.find(d.group(), d.artifact(), d.version());
            return b;
        });
        edges.add(new Edge(from, purl, relation));
    }

    private static String declaredPurl(MavenDependency d) {
        return Purl.maven(d.coordinate(), d.version());
    }

    private static String strip(String hash) {
        return hash.startsWith("sha256:") ? hash.substring("sha256:".length()) : "";
    }
}
