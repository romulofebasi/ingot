package br.com.febasi.ingot.cli;

import br.com.febasi.ingot.CacheTransport;
import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.StoreMaintenance;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.bundle.ExportPolicy;
import br.com.febasi.ingot.cli.adopt.BuildMode;
import br.com.febasi.ingot.cli.adopt.Check;
import br.com.febasi.ingot.cli.adopt.Doctor;
import br.com.febasi.ingot.cli.adopt.Init;
import br.com.febasi.ingot.cli.adopt.Library;
import br.com.febasi.ingot.cli.adopt.Machine;
import br.com.febasi.ingot.freshness.Freshness;
import br.com.febasi.ingot.json.Json;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.manifest.DependencyKind;
import br.com.febasi.ingot.manifest.ManifestParser;
import br.com.febasi.ingot.model.ModelBuilder;
import br.com.febasi.ingot.parallel.Parallel;
import br.com.febasi.ingot.resolve.Explanation;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import br.com.febasi.ingot.source.Materialized;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.store.Store;
import br.com.febasi.ingot.version.Version;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

/**
 * The {@code ingot} command. Exit codes: 0 success, 1 a failure the user can act on
 * (resolution, verification, git), 2 a usage error.
 */
public final class Main {
    static final int OK = 0;
    static final int FAILED = 1;
    static final int USAGE = 2;
    /** {@code ingot outdated --exit-code}: the report is complete and a direct dependency has a newer release. */
    static final int UPDATES = 3;

    /**
     * Commands after which the update hint may be shown: they print for a person, never the
     * model or JSON, and {@code outdated} and {@code update} already say everything.
     */
    private static final Set<String> HINTED = Set.of("lock", "fetch", "vendor", "tree", "resolve");

    private static final String HELP = """
            ingot: git-native dependencies for the JVM

            Usage: ingot [-C <dir>] <command> [options]

            Commands:
              init       Detect Gradle, Maven or a standalone project from its files and
                         set Ingot up: ingot.toml (a workspace for a multi-project build),
                         the Gradle plugin or the Maven extension. Prints the diff; --yes
                         applies it (--mode gradle|maven|standalone, --single, --force,
                         --no-plugin-repository). Ends with the offline doctor.
                         --library also proposes a library publishing kit: release and
                         CI workflows, TRUST.md and the badge (--package <path>,
                         --release-key <file>.pub); never pushes or tags
              doctor     Check git, the JDK, the build tool, INGOT_HOME, the lock and
                         the trust tools, with a fix for each problem; read-only and
                         offline (--online: one git ls-remote per host, --json)
              resolve    Print the build list without writing anything
              lock       Resolve and write ingot.lock
              fetch      Download and verify the sources of every locked package
                         --export <dir>: write them as a bundle (trusted worker);
                         --policy <file> refuses a lock naming other repositories
                         (--base-lock <file>, --allow-new <path>: pre-merge export)
                         --import <dir>: check a bundle against ingot.lock and use it
              vendor     Copy the locked sources into vendor/ingot with a provenance record
              tree       Show the dependency graph with versions and commits
              model      Print ingot.model/1 JSON for bridges and tools
              outdated   Compare every locked package with its host: newer releases
                         and moved or deleted tags. Read-only; never writes ingot.lock
              update <path> [<version>]
                         Raise the requirement of a direct dependency (default: the
                         newest compatible release) and write ingot.lock
              sbom       Print a CycloneDX 1.6 (default) or SPDX 2.3 SBOM of ingot.lock
                         (--format cyclonedx|spdx, --output <file>, --timestamp <time>)
              licenses   List the license of every locked package; --policy <file>
                         exits with 3 when a license violates the policy
              why <path> The requirement chain that selected the version of a package,
                         with each manifest and line; offline unless --refresh
              why-not <path> <version>
                         Why a version is not selected: the requirement, the major
                         boundary, a pre-release or a missing tag; offline unless --refresh
              build      Compile the package (and workspace members) into build/libs
                         with javac, against the locked git packages and Maven
                         artifacts; skipped when nothing changed (standalone mode)
              test       Build, then run the tests with the JUnit Platform console
                         launcher (--tests <pattern>, --tag <expr>, -- <launcher args>)
              run [-- <args>]
                         Build, then run [package] main with the runtime class path
              package    Build, then write build/dist/<name>.jar with its lib/ (--fat:
                         one runnable <name>-all.jar instead; nothing is shaded)
              release [major|minor|patch]
                         Compare the API of HEAD with the last release tag of the
                         package, check or compute the version and show the tag; a dry
                         run unless --yes (--override "<reason>", --sign, --package
                         <path> names the package in a signed tag, never pushes;
                         --prebuilt <dir> also writes a prebuilt jar the signed tag vouches for)
              api-diff <from> <to>
                         The API changes between two versions (tags, versions, commits
                         or jars), classified major, minor or patch; --json
              lsp        Serve the ingot.toml language server on stdin and stdout
              ide sync   Write Eclipse (jdt.ls) and IntelliJ project files from the model
              store status
                         Show the content-addressed store and the cached source trees
              store prune
                         Remove trees, store entries and compiled packages no lock on
                         this machine uses
              store export <dir>
                         Add the locked sources and their compiled packages to a cache
                         directory for CI or a team (--prune: keep only this lock's;
                         --include-imported: also packages imported from a cache)
              store import <dir>
                         Take the locked sources from a cache directory, verified against
                         ingot.lock; --trust-outputs also takes its compiled packages
                         (--check-outputs <n>: compile n again first, default 1)

            Options:
              -C <dir>       Run as if started in <dir>
              --no-workspace In a workspace member's directory, treat the member as a
                             project of its own instead of using the workspace root
              --locked       (lock, build, test, run, package) Fail instead of changing
                             ingot.lock
              --offline      (build, test, run, package, release, api-diff) Never contact a
                             Maven repository
              --member <name>
                             (run, package, release, api-diff) The workspace member to
                             run, package, release or compare
              --refresh      (lock, fetch, model, sbom, licenses, why, why-not) Ask the git
                             hosts even when ingot.lock
                             and the cache already answer, so moved tags are checked
              --accept-signer <path>=<signer>
                             (lock, with --refresh) Accept a changed tag signer of a package
                             (docs/trust.md)
              --verify       (lock, fetch, model) Hash every cached source tree again
                             instead of trusting its verification record
                             (vendor) Check vendor/ingot against ingot.lock, offline
              --online       (doctor) Also check that git reaches every host of the manifest
              --json         (resolve) Print ingot.model/1 without fetching sources
                             (doctor) Print ingot.doctor/1
                             (why, why-not) Print ingot.why/1 or ingot.why-not/1
                             (outdated) Same as --format json
                             (licenses) Print ingot.licenses/1
                             (api-diff) Print ingot.api-diff/1
              --format <f>   (outdated) text (default) or json (ingot.outdated/1)
              --exit-code    (outdated) Exit with 3 when a direct dependency has a newer
                             release; moved or deleted tags and unreadable hosts exit with 1
              --no-fetch     (model) Do not materialize sources; directories are null
                             (ide sync) Download nothing; use the trees already cached
              --eclipse      (ide sync) Only .project, .classpath and .settings/
              --idea         (ide sync) Only .idea/ and the .iml modules
              -h, --help     Show this help
              --version      Show the version

            Environment:
              INGOT_HOME     Cache directory (default ~/.ingot)
              INGOT_JOBS     Concurrent git operations per host (default 8; 1 is sequential)
              INGOT_STORE_LINK
                             How source files are placed from the store: auto (default),
                             clone, hardlink or copy (docs/store.md)
              INGOT_MAVEN_REPO
                             Local Maven repository ide sync reads passthrough artifacts
                             from (default ~/.m2/repository)
              INGOT_NO_UPDATE_HINTS
                             Set to 1 to never print the one-line update hint; it is
                             already off in CI and when no terminal is attached
              INGOT_GIT      Absolute path of the git to run, or path for the git on PATH
                             (default: PATH; on macOS the git behind /usr/bin/git, checked,
                             docs/security.md#the-git-binary)

            Documentation: https://github.com/romulofebasi/ingot#readme
            """;

