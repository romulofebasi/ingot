package br.com.febasi.ingot.lock;

import java.util.Comparator;

/**
 * One {@code [[classpath]]} entry of {@code ingot.lock} (ING-74, ADR-0032, docs/lockfile.md): a
 * Maven artifact of the compile class path a host build resolved for a package it compiled into
 * the output cache, with the SHA-256 of its file. The bridge that resolved it records it; the core
 * computes from these entries the key under which another checkout of the same lock finds that
 * output without resolving anything, and the bridge checks it against what it resolves.
 *
 * @param pkg the package path whose compile class path holds the artifact
 * @param artifact {@code group:artifact}, followed by {@code :extension[:classifier]} for other than a plain jar
 * @param version the resolved version, never a range
 * @param hash {@code sha256:} and the hex SHA-256 of the file
 */
public record ClasspathLockEntry(String pkg, String artifact, String version, String hash) {
    /** The order of entries in the lock: package, artifact, version. */
    public static final Comparator<ClasspathLockEntry> ORDER = Comparator.comparing(ClasspathLockEntry::pkg)
            .thenComparing(ClasspathLockEntry::artifact).thenComparing(ClasspathLockEntry::version);
}
