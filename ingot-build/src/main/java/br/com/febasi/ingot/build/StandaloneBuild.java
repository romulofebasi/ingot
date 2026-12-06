package br.com.febasi.ingot.build;

import br.com.febasi.ingot.HomeFiles;
import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.manifest.Dependency;
import br.com.febasi.ingot.manifest.DependencyKind;
import br.com.febasi.ingot.manifest.GitDependency;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.maven.MavenArtifact;
import br.com.febasi.ingot.maven.MavenResolution;
import br.com.febasi.ingot.maven.MavenResolver;
import br.com.febasi.ingot.maven.MavenScope;
import br.com.febasi.ingot.output.Output;
import br.com.febasi.ingot.output.CompileClasspath;
import br.com.febasi.ingot.output.JavaSources;
import br.com.febasi.ingot.output.OutputCache;
import br.com.febasi.ingot.prebuilt.GitHubReleases;
import br.com.febasi.ingot.prebuilt.ReleaseAssets;
import br.com.febasi.ingot.processor.Processors;
import br.com.febasi.ingot.resolve.Classpaths;
import br.com.febasi.ingot.resolve.Resolution;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * The standalone build (ING-16, ADR-0009, docs/standalone.md): {@code ingot build}, {@code test},
 * {@code run} and {@code package} without Gradle or Maven, with no plugins and no build scripts.
 *
 * <p>Every command first brings the lock up to date the way {@code ingot lock} does: the core
 * resolves and materializes the git packages, and {@link MavenResolver} pins the Maven artifacts
 * of the whole build list. Git packages are compiled once per machine into the output cache of
 * binary mode (ING-32) and consumed as jars. Then each unit (the root package and every
 * workspace member) is compiled with {@code javax.tools} in this process, members in parallel
 * once the members they depend on are built, and skipped when its fingerprint is unchanged.
 */
public final class StandaloneBuild {
    /**
     * @param locked fail instead of changing {@code ingot.lock} ({@code --locked})
     * @param refresh ask the git hosts and resolve the Maven graph even when the lock answers
     * @param verify hash cached trees, compiled packages and Maven files again
     * @param offline never contact a Maven repository
     */
    public record Options(boolean locked, boolean refresh, boolean verify, boolean offline) {
        public static final Options DEFAULT = new Options(false, false, false, false);
    }

    /**
     * Which tests run: {@code classes} are class name patterns ({@code *} matches anything; a
     * pattern without a dot matches the simple name), {@code tags} JUnit tag expressions, and
     * {@code extra} options passed to the console launcher as they are.
     */
    public record TestFilter(List<String> classes, List<String> tags, List<String> extra) {
        public static final TestFilter ALL = new TestFilter(List.of(), List.of(), List.of());

        public TestFilter {
            classes = List.copyOf(classes);
            tags = List.copyOf(tags);
            extra = List.copyOf(extra);
        }
    }

    /** What {@link #build} did: units compiled, units already up to date, and the jars. */
    public record Built(int compiled, int upToDate, List<Path> jars) {}

    /** What {@link #pack} wrote: the jar to run, and the {@code lib/} directory next to it (absent for a fat jar). */
    public record Packaged(Path jar, Path lib, int libraries) {}

    private static final String LAUNCHER = "org.junit.platform.console.ConsoleLauncher";
    private static final String LAUNCHER_CLASS = "org/junit/platform/console/ConsoleLauncher.class";

    private final Workspace workspace;
    private final Path home;
    private final Map<String, String> env;
    private final PrintStream out;
    private final PrintStream err;
    private final int jobs;
    /**
     * The project whose manifests decide which annotation processors may run, when it is not
     * {@link #workspace}: the working tree, while another commit of it is built (ING-51).
     */
    private Workspace trusted;
    /** Where build progress goes: {@code out}, except for {@code ingot run}, whose standard output is the program's. */
    private PrintStream progress;
    /** Where prebuilt jars are downloaded from, when the root opts in (ADR-0027). */
    private ReleaseAssets assets = new GitHubReleases();

    /**
     * @param workspace the project, with the git source the CLI configured ({@code --verify} included)
     * @param home the Ingot home: the output cache and the Maven repository live there
     * @param env where Maven repository credentials are read from
     * @param out progress lines, and the output of tests and of {@code ingot run}
     * @param err warnings, and the error output of tests and of {@code ingot run}
     */
    public StandaloneBuild(Workspace workspace, Path home, Map<String, String> env, PrintStream out, PrintStream err) {
        this.workspace = workspace;
        this.home = home;
        this.env = Map.copyOf(env);
        this.out = out;
        this.err = err;
        this.progress = out;
        this.jobs = Math.max(1, Runtime.getRuntime().availableProcessors());
    }

