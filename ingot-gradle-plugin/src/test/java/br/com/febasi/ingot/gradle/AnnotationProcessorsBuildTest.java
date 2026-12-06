package br.com.febasi.ingot.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.lock.ProcessorLockEntry;
import br.com.febasi.ingot.testing.GitFixture;
import br.com.febasi.ingot.maven.MavenRepositoryFixture;
import br.com.febasi.ingot.testing.ProcessorFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * ING-43 (ADR-0020) in Gradle: lib declares the test processor {@link ProcessorFixture}, served by
 * an in-process Maven repository, and calls the class it generates; the consumer calls that
 * generated class too. Without consent the build fails; with it the processor runs, in binary and
 * in source mode, pinned in ingot.lock.
 */
class AnnotationProcessorsBuildTest {
    private static final String LIB = "example.com/acme/lib";
    private static final String GEN = ProcessorFixture.GROUP + ":" + ProcessorFixture.ARTIFACT;

    @TempDir
    Path tmp;

    private MavenRepositoryFixture repository;
    private GitFixture lib;
    private Path home;
    private Path app;

    @BeforeEach
    void graph() throws IOException {
        repository = MavenRepositoryFixture.start(tmp.resolve("served"));
        repository.artifact(ProcessorFixture.GROUP, ProcessorFixture.ARTIFACT, "1.0.0").jar(ProcessorFixture.jar("1.0.0")).publish();
        repository.artifact(ProcessorFixture.GROUP, ProcessorFixture.ARTIFACT, "1.1.0").jar(ProcessorFixture.jar("1.1.0")).publish();
        lib = GitFixture.create(tmp.resolve("lib"));
        lib.file("src/main/java/com/acme/lib/Lib.java", """
                package com.acme.lib;

                public final class Lib {
                    private Lib() {}

                    public static String text() {
                        return "lib says " + LibGen.describe();
                    }
                }
                """);
        for (String v : List.of("1.0.0", "1.1.0")) {
            lib.manifest("[package]\nname = \"lib\"\njava = \"17\"\n\n[build]\nannotation-processors = [\"" + ProcessorFixture.coordinate(v)
                    + "\"]\nprocessor-options = { \"gen.greeting\" = \"hi\" }\n");
            lib.commit("lib " + v);
            lib.tag("v" + v);
        }
        home = tmp.resolve("ingot-home");
        app = tmp.resolve("app");
        write("settings.gradle.kts", """
                plugins {
                    id("br.com.febasi.ingot")
                }

                dependencyResolutionManagement {
                    repositories {
                        maven {
                            url = uri("%s")
                            isAllowInsecureProtocol = true
                        }
                    }
                }

                rootProject.name = "app"
                """.formatted(repository.url()));
        write("build.gradle.kts", """
                plugins {
                    application
                }

                dependencies {
                    implementation(ingot("example.com/acme/lib"))
                }

                application {
                    mainClass = "com.acme.app.Main"
                }
                """);
        // The consumer uses the generated class itself: it is part of lib's API.
        write("src/main/java/com/acme/app/Main.java", """
                package com.acme.app;

                public class Main {
                    public static void main(String[] args) {
                        System.out.println(com.acme.lib.Lib.text());
                        System.out.println("app sees " + com.acme.lib.LibGen.describe());
                    }
                }
                """);
    }

    @AfterEach
    void stop() {
        repository.close();
    }

    private void manifest(String version, boolean allow) throws IOException {
        write("ingot.toml", "[package]\nname = \"app\"\njava = \"17\"\n\n[dependencies]\n\"" + LIB + "\" = { version = \"" + version + "\", git = \""
                + lib.url() + "\" }\n" + (allow ? "\n[allow-processors]\n\"" + LIB + "\" = [\"maven:" + GEN + "\"]\n" : ""));
    }

