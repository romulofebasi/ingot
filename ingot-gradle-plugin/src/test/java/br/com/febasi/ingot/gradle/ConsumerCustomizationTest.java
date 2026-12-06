package br.com.febasi.ingot.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * ING-44 (docs/build-customization.md): the consumer's own Gradle configurations and
 * exclusions apply to Ingot packages as to any module, in binary and source mode. money
 * requires decimal; the consumer requires money.
 */
class ConsumerCustomizationTest {
    @TempDir
    Path tmp;

    private Path home;
    private Path app;

    @BeforeEach
    void graph() throws Exception {
        GitFixture decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.compiledManifest("decimal"));
        decimal.file("src/main/java/com/acme/decimal/Decimal.java",
                "package com.acme.decimal; public final class Decimal { public static String hi() { return \"decimal\"; } }\n");
        decimal.commit("decimal");
        decimal.tag("v1.0.0");

        GitFixture money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.compiledManifest("money",
                "\"example.com/acme/decimal\" = { version = \"1.0.0\", git = \"" + decimal.url() + "\" }"));
        money.file("src/main/java/com/acme/money/Money.java",
                "package com.acme.money; public final class Money { public static String hi() { return \"money\"; } }\n");
        money.commit("money");
        money.tag("v1.0.0");

        home = tmp.resolve("ingot-home");
        app = tmp.resolve("app");
        write("ingot.toml", "[package]\nname = \"app\"\njava = \"17\"\n\n[dependencies]\n"
                + "\"example.com/acme/money\" = { version = \"1.0.0\", git = \"" + money.url() + "\" }\n");
        write("settings.gradle.kts", """
                plugins {
                    id("br.com.febasi.ingot")
                }

                rootProject.name = "app"
                """);
    }

    /** A consumer whose dependencies block is {@code dependencies}, with a task that prints its class paths and a Main that probes them. */
    private void consumer(String dependencies, String compiledUse) throws Exception {
        write("build.gradle.kts", """
                import org.gradle.api.artifacts.result.ResolvedComponentResult
                import org.gradle.api.artifacts.result.ResolvedDependencyResult

                plugins {
                    application
                }

                dependencies {
                %s
                }

                application {
                    mainClass = "com.acme.app.Main"
                }

                tasks.register("classpaths") {
                    val compile = configurations.compileClasspath.get().incoming.resolutionResult.rootComponent
                    val runtime = configurations.runtimeClasspath.get().incoming.resolutionResult.rootComponent
                    doLast {
                        fun names(root: ResolvedComponentResult): String {
                            val seen = sortedSetOf<String>()
                            val queue = ArrayDeque(listOf(root))
                            while (queue.isNotEmpty()) {
                                queue.removeFirst().dependencies.filterIsInstance<ResolvedDependencyResult>().forEach {
                                    if (seen.add(it.selected.moduleVersion!!.name)) {
                                        queue.add(it.selected)
                                    }
                                }
                            }
                            return seen.joinToString(",")
                        }
                        println("compileClasspath " + names(compile.get()))
                        println("runtimeClasspath " + names(runtime.get()))
                    }
                }
                """.formatted(dependencies));
        write("src/main/java/com/acme/app/Main.java", """
                package com.acme.app;

                public class Main {
                    static String compiled() {
                        return %s;
                    }

                    public static void main(String[] args) {
                        for (String c : new String[] {"com.acme.money.Money", "com.acme.decimal.Decimal"}) {
                            System.out.println(c + " " + present(c));
                        }
                    }

                    private static boolean present(String c) {
                        try {
                            Class.forName(c);
                            return true;
                        } catch (ClassNotFoundException e) {
                            return false;
                        }
                    }
                }
                """.formatted(compiledUse));
    }

    @ParameterizedTest
    @ValueSource(strings = {"binary", "source"})
    void aCompileOnlyPackageIsCompiledAgainstAndAbsentAtRunTime(String mode) throws Exception {
        consumer("    compileOnly(ingot(\"example.com/acme/money\"))", "com.acme.money.Money.hi() + com.acme.decimal.Decimal.hi()");

        BuildResult r = gradle("classpaths", "run", "-Pingot.mode=" + mode);

        assertEquals("decimal,money", line(r, "compileClasspath"), "compileOnly keeps the package and what it exports");
        assertEquals("", line(r, "runtimeClasspath"), "nothing of the package reaches the runtime class path");
        assertTrue(r.getOutput().contains("com.acme.money.Money false"), r.getOutput());
        assertTrue(r.getOutput().contains("com.acme.decimal.Decimal false"), r.getOutput());
    }

    @ParameterizedTest
    @ValueSource(strings = {"binary", "source"})
    void anExcludedTransitivePackageIsOnNoClassPath(String mode) throws Exception {
        consumer("""
                    implementation(ingot("example.com/acme/money")) {
                        exclude(group = "example.com.acme", module = "decimal")
                    }
                """, "com.acme.money.Money.hi()");

        BuildResult r = gradle("classpaths", "run", "-Pingot.mode=" + mode);

        assertEquals("money", line(r, "compileClasspath"));
        assertEquals("money", line(r, "runtimeClasspath"));
        assertTrue(r.getOutput().contains("com.acme.money.Money true"), r.getOutput());
        assertTrue(r.getOutput().contains("com.acme.decimal.Decimal false"), r.getOutput());
    }

    /** The consumer's own jar task merges its runtime class path, as a shading plugin would: packages are ordinary jars there. */
    @ParameterizedTest
    @ValueSource(strings = {"binary", "source"})
    void theConsumersOwnFatJarHoldsThePackagesAndRunsWithJavaJar(String mode) throws Exception {
        consumer("    implementation(ingot(\"example.com/acme/money\"))", "com.acme.money.Money.hi()");
        Files.writeString(app.resolve("build.gradle.kts"), """

                tasks.register<Jar>("fatJar") {
                    archiveClassifier = "all"
                    manifest {
                        attributes["Main-Class"] = "com.acme.app.Main"
                    }
                    from(sourceSets.main.map { it.output })
                    from(configurations.runtimeClasspath.flatMap { it.elements }.map { jars -> jars.map { zipTree(it.asFile) } })
                    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
                }
                """, StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        // zipTree in a build script is not configuration cache compatible; the jar task is the consumer's, not Ingot's.
        gradle("fatJar", "-Pingot.mode=" + mode, "--no-configuration-cache");

        Path jar = Files.copy(app.resolve("build/libs/app-all.jar"), tmp.resolve("elsewhere.jar"));
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-jar", jar.toString())
                .directory(tmp.toFile()).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor(), output);
        assertTrue(output.contains("com.acme.money.Money true"), output);
        assertTrue(output.contains("com.acme.decimal.Decimal true"), output);
    }

    private void write(String path, String content) throws IOException {
        Path p = app.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    private BuildResult gradle(String... args) {
        List<String> all = new ArrayList<>(List.of(args));
        if (!all.contains("--no-configuration-cache")) {
            all.add("--configuration-cache");
        }
        all.add("--stacktrace");
        all.add("--warning-mode=fail");
        all.add("-Pingot.home=" + home);
        return GradleRunner.create()
                .withProjectDir(app.toFile())
                .withPluginClasspath()
                .withTestKitDir(Path.of(System.getProperty("ingot.testKitDir")).toFile())
                .withArguments(all)
                .build();
    }

    private static String line(BuildResult r, String prefix) {
        return r.getOutput().lines().filter(l -> l.startsWith(prefix + " ") || l.equals(prefix)).findFirst()
                .map(l -> l.length() > prefix.length() ? l.substring(prefix.length() + 1) : "")
                .orElseThrow(() -> new AssertionError(r.getOutput()));
    }
}
