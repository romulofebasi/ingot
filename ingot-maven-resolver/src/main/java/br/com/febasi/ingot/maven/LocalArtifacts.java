package br.com.febasi.ingot.maven;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The artifacts of {@code $INGOT_HOME/maven/repository}, Maven Resolver's local repository in
 * the {@code maven2} layout, and their verification (docs/maven-artifacts.md#the-local-repository).
 *
 * <p>A file is trusted only when its SHA-256 equals the locked hash. As for source trees
 * (docs/lockfile.md, "Verify once"), the hash is computed once and recorded in
 * {@code $INGOT_HOME/maven/verified/}, keyed by the file and the hash, with the file's size,
 * modification time and identity; a later command hashes the file again only when one of those
 * changed or {@code verify} is asked.
 */
final class LocalArtifacts {
    private static final String RECORD = "ingot.maven.verified 1";
    /** What a coordinate part may hold in a lock key: Maven's own characters, never a path separator. */
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9._-]+");

    private final Path repository;
    private final Path verified;

    LocalArtifacts(Path mavenHome) {
        this.repository = mavenHome.resolve("repository").toAbsolutePath().normalize();
        this.verified = mavenHome.resolve("verified");
    }

    Path repository() {
        return repository;
    }

    /** The file of a lock key ({@code group:artifact[:extension[:classifier]]}) and version. */
    Path file(String key, String version) {
        String[] p = key.split(":", -1);
        if (p.length < 2 || p.length > 4) {
            throw new IngotException("ingot.lock has an invalid [[maven]] artifact \"" + key + "\"");
        }
        String extension = p.length > 2 ? p[2] : "jar";
        String classifier = p.length > 3 ? p[3] : "";
        for (String part : List.of(p[0], p[1], version, extension)) {
            if (!SAFE.matcher(part).matches() || part.startsWith(".") || part.endsWith(".") || part.contains("..")) {
                throw new IngotException("ingot.lock has an invalid [[maven]] entry \"" + key + "\" " + version);
            }
        }
        if (!classifier.isEmpty() && !SAFE.matcher(classifier).matches()) {
            throw new IngotException("ingot.lock has an invalid [[maven]] entry \"" + key + "\" " + version);
        }
        String name = p[1] + "-" + version + (classifier.isEmpty() ? "" : "-" + classifier) + "." + extension;
        Path file = repository.resolve(p[0].replace('.', '/')).resolve(p[1]).resolve(version).resolve(name).normalize();
        if (!file.startsWith(repository)) {
            throw new IngotException("ingot.lock has an invalid [[maven]] entry \"" + key + "\" " + version);
        }
        return file;
    }

    /** The lock key of an artifact. */
    static String key(String group, String artifact, String extension, String classifier) {
        if (extension.equals("jar") && classifier.isEmpty()) {
            return group + ":" + artifact;
        }
        return group + ":" + artifact + ":" + extension + (classifier.isEmpty() ? "" : ":" + classifier);
    }

    /**
     * Whether {@code file} holds the bytes of {@code hash}: from its verification record when
     * the file did not change since, else by hashing it, after which the record is written.
     */
    boolean matches(Path file, String hash, boolean verify) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        Path record = record(file, hash);
        String state = state(file);
        if (!verify && state.equals(read(record))) {
            return true;
        }
        if (!hash.equals(sha256(file))) {
            return false;
        }
        file.toFile().setReadOnly();
        write(record, state(file));
        return true;
    }

    /** The SHA-256 of a file, as {@code sha256:<hex>}, and records it as verified. */
    String hashAndRecord(Path file) {
        String hash = sha256(file);
        file.toFile().setReadOnly();
        write(record(file, hash), state(file));
        return hash;
    }

    static String sha256(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            return "sha256:" + HexFormat.of().formatHex(md.digest());
        } catch (IOException e) {
            throw new IngotException("cannot hash " + file + ": " + e.getMessage(), e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
    }

    /** Deletes a file that failed its check, so that nothing uses it again. */
    static void discard(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            throw new IngotException(file + " does not match ingot.lock and cannot be deleted: " + e.getMessage(), e);
        }
    }

    private Path record(Path file, String hash) {
        byte[] key = (file.toAbsolutePath().normalize() + "\n" + hash).getBytes(StandardCharsets.UTF_8);
        try {
            return verified.resolve(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key)).substring(0, 32));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
    }

    /** What a record holds: the file's size, modification time and identity. */
    private static String state(Path file) {
        try {
            BasicFileAttributes a = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return RECORD + "\n" + a.size() + "\n" + a.lastModifiedTime().toMillis() + "\n" + Objects.toString(a.fileKey(), "") + "\n";
        } catch (IOException e) {
            return "";
        }
    }

    private static String read(Path record) {
        try {
            return Files.readString(record, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    private void write(Path record, String state) {
        try {
            Files.createDirectories(verified);
            Path tmp = Files.createTempFile(verified, ".record", ".tmp");
            Files.writeString(tmp, state, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, record, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, record, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            // A missing record only means the file is hashed again next time.
        }
    }
}