    /**
     * Builds {@link #workspace}, an export of another commit, with {@code trusted}'s consent
     * instead of its own: its git packages run only the processors {@code trusted}'s root
     * manifest allows, and its own packages only the processors {@code trusted}'s same packages
     * declare. So a commit cannot run code at build time by allowing or declaring a processor
     * (docs/release.md#how-a-version-is-built).
     */
    public StandaloneBuild trusted(Workspace trusted) {
        this.trusted = trusted;
        return this;
    }

    /**
     * Downloads prebuilt jars from {@code assets} instead of GitHub releases (ADR-0027), for a
     * root that declares {@code [prebuilt] use = "signed"}.
     *
     * @return this build
     */
    public StandaloneBuild assets(ReleaseAssets assets) {
        this.assets = assets;
        return this;
    }

    /**
     * Fails, before anything is resolved or downloaded, when the build of another commit would
     * fetch from a repository, or run a processor jar, that the working tree ({@link #trusted})
     * does not already use: its {@code [maven-repositories]} must be the working tree's (credentials
     * are found by repository id, so an id must keep its URL), and every {@code [[processor]]} and
     * {@code [[processor-path]]} entry of its lock must be in the working tree's lock.
     */
    private void requireTrustedSources() {
        if (trusted == null) {
            return;
        }
        List<br.com.febasi.ingot.manifest.MavenRepository> mine = trusted.manifest().mavenRepositories();
        List<br.com.febasi.ingot.manifest.MavenRepository> theirs = workspace.manifest().mavenRepositories();
        if (!mine.equals(theirs)) {
            throw new IngotException("its [maven-repositories] (" + repositories(theirs) + ") are not the working tree's ("
                    + repositories(mine) + "). A build of another commit resolves only from the working tree's repositories, so it"
                    + " can neither add one nor send the credentials of a repository id to another URL"
                    + " (docs/release.md#how-a-version-is-built)");
        }
        Lockfile own = Lockfile.read(workspace.directory()).orElse(null);
        if (own == null) {
            return;
        }
        Lockfile known = Lockfile.read(trusted.directory()).orElse(null);
        Set<String> pinned = new HashSet<>();
        if (known != null) {
            known.processors().forEach(e -> pinned.add(e.artifact() + " " + e.version() + " " + e.hash()));
        }
        for (br.com.febasi.ingot.lock.ProcessorLockEntry e : own.processors()) {
            if (!pinned.contains(e.artifact() + " " + e.version() + " " + e.hash())) {
                throw new IngotException("its " + Lockfile.FILE_NAME + " pins the annotation processor jar " + e.gav() + " (" + e.hash()
                        + "), which the working tree's " + Lockfile.FILE_NAME + " does not pin. A build of another commit runs only"
                        + " processor jars the working tree has locked (docs/release.md#how-a-version-is-built)");
            }
        }
        for (br.com.febasi.ingot.lock.ProcessorPath p : own.processorPaths()) {
            if (known == null || !known.processorPath(p.pkg()).equals(java.util.Optional.of(p))) {
                throw new IngotException("its " + Lockfile.FILE_NAME + " records a processor path for " + p.pkg() + " ("
                        + String.join(", ", p.processors()) + ") that the working tree's " + Lockfile.FILE_NAME + " does not."
                        + " A build of another commit runs only processor jars the working tree has locked"
                        + " (docs/release.md#how-a-version-is-built)");
            }
        }
    }

    private static String repositories(List<br.com.febasi.ingot.manifest.MavenRepository> repositories) {
        return repositories.isEmpty() ? "none" : String.join(", ", repositories.stream().map(r -> r.id() + " = " + r.url()).toList());
    }

    /** Fails when {@code u} declares a processor that the same package of {@link #trusted} does not. */
    private void requireTrustedProcessors(Unit u) {
        List<br.com.febasi.ingot.manifest.AnnotationProcessor> declared = u.manifest().build().processors();
        if (trusted == null || declared.isEmpty()) {
            return;
        }
        Manifest mine = u.path() == null ? trusted.manifest() : trusted.members().stream().filter(m -> m.path().equals(u.path()))
                .map(Workspace.Member::manifest).findFirst().orElse(null);
        Set<String> known = new HashSet<>();
        if (mine != null) {
            mine.build().processors().forEach(ap -> known.add(ap.gav()));
        }
        List<String> extra = declared.stream().filter(ap -> !known.contains(ap.gav()))
                .map(br.com.febasi.ingot.manifest.AnnotationProcessor::spelling).toList();
        if (!extra.isEmpty()) {
            throw new IngotException(u.label() + " declares the annotation processors " + String.join(", ", extra) + ", which the"
                    + " working tree's " + u.label() + " does not. Processors run code at build time, so a build of another commit"
                    + " runs only those the working tree declares or allows (docs/release.md#how-a-version-is-built)");
        }
    }