    private final PrintStream out;
    private final PrintStream err;
    private final Map<String, String> env;
    private final Path cwd;
    private final GitRunner git;
    private final boolean terminal;
    private final Clock clock;

    Main(PrintStream out, PrintStream err, Map<String, String> env, Path cwd) {
        this(out, err, env, cwd, new GitRunner());
    }

    Main(PrintStream out, PrintStream err, Map<String, String> env, Path cwd, GitRunner git) {
        this(out, err, env, cwd, git, false, Clock.systemUTC());
    }

    /**
     * @param terminal a person is at a terminal, so the update hint may be shown (docs/freshness.md)
     * @param clock the time the hint's rate limit and the freshness threshold are measured with
     */
    Main(PrintStream out, PrintStream err, Map<String, String> env, Path cwd, GitRunner git, boolean terminal, Clock clock) {
        this.out = out;
        this.err = err;
        this.env = env;
        this.cwd = cwd;
        this.git = git;
        this.terminal = terminal;
        this.clock = clock;
    }

    public static void main(String[] args) {
        java.io.Console console = System.console();
        boolean terminal = console != null && console.isTerminal();
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
        PrintStream out = new PrintStream(System.out, true, outputCharset(windows, terminal, System.getProperty("stdout.encoding")));
        PrintStream err = new PrintStream(System.err, true, outputCharset(windows, terminal, System.getProperty("stderr.encoding")));
        Map<String, String> env = System.getenv();
        // A native binary hands its arguments to the JVM it starts in a file (JvmDelegate).
        String[] delegated = args.length == 0 ? JvmDelegate.delegatedArgs(System.getProperty(JvmDelegate.ARGS),
                Path.of(System.getProperty("java.io.tmpdir")), System.getProperty("user.name")) : null;
        int code = new Main(out, err, env, Path.of("").toAbsolutePath(), new GitRunner(), terminal, Clock.systemUTC())
                .run(delegated != null ? delegated : args);
        System.exit(code);
    }

    /**
     * The encoding of the CLI's output: UTF-8, which files, pipes, the IDE plugin and the
     * {@code --json} readers get on every system. A Windows console is the exception: it shows
     * bytes in its own code page ({@code chcp}), which the JDK reports as {@code stdout.encoding},
     * so there the output follows it and a path with an accented user name reads as typed.
     * A console set to UTF-8 ({@code chcp 65001}) reports UTF-8.
     */
    static java.nio.charset.Charset outputCharset(boolean windows, boolean terminal, String consoleEncoding) {
        if (windows && terminal && consoleEncoding != null) {
            try {
                return java.nio.charset.Charset.forName(consoleEncoding);
            } catch (IllegalArgumentException e) {
                // Unknown to this runtime: UTF-8 below.
            }
        }
        return StandardCharsets.UTF_8;
    }

