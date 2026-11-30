package br.com.febasi.ingot.manifest;

/** One entry of {@code [dependencies]} or {@code [dev-dependencies]}. */
public sealed interface Dependency permits GitDependency, MavenDependency {
    /** How it reaches the class paths (ADR-0017); always {@link DependencyKind#COMPILE} in {@code [dev-dependencies]}. */
    DependencyKind kind();
}
