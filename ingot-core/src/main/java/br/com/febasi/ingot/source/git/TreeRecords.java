package br.com.febasi.ingot.source.git;

import br.com.febasi.ingot.HomeFiles;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.PackageRef;
import br.com.febasi.ingot.source.VerifiedTree;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Verification records under {@code INGOT_HOME/verified}: one small file per source tree that
 * {@link GitSource#materialize} hashed, keyed by package path, commit and content hash
 * (docs/lockfile.md, "Verify once").
 *
 * <p>A record holds the key, the tree directory relative to the home, the identity and
 * modification time of that directory, the manifest read from the verified tree, and a
 * checksum over all of it. Reading one opens no file of the tree: it compares the record
 * with the request and the directory's attributes. Anything that does not match, cannot be
 * read or fails its checksum is ignored, so the caller hashes the tree again. Records are
 * written to a temporary file and renamed into place.
 *
 * <p>A tree written by {@code ingot store import} from a cache directory (ING-33) has no
 * mirror: its record is written in format 2, which adds {@code origin cache}, and only such a
 * record is trusted without the mirror (docs/cache.md). Such a tree holds regular files only,
 * as every bundle does. A tree verified from a mirror is recorded in format 3, the fields of
 * format 1 after its symbolic links were checked (ING-45).
 */
final class TreeRecords {
    /**
     * A tree verified from a mirror whose symbolic links were checked (ING-45). Format 1, written
     * by earlier releases without that check, is no longer trusted: such a tree is hashed and
     * checked once more and its record written again.
     */
    private static final String FORMAT = "ingot.verified/3";
    /** Format 1 plus an {@code origin} line: the tree came from a cache directory, not from a mirror. */
    private static final String IMPORTED = "ingot.verified/2";
    private static final String ORIGIN = "origin cache";
    private static final List<String> FIELDS = List.of("path", "commit", "hash", "directory", "identity", "modified", "manifest");

    private final Path home;
    private final Path dir;

    TreeRecords(Path home) {
        this.home = home;
        this.dir = home.resolve("verified");
    }

    /**
     * The recorded tree, when the record matches every field and the directory is the same one.
     * Without {@code mirror} (the package has no mirror in this home), only a record of a tree
     * imported from a cache directory is trusted.
     */
    Optional<VerifiedTree> read(PackageRef ref, String commit, String hash, Path tree, boolean mirror) {
        Path file = file(ref, commit, hash);
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
        int check = text.lastIndexOf("check ");
        if (check < 0 || !text.equals(text.substring(0, check) + "check " + sha256(text.substring(0, check)) + "\n")) {
            return Optional.empty();
        }
        String[] lines = text.substring(0, check).split("\n", -1);
        boolean imported = lines[0].equals(IMPORTED);
        int size = FIELDS.size() + (imported ? 3 : 2);
        if (lines.length != size || !(imported || lines[0].equals(FORMAT)) || !lines[lines.length - 1].isEmpty()
                || (imported && !lines[lines.length - 2].equals(ORIGIN)) || !(mirror || imported)) {
            return Optional.empty();
        }
        String[] values = new String[FIELDS.size()];
        for (int i = 0; i < FIELDS.size(); i++) {
            String prefix = FIELDS.get(i) + " ";
            if (!lines[i + 1].startsWith(prefix)) {
                return Optional.empty();
            }
            values[i] = lines[i + 1].substring(prefix.length());
        }
        if (imported && firstLink(tree).isPresent()) {
            // A cache entry holds regular files only; a tree with a link was not written from one (ING-45).
            return Optional.empty();
        }
        Optional<String[]> now = identity(tree);
        if (now.isEmpty() || !values[0].equals(ref.path()) || !values[1].equals(commit) || !values[2].equals(hash)
                || !values[3].equals(relative(tree)) || !values[4].equals(now.get()[0]) || !values[5].equals(now.get()[1])) {
            return Optional.empty();
        }
        try {
            String manifest = new String(Base64.getDecoder().decode(values[6]), StandardCharsets.UTF_8);
            Manifest m = ManifestParser.parse(GitSource.manifestLabel(ref, commit), manifest);
            return Optional.of(new VerifiedTree(new Materialized(tree, hash), m));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** The first symbolic link below {@code tree}, without following any; empty when there is none or it cannot be read. */
    static Optional<Path> firstLink(Path tree) {
        try (Stream<Path> walk = Files.walk(tree)) {
            return walk.filter(Files::isSymbolicLink).findFirst();
        } catch (IOException | RuntimeException e) {
            return Optional.of(tree);
        }
    }

    /**
     * Records that {@code tree} was just verified to have content hash {@code hash}. A record
     * that cannot be written only costs a hash on the next run, so failures are ignored.
     */
    void write(PackageRef ref, String commit, String hash, Path tree, byte[] manifest) {
        write(ref, commit, hash, tree, manifest, false);
    }

    /** {@link #write(PackageRef, String, String, Path, byte[])}; {@code imported} marks a tree from a cache directory. */
    void write(PackageRef ref, String commit, String hash, Path tree, byte[] manifest, boolean imported) {
        Optional<String[]> id = identity(tree);
        if (id.isEmpty()) {
            return;
        }
        StringBuilder body = new StringBuilder(imported ? IMPORTED : FORMAT).append('\n');
        String[] values = {ref.path(), commit, hash, relative(tree), id.get()[0], id.get()[1],
                Base64.getEncoder().encodeToString(manifest)};
        for (int i = 0; i < FIELDS.size(); i++) {
            if (values[i].indexOf('\n') >= 0) {
                return;
            }
            body.append(FIELDS.get(i)).append(' ').append(values[i]).append('\n');
        }
        if (imported) {
            body.append(ORIGIN).append('\n');
        }
        String text = body + "check " + sha256(body.toString()) + "\n";
        Path tmp = null;
        try {
            Files.createDirectories(dir);
            tmp = Files.createTempFile(dir, ".tmp-", "");
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            HomeFiles.move(tmp, file(ref, commit, hash), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            tmp = null;
        } catch (IOException | RuntimeException e) {
            // Best effort, as documented above.
        } finally {
            if (tmp != null) {
                try {
                    HomeFiles.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // A leftover .tmp- file is never read as a record.
                }
            }
        }
    }

    /**
     * Deletes every record whose tree directory no longer exists or that cannot be read, and
     * every temporary file older than {@code cutoff}. Such a record is ignored by {@link #read}
     * anyway; this only reclaims the space after trees are pruned. Returns the records deleted.
     */
    int removeOrphans(Instant cutoff) {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return 0;
        }
        int removed = 0;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                try {
                    BasicFileAttributes a = Files.readAttributes(f, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    boolean stale;
                    if (f.getFileName().toString().startsWith(".tmp-")) {
                        stale = a.lastModifiedTime().toInstant().isBefore(cutoff);
                    } else {
                        stale = !a.isRegularFile() || directory(Files.readString(f, StandardCharsets.UTF_8))
                                .map(d -> !Files.isDirectory(home.resolve(d), LinkOption.NOFOLLOW_LINKS)).orElse(true);
                    }
                    if (stale && HomeFiles.deleteIfExists(f)) {
                        removed++;
                    }
                } catch (IOException | RuntimeException e) {
                    // Best effort: a record left behind is never trusted without its tree.
                }
            }
        } catch (IOException e) {
            return removed;
        }
        return removed;
    }

    /** The {@code directory} field of a record's text. */
    private static Optional<String> directory(String text) {
        for (String line : text.split("\n")) {
            if (line.startsWith("directory ")) {
                String d = line.substring("directory ".length());
                return d.isEmpty() || d.startsWith("/") || d.contains("..") ? Optional.empty() : Optional.of(d);
            }
        }
        return Optional.empty();
    }

    private Path file(PackageRef ref, String commit, String hash) {
        return dir.resolve(sha256(ref.path() + "\n" + commit + "\n" + hash).substring("sha256:".length(), "sha256:".length() + 40));
    }

    private String relative(Path tree) {
        return home.relativize(tree).toString().replace('\\', '/');
    }

    /**
     * The file key and modification time of {@code tree}, read without following links. A tree
     * directory that was deleted and created again, or replaced by a link, has a different
     * identity, and adding or removing an entry at its top level changes its modification time.
     */
    private static Optional<String[]> identity(Path tree) {
        try {
            BasicFileAttributes a = Files.readAttributes(tree, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!a.isDirectory()) {
                return Optional.empty();
            }
            return Optional.of(new String[] {Objects.toString(a.fileKey(), "-"), a.lastModifiedTime().toString()});
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    private static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return "sha256:" + HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
    }
}
