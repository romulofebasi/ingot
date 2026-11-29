package br.com.febasi.ingot.source;

import br.com.febasi.ingot.manifest.Manifest;
import java.util.List;
import java.util.Optional;

/**
 * Where packages come from. The resolver only talks to this interface, so it can be tested
 * with an in-memory source and later served by vendored trees or exported bundles (ADR-0008).
 */
public interface PackageSource {
    /** Every semver tag of the package, ascending by precedence. */
    List<TaggedVersion> versions(PackageRef ref);

    /** Confirms that {@code commit} exists and returns it. */
    String revision(PackageRef ref, String commit);

    /** The package's {@code ingot.toml} at {@code commit}. */
    Manifest manifest(PackageRef ref, String commit);

    /**
     * Makes the tree at {@code commit} available as a read-only directory and returns it with
     * its content hash. {@code label} is the version shown in the directory name.
     */
    Materialized materialize(PackageRef ref, String label, String commit);

    /**
     * Whether {@code commit} of {@code ref} can be read from the local cache alone, so that
     * {@link #offline()} can serve its manifest and tree. Never contacts a remote. A source
     * without a local cache answers {@code false}, which keeps every command on the network path.
     */
    default boolean cached(PackageRef ref, String commit) {
        return false;
    }

    /**
     * A view of this source that never contacts a remote: it reads cached commits only and
     * fails for anything else. Empty when the source has no local cache.
     */
    default Optional<PackageSource> offline() {
        return Optional.empty();
    }
}
