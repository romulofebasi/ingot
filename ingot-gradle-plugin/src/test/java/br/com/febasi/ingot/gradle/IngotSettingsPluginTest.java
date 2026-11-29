package br.com.febasi.ingot.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.testing.GitFixture;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Functional tests: real git repositories built with {@link GitFixture}, and a consumer
 * build run by Gradle TestKit with the configuration cache enabled on every run.
 */
class IngotSettingsPluginTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";

    @TempDir
    Path tmp;

    private GitFixture decimal;
    private GitFixture money;
    private Path app;
    private Path home;

    @BeforeEach
    void graph() throws Exception {
        decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.packageManifest("decimal"));
        decimal.file("src/main/java/com/acme/decimal/Decimal.java", """
                package com.acme.decimal;

                public final class Decimal {
                    private Decimal() {}

                    public static String format(long cents) {
                        return cents / 100 + "." + String.format("%02d", cents % 100);
                    }
                }
                """);
        // A package that is also a Gradle build ships its own build script. Ingot must never run it.
        decimal.file("build.gradle.kts", "throw GradleException(\"a package build script ran\")\n");
        decimal.commit("decimal");
        decimal.tag("v0.9.0");

        money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.packageManifest("money",
                "\"" + DECIMAL + "\" = { version = \"0.9.0\", git = \"" + decimal.url() + "\" }"));
        money.file("src/main/java/com/acme/money/Money.java", """
                package com.acme.money;

                import com.acme.decimal.Decimal;

                public record Money(long cents) {
                    public String text() {
                        return Decimal.format(cents) + " BRL";
                    }
                }
                """);
        money.file("src/main/resources/com/acme/money/currency.txt", "BRL\n");
        money.commit("money");
        money.annotatedTag("v1.4.0");

        home = tmp.resolve("ingot-home");
        app = tmp.resolve("app");
        Files.createDirectories(app);
        manifest("\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n");
        write("settings.gradle.kts", """
                plugins {
                    id("br.com.febasi.ingot")
                }

                rootProject.name = "billing"
                """);
        write("build.gradle.kts", """
                plugins {
                    application
                }

                dependencies {
                    implementation(ingot("example.com/acme/money"))
                }

                application {
                    mainClass = "com.acme.billing.Main"
                }
                """);
        write("src/main/java/com/acme/billing/Main.java", """
                package com.acme.billing;

                import com.acme.decimal.Decimal;
                import com.acme.money.Money;
                import java.io.InputStream;
                import java.nio.charset.StandardCharsets;

                public class Main {
                    public static void main(String[] args) throws Exception {
                        System.out.println("total: " + new Money(1250).text());
                        System.out.println("decimal: " + Decimal.format(7));
                        try (InputStream in = Money.class.getResourceAsStream("currency.txt")) {
                            System.out.println("resource: " + new String(in.readAllBytes(), StandardCharsets.UTF_8).strip());
                        }
                    }
                }
                """);
    }

    private void manifest(String deps) throws Exception {
        write("ingot.toml", "[package]\nname = \"billing\"\n\n[dependencies]\n" + deps);
    }

    private void write(String path, String content) throws Exception {
        Path p = app.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    private GradleRunner gradle(String... args) {
        List<String> all = new ArrayList<>(List.of(args));
        all.add("--configuration-cache");
        all.add("--stacktrace");
        // A deprecation in the plugin fails the build, so it is caught before Gradle removes the API.
        all.add("--warning-mode=fail");
        all.add("-Pingot.home=" + home);
        return GradleRunner.create()
                .withProjectDir(app.toFile())
                .withPluginClasspath()
                .withTestKitDir(Path.of(System.getProperty("ingot.testKitDir")).toFile())
                .withArguments(all);
    }

    private Path cachedSources(String path) throws Exception {
        Path parent = home.resolve("src").resolve(path).getParent();
        String prefix = path.substring(path.lastIndexOf('/') + 1) + "@";
        try (Stream<Path> s = Files.list(parent)) {
            return s.filter(p -> p.getFileName().toString().startsWith(prefix)).findFirst().orElseThrow();
        }
    }

    @Test
    void aConsumerBuildsAndRunsAgainstAGitDependencyAndItsTransitiveDependency() throws Exception {
        BuildResult r = gradle("run").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
        assertTrue(r.getOutput().contains("decimal: 0.07"), r.getOutput());
        assertTrue(r.getOutput().contains("resource: BRL"), r.getOutput());
        assertEquals(TaskOutcome.SUCCESS, r.task(":ingot:money:compileJava").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, r.task(":ingot:decimal:compileJava").getOutcome());

        Lockfile lock = Lockfile.read(app).orElseThrow();
        assertEquals(List.of(DECIMAL, MONEY), lock.entries().stream().map(LockEntry::path).toList());
    }

    @Test
    void synthesizedProjectsBuildOutsideTheReadOnlySourceCache() throws Exception {
        gradle(":ingot:money:jar").build();

        assertTrue(Files.isRegularFile(app.resolve("build/ingot/money/libs/money-1.4.0.jar")));
        assertTrue(Files.isDirectory(app.resolve("build/ingot/decimal/classes/java/main/com/acme/decimal")));
        assertFalse(Files.exists(cachedSources(MONEY).resolve("build")));
        assertFalse(Files.exists(cachedSources(DECIMAL).resolve("build")));
        assertFalse(Files.isWritable(cachedSources(MONEY).resolve("src/main/java/com/acme/money/Money.java")));
    }

    @Test
    void synthesizedProjectsAreGroupedUnderIngotWithTheirPackageIdentity() throws Exception {
        write("build.gradle.kts", """
                tasks.register("describe") {
                    val lines = project(":ingot").childProjects.values.sortedBy { it.name }
                        .map { "${it.path} ${it.group}:${it.name}:${it.version} ${it.projectDir}" }
                    doLast { lines.forEach { println("project " + it) } }
                }
                """);
        BuildResult r = gradle("describe").build();

        assertTrue(r.getOutput().contains("project :ingot:decimal example.com.acme:decimal:0.9.0 " + cachedSources(DECIMAL)),
                r.getOutput());
        assertTrue(r.getOutput().contains("project :ingot:money example.com.acme:money:1.4.0 " + cachedSources(MONEY)),
                r.getOutput());
    }

    @Test
    void aPackageBuildScriptIsNeverEvaluated() throws Exception {
        BuildResult r = gradle(":ingot:decimal:compileJava").build();

        assertFalse(r.getOutput().contains("a package build script ran"), r.getOutput());
        assertEquals(TaskOutcome.SUCCESS, r.task(":ingot:decimal:compileJava").getOutcome());
    }

    @Test
    void theModuleCoordinateOfAPackageIsSubstitutedByItsProject() throws Exception {
        write("build.gradle.kts", """
                plugins {
                    application
                }

                dependencies {
                    implementation("example.com.acme:money:1.0.0")
                }

                application {
                    mainClass = "com.acme.billing.Main"
                }
                """);
        BuildResult r = gradle("run").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
    }

    @Test
    void theHelperWorksInTheGroovyDsl() throws Exception {
        Files.delete(app.resolve("build.gradle.kts"));
        write("build.gradle", """
                plugins {
                    id 'application'
                }

                dependencies {
                    implementation ingot('example.com/acme/money')
                }

                application {
                    mainClass = 'com.acme.billing.Main'
                }
                """);
        BuildResult r = gradle("run").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
    }

    @Test
    void anUnknownPackageNamesTheBuildList() throws Exception {
        write("build.gradle.kts", """
                plugins {
                    `java-library`
                }

                dependencies {
                    implementation(ingot("example.com/acme/nope"))
                }
                """);
        BuildResult r = gradle("compileJava").buildAndFail();

        assertTrue(r.getOutput().contains("example.com/acme/nope is not in the build list of ingot.toml ("
                + DECIMAL + ", " + MONEY + ")"), r.getOutput());
    }

    @Test
    void lockedModeFailsWithoutALock() throws Exception {
        BuildResult r = gradle("compileJava", "-Pingot.locked=true").buildAndFail();

        assertTrue(r.getOutput().contains("there is no ingot.lock"), r.getOutput());
        assertFalse(Files.exists(app.resolve("ingot.lock")));
    }

    @Test
    void lockedModeFailsWhenTheLockIsOutOfDate() throws Exception {
        gradle("compileJava").build();
        String before = Files.readString(app.resolve("ingot.lock"));
        decimal.file("NOTES.md", "fix\n");
        decimal.commit("fix");
        decimal.tag("v0.9.1");
        manifest("\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n"
                + "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }\n");

        BuildResult r = gradle("compileJava", "-Pingot.locked=true").buildAndFail();

        assertTrue(r.getOutput().contains("ingot.lock is out of date: resolution changes " + DECIMAL + " 0.9.0 to 0.9.1"),
                r.getOutput());
        assertEquals(before, Files.readString(app.resolve("ingot.lock")));
    }

    @Test
    void lockedModeBuildsFromAnUpToDateLockWithoutWritingIt() throws Exception {
        gradle("compileJava").build();
        Path lock = app.resolve("ingot.lock");
        String before = Files.readString(lock);
        Files.setLastModifiedTime(lock, java.nio.file.attribute.FileTime.fromMillis(0));

        BuildResult r = gradle("run", "-Pingot.locked=true").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
        assertEquals(before, Files.readString(lock));
        assertEquals(0, Files.getLastModifiedTime(lock).toMillis());
    }

    @Test
    void theConfigurationCacheIsReusedAndAMovedTagIsCaughtOnRefresh() throws Exception {
        gradle("run").build();

        BuildResult reused = gradle("run").build();
        assertTrue(reused.getOutput().contains("Reusing configuration cache."), reused.getOutput());
        assertTrue(reused.getOutput().contains("total: 12.50 BRL"), reused.getOutput());

        // A moved tag never changes the build: the lock fast path keeps building the locked,
        // verified commit, and the next build that asks the hosts names the move.
        money.file("src/main/java/com/acme/money/Evil.java", "package com.acme.money; class Evil {}\n");
        money.commit("evil");
        money.moveTag("v1.4.0");
        BuildResult offline = gradle("run").build();
        assertTrue(offline.getOutput().contains("total: 12.50 BRL"), offline.getOutput());
        assertFalse(Files.exists(app.resolve("build/ingot/money/classes/java/main/com/acme/money/Evil.class")));

        BuildResult moved = gradle("run", "-Pingot.refresh=true").buildAndFail();
        assertTrue(moved.getOutput().contains("tag v1.4.0 of " + MONEY + " moved"), moved.getOutput());
    }

    @Test
    void aCleanBuildRecreatesTheSynthesizedBuildDirectories() throws Exception {
        gradle("run").build();
        gradle("clean").build();
        assertFalse(Files.exists(app.resolve("build/ingot")));

        BuildResult r = gradle("run").build();

        assertTrue(r.getOutput().contains("total: 12.50 BRL"), r.getOutput());
        assertTrue(Files.isDirectory(app.resolve("build/ingot/money/classes")));
    }

    @Test
    void aManifestChangeInvalidatesTheConfigurationCache() throws Exception {
        gradle("compileJava").build();
        decimal.file("NOTES.md", "fix\n");
        decimal.commit("fix");
        decimal.tag("v0.9.1");
        manifest("\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n"
                + "\"" + DECIMAL + "\" = { version = \"0.9.1\", git = \"" + decimal.url() + "\" }\n");

        BuildResult r = gradle("compileJava").build();

        assertFalse(r.getOutput().contains("Reusing configuration cache."), r.getOutput());
        assertEquals("0.9.1", Lockfile.read(app).orElseThrow().find(DECIMAL).orElseThrow().version());
    }
}
