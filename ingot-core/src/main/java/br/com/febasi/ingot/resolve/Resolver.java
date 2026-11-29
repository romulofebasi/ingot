package br.com.febasi.ingot.resolve;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.manifest.GitDependency;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.parallel.Batch;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.PackageSource;
import br.com.febasi.ingot.source.TaggedVersion;
import br.com.febasi.ingot.version.Requirement;
import br.com.febasi.ingot.version.Version;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
 *
 * <p>The traversal is breadth first, one level of the requirement graph at a time. The I/O of
 * a level (the manifests of its new versions, then the tags of the packages they require)
 * runs in parallel through {@link Parallel}; the results are then consumed in the order a
 * sequential traversal produces them, so the build list, the conflict paths, the warnings and
 * the first error are the same at every concurrency limit and under every scheduling.
 */
public final class Resolver {
    private final PackageSource source;
    private final Parallel parallel;

    /** A resolver with the concurrency limit of {@code INGOT_JOBS}. */
    public Resolver(PackageSource source) {
        this(source, Parallel.fromEnvironment());
    }

    public Resolver(PackageSource source, Parallel parallel) {
        this.source = source;
        this.parallel = parallel;
    }

    /** One requirement edge, kept to explain conflicts as a path from the root. */
    private record Node(String path, TaggedVersion version, List<String> chain) {}

    /**
     * The requirements of one manifest, in declaration order. {@code reported} replays the
     * warnings of reading that manifest; {@code check} applies the rules of non-root manifests.
     */
    private record Expansion(List<String> chain, List<GitDependency> deps, String where, boolean check, Runnable reported) {}

    /** A requirement on a tagged version, looked up among the package's tags. */
    private record Want(PackageRef ref, Version version, List<String> chain) {}

    /** What a sequential traversal does at one point, replayed in order. */
    private sealed interface Step {}

    private record Report(Runnable notices) implements Step {}

    private record Lookup(Want want) implements Step {}

    private record Fail(RuntimeException error) implements Step {}

    public Resolution resolve(Manifest root) {
        Map<String, String> urls = new HashMap<>();
        Map<String, ResolvedPackage> revisions = new TreeMap<>();
        List<GitDependency> rootDeps = new ArrayList<>(root.gitDependencies());
        rootDeps.addAll(root.gitDevDependencies());

        List<GitDependency> pinned = new ArrayList<>();
        RuntimeException stop = null;
        for (GitDependency d : rootDeps) {
            try {
                sameUrl(urls, d, "root");
            } catch (RuntimeException e) {
                stop = e;
                break;
            }
            if (d.requirement() instanceof Requirement.Revision) {
                pinned.add(d);
            }
        }
        try (Batch<ResolvedPackage> batch = parallel.start(pinned, GitDependency::url, this::pin)) {
            for (int i = 0; i < batch.size(); i++) {
                ResolvedPackage r = batch.get(i);
                revisions.put(r.path(), r);
            }
        }
        if (stop != null) {
            throw stop;
        }

        Map<String, Node> selected = new TreeMap<>();
        Map<String, Map<Long, Node>> majors = new HashMap<>();
        Map<String, Manifest> manifests = new HashMap<>();
        Set<String> visited = new HashSet<>();

        List<Expansion> first = new ArrayList<>();
        first.add(new Expansion(List.of("root"), rootDeps, "root", false, () -> {}));
        for (ResolvedPackage r : revisions.values()) {
            List<String> chain = List.of("root", r.path() + "@" + r.commit().substring(0, 12));
            first.add(new Expansion(chain, r.manifest().gitDependencies(), r.path(), true, () -> {}));
        }
        List<Node> frontier = expand(first, List.of(), urls, revisions);

        while (!frontier.isEmpty()) {
            List<Node> fresh = new ArrayList<>();
            for (Node n : frontier) {
                if (visited.add(key(n))) {
                    fresh.add(n);
                }
            }
            List<Expansion> next = new ArrayList<>();
            List<Step> tail = List.of();
            try (Batch<Manifest> batch = parallel.start(fresh, n -> urls.get(n.path()),
                    n -> source.manifest(new PackageRef(n.path(), urls.get(n.path())), n.version().commit()))) {
                for (int i = 0; i < fresh.size(); i++) {
                    Node n = fresh.get(i);
                    String key = key(n);
                    majors.computeIfAbsent(n.path(), k -> new TreeMap<>()).putIfAbsent(n.version().version().major(), n);
                    Node best = selected.get(n.path());
                    if (best == null || n.version().version().compareTo(best.version().version()) > 0) {
                        selected.put(n.path(), n);
                    }
                    int at = i;
                    Manifest m;
                    try {
                        m = batch.value(i);
                    } catch (RuntimeException e) {
                        // Reported after the requirements of the earlier manifests, as a sequential run would.
                        tail = List.of(new Report(() -> batch.report(at)), new Fail(e));
                        break;
                    }
                    manifests.put(key, m);
                    next.add(new Expansion(append(n.chain(), key), m.gitDependencies(), key, true, () -> batch.report(at)));
                }
            }
            frontier = expand(next, tail, urls, revisions);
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
            String key = key(n);
            Manifest m = manifests.get(key);
            out.add(new ResolvedPackage(new PackageRef(n.path(), urls.get(n.path())), n.version().version().toString(),
                    n.version().tag(), n.version().commit(), m, gitPaths(m)));
        }
        out.sort((x, y) -> x.path().compareTo(y.path()));
        return new Resolution(root, out);
    }

