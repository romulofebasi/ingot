package br.com.febasi.ingot.resolve;

import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.MavenDependency;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** The build list for a root manifest: one version per package, sorted by path. */
public record Resolution(Manifest root, List<ResolvedPackage> packages) {
    public Resolution {
        packages = List.copyOf(packages);
    }

    public Optional<ResolvedPackage> find(String path) {
        return packages.stream().filter(p -> p.path().equals(path)).findFirst();
    }

    /** Distinct Maven coordinates (with version) declared by the root and every selected package. */
    public Set<String> mavenCoordinates() {
        Set<String> out = new LinkedHashSet<>();
        for (MavenDependency m : root.mavenDependencies()) {
            out.add(m.coordinate() + ":" + m.version());
        }
        for (MavenDependency m : root.mavenDevDependencies()) {
            out.add(m.coordinate() + ":" + m.version());
        }
        for (ResolvedPackage p : packages) {
            for (MavenDependency m : p.manifest().mavenDependencies()) {
                out.add(m.coordinate() + ":" + m.version());
            }
        }
        return out;
    }
}
