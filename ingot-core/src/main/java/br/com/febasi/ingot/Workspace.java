package br.com.febasi.ingot;

import br.com.febasi.ingot.bundle.Bundle;
import br.com.febasi.ingot.bundle.BundleSource;
import br.com.febasi.ingot.bundle.Provenance;
import br.com.febasi.ingot.freshness.Freshness;
import br.com.febasi.ingot.freshness.FreshnessRecords;
import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.ClasspathLockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.lock.ProcessorLockEntry;
import br.com.febasi.ingot.lock.ProcessorPath;
import br.com.febasi.ingot.manifest.BuildInfo;
import br.com.febasi.ingot.manifest.GitDependency;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestEdit;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.manifest.PackageInfo;
import br.com.febasi.ingot.model.ModelBuilder;
import br.com.febasi.ingot.output.Output;
import br.com.febasi.ingot.output.OutputCache;
import br.com.febasi.ingot.output.Prebuilt;
import br.com.febasi.ingot.parallel.Batch;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.prebuilt.ReleaseAssets;
import br.com.febasi.ingot.processor.Processors;
import br.com.febasi.ingot.resolve.Explanation;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import br.com.febasi.ingot.resolve.Resolver;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.PackageSource;
import br.com.febasi.ingot.source.SignedTag;
import br.com.febasi.ingot.source.TaggedVersion;
import br.com.febasi.ingot.source.VerifiedTree;
import br.com.febasi.ingot.trust.TrustMode;
import br.com.febasi.ingot.trust.TrustPolicy;
import br.com.febasi.ingot.version.Requirement;
import br.com.febasi.ingot.version.Version;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * A project directory with an {@code ingot.toml}: the entry point every integration uses
 * (CLI, bridges, LSP). It applies the verification rules of docs/lockfile.md.
 */
public final class Workspace {
    /**
     * The outcome of {@link #lock}.
     *
     * @param offline the lock and the cache answered, and no git host was contacted
     */
    public record LockResult(Resolution resolution, Lockfile lockfile, Map<String, Materialized> sources, boolean changed,
            boolean offline) {
        public LockResult(Resolution resolution, Lockfile lockfile, Map<String, Materialized> sources, boolean changed) {
            this(resolution, lockfile, sources, changed, false);
        }
    }

    /**
     * The outcome of {@link #vendor}.
     *
     * @param changed the vendored tree was written; false when it already matched the lock
     */
    public record VendorResult(LockResult lock, Path directory, int packages, boolean changed) {}

    /** Where {@code ingot vendor} writes the locked sources, relative to the project directory. */
    public static final String VENDOR_DIRECTORY = "vendor/ingot";

    /**
     * Where bundle writes stage their temporary trees, relative to the project directory: on
     * the same file system as the destination, outside the vendored tree and outside version
     * control ({@code .ingot/} is generated).
     */
    static final String SCRATCH_DIRECTORY = ".ingot/tmp";

    /** Where {@code ingot fetch --import} puts a verified bundle, relative to the project directory. */
    public static final String IMPORT_DIRECTORY = ".ingot/import";

    private final Path dir;
    private final PackageSource source;
    private final Parallel parallel;
    private final Consumer<String> warnings;
    /** Information that is neither a warning nor a result, such as a prebuilt jar this build cannot use. */
    private Consumer<String> notes = n -> {};
    private Manifest manifest;
    private List<Member> members;
    private Manifest combined;
    private TagTrust trust;
    private TrustPolicy policy;
    /** Signer changes acknowledged with {@code --accept-signer}, by package path (ADR-0022). */
    private Map<String, String> acceptedSigners = Map.of();

    /**
     * A member of a workspace (ADR-0016): a package of this repository in its own
     * subdirectory, built from the workspace instead of resolved from git.
     *
     * @param path its package path, {@code <repository>/<subdir>}
     * @param subdir its subdirectory, relative to the workspace root
     * @param directory its absolute directory
     */
    public record Member(String path, String subdir, Path directory, Manifest manifest) {}

    /** A workspace with the concurrency limit of {@code INGOT_JOBS}. */
    public Workspace(Path dir, PackageSource source) {
        this(dir, source, Parallel.fromEnvironment());
    }

    /**
     * A workspace whose network and materialization work runs through {@code parallel}
     * (docs/architecture.md, Parallel resolution). Results never depend on its limit.
     */
    public Workspace(Path dir, PackageSource source, Parallel parallel) {
        this(dir, source, parallel, w -> {});
    }

    /** {@code warnings} receives notes that do not fail the command, such as a vendored tree that is out of date. */
    public Workspace(Path dir, PackageSource source, Parallel parallel, Consumer<String> warnings) {
        this.dir = dir.toAbsolutePath().normalize();
        this.source = source;
        this.parallel = parallel;
        this.warnings = warnings;
    }

    public Path directory() {
        return dir;
    }

    public Manifest manifest() {
        if (manifest == null) {
            manifest = ManifestParser.read(dir);
        }
        return manifest;
    }

    public Optional<Lockfile> lockfile() {
        return Lockfile.read(dir);
    }

    /**
     * Acknowledges changes of signer (ADR-0022, docs/trust.md#signer-changes) for the next
     * {@link #lock} with {@code refresh}: for each package path, the signer it may now have
     * ({@code ssh:SHA256:...}, {@code openpgp:<fingerprint>}, or {@code none} when it loses its
     * signer). A change not acknowledged exactly this way fails the command.
     *
     * @return this workspace
     */
    public Workspace acceptSigners(Map<String, String> accepted) {
        this.acceptedSigners = Map.copyOf(accepted);
        return this;
    }

    /**
     * Where {@link #lock} reports information once per written lock, such as a prebuilt jar that
     * does not fit this build (ADR-0027); nowhere by default.
     *
     * @return this workspace
     */
    public Workspace notes(Consumer<String> notes) {
        this.notes = notes;
        return this;
    }

    /** The trust policy of the root manifest, read once ({@link TrustPolicy#load}). */
    private TagTrust trust() {
        if (trust == null) {
            policy = TrustPolicy.load(manifest().trust(), dir);
            trust = new TagTrust(policy, m -> Parallel.warn(warnings, m));
        }
        return trust;
    }

    /**
     * The prebuilt jars a build of {@code lock} may use instead of compiling (ADR-0027,
     * docs/prebuilt.md), for {@code OutputCache.prebuilt}; empty unless the root manifest declares
     * {@code [prebuilt] use = "signed"}. It reads tags from the local git cache only and asks
     * {@code assets} for the jars; it never resolves.
     */
    public Optional<Prebuilts> prebuilts(Lockfile lock, ReleaseAssets assets, Consumer<String> warnings) {
        if (!manifest().usesSignedPrebuilts()) {
            return Optional.empty();
        }
        trust();
        TrustPolicy rules = policy;
        if (rules.mode() == TrustMode.OFF) {
            warnings.accept("prebuilt: [prebuilt] use = \"signed\" needs a trust policy, and the trust mode is off; every package"
                    + " is compiled from source (docs/prebuilt.md)");
            return Optional.empty();
        }
        PackageSource local = source.offline().orElse(source);
        return Optional.of(new Prebuilts(lock, e -> rules.rule(e.path()).filter(r -> !r.unsigned())
                .flatMap(r -> local.signedTag(e.ref(), e.tag(), e.commit(), r.signers(), Prebuilt.MARKER)),
                e -> rules.rule(e.path()).filter(r -> !r.unsigned() && r.trusts(e.signer())).isPresent(), assets, warnings));
    }

    /**
     * Says once, when a lock is written, which recorded prebuilt jars this build list cannot use
     * (ADR-0027 rule 3): builds then compile those packages without a word.
     */
    private void notePrebuilts(Resolution res, Map<String, Materialized> sources, Lockfile lock) {
        if (lock.entries().stream().allMatch(e -> e.prebuilt().isEmpty())) {
            return;
        }
        Map<String, Output> plan = new OutputCache(dir, w -> {}).plan(res, sources);
        for (LockEntry e : lock.entries()) {
            Output o = plan.get(e.path());
            if (o == null || e.prebuilt().isEmpty()) {
                continue;
            }
            Prebuilt.ineligible(Prebuilt.Statement.of(e).orElseThrow(), o, plan).ifPresent(why -> notes.accept("prebuilt: "
                    + e.path() + " " + e.version() + " is compiled from source in this build: its prebuilt jar does not fit (" + why
                    + ") (docs/prebuilt.md#what-qualifies)"));
        }
    }

