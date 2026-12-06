package br.com.febasi.ingot.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.testing.GitFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-42 (ADR-0017): the kinds a package gives its dependencies reach Gradle as its own
 * configurations (source mode) and as the variants of its module metadata (binary mode), so a
 * consumer's class paths follow them. lib requires api (compile-only), binding (runtime-only),
 * plugin (optional), the Maven artifact servlet (compile-only) and logbind (runtime-only); the
 * consumer requires lib only.
 */
class DependencyKindsTest {
    private static final String LIB = "example.com/acme/lib";

    @TempDir
    Path tmp;

    private Path home;
    private Path app;
    private GitFixture binding;

    private GitFixture pkg(String name, String java, String... deps) {
        GitFixture f = GitFixture.create(tmp.resolve(name));
        f.manifest(GitFixture.compiledManifest(name, deps));
        f.file("src/main/java/com/acme/" + name + "/" + capital(name) + ".java", java);
        f.commit(name);
        f.tag("v1.0.0");
        return f;
    }

    private static String capital(String s) {
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String simple(String name) {
        return "package com.acme." + name + "; public final class " + capital(name) + " { public static String hi() { return \"" + name
                + "\"; } }\n";
    }

    private static String dep(GitFixture f, String name, String extra) {
        return "\"example.com/acme/" + name + "\" = { version = \"1.0.0\", git = \"" + f.url() + "\"" + extra + " }";
    }

    @BeforeEach
    void graph() throws Exception {
        GitFixture api = pkg("api", simple("api"));
        binding = pkg("binding", simple("binding"));
        GitFixture plugin = pkg("plugin", simple("plugin"));
        // lib compiles against api, plugin and servlet: binary mode must put them on its compile
        // class path, or Ingot's compile of lib fails.
        GitFixture lib = pkg("lib", """
                package com.acme.lib;

                public final class Lib {
                    private Lib() {}

                    public static String hi() {
                        return "lib";
                    }

                    public static String uses() {
                        return com.acme.api.Api.hi() + " " + com.acme.plugin.Plugin.hi() + " " + com.acme.servlet.Servlet.hi();
                    }
                }
                """, dep(api, "api", ", kind = \"compile-only\""), dep(binding, "binding", ", kind = \"runtime-only\""),
                dep(plugin, "plugin", ", optional = true"),
                "\"maven:com.acme:servlet\" = { version = \"1.0.0\", kind = \"compile-only\" }",
                "\"maven:com.acme:logbind\" = { version = \"1.0.0\", kind = \"runtime-only\" }");

        home = tmp.resolve("ingot-home");
        app = tmp.resolve("app");
        write(app, "ingot.toml", "[package]\nname = \"app\"\njava = \"17\"\n\n[dependencies]\n" + dep(lib, "lib", "") + "\n");
        Path repo = mavenRepository();
        write(app, "settings.gradle.kts", """
                plugins {
                    id("br.com.febasi.ingot")
                }

                dependencyResolutionManagement {
                    repositories {
                        maven { url = uri("%s") }
                    }
                }

                rootProject.name = "app"
                """.formatted(repo.toUri()));
        write(app, "build.gradle.kts", """
                import org.gradle.api.artifacts.result.ResolvedComponentResult
                import org.gradle.api.artifacts.result.ResolvedDependencyResult

                plugins {
                    application
                }

                dependencies {
                    implementation(ingot("example.com/acme/lib"))
                }

                application {
                    mainClass = "com.acme.app.Main"
                }

                tasks.register("kinds") {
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
                """);
        write(app, "src/main/java/com/acme/app/Main.java", """
                package com.acme.app;

                public class Main {
                    public static void main(String[] args) {
                        System.out.println("hi from " + com.acme.lib.Lib.hi());
                        for (String c : new String[] {"com.acme.api.Api", "com.acme.binding.Binding", "com.acme.plugin.Plugin",
                                "com.acme.servlet.Servlet", "com.acme.logbind.Logbind"}) {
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
                """);
    }

    /** {@code com.acme:servlet:1.0.0} and {@code com.acme:logbind:1.0.0}, each a jar with one class and its POM. */
    private Path mavenRepository() throws Exception {
        Path repo = tmp.resolve("maven-repo");
        for (String name : List.of("servlet", "logbind")) {
            Path dir = repo.resolve("com/acme/" + name + "/1.0.0");
            Files.createDirectories(dir);
            Path src = tmp.resolve(name + "-src/com/acme/" + name + "/" + capital(name) + ".java");
            Files.createDirectories(src.getParent());
            Files.writeString(src, simple(name));
            Path classes = tmp.resolve(name + "-classes");
            assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.toString(), src.toString()));
            String entry = "com/acme/" + name + "/" + capital(name) + ".class";
            try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(dir.resolve(name + "-1.0.0.jar")))) {
                jar.putNextEntry(new JarEntry(entry));
                jar.write(Files.readAllBytes(classes.resolve(entry)));
                jar.closeEntry();
            }
            Files.writeString(dir.resolve(name + "-1.0.0.pom"), """
                    <project xmlns="http://maven.apache.org/POM/4.0.0">
                      <modelVersion>4.0.0</modelVersion>
                      <groupId>com.acme</groupId>
                      <artifactId>%s</artifactId>
                      <version>1.0.0</version>
                    </project>
                    """.formatted(name), StandardCharsets.UTF_8);
        }
        return repo;
    }

    private static void write(Path dir, String path, String content) throws IOException {
        Path p = dir.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    private BuildResult gradle(String... args) {
        return runner(args).build();
    }

    private GradleRunner runner(String... args) {
        List<String> all = new ArrayList<>(List.of(args));
        all.add("--configuration-cache");
        all.add("--stacktrace");
        all.add("--warning-mode=fail");
        all.add("-Pingot.home=" + home);
        return GradleRunner.create()
                .withProjectDir(app.toFile())
                .withPluginClasspath()
                .withTestKitDir(Path.of(System.getProperty("ingot.testKitDir")).toFile())
                .withArguments(all);
    }

    private static String line(BuildResult r, String prefix) {
        return r.getOutput().lines().filter(l -> l.startsWith(prefix + " ")).findFirst()
                .map(l -> l.substring(prefix.length() + 1)).orElseThrow(() -> new AssertionError(r.getOutput()));
    }

    /** What every mode must give the consumer. */
    private static void consumerSeesOnlyWhatLibExports(BuildResult r) {
        assertEquals("lib", line(r, "compileClasspath"),
                "compile-only api and servlet, runtime-only binding and logbind, and optional plugin are not compiled against");
        assertEquals("binding,lib,logbind", line(r, "runtimeClasspath"),
                "runtime-only dependencies reach the consumer's runtime; compile-only and optional ones never do");
        String out = r.getOutput();
        assertTrue(out.contains("hi from lib"), out);
        assertTrue(out.contains("com.acme.api.Api false"), out);
        assertTrue(out.contains("com.acme.binding.Binding true"), out);
        assertTrue(out.contains("com.acme.plugin.Plugin false"), out);
        assertTrue(out.contains("com.acme.servlet.Servlet false"), out);
        assertTrue(out.contains("com.acme.logbind.Logbind true"), out);
    }

    @Test
    void binaryModeCompilesLibAgainstItsCompileOnlyDependenciesAndItsMetadataKeepsThemFromTheConsumer() throws Exception {
        // lib needs the Maven artifact servlet to compile, so the first build compiles it as a
        // project whose compileOnly configuration holds servlet, api and plugin.
        BuildResult first = gradle("kinds", "run");
        assertEquals(TaskOutcome.SUCCESS, first.task(":ingot:lib:ingotCompile").getOutcome());
        consumerSeesOnlyWhatLibExports(first);

        // The next build consumes lib's compiled module: its apiElements and runtimeElements variants.
        BuildResult second = gradle("kinds", "run");
        assertNull(second.task(":ingot:lib:compileJava"), "lib is a binary now");
        consumerSeesOnlyWhatLibExports(second);
    }

    @Test
    void sourceModeMapsKindsToCompileOnlyAndRuntimeOnlyConfigurations() throws Exception {
        BuildResult r = gradle("kinds", "run", "-Pingot.mode=source");

        assertEquals(TaskOutcome.SUCCESS, r.task(":ingot:lib:compileJava").getOutcome(), "lib compiles against api, plugin and servlet");
        consumerSeesOnlyWhatLibExports(r);
    }

    /** A package whose code uses its runtime-only dependency: it must not compile, in either mode. */
    private void strictConsumer() throws Exception {
        GitFixture strict = pkg("strict", """
                package com.acme.strict;

                public final class Strict {
                    private Strict() {}

                    public static String hi() {
                        return com.acme.binding.Binding.hi();
                    }
                }
                """, dep(binding, "binding", ", kind = \"runtime-only\""));
        write(app, "ingot.toml", "[package]\nname = \"app\"\njava = \"17\"\n\n[dependencies]\n" + dep(strict, "strict", "") + "\n");
        write(app, "build.gradle.kts", """
                plugins {
                    java
                }

                dependencies {
                    implementation(ingot("example.com/acme/strict"))
                }
                """);
        Files.delete(app.resolve("src/main/java/com/acme/app/Main.java"));
    }

    @Test
    void sourceModeDoesNotCompileAPackageAgainstItsRuntimeOnlyDependency() throws Exception {
        strictConsumer();

        BuildResult r = runner("compileJava", "-Pingot.mode=source").buildAndFail();

        assertEquals(TaskOutcome.FAILED, r.task(":ingot:strict:compileJava").getOutcome(), r.getOutput());
        assertTrue(r.getOutput().contains("package com.acme.binding does not exist"), r.getOutput());
    }

    @Test
    void binaryModeDoesNotCompileAPackageAgainstItsRuntimeOnlyDependency() throws Exception {
        strictConsumer();

        BuildResult r = runner("compileJava").buildAndFail();

        assertTrue(r.getOutput().contains("package com.acme.binding does not exist"), r.getOutput());
        assertTrue(r.getOutput().contains("example.com/acme/strict"), r.getOutput());
    }
}
