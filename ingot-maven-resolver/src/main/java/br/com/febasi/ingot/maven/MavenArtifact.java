package br.com.febasi.ingot.maven;

import java.nio.file.Path;

/**
 * A resolved Maven artifact on the local disk, checked against its locked hash.
 *
 * @param artifact the key of its {@code [[maven]]} entry: {@code group:artifact}, with
 *     {@code :extension[:classifier]} when it is not a plain jar
 * @param version the resolved version
 * @param scope its effective Maven scope
 * @param hash {@code sha256:} and the hex SHA-256 of {@code file}
 * @param file the file in {@code $INGOT_HOME/maven/repository}
 */
public record MavenArtifact(String artifact, String version, String scope, String hash, Path file) {}
