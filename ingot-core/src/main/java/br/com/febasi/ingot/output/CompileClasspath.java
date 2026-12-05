package br.com.febasi.ingot.output;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The class path a host build compiled a package against, as it enters the package's effective
 * key (ING-74, ADR-0032, {@link OutputCache#effective}). One line per entry, in one canonical
 * format and order shared by every bridge and by the key computed from {@code ingot.lock}
 * ({@link OutputCache#pinned}):
 *
 * <ul>
 *   <li>{@code package <group:name:version> <key>}: a package of the output cache, by the key of
 *       its entry, which already covers what that package was compiled against;
 *   <li>{@code maven <artifact> <version> sha256:<hex>}: a Maven artifact as the host resolved it,
 *       {@code artifact} written as in {@code ingot.lock} ({@code group:artifact}, then
 *       {@code :extension[:classifier]} for other than a plain jar), with the SHA-256 of its file;
 *   <li>{@code file sha256:<hex>}: anything else, such as a project of the host build or a file
 *       added to the class path by hand, by the SHA-256 of its content (a file, or a directory
 *       tree: every regular file's relative path and SHA-256, sorted). Neither its path nor its
 *       name enters the key.
 * </ul>
 *
 * The lines are sorted: {@code package} lines first, then {@code maven}, then {@code file}, each
 * group in plain string order ({@link #ORDER}). The files keep the order the host gave, for
 * {@code javac}. An entry that does not exist is left out of both: it adds nothing to a compile.
 * The host passes the class path it resolved; Ingot never resolves it again (ADR-0006).
 */
public final class CompileClasspath {
    /** A key of the output cache. */
    static final Pattern KEY = Pattern.compile("[0-9a-f]{64}");

    private static final String HASH = "sha256:[0-9a-f]{64}";

    /** Every line a class path may hold; anything else is refused before it names a file or a key. */
    static final Pattern LINE = Pattern.compile("package [^\\s/\\\\]+ [0-9a-f]{64}|maven [^\\s/\\\\]+ [^\\s/\\\\]+ " + HASH
            + "|file " + HASH);

    /** The canonical order of the lines: package, maven, file, then string order. */
    static final Comparator<String> ORDER = Comparator.comparingInt(CompileClasspath::rank).thenComparing(Comparator.naturalOrder());

    private final List<Path> files = new ArrayList<>();
    private final List<String> lines = new ArrayList<>();

    private static int rank(String line) {
        return line.startsWith("package ") ? 0 : line.startsWith("maven ") ? 1 : 2;
    }

    /** A Maven artifact; its file is hashed here. */
    public CompileClasspath maven(String artifact, String version, Path file) {
        if (!Files.exists(file)) {
            return this;
        }
        return maven(artifact, version, file, "sha256:" + hash(file));
    }

    /**
     * A Maven artifact whose SHA-256 the host already checked, such as one recorded in
     * {@code ingot.lock}.
     *
     * @param sha256 {@code sha256:<hex>}
     */
    public CompileClasspath maven(String artifact, String version, Path file, String sha256) {
        return add("maven " + artifact + " " + version + " " + sha256, file);
    }

    /** The jar of {@code output}'s entry, named by its key. */
    public CompileClasspath output(Output output, Path jar) {
        return add("package " + output.module() + " " + output.key(), jar);
    }

    /**
     * A file the host resolved as the Maven module {@code artifact} at {@code version}: a
     * package's jar in the output cache under {@code buildRoot} ({@code INGOT_HOME/build}) is
     * named by its entry's key, anything else is a Maven artifact.
     */
    public CompileClasspath module(String artifact, String version, Path file, Path buildRoot) {
        Path f = file.toAbsolutePath().normalize();
        Path root = buildRoot.toAbsolutePath().normalize();
        if (f.startsWith(root) && root.relativize(f).getNameCount() > 1) {
            String key = root.relativize(f).getName(0).toString();
            if (KEY.matcher(key).matches()) {
                return add("package " + artifact + ":" + version + " " + key, file);
            }
        }
        return maven(artifact, version, file);
    }

    /** Any other entry, by the SHA-256 of its content. */
    public CompileClasspath file(Path file) {
        if (!Files.exists(file)) {
            return this;
        }
        return add("file sha256:" + hash(file), file);
    }

    /** Whether {@code file} is already on this class path. */
    public boolean contains(Path file) {
        Path f = file.toAbsolutePath().normalize();
        return files.stream().anyMatch(p -> p.toAbsolutePath().normalize().equals(f));
    }

    private CompileClasspath add(String line, Path file) {
        if (!LINE.matcher(line).matches()) {
            throw new IngotException("not a class path entry Ingot can name: " + line);
        }
        lines.add(line);
        files.add(file);
        return this;
    }

    /** The files, in the order the host gave, for {@code javac}. */
    public List<Path> files() {
        return List.copyOf(files);
    }

    /** The lines that enter the effective key, in canonical order. */
    public List<String> lines() {
        return canonical(lines);
    }

    /** {@code lines} in canonical order, each checked against the format. */
    static List<String> canonical(List<String> lines) {
        for (String l : lines) {
            if (!LINE.matcher(l).matches()) {
                throw new IngotException("not a class path entry Ingot can name: " + l);
            }
        }
        List<String> sorted = new ArrayList<>(lines);
        sorted.sort(ORDER);
        return List.copyOf(sorted);
    }

    /** The hex SHA-256 of a file, read in blocks, or of a directory tree: every regular file's relative path and SHA-256, sorted. */
    static String hash(Path file) {
        try {
            if (!Files.isDirectory(file)) {
                return stream(file);
            }
            List<String> entries = new ArrayList<>();
            try (Stream<Path> walk = Files.walk(file)) {
                for (Path p : walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                    String relative = file.relativize(p).toString().replace(p.getFileSystem().getSeparator(), "/");
                    entries.add(relative + " " + stream(p) + "\n");
                }
            }
            entries.sort(null);
            return OutputCache.sha256(String.join("", entries).getBytes(StandardCharsets.UTF_8));
        } catch (IOException | UncheckedIOException e) {
            throw new IngotException("cannot hash the class path entry " + file + ": " + e.getMessage(), e);
        }
    }

    private static String stream(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                digest.update(buffer, 0, n);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
    }
}
