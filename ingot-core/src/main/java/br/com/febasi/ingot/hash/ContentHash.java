package br.com.febasi.ingot.hash;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

/**
 * The content hash of a source tree (ADR-0004, docs/lockfile.md):
 *
 * <pre>
 * sha256( for each file sorted by UTF-8 path bytes: path NUL hex(sha256(content)) LF )
 * </pre>
 *
 * It depends on file contents only, so a git checkout, a vendored copy and an exported
 * bundle of the same commit have the same hash. A symbolic link contributes its target.
 */
public final class ContentHash {
    public static final String PREFIX = "sha256:";

    private record File(byte[] path, String digest) {}

    private final List<File> files = new ArrayList<>();

    /** Adds a file. {@code path} uses '/' separators and is relative to the tree root. */
    public ContentHash add(String path, byte[] content) {
        files.add(new File(path.getBytes(StandardCharsets.UTF_8), hex(sha256(content))));
        return this;
    }

    /**
     * Adds a file whose content digest is already known, as {@code hex(sha256(content))}. The
     * result is the same as {@link #add} with that content.
     */
    public ContentHash addDigest(String path, String hexDigest) {
        files.add(new File(path.getBytes(StandardCharsets.UTF_8), hexDigest));
        return this;
    }

    /** {@code hex(sha256(content))}: the per-file digest the content hash is built from. */
    public static String fileDigest(byte[] content) {
        return hex(sha256(content));
    }

    /** The hash, as {@code sha256:<64 hex digits>}. */
    public String value() {
        List<File> sorted = new ArrayList<>(files);
        sorted.sort((a, b) -> Arrays.compareUnsigned(a.path(), b.path()));
        MessageDigest md = digest();
        for (File f : sorted) {
            md.update(f.path());
            md.update((byte) 0);
            md.update(f.digest().getBytes(StandardCharsets.US_ASCII));
            md.update((byte) '\n');
        }
        return PREFIX + hex(md.digest());
    }

    /** Hashes a directory on disk the same way a git tree is hashed. */
    public static String ofDirectory(Path root) {
        ContentHash hash = new ContentHash();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                String rel = root.relativize(p).toString().replace('\\', '/');
                if (Files.isSymbolicLink(p)) {
                    hash.add(rel, linkTarget(p).getBytes(StandardCharsets.UTF_8));
                } else if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                    hash.add(rel, Files.readAllBytes(p));
                }
            }
        } catch (IOException | UncheckedIOException e) {
            throw new IngotException("cannot hash " + root + ": " + e.getMessage(), e);
        }
        return hash.value();
    }

    /**
     * The target of the link {@code p} as git records it, with {@code /}. Windows stores a link
     * created from {@code a/b} as {@code a\b} (ING-65); a target with a backslash of its own is
     * refused before any tree is written (docs/security.md#symbolic-links), so on Windows every
     * backslash read back is a separator.
     */
    static String linkTarget(Path p) throws IOException {
        String target = Files.readSymbolicLink(p).toString();
        return p.getFileSystem().getSeparator().equals("\\") ? target.replace('\\', '/') : target;
    }

    static byte[] sha256(byte[] content) {
        return digest().digest(content);
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
    }

    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }
}
