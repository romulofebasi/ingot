package br.com.febasi.ingot.manifest;

import br.com.febasi.ingot.version.Requirement;

/**
 * A package resolved from git.
 *
 * @param path the package identity (ADR-0002)
 * @param git an explicit URL, or {@code null} for the default {@code https://<path>.git}
 */
public record GitDependency(String path, Requirement requirement, String git) implements Dependency {
    /** The URL git is asked to fetch. */
    public String url() {
        return git != null ? git : PackagePath.defaultUrl(path);
    }
}
