package br.com.febasi.ingot.bench.compare;

import br.com.febasi.ingot.bench.net.LatencyProxy;
import br.com.febasi.ingot.bench.net.PrivateRegistry;
import br.com.febasi.ingot.json.Json;
import br.com.febasi.ingot.source.git.GitRunner;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The comparison suite of ADR-0011 rule 2 (ING-25): the same task, consuming a private library
 * with one transitive dependency, with Maven, Gradle and Ingot, on one machine and JDK.
 * docs/benchmarks.md#comparison-with-maven-and-gradle describes the method; scripts/compare.sh
 * runs it.
 */
public final class CompareRunner {
    /** The measured states. Preparing a state is never timed. */
    enum Scenario {
        COLD("cold", "fresh checkout, empty dependency cache (the tool and its own plugins are installed)"),
        WARM("warm", "fresh checkout, dependency cache primed with the library"),
        NO_OP("no-op", "the same build again, nothing changed"),
        ADD_ONE("add-one", "from the no-op state, one dependency that is in no cache is added, then the build runs");

        final String id;
        final String description;

        Scenario(String id, String description) {
            this.id = id;
            this.description = description;
        }

        static Scenario of(String id) {
            for (Scenario s : values()) {
                if (s.id.equals(id)) {
                    return s;
                }
            }
            throw new IllegalArgumentException("unknown scenario " + id);
        }
    }

    record Options(Path work, Path out, Path repo, int runs, int warmup, List<Integer> latencies, List<Variant> variants,
            List<Scenario> scenarios, List<String> daemons, Path javaHome, Path maven39, Path maven4, Path gradle, Path ingot,
            Path pluginJar, Path coreJar, Path extensionJar, String ingotVersion) {}

    private static final String USAGE = """
            Usage: ingot-compare --work <dir> --out <results.json> --maven39 <home> --maven4 <home> --gradle <home>
                                 --ingot <bin/ingot> --plugin-jar <jar> --core-jar <jar> --extension-jar <jar>
                                 --ingot-version <v> [options]

            Options:
              --runs <n>          Measured runs per cell (default 5)
              --warmup <n>        Discarded runs per cell before measuring (default 1)
              --latencies <list>  Added round-trip latency in ms (default 0,50)
              --variants <list>   maven-3.9,maven-4,gradle,gradle-composite,ingot-cli,ingot-build,ingot-gradle,
                                  ingot-maven-3.9,ingot-maven-4 (default all)
              --scenarios <list>  cold,warm,no-op,add-one (default all)
              --daemons <list>    Gradle daemon states: cold,warm (default both)
              --java-home <dir>   JDK every tool runs on (default: the one running this program)
              --repo <dir>        Ingot checkout whose commit is recorded (default: current directory)
            """;

    private final Options o;
    private final String token;
    private final GitRunner git = new GitRunner();
    private final Path serverMaven;
    private final Path serverGit;
    private final Path pluginRepo;
    private final Path emptyCentral;
    private final Set<Variant> primed = new java.util.HashSet<>();
    private final Set<Variant> gradleCachePrimed = new java.util.HashSet<>();
    /** The ingot.lock of each Ingot variant's priming build: a checkout commits it, as recommended. */
    private final Map<Variant, String> locks = new java.util.EnumMap<>(Variant.class);
    private int libCCounter;
    private PrivateRegistry registry;
    private LatencyProxy proxy;
    private Path gitConfig;
    private Path mavenUserSettings;
    private Path mavenGlobalSettings;

    CompareRunner(Options o) {
        this.o = o;
        byte[] random = new byte[16];
        new SecureRandom().nextBytes(random);
        this.token = "bench_" + HexFormat.of().formatHex(random);
        this.serverMaven = o.work().resolve("server/maven");
        this.serverGit = o.work().resolve("server/git");
        this.pluginRepo = o.work().resolve("plugin-repository");
        this.emptyCentral = o.work().resolve("central-empty");
    }