    private ResolvedPackage pin(GitDependency d) {
        PackageRef ref = new PackageRef(d.path(), d.url());
        String commit = source.revision(ref, ((Requirement.Revision) d.requirement()).commit());
        Manifest m = source.manifest(ref, commit);
        return new ResolvedPackage(ref, ResolvedPackage.REVISION, null, commit, m, gitPaths(m));
    }

    /**
     * The next level: the tagged versions {@code sources} require, in traversal order. The
     * rules checked without I/O are applied first and cut the level at the first violation;
     * the tags of every package still wanted are then listed in parallel, one call per URL,
     * and the steps are replayed in order, so the first failure is the one a sequential run
     * meets. {@code tail} holds what follows the last source (the failure of a later manifest).
     */
    private List<Node> expand(List<Expansion> sources, List<Step> tail, Map<String, String> urls,
            Map<String, ResolvedPackage> revisions) {
        List<Step> steps = new ArrayList<>();
        Map<String, PackageRef> listed = new LinkedHashMap<>();
        boolean cut = false;
        for (Expansion x : sources) {
            steps.add(new Report(x.reported()));
            for (GitDependency d : x.deps()) {
                try {
                    if (x.check()) {
                        sameUrl(urls, d, x.where());
                        requireNoRevision(d, x.where());
                    }
                } catch (RuntimeException e) {
                    steps.add(new Fail(e));
                    cut = true;
                    break;
                }
                if (!revisions.containsKey(d.path()) && d.requirement() instanceof Requirement.Minimum min) {
                    PackageRef ref = new PackageRef(d.path(), d.url());
                    listed.putIfAbsent(ref.url(), ref);
                    steps.add(new Lookup(new Want(ref, min.version(), x.chain())));
                }
            }
            if (cut) {
                break;
            }
        }
        if (!cut) {
            steps.addAll(tail);
        }

        List<PackageRef> refs = new ArrayList<>(listed.values());
        Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < refs.size(); i++) {
            index.put(refs.get(i).url(), i);
        }
        List<Node> next = new ArrayList<>();
        try (Batch<List<TaggedVersion>> batch = parallel.start(refs, PackageRef::url, source::versions)) {
            for (Step s : steps) {
                switch (s) {
                    case Report r -> r.notices().run();
                    case Lookup l -> {
                        List<TaggedVersion> all = batch.get(index.get(l.want().ref().url()));
                        next.add(new Node(l.want().ref().path(), find(l.want(), all), l.want().chain()));
                    }
                    case Fail f -> throw f.error();
                }
            }
        }
        return next;
    }

    private static String key(Node n) {
        return n.path() + "@" + n.version().version();
    }

    private static TaggedVersion find(Want w, List<TaggedVersion> all) {
        for (TaggedVersion tv : all) {
            if (tv.version().equals(w.version())) {
                return tv;
            }
        }
        String available = all.isEmpty() ? "it has no version tags (vMAJOR.MINOR.PATCH)"
                : "available: " + all.stream().map(tv -> tv.version().toString()).collect(Collectors.joining(", "));
        throw new IngotException(String.join(" -> ", w.chain()) + " requires " + w.ref().path() + " " + w.version()
                + ", but tag " + w.version().tag() + " does not exist; " + available);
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
