package br.com.febasi.ingot.lock;

import java.util.List;

/**
 * One {@code [[maven]]} entry of {@code ingot.lock}: a Maven artifact resolved for standalone
 * mode by ingot-maven-resolver (ING-34, docs/lockfile.md). The core reads, keeps and writes it;
 * it never resolves or checks it.
 *
 * @param artifact {@code group:artifact}, followed by {@code :extension} and {@code :classifier}
 *     when the extension is not {@code jar} or a classifier is set
 * @param version the resolved version, never a range
 * @param scope the effective Maven scope: {@code compile}, {@code runtime}, {@code provided} or {@code test}
 * @param repository the id of the repository that served the file, from {@code [maven-repositories]}
 *     or {@code central}; empty when unknown
 * @param hash {@code sha256:} and the hex SHA-256 of the artifact's file
 * @param dependencies the {@code artifact} keys of its dependencies in the resolved graph, in class path order
 */
public record MavenLockEntry(String artifact, String version, String scope, String repository, String hash, List<String> dependencies) {
    public MavenLockEntry {
        repository = repository == null ? "" : repository;
        dependencies = List.copyOf(dependencies);
    }

    /** An entry without a recorded repository. */
    public MavenLockEntry(String artifact, String version, String scope, String hash, List<String> dependencies) {
        this(artifact, version, scope, "", hash, dependencies);
    }
}
