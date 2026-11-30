package br.com.febasi.ingot.manifest;

import java.util.List;
import java.util.Optional;

/**
 * A parsed {@code ingot.toml}: the package section, its dependencies and, for the root of a
 * multi-package repository, its {@code [workspace]} table.
 *
 * @param source where it was read from, for messages (a file path or {@code path@version})
 * @param workspace the {@code [workspace]} table, or {@code null} when there is none
 */
public record Manifest(String source, PackageInfo pkg, List<Dependency> dependencies, List<Dependency> devDependencies,
        WorkspaceInfo workspace) {
    public Manifest {
        dependencies = List.copyOf(dependencies);
        devDependencies = List.copyOf(devDependencies);
    }

    /** A manifest without a {@code [workspace]} table. */
    public Manifest(String source, PackageInfo pkg, List<Dependency> dependencies, List<Dependency> devDependencies) {
        this(source, pkg, dependencies, devDependencies, null);
    }

    /** The {@code [workspace]} table, when this manifest has one. */
    public Optional<WorkspaceInfo> workspaceInfo() {
        return Optional.ofNullable(workspace);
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