    private void write(String path, String content) throws IOException {
        Path p = app.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    private GradleRunner runner(String mode, String... args) {
        List<String> all = new ArrayList<>(List.of(args));
        all.add("--configuration-cache");
        all.add("--stacktrace");
        all.add("--warning-mode=fail");
        all.add("-Pingot.home=" + home);
        all.add("-Pingot.mode=" + mode);
        return GradleRunner.create()
                .withProjectDir(app.toFile())
                .withPluginClasspath()
                .withTestKitDir(Path.of(System.getProperty("ingot.testKitDir")).toFile())
                .withArguments(all);
    }

    private List<ProcessorLockEntry> pinned() {
        return Lockfile.read(app).orElseThrow().processors();
    }

    /** The keys of the output cache entries of lib. */
    private Set<String> libOutputs() throws IOException {
        Set<String> out = new TreeSet<>();
        Path build = home.resolve("build");
        if (!Files.isDirectory(build)) {
            return out;
        }
        try (Stream<Path> s = Files.list(build)) {
            for (Path e : s.filter(p -> p.getFileName().toString().length() == 64).toList()) {
                if (Files.readString(e.resolve("ingot-output")).contains("path " + LIB + "\n")) {
                    out.add(e.getFileName().toString());
                }
            }
        }
        return out;
    }

    @ParameterizedTest
    @ValueSource(strings = {"binary", "source"})
    void withoutConsentTheBuildFailsAndNamesThePackageAndItsProcessors(String mode) throws IOException {
        manifest("1.0.0", false);

        BuildResult r = runner(mode, "run").buildAndFail();

        assertTrue(r.getOutput().contains("annotation processors that ingot.toml does not allow"), r.getOutput());
        assertTrue(r.getOutput().contains(LIB + " 1.0.0 declares " + ProcessorFixture.coordinate("1.0.0")), r.getOutput());
        assertTrue(r.getOutput().contains("\"" + LIB + "\" = [\"maven:" + GEN + "\"]"), r.getOutput());
        assertEquals(List.of(), repository.paths().stream().filter(p -> p.endsWith(".jar")).toList(),
                "no processor jar is even downloaded");
    }

    @ParameterizedTest
    @ValueSource(strings = {"binary", "source"})
    void withConsentTheProcessorRunsAndTheConsumerUsesWhatItGenerated(String mode) throws IOException {
        manifest("1.0.0", true);

        BuildResult r = runner(mode, "run").build();

        assertTrue(r.getOutput().contains("lib says hi from Lib by gen 1.0.0"), r.getOutput());
        assertTrue(r.getOutput().contains("app sees hi from Lib by gen 1.0.0"), r.getOutput());
        assertEquals(TaskOutcome.SUCCESS, r.task(":ingot:lib:ingotProcessors").getOutcome());
        assertEquals(List.of(LIB + " " + GEN + ":1.0.0"), pinned().stream().map(p -> p.pkg() + " " + p.gav()).toList());
        assertEquals("sha256:" + sha256(ProcessorFixture.jar("1.0.0")), pinned().get(0).hash());

        BuildResult again = runner(mode, "run", "-Pingot.locked=true").build();
        assertTrue(again.getOutput().contains("app sees hi from Lib by gen 1.0.0"), again.getOutput());
        if (mode.equals("binary")) {
            // The first build pinned the processor path, so its key could not name the jars yet and
            // nothing was stored; the second stored the output under the pinned key; the third consumes it.
            assertEquals(1, libOutputs().size());
            BuildResult third = runner(mode, "run", "-Pingot.locked=true").build();
            assertTrue(third.getOutput().contains("app sees hi from Lib by gen 1.0.0"), third.getOutput());
            assertNull(third.task(":ingot:lib:compileJava"), "lib is consumed from the output cache now");
            assertEquals(1, libOutputs().size());
        }
    }

    @Test
    void theOutputKeyChangesWithTheProcessorVersion() throws IOException {
        manifest("1.0.0", true);
        runner("binary", "run").build();
        runner("binary", "run").build();
        Set<String> first = libOutputs();

        manifest("1.1.0", true);
        runner("binary", "run").build();
        BuildResult r = runner("binary", "run").build();

        assertTrue(r.getOutput().contains("app sees hi from Lib by gen 1.1.0"), r.getOutput());
        Set<String> both = libOutputs();
        assertEquals(2, both.size(), both.toString());
        both.removeAll(first);
        assertNotEquals(first, both);
        assertEquals(List.of(GEN + ":1.1.0"), pinned().stream().map(ProcessorLockEntry::gav).toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"binary", "source"})
    void aProcessorJarWhoseHashDiffersFromTheLockIsRefused(String mode) throws IOException {
        manifest("1.0.0", true);
        runner(mode, "run").build();
        Path lock = app.resolve("ingot.lock");
        String pinned = pinned().get(0).hash();
        String forged = "sha256:" + "0".repeat(64);
        Files.writeString(lock, Files.readString(lock).replace(pinned, forged));
        // A machine with an empty output cache must run the processor again.
        home = tmp.resolve("other-home");

        BuildResult r = runner(mode, "run", "--rerun-tasks").buildAndFail();

        assertTrue(r.getOutput().contains("the annotation processor jar " + GEN + ":1.0.0 of " + LIB + " has " + pinned), r.getOutput());
        assertTrue(r.getOutput().contains("pins " + forged), r.getOutput());
        assertTrue(r.getOutput().contains("It was not run"), r.getOutput());
        assertTrue(Files.readString(lock).contains(forged), "a refused jar never changes the lock");
    }

    private static String sha256(byte[] content) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(content));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
