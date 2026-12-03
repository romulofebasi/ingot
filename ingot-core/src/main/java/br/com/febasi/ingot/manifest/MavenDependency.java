package br.com.febasi.ingot.manifest;

import br.com.febasi.ingot.toml.Position;
import java.util.Objects;

/**
 * A published artifact handed to the host build tool unchanged (ADR-0001). The version is
 * kept as written so ranges and BOM conventions follow the host tool's rules.
 *
 * @param kind how it reaches the class paths (ADR-0017), handed to the host tool as a scope
 * @param at where the manifest declares it, for explanations; {@code null} when it was not read
 *     from a file. {@link #equals} and {@link #hashCode} ignore it.
 */
public record MavenDependency(String group, String artifact, String version, DependencyKind kind, Position at) implements Dependency {
    public MavenDependency {
        kind = kind == null ? DependencyKind.COMPILE : kind;
    }

    /** A dependency not read from a file. */
    public MavenDependency(String group, String artifact, String version, DependencyKind kind) {
        this(group, artifact, version, kind, null);
    }

    /** A {@link DependencyKind#COMPILE} dependency. */
    public MavenDependency(String group, String artifact, String version) {
        this(group, artifact, version, DependencyKind.COMPILE);
    }

    /** {@code group:artifact}. */
    public String coordinate() {
        return group + ":" + artifact;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof MavenDependency d && group.equals(d.group) && artifact.equals(d.artifact) && version.equals(d.version)
                && kind == d.kind;
    }

    @Override
    public int hashCode() {
        return Objects.hash(group, artifact, version, kind);
    }
}