    // Resolution ---------------------------------------------------------------------------------

    /** The resolved project: the build list, its Maven artifacts, the jar of every git package, the units. */
    private record Project(Resolution resolution, MavenResolution maven, Map<String, Path> packageJars, List<Unit> units,
            Map<String, Unit> byPath, Options options) {}

    private Project resolve(Options o) {
        requireTrustedSources();
        Workspace.LockResult git = workspace.lock(o.locked(), true, o.refresh());
        // ADR-0020: a package of the build list runs annotation processors only when the root allows each one.
        Processors.requireAllowed((trusted == null ? workspace : trusted).manifest(), git.resolution());
        // ING-111: a package Ingot cannot build fails before anything resolves or compiles, even
        // when an output of it is cached already.
        for (var pkg : git.resolution().packages()) {
            JavaSources.require(pkg.path() + " " + pkg.version(), git.sources().get(pkg.path()).directory());
        }
        MavenResolution maven = new MavenResolver(home, env).lock(workspace.directory(), git.resolution(),
                new MavenResolver.Options(o.locked(), o.offline(), o.refresh(), o.verify()));
        // Every processor path is resolved and checked against the lock before anything is
        // planned, so the keys of packages with processors name their pinned jars (ADR-0020).
        Map<String, List<Path>> processorPaths = new HashMap<>();
        for (var pkg : git.resolution().packages()) {
            List<Path> path = processorPath(pkg.path(), pkg.manifest().build().processors(), o);
            if (!path.isEmpty()) {
                processorPaths.put(pkg.path(), path);
            }
        }
        Lockfile pinned = Lockfile.read(workspace.directory()).orElse(git.lockfile());
        OutputCache cache = new OutputCache(home, w -> err.println("warning: " + w));
        // ADR-0027: with [prebuilt] use = "signed", a missing output may come from a verified release asset.
        // The build of another commit (ING-51) compiles everything: its manifest does not decide what to trust.
        if (trusted == null) {
            workspace.prebuilts(git.lockfile(), assets, w -> err.println("warning: " + w)).ifPresent(cache::prebuilt);
        }
        Map<String, Output> plan = cache.plan(git.resolution(), git.sources(), pinned);
        Map<String, Path> jars = new LinkedHashMap<>();
        for (Output output : plan.values()) {
            compiled(output, plan, cache, maven, processorPaths, o, jars, new HashSet<>());
        }
        List<Unit> units = units();
        Map<String, Unit> byPath = new HashMap<>();
        units.forEach(u -> byPath.put(u.path() == null ? "" : u.path(), u));
        return new Project(git.resolution(), maven, jars, units, byPath, o);
    }

    /**
     * The jar of a git package from the output cache, compiled first when it is missing: by Ingot
     * alone when it needs no Maven artifact ({@link OutputCache#ensure}), otherwise against the
     * jars of its closure and the compile class path of the Maven graph ({@link OutputCache#store}).
     */
    private Path compiled(Output o, Map<String, Output> plan, OutputCache cache, MavenResolution maven,
            Map<String, List<Path>> processorPaths, Options options, Map<String, Path> done, Set<String> visiting) {
        boolean verify = options.verify();
        Path known = done.get(o.path());
        if (known != null) {
            return known;
        }
        if (!visiting.add(o.path())) {
            throw new IngotException(o.path() + " depends on itself through " + o.closure() + "; it cannot be compiled");
        }
        // ING-74: the class path the output is compiled against enters its key when it has Maven
        // artifacts: the packages of its closure by entry key, the artifacts by their locked SHA-256.
        CompileClasspath classpath = new CompileClasspath();
        for (String c : o.closure()) {
            Path jar = compiled(plan.get(c), plan, cache, maven, processorPaths, options, done, visiting);
            Output d = plan.get(c);
            classpath.module(d.group() + ":" + d.name(), d.version(), jar, cache.root());
        }
        if (!o.selfContained()) {
            for (MavenArtifact a : maven.artifacts()) {
                if (MavenScope.COMPILE.includes(a.scope())) {
                    classpath.maven(a.artifact(), a.version(), a.file(), a.hash());
                }
            }
        }
        Output effective = OutputCache.effective(o, classpath.lines());
        boolean present = verify ? cache.verify(effective) : cache.present(effective);
        if (!present) {
            if (o.selfContained()) {
                cache.ensure(o, plan);
            } else {
                cache.store(o, classpath, processorPaths.getOrDefault(o.path(), List.of()));
            }
            progress.println("compiled " + o.path() + " " + o.version() + " into the output cache");
        }
        Path jar = cache.jar(effective);
        done.put(o.path(), jar);
        return jar;
    }

