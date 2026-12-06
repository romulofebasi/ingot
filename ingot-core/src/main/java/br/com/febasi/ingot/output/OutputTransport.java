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
 *   <li>An output is imported only when every package it compiles against is imported with it or
 *       already compiled in this home.
 *   <li>{@code checks} outputs, chosen at random among all those this JDK can compile without Maven
 *       artifacts, are compiled again from the verified sources, with the imported packages they
 *       compile against compiled here as well, never against a jar from the cache, and compared
 *       byte for byte (the recipe is reproducible). A difference refuses every output of the cache.
 * </ul>
 *
 * <p>The record, the POM and the module metadata are then written from the locally computed
 * {@link Output}, not copied, so the only bytes taken from the cache are the two jars.
 */
public final class OutputTransport {
    /**
     * What {@link #export} did: entries written, entries already valid, the keys of this lock's
     * outputs in the cache, and outputs left out because this home imported them from a cache.
     */
    public record Exported(int written, int kept, Set<String> keys, int importedLeftOut) {}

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
     * warning. An entry this home imported from a cache directory is written only with
     * {@code includeImported}. Temporary directories go to {@code scratch}, on the file system of
     * {@code outputs}.
     */
    public Exported export(Resolution resolution, Map<String, Materialized> sources, Path outputs, Path scratch,
            boolean includeImported) {
        Path build = home.resolve(OutputCache.DIRECTORY);
        int written = 0;
        int kept = 0;
        int leftOut = 0;
        Set<String> keys = new TreeSet<>();
        for (Path local : entries(build)) {
            String key = local.getFileName().toString();
            String text;
            Output record;
            try {
                text = readRegular(local.resolve(OutputCache.RECORD), MAX_RECORD);
                record = Output.decode(text);
            } catch (IngotException e) {
                continue;
            }
            Output expected;
            try {
                expected = expected(record, resolution, sources);
            } catch (IngotException e) {
                continue;
            }
            if (expected == null || !expected.key().equals(key)) {
                continue;
            }
            Optional<String> damaged = damage(local);
            if (damaged.isPresent()) {
                warnings.accept("the compiled output of " + record.path() + " " + record.version() + " in " + local
                        + " is not exported: " + damaged.get());
                continue;
            }
            Path target = outputs.resolve(key);
            if (exists(target)) {
                try {
                    if (validate(target, key, resolution, sources).isPresent()) {
                        keys.add(key);
                        kept++;
                        continue;
                    }
                } catch (IngotException stale) {
                    // Written again below, if this home compiled it.
                }
            }
            if (!includeImported && OutputCache.foreign(text)) {
                leftOut++;
                continue;
            }
            keys.add(key);
            copy(local, expected, target, scratch);
            written++;
        }
        return new Exported(written, kept, keys, leftOut);
    }

    /**
     * Imports from {@code outputs} the entries whose keys this build list gives and this home does
     * not have yet, after the checks above, then compiles {@code checks} of them again, with the
     * imported packages they compile against, and compares the bytes. Nothing is written unless
     * every entry this lock uses passes. An entry this lock does not use is never imported; if it
     * is malformed it is skipped with a warning, so one bad entry of a shared cache does not stop
     * every project that reads it.
     *
     * @throws IngotException naming the entry and the check it failed
     */
    public Imported importFrom(Path outputs, Resolution resolution, Map<String, Materialized> sources, int checks) {
        OutputCache cache = new OutputCache(home, localCompiler, warnings);
        Map<Path, Output> records = new LinkedHashMap<>();
        Map<Path, String> malformed = new LinkedHashMap<>();
        for (Path entry : entries(outputs)) {
            try {
                records.put(entry, record(entry));
            } catch (IngotException e) {
                malformed.put(entry, e.getMessage());
            }
        }
        // The keys this lock can use: its plan with this JDK and with every JDK a record names.
        Set<String> used = new HashSet<>();
        plan(localCompiler, resolution, sources).values().forEach(o -> used.add(o.key()));
        for (Output r : records.values()) {
            if (!r.compiler().isEmpty()) {
                plan(r.compiler(), resolution, sources).values().forEach(o -> used.add(o.key()));
                // ING-74: an output compiled by a host is used under the key its class path gives.
                try {
                    Output e = expected(r, resolution, sources);
                    if (e != null) {
                        used.add(e.key());
                    }
                } catch (IngotException ignored) {
                    // Reported with its entry below.
                }
            }
        }
        malformed.forEach((entry, problem) -> skipOrFail(entry, used.contains(name(entry)), problem));
        Map<String, Valid> found = new LinkedHashMap<>();
        int present = 0;
        for (Map.Entry<Path, Output> e : records.entrySet()) {
            Path entry = e.getKey();
            Output record = e.getValue();
            String name = name(entry);
            if (!record.key().equals(name)) {
                skipOrFail(entry, used.contains(name) || used.contains(record.key()), entry + " holds the record of key "
                        + record.key() + " under the name " + name + "; an output is stored under its own key");
                continue;
            }
            if (record.compiler().isEmpty()) {
                skipOrFail(entry, used.contains(name), entry + "/" + OutputCache.RECORD
                        + " names no JDK, so its key cannot be computed again");
                continue;
            }
            Output expected;
            try {
                expected = expected(record, resolution, sources);
                if (expected != null) {
                    OutputCache.packageKeys(expected);
                }
            } catch (IngotException refused) {
                skipOrFail(entry, used.contains(name), entry + "/" + OutputCache.RECORD + " is refused: " + refused.getMessage());
                continue;
            }
            if (expected == null || !expected.key().equals(name)) {
                continue;
            }
            Valid v = files(entry, expected);
            if (cache.present(expected)) {
                present++;
            } else {
                found.put(expected.path(), v);
            }
        }
        dropIncompleteClosures(found, cache);
        int checked = check(found, cache, checks);
        for (Valid v : found.values()) {
            byte[] jar = read(v.entry().resolve(v.output().jar()));
            byte[] src = read(v.entry().resolve(v.output().file("-sources.jar")));
            if (!OutputCache.sha256(jar).equals(v.jar()) || !OutputCache.sha256(src).equals(v.sources())) {
                throw new IngotException(v.entry() + " changed while it was imported");
            }
            cache.publish(v.output(), new JavaCompilation.Jars(jar, src), true);
        }
        return new Imported(found.size(), present, checked);
    }

