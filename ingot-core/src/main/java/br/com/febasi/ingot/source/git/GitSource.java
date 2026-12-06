package br.com.febasi.ingot.source.git;

import br.com.febasi.ingot.HomeFiles;
import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.SafeTree;
import br.com.febasi.ingot.Volumes;
import br.com.febasi.ingot.freshness.FreshnessRecords;
import br.com.febasi.ingot.hash.ContentHash;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.source.GitUrl;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.PackageSource;
import br.com.febasi.ingot.source.SignedTag;
import br.com.febasi.ingot.source.TagSignature;
import br.com.febasi.ingot.source.TaggedVersion;
import br.com.febasi.ingot.source.VerifiedTree;
import br.com.febasi.ingot.store.Store;
import br.com.febasi.ingot.trust.TrustPolicy;
import br.com.febasi.ingot.version.Version;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Packages from git, through a bare mirror per URL under {@code INGOT_HOME/git} and
 * read-only source trees under {@code INGOT_HOME/src} (docs/architecture.md, Caches). The files
 * of a tree are placed from the content-addressed {@link Store} (ADR-0012, docs/store.md).
 *
 * <p>Tags reflect the server now. A repository without a mirror is asked once: the fetch that
 * creates the mirror brings every tag with its snapshot only ({@code --depth=1}), and the tags
 * are read from it. A repository with a mirror is listed with {@code git ls-remote}, and a commit
 * the mirror lacks is then fetched alone, by its id and without its history (ING-29). When the
 * server cannot be reached and a mirror exists, the mirror's tags are used with a warning.
 *
 * <p>Packages of one repository (ADR-0016) share its mirror and its listing: the tags of a URL
 * are listed once, and each package keeps the tags with its prefix ({@code lib/v1.2.0}, or
 * {@code v1.2.0} at the root). The tree of a package in a subdirectory is that subdirectory,
 * with paths relative to it.
 *
 * <p>The {@link #offline()} view reads the mirrors only:
 it never runs {@code ls-remote},
 * {@code fetch} or {@code clone}, and it fails for a repository that has no mirror yet.
 *
 * <p>Every tree {@link #materialize} hashes is recorded under {@code INGOT_HOME/verified}, and
 * {@link #verifiedTree} answers from those records without reading the tree or running git.
 * The {@link #verifying()} view ignores the records, so every tree is hashed again.
 *
 * <p>An instance is safe for concurrent use. Tags are listed and a mirror is fetched at most
 * once per URL and instance, by the first caller, and a missing commit is fetched at most once
 * per instance; concurrent callers wait for it. Creating or fetching into a mirror holds its
 * {@link MirrorLock}, which also
 * excludes other processes sharing {@code INGOT_HOME}; a new mirror is built in a temporary
 * directory and renamed into place, so readers never see a partial one.
 */
public final class GitSource implements PackageSource {
    private final Path home;
    private final GitRunner git;
    private final Consumer<String> warnings;
    /**
     * Every tag of each URL, by tag name, listed once per instance. Packages of one repository
     * (ADR-0016) share the listing and each keeps the tags with its own prefix.
     */
    private final Map<String, Once<Map<String, String>>> versions = new ConcurrentHashMap<>();
    /** The version tags of each package, by {@code url + "\n" + subdir}, filtered once from {@link #versions}. */
    private final Map<String, List<TaggedVersion>> packageVersions = new ConcurrentHashMap<>();
    /**
     * The object each tag of a URL names on its host, by tag name: the tag object of an
     * annotated tag, the commit of a lightweight one. Kept from the listings this instance read
     * online, so a tagged commit is fetched with its tag object (ADR-0022).
     */
    private final Map<String, Map<String, String>> tagObjects = new ConcurrentHashMap<>();
    /** Tag objects fetched alone, by {@code url + " " + tag}. */
    private final Map<String, Once<Boolean>> fetchedTags = new ConcurrentHashMap<>();
    /** Commits fetched alone, by {@code url + " " + commit}. */
    private final Map<String, Once<Boolean>> fetched = new ConcurrentHashMap<>();
    /** URLs whose tags this instance listed from the host itself. */
    private final Set<String> listed = ConcurrentHashMap.newKeySet();
    private final boolean offline;
    private final boolean trustRecords;
    private final TreeRecords records;
    private final SignatureRecords signatures;
    private final FreshnessRecords freshness;
    private final Store store;
    /** The long-lived {@code git cat-file --batch} readers of the mirrors, shared by every view. */
    private final MirrorReaders readers;
    /** Whether the git in use reports what a fetch wrote ({@code --porcelain}, git 2.41); shared by every view. */
    private final AtomicBoolean porcelain;
    /** Whether {@link #home} was checked for a volume that adds AppleDouble files (ING-38). */
    private volatile boolean homeChecked;

    /** A source whose store link comes from {@code INGOT_STORE_LINK} in the process environment. */
    public GitSource(Path home, GitRunner git, Consumer<String> warnings) {
        this(home, git, warnings, Store.forHome(home, System.getenv(), m -> Parallel.warn(warnings, m)));
    }

    public GitSource(Path home, GitRunner git, Consumer<String> warnings, Store store) {
        this(home, git, warnings, false, true, store, new MirrorReaders(git), new AtomicBoolean(true));
    }

    private GitSource(Path home, GitRunner git, Consumer<String> warnings, boolean offline, boolean trustRecords, Store store,
            MirrorReaders readers, AtomicBoolean porcelain) {
        this.porcelain = porcelain;
        this.home = home;
        this.git = git;
        this.warnings = warnings;
        this.offline = offline;
        this.trustRecords = trustRecords;
        this.records = new TreeRecords(home);
        this.signatures = new SignatureRecords(home);
        this.freshness = new FreshnessRecords(home);
        this.store = store;
        this.readers = readers;
    }

    /**
     * Keeps one {@code git cat-file --batch} process open per mirror read until the session
     * closes, so that the commit checks, manifests and trees of a mirror are read through one
     * process for a whole command (ING-56). The views of this source share its sessions.
     */
    @Override
    public Session session() {
        return readers.session();
    }

    /** The store the files of new trees are placed from. */
    public Store store() {
        return store;
    }

    /**
     * A view of this source that never trusts a verification record: every tree is hashed from
     * the mirror and on disk again, as {@code --verify} asks. Fresh records are still written.
     */
    public GitSource verifying() {
        return trustRecords ? new GitSource(home, git, warnings, offline, false, store, readers, porcelain) : this;
    }

    @Override
    public List<TaggedVersion> versions(PackageRef ref) {
        return versions(ref, "list the tags of");
    }

    /** The tags of {@code ref}, listed once per instance; {@code action} names the step in a failure. */
    private List<TaggedVersion> versions(PackageRef ref, String action) {
        String key = ref.url() + "\n" + ref.subdir();
        List<TaggedVersion> known = packageVersions.get(key);
        if (known != null) {
            return known;
        }
        List<TaggedVersion> tags = toVersions(versions.computeIfAbsent(ref.url(), url -> new Once<>())
                .get(() -> offline ? mirrorTags(cachedMirror(ref)) : listTags(ref, action)), ref.subdir());
        packageVersions.putIfAbsent(key, tags);
        return tags;
    }


    /**
     * The tags of the host now, from one {@code git ls-remote}: no mirror is created and none is
     * fetched into. The listing is kept as the freshness record of the URL.
     */
    @Override
    public List<TaggedVersion> hostVersions(PackageRef ref) {
        if (offline) {
            throw new IngotException("cannot list the tags of " + ref.path() + " (" + shown(ref) + ") without the network");
        }
        GitRunner.Result r = git.run(null, List.of("ls-remote", "--tags", "--end-of-options", url(ref)));
        if (r.exitCode() != 0) {
            throw failure(ref, "list the tags of", r.stderr());
        }
        Map<String, String> tags = parseLsRemote(r.out());
        recordFreshness(ref, tags);
        return toVersions(tags, ref.subdir());
    }

    /** The creation dates of the tags in the mirror, from one local {@code git for-each-ref}. */
    @Override
    public Map<String, Instant> tagDates(PackageRef ref) {
        Path mirror = mirror(ref);
        if (!Files.isDirectory(mirror)) {
            return Map.of();
        }
        GitRunner.Result r = git.run(mirror, List.of("for-each-ref", "--format=%(refname:strip=2) %(creatordate:unix)", "refs/tags"));
        if (r.exitCode() != 0) {
            return Map.of();
        }
        Map<String, Instant> dates = new HashMap<>();
        for (String line : r.out().split("\n")) {
            String[] f = line.strip().split(" ");
            if (f.length == 2) {
                try {
                    dates.put(f[0], Instant.ofEpochSecond(Long.parseLong(f[1])));
                } catch (NumberFormatException e) {
                    // A tag without a date (a tag of a tree or blob) has none to report.
                }
            }
        }
        return dates;
    }

    /**
     * Keeps what the host had for {@code ref} as its freshness record (docs/freshness.md): the
     * version tags of every package of the repository, so one host read serves them all.
     */
    private void recordFreshness(PackageRef ref, Map<String, String> tags) {
        freshness.write(ref.url(), FreshnessRecords.versionTags(tags), Instant.now());
    }

    @Override
    public boolean cached(PackageRef ref, String commit) {
        return has(mirror(ref), commit);
    }

    /**
     * The tags of the mirror whose commits it holds, read with one local {@code for-each-ref}
     * and the mirror's reader. A
     * mirror's tags are the host's as last fetched: a tag the host added since is missing, and
     * one it moved since keeps its old commit until a command reads the host again.
     */
    @Override
    public Optional<List<TaggedVersion>> cachedVersions(PackageRef ref) {
        Path mirror = mirror(ref);
        if (!Files.isDirectory(mirror)) {
            return Optional.empty();
        }
        GitRunner.Result list = git.run(mirror, List.of("for-each-ref", TAG_FORMAT, "refs/tags"));
        if (list.exitCode() != 0) {
            return Optional.empty();
        }
        Map<String, String> tags = parseTags(list.out());
        List<String> commits = tags.values().stream().distinct().toList();
        if (commits.isEmpty()) {
            return Optional.of(List.of());
        }
        List<CatFile.GitObject> objects = readers.read(mirror, r -> r.read(commits));
        Set<String> present = new HashSet<>();
        for (int i = 0; i < commits.size(); i++) {
            CatFile.GitObject o = objects.get(i);
            if (o != null && o.type().equals("commit")) {
                present.add(commits.get(i));
            }
        }
        tags.values().removeIf(c -> !present.contains(c));
        return Optional.of(toVersions(tags, ref.subdir()));
    }

    @Override
    public boolean cachedRevision(PackageRef ref, String commit) {
        Path mirror = mirror(ref);
        return has(mirror, commit) && reachable(mirror, commit);
    }

    @Override
    public Optional<Path> home() {
        return Optional.of(home);
    }

    @Override
    public Optional<PackageSource> offline() {
        return Optional.of(offline ? this : new GitSource(home, git, warnings, true, trustRecords, store, readers, porcelain));
    }

    /**
     * Answers from the verification record of the tree when the mirror and the tree directory
     * are still there, or when the tree was imported from a cache directory and has no mirror
     * (ING-33); see {@link TreeRecords} for what is compared.
     */
    @Override
    public Optional<VerifiedTree> verifiedTree(PackageRef ref, String label, String commit, String hash) {
        if (!trustRecords) {
            return Optional.empty();
        }
        return records.read(ref, commit, hash, treeDirectory(ref, label, commit), Files.isDirectory(mirror(ref)));
    }

    /**
     * Writes a tree that a cache directory supplied ({@code ingot store import}, ING-33) into
     * {@code src/} from the store, as {@link #materialize} writes one from a mirror, and records
     * it. The bytes are hashed here and must add up to {@code hash}, the locked content hash; a
     * tree already on disk is hashed and must match too. Files are written read-only and never
     * executable: a cache entry, like a vendored tree, does not carry modes.
     *
     * @param files every file of the tree by its path relative to the tree, as the cache entry lists them
     * @throws IngotException when the files do not add up to {@code hash}
     */
    @Override
    public Optional<Materialized> install(PackageRef ref, String label, String commit, String hash, Map<String, byte[]> files) {
        if (!homeChecked) {
            Volumes.requireNativeAttributes(home, "the Ingot home (INGOT_HOME)");
            homeChecked = true;
        }
        ContentHash h = new ContentHash();
        Map<String, String> digests = new HashMap<>();
        files.entrySet().stream()
                .sorted((a, b) -> java.util.Arrays.compareUnsigned(a.getKey().getBytes(StandardCharsets.UTF_8),
                        b.getKey().getBytes(StandardCharsets.UTF_8)))
                .forEach(f -> {
                    String digest = ContentHash.fileDigest(f.getValue());
                    digests.put(f.getKey(), digest);
                    h.addDigest(f.getKey(), digest);
                });
        if (!h.value().equals(hash)) {
            throw new IngotException("the cached sources of " + ref.path() + " at commit " + abbreviate(commit)
                    + " do not match " + hash + " (they add up to " + h.value() + ")");
        }
        Path dir = treeDirectory(ref, label, commit);
        byte[] manifest = files.get(ManifestParser.FILE_NAME);
        String what = "the cached sources of " + ref.path() + " at commit " + abbreviate(commit);
        SafeTree.checkFolding(files.keySet(), what);
        if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            String onDisk = ContentHash.ofDirectory(dir);
            if (!onDisk.equals(hash)) {
                throw new IngotException("the cached sources in " + dir + " do not match commit " + abbreviate(commit)
                        + " of " + ref.path() + ". Delete that directory and run the command again.");
            }
            // The hash cannot tell a link from a file holding its target, so a cache entry, which
            // holds regular files only, never stands for a tree with a link (ING-45).
            Optional<Path> link = TreeRecords.firstLink(dir);
            if (link.isPresent()) {
                throw new IngotException("the cached sources in " + dir + " hold the symbolic link " + dir.relativize(link.get()).toString().replace('\\', '/')
                        + ", and a cache entry carries regular files only, so it cannot stand for that tree. Run `ingot fetch`"
                        + " to check it from git, or delete the directory.");
            }
        } else {
            Path tmp = null;
            try {
                Files.createDirectories(dir.getParent());
                tmp = Files.createTempDirectory(dir.getParent(), ".tmp-");
                for (Map.Entry<String, byte[]> f : files.entrySet()) {
                    Path target = SafeTree.prepare(tmp, f.getKey(), true, what);
                    store.place(f.getValue(), digests.get(f.getKey()), target, false);
                }
                try {
                    HomeFiles.move(tmp, dir, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    HomeFiles.move(tmp, dir);
                }
                tmp = null;
            } catch (IOException e) {
                if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IngotException("cannot write sources to " + dir + ": " + e.getMessage(), e);
                }
                // Another process wrote the same tree first: check it like any tree on disk.
                if (!ContentHash.ofDirectory(dir).equals(hash)) {
                    throw new IngotException("the cached sources in " + dir + " do not match commit " + abbreviate(commit)
                            + " of " + ref.path() + ". Delete that directory and run the command again.", e);
                }
            } finally {
                if (tmp != null) {
                    deleteTree(tmp);
                }
            }
        }
        if (manifest != null) {
            records.write(ref, commit, hash, dir, manifest, true);
        }
        return Optional.of(new Materialized(dir, hash));
    }

    private Path treeDirectory(PackageRef ref, String label, String commit) {
        return home.resolve(SOURCES).resolve(treeName(ref.path(), label, commit));
    }

    /** The directory under {@code INGOT_HOME/src} that holds the tree of {@code path} at {@code commit}. */
    public static String treeName(String path, String label, String commit) {
        return path + "@" + label + "-" + commit.substring(0, Math.min(12, commit.length()));
    }

    /** Where source trees live, relative to the home. */
    public static final String SOURCES = "src";

    private Path cachedMirror(PackageRef ref) {
        Path mirror = mirror(ref);
        if (!Files.isDirectory(mirror)) {
            throw new IngotException(ref.path() + " (" + shown(ref) + ") is not in the cache " + home
                    + "; run the command again with the network available");
        }
        return mirror;
    }

    /** Every tag of the repository of {@code ref}, by name: listed from the host, or from the mirror when the host is unreachable. */
    private Map<String, String> listTags(PackageRef ref, String action) {
        Optional<Map<String, String>> created = createMirror(ref, action);
        if (created.isPresent()) {
            listed.add(ref.url());
            recordFreshness(ref, created.get());
            return created.get();
        }
        GitRunner.Result r = git.run(null, List.of("ls-remote", "--tags", "--end-of-options", url(ref)));
        if (r.exitCode() == 0) {
            Map<String, String> tags = parseLsRemote(r.out());
            tagObjects.put(ref.url(), lsRemoteObjects(r.out()));
            listed.add(ref.url());
            recordFreshness(ref, tags);
            return tags;
        }
        Path mirror = mirror(ref);
        if (!Files.isDirectory(mirror)) {
            throw failure(ref, action, r.stderr());
        }
        warn("cannot reach " + shown(ref) + " (" + GitUrl.redact(firstLine(r.stderr())) + "); using the tags cached in " + mirror);
        return mirrorTags(mirror);
    }

    /**
     * The version tags of the package in {@code subdir} (ADR-0016): {@code v1.2.0} for the
     * repository root, {@code lib/v1.2.0} for {@code lib}. The tags of other packages of the
     * repository are left out.
     */
    private static List<TaggedVersion> toVersions(Map<String, String> tags, String subdir) {
        List<TaggedVersion> out = new ArrayList<>();
        for (Map.Entry<String, String> e : tags.entrySet()) {
            Version.fromTag(e.getKey(), subdir).ifPresent(v -> out.add(new TaggedVersion(v, e.getKey(), e.getValue())));
        }
        out.sort(Comparator.comparing(TaggedVersion::version));
        return List.copyOf(out);
    }

    /** Tag name to the object the tag names: the tag object of an annotated tag, without peeling. */
    static Map<String, String> lsRemoteObjects(String output) {
        Map<String, String> direct = new HashMap<>();
        for (String line : output.split("\n")) {
            int tab = line.indexOf('\t');
            if (tab < 0 || !line.startsWith("refs/tags/", tab + 1) || line.endsWith("^{}")) {
                continue;
            }
            direct.put(line.substring(tab + 1 + "refs/tags/".length()), line.substring(0, tab));
        }
        return direct;
    }

    /** Tag name to commit, preferring the peeled {@code ^{}} line of an annotated tag. */
    static Map<String, String> parseLsRemote(String output) {
        Map<String, String> direct = new LinkedHashMap<>();
        Map<String, String> peeled = new HashMap<>();
        for (String line : output.split("\n")) {
            int tab = line.indexOf('\t');
            if (tab < 0 || !line.startsWith("refs/tags/", tab + 1)) {
                continue;
            }
            String oid = line.substring(0, tab);
            String name = line.substring(tab + 1 + "refs/tags/".length());
            if (name.endsWith("^{}")) {
                peeled.put(name.substring(0, name.length() - 3), oid);
            } else {
                direct.put(name, oid);
            }
        }
        direct.replaceAll((name, oid) -> peeled.getOrDefault(name, oid));
        return direct;
    }

    private Map<String, String> mirrorTags(Path mirror) {
        return parseTags(git.check(mirror, List.of("for-each-ref", TAG_FORMAT, "refs/tags")).out());
    }

    /** Tag name, tag object, and for an annotated tag the commit it names. */
    private static final String TAG_FORMAT = "--format=%(refname:strip=2) %(objectname) %(*objectname)";

    /** Tag name to the object it names from {@link #TAG_FORMAT} lines, without peeling. */
    private static Map<String, String> tagObjectsOf(String output) {
        Map<String, String> tags = new HashMap<>();
        for (String line : output.split("\n")) {
            String[] f = line.trim().split(" ");
            if (f.length >= 2) {
                tags.put(f[0], f[1]);
            }
        }
        return tags;
    }

    /** Tag name to commit from {@link #TAG_FORMAT} lines, peeling annotated tags. */
    private static Map<String, String> parseTags(String output) {
        Map<String, String> tags = new LinkedHashMap<>();
        for (String line : output.split("\n")) {
            String[] f = line.trim().split(" ");
            if (f.length >= 2) {
                tags.put(f[0], f.length == 3 && !f[2].isEmpty() ? f[2] : f[1]);
            }
        }
        return tags;
    }

    @Override
    public String revision(PackageRef ref, String commit) {
        Path mirror = mirrorWith(ref, commit);
        if (!has(mirror, commit)) {
            throw new IngotException("commit " + commit + " of " + ref.path() + " was not found in " + shown(ref)
                    + " (it must be reachable from a branch or tag)");
        }
        if (!offline && !reachable(mirror, commit)) {
            // The mirror may be shallow, or hold the commit without the branch that reaches it.
            MirrorLock lock = MirrorLock.acquire(mirror);
            try {
                fetchEverything(ref, mirror);
            } finally {
                lock.close();
            }
            if (!reachable(mirror, commit)) {
                throw new IngotException("commit " + commit + " of " + ref.path() + " is not reachable from any branch or tag of "
                        + shown(ref) + ". A rev must be part of the repository's own history; a commit only a fork or the host's"
                        + " shared object storage serves is refused.");
            }
        }
        return commit;
    }

    /**
     * Whether a branch or tag of the mirror, as fetched from its host, reaches {@code commit}.
     * Hosts that share object storage between forks (GitHub) serve a fork's commit when asked
     * for it by id through the parent repository, so a commit being served proves nothing.
     */
    private boolean reachable(Path mirror, String commit) {
        GitRunner.Result r = git.run(mirror, List.of("for-each-ref", "--count=1", "--format=%(refname)", "--contains", commit,
                "refs/heads", "refs/tags"));
        return r.exitCode() == 0 && !r.out().isBlank();
    }

    /**
     * Checks the signature of {@code tag} from the mirror (ADR-0022, docs/trust.md). The ref
     * {@code refs/tags/<tag>} is read through the mirror's reader: a lightweight tag is
     * unsigned; an annotated tag must name {@code commit}, have type commit and carry
     * {@code tag} as its name, otherwise the tag moved and the check fails. Its signature is
     * verified by {@link TagVerifier} against {@code allowed} only. Online, when the host listing
     * names another object for the tag than the mirror holds (a mirror written before ING-50 kept
     * the commit of a tag fetched alone), that object is fetched by its id. A record of an earlier check of the same tag,
     * commit and {@code recorded} signer answers without a process, unless records are not
     * trusted ({@link #verifying()}).
     */
    @Override
    public TagSignature tagSignature(PackageRef ref, String tag, String commit, List<TrustPolicy.Signer> allowed, String recorded,
            boolean bound) {
        // The package a binding rule requires the message to name, or empty: part of the record key.
        String binding = bound ? ref.path() : "";
        if (tag.isEmpty() || tag.startsWith("-") || tag.indexOf('\n') >= 0 || tag.indexOf('\r') >= 0) {
            throw new IngotException("not a tag name: " + tag);
        }
        Path mirror = offline ? mirror(ref) : mirrorWith(ref, commit);
        if (!Files.isDirectory(mirror)) {
            return TagSignature.of(TagSignature.Status.UNAVAILABLE, "", "there is no mirror of " + shown(ref) + " in " + home);
        }
        if (trustRecords && recorded != null && !recorded.isEmpty() && allowed.stream().anyMatch(s -> s.id().equals(recorded))
                && signatures.has(ref.url(), tag, commit, recorded, binding)) {
            return TagSignature.verified(recorded, recorded);
        }
        CatFile.GitObject o = readers.read(mirror, r -> r.read("refs/tags/" + tag));
        String object = offline ? null : tagObjects.getOrDefault(ref.url(), Map.of()).get(tag);
        if (object != null) {
            // The host names another object than the mirror holds: the mirror is stale.
            if (o == null || !o.oid().equals(object)) {
                fetchedTags.computeIfAbsent(ref.url() + " " + tag, k -> new Once<>()).get(() -> fetchTagObject(ref, mirror, tag, object));
                o = readers.read(mirror, r -> r.read("refs/tags/" + tag));
            }
        }
        if (o == null) {
            return TagSignature.of(TagSignature.Status.MISSING, "", "the cache holds commit " + abbreviate(commit) + " of "
                    + ref.path() + " but not its tag " + tag);
        }
        if (o.type().equals("commit")) {
            if (!o.oid().equals(commit)) {
                throw movedTag(ref, tag, commit, o.oid());
            }
            return TagSignature.of(TagSignature.Status.UNSIGNED, "", "a lightweight tag, which cannot carry a signature");
        }
        if (!o.type().equals("tag")) {
            throw new IngotException("tag " + tag + " of " + ref.path() + " names a " + o.type() + ", not a commit");
        }
        TagVerifier.TagObject t = TagVerifier.parse(o.content());
        if (!t.type().equals("commit") || !t.object().equals(commit)) {
            throw movedTag(ref, tag, commit, t.object());
        }
        if (!t.tag().equals(tag)) {
            throw new IngotException("tag " + tag + " of " + ref.path() + " is the tag object of another tag, " + t.tag()
                    + ": a signature made for one tag name is never accepted for another");
        }
        TagSignature result = switch (t.signature()) {
            case AMBIGUOUS -> TagSignature.of(TagSignature.Status.UNTRUSTED, "", "Ingot cannot tell where its signature starts ("
                    + t.problem() + "), so it is refused");
            case NONE -> TagSignature.of(TagSignature.Status.UNSIGNED, "", "an annotated tag without a signature");
            case X509 -> TagSignature.of(TagSignature.Status.UNSUPPORTED, "", "an X.509 signature (such as gitsign), which"
                    + " Ingot does not verify yet");
            // Checked before the signature: a message that does not name the package fails either way (ING-60).
            default -> bound && !t.names(ref.path()) ? TagSignature.of(TagSignature.Status.UNBOUND, "", "")
                    : TagVerifier.verify(git, home.resolve("tmp"), mirror, o.oid(), t.signature(), allowed);
        };
        if (result.status() == TagSignature.Status.VERIFIED) {
            signatures.write(ref.url(), tag, commit, result.signer(), binding);
        }
        return result;
    }

    /**
     * The message of {@code tag}, read from the mirror without contacting the host, when its tag
     * object names {@code commit} and carries {@code tag} as its name, its message contains
     * {@code marker}, and {@link TagVerifier} verifies its signature against {@code allowed} in this
     * call (ADR-0027). A signature record is never used: it covers the tag name, the commit and the
     * signer, not the message.
     */
    @Override
    public Optional<SignedTag> signedTag(PackageRef ref, String tag, String commit, List<TrustPolicy.Signer> allowed, String marker) {
        if (tag.isEmpty() || tag.startsWith("-") || tag.indexOf('\n') >= 0 || tag.indexOf('\r') >= 0 || allowed.isEmpty()) {
            return Optional.empty();
        }
        Path mirror = mirror(ref);
        if (!Files.isDirectory(mirror)) {
            return Optional.empty();
        }
        CatFile.GitObject o = readers.read(mirror, r -> r.read("refs/tags/" + tag));
        if (o == null || !o.type().equals("tag")) {
            return Optional.empty();
        }
        // The one parser that splits a tag object as git does (ING-60): an ambiguous or unsigned tag
        // has no signed message, and nothing after the signature is ever part of it.
        TagVerifier.TagObject t = TagVerifier.parse(o.content());
        if (!t.type().equals("commit") || !t.object().equals(commit) || !t.tag().equals(tag)
                || t.signature() == TagVerifier.Kind.NONE || t.signature() == TagVerifier.Kind.X509
                || t.signature() == TagVerifier.Kind.AMBIGUOUS) {
            return Optional.empty();
        }
        String message = t.signedMessage();
        if (message.lines().noneMatch(l -> l.startsWith(marker))) {
            return Optional.empty();
        }
        TagSignature s = TagVerifier.verify(git, home.resolve("tmp"), mirror, o.oid(), t.signature(), allowed);
        return s.status() == TagSignature.Status.VERIFIED ? Optional.of(new SignedTag(s.signer(), message)) : Optional.empty();
    }

    /** Fetches the tag object {@code object} of {@code tag} alone into the mirror, holding its lock. */
    private boolean fetchTagObject(PackageRef ref, Path mirror, String tag, String object) {
        MirrorLock lock = MirrorLock.acquire(mirror);
        try {
            List<String> byId = new ArrayList<>(SNAPSHOT);
            byId.add("--end-of-options");
            byId.add(url(ref));
            byId.add("+" + object + ":refs/tags/" + tag);
            boolean ok = git.run(mirror, byId).exitCode() == 0;
            readers.forget(mirror);
            return ok;
        } finally {
            lock.close();
        }
    }

    private static IngotException movedTag(PackageRef ref, String tag, String locked, String found) {
        return new IngotException("tag " + tag + " of " + ref.path() + " moved: it names " + found + ", not the commit " + locked
                + ". A moved tag is never accepted (docs/lockfile.md#verification-rules).");
    }

    @Override
    public Manifest manifest(PackageRef ref, String commit) {
        Path mirror = mirrorWith(ref, commit);
        String file = Version.tagPrefix(ref.subdir()) + ManifestParser.FILE_NAME;
        CatFile.GitObject blob = Files.isDirectory(mirror) ? readers.read(mirror, r -> r.read(commit + ":" + file)) : null;
        if (blob == null || !blob.type().equals("blob")) {
            revision(ref, commit);
            throw new IngotException(ref.path() + " is not an Ingot package: there is no " + file + " at commit " + abbreviate(commit));
        }
        return ManifestParser.parse(manifestLabel(ref, commit), new String(blob.content(), StandardCharsets.UTF_8));
    }

    static String manifestLabel(PackageRef ref, String commit) {
        return ref.path() + "@" + abbreviate(commit) + "/" + ManifestParser.FILE_NAME;
    }

    @Override
    public Materialized materialize(PackageRef ref, String label, String commit) {
        if (!homeChecked) {
            Volumes.requireNativeAttributes(home, "the Ingot home (INGOT_HOME)");
            homeChecked = true;
        }
        Path mirror = mirrorWith(ref, commit);
        Path dir = treeDirectory(ref, label, commit);
        Tree tree = readTree(ref, mirror, commit);
        String hash = tree.hash();
        if (Files.isDirectory(dir)) {
            String onDisk = ContentHash.ofDirectory(dir);
            if (!onDisk.equals(hash)) {
                throw new IngotException("the cached sources in " + dir + " do not match commit " + abbreviate(commit)
                        + " of " + ref.path() + ". Delete that directory and run the command again.");
            }
            checkLinks(ref, commit, tree, dir);
            record(ref, commit, hash, dir, tree);
            return new Materialized(dir, hash);
        }
        if (write(ref, commit, tree, dir)) {
            record(ref, commit, hash, dir, tree);
        }
        return new Materialized(dir, hash);
    }

    /** Records a tree that was just hashed; a tree without a manifest is not a package and is not recorded. */
    private void record(PackageRef ref, String commit, String hash, Path dir, Tree tree) {
        for (Blob b : tree.blobs()) {
            if (b.path().equals(ManifestParser.FILE_NAME) && !b.mode().equals(LINK)) {
                records.write(ref, commit, hash, dir, tree.contents().get(b.oid()));
                return;
            }
        }
    }

    private record Blob(String mode, String oid, String path) {}

    /** The blobs of a commit, their contents and their SHA-256 digests, each by git object id. */
    private record Tree(List<Blob> blobs, Map<String, byte[]> contents, Map<String, String> digests) {
        String hash() {
            ContentHash h = new ContentHash();
            for (Blob b : blobs) {
                h.addDigest(b.path(), digests.get(b.oid()));
            }
            return h.value();
        }
    }

    /**
     * The tree of {@code ref} at {@code commit}: the whole commit for a package at the root of its
     * repository, and only the subdirectory, with paths relative to it, for a package in a
     * subdirectory (ADR-0016). That is what the content hash covers and what is materialized, so
     * the hash covers exactly what is built. No package may hold a symbolic link that leaves its
     * tree ({@link #unsafeLink}): it would reach files the hash does not cover (ING-45).
     */
    private Tree readTree(PackageRef ref, Path mirror, String commit) {
        return readers.read(mirror, r -> readTree(ref, r, commit));
    }

    /**
     * {@link #readTree(PackageRef, Path, String)} through the mirror's reader: the directories
     * are read one request per directory that has subdirectories, then every blob in one
     * request. The files are listed depth first in tree order with the modes
     * {@code git ls-tree -r} prints, which is what the tree was read with before ING-56.
     */
    private Tree readTree(PackageRef ref, CatFile reader, String commit) {
        String treeish = ref.subdir().isEmpty() ? commit + "^{tree}" : commit + ":" + ref.subdir();
        CatFile.GitObject root = reader.read(treeish);
        if (root == null || !root.type().equals("tree")) {
            throw new IngotException("cannot read the sources of " + ref.path() + " at commit " + abbreviate(commit)
                    + (ref.subdir().isEmpty() ? "" : " (is " + ref.subdir() + " a directory there?)") + ": "
                    + (root == null ? "git does not find " + treeish : treeish + " is a " + root.type() + ", not a tree"));
        }
        List<Blob> blobs = new ArrayList<>();
        listTree(reader, root, "", root.oid().length() / 2, blobs, commit);
        List<String> oids = blobs.stream().map(Blob::oid).distinct().toList();
        List<CatFile.GitObject> objects = reader.read(oids);
        Map<String, byte[]> contents = new HashMap<>();
        Map<String, String> digests = new HashMap<>();
        for (int i = 0; i < oids.size(); i++) {
            CatFile.GitObject o = objects.get(i);
            if (o == null) {
                throw new IngotException("cannot read the sources of commit " + abbreviate(commit) + ": object " + oids.get(i)
                        + " is missing from the mirror");
            }
            contents.put(oids.get(i), o.content());
            digests.put(oids.get(i), ContentHash.fileDigest(o.content()));
        }
        SafeTree.checkFolding(blobs.stream().map(Blob::path).toList(), ref.path() + " at commit " + abbreviate(commit));
        for (Blob b : blobs) {
            if (b.mode().equals(LINK)) {
                String target = new String(contents.get(b.oid()), StandardCharsets.UTF_8);
                String reason = unsafeLink(b.path(), target);
                if (reason != null) {
                    throw refusedLink(ref, commit, b.path(), target, reason);
                }
            }
        }
        return new Tree(blobs, contents, digests);
    }

    /**
     * Appends the files of {@code tree} under {@code prefix} to {@code out}, depth first in tree
     * order. The subdirectories of one directory are read in one request. Submodules are not
     * part of a package's sources and are left out, as are entries of a kind git does not check out.
     */
    private static void listTree(CatFile reader, CatFile.GitObject tree, String prefix, int idLength, List<Blob> out,
            String commit) {
        List<TreeEntry> entries = treeEntries(tree.content(), idLength, commit);
        List<String> subtrees = entries.stream().filter(e -> e.kind() == DIRECTORY).map(TreeEntry::oid).toList();
        List<CatFile.GitObject> children = reader.read(subtrees);
        int next = 0;
        for (TreeEntry e : entries) {
            switch (e.kind()) {
                case DIRECTORY -> {
                    CatFile.GitObject child = children.get(next++);
                    if (child == null || !child.type().equals("tree")) {
                        throw new IngotException("cannot read the sources of commit " + abbreviate(commit) + ": the directory "
                                + prefix + e.name() + " is " + (child == null ? "missing from the mirror" : "a " + child.type()));
                    }
                    listTree(reader, child, prefix + e.name() + "/", idLength, out, commit);
                }
                case REGULAR -> out.add(new Blob((e.mode() & 0100) != 0 ? "100755" : "100644", e.oid(), prefix + e.name()));
                case SYMLINK -> out.add(new Blob(LINK, e.oid(), prefix + e.name()));
                default -> {
                    // A submodule (a gitlink), or a kind git would not check out either.
                }
            }
        }
    }

    /** The kinds of tree entries, the file type bits of their modes. */
    private static final int DIRECTORY = 0040000;
    private static final int REGULAR = 0100000;
    private static final int SYMLINK = 0120000;

    /** One entry of a tree object: its mode, the kind its mode says, its name and its object id. */
    private record TreeEntry(int mode, int kind, String name, String oid) {}

    /**
     * The entries of a raw tree object, each {@code <octal mode> <name>NUL<id>} with the id in
     * binary: {@code idLength} bytes, 20 for SHA-1 and 32 for SHA-256.
     */
    private static List<TreeEntry> treeEntries(byte[] raw, int idLength, String commit) {
        List<TreeEntry> out = new ArrayList<>();
        HexFormat hex = HexFormat.of();
        int i = 0;
        while (i < raw.length) {
            int mode = 0;
            int k = i;
            while (k < raw.length && raw[k] != ' ') {
                int digit = raw[k] - '0';
                if (digit < 0 || digit > 7 || mode > 0777777) {
                    throw malformedTree(commit);
                }
                mode = mode * 8 + digit;
                k++;
            }
            int nul = k + 1;
            while (nul < raw.length && raw[nul] != 0) {
                nul++;
            }
            if (k == i || k >= raw.length || nul == k + 1 || nul + 1 + idLength > raw.length) {
                throw malformedTree(commit);
            }
            String name = new String(raw, k + 1, nul - k - 1, StandardCharsets.UTF_8);
            String oid = hex.formatHex(raw, nul + 1, nul + 1 + idLength);
            out.add(new TreeEntry(mode, mode & 0170000, name, oid));
            i = nul + 1 + idLength;
        }
        return out;
    }

    private static IngotException malformedTree(String commit) {
        return new IngotException("cannot read the sources of commit " + abbreviate(commit) + ": a tree object is malformed");
    }

    /** The git mode of a symbolic link. */
    private static final String LINK = "120000";

    /**
     * Why a symbolic link at {@code path} (relative to the package) to {@code target} may reach
     * outside the package, or {@code null} when it stays inside wherever the tree is written
     * (docs/security.md#symbolic-links). A target must be relative, may climb with {@code ..}
     * only before its first name, and may not climb above the package root. A {@code ..} after
     * a name is refused even when it looks inside, because where {@code a/..} leads depends on
     * whether {@code a} is itself a link. What this cannot see, a path of the tree that the
     * file system folds onto a link (a case-insensitive volume), {@link #checkLinks} checks on
     * the written tree.
     */
    static String unsafeLink(String path, String target) {
        if (target.isEmpty()) {
            return "has an empty target";
        }
        if (target.startsWith("/") || target.contains("\\") || target.contains(":") || target.indexOf('\0') >= 0) {
            return "has an absolute target";
        }
        int depth = path.split("/", -1).length - 1;
        boolean named = false;
        for (String segment : target.split("/", -1)) {
            if (segment.equals("..")) {
                if (named) {
                    return "climbs with .. after a name, so where it leads depends on other links";
                }
                depth--;
                if (depth < 0) {
                    return "points outside the package";
                }
            } else if (!segment.isEmpty() && !segment.equals(".")) {
                named = true;
            }
        }
        return null;
    }

    private static IngotException refusedLink(PackageRef ref, String commit, String path, String target, String reason) {
        String where = ref.subdir().isEmpty() ? "" : " (the package is the subdirectory " + ref.subdir() + ")";
        return new IngotException(ref.path() + " at commit " + abbreviate(commit) + " contains the symbolic link " + path + " -> "
                + target + ", which " + reason + where + ". A package may only link to files inside its own tree, which its"
                + " content hash covers (docs/security.md#symbolic-links).");
    }

    /**
     * Checks every symbolic link of {@code tree} as written in {@code root}: its directory is
     * inside {@code root}, at least as deep as its target climbs. {@link #unsafeLink} already
     * holds for each target, so this only differs where the file system folds two paths of
     * the tree into one, such as {@code A} and {@code a} on a case-insensitive volume.
     */
    private static void checkLinks(PackageRef ref, String commit, Tree tree, Path root) {
        Path real = null;
        for (Blob b : tree.blobs()) {
            if (!b.mode().equals(LINK)) {
                continue;
            }
            String target = new String(tree.contents().get(b.oid()), StandardCharsets.UTF_8);
            int climbs = 0;
            for (String segment : target.split("/", -1)) {
                if (!segment.equals("..")) {
                    break;
                }
                climbs++;
            }
            try {
                if (real == null) {
                    real = root.toRealPath();
                }
                Path parent = root.resolve(b.path()).getParent().toRealPath();
                int depth = parent.equals(real) ? 0 : parent.startsWith(real) ? real.relativize(parent).getNameCount() : -1;
                if (depth < climbs) {
                    throw refusedLink(ref, commit, b.path(), target, "points outside the package on this file system");
                }
            } catch (IOException e) {
                throw new IngotException("cannot check the symbolic link " + b.path() + " of " + ref.path() + " in " + root + ": "
                        + e.getMessage(), e);
            }
        }
    }

    /** Writes the tree into {@code dir}; false when another process wrote it first. */
    private boolean write(PackageRef ref, String commit, Tree tree, Path dir) {
        Path tmp = null;
        try {
            Files.createDirectories(dir.getParent());
            tmp = Files.createTempDirectory(dir.getParent(), ".tmp-");
            String what = ref.path() + " at commit " + abbreviate(commit);
            // Regular files first, links last, and never through a link: a name that a file system
            // folds onto a link written earlier cannot carry a later write outside the tree.
            for (Blob b : tree.blobs()) {
                if (!b.mode().equals(LINK)) {
                    Path target = SafeTree.prepare(tmp, b.path(), true, what);
                    store.place(tree.contents().get(b.oid()), tree.digests().get(b.oid()), target, b.mode().equals("100755"));
                }
            }
            for (Blob b : tree.blobs()) {
                if (b.mode().equals(LINK)) {
                    Path target = SafeTree.prepare(tmp, b.path(), true, what);
                    Files.createSymbolicLink(target, Path.of(new String(tree.contents().get(b.oid()), StandardCharsets.UTF_8)));
                }
            }
            // Before the tree is visible under its final name, so a refused tree is never used.
            checkLinks(ref, commit, tree, tmp);
            try {
                HomeFiles.move(tmp, dir, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                HomeFiles.move(tmp, dir);
            }
            tmp = null;
            return true;
        } catch (FileAlreadyExistsException e) {
            // Another process materialized the same tree first; its content is verified on next use.
            return false;
        } catch (IOException e) {
            if (Files.isDirectory(dir)) {
                // The same, where renaming onto a non-empty directory reports another error (ENOTEMPTY).
                return false;
            }
            throw new IngotException("cannot write sources to " + dir + ": " + e.getMessage(), e);
        } finally {
            if (tmp != null) {
                deleteTree(tmp);
            }
        }
    }

    /**
     * What {@link #pruneTrees} did: the trees still present, and how many trees (with their
     * logical size), verification records and temporary directories it deleted.
     */
    public record TreePrune(List<Path> kept, int removed, long bytes, int records, int temporary) {}

    /**
     * The source trees under {@code INGOT_HOME/src}, sorted. A tree is a directory whose name
     * has an {@code @} ({@link #treeName}); links are not followed.
     */
    public List<Path> trees() {
        List<Path> trees = new ArrayList<>();
        walkSources(trees, new ArrayList<>());
        return trees;
    }

    /**
     * Deletes every source tree whose {@link #treeName} is not in {@code keep} and that was
     * written before {@code cutoff}, then every verification record whose tree is gone, and
     * every temporary directory older than {@code cutoff} (left by a process that died while it
     * wrote a tree). A tree written after {@code cutoff} may be one a command is materializing
     * now, before its project's lock exists, so it is kept (docs/store.md, Prune).
     */
    public TreePrune pruneTrees(Set<String> keep, Instant cutoff) {
        Path src = home.resolve(SOURCES);
        List<Path> trees = new ArrayList<>();
        List<Path> temporary = new ArrayList<>();
        walkSources(trees, temporary);
        List<Path> kept = new ArrayList<>();
        int removed = 0;
        long bytes = 0;
        for (Path tree : trees) {
            String name = src.relativize(tree).toString().replace('\\', '/');
            if (keep.contains(name) || !olderThan(tree, cutoff)) {
                kept.add(tree);
                continue;
            }
            long size = size(tree);
            deleteTree(tree);
            if (Files.exists(tree, LinkOption.NOFOLLOW_LINKS)) {
                kept.add(tree);
            } else {
                removed++;
                bytes += size;
            }
        }
        int stale = 0;
        for (Path t : temporary) {
            if (olderThan(t, cutoff)) {
                deleteTree(t);
                stale++;
            }
        }
        return new TreePrune(List.copyOf(kept), removed, bytes, records.removeOrphans(cutoff), stale);
    }

    private void walkSources(List<Path> trees, List<Path> temporary) {
        Path src = home.resolve(SOURCES);
        if (!Files.isDirectory(src, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            Files.walkFileTree(src, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (dir.equals(src)) {
                        return FileVisitResult.CONTINUE;
                    }
                    String name = dir.getFileName().toString();
                    if (name.startsWith(".tmp-")) {
                        temporary.add(dir);
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    if (name.contains("@")) {
                        trees.add(dir);
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new IngotException("cannot list the source trees in " + src + ": " + e.getMessage(), e);
        }
        trees.sort(null);
    }

    private static boolean olderThan(Path p, Instant cutoff) {
        try {
            return Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).lastModifiedTime().toInstant()
                    .isBefore(cutoff);
        } catch (IOException e) {
            return false;
        }
    }

    /** The sum of the sizes of the regular files under {@code root}, without following links. */
    public static long size(Path root) {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.mapToLong(p -> {
                try {
                    BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    return a.isRegularFile() ? a.size() : 0;
                } catch (IOException e) {
                    return 0;
                }
            }).sum();
        } catch (IOException | UncheckedIOException e) {
            return 0;
        }
    }

    /**
     * Deletes a source tree, or one being written. On Windows its files carry the DOS read-only
     * mark, and a hard-linked file shares it with its store entry and every other tree linked to
     * that entry: the mark is cleared on each file only to delete it, and the entry is marked
     * again afterwards (ING-88, {@link HomeFiles#deleteOwned(Path, Path, HomeFiles.Sharing)}).
     */
    private void deleteTree(Path root) {
        delete(root, home == null ? root : home, store::sharing);
    }

    /** Deletes a directory under the home that holds no tree file, such as a mirror being written; git may mark its files read-only. */
    private void deleteQuietly(Path root) {
        delete(root, home == null ? root : home, HomeFiles.ALONE);
    }

    private static void delete(Path root, Path owner, HomeFiles.Sharing sharing) {
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    HomeFiles.deleteOwned(owner, p, sharing);
                } catch (IOException ignored) {
                    // Best effort: a leftover .tmp- directory is ignored by every reader.
                }
            });
        } catch (IOException | UncheckedIOException ignored) {
            // Same as above.
        }
    }

    /**
     * The mirror of {@code ref}, holding {@code commit} when the host has it. The tags are
     * listed first, once per instance, even for a {@code rev} requirement or {@code fetch}: every
     * repository a command reads online is asked once, moved tags are noticed there, and a
     * repository without a mirror gets one from that same fetch. A commit the mirror still lacks
     * (a new release, a revision) is then fetched alone. A commit names its content for good, so
     * a cached one needs nothing more. Offline, the mirror must exist.
     */
    private Path mirrorWith(PackageRef ref, String commit) {
        if (offline) {
            return cachedMirror(ref);
        }
        versions(ref, "fetch");
        Path mirror = mirror(ref);
        if (listed.contains(ref.url()) && !has(mirror, commit)) {
            fetched.computeIfAbsent(ref.url() + " " + commit, k -> new Once<>()).get(() -> fetchCommit(ref, commit));
        }
        return mirror;
    }

    /** Whether {@code mirror} exists and holds {@code commit}, asked through its reader. */
    private boolean has(Path mirror, String commit) {
        if (!Files.isDirectory(mirror)) {
            return false;
        }
        CatFile.GitObject o = readers.read(mirror, r -> r.read(commit + "^{commit}"));
        return o != null && o.type().equals("commit");
    }

    /**
     * Creates the mirror of {@code ref} when there is none, and returns the tags it was created
     * with; empty when a mirror exists. One fetch lists the tags and downloads the snapshot of
     * each tagged commit without its history ({@code --depth=1}). The tree of a fetched commit is
     * complete, which is all the content hash needs (ADR-0004).
     */
    private Optional<Map<String, String>> createMirror(PackageRef ref, String action) {
        url(ref); // refused before any directory is created for it
        Path mirror = mirror(ref);
        if (Files.isDirectory(mirror)) {
            return Optional.empty();
        }
        MirrorLock lock = MirrorLock.acquire(mirror);
        try {
            if (Files.isDirectory(mirror)) {
                // Another process created it while this one waited for the lock.
                return Optional.empty();
            }
            Map<String, String> fetched = create(ref, mirror, action);
            if (fetched == null) {
                String listing = git.check(mirror, List.of("for-each-ref", TAG_FORMAT, "refs/tags")).out();
                tagObjects.put(ref.url(), tagObjectsOf(listing));
                return Optional.of(parseTags(listing));
            }
            tagObjects.put(ref.url(), Map.copyOf(fetched));
            return Optional.of(peel(mirror, fetched));
        } finally {
            lock.close();
        }
    }

    /**
     * Tag name to commit from the objects the creating fetch reported, peeling annotated tags
     * through the mirror's reader ({@code <object>^{}}), as {@code git ls-remote} peels them.
     * An object that does not peel (a tag of a tree or a blob) is kept as fetched.
     */
    private Map<String, String> peel(Path mirror, Map<String, String> fetched) {
        List<String> objects = fetched.values().stream().distinct().toList();
        List<CatFile.GitObject> peeled = readers.read(mirror, r -> r.read(objects.stream().map(o -> o + "^{}").toList()));
        Map<String, String> commits = new HashMap<>();
        for (int i = 0; i < objects.size(); i++) {
            commits.put(objects.get(i), peeled.get(i) == null ? objects.get(i) : peeled.get(i).oid());
        }
        Map<String, String> tags = new LinkedHashMap<>();
        fetched.forEach((tag, object) -> tags.put(tag, commits.get(object)));
        return tags;
    }

    /**
     * Fetches one commit into an existing mirror, holding its lock. A commit a tag of the host
     * names is fetched alone, by its id and without its history: protocol v2 serves it without a
     * round trip to list refs, protocol v0 because the tag advertises it, and it is kept under
     * its tag names so it stays reachable. A commit no tag names (a {@code rev}) is never fetched
     * by id, because hosts that share objects between forks would serve a fork's commit; it gets
     * the fetch Ingot 0.2 did, every branch and tag with full history, and {@link #revision}
     * checks that one of them reaches it. Returns whether the mirror holds the commit; a failure
     * is reported by the caller that reads it.
     */
    private boolean fetchCommit(PackageRef ref, String commit) {
        Path mirror = mirror(ref);
        MirrorLock lock = MirrorLock.acquire(mirror);
        try {
            if (has(mirror, commit)) {
                return true;
            }
            List<String> tags = new ArrayList<>();
            for (TaggedVersion v : versions(ref, "fetch")) {
                if (v.commit().equals(commit)) {
                    tags.add(v.tag());
                }
            }
            if (!tags.isEmpty()) {
                List<String> byId = new ArrayList<>(SNAPSHOT);
                byId.add("--end-of-options");
                byId.add(url(ref));
                // The tag object of an annotated tag, so the mirror keeps its signature (ADR-0022).
                Map<String, String> objects = tagObjects.getOrDefault(ref.url(), Map.of());
                tags.forEach(t -> byId.add("+" + objects.getOrDefault(t, commit) + ":refs/tags/" + t));
                int code = git.run(mirror, byId).exitCode();
                readers.forget(mirror);
                if (code == 0 && has(mirror, commit)) {
                    return true;
                }
            }
            fetchEverything(ref, mirror);
            return has(mirror, commit);
        } finally {
            lock.close();
        }
    }

    /**
     * Fetches every branch and tag of {@code ref} with full history, as Ingot 0.2 did. Used for
     * a commit no tag names (a {@code rev}), which must then be reachable from one of them, and
     * when the host refuses a tagged commit by id. Called with the mirror lock held.
     */
    private void fetchEverything(PackageRef ref, Path mirror) {
        List<String> everything = new ArrayList<>(List.of("fetch", "--quiet", "--force", "--no-write-fetch-head"));
        if (git.run(mirror, List.of("rev-parse", "--is-shallow-repository")).out().strip().equals("true")) {
            everything.add("--unshallow");
        }
        everything.addAll(List.of("--end-of-options", url(ref), "+refs/tags/*:refs/tags/*", "+refs/heads/*:refs/heads/*"));
        git.run(mirror, everything);
        // The shallow boundary and the packs changed; the next read starts a reader that sees them.
        readers.forget(mirror);
    }

    /** A fetch of snapshots: the named objects without history, and no tags followed. */
    private static final List<String> SNAPSHOT = List.of("fetch", "--quiet", "--force", "--no-tags", "--no-write-fetch-head",
            "--depth=1");

    /**
     * Builds the mirror in a temporary directory next to it and renames it into place, so the
     * mirror directory, once it exists, is complete. Called with the mirror lock held, so a
     * temporary directory left for this mirror by a process that died is removed first.
     *
     * <p>The new mirror is a copy of the home's {@linkplain #template() empty repository}, so
     * creating it starts one git process, the fetch (ING-56). That fetch reports the tags it
     * wrote ({@code --porcelain}, git 2.41), which are returned, unpeeled; {@code null} when the
     * git in use cannot report them, and the caller lists the mirror instead. A new mirror holds
     * one pack, so the fetch skips git's automatic maintenance, a process of its own.
     */
    private Map<String, String> create(PackageRef ref, Path mirror, String action) {
        Path parent = mirror.getParent();
        String prefix = mirror.getFileName() + ".tmp-";
        Path template = template(ref, action);
        Path tmp;
        try {
            Files.createDirectories(parent);
            try (Stream<Path> stale = Files.list(parent)) {
                stale.filter(p -> p.getFileName().toString().startsWith(prefix)).forEach(this::deleteQuietly);
            }
            tmp = Files.createTempDirectory(parent, prefix);
        } catch (IOException e) {
            throw new IngotException("cannot create a mirror in " + parent + ": " + e.getMessage(), e);
        }
        try {
            copyTree(template, tmp);
            Map<String, String> fetched = null;
            GitRunner.Result r = null;
            if (porcelain.get()) {
                List<String> fetch = new ArrayList<>(CREATE);
                fetch.add("--porcelain");
                fetch.addAll(List.of("--end-of-options", url(ref), "+refs/tags/*:refs/tags/*"));
                r = git.run(tmp, fetch);
                if (r.exitCode() == 129 && r.stderr().contains("porcelain")) {
                    // git before 2.41: list the mirror once it is created.
                    porcelain.set(false);
                    r = null;
                } else if (r.exitCode() == 0) {
                    fetched = parsePorcelain(r.out());
                }
            }
            if (r == null) {
                List<String> fetch = new ArrayList<>(CREATE);
                fetch.add("--quiet");
                fetch.addAll(List.of("--end-of-options", url(ref), "+refs/tags/*:refs/tags/*"));
                r = git.run(tmp, fetch);
            }
            if (r.exitCode() != 0) {
                // A shallow fetch that matches no ref fails without a message, so a repository
                // without tags (pinned by rev) is told apart from an unreachable one by listing.
                GitRunner.Result list = git.run(null, List.of("ls-remote", "--tags", "--end-of-options", url(ref)));
                if (list.exitCode() != 0) {
                    throw failure(ref, action, list.stderr());
                }
                if (!parseLsRemote(list.out()).isEmpty()) {
                    throw failure(ref, action, r.stderr());
                }
                fetched = porcelain.get() ? Map.of() : null;
            }
            try {
                HomeFiles.move(tmp, mirror, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                HomeFiles.move(tmp, mirror);
            }
            tmp = null;
            return fetched;
        } catch (IOException e) {
            throw new IngotException("cannot create the mirror " + mirror + ": " + e.getMessage(), e);
        } finally {
            if (tmp != null) {
                deleteQuietly(tmp);
            }
        }
    }

    /** The fetch that creates a mirror: {@link #SNAPSHOT} without git's automatic maintenance. */
    private static final List<String> CREATE = List.of("fetch", "--force", "--no-tags", "--no-write-fetch-head", "--depth=1",
            "--no-auto-maintenance");

    /**
     * The tags a {@code git fetch --porcelain} wrote, by name, with the object each names:
     * lines {@code <flag> <old id> <new id> <ref>}. A rejected update ({@code !}) wrote nothing.
     */
    static Map<String, String> parsePorcelain(String output) {
        Map<String, String> tags = new LinkedHashMap<>();
        for (String line : output.split("\n")) {
            String[] f = line.split(" ", 4);
            if (f.length == 4 && !f[0].equals("!") && !f[0].equals("-") && f[3].startsWith("refs/tags/")) {
                tags.put(f[3].substring("refs/tags/".length()), f[2]);
            }
        }
        return tags;
    }

    /** Where the empty repository new mirrors are copied from lives, relative to the home. */
    static final String TEMPLATE = "git/template";

    /**
     * The empty bare repository new mirrors start from, made once per home with
     * {@code git init --bare --template=}: what {@code git init} writes for this file system
     * ({@code HEAD}, {@code config} with the values git found for it, {@code objects},
     * {@code refs}), without the sample hooks and other template files. Built in a temporary
     * directory and renamed into place under its own {@link MirrorLock}, like a mirror.
     */
    private Path template(PackageRef ref, String action) {
        Path template = home.resolve(TEMPLATE);
        if (Files.isRegularFile(template.resolve("HEAD"), LinkOption.NOFOLLOW_LINKS)) {
            return template;
        }
        MirrorLock lock = MirrorLock.acquire(template);
        Path tmp = null;
        try {
            if (Files.isRegularFile(template.resolve("HEAD"), LinkOption.NOFOLLOW_LINKS)) {
                return template;
            }
            // Only ever renamed into place complete; anything else there is damage.
            deleteQuietly(template);
            Files.createDirectories(template.getParent());
            tmp = Files.createTempDirectory(template.getParent(), "template.tmp-");
            GitRunner.Result init = git.run(null, List.of("init", "--bare", "--quiet", "--template=", tmp.toString()));
            if (init.exitCode() != 0) {
                throw failure(ref, action, init.stderr());
            }
            try {
                HomeFiles.move(tmp, template, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                HomeFiles.move(tmp, template);
            }
            tmp = null;
            return template;
        } catch (IOException e) {
            throw new IngotException("cannot create the empty repository " + template + ": " + e.getMessage(), e);
        } finally {
            if (tmp != null) {
                deleteQuietly(tmp);
            }
            lock.close();
        }
    }

    /** Copies the directories and regular files under {@code from} into the existing directory {@code to}. */
    private static void copyTree(Path from, Path to) throws IOException {
        Files.walkFileTree(from, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(to.resolve(from.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (attrs.isRegularFile()) {
                    Files.copy(file, to.resolve(from.relativize(file).toString()), LinkOption.NOFOLLOW_LINKS);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** A warning, held in order when called from a {@link Parallel} batch. */
    private void warn(String message) {
        Parallel.warn(warnings, message);
    }

    /**
     * A value computed once by the first caller; concurrent callers wait for it. A failure is
     * not kept, so the next caller tries again, as a single-threaded cache would.
     */
    private static final class Once<T> {
        // A ReentrantLock, not a monitor: the computation runs git, and before Java 24
        // (JEP 491) a virtual thread that blocks while holding a monitor pins its carrier.
        private final ReentrantLock lock = new ReentrantLock();
        private T value;

        T get(Supplier<T> compute) {
            lock.lock();
            try {
                if (value == null) {
                    value = compute.get();
                }
                return value;
            } finally {
                lock.unlock();
            }
        }
    }

    Path mirror(PackageRef ref) {
        return home.resolve("git").resolve(sha256(ref.url()).substring(0, 16) + ".git");
    }

    /**
     * The URL of {@code ref}, checked before git sees it (ING-71): a URL git would read as an
     * option or a remote helper is refused whoever built the reference.
     */
    private static String url(PackageRef ref) {
        String problem = GitUrl.problem(ref.url());
        if (problem != null) {
            throw new IngotException("refusing the git URL of " + ref.path() + ": " + problem + ". A git URL must be " + GitUrl.FORMS
                    + " (docs/security.md#git-urls).");
        }
        return ref.url();
    }

    /** The URL of {@code ref} as a diagnostic shows it, without any credential (ING-73). */
    private static String shown(PackageRef ref) {
        return GitUrl.redact(ref.url());
    }

    private static IngotException failure(PackageRef ref, String action, String stderr) {
        String lower = stderr.toLowerCase(Locale.ROOT);
        String hint = "";
        if (lower.contains("authentication") || lower.contains("could not read username") || lower.contains("permission denied")
                || lower.contains("repository not found") || lower.contains("terminal prompts disabled")) {
            hint = "\nIngot uses your git credentials. Check that `git ls-remote " + shown(ref) + "` works in a terminal."
                    + "\nFor GitHub over HTTPS run `gh auth setup-git`; for SSH, see docs/manifest.md (url.insteadOf).";
        }
        return new IngotException("cannot " + action + " " + ref.path() + " (" + shown(ref) + "): " + GitUrl.redact(firstLine(stderr)) + hint);
    }

    private static String firstLine(String s) {
        String t = s.strip();
        int nl = t.indexOf('\n');
        return nl < 0 ? t : t.substring(0, nl);
    }

    private static String abbreviate(String commit) {
        return commit.length() > 12 ? commit.substring(0, 12) : commit;
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
