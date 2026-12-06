package br.com.febasi.ingot.resolve;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.manifest.GitDependency;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.parallel.Batch;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.parallel.Prefetch;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.PackageSource;
import br.com.febasi.ingot.source.TaggedVersion;
import br.com.febasi.ingot.version.Requirement;
import br.com.febasi.ingot.version.Version;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
 *
 * <p>Given the entries of an existing lock, a package the lock settles is answered from the
 * local cache without reading its host (ING-40, docs/lockfile.md, "Settled packages"). At
 * each level, the tags of a repository come from its cache instead of its host when the lock
 * has its package at a tagged version {@code L} from the same URL, no version the level
 * requires of it is above {@code L}, the cache holds the tag of each of those versions and
 * of {@code L} with its commit, and the cached tag of {@code L} names the locked commit. A repository already listed from its host in this
 * resolution is never answered from the cache again. A root {@code rev} is settled when the
 * lock pins the same commit from the same URL and the cache reaches it from a branch or tag
 * of the host. Settled manifests are read through {@link PackageSource#offline()}.
 *
 * <p>MVS selects, per package, the highest version some visited manifest requires, and
 * resolution reads only the tags of required versions. A newer tag on a host therefore
 * changes nothing unless some requirement names it, and a requirement above the lock always
 * goes to the host. The cached tags are the host's tags as last read, so when no tag was
 * moved or deleted on a host, every lookup returns the commit a full online resolution gets,
 * every manifest read is the same, and the build list, the errors and their order are the
 * same. A moved tag on a settled package is reported by the next {@code --refresh}, which
 * passes no lock (ADR-0004, amendment of 2026-11-30).
 */
public final class Resolver {
    private final PackageSource source;
    private final Parallel parallel;
    private final Map<String, Locked> locked;
    private final PackageSource cache;

    /**
     * What an existing lock records for one package: its source URL, its version (or
     * {@value ResolvedPackage#REVISION}) and its commit.
     */
    public record Locked(String url, String subdir, String version, String commit) {
        public Locked {
            subdir = subdir == null ? "" : subdir;
        }

        /** An entry of a package at the root of its repository. */
        public Locked(String url, String version, String commit) {
            this(url, "", version, commit);
        }

        boolean sameSource(PackageRef ref) {
            return url.equals(ref.url()) && subdir.equals(ref.subdir());
        }
    }

    /**
     * A resolution and the paths of its packages that were answered from the lock and the
     * local cache, whose hosts were not read.
     */
    public record Outcome(Resolution resolution, Set<String> settled) {
        public Outcome {
            settled = Set.copyOf(settled);
        }
    }

    /**
     * One requirement a manifest read during resolution states, in the order a sequential
     * breadth-first traversal reads them (ING-48, docs/why.md). Every requirement of every
     * visited version is here, also those of a version a higher one superseded, because MVS
     * counts them all (ADR-0003).
     *
     * @param from the path of the requiring package, or {@code null} for the root manifest (in a
     *     workspace, the root and every member: {@link GitDependency#at} names the file)
     * @param fromVersion the version of the requiring package, {@value ResolvedPackage#REVISION}
     *     for a root {@code rev} pin, or {@code null} for the root
     * @param dev declared in the root's {@code [dev-dependencies]}
     */
    public record Edge(String from, String fromVersion, GitDependency dependency, boolean dev) {}

    /** A resolution and every requirement it read, in traversal order. */
    public record Trace(Outcome outcome, List<Edge> edges) {
        public Trace {
            edges = List.copyOf(edges);
        }
    }

    /** A resolver with the concurrency limit of {@code INGOT_JOBS}. */
    public Resolver(PackageSource source) {
        this(source, Parallel.fromEnvironment());
    }

    /** A resolver that reads every package from its host, as {@code --refresh} does. */
    public Resolver(PackageSource source, Parallel parallel) {
        this(source, parallel, Map.of());
    }

    /**
     * A resolver that answers the packages {@code locked} settles from the local cache of
     * {@code source} (see the class comment). {@code locked} maps package paths to the entries
     * of the existing lock; an empty map reads every package from its host.
     */
    public Resolver(PackageSource source, Parallel parallel, Map<String, Locked> locked) {
        this.source = source;
        this.parallel = parallel;
        this.locked = Map.copyOf(locked);
        this.cache = locked.isEmpty() ? null : source.offline().orElse(null);
    }

    /**
     * One requirement edge, kept to explain conflicts as a path from the root. {@code settled}
     * when its tag came from the cache, so its manifest is read from the cache too.
     */
    private record Node(String path, TaggedVersion version, List<String> chain, boolean settled) {}

    /** The tags of one repository for one level, and whether the cache gave them. */
    private record Listing(List<TaggedVersion> tags, boolean settled) {}

    /** A root revision, and whether the cache answered it. */
    private record Pinned(ResolvedPackage resolved, boolean settled) {}

    /**
     * The requirements of one manifest, in declaration order. {@code reported} replays the
     * warnings of reading that manifest; {@code check} applies the rules of non-root manifests.
     */
    private record Expansion(List<String> chain, List<GitDependency> deps, String where, boolean check, Runnable reported,
            String from, String fromVersion, Set<GitDependency> dev) {
        Expansion(List<String> chain, List<GitDependency> deps, String where, boolean check, Runnable reported, String from,
                String fromVersion) {
            this(chain, deps, where, check, reported, from, fromVersion, Set.of());
        }
    }

    /** A requirement on a tagged version, looked up among the package's tags. */
    private record Want(PackageRef ref, Version version, List<String> chain) {}

    /** What a sequential traversal does at one point, replayed in order. */
    private sealed interface Step {}

    private record Report(Runnable notices) implements Step {}

    private record Lookup(Want want) implements Step {}

    private record Fail(RuntimeException error) implements Step {}

    public Resolution resolve(Manifest root) {
        return resolveWithLock(root).resolution();
    }

    /** Resolves {@code root} and reports which packages the lock settled. */
    public Outcome resolveWithLock(Manifest root) {
        return resolveWithLock(root, Set.of());
    }

    /**
     * Resolves {@code root}, whose requirements are those of a whole workspace, and reports which
     * packages the lock settled (ADR-0016). {@code local} holds the package paths of the
     * workspace members: they are built from the workspace, so {@code root} does not require
     * them, and a package resolved from git that requires one is an error, because the build
     * would hold two copies of it.
     */
    public Outcome resolveWithLock(Manifest root, Set<String> local) {
        return resolve(root, local, null);
    }

    /**
     * {@link #resolveWithLock(Manifest, Set)}, keeping every requirement it read, so that
     * {@link Explanation} can say why each package is at its version. Selection is the same.
     */
    public Trace trace(Manifest root, Set<String> local) {
        List<Edge> edges = new ArrayList<>();
        Outcome outcome = resolve(root, local, edges);
        return new Trace(outcome, edges);
    }

    /**
     * {@code edges}, when not {@code null}, receives every requirement read, in traversal order.
     * One session of the source spans the resolution, so the reads of each repository share
     * what the source keeps open (ING-56).
     */
    @SuppressWarnings("try") // only closed: no unnamed variable on Java 17 (ADR-0031)
    private Outcome resolve(Manifest root, Set<String> local, List<Edge> edges) {
        try (PackageSource.Session session = source.session(); Ahead ahead = ahead(root, local)) {
            return traverse(root, local, edges, ahead);
        }
    }

    /**
     * The reads to start ahead of their level, or {@code null}: only without a lock (a cold
     * cache, {@code --refresh}), where what a level reads never depends on what other packages
     * read before it, and only with more than one job.
     */
    private Ahead ahead(Manifest root, Set<String> local) {
        if (cache != null || parallel.jobs() == 1) {
            return null;
        }
        Set<String> skip = new HashSet<>(local);
        root.gitDependencies().stream().filter(d -> d.requirement() instanceof Requirement.Revision).forEach(d -> skip.add(d.path()));
        root.gitDevDependencies().stream().filter(d -> d.requirement() instanceof Requirement.Revision)
                .forEach(d -> skip.add(d.path()));
        return new Ahead(skip);
    }

    /**
     * Pipelined resolution (ING-56, docs/architecture.md): the tags of a package are listed as
     * soon as some manifest requires it, and the manifest of a required version is read as soon
     * as its tags are listed, without waiting for the rest of the level. The traversal still
     * reads every result level by level, in the order a sequential run does, through
     * {@link Prefetch}, so the build list, the warnings and the first error do not change.
     *
     * <p>Started reads follow every requirement the traversal would follow, except those it
     * never reads: of a root revision pin, of a workspace member, by rev outside the root, and a
     * package already seen from another URL or subdirectory. A read the traversal never reaches
     * (it stopped at an error first) is cancelled when the resolution ends.
     */
    private final class Ahead implements AutoCloseable {
        private final Prefetch prefetch = new Prefetch(parallel);
        /** Batches only wait for reads, which hold the host permits themselves. */
        private final Parallel batches = Parallel.jobs(Integer.MAX_VALUE);
        private final Set<String> skip;
        private final Map<String, PackageRef> seen = new java.util.concurrent.ConcurrentHashMap<>();

        private record Tags(PackageRef ref) {}

        private record Read(PackageRef ref, Version version, String commit) {}

        Ahead(Set<String> skip) {
            this.skip = Set.copyOf(skip);
        }

        /** Starts the reads that {@code deps} lead to. */
        void follow(List<GitDependency> deps) {
            for (GitDependency d : deps) {
                if (d.requirement() instanceof Requirement.Minimum min && !skip.contains(d.path())) {
                    PackageRef ref = d.ref();
                    PackageRef first = seen.putIfAbsent(d.path(), ref);
                    if (first == null || first.equals(ref)) {
                        want(ref, min.version());
                    }
                }
            }
        }

        private void want(PackageRef ref, Version version) {
            prefetch.start(new Tags(ref), group(ref), ref.url(), () -> source.versions(ref), tags -> {
                for (TaggedVersion tv : tags) {
                    if (tv.version().equals(version)) {
                        prefetch.start(new Read(ref, version, tv.commit()), null, ref.url(), () -> source.manifest(ref, tv.commit()),
                                m -> follow(m.gitDependencies()));
                    }
                }
            });
        }

        /** The tags of a repository are listed once for all its packages, so they share warnings. */
        private static String group(PackageRef ref) {
            return "tags " + ref.url();
        }

        List<TaggedVersion> versions(PackageRef ref) {
            return prefetch.get(new Tags(ref), group(ref), ref.url(), () -> source.versions(ref));
        }

        Manifest manifest(PackageRef ref, TaggedVersion v) {
            return prefetch.get(new Read(ref, v.version(), v.commit()), null, ref.url(), () -> source.manifest(ref, v.commit()));
        }

        @Override
        public void close() {
            prefetch.close();
        }
    }

    private Outcome traverse(Manifest root, Set<String> local, List<Edge> edges, Ahead ahead) {
        Parallel batches = ahead == null ? parallel : ahead.batches;
        Set<String> online = new HashSet<>();
        Map<String, PackageRef> urls = new HashMap<>();
        Map<String, ResolvedPackage> revisions = new TreeMap<>();
        List<GitDependency> rootDeps = new ArrayList<>(root.gitDependencies());
        rootDeps.addAll(root.gitDevDependencies());

        List<GitDependency> pinned = new ArrayList<>();
        RuntimeException stop = null;
        for (GitDependency d : rootDeps) {
            try {
                requireNotLocal(d, "root", local);
                sameUrl(urls, d, "root");
            } catch (RuntimeException e) {
                stop = e;
                break;
            }
            if (d.requirement() instanceof Requirement.Revision) {
                pinned.add(d);
            }
        }
        if (ahead != null && stop == null) {
            ahead.follow(rootDeps);
        }
        try (Batch<Pinned> batch = parallel.start(pinned, GitDependency::url, this::pin)) {
            for (int i = 0; i < batch.size(); i++) {
                Pinned p = batch.get(i);
                revisions.put(p.resolved().path(), p.resolved());
                if (!p.settled()) {
                    online.add(p.resolved().ref().url());
                }
                if (ahead != null) {
                    ahead.follow(p.resolved().manifest().gitDependencies());
                }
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
        Set<GitDependency> dev = Collections.newSetFromMap(new IdentityHashMap<>());
        dev.addAll(root.gitDevDependencies());
        first.add(new Expansion(List.of("root"), rootDeps, "root", false, () -> {}, null, null, dev));
        for (ResolvedPackage r : revisions.values()) {
            List<String> chain = List.of("root", r.path() + "@" + r.commit().substring(0, 12));
            first.add(new Expansion(chain, r.manifest().gitDependencies(), r.path(), true, () -> {}, r.path(),
                    ResolvedPackage.REVISION));
        }
        List<Node> frontier = expand(first, List.of(), urls, revisions, online, local, edges, ahead);

        while (!frontier.isEmpty()) {
            List<Node> fresh = new ArrayList<>();
            for (Node n : frontier) {
                if (visited.add(key(n))) {
                    fresh.add(n);
                }
            }
            List<Expansion> next = new ArrayList<>();
            List<Step> tail = List.of();
            try (Batch<Manifest> batch = batches.start(fresh, n -> urls.get(n.path()).url(),
                    n -> n.settled() ? cache.manifest(urls.get(n.path()), n.version().commit())
                            : ahead != null ? ahead.manifest(urls.get(n.path()), n.version())
                            : source.manifest(urls.get(n.path()), n.version().commit()))) {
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
                    next.add(new Expansion(append(n.chain(), key), m.gitDependencies(), key, true, () -> batch.report(at),
                            n.path(), n.version().version().toString()));
                }
            }
            frontier = expand(next, tail, urls, revisions, online, local, edges, ahead);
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
            out.add(new ResolvedPackage(urls.get(n.path()), n.version().version().toString(),
                    n.version().tag(), n.version().commit(), m, gitPaths(m)));
        }
        out.sort((x, y) -> x.path().compareTo(y.path()));
        Set<String> settled = new HashSet<>();
        for (ResolvedPackage p : out) {
            if (!online.contains(p.ref().url())) {
                settled.add(p.path());
            }
        }
        return new Outcome(new Resolution(root, out), settled);
    }

    private Pinned pin(GitDependency d) {
        PackageRef ref = d.ref();
        String wanted = ((Requirement.Revision) d.requirement()).commit();
        Locked l = locked.get(d.path());
        boolean settled = cache != null && l != null && l.sameSource(ref) && l.version().equals(ResolvedPackage.REVISION)
                && l.commit().equals(wanted) && source.cachedRevision(ref, wanted);
        PackageSource from = settled ? cache : source;
        String commit = settled ? wanted : source.revision(ref, wanted);
        Manifest m = from.manifest(ref, commit);
        return new Pinned(new ResolvedPackage(ref, ResolvedPackage.REVISION, null, commit, m, gitPaths(m)), settled);
    }

    /**
     * Whether the lock may settle every version {@code wanted} of the package at {@code ref}
     * requires at this level, before the cache is consulted: same URL, a tagged version
     * {@code L}, and no wanted version above it. A lower major needs no rule of its own: it
     * fails as a major conflict, with the same message, whichever source gave its tag.
     */
    private boolean lockAllows(PackageRef ref, List<Version> wanted) {
        Locked l = locked.get(ref.path());
        if (cache == null || l == null || !l.sameSource(ref) || l.version().equals(ResolvedPackage.REVISION)) {
            return false;
        }
        Version at = Version.tryParse(l.version()).orElse(null);
        if (at == null) {
            return false;
        }
        for (Version v : wanted) {
            if (v.compareTo(at) > 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * The tags of {@code ref} for one level: from the cache when the lock allows it and the
     * cache holds every wanted version and the locked version at its locked commit, otherwise
     * from the host.
     */
    private Listing list(PackageRef ref, List<Version> wanted, boolean tryCache) {
        if (tryCache) {
            Optional<List<TaggedVersion>> cached = source.cachedVersions(ref);
            Locked l = locked.get(ref.path());
            if (cached.isPresent() && confirms(cached.get(), l) && covers(cached.get(), wanted)) {
                return new Listing(cached.get(), true);
            }
        }
        return new Listing(source.versions(ref), false);
    }

    /** The cached tag of the locked version names the locked commit. */
    private static boolean confirms(List<TaggedVersion> tags, Locked l) {
        Version at = Version.parse(l.version());
        return tags.stream().anyMatch(tv -> tv.version().equals(at) && tv.commit().equals(l.commit()));
    }

    private static boolean covers(List<TaggedVersion> tags, List<Version> wanted) {
        for (Version v : wanted) {
            if (tags.stream().noneMatch(tv -> tv.version().equals(v))) {
                return false;
            }
        }
        return true;
    }

    /**
     * The next level: the tagged versions {@code sources} require, in traversal order. The
     * rules checked without I/O are applied first and cut the level at the first violation;
     * the tags of every package still wanted are then listed in parallel, one call per package
     * (calls for one repository URL never overlap, so the packages of one repository share its
     * listing), and the steps are replayed in order, so the first failure is the one a
     * sequential run meets. {@code tail} holds what follows the last source (the failure of a
     * later manifest).
     */
    private List<Node> expand(List<Expansion> sources, List<Step> tail, Map<String, PackageRef> urls,
            Map<String, ResolvedPackage> revisions, Set<String> online, Set<String> local, List<Edge> edges, Ahead ahead) {
        List<Step> steps = new ArrayList<>();
        Map<String, PackageRef> listed = new LinkedHashMap<>();
        Map<String, List<Version>> wanted = new HashMap<>();
        boolean cut = false;
        for (Expansion x : sources) {
            steps.add(new Report(x.reported()));
            for (GitDependency d : x.deps()) {
                try {
                    if (x.check()) {
                        requireNotLocal(d, x.where(), local);
                        sameUrl(urls, d, x.where());
                        requireNoRevision(d, x.where());
                    }
                } catch (RuntimeException e) {
                    steps.add(new Fail(e));
                    cut = true;
                    break;
                }
                if (edges != null) {
                    edges.add(new Edge(x.from(), x.fromVersion(), d, x.dev().contains(d)));
                }
                if (!revisions.containsKey(d.path()) && d.requirement() instanceof Requirement.Minimum min) {
                    PackageRef ref = d.ref();
                    listed.putIfAbsent(ref.path(), ref);
                    wanted.computeIfAbsent(ref.path(), u -> new ArrayList<>()).add(min.version());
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
        // Decided before the batch starts, from what earlier levels read: never by timing.
        Map<String, Boolean> tryCache = new HashMap<>();
        for (int i = 0; i < refs.size(); i++) {
            PackageRef ref = refs.get(i);
            index.put(ref.path(), i);
            tryCache.put(ref.path(), !online.contains(ref.url()) && lockAllows(ref, wanted.get(ref.path())));
        }
        List<Node> next = new ArrayList<>();
        try (Batch<Listing> batch = (ahead == null ? parallel : ahead.batches).start(refs, PackageRef::url,
                ref -> ahead != null ? new Listing(ahead.versions(ref), false)
                        : list(ref, wanted.get(ref.path()), tryCache.get(ref.path())))) {
            for (Step s : steps) {
                // An instanceof chain, not a pattern switch: the core compiles for Java 17 (ADR-0031).
                if (s instanceof Report r) {
                    r.notices().run();
                } else if (s instanceof Lookup l) {
                    Listing all = batch.get(index.get(l.want().ref().path()));
                    if (!all.settled()) {
                        online.add(l.want().ref().url());
                    }
                    next.add(new Node(l.want().ref().path(), find(l.want(), all.tags()), l.want().chain(), all.settled()));
                } else if (s instanceof Fail f) {
                    throw f.error();
                } else {
                    throw new AssertionError(s);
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
        String available = all.isEmpty() ? "it has no version tags (" + Version.tagPrefix(w.ref().subdir()) + "vMAJOR.MINOR.PATCH)"
                : "available: " + all.stream().map(tv -> tv.version().toString()).collect(Collectors.joining(", "));
        throw new IngotException(String.join(" -> ", w.chain()) + " requires " + w.ref().path() + " " + w.version()
                + ", but tag " + w.ref().tag(w.version()) + " does not exist; " + available);
    }

    private static void requireNoRevision(GitDependency d, String where) {
        if (d.requirement() instanceof Requirement.Revision) {
            throw new IngotException(where + " requires " + d.path() + " by rev; rev requirements are only allowed in the root manifest");
        }
    }

    private static void requireNotLocal(GitDependency d, String where, Set<String> local) {
        if (local.contains(d.path())) {
            throw new IngotException(where + " requires " + d.path() + ", which is a member of this workspace. Members are"
                    + " built from the workspace, and a package resolved from git cannot depend on one: the build would hold"
                    + " two copies of it." + (where.equals("root") ? "" : " Make that package a member of this workspace too, or"
                    + " move what it uses from the member into a package of its own (docs/manifest.md#workspace)."));
        }
    }

    /** One source per package: the same URL and the same subdirectory wherever it is required. */
    private static void sameUrl(Map<String, PackageRef> urls, GitDependency d, String where) {
        PackageRef ref = d.ref();
        PackageRef previous = urls.putIfAbsent(d.path(), ref);
        if (previous != null && !previous.url().equals(ref.url())) {
            throw new IngotException(where + " fetches " + d.path() + " from " + d.url() + ", but it is also fetched from "
                    + previous.url() + "; a package must have one source");
        }
        if (previous != null && !previous.subdir().equals(ref.subdir())) {
            throw new IngotException(where + " reads " + d.path() + " from " + describe(ref.subdir()) + " of " + d.url()
                    + ", but it is also read from " + describe(previous.subdir()) + "; a package must have one source");
        }
    }

    private static String describe(String subdir) {
        return subdir.isEmpty() ? "the repository root" : "the subdirectory " + subdir;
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
