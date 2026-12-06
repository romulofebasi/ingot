package br.com.febasi.ingot.output;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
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
 * resources and no source Ingot leaves out. It fails when a source root
 * {@code src/<set>/<language>} holds sources Ingot does not compile (Kotlin, Scala, Groovy, or
 * Java outside {@code src/main/java}) and {@code src/main/java} holds no Java, or when it has
 * nothing at all. Every place that compiles packages checks here: the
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
    /** The languages of a source root {@code src/<set>/<language>}, such as {@code src/commonMain/kotlin}. */
    private static final Set<String> LANGUAGES = Set.of("java", "kotlin", "scala", "groovy");
    /** How deep a source root is read: far beyond any package hierarchy, so the walk stays bounded. */
    private static final int MAX_DEPTH = 64;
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
        if (Files.isSymbolicLink(directory.resolve(JAVA))) {
            throw new IngotException(what + ": " + JAVA + " is a link, and Ingot does not follow it. Put the sources themselves in "
                    + JAVA + " (" + ELIGIBILITY + ")");
        }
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
     * The source files of {@code directory} Ingot leaves out, by extension: those of the source
     * roots {@code src/<set>/<language>} at the top of the package, for the languages of
     * {@link #LANGUAGES}. Only these are counted, so files elsewhere ({@code examples/},
     * {@code buildSrc/}, {@code scripts/}) never fail a package. Test sets ({@code src/test},
     * {@code src/<name>Test}), hidden directories, {@code node_modules} and directories of other
     * packages are skipped, links are not followed, and a root is read {@link #MAX_DEPTH} levels
     * deep at most: a source tree is a package hierarchy, never that deep, and the walk stays
     * bounded on an odd tree.
     */
    private static Map<String, Found> leftOut(Path directory) {
        Map<String, Found> found = new TreeMap<>();
        Path src = directory.resolve("src");
        if (!Files.isDirectory(src, LinkOption.NOFOLLOW_LINKS)) {
            return found;
        }
        List<Path> sets;
        try (Stream<Path> list = Files.list(src)) {
            sets = list.filter(d -> Files.isDirectory(d, LinkOption.NOFOLLOW_LINKS)).sorted().toList();
        } catch (IOException | UncheckedIOException e) {
            throw new IngotException("cannot read " + src + ": " + e.getMessage(), e);
        }
        for (Path set : sets) {
            String name = set.getFileName().toString();
            if (skipped(set) || name.equals("test") || name.endsWith("Test")) {
                continue;
            }
            for (String language : new TreeSet<>(LANGUAGES)) {
                Path root = set.resolve(language);
                if (Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
                    count(root, "src/" + name + "/" + language, found);
                }
            }
        }
        return found;
    }

    private static boolean skipped(Path dir) {
        String name = dir.getFileName().toString();
        return name.startsWith(".") || name.equals("node_modules") || Files.exists(dir.resolve(MANIFEST), LinkOption.NOFOLLOW_LINKS);
    }

    private static void count(Path root, String shown, Map<String, Found> found) {
        try {
            Files.walkFileTree(root, EnumSet.noneOf(FileVisitOption.class), MAX_DEPTH, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                    return !dir.equals(root) && skipped(dir) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                    for (String extension : LEFT_OUT) {
                        if (attributes.isRegularFile() && name.endsWith(extension)) {
                            Found f = found.computeIfAbsent(extension, e -> new Found());
                            f.files++;
                            f.roots.add(shown);
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException | UncheckedIOException e) {
            throw new IngotException("cannot read " + root + ": " + e.getMessage(), e);
        }
    }
}
