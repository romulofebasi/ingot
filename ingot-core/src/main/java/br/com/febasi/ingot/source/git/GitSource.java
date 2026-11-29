package br.com.febasi.ingot.source.git;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.hash.ContentHash;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.PackageSource;
import br.com.febasi.ingot.source.TaggedVersion;
import br.com.febasi.ingot.source.VerifiedTree;
import br.com.febasi.ingot.version.Version;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Packages from git, through a bare mirror per URL under {@code INGOT_HOME/git} and
 * read-only source trees under {@code INGOT_HOME/src} (docs/architecture.md, Caches).
 *
 * <p>Tags come from {@code git ls-remote}, so they reflect the server now; when the server
 * cannot be reached and a mirror exists, the mirror's tags are used with a warning.
 *
 * <p>The {@link #offline()} view reads the mirrors only: it never runs {@code ls-remote},
 * {@code fetch} or {@code clone}, and it fails for a repository that has no mirror yet.
 *
 * <p>Every tree {@link #materialize} hashes is recorded under {@code INGOT_HOME/verified}, and
 * {@link #verifiedTree} answers from those records without reading the tree or running git.
 * The {@link #verifying()} view ignores the records, so every tree is hashed again.
 */
public final class GitSource implements PackageSource {
    private final Path home;
    private final GitRunner git;
    private final Consumer<String> warnings;
    private final Map<String, List<TaggedVersion>> versions = new ConcurrentHashMap<>();
    private final Set<String> fetched = ConcurrentHashMap.newKeySet();
    private final boolean offline;
    private final boolean trustRecords;
    private final TreeRecords records;

    public GitSource(Path home, GitRunner git, Consumer<String> warnings) {
        this(home, git, warnings, false, true);
    }

    private GitSource(Path home, GitRunner git, Consumer<String> warnings, boolean offline, boolean trustRecords) {
        this.home = home;
        this.git = git;
        this.warnings = warnings;
        this.offline = offline;
        this.trustRecords = trustRecords;
        this.records = new TreeRecords(home);
    }

    /**
     * A view of this source that never trusts a verification record: every tree is hashed from
     * the mirror and on disk again, as {@code --verify} asks. Fresh records are still written.
     */
    public GitSource verifying() {
        return trustRecords ? new GitSource(home, git, warnings, offline, false) : this;
    }

    @Override
    public List<TaggedVersion> versions(PackageRef ref) {
        return versions.computeIfAbsent(ref.url(), url -> offline ? toVersions(mirrorTags(cachedMirror(ref))) : listTags(ref));
    }

    @Override
    public boolean cached(PackageRef ref, String commit) {
        Path mirror = mirror(ref);
        return Files.isDirectory(mirror) && git.run(mirror, List.of("cat-file", "-e", commit + "^{commit}")).exitCode() == 0;
    }

    @Override
    public Optional<PackageSource> offline() {
        return Optional.of(offline ? this : new GitSource(home, git, warnings, true, trustRecords));
    }

    /**
     * Answers from the verification record of the tree when the mirror and the tree directory
     * are still there; see {@link TreeRecords} for what is compared.
     */
    @Override
    public Optional<VerifiedTree> verifiedTree(PackageRef ref, String label, String commit, String hash) {
        if (!trustRecords || !Files.isDirectory(mirror(ref))) {
            return Optional.empty();
        }
        return records.read(ref, commit, hash, treeDirectory(ref, label, commit));
    }

    private Path treeDirectory(PackageRef ref, String label, String commit) {
        return home.resolve("src").resolve(ref.path() + "@" + label + "-" + commit.substring(0, 12));
    }

    private Path cachedMirror(PackageRef ref) {
        Path mirror = mirror(ref);
        if (!Files.isDirectory(mirror)) {
            throw new IngotException(ref.path() + " (" + ref.url() + ") is not in the cache " + home
                    + "; run the command again with the network available");
        }
        return mirror;
    }

    private List<TaggedVersion> listTags(PackageRef ref) {
        GitRunner.Result r = git.run(null, List.of("ls-remote", "--tags", ref.url()));
        Map<String, String> tags;
        if (r.exitCode() == 0) {
            tags = parseLsRemote(r.out());
        } else {
            Path mirror = mirror(ref);
            if (!Files.isDirectory(mirror)) {
                throw failure(ref, "list the tags of", r.stderr());
            }
            warnings.accept("cannot reach " + ref.url() + " (" + firstLine(r.stderr()) + "); using the tags cached in " + mirror);
            tags = mirrorTags(mirror);
        }
        return toVersions(tags);
    }

    private static List<TaggedVersion> toVersions(Map<String, String> tags) {
        List<TaggedVersion> out = new ArrayList<>();
        for (Map.Entry<String, String> e : tags.entrySet()) {
            Version.fromTag(e.getKey()).ifPresent(v -> out.add(new TaggedVersion(v, e.getKey(), e.getValue())));
        }
        out.sort(Comparator.comparing(TaggedVersion::version));
        return List.copyOf(out);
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
        GitRunner.Result r = git.check(mirror, List.of("for-each-ref", "--format=%(refname:strip=2) %(objectname) %(*objectname)", "refs/tags"));
        Map<String, String> tags = new LinkedHashMap<>();
        for (String line : r.out().split("\n")) {
            String[] f = line.trim().split(" ");
            if (f.length >= 2) {
                tags.put(f[0], f.length == 3 && !f[2].isEmpty() ? f[2] : f[1]);
            }
        }
        return tags;
    }

    @Override
    public String revision(PackageRef ref, String commit) {
        Path mirror = fetch(ref);
        if (git.run(mirror, List.of("cat-file", "-e", commit + "^{commit}")).exitCode() != 0) {
            throw new IngotException("commit " + commit + " of " + ref.path() + " was not found in " + ref.url()
                    + " (it must be reachable from a branch or tag)");
        }
        return commit;
    }

    @Override
    public Manifest manifest(PackageRef ref, String commit) {
        Path mirror = fetch(ref);
        GitRunner.Result r = git.run(mirror, List.of("cat-file", "blob", commit + ":" + ManifestParser.FILE_NAME));
        if (r.exitCode() != 0) {
            revision(ref, commit);
            throw new IngotException(ref.path() + " is not an Ingot package: there is no " + ManifestParser.FILE_NAME
                    + " at commit " + abbreviate(commit));
        }
        return ManifestParser.parse(manifestLabel(ref, commit), r.out());
    }

    static String manifestLabel(PackageRef ref, String commit) {
        return ref.path() + "@" + abbreviate(commit) + "/" + ManifestParser.FILE_NAME;
    }

    @Override
    public Materialized materialize(PackageRef ref, String label, String commit) {
        Path mirror = fetch(ref);
        Path dir = treeDirectory(ref, label, commit);
        Tree tree = readTree(mirror, commit);
        String hash = tree.hash();
        if (Files.isDirectory(dir)) {
            String onDisk = ContentHash.ofDirectory(dir);
            if (!onDisk.equals(hash)) {
                throw new IngotException("the cached sources in " + dir + " do not match commit " + abbreviate(commit)
                        + " of " + ref.path() + ". Delete that directory and run the command again.");
            }
            record(ref, commit, hash, dir, tree);
            return new Materialized(dir, hash);
        }
        if (write(tree, dir)) {
            record(ref, commit, hash, dir, tree);
        }
        return new Materialized(dir, hash);
    }

    /** Records a tree that was just hashed; a tree without a manifest is not a package and is not recorded. */
    private void record(PackageRef ref, String commit, String hash, Path dir, Tree tree) {
        for (Blob b : tree.blobs()) {
            if (b.path().equals(ManifestParser.FILE_NAME) && !b.mode().equals("120000")) {
                records.write(ref, commit, hash, dir, tree.contents().get(b.oid()));
                return;
            }
        }
    }

    private record Blob(String mode, String oid, String path) {}

    private record Tree(List<Blob> blobs, Map<String, byte[]> contents) {
        String hash() {
            ContentHash h = new ContentHash();
            for (Blob b : blobs) {
                h.add(b.path(), contents.get(b.oid()));
            }
            return h.value();
        }
    }

    private Tree readTree(Path mirror, String commit) {
        GitRunner.Result ls = git.check(mirror, List.of("ls-tree", "-r", "-z", "--full-tree", commit));
        List<Blob> blobs = new ArrayList<>();
        for (String entry : ls.out().split("\0")) {
            if (entry.isEmpty()) {
                continue;
            }
            int tab = entry.indexOf('\t');
            String[] meta = entry.substring(0, tab).split(" ");
            // Submodules ("commit" entries) are not part of a package's sources.
            if (meta[1].equals("blob")) {
                blobs.add(new Blob(meta[0], meta[2], entry.substring(tab + 1)));
            }
        }
        StringBuilder request = new StringBuilder();
        for (Blob b : blobs) {
            request.append(b.oid()).append('\n');
        }
        GitRunner.Result cat = git.run(mirror, List.of("cat-file", "--batch"), request.toString().getBytes(StandardCharsets.US_ASCII));
        if (cat.exitCode() != 0) {
            throw new IngotException("cannot read the sources of commit " + abbreviate(commit) + ": " + cat.stderr());
        }
        Map<String, byte[]> contents = new HashMap<>();
        byte[] out = cat.stdout();
        int i = 0;
        while (i < out.length) {
            int nl = indexOf(out, (byte) '\n', i);
            String[] header = new String(out, i, nl - i, StandardCharsets.US_ASCII).split(" ");
            if (header.length != 3) {
                throw new IngotException("unexpected output from git cat-file: " + String.join(" ", header));
            }
            int size = Integer.parseInt(header[2]);
            byte[] content = new byte[size];
            System.arraycopy(out, nl + 1, content, 0, size);
            contents.put(header[0], content);
            i = nl + 1 + size + 1;
        }
        return new Tree(blobs, contents);
    }

    /** Writes the tree into {@code dir}; false when another process wrote it first. */
    private boolean write(Tree tree, Path dir) {
        Path tmp = null;
        try {
            Files.createDirectories(dir.getParent());
            tmp = Files.createTempDirectory(dir.getParent(), ".tmp-");
            for (Blob b : tree.blobs()) {
                Path target = tmp.resolve(b.path());
                Files.createDirectories(target.getParent());
                byte[] content = tree.contents().get(b.oid());
                if (b.mode().equals("120000")) {
                    Files.createSymbolicLink(target, Path.of(new String(content, StandardCharsets.UTF_8)));
                    continue;
                }
                Files.write(target, content);
                readOnly(target, b.mode().equals("100755"));
            }
            try {
                Files.move(tmp, dir, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, dir);
            }
            tmp = null;
            return true;
        } catch (FileAlreadyExistsException e) {
            // Another process materialized the same tree first; its content is verified on next use.
            return false;
        } catch (IOException e) {
            throw new IngotException("cannot write sources to " + dir + ": " + e.getMessage(), e);
        } finally {
            if (tmp != null) {
                deleteQuietly(tmp);
            }
        }
    }

    private static void readOnly(Path file, boolean executable) throws IOException {
        if (!file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            return;
        }
        EnumSet<PosixFilePermission> perms = EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.GROUP_READ,
                PosixFilePermission.OTHERS_READ);
        if (executable) {
            perms.add(PosixFilePermission.OWNER_EXECUTE);
            perms.add(PosixFilePermission.GROUP_EXECUTE);
            perms.add(PosixFilePermission.OTHERS_EXECUTE);
        }
        Files.setPosixFilePermissions(file, perms);
    }

    private static void deleteQuietly(Path root) {
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best effort: a leftover .tmp- directory is ignored by every reader.
                }
            });
        } catch (IOException ignored) {
            // Same as above.
        }
    }

    /** Ensures the mirror exists and has been fetched once in this process; offline, only that it exists. */
    private Path fetch(PackageRef ref) {
        if (offline) {
            return cachedMirror(ref);
        }
        Path mirror = mirror(ref);
        if (fetched.contains(ref.url())) {
            return mirror;
        }
        synchronized (this) {
            if (fetched.contains(ref.url())) {
                return mirror;
            }
            boolean existed = Files.isDirectory(mirror);
            if (!existed) {
                try {
                    Files.createDirectories(mirror.getParent());
                } catch (IOException e) {
                    throw new IngotException("cannot create " + mirror.getParent() + ": " + e.getMessage(), e);
                }
                git.check(null, List.of("init", "--bare", "--quiet", mirror.toString()));
            }
            GitRunner.Result r = git.run(mirror, List.of("fetch", "--quiet", "--force", "--no-write-fetch-head", ref.url(),
                    "+refs/tags/*:refs/tags/*", "+refs/heads/*:refs/heads/*"));
            if (r.exitCode() != 0) {
                if (!existed) {
                    deleteQuietly(mirror);
                    throw failure(ref, "fetch", r.stderr());
                }
                warnings.accept("cannot fetch " + ref.url() + " (" + firstLine(r.stderr()) + "); using the cached mirror");
            }
            fetched.add(ref.url());
            return mirror;
        }
    }

    Path mirror(PackageRef ref) {
        return home.resolve("git").resolve(sha256(ref.url()).substring(0, 16) + ".git");
    }

    private static IngotException failure(PackageRef ref, String action, String stderr) {
        String lower = stderr.toLowerCase(Locale.ROOT);
        String hint = "";
        if (lower.contains("authentication") || lower.contains("could not read username") || lower.contains("permission denied")
                || lower.contains("repository not found") || lower.contains("terminal prompts disabled")) {
            hint = "\nIngot uses your git credentials. Check that `git ls-remote " + ref.url() + "` works in a terminal."
                    + "\nFor GitHub over HTTPS run `gh auth setup-git`; for SSH, see docs/manifest.md (url.insteadOf).";
        }
        return new IngotException("cannot " + action + " " + ref.path() + " (" + ref.url() + "): " + firstLine(stderr) + hint);
    }

    private static String firstLine(String s) {
        String t = s.strip();
        int nl = t.indexOf('\n');
        return nl < 0 ? t : t.substring(0, nl);
    }

    private static String abbreviate(String commit) {
        return commit.length() > 12 ? commit.substring(0, 12) : commit;
    }

    private static int indexOf(byte[] a, byte b, int from) {
        for (int i = from; i < a.length; i++) {
            if (a[i] == b) {
                return i;
            }
        }
        throw new IngotException("truncated output from git cat-file");
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
