package br.com.febasi.ingot.resolve;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.manifest.GitDependency;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.PackageSource;
import br.com.febasi.ingot.source.TaggedVersion;
import br.com.febasi.ingot.version.Requirement;
import br.com.febasi.ingot.version.Version;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Minimal version selection (ADR-0003).
 *
 * <p>Every (package, version) pair reachable from the root is visited once and its manifest
 * read; the build list holds, per package, the highest version any visited manifest required.
 * A root {@code rev} requirement fixes that package to the commit and overrides other
 * requirements on it. Two majors of one package are an error, because the JVM class path
 * holds one copy of each class.
 */
public final class Resolver {
    private final PackageSource source;

    public Resolver(PackageSource source) {
        this.source = source;
    }

    /** One requirement edge, kept to explain conflicts as a path from the root. */
    private record Node(String path, TaggedVersion version, List<String> chain) {}

    public Resolution resolve(Manifest root) {
        Map<String, String> urls = new HashMap<>();
        Map<String, ResolvedPackage> revisions = new TreeMap<>();
        List<GitDependency> rootDeps = new ArrayList<>(root.gitDependencies());
        rootDeps.addAll(root.gitDevDependencies());

        for (GitDependency d : rootDeps) {
            sameUrl(urls, d, "root");
            if (d.requirement() instanceof Requirement.Revision rev) {
                PackageRef ref = new PackageRef(d.path(), d.url());
                String commit = source.revision(ref, rev.commit());
                Manifest m = source.manifest(ref, commit);
                revisions.put(d.path(), new ResolvedPackage(ref, ResolvedPackage.REVISION, null, commit, m, gitPaths(m)));
            }
        }

        Map<String, Node> selected = new TreeMap<>();
        Map<String, Map<Long, Node>> majors = new HashMap<>();
        Map<String, Manifest> manifests = new HashMap<>();
        Set<String> visited = new HashSet<>();
        Deque<Node> queue = new ArrayDeque<>();

        List<String> rootChain = List.of("root");
        for (GitDependency d : rootDeps) {
            enqueue(d, rootChain, revisions, queue);
        }
        for (ResolvedPackage r : revisions.values()) {
            List<String> chain = List.of("root", r.path() + "@" + r.commit().substring(0, 12));
            for (GitDependency d : r.manifest().gitDependencies()) {
                sameUrl(urls, d, r.path());
                requireNoRevision(d, r.path());
                enqueue(d, chain, revisions, queue);
            }
        }

        while (!queue.isEmpty()) {
            Node n = queue.removeFirst();
            String key = n.path() + "@" + n.version().version();
            if (!visited.add(key)) {
                continue;
            }
            majors.computeIfAbsent(n.path(), k -> new TreeMap<>()).putIfAbsent(n.version().version().major(), n);
            Node best = selected.get(n.path());
            if (best == null || n.version().version().compareTo(best.version().version()) > 0) {
                selected.put(n.path(), n);
            }
            PackageRef ref = new PackageRef(n.path(), urls.get(n.path()));
            Manifest m = source.manifest(ref, n.version().commit());
            manifests.put(key, m);
            List<String> chain = append(n.chain(), key);
            for (GitDependency d : m.gitDependencies()) {
                sameUrl(urls, d, key);
                requireNoRevision(d, key);
                enqueue(d, chain, revisions, queue);
            }
        }

        for (Map.Entry<String, Map<Long, Node>> e : majors.entrySet()) {
            if (e.getValue().size() > 1) {
                List<Node> nodes = new ArrayList<>(e.getValue().values());
                Node a = nodes.get(0);
                Node b = nodes.get(1);
                throw new MajorConflictException(e.getKey(), "two major versions of " + e.getKey() + " are required, and the class path can hold only one:\n  "
                        + describe(a) + "\n  " + describe(b)
                        + "\nAlign the requirements on one major, or replace one of them.");
            }
        }

        List<ResolvedPackage> out = new ArrayList<>(revisions.values());
        for (Node n : selected.values()) {
            String key = n.path() + "@" + n.version().version();
            Manifest m = manifests.get(key);
            out.add(new ResolvedPackage(new PackageRef(n.path(), urls.get(n.path())), n.version().version().toString(),
                    n.version().tag(), n.version().commit(), m, gitPaths(m)));
        }
        out.sort((x, y) -> x.path().compareTo(y.path()));
        return new Resolution(root, out);
    }

    private void enqueue(GitDependency d, List<String> chain, Map<String, ResolvedPackage> revisions, Deque<Node> queue) {
        if (revisions.containsKey(d.path()) || !(d.requirement() instanceof Requirement.Minimum min)) {
            return;
        }
        PackageRef ref = new PackageRef(d.path(), d.url());
        TaggedVersion tv = find(ref, min.version(), chain);
        queue.addLast(new Node(d.path(), tv, chain));
    }

    private TaggedVersion find(PackageRef ref, Version wanted, List<String> chain) {
        List<TaggedVersion> all = source.versions(ref);
        for (TaggedVersion tv : all) {
            if (tv.version().equals(wanted)) {
                return tv;
            }
        }
        String available = all.isEmpty() ? "it has no version tags (vMAJOR.MINOR.PATCH)"
                : "available: " + all.stream().map(tv -> tv.version().toString()).collect(Collectors.joining(", "));
        throw new IngotException(String.join(" -> ", chain) + " requires " + ref.path() + " " + wanted
                + ", but tag " + wanted.tag() + " does not exist; " + available);
    }

    private static void requireNoRevision(GitDependency d, String where) {
        if (d.requirement() instanceof Requirement.Revision) {
            throw new IngotException(where + " requires " + d.path() + " by rev; rev requirements are only allowed in the root manifest");
        }
    }

    private static void sameUrl(Map<String, String> urls, GitDependency d, String where) {
        String previous = urls.putIfAbsent(d.path(), d.url());
        if (previous != null && !previous.equals(d.url())) {
            throw new IngotException(where + " fetches " + d.path() + " from " + d.url() + ", but it is also fetched from "
                    + previous + "; a package must have one source");
        }
    }

    private static String describe(Node n) {
        return String.join(" -> ", append(n.chain(), n.path() + "@" + n.version().version()));
    }

    private static List<String> append(List<String> chain, String item) {
        List<String> out = new ArrayList<>(chain);
        out.add(item);
        return out;
    }

    private static List<String> gitPaths(Manifest m) {
        return m.gitDependencies().stream().map(GitDependency::path).sorted().distinct().toList();
    }
}
