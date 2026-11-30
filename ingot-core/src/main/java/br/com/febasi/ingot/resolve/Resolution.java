package br.com.febasi.ingot.resolve;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.manifest.DependencyKind;
import br.com.febasi.ingot.manifest.GitDependency;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.MavenDependency;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The build list for a root manifest: one version per package, sorted by path.
 *
 * <p>A selected package that {@code provides} a Maven coordinate replaces that artifact
 * everywhere in the graph (ADR-0006): the coordinate is no longer passed through to the host
 * tool, and bridges substitute it by the package. The rules are checked on construction, so
 * every resolution that exists is unified: one provider per coordinate, and no package
 * provides an artifact it depends on itself.
 */
public record Resolution(Manifest root, List<ResolvedPackage> packages) {
    public Resolution {
        packages = List.copyOf(packages);
        Map<String, String> providers = providers(packages);
        edges(root, "root", List.of(), providers);
        for (ResolvedPackage p : packages) {
            edges(p.manifest(), describe(p), p.dependencies(), providers);
        }
    }

    /**
     * The packages {@code p} requires directly, each with the kind of the edge (ADR-0017), sorted
     * by path: its git dependencies, and the packages that provide one of its {@code maven:}
     * dependencies. A package reached both ways has one kind: {@link DependencyKind#merge}.
     */
    public Map<String, DependencyKind> edges(ResolvedPackage p) {
        return edges(p.manifest(), describe(p), p.dependencies(), providers());
    }

    /** {@link #edges(ResolvedPackage)} with the providers computed once by the caller. */
    static Map<String, DependencyKind> edges(ResolvedPackage p, Map<String, String> providers) {
        return edges(p.manifest(), describe(p), p.dependencies(), providers);
    }

    /** {@link #edges(ResolvedPackage)} of the root manifest's {@code [dependencies]}. */
    public Map<String, DependencyKind> rootEdges() {
        return edges(root, "root", List.of(), providers());
    }

    /** The packages the root's {@code [dev-dependencies]} require directly, sorted. */
    public List<String> rootDevPackages() {
        Map<String, String> provided = providers();
        Set<String> out = new TreeSet<>();
        root.gitDevDependencies().forEach(d -> out.add(d.path()));
        for (MavenDependency m : root.mavenDevDependencies()) {
            String by = provided.get(m.coordinate());
            if (by != null) {
                out.add(by);
            }
        }
        return List.copyOf(out);
    }

    /** The entries of {@code deps} that no selected package provides, in declaration order. */
    public List<MavenDependency> passedThrough(List<MavenDependency> deps) {
        Map<String, String> provided = providers();
        return deps.stream().filter(d -> !provided.containsKey(d.coordinate())).toList();
    }

    /**
     * @param paths package paths the manifest requires; a path without a git dependency in the
     *     manifest (an in-memory resolution) is a {@link DependencyKind#COMPILE} edge
     */
    private static Map<String, DependencyKind> edges(Manifest m, String who, List<String> paths, Map<String, String> providers) {
        Map<String, DependencyKind> out = new TreeMap<>();
        Map<String, String> how = new HashMap<>();
        for (String path : paths) {
            out.put(path, DependencyKind.COMPILE);
            how.put(path, DependencyKind.COMPILE.spelling());
        }
        for (GitDependency d : m.gitDependencies()) {
            out.put(d.path(), d.kind());
            how.put(d.path(), d.kind().spelling());
        }
        for (MavenDependency d : m.mavenDependencies()) {
            String provider = providers.get(d.coordinate());
            if (provider == null) {
                continue;
            }
            String spelled = "through maven:" + d.coordinate() + " which it provides, with " + d.kind().spelling();
            DependencyKind before = out.get(provider);
            if (before == null) {
                out.put(provider, d.kind());
                how.put(provider, spelled);
                continue;
            }
            DependencyKind merged = DependencyKind.merge(before, d.kind()).orElseThrow(() -> new IngotException(who + " depends on "
                    + provider + " twice, with " + how.get(provider) + " and, " + spelled + "; give both the same kind"));
            out.put(provider, merged);
        }
        return Collections.unmodifiableMap(out);
    }

    public Optional<ResolvedPackage> find(String path) {
        return packages.stream().filter(p -> p.path().equals(path)).findFirst();
    }

    /**
     * The Maven coordinates ({@code group:artifact}) that selected packages provide, each
     * mapped to the path of the package that replaces it, sorted by coordinate.
     */
    public Map<String, String> providers() {
        return providers(packages);
    }

    /** The path of the selected package that replaces a Maven coordinate ({@code group:artifact}), if any. */
    public Optional<String> providerOf(String coordinate) {
        return Optional.ofNullable(providers().get(coordinate));
    }

    /**
     * Distinct Maven coordinates (with version) passed through to the host tool: those declared
     * by the root and every selected package, except the ones a selected package provides.
     */
    public Set<String> mavenCoordinates() {
        Map<String, String> provided = providers();
        List<MavenDependency> all = new ArrayList<>(root.mavenDependencies());
        all.addAll(root.mavenDevDependencies());
        for (ResolvedPackage p : packages) {
            all.addAll(p.manifest().mavenDependencies());
        }
        Set<String> out = new LinkedHashSet<>();
        for (MavenDependency m : all) {
            if (!provided.containsKey(m.coordinate())) {
                out.add(m.coordinate() + ":" + m.version());
            }
        }
        return out;
    }

    private static Map<String, String> providers(List<ResolvedPackage> packages) {
        Map<String, ResolvedPackage> byCoordinate = new TreeMap<>();
        for (ResolvedPackage p : packages) {
            for (String coordinate : p.manifest().pkg().provides()) {
                ResolvedPackage other = byCoordinate.putIfAbsent(coordinate, p);
                if (other != null && !other.path().equals(p.path())) {
                    throw new IngotException("maven:" + coordinate + " is provided by two packages of the build list, "
                            + describe(other) + " and " + describe(p)
                            + ", and the class path can hold only one of them."
                            + "\nKeep one of them in the graph, or remove maven:" + coordinate + " from the provides of the other.");
                }
                for (MavenDependency m : p.manifest().mavenDependencies()) {
                    if (m.coordinate().equals(coordinate)) {
                        throw new IngotException(describe(p) + " provides maven:" + coordinate + " and also depends on it;"
                                + " a package cannot replace an artifact it requires."
                                + "\nRemove maven:" + coordinate + " from its [dependencies] or from its provides.");
                    }
                }
            }
        }
        Map<String, String> out = new TreeMap<>();
        byCoordinate.forEach((c, p) -> out.put(c, p.path()));
        return Collections.unmodifiableMap(out);
    }

    private static String describe(ResolvedPackage p) {
        return p.path() + "@" + (ResolvedPackage.REVISION.equals(p.version()) ? p.commit().substring(0, 12) : p.version());
    }
}
