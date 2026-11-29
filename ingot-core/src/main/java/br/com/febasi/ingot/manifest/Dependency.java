package br.com.febasi.ingot.manifest;

/** One entry of {@code [dependencies]} or {@code [dev-dependencies]}. */
public sealed interface Dependency permits GitDependency, MavenDependency {}
