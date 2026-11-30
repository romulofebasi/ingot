package br.com.febasi.ingot.bench.scenario;

import br.com.febasi.ingot.bench.graph.GitGraphWriter;
import br.com.febasi.ingot.bench.graph.Graph;
import br.com.febasi.ingot.bench.graph.GraphSpec;
import br.com.febasi.ingot.bench.net.GitDaemon;
import br.com.febasi.ingot.bench.net.LatencyProxy;
import br.com.febasi.ingot.json.Json;
import br.com.febasi.ingot.source.git.GitRunner;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Runs the ADR-0011 scenarios against the installed {@code ingot} command over generated git
 * graphs served by {@code git daemon} behind a {@link LatencyProxy}, and writes the results
 * as JSON (docs/benchmarks.md describes the method and the format).
 */
public final class ScenarioRunner {
    /** The measured scenarios. Setup steps are never timed. */
    public enum Scenario {
        COLD("cold", "ingot lock with an empty cache and no lock file", "lock"),
        WARM("warm", "ingot lock with every mirror and source tree cached and no lock file", "lock"),
        NO_OP("no-op", "ingot lock --locked with a warm cache and an up-to-date lock file", "lock --locked"),
        ADD_ONE("add-one", "ingot lock after adding one new dependency, warm cache", "lock"),
        UPDATE_ONE("update-one", "ingot lock after raising one direct dependency to a new version, warm cache", "lock"),
        CLEAN_CI("clean-ci", "ingot lock --locked in a fresh checkout with an empty cache, as a CI job", "lock --locked"),
        SHARED_3("shared-3", "ingot lock in three projects sharing one cache, empty at the start; wall clock is the sum",
                "lock (x3)");

        final String id;
        final String description;
        final String command;

        Scenario(String id, String description, String command) {
            this.id = id;
            this.description = description;
            this.command = command;
        }

        static Scenario of(String id) {
            for (Scenario s : values()) {
                if (s.id.equals(id)) {
                    return s;
                }
            }
            throw new IllegalArgumentException("unknown scenario " + id + "; known: "
                    + String.join(", ", Arrays.stream(values()).map(s -> s.id).toList()));
        }
    }

    record Options(Path ingot, Path work, Path out, Path repo, int runs, int warmup, List<Integer> sizes, List<Integer> latencies,
            List<Scenario> scenarios, int depth, int fanout, long seed) {}

    private static final String USAGE = """
            Usage: ingot-bench --ingot <path to bin/ingot> --out <results.json> [options]

            Options:
              --work <dir>          Scratch directory; each graph is deleted after its runs (default build/bench/work)
              --repo <dir>          Ingot checkout whose commit is recorded (default: current directory)
              --runs <n>            Measured runs per cell (default 10; fewer makes p95 meaningless)
              --warmup <n>          Discarded runs per cell before measuring (default 1)
              --sizes <list>        Packages per graph (default 10,100,500)
              --latencies <list>    Added round-trip latency in ms (default 0,50,150)
              --scenarios <list>    cold,warm,no-op,add-one,update-one,clean-ci,shared-3 (default all)
              --depth <n>           Layers below the root (default 5)
              --fanout <n>          Requirements per package on the next layer (default 3)
              --seed <n>            Graph seed (default 24)
            """;

    private static final Pattern RESOLVED = Pattern.compile("resolved (\\d+) package");

    private final Options options;
    private final IngotProcess ingot;
    private final Path javaHome = Path.of(System.getProperty("java.home"));

    ScenarioRunner(Options options) {
        this.options = options;
        this.ingot = new IngotProcess(options.ingot(), javaHome);
    }

    public static void main(String[] args) {
        Options options;
        try {
            options = parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("ingot-bench: " + e.getMessage());
            System.err.print(USAGE);
            System.exit(2);
            return;
        }
        try {
            new ScenarioRunner(options).run();
        } catch (IOException e) {
            System.err.println("ingot-bench: " + e.getMessage());
            System.exit(1);
        }
    }