    public static void main(String[] args) {
        Options options;
        try {
            options = parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("ingot-compare: " + e.getMessage());
            System.err.print(USAGE);
            System.exit(2);
            return;
        }
        try {
            new CompareRunner(options).run();
        } catch (IOException | RuntimeException e) {
            System.err.println("ingot-compare: " + e.getMessage());
            System.exit(1);
        }
    }

    static Options parse(String[] args) {
        Map<String, String> v = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("-h") || args[i].equals("--help")) {
                System.out.print(USAGE);
                System.exit(0);
            }
            if (!args[i].startsWith("--") || i + 1 >= args.length) {
                throw new IllegalArgumentException("expected --option value, got " + args[i]);
            }
            v.put(args[i].substring(2), args[++i]);
        }
        Set<String> known = Set.of("work", "out", "repo", "runs", "warmup", "latencies", "variants", "scenarios", "daemons",
                "java-home", "maven39", "maven4", "gradle", "ingot", "plugin-jar", "core-jar", "extension-jar", "ingot-version");
        for (String k : v.keySet()) {
            if (!known.contains(k)) {
                throw new IllegalArgumentException("unknown option --" + k);
            }
        }
        for (String required : List.of("work", "out", "maven39", "maven4", "gradle", "ingot", "plugin-jar", "core-jar",
                "extension-jar", "ingot-version")) {
            if (!v.containsKey(required)) {
                throw new IllegalArgumentException("--" + required + " is required");
            }
        }
        String variants = v.getOrDefault("variants", "all");
        String scenarios = v.getOrDefault("scenarios", "all");
        return new Options(path(v.get("work")), path(v.get("out")), path(v.getOrDefault("repo", "")),
                Integer.parseInt(v.getOrDefault("runs", "5")), Integer.parseInt(v.getOrDefault("warmup", "1")),
                Arrays.stream(v.getOrDefault("latencies", "0,50").split(",")).map(String::strip).map(Integer::parseInt).toList(),
                variants.equals("all") ? List.of(Variant.values()) : Arrays.stream(variants.split(",")).map(String::strip).map(Variant::of).toList(),
                scenarios.equals("all") ? List.of(Scenario.values())
                        : Arrays.stream(scenarios.split(",")).map(String::strip).map(Scenario::of).toList(),
                Arrays.stream(v.getOrDefault("daemons", "cold,warm").split(",")).map(String::strip).toList(),
                path(v.getOrDefault("java-home", System.getProperty("java.home"))), path(v.get("maven39")), path(v.get("maven4")),
                path(v.get("gradle")), path(v.get("ingot")), path(v.get("plugin-jar")), path(v.get("core-jar")),
                path(v.get("extension-jar")), v.get("ingot-version"));
    }

    private static Path path(String s) {
        return Path.of(s).toAbsolutePath().normalize();
    }

    void run() throws IOException {
        Files.createDirectories(o.work());
        for (String d : List.of("server", "plugin-repository", "central-empty", "lat")) {
            Fixture.delete(o.work().resolve(d));
        }
        int libCVersions = (o.runs() + o.warmup()) * 2 * o.latencies().size() + 4;
        Fixture.write(serverMaven, serverGit, libCVersions, git);
        ToolRepository.writePluginRepository(pluginRepo, o.pluginJar(), o.coreJar(), o.ingotVersion());
        Files.createDirectories(emptyCentral);
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("schema", "ingot.bench/1");
        doc.put("kind", "comparison");
        doc.put("environment", environment());
        doc.put("config", config());
        List<Map<String, Object>> results = new ArrayList<>();
        doc.put("results", results);
        try (PrivateRegistry r = PrivateRegistry.start(serverMaven, serverGit, token)) {
            registry = r;
            for (int latency : o.latencies()) {
                try (LatencyProxy p = new LatencyProxy(r.address(), Duration.ofMillis(latency))) {
                    proxy = p;
                    configure(latency);
                    // Each latency has its own proxy port, so its own repository URL, and Maven 4
                    // and Gradle key cached artifacts by URL: prime again rather than reuse a cache
                    // primed through another URL, which a real project never sees.
                    primed.clear();
                    gradleCachePrimed.clear();
                    locks.clear();
                    for (Variant v : o.variants()) {
                        for (Scenario s : o.scenarios()) {
                            for (String daemon : daemons(v)) {
                                results.add(cell(v, s, daemon, latency));
                                write(doc);
                            }
                        }
                    }
                }
            }
        } finally {
            stopDaemons();
        }
        write(doc);
        System.err.println("wrote " + o.out());
        System.out.print(table(results));
    }

    private List<String> daemons(Variant v) {
        return v.tool == Variant.Tool.GRADLE ? o.daemons() : java.util.Collections.singletonList(null);
    }

    private String base() {
        return "http://127.0.0.1:" + proxy.port();
    }

    /** Per latency: the URLs that point at the proxy, the git config and the Maven settings. */
    private void configure(int latency) throws IOException {
        Path dir = Files.createDirectories(o.work().resolve("lat/" + latency));
        Path credentials = dir.resolve("git-credentials");
        Files.writeString(credentials, "http://bench:" + token + "@127.0.0.1:" + proxy.port() + "\n", StandardCharsets.UTF_8);
        gitConfig = dir.resolve("gitconfig");
        Files.writeString(gitConfig, "[url \"" + base() + "/git/" + "\"]\n\tinsteadOf = https://" + Fixture.GIT_HOST + "/\n"
                + "[credential]\n\thelper = store --file=" + credentials + "\n"
                + "[user]\n\tname = Bench\n\temail = bench@example.invalid\n", StandardCharsets.UTF_8);
        mavenUserSettings = dir.resolve("settings.xml");
        Files.writeString(mavenUserSettings, Projects.mavenUserSettings(token), StandardCharsets.UTF_8);
        mavenGlobalSettings = dir.resolve("global-settings.xml");
        Files.writeString(mavenGlobalSettings, Projects.mavenGlobalSettings(emptyCentral.toUri().toString()), StandardCharsets.UTF_8);
        // The credentials of the "bench" repository, where Gradle reads them for credentials(PasswordCredentials::class).
        Path guh = Files.createDirectories(gradleUserHome(Variant.GRADLE));
        Files.writeString(guh.resolve("gradle.properties"), "benchUsername=bench\nbenchPassword=" + token + "\n", StandardCharsets.UTF_8);
    }

    // ---------------------------------------------------------------- variant state

    private Path variantDir(Variant v) {
        return o.work().resolve("v").resolve(v.id);
    }

    private Path project(Variant v) {
        return variantDir(v).resolve("app");
    }

    private Path mavenRepo(Variant v) {
        return variantDir(v).resolve("m2");
    }

    private Path ingotHome(Variant v) {
        return variantDir(v).resolve("ingot-home");
    }

    private Path primedSnapshot(Variant v) {
        return variantDir(v).resolve("primed");
    }

    private Path gradleUserHome(Variant v) {
        return o.work().resolve("gradle-home").resolve(v.id);
    }

    private Path mavenHome(Variant v) {
        return v.maven4() ? o.maven4() : o.maven39();
    }

    private Path seed(Variant v) {
        return o.work().resolve("seed").resolve(v.maven4() ? "maven-4" : "maven-3.9");
    }

    private Map<String, String> env(Variant v) {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("JAVA_HOME", o.javaHome().toString());
        env.put("GIT_CONFIG_GLOBAL", gitConfig.toString());
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_TERMINAL_PROMPT", "0");
        env.put("INGOT_HOME", ingotHome(v).toString());
        if (v.tool == Variant.Tool.GRADLE) {
            env.put("GRADLE_USER_HOME", gradleUserHome(v).toString());
        }
        return env;
    }

    private List<String> buildCommand(Variant v) {
        List<String> cmd = new ArrayList<>();
        switch (v.tool) {
            case MAVEN -> {
                cmd.addAll(List.of(mavenHome(v).resolve("bin/mvn").toString(), "-B", "-q", "-s", mavenUserSettings.toString(), "-gs",
                        mavenGlobalSettings.toString(), "-Dmaven.repo.local=" + mavenRepo(v)));
                if (v.ingot()) {
                    cmd.add("-Dingot.home=" + ingotHome(v));
                }
                cmd.add("compile");
            }
            case GRADLE -> {
                cmd.addAll(List.of(o.gradle().resolve("bin/gradle").toString(), "-q", "--gradle-user-home", gradleUserHome(v).toString()));
                if (v.ingot()) {
                    cmd.add("-Pingot.home=" + ingotHome(v));
                }
                cmd.add("compileJava");
            }
            case INGOT -> cmd.addAll(List.of(o.ingot().toString(), v == Variant.INGOT_BUILD ? "build" : "lock"));
        }
        return cmd;
    }

    private String describeCommand(Variant v) {
        return switch (v.tool) {
            case MAVEN -> "mvn -B -q compile";
            case GRADLE -> "gradle -q compileJava";
            case INGOT -> v == Variant.INGOT_BUILD ? "ingot build" : "ingot lock";
        };
    }

    private Projects.Urls urls() {
        return new Projects.Urls(base() + "/maven", pluginRepo.toUri().toString(), o.ingotVersion());
    }

    /** A fresh checkout of the consumer, without build outputs; {@code extra} adds lib-c. */
    private void checkout(Variant v, String extra) throws IOException {
        Path dir = project(v);
        Fixture.delete(dir);
        Files.createDirectories(dir);
        Proc.writeFiles(dir, Projects.files(v, urls(), extra));
        if (locks.containsKey(v)) {
            Files.writeString(dir.resolve("ingot.lock"), locks.get(v), StandardCharsets.UTF_8);
        }
    }

    /** Changes the build files of the existing checkout to add lib-c, keeping its outputs. */
    private void addLibC(Variant v, String extra) throws IOException {
        Map<String, String> files = Projects.files(v, urls(), extra);
        files.remove("src/main/java/com/example/app/Main.java");
        Proc.writeFiles(project(v), files);
    }

    private Proc.Result build(Variant v) {
        return Proc.check(project(v), env(v), buildCommand(v));
    }

    private List<List<String>> clones(Variant v, List<Fixture.Library> libs) throws IOException {
        List<List<String>> cmds = new ArrayList<>();
        for (Fixture.Library lib : libs) {
            Path dest = variantDir(v).resolve(lib.name());
            Fixture.delete(dest);
            cmds.add(List.of("git", "clone", "--quiet", "https://" + lib.path() + ".git", dest.toString()));
        }
        return cmds;
    }

    private void runAll(Variant v, List<List<String>> cmds) {
        for (List<String> c : cmds) {
            Proc.check(variantDir(v), env(v), c);
        }
    }

    private void ensureSeed(Variant v) throws IOException {
        Seeds.ensure(mavenHome(v), seed(v), o.javaHome(), o.extensionJar(), o.ingotVersion(), o.work());
    }

    /** Cold dependency state: nothing of the libraries cached, no build outputs. */
    private void coldCaches(Variant v) throws IOException {
        switch (v.tool) {
            case MAVEN -> {
                ensureSeed(v);
                Proc.copyTree(seed(v), mavenRepo(v));
            }
            case GRADLE -> {
                // The daemon owns the dependency cache and keeps parts of it in memory: deleting
                // the cache under a running daemon leaves it inconsistent, so stop it first.
                stopDaemon(v);
                Path caches = gradleUserHome(v).resolve("caches");
                if (v == Variant.GRADLE) {
                    Fixture.delete(caches.resolve("modules-2"));
                    gradleCachePrimed.remove(v);
                }
                Fixture.delete(caches.resolve("build-cache-1"));
            }
            case INGOT -> { }
        }
        Fixture.delete(ingotHome(v));
        Files.createDirectories(ingotHome(v));
    }

    /** Builds once from a cold state and keeps the primed caches for the warm scenarios. */
    private void prime(Variant v) throws IOException {
        if (primed.contains(v)) {
            return;
        }
        log("%s: priming the caches", v.id);
        coldCaches(v);
        checkout(v, null);
        if (v == Variant.GRADLE_COMPOSITE) {
            runAll(v, clones(v, List.of(Fixture.LIB_A, Fixture.LIB_B)));
        }
        build(v);
        if (v.tool == Variant.Tool.MAVEN) {
            Proc.copyTree(mavenRepo(v), primedSnapshot(v).resolve("m2"));
        }
        if (v.ingot()) {
            Proc.copyTree(ingotHome(v), primedSnapshot(v).resolve("ingot-home"));
            locks.put(v, Files.readString(project(v).resolve("ingot.lock"), StandardCharsets.UTF_8));
        }
        if (v == Variant.GRADLE) {
            gradleCachePrimed.add(v);
        }
        primed.add(v);
    }

    /** Warm dependency state: the caches as the priming build left them, a fresh checkout. */
    private void warmCaches(Variant v) throws IOException {
        prime(v);
        if (v.tool == Variant.Tool.MAVEN) {
            Proc.copyTree(primedSnapshot(v).resolve("m2"), mavenRepo(v));
        }
        if (v.ingot()) {
            Proc.copyTree(primedSnapshot(v).resolve("ingot-home"), ingotHome(v));
        }
        if (v == Variant.GRADLE && !gradleCachePrimed.contains(v)) {
            checkout(v, null);
            build(v);
            gradleCachePrimed.add(v);
        }
        if (v == Variant.GRADLE_COMPOSITE) {
            // Fresh checkouts of the libraries too: no outputs in their build directories.
            runAll(v, clones(v, List.of(Fixture.LIB_A, Fixture.LIB_B)));
        }
        checkout(v, null);
    }

    private record Sample(long wallNanos, long requests, long unauthorized, long connections, long bytes) {}

    /** Prepares {@code s}, then times the commands a user would run in that state. */
    private Sample once(Variant v, Scenario s, String daemon) throws IOException {
        List<List<String>> timed = new ArrayList<>();
        switch (s) {
            case COLD -> {
                coldCaches(v);
                checkout(v, null);
                if (v == Variant.GRADLE_COMPOSITE) {
                    timed.addAll(clones(v, List.of(Fixture.LIB_A, Fixture.LIB_B)));
                }
            }
            case WARM -> warmCaches(v);
            case NO_OP -> {
                warmCaches(v);
                build(v);
            }
            case ADD_ONE -> {
                warmCaches(v);
                build(v);
                String extra = v == Variant.GRADLE ? Fixture.libCVersion(libCCounter++) : Fixture.VERSION;
                addLibC(v, extra);
                if (v == Variant.GRADLE_COMPOSITE) {
                    timed.addAll(clones(v, List.of(Fixture.LIB_C)));
                }
            }
        }
        if ("cold".equals(daemon)) {
            stopDaemon(v);
        } else if ("warm".equals(daemon) && s == Scenario.COLD) {
            warmDaemon(v);
        }
        timed.add(buildCommand(v));
        registry.reset();
        proxy.reset();
        long wall = 0;
        for (List<String> cmd : timed) {
            Path dir = cmd.get(0).equals("git") ? variantDir(v) : project(v);
            wall += Proc.check(dir, env(v), cmd).wallNanos();
        }
        return new Sample(wall, registry.requests(), registry.unauthorized(), proxy.connections(), proxy.bytes());
    }

    private Map<String, Object> cell(Variant v, Scenario s, String daemon, int latency) throws IOException {
        List<Double> wall = new ArrayList<>();
        List<Long> requests = new ArrayList<>();
        List<Long> unauthorized = new ArrayList<>();
        List<Long> connections = new ArrayList<>();
        List<Long> bytes = new ArrayList<>();
        prime(v);
        if ("warm".equals(daemon)) {
            // The daemon has to exist before the first run; the warmup run then warms it further.
            warmCaches(v);
            build(v);
        }
        for (int i = -o.warmup(); i < o.runs(); i++) {
            Sample sample = once(v, s, daemon);
            log("%s %s%s, %d ms: %s %s, %d requests", v.id, s.id, daemon == null ? "" : " (daemon " + daemon + ")", latency,
                    i < 0 ? "warmup" : "run " + (i + 1) + "/" + o.runs(), millis(sample.wallNanos()), sample.requests());
            if (i < 0) {
                continue;
            }
            wall.add(sample.wallNanos() / 1e6);
            requests.add(sample.requests());
            unauthorized.add(sample.unauthorized());
            connections.add(sample.connections());
            bytes.add(sample.bytes());
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("scenario", s.id);
        r.put("description", s.description);
        r.put("tool", v.id);
        r.put("toolDescription", v.description);
        r.put("daemon", daemon);
        r.put("command", describeCommand(v));
        r.put("packages", 2);
        r.put("latencyMs", latency);
        r.put("runs", wall.size());
        r.put("wallMs", summary(wall, 1));
        r.put("httpRequests", summary(requests, 0));
        r.put("unauthorizedRequests", summary(unauthorized, 0));
        r.put("connections", summary(connections, 0));
        r.put("bytesTransferred", summary(bytes, 0));
        return r;
    }

    private void stopDaemon(Variant v) {
        if (v.tool != Variant.Tool.GRADLE || !Files.isDirectory(gradleUserHome(v))) {
            return;
        }
        Proc.run(o.work(), env(v), List.of(o.gradle().resolve("bin/gradle").toString(), "--stop", "-q", "--gradle-user-home",
                gradleUserHome(v).toString()));
    }

    /**
     * Starts the daemon that a cold scenario had to stop, and warms it with builds of an
     * unrelated empty project, so the measured build finds a running daemon without having
     * seen the measured project or its dependencies.
     */
    private void warmDaemon(Variant v) throws IOException {
        Path scratch = o.work().resolve("daemon-warmup");
        Proc.writeFiles(scratch, Map.of("settings.gradle.kts", "rootProject.name = \"warmup\"\n"));
        for (int i = 0; i < 3; i++) {
            Proc.check(scratch, env(v), List.of(o.gradle().resolve("bin/gradle").toString(), "-q", "--gradle-user-home",
                    gradleUserHome(v).toString(), "help"));
        }
    }

    private void stopDaemons() {
        if (gitConfig == null) {
            return;
        }
        for (Variant v : o.variants()) {
            stopDaemon(v);
        }
    }

    // ---------------------------------------------------------------- output

    private Map<String, Object> environment() {
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("timestamp", Instant.now().toString());
        env.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version"));
        env.put("arch", System.getProperty("os.arch"));
        env.put("cores", Runtime.getRuntime().availableProcessors());
        env.put("cpu", firstLine(List.of("sysctl", "-n", "machdep.cpu.brand_string")));
        env.put("javaHome", o.javaHome().toString());
        env.put("jdk", firstLine(List.of(o.javaHome().resolve("bin/java").toString(), "-version")));
        env.put("git", firstLine(List.of("git", "--version")));
        env.put("maven39", firstLine(List.of(o.maven39().resolve("bin/mvn").toString(), "--version")));
        env.put("maven4", firstLine(List.of(o.maven4().resolve("bin/mvn").toString(), "--version")));
        env.put("gradle", o.gradle().getFileName().toString());
        env.put("ingotVersion", o.ingotVersion());
        GitRunner.Result head = git.run(o.repo(), List.of("rev-parse", "HEAD"));
        env.put("commit", head.exitCode() == 0 ? head.out().strip() : null);
        GitRunner.Result status = git.run(o.repo(), List.of("status", "--porcelain", "--untracked-files=no"));
        env.put("dirty", status.exitCode() == 0 ? !status.out().isBlank() : null);
        return env;
    }

    private String firstLine(List<String> cmd) {
        Map<String, String> env = Map.of("JAVA_HOME", o.javaHome().toString());
        Proc.Result r = Proc.run(o.work(), env, cmd);
        return r.exitCode() == 0 ? r.output().strip().lines().findFirst().orElse("") : null;
    }

    private Map<String, Object> config() {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("runs", o.runs());
        c.put("warmup", o.warmup());
        c.put("latenciesMs", o.latencies());
        c.put("variants", o.variants().stream().map(v -> v.id).toList());
        c.put("scenarios", o.scenarios().stream().map(s -> s.id).toList());
        c.put("daemons", o.daemons());
        c.put("task", "compile a consumer of lib-a 1.0.0, which depends on lib-b 1.0.0; add-one adds lib-c");
        c.put("javacRelease", Fixture.JAVA_RELEASE);
        c.put("server", "PrivateRegistry on 127.0.0.1: maven2 layout and git smart HTTP (git http-backend), token required, no TLS");
        c.put("latencyModel", "round trip added by a loopback TCP proxy, half in each direction; bandwidth not limited");
        c.put("statistic", "median of the measured runs; p95 is nearest rank, the slowest run below 20 runs");
        return c;
    }

    private void write(Map<String, Object> doc) throws IOException {
        Files.createDirectories(o.out().getParent());
        Files.writeString(o.out(), Json.write(doc), StandardCharsets.UTF_8);
    }

    static Map<String, Object> summary(List<? extends Number> values, int decimals) {
        if (values.isEmpty()) {
            return null;
        }
        List<Double> s = new ArrayList<>();
        values.forEach(x -> s.add(x.doubleValue()));
        s.sort(null);
        int n = s.size();
        double median = n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2;
        double p95 = s.get(Math.max(0, (int) Math.ceil(0.95 * n) - 1));
        double mean = s.stream().mapToDouble(Double::doubleValue).average().orElseThrow();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("median", round(median, decimals));
        out.put("p95", round(p95, decimals));
        out.put("min", round(s.getFirst(), decimals));
        out.put("max", round(s.getLast(), decimals));
        out.put("mean", round(mean, decimals));
        out.put("samples", values.stream().map(x -> round(x.doubleValue(), decimals)).toList());
        return out;
    }

    private static Number round(double v, int decimals) {
        if (decimals == 0) {
            return Math.round(v);
        }
        double f = Math.pow(10, decimals);
        return Math.round(v * f) / f;
    }

    /** A Markdown table of the medians, as docs/benchmarks.md shows it. */
    static String table(List<Map<String, Object>> results) {
        StringBuilder sb = new StringBuilder("| Tool | Daemon | Scenario | Latency | Runs | Median | p95 | HTTP requests |\n");
        sb.append("| :-- | :-- | :-- | --: | --: | --: | --: | --: |\n");
        for (Map<String, Object> r : results) {
            sb.append("| ").append(r.get("tool")).append(" | ").append(r.get("daemon") == null ? "" : r.get("daemon")).append(" | ")
                    .append(r.get("scenario")).append(" | ").append(r.get("latencyMs")).append(" ms | ").append(r.get("runs"))
                    .append(" | ").append(millis(stat(r, "wallMs", "median") * 1e6)).append(" | ")
                    .append(millis(stat(r, "wallMs", "p95") * 1e6)).append(" | ")
                    .append(Math.round(stat(r, "httpRequests", "median"))).append(" |\n");
        }
        return sb.toString();
    }

    private static double stat(Map<String, Object> r, String metric, String key) {
        if (!(r.get(metric) instanceof Map<?, ?> m)) {
            return Double.NaN;
        }
        return ((Number) m.get(key)).doubleValue();
    }

    static String millis(double nanos) {
        double ms = nanos / 1e6;
        return ms < 1000 ? String.format(Locale.ROOT, "%.0f ms", ms) : String.format(Locale.ROOT, "%.2f s", ms / 1000);
    }

    private static void log(String format, Object... args) {
        System.err.println(String.format(Locale.ROOT, format, args));
    }
}
