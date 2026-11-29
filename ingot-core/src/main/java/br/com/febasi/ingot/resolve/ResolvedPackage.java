package br.com.febasi.ingot.resolve;

import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.source.PackageRef;
import java.util.List;

/**
 * One entry of the build list.
 *
 * @param version the selected semver, or {@value #REVISION} for a root {@code rev} requirement
 * @param tag the tag the version came from, or {@code null} for a revision
 * @param dependencies package paths the selected version requires, sorted
 */
public record ResolvedPackage(PackageRef ref, String version, String tag, String commit, Manifest manifest, List<String> dependencies) {
    public static final String REVISION = "rev";

    public ResolvedPackage {
        dependencies = List.copyOf(dependencies);
    }

    public String path() {
        return ref.path();
    }
}