    static Options parse(String[] args) {
        Map<String, String> values = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("-h") || args[i].equals("--help")) {
                System.out.print(USAGE);
                System.exit(0);
            }
            if (!args[i].startsWith("--") || i + 1 >= args.length) {
                throw new IllegalArgumentException("expected --option value, got " + args[i]);
            }
            values.put(args[i].substring(2), args[++i]);
        }
        Set<String> known = Set.of("ingot", "work", "out", "repo", "runs", "warmup", "sizes", "latencies", "scenarios", "depth",
                "fanout", "seed");
        for (String k : values.keySet()) {
            if (!known.contains(k)) {
                throw new IllegalArgumentException("unknown option --" + k);
            }
        }
        if (!values.containsKey("ingot") || !values.containsKey("out")) {
            throw new IllegalArgumentException("--ingot and --out are required");
        }
        String scenarios = values.getOrDefault("scenarios", "all");
        List<Scenario> list = scenarios.equals("all") ? List.of(Scenario.values())
                : Arrays.stream(scenarios.split(",")).map(String::strip).map(Scenario::of).toList();
        Options o = new Options(Path.of(values.get("ingot")).toAbsolutePath(),
                Path.of(values.getOrDefault("work", "build/bench/work")).toAbsolutePath(),
                Path.of(values.get("out")).toAbsolutePath(), Path.of(values.getOrDefault("repo", "")).toAbsolutePath(),
                positive(values.getOrDefault("runs", "10"), "runs"), Integer.parseInt(values.getOrDefault("warmup", "1")),
                ints(values.getOrDefault("sizes", "10,100,500")), ints(values.getOrDefault("latencies", "0,50,150")), list,
                positive(values.getOrDefault("depth", String.valueOf(GraphSpec.DEFAULT_DEPTH)), "depth"),
                positive(values.getOrDefault("fanout", String.valueOf(GraphSpec.DEFAULT_FANOUT)), "fanout"),
                Long.parseLong(values.getOrDefault("seed", String.valueOf(GraphSpec.DEFAULT_SEED))));
        if (!Files.isExecutable(o.ingot())) {
            throw new IllegalArgumentException(o.ingot() + " is not executable; run ./gradlew :ingot-cli:installDist");
        }
        return o;
    }

    private static int positive(String s, String name) {
        int v = Integer.parseInt(s);
        if (v < 1) {
            throw new IllegalArgumentException("--" + name + " must be at least 1");
        }
        return v;
    }

    private static List<Integer> ints(String csv) {
        return Arrays.stream(csv.split(",")).map(String::strip).map(Integer::parseInt).toList();
    }

    /** A graph on disk, its server, and a primed cache for the warm scenarios. */
    private record Prepared(Graph graph, Path dir, GitDaemon daemon, Path primedHome, String primedLock, Set<Path> snapshot) {}

    /** One measured run. {@code peakRssBytes} is -1 when unknown; {@code diskRatio} only for shared-3. */
    private record Sample(long wallNanos, long bytes, long connections, long cacheBytes, long peakRssBytes, double diskRatio) {}

    void run() throws IOException {
        Files.createDirectories(options.work());
        String version = ingot.run(options.work(), options.work(), Path.of("/dev/null"), "--version").stdout().strip();
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("schema", "ingot.bench/1");
        doc.put("environment", Environment.describe(options.repo(), javaHome, version, ingot.rssMethod()));
        doc.put("config", config());
        List<Map<String, Object>> results = new ArrayList<>();
        doc.put("results", results);
        for (int size : options.sizes()) {
            Prepared p = prepare(size);
            try {
                for (int latency : options.latencies()) {
                    try (LatencyProxy proxy = new LatencyProxy(p.daemon().address(), Duration.ofMillis(latency))) {
                        Path config = gitConfig(p.dir().resolve("gitconfig-" + latency), proxy.port());
                        for (Scenario s : options.scenarios()) {
                            results.add(cell(s, p, latency, proxy, config));
                            write(doc);
                        }
                    }
                }
            } finally {
                p.daemon().close();
                // Repositories and caches are regenerated per run of the tool; keep the disk clean.
                delete(p.dir());
            }
        }
        write(doc);
        System.err.println("wrote " + options.out());
        System.out.print(table(results));
    }

    private Map<String, Object> config() {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("runs", options.runs());
        c.put("warmup", options.warmup());
        c.put("sizes", options.sizes());
        c.put("latenciesMs", options.latencies());
        c.put("scenarios", options.scenarios().stream().map(s -> s.id).toList());
        c.put("depth", options.depth());
        c.put("fanout", options.fanout());
        c.put("seed", options.seed());
        c.put("versionsPerPackage", Graph.VERSIONS.size());
        c.put("sourceFilesPerPackage", Graph.SOURCE_FILES);
        c.put("server", "git daemon on 127.0.0.1 (git:// protocol)");
        c.put("latencyModel", "round trip added by a loopback TCP proxy, half in each direction; bandwidth not limited");
        c.put("percentile", "nearest rank; with fewer than 20 runs p95 is the slowest run");
        return c;
    }

    private void write(Map<String, Object> doc) throws IOException {
        Files.createDirectories(options.out().getParent());
        Files.writeString(options.out(), Json.write(doc), StandardCharsets.UTF_8);
    }

    private Prepared prepare(int size) throws IOException {
        Path dir = options.work().resolve("size-" + size);
        delete(dir);
        Files.createDirectories(dir);
        GraphSpec spec = new GraphSpec(size, Math.min(options.depth(), size), options.fanout(), options.seed());
        Graph graph = Graph.generate(spec);
        long start = System.nanoTime();
        new GitGraphWriter(new GitRunner()).write(graph, dir.resolve("repos"));
        log("graph of %d packages written in %s", size, millis(System.nanoTime() - start));
        GitDaemon daemon = GitDaemon.start(dir.resolve("repos"), dir.resolve("daemon.log"));
        try {
            Path direct = gitConfig(dir.resolve("gitconfig-direct"), daemon.port());
            Path home = dir.resolve("primed-home");
            Path project = project(dir.resolve("prime-project"), graph.manifest("bench-app", graph.rootDependencies()), null);
            ingot.run(project, home, direct, "lock");
            String lock = Files.readString(project.resolve("ingot.lock"), StandardCharsets.UTF_8);
            return new Prepared(graph, dir, daemon, home, lock, entries(home));
        } catch (RuntimeException | IOException e) {
            daemon.close();
            throw e;
        }
    }

    /** A global git config that sends {@link Graph#BASE_URL} to {@code port} on the loopback. */
    private static Path gitConfig(Path file, int port) throws IOException {
        Files.writeString(file, "[url \"git://127.0.0.1:" + port + "/\"]\n\tinsteadOf = " + Graph.BASE_URL + "\n", StandardCharsets.UTF_8);
        return file;
    }

    private Map<String, Object> cell(Scenario s, Prepared p, int latency, LatencyProxy proxy, Path config) throws IOException {
        Path dir = p.dir().resolve("lat-" + latency).resolve(s.id);
        List<Double> wall = new ArrayList<>();
        List<Long> bytes = new ArrayList<>();
        List<Long> connections = new ArrayList<>();
        List<Long> cache = new ArrayList<>();
        List<Long> rss = new ArrayList<>();
        List<Double> ratio = new ArrayList<>();
        for (int i = -options.warmup(); i < options.runs(); i++) {
            Sample sample = once(s, p, dir, proxy, config);
            String label = i < 0 ? "warmup" : "run " + (i + 1) + "/" + options.runs();
            log("%s, %d packages, %d ms: %s %s, %s", s.id, p.graph().size(), latency, label, millis(sample.wallNanos()),
                    bytes(sample.bytes()));
            if (i < 0) {
                continue;
            }
            wall.add(sample.wallNanos() / 1e6);
            bytes.add(sample.bytes());
            connections.add(sample.connections());
            cache.add(sample.cacheBytes());
            if (sample.peakRssBytes() > 0) {
                rss.add(sample.peakRssBytes());
            }
            if (!Double.isNaN(sample.diskRatio())) {
                ratio.add(sample.diskRatio());
            }
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("scenario", s.id);
        r.put("description", s.description);
        r.put("command", "ingot " + s.command);
        r.put("packages", p.graph().size());
        r.put("depth", p.graph().spec().depth());
        r.put("latencyMs", latency);
        r.put("runs", wall.size());
        r.put("wallMs", Stats.summary(wall, 1));
        r.put("bytesTransferred", Stats.summary(bytes, 0));
        r.put("connections", Stats.summary(connections, 0));
        r.put("cacheBytes", Stats.summary(cache, 0));
        r.put("peakRssBytes", Stats.summary(rss, 0));
        if (!ratio.isEmpty()) {
            r.put("diskRatioThreeToOne", Stats.summary(ratio, 3));
        }
        return r;
    }

    private Sample once(Scenario s, Prepared p, Path dir, LatencyProxy proxy, Path config) throws IOException {
        Graph g = p.graph();
        String base = g.manifest("bench-app", g.rootDependencies());
        String added = g.manifest("bench-app", withExtra(g));
        String updated = g.manifest("bench-app", withUpdate(g));
        int n = g.size();
        return switch (s) {
            case COLD -> measure(project(dir.resolve("project"), base, null), fresh(dir.resolve("home")), config, proxy, n, "lock");
            case WARM -> measure(project(dir.resolve("project"), base, null), restore(p), config, proxy, n, "lock");
            case NO_OP -> measure(project(dir.resolve("project"), base, p.primedLock()), restore(p), config, proxy, n, "lock",
                    "--locked");
            case ADD_ONE -> measure(project(dir.resolve("project"), added, p.primedLock()), restore(p), config, proxy, n + 1, "lock");
            case UPDATE_ONE -> measure(project(dir.resolve("project"), updated, p.primedLock()), restore(p), config, proxy, n, "lock");
            case CLEAN_CI -> measure(project(dir.resolve("project"), base, p.primedLock()), fresh(dir.resolve("home")), config, proxy,
                    n, "lock", "--locked");
            case SHARED_3 -> {
                Path home = fresh(dir.resolve("home"));
                Sample a = measure(project(dir.resolve("a"), base, null), home, config, proxy, n, "lock");
                Sample b = measure(project(dir.resolve("b"), updated, null), home, config, proxy, n, "lock");
                Sample c = measure(project(dir.resolve("c"), added, null), home, config, proxy, n + 1, "lock");
                yield new Sample(a.wallNanos() + b.wallNanos() + c.wallNanos(), a.bytes() + b.bytes() + c.bytes(),
                        a.connections() + b.connections() + c.connections(), c.cacheBytes(),
                        Math.max(a.peakRssBytes(), Math.max(b.peakRssBytes(), c.peakRssBytes())),
                        (double) c.cacheBytes() / a.cacheBytes());
            }
        };
    }

    /** The root requirements plus the extra package. */
    static List<Graph.Edge> withExtra(Graph g) {
        List<Graph.Edge> deps = new ArrayList<>(g.rootDependencies());
        deps.add(new Graph.Edge(g.extraIndex(), "1.0.0"));
        return deps;
    }

    /** The root requirements with the first one raised to the last version, which nobody else requires. */
    static List<Graph.Edge> withUpdate(Graph g) {
        List<Graph.Edge> deps = new ArrayList<>(g.rootDependencies());
        deps.set(0, new Graph.Edge(deps.getFirst().target(), Graph.VERSIONS.getLast()));
        return deps;
    }

    private Sample measure(Path project, Path home, Path config, LatencyProxy proxy, int expected, String... args) {
        proxy.reset();
        IngotProcess.Run run = ingot.run(project, home, config, args);
        long bytes = proxy.bytes();
        long connections = proxy.connections();
        Matcher m = RESOLVED.matcher(run.stdout());
        if (!m.find() || Integer.parseInt(m.group(1)) != expected) {
            throw new IllegalStateException("expected " + expected + " packages from ingot " + String.join(" ", args) + ", got: "
                    + run.stdout());
        }
        return new Sample(run.wallNanos(), bytes, connections, diskUsage(home), run.peakRssBytes(), Double.NaN);
    }

    private static Path project(Path dir, String manifest, String lock) throws IOException {
        delete(dir);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("ingot.toml"), manifest, StandardCharsets.UTF_8);
        if (lock != null) {
            Files.writeString(dir.resolve("ingot.lock"), lock, StandardCharsets.UTF_8);
        }
        return dir;
    }

    private static Path fresh(Path home) throws IOException {
        delete(home);
        Files.createDirectories(home);
        return home;
    }

    /** Removes what earlier runs added to the primed cache, so every run starts from the same state. */
    private static Path restore(Prepared p) throws IOException {
        for (Path entry : entries(p.primedHome())) {
            if (!p.snapshot().contains(entry)) {
                delete(entry);
            }
        }
        return p.primedHome();
    }

    /**
     * The cache entries a run can add: mirrors ({@code git/<key>.git}), source trees
     * ({@code src/<path>@<version>-<commit>}, the only directories whose name has an {@code @})
     * and store entries ({@code store/sha256/<2>/<62>}, docs/store.md).
     */
    private static Set<Path> entries(Path home) throws IOException {
        Set<Path> out = new HashSet<>();
        Path git = home.resolve("git");
        if (Files.isDirectory(git)) {
            try (Stream<Path> s = Files.list(git)) {
                s.forEach(out::add);
            }
        }
        Path src = home.resolve("src");
        if (Files.isDirectory(src)) {
            try (Stream<Path> s = Files.walk(src)) {
                s.filter(d -> Files.isDirectory(d) && d.getFileName().toString().contains("@")).forEach(out::add);
            }
        }
        Path store = home.resolve("store/sha256");
        if (Files.isDirectory(store)) {
            try (Stream<Path> s = Files.walk(store, 2)) {
                s.filter(Files::isRegularFile).forEach(out::add);
            }
        }
        return out;
    }

    /**
     * Bytes of regular files under {@code dir}, each inode once, so a hard-linked store entry and
     * its tree file count once; links are not followed. A copy-on-write clone cannot be told
     * from a copy through the JDK, so clones count in full (docs/store.md, Measuring disk use).
     */
    static long diskUsage(Path dir) {
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        Set<Object> seen = new HashSet<>();
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.mapToLong(f -> {
                try {
                    BasicFileAttributes a = Files.readAttributes(f, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (!a.isRegularFile() || (a.fileKey() != null && !seen.add(a.fileKey()))) {
                        return 0;
                    }
                    return a.size();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }).sum();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void delete(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : (Iterable<Path>) walk.sorted(Comparator.reverseOrder())::iterator) {
                Files.delete(p);
            }
        }
    }

    /** A Markdown table of medians and p95, as docs/benchmarks.md shows it. */
    static String table(List<Map<String, Object>> results) {
        StringBuilder sb = new StringBuilder();
        sb.append("| Scenario | Packages | Latency | Runs | Median | p95 | Transferred | Cache | Peak RSS |\n");
        sb.append("| :-- | --: | --: | --: | --: | --: | --: | --: | --: |\n");
        for (Map<String, Object> r : results) {
            sb.append("| ").append(r.get("scenario")).append(" | ").append(r.get("packages")).append(" | ").append(r.get("latencyMs"))
                    .append(" ms | ").append(r.get("runs")).append(" | ").append(millis(stat(r, "wallMs", "median") * 1e6))
                    .append(" | ").append(millis(stat(r, "wallMs", "p95") * 1e6)).append(" | ")
                    .append(bytes((long) stat(r, "bytesTransferred", "median"))).append(" | ")
                    .append(bytes((long) stat(r, "cacheBytes", "median"))).append(" | ");
            double rss = stat(r, "peakRssBytes", "median");
            sb.append(Double.isNaN(rss) ? "n/a" : bytes((long) rss)).append(" |\n");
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

    static String bytes(long b) {
        if (b < 1024) {
            return b + " B";
        }
        if (b < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KiB", b / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MiB", b / (1024.0 * 1024));
    }

    private static void log(String format, Object... args) {
        System.err.println(String.format(Locale.ROOT, format, args));
    }
}
