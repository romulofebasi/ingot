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
 */
public record GitDependency(String path, Requirement requirement, String git, String subdir) implements Dependency {
    public GitDependency {
        subdir = subdir == null ? "" : subdir;
    }

    /** A package at the root of its repository. */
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
