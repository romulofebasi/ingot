package br.com.febasi.ingot.manifest;

import br.com.febasi.ingot.trust.TrustInfo;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A parsed {@code ingot.toml}: the package section, its dependencies and, for the root of a
 * multi-package repository, its {@code [workspace]} table.
 *
 * @param source where it was read from, for messages (a file path or {@code path@version})
 * @param workspace the {@code [workspace]} table, or {@code null} when there is none
 * @param mavenRepositories {@code [maven-repositories]} in declaration order; only the root
 *     manifest's are used, by the standalone Maven resolution (ING-34)
 * @param build the {@code [build]} table: the annotation processors this package's sources need (ADR-0020)
 * @param allowedProcessors {@code [allow-processors]}: for each package path, the processors
 *     ({@code group:artifact}) it may run; only the root manifest's table counts (ADR-0020)
 * @param trust {@code [trust]}, {@code [trust-signers]} and {@code [trust-packages]}: whom the
 *     project trusts to sign the tags it locks; only the root manifest's count (ADR-0022)
 */
public record Manifest(String source, PackageInfo pkg, List<Dependency> dependencies, List<Dependency> devDependencies,
        WorkspaceInfo workspace, List<MavenRepository> mavenRepositories, BuildInfo build,
        Map<String, List<String>> allowedProcessors, TrustInfo trust) {
    public Manifest {
        trust = trust == null ? TrustInfo.NONE : trust;
        dependencies = List.copyOf(dependencies);
        devDependencies = List.copyOf(devDependencies);
        mavenRepositories = mavenRepositories == null ? List.of() : List.copyOf(mavenRepositories);
        build = build == null ? BuildInfo.EMPTY : build;
        Map<String, List<String>> allowed = new LinkedHashMap<>();
        if (allowedProcessors != null) {
            allowedProcessors.forEach((k, v) -> allowed.put(k, List.copyOf(v)));
        }
        allowedProcessors = java.util.Collections.unmodifiableMap(allowed);
    }

    /** A manifest without trust declarations. */
    public Manifest(String source, PackageInfo pkg, List<Dependency> dependencies, List<Dependency> devDependencies,
            WorkspaceInfo workspace, List<MavenRepository> mavenRepositories, BuildInfo build,
            Map<String, List<String>> allowedProcessors) {
        this(source, pkg, dependencies, devDependencies, workspace, mavenRepositories, build, allowedProcessors, TrustInfo.NONE);
    }

    /** A manifest without {@code [build]} or {@code [allow-processors]}. */
    public Manifest(String source, PackageInfo pkg, List<Dependency> dependencies, List<Dependency> devDependencies,
            WorkspaceInfo workspace, List<MavenRepository> mavenRepositories) {
        this(source, pkg, dependencies, devDependencies, workspace, mavenRepositories, BuildInfo.EMPTY, Map.of());
    }

    /** A manifest without {@code [maven-repositories]}. */
    public Manifest(String source, PackageInfo pkg, List<Dependency> dependencies, List<Dependency> devDependencies,
            WorkspaceInfo workspace) {
        this(source, pkg, dependencies, devDependencies, workspace, List.of());
    }

    /** A manifest without a {@code [workspace]} table or {@code [maven-repositories]}. */
    public Manifest(String source, PackageInfo pkg, List<Dependency> dependencies, List<Dependency> devDependencies) {
        this(source, pkg, dependencies, devDependencies, null, List.of());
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
