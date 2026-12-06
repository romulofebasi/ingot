package br.com.febasi.ingot.gradle;

import br.com.febasi.ingot.CacheTransport;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-33 measurements (docs/benchmarks.md#cache-directories-ing-33): a clean CI run of a small
 * generated graph in binary mode, with an empty Ingot home, cold and with a warm cache directory.
 * Not part of {@code check}; run with
 *
 * <pre>{@code
 * INGOT_MEASURE=1 ./gradlew :ingot-gradle-plugin:test --tests '*CacheTransportMeasurement' -i
 * }</pre>
 *
 * <p>{@code cold} is {@code compileJava} in a fresh checkout with an empty home: every package is
 * fetched from its repository and compiled. {@code warm} imports a cache directory exported by an
 * earlier run ({@code ingot store import --trust-outputs}, one output compiled again as the check),
 * then runs the same build with the repositories moved away, so no package can be fetched. Both
 * use a warm Gradle daemon.
 */
@EnabledIfEnvironmentVariable(named = "INGOT_MEASURE", matches = "1")
class CacheTransportMeasurement {
    private static final int PACKAGES = setting("INGOT_MEASURE_PACKAGES", 12);
    private static final int CLASSES = setting("INGOT_MEASURE_CLASSES", 20);
    private static final int RUNS = setting("INGOT_MEASURE_RUNS", 3);

    private static int setting(String name, int fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : Integer.parseInt(v.strip());
    }

    @TempDir
    Path tmp;

    @Test
    void measure() throws Exception {
        List<String> urls = graph();
        GitRunner git = new GitRunner();
        // Warms the daemon and fills the cache directory, as main's previous CI run would.
        Path seed = project(tmp.resolve("seed"), urls);
        Path seedHome = tmp.resolve("seed-home");
        gradle(seed, seedHome, false, "compileJava");
        Path cache = tmp.resolve("cache");
        long export = time(() -> new CacheTransport(new Workspace(seed, new GitSource(seedHome, git, w -> {})), w -> {})
                .export(cache, "ingot measure", true));
        long size;
        try (Stream<Path> s = Files.walk(cache)) {
            size = s.filter(Files::isRegularFile).mapToLong(p -> p.toFile().length()).sum();
        }
        List<long[]> runs = new ArrayList<>();
        for (int run = 0; run < RUNS; run++) {
            Path cold = project(tmp.resolve("cold-" + run), urls);
            Files.copy(seed.resolve("ingot.lock"), cold.resolve("ingot.lock"));
            Path coldHome = tmp.resolve("cold-home-" + run);
            long c = time(() -> gradle(cold, coldHome, true, "compileJava"));

            Path warm = project(tmp.resolve("warm-" + run), urls);
            Files.copy(seed.resolve("ingot.lock"), warm.resolve("ingot.lock"));
            Path home = tmp.resolve("warm-home-" + run);
            Files.move(tmp.resolve("repos"), tmp.resolve("repos-away"));
            long i = time(() -> new CacheTransport(new Workspace(warm, new GitSource(home, git, w -> {})), w -> {})
                    .importFrom(cache, true, CacheTransport.DEFAULT_CHECKS));
            long b = time(() -> gradle(warm, home, true, "compileJava"));
            Files.move(tmp.resolve("repos-away"), tmp.resolve("repos"));
            runs.add(new long[] {c, i, b, i + b});
            for (Path p : List.of(cold, coldHome, warm, home)) {
                delete(p);
            }
        }
        System.out.println("ING-33 measurement: " + PACKAGES + " packages of " + CLASSES + " classes, binary mode, median of " + RUNS
                + " runs, warm Gradle daemon; cache directory " + size / 1024 + " KiB, exported in " + export + " ms\n"
                + "| Clean CI run | import (ms) | build (ms) | total (ms) |\n| :-- | --: | --: | --: |\n"
                + String.format(Locale.ROOT, "| cold: fetch and compile | 0 | %d | %d |%n", median(runs, 0), median(runs, 0))
                + String.format(Locale.ROOT, "| warm cache directory | %d | %d | %d |%n", median(runs, 1), median(runs, 2),
                        median(runs, 3)));
    }

    /** {@code PACKAGES} packages; package i requires i+1 and i+2, so the graph has diamonds. */
    private List<String> graph() throws IOException {
        List<String> urls = new ArrayList<>();
        for (int i = 0; i < PACKAGES; i++) {
            urls.add(null);
        }
        for (int i = PACKAGES - 1; i >= 0; i--) {
            GitFixture repo = GitFixture.create(tmp.resolve("repos/p" + i));
            List<String> deps = new ArrayList<>();
            for (int d = i + 1; d <= Math.min(i + 2, PACKAGES - 1); d++) {
                deps.add("\"example.com/bench/p" + d + "\" = { version = \"1.0.0\", git = \"" + urls.get(d) + "\" }");
            }
            repo.manifest(GitFixture.compiledManifest("p" + i, deps.toArray(String[]::new)));
            for (int c = 0; c < CLASSES; c++) {
                StringBuilder body = new StringBuilder("package bench.p" + i + ";\n\npublic final class C" + c + " {\n");
                for (int m = 0; m < 10; m++) {
                    body.append("    public static int m").append(m).append("(int x) {\n");
                    body.append("        return java.util.stream.IntStream.range(0, x).map(v -> v * ").append(m + 1)
                            .append(").sum()");
                    if (i + 1 < PACKAGES && m == 0) {
                        body.append(" + bench.p").append(i + 1).append(".C").append(c).append(".m1(x)");
                    }
                    body.append(";\n    }\n");
                }
                body.append("}\n");
                repo.file("src/main/java/bench/p" + i + "/C" + c + ".java", body.toString());
            }
            repo.commit("p" + i);
            repo.tag("v1.0.0");
            urls.set(i, repo.url());
        }
        return urls;
    }

    private static Path project(Path dir, List<String> urls) throws IOException {
        Files.createDirectories(dir.resolve("src/main/java/app"));
        Files.writeString(dir.resolve("ingot.toml"), "[package]\nname = \"app\"\njava = \"17\"\n\n[dependencies]\n"
                + "\"example.com/bench/p0\" = { version = \"1.0.0\", git = \"" + urls.get(0) + "\" }\n");
        Files.writeString(dir.resolve("settings.gradle.kts"), "plugins {\n    id(\"br.com.febasi.ingot\")\n}\n");
        Files.writeString(dir.resolve("build.gradle.kts"), "plugins {\n    `java-library`\n}\n\ndependencies {\n"
                + "    implementation(ingot(\"example.com/bench/p0\"))\n}\n");
        Files.writeString(dir.resolve("src/main/java/app/App.java"),
                "package app;\n\npublic class App {\n    public static int run() {\n        return bench.p0.C0.m0(3);\n    }\n}\n",
                StandardCharsets.UTF_8);
        return dir;
    }

    private static void gradle(Path dir, Path home, boolean locked, String... tasks) {
        List<String> args = new ArrayList<>(List.of(tasks));
        args.addAll(List.of("--configuration-cache", "--no-build-cache", "-Pingot.home=" + home, "-Pingot.locked=" + locked));
        GradleRunner.create()
                .withProjectDir(dir.toFile())
                .withPluginClasspath()
                .withTestKitDir(Path.of(System.getProperty("ingot.testKitDir")).toFile())
                .withArguments(args)
                .build();
    }

    private interface Step {
        void run() throws Exception;
    }

    private static long time(Step step) throws Exception {
        long start = System.nanoTime();
        step.run();
        return (System.nanoTime() - start) / 1_000_000;
    }

    private static long median(List<long[]> runs, int column) {
        List<Long> values = runs.stream().map(r -> r[column]).sorted().toList();
        return values.get(values.size() / 2);
    }

    private static void delete(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.delete(p);
            }
        }
    }
}