    /**
     * The checked processor path of a package that declares annotation processors (ADR-0020 rule
     * 10), resolved by {@link MavenResolver#processorPath}; empty without processors.
     */
    private List<Path> processorPath(String pkg, List<br.com.febasi.ingot.manifest.AnnotationProcessor> processors, Options o) {
        if (processors.isEmpty()) {
            return List.of();
        }
        return new MavenResolver(home, env).processorPath(workspace.directory(), workspace.manifest(), pkg, processors,
                new MavenResolver.Options(o.locked(), o.offline(), o.refresh(), o.verify()));
    }

    /** The root package unless it is only a workspace root without sources, then every member. */
    private List<Unit> units() {
        List<Workspace.Member> members = workspace.members();
        Set<String> local = Workspace.memberPaths(members);
        List<Unit> units = new ArrayList<>();
        Manifest root = workspace.manifest();
        if (members.isEmpty() || Files.isDirectory(workspace.directory().resolve("src"))) {
            units.add(unit(root.pkg().name(), null, workspace.directory(), root, local));
        }
        for (Workspace.Member m : members) {
            units.add(unit(m.manifest().pkg().name(), m.path(), m.directory(), m.manifest(), local));
        }
        Set<String> names = new HashSet<>();
        for (Unit u : units) {
            if (!names.add(u.name())) {
                throw new IngotException("two packages of the workspace are named \"" + u.name() + "\"; their jars would collide."
                        + " Give each [package] a distinct name");
            }
        }
        return units;
    }

    private static Unit unit(String name, String path, Path dir, Manifest m, Set<String> local) {
        Map<String, DependencyKind> members = new TreeMap<>();
        for (GitDependency d : m.gitDependencies()) {
            if (local.contains(d.path())) {
                members.put(d.path(), d.kind());
            }
        }
        Set<String> dev = new TreeSet<>();
        for (GitDependency d : m.gitDevDependencies()) {
            if (local.contains(d.path())) {
                dev.add(d.path());
            }
        }
        return new Unit(name, path, dir, m, members, dev);
    }

    // Class paths ----------------------------------------------------------------------------------

    /** The four class paths of a unit (ADR-0017 rule 7). */
    private enum Scope {
        COMPILE, RUNTIME, TEST_COMPILE, TEST_RUNTIME;

        boolean compiles() {
            return this == COMPILE || this == TEST_COMPILE;
        }

        boolean tests() {
            return this == TEST_COMPILE || this == TEST_RUNTIME;
        }

        /** Whether a direct dependency of this kind is on the class path. */
        boolean direct(DependencyKind kind) {
            return switch (this) {
                case COMPILE, TEST_COMPILE -> kind.compile();
                case RUNTIME -> kind.runtime();
                case TEST_RUNTIME -> true;
            };
        }

        /** Whether a dependency of a dependency, of this kind, is on the class path. */
        boolean inherited(DependencyKind kind) {
            return compiles() ? kind.exportsCompile() : kind.exportsRuntime();
        }

        MavenScope maven() {
            return switch (this) {
                case COMPILE -> MavenScope.COMPILE;
                case RUNTIME -> MavenScope.RUNTIME;
                case TEST_COMPILE, TEST_RUNTIME -> MavenScope.TEST;
            };
        }
    }

    /**
     * The jars a unit's {@code scope} sees, after its own classes: the members it reaches (their
     * jars), the git packages it reaches through its own edges and those of the members (the
     * core's {@link Classpaths}), then the Maven artifacts of the workspace's one Maven graph for
     * the scope, in Maven's order.
     */
    private List<Path> classpath(Unit u, Scope scope, Project p) {
        Set<String> members = new LinkedHashSet<>();
        u.members().forEach((path, kind) -> {
            if (scope.direct(kind)) {
                reach(path, scope, p, members);
            }
        });
        if (scope.tests()) {
            u.devMembers().forEach(path -> reach(path, scope, p, members));
        }
        Set<String> packages = new TreeSet<>(packages(own(u.manifest(), scope.tests(), d -> true), scope, p));
        for (String m : members) {
            Unit d = p.byPath().get(m);
            packages.addAll(packages(own(d.manifest(), false, scope::inherited), scope.compiles() ? Scope.COMPILE : Scope.RUNTIME, p));
        }
        List<Path> out = new ArrayList<>();
        for (String m : members) {
            out.add(p.byPath().get(m).jar());
        }
        for (String path : packages) {
            out.add(p.packageJars().get(path));
        }
        out.addAll(p.maven().classpath(scope.maven()));
        return out;
    }

