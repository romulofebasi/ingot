package br.com.febasi.ingot.source;

import java.nio.file.Path;

/** A source tree on disk and its content hash ({@code sha256:...}). */
public record Materialized(Path directory, String hash) {}
