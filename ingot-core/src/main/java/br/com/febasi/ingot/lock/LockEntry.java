package br.com.febasi.ingot.lock;

import br.com.febasi.ingot.source.PackageRef;
import java.util.List;

/**
 * One {@code [[package]]} of {@code ingot.lock} (docs/lockfile.md). {@code tag} is empty for a
 * revision; {@code subdir} is empty for a package at the root of its repository (ADR-0016).
 */
public record LockEntry(String path, String version, String source, String subdir, String tag, String commit, String hash,
        List<String> dependencies) {
    public LockEntry {
        subdir = subdir == null ? "" : subdir;
        dependencies = List.copyOf(dependencies);
    }

    /** An entry of a package at the root of its repository. */
    public LockEntry(String path, String version, String source, String tag, String commit, String hash, List<String> dependencies) {
        this(path, version, source, "", tag, commit, hash, dependencies);
    }

    /** The reference sources are asked for. */
    public PackageRef ref() {
        return new PackageRef(path, source, subdir);
    }
}