    private void reach(String member, Scope scope, Project p, Set<String> out) {
        Unit d = p.byPath().get(member);
        if (d == null) {
            throw new IngotException(member + " is a workspace member without a package to build");
        }
        if (!out.add(member)) {
            return;
        }
        d.members().forEach((next, kind) -> {
            if (scope.inherited(kind)) {
                reach(next, scope, p, out);
            }
        });
    }

    /** The git packages {@code m} reaches for {@code scope}, by the core's class path rules. */
    private static List<String> packages(Manifest m, Scope scope, Project p) {
        Classpaths c = new Classpaths(new Resolution(m, p.resolution().packages()));
        return switch (scope) {
            case COMPILE -> c.rootCompile().packages();
            case RUNTIME -> c.rootRuntime().packages();
            case TEST_COMPILE -> c.rootTestCompile().packages();
            case TEST_RUNTIME -> c.rootTestRuntime().packages();
        };
    }

    /**
     * {@code m} without its edges to workspace members, which are built here and not packages of
     * the build list, keeping the dependencies {@code keep} accepts, with its dev-dependencies
     * when {@code dev}.
     */
    private Manifest own(Manifest m, boolean dev, Predicate<DependencyKind> keep) {
        Set<String> local = Workspace.memberPaths(workspace.members());
        Predicate<Dependency> external = d -> !(d instanceof GitDependency g && local.contains(g.path()));
        List<Dependency> deps = m.dependencies().stream().filter(external).filter(d -> keep.test(d.kind())).toList();
        List<Dependency> devDeps = dev ? m.devDependencies().stream().filter(external).toList() : List.of();
        return new Manifest(m.source(), m.pkg(), deps, devDeps);
    }

    // ingot build --------------------------------------------------------------------------------

    /** Compiles every unit and writes its jar; units whose inputs did not change are skipped. */
    public Built build(Options o) {
        long start = System.nanoTime();
        Project p = resolve(o);
        int[] counts = buildUnits(p);
        out.printf(Locale.ROOT, "built %d %s (%d compiled, %d up to date) in %.2fs%n", p.units().size(),
                p.units().size() == 1 ? "package" : "packages", counts[0], counts[1], (System.nanoTime() - start) / 1e9);
        return new Built(counts[0], counts[1], p.units().stream().map(Unit::jar).toList());
    }

