package br.com.febasi.ingot.output;

import br.com.febasi.ingot.HomeFiles;
import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.lock.ClasspathLockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.manifest.DependencyKind;
import br.com.febasi.ingot.manifest.MavenDependency;
import br.com.febasi.ingot.manifest.PackageInfo;
import br.com.febasi.ingot.processor.Processors;
import br.com.febasi.ingot.resolve.Classpaths;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.git.GitSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * The machine-wide cache of compiled packages of binary mode (ING-32, ADR-0012 rule 3,
 * docs/store.md#compiled-outputs): one entry per compile key under
 * {@code INGOT_HOME/build/<key>}, shared by every project of the machine.
 *
 * <p>An entry is a small Maven repository with the package's jar, sources jar, POM and Gradle
 * module metadata, plus its {@link Output} record ({@value #RECORD}) with the SHA-256 of each
 * jar. It is written in {@code build/tmp} and renamed into place in one step, so an entry that
 * exists is complete; two processes that compile the same key write the same bytes, and the
 * one that renames second keeps the first one's entry. Files are read-only.
 *
 * <p>The key ({@link #plan}) covers what the class files depend on: the recipe version, the
 * JDK that compiles, the options and {@code --release}, the package's commit and content hash,
 * and the same for every package of its closure, plus the Maven artifacts of the closure and
 * the package's module name, which its jar's manifest carries. A package compiled against another version of a dependency is another entry.
 *
 * <p>A package whose closure has Maven artifacts is compiled by the host build, against the class
 * path the host resolved, which platforms and constraints can change. Its entry is named by its
 * effective key ({@link #effective}, ING-74): the planned key and every entry of that class path
 * with its digest. Every other key is the planned one.
 */
public final class OutputCache {
    /** Where entries live, relative to the Ingot home. */
    public static final String DIRECTORY = "build";

    /** The version of the compile recipe; raising it gives every package a new key. */
    public static final int RECIPE = 1;

    /** The record of an entry. */
    static final String RECORD = "ingot-output";

    /** The Maven repository inside an entry. */
    static final String REPOSITORY = "repo";

    private static final String TEMPORARY = "tmp";

    /** Entries, their total size, and temporary directories. */
    public record Usage(long entries, long bytes, long temporary) {}

    /** What {@link #retain} deleted. */
    public record Removed(long entries, long bytes, long temporary) {}

    /**
     * Where a missing output may come from instead of a compile: the jars a package published
     * with its signed release tag (ADR-0027). Empty means compile.
     */
    public interface PrebuiltJars {
        /** The checked jars that stand for {@code o}, or empty to compile it. Never throws for a bad asset. */
        java.util.Optional<Prebuilt.Jars> jars(Output o, Map<String, Output> plan);

        /**
         * The statement ({@code Prebuilt.Statement#lockValue}) under which a prebuilt output of
         * {@code o} may be used in this build, checked without a process or the network: the
         * project opted in, its lock records the statement and a signer for this version and
         * commit, and its trust rule still trusts that signer. Empty means this build never
         * reads a prebuilt entry of {@code o}, even one another project stored.
         */
        java.util.Optional<String> approved(Output o);
    }

    private final Path root;
    private final String compiler;
    private final Consumer<String> warnings;
    private volatile PrebuiltJars prebuilt;

    /** The cache of {@code home}, compiled by the JDK this process runs on. */
    public OutputCache(Path home, Consumer<String> warnings) {
        this(home, JavaCompilation.compilerId(), warnings);
    }

    /** @param compiler the identity of the JDK that compiles, as it enters the key */
    OutputCache(Path home, String compiler, Consumer<String> warnings) {
        this.root = home.resolve(DIRECTORY);
        this.compiler = compiler;
        this.warnings = warnings;
    }

    public Path root() {
        return root;
    }

    /**
     * Lets {@link #ensure} take a missing output from {@code jars} before compiling it (ADR-0027).
     * Such an entry's record says {@value #PREBUILT}.
     *
     * @return this cache
     */
    public OutputCache prebuilt(PrebuiltJars jars) {
        this.prebuilt = jars;
        return this;
    }

    /**
     * The output of every package of {@code resolution}, by path, in build list order.
     *
     * @param sources the materialized tree and content hash of every package, as
     *     {@code Workspace.lock} returns them
     */
    public Map<String, Output> plan(Resolution resolution, Map<String, Materialized> sources) {
        return plan(resolution, sources, null);
    }

    /**
     * {@link #plan(Resolution, Map)} with the processor pins of {@code lock} (ADR-0020): the key of
     * a package with annotation processors names the SHA-256 of every jar of its processor path,
     * when {@code lock} answers for that path ({@code Processors.pinned}). Without such pins, or
     * without {@code lock}, the output can be compiled but is never stored.
     */
    public Map<String, Output> plan(Resolution resolution, Map<String, Materialized> sources, Lockfile lock) {
        Map<String, ResolvedPackage> byPath = new LinkedHashMap<>();
        for (ResolvedPackage p : resolution.packages()) {
            byPath.put(p.path(), p);
        }
        // ADR-0017: a package compiles against its compile class path, not every package it
        // reaches; without kinds that class path is the transitive closure, as before.
        Classpaths classpaths = new Classpaths(resolution);
        Map<String, Classpaths.Classpath> compile = new LinkedHashMap<>();
        for (ResolvedPackage p : resolution.packages()) {
            compile.put(p.path(), classpaths.compile(p.path()));
        }
        Map<String, Output> out = new LinkedHashMap<>();
        for (ResolvedPackage p : resolution.packages()) {
            Set<String> closure = new TreeSet<>(compile.get(p.path()).packages());
            closure.remove(p.path());
            // What the host must resolve to build this output: the artifacts its own compile sees,
            // and those of every package it compiles against, which are built first.
            Set<String> artifacts = new TreeSet<>(gav(compile.get(p.path()).maven()));
            List<String> trees = new ArrayList<>(List.of(tree(p)));
            for (String c : closure) {
                artifacts.addAll(gav(compile.get(c).maven()));
                // ADR-0020: the host resolves the processor path of a package it compiles
                // against, so this output is built by the host too.
                byPath.get(c).manifest().build().processors().forEach(ap -> artifacts.add(ap.gav()));
                trees.add(tree(byPath.get(c)));
            }
            List<String> processors = p.manifest().build().processors().stream().map(ap -> ap.gav()).toList();
            List<String> processorOptions = p.manifest().build().optionArguments();
            List<String> processorJars = processors.isEmpty() || lock == null ? List.of()
                    : Processors.pinned(lock, p.path(), processors).orElse(List.of()).stream()
                            .map(e -> e.gav() + " " + e.hash()).toList();
            List<String> dependencies = new ArrayList<>();
            List<String> kinds = new ArrayList<>();
            classpaths.edges(p.path()).forEach((d, kind) -> dependency(Output.coordinate(d) + ":" + byPath.get(d).version(), kind,
                    dependencies, kinds));
            for (MavenDependency m : classpaths.mavenPassedThrough(p.path())) {
                dependency(m.coordinate() + ":" + m.version(), m.kind(), dependencies, kinds);
            }
            List<String> key = new ArrayList<>();
            key.add(Output.SCHEMA);
            key.add("recipe " + RECIPE);
            key.add("compiler " + compiler);
            key.add("options " + String.join(" ", JavaCompilation.OPTIONS));
            key.add("package " + identity(p, sources));
            for (String c : closure) {
                key.add("dependency " + identity(byPath.get(c), sources));
            }
            for (String a : artifacts) {
                key.add("maven " + a);
            }
            // The kinds shape the metadata, and a runtime-only dependency's selected version is in
            // it although no class file depends on it. Absent without kinds: keys stay as before.
            for (String k : kinds) {
                key.add("kind " + k);
            }
            // ADR-0020: the processors in path order and their options. Absent without
            // processors, so every key of a package without them is as before.
            for (String ap : processors) {
                key.add("processor " + ap);
            }
            for (String o : processorOptions) {
                key.add("processor-option " + o);
            }
            for (String j : processorJars) {
                key.add("processor-jar " + j);
            }
            // ING-75: the jar's manifest names the module (Automatic-Module-Name). Absent without
            // a module, so every key of a package without one is as before.
            String module = p.manifest().pkg().module();
            if (module != null) {
                key.add("module " + module);
            }
            String coordinate = Output.coordinate(p.path());
            int colon = coordinate.indexOf(':');
            out.put(p.path(), new Output(sha256(String.join("\n", key) + "\n"), p.path(), p.version(), p.commit(),
                    coordinate.substring(0, colon), coordinate.substring(colon + 1), release(p),
                    sources.get(p.path()).directory().toAbsolutePath().normalize(), dependencies, List.copyOf(closure), trees,
                    List.copyOf(artifacts), compiler, kinds, processors, processorOptions, processorJars, module));
        }
        return out;
    }

    private static void dependency(String gav, DependencyKind kind, List<String> dependencies, List<String> kinds) {
        dependencies.add(gav);
        if (kind != DependencyKind.COMPILE) {
            kinds.add(kind.label() + " " + gav);
        }
    }

    private static List<String> gav(List<MavenDependency> maven) {
        return maven.stream().map(m -> m.coordinate() + ":" + m.version()).toList();
    }

    private static String tree(ResolvedPackage p) {
        return GitSource.treeName(p.path(), p.version(), p.commit());
    }

    private static String release(ResolvedPackage p) {
        String java = p.manifest().pkg().java();
        return java == null ? PackageInfo.DEFAULT_JAVA : java;
    }

    private static String identity(ResolvedPackage p, Map<String, Materialized> sources) {
        Materialized m = sources.get(p.path());
        if (m == null) {
            throw new IngotException(p.path() + " has no materialized sources");
        }
        return p.path() + " " + p.version() + " " + p.commit() + " " + m.hash() + " release " + release(p);
    }

    /**
     * The output of {@code planned} as compiled against {@code classpath} (ING-74, ADR-0032): when
     * its closure has Maven artifacts, the host resolved them and its key is the SHA-256 of the
     * planned key and the lines of the class path ({@link CompileClasspath}) in canonical order,
     * so two hosts that resolve different artifacts, or different bytes, never share an entry and
     * two that resolve the same class path do, in whatever order they list it. Without Maven
     * artifacts the plan already fixes the class path: {@code planned} is returned unchanged and
     * its key stays as before.
     *
     * @throws IngotException when a line is not in the class path format, such as a {@code package}
     *     line whose key is not a hex SHA-256
     */
    public static Output effective(Output planned, List<String> classpath) {
        if (planned.maven().isEmpty()) {
            return planned;
        }
        if (!planned.classpath().isEmpty()) {
            throw new IllegalArgumentException(planned.path() + " " + planned.version() + " already has an effective class path");
        }
        List<String> lines = CompileClasspath.canonical(classpath);
        return new Output(effectiveKey(planned.key(), lines), planned.path(), planned.version(), planned.commit(), planned.group(),
                planned.name(), planned.release(), planned.sources(), planned.dependencies(), planned.closure(), planned.trees(),
                planned.maven(), planned.compiler(), planned.kinds(), planned.processors(), planned.processorOptions(),
                planned.processorJars(), planned.moduleName(), lines);
    }

    /** The effective key of {@code lines}, already checked and in canonical order, under the planned key {@code planned}. */
    static String effectiveKey(String planned, List<String> lines) {
        StringBuilder key = new StringBuilder(Output.SCHEMA).append(" effective\nplanned ").append(planned).append('\n');
        for (String line : lines) {
            key.append("classpath ").append(line).append('\n');
        }
        return sha256(key.toString());
    }

    /**
     * The output {@code planned} has under the class path {@code lock} records for it (ING-74,
     * ADR-0032): its {@code [[classpath]]} entries, and the packages of its closure under the keys
     * {@code closure} gives ({@code group:name:version} to the key of the output the build uses;
     * one for every package of the closure).
     * This is the key another checkout of the same lock finds without resolving anything; the
     * bridge checks it against the class path it resolves. Empty when the lock records no class
     * path for the package, or a package of its closure has no key. Without Maven artifacts it is
     * {@code planned}.
     */
    public static java.util.Optional<Output> pinned(Output planned, Map<String, String> closure, Lockfile lock) {
        if (planned.maven().isEmpty()) {
            return java.util.Optional.of(planned);
        }
        List<ClasspathLockEntry> entries = lock.classpath(planned.path());
        if (entries.isEmpty()) {
            return java.util.Optional.empty();
        }
        List<String> lines = new ArrayList<>();
        if (closure.size() != planned.closure().size()) {
            return java.util.Optional.empty();
        }
        closure.forEach((module, key) -> lines.add(PACKAGE_LINE + module + " " + key));
        for (ClasspathLockEntry e : entries) {
            lines.add("maven " + e.artifact() + " " + e.version() + " " + e.hash());
        }
        try {
            return java.util.Optional.of(effective(planned, lines));
        } catch (IngotException e) {
            return java.util.Optional.empty();
        }
    }

    /**
     * Whether {@code lock} records exactly the Maven artifacts of {@code effective}'s class path
     * ({@code [[classpath]]} of its package, and at least one): a class path recorded on a machine
     * stands for the package only then (ADR-0032 rule 5).
     */
    public static boolean pinnedBy(Output effective, Lockfile lock) {
        List<ClasspathLockEntry> recorded = lock.classpath(effective.path());
        return !recorded.isEmpty() && recorded.equals(pins(effective).stream().sorted(ClasspathLockEntry.ORDER).toList());
    }

    /** The {@code [[classpath]]} entries that record the Maven artifacts of {@code effective}'s class path. */
    public static List<ClasspathLockEntry> pins(Output effective) {
        List<ClasspathLockEntry> out = new ArrayList<>();
        for (String line : effective.classpath()) {
            if (line.startsWith("maven ")) {
                String[] f = line.split(" ");
                out.add(new ClasspathLockEntry(effective.path(), f[1], f[2], f[3]));
            }
        }
        return out;
    }

    /**
     * The packages {@code o} was compiled against by entry key, from the {@code package} lines of
     * its effective class path: {@code group:name:version} to key. Empty for a planned output.
     *
     * @throws IngotException when a line names something else than a hex SHA-256 as a key, before
     *     any caller resolves it as a path
     */
    public static Map<String, String> packageKeys(Output o) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String line : o.classpath()) {
            if (line.startsWith(PACKAGE_LINE)) {
                String[] f = line.substring(PACKAGE_LINE.length()).split(" ");
                if (f.length != 2 || !CompileClasspath.KEY.matcher(f[1]).matches()) {
                    throw new IngotException("the class path of " + o.path() + " " + o.version() + " names " + line
                            + ", which is not the key of a compiled output");
                }
                out.put(f[0], f[1]);
            }
        }
        return out;
    }

    private static final String PACKAGE_LINE = "package ";

    /**
     * The entry of {@code o}, which may not exist: the prebuilt entry this build approves when it
     * exists ({@link #prebuiltEntry}), otherwise the entry compiled from source.
     */
    public Path entry(Output o) {
        java.util.Optional<Path> prebuiltEntry = prebuiltEntry(o);
        if (prebuiltEntry.isPresent() && Files.isDirectory(prebuiltEntry.get(), LinkOption.NOFOLLOW_LINKS)) {
            return prebuiltEntry.get();
        }
        return root.resolve(o.key());
    }

    /**
     * Where a prebuilt output of {@code o} lives, when this build approves one (ADR-0027): a key of
     * its own, the SHA-256 of the compile key and the statement, so a build that did not opt in,
     * or no longer trusts the signer, or locks another statement, never reads it.
     */
    private java.util.Optional<Path> prebuiltEntry(Output o) {
        PrebuiltJars from = prebuilt;
        return from == null ? java.util.Optional.empty()
                : from.approved(o).map(s -> root.resolve(sha256(o.key() + "\nprebuilt " + s + "\n")));
    }

    /** The Maven repository of {@code o}'s entry, for a build tool to read. */
    public Path repository(Output o) {
        return entry(o).resolve(REPOSITORY);
    }

    /** The jar of {@code o}'s entry, for a class path; it exists once {@code o} is {@link #present}. */
    public Path jar(Output o) {
        return entry(o).resolve(o.jar());
    }

    /** Whether {@code o} was compiled, or a prebuilt output this build approves is stored: one or two {@code stat}s. */
    public boolean present(Output o) {
        return Files.isDirectory(entry(o), LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * Compiles {@code o} with Ingot alone unless its entry exists, after the packages of its
     * closure, against their jars. Only for a {@link Output#selfContained()} output.
     *
     * @param plan every output of the build list ({@link #plan})
     * @return whether anything was compiled
     */
    public boolean ensure(Output o, Map<String, Output> plan) {
        return ensure(o, plan, new HashSet<>());
    }

    private boolean ensure(Output o, Map<String, Output> plan, Set<String> visiting) {
        if (!o.selfContained()) {
            throw new IllegalArgumentException(o.path() + " needs Maven artifacts to compile: " + o.maven());
        }
        if (present(o)) {
            return false;
        }
        if (!visiting.add(o.path())) {
            throw new IngotException(o.path() + " depends on itself through " + o.closure() + "; binary mode cannot compile a cycle");
        }
        PrebuiltJars from = prebuilt;
        java.util.Optional<Path> target = prebuiltEntry(o);
        java.util.Optional<Prebuilt.Jars> asset = target.isEmpty() ? java.util.Optional.empty() : from.jars(o, plan);
        if (asset.isPresent()) {
            publish(o, new JavaCompilation.Jars(asset.get().jar(), asset.get().sources()), target.get(),
                    PREBUILT + "\nprebuilt " + from.approved(o).orElseThrow());
            return true;
        }
        List<Path> classpath = new ArrayList<>();
        for (String c : o.closure()) {
            Output d = plan.get(c);
            ensure(d, plan, visiting);
            classpath.add(entry(d).resolve(d.jar()));
        }
        publish(o, JavaCompilation.compile(o, classpath, List.of()));
        return true;
    }

    /**
     * Compiles {@code planned} against the class path the host build resolved (the Maven artifacts
     * and the packages of its closure) and publishes it under its effective key
     * ({@link #effective}), unless that entry exists.
     *
     * @param processorPath the annotation processor path of {@code planned} (ADR-0020), which the
     *     host resolved and the core checked against {@code ingot.lock} ({@code Processors.verify})
     *     before this call; empty without processors
     * @return the effective output, whose entry is present, or empty when nothing was stored
     *     because the processor path is not pinned yet
     */
    public java.util.Optional<Output> store(Output planned, CompileClasspath classpath, List<Path> processorPath) {
        if (!planned.processors().isEmpty() && processorPath.isEmpty()) {
            throw new IngotException(planned.path() + " " + planned.version() + " declares annotation processors "
                    + planned.processors() + " but its processor path is empty");
        }
        Output o = effective(planned, classpath.lines());
        if (present(o)) {
            return java.util.Optional.of(o);
        }
        if (!o.processors().isEmpty() && !pinnedPath(o, processorPath)) {
            // The key would not name these processor bytes (ADR-0020, M1 of the ING-43 review): compile
            // nothing into the shared cache; the host build keeps its own compile.
            warnings.accept("the compiled output of " + o.path() + " " + o.version() + " is not stored: its annotation processor"
                    + " path is not pinned in ingot.lock with these bytes yet");
            return java.util.Optional.empty();
        }
        publish(o, JavaCompilation.compile(o, classpath.files(), processorPath));
        return java.util.Optional.of(o);
    }

    /** Whether the files of {@code processorPath} have exactly the SHA-256s {@code o}'s key names. */
    private static boolean pinnedPath(Output o, List<Path> processorPath) {
        if (o.processorJars().isEmpty()) {
            return false;
        }
        List<String> expected = new ArrayList<>(o.processorJars().stream().map(j -> j.substring(j.lastIndexOf(' ') + 1)).toList());
        List<String> actual = new ArrayList<>(processorPath.stream().map(Processors::sha256).toList());
        expected.sort(null);
        actual.sort(null);
        return expected.equals(actual);
    }

    /**
     * Checks the jars of {@code o}'s entry against the SHA-256 its record holds. An entry that
     * differs, or has no readable record, is moved away with a warning, so the next
     * {@link #ensure} or {@link #store} compiles it again.
     *
     * @return whether the entry is present and intact
     */
    public boolean verify(Output o) {
        if (!present(o)) {
            return false;
        }
        Path entry = entry(o);
        String problem = null;
        try {
            for (String line : Files.readString(entry.resolve(RECORD), StandardCharsets.UTF_8).split("\n")) {
                if (!line.startsWith(FILE)) {
                    continue;
                }
                String[] f = line.substring(FILE.length()).split(" ");
                if (!sha256(Files.readAllBytes(entry.resolve(f[0]))).equals(f[1])) {
                    problem = f[0] + " does not match its recorded SHA-256";
                    break;
                }
            }
        } catch (IOException | RuntimeException e) {
            problem = "it cannot be read (" + e.getMessage() + ")";
        }
        if (problem == null) {
            return true;
        }
        warnings.accept("the compiled output of " + o.path() + " " + o.version() + " in " + entry + " was changed: " + problem
                + "; it is compiled again");
        try {
            Path aside = temporary(o);
            HomeFiles.move(entry, aside, StandardCopyOption.ATOMIC_MOVE);
            delete(aside);
        } catch (IOException e) {
            throw new IngotException("cannot remove the changed output " + entry + ": " + e.getMessage(), e);
        }
        return false;
    }

    /** A line of the record that names an entry file and its SHA-256. */
    private static final String FILE = "file ";

    /**
     * Writes {@code o}'s entry in {@code build/tmp} and renames it into place. When the entry
     * already exists (another writer won the race between {@link #present} and the rename) the
     * existing one is kept and the temporary copy removed.
     */
    void publish(Output o, JavaCompilation.Jars jars) {
        publish(o, jars, null);
    }

    /** The record line of an entry imported from a cache directory (ING-33), which export leaves out unless asked. */
    static final String IMPORTED = "origin cache";

    /** The record line of an entry whose jars came from a release asset (ADR-0027), which export leaves out unless asked. */
    static final String PREBUILT = "origin prebuilt";

    /** Whether a record names an origin other than a compile in this home, so export leaves it out unless asked. */
    static boolean foreign(String record) {
        return record.lines().anyMatch(l -> l.equals(IMPORTED) || l.equals(PREBUILT));
    }

    /** {@link #publish(Output, JavaCompilation.Jars)}; {@code imported} marks an entry that came from a cache directory. */
    void publish(Output o, JavaCompilation.Jars jars, boolean imported) {
        publish(o, jars, imported ? IMPORTED : null);
    }

    private void publish(Output o, JavaCompilation.Jars jars, String origin) {
        publish(o, jars, root.resolve(o.key()), origin);
    }

    /**
     * {@link #publish(Output, JavaCompilation.Jars)} into {@code entry}, with {@code origin} lines in
     * the record, or none when it is {@code null}.
     */
    private void publish(Output o, JavaCompilation.Jars jars, Path entry, String origin) {
        Path tmp = null;
        try {
            tmp = temporary(o);
            Files.createDirectories(tmp);
            byte[] pom = MavenMetadata.pom(o).getBytes(StandardCharsets.UTF_8);
            byte[] module = MavenMetadata.module(o, jars).getBytes(StandardCharsets.UTF_8);
            write(tmp.resolve(o.jar()), jars.jar());
            write(tmp.resolve(o.file("-sources.jar")), jars.sources());
            write(tmp.resolve(o.file(".pom")), pom);
            write(tmp.resolve(o.file(".module")), module);
            StringBuilder record = new StringBuilder(o.encode());
            if (origin != null) {
                record.append(origin).append('\n');
            }
            record.append(FILE).append(o.jar()).append(' ').append(sha256(jars.jar())).append('\n');
            record.append(FILE).append(o.file("-sources.jar")).append(' ').append(sha256(jars.sources())).append('\n');
            write(tmp.resolve(RECORD), record.toString().getBytes(StandardCharsets.UTF_8));
            try {
                HomeFiles.move(tmp, entry, StandardCopyOption.ATOMIC_MOVE);
                tmp = null;
            } catch (AtomicMoveNotSupportedException e) {
                throw new IngotException("cannot publish " + entry + ": the file system cannot rename it atomically", e);
            } catch (IOException e) {
                // rename(2) onto an existing directory fails with EEXIST or ENOTEMPTY, which the JDK
                // reports as FileAlreadyExistsException or a plain FileSystemException. Either way,
                // another process published the same key first, with the same bytes: keep its entry.
                if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                    throw e;
                }
            }
        } catch (IOException e) {
            throw new IngotException("cannot write the compiled output of " + o.path() + " " + o.version() + " to " + root + ": "
                    + e.getMessage(), e);
        } finally {
            if (tmp != null) {
                delete(tmp);
            }
        }
    }

    private Path temporary(Output o) {
        return root.resolve(TEMPORARY).resolve(o.key().substring(0, 12) + "-" + Long.toHexString(ProcessHandle.current().pid())
                + "-" + Long.toHexString(ThreadLocalRandom.current().nextLong()));
    }

    private void write(Path file, byte[] content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, content);
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r--r--r--"));
        } else {
            // Windows (ING-88): every project of the machine reads the entry in place. Best effort.
            HomeFiles.markReadOnly(file, warnings);
        }
    }

    /** Counts entries and their size, and temporary directories; reads no content. */
    public Usage usage() {
        long[] n = new long[3];
        for (Path e : entries()) {
            n[0]++;
            n[1] += GitSource.size(e);
        }
        n[2] = list(root.resolve(TEMPORARY)).size();
        return new Usage(n[0], n[1], n[2]);
    }

    /**
     * Deletes every entry compiled from a tree that is not in {@code trees} (tree names, as
     * {@code GitSource.treeName}), and every temporary directory, when it was last modified
     * before {@code cutoff}. An entry whose record cannot be read is removed too.
     */
    public Removed retain(Set<String> trees, Instant cutoff) {
        long[] n = new long[3];
        for (Path e : entries()) {
            if (!olderThan(e, cutoff) || (live(e, trees) && !planless(e))) {
                continue;
            }
            long size = GitSource.size(e);
            delete(e);
            if (!Files.exists(e, LinkOption.NOFOLLOW_LINKS)) {
                n[0]++;
                n[1] += size;
            }
        }
        for (Path t : list(root.resolve(TEMPORARY))) {
            if (olderThan(t, cutoff)) {
                delete(t);
                n[2]++;
            }
        }
        return new Removed(n[0], n[1], n[2]);
    }

    private static boolean live(Path entry, Set<String> trees) {
        try {
            return trees.containsAll(Output.decode(Files.readString(entry.resolve(RECORD), StandardCharsets.UTF_8)).trees());
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Whether {@code entry} holds a package with Maven artifacts under its planned key, as Ingot
     * wrote them before ING-74: no build reads such an entry any more.
     */
    private static boolean planless(Path entry) {
        try {
            Output o = Output.decode(Files.readString(entry.resolve(RECORD), StandardCharsets.UTF_8));
            return !o.maven().isEmpty() && o.classpath().isEmpty();
        } catch (IOException | RuntimeException e) {
            // An unreadable record is not live either ({@link #live}); this keeps nothing else.
            return false;
        }
    }

    private List<Path> entries() {
        return list(root).stream().filter(p -> p.getFileName().toString().length() == 64).toList();
    }

    private static boolean olderThan(Path p, Instant cutoff) {
        try {
            return Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).lastModifiedTime().toInstant()
                    .isBefore(cutoff);
        } catch (IOException e) {
            return false;
        }
    }

    private static List<Path> list(Path dir) {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, p -> Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS))) {
            List<Path> out = new ArrayList<>();
            s.forEach(out::add);
            out.sort(null);
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list " + dir + ": " + e.getMessage(), e);
        }
    }

    /**
     * Removes a directory tree under {@link #root}, read-only files included: their directories are
     * writable, and on Windows the mark is cleared on each file as it goes. Output files are never
     * hard links, so no other name needs its mark back.
     */
    private void delete(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                HomeFiles.deleteOwned(root, p);
            }
        } catch (IOException | UncheckedIOException e) {
            // Left for the next prune.
        }
    }

    static String sha256(byte[] content) {
        return HexFormat.of().formatHex(digest("SHA-256", content));
    }

    static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    static byte[] digest(String algorithm, byte[] content) {
        try {
            return MessageDigest.getInstance(algorithm).digest(content);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides " + algorithm, e);
        }
    }
}
