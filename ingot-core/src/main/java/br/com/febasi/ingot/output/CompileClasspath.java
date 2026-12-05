package br.com.febasi.ingot.output;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The class path a host build compiled a package against, as it enters the package's effective
 * key (ING-74, {@link OutputCache#effective}): one line per entry, in class path order.
 *
 * <ul>
 *   <li>{@code maven <group:artifact[:...]:version> sha256:<hex>}: an artifact as the host
 *       resolved it, with the SHA-256 of its file;
 *   <li>{@code package <group:name:version> <key>}: a package compiled into the output cache,
 *       by the key of its entry, which already covers what it was compiled against;
 *   <li>{@code file <label> sha256:<hex>}: anything else, such as a project of the host build,
 *       with the SHA-256 of its file or of its directory tree.
 * </ul>
 *
 * The host passes the class path it resolved; Ingot never resolves it again (ADR-0006).
 */
public final class CompileClasspath {
    private static final Pattern KEY = Pattern.compile("[0-9a-f]{64}");

    private final List<Path> files = new ArrayList<>();
    private final List<String> lines = new ArrayList<>();

    /** A Maven artifact; its file is hashed here. */
    public CompileClasspath maven(String coordinates, Path file) {
        return maven(coordinates, file, "sha256:" + hash(file));
    }

    /**
     * A Maven artifact whose SHA-256 the host already checked, such as one recorded in
     * {@code ingot.lock}.
     *
     * @param sha256 {@code sha256:<hex>}
     */
    public CompileClasspath maven(String coordinates, Path file, String sha256) {
        return add("maven " + coordinates + " " + sha256, file);
    }

    /** The jar of {@code output}'s entry, named by its key. */
    public CompileClasspath output(Output output, Path jar) {
        return add("package " + output.module() + " " + output.key(), jar);
    }

    /**
     * A file the host resolved under the module coordinates {@code module}
     * ({@code group:name:version}): a package's jar in the output cache under {@code buildRoot}
     * ({@code INGOT_HOME/build}) is named by its entry's key, anything else is a Maven artifact.
     */
    public CompileClasspath module(String module, Path file, Path buildRoot) {
        Path f = file.toAbsolutePath().normalize();
        Path root = buildRoot.toAbsolutePath().normalize();
        if (f.startsWith(root) && root.relativize(f).getNameCount() > 1) {
            String key = root.relativize(f).getName(0).toString();
            if (KEY.matcher(key).matches()) {
                return add("package " + module + " " + key, file);
            }
        }
        return maven(module, file);
    }

    /** Any other entry, by its file's or directory tree's SHA-256. */
    public CompileClasspath file(String label, Path file) {
        if (!Files.exists(file)) {
            return add("file " + label.replace(' ', '_') + " absent", file);
        }
        return add("file " + label.replace(' ', '_') + " sha256:" + hash(file), file);
    }

    private CompileClasspath add(String line, Path file) {
        if (line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("a line break is not supported in a class path entry: " + line);
        }
        lines.add(line);
        files.add(file);
        return this;
    }

    /** The files, in class path order, for {@code javac}. */
    public List<Path> files() {
        return List.copyOf(files);
    }

    /** The lines that enter the effective key, in class path order. */
    public List<String> lines() {
        return List.copyOf(lines);
    }

    /** The hex SHA-256 of a file, or of a directory tree: every regular file's relative path and SHA-256, sorted. */
    static String hash(Path file) {
        try {
            if (!Files.isDirectory(file)) {
                return OutputCache.sha256(Files.readAllBytes(file));
            }
            List<String> entries = new ArrayList<>();
            try (Stream<Path> walk = Files.walk(file)) {
                for (Path p : walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                    String relative = file.relativize(p).toString().replace(p.getFileSystem().getSeparator(), "/");
                    entries.add(relative + " " + OutputCache.sha256(Files.readAllBytes(p)) + "\n");
                }
            }
            entries.sort(null);
            return OutputCache.sha256(String.join("", entries).getBytes(StandardCharsets.UTF_8));
        } catch (IOException | UncheckedIOException e) {
            throw new IngotException("cannot hash the class path entry " + file + ": " + e.getMessage(), e);
        }
    }
}
