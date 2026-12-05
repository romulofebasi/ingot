package br.com.febasi.ingot.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-74: a package that needs a Maven artifact is compiled by {@code ingotCompile} against the
 * class path Gradle resolved, and a platform the consumer applies to every project can raise the
 * artifact's version. Its output is keyed by that effective class path, so two consumers that
 * resolve different versions never share bytecode, whatever the build order, and two consumers
 * that resolve the same class path share one output.
 *
 * <p>The artifact {@code com.acme:helper} has a constant that differs between 1.0.0 and 2.0.0;
 * {@code javac} inlines it into the package, so the value a consumer prints is the version the
 * package was compiled against.
 */
class EffectiveClasspathTest {
    private static final String RATES = "example.com/acme/rates";

    @TempDir
    Path tmp;

    private GitFixture rates;
    private Path repository;

    @BeforeEach
    void setUp() throws Exception {
        repository = tmp.resolve("maven-repo");
        helper("1.0.0", 1);
        helper("2.0.0", 2);
        bom("2.0.0");
        rates = GitFixture.create(tmp.resolve("rates"));
        rates.manifest(GitFixture.packageManifest("rates", "\"maven:com.acme:helper\" = \"1.0.0\""));
        rates.file("src/main/java/com/acme/rates/Rate.java", """
                package com.acme.rates;

                public final class Rate {
                    private Rate() {}

                    public static int compiledAgainst() {
                        return com.acme.helper.Helper.VERSION;
                    }
                }
                """);
        rates.commit("rates");
        rates.tag("v1.0.0");
    }

    @Test
    void aConsumerWithARaisedVersionDoesNotReuseTheOutputOfAnEarlierPlainConsumer() throws Exception {
        Path home = tmp.resolve("home");
        Path plain = consumer("plain", false);
        Path raised = consumer("raised", true);

        assertCompiledAgainst(1, plain, home);
        assertCompiledAgainst(2, raised, home);
        assertCompiledAgainst(1, plain, home);
        assertEquals(2, outputs(home), "one output per effective class path");
    }

    @Test
    void aPlainConsumerDoesNotReuseTheOutputOfAnEarlierConsumerWithARaisedVersion() throws Exception {
        Path home = tmp.resolve("home");
        Path plain = consumer("plain", false);
        Path raised = consumer("raised", true);

        assertCompiledAgainst(2, raised, home);
        assertCompiledAgainst(1, plain, home);
        assertCompiledAgainst(2, raised, home);
        assertEquals(2, outputs(home), "one output per effective class path");
    }

    @Test
    void consumersWithTheSameEffectiveClassPathShareOneOutput() throws Exception {
        Path home = tmp.resolve("home");
        Path first = consumer("first", true);
        Path second = consumer("second", true);

        assertCompiledAgainst(2, first, home);
        List<String> jars = jars(home);
        assertCompiledAgainst(2, second, home);

        assertEquals(jars, jars(home), "the second consumer stores nothing new: it found the first one's output");
        BuildResult binary = gradle(second, home, "run").build();
        assertNull(binary.task(":ingot:rates:compileJava"), "the second consumer consumes the shared jar");
        assertTrue(binary.getOutput().contains("compiled against helper 2"), binary.getOutput());
    }

    /** Runs the consumer twice: the first build may compile from source, the second consumes the output cache. */
    private void assertCompiledAgainst(int version, Path consumer, Path home) throws Exception {
        for (int i = 0; i < 2; i++) {
            BuildResult r = gradle(consumer, home, "run").build();
            assertTrue(r.getOutput().contains("compiled against helper " + version), consumer.getFileName() + " build " + (i + 1)
                    + ":\n" + r.getOutput());
            assertTrue(r.getOutput().contains("runs with helper " + version), r.getOutput());
            if (i == 1) {
                assertNull(r.task(":ingot:rates:compileJava"), "the second build consumes the compiled output");
            }
        }
    }

