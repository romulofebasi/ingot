package br.com.febasi.ingot.resolve;

import br.com.febasi.ingot.manifest.DependencyKind;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.MavenDependency;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * The class paths of a resolution by the kinds of its edges (ADR-0017): which packages of the
 * build list, and which Maven artifacts passed through, a compile or a run sees. The build
 * list is the same for every class path; kinds only select from it.
 *
 * <ul>
 *   <li>A compile sees the direct edges that {@link DependencyKind#compile() compile}, then,
 *       from each package reached, its edges that {@link DependencyKind#exportsCompile() export
 *       to compiles} ({@code compile} only), transitively.
 *   <li>A run sees the direct edges that {@link DependencyKind#runtime() run}, then the edges
 *       that {@link DependencyKind#exportsRuntime() export to runs} ({@code compile} and
 *       {@code runtime-only}), transitively.
 *   <li>The root's tests compile against its compile class path and its dev-dependencies, and
 *       run with every edge of the root (compile-only ones included, as Maven's {@code provided})
 *       and its dev-dependencies.
 *   <li>A class path is a union: a package reached through any qualifying path is on it.
 * </ul>
 *
 * <p>Maven artifacts are those of the starting manifest whose kind qualifies for a direct edge,
 * then those of every package on the class path whose kind qualifies for an inherited one. The
 * host resolver (Gradle, Maven, or ING-34 in standalone mode) resolves their own transitive
 * dependencies for the same use. Workspace members are not packages of the build list and are
 * not followed.
 */
public final class Classpaths {
    /**
     * One class path.
     *
     * @param packages package paths of the build list, sorted
     * @param maven Maven artifacts passed through, distinct by coordinate and version, the
     *     starting manifest's first, then by package path
     */
    public record Classpath(List<String> packages, List<MavenDependency> maven) {
        public Classpath {
            packages = List.copyOf(packages);
            maven = List.copyOf(maven);
        }
    }

    private final Resolution resolution;
    private final Map<String, ResolvedPackage> byPath = new HashMap<>();
    private final Map<String, Map<String, DependencyKind>> edges = new HashMap<>();
    private final Map<String, String> providers;

    public Classpaths(Resolution resolution) {
        this.resolution = resolution;
        this.providers = resolution.providers();
        for (ResolvedPackage p : resolution.packages()) {
            byPath.put(p.path(), p);
            edges.put(p.path(), Resolution.edges(p, providers));
        }
    }

    /** {@link Resolution#edges(ResolvedPackage)} of the package at {@code path}, computed once. */
    public Map<String, DependencyKind> edges(String path) {
        return edges.get(path);
    }

    /** The {@code maven:} dependencies of the package at {@code path} that no selected package provides. */
    public List<MavenDependency> mavenPassedThrough(String path) {
        return passedThrough(byPath.get(path).manifest().mavenDependencies());
    }

    /** What the package at {@code path} compiles against: its own compile, in every mode. */
    public Classpath compile(String path) {
        ResolvedPackage p = byPath.get(path);
        if (p == null) {
            throw new IllegalArgumentException(path + " is not in the build list");
        }
        return collect(edges.get(path), List.of(), p.manifest().mavenDependencies(), List.of(),
                DependencyKind::compile, DependencyKind::exportsCompile);
    }

    /** What the root's main code compiles against. */
    public Classpath rootCompile() {
        return collect(resolution.rootEdges(), List.of(), root().mavenDependencies(), List.of(),
                DependencyKind::compile, DependencyKind::exportsCompile);
    }

    /** What the root runs with. */
    public Classpath rootRuntime() {
        return collect(resolution.rootEdges(), List.of(), root().mavenDependencies(), List.of(),
                DependencyKind::runtime, DependencyKind::exportsRuntime);
    }

    /** What the root's tests compile against. */
    public Classpath rootTestCompile() {
        return collect(resolution.rootEdges(), resolution.rootDevPackages(), root().mavenDependencies(), root().mavenDevDependencies(),
                DependencyKind::compile, DependencyKind::exportsCompile);
    }

    /** What the root's tests run with: every edge of the root, compile-only ones included. */
    public Classpath rootTestRuntime() {
        return collect(resolution.rootEdges(), resolution.rootDevPackages(), root().mavenDependencies(), root().mavenDevDependencies(),
                k -> true, DependencyKind::exportsRuntime);
    }

    private Manifest root() {
        return resolution.root();
    }

    /**
     * @param edges the starting manifest's package edges
     * @param dev package paths of dev-dependencies, always direct
     * @param maven the starting manifest's Maven artifacts
     * @param devMaven its Maven dev-dependencies, always direct
     */
    private Classpath collect(Map<String, DependencyKind> edges, List<String> dev, List<MavenDependency> maven,
            List<MavenDependency> devMaven, Predicate<DependencyKind> direct, Predicate<DependencyKind> inherited) {
        Set<String> packages = new TreeSet<>();
        edges.forEach((path, kind) -> {
            if (direct.test(kind)) {
                visit(path, inherited, packages);
            }
        });
        dev.forEach(path -> visit(path, inherited, packages));

        Map<String, MavenDependency> artifacts = new LinkedHashMap<>();
        for (MavenDependency m : passedThrough(maven)) {
            if (direct.test(m.kind())) {
                artifacts.putIfAbsent(m.coordinate() + ":" + m.version(), m);
            }
        }
        for (MavenDependency m : passedThrough(devMaven)) {
            artifacts.putIfAbsent(m.coordinate() + ":" + m.version(), m);
        }
        for (String path : packages) {
            for (MavenDependency m : passedThrough(byPath.get(path).manifest().mavenDependencies())) {
                if (inherited.test(m.kind())) {
                    artifacts.putIfAbsent(m.coordinate() + ":" + m.version(), m);
                }
            }
        }
        return new Classpath(List.copyOf(packages), new ArrayList<>(artifacts.values()));
    }

    private List<MavenDependency> passedThrough(List<MavenDependency> deps) {
        return deps.stream().filter(d -> !providers.containsKey(d.coordinate())).toList();
    }

    private void visit(String path, Predicate<DependencyKind> inherited, Set<String> out) {
        if (!byPath.containsKey(path) || !out.add(path)) {
            return;
        }
        edges.get(path).forEach((next, kind) -> {
            if (inherited.test(kind)) {
                visit(next, inherited, out);
            }
        });
    }
}
