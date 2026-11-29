package br.com.febasi.ingot.manifest;

import java.util.List;

/**
 * A parsed {@code ingot.toml}: the package section and its dependencies.
 *
 * @param source where it was read from, for messages (a file path or {@code path@version})
 */
public record Manifest(String source, PackageInfo pkg, List<Dependency> dependencies, List<Dependency> devDependencies) {
    public Manifest {
        dependencies = List.copyOf(dependencies);
        devDependencies = List.copyOf(devDependencies);
    }

    public List<GitDependency> gitDependencies() {
        return dependencies.stream().filter(GitDependency.class::isInstance).map(GitDependency.class::cast).toList();
    }

    public List<MavenDependency> mavenDependencies() {
        return dependencies.stream().filter(MavenDependency.class::isInstance).map(MavenDependency.class::cast).toList();
    }

    public List<GitDependency> gitDevDependencies() {
        return devDependencies.stream().filter(GitDependency.class::isInstance).map(GitDependency.class::cast).toList();
    }

    public List<MavenDependency> mavenDevDependencies() {
        return devDependencies.stream().filter(MavenDependency.class::isInstance).map(MavenDependency.class::cast).toList();
    }
}
