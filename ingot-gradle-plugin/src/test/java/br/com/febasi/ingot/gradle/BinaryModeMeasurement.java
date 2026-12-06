package br.com.febasi.ingot.gradle;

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
 * ING-32 measurements (docs/benchmarks.md#binary-mode-ing-32): wall clock of Gradle builds of a
 * small generated graph in source and binary mode. Not part of {@code check}; run with
 *
 * <pre>{@code
 * INGOT_MEASURE=1 ./gradlew :ingot-gradle-plugin:test --tests '*BinaryModeMeasurement' -i
 * }</pre>
 *
 * <p>Scenarios, each in a fresh Ingot home with the packages already fetched by a first
 * project, so only compilation and configuration differ: {@code cold} is the first build of a
 * project; {@code warm} is {@code clean compileJava} in the same project afterwards;
 * {@code second} is the first build of another project with the same dependencies.
 */
@EnabledIfEnvironmentVariable(named = "INGOT_MEASURE", matches = "1")
class BinaryModeMeasurement {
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
        StringBuilder table = new StringBuilder("| Mode | cold (ms) | warm (ms) | second project (ms) |\n| :-- | --: | --: | --: |\n");
        for (String mode : List.of("source", "binary")) {
            List<long[]> runs = new ArrayList<>();
            for (int run = 0; run < RUNS; run++) {
                Path base = tmp.resolve(mode + "-" + run);
                Path home = base.resolve("home");
                // Fetch the packages first, in source mode, without compiling them: only compiling is compared.
                Path fetch = project(base.resolve("fetch"), urls);
                gradle(fetch, home, "source", "help");
                Path first = project(base.resolve("first"), urls);
                long cold = time(() -> gradle(first, home, mode, "compileJava"));
                long warm = time(() -> gradle(first, home, mode, "clean", "compileJava"));
                Path second = project(base.resolve("second"), urls);
                long other = time(() -> gradle(second, home, mode, "compileJava"));
                runs.add(new long[] {cold, warm, other});
                delete(base);
            }
            table.append(String.format(Locale.ROOT, "| %s | %d | %d | %d |%n", mode, median(runs, 0), median(runs, 1), median(runs, 2)));
        }
        System.out.println("ING-32 measurement: " + PACKAGES + " packages of " + CLASSES + " classes, median of " + RUNS
                + " runs, warm Gradle daemon\n" + table);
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

    private static void gradle(Path dir, Path home, String mode, String... tasks) {
        List<String> args = new ArrayList<>(List.of(tasks));
        args.addAll(List.of("--configuration-cache", "--no-build-cache", "-Pingot.home=" + home, "-Pingot.mode=" + mode));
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
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.delete(p);
            }
        }
    }
}
