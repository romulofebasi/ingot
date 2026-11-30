package br.com.febasi.ingot.manifest;

import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.version.Requirement;

/**
 * A package resolved from git.
 *
 * @param path the package identity (ADR-0002): the repository path, followed by
 *     {@code /subdir} for a package in a repository subdirectory (ADR-0016)
 * @param git an explicit URL, or {@code null} for the default {@code https://<repository>.git}
 * @param subdir the subdirectory of the repository that holds the package, or empty for the
 *     repository root
 * @param kind how it reaches the class paths (ADR-0017); {@link DependencyKind#COMPILE} unless
 *     the manifest says otherwise
 */
public record GitDependency(String path, Requirement requirement, String git, String subdir, DependencyKind kind)
        implements Dependency {
    public GitDependency {
        subdir = subdir == null ? "" : subdir;
        kind = kind == null ? DependencyKind.COMPILE : kind;
    }

    /** A {@link DependencyKind#COMPILE} dependency. */
    public GitDependency(String path, Requirement requirement, String git, String subdir) {
        this(path, requirement, git, subdir, DependencyKind.COMPILE);
    }

    /** A {@link DependencyKind#COMPILE} dependency on a package at the root of its repository. */
    public GitDependency(String path, Requirement requirement, String git) {
        this(path, requirement, git, "");
    }

    /** The URL git is asked to fetch. */
    public String url() {
        return git != null ? git : PackagePath.defaultUrl(repository());
    }

    /** The repository path: {@link #path} without the subdirectory. */
    public String repository() {
        String repository = PackagePath.repository(path, subdir);
        return repository == null ? path : repository;
    }

    /** The reference sources are asked for. */
    public PackageRef ref() {
        return new PackageRef(path, url(), subdir);
    }
}
