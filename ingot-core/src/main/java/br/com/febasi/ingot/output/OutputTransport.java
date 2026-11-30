package br.com.febasi.ingot.output;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.source.Materialized;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.random.RandomGenerator;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The compiled outputs of a cache directory (ING-33, docs/cache.md): {@code outputs/<key>/}, each
 * a copy of {@code INGOT_HOME/build/<key>} ({@link OutputCache}).
 *
 * <p>A jar cannot be checked against {@code ingot.lock}, so an output is only as trustworthy as
 * the job that wrote the cache. What is checked, before anything is written into the home:
 *
 * <ul>
 *   <li>The key is computed again here, with {@link OutputCache#plan}, from this checkout's lock,
 *       its verified sources and the JDK identity the record names. An output whose key this lock
 *       does not give is ignored; a record whose key is not its directory's name is refused.
 *   <li>The entry holds exactly the record, the jar, the sources jar, the POM and the module
 *       metadata, as regular files, and each jar has the SHA-256 the record names.
 *   <li>Up to {@code checks} outputs, chosen at random among those this JDK can compile alone, are
 *       compiled again from the verified sources and compared byte for byte (the recipe is
 *       reproducible). A difference refuses every output of the cache.
 * </ul>
 *
 * <p>The record, the POM and the module metadata are then written from the locally computed
 * {@link Output}, not copied, so the only bytes taken from the cache are the two jars.
 */
public final class OutputTransport {
    /** What {@link #export} did: entries written, entries already valid, and the keys of this lock's outputs in the cache. */
    public record Exported(int written, int kept, Set<String> keys) {}

    /** What {@link #importFrom} did: outputs written, outputs the home already had, outputs compiled again and compared. */
    public record Imported(int imported, int present, int checked) {}

    /** A record is a few kilobytes; anything bigger is refused. */
    private static final long MAX_RECORD = 1L << 20;
    private static final Pattern KEY = Pattern.compile("[0-9a-f]{64}");
    private static final String FILE = "file ";

    private final Path home;
    private final String localCompiler;
    private final Consumer<String> warnings;
    private final RandomGenerator random;
    private final Map<String, Map<String, Output>> plans = new HashMap<>();

    /** The outputs of {@code home}, compared by the JDK this process runs on. */
    public OutputTransport(Path home, Consumer<String> warnings) {
        this(home, JavaCompilation.compilerId(), warnings, new SecureRandom());
    }

    OutputTransport(Path home, String localCompiler, Consumer<String> warnings, RandomGenerator random) {
        this.home = home;
        this.localCompiler = localCompiler;
        this.warnings = warnings;
        this.random = random;
    }

    /** An entry that passed every check, with the locally computed output and the jar digests it holds. */
    private record Valid(Output output, Path entry, String jar, String sources) {}

    /**
     * Copies into {@code outputs} every entry of this home's output cache that belongs to the
     * build list {@code resolution}: the key computed for the package with the JDK its record
     * names is the entry's own name. An entry already in {@code outputs} that passes the import
     * checks is kept; an entry of this home whose jars do not match its record is skipped with a
     * warning. Temporary directories go to {@code scratch}, on the file system of {@code outputs}.
     */
    public Exported export(Resolution resolution, Map<String, Materialized> sources, Path outputs, Path scratch) {
        Path build = home.resolve(OutputCache.DIRECTORY);
        int written = 0;
        int kept = 0;
        Set<String> keys = new TreeSet<>();
        for (Path local : entries(build)) {
            String key = local.getFileName().toString();
            Output record;
            try {
                record = Output.decode(readRegular(local.resolve(OutputCache.RECORD), MAX_RECORD));
            } catch (IngotException e) {
                continue;
            }
            Output expected = expected(record, resolution, sources);
            if (expected == null || !expected.key().equals(key)) {
                continue;
            }
            Optional<String> damaged = damage(local);
            if (damaged.isPresent()) {
                warnings.accept("the compiled output of " + record.path() + " " + record.version() + " in " + local
                        + " is not exported: " + damaged.get());
                continue;
            }
            keys.add(key);
            Path target = outputs.resolve(key);
            if (exists(target)) {
                try {
                    validate(target, key, resolution, sources);
                    kept++;
                    continue;
                } catch (IngotException stale) {
                    // Written again below.
                }
            }
            copy(local, expected, target, scratch);
            written++;
        }
        return new Exported(written, kept, keys);
    }

    /**
     * Imports from {@code outputs} the entries whose keys this build list gives and this home does
     * not have yet, after the checks above, then compiles up to {@code checks} of them again and
     * compares the bytes. Nothing is written unless every relevant entry passes.
     *
     * @throws IngotException naming the entry and the check it failed
     */
    public Imported importFrom(Path outputs, Resolution resolution, Map<String, Materialized> sources, int checks) {
        OutputCache cache = new OutputCache(home, localCompiler, warnings);
        Map<String, Valid> found = new LinkedHashMap<>();
        int present = 0;
        for (Path entry : entries(outputs)) {
            Optional<Valid> v = validate(entry, entry.getFileName().toString(), resolution, sources);
            if (v.isEmpty()) {
                continue;
            }
            if (cache.present(v.get().output())) {
                present++;
            } else {
                found.put(v.get().output().path(), v.get());
            }
        }
        int checked = check(found, cache, checks);
        for (Valid v : found.values()) {
            byte[] jar = read(v.entry().resolve(v.output().jar()));
            byte[] src = read(v.entry().resolve(v.output().file("-sources.jar")));
            if (!OutputCache.sha256(jar).equals(v.jar()) || !OutputCache.sha256(src).equals(v.sources())) {
                throw new IngotException(v.entry() + " changed while it was imported");
            }
            cache.publish(v.output(), new JavaCompilation.Jars(jar, src));
        }
        return new Imported(found.size(), present, checked);
    }

    /**
     * Compiles up to {@code n} of the outputs in {@code found} again, chosen at random among those
     * this JDK compiles alone and whose closure is in the cache or the home, and compares both jars.
     */
    private int check(Map<String, Valid> found, OutputCache cache, int n) {
        if (n <= 0 || found.isEmpty()) {
            return 0;
        }
        List<Valid> candidates = new ArrayList<>();
        for (Valid v : found.values()) {
            Output o = v.output();
            if (o.selfContained() && o.compiler().equals(localCompiler)
                    && o.closure().stream().allMatch(c -> found.containsKey(c) || cache.present(plans.get(o.compiler()).get(c)))) {
                candidates.add(v);
            }
        }
        if (candidates.isEmpty()) {
            warnings.accept("no compiled output of the cache could be compiled again here to check it (they were compiled by another"
                    + " JDK, or need Maven artifacts); they are imported on the trust in the job that wrote the cache");
            return 0;
        }
        Collections.shuffle(candidates, random);
        List<Valid> sample = candidates.subList(0, Math.min(n, candidates.size()));
        for (Valid v : sample) {
            Output o = v.output();
            List<Path> classpath = new ArrayList<>();
            for (String c : o.closure()) {
                Valid d = found.get(c);
                Output dependency = d != null ? d.output() : plans.get(o.compiler()).get(c);
                classpath.add((d != null ? d.entry() : cache.entry(dependency)).resolve(dependency.jar()));
            }
            JavaCompilation.Jars again = JavaCompilation.compile(o, classpath);
            if (!OutputCache.sha256(again.jar()).equals(v.jar()) || !OutputCache.sha256(again.sources()).equals(v.sources())) {
                throw new IngotException("the compiled output of " + o.path() + " " + o.version() + " in " + v.entry()
                        + " differs from compiling its sources on this machine (jar sha256 " + v.jar() + ", compiled "
                        + OutputCache.sha256(again.jar()) + "). The cache may have been written by a job that is not trusted;"
                        + " no compiled package was imported. Import it without --trust-outputs and let the build compile"
                        + " (docs/cache.md#trust).");
            }
        }
        return sample.size();
    }

    /**
     * The output this build list gives for the package {@code record} names, computed with the
     * JDK identity the record names, or {@code null} when the package is not in the build list or
     * the record names no JDK (written before Ingot 0.6).
     */
    private Output expected(Output record, Resolution resolution, Map<String, Materialized> sources) {
        if (record.compiler().isEmpty()) {
            return null;
        }
        return plan(record.compiler(), resolution, sources).get(record.path());
    }

    /** The plan of the build list with {@code compiler}, computed once per JDK identity. */
    private Map<String, Output> plan(String compiler, Resolution resolution, Map<String, Materialized> sources) {
        return plans.computeIfAbsent(compiler, c -> new OutputCache(home, c, warnings).plan(resolution, sources));
    }

    /**
     * Checks the entry {@code dir} named {@code name}: empty when it is a well-formed output of
     * another build list, the locally computed output when it belongs to this one.
     *
     * @throws IngotException when it is not well formed
     */
    private Optional<Valid> validate(Path dir, String name, Resolution resolution, Map<String, Materialized> sources) {
        BasicFileAttributes a = attributes(dir);
        if (a == null || a.isSymbolicLink() || !a.isDirectory() || !KEY.matcher(name).matches()) {
            throw new IngotException(dir + " is not a compiled output: it must be a real directory named by a hex SHA-256");
        }
        Output record;
        try {
            record = Output.decode(readRegular(dir.resolve(OutputCache.RECORD), MAX_RECORD));
        } catch (IngotException e) {
            throw new IngotException(dir + "/" + OutputCache.RECORD + " cannot be read: " + e.getMessage(), e);
        }
        if (!record.key().equals(name)) {
            throw new IngotException(dir + " holds the record of key " + record.key() + " under the name " + name
                    + "; an output is stored under its own key");
        }
        if (record.compiler().isEmpty()) {
            throw new IngotException(dir + "/" + OutputCache.RECORD + " names no JDK, so its key cannot be computed again");
        }
        Output expected = expected(record, resolution, sources);
        if (expected == null || !expected.key().equals(name)) {
            return Optional.empty();
        }
        layout(dir, expected);
        Map<String, String> digests = digests(dir);
        String jar = digests.get(expected.jar());
        String src = digests.get(expected.file("-sources.jar"));
        if (jar == null || src == null || digests.size() != 2) {
            throw new IngotException(dir + "/" + OutputCache.RECORD + " must name the SHA-256 of the jar and the sources jar, and nothing else");
        }
        for (Map.Entry<String, String> d : digests.entrySet()) {
            String found = OutputCache.sha256(read(dir.resolve(d.getKey())));
            if (!found.equals(d.getValue())) {
                throw new IngotException(dir + "/" + d.getKey() + " does not match the SHA-256 its record names (" + d.getValue()
                        + ", the file has " + found + ")");
            }
        }
        return Optional.of(new Valid(expected, dir, jar, src));
    }

    /** Exactly the record and the four repository files of {@code o}, regular files in real directories. */
    private static void layout(Path dir, Output o) {
        Set<String> files = Set.of(OutputCache.RECORD, o.jar(), o.file("-sources.jar"), o.file(".pom"), o.file(".module"));
        Set<String> parents = new HashSet<>();
        for (String f : files) {
            for (int i = f.indexOf('/'); i >= 0; i = f.indexOf('/', i + 1)) {
                parents.add(f.substring(0, i));
            }
        }
        Set<String> seen = new HashSet<>();
        try {
            Files.walkFileTree(dir, EnumSet.noneOf(FileVisitOption.class), Integer.MAX_VALUE, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                    String rel = relative(dir, d);
                    if (!d.equals(dir) && !parents.contains(rel)) {
                        throw new IngotException(dir + "/" + rel + "/ is not part of a compiled output");
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                    String rel = relative(dir, f);
                    if (attrs.isSymbolicLink()) {
                        throw new IngotException(dir + "/" + rel + " is a symbolic link; a compiled output holds regular files only");
                    }
                    if (!attrs.isRegularFile() || !files.contains(rel)) {
                        throw new IngotException(dir + "/" + rel + " is not part of a compiled output");
                    }
                    seen.add(rel);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new IngotException("cannot read " + dir + ": " + e.getMessage(), e);
        }
        for (String f : files) {
            if (!seen.contains(f)) {
                throw new IngotException(dir + "/" + f + " is missing");
            }
        }
    }

    /** The {@code file <path> <sha256>} lines of the record in {@code dir}. */
    private static Map<String, String> digests(Path dir) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String line : readRegular(dir.resolve(OutputCache.RECORD), MAX_RECORD).split("\n")) {
            if (line.startsWith(FILE)) {
                String[] f = line.substring(FILE.length()).split(" ");
                if (f.length != 2 || !KEY.matcher(f[1]).matches() || out.put(f[0], f[1]) != null) {
                    throw new IngotException(dir + "/" + OutputCache.RECORD + " has a malformed line: " + line);
                }
            }
        }
        return out;
    }

    /** Why the local entry's jars do not match its record, or empty. */
    private static Optional<String> damage(Path entry) {
        try {
            for (Map.Entry<String, String> d : digests(entry).entrySet()) {
                if (!OutputCache.sha256(read(entry.resolve(d.getKey()))).equals(d.getValue())) {
                    return Optional.of(d.getKey() + " does not match its recorded SHA-256");
                }
            }
            return Optional.empty();
        } catch (IngotException e) {
            return Optional.of(e.getMessage());
        }
    }

    /** Copies the files of the local entry for {@code o} into {@code target} through a temporary directory in {@code scratch}. */
    private static void copy(Path local, Output o, Path target, Path scratch) {
        Path tmp = null;
        try {
            tmp = Files.createTempDirectory(scratch, "output-");
            for (String f : List.of(OutputCache.RECORD, o.jar(), o.file("-sources.jar"), o.file(".pom"), o.file(".module"))) {
                Path to = tmp.resolve(f);
                Files.createDirectories(to.getParent());
                Files.write(to, read(local.resolve(f)));
            }
            Files.createDirectories(target.getParent());
            if (exists(target)) {
                delete(target);
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target);
            }
            tmp = null;
        } catch (IOException e) {
            throw new IngotException("cannot write " + target + ": " + e.getMessage(), e);
        } finally {
            if (tmp != null) {
                delete(tmp);
            }
        }
    }

    private static List<Path> entries(Path dir) {
        BasicFileAttributes a = attributes(dir);
        if (a == null || !a.isDirectory()) {
            return List.of();
        }
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir)) {
            List<Path> out = new ArrayList<>();
            s.forEach(p -> {
                if (KEY.matcher(p.getFileName().toString()).matches()) {
                    out.add(p);
                }
            });
            out.sort(null);
            return out;
        } catch (IOException e) {
            throw new IngotException("cannot read " + dir + ": " + e.getMessage(), e);
        }
    }

    private static boolean exists(Path p) {
        return attributes(p) != null;
    }

    private static BasicFileAttributes attributes(Path p) {
        try {
            return Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException e) {
            throw new IngotException("cannot read " + p + ": " + e.getMessage(), e);
        }
    }

    /** The text of a regular file of at most {@code max} bytes, read without following a link. */
    private static String readRegular(Path file, long max) {
        BasicFileAttributes a = attributes(file);
        if (a == null || !a.isRegularFile() || a.size() > max) {
            throw new IngotException(file + " is missing, not a regular file or too large");
        }
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            return new String(in.readNBytes((int) max), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IngotException("cannot read " + file + ": " + e.getMessage(), e);
        }
    }

    private static byte[] read(Path file) {
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new IngotException("cannot read " + file + ": " + e.getMessage(), e);
        }
    }

    private static String relative(Path base, Path p) {
        return base.relativize(p).toString().replace('\\', '/');
    }

    private static void delete(Path root) {
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException | UncheckedIOException e) {
            // Best effort: a leftover temporary directory is never read as an entry.
        }
    }
}
