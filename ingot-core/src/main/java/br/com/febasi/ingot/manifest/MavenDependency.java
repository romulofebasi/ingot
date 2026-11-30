package br.com.febasi.ingot.manifest;

/**
 * A published artifact handed to the host build tool unchanged (ADR-0001). The version is
 * kept as written so ranges and BOM conventions follow the host tool's rules.
 *
 * @param kind how it reaches the class paths (ADR-0017), handed to the host tool as a scope
 */
public record MavenDependency(String group, String artifact, String version, DependencyKind kind) implements Dependency {
    public MavenDependency {
        kind = kind == null ? DependencyKind.COMPILE : kind;
    }

    /** A {@link DependencyKind#COMPILE} dependency. */
    public MavenDependency(String group, String artifact, String version) {
        this(group, artifact, version, DependencyKind.COMPILE);
    }

    /** {@code group:artifact}. */
    public String coordinate() {
        return group + ":" + artifact;
    }
}
