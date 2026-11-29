package br.com.febasi.ingot.manifest;

/**
 * A published artifact handed to the host build tool unchanged (ADR-0001). The version is
 * kept as written so ranges and BOM conventions follow the host tool's rules.
 */
public record MavenDependency(String group, String artifact, String version) implements Dependency {
    /** {@code group:artifact}. */
    public String coordinate() {
        return group + ":" + artifact;
    }
}