    /**
     * The prebuilt statement to record for {@code p} (ADR-0027 rules 1 and 5): with the root's
     * opt-in, a tag verified as signed by {@code signer} whose message states exactly one prebuilt
     * jar for this package and version. The tag is verified again here, since a signature record
     * does not cover the message. Empty otherwise.
     */
    private String prebuiltStatement(PackageSource from, ResolvedPackage p, String signer) {
        if (signer.isEmpty() || p.tag() == null || p.tag().isEmpty() || !manifest().usesSignedPrebuilts() || policy == null) {
            return "";
        }
        Optional<TrustPolicy.Rule> rule = policy.rule(p.path()).filter(r -> !r.unsigned());
        if (rule.isEmpty()) {
            return "";
        }
        Optional<SignedTag> tag = from.signedTag(p.ref(), p.tag(), p.commit(), rule.get().signers(), Prebuilt.MARKER);
        if (tag.isEmpty() || !tag.get().signer().equals(signer)) {
            return "";
        }
        List<Prebuilt.Statement> stated;
        try {
            stated = Prebuilt.statements(tag.get().message());
        } catch (IngotException e) {
            Parallel.warn(warnings, "prebuilt: tag " + p.tag() + " of " + p.path() + " has " + e.getMessage() + "; no prebuilt jar is"
                    + " recorded for it (docs/prebuilt.md)");
            return "";
        }
        if (stated.isEmpty()) {
            return "";
        }
        List<Prebuilt.Statement> mine = stated.stream().filter(st -> st.path().equals(p.path()) && st.version().equals(p.version()))
                .toList();
        if (mine.size() == 1) {
            return mine.get(0).lockValue();
        }
        Parallel.warn(warnings, "prebuilt: tag " + p.tag() + " of " + p.path() + " states " + (mine.isEmpty() ? "a prebuilt jar for "
                + stated.get(0).path() + " " + stated.get(0).version() : "more than one prebuilt jar") + "; none is recorded"
                + " for " + p.path() + " " + p.version() + " (docs/prebuilt.md)");
        return "";
    }

    /**
     * The members of the workspace this directory is the root of, in {@code [workspace]} order;
     * empty when the manifest has no {@code [workspace]} table (ADR-0016). A member's manifest
     * may not have a {@code [workspace]} of its own: nested workspaces are not supported.
     */
    public List<Member> members() {
        if (members == null) {
            members = members(manifest(), dir);
        }
        return members;
    }

    /**
     * The workspace that {@code dir} is a member of (ADR-0016, amended by ING-45).
     *
     * @param root the workspace root directory
     * @param subdir the member's subdirectory, as {@code [workspace] members} lists it
     */
    public record Enclosing(Path root, String subdir) {}