    /** Builds the units in dependency order, independent ones in parallel; returns {compiled, up to date}. */
    private int[] buildUnits(Project p) {
        int[] counts = new int[2];
        Map<String, CompletableFuture<Void>> futures = new LinkedHashMap<>();
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(jobs, p.units().size()));
        try {
            for (Unit u : order(p)) {
                CompletableFuture<?>[] before = u.members().keySet().stream().map(futures::get).toArray(CompletableFuture[]::new);
                futures.put(key(u), CompletableFuture.allOf(before).thenRunAsync(() -> {
                    boolean compiled = buildMain(u, p);
                    synchronized (counts) {
                        counts[compiled ? 0 : 1]++;
                    }
                }, pool));
            }
            CompletableFuture.allOf(futures.values().toArray(CompletableFuture[]::new)).join();
        } catch (CompletionException e) {
            Throwable cause = e;
            while (cause instanceof CompletionException && cause.getCause() != null) {
                cause = cause.getCause();
            }
            if (cause instanceof RuntimeException r) {
                throw r;
            }
            throw new IngotException(cause.getMessage(), cause);
        } finally {
            pool.shutdownNow();
        }
        return counts;
    }

    private static String key(Unit u) {
        return u.path() == null ? "" : u.path();
    }

    /** The units with every member before the units that depend on it; a cycle is an error. */
    private static List<Unit> order(Project p) {
        List<Unit> out = new ArrayList<>();
        Set<String> done = new HashSet<>();
        for (Unit u : p.units()) {
            visit(u, p, done, new LinkedHashSet<>(), out);
        }
        return out;
    }

    private static void visit(Unit u, Project p, Set<String> done, LinkedHashSet<String> path, List<Unit> out) {
        if (done.contains(key(u))) {
            return;
        }
        if (!path.add(u.name())) {
            throw new IngotException("workspace members depend on each other in a cycle: " + String.join(" -> ", path) + " -> "
                    + u.name());
        }
        for (String m : u.members().keySet()) {
            visit(p.byPath().get(m), p, done, path, out);
        }
        path.remove(u.name());
        done.add(key(u));
        out.add(u);
    }

    /** Compiles {@code u}'s main sources and writes its jar unless its fingerprint is unchanged; returns whether it compiled. */
    private boolean buildMain(Unit u, Project p) {
        JavaSources.requireLocal(u.label(), u.directory());
        List<Path> classpath = classpath(u, Scope.COMPILE, p);
        requireTrustedProcessors(u);
        // ADR-0020: the unit's own processors, which are this repository's choice and need no consent.
        List<Path> processorPath = processorPath(u.path() == null ? Processors.ROOT : u.path(),
                u.manifest().build().processors(), p.options());
        List<String> options = Javac.options(u.release(), processorPath, u.manifest().build().optionArguments());
        Fingerprint f = new Fingerprint().line("main").line("compiler " + Javac.compilerId())
                .line("options " + String.join(" ", options)).line("main-class " + u.main())
                .tree("java", u.src("main", "java")).tree("resources", u.src("main", "resources")).classpath("compile", classpath);
        if (u.manifest().pkg().module() != null) {
            f.line("module " + u.manifest().pkg().module());
        }
        String fingerprint = f.hex();
        Path classes = u.classes("main");
        if (upToDate(u.state("main"), fingerprint, u.jar(), classes)) {
            progress.println(u.label() + " is up to date");
            return false;
        }
        long start = System.nanoTime();
        forget(u.state("main"));
        List<Path> sources = sources(u.src("main", "java"));
        compileInto(u.label() + " (main)", u, sources, classpath, classes, options, u.src("main", "resources"));
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("Main-Class", u.main());
        attributes.put("Automatic-Module-Name", automaticModuleName(u, classes));
        Jars.write(u.jar(), Jars.jar(Jars.files(classes), Jars.manifest(attributes)));
        remember(u.state("main"), fingerprint);
        progress.printf(Locale.ROOT, "compiled %s (%d %s) in %.2fs%n", u.label(), sources.size(), sources.size() == 1 ? "source" : "sources",
                (System.nanoTime() - start) / 1e9);
        return true;
    }

    /**
     * The {@code Automatic-Module-Name} of {@code u}'s jar (ING-75): its {@code [package] module},
     * unless {@code classes} holds a {@code module-info.class}, which names the module itself;
     * {@code null} without a module.
     */
    private static String automaticModuleName(Unit u, Path classes) {
        String module = u.manifest().pkg().module();
        return module == null || Files.exists(classes.resolve("module-info.class"), LinkOption.NOFOLLOW_LINKS) ? null : module;
    }

    /** Recreates {@code classes}, compiles {@code sources} into it and copies {@code resources} next to them. */
    private void compileInto(String what, Unit u, List<Path> sources, List<Path> classpath, Path classes, List<String> options,
            Path resources) {
        delete(classes);
        try {
            Files.createDirectories(classes);
        } catch (IOException e) {
            throw new IngotException("cannot create " + classes + ": " + e.getMessage(), e);
        }
        if (!sources.isEmpty()) {
            Javac.compile(what, u.directory(), sources, classpath, classes, options, w -> err.println("warning: " + w));
        }
        for (Map.Entry<String, byte[]> r : Jars.files(resources).entrySet()) {
            Path target = classes.resolve(r.getKey());
            try {
                Files.createDirectories(target.getParent());
                Files.write(target, r.getValue());
            } catch (IOException e) {
                throw new IngotException("cannot copy " + r.getKey() + " to " + classes + ": " + e.getMessage(), e);
            }
        }
    }

    private static boolean upToDate(Path state, String fingerprint, Path... outputs) {
        for (Path o : outputs) {
            if (!Files.exists(o, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
        }
        try {
            return Files.isRegularFile(state) && Files.readString(state, StandardCharsets.UTF_8).strip().equals(fingerprint);
        } catch (IOException e) {
            return false;
        }
    }

    private static void remember(Path state, String fingerprint) {
        try {
            Files.createDirectories(state.getParent());
            Files.writeString(state, fingerprint + "\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IngotException("cannot write " + state + ": " + e.getMessage(), e);
        }
    }

    private static void forget(Path state) {
        try {
            Files.deleteIfExists(state);
        } catch (IOException e) {
            throw new IngotException("cannot remove " + state + ": " + e.getMessage(), e);
        }
    }

    private static List<Path> sources(Path dir) {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS) && f.toString().endsWith(".java")).sorted().toList();
        } catch (IOException | UncheckedIOException e) {
            throw new IngotException("cannot read " + dir + ": " + e.getMessage(), e);
        }
    }

    private static void delete(Path root) {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                // A jar just written or run can be held for a moment on Windows (a virus scanner).
                // Ingot owns the directory it deletes here (a unit's build output), so a read-only
                // mark carried over by a copy is cleared.
                HomeFiles.deleteOwned(root, p);
            }
        } catch (IOException | UncheckedIOException e) {
            throw new IngotException("cannot remove " + root + ": " + e.getMessage(), e);
        }
    }

    // ingot test ---------------------------------------------------------------------------------

    /**
     * Builds, compiles the tests of every unit that has {@code src/test/java}, and runs them with
     * the JUnit Platform console launcher in a forked JVM, one unit after the other.
     *
     * @return 0 when every test passed, 1 when a test failed or a filter matched no test
     */
    public int test(Options o, TestFilter filter) {
        Project p = resolve(o);
        buildUnits(p);
        int failed = 0;
        int ran = 0;
        for (Unit u : order(p)) {
            List<Path> sources = sources(u.src("test", "java"));
            if (sources.isEmpty()) {
                continue;
            }
            ran++;
            if (testUnit(u, p, sources, filter) != 0) {
                failed++;
            }
        }
        if (ran == 0) {
            out.println("no tests: no package has sources in src/test/java");
            return 0;
        }
        if (failed > 0) {
            err.println("error: tests failed in " + failed + " of " + ran + (ran == 1 ? " package" : " packages")
                    + "; reports are in build/test-results");
            return 1;
        }
        return 0;
    }

    private int testUnit(Unit u, Project p, List<Path> sources, TestFilter filter) {
        Path classes = u.classes("test");
        List<Path> runtime = new ArrayList<>(List.of(classes, u.jar()));
        runtime.addAll(classpath(u, Scope.TEST_RUNTIME, p));
        if (runtime.stream().noneMatch(StandaloneBuild::hasLauncher)) {
            throw new IngotException("ingot test runs the JUnit Platform console launcher, resolved like any other Maven artifact,"
                    + " and the test class path of " + u.label() + " has none. Add it to [dev-dependencies] at the version of your"
                    + " JUnit Platform, next to your test engine, for example:\n"
                    + "  \"maven:org.junit.jupiter:junit-jupiter\" = \"6.0.1\"\n"
                    + "  \"maven:org.junit.platform:junit-platform-console\" = \"6.0.1\"\n"
                    + "(docs/standalone.md#tests)");
        }
        List<Path> compile = new ArrayList<>(List.of(u.jar()));
        compile.addAll(classpath(u, Scope.TEST_COMPILE, p));
        List<String> options = Javac.options(u.release(), List.of());
        String fingerprint = new Fingerprint().line("test").line("compiler " + Javac.compilerId())
                .line("options " + String.join(" ", options)).tree("java", u.src("test", "java"))
                .tree("resources", u.src("test", "resources")).classpath("compile", compile).hex();
        if (!upToDate(u.state("test"), fingerprint, classes)) {
            forget(u.state("test"));
            compileInto(u.label() + " (test)", u, sources, compile, classes, options, u.src("test", "resources"));
            remember(u.state("test"), fingerprint);
        }
        Path reports = u.build().resolve("test-results");
        delete(reports);
        List<String> args = new ArrayList<>(List.of("execute", "--disable-banner", "--disable-ansi-colors", "--details=tree",
                "--fail-if-no-tests", "--scan-class-path", classes.toAbsolutePath().toString(), "--reports-dir",
                reports.toAbsolutePath().toString()));
        for (String c : filter.classes()) {
            args.add("--include-classname");
            args.add(classPattern(c));
        }
        for (String t : filter.tags()) {
            args.add("--include-tag");
            args.add(t);
        }
        args.addAll(filter.extra());
        out.println("testing " + u.label());
        int code = Processes.java(u.directory(), u.build().resolve(".ingot").resolve("test.args"), List.of("-ea"), runtime, LAUNCHER,
                args, out, err);
        if (code == 2) {
            err.println("error: no test of " + u.label() + " matched" + (filter.equals(TestFilter.ALL) ? "" : " the filters"));
        }
        return code;
    }

    /** Whether {@code entry} holds the console launcher's main class. */
    private static boolean hasLauncher(Path entry) {
        if (Files.isDirectory(entry)) {
            return Files.isRegularFile(entry.resolve(LAUNCHER_CLASS));
        }
        if (!Files.isRegularFile(entry)) {
            return false;
        }
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(entry.toFile())) {
            return zip.getEntry(LAUNCHER_CLASS) != null;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * A {@code --include-classname} regular expression for a class pattern: {@code *} matches any
     * characters, and a pattern without a dot matches the simple name in any package.
     */
    static String classPattern(String pattern) {
        List<String> parts = new ArrayList<>();
        for (String part : pattern.split("\\*", -1)) {
            parts.add(part.isEmpty() ? "" : java.util.regex.Pattern.quote(part));
        }
        return "^" + (pattern.indexOf('.') < 0 ? "(.*\\.)?" : "") + String.join(".*", parts) + "$";
    }

    // ingot run ----------------------------------------------------------------------------------

    /**
     * Builds, then runs the main class of the selected unit ({@code [package] main}) in a forked
     * JVM with its runtime class path, in the unit's directory.
     *
     * @param member a member's name or subdirectory, or {@code null} for the only unit with a main class
     * @return the program's exit code
     */
    public int run(Options o, String member, List<String> args) {
        progress = err;
        Project p = resolve(o);
        Unit u = select(p, member, true);
        if (u.main() == null) {
            throw new IngotException(u.label() + " has no main class: add main = \"com.example.Main\" to its [package] table");
        }
        buildUnits(p);
        List<Path> runtime = new ArrayList<>(List.of(u.jar()));
        runtime.addAll(classpath(u, Scope.RUNTIME, p));
        return Processes.java(u.directory(), u.build().resolve(".ingot").resolve("run.args"), List.of(), runtime, u.main(), args, out, err);
    }

    private static Unit select(Project p, String member, boolean needsMain) {
        if (member != null) {
            for (Unit u : p.units()) {
                if (u.name().equals(member) || (u.path() != null && (u.path().equals(member) || u.path().endsWith("/" + member)))) {
                    return u;
                }
            }
            throw new IngotException("no package of this project is named " + member + "; packages: "
                    + String.join(", ", p.units().stream().map(Unit::name).toList()));
        }
        if (p.units().size() == 1) {
            return p.units().getFirst();
        }
        List<Unit> candidates = p.units().stream().filter(u -> !needsMain || u.main() != null).toList();
        if (candidates.size() == 1) {
            return candidates.getFirst();
        }
        throw new IngotException("this workspace has several packages" + (needsMain ? " with a main class" : "")
                + "; choose one with --member <name>: " + String.join(", ", (candidates.isEmpty() ? p.units() : candidates).stream()
                .map(Unit::name).toList()));
    }

    /**
     * A path relative to the package as the CLI prints it: with {@code /} on every system, so
     * output and the scripts that read it are the same on Windows (ING-66).
     */
    static String shown(Path relative) {
        return shown(relative.toString());
    }

    static String shown(String relative) {
        return relative.replace('\\', '/');
    }

    // ingot package ------------------------------------------------------------------------------

    /**
     * Builds, then writes {@code build/dist} for the selected unit: {@code <name>.jar} with a
     * {@code Class-Path} to the runtime class path copied into {@code build/dist/lib}, so
     * {@code java -jar build/dist/<name>.jar} runs it; with {@code fat}, a single
     * {@code <name>-all.jar} that merges every runtime jar instead. Nothing is shaded or
     * relocated (docs/standalone.md#packaging).
     */
    public Packaged pack(Options o, String member, boolean fat) {
        Project p = resolve(o);
        Unit u = select(p, member, false);
        buildUnits(p);
        List<Path> runtime = classpath(u, Scope.RUNTIME, p);
        Path dist = u.build().resolve("dist");
        delete(dist);
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("Main-Class", u.main());
        if (fat) {
            List<Path> jars = new ArrayList<>(List.of(u.jar()));
            jars.addAll(runtime);
            Jars.Merged merged = Jars.merge(jars, Jars.manifest(attributes));
            Path jar = dist.resolve(u.name() + "-all.jar");
            Jars.write(jar, merged.jar());
            out.println("wrote " + shown(u.directory().relativize(jar)) + " (" + jars.size() + " jars merged"
                    + (merged.duplicates() > 0 ? ", " + merged.duplicates() + " duplicate entries kept from the first jar" : "") + ")");
            return new Packaged(jar, null, runtime.size());
        }
        Path lib = dist.resolve("lib");
        List<String> names = new ArrayList<>();
        Set<String> taken = new HashSet<>();
        for (Path r : runtime) {
            String name = r.getFileName().toString();
            if (!taken.add(name)) {
                name = Integer.toHexString(r.toAbsolutePath().toString().hashCode()) + "-" + name;
                taken.add(name);
            }
            try {
                Files.createDirectories(lib);
                Files.copy(r, lib.resolve(name));
                // A jar of the output cache is read-only on Windows, and the copy would keep the mark.
                HomeFiles.clearCopiedMark(lib.resolve(name));
            } catch (IOException e) {
                throw new IngotException("cannot copy " + r + " to " + lib + ": " + e.getMessage(), e);
            }
            names.add("lib/" + name);
        }
        attributes.put("Class-Path", String.join(" ", names));
        // The thin jar holds the unit's classes only, so it is the same module; a fat jar merges others and names none.
        attributes.put("Automatic-Module-Name", automaticModuleName(u, u.classes("main")));
        SortedMap<String, byte[]> files = new TreeMap<>(Jars.files(u.classes("main")));
        Path jar = dist.resolve(u.name() + ".jar");
        Jars.write(jar, Jars.jar(files, Jars.manifest(attributes)));
        out.println("wrote " + shown(u.directory().relativize(jar)) + " and " + names.size() + (names.size() == 1 ? " library" : " libraries")
                + " in " + shown(u.directory().relativize(lib)));
        return new Packaged(jar, lib, names.size());
    }
}
