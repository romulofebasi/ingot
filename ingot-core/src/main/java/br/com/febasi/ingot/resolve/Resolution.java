package br.com.febasi.ingot.resolve;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.MavenDependency;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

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
        providers(packages);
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
