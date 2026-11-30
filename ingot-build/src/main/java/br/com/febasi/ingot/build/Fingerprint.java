package br.com.febasi.ingot.build;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

/**
 * What decides whether a compile step runs again (docs/standalone.md#incremental-builds): a
 * SHA-256 over the recipe (JDK, options, {@code --release}, main class), the content of every
 * source and resource file with its relative name, and every class path entry by path, size and
 * modification time. Class path entries are either immutable (the output cache and the Maven
 * repository name them by content or version) or jars this build writes only when their bytes
 * change, so their stamp changes exactly when their content does.
 */
final class Fingerprint {
    /** Names the format; change it whenever what is hashed or its meaning changes. */
    private static final String DOMAIN = "ingot.build fingerprint 1\n";

    private final MessageDigest digest;

    Fingerprint() {
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
        line(DOMAIN);
    }

    Fingerprint line(String text) {
        digest.update((text + "\n").getBytes(StandardCharsets.UTF_8));
        return this;
    }

    /** Every regular file under {@code dir} (absent is empty), by relative name and content. */
    Fingerprint tree(String label, Path dir) {
        line("tree " + label);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return this;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)).sorted().toList()) {
                byte[] content = Files.readAllBytes(p);
                line("file " + dir.relativize(p).toString().replace('\\', '/') + " " + content.length);
                digest.update(content);
            }
        } catch (IOException | UncheckedIOException e) {
            throw new IngotException("cannot read " + dir + ": " + e.getMessage(), e);
        }
        return this;
    }

    /** Each entry by path, size and modification time; a directory by the same for every file in it. */
    Fingerprint classpath(String label, List<Path> entries) {
        line("classpath " + label);
        for (Path p : entries) {
            if (Files.isDirectory(p)) {
                try (Stream<Path> walk = Files.walk(p)) {
                    for (Path f : walk.filter(Files::isRegularFile).sorted().toList()) {
                        stamp(f);
                    }
                } catch (IOException | UncheckedIOException e) {
                    throw new IngotException("cannot read " + p + ": " + e.getMessage(), e);
                }
            } else {
                stamp(p);
            }
        }
        return this;
    }

    private void stamp(Path p) {
        try {
            BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class);
            line("entry " + p.toAbsolutePath() + " " + a.size() + " " + a.lastModifiedTime().toMillis());
        } catch (IOException e) {
            line("entry " + p.toAbsolutePath() + " missing");
        }
    }

    String hex() {
        return HexFormat.of().formatHex(digest.digest());
    }
}
