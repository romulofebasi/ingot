package br.com.febasi.ingot.output;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * ING-111: whether a package holds anything Ingot's one recipe builds. Ingot compiles the
 * {@code .java} files of {@code src/main/java} and copies {@code src/main/resources}
 * (docs/eligibility.md); a package with neither would compile into an empty jar, and its
 * consumer would fail later with {@code package ... does not exist}, which does not say why.
 *
 * <p>A package passes when {@code src/main/java} holds a {@code .java} file, or when it holds
 * resources and no source Ingot leaves out. It fails when it has sources Ingot does not compile
 * (Kotlin, Scala, Groovy, or Java outside {@code src/main/java}) and no Java in
 * {@code src/main/java}, or nothing at all. Every place that compiles packages checks here: the
 * output cache ({@link JavaCompilation}), the standalone build, the Gradle plugin in both modes
 * and the Maven extension, whose modules compile the same {@code src/main/java}.
 */
public final class JavaSources {
    /** The page the error points to: which libraries Ingot can build. */
    public static final String ELIGIBILITY = "https://github.com/romulofebasi/ingot/blob/main/docs/eligibility.md";

    private static final String JAVA = "src/main/java";
    private static final String RESOURCES = "src/main/resources";
    private static final String TESTS = "src/test/java";
    private static final String MANIFEST = "ingot.toml";
    /** Source files Ingot never compiles, when no {@code .java} is in {@code src/main/java}. */
    private static final List<String> LEFT_OUT = List.of(".java", ".kt", ".scala", ".groovy");
    /** Directory names that end a source root: {@code src/commonMain/kotlin}, {@code src/java}. */
    private static final Set<String> LANGUAGES = Set.of("java", "kotlin", "scala", "groovy");
    private static final int SHOWN = 3;

    private JavaSources() {}

    /**
     * Fails unless the git package {@code what} (its path and version) in {@code directory}
     * has Java sources in {@code src/main/java}, or resources only.
     *
     * @throws IngotException naming the package, what it holds instead, and docs/eligibility.md
     */
    public static void require(String what, Path directory) {
        check(what, directory, false);
    }

    /**
     * {@link #require} for a package of the project itself, the root or a workspace member, which
     * may also hold tests only: {@code ingot test} compiles its {@code src/test/java}.
     */
    public static void requireLocal(String what, Path directory) {
        check(what, directory, true);
    }

    private static void check(String what, Path directory, boolean local) {
        if (holds(directory.resolve(JAVA), ".java")) {
            return;
        }
        Map<String, Found> leftOut = leftOut(directory);
        if (leftOut.isEmpty() && (holds(directory.resolve(RESOURCES), "") || local && holds(directory.resolve(TESTS), ".java"))) {
            return;
        }
        if (leftOut.isEmpty()) {
            throw new IngotException(what + " has no Java sources in " + JAVA + " and no resources in " + RESOURCES
                    + ", so its jar would be empty. Ingot builds the Java of " + JAVA + " and nothing else (" + ELIGIBILITY + ")");
        }
        List<String> parts = new ArrayList<>();
        leftOut.forEach((extension, found) -> {
            List<String> roots = new ArrayList<>(found.roots);
            String shown = String.join(", ", roots.subList(0, Math.min(SHOWN, roots.size())))
                    + (roots.size() > SHOWN ? " and " + (roots.size() - SHOWN) + " more" : "");
            parts.add(found.files + " " + extension + (found.files == 1 ? " file in " : " files in ") + shown);
        });
        throw new IngotException(what + " has no Java sources in " + JAVA + ", the only directory Ingot compiles; it has "
                + String.join(", ", parts) + ". Ingot compiles Java only and never runs a library's build, so its jar would be"
                + " empty (" + ELIGIBILITY + ")");
    }

    /** Whether {@code dir} holds a regular file whose name ends with {@code suffix}; links are not followed. */
    private static boolean holds(Path dir, String suffix) {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.anyMatch(p -> p.getFileName().toString().endsWith(suffix) && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS));
        } catch (IOException | UncheckedIOException e) {
            throw new IngotException("cannot read " + dir + ": " + e.getMessage(), e);
        }
    }

    /** How many files of one kind a package holds, and the source roots they are in. */
    private static final class Found {
        int files;
        final TreeSet<String> roots = new TreeSet<>();
    }

    /**
     * The source files of {@code directory} Ingot leaves out, by extension. Hidden directories,
     * test source sets ({@code src/test}, {@code src/<name>Test}), {@code build} and
     * {@code target} at the top (outputs of a local package), and directories of other packages
     * are not read; links are not followed.
     */
    private static Map<String, Found> leftOut(Path directory) {
        Map<String, Found> found = new TreeMap<>();
        try {
            Files.walkFileTree(directory, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                    if (dir.equals(directory)) {
                        return FileVisitResult.CONTINUE;
                    }
                    String relative = relative(directory, dir);
                    String name = dir.getFileName().toString();
                    // Test source sets (src/test, src/jvmTest) are never part of the jar, and a
                    // directory with its own ingot.toml is another package, such as a workspace member.
                    boolean tests = relative.equals("src/" + name) && (name.equals("test") || name.endsWith("Test"));
                    boolean skip = name.startsWith(".") || relative.equals("build") || relative.equals("target") || tests
                            || Files.exists(dir.resolve(MANIFEST), LinkOption.NOFOLLOW_LINKS);
                    return skip ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                    for (String extension : LEFT_OUT) {
                        if (attributes.isRegularFile() && name.endsWith(extension)) {
                            Found f = found.computeIfAbsent(extension, e -> new Found());
                            f.files++;
                            f.roots.add(root(relative(directory, file.getParent())));
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException | UncheckedIOException e) {
            throw new IngotException("cannot read " + directory + ": " + e.getMessage(), e);
        }
        return found;
    }

    /**
     * The source root of a file's directory: up to the first segment that names a language
     * ({@code src/commonMain/kotlin/com/acme} is {@code src/commonMain/kotlin}), else the directory.
     */
    static String root(String dir) {
        String[] segments = dir.split("/");
        for (int i = 0; i < segments.length; i++) {
            if (LANGUAGES.contains(segments[i])) {
                return String.join("/", java.util.Arrays.copyOfRange(segments, 0, i + 1));
            }
        }
        return dir;
    }

    private static String relative(Path root, Path p) {
        String r = root.relativize(p).toString().replace('\\', '/');
        return r.isEmpty() ? "." : r;
    }
}