    private static final class UsageException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        UsageException(String message) {
            super(message);
        }
    }

    int run(String[] argv) {
        List<String> args = new ArrayList<>(List.of(argv));
        try {
            Path dir = cwd;
            if (args.size() >= 2 && args.getFirst().equals("-C")) {
                dir = cwd.resolve(args.get(1)).normalize();
                args = args.subList(2, args.size());
            }
            // Arguments after -- belong to the program of `ingot run` or the test launcher.
            List<String> own = args.contains("--") ? args.subList(0, args.indexOf("--")) : args;
            if (args.isEmpty() || own.contains("-h") || own.contains("--help") || args.getFirst().equals("help")) {
                out.print(HELP);
                return args.isEmpty() ? USAGE : OK;
            }
            if (args.getFirst().equals("--version")) {
                out.println("ingot " + version());
                return OK;
            }
            boolean noWorkspace = false;
            int end = args.contains("--") ? args.indexOf("--") : args.size();
            for (int i = end - 1; i >= 0; i--) {
                if (args.get(i).equals(NO_WORKSPACE)) {
                    args = new ArrayList<>(args);
                    args.remove(i);
                    noWorkspace = true;
                }
            }
            if (args.isEmpty()) {
                out.print(HELP);
                return USAGE;
            }
            String command = args.getFirst();
            Optional<Workspace.Enclosing> enclosing = noWorkspace || UNDISCOVERED.contains(command)
                    ? Optional.empty() : Workspace.enclosing(dir);
            if (enclosing.isPresent()) {
                Workspace.Enclosing e = enclosing.get();
                err.println("note: " + dir.toAbsolutePath().normalize() + " is the member " + e.subdir() + " of the workspace in "
                        + e.root() + "; using its " + Lockfile.FILE_NAME + " (" + NO_WORKSPACE + " treats " + e.subdir()
                        + " as a project of its own)");
                dir = e.root();
                if (MEMBER_COMMANDS.contains(command) && !args.subList(0, end).contains("--member")) {
                    // The member it was run in is the one to run, package, release or compare.
                    args = new ArrayList<>(args);
                    args.add(1, "--member");
                    args.add(2, e.subdir());
                }
            }
            if (STANDALONE.contains(command)) {
                return standalone(dir, args, noWorkspace);
            }
            if (RELEASE.contains(command)) {
                return release(dir, args, noWorkspace);
            }
            Set<String> options = new HashSet<>(args.subList(1, args.size()));
            int code = switch (command) {
                case "init" -> init(dir, args.subList(1, args.size()));
                case "doctor" -> doctor(dir, options);
                case "resolve" -> resolve(dir, options);
                case "lock" -> lock(dir, args.subList(1, args.size()));
                case "fetch" -> fetch(dir, args.subList(1, args.size()));
                case "vendor" -> vendor(dir, options);
                case "tree" -> tree(dir, options);
                case "model" -> model(dir, options);
                case "outdated" -> outdated(dir, args.subList(1, args.size()));
                case "update" -> update(dir, args.subList(1, args.size()));
                case "sbom" -> new SbomCommand(out, err, env, home(), this::workspace, version()).sbom(dir, args.subList(1, args.size()));
                case "licenses" -> new SbomCommand(out, err, env, home(), this::workspace, version()).licenses(dir, args.subList(1, args.size()));
                case "why" -> why(dir, args.subList(1, args.size()));
                case "why-not" -> whyNot(dir, args.subList(1, args.size()));
                case "lsp" -> lsp(options);
                case "store" -> store(dir, args.subList(1, args.size()));
                case "ide" -> new br.com.febasi.ingot.cli.ide.IdeCommand(out, err, env, git).run(dir, args.subList(1, args.size()));
                default -> throw new UsageException("unknown command \"" + command + "\"");
            };
            if (code == OK && HINTED.contains(command) && !options.contains("--json")) {
                new UpdateHints(err, env, home(), terminal, clock).after(dir);
            }
            return code;
        } catch (UsageException | SbomCommand.Usage e) {
            err.println("ingot: " + e.getMessage());
            err.println("Run `ingot --help` for usage.");
            return USAGE;
        } catch (IngotException e) {
            err.println("error: " + e.getMessage());
            return FAILED;
        }
    }

    /** Acknowledges a change of signer of a package (ADR-0022, docs/trust.md#signer-changes). */
    private static final String ACCEPT_SIGNER = "--accept-signer";

    /** Run a member's command on the member alone, not on its workspace (ADR-0016, ING-45). */
    static final String NO_WORKSPACE = "--no-workspace";

    /** Commands that work where they are run, never at an enclosing workspace's root. */
    private static final Set<String> UNDISCOVERED = Set.of("init", "lsp");

    /** The standalone build commands (ING-16), which compile Java and therefore run on a JDK. */
    private static final Set<String> STANDALONE = Set.of("build", "test", "run", "package");

    /** The API commands (ING-51), which build both versions they compare and therefore run on a JDK too. */
    private static final Set<String> RELEASE = Set.of("release", "api-diff");

    /** Commands that act on one package, the member they are run in when it is a workspace member. */
    private static final Set<String> MEMBER_COMMANDS = Set.of("run", "package", "release", "api-diff");

    /** The class of ingot-build that runs the API commands. */
    private static final String RELEASE_COMMAND = "br.com.febasi.ingot.build.ReleaseCommand";

    /** The class of ingot-build that runs them; the JVM distribution has it, the native image does not. */
    private static final String STANDALONE_COMMAND = "br.com.febasi.ingot.build.StandaloneCommand";


    /**
     * Runs a standalone build command with ingot-build when this process has it (the JVM
     * distribution), and otherwise hands the whole command line to a JVM that does
     * (docs/native-image.md#what-runs-native-what-runs-on-a-jvm).
     */
    private int standalone(Path dir, List<String> args, boolean noWorkspace) {
        Class<?> type = buildClass(STANDALONE_COMMAND);
        if (type == null) {
            return delegate(dir, args, noWorkspace);
        }
        java.util.function.Function<Boolean, Workspace> workspaces = verify -> workspace(dir, verify ? Set.of("--verify") : Set.of());
        java.util.function.ToIntFunction<List<String>> command;
        try {
            @SuppressWarnings("unchecked")
            java.util.function.ToIntFunction<List<String>> created = (java.util.function.ToIntFunction<List<String>>) type
                    .getConstructor(PrintStream.class, PrintStream.class, Map.class, Path.class, java.util.function.Function.class)
                    .newInstance(out, err, env, home(), workspaces);
            command = created;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(STANDALONE_COMMAND + " does not match this CLI", e);
        }
        return command.applyAsInt(args);
    }

    /** {@code className} of ingot-build, or {@code null} when this process does not have it (the native image). */
    private static Class<?> buildClass(String className) {
        try {
            return Class.forName(className);
        } catch (ClassNotFoundException e) {
            return null;
        }
    }

    /** Hands the whole command line to a JVM with ingot-build (docs/native-image.md#what-runs-native-what-runs-on-a-jvm). */
    private int delegate(Path dir, List<String> args, boolean noWorkspace) {
        List<String> delegated = args;
        if (noWorkspace) {
            // The JVM discovers the workspace again unless told not to.
            delegated = new ArrayList<>(args);
            delegated.add(1, NO_WORKSPACE);
        }
        return new JvmDelegate(env).run(dir, delegated);
    }

    /**
     * Runs {@code ingot release} or {@code ingot api-diff} (ING-51, docs/release.md) with
     * ingot-build, which builds the versions they compare, or hands it to a JVM like a standalone
     * build command.
     */
    private int release(Path dir, List<String> args, boolean noWorkspace) {
        Class<?> type = buildClass(RELEASE_COMMAND);
        if (type == null) {
            return delegate(dir, args, noWorkspace);
        }
        java.util.function.Function<Path, Workspace> workspaces = d -> workspace(d, Set.of());
        java.util.function.ToIntFunction<List<String>> command;
        try {
            @SuppressWarnings("unchecked")
            java.util.function.ToIntFunction<List<String>> created = (java.util.function.ToIntFunction<List<String>>) type
                    .getConstructor(PrintStream.class, PrintStream.class, Map.class, Path.class, Path.class,
                            java.util.function.Function.class, GitRunner.class)
                    .newInstance(out, err, env, home(), dir, workspaces, git);
            command = created;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(RELEASE_COMMAND + " does not match this CLI", e);
        }
        return command.applyAsInt(args);
    }

    private static void allow(Set<String> options, String command, String... allowed) {
        Set<String> rest = new HashSet<>(options);
        List.of(allowed).forEach(rest::remove);
        if (!rest.isEmpty()) {
            throw new UsageException("unknown option " + rest.iterator().next() + " for " + command);
        }
    }

    private Workspace workspace(Path dir) {
        return workspace(dir, Set.of());
    }

    /** With {@code --verify} among {@code options}, no verification record is trusted. */
    private Workspace workspace(Path dir, Set<String> options) {
        return workspace(dir, options, git);
    }

    /** A workspace whose git runs through {@code runner}. */
    private Workspace workspace(Path dir, Set<String> options, GitRunner runner) {
        GitSource source = source(runner);
        return new Workspace(dir, options.contains("--verify") ? source.verifying() : source, Parallel.fromEnvironment(env),
                w -> err.println("warning: " + w)).notes(n -> err.println("note: " + n));
    }

    /** The git source of {@code INGOT_HOME}, with the store link {@code INGOT_STORE_LINK} chooses. */
    private GitSource source() {
        return source(git);
    }

    private GitSource source(GitRunner runner) {
        Path home = home();
        java.util.function.Consumer<String> warn = w -> err.println("warning: " + w);
        return new GitSource(home, runner, warn, Store.forHome(home, env, warn));
    }

    /** {@code INGOT_HOME}, or {@code ~/.ingot}. */
    private Path home() {
        String configured = env.get("INGOT_HOME");
        return (configured != null && !configured.isBlank() ? Path.of(configured)
                : Path.of(System.getProperty("user.home"), ".ingot")).toAbsolutePath();
    }

    private int outdated(Path dir, List<String> args) {
        List<String> rest = new ArrayList<>(args);
        String format = valueOption(rest, "--format");
        Set<String> options = new HashSet<>(rest);
        allow(options, "outdated", "--json", "--exit-code");
        if (options.contains("--json")) {
            if (format != null && !format.equals("json")) {
                throw new UsageException("--json and --format " + format + " cannot be combined");
            }
            format = "json";
        }
        if (format == null) {
            format = "text";
        }
        if (!format.equals("text") && !format.equals("json")) {
            throw new UsageException("--format must be text or json");
        }
        long start = System.nanoTime();
        List<Freshness.Report> reports = workspace(dir).outdated();
        OutdatedReport report = new OutdatedReport(reports, clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
        if (format.equals("json")) {
            out.print(Json.write(report.json()));
        } else {
            report.text(out, (System.nanoTime() - start) / 1e9);
        }
        if (report.failed()) {
            return FAILED;
        }
        return options.contains("--exit-code") && report.updates() > 0 ? UPDATES : OK;
    }

    private int update(Path dir, List<String> args) {
        List<String> positional = args.stream().filter(a -> !a.startsWith("-")).toList();
        Set<String> options = new HashSet<>(args);
        options.removeAll(positional);
        allow(options, "update");
        if (positional.isEmpty() || positional.size() > 2) {
            throw new UsageException("update needs a package path and optionally a version: ingot update <path> [<version>]");
        }
        Workspace.UpdateResult r = workspace(dir).update(positional.get(0), positional.size() == 2 ? positional.get(1) : null);
        if (r.changed()) {
            out.println("updated " + r.path() + " from " + r.from() + " to " + r.to() + " in " + ManifestParser.FILE_NAME);
        } else {
            out.println(r.path() + " already requires " + r.to() + (positional.size() == 2 ? "" : ", the newest compatible release"));
        }
        out.println(r.lock().changed() ? "wrote " + Lockfile.FILE_NAME : Lockfile.FILE_NAME + " is up to date");
        return OK;
    }

    /** {@code ingot why <path>} (docs/why.md): exit 1 when nothing in the build list requires it. */
    private int why(Path dir, List<String> args) {
        List<String> positional = args.stream().filter(a -> !a.startsWith("-")).toList();
        Set<String> options = new HashSet<>(args);
        options.removeAll(positional);
        allow(options, "why", "--json", "--refresh");
        if (positional.size() != 1) {
            throw new UsageException("why needs one package path: ingot why <path>");
        }
        Explanation e = workspace(dir).explain(options.contains("--refresh"));
        Explanation.Why w = e.why(positional.getFirst());
        if (options.contains("--json")) {
            out.print(Json.write(w.json()));
        } else {
            WhyReport.lockNote(e.lock(), err);
            WhyReport.why(w, out);
        }
        return w.status() == Explanation.Status.ABSENT ? FAILED : OK;
    }

    /** {@code ingot why-not <path> <version>} (docs/why.md): exit 1 when nothing in the build list requires the package. */
    private int whyNot(Path dir, List<String> args) {
        List<String> positional = args.stream().filter(a -> !a.startsWith("-")).toList();
        Set<String> options = new HashSet<>(args);
        options.removeAll(positional);
        allow(options, "why-not", "--json", "--refresh");
        if (positional.size() != 2) {
            throw new UsageException("why-not needs a package path and a version: ingot why-not <path> <version>");
        }
        String text = positional.get(1);
        Version version = Version.tryParse(text.startsWith("v") && Version.fromTag(text).isPresent() ? text.substring(1) : text)
                .orElseThrow(() -> new UsageException("\"" + text + "\" is not a semantic version (for example 1.4.0)"));
        boolean refresh = options.contains("--refresh");
        Workspace ws = workspace(dir);
        Explanation e = ws.explain(refresh);
        String path = positional.getFirst();
        Explanation.Tag tag = e.resolution().find(path).map(p -> ws.tag(p.ref(), version, refresh)).orElse(null);
        Explanation.WhyNot n = e.whyNot(path, version, tag);
        if (options.contains("--json")) {
            out.print(Json.write(n.json()));
        } else {
            WhyReport.lockNote(e.lock(), err);
            WhyReport.whyNot(n, out);
        }
        return n.reason() == Explanation.Reason.ABSENT ? FAILED : OK;
    }

    /** Removes {@code flag} and its value from {@code args}; {@code null} when the flag is absent. */
    private static String valueOption(List<String> args, String flag) {
        int i = args.indexOf(flag);
        if (i < 0) {
            return null;
        }
        if (i + 1 >= args.size() || args.get(i + 1).startsWith("-")) {
            throw new UsageException(flag + " needs a value");
        }
        String value = args.get(i + 1);
        args.remove(i + 1);
        args.remove(i);
        if (args.contains(flag)) {
            throw new UsageException(flag + " is given twice");
        }
        return value;
    }

    private int store(Path dir, List<String> args) {
        if (!args.isEmpty() && (args.getFirst().equals("export") || args.getFirst().equals("import"))) {
            return cache(dir, args);
        }
        if (args.size() != 1) {
            throw new UsageException("store needs one subcommand: status, prune, export or import");
        }
        GitSource source = source();
        switch (args.getFirst()) {
            case "status" -> {
                StoreMaintenance.Status s = StoreMaintenance.status(source);
                out.println("store     " + s.store());
                out.println("link      " + s.link().id() + " (" + Store.ENVIRONMENT + "=" + s.mode().id() + ")");
                out.println("entries   " + s.usage().entries() + " " + plural(s.usage().entries(), "file") + ", "
                        + bytes(s.usage().bytes()) + (s.usage().temporary() > 0 ? ", " + s.usage().temporary() + " temporary" : ""));
                out.println("trees     " + s.trees() + " in " + GitSource.SOURCES + "/, " + bytes(s.treeBytes())
                        + " (logical: clones and hard links share data with the store)");
                out.println("outputs   " + s.outputs().entries() + " compiled " + plural(s.outputs().entries(), "package") + " in "
                        + s.outputRoot() + ", " + bytes(s.outputs().bytes())
                        + (s.outputs().temporary() > 0 ? ", " + s.outputs().temporary() + " temporary" : ""));
                out.println("projects  " + s.projects() + " registered");
            }
            case "prune" -> {
                StoreMaintenance.Pruned p = StoreMaintenance.prune(source, Instant.now().minus(StoreMaintenance.GRACE));
                out.println("removed " + p.trees() + " " + plural(p.trees(), "tree") + " (" + bytes(p.treeBytes()) + "), "
                        + p.entries() + " store " + plural(p.entries(), "entry", "entries") + " (" + bytes(p.entryBytes()) + "), "
                        + p.outputs() + " compiled " + plural(p.outputs(), "package") + " (" + bytes(p.outputBytes()) + "), "
                        + p.records() + " verification " + plural(p.records(), "record") + ", " + p.temporary() + " temporary "
                        + plural(p.temporary(), "file") + " and " + p.projects() + " stale project "
                        + plural(p.projects(), "registration"));
            }
            default -> throw new UsageException("unknown store subcommand \"" + args.getFirst()
                    + "\"; use status, prune, export or import");
        }
        return OK;
    }

    /** {@code ingot store export <dir>} and {@code ingot store import <dir>} (docs/cache.md). */
    private int cache(Path dir, List<String> args) {
        String sub = args.getFirst();
        List<String> rest = new ArrayList<>(args.subList(1, args.size()));
        int checks = CacheTransport.DEFAULT_CHECKS;
        int at = rest.indexOf("--check-outputs");
        if (at >= 0) {
            if (at + 1 >= rest.size()) {
                throw new UsageException("--check-outputs needs a number");
            }
            try {
                checks = Integer.parseInt(rest.get(at + 1));
            } catch (NumberFormatException e) {
                checks = -1;
            }
            if (checks < 0) {
                throw new UsageException("--check-outputs needs a number of 0 or more, not \"" + rest.get(at + 1) + "\"");
            }
            rest.remove(at + 1);
            rest.remove(at);
        }
        List<String> positional = rest.stream().filter(a -> !a.startsWith("-")).toList();
        Set<String> options = new HashSet<>(rest.stream().filter(a -> a.startsWith("-")).toList());
        if (positional.size() != 1) {
            throw new UsageException("store " + sub + " needs one cache directory");
        }
        Path target = dir.resolve(positional.getFirst()).normalize();
        CacheTransport transport = new CacheTransport(workspace(dir), w -> err.println("warning: " + w));
        if (sub.equals("export")) {
            allow(options, "store export", "--prune", "--include-imported");
            if (at >= 0) {
                throw new UsageException("--check-outputs is an option of store import");
            }
            CacheTransport.Exported e = transport.export(target, "ingot " + version(), options.contains("--prune"),
                    options.contains("--include-imported"));
            out.println("exported " + e.sources() + " source " + plural(e.sources(), "tree") + " and " + e.outputs() + " compiled "
                    + plural(e.outputs(), "package") + " to " + target + " (" + e.kept() + " already there"
                    + (options.contains("--prune") ? ", " + e.removed() + " removed" : "") + ")");
            if (e.importedLeftOut() > 0) {
                out.println("left out " + e.importedLeftOut() + " compiled " + plural(e.importedLeftOut(), "package")
                        + " that this home imported from a cache: pass --include-imported to pass them on (docs/cache.md#trust)");
            }
            return OK;
        }
        allow(options, "store import", "--trust-outputs");
        if (at >= 0 && !options.contains("--trust-outputs")) {
            throw new UsageException("--check-outputs applies to compiled packages, which only --trust-outputs imports");
        }
        CacheTransport.Imported i = transport.importFrom(target, options.contains("--trust-outputs"), checks);
        out.println("imported " + i.sources() + " source " + plural(i.sources(), "tree") + " (" + i.present() + " already here) and "
                + i.outputs() + " compiled " + plural(i.outputs(), "package") + " (" + i.presentOutputs() + " already here) from "
                + target);
        if (i.checked() > 0) {
            out.println("checked " + i.checked() + " compiled " + plural(i.checked(), "package")
                    + " by compiling again: identical");
        }
        if (i.outputsOffered()) {
            out.println("compiled packages in the cache were not read: pass --trust-outputs when only trusted jobs write it"
                    + " (docs/cache.md#trust)");
        }
        return OK;
    }

    private static String plural(long n, String one) {
        return plural(n, one, one + "s");
    }

    private static String plural(long n, String one, String many) {
        return n == 1 ? one : many;
    }

    static String bytes(long n) {
        if (n < 1024) {
            return n + " B";
        }
        if (n < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KiB", n / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MiB", n / (1024.0 * 1024));
    }

    /** {@code ingot init} (ING-67, docs/first-use.md): a dry run unless --yes. */
    private int init(Path dir, List<String> args) {
        List<String> rest = new ArrayList<>(args);
        String mode = valueOption(rest, "--mode");
        String packagePath = valueOption(rest, "--package");
        String releaseKey = valueOption(rest, "--release-key");
        Set<String> options = new HashSet<>(rest);
        allow(options, "init", "--yes", "--force", "--no-plugin-repository", "--single", "--library");
        BuildMode chosen = mode == null ? null : BuildMode.of(mode)
                .orElseThrow(() -> new UsageException("--mode must be gradle, maven or standalone, not \"" + mode + "\""));
        boolean library = options.contains("--library");
        if (!library && (packagePath != null || releaseKey != null)) {
            throw new UsageException((packagePath != null ? "--package" : "--release-key") + " belongs to the library kit: ingot init --library");
        }
        Library.Request kit = null;
        if (library) {
            String userHome = env.getOrDefault("HOME", env.getOrDefault("USERPROFILE", System.getProperty("user.home", "")));
            try {
                kit = new Library.Request(packagePath, releaseKey == null ? null : dir.resolve(releaseKey).normalize(),
                        userHome.isEmpty() ? null : Path.of(userHome));
            } catch (java.nio.file.InvalidPathException e) {
                throw new UsageException("--release-key " + releaseKey + " is not a file name");
            }
        }
        Init.Options o = new Init.Options(options.contains("--yes"), options.contains("--force"), chosen,
                Init.PLUGIN_REPOSITORY && !options.contains("--no-plugin-repository"), options.contains("--single"), kit);
        try {
            return new Init(out, git, version(), new Doctor(home(), git, Machine.system(env))).run(dir, o);
        } catch (Library.Usage e) {
            throw new UsageException(e.getMessage());
        }
    }

    /** {@code ingot doctor} (ING-68, docs/install.md#check-the-setup): exit 1 when a check fails. */
    private int doctor(Path dir, Set<String> options) {
        allow(options, "doctor", "--online", "--json");
        boolean online = options.contains("--online");
        List<Check> checks = new Doctor(home(), git, Machine.system(env)).checks(dir, online);
        if (options.contains("--json")) {
            out.print(Json.write(Doctor.json(checks, version(), online)));
        } else {
            Doctor.text(checks, out);
        }
        return Doctor.failed(checks) ? FAILED : OK;
    }

    private int resolve(Path dir, Set<String> options) {
        allow(options, "resolve", "--json");
        Workspace ws = workspace(dir);
        if (options.contains("--json")) {
            // resolve always asks the git hosts; only lock, fetch and model take the fast path.
            out.print(Json.write(ws.model(false, true)));
            return OK;
        }
        Resolution res = ws.resolve();
        for (ResolvedPackage p : res.packages()) {
            out.println(p.path() + " " + p.version() + " (" + p.commit().substring(0, 7) + ")");
        }
        for (String m : res.mavenCoordinates()) {
            out.println("maven:" + m);
        }
        return OK;
    }

    private int lock(Path dir, List<String> args) {
        List<String> rest = new ArrayList<>(args);
        Map<String, String> accepted = new java.util.LinkedHashMap<>();
        for (int i = rest.indexOf(ACCEPT_SIGNER); i >= 0; i = rest.indexOf(ACCEPT_SIGNER)) {
            if (i + 1 >= rest.size() || rest.get(i + 1).startsWith("-")) {
                throw new UsageException(ACCEPT_SIGNER + " needs <package path>=<signer>, as the error that asked for it printed");
            }
            String value = rest.remove(i + 1);
            rest.remove(i);
            int eq = value.indexOf('=');
            if (eq <= 0 || eq == value.length() - 1) {
                throw new UsageException(ACCEPT_SIGNER + " needs <package path>=<signer>, found " + value);
            }
            if (accepted.put(value.substring(0, eq), value.substring(eq + 1)) != null) {
                throw new UsageException(ACCEPT_SIGNER + " is given twice for " + value.substring(0, eq));
            }
        }
        Set<String> options = new HashSet<>(rest);
        allow(options, "lock", "--locked", "--refresh", "--verify");
        if (!accepted.isEmpty() && (!options.contains("--refresh") || options.contains("--locked"))) {
            throw new UsageException(ACCEPT_SIGNER + " needs --refresh and cannot be combined with --locked");
        }
        long start = System.nanoTime();
        Workspace.LockResult r = workspace(dir, options).acceptSigners(accepted)
                .lock(options.contains("--locked"), true, options.contains("--refresh"));
        int git = r.resolution().packages().size();
        int maven = r.resolution().mavenCoordinates().size();
        out.printf(Locale.ROOT, "resolved %d %s (%d git, %d maven) in %.1fs%s%n", git + maven, git + maven == 1 ? "package" : "packages",
                git, maven, (System.nanoTime() - start) / 1e9, r.offline() ? " from ingot.lock and the cache" : "");
        out.println(r.changed() ? "wrote " + Lockfile.FILE_NAME : Lockfile.FILE_NAME + " is up to date");
        return OK;
    }

    private int fetch(Path dir, List<String> args) {
        List<String> rest = new ArrayList<>(args);
        Path export = directoryOption(rest, "--export", dir);
        Path imported = directoryOption(rest, "--import", dir);
        String policyFile = valueOption(rest, "--policy");
        String baseLockFile = valueOption(rest, "--base-lock");
        Set<String> allowNew = new java.util.TreeSet<>();
        for (int i = rest.indexOf("--allow-new"); i >= 0; i = rest.indexOf("--allow-new")) {
            // Repeatable: one package path each.
            if (i + 1 >= rest.size() || rest.get(i + 1).startsWith("-")) {
                throw new UsageException("--allow-new needs a package path");
            }
            allowNew.add(rest.remove(i + 1));
            rest.remove(i);
        }
        Set<String> options = new HashSet<>(rest);
        if (export != null && imported != null) {
            throw new UsageException("--export and --import cannot be combined");
        }
        if (policyFile == null && (baseLockFile != null || !allowNew.isEmpty())) {
            throw new UsageException("--base-lock and --allow-new need --policy <file>");
        }
        if (policyFile != null && export == null) {
            throw new UsageException("--policy, --base-lock and --allow-new go with --export <dir>");
        }
        if (imported != null) {
            // No git and no network: the bundle is checked against ingot.lock and copied.
            allow(options, "fetch --import");
            int n = workspace(dir).importBundle(imported);
            out.println("imported " + n + (n == 1 ? " package" : " packages") + " into " + Workspace.IMPORT_DIRECTORY);
            return OK;
        }
        if (export != null) {
            allow(options, "fetch --export", "--verify");
            java.util.function.Consumer<Lockfile> guard = lock -> {};
            if (policyFile != null) {
                // Read before any git process: a refused lock never reaches a host (ADR-0034).
                ExportPolicy policy = ExportPolicy.read(dir.resolve(policyFile));
                Optional<Lockfile> base = baseLockFile == null ? Optional.empty() : Optional.of(baseLock(dir.resolve(baseLockFile)));
                guard = lock -> policy.enforce(lock, base, allowNew);
            }
            // With a policy, git never follows a redirect: a renamed or transferred repository would
            // take the worker's credential to a path the policy did not allow (ADR-0034).
            Workspace workspace = policyFile == null ? workspace(dir, options)
                    : workspace(dir, options, git.withConfig(List.of("http.followRedirects=false")));
            int n;
            try {
                n = workspace.export(export, "ingot " + version(), guard, policyFile != null);
            } catch (IngotException e) {
                if (policyFile != null && REDIRECT.matcher(e.getMessage()).find()) {
                    throw new IngotException(e.getMessage() + "\nThe host redirected, and an export with --policy never follows a"
                            + " redirect; if the repository was renamed or moved, put its new URL in " + Lockfile.FILE_NAME
                            + " (docs/trusted-export.md#the-export-policy).", e);
                }
                throw e;
            }
            out.println("exported " + n + (n == 1 ? " package" : " packages") + " to " + export);
            return OK;
        }
        allow(options, "fetch", "--refresh", "--verify");
        List<Materialized> sources = workspace(dir, options).fetch(options.contains("--refresh"));
        out.println("verified " + sources.size() + (sources.size() == 1 ? " package" : " packages"));
        return OK;
    }

    private int vendor(Path dir, Set<String> options) {
        allow(options, "vendor", "--verify");
        if (options.contains("--verify")) {
            // Offline by construction: only the lock and the vendored tree are read.
            int n = workspace(dir).verifyVendored().size();
            out.println("verified " + n + (n == 1 ? " vendored package" : " vendored packages") + " in " + Workspace.VENDOR_DIRECTORY);
            return OK;
        }
        Workspace.VendorResult r = workspace(dir).vendor("ingot " + version());
        if (r.lock().changed()) {
            out.println("wrote " + Lockfile.FILE_NAME);
        }
        out.println(r.changed()
                ? "vendored " + r.packages() + (r.packages() == 1 ? " package" : " packages") + " into " + Workspace.VENDOR_DIRECTORY
                : Workspace.VENDOR_DIRECTORY + " is up to date");
        return OK;
    }

    /** git's error for an HTTP redirect it did not follow ({@code http.followRedirects=false}). */
    private static final java.util.regex.Pattern REDIRECT = java.util.regex.Pattern.compile("returned error: 30[12378]\\b");

    /** The base lock of a pre-merge export ({@code --base-lock}), any file name. */
    private static Lockfile baseLock(Path file) {
        try {
            return Lockfile.parse(file.toString(), Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IngotException("cannot read the base lock " + file + ": " + e.getMessage(), e);
        }
    }

    /** Removes {@code flag} and its value from {@code args}; the value is a directory relative to {@code dir}. */
    private static Path directoryOption(List<String> args, String flag, Path dir) {
        int i = args.indexOf(flag);
        if (i < 0) {
            return null;
        }
        if (i + 1 >= args.size() || args.get(i + 1).startsWith("-")) {
            throw new UsageException(flag + " needs a directory");
        }
        Path value = dir.resolve(args.get(i + 1)).normalize();
        args.remove(i + 1);
        args.remove(i);
        if (args.contains(flag)) {
            throw new UsageException(flag + " is given twice");
        }
        return value;
    }

    private int tree(Path dir, Set<String> options) {
        allow(options, "tree");
        Resolution res = workspace(dir).resolve();
        out.println(res.root().pkg().name());
        // Each edge is marked [dev], or with its kind when it is not compile (ADR-0017).
        record Top(String path, String mark) {}
        List<Top> top = new ArrayList<>();
        res.root().gitDependencies().forEach(d -> top.add(new Top(d.path(), mark(d.kind()))));
        res.root().gitDevDependencies().forEach(d -> top.add(new Top(d.path(), " [dev]")));
        top.sort((a, b) -> a.path().compareTo(b.path()));
        for (int i = 0; i < top.size(); i++) {
            branch(res, top.get(i).path(), "", i == top.size() - 1, top.get(i).mark(), new HashSet<>());
        }
        return OK;
    }

    private static String mark(DependencyKind kind) {
        return kind == DependencyKind.COMPILE ? "" : " [" + kind.label() + "]";
    }

    private void branch(Resolution res, String path, String indent, boolean last, String mark, Set<String> ancestors) {
        ResolvedPackage p = res.find(path).orElseThrow();
        out.println(indent + (last ? "└── " : "├── ") + path + " " + p.version() + " (" + p.commit().substring(0, 7) + ")"
                + mark + (ancestors.contains(path) ? " (cycle)" : ""));
        if (!ancestors.add(path)) {
            return;
        }
        List<String> children = p.dependencies();
        Map<String, DependencyKind> kinds = res.edges(p);
        for (int i = 0; i < children.size(); i++) {
            branch(res, children.get(i), indent + (last ? "    " : "│   "), i == children.size() - 1,
                    mark(kinds.getOrDefault(children.get(i), DependencyKind.COMPILE)), new HashSet<>(ancestors));
        }
    }

    private int model(Path dir, Set<String> options) {
        allow(options, "model", "--no-fetch", "--refresh", "--verify");
        Map<String, Object> model = workspace(dir, options).model(!options.contains("--no-fetch"), options.contains("--refresh"));
        if (!ModelBuilder.SCHEMA.equals(model.get("schema"))) {
            throw new IllegalStateException("model without schema");
        }
        out.print(Json.write(model));
        return OK;
    }

    /** The language server (docs/ide-integration.md, Tier 3). It owns stdin and stdout until the client exits. */
    private int lsp(Set<String> options) {
        allow(options, "lsp", "--stdio");
        return new br.com.febasi.ingot.lsp.LanguageServer(System.in, out, home(), git, version()).run();
    }

    static String version() {
        try (InputStream in = Main.class.getResourceAsStream("version.properties")) {
            if (in == null) {
                return "development";
            }
            Properties p = new Properties();
            p.load(in);
            return p.getProperty("version", "development");
        } catch (IOException e) {
            return "development";
        }
    }
}
