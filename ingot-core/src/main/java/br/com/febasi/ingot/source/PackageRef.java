package br.com.febasi.ingot.source;

import br.com.febasi.ingot.version.Version;

/**
 * A package identity (ADR-0002), the git URL used to fetch it, and the subdirectory of that
 * repository that holds it (ADR-0016). Packages of one repository share its URL, its mirror and
 * one tag listing; each reads only the tags with its own prefix ({@code lib/v1.2.0}) and only the
 * tree under its subdirectory.
 *
 * @param subdir the repository subdirectory, or empty for the repository root
 */
public record PackageRef(String path, String url, String subdir) {
    public PackageRef {
        subdir = subdir == null ? "" : subdir;
    }

    /** A package at the root of its repository. */
    public PackageRef(String path, String url) {
        this(path, url, "");
    }

    /** The tag {@code version} is published under by this package: {@code lib/v1.2.0} or {@code v1.2.0}. */
    public String tag(Version version) {
        return version.tag(subdir);
    }
}
