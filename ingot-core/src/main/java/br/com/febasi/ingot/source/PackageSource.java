package br.com.febasi.ingot.source;

import br.com.febasi.ingot.manifest.Manifest;
import java.util.List;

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
}