    private Path consumer(String name, boolean raised) throws IOException {
        Path dir = tmp.resolve(name);
        write(dir, "ingot.toml", "[package]\nname = \"" + name + "\"\n\n[dependencies]\n"
                + "\"" + RATES + "\" = { version = \"1.0.0\", git = \"" + rates.url() + "\" }\n");
        write(dir, "settings.gradle.kts", """
                plugins {
                    id("br.com.febasi.ingot")
                }

                dependencyResolutionManagement {
                    repositories {
                        maven { url = uri("%s") }
                    }
                }
                rootProject.name = "%s"
                """.formatted(repository.toUri(), name));
        // The platform reaches every project, the synthesized ones included, as a convention
        // applied from the root build script would.
        String platform = raised ? """
                allprojects {
                    pluginManager.withPlugin("java") {
                        dependencies {
                            "implementation"(platform("com.acme:helper-bom:2.0.0"))
                        }
                    }
                }
                """ : "";
        write(dir, "build.gradle.kts", """
                plugins {
                    application
                }

                %s
                dependencies {
                    implementation(ingot("example.com/acme/rates"))
                }

                application {
                    mainClass = "com.acme.app.Main"
                }
                """.formatted(platform));
        write(dir, "src/main/java/com/acme/app/Main.java", """
                package com.acme.app;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        System.out.println("compiled against helper " + com.acme.rates.Rate.compiledAgainst());
                        Class<?> helper = Class.forName("com.acme.helper.Helper");
                        System.out.println("runs with helper " + helper.getField("VERSION").get(null));
                    }
                }
                """);
        return dir;
    }

    private GradleRunner gradle(Path dir, Path home, String... args) {
        List<String> all = new ArrayList<>(List.of(args));
        all.add("--configuration-cache");
        all.add("--stacktrace");
        all.add("--warning-mode=fail");
        all.add("-Pingot.home=" + home);
        return GradleRunner.create()
                .withProjectDir(dir.toFile())
                .withPluginClasspath()
                .withTestKitDir(Path.of(System.getProperty("ingot.testKitDir")).toFile())
                .withArguments(all);
    }

    /** The output entries of {@code home} that hold rates. */
    private static long outputs(Path home) throws IOException {
        return jars(home).size();
    }

    /** The rates jars of the output cache, with their file keys, so a rewrite shows. */
    private static List<String> jars(Path home) throws IOException {
        Path build = home.resolve("build");
        try (Stream<Path> s = Files.walk(build)) {
            return s.filter(p -> p.getFileName().toString().equals("rates-1.0.0.jar")).filter(p -> !p.startsWith(build.resolve("tmp")))
                    .map(p -> {
                        try {
                            Object key = Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class).fileKey();
                            return build.relativize(p) + " " + key;
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    }).sorted().toList();
        }
    }

    /** {@code com.acme:helper:<version>} in the file repository, whose {@code Helper.VERSION} is {@code value}. */
    private void helper(String version, int value) throws Exception {
        Path dir = repository.resolve("com/acme/helper/" + version);
        Files.createDirectories(dir);
        Path src = tmp.resolve("helper-src-" + version + "/com/acme/helper/Helper.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "package com.acme.helper; public final class Helper { public static final int VERSION = " + value
                + "; }\n");
        Path classes = tmp.resolve("helper-classes-" + version);
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.toString(), src.toString()));
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(dir.resolve("helper-" + version + ".jar")))) {
            jar.putNextEntry(new JarEntry("com/acme/helper/Helper.class"));
            jar.write(Files.readAllBytes(classes.resolve("com/acme/helper/Helper.class")));
            jar.closeEntry();
        }
        Files.writeString(dir.resolve("helper-" + version + ".pom"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.acme</groupId>
                  <artifactId>helper</artifactId>
                  <version>%s</version>
                </project>
                """.formatted(version), StandardCharsets.UTF_8);
        assertNotNull(dir);
    }

    /** {@code com.acme:helper-bom:<version>}: a Maven BOM that manages helper at {@code version}. */
    private void bom(String version) throws IOException {
        Path dir = repository.resolve("com/acme/helper-bom/" + version);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("helper-bom-" + version + ".pom"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.acme</groupId>
                  <artifactId>helper-bom</artifactId>
                  <version>%1$s</version>
                  <packaging>pom</packaging>
                  <dependencyManagement>
                    <dependencies>
                      <dependency>
                        <groupId>com.acme</groupId>
                        <artifactId>helper</artifactId>
                        <version>%1$s</version>
                      </dependency>
                    </dependencies>
                  </dependencyManagement>
                </project>
                """.formatted(version), StandardCharsets.UTF_8);
    }

    private static void write(Path dir, String path, String content) throws IOException {
        Path p = dir.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }
}
