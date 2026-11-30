package br.com.febasi.ingot.bench.graph;

import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.PackageSource;
import br.com.febasi.ingot.source.TaggedVersion;
import br.com.febasi.ingot.version.Version;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A {@link PackageSource} over a {@link Graph} in memory, so the resolver can be measured
 * without git. Manifests are parsed once, up front; commits are synthetic.
 */
public final class MemorySource implements PackageSource {
    private final List<List<TaggedVersion>> versions = new ArrayList<>();
    private final Map<String, Manifest> manifests = new HashMap<>();

    public MemorySource(Graph graph) {
        for (int i = 0; i < graph.repositoryCount(); i++) {
            Manifest m = ManifestParser.parse(Graph.name(i) + "/" + ManifestParser.FILE_NAME, graph.manifest(i));
            List<TaggedVersion> tags = new ArrayList<>();
            for (String v : Graph.VERSIONS) {
                String commit = commit(i, v);
                tags.add(new TaggedVersion(Version.parse(v), "v" + v, commit));
                manifests.put(commit, m);
            }
            versions.add(List.copyOf(tags));
        }
    }

    private static String commit(int index, String version) {
        String seed = String.format(Locale.ROOT, "%08x%s", index, version.replace(".", ""));
        return (seed + "0".repeat(40)).substring(0, 40);
    }

    @Override
    public List<TaggedVersion> versions(PackageRef ref) {
        return versions.get(Graph.indexOf(ref.path()));
    }

    @Override
    public String revision(PackageRef ref, String commit) {
        return commit;
    }

    @Override
    public Manifest manifest(PackageRef ref, String commit) {
        return manifests.get(commit);
    }

    @Override
    public Materialized materialize(PackageRef ref, String label, String commit) {
        throw new UnsupportedOperationException("the memory source has no files");
    }
}