    /**
     * The workspace whose member {@code dir} is: the nearest ancestor of {@code dir} with an
     * {@code ingot.toml} that has {@code [workspace]}, when its {@code members} list {@code dir}.
     * Empty when {@code dir} has no {@code ingot.toml}, when that nearest workspace does not list
     * it, or when there is none. Ancestors whose manifest has no {@code [workspace]}, or cannot be
     * read, are passed over. Reads manifests only; no git, no network.
     *
     * <p>The search stays inside the git repository that holds {@code dir}: it stops at the
     * nearest directory with a {@code .git} entry, and finds nothing when there is none, so a
     * manifest planted above a checkout (in {@code /tmp}, a shared home) never claims it. A
     * workspace root, or its {@code ingot.toml}, that another user owns or anyone may write is
     * not used either (ING-45, docs/security.md#workspace-discovery).
     */
    public static Optional<Enclosing> enclosing(Path dir) {
        Path start = dir.toAbsolutePath().normalize();
        if (!Files.isRegularFile(start.resolve(ManifestParser.FILE_NAME), LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        Path repository = null;
        for (Path a = start; a != null; a = a.getParent()) {
            if (Files.exists(a.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) {
                repository = a;
                break;
            }
        }
        if (repository == null || repository.equals(start)) {
            return Optional.empty();
        }
        for (Path a = start.getParent(); a != null && a.startsWith(repository); a = a.getParent()) {
            if (!Files.isRegularFile(a.resolve(ManifestParser.FILE_NAME), LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            if (!ownTrusted(a) || !ownTrusted(a.resolve(ManifestParser.FILE_NAME))) {
                return Optional.empty();
            }
            Optional<br.com.febasi.ingot.manifest.WorkspaceInfo> ws;
            try {
                ws = ManifestParser.read(a).workspaceInfo();
            } catch (IngotException e) {
                continue;
            }
            if (ws.isPresent()) {
                String subdir = a.relativize(start).toString().replace('\\', '/');
                return ws.get().members().contains(subdir) ? Optional.of(new Enclosing(a, subdir)) : Optional.empty();
            }
        }
        return Optional.empty();
    }

    /**
     * Whether {@code p} belongs to the user running Ingot and is not writable by everyone, where
     * the file system says: POSIX modes, or on Windows its owner and ACL ({@link OwnerOnly#aclProblem});
     * elsewhere, true.
     */
    private static boolean ownTrusted(Path p) {
        try {
            java.nio.file.attribute.PosixFileAttributes a = Files.readAttributes(p,
                    java.nio.file.attribute.PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return a.owner().getName().equals(System.getProperty("user.name"))
                    && !a.permissions().contains(java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE);
        } catch (UnsupportedOperationException e) {
            return OwnerOnly.aclProblem(p, false) == null;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * The members of the workspace whose root manifest is {@code root}, read from {@code dir};
     * empty without a {@code [workspace]} table. For tools that hold the root manifest
     * themselves, such as an editor buffer.
     */
    public static List<Member> members(Manifest root, Path dir) {
        List<Member> out = new ArrayList<>();
        root.workspaceInfo().ifPresent(w -> {
            for (String subdir : w.members()) {
                Path memberDir = dir.resolve(subdir).normalize();
                try {
                    // A member is a directory of the checkout, never a link out of it (ING-45).
                    SafeTree.requireNoLinks(dir, subdir, "the workspace in " + dir);
                } catch (IOException e) {
                    throw new IngotException("cannot read workspace member " + subdir + " of " + dir + ": " + e.getMessage(), e);
                }
                if (!Files.isDirectory(memberDir, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IngotException("workspace member " + subdir + " is not a directory of " + dir);
                }
                Manifest m = ManifestParser.read(memberDir);
                if (m.workspace() != null) {
                    throw new IngotException(subdir + "/" + ManifestParser.FILE_NAME + " has a [workspace] table, but it is a"
                            + " member of the workspace in " + dir + "; nested workspaces are not supported");
                }
                out.add(new Member(w.memberPath(subdir), subdir, memberDir, m));
            }
        });
        return List.copyOf(out);
    }

    /**
     * What resolution starts from: the manifest itself, or for a workspace the root manifest with
     * the dependencies and dev-dependencies of every member added, except the ones on members,
     * which the workspace builds (ADR-0016). Members are resolved together into one build list
     * and one {@code ingot.lock} at the workspace root.
     */
    public Manifest resolutionRoot() {
        if (combined == null) {
            combined = resolutionRoot(manifest(), members());
        }
        return combined;
    }

    /** {@link #resolutionRoot()} of the root manifest {@code root} and its {@code members}. */
    public static Manifest resolutionRoot(Manifest root, List<Member> members) {
        if (members.isEmpty()) {
            return root;
        }
        Set<String> local = memberPaths(members);
        List<br.com.febasi.ingot.manifest.Dependency> deps = new ArrayList<>(root.dependencies());
        List<br.com.febasi.ingot.manifest.Dependency> dev = new ArrayList<>(root.devDependencies());
        for (Member m : members) {
            m.manifest().dependencies().stream().filter(d -> !(d instanceof GitDependency g && local.contains(g.path())))
                    .forEach(deps::add);
            m.manifest().devDependencies().stream().filter(d -> !(d instanceof GitDependency g && local.contains(g.path())))
                    .forEach(dev::add);
        }
        sameRevision(deps, dev);
        // The root keeps its [maven-repositories]: the standalone Maven resolution reads them from here.
        return new Manifest(root.source(), root.pkg(), deps, dev, root.workspace(), root.mavenRepositories(), BuildInfo.EMPTY,
                Map.of(), root.trust(), root.prebuilt());
    }

    /** The package paths of the members. */
    private Set<String> memberPaths() {
        return memberPaths(members());
    }

    /** The package paths of {@code members}. */
    public static Set<String> memberPaths(List<Member> members) {
        Set<String> out = new TreeSet<>();
        members.forEach(m -> out.add(m.path()));
        return out;
    }


    /** Two manifests of one workspace may not pin one package to two commits. */
    private static void sameRevision(List<br.com.febasi.ingot.manifest.Dependency> deps, List<br.com.febasi.ingot.manifest.Dependency> dev) {
        Map<String, String> pinned = new LinkedHashMap<>();
        List<br.com.febasi.ingot.manifest.Dependency> all = new ArrayList<>(deps);
        all.addAll(dev);
        for (br.com.febasi.ingot.manifest.Dependency d : all) {
            if (d instanceof GitDependency g && g.requirement() instanceof Requirement.Revision r) {
                String other = pinned.putIfAbsent(g.path(), r.commit());
                if (other != null && !other.equals(r.commit())) {
                    throw new IngotException("the workspace pins " + g.path() + " to two commits, " + other + " and " + r.commit()
                            + "; pin it to one");
                }
            }
        }
    }

    /**
     * Resolves without touching the lock or materializing sources. It always asks the git
     * hosts, like {@code --refresh}: no package, revision pins included, is answered by a
     * vendored tree.
     */
    public Resolution resolve() {
        return new Resolver(commandSource(lockfile(), false, true), parallel).resolveWithLock(resolutionRoot(), memberPaths())
                .resolution();
    }

    /**
     * The build list exactly as {@code ingot.lock} records it, with each package's manifest read
     * at its locked commit, for reports about the lock (ING-49: {@code ingot sbom},
     * {@code ingot licenses}). Without {@code refresh} no git host is contacted: the lock must be
     * up to date with the manifest and the cache must hold every locked commit, as on the
     * {@linkplain #lock fast path}, otherwise the command fails and says what to run. With
     * {@code refresh} it is {@code ingot lock --locked --refresh}, which reads the hosts and
     * writes nothing.
     */
    @SuppressWarnings("try") // only closed: no unnamed variable on Java 17 (ADR-0031)
    public Resolution lockedResolution(boolean refresh) {
        Optional<Lockfile> lock = lockfile();
        if (lock.isEmpty()) {
            throw new IngotException("there is no " + Lockfile.FILE_NAME + " in " + dir + "; run `ingot lock` first");
        }
        if (refresh) {
            return lock(true, false, true).resolution();
        }
        if (lock.get().inputs().isEmpty() || !lock.get().inputs().equals(Lockfile.inputs(resolutionRoot(), lock.get().entries()))) {
            throw new IngotException(Lockfile.FILE_NAME + " is out of date with " + ManifestParser.FILE_NAME
                    + "; run `ingot lock` and commit the result");
        }
        try (PackageSource.Session session = this.source.session()) {
            Optional<PackageSource> cache = answeredByCache(lock.get(), sourceFor(lock, false));
            if (cache.isEmpty()) {
                throw new IngotException("the cache does not hold every commit of " + Lockfile.FILE_NAME
                        + "; run `ingot fetch`, or pass --refresh to read the git hosts");
            }
            return fromLock(lock.get(), cache.get(), false).resolution();
        }
    }

    /** Same as {@link #lock(boolean, boolean, boolean)} with the fast path allowed. */
    public LockResult lock(boolean locked, boolean write) {
        return lock(locked, write, false);
    }

    /**
     * Resolves, materializes and hashes every package, and checks the existing lock.
     *
     * <p>When the lock's inputs digest matches the manifest and the cache holds every locked
     * commit, the lock already answers: the build list is read from it, every tree is still
     * materialized from the cache and checked against its locked hash, and no git host is
     * contacted (docs/lockfile.md, "The fast path"). Otherwise resolution runs, and each
     * package the existing lock still settles is answered from the cache without reading its
     * host (docs/lockfile.md, "Settled packages"); every other package is read from its host
     * and every rule of ADR-0004 applies to it. With {@code refresh}, every package is read
     * from its host.
     *
     * @param locked fail instead of changing the lock ({@code --locked})
     * @param write write {@code ingot.lock} when it changed
     * @param refresh always ask the git hosts ({@code --refresh})
     */
    public LockResult lock(boolean locked, boolean write, boolean refresh) {
        return lock(locked, write, refresh, true);
    }

    /**
     * {@link #lock(boolean, boolean, boolean)}; with {@code bundles}, a vendored tree that
     * matches the existing lock serves its packages (with {@code locked} it must match).
     *
     * <p>With {@code refresh} a bundle never serves a package: every tree is read from git and
     * compared with its locked hash, and the bundle is still checked against the lock. So the
     * chain host, lock, bundle is verified end to end, and a lock hash forged together with a
     * matching bundle fails (docs/bundle.md, threat model).
     */
    @SuppressWarnings("try") // only closed: no unnamed variable on Java 17 (ADR-0031)
    private LockResult lock(boolean locked, boolean write, boolean refresh, boolean bundles) {
        // One session for resolution and materialization: each mirror is read by one process (ING-56).
        try (PackageSource.Session session = this.source.session()) {
            return lockInSession(locked, write, refresh, bundles);
        }
    }

    private LockResult lockInSession(boolean locked, boolean write, boolean refresh, boolean bundles) {
        Optional<Lockfile> existing = lockfile();
        if (locked && existing.isEmpty()) {
            throw new IngotException("there is no " + Lockfile.FILE_NAME + " in " + dir + "; run `ingot lock` first");
        }
        if (!acceptedSigners.isEmpty() && (!refresh || locked)) {
            throw new IngotException("--accept-signer needs --refresh and cannot be combined with --locked: a change of signer is"
                    + " accepted only after the hosts were read again (docs/trust.md#signer-changes)");
        }
        PackageSource source = bundles ? commandSource(existing, locked, refresh) : this.source;
        TagTrust trust = trust();
        register();
        if (!refresh && existing.isPresent()) {
            Optional<PackageSource> cache = answeredByCache(existing.get(), source);
            if (cache.isPresent()) {
                return fromLock(existing.get(), cache.get(), true);
            }
        }

        Map<String, Resolver.Locked> settles = refresh ? Map.of() : existing.map(Workspace::settles).orElse(Map.of());
        Resolver.Outcome outcome = new Resolver(source, parallel, settles).resolveWithLock(resolutionRoot(), memberPaths());
        Resolution res = outcome.resolution();
        existing.ifPresent(lock -> checkTags(res, lock));
        // A settled package is read from the cache, so materializing it must not ask its host either.
        PackageSource cache = outcome.settled().isEmpty() ? source : source.offline().orElse(source);

        Map<String, Materialized> sources = new LinkedHashMap<>();
        List<LockEntry> entries = new ArrayList<>();
        List<ResolvedPackage> packages = res.packages();
        try (Batch<Signed> batch = parallel.start(packages, p -> p.ref().url(), p -> {
            Optional<LockEntry> same = existing.flatMap(l -> l.find(p.path())).filter(e -> sameTree(e, p));
            PackageSource from = outcome.settled().contains(p.path()) ? cache : source;
            Materialized tree = same.flatMap(e -> source.verifiedTree(p.ref(), p.version(), p.commit(), e.hash()))
                    .map(VerifiedTree::tree)
                    .orElseGet(() -> from.materialize(p.ref(), p.version(), p.commit()));
            // A package read from its host is verified again: its tag may have been signed anew. A settled one
            // is answered from the cache, where the record of its locked signer spares the check.
            Optional<LockEntry> settled = from == cache && cache != source
                    ? same.filter(e -> e.tag().equals(p.tag() == null ? "" : p.tag())) : Optional.empty();
            String signer = signer(trust, from, source, p, settled.map(LockEntry::signer).orElse(""),
                    settled.map(LockEntry::bound).orElse(false));
            return new Signed(tree, signer, prebuiltStatement(from, p, signer));
        })) {
            for (int i = 0; i < packages.size(); i++) {
                ResolvedPackage p = packages.get(i);
                Signed signed = batch.get(i);
                Materialized m = signed.tree();
                existing.flatMap(l -> l.find(p.path())).ifPresent(e -> {
                    if (sameTree(e, p) && !e.hash().equals(m.hash())) {
                        throw mismatch(p.path(), p.commit(), e.hash(), m.hash());
                    }
                });
                sources.put(p.path(), m);
                entries.add(new LockEntry(p.path(), p.version(), p.ref().url(), p.ref().subdir(), p.tag() == null ? "" : p.tag(),
                        p.commit(), m.hash(), p.dependencies(), signed.signer(),
                        !signed.signer().isEmpty() && trust.bound(p.path()) ? LockEntry.BOUND : "", signed.prebuilt()));
            }
        }
        if (!locked) {
            // With --locked a changed signer is a changed entry, and fails as an out-of-date lock below.
            trust.checkChanges(existing.map(Lockfile::entries).orElse(List.of()), entries, acceptedSigners, refresh);
        }
        // The Maven section belongs to ingot-maven-resolver (ING-34); it is kept as it is. The
        // processor section (ADR-0020) is written by the builds that resolve processor paths; only
        // the entries of packages that left the build list or no longer declare processors go.
        Set<String> processing = new HashSet<>();
        packages.stream().filter(p -> !p.manifest().build().processors().isEmpty()).forEach(p -> processing.add(p.path()));
        if (!manifest().build().processors().isEmpty()) {
            processing.add(Processors.ROOT);
        }
        members().stream().filter(m -> !m.manifest().build().processors().isEmpty()).forEach(m -> processing.add(m.path()));
        List<ProcessorLockEntry> pinned = existing.map(Lockfile::processors).orElse(List.of()).stream()
                .filter(e -> processing.contains(e.pkg())).toList();
        // Whole packages go with their records; the entries and records that stay are unchanged,
        // so a hand edit of them still fails their digest.
        List<ProcessorPath> paths = existing.map(Lockfile::processorPaths).orElse(List.of()).stream()
                .filter(r -> processing.contains(r.pkg())).toList();
        // ING-74: the class paths a bridge recorded are kept for the packages still in the build list.
        Set<String> listed = new HashSet<>();
        packages.forEach(p -> listed.add(p.path()));
        List<ClasspathLockEntry> classpaths = existing.map(Lockfile::classpaths).orElse(List.of()).stream()
                .filter(e -> listed.contains(e.pkg())).toList();
        Lockfile next = new Lockfile(entries, "", existing.map(Lockfile::maven).orElse(null), pinned, paths, classpaths)
                .withInputs(resolutionRoot());
        if (locked) {
            // --locked guards the build list. A lock that only lacks the current inputs digest
            // (written by Ingot 0.2.0, or before a manifest edit that left the build list as
            // it was) is still correct; it just cannot take the fast path until `ingot lock`.
            if (!existing.get().entries().equals(next.entries())) {
                throw new IngotException(Lockfile.FILE_NAME + " is out of date: " + difference(existing.get(), next)
                        + ". Run `ingot lock` and commit the result.");
            }
            return new LockResult(res, next, sources, false, false);
        }
        boolean changed = existing.map(l -> !l.equals(next)).orElse(true);
        if (write && changed) {
            writeLock(next);
            notePrebuilts(res, sources, next);
        }
        return new LockResult(res, next, sources, changed, false);
    }

    /** Same as {@link #fetch(boolean)} with the cache allowed to answer. */
    public List<Materialized> fetch() {
        return fetch(false);
    }

    /**
     * Materializes every locked package and verifies its content hash, without resolving.
     * A locked commit already in the cache is read from it without contacting its host,
     * unless {@code refresh} is set; fetch never resolves, so it does not need the inputs
     * digest to trust the lock. Without {@code refresh}, a tree with a verification record for
     * its locked hash is not hashed again (docs/lockfile.md, "Verify once").
     */
    public List<Materialized> fetch(boolean refresh) {
        return fetch(refresh, true);
    }

    /** {@link #fetch(boolean)}; without {@code bundles} no vendored or imported tree is read, as export needs. */
    @SuppressWarnings("try") // only closed: no unnamed variable on Java 17 (ADR-0031)
    private List<Materialized> fetch(boolean refresh, boolean bundles) {
        try (PackageSource.Session session = this.source.session()) {
            return fetchInSession(refresh, bundles);
        }
    }

    private List<Materialized> fetchInSession(boolean refresh, boolean bundles) {
        Lockfile lock = lockfile().orElseThrow(() -> new IngotException(
                "there is no " + Lockfile.FILE_NAME + " in " + dir + "; run `ingot lock` first"));
        PackageSource source = bundles ? commandSource(Optional.of(lock), true, refresh) : this.source;
        Optional<PackageSource> offline = refresh ? Optional.empty() : source.offline();
        register();
        List<Materialized> out = new ArrayList<>();
        TagTrust trust = trust();
        try (Batch<Materialized> batch = parallel.start(lock.entries(), LockEntry::source, e -> {
            PackageRef ref = e.ref();
            Optional<VerifiedTree> known = refresh ? Optional.empty() : recorded(source, e);
            PackageSource from = known.isPresent() ? null
                    : offline.isPresent() && source.cached(ref, e.commit()) ? offline.get() : source;
            Materialized tree = known.isPresent() ? known.get().tree() : verified(from, e);
            if (!trust.off()) {
                // A tree answered by its record is checked from the cache, never the network.
                trust.enforce(from != null ? from : offline.orElse(source), e);
            }
            return tree;
        })) {
            for (int i = 0; i < batch.size(); i++) {
                out.add(batch.get(i));
            }
        }
        return out;
    }

    /** Same as {@link #model(boolean, boolean)} with the fast path allowed. */
    public Map<String, Object> model(boolean fetch) {
        return model(fetch, false);
    }

    /**
     * Builds {@code ingot.model/1}. With {@code fetch}, sources are materialized and the lock,
     * when present, must be up to date; without it, directories are {@code null} and hashes
     * come from matching lock entries. Either way the fast path of {@link #lock} applies
     * unless {@code refresh} is set.
     */
    @SuppressWarnings("try") // only closed: no unnamed variable on Java 17 (ADR-0031)
    public Map<String, Object> model(boolean fetch, boolean refresh) {
        try (PackageSource.Session session = this.source.session()) {
            return modelInSession(fetch, refresh);
        }
    }

    private Map<String, Object> modelInSession(boolean fetch, boolean refresh) {
        if (!fetch && !refresh) {
            Optional<Lockfile> lock = lockfile();
            Optional<PackageSource> cache = lock.flatMap(l -> answeredByCache(l, sourceFor(lock, false)));
            if (cache.isPresent()) {
                LockResult r = fromLock(lock.get(), cache.get(), false);
                Map<String, String> hashes = new LinkedHashMap<>();
                lock.get().entries().forEach(e -> hashes.put(e.path(), e.hash()));
                return model(r.resolution(), hashes, Map.of());
            }
        }
        if (fetch) {
            LockResult r = lock(lockfile().isPresent(), false, refresh);
            Map<String, String> hashes = new LinkedHashMap<>();
            Map<String, Path> dirs = new LinkedHashMap<>();
            r.sources().forEach((path, m) -> {
                hashes.put(path, m.hash());
                dirs.put(path, m.directory());
            });
            return model(r.resolution(), hashes, dirs);
        }
        Resolution res = resolve();
        Map<String, String> hashes = new LinkedHashMap<>();
        lockfile().ifPresent(lock -> {
            for (ResolvedPackage p : res.packages()) {
                lock.find(p.path()).filter(e -> e.commit().equals(p.commit())).ifPresent(e -> hashes.put(p.path(), e.hash()));
            }
        });
        return model(res, hashes, Map.of());
    }

    /** The model of {@code res}, with the root manifest as written and the members of a workspace. */
    private Map<String, Object> model(Resolution res, Map<String, String> hashes, Map<String, Path> dirs) {
        List<ModelBuilder.Member> local = members().stream()
                .map(m -> new ModelBuilder.Member(m.path(), m.subdir(), m.directory(), m.manifest())).toList();
        return ModelBuilder.build(dir, res, hashes, dirs, manifest(), local);
    }

    /**
     * The offline view of the source when {@code lock} can answer for the current manifest
     * on its own: its inputs digest matches (so it was written by Ingot for exactly these
     * root requirements and has not been edited since) and every locked commit is cached,
     * either as a recorded verified tree or as a commit in the mirror.
     */
    private Optional<PackageSource> answeredByCache(Lockfile lock, PackageSource source) {
        if (lock.inputs().isEmpty() || !lock.inputs().equals(Lockfile.inputs(resolutionRoot(), lock.entries()))) {
            return Optional.empty();
        }
        Optional<PackageSource> offline = source.offline();
        if (offline.isEmpty()) {
            return Optional.empty();
        }
        try (Batch<Boolean> batch = parallel.start(lock.entries(), LockEntry::source,
                e -> recorded(source, e).isPresent() || source.cached(e.ref(), e.commit()))) {
            for (int i = 0; i < batch.size(); i++) {
                if (!batch.get(i)) {
                    return Optional.empty();
                }
            }
        }
        return offline;
    }

    /**
     * The build list recorded in {@code lock}, read through the offline {@code cache}. With
     * {@code materialize}, every tree is materialized and checked against its locked hash,
     * and each manifest is read from the verified tree; without it, manifests are read
     * from the cache at their locked commits. A tree with a verification record for its locked
     * hash is taken from the record, with its manifest, and no file of it is read.
     */
    private LockResult fromLock(Lockfile lock, PackageSource cache, boolean materialize) {
        Map<String, Materialized> sources = new LinkedHashMap<>();
        List<ResolvedPackage> packages = new ArrayList<>();
        TagTrust trust = trust();
        try (Batch<VerifiedTree> batch = parallel.start(lock.entries(), LockEntry::source, e -> {
            // The recorded signer is enforced from the cache, without the network (ADR-0022).
            trust.enforce(cache, e);
            Optional<VerifiedTree> known = recorded(cache, e);
            if (known.isPresent()) {
                return known.get();
            }
            if (materialize) {
                Materialized tree = verified(cache, e);
                return new VerifiedTree(tree, manifestIn(tree.directory(), e));
            }
            // Only the manifest is needed; the tree stays unread.
            return new VerifiedTree(null, cache.manifest(e.ref(), e.commit()));
        })) {
            for (int i = 0; i < batch.size(); i++) {
                LockEntry e = lock.entries().get(i);
                VerifiedTree t = batch.get(i);
                if (materialize) {
                    sources.put(e.path(), t.tree());
                }
                packages.add(new ResolvedPackage(e.ref(), e.version(), e.tag().isEmpty() ? null : e.tag(),
                        e.commit(), t.manifest(), e.dependencies()));
            }
        }
        return new LockResult(new Resolution(resolutionRoot(), packages), lock, sources, false, true);
    }

    private static Manifest manifestIn(Path tree, LockEntry e) {
        Path file = tree.resolve(ManifestParser.FILE_NAME);
        String label = e.path() + "@" + e.commit().substring(0, Math.min(12, e.commit().length())) + "/" + ManifestParser.FILE_NAME;
        try {
            return ManifestParser.parse(label, Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new IngotException("cannot read " + file + ": " + ex.getMessage(), ex);
        }
    }

    /**
     * {@link #sourceFor}, except with {@code refresh}: then the hosts answer, never the bundle,
     * and the bundle is only checked against the lock, so each locked hash is compared with the
     * tree git serves.
     */
    private PackageSource commandSource(Optional<Lockfile> lock, boolean strict, boolean refresh) {
        if (refresh) {
            bundleFor(lock, strict, false).ifPresent(b -> b.verify(lock.orElseThrow()));
            return source;
        }
        return sourceFor(lock, strict);
    }

    /**
     * The source for a command that reads {@code lock}: the git source, or a {@link BundleSource}
     * over it when the project has a vendored tree or an imported bundle that copies the lock.
     * A bundle with a broken layout or record always fails. One written for another lock fails with
     * {@code strict} and is otherwise ignored with a warning, so {@code ingot lock} can still
     * move the lock forward before {@code ingot vendor} runs again.
     */
    private PackageSource sourceFor(Optional<Lockfile> lock, boolean strict) {
        return bundleFor(lock, strict, true).<PackageSource>map(b -> new BundleSource(b, source)).orElse(source);
    }

    /**
     * The vendored tree or the imported bundle when one exists, the manifest opts in to its
     * transport, and it copies {@code lock}; see {@link #sourceFor}. A bundle directory
     * without the opt-in is an error, so a pull request cannot switch a project to it without
     * a visible manifest change. With {@code expected}, an opt-in whose directory is missing
     * fails with {@code strict} and warns otherwise; refresh reads git and does not need it.
     */
    private Optional<Bundle> bundleFor(Optional<Lockfile> lock, boolean strict, boolean expected) {
        boolean vendored = Files.exists(dir.resolve(VENDOR_DIRECTORY), LinkOption.NOFOLLOW_LINKS);
        boolean imported = Files.exists(dir.resolve(IMPORT_DIRECTORY), LinkOption.NOFOLLOW_LINKS);
        if (!vendored && !imported) {
            String transport = expected ? manifest().pkg().transport() : PackageInfo.GIT;
            if (transport.equals(PackageInfo.VENDOR)) {
                missing(PackageInfo.VENDOR, VENDOR_DIRECTORY, "Run `ingot vendor` and commit the result", strict);
            } else if (transport.equals(PackageInfo.IMPORT)) {
                missing(PackageInfo.IMPORT, IMPORT_DIRECTORY, "Run `ingot fetch --import <dir>` with a bundle exported for this lock",
                        strict);
            }
            return Optional.empty();
        }
        if (vendored && imported) {
            throw new IngotException(dir + " has both " + VENDOR_DIRECTORY + " and " + IMPORT_DIRECTORY
                    + "; a project uses one transport. Delete " + IMPORT_DIRECTORY + " or stop vendoring.");
        }
        String label = vendored ? VENDOR_DIRECTORY : IMPORT_DIRECTORY;
        Path path = inProject(label);
        optedIn(vendored ? PackageInfo.VENDOR : PackageInfo.IMPORT, label);
        if (imported) {
            ImportRecords.check(source, dir, path);
        }
        Bundle bundle = Bundle.open(path, label);
        Optional<String> reason = lock.isEmpty() ? Optional.of("there is no " + Lockfile.FILE_NAME) : bundle.mismatch(lock.get());
        if (reason.isEmpty()) {
            return Optional.of(bundle);
        }
        String message = label + " does not match " + Lockfile.FILE_NAME + ": " + reason.get() + ". " + (vendored
                ? "Run `ingot vendor` and commit the result."
                : "Run `ingot fetch --import` with a bundle exported for this lock, or delete " + IMPORT_DIRECTORY + ".");
        if (strict) {
            throw new IngotException(message);
        }
        warnings.accept(message + " Until then it is not used.");
        return Optional.empty();
    }

    /**
     * The manifest opts in to a bundle transport but its directory does not exist. Builds would
     * silently read git instead, so it fails with {@code strict} and warns otherwise.
     */
    private void missing(String transport, String directory, String hint, boolean strict) {
        String message = ManifestParser.FILE_NAME + " says transport = \"" + transport + "\" but " + directory
                + " does not exist. " + hint + ", or remove the transport line.";
        if (strict) {
            throw new IngotException(message);
        }
        warnings.accept(message + " Until then the packages come from git.");
    }

    /** Fails unless the root manifest sets {@code transport = "<transport>"} under {@code [package]}. */
    private void optedIn(String transport, String directory) {
        if (!manifest().pkg().transport().equals(transport)) {
            throw new IngotException(directory + " exists but " + ManifestParser.FILE_NAME + " does not opt in to it: add transport = \""
                    + transport + "\" under [package] to use it, or delete " + directory + ".");
        }
    }

    /**
     * {@code dir/relative}, after checking that every component of it that exists, from the
     * project directory down, is a real directory and not a symbolic link. Ingot writes,
     * moves and deletes bundles there, so a link must never take those operations outside the
     * project.
     */
    private Path inProject(String relative) {
        Path p = dir;
        for (String segment : relative.split("/")) {
            p = p.resolve(segment);
            BasicFileAttributes a;
            try {
                a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException e) {
                break;
            } catch (IOException e) {
                throw new IngotException("cannot read " + p + ": " + e.getMessage(), e);
            }
            String name = dir.relativize(p).toString().replace('\\', '/');
            if (a.isSymbolicLink()) {
                throw new IngotException(name + " is a symbolic link; Ingot keeps " + relative
                        + " inside the project and does not follow links there");
            }
            if (!a.isDirectory()) {
                throw new IngotException(name + " is not a directory");
            }
        }
        return dir.resolve(relative);
    }

    /**
     * Locks as {@code ingot lock} does, without reading the current vendored tree, and copies
     * every locked package into {@value #VENDOR_DIRECTORY} with its provenance record
     * (docs/vendor.md). A vendored tree that already verifies against the lock is left as it
     * is, so running the command twice changes nothing.
     *
     * @param tool the Ingot writing the record, for example {@code ingot 0.6.0}
     */
    public VendorResult vendor(String tool) {
        if (!manifest().pkg().transport().equals(PackageInfo.VENDOR)) {
            throw new IngotException("vendoring is an explicit choice: add transport = \"vendor\" under [package] in "
                    + ManifestParser.FILE_NAME + " first, so the change shows in review (docs/vendor.md)");
        }
        Path target = inProject(VENDOR_DIRECTORY);
        Path scratch = inProject(SCRATCH_DIRECTORY);
        LockResult r = lock(false, true, false, false);
        int count = r.lockfile().entries().size();
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Bundle.open(target, VENDOR_DIRECTORY).verify(r.lockfile());
                return new VendorResult(r, target, count, false);
            } catch (IngotException stale) {
                // Out of date or edited: written again below from the verified sources.
            }
        }
        Map<String, Path> trees = new LinkedHashMap<>();
        r.sources().forEach((path, m) -> trees.put(path, m.directory()));
        Bundle.write(target, scratch, VENDOR_DIRECTORY, Provenance.VENDOR, tool, r.lockfile(), trees);
        return new VendorResult(r, target, count, true);
    }

    /**
     * Checks {@value #VENDOR_DIRECTORY} against {@code ingot.lock} without contacting any host or
     * running git: every locked package and nothing else, every file as recorded
     * ({@code ingot vendor --verify}). Returns the verified trees by package path.
     */
    public Map<String, Materialized> verifyVendored() {
        Lockfile lock = lockfile().orElseThrow(() -> new IngotException(
                "there is no " + Lockfile.FILE_NAME + " in " + dir + "; run `ingot lock` first"));
        Path target = inProject(VENDOR_DIRECTORY);
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IngotException("there is no " + VENDOR_DIRECTORY + " in " + dir + "; run `ingot vendor` first");
        }
        optedIn(PackageInfo.VENDOR, VENDOR_DIRECTORY);
        return Bundle.open(target, VENDOR_DIRECTORY).verify(lock);
    }

    /**
     * Fetches and verifies every locked package, as {@link #fetch()} does, and writes them as a
     * bundle into {@code target}, which must not exist or be empty ({@code ingot fetch --export},
     * docs/trusted-export.md). It never resolves: it exports exactly what the lock pins. It
     * never reads a vendored tree or an imported bundle either: every tree comes from git (or
     * the verified cache) and is checked against its locked hash, so a worker on a branch that
     * vendors cannot pass on a forged tree. Returns the number of packages.
     *
     * @param tool the Ingot writing the record, for example {@code ingot 0.6.0}
     */
    public int export(Path target, String tool) {
        return export(target, tool, lock -> {}, false);
    }

    /**
     * {@link #export(Path, String)} of a lock that {@code guard} accepts: it receives the lock
     * before anything is written and before any git process starts, and throws to refuse it, as
     * an export policy does on a pre-merge worker ({@code ingot fetch --export --policy}, ADR-0034).
     */
    public int export(Path target, String tool, Consumer<Lockfile> guard, boolean hostTags) {
        Lockfile lock = lockfile().orElseThrow(() -> new IngotException(
                "there is no " + Lockfile.FILE_NAME + " in " + dir + "; run `ingot lock` first"));
        guard.accept(lock);
        Path dest = target.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(dest)) {
            throw new IngotException(dest + " is a symbolic link; export writes a new directory and does not follow links");
        }
        Path parent;
        try {
            // The real parent: temporary trees are created and renamed there, never through a link.
            parent = Files.createDirectories(dest.getParent()).toRealPath();
        } catch (IOException e) {
            throw new IngotException("cannot create " + dest.getParent() + ": " + e.getMessage(), e);
        }
        dest = parent.resolve(dest.getFileName().toString());
        if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(dest, LinkOption.NOFOLLOW_LINKS)) {
                throw new IngotException(dest + " is not a directory; export writes a new bundle");
            }
            try (Stream<Path> entries = Files.list(dest)) {
                if (entries.findAny().isPresent()) {
                    throw new IngotException(dest + " is not empty; export writes a new bundle into an empty or missing directory");
                }
            } catch (IOException e) {
                throw new IngotException("cannot read " + dest + ": " + e.getMessage(), e);
            }
        }
        if (hostTags) {
            checkHostTags(lock);
        }
        List<Materialized> trees = fetch(false, false);
        Map<String, Path> byPath = new LinkedHashMap<>();
        for (int i = 0; i < trees.size(); i++) {
            byPath.put(lock.entries().get(i).path(), trees.get(i).directory());
        }
        Bundle.write(dest, parent, target.toString(), Provenance.EXPORT, tool, lock, byPath);
        return lock.entries().size();
    }

    /**
     * Reads the tags of every tagged entry from its host, without fetching any tree, and fails
     * unless each locked tag names the locked commit there (ADR-0034, rule {@code tag}): a lock
     * the worker did not write cannot pass off another commit of an allowed repository as a
     * release, which the content hash alone would accept.
     */
    @SuppressWarnings("try") // only closed: no unnamed variable on Java 17 (ADR-0031)
    private void checkHostTags(Lockfile lock) {
        List<String> problems = new ArrayList<>();
        try (PackageSource.Session session = this.source.session();
                Batch<String> batch = parallel.start(lock.entries(), LockEntry::source, e -> {
                    if (e.tag().isEmpty()) {
                        return "";
                    }
                    Optional<TaggedVersion> tag = source.hostVersions(e.ref()).stream().filter(t -> t.tag().equals(e.tag())).findFirst();
                    if (tag.isEmpty()) {
                        return e.path() + ": rule tag: its host has no tag " + e.tag();
                    }
                    if (!tag.get().version().toString().equals(e.version())) {
                        // The lock parser refuses this already; kept so the export never relies on it alone.
                        return e.path() + ": rule tag: tag " + e.tag() + " is version " + tag.get().version() + ", not " + e.version();
                    }
                    return tag.get().commit().equals(e.commit()) ? ""
                            : e.path() + ": rule tag: tag " + e.tag() + " names commit " + tag.get().commit() + " on its host, "
                                    + Lockfile.FILE_NAME + " " + e.commit();
                })) {
            for (int i = 0; i < batch.size(); i++) {
                if (!batch.get(i).isEmpty()) {
                    problems.add(batch.get(i));
                }
            }
        }
        if (!problems.isEmpty()) {
            throw new IngotException("the export refuses " + Lockfile.FILE_NAME + ": a locked tag does not name the locked commit on its"
                    + " host; no tree was fetched (docs/trusted-export.md#the-export-policy):\n  " + String.join("\n  ", problems));
        }
    }

    /**
     * Checks the bundle at {@code from} against this project's {@code ingot.lock} and copies it
     * into {@value #IMPORT_DIRECTORY} ({@code ingot fetch --import}, docs/trusted-export.md).
     * It runs no git process and contacts no host. The bundle is untrusted: every package must
     * have its locked commit and content hash and every file its recorded SHA-256, and nothing
     * else may be in it. The copy is verified again before it replaces an earlier import, so a
     * bundle that changes while it is read is refused too. Returns the number of packages.
     */
    public int importBundle(Path from) {
        Lockfile lock = lockfile().orElseThrow(() -> new IngotException(
                "there is no " + Lockfile.FILE_NAME + " in " + dir + "; run `ingot lock` first"));
        if (Files.exists(dir.resolve(VENDOR_DIRECTORY), LinkOption.NOFOLLOW_LINKS)) {
            throw new IngotException(dir + " vendors its packages in " + VENDOR_DIRECTORY
                    + "; a project uses one transport, so it does not import bundles");
        }
        if (!manifest().pkg().transport().equals(PackageInfo.IMPORT)) {
            throw new IngotException("importing is an explicit choice: add transport = \"import\" under [package] in "
                    + ManifestParser.FILE_NAME + " first, so the change shows in review (docs/trusted-export.md)");
        }
        Path target = inProject(IMPORT_DIRECTORY);
        Path scratch = inProject(SCRATCH_DIRECTORY);
        Path source = from.toAbsolutePath().normalize();
        Bundle bundle = Bundle.open(source, source.toString());
        bundle.verify(lock);
        bundle.copyTo(target, scratch, IMPORT_DIRECTORY, lock);
        ImportRecords.write(this.source, dir, target);
        return lock.entries().size();
    }

    /**
     * The outcome of {@link #update}.
     *
     * @param from the requirement before, as written ({@code 1.4.0})
     * @param to the version now required
     * @param changed the manifest was rewritten; false when it already required {@code to}
     */
    public record UpdateResult(String path, String from, Version to, boolean changed, LockResult lock) {}

    /**
     * Compares every package of {@code ingot.lock} with the tags its host has now
     * ({@code ingot outdated}, docs/freshness.md). Each host is read once with
     * {@code git ls-remote}, in parallel within the per-host limit, and its listing is kept as
     * the freshness record; nothing else is written: not the lock, not the mirrors. A host
     * that cannot be read gives a report with its error instead of failing the others.
     * Reports are in lock order.
     */
    public List<Freshness.Report> outdated() {
        Lockfile lock = lockfile().orElseThrow(() -> new IngotException(
                "there is no " + Lockfile.FILE_NAME + " in " + dir + "; run `ingot lock` first"));
        Map<String, String> requirements = new LinkedHashMap<>();
        rootDependencies().forEach(d -> requirements.putIfAbsent(d.path(), d.requirement().toString()));
        List<Freshness.Report> out = new ArrayList<>();
        try (Batch<Freshness.Report> batch = parallel.start(lock.entries(), LockEntry::source,
                e -> report(e, requirements.get(e.path()), requirements.containsKey(e.path())))) {
            for (int i = 0; i < batch.size(); i++) {
                out.add(batch.get(i));
            }
        }
        return out;
    }

    /**
     * Resolves again, keeping every requirement read, to explain the build list
     * ({@code ingot why} and {@code ingot why-not}, docs/why.md). Without {@code refresh} it
     * reads the local mirrors only and never contacts a host: the tags each mirror holds are
     * the host's as last fetched, so the build list is the one {@code ingot lock} wrote unless
     * a manifest changed since or a host moved a tag ({@link Explanation#lock()} tells). With
     * {@code refresh} the hosts answer, as for {@code ingot resolve}. Nothing is written.
     */
    public Explanation explain(boolean refresh) {
        PackageSource from = refresh ? source : source.offline().orElseThrow(() -> new IngotException(
                "this source has no local cache to explain from; pass --refresh to read the git hosts"));
        Resolver.Trace trace;
        try {
            trace = new Resolver(from, parallel).trace(resolutionRoot(), memberPaths());
        } catch (IngotException e) {
            if (refresh) {
                throw e;
            }
            throw new IngotException("cannot explain from the local cache without the network: " + e.getMessage()
                    + "\nRun `ingot fetch` first, or pass --refresh to read the git hosts.", e);
        }
        List<Explanation.Member> local = members().stream()
                .map(m -> new Explanation.Member(m.path(), m.manifest().source(), m.manifest())).toList();
        return new Explanation(trace, dir, local, lockfile());
    }

    /**
     * What is known of the tag of {@code version} of {@code ref}: with {@code refresh}, the
     * host's tags now (the listing is kept as the freshness record); otherwise the freshness
     * record of the last host read, then the tags of the local mirror, and unknown when there is
     * neither. Never contacts a host without {@code refresh}.
     */
    public Explanation.Tag tag(PackageRef ref, Version version, boolean refresh) {
        String name = ref.tag(version);
        if (refresh) {
            boolean present = source.hostVersions(ref).stream().anyMatch(t -> t.tag().equals(name));
            return new Explanation.Tag(name, present ? Explanation.TagState.PRESENT : Explanation.TagState.ABSENT, "host", Instant.now());
        }
        Optional<FreshnessRecords.Entry> record = source.home().flatMap(home -> new FreshnessRecords(home).read(ref.url()));
        if (record.isPresent() && record.get().tag(name).isPresent()) {
            return new Explanation.Tag(name, Explanation.TagState.PRESENT, "freshness", record.get().read());
        }
        Optional<List<TaggedVersion>> mirror = source.cachedVersions(ref);
        if (mirror.isPresent() && mirror.get().stream().anyMatch(t -> t.tag().equals(name))) {
            return new Explanation.Tag(name, Explanation.TagState.PRESENT, "mirror", null);
        }
        if (record.isPresent()) {
            return new Explanation.Tag(name, Explanation.TagState.ABSENT, "freshness", record.get().read());
        }
        if (mirror.isPresent()) {
            return new Explanation.Tag(name, Explanation.TagState.ABSENT, "mirror", null);
        }
        return new Explanation.Tag(name, Explanation.TagState.UNKNOWN, null, null);
    }

    private Freshness.Report report(LockEntry e, String requirement, boolean direct) {
        PackageRef ref = e.ref();
        List<TaggedVersion> tags;
        try {
            tags = source.hostVersions(ref);
        } catch (IngotException ex) {
            return new Freshness.Report(e.path(), e.source(), direct, requirement, e, null, null, null, null, null, ex.getMessage());
        }
        Map<String, Instant> dates = source.tagDates(ref);
        Optional<Freshness.Drift> drift = Freshness.drift(e, tags);
        String hostCommit = drift.filter(d -> d == Freshness.Drift.MOVED)
                .flatMap(d -> tags.stream().filter(t -> t.tag().equals(e.tag())).findFirst())
                .map(TaggedVersion::commit).orElse(null);
        return new Freshness.Report(e.path(), e.source(), direct, requirement, e, e.tag().isEmpty() ? null : dates.get(e.tag()),
                Freshness.compatible(e.version(), tags).map(t -> release(t, dates)).orElse(null),
                Freshness.latest(e.version(), tags).map(t -> release(t, dates)).orElse(null),
                drift.orElse(null), hostCommit, null);
    }

    private static Freshness.Release release(TaggedVersion t, Map<String, Instant> dates) {
        return new Freshness.Release(t.version(), t.tag(), t.commit(), dates.get(t.tag()));
    }

    /**
     * Raises (or sets) the root requirement of {@code path} in {@code ingot.toml} and locks
     * again ({@code ingot update}). With {@code version} {@code null}, the target is the newest
     * release within the locked major (the required major before the first lock) that the
     * host has now; otherwise it must be a version tag of the host. Only the requirement string
     * changes in the manifest; in a workspace, in every manifest of the workspace that requires
     * the package (ADR-0016). When locking fails, the manifests are restored and the error is
     * thrown, so a failed update leaves the project as it was.
     */
    public UpdateResult update(String path, String version) {
        Optional<GitDependency> dep = rootDependencies().stream().filter(d -> d.path().equals(path)).findFirst();
        if (dep.isEmpty()) {
            Optional<Lockfile> lock = lockfile();
            if (lock.flatMap(l -> l.find(path)).isPresent()) {
                List<String> by = lock.get().entries().stream().filter(e -> e.dependencies().contains(path))
                        .map(e -> e.path() + " " + e.version()).toList();
                throw new IngotException(path + " is not a direct dependency (required by " + String.join(", ", by)
                        + "); update the package that requires it, or add it to [dependencies] to raise it deliberately");
            }
            throw new IngotException(path + " is not a git dependency in " + ManifestParser.FILE_NAME);
        }
        GitDependency d = dep.get();
        if (!(d.requirement() instanceof Requirement.Minimum min)) {
            throw new IngotException(path + " is pinned by rev in " + ManifestParser.FILE_NAME
                    + "; choose the commit by hand, or replace rev with a version");
        }
        String from = min.version().toString();
        List<TaggedVersion> tags = source.hostVersions(d.ref());
        Version target;
        if (version == null) {
            String current = lockfile().flatMap(l -> l.find(path)).filter(e -> e.ref().equals(d.ref()))
                    .map(LockEntry::version).orElse(from);
            Optional<TaggedVersion> newest = Freshness.compatible(current, tags);
            if (newest.isEmpty()) {
                return new UpdateResult(path, from, Version.parse(current), false, lock(false, true));
            }
            target = newest.get().version();
        } else {
            target = Version.parse(version.startsWith("v") && Version.fromTag(version).isPresent() ? version.substring(1) : version);
            if (tags.stream().noneMatch(t -> t.version().toString().equals(target.toString()))) {
                throw new IngotException(d.url() + " has no tag " + d.ref().tag(target));
            }
        }
        if (target.toString().equals(from)) {
            return new UpdateResult(path, from, target, false, lock(false, true));
        }
        // Every manifest that requires the package: the root, and in a workspace its members.
        List<Path> files = new ArrayList<>();
        if (declares(manifest(), path)) {
            files.add(dir.resolve(ManifestParser.FILE_NAME));
        }
        for (Member m : members()) {
            if (declares(m.manifest(), path)) {
                files.add(m.directory().resolve(ManifestParser.FILE_NAME));
            }
        }
        Map<Path, String> before = new LinkedHashMap<>();
        for (Path file : files) {
            try {
                before.put(file, Files.readString(file, StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new IngotException("cannot read " + file + ": " + e.getMessage(), e);
            }
        }
        Map<Path, String> after = new LinkedHashMap<>();
        before.forEach((file, text) -> after.put(file, ManifestEdit.setRequirement(text, path, target)));
        after.forEach(this::writeAtomically);
        forget();
        try {
            return new UpdateResult(path, from, target, true, lock(false, true));
        } catch (RuntimeException e) {
            before.forEach(this::writeAtomically);
            forget();
            throw e;
        }
    }

    /** Drops the manifests read so far, so the next use reads them again. */
    private void forget() {
        manifest = null;
        members = null;
        combined = null;
        trust = null;
        policy = null;
    }

    /** A tree materialized for the lock and the signer to record for its tag. */
    private record Signed(Materialized tree, String signer, String prebuilt) {}

    /**
     * The signer to record for {@code p}, checked through {@code from}. A settled package is
     * checked from the cache; when the cache lacks its tag object (a mirror written before
     * ING-50), the host is asked for it.
     */
    private static String signer(TagTrust trust, PackageSource from, PackageSource online, ResolvedPackage p, String recorded,
            boolean recordedBound) {
        return trust.check(from, from == online ? null : online, p.ref(), p.version(), p.tag() == null ? "" : p.tag(), p.commit(),
                recorded, recordedBound);
    }

    private static boolean declares(Manifest m, String path) {
        return Stream.concat(m.gitDependencies().stream(), m.gitDevDependencies().stream()).anyMatch(d -> d.path().equals(path));
    }

    /** The git requirements resolution starts from: the root manifest's, and in a workspace its members' too. */
    private List<GitDependency> rootDependencies() {
        List<GitDependency> roots = new ArrayList<>(resolutionRoot().gitDependencies());
        roots.addAll(resolutionRoot().gitDevDependencies());
        return roots;
    }

    /**
     * Records this project in the home's registry before any tree is materialized, so
     * {@code ingot store prune} keeps the trees its lock references (docs/store.md).
     */
    void register() {
        source.home().ifPresent(home -> Projects.register(home, dir));
    }

    /** The source this workspace was made with, without a bundle over it. */
    PackageSource source() {
        return source;
    }

    private static Optional<VerifiedTree> recorded(PackageSource from, LockEntry e) {
        return from.verifiedTree(e.ref(), e.version(), e.commit(), e.hash());
    }

    /**
     * Whether a lock entry names the tree a resolved package has: the same commit of the same
     * subdirectory. An entry for another subdirectory of the same commit is another tree, so its
     * hash says nothing about this one (ADR-0016).
     */
    private static boolean sameTree(LockEntry e, ResolvedPackage p) {
        return e.commit().equals(p.commit()) && e.subdir().equals(p.ref().subdir());
    }

    private static Materialized verified(PackageSource from, LockEntry e) {
        Materialized m = from.materialize(e.ref(), e.version(), e.commit());
        if (!m.hash().equals(e.hash())) {
            throw mismatch(e.path(), e.commit(), e.hash(), m.hash());
        }
        return m;
    }

    private static IngotException mismatch(String path, String commit, String locked, String found) {
        return new IngotException("the content of " + path + " at commit " + commit + " does not match " + Lockfile.FILE_NAME
                + " (locked " + locked + ", found " + found + ")");
    }

    /** What the resolver needs from each entry of {@code lock} to settle packages. */
    private static Map<String, Resolver.Locked> settles(Lockfile lock) {
        Map<String, Resolver.Locked> out = new LinkedHashMap<>();
        for (LockEntry e : lock.entries()) {
            out.put(e.path(), new Resolver.Locked(e.source(), e.subdir(), e.version(), e.commit()));
        }
        return out;
    }

    /**
     * A locked tag that now points elsewhere is never accepted (ADR-0004). Settled packages
     * carry their locked commits, so this applies to the packages read from their hosts.
     */
    private static void checkTags(Resolution res, Lockfile lock) {
        for (ResolvedPackage p : res.packages()) {
            lock.find(p.path()).filter(e -> e.subdir().equals(p.ref().subdir())).ifPresent(e -> {
                if (e.version().equals(p.version()) && !e.version().equals(ResolvedPackage.REVISION) && !e.commit().equals(p.commit())) {

                    throw new IngotException("tag " + e.tag() + " of " + p.path() + " moved: " + Lockfile.FILE_NAME
                            + " has commit " + e.commit() + ", the repository now has " + p.commit() + ".\n"
                            + "If the new commit is legitimate, delete that [[package]] entry from " + Lockfile.FILE_NAME
                            + " and run `ingot lock` again, so the change is visible in review.");
                }
            });
        }
    }

    private static String difference(Lockfile before, Lockfile after) {
        Set<String> notes = new TreeSet<>();
        for (LockEntry e : after.entries()) {
            Optional<LockEntry> old = before.find(e.path());
            if (old.isEmpty()) {
                notes.add("adds " + e.path() + " " + e.version());
            } else if (!old.get().equals(e) && old.get().equals(e.withSigner(old.get().signer()))) {
                notes.add("changes the signer of " + e.path() + " from " + (old.get().signer().isEmpty() ? "none" : old.get().signer())
                        + " to " + (e.signer().isEmpty() ? "none" : e.signer()));
            } else if (!old.get().equals(e) && old.get().equals(e.withPrebuilt(old.get().prebuilt()))) {
                notes.add("changes the prebuilt jar of " + e.path() + " " + e.version() + (old.get().prebuilt().isEmpty() ? " (adds one)"
                        : e.prebuilt().isEmpty() ? " (removes it)" : ""));
            } else if (!old.get().equals(e)) {
                notes.add("changes " + e.path() + " " + old.get().version() + " to " + e.version());
            }
        }
        for (LockEntry e : before.entries()) {
            if (after.find(e.path()).isEmpty()) {
                notes.add("removes " + e.path());
            }
        }
        return "resolution " + String.join(", ", notes);
    }

    private void writeLock(Lockfile lock) {
        writeAtomically(dir.resolve(Lockfile.FILE_NAME), lock.render());
    }

    private void writeAtomically(Path file, String text) {
        try {
            Path tmp = Files.createTempFile(dir, "." + file.getFileName(), ".tmp");
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IngotException("cannot write " + file + ": " + e.getMessage(), e);
        }
    }
}