    /** Fails for an entry this lock uses, warns for any other: it would not be imported anyway. */
    private void skipOrFail(Path entry, boolean used, String problem) {
        if (used) {
            throw new IngotException(problem);
        }
        warnings.accept("skipped " + entry + ", which this lock does not use: " + problem);
    }

    /**
     * Removes from {@code found} every output whose closure has a package that is neither imported
     * now nor compiled in this home, until none is left. Such an output would be consumed next to
     * a dependency this machine compiles, and it could not be checked against a dependency built
     * here: a writer could otherwise leave a dependency out to keep a poisoned package from being
     * checked.
     */
    private void dropIncompleteClosures(Map<String, Valid> found, OutputCache cache) {
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Valid v : List.copyOf(found.values())) {
                Output o = v.output();
                Map<String, String> compiledAgainst = OutputCache.packageKeys(o);
                Optional<String> missing = o.closure().stream()
                        .filter(c -> !satisfied(plans.get(o.compiler()).get(c), compiledAgainst, found, cache))
                        .findFirst();
                if (missing.isPresent()) {
                    found.remove(o.path());
                    changed = true;
                    warnings.accept("the compiled output of " + o.path() + " " + o.version() + " in the cache is not imported:"
                            + " it compiles against " + missing.get() + ", whose output is neither in the cache nor in this home,"
                            + " so it is compiled here by the build");
                }
            }
        }
    }

    /**
     * Compiles {@code n} of the outputs in {@code found} again, chosen at random among every one
     * this JDK compiles without Maven artifacts, and compares both jars. The class path of each
     * compile holds only jars of this home or jars compiled here: every imported package of the
     * sample's closure is compiled here too, in dependency order, and compared as well. Returns
     * the number of outputs compiled and compared.
     */
    private int check(Map<String, Valid> found, OutputCache cache, int n) {
        if (n <= 0 || found.isEmpty()) {
            return 0;
        }
        List<Valid> candidates = new ArrayList<>(found.values().stream()
                .filter(v -> v.output().selfContained() && v.output().compiler().equals(localCompiler))
                .sorted(Comparator.comparing(v -> v.output().path()))
                .toList());
        if (candidates.size() < found.size()) {
            warnings.accept((found.size() - candidates.size()) + " of " + found.size() + " compiled outputs to import cannot be"
                    + " compiled again here to check them: they need Maven artifacts, or were compiled by another JDK than this"
                    + " one (" + localCompiler + "). They are imported on the trust in the job that wrote the cache");
        }
        if (candidates.isEmpty()) {
            return 0;
        }
        // Collections.shuffle(List, RandomGenerator) is Java 21: the same Fisher-Yates shuffle.
        for (int i = candidates.size() - 1; i > 0; i--) {
            Collections.swap(candidates, i, random.nextInt(i + 1));
        }
        Path scratch = home.resolve(OutputCache.DIRECTORY).resolve("tmp")
                .resolve("check-" + Long.toHexString(ProcessHandle.current().pid()) + "-" + Long.toHexString(random.nextLong()));
        Map<String, Path> compiled = new HashMap<>();
        try {
            Files.createDirectories(scratch);
            for (Valid v : candidates.subList(0, Math.min(n, candidates.size()))) {
                compileAndCompare(v.output(), found, cache, compiled, scratch);
            }
        } catch (IOException e) {
            throw new IngotException("cannot check the compiled outputs in " + scratch + ": " + e.getMessage(), e);
        } finally {
            delete(scratch);
        }
        return compiled.size();
    }

    /** Compiles the imported output {@code o} here, after the imported packages it compiles against, and compares it; returns its jar. */
    private Path compileAndCompare(Output o, Map<String, Valid> found, OutputCache cache, Map<String, Path> compiled, Path scratch)
            throws IOException {
        Path done = compiled.get(o.path());
        if (done != null) {
            return done;
        }
        List<Path> classpath = new ArrayList<>();
        for (String c : o.closure()) {
            Valid d = found.get(c);
            if (d != null) {
                classpath.add(compileAndCompare(d.output(), found, cache, compiled, scratch));
            } else {
                Output local = plans.get(o.compiler()).get(c);
                classpath.add(cache.entry(local).resolve(local.jar()));
            }
        }
        Valid v = found.get(o.path());
        JavaCompilation.Jars again = JavaCompilation.compile(o, classpath);
        if (!OutputCache.sha256(again.jar()).equals(v.jar()) || !OutputCache.sha256(again.sources()).equals(v.sources())) {
            throw new IngotException("the compiled output of " + o.path() + " " + o.version() + " in " + v.entry()
                    + " differs from compiling its sources on this machine (jar sha256 " + v.jar() + ", compiled "
                    + OutputCache.sha256(again.jar()) + "). The cache may have been written by a job that is not trusted;"
                    + " no compiled package was imported. Import it without --trust-outputs and let the build compile"
                    + " (docs/cache.md#trust).");
        }
        Path jar = scratch.resolve(compiled.size() + ".jar");
        Files.write(jar, again.jar());
        compiled.put(o.path(), jar);
        return jar;
    }

    /**
     * Whether the package {@code planned} of a closure is imported now or compiled in this home: by
     * the entry key the importing output names for it ({@link OutputCache#packageKeys}, ING-74),
     * or by its planned key when the importing output names none.
     */
    private boolean satisfied(Output planned, Map<String, String> compiledAgainst, Map<String, Valid> found, OutputCache cache) {
        String key = compiledAgainst.get(planned.module());
        if (key == null) {
            return found.containsKey(planned.path()) || cache.present(planned);
        }
        if (!KEY.matcher(key).matches()) {
            return false;
        }
        Valid v = found.get(planned.path());
        return v != null && v.output().key().equals(key) || Files.isDirectory(cache.root().resolve(key), LinkOption.NOFOLLOW_LINKS);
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
        Output planned = plan(record.compiler(), resolution, sources).get(record.path());
        if (planned == null || planned.maven().isEmpty()) {
            return planned;
        }
        // ING-74: compiled by a host against the class path it resolved. The record names that
        // class path, and the key is computed again from it; a record without one was written
        // before ING-74 under the planned key, which no build reads any more.
        return record.classpath().isEmpty() ? null : OutputCache.effective(planned, record.classpath());
    }

    /** The plan of the build list with {@code compiler}, computed once per JDK identity. */
    private Map<String, Output> plan(String compiler, Resolution resolution, Map<String, Materialized> sources) {
        return plans.computeIfAbsent(compiler, c -> new OutputCache(home, c, warnings).plan(resolution, sources));
    }

    private static String name(Path entry) {
        return entry.getFileName().toString();
    }

    /** The record of the entry {@code dir}, which must be a real directory. */
    private static Output record(Path dir) {
        BasicFileAttributes a = attributes(dir);
        if (a == null || a.isSymbolicLink() || !a.isDirectory()) {
            throw new IngotException(dir + " is not a compiled output: it must be a real directory named by a hex SHA-256"
                    + (a != null && a.isSymbolicLink() ? " (it is a symbolic link)" : ""));
        }
        try {
            return Output.decode(readRegular(dir.resolve(OutputCache.RECORD), MAX_RECORD));
        } catch (IngotException e) {
            throw new IngotException(dir + "/" + OutputCache.RECORD + " cannot be read: " + e.getMessage(), e);
        }
    }

    /**
     * Checks the entry {@code dir} named {@code name}, as import does: empty when it is a
     * well-formed output of another build list, the locally computed output when it belongs to
     * this one.
     *
     * @throws IngotException when it is not well formed
     */
    private Optional<Valid> validate(Path dir, String name, Resolution resolution, Map<String, Materialized> sources) {
        Output record = record(dir);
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
        return Optional.of(files(dir, expected));
    }

    /** The layout and the jar digests of the entry {@code dir} of {@code expected}. */
    private static Valid files(Path dir, Output expected) {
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
        return new Valid(expected, dir, jar, src);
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
